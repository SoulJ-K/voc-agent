import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Scoped Salesforce originals enter the existing workflow once; no network or model calls. */
public final class TimesaleSalesforceEngineTest {
    private TimesaleSalesforceEngineTest() { }
    static void check(boolean value,String why){WorkflowTest.require(value,why);}
    static JsonObject original(int index,String body){
        var row=SalesforceAutoIntakeTest.make("500"+String.format(Locale.ROOT,"%015d",index+1),Instant.now().toString());
        row.addProperty("Subject","[FASHION-TRIAL-ENGINE100] "+index+" 할인 문의");row.addProperty("CaseNumber","TS-"+index);row.addProperty("Description",body);
        row.addProperty("OwnerId","005AAAAAAAAAAAAAAA");row.addProperty("Status","New");return row;
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();var legacyCalls=new AtomicInteger();var externalWrites=new AtomicInteger();
        var legacy=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,(input)->{legacyCalls.incrementAndGet();return ResolutionPortalTest.fixed().model().decide(input);});
        var ai=new TimesaleAi(TimesaleAiFlowTest::response);var bodies=TimesaleCorpus.reports();var products=new LinkedHashMap<String,String>();
        for(int i=0;i<bodies.size();i++)products.put(bodies.get(i),i%2==0?"TS-KNIT":"TS-DENIM");
        try(var workflow=new ResolutionWorkflow(root,legacy);var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),ai,bodies,false)) {
            service.configureSalesforce("FASHION-TRIAL-ENGINE100",products,(caseId,requestId,body,proof)->{
                externalWrites.incrementAndGet();var receipt=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB","verified_at",Instant.now().toString());
                for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);return receipt;
            });
            service.beginSalesforceIntake();
            for(int i=0;i<bodies.size();i++){
                var row=original(i,bodies.get(i));workflow.ingestSalesforce(workflow.actor("crm-intake"),row,true);service.ingestSalesforce(row);service.ingestSalesforce(row);
            }
            service.finishSalesforceIntake();var view=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),20);
            check(view.getAsJsonArray("inquiries").size()==100,"duplicate Salesforce observations are counted once");check(legacyCalls.get()==0,"scoped Salesforce inquiries never enter the unrelated single-case model queue");
            for(var raw:view.getAsJsonArray("inquiries")){
                var row=raw.getAsJsonObject();check(row.get("case_identity").getAsString().equals(ResolutionWorkflow.crmIdentity(row.get("salesforce_case_id").getAsString())),"original Salesforce ID is the workflow identity");
            }
            check(externalWrites.get()==0,"AI analysis and rule approval do not publish replies");service.approve(0);TimesaleAutomationTest.completed(service,100);check(externalWrites.get()==0,"prepared drafts stay unposted");
            var preview=service.bulkPreview("안녕하세요.","확인된 금액을 안내드립니다.");service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());
            var done=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30);check(externalWrites.get()==100,"reviewed bulk replies are written to the 100 original Salesforce Cases");
            for(var raw:done.getAsJsonArray("inquiries")){
                var row=raw.getAsJsonObject();var mirror=VocInboxRunner.read(root.resolve("cases").resolve(row.get("case_identity").getAsString()+".json"));
                check(mirror.getAsJsonObject("crm_source").get("Id").equals(row.get("salesforce_case_id")),"Salesforce source binding remains intact");check(mirror.getAsJsonArray("public_replies").size()==1,"same workflow mirror stores one acknowledged reply");
                check(row.get("customer_case_url").getAsString().isEmpty(),"unknown Salesforce customer is never assigned a synthetic customer's private URL");
            }
            boolean blocked=false;try{service.submit("임의 로컬 우회","TS-KNIT","TS-WINTER","local");}catch(IllegalArgumentException expected){blocked=true;}check(blocked,"Salesforce mode cannot bypass source intake with a local submission");
            System.out.println("PASS existing Salesforce originals, no duplicate or legacy AI, real-case publication seam, original mirror receipts and no fabricated customer ownership");
        }
    }
}
