import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Scoped replacement rounds with a synthetic CRM, timer and AI; no external calls. */
public final class SalesforceScopedResetRuntimeTest {
    private SalesforceScopedResetRuntimeTest() { }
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
        final String tag;final int round;final Path root;final Map<String,JsonObject> active,records=new LinkedHashMap<>();int writes,replies;boolean closed;
        Remote(int round,Path root,Map<String,JsonObject> active){this.root=root;this.active=active;this.round=round;tag="FASHION-TRIAL-REPLAY"+String.format(Locale.ROOT,"%08d",round);}
        @Override public synchronized JsonArray seedBatch(int from,int count,List<String> reports)throws Exception {
            WorkflowTest.require(!closed&&from==writes,"only the next approved source range is created");var result=new JsonArray();
            for(int i=from;i<from+count;i++){
                String id="500"+String.format(Locale.ROOT,"%015d",round*1000+i);var row=SalesforceAutoIntakeTest.make(id,Instant.now().toString());
                row.addProperty("Subject","["+tag+"] TS-"+i);row.addProperty("Description",reports.get(i));row.addProperty("Product__c",SalesforceTimesaleTransport.productFor(i,reports.get(i)));row.addProperty("CaseNumber","TEST-"+round+"-"+i);records.put(id,row);active.put(id,row);Path journal=root.resolve("salesforce-timesale/seeds/"+i);Files.createDirectories(journal);TimesaleStateStore.write(journal.resolve("attempt.json"),new JsonObject());TimesaleStateStore.write(journal.resolve("verified.json"),row);result.add(row.deepCopy());writes++;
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
    private static JsonObject open(TimesaleReplayHost host,ConsoleConnectedTest.StaffBrowser admin,int status)throws Exception {
        var response=StaffSessionTest.request(host.operations(),"/api/timesale/presentation/open",admin.cookie(),request(host.round().run()).toString(),host.round().app.presentationToken());
        WorkflowTest.require(response.statusCode()==status,"authenticated replay request returns "+status+" actual "+response.statusCode()+" "+response.body());return VocIntake.parseObject(response.body());
    }
    private static long cases(Path root)throws Exception {try(var paths=Files.list(root.resolve("cases"))){return paths.filter(p->p.toString().endsWith(".json")).count();}}
    private static Map<String,String> protectedRows(Path base)throws Exception {
        var result=new LinkedHashMap<String,String>();try(var paths=Files.list(base.resolve("cases"))){for(var path:paths.toList())result.put(path.getFileName().toString(),Files.readString(path));}return result;
    }
    private static void unchanged(Path root,Map<String,String> originals,String roster)throws Exception {
        for(var row:originals.entrySet())WorkflowTest.require(Files.readString(root.resolve("cases").resolve(row.getKey())).equals(row.getValue()),"original 149 Salesforce and 9 local inquiries remain unchanged");
        WorkflowTest.require(Files.readString(root.resolve("collaboration-staff.json")).equals(roster),"all 13 staff accounts remain unchanged");
    }
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){Path out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var roster=TimesaleStateStore.read(base.resolve("collaboration-staff.json"));roster.getAsJsonArray("staff").asList().removeIf(raw->raw.getAsJsonObject().get("account").getAsString().equals("staff-product-extra"));TimesaleStateStore.write(base.resolve("collaboration-staff.json"),roster);
        var active=new LinkedHashMap<String,JsonObject>();JsonObject template;try(var paths=Files.list(base.resolve("cases"))){template=TimesaleStateStore.read(paths.findFirst().orElseThrow());}
        for(int i=0;i<152;i++){
            var row=template.deepCopy();String id=UUID.randomUUID().toString();
            if(i<149){String external="500"+String.format(Locale.ROOT,"%015d",900000+i);id=ResolutionWorkflow.crmIdentity(external);var sourceRow=SalesforceAutoIntakeTest.make(external,Instant.now().toString());row.addProperty("source","SALESFORCE");row.add("crm_source",sourceRow);active.put(external,sourceRow);}
            row.addProperty("id",id);row.addProperty("body","보존 대상 가상 일반 문의 "+i);TimesaleStateStore.write(base.resolve("cases").resolve(id+".json"),row);
        }
        var originals=protectedRows(base);String originalRoster=Files.readString(base.resolve("collaboration-staff.json"));WorkflowTest.require(originals.size()==158&&roster.getAsJsonArray("staff").size()==13&&active.size()==149,"exact synthetic protected baseline: 149 Salesforce, 9 local, 13 staff");
        var clock=new Time();var timers=new ArrayList<Timer>();var sources=new ArrayList<Remote>();var archives=new ArrayList<Path>();boolean[] partial={false};
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","fictional-reset-password"),(directory,operations,customerOrigin)->{
            var model=ConsoleIntakeIntegrationTest.storeConsultationModel();var flow=new ResolutionWorkflow(directory,model);var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
            var service=new TimesaleDemoService(directory,flow,operations,customerOrigin,clock,new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
            var remote=new Remote(sources.size()+1,directory,active);sources.add(remote);var pipeline=new SalesforceTimesalePipeline(directory,flow,service,remote,SalesforceTimesalePipeline.products(),5,5);
            var timer=new Timer();timers.add(timer);var presentation=new TimesalePresentation(directory,service,clock,timer,pipeline::start);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
            return new TimesaleReplayHost.Round(directory,model,flow,customer,service,presentation,app,null,pipeline);
        },null,null,null,clock,false,true,()->{},previous->{
            var remote=sources.getLast();WorkflowTest.require(remote.closed,"all source work stops before reset starts");
            Path archive=container.resolve("reset-backup-"+archives.size()+".json");var backup=new JsonObject();backup.add("originals",VocIntake.JSON.toJsonTree(remote.records));backup.addProperty("reply_count",remote.replies);TimesaleStateStore.write(archive,backup);archives.add(archive);
            var deleted=new JsonArray();for(String id:remote.records.keySet()){active.remove(id);deleted.add(id);if(partial[0])break;}
            var receipt=new JsonObject();receipt.add("deleted_case_ids",deleted);receipt.addProperty("verified",!partial[0]);receipt.addProperty("archived",true);return receipt;
        })) {
            WorkflowTest.require(sources.size()==1&&sources.getFirst().writes==0&&timers.getFirst().calls==0&&active.size()==149,"host preparation never creates source records or starts a timer");
            var admin=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-admin","fictional-reset-password");
            open(host,admin,200);
            var oldRoots=new ArrayList<Path>();
            for(int round=0;round<3;round++){
                var current=host.round();oldRoots.add(current.root);WorkflowTest.require(cases(current.root)==158&&sources.get(round).writes==0&&timers.get(round).calls==1&&timers.get(round).delay==10000,"each replacement is empty and waits its own fixed 10 seconds");
                var response=StaffSessionTest.request(host.operations(),"/api/console",admin.cookie(),null,null);WorkflowTest.require(response.statusCode()==200&&JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonArray("cases").size()==158,"same signed-in cookie rebinds to the new empty round without losing its account");
                unchanged(current.root,originals,originalRoster);WorkflowTest.require(!Files.exists(current.root.resolve("salesforce-catalog-cache.json")),"deleted trial Cases cannot reappear from a copied catalog cache");
                clock.now=clock.now.plusSeconds(10);timers.get(round).action.run();
                TimesaleAiFlowTest.await(current.service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),30);
                WorkflowTest.require(active.size()==249&&cases(current.root)==258,"active scope stays at 149 protected plus exactly 100 current Salesforce trial Cases");
                if(round==0){current.service.approve(0);TimesaleAutomationTest.completed(current.service,100);var preview=current.service.bulkPreview("안녕하세요.","금액을 확인해 주세요.");current.service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());TimesaleAiFlowTest.await(current.service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30);}
                Files.writeString(current.root.resolve("salesforce-catalog-cache.json"),"fictional stale trial catalog");
                if(round<2){open(host,admin,200);WorkflowTest.require(active.size()==149&&sources.size()==round+2,"previous trial Cases are archived and removed before the next source exists");WorkflowTest.require(cases(current.root)==258,"old local inquiry originals are retained in their own round");}
            }
            WorkflowTest.require(archives.size()==2&&TimesaleStateStore.read(archives.getFirst()).get("reply_count").getAsInt()==100,"first source originals and all 100 reviewed replies stay backed up");
            for(Path old:oldRoots){unchanged(old,originals,originalRoster);WorkflowTest.require(cases(old)==258,"old round inquiries remain retained");}
            partial[0]=true;var retained=host.round();boolean held=open(host,admin,409).get("error").getAsString().contains("새 문의 유입을 시작하지 않았습니다");
            WorkflowTest.require(held&&host.round()==retained&&sources.size()==3&&timers.size()==3,"partial deletion never constructs or starts a fourth cohort");
            var state=TimesaleStateStore.read(container.resolve("replay-host.json"));WorkflowTest.require(state.getAsJsonArray("documents").get(3).getAsJsonObject().get("state").getAsString().equals("RESET_HELD"),"uncertain cleanup is durably and explicitly held");unchanged(retained.root,originals,originalRoster);
            var heldResponse=StaffSessionTest.request(host.operations(),"/api/console",admin.cookie(),null,null);WorkflowTest.require(heldResponse.statusCode()==503&&heldResponse.body().contains("새 문의 유입은 보류"),"failed reset stays visibly held and cannot reopen an old mutable portal");
        }
        System.out.println("PASS three scoped 100-case replacements, exact 149 Salesforce/9 local/13 staff protection, backups/replies/original rounds retained, stale cache excluded and partial cleanup holds next source");
    }
}
