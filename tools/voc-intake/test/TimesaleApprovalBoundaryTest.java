import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Independent user-contract checks. No live model, org, credentials or existing runtime is used. */
public final class TimesaleApprovalBoundaryTest {
    private static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    private static String text(JsonObject object,String key){return object.get(key).getAsString();}
    private static JsonObject read(Path file)throws Exception{return JsonParser.parseString(Files.readString(file)).getAsJsonObject();}
    private static JsonObject automation(JsonObject view){
        check(view.has("automation")&&view.get("automation").isJsonObject(),"승인 후 자동 처리 상태가 화면 조회에 있어야 합니다.");
        return view.getAsJsonObject("automation");
    }
    private static JsonObject completedWithinTenSeconds(TimesaleDemoService service)throws Exception {
        long deadline=System.nanoTime()+10_000_000_000L;JsonObject last=null;
        do {
            last=service.view();var auto=automation(last);
            if(auto.has("state")&&"COMPLETED".equals(text(auto,"state")))return last;
            Thread.sleep(25);
        }while(System.nanoTime()<deadline);
        throw new AssertionError("승인 한 번 후 10초 안에 적용·재조회·초안이 완료돼야 합니다. 현재 자동 처리 상태: "+automation(last));
    }
    private static Map<String,String> unrelatedOriginals(JsonObject view){
        var originals=new LinkedHashMap<String,String>();
        for(var raw:view.getAsJsonArray("inquiries")) {
            var row=raw.getAsJsonObject();if(!row.get("matched").getAsBoolean())
                originals.put(text(row,"id"),text(row,"case_identity")+"\n"+text(row,"body"));
        }
        return originals;
    }
    private static void assertCompletedResult(JsonObject view,Path root,Map<String,String> unrelated)throws Exception {
        check(!view.getAsJsonObject("scenario").get("running").getAsBoolean(),"생성기를 시작하지 않은 수동 접수 시험입니다.");
        check(view.getAsJsonArray("inquiries").size()==23,"수동 접수 23건을 가짜 예정 문의로 늘리지 않아야 합니다.");
        check(unrelatedOriginals(view).equals(unrelated),"무관한 문의의 원문·문의번호·개별 연결을 보존해야 합니다.");
        int related=0,separate=0;
        for(var raw:view.getAsJsonArray("inquiries")) {
            var row=raw.getAsJsonObject();
            if(!row.get("matched").getAsBoolean()) {
                separate++;check(!row.has("resolution")&&!row.has("after_quote")&&!row.has("rule_version"),"무관한 문의에 할인 해결 근거를 덮어쓰면 안 됩니다.");
                continue;
            }
            related++;check("RESOLVED".equals(text(row,"status")),"관련 문의는 할인 확인 후 해결로 표시해야 합니다.");
            check(!text(row,"draft").isBlank(),"관련 문의별 저장된 답변 초안이 필요합니다.");
            check(row.has("customer_sent")&&!row.get("customer_sent").getAsBoolean(),"초안은 고객 발송이 아닙니다.");
            var original=read(root.resolve("cases").resolve(text(row,"case_identity")+".json"));
            check(text(original,"body").equals(text(row,"body")),"기존 문의 원문을 보존해야 합니다.");
            check(text(original,"draft").equals(text(row,"draft")),"기존 문의와 시연 화면의 답변 초안이 같아야 합니다.");
            check(!original.has("public_replies")||original.getAsJsonArray("public_replies").isEmpty(),"고객 공개 답변을 자동 발송하면 안 됩니다.");
        }
        check(related==20&&separate==3,"관련 20건만 해결하고 나머지 3건을 유지해야 합니다.");
        int rate=view.getAsJsonObject("campaign").get("discount_percent").getAsInt();
        var prices=new HashMap<String,Long>();for(var raw:view.getAsJsonObject("campaign").getAsJsonArray("products")) {
            var product=raw.getAsJsonObject();prices.put(text(product,"id"),product.get("price").getAsLong()*(100-rate)/100);
        }
        for(var raw:view.getAsJsonArray("quotes")) {
            var quote=raw.getAsJsonObject();check(quote.get("source_verified").getAsBoolean()&&quote.get("verified").getAsBoolean(),"할인 원본을 다시 읽어 금액이 맞는지 확인해야 합니다.");
            check(prices.get(text(quote,"product_id"))==quote.get("checkout_price").getAsLong(),"행사 조건으로 독립 계산한 기대 금액과 실제 결제 견적이 같아야 합니다.");
        }
        var checkout=read(root.resolve("timesale-checkout.json"));
        check("ACTIVE".equals(text(checkout,"status"))&&checkout.get("version").getAsInt()==1,"승인 한 번으로 첫 규칙만 적용돼야 합니다.");
        check(view.getAsJsonArray("rule_history").size()==1,"승인 이력은 한 번만 남아야 합니다.");
    }
    private static Map<String,String> fingerprintsOfOriginalCases(JsonObject view,Path root)throws Exception {
        var originals=new TreeMap<String,String>();
        for(var raw:view.getAsJsonArray("inquiries")) {
            var row=raw.getAsJsonObject();if(!row.get("matched").getAsBoolean())continue;
            originals.put(text(row,"case_identity"),Files.readString(root.resolve("cases").resolve(text(row,"case_identity")+".json")));
        }
        return originals;
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")) {
            String untouchedOrders=Files.readString(root.resolve("systems/orders.json"));
            for(int i=0;i<20;i++)service.submit("광고 가격으로 구매가 안 돼요. 결제창은 정가예요.",i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","independent-related-"+i);
            service.submit("배송 언제 오나요?","TS-KNIT","TS-WINTER","independent-shipping");
            service.submit("반품 신청 기간은 며칠인가요?","TS-DENIM","TS-WINTER","independent-return");
            service.submit("배송 주소는 어디서 바꾸나요?","TS-KNIT","TS-WINTER","independent-address");
            var before=service.view();check(before.getAsJsonObject("issue").get("count").getAsInt()==20,"수동 접수 관련 20건 감지");
            var unrelated=unrelatedOriginals(before);check(unrelated.size()==3,"무관련 문의 3건 준비");
            long approvedAt=System.nanoTime();service.approve(0); // Only this user action may be necessary.
            var complete=completedWithinTenSeconds(service);check(System.nanoTime()-approvedAt<10_000_000_000L,"승인부터 완료까지 10초 이내");
            assertCompletedResult(complete,root,unrelated);
            System.out.println("PASS one approval automatically applies, independently verifies, and drafts 20 cases without waiting for an unstarted generator");
            var originalCases=fingerprintsOfOriginalCases(complete,root);String checkout=Files.readString(root.resolve("timesale-checkout.json"));
            var history=complete.getAsJsonArray("rule_history").deepCopy();
            try{service.approve(1);}catch(IllegalArgumentException allowed){ /* Rejection or idempotent receipt are both safe. */ }
            var repeated=completedWithinTenSeconds(service);
            check(repeated.getAsJsonArray("rule_history").equals(history),"현재 버전으로 재승인해 새 규칙을 만들면 안 됩니다.");
            check(Files.readString(root.resolve("timesale-checkout.json")).equals(checkout),"중복 승인은 할인 원본을 바꾸면 안 됩니다.");
            check(fingerprintsOfOriginalCases(repeated,root).equals(originalCases),"중복 승인은 기존 해결 이력·초안을 바꾸면 안 됩니다.");
            System.out.println("PASS repeated approval cannot create a revision or duplicate case results");
            service.apply();service.apply(); // Compatibility/recovery calls must be idempotent.
            var duplicate=completedWithinTenSeconds(service);assertCompletedResult(duplicate,root,unrelated);
            check(fingerprintsOfOriginalCases(duplicate,root).equals(originalCases),"중복 복구 호출은 기존 해결 이력·초안을 바꾸면 안 됩니다.");
            check(duplicate.getAsJsonArray("rule_history").equals(history),"중복 복구 호출은 승인 이력을 늘리면 안 됩니다.");
            check(Files.readString(root.resolve("systems/orders.json")).equals(untouchedOrders),"기존 거래 원본을 변경하면 안 됩니다.");
            System.out.println("PASS repeated recovery calls preserve drafts, history and unrelated transactions");
        }
        System.out.println("RESULT passed=3 failed=0");
    }
}
