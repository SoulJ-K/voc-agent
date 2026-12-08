import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Bounded host command. The immutable manifest is selected by the operator, never by a browser. */
public final class SalesforceHistoricalBackfill {
    public static void main(String[] args) throws Exception {
        VocIntake.require(args.length==4,"자료 경로, 승인된 대상 목록, 대상 목록 SHA-256, 결과 경로 필요");
        Path root=VocInboxRunner.scratchPath(Path.of(args[0]));
        Path manifest=VocInboxRunner.scratchPath(Path.of(args[1]));
        Path report=VocInboxRunner.scratchPath(Path.of(args[3]));
        VocIntake.require(ReviewLedger.hash(Files.readString(manifest)).equals(args[2]),"승인 대상 목록 지문 불일치");
        var input=VocInboxRunner.read(manifest);
        VocIntake.fields(input,"schema_version","synthetic","records");
        VocIntake.require(WorkLedger.integer(input,"schema_version")==1&&NextAction.bool(input,"synthetic"),"승인된 가상 문의 목록 필요");
        VocIntake.require(input.get("records").isJsonArray(),"과거 문의 대상 배열 필요");
        var records=input.getAsJsonArray("records");var ids=new HashSet<String>();
        VocIntake.require(!records.isEmpty()&&records.size()<=145,"명시된 과거 문의 145건 이내만 처리합니다");
        for(var element:records){
            var row=element.getAsJsonObject();String id=VocIntake.string(row,"Id");
            ResolutionWorkflow.crmIdentity(id);
            VocIntake.require(ids.add(id)&&row.has("CaseNumber")&&row.has("Subject")&&row.has("Description")&&row.has("CreatedDate"),"대상 중복 또는 원문 누락");
        }
        System.setProperty("voc.model.transport","app-server");
        System.setProperty("voc.investigation.read-only","true");
        System.setProperty("voc.investigation.model-timeout-seconds","60");
        // Two bounded readers share the existing filesystem lock and never enqueue to the live new-intake poller.
        try(var channel=FileChannel.open(root.resolve(".historical-backfill.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            var lock=channel.tryLock();var first=new ResolutionWorkflow(root);var second=new ResolutionWorkflow(root);
            var executor=Executors.newFixedThreadPool(2)) {
            VocIntake.require(lock!=null,"과거 문의 처리가 이미 실행 중입니다");
            var results=new ConcurrentHashMap<String,JsonObject>();
            var workflows=List.of(first,second);var tasks=new ArrayList<Future<?>>();
            for(int worker=0;worker<2;worker++){
                final int selected=worker;tasks.add(executor.submit(()->{
                    try{
                        var workflow=workflows.get(selected);var actor=workflow.actor("crm-intake");
                        for(int i=selected;i<records.size();i+=2){
                            var original=records.get(i).getAsJsonObject();String sf=VocIntake.string(original,"Id");
                            String id=ResolutionWorkflow.crmIdentity(sf);Path file=root.resolve("cases/"+id+".json");
                            boolean existed=Files.exists(file);
                            if(!existed)workflow.ingestHistoricalSalesforce(actor,original);
                            var row=VocInboxRunner.read(file);
                            boolean resumed=existed && row.has("historical_backfill") &&
                                VocIntake.string(row,"status").equals("HELD") && WorkLedger.integer(row,"model_phase")<=2 &&
                                !row.has("operation") && !row.has("task") && !row.has("staff_task") &&
                                row.getAsJsonArray("model_history").asList().stream().noneMatch(e->VocIntake.string(e.getAsJsonObject(),"type").equals("APPLIED"));
                            if(resumed){workflow.resumeHistoricalInvestigation(id);row=VocInboxRunner.read(file);}
                            while(VocIntake.string(row,"status").equals("INVESTIGATING")){
                                Thread.sleep(250);row=VocInboxRunner.read(file);
                            }
                            var item=ResolutionWorkflow.json("case_number",VocIntake.string(original,"CaseNumber"),
                                "case_identity",id,"status",VocIntake.string(row,"status"),"owner",VocIntake.string(row,"owner"));
                            item.addProperty("existing_skipped",existed&&!resumed);
                            item.addProperty("validation_resumed",resumed);
                            item.addProperty("classified",row.has("classification"));
                            item.addProperty("model_mode",row.has("model_mode")?VocIntake.string(row,"model_mode"):"NONE");
                            results.put(sf,item);
                            synchronized(results){
                                var out=ResolutionWorkflow.json("updated_at",Instant.now().toString(),"manifest_sha256",args[2]);
                                out.addProperty("target_count",records.size());out.addProperty("finished_count",results.size());
                                out.add("results",VocIntake.JSON.toJsonTree(new TreeMap<>(results)));
                                WorkLifecycle.persist(report,out);
                                System.out.println("progress="+results.size()+"/"+records.size()+" case="+item.get("case_number").getAsString()+" status="+item.get("status").getAsString()+" classified="+row.has("classification"));
                            }
                        }
                    }catch(Exception failure){throw new CompletionException(failure);}
                }));
            }
            for(var task:tasks)task.get();
        }
    }
}
