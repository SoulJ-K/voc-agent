import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Internal read-only source worker. No HTTP route, credentials changes, CRM writes or customer delivery. */
public final class SalesforceSourceReviewRunner {
    static Map<String,JsonObject> selection(Path root,Path manifest,String digest) throws Exception {
        VocInboxRunner.scratchPath(root);VocInboxRunner.scratchPath(manifest);
        VocIntake.require(ReviewLedger.hash(Files.readString(manifest)).equals(digest),"승인한 원본 연결 대상 지문 불일치");
        var input=VocInboxRunner.read(manifest);VocIntake.fields(input,"schema_version","synthetic","records");
        VocIntake.require(WorkLedger.integer(input,"schema_version")==1&&NextAction.bool(input,"synthetic")&&input.get("records").isJsonArray(),"가상 원본 연결 범위 필요");
        var records=input.getAsJsonArray("records");VocIntake.require(!records.isEmpty()&&records.size()<=132,"132건 이내의 승인된 원본 연결 대상 필요");
        var out=new LinkedHashMap<String,JsonObject>();var localIds=new HashSet<String>();
        for(var raw:records){var binding=raw.getAsJsonObject();VocIntake.fields(binding,"case_identity","salesforce_id","case_number","body_sha256");
            String sf=VocIntake.string(binding,"salesforce_id"),id=VocIntake.string(binding,"case_identity");
            VocIntake.require(UUID.fromString(id).toString().equals(id)&&localIds.add(id),"중복된 내부 원본 연결 대상");
            SalesforceAdapter.identity(sf,"500");var row=VocInboxRunner.read(root.resolve("cases").resolve(id+".json"));
            VocIntake.require(VocIntake.string(row,"id").equals(id)&&row.has("historical_backfill")&&SalesforceCaseEvidence.caseId(row).equals(sf)&&
                row.getAsJsonObject("crm_source").get("CaseNumber").equals(binding.get("case_number"))&&
                ReviewLedger.hash(VocIntake.string(row,"body")).equals(VocIntake.string(binding,"body_sha256"))&&out.put(sf,row)==null,"현재 문의와 승인 대상의 원문·연결 불일치");
        }
        return out;
    }
    public static void main(String[] args) throws Exception {
        VocIntake.require(args.length==5&&Set.of("--snapshot","--once","--watch").contains(args[4]),"자료·대상 목록·지문·상태 파일·실행 모드 필요");
        Path root=VocInboxRunner.scratchPath(Path.of(args[0])),manifest=VocInboxRunner.scratchPath(Path.of(args[1])),report=VocInboxRunner.scratchPath(Path.of(args[3]));
        var selected=selection(root,manifest,args[2]);
        System.setProperty("voc.model.transport","app-server");System.setProperty("voc.investigation.case-sources","true");
        System.setProperty("voc.investigation.read-only","true");System.setProperty("voc.investigation.model-timeout-seconds","60");
        Files.createDirectories(root.resolve("case-evidence"));var source=Objects.requireNonNull(SalesforceCaseEvidence.fromHost(root));
        try(var channel=FileChannel.open(root.resolve(".case-source-worker.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            var lock=channel.tryLock();var first=new ResolutionWorkflow(root);var second=new ResolutionWorkflow(root);
            var pool=Executors.newFixedThreadPool(2);var refresh=Executors.newSingleThreadScheduledExecutor()){
            VocIntake.require(lock!=null,"원본 연결 작업이 이미 실행 중입니다");
            Path scopeFile=root.resolve("case-evidence/approved-scope.json");
            if(Files.exists(scopeFile))VocIntake.require(VocIntake.string(VocInboxRunner.read(scopeFile),"manifest_sha256").equals(args[2]),"기존 원본 연결 승인 범위를 자동으로 바꾸지 않습니다");
            else WorkLifecycle.persist(scopeFile,ResolutionWorkflow.json("manifest_sha256",args[2],"actions","READ_ONLY"));
            try{source.refresh(selected);}catch(Exception initialFailure){if(!args[4].equals("--watch"))throw initialFailure;}
            if(args[4].equals("--snapshot")){
                var snapshot=VocInboxRunner.read(root.resolve("case-evidence/state.json"));snapshot.addProperty("model_calls",0);WorkLifecycle.persist(report,snapshot);
                System.out.println("source_snapshot cases="+snapshot.get("cases")+" with_records="+snapshot.get("with_records")+" model_calls=0");return;
            }
            if(args[4].equals("--watch"))refresh.scheduleWithFixedDelay(()->{
                try{source.refresh(selection(root,manifest,args[2]));}
                catch(Exception failure){System.err.println("원본 갱신 실패 · 마지막 성공 자료와 구분하며 새 자동 조사를 보류합니다.");}
            },300,300,TimeUnit.SECONDS);
            var ids=new ArrayList<>(selected.values().stream().map(x->VocIntake.string(x,"id")).toList());
            var workflows=List.of(first,second);long cycles=0;
            do{
                selection(root,manifest,args[2]);var runs=new ArrayList<Future<Integer>>();var failures=new java.util.concurrent.atomic.AtomicInteger();
                var health=VocInboxRunner.read(root.resolve("case-evidence/state.json"));
                if(!VocIntake.string(health,"state").equals("CURRENT")){
                    var unavailable=ResolutionWorkflow.json("updated_at",Instant.now().toString(),"actions","READ_ONLY","state","SOURCE_UNAVAILABLE");unavailable.add("source_health",health);WorkLifecycle.persist(report,unavailable);
                    if(args[4].equals("--once"))break;Thread.sleep(5000);continue;
                }
                for(int worker=0;worker<2;worker++){
                    final int index=worker;runs.add(pool.submit(()->{
                        int started=0;var w=workflows.get(index);var actor=w.actor("crm-intake");
                        for(int i=index;i<ids.size();i+=2){
                            try{
                            String id=ids.get(i);boolean run=w.reviewConnectedSources(actor,id);if(run)started++;
                            var file=root.resolve("cases").resolve(id+".json");
                            while(VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING"))Thread.sleep(250);
                            if(run)System.out.println("source_review_finished case="+VocInboxRunner.read(file).getAsJsonObject("crm_source").get("CaseNumber").getAsString());
                            }catch(Exception unavailable){failures.incrementAndGet();System.err.println("원본 재조사 보류 · case="+ids.get(i)+" · "+unavailable.getClass().getSimpleName());}
                        }
                        return started;
                    }));
                }
                int started=0;for(var run:runs)started+=run.get();cycles++;
                var counts=new TreeMap<String,Integer>();int reviewed=0,missing=0;
                for(String id:ids){var row=VocInboxRunner.read(root.resolve("cases").resolve(id+".json"));String status=VocIntake.string(row,"status");counts.merge(status,1,Integer::sum);
                    if(row.has("source_review"))reviewed++;if(row.has("source_availability")&&VocIntake.string(row.getAsJsonObject("source_availability"),"status").equals("NO_MATCH"))missing++;
                }
                var state=ResolutionWorkflow.json("updated_at",Instant.now().toString(),"manifest_sha256",args[2],"mode",args[4],"actions","READ_ONLY");
                state.addProperty("cycles",cycles);state.addProperty("targets",ids.size());state.addProperty("started_this_cycle",started);state.addProperty("with_source_review",reviewed);state.addProperty("without_matching_records",missing);state.add("states",VocIntake.JSON.toJsonTree(counts));
                state.addProperty("unavailable_this_cycle",failures.get());
                state.add("source_health",VocInboxRunner.read(root.resolve("case-evidence/state.json")));WorkLifecycle.persist(report,state);
                System.out.println("source_cycle="+cycles+" targets="+ids.size()+" reviewed="+reviewed+" missing="+missing+" started="+started+" unavailable="+failures.get());
                if(args[4].equals("--once"))break;
                Thread.sleep(started==0?15000:5000);
            }while(Files.notExists(root.resolve("case-evidence/stop-review")));
        }
    }
}
