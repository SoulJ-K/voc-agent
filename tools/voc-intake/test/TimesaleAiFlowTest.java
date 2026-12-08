import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Network-free asynchronous integration; actual-model accuracy is verified separately. */
public final class TimesaleAiFlowTest {
    static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
    static JsonObject response(JsonObject input) {
        if(input.get("task").getAsString().equals("CLASSIFY_REPORTS")) {
            var result=new JsonObject();var groups=new JsonArray();
            if(input.getAsJsonArray("known_issues").isEmpty())groups.add(ResolutionWorkflow.json("group_key","semantic-price-gap","title","결제 직전 행사 혜택 누락","summary","서로 다른 표현의 행사 가격 차이 신고"));
            result.add("groups",groups);var assignments=new JsonArray();
            for(var raw:input.getAsJsonArray("reports")) {
                var row=raw.getAsJsonObject();var a=ResolutionWorkflow.json("id",row.get("id").getAsString(),"group_key","semantic-price-gap","category","행사 가격","reason","행사와 구매 화면의 가격 차이를 신고했습니다.","quote",row.get("body").getAsString());assignments.add(a);
                check(!row.has("matched")&&!row.has("assessment"),"no expected grouping leaked into the model");
            }
            result.add("assignments",assignments);return result;
        }
        var result=new JsonObject();var facts=new JsonArray();var f=ResolutionWorkflow.json("text","현재 할인 대상 목록이 비어 있습니다.");var refs=new JsonArray();refs.add("pricing#/eligible_products");f.add("evidence_refs",refs);facts.add(f);result.add("facts",facts);result.add("hypotheses",new JsonArray());result.addProperty("recommendation","담당자가 원본을 확인하고 행사 조건의 할인 적용을 승인해 주세요.");
        var rule=ResolutionWorkflow.json("campaign_id","TS-WINTER");rule.addProperty("discount_percent",30);var products=new JsonArray();products.add("TS-KNIT");products.add("TS-DENIM");rule.add("product_ids",products);result.add("proposed_rule",rule);return result;
    }
    static JsonObject await(TimesaleDemoService s,java.util.function.Predicate<JsonObject> predicate,int seconds)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);JsonObject v;
        do{v=s.view();if(predicate.test(v))return v;Thread.sleep(20);}while(System.nanoTime()<deadline);throw new AssertionError("timed out: "+v.getAsJsonObject("ai"));
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();
        var ai=new TimesaleAi(input->{if(calls.getAndIncrement()==0){entered.countDown();check(release.await(25,TimeUnit.SECONDS),"release model");}return response(input);});
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),ai,TimesaleCorpus.reports(),false)) {
            service.start(100);check(entered.await(5,TimeUnit.SECONDS),"AI worker entered");
            var waiting=await(service,v->v.getAsJsonObject("scenario").get("delivered").getAsInt()==100,20);
            check(waiting.getAsJsonArray("inquiries").size()==100,"intake continues while the model is blocked");
            check(waiting.getAsJsonObject("ai").get("classified").getAsInt()==0,"pending originals are not already classified");
            check(waiting.get("issue").isJsonNull(),"no code-created common issue before model output");
            release.countDown();var done=await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),10);
            check(done.getAsJsonObject("issue").get("count").getAsInt()==100,"only model assignments counted");
            check(done.getAsJsonObject("issue").get("group_key").getAsString().equals("semantic-price-gap"),"model-created group key retained");
            check(done.getAsJsonObject("issue").getAsJsonObject("analysis").get("state").getAsString().equals("READY"),"model evidence/proposal validated");
            service.approve(0);TimesaleAutomationTest.completed(service,100);
            check(service.view().getAsJsonArray("inquiries").asList().stream().allMatch(e->!e.getAsJsonObject().get("draft").getAsString().isBlank()),"one independent draft per original");
            service.followup();await(service,v->v.getAsJsonArray("inquiries").get(100).getAsJsonObject().get("status").getAsString().equals("RESOLVED"),5);
            System.out.println("PASS asynchronous 100 originals: nonblocking intake, model grouping, cited analysis, approval, verified fix, 100 drafts, followup");
        }
        Path failedRoot=ResolutionPortalTest.fixture();var failedAi=new TimesaleAi(input->{throw new java.io.IOException("explicit synthetic model failure");});
        try(var workflow=new ResolutionWorkflow(failedRoot,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(failedRoot,workflow,"","",Clock.systemUTC(),failedAi,TimesaleCorpus.reports(),false)) {
            service.submit(TimesaleCorpus.reports().get(0),"TS-DENIM","TS-WINTER","failure");
            var held=await(service,v->v.getAsJsonObject("ai").get("state").getAsString().equals("FAILED"),5);
            check(held.get("issue").isJsonNull()&&held.getAsJsonObject("ai").get("classified").getAsInt()==0,"failure is never replaced by rule classification");
            check(held.getAsJsonArray("inquiries").get(0).getAsJsonObject().get("matched").isJsonNull(),"held remains unclassified");
            System.out.println("PASS AI failure holds originals without code fallback or alert");
        }
    }
}
