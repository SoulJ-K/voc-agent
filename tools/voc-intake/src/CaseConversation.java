import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Shared internal comments on a single case row. The caller authorizes access, locks the case, and saves the row. */
final class CaseConversation {
    private static final String COMMENTS = "collaboration_comments";
    private static final Set<String> POST_FIELDS = Set.of("case_identity", "id", "body", "target_team", "target_account");

    private CaseConversation() {}

    static JsonObject post(JsonObject row, String actorAccount, String actorTeam, String author, JsonObject payload) {
        VocIntake.require(row != null && payload != null, "문의와 댓글 입력이 필요합니다");
        VocIntake.require(POST_FIELDS.containsAll(payload.keySet()), "허용되지 않은 댓글 입력 항목입니다");
        String caseId = uuid(payload, "case_identity");
        VocIntake.require(caseId.equals(uuid(row, "id")), "댓글 문의 식별자가 기존 문의와 다릅니다");
        String id = uuid(payload, "id");
        String body = VocIntake.string(payload, "body").strip();
        VocIntake.require(body.length() <= 2000, "댓글 본문은 2000자 이하여야 합니다");
        String targetTeam = optionalTarget(payload, "target_team");
        String targetAccount = optionalTarget(payload, "target_account");
        VocIntake.require(targetTeam.isEmpty() || targetAccount.isEmpty(), "댓글 대상은 팀 또는 개인 한 곳만 지정할 수 있습니다");
        VocIntake.require(actorAccount != null && !actorAccount.isBlank() && actorTeam != null && !actorTeam.isBlank() &&
            author != null && !author.isBlank(), "서버에서 확인한 댓글 작성자 정보가 필요합니다");

        JsonArray comments = storedComments(row);
        for (var item : comments) {
            JsonObject previous = VocIntake.object(item);
            if (!id.equals(VocIntake.string(previous, "id"))) continue;
            VocIntake.require(actorAccount.equals(VocIntake.string(previous, "account")) &&
                body.equals(VocIntake.string(previous, "body")) && targetTeam.equals(optionalTarget(previous, "target_team")) &&
                targetAccount.equals(optionalTarget(previous, "target_account")), "다른 댓글과 식별자가 중복됩니다");
            return previous.deepCopy();
        }

        JsonObject comment = new JsonObject();
        comment.addProperty("id", id);
        comment.addProperty("body", body);
        comment.addProperty("account", actorAccount);
        comment.addProperty("team", actorTeam);
        comment.addProperty("author", author);
        comment.addProperty("at", Instant.now().toString());
        comment.addProperty("target_team", targetTeam);
        comment.addProperty("target_account", targetAccount);
        comments.add(comment);
        row.add(COMMENTS, comments);
        return comment.deepCopy();
    }

    static JsonArray comments(JsonObject row) {
        return storedComments(row).deepCopy();
    }

    private static JsonArray storedComments(JsonObject row) {
        var entry = row.get(COMMENTS);
        if (entry == null) return new JsonArray();
        VocIntake.require(entry.isJsonArray(), "저장된 댓글 배열이 올바르지 않습니다");
        return entry.getAsJsonArray();
    }

    private static String uuid(JsonObject object, String key) {
        String id = VocIntake.string(object, key);
        VocIntake.require(UUID.fromString(id).toString().equals(id), "문의 또는 댓글 식별자 형식을 확인해 주세요");
        return id;
    }

    private static String optionalTarget(JsonObject object, String key) {
        var value = object.get(key);
        if (value == null) return "";
        VocIntake.require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(), "댓글 대상은 문자열이어야 합니다");
        String target = value.getAsString();
        VocIntake.require(target.length() <= 16000, "댓글 대상 문자열이 너무 깁니다");
        return target.strip();
    }
}
