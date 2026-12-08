import com.google.gson.*;
import java.time.Instant;
import java.util.List;

/** Synthetic memory-only detector checks: no model, network, journal or runtime access. */
public final class TimesaleDetectorTest {
    private static int passed;
    private static final String NOW="2026-12-07T12:00:00Z";
    private static JsonObject object(String json) { return JsonParser.parseString(json).getAsJsonObject(); }
    private static JsonObject campaign() {
        return object("""
            {"id":"SALE-1207","title":"저녁 타임세일","discount_percent":30,
             "starts_at":"2026-12-07T11:00:00Z","ends_at":"2026-12-07T14:00:00Z",
             "products":[{"id":"P-A","name":"가상 울 재킷","price":40000,"advertised_price":28000},
                         {"id":"P-B","name":"가상 코튼 셔츠","price":30000,"advertised_price":21000}]}
            """);
    }
    private static JsonObject quote(boolean broken) {
        return object("{\"product_id\":\"P-A\",\"original_price\":40000,\"expected_price\":28000,\"checkout_price\":"
            +(broken?40000:28000)+",\"discount_applied\":"+!broken+",\"verified\":true}");
    }
    private static JsonObject inquiry(String text) {
        var row=new JsonObject();row.addProperty("id","VOC-SYN-1");row.addProperty("body",text);
        row.addProperty("received_at",NOW);row.addProperty("campaign_id","SALE-1207");row.addProperty("product_id","P-A");return row;
    }
    private static JsonObject assess(JsonObject inquiry,JsonObject campaign,JsonObject quote) throws Exception {
        return (JsonObject)Class.forName("TimesaleDetector").getDeclaredMethod("assess",JsonObject.class,JsonObject.class,JsonObject.class)
            .invoke(null,inquiry,campaign,quote);
    }
    private static JsonObject analyze(JsonObject campaign,JsonObject pricing) throws Exception {
        return (JsonObject)Class.forName("TimesaleDetector").getDeclaredMethod("analyze",JsonObject.class,JsonObject.class)
            .invoke(null,campaign,pricing);
    }
    private static void check(boolean value,String reason) { if(!value)throw new AssertionError(reason); }
    private static void pass(String name) { passed++;System.out.println("PASS "+name); }
    private static void paraphrasesShareIssue() throws Exception {
        for(String text:List.of("분명 30% 할인이라고 봤는데 왜 정가로 나와요?",
            "장바구니에서는 싸게 나오다가 마지막에 금액이 바뀌어요.",
            "라이브 보고 들어왔는데 혜택 어디서 받나요?","이벤트 상품 맞는데 할인 안 들어가네요.",
            "광고에 나온 가격으로 구매가 안 돼요.","라방에서 봤던 값이랑 계산할 때 값이 달라요.",
            "쿠폰 눌렀는데 원래 금액 그대로예요.","마지막 결제창에서 28,000원이 40,000원으로 올라갔어요.",
            "30퍼 혜택이 빠졌네요.","세일가로 안돼요.","행사 적용이 안 됩니다.",
            "라이브 세일이라더니 마지막엔 정상가네요.","행사인데 금액이 안 내려가요.","광고보다 원래 값으로 뜨는데요.")) {
            var result=assess(inquiry(text),campaign(),quote(true));
            check(result.get("matched").getAsBoolean(),"다양한 표현 연결: "+text);
            check(result.get("cluster_key").getAsString().equals("SALE-1207:DISCOUNT_NOT_APPLIED"),"공통 문제 식별자");
            check(result.get("engine").getAsString().equals("RULE_BASED_EVIDENCE"),"실제 AI를 호출했다고 표시하지 않음");
            check(result.getAsJsonArray("reasons").size()>=3,"문장·대상·원본 근거");
        }
        pass("paraphrasesShareIssue");
    }
    private static void unrelatedAndPolicyQuestionsStaySeparate() throws Exception {
        for(String text:List.of("할인상품 주문했는데 배송이 언제 와요?","할인 상품 배송이 안되네요.","쿠폰 쓴 상품이 아직 안 와요.","쿠폰은 배송비에도 적용돼요?",
            "세일 상품 사이즈 교환 가능한가요?","라이브는 몇 시에 끝나요?","쿠폰 사용 방법 알려주세요.",
            "할인은 잘 됐는데 결제가 안돼요.","오늘 행사 할인율이 얼마예요?","광고랑 다르게 배송비가 비싸요.",
            "정상 가격으로 결제됐어요. 배송만 확인해주세요.","할인 쿠폰이 언제 발급되나요?")) {
            var result=assess(inquiry(text),campaign(),quote(true));
            check(!result.get("matched").getAsBoolean(),"관련 없는 문의 제외: "+text);
            check(result.get("cluster_key").getAsString().isEmpty(),"미연결 문의 공통 식별자 없음");
        }
        pass("unrelatedAndPolicyQuestionsStaySeparate");
    }
    private static void contextAndObservationBoundaries() throws Exception {
        String body="행사 할인 안 돼요";
        var other=inquiry(body);other.addProperty("campaign_id","OTHER");
        check(!assess(other,campaign(),quote(true)).get("matched").getAsBoolean(),"다른 행사 제외");
        other=inquiry(body);other.addProperty("product_id","OTHER");
        check(!assess(other,campaign(),quote(true)).get("matched").getAsBoolean(),"행사에 없는 상품 제외");
        other=inquiry(body);other.addProperty("received_at","2026-12-07T15:00:00Z");
        check(!assess(other,campaign(),quote(true)).get("matched").getAsBoolean(),"행사 종료 후 새 신고 제외");
        var fromRules=quote(true);fromRules.addProperty("verified",false);fromRules.addProperty("source_verified",true);
        check(assess(inquiry(body),campaign(),fromRules).get("matched").getAsBoolean(),"장애 상태와 근거 검증 여부 구분");
        var unverified=quote(true);unverified.addProperty("verified",false);
        check(!assess(inquiry(body),campaign(),unverified).get("matched").getAsBoolean(),"미확인 가격으로 확정 묶음 금지");
        var wrong=quote(true);wrong.addProperty("product_id","P-B");
        check(!assess(inquiry(body),campaign(),wrong).get("matched").getAsBoolean(),"다른 상품 견적 근거 금지");
        var after=assess(inquiry(body),campaign(),quote(false));
        check(after.get("matched").getAsBoolean(),"같은 행사 증상 신고를 해결 후에도 연결");
        check(!after.get("current_anomaly").getAsBoolean(),"현재는 정상임을 구분");
        check(after.get("confidence").getAsDouble()<assess(inquiry(body),campaign(),quote(true)).get("confidence").getAsDouble(),"현재 이상 없을 때 신뢰도 낮춤");
        pass("contextAndObservationBoundaries");
    }
    private static void analysisDerivesEvidence() throws Exception {
        var pricing=object("{\"version\":0,\"eligible_products\":[\"P-B\"],\"discount_percent\":30}");
        var c=campaign();var cBefore=c.deepCopy();var pBefore=pricing.deepCopy();
        var result=analyze(c,pricing);
        check(result.getAsJsonArray("facts").toString().contains("P-A"),"실제 누락 상품을 계산");
        check(!result.getAsJsonArray("hypotheses").isEmpty(),"원인 가설 분리");
        check(result.getAsJsonArray("evidence").toString().contains("eligible_products"),"구체 설정 근거");
        check(result.get("recommendation").getAsString().contains("승인"),"사람 승인 제안");
        check(c.equals(cBefore)&&pricing.equals(pBefore),"분석은 원본 불변");
        pricing=object("{\"version\":2,\"eligible_products\":[\"P-A\",\"P-B\"],\"discount_percent\":30}");
        var normal=analyze(c,pricing);
        check(normal.getAsJsonArray("hypotheses").isEmpty(),"정상 설정에 누락 원인 가설 생성 금지");
        check(!normal.get("current_anomaly").getAsBoolean(),"정상 설정 분리");
        var mismatch=object("{\"version\":3,\"eligible_products\":[\"P-A\",\"P-B\"],\"discount_percent\":10}");
        check(analyze(c,mismatch).getAsJsonArray("evidence").toString().contains("discount_percent"),"할인율 차이도 입력 비교로 발견");
        pass("analysisDerivesEvidence");
    }
    private static void malformedInputsFailClosed() throws Exception {
        var i=inquiry("할인 안돼요");i.remove("campaign_id");
        check(!assess(i,campaign(),quote(true)).get("matched").getAsBoolean(),"맥락 누락 묶지 않음");
        i=inquiry("할인 안돼요");i.addProperty("received_at","invalid");
        check(!assess(i,campaign(),quote(true)).get("matched").getAsBoolean(),"시각 오류 묶지 않음");
        var q=quote(true);q.addProperty("verified","true");
        check(!assess(inquiry("할인 안돼요"),campaign(),q).get("matched").getAsBoolean(),"문자열 boolean 거부");
        pass("malformedInputsFailClosed");
    }
    public static void main(String[] args) throws Exception {
        check(Instant.parse(NOW).isAfter(Instant.parse(campaign().get("starts_at").getAsString())),"고정 가상 시각");
        paraphrasesShareIssue();unrelatedAndPolicyQuestionsStaySeparate();contextAndObservationBoundaries();
        analysisDerivesEvidence();malformedInputsFailClosed();System.out.println("RESULT passed="+passed+" failed=0");
    }
}
