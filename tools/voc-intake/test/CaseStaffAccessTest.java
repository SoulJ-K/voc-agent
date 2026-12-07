import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

final class CaseStaffAccessTest {
    private static final String ROSTER = "collaboration-staff.json";
    private static final String VALID = """
        {"synthetic":true,"staff":[
          {"account":"staff-payment-owner","team":"결제팀","display_name":"결제 담당","permissions":[]},
          {"account":"staff-payment-expert","team":"결제팀","display_name":"결제 권한자","permissions":["PAYMENT_REVIEW"]},
          {"account":"staff-shipping","team":"배송팀","display_name":"배송 담당","permissions":[]},
          {"account":"staff-shipping-peer","team":"배송팀","display_name":"배송 동료","permissions":[]}
        ]}
        """;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of(args[0]), "case-staff-access-");
        check(CaseStaffAccess.load(root).isEmpty(), "optional roster");
        Path file = root.resolve(ROSTER);
        Files.writeString(file, "{\"synthetic\":true,\"staff\":[]}");
        check(CaseStaffAccess.load(root).isEmpty(), "empty synthetic directory");
        Files.writeString(file, VALID);
        var members = CaseStaffAccess.load(root);
        check(members.size() == 4 && members.get("staff-payment-owner").permissions().isEmpty(), "accepted empty permissions");
        check(members.get("staff-payment-expert").permissions().equals(Set.of("PAYMENT_REVIEW")), "registered payment permission");
        for (String invalid : new String[] {
            VALID.replace("true", "false"), VALID.replace("true", "\"true\""),
            VALID.replace("staff-shipping-peer", "staff-shipping"), VALID.replace("staff-shipping", "customer-shipping"),
            VALID.replace("배송팀", "외부팀"), VALID.replace("결제팀", "배송팀"),
            VALID.replace("\"PAYMENT_REVIEW\"", "\"SEND_MESSAGE\""),
            VALID.replace("\"PAYMENT_REVIEW\"", "\"PAYMENT_REVIEW\",\"PAYMENT_REVIEW\""),
            VALID.replace("[]", "null"), VALID.replace("\"synthetic\":true", "\"synthetic\":true,\"synthetic\":true"),
            VALID.replace("\"display_name\":", "\"password\":")
        }) {
            Files.writeString(file, invalid);
            rejected(root);
        }
        Files.writeString(file, VALID);
        Path alias = Files.createSymbolicLink(root.resolve("alias"), root);
        rejected(alias);
        Path second = Files.createDirectory(root.resolve("second"));
        Files.createSymbolicLink(second.resolve(ROSTER), second.resolve("missing"));
        rejected(second);
        Path third = Files.createDirectory(root.resolve("third"));
        Files.createSymbolicLink(third.resolve(ROSTER), file);
        rejected(third);
        Path fourth = Files.createDirectory(root.resolve("fourth"));
        Files.createDirectory(fourth.resolve(ROSTER));
        rejected(fourth);
        System.out.println("PASS strict synthetic roster and linked paths");

        var row = json("""
            {"id":"case-one","owner":"결제팀","owner_account":"staff-payment-owner","customer":"customer-01"}
            """);
        check(in(row, members, "staff-payment-expert") && !in(row, members, "staff-shipping"), "owner team can read after individual assignment");
        row.add("collaboration_comments", json("""
            {"items":[{"target_account":"staff-shipping","target_team":""},{"target_team":true},null]}
            """).get("items"));
        check(in(row, members, "staff-shipping") && !in(row, members, "staff-shipping-peer"), "individual tag does not include peers");
        row.getAsJsonArray("collaboration_comments").add(json("{\"target_team\":\"배송팀\",\"target_account\":\"\"}"));
        check(in(row, members, "staff-shipping-peer"), "team tag includes team");
        row.remove("collaboration_comments");
        var transfer = json("""
            {"case_identity":"case-one","status":"PENDING","to_account":"staff-shipping","to_team":"배송팀",
            "from_team":"결제팀","from_owner_account":"staff-payment-owner"}
            """);
        transfer.addProperty("due_at", Instant.now().plusSeconds(120).toString());
        row.add("collaboration_transfer", transfer);
        check(in(row, members, "staff-shipping") && !in(row, members, "staff-shipping-peer"), "pending transfer only grants designated account");
        transfer.addProperty("case_identity", "case-two");
        check(!in(row, members, "staff-shipping"), "unrelated transfer cannot grant access");
        transfer.addProperty("case_identity", "case-one");
        row.addProperty("owner_account", "staff-payment-expert");
        check(!in(row, members, "staff-shipping"), "stale transfer from a previous owner cannot grant access");
        row.addProperty("owner_account", "staff-payment-owner");
        transfer.addProperty("status", "DECLINED");
        check(!in(row, members, "staff-shipping"), "closed transfer cannot grant access");
        transfer.addProperty("status", "PENDING");
        transfer.addProperty("due_at", Instant.now().minusSeconds(120).toString());
        check(!in(row, members, "staff-shipping"), "expired transfer cannot grant access");
        System.out.println("PASS case read scope for owner team, tags and pending transfer");

        row.addProperty("customer", "staff-shipping");
        row.addProperty("author_account", "staff-shipping-peer");
        var candidates = CaseStaffAccess.mentionTargets(row, members);
        check(candidates.size() == 1 && VocIntake.string(candidates.get(0).getAsJsonObject(), "account").equals("staff-payment-expert"),
            "customer, case author and already assigned owner excluded");
        row.addProperty("customer", "customer-01");
        row.remove("author_account");
        check(CaseStaffAccess.mentionTargets(row, members).size() == 3, "unrestricted case offers other registered staff");
        row.addProperty("status", "WAITING_APPROVAL");
        row.add("staff_task", json("{\"kind\":\"PAYMENT_APPROVAL\",\"state\":\"PENDING_APPROVAL\",\"permission\":\"PAYMENT_REVIEW\"}"));
        candidates = CaseStaffAccess.mentionTargets(row, members);
        check(candidates.size() == 1, "only permission holders are suggested for payment approval");
        var candidate = candidates.get(0).getAsJsonObject();
        check(candidate.keySet().equals(Set.of("account", "team", "display_name", "payment_review")) &&
            candidate.get("payment_review").getAsBoolean() &&
            VocIntake.string(candidate, "account").equals("staff-payment-expert"), "candidate contains only screen fields and the existing payment badge");
        check(members.get("staff-shipping").permissions().isEmpty(), "participation does not change individual permissions");
        System.out.println("PASS candidate permissions, exclusions and public fields");
    }

    private static boolean in(JsonObject row, Map<String, CaseStaffAccess.Member> members, String account) {
        return CaseStaffAccess.participant(row, members.get(account));
    }

    private static JsonObject json(String value) {
        return VocIntake.parseObject(value);
    }

    private static void rejected(Path root) throws Exception {
        try {
            CaseStaffAccess.load(root);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("invalid roster accepted");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
