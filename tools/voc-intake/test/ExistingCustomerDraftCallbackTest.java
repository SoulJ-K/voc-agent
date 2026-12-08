import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Cached customer suggestions are separate from the immutable CRM/internal source. No external calls. */
public final class ExistingCustomerDraftCallbackTest {
    private ExistingCustomerDraftCallbackTest(){}
    private static void check(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    private static JsonObject editor(ResolutionWorkflow f,ResolutionWorkflow.Actor actor,String id)throws Exception{
        for(var raw:f.consoleList(actor).getAsJsonArray("cases")){var r=raw.getAsJsonObject();if(r.get("case_identity").getAsString().equals(id))return r.getAsJsonObject("draft_edit");}throw new AssertionError("case missing");
    }
    public static void main(String[] args)throws Exception{
        Path root=StaffManagementTest.fixture();var originals=new HashMap<Path,byte[]>();try(var files=Files.list(root.resolve("cases"))){for(var p:files.toList())originals.put(p,Files.readAllBytes(p));}originals.put(root.resolve("collaboration-staff.json"),Files.readAllBytes(root.resolve("collaboration-staff.json")));
        String id=ResolutionWorkflow.crmIdentity("500000000000001AAA");var row=ResolutionWorkflow.json("id",id,"customer","customer-verified","owner","주문팀","status","READY","body","주문 접수 여부를 확인해 주세요.","crm_subject","주문 문의 원제목","draft","직원용 내부 조사와 근거 원문","headline","확인 결과 준비","received_at",Instant.now().toString());row.add("crm_source",ResolutionWorkflow.json("Id","500000000000001AAA","CaseNumber","00000001"));row.add("history",new JsonArray());var completion=new JsonArray();completion.add(ResolutionWorkflow.json("id","Q1","need","ORDER_STATUS","status","CONFIRMED"));row.add("completion_check",completion);Path file=root.resolve("cases").resolve(id+".json");WorkLifecycle.persist(file,row);byte[] source=Files.readAllBytes(file);String bound=ReviewLedger.hash(row.toString());
        try(var flow=new ResolutionWorkflow(root,new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new AssertionError("no AI call");}))){
            var actor=flow.actor("order");var before=editor(flow,actor,id);check(before.get("text").getAsString().isEmpty(),"unconnected CRM does not expose internal draft");
            flow.enableSalesforceReplies(new ResolutionWorkflow.SalesforceReplyWriter(){
                public JsonObject publish(JsonObject r,ResolutionWorkflow.Actor a,JsonObject p){throw new AssertionError("draft read never publishes");}
                @Override public String customerDraft(JsonObject original){boolean current=bound.equals(ReviewLedger.hash(original.toString()));original.addProperty("draft","callback copy only");return current?"고객님, 주문 접수는 확인되었으며 추가 결제는 하지 않으셔도 됩니다.":"";}
            });
            var cached=editor(flow,actor,id);check(cached.get("text").getAsString().startsWith("고객님"),"read-only bound customer cache fills editor");check(cached.get("basis").equals(before.get("basis")),"callback does not change original scope/basis");check(Arrays.equals(source,Files.readAllBytes(file)),"read projection preserves original Case bytes");var request=ResolutionWorkflow.json("workflow_id",id,"basis",cached.get("basis").getAsString(),"text","직원이 검토·수정한 최종 고객 답변","save_id",UUID.randomUUID().toString());request.add("version",cached.get("version"));flow.saveDraft(actor,request);check(editor(flow,actor,id).get("text").getAsString().equals("직원이 검토·수정한 최종 고객 답변"),"human draft edit retains precedence over cache");check(Arrays.equals(source,Files.readAllBytes(file)),"saving separate draft preserves CRM and internal AI source");
            var changed=row.deepCopy();changed.addProperty("body","고객이 원문을 변경했습니다.");WorkLifecycle.persist(file,changed);check(editor(flow,actor,id).get("text").getAsString().isEmpty(),"source change invalidates cached and previous human suggestion");check(!editor(flow,actor,id).get("basis").equals(cached.get("basis")),"changed source changes existing basis");
            for(var old:originals.entrySet())check(Arrays.equals(old.getValue(),Files.readAllBytes(old.getKey())),"old cases and employees remain byte-identical");
        }
        System.out.println("PASS bound external customer draft, sparse CRM source, original basis/bytes, human edit precedence and stale-source rejection; external calls0");
    }
}
