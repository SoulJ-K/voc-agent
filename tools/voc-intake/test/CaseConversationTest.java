import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CaseConversationTest {
    private static final String CASE = "d4b48290-2ec3-4651-bc0b-9125317a53c0";
    private static final String FIRST = "9ef483dd-8d3a-48c5-aa7f-e99a5cdb1652";
    private static final String SECOND = "71300d01-ee54-433f-91a3-db67f3ce638f";
    private static final String THIRD = "c8f79e1f-1187-47f0-8802-70c7cc719bb1";
    private static final String FRESH = "bf346d85-7622-4591-a795-8fb304073930";
    private static final String ORDER = "ORDER-TEST-001";
    private static final String PAYMENT = "PAYMENT-TEST-001";

    private static JsonObject payload(String id, String body) {
        JsonObject payload = new JsonObject();
        payload.addProperty("case_identity", CASE);
        payload.addProperty("id", id);
        payload.addProperty("body", body);
        return payload;
    }

    private static JsonObject orderPost(JsonObject row, JsonObject payload) {
        return CaseConversation.post(row, ORDER, "주문팀", "주문 담당자", payload);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void rejected(JsonObject row, Runnable attempt) {
        JsonObject before = row.deepCopy();
        try {
            attempt.run();
            throw new AssertionError("잘못된 댓글 입력이 허용됐습니다");
        } catch (IllegalArgumentException expected) {
            check(row.equals(before), "거부된 댓글이 문의 기록을 변경했습니다");
        }
    }

    public static void main(String[] args) {
        JsonObject row = new JsonObject();
        row.addProperty("id", CASE);
        row.addProperty("owner", "주문팀");
        row.addProperty("owner_account", ORDER);
        row.addProperty("auto_intake", true);
        row.addProperty("status", "WAITING_TEAM");
        var original = row.deepCopy();
        var empty = CaseConversation.comments(row);
        empty.add("새 배열만 수정");
        check(CaseConversation.comments(row).isEmpty() && row.equals(original), "기존 문의의 댓글은 빈 배열이며 읽기만으로 바뀌지 않아야 합니다");

        var ask = payload(FIRST, "  결제 상태를 확인해 주세요.  ");
        ask.addProperty("target_team", "결제팀");
        ask.addProperty("target_account", "");
        var first = orderPost(row, ask);
        check(first.keySet().equals(Set.of("id", "body", "account", "team", "author", "at", "target_team", "target_account")),
            "댓글 필드 모양이 계약과 다릅니다");
        check(first.get("id").getAsString().equals(FIRST) && first.get("body").getAsString().equals("결제 상태를 확인해 주세요.") &&
            first.get("account").getAsString().equals(ORDER) && first.get("team").getAsString().equals("주문팀") &&
            first.get("author").getAsString().equals("주문 담당자") && first.get("target_team").getAsString().equals("결제팀") &&
            first.get("target_account").getAsString().isEmpty(), "서버가 받은 작성자 정보와 팀 대상이 기록되어야 합니다");
        Instant.parse(first.get("at").getAsString());

        var same = ask.deepCopy();
        same.remove("target_account");
        same.addProperty("body", "결제 상태를 확인해 주세요.");
        var beforeRetry = row.deepCopy();
        check(orderPost(row, same).equals(first) && row.equals(beforeRetry), "같은 요청의 재시도는 원래 기록을 반환해야 합니다");
        rejected(row, () -> CaseConversation.post(row, PAYMENT, "결제팀", "결제 담당자", same));
        var conflict = same.deepCopy();
        conflict.addProperty("body", "다른 본문");
        rejected(row, () -> orderPost(row, conflict));
        var otherTarget = same.deepCopy();
        otherTarget.remove("target_team");
        otherTarget.addProperty("target_account", PAYMENT);
        rejected(row, () -> orderPost(row, otherTarget));

        var reply = payload(SECOND, "승인 내역을 확인했습니다.");
        reply.addProperty("target_account", ORDER);
        var second = CaseConversation.post(row, PAYMENT, "결제팀", "결제 담당자", reply);
        check(second.get("account").getAsString().equals(PAYMENT) && second.get("target_account").getAsString().equals(ORDER) &&
            second.get("target_team").getAsString().isEmpty(), "다른 계정의 개인 대상 답변이 같은 문의에 쌓여야 합니다");
        var third = orderPost(row, payload(THIRD, "확인했습니다. 고맙습니다."));
        var untargetedRetry = payload(THIRD, "확인했습니다. 고맙습니다.");
        untargetedRetry.addProperty("target_team", "");
        untargetedRetry.addProperty("target_account", "");
        check(orderPost(row, untargetedRetry).equals(third), "빈 선택값은 대상을 생략한 것과 같아야 합니다");
        var expected = new JsonArray();
        for (var comment : List.of(first, second, third)) expected.add(comment.deepCopy());
        check(CaseConversation.comments(row).equals(expected) && third.get("target_team").getAsString().isEmpty() &&
            third.get("target_account").getAsString().isEmpty(), "같은 문의에서 대상 없는 후속 댓글까지 순서대로 읽을 수 있어야 합니다");
        var copy = CaseConversation.comments(row);
        copy.get(0).getAsJsonObject().addProperty("body", "복사본 수정");
        copy.remove(1);
        first.addProperty("body", "반환값 수정");
        check(CaseConversation.comments(row).equals(expected), "반환값을 수정해도 저장 댓글이 바뀌지 않아야 합니다");

        for (var field : List.of(
            Map.entry("case_identity", JsonNull.INSTANCE),
            Map.entry("case_identity", new JsonPrimitive("1-1-1-1-1")),
            Map.entry("case_identity", new JsonPrimitive(SECOND)),
            Map.entry("id", new JsonPrimitive(true)),
            Map.entry("id", new JsonPrimitive("1-1-1-1-1")),
            Map.entry("id", new JsonPrimitive(FRESH.toUpperCase(Locale.ROOT))),
            Map.entry("body", new JsonPrimitive(42)),
            Map.entry("body", new JsonPrimitive("  ")),
            Map.entry("target_team", new JsonArray()),
            Map.entry("target_account", JsonNull.INSTANCE),
            Map.entry("account", new JsonPrimitive("다른 계정")),
            Map.entry("team", new JsonPrimitive("다른 팀")),
            Map.entry("author", new JsonPrimitive("다른 작성자")),
            Map.entry("at", new JsonPrimitive("2000-01-01")))) {
            var bad = payload(FRESH, "새 댓글");
            bad.add(field.getKey(), field.getValue());
            rejected(row, () -> orderPost(row, bad));
        }
        var twoTargets = payload(FRESH, "새 댓글");
        twoTargets.addProperty("target_team", "결제팀");
        twoTargets.addProperty("target_account", PAYMENT);
        rejected(row, () -> orderPost(row, twoTargets));
        for (String field : List.of("case_identity", "id", "body")) {
            var missing = payload(FRESH, "새 댓글");
            missing.remove(field);
            rejected(row, () -> orderPost(row, missing));
        }
        rejected(row, () -> orderPost(row, payload(FRESH, "가".repeat(2001))));
        rejected(row, () -> orderPost(row, null));
        var badRow = original.deepCopy();
        badRow.add("id", JsonNull.INSTANCE);
        rejected(badRow, () -> orderPost(badRow, ask));
        var damagedComments = original.deepCopy();
        damagedComments.addProperty("collaboration_comments", "손상된 저장값");
        rejected(damagedComments, () -> orderPost(damagedComments, ask));
        row.remove("collaboration_comments");
        check(row.equals(original), "댓글 작성은 문의 담당과 처리 상태를 바꾸지 않아야 합니다");
        System.out.println("PASS 기존 무댓글 문의, 팀·개인·공유 댓글, 다중 계정 후속 대화, 동일 재시도, 충돌, 입력 오류, 복사 반환, 문의 상태 보존");
    }
}
