import com.google.gson.*;
import java.util.*;

/** Customer requests and material reported claims are held separately from server-confirmed findings. */
final class ResolutionCompletion {
    enum Need {
        ORDER_RECORD("이 문의에 연결된 주문의 존재·상태"), ORDER_VISIBILITY("고객 앱 주문 내역의 실제 표시"), ORDER_ERROR_CAUSE("주문 저장·표시 오류의 원인"),
        CHECKOUT_AUTHENTICATION("결제 시도의 본인 인증 결과"), CARD_AUTHORIZATION("결제 시도의 카드 승인 여부"),
        PAYMENT_CAPTURE("특정 시도의 매입 여부"), PAYMENT_NOTICE_LINK("고객이 실제 받은 승인 알림과 조회 거래의 연결"),
        CHECKOUT_ORDER_LINK("해당 결제 시도에 연결된 주문"), REFUND_BREAKDOWN("반품 정산과 실제 환불액 대조"),
        PAYMENT_RECONCILIATION("동일 주문의 주문 금액과 결제 원본 금액 대조"),
        PICKUP_STOCK("해당 주문의 확보·재고"), PICKUP_READY("매장이 확인한 실제 수령 가능 시각"),
        SHIPMENT_STATUS("배송사의 현재 진행 상태"), SHIPMENT_LOCATION("배송사의 현재 위치 또는 확인된 도착 시각"),
        PRODUCT_WEIGHT("선택 옵션의 공식 무게와 측정 단위 기준"), PRODUCT_MATERIAL("선택 옵션 소재와 적용 부위"),
        PRODUCT_DIMENSIONS("선택 옵션 치수와 측정 대상"), PRODUCT_CAPACITY("선택 옵션 용량과 그 기준"),
        PRODUCT_CARE("선택 옵션 관리 방법과 적용 기준"),
        RETURN_POLICY("일반 반품·교환 규정"), PAYMENT_GUIDANCE("일반 결제 규정 안내"),
        PRODUCT_DEFECT("받은 상품의 파손·누락·봉제 등 실물 품질 확인"),
        OTHER("연결된 원본에서 확인해야 할 다른 요청 또는 주장"), CONTEXT("인사·배경 등 별도 사실 확인을 요구하지 않는 문구");

        final String label;
        Need(String label) { this.label = label; }
    }

    private ResolutionCompletion() {}

    static List<String> spans(String original) {
        return Arrays.stream(ResolutionAgent.withoutCardLikeData(original).split("(?<=[.!?。？！])\\s+|\\R+"))
            .map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    static void addScope(JsonObject input, JsonObject row) {
        JsonObject capabilities = new JsonObject();
        for (Need need : Need.values()) capabilities.addProperty(need.name(), need.label);
        input.add("scope_types", capabilities);
        if (row.has("customer_scope")) {
            input.add("customer_scope", row.get("customer_scope"));
        } else {
            JsonArray segments = new JsonArray();
            List<String> spans = spans(VocIntake.string(row,"body"));
            for (int i = 0; i < spans.size(); i++)
                segments.add(ResolutionWorkflow.json("segment", "S"+(i+1), "text", spans.get(i)));
            input.add("scope_segments", segments);
        }
    }

    static void accept(JsonObject row, JsonElement candidate) {
        VocIntake.require(candidate != null && candidate.isJsonArray(), "문의 확인 범위 필요");
        List<String> spans = spans(VocIntake.string(row,"body"));
        JsonArray scope = candidate.getAsJsonArray();
        VocIntake.require(!scope.isEmpty() && scope.size() <= 24, "문의 확인 항목 한도");
        var mapped = new HashSet<Integer>();
        var items = new HashSet<String>();
        JsonArray stored = new JsonArray();
        for (JsonElement raw : scope) {
            JsonObject item = VocIntake.object(raw);
            VocIntake.fields(item,"segment","quote","need","role");
            String segment = VocIntake.string(item,"segment");
            VocIntake.require(segment.matches("S[1-9][0-9]{0,3}"),"원문 구간 ID 필요");
            int number = Integer.parseInt(segment.substring(1));
            VocIntake.require(number <= spans.size(),"존재하는 원문 구간 필요");
            String quote = VocIntake.string(item,"quote");
            VocIntake.require(quote.length() <= 260 && spans.get(number-1).contains(quote),"원문과 일치하는 문의 근거 필요");
            Need need = Need.valueOf(VocIntake.string(item,"need"));
            String role = VocIntake.string(item,"role");
            VocIntake.require(need == Need.CONTEXT ? role.equals("BACKGROUND") : Set.of("REQUEST","CLAIM").contains(role),
                "문의 요청·주장과 단순 맥락을 구분해야 합니다");
            VocIntake.require(items.add(segment + ":" + need + ":" + quote),"같은 확인 항목 중복");
            mapped.add(number);
            JsonObject copy = item.deepCopy();
            copy.addProperty("id", "Q" + (stored.size()+1));
            stored.add(copy);
        }
        VocIntake.require(mapped.size() == spans.size() && stored.asList().stream().anyMatch(i -> !VocIntake.string(i.getAsJsonObject(),"need").equals("CONTEXT")),
            "모든 원문 구간을 검토하고 실제 확인 항목을 남겨야 합니다");
        row.add("customer_scope", stored);
    }

    static JsonArray compare(JsonObject row, Map<Need,List<String>> evidence) {
        JsonArray result = new JsonArray();
        if (!row.has("customer_scope")) return result;
        for (JsonElement raw : row.getAsJsonArray("customer_scope")) {
            JsonObject item = raw.getAsJsonObject().deepCopy();
            Need need = Need.valueOf(VocIntake.string(item,"need"));
            if (need == Need.CONTEXT) continue;
            List<String> observations = evidence.getOrDefault(need,List.of());
            item.addProperty("status",observations.isEmpty() ? "UNCONFIRMED" : "CONFIRMED");
            item.add("evidence",VocIntake.JSON.toJsonTree(observations));
            result.add(item);
        }
        return result;
    }

    static boolean complete(JsonObject row) {
        return row.has("completion_check") && !row.getAsJsonArray("completion_check").isEmpty()
            && row.getAsJsonArray("completion_check").asList().stream()
                .allMatch(part -> VocIntake.string(part.getAsJsonObject(),"status").equals("CONFIRMED"));
    }

    static boolean onlyStorePending(JsonObject row) {
        if (!row.has("completion_check") || row.getAsJsonArray("completion_check").isEmpty()) return false;
        return row.getAsJsonArray("completion_check").asList().stream().map(JsonElement::getAsJsonObject)
            .filter(item -> VocIntake.string(item,"status").equals("UNCONFIRMED"))
            .allMatch(item -> Set.of("PICKUP_READY","PICKUP_STOCK").contains(VocIntake.string(item,"need")));
    }

    static void confirmStore(JsonArray comparison) {
        for (JsonElement raw : comparison) {
            JsonObject item = raw.getAsJsonObject();
            if (!Set.of("PICKUP_READY","PICKUP_STOCK").contains(VocIntake.string(item,"need"))) continue;
            item.addProperty("status","CONFIRMED");
            item.add("evidence",VocIntake.JSON.toJsonTree(List.of("STORE_REPORT")));
        }
    }
}
