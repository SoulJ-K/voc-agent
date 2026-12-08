import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Explicit host invocation only. No HTTP endpoint, ordinary poller, Salesforce writes or financial actions. */
public final class SyntheticOperationsRunner {
    static List<String> select(Path root,SyntheticOperations source,int limit,boolean failedOnly)throws Exception {
        var selected=new ArrayList<String>();
        for(String id:source.identities()){
            var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
            if(!failedOnly||row.has("simulation_review")&&VocIntake.string(row.getAsJsonObject("simulation_review"),"state").equals("FAILED"))selected.add(id);
        }
        return List.copyOf(selected.subList(0,Math.min(limit,selected.size())));
    }
    public static void main(String[] args)throws Exception {
        VocIntake.require(args.length==5||args.length==6&&args[5].equals("--failed"),"자료·가상 원본·대상 지문·상태 파일·최대 처리 수와 선택적 --failed 필요");
        Path root=VocInboxRunner.scratchPath(Path.of(args[0])),dataset=Path.of(args[1]),report=VocInboxRunner.scratchPath(Path.of(args[3]));
        var source=new SyntheticOperations(dataset);VocIntake.require(source.fingerprint.equals(args[2]),"검토한 가상 원본 지문 불일치");
        int limit=Integer.parseInt(args[4]);VocIntake.require(limit>=1&&limit<=132,"1~132건 실행 범위 필요");
        var ids=select(root,source,limit,args.length==6);
        for(String id:ids)source.read(VocInboxRunner.read(root.resolve("cases/"+id+".json")));
        System.setProperty("voc.model.transport","app-server");
        System.setProperty("voc.investigation.read-only","true");
        try(var channel=FileChannel.open(root.resolve(".simulation-worker.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            var lock=channel.tryLock();var first=new ResolutionWorkflow(root);var second=new ResolutionWorkflow(root);
            var model1=new CustomerIntakeConnection(root.resolve("simulation-ai/worker-1"),SyntheticOperations.PROMPT,60);
            var model2=new CustomerIntakeConnection(root.resolve("simulation-ai/worker-2"),SyntheticOperations.PROMPT,60);
            var pool=Executors.newFixedThreadPool(2)) {
            VocIntake.require(lock!=null,"가상 원본 조사 작업이 이미 실행 중입니다");
            var failures=new java.util.concurrent.atomic.AtomicInteger();var futures=new ArrayList<Future<Integer>>();
            var workflows=List.of(first,second);var models=List.of(model1,model2);
            for(int w=0;w<2;w++){final int index=w;futures.add(pool.submit(()->{
                int count=0;var workflow=workflows.get(index);var actor=workflow.actor("crm-intake");
                for(int i=index;i<ids.size();i+=2){String id=ids.get(i);
                    try {if(workflow.reviewSyntheticSources(actor,id,source,new ResolutionAgent.Adapter(ResolutionAgent.INVESTIGATION_LIVE,models.get(index))))count++;}
                    catch(Exception failure){failures.incrementAndGet();System.err.println("simulation_failed case="+id+" type="+failure.getClass().getSimpleName());}
                    var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));System.out.println("simulation_finished case="+row.getAsJsonObject("crm_source").get("CaseNumber").getAsString()+" state="+row.get("status").getAsString());
                }return count;
            }));}
            int started=0;for(var future:futures)started+=future.get();
            var counts=new TreeMap<String,Integer>();for(String id:ids){var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));counts.merge(VocIntake.string(row,"status"),1,Integer::sum);}
            var state=ResolutionWorkflow.json("updated_at",Instant.now().toString(),"fingerprint",source.fingerprint,"origin",SyntheticOperations.ORIGIN,"actions","READ_ONLY_LOCAL_REPLAY");
            state.addProperty("state",failures.get()==0?"COMPLETE":"PARTIAL");state.addProperty("targets",ids.size());state.addProperty("completed_this_run",started);state.addProperty("failures",failures.get());state.add("states",VocIntake.JSON.toJsonTree(counts));WorkLifecycle.persist(report,state);
            System.out.println("simulation_finished targets="+ids.size()+" completed="+started+" failed="+failures.get()+" states="+counts);
        }
    }
}
