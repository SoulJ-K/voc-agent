import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** One synthetic preflight Case plus the remaining 99 travel through the original receiver, never a local submit. */
public final class SalesforceTimesalePipelineTest {
    private SalesforceTimesalePipelineTest() { }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static final class Timer implements TimesalePresentation.Timer {
        Runnable action;long delay;int calls;
        @Override public void schedule(Runnable next,long millis){action=next;delay=millis;calls++;}
        @Override public void close(){ }
    }
    private static final class Remote implements SalesforceTimesalePipeline.Source {
        final Map<String,JsonObject> cases=new LinkedHashMap<>();int writes,attempts,firstBatch,queries,replies;volatile boolean revoked,closed;int failAt=-1;
        @Override public synchronized JsonArray seedBatch(int from,int count,List<String> reports){
            attempts++;if(firstBatch==0)firstBatch=count;
            if(revoked||failAt>=0&&from>=failAt)throw new IllegalStateException("synthetic policy revoked or uncertain create");
            WorkflowTest.require(from==cases.size()&&from+count<=100,"only the next approved external range can be created");
            var result=new JsonArray();for(int i=from;i<from+count;i++){
                String id="500"+String.format(Locale.ROOT,"%015d",i+1),at=Instant.now().toString();var row=SalesforceAutoIntakeTest.make(id,at);
                row.addProperty("Subject","[FASHION-TRIAL-PIPELINE100] "+i+" 할인 문의");row.addProperty("Description",reports.get(i));row.addProperty("CaseNumber","TS-"+i);row.addProperty("OwnerId","005AAAAAAAAAAAAAAA");row.addProperty("Status","New");row.addProperty("SystemModstamp",at);row.addProperty("LastModifiedDate",at);cases.put(id,row);result.add(row.deepCopy());writes++;
            }return result;
        }
        @Override public synchronized JsonArray query(String soql){
            queries++;if(revoked)throw new IllegalStateException("synthetic source policy revoked");
            WorkflowTest.require(soql.contains("FASHION-TRIAL-PIPELINE100"),"all receiver reads retain the approved source scope");
            var result=new JsonArray();for(var entry:cases.entrySet())if(!soql.contains("Id IN (")||soql.contains("'"+entry.getKey()+"'"))result.add(entry.getValue().deepCopy());return result;
        }
        @Override public synchronized JsonObject view(){if(revoked)throw new IllegalStateException("synthetic source policy revoked");var result=ResolutionWorkflow.json("trial_tag","FASHION-TRIAL-PIPELINE100");result.addProperty("delivered",cases.size());return result;}
        synchronized int queryCount(){return queries;}
        @Override public synchronized JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution){
            WorkflowTest.require(!closed&&cases.containsKey(caseId),"completed intake retains the original Salesforce reply connection");replies++;
            var receipt=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB","verified_at",Instant.now().toString());
            for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);return receipt;
        }
        @Override public void close(){closed=true;}
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();var legacyCalls=new AtomicInteger();var legacy=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{legacyCalls.incrementAndGet();return ResolutionPortalTest.fixed().model().decide(input);});
        var remote=new Remote();remote.seedBatch(0,1,TimesaleCorpus.reports());var clock=new Time();var timer=new Timer();
        try(var workflow=new ResolutionWorkflow(root,legacy);var service=new TimesaleDemoService(root,workflow,"","",clock,new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
            var source=new SalesforceTimesalePipeline(root,workflow,service,remote,SalesforceTimesalePipeline.products(),5,5);
            var presentation=new TimesalePresentation(root,service,clock,timer,source::start)) {
            WorkflowTest.require(service.view().getAsJsonArray("inquiries").isEmpty()&&remote.writes==1,"host preparation never imports the preflight Case or creates the remaining 99");
            presentation.open();presentation.open();WorkflowTest.require(timer.calls==1&&timer.delay==30000&&remote.writes==1,"one fixed 30 second countdown owns external generation");
            clock.now=clock.now.plusSeconds(30);timer.action.run();
            var result=TimesaleAiFlowTest.await(service,view->view.getAsJsonObject("ai").get("classified").getAsInt()==100&&view.getAsJsonObject("ai").get("state").getAsString().equals("READY"),30);
            WorkflowTest.require(remote.writes==100&&remote.cases.size()==100,"the preflight record is reused and only 99 remaining external records are created");
            WorkflowTest.require(legacyCalls.get()==0,"accepted Salesforce discount Cases do not run a second unrelated investigation");
            for(var raw:result.getAsJsonArray("inquiries")){var row=raw.getAsJsonObject();WorkflowTest.require(row.get("case_identity").getAsString().equals(ResolutionWorkflow.crmIdentity(row.get("salesforce_case_id").getAsString())),"source ID is the existing workflow identity");}
            source.start(300);presentation.open();WorkflowTest.require(remote.writes==100&&timer.calls==1,"repeat start and document refresh do not create another cohort");
            TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("salesforce_intake").get("state").getAsString().equals("COMPLETE"),5);
            int finalQueries=remote.queryCount();Thread.sleep(100);
            WorkflowTest.require(remote.queryCount()==finalQueries&&!remote.closed&&remote.replies==0,"completed intake cancels further scheduled source queries without closing the reply connection");
            service.approve(0);TimesaleAutomationTest.completed(service,100);
            var preview=service.bulkPreview("안녕하세요.","확인된 금액을 안내드립니다.");service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());
            TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30);
            WorkflowTest.require(remote.replies==100&&!remote.closed&&remote.queryCount()==finalQueries,"all original Salesforce reply writers remain available after source observation stops");
            var intake=result.getAsJsonObject("salesforce_intake");WorkflowTest.require(intake.get("received_count").getAsInt()==100&&intake.get("created_count").getAsInt()==100,"source creation and original receiver intake are independently counted");
        }
        Path failureRoot=ResolutionPortalTest.fixture();var uncertain=new Remote();uncertain.failAt=1;
        try(var workflow=new ResolutionWorkflow(failureRoot,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(failureRoot,workflow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
            var source=new SalesforceTimesalePipeline(failureRoot,workflow,service,uncertain,SalesforceTimesalePipeline.products(),5,5)) {
            source.start(300);TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("salesforce_intake").get("state").getAsString().equals("FAILED"),5);
            int attempts=uncertain.attempts;Thread.sleep(100);WorkflowTest.require(uncertain.writes==1&&uncertain.firstBatch==1&&uncertain.attempts==attempts,"first Case is verified alone and an uncertain next write is never repeated");
            uncertain.revoked=true;Thread.sleep(50);WorkflowTest.require(service.view().getAsJsonObject("salesforce_intake").get("state").getAsString().equals("FAILED"),"revoked source read cannot hide the projected failure");
        }
        Path revokedRoot=ResolutionPortalTest.fixture();var revoked=new Remote();
        try(var workflow=new ResolutionWorkflow(revokedRoot,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(revokedRoot,workflow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
            var source=new SalesforceTimesalePipeline(revokedRoot,workflow,service,revoked,SalesforceTimesalePipeline.products(),5,5)) {
            revoked.revoked=true;try{source.start(300);}catch(IllegalStateException expected){ /* A revoked source cannot be started. */ }
            WorkflowTest.require(revoked.writes==0&&service.view().getAsJsonObject("salesforce_intake").get("state").getAsString().equals("FAILED"),"revocation before start creates no Salesforce record and remains visibly failed");
        }
        System.out.println("PASS completed intake stops further source queries and preserves all 100 Salesforce reply writers");
        System.out.println("PASS uncertain writes stop, first Case verifies alone, revoked source stays visibly failed");
        System.out.println("PASS no local bypass, one 30 second external start, preflight+99, original Case IDs, no duplicate AI or source cohort");
    }
}
