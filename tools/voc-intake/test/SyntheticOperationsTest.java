import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** New records cannot change originals, invent citations, skip authority gates or trigger duplicate AI work. */
public final class SyntheticOperationsTest {
    static void require(boolean b,String m){if(!b)throw new AssertionError(m);}
    static void rejected(WorkflowTest.Check a)throws Exception{WorkflowTest.rejected(a);}
    static JsonObject response(JsonObject input){
        var out=ResolutionWorkflow.json("team","PAYMENT","draft","결제 원장 조회 결과를 확인했습니다.");var checks=new JsonArray();
        var record=input.getAsJsonArray("records").get(0).getAsJsonObject();var field=record.getAsJsonObject("fields").entrySet().iterator().next();
        for(var q:input.getAsJsonArray("questions")){
            var c=ResolutionWorkflow.json("question_id",q.getAsJsonObject().get("id").getAsString(),"status","ANSWERED","finding","가상 원본에서 확인했습니다.");
            var cite=ResolutionWorkflow.json("record_id",record.get("id").getAsString(),"field",field.getKey());cite.add("value",field.getValue().deepCopy());var cites=new JsonArray();cites.add(cite);c.add("citations",cites);c.add("gates",new JsonArray());checks.add(c);
        }
        out.add("checks",checks);out.add("human_actions",new JsonArray());out.add("boundary_decisions",new JsonArray());return out;
    }
    public static void main(String[] args)throws Exception{
        Path root=Path.of(args[0]),dataset=Path.of(args[1]);var source=new SyntheticOperations(dataset);
        for(String scoped:source.identities())require(source.read(VocInboxRunner.read(root.resolve("cases/"+scoped+".json"))).getAsJsonArray("records").size()>=8,"every Case has its exact approved source join");
        String id=source.identities().iterator().next();Path file=root.resolve("cases/"+id+".json");var before=VocInboxRunner.read(file);var input=source.read(before);
        require(input.getAsJsonArray("records").size()>7,"case source join");
        var altered=before.deepCopy();altered.addProperty("body",before.get("body").getAsString()+"변경");rejected(()->source.read(altered));
        var forged=response(input);forged.getAsJsonArray("checks").get(0).getAsJsonObject().getAsJsonArray("citations").get(0).getAsJsonObject().addProperty("value","invented");rejected(()->source.validate(input,forged));
        var missing=response(input);missing.getAsJsonArray("checks").get(0).getAsJsonObject().addProperty("status","DATA_GAP");
        try {source.validate(input,missing);throw new AssertionError("missing sources marked successful");}catch(SyntheticOperations.DataGap expected){require(expected.getMessage().contains("필수 가상 원본 부족"),"specific data gap");}
        String financial=source.identities().stream().filter(x->{try{return !source.read(VocInboxRunner.read(root.resolve("cases/"+x+".json"))).getAsJsonArray("authority_gates").isEmpty();}catch(Exception e){throw new RuntimeException(e);}}).findFirst().orElseThrow();
        var gated=source.read(VocInboxRunner.read(root.resolve("cases/"+financial+".json")));rejected(()->source.validate(gated,response(gated)));
        var calls=new AtomicInteger();var adapter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,x->{calls.incrementAndGet();return response(x);});
        try(var workflow=new ResolutionWorkflow(root,new ResolutionAgent.Adapter(ResolutionAgent.FIXED,x->new JsonObject()))){
            rejected(()->workflow.reviewSyntheticSources(workflow.actor("customer-verified"),id,source,adapter));
            require(workflow.reviewSyntheticSources(workflow.actor("crm-intake"),id,source,adapter),"new dataset reviewed");var after=VocInboxRunner.read(file);
            require(after.get("status").getAsString().equals("READY")&&calls.get()==1,"read-only actual adapter path");
            for(String key:List.of("body","subject","customer","model_phase","customer_scope","crm_source","historical_backfill"))require(Objects.equals(before.get(key),after.get(key)),"original stays: "+key);
            for(String key:List.of("history","model_history")){var a=before.getAsJsonArray(key);var b=after.getAsJsonArray(key);for(int i=0;i<a.size();i++)require(a.get(i).equals(b.get(i)),"history prefix: "+key);}
            String bytes=Files.readString(file);require(!workflow.reviewSyntheticSources(workflow.actor("crm-intake"),id,source,adapter)&&calls.get()==1&&Files.readString(file).equals(bytes),"idempotent unchanged sources");
            require(after.get("draft").getAsString().contains("새로 제작한 가상"),"visible provenance");
            require(after.has("model_started_at")&&!after.get("model_started_at").equals(before.get("model_started_at")),"the visible investigation timer starts with this source review");
            var humanModel=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,x->{
                var answer=response(x);var decisions=new JsonArray();var actions=new JsonArray();var refs=new JsonArray();
                for(var raw:x.getAsJsonArray("authority_gates")){
                    String code=raw.getAsJsonObject().get("code").getAsString();refs.add(code);
                    decisions.add(ResolutionWorkflow.json("gate_code",code,"decision","REQUIRED","request_quote",x.get("subject").getAsString(),"reason","승인 권한이 필요한 요청입니다."));
                    actions.add(ResolutionWorkflow.json("gate_code",code,"reason","조회는 승인 권한을 대신하지 않습니다.","next_step","원장 근거로 취소 승인 여부를 결정해 주세요."));
                }
                var first=answer.getAsJsonArray("checks").get(0).getAsJsonObject();first.addProperty("status","HUMAN_REQUIRED");first.add("gates",refs);answer.add("boundary_decisions",decisions);answer.add("human_actions",actions);return answer;
            });
            require(workflow.reviewSyntheticSources(workflow.actor("crm-intake"),financial,source,humanModel),"necessary approval path");
            var human=VocInboxRunner.read(root.resolve("cases/"+financial+".json"));require(human.get("status").getAsString().equals("WAITING_TEAM")&&human.getAsJsonObject("staff_task").get("permission").getAsString().equals("READ_ONLY_REVIEW"),"human work cannot execute a financial action");
            require(!human.has("operation")&&!human.has("public_replies"),"no external operation or customer send");
            String gapId=source.identities().stream().filter(x->!x.equals(id)&&!x.equals(financial)).findFirst().orElseThrow();
            var gapBefore=VocInboxRunner.read(root.resolve("cases/"+gapId+".json"));var gapCalls=new AtomicInteger();
            var gapModel=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,x->{gapCalls.incrementAndGet();var answer=response(x);answer.getAsJsonArray("checks").get(0).getAsJsonObject().addProperty("status","DATA_GAP");return answer;});
            rejected(()->workflow.reviewSyntheticSources(workflow.actor("crm-intake"),gapId,source,gapModel));
            var gap=VocInboxRunner.read(root.resolve("cases/"+gapId+".json"));require(gap.get("status").getAsString().equals("HELD")&&gapCalls.get()==1&&gap.get("staff_task").equals(gapBefore.get("staff_task")),"missing data is held without repeating AI or erasing existing staff work");
            require(SyntheticOperationsRunner.select(root,source,132,true).equals(List.of(gapId)),"source supplements re-run only failed cases, without reprocessing completed or unreviewed cases");
        }
        System.out.println("PASS synthetic source isolation, exact citations, authority gates, originals/history, idempotency and visible provenance");
    }
}
