import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Synthetic staff directory and per-case collaboration visibility. */
final class CaseStaffAccess {
    static final String PAYMENT_REVIEW = "PAYMENT_REVIEW";
    private static final int MAX_ROSTER_BYTES = 131072;

    enum Role {
        STAFF("담당자"), TEAM_LEAD("팀장"), ADMIN("전체 관리자");
        final String label;
        Role(String value) {label=value;}
    }

    record Member(String account, String team, String displayName, Set<String> permissions, Role role) {
        Member { permissions = Set.copyOf(permissions); }
        boolean administrator() {return role==Role.ADMIN;}
        boolean manages(JsonObject row) {return administrator() || role==Role.TEAM_LEAD && team.equals(text(row,"owner"));}
    }

    static Map<String, Member> load(Path root) throws Exception {
        Path file = root.toAbsolutePath().normalize().resolve("collaboration-staff.json");
        VocInboxRunner.noLinks(file);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return Map.of();
        VocIntake.require(Files.isRegularFile(file, NOFOLLOW_LINKS), "가상 직원 명부는 일반 파일이어야 합니다");
        JsonObject roster;
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_ROSTER_BYTES + 1);
            VocIntake.require(bytes.length <= MAX_ROSTER_BYTES, "가상 직원 명부 크기 한도 초과");
            roster = VocIntake.parseObject(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
        }
        VocIntake.fields(roster, "synthetic", "staff");
        VocIntake.require(new JsonPrimitive(true).equals(roster.get("synthetic")) && roster.get("staff").isJsonArray(),
            "가상 직원 명부와 직원 배열이 필요합니다");

        var members = new HashMap<String, Member>();
        for (JsonElement raw : roster.getAsJsonArray("staff")) {
            JsonObject entry = VocIntake.object(raw);
            if(entry.has("role"))VocIntake.fields(entry,"account","team","display_name","permissions","role");
            else VocIntake.fields(entry, "account", "team", "display_name", "permissions");
            String account = VocIntake.string(entry, "account");
            String team = VocIntake.string(entry, "team");
            String displayName = VocIntake.string(entry, "display_name");
            VocIntake.require(account.matches("staff-[a-z0-9-]{2,36}"), "가상 직원 계정 형식 확인 필요");
            Role role=entry.has("role")?Role.valueOf(VocIntake.string(entry,"role")):Role.STAFF;
            VocIntake.require(role==Role.ADMIN ? team.equals("운영 관리자") :
                Arrays.stream(ResolutionAgent.Team.values()).anyMatch(allowed -> allowed.label.equals(team)),
                "등록 가능한 담당 팀이 필요합니다");
            VocIntake.require(entry.get("permissions").isJsonArray(), "직원 권한 배열이 필요합니다");
            var permissions = new HashSet<String>();
            for (JsonElement permission : entry.getAsJsonArray("permissions")) {
                String name = VocIntake.text(permission);
                VocIntake.require(PAYMENT_REVIEW.equals(name) && ResolutionAgent.Team.PAYMENT.label.equals(team),
                    "담당 팀에 허용된 직원 권한이 필요합니다");
                VocIntake.require(permissions.add(name), "중복 직원 권한");
            }
            VocIntake.require(members.putIfAbsent(account, new Member(account, team, displayName, permissions,role)) == null,
                "중복 가상 직원 계정");
        }
        return Map.copyOf(members);
    }

    static boolean participant(JsonObject row, Member member) {
        if (member == null) return false;
        if (member.administrator()) return true;
        if (member.team().equals(text(row, "owner"))) return true;

        JsonElement comments = row.get("collaboration_comments");
        if (comments instanceof JsonArray entries) {
            for (JsonElement raw : entries) {
                if (raw instanceof JsonObject comment && (member.account().equals(text(comment, "target_account")) ||
                    member.team().equals(text(comment, "target_team")))) return true;
            }
        }
        return pendingRecipient(row, member);
    }

    private static boolean pendingRecipient(JsonObject row, Member member) {
        if (!(row.get("collaboration_transfer") instanceof JsonObject transfer) ||
            !"PENDING".equals(text(transfer, "status")) || !member.account().equals(text(transfer, "to_account")) ||
            !member.team().equals(text(transfer, "to_team"))) return false;
        String caseId = text(row, "id");
        String ownerTeam = text(row, "owner");
        if (caseId.isEmpty() || !caseId.equals(text(transfer, "case_identity")) ||
            ownerTeam.isEmpty() || !ownerTeam.equals(text(transfer, "from_team")) ||
            !text(row, "owner_account").equals(text(transfer, "from_owner_account"))) return false;
        try {
            return Instant.now().isBefore(Instant.parse(text(transfer, "due_at")));
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }

    static JsonArray mentionTargets(JsonObject row, Map<String, Member> members) {
        String owner = text(row, "owner_account");
        String author = text(row, "author_account");
        String customer = text(row, "customer");
        boolean paymentReview = "WAITING_APPROVAL".equals(text(row, "status"));
        var result = new JsonArray();
        for (Member member : members.values().stream().sorted(Comparator.comparing(Member::account)).toList()) {
            String account = member.account();
            if (member.administrator() || account.equals(owner) || account.equals(author) || account.equals(customer) ||
                (paymentReview && !member.permissions().contains(PAYMENT_REVIEW))) continue;
            var target = new JsonObject();
            target.addProperty("account", account);
            target.addProperty("team", member.team());
            target.addProperty("display_name", member.displayName());
            if(member.permissions().contains(PAYMENT_REVIEW))target.addProperty("payment_review", true);
            result.add(target);
        }
        return result;
    }

    private static String text(JsonObject object, String key) {
        return object.get(key) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : "";
    }
}
