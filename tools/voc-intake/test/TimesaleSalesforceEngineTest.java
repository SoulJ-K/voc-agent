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
    private static void rejects(WorkflowTest.Check action,String why)throws Exception {boolean failed=false;try{action.run();}catch(Exception expected){failed=true;}check(failed,why);}
    private static void failureAndScopeGuards()throws Exception {
        Path root=ResolutionPortalTest.fixture();var bodies=TimesaleCorpus.reports().subList(0,20);var products=new LinkedHashMap<String,String>();for(var body:bodies)products.put(body,"TS-KNIT");
        String preservedId=UUID.randomUUID().toString();Files.createDirectories(root.resolve("cases"));var old=ResolutionWorkflow.json("id",preservedId,"customer","customer-verified","body","기존 문의 원문","owner","주문팀","status","HELD","headline","기존 상태","received_at",Instant.now().toString());old.add("history",new JsonArray());Path preserved=root.resolve("cases").resolve(preservedId+".json");WorkLifecycle.persist(preserved,old);byte[] before=Files.readAllBytes(preserved);
        var writes=new AtomicInteger();var calls=new AtomicInteger();var savedProof=new JsonObject();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),bodies,false)){
            service.configureSalesforce("FASHION-TRIAL-ENGINE100",products,(caseId,requestId,body,proof)->{
                int call=calls.incrementAndGet();if(savedProof.size()==0)savedProof.add("original",proof.deepCopy());else check(savedProof.get("original").equals(proof),"the original reviewed proof stays stable across response-loss and later rule changes");
                if(call==1){writes.incrementAndGet();throw new java.io.IOException("synthetic external acknowledgement lost");}
                var result=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB","verified_at",Instant.now().toString());for(String flag:List.of("registered","published","result_recorded"))result.addProperty(flag,true);return result;
            });
            var wrongProduct=original(0,bodies.get(0));wrongProduct.addProperty("Product__c","TS-DENIM");
            rejects(()->workflow.ingestSalesforce(workflow.actor("crm-intake"),wrongProduct,true),"a Salesforce product mismatch is rejected before creating the original mirror");
            check(!Files.exists(root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(wrongProduct.get("Id").getAsString())+".json")),"mismatched product never becomes a collected inquiry");
            rejects(()->service.ingestSalesforce(original(0,bodies.get(0))),"raw original cannot bypass the existing Salesforce collector and workflow mirror");service.beginSalesforceIntake();
            for(int i=0;i<20;i++){var o=original(i,bodies.get(i));o.addProperty("Product__c","TS-KNIT");workflow.ingestSalesforce(workflow.actor("crm-intake"),o,true);service.ingestSalesforce(o);}
            rejects(()->workflow.ingestSalesforce(workflow.actor("crm-intake"),wrongProduct,true),"an already collected source cannot switch to the wrong product");
            service.finishSalesforceIntake();TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==20&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),20);
            var duplicate=original(99,bodies.get(0));rejects(()->workflow.ingestSalesforce(workflow.actor("crm-intake"),duplicate,true),"two Salesforce IDs may not claim the same approved original");
            var tampered=original(0,"승인하지 않은 원문");rejects(()->service.ingestSalesforce(tampered),"unapproved source content does not enter the issue engine");
            service.approve(0);TimesaleAutomationTest.completed(service,20);var target=service.view().getAsJsonArray("inquiries").get(0).getAsJsonObject();String id=target.get("case_identity").getAsString();var payload=ResolutionWorkflow.json("case_identity",id,"id",UUID.randomUUID().toString(),"body",target.get("draft").getAsString());
            rejects(()->workflow.publicReply(workflow.actor("catalog"),payload),"generic local reply cannot claim a Salesforce reply without an external receipt");
            rejects(()->service.publicReply(payload),"external result uncertainty never becomes local publication success");
            check(workflow.replySummary(workflow.actor("catalog"),id).getAsJsonArray("public_replies").isEmpty(),"local mirror keeps pending when external confirmation is unavailable");
            service.publicReply(payload);check(writes.get()==1&&calls.get()==2,"exact retry reconfirms the external request without a second post");
            service.revise(1,25);TimesaleAutomationTest.completed(service,20);service.publicReply(payload);check(writes.get()==1&&calls.get()==3,"already acknowledged reply remains reconfirmable after a rule change");
            check(workflow.replySummary(workflow.actor("catalog"),id).getAsJsonArray("public_replies").size()==1,"one acknowledged public reply is retained");check(Arrays.equals(before,Files.readAllBytes(preserved)),"existing inquiry bytes are preserved");
            System.out.println("PASS collector-only admission, exact cohort/source guards, uncertain external write, same-request recovery, historic receipt and existing inquiry preservation");
        }
    }
    public static void main(String[] args)throws Exception {
        failureAndScopeGuards();
        Path root=ResolutionPortalTest.fixture();var legacyCalls=new AtomicInteger();var externalWrites=new AtomicInteger();
        var legacy=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,(input)->{legacyCalls.incrementAndGet();return ResolutionPortalTest.fixed().model().decide(input);});
        var ai=new TimesaleAi(TimesaleAiFlowTest::response);var bodies=TimesaleCorpus.reports();var products=new LinkedHashMap<String,String>();
        for(int i=0;i<bodies.size();i++)products.put(bodies.get(i),i%2==0?"TS-KNIT":"TS-DENIM");
        try(var workflow=new ResolutionWorkflow(root,legacy);var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),ai,bodies,false)) {
            service.configureSalesforce("FASHION-TRIAL-ENGINE100",products,(caseId,requestId,body,proof)->{
                String product=proof.get("product_id").getAsString();long expected=product.equals("TS-KNIT")?30000:44250;
                check(proof.get("checkout_price").getAsLong()==expected&&proof.get("rule_version").getAsInt()==2,"bulk writer uses the reviewed current 25% quote, not the historical 30% draft");
                check(body.contains(product.equals("TS-KNIT")?"30,000원":"44,250원"),"published body and internal result proof agree for each product");
                externalWrites.incrementAndGet();var receipt=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB","verified_at",Instant.now().toString());
                for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);return receipt;
            });
            service.beginSalesforceIntake();
            for(int i=0;i<bodies.size();i++){
                var row=original(i,bodies.get(i));row.addProperty("Product__c",products.get(bodies.get(i)));workflow.ingestSalesforce(workflow.actor("crm-intake"),row,true);service.ingestSalesforce(row);service.ingestSalesforce(row);
            }
            service.finishSalesforceIntake();var view=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),20);
            check(view.getAsJsonArray("inquiries").size()==100,"duplicate Salesforce observations are counted once");check(legacyCalls.get()==0,"scoped Salesforce inquiries never enter the unrelated single-case model queue");
            for(var raw:view.getAsJsonArray("inquiries")){
                var row=raw.getAsJsonObject();check(row.get("case_identity").getAsString().equals(ResolutionWorkflow.crmIdentity(row.get("salesforce_case_id").getAsString())),"original Salesforce ID is the workflow identity");
            }
            check(externalWrites.get()==0,"AI analysis and rule approval do not publish replies");service.approve(0);TimesaleAutomationTest.completed(service,100);check(externalWrites.get()==0,"prepared drafts stay unposted");
            var historical=service.view().getAsJsonArray("inquiries").get(0).getAsJsonObject().getAsJsonObject("resolution").deepCopy();
            check(historical.get("checkout_price").getAsLong()==28000,"initial observed knit result is 28,000 won");service.revise(1,25);TimesaleAutomationTest.completed(service,100);
            check(service.view().getAsJsonArray("inquiries").get(0).getAsJsonObject().get("resolution").equals(historical),"historical verified result remains preserved after a later rule");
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
