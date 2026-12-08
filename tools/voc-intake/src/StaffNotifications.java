import com.google.gson.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.Objects;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Sends only the explicitly scoped synthetic payment review to its registered individual. */
final class StaffNotifications {
    static final String POLICY = "staff-notifications.json";
    static final String PAYMENT = ResolutionAgent.Team.PAYMENT.label;
    static final String CASE_PATH = "/staff/case/";
    static final String MESSAGE = "VOC 문의에 담당자 판단이 필요합니다. 문의 상세 ";

    record Grant(String caseId, String account, String slackUser, Instant expires) {
        boolean active() { return Instant.now().isBefore(expires); }

        static Grant load(Path root) throws Exception {
            Path file = root.resolve(POLICY);
            VocInboxRunner.noLinks(file);
            if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
            var scope = VocInboxRunner.read(file);
            VocIntake.fields(scope, "case_identity", "staff_account", "slack_user", "expires_at");
            String id = VocIntake.string(scope, "case_identity"), account = VocIntake.string(scope, "staff_account");
            String slackUser = VocIntake.string(scope, "slack_user");
            VocIntake.require(uuid(id) && account.matches("staff-[a-z0-9-]{2,36}") && slackUser.matches("[UW][A-Z0-9]{8,30}"),
                "단일 가상 문의, 개인 직원 계정과 Slack 사용자 ID가 필요합니다");
            return new Grant(id, account, slackUser, Instant.parse(VocIntake.string(scope, "expires_at")));
        }
    }

    static boolean uuid(String id) {
        return id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    static boolean paymentReview(JsonObject row) {
        return row.has("auto_intake") && NextAction.bool(row, "auto_intake") && row.has("crm_subject")
            && row.has("staff_task") && PAYMENT.equals(VocIntake.string(row, "owner"))
            && PAYMENT.equals(VocIntake.string(row.getAsJsonObject("staff_task"), "target"));
    }

    record Delivery(String channel, String timestamp) {
        Delivery {
            VocIntake.require(channel.matches("D[A-Z0-9]{8,30}") && timestamp.matches("[0-9]{1,20}\\.[0-9]{6}"),
                "Slack 개인 메시지 영수증 확인 필요");
        }
    }

    @FunctionalInterface interface Permission { boolean active() throws Exception; }
    @FunctionalInterface interface Transport {
        Delivery send(String user, String text, Permission beforePost) throws Exception;
    }

    private static final class NotPosted extends Exception {
        private static final long serialVersionUID = 1L;
        private final String reason;
        NotPosted(String reason) { this.reason = reason; }
    }

    private static final class SlackRejected extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;
        SlackRejected(String code) { this.code = code; }
    }

    static void sendOnce(Path root, Grant grant, String task, String loginOrigin, Transport transport,
                         Permission beforePost) throws Exception {
        VocIntake.require(uuid(task), "현재 담당자 판단 업무 식별자 필요");
        VocIntake.require(loginOrigin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}"), "로컬 직원 로그인 주소가 필요합니다");
        Path dir = root.resolve("staff-notification-attempts");
        Path file = dir.resolve(grant.caseId() + "-" + task + ".json");
        VocInboxRunner.noLinks(file);
        if (Files.exists(file, NOFOLLOW_LINKS)) return;
        if (!beforePost.active()) return;

        Files.createDirectories(dir);
        var entry = ResolutionWorkflow.json("case_identity", grant.caseId(), "task_id", task,
            "staff_account", grant.account(), "state", "RESULT_UNKNOWN", "started_at", Instant.now().toString());
        WorkLifecycle.persist(file, entry);

        Delivery delivery;
        try {
            delivery = Objects.requireNonNull(transport.send(grant.slackUser(), MESSAGE + loginOrigin + CASE_PATH + grant.caseId(), beforePost));
        } catch (NotPosted notPosted) {
            entry.addProperty("state", "NOT_SENT");
            entry.addProperty("reason", notPosted.reason);
            WorkLifecycle.persist(file, entry);
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        } catch (SlackRejected rejected) {
            entry.addProperty("state", "NOT_SENT");
            entry.addProperty("reason", "post_" + rejected.code);
            WorkLifecycle.persist(file, entry);
            return;
        } catch (Exception unconfirmed) {
            entry.addProperty("reason", unconfirmed instanceof java.net.http.HttpTimeoutException ? "post_timeout" :
                unconfirmed instanceof java.io.IOException ? "post_transport_error" : "post_response_unverified");
            WorkLifecycle.persist(file, entry);
            return;
        }
        entry.addProperty("state", "SLACK_ACCEPTED");
        entry.addProperty("channel", delivery.channel());
        entry.addProperty("message_ts", delivery.timestamp());
        entry.addProperty("confirmed_at", Instant.now().toString());
        WorkLifecycle.persist(file, entry);
    }

    /** Uses an app bot token to resolve a single user into a bot DM and disables Slack link previews. */
    static Transport slack(String token) {
        return slack(slackApi(token));
    }

    /** Shared authenticated API; callers still own their narrowly scoped permission checks. */
    static SlackApi slackApi(String token) {
        VocIntake.require(token != null && token.matches("xoxb-[A-Za-z0-9-]+"),"Slack 봇 토큰이 필요합니다");
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
        return (method, payload) -> call(client, token, method, payload);
    }

    @FunctionalInterface interface SlackApi {
        JsonObject call(String method, JsonObject payload) throws Exception;
    }

    static Transport slack(SlackApi api) {
        return (user, text, beforePost) -> {
            String channel;
            try {
                var dm = api.call("conversations.open", ResolutionWorkflow.json("users", user));
                channel = VocIntake.string(VocIntake.object(dm.get("channel")), "id");
                VocIntake.require(channel.matches("D[A-Z0-9]{8,30}") && beforePost.active(), "현재 개인 메시지 권한이 필요합니다");
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (SlackRejected rejected) {
                throw new NotPosted("open_" + rejected.code);
            } catch (Exception unavailable) {
                throw new NotPosted("dm_or_authorization_unavailable");
            }
            var payload = ResolutionWorkflow.json("channel", channel, "text", text);
            payload.addProperty("unfurl_links", false);
            payload.addProperty("unfurl_media", false);
            var result = api.call("chat.postMessage", payload);
            VocIntake.require(channel.equals(VocIntake.string(result, "channel")), "Slack 목적지가 일치해야 합니다");
            return new Delivery(channel, VocIntake.string(result, "ts"));
        };
    }

    private static JsonObject call(HttpClient client, String token, String method, JsonObject payload) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("https://slack.com/api/" + method))
            .timeout(Duration.ofSeconds(8)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString())).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return response(response.statusCode(), response.body());
    }

    static JsonObject response(int status, String body) throws Exception {
        if (status >= 400 && status < 500) throw new SlackRejected("http_" + status);
        VocIntake.require(status == 200, "Slack 응답을 확인하지 못했습니다");
        var result = VocIntake.parseObject(body);
        if (!NextAction.bool(result, "ok")) {
            var error = result.get("error");
            String value = error != null && error.isJsonPrimitive() && error.getAsJsonPrimitive().isString()
                ? error.getAsString() : "";
            throw new SlackRejected(value.matches("[a-z][a-z0-9_]{1,63}") ? value : "rejected");
        }
        return result;
    }
}
