import com.google.gson.*;
import java.lang.reflect.InvocationTargetException;

/** Synthetic, memory-only input: not raw discovery rows or real employee grants. */
public final class RelatedInquiryLookupTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        if (args.length > 1 || (args.length == 1 && !java.util.Set.of("core", "malformed", "duplicates").contains(args[0]))) {
            throw new IllegalArgumentException("test group must be core, malformed, or duplicates");
        }
        if (args.length == 0 || args[0].equals("core")) {
            sameOrderKeepsSeparateDetails();
            missingOrInvalidOrderIsNotGrouped();
            projectionIsMinimalAndDetached();
        }
        if (args.length == 0 || args[0].equals("malformed")) malformedRowsAreRejected();
        if (args.length == 0 || args[0].equals("duplicates")) conflictingInquiryBodiesAreRejected();
        System.out.println("RESULT passed=" + passed + " failed=0");
    }

    private static void sameOrderKeepsSeparateDetails() throws Exception {
        JsonArray visible = new JsonArray();
        JsonObject closed = row("case-one", "inquiry-one", "ORDER-TEST-001", "주문 표시 문의", "CLOSED");
        closed.addProperty("type", "ORDER");
        JsonObject waiting = row("case-two", "inquiry-two", "ORDER-TEST-001", "결제 금액 문의", "WAITING_FOR_HUMAN");
        waiting.addProperty("type", "PAYMENT");
        waiting.add("reported_at", JsonNull.INSTANCE);
        visible.add(closed);
        visible.add(row("case-other", "inquiry-other", "ORDER-TEST-002", "다른 주문 문의", "IN_PROGRESS"));
        visible.add(waiting);
        JsonObject result = select(visible, "ORDER-TEST-001");
        check(result.get("query_status").getAsString().equals("VALID"), "정상 조회 상태");
        check(result.get("order_id").getAsString().equals("ORDER-TEST-001"), "정확한 주문번호");
        check(!result.get("current_external_verified").getAsBoolean(), "현재 외부 검증을 주장하지 않음");
        JsonArray matches = result.getAsJsonArray("inquiries");
        check(matches.size() == 2, "상태·유형과 무관하게 같은 주문 두 문의만 선택");
        check(matches.get(0).getAsJsonObject().get("case_identity").getAsString().equals("case-one"), "종료 문의 상세 identity 보존");
        check(matches.get(1).getAsJsonObject().get("inquiry_id").getAsString().equals("inquiry-two"), "사람 대기 문의 개별 문의번호 보존");
        check(matches.get(1).getAsJsonObject().get("case_identity").getAsString().equals("case-two"), "사람 대기 문의 상세 identity 보존");
        check(matches.get(1).getAsJsonObject().get("reported_at").isJsonNull(), "없는 시각을 만들지 않음");
        pass("sameOrderKeepsSeparateDetails");
    }

    private static void missingOrInvalidOrderIsNotGrouped() throws Exception {
        JsonArray visible = new JsonArray();
        JsonObject missing = row("case-no-order", "inquiry-no-order", null, "주문 단서 없는 문의", "OPEN");
        visible.add(missing);
        visible.add(row("case-one", "inquiry-one", "ORDER-TEST-001", "주문 문의", "CLOSED"));
        for (String invalid : new String[]{null, "", " ORDER-TEST-001", "ORDER-TEST-001 ",
                "ORDER-TEST-001,ORDER-TEST-002", "ORDER-TEST-*", "../ORDER-TEST-001", "X".repeat(101)}) {
            JsonObject result;
            try {
                result = select(visible, invalid);
            } catch (Exception failure) {
                throw new AssertionError("주문 단서 없음·잘못된 주문은 예외 대신 INVALID_NOT_GROUPED로 반환해야 함", failure);
            }
            check(result.get("query_status").getAsString().equals("INVALID_NOT_GROUPED"), "없거나 잘못된 주문은 묶지 않음");
            check(result.getAsJsonArray("inquiries").isEmpty(), "잘못된 주문으로 대체 조회하지 않음");
            check(!result.get("current_external_verified").getAsBoolean(), "잘못된 주문도 외부 확인 아님");
        }
        JsonObject empty = select(visible, "ORDER-TEST-00");
        check(empty.get("query_status").getAsString().equals("VALID"), "형식상 정상인 빈 검색은 VALID");
        check(empty.getAsJsonArray("inquiries").isEmpty(), "부분일치하지 않음");
        check(select(visible, "order-test-001").getAsJsonArray("inquiries").isEmpty(), "대소문자 정규화하지 않음");
        check(select(new JsonArray(), "ORDER-TEST-001").getAsJsonArray("inquiries").isEmpty(), "빈 허용 목록 정상 처리");
        pass("missingOrInvalidOrderIsNotGrouped");
    }

    private static void projectionIsMinimalAndDetached() throws Exception {
        JsonArray visible = new JsonArray();
        JsonObject row = row("case-one", "inquiry-one", "ORDER-TEST-001", "허용된 제목", "OPEN");
        row.addProperty("description", "HIDDEN_ORIGINAL");
        row.addProperty("local_path", "/HIDDEN_LOCAL_PATH");
        row.addProperty("token", "HIDDEN_TOKEN");
        JsonObject other = new JsonObject();
        other.addProperty("order_id", "HIDDEN_OTHER_ORDER");
        row.add("other_order", other);
        row.addProperty("detail_available", false);
        visible.add(row);
        JsonArray before = visible.deepCopy();
        JsonObject result = select(visible, "ORDER-TEST-001");
        check(visible.equals(before), "선택으로 입력 배열/행을 변경하지 않음");
        check(result.keySet().equals(java.util.Set.of("order_id", "query_status", "inquiries", "current_external_verified")), "응답 최소 계약");
        JsonObject selected = result.getAsJsonArray("inquiries").get(0).getAsJsonObject();
        check(selected.keySet().equals(java.util.Set.of("case_identity", "inquiry_id", "order_id", "subject", "status", "reported_at", "detail_available")), "행 최소 필드 투영");
        check(!result.toString().contains("HIDDEN_"), "원문·경로·토큰·다른 주문 비노출");
        check(!selected.get("detail_available").getAsBoolean(), "상세 가능 여부를 확대하지 않음");
        selected.addProperty("subject", "결과 수정");
        result.getAsJsonArray("inquiries").add(new JsonObject());
        check(visible.equals(before), "결과 수정도 입력에 영향 없음");
        row.addProperty("status", "INPUT_CHANGED");
        check(selected.get("status").getAsString().equals("OPEN"), "입력 수정도 기존 결과에 영향 없음");
        pass("projectionIsMinimalAndDetached");
    }

    private static void malformedRowsAreRejected() throws Exception {
        JsonObject good = row("case-one", "inquiry-one", "ORDER-TEST-001", "주문 문의", "OPEN");
        JsonObject bad = good.deepCopy();
        bad.addProperty("detail_available", "true");
        rejected(array(bad), "ORDER-TEST-001", "boolean 문자열 강제변환 거부");
        for (String field : good.keySet()) {
            bad = good.deepCopy();
            bad.remove(field);
            rejected(array(bad), "ORDER-TEST-001", "필수 필드 누락 거부: " + field);
            bad = good.deepCopy();
            bad.add(field, new JsonObject());
            rejected(array(bad), "ORDER-TEST-001", "객체 필드 거부: " + field);
        }
        for (String field : new String[]{"case_identity", "inquiry_id", "subject", "status"}) {
            bad = good.deepCopy();
            bad.addProperty(field, 1);
            rejected(array(bad), "ORDER-TEST-001", "숫자 문자열 강제변환 거부: " + field);
            bad.addProperty(field, " ");
            rejected(array(bad), "ORDER-TEST-001", "빈 문자열 거부: " + field);
            bad.add(field, JsonNull.INSTANCE);
            rejected(array(bad), "ORDER-TEST-001", "필수 문자열 null 거부: " + field);
        }
        bad = good.deepCopy();
        bad.addProperty("order_id", "ORDER-TEST-001,ORDER-TEST-002");
        rejected(array(bad), "ORDER-TEST-001", "부적합 행 주문번호 거부");
        bad = good.deepCopy();
        bad.addProperty("reported_at", "not-a-time");
        rejected(array(bad), "ORDER-TEST-001", "잘못된 시각 거부");
        rejected(null, "ORDER-TEST-001", "배열 없음 거부");
        rejected(array(JsonNull.INSTANCE), "ORDER-TEST-001", "null 행 거부");
        rejected(array(new JsonPrimitive(1)), "ORDER-TEST-001", "숫자 행 거부");
        bad = good.deepCopy();
        bad.addProperty("order_id", "ORDER-TEST-002");
        bad.addProperty("detail_available", 1);
        rejected(array(good, bad), "ORDER-TEST-001", "다른 주문의 잘못된 행도 무시하지 않음");
        rejected(array(bad), null, "잘못된 검색도 손상 입력을 성공으로 감추지 않음");
        pass("malformedRowsAreRejected");
    }

    private static void conflictingInquiryBodiesAreRejected() throws Exception {
        JsonObject first = row("case-one", "inquiry-one", "ORDER-TEST-001", "주문 문의", "OPEN");
        for (String field : new String[]{"case_identity", "order_id", "subject", "status", "reported_at", "detail_available"}) {
            JsonObject conflict = first.deepCopy();
            switch (field) {
                case "order_id" -> conflict.addProperty(field, "ORDER-TEST-002");
                case "reported_at" -> conflict.addProperty(field, "2026-11-24T00:00:01Z");
                case "detail_available" -> conflict.addProperty(field, false);
                default -> conflict.addProperty(field, "DIFFERENT_VALUE");
            }
            JsonArray rows = array(first, conflict);
            JsonArray before = rows.deepCopy();
            rejected(rows, "ORDER-TEST-001", "중복 문의번호 본체 충돌 거부: " + field);
            check(rows.equals(before), "충돌 거부에서 원본 보존");
        }
        JsonObject same = first.deepCopy();
        same.addProperty("hidden_extra", "IGNORED_NOT_PROJECTED");
        JsonObject result = select(array(first, same), "ORDER-TEST-001");
        check(result.getAsJsonArray("inquiries").size() == 1, "완전히 같은 최소 행 재전달은 첫 순서로 한 문의 유지");
        pass("conflictingInquiryBodiesAreRejected");
    }

    private static JsonArray array(JsonElement... values) {
        JsonArray rows = new JsonArray();
        for (JsonElement value : values) rows.add(value);
        return rows;
    }

    private static void rejected(JsonArray rows, String order, String message) throws Exception {
        try {
            select(rows, order);
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage() != null && expected.getMessage().startsWith("RELATED_INQUIRY_INPUT_REJECTED:"), "명확하고 원문을 포함하지 않는 입력 거부");
            return;
        }
        throw new AssertionError(message);
    }

    // Reflection allows the initial missing-service RED to be an assertion, not a compile error.
    private static JsonObject select(JsonArray rows, String order) throws Exception {
        try {
            return (JsonObject) Class.forName("RelatedInquiryLookup")
                    .getDeclaredMethod("select", JsonArray.class, String.class).invoke(null, rows, order);
        } catch (ClassNotFoundException missing) {
            throw new AssertionError("관련 문의 조회 서비스가 아직 없습니다", missing);
        } catch (InvocationTargetException wrapped) {
            if (wrapped.getCause() instanceof Exception cause) throw cause;
            if (wrapped.getCause() instanceof Error cause) throw cause;
            throw wrapped;
        }
    }

    private static JsonObject row(String identity, String id, String order, String subject, String status) {
        JsonObject row = new JsonObject();
        row.addProperty("case_identity", identity);
        row.addProperty("inquiry_id", id);
        row.addProperty("order_id", order);
        row.addProperty("subject", subject);
        row.addProperty("status", status);
        row.addProperty("reported_at", "2026-11-24T00:00:00Z");
        row.addProperty("detail_available", true);
        return row;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void pass(String name) {
        passed++;
        System.out.println("PASS " + name);
    }
}
