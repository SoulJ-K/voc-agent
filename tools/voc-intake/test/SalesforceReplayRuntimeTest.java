import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Two real local host rounds with a synthetic CRM, timer and AI; no external calls. */
public final class SalesforceReplayRuntimeTest {
    private SalesforceReplayRuntimeTest() { }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static final class Timer implements TimesalePresentation.Timer {
        Runnable action;long delay;int calls;
        @Override public void schedule(Runnable task,long millis){action=task;delay=millis;calls++;}
        @Override public void close(){ }
    }
    private static final class Remote implements SalesforceTimesalePipeline.Source {
        final String tag;final int round;final Map<String,JsonObject> records=new LinkedHashMap<>();int writes,replies;boolean closed;
        Remote(int round){this.round=round;tag="FASHION-TRIAL-REPLAY"+String.format(Locale.ROOT,"%08d",round);}
        @Override public synchronized JsonArray seedBatch(int from,int count,List<String> reports){
            WorkflowTest.require(!closed&&from==writes,"only the next approved source range is created");var result=new JsonArray();
            for(int i=from;i<from+count;i++){
                String id="500"+String.format(Locale.ROOT,"%015d",round*1000+i);var row=SalesforceAutoIntakeTest.make(id,Instant.now().toString());
                row.addProperty("Subject","["+tag+"] TS-"+i);row.addProperty("Description",reports.get(i));row.addProperty("Product__c",SalesforceTimesaleTransport.productFor(i,reports.get(i)));row.addProperty("CaseNumber","TEST-"+round+"-"+i);records.put(id,row);result.add(row.deepCopy());writes++;
            }return result;
        }
        @Override public synchronized JsonArray query(String soql){
            WorkflowTest.require(!closed&&soql.contains(tag),"each receiver queries only its current source cohort");var result=new JsonArray();
            for(var entry:records.entrySet())if(!soql.contains("Id IN (")||soql.contains("'"+entry.getKey()+"'"))result.add(entry.getValue().deepCopy());return result;
        }
        @Override public synchronized JsonObject view(){var result=ResolutionWorkflow.json("trial_tag",tag);result.addProperty("delivered",writes);return result;}
        @Override public synchronized JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution){
            WorkflowTest.require(!closed&&records.containsKey(caseId),"reply stays bound to its original source Case");replies++;
            var receipt=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB","verified_at",Instant.now().toString());
            for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);return receipt;
        }
        @Override public void close(){closed=true;}
    }
    private static JsonObject request(String run){return ResolutionWorkflow.json("document_id",UUID.randomUUID().toString(),"expected_run",run,"mode","replay");}
    private static long cases(Path root)throws Exception {try(var paths=Files.list(root.resolve("cases"))){return paths.filter(p->p.toString().endsWith(".json")).count();}}
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){Path out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        long baseline=cases(base);var clock=new Time();var timers=new ArrayList<Timer>();var sources=new ArrayList<Remote>();boolean[] approved={true};
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","fictional-replay-password"),(directory,operations,customerOrigin)->{
            var model=ConsoleIntakeIntegrationTest.storeConsultationModel();var flow=new ResolutionWorkflow(directory,model);var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
            var service=new TimesaleDemoService(directory,flow,operations,customerOrigin,clock,new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
            var remote=new Remote(sources.size()+1);sources.add(remote);var pipeline=new SalesforceTimesalePipeline(directory,flow,service,remote,SalesforceTimesalePipeline.products(),5,5);
            var timer=new Timer();timers.add(timer);var presentation=new TimesalePresentation(directory,service,clock,timer,pipeline::start);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
            return new TimesaleReplayHost.Round(directory,model,flow,customer,service,presentation,app,null,pipeline);
        },null,null,null,clock,false,true,()->WorkflowTest.require(approved[0],"synthetic replay approval revoked"))) {
            WorkflowTest.require(sources.size()==1&&sources.getFirst().writes==0&&timers.getFirst().calls==0,"preparing a host creates no source records and schedules no countdown");
            var first=host.round();host.open(request(first.run()));WorkflowTest.require(timers.getFirst().delay==10000&&sources.getFirst().writes==0,"first open only schedules the fixed 10 second delay");
            clock.now=clock.now.plusSeconds(10);timers.getFirst().action.run();
            TimesaleAiFlowTest.await(first.service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),30);
            first.service.approve(0);TimesaleAutomationTest.completed(first.service,100);var preview=first.service.bulkPreview("안녕하세요.","확인된 금액을 안내드립니다.");first.service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());
            var completed=TimesaleAiFlowTest.await(first.service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30);
            WorkflowTest.require(cases(first.root)==baseline+100&&sources.getFirst().replies==100,"first cohort appends to existing inquiries and stores all reviewed replies");
            Path oldCase=Path.of("cases",completed.getAsJsonArray("inquiries").get(0).getAsJsonObject().get("case_identity").getAsString()+".json");String oldReply=Files.readString(first.root.resolve(oldCase));String roster=Files.readString(first.root.resolve("collaboration-staff.json"));
            Files.writeString(first.root.resolve("operator-config.json"),"fictional preserved operator setting");Files.createDirectories(first.root.resolve("business-evidence"));Files.writeString(first.root.resolve("business-evidence/proof.txt"),"fictional retained evidence");
            var reloaded=host.open(request(first.run()));var second=host.round();
            WorkflowTest.require(reloaded.get("replayed").getAsBoolean()&&second!=first&&!second.run().equals(first.run())&&sources.getFirst().closed,"refresh closes the old source and prepares a distinct round");
            WorkflowTest.require(cases(second.root)==baseline+100&&Files.readString(second.root.resolve(oldCase)).equals(oldReply)&&Files.readString(first.root.resolve(oldCase)).equals(oldReply),"new round and retained original both preserve earlier source inquiries and replies");
            WorkflowTest.require(Files.readString(second.root.resolve("collaboration-staff.json")).equals(roster)&&Files.readString(second.root.resolve("operator-config.json")).contains("preserved")&&Files.readString(second.root.resolve("business-evidence/proof.txt")).contains("retained"),"staff accounts, configuration and business evidence carry forward");
            WorkflowTest.require(second.service.view().getAsJsonArray("inquiries").isEmpty()&&sources.get(1).writes==0&&timers.get(1).calls==1&&timers.get(1).delay==10000,"fresh round has zero new inquiries until its own 10 second timer fires");
            clock.now=clock.now.plusSeconds(10);timers.get(1).action.run();
            TimesaleAiFlowTest.await(second.service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),30);
            WorkflowTest.require(cases(second.root)==baseline+200&&sources.get(1).writes==100&&sources.getFirst().writes==100,"second distinct 100-case source cohort appends without losing the first");
            approved[0]=false;try{host.open(request(second.run()));throw new AssertionError("revoked replay must be rejected");}catch(AssertionError expected){WorkflowTest.require(!expected.getMessage().equals("revoked replay must be rejected"),"guard rejects before replacing current round");}
            WorkflowTest.require(host.round()==second&&!sources.get(1).closed&&sources.size()==2,"revocation keeps the current business workspace and creates no new source");
        }
        System.out.println("PASS host preparation creates zero, two fixed 30-second source cohorts, prior replies/staff/evidence preserved, original rounds retained, revocation preserves current round");
    }
}
