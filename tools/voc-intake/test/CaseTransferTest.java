import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;

public final class CaseTransferTest {
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant DUE = START.plusSeconds(300);
    private static final String SENDER = "order-1", RECIPIENT = "payment-1";
    private static final String ORDERS = "주문팀", PAYMENTS = "결제팀";
    private static final String ID = "transfer-1";

    public static void main(String[] args) {
        acceptAndRetry();
        declineAndReplace();
        expireAndReplace();
        rejectMismatches();
        sameTeamThroughSavedRow();
    }

    private static void acceptAndRetry() {
        JsonObject row = row();
        JsonObject original = row.deepCopy();
        JsonObject pending = request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START);
        checkStatus(pending, "PENDING");
        checkOwner(row, ORDERS, null);
        check(original.get("id").equals(pending.get("case_identity")), "같은 자동접수 문의");
        check(pending.equals(request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START.plusSeconds(1))), "요청 재시도");
        rejected(() -> request(row, "another", SENDER, ORDERS, RECIPIENT, PAYMENTS, START));
        pending.addProperty("to_account", "forged");
        CaseTransfer.current(row, START).addProperty("status", "ACCEPTED");
        checkStatus(CaseTransfer.current(row, START), "PENDING");

        JsonObject accepted = decide(row, ID, RECIPIENT, "ACCEPT", DUE.minusNanos(1));
        checkStatus(accepted, "ACCEPTED");
        checkOwner(row, PAYMENTS, RECIPIENT);
        check(SENDER.equals(text(accepted, "from_account")) && ORDERS.equals(text(accepted, "from_team")), "요청원 이력");
        check(DUE.minusNanos(1).toString().equals(text(accepted, "decided_at")), "결정 시각");
        check(RECIPIENT.equals(text(accepted, "decided_by")), "수락자 기록");
        check(accepted.equals(history(row, 0)), "수락과 담당 변경 이력");
        JsonObject settled = row.deepCopy();
        check(accepted.equals(decide(row, ID, RECIPIENT, "ACCEPT", DUE)), "수락 재시도");
        check(accepted.equals(request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, DUE)), "완료된 요청 재시도");
        rejected(() -> decide(row, ID, RECIPIENT, "DECLINE", DUE));
        check(row.equals(settled), "중복 또는 충돌 응답 이후 원본 유지");
        for (String field : new String[]{"auto_intake", "status", "history", "comments", "draft"}) {
            check(original.get(field).equals(row.get(field)), "기존 문의 필드 유지: " + field);
        }
        System.out.println("PASS case-transfer.accept-and-retry");
    }

    private static void declineAndReplace() {
        JsonObject row = row();
        row.addProperty("owner_account", SENDER);
        request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START);
        JsonObject declined = decide(row, ID, RECIPIENT, "DECLINE", START.plusSeconds(1));
        checkStatus(declined, "DECLINED");
        checkOwner(row, ORDERS, SENDER);
        check(SENDER.equals(text(declined, "from_owner_account")), "기존 개인 담당 이력");
        check(declined.equals(history(row, 0)), "거절 기록");

        JsonObject next = request(row, "next", SENDER, ORDERS, RECIPIENT, PAYMENTS, START.plusSeconds(2));
        checkStatus(next, "PENDING");
        JsonObject replacement = row.deepCopy();
        check(declined.equals(decide(row, ID, RECIPIENT, "DECLINE", START.plusSeconds(3))), "이전 거절 재시도");
        check(declined.equals(request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START.plusSeconds(3))), "이전 요청 재시도");
        rejected(() -> decide(row, ID, RECIPIENT, "ACCEPT", START.plusSeconds(3)));
        check(replacement.equals(row), "이전 요청이 새 요청을 변경하지 않음");
        System.out.println("PASS case-transfer.decline-and-replace");
    }

    private static void expireAndReplace() {
        JsonObject row = row();
        check(CaseTransfer.current(row) == null, "기존 행에 이관 없음");
        request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START);
        JsonObject pending = row.deepCopy();
        checkStatus(CaseTransfer.current(row, DUE.minusNanos(1)), "PENDING");
        checkStatus(CaseTransfer.current(row, DUE), "OVERDUE");
        rejected(() -> decide(row, ID, RECIPIENT, "ACCEPT", DUE));
        rejected(() -> decide(row, ID, RECIPIENT, "DECLINE", DUE));
        check(row.equals(pending), "만료 조회 및 늦은 응답에 저장 변경 없음");
        checkOwner(row, ORDERS, null);

        JsonObject next = requestPayload("next", RECIPIENT, DUE.plusSeconds(300));
        checkStatus(CaseTransfer.request(row, SENDER, ORDERS, RECIPIENT, PAYMENTS, next, DUE), "PENDING");
        checkStatus(history(row, 0), "OVERDUE");
        checkOwner(row, ORDERS, null);
        check(row.getAsJsonArray("collaboration_transfer_history").size() == 1, "만료 기록 한 건");
        System.out.println("PASS case-transfer.expire-and-replace");
    }

    private static void rejectMismatches() {
        JsonObject row = row();
        row.addProperty("owner_account", SENDER);
        JsonObject before = row.deepCopy();
        rejected(() -> request(row, ID, SENDER, PAYMENTS, RECIPIENT, PAYMENTS, START));
        rejected(() -> request(row, ID, "order-2", ORDERS, RECIPIENT, PAYMENTS, START));
        rejected(() -> request(row, ID, SENDER, ORDERS, SENDER, ORDERS, START));
        rejected(() -> CaseTransfer.request(row, SENDER, ORDERS, RECIPIENT, PAYMENTS, requestPayload(ID, "other", DUE), START));
        rejected(() -> CaseTransfer.request(row, SENDER, ORDERS, RECIPIENT, PAYMENTS, requestPayload(ID, RECIPIENT, START), START));
        JsonObject wrongCase = requestPayload(ID, RECIPIENT, DUE);
        wrongCase.addProperty("case_identity", "different-case");
        rejected(() -> CaseTransfer.request(row, SENDER, ORDERS, RECIPIENT, PAYMENTS, wrongCase, START));
        JsonObject invalidDeadline = requestPayload(ID, RECIPIENT, DUE);
        invalidDeadline.addProperty("due_at", "2026-12-01");
        rejected(() -> CaseTransfer.request(row, SENDER, ORDERS, RECIPIENT, PAYMENTS, invalidDeadline, START));
        check(before.equals(row), "거절한 요청이 문의를 변경하지 않음");

        request(row, ID, SENDER, ORDERS, RECIPIENT, PAYMENTS, START);
        JsonObject pending = row.deepCopy();
        rejected(() -> request(row, ID, SENDER, ORDERS, "payment-2", PAYMENTS, START));
        rejected(() -> decide(row, "different-transfer", RECIPIENT, "ACCEPT", START));
        rejected(() -> decide(row, ID, "payment-2", "ACCEPT", START));
        rejected(() -> decide(row, ID, RECIPIENT, "APPROVE", START));
        JsonObject wrongDecision = decisionPayload(ID, "ACCEPT");
        wrongDecision.addProperty("case_identity", "different-case");
        rejected(() -> CaseTransfer.decide(row, RECIPIENT, wrongDecision, START));
        check(pending.equals(row), "불일치한 응답이 문의를 변경하지 않음");

        row.addProperty("owner_account", "order-2");
        rejected(() -> decide(row, ID, RECIPIENT, "ACCEPT", START));
        checkOwner(row, ORDERS, "order-2");
        System.out.println("PASS case-transfer.reject-mismatches");
    }

    private static void sameTeamThroughSavedRow() {
        JsonObject original = row();
        String colleague = "order-2";
        JsonObject pending = CaseTransfer.request(original, SENDER, ORDERS, colleague, ORDERS,
            requestPayload(ID, colleague, Instant.now().plusSeconds(300)));
        JsonObject reloaded = JsonParser.parseString(original.toString()).getAsJsonObject();
        check(pending.equals(CaseTransfer.current(reloaded)), "기록을 다시 열어도 이관 요청 유지");
        JsonObject accepted = CaseTransfer.decide(reloaded, colleague, decisionPayload(ID, "ACCEPT"));
        checkStatus(accepted, "ACCEPTED");
        checkOwner(reloaded, ORDERS, colleague);
        accepted.addProperty("status", "DECLINED");
        checkStatus(CaseTransfer.current(reloaded), "ACCEPTED");
        checkStatus(history(reloaded, 0), "ACCEPTED");
        System.out.println("PASS case-transfer.same-team-through-saved-row");
    }

    private static JsonObject row() {
        return JsonParser.parseString("""
            {"id":"case-1","owner":"주문팀","auto_intake":true,"status":"WAITING_HUMAN",
            "history":[{}],"comments":[{"text":"가상 메모"}],"draft":{"body":"가상 초안"}}
            """).getAsJsonObject();
    }

    private static JsonObject request(JsonObject row, String id, String sender, String senderTeam,
            String recipient, String recipientTeam, Instant now) {
        return CaseTransfer.request(row, sender, senderTeam, recipient, recipientTeam,
            requestPayload(id, recipient, DUE), now);
    }

    private static JsonObject requestPayload(String id, String recipient, Instant due) {
        JsonObject payload = new JsonObject();
        payload.addProperty("case_identity", "case-1");
        payload.addProperty("id", id);
        payload.addProperty("to_account", recipient);
        payload.addProperty("due_at", due.toString());
        return payload;
    }

    private static JsonObject decide(JsonObject row, String id, String actor, String decision, Instant now) {
        return CaseTransfer.decide(row, actor, decisionPayload(id, decision), now);
    }

    private static JsonObject decisionPayload(String id, String decision) {
        JsonObject payload = new JsonObject();
        payload.addProperty("case_identity", "case-1");
        payload.addProperty("id", id);
        payload.addProperty("decision", decision);
        return payload;
    }

    private static String text(JsonObject row, String key) { return row.get(key).getAsString(); }

    private static JsonObject history(JsonObject row, int index) {
        return row.getAsJsonArray("collaboration_transfer_history").get(index).getAsJsonObject();
    }

    private static void checkOwner(JsonObject row, String team, String account) {
        check(team.equals(text(row, "owner")), "팀 담당");
        check(account == null ? !row.has("owner_account") : account.equals(text(row, "owner_account")), "개인 담당");
    }

    private static void checkStatus(JsonObject transfer, String status) {
        check(status.equals(text(transfer, "status")), "이관 상태 " + status);
    }

    private static void rejected(Runnable operation) {
        try { operation.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("변경 요청을 거절해야 합니다");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
