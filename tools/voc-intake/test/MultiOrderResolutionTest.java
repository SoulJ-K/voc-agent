import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Independent, synthetic two-order inquiry. No external service. */
public final class MultiOrderResolutionTest {
    private static JsonObject obj(String... fields){return ResolutionWorkflow.json(fields);}
    private static void check(boolean ok,String why){WorkflowTest.require(ok,why);}
    private static final String A="큰 옷은 소매가 풀렸어요", B="작은 옷은 아직 안 왔어요";
    private static final String STOCK="교환하지 말고 재고만 확인해 주세요", ETA="배송 위치와 도착 예정일을 알려 주세요";
    private static final String BODY=A+". "+B+". "+STOCK+". "+ETA+".";
    private static JsonObject review(){
        var review=obj("original",BODY,"context_ref","order:F-AMB-L");
        review.addProperty("fallback",false);
        var links=new JsonArray();var requests=new JsonArray();
        links.add(obj("ref","order:F-AMB-L","quote",A,"label","플리스 재킷 · L"));
        links.add(obj("ref","order:F-AMB-S","quote",B,"label","플리스 재킷 · S"));
        requests.add(obj("issue_quote",B,"desired_quote",ETA));
        requests.add(obj("issue_quote",A,"desired_quote",STOCK));
        review.add("confirmed_relationships",links);review.add("request_check",requests);
        return review;
    }
    private static JsonObject await(Path root,String id,int phase)throws Exception{
        for(int n=0;n<300;n++){
            var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
            if(row.get("model_phase").getAsInt()==phase&&!Set.of("RECEIVED","INVESTIGATING").contains(row.get("status").getAsString()))return row;
            Thread.sleep(20);
        }
        throw new AssertionError("조사 종료 대기 실패");
    }
    private static void table(Path p,String rows)throws Exception{
        Files.writeString(p,"{\"synthetic\":true,\"as_of\":\"2026-01-02T12:00:00+09:00\",\"records\":["+rows+"]}");
    }
    private static final String INVENTORY="""
        {"related_order_id":"F-AMB-L","reference":"INV-1","item":"플리스 재킷","size":"L","on_hand_units":11,"allocated_units":3,"available_units":8,
         "observed_at":"2026-01-02T10:30:00+09:00","reserved_for_this_exchange_units":0,"exchange_approved":false}
        """;
    private static final String CARRIER="""
        {"order_id":"F-AMB-S","reference":"TRACK-1","tracking":"T-S","events":[{"at":"2026-01-02T10:00:00+09:00","status":"IN_TRANSIT","location":"동부 센터"}],
          "delivery_estimate":{"published_at":"2026-01-02T11:00:00+09:00","start":"2026-01-03T13:00:00+09:00","end":"2026-01-03T15:00:00+09:00","guaranteed":false}}
        """;
    private static void checkPortalDraft(Path root,JsonObject row,Path inventory)throws Exception{
        var source=obj("Id","500000000000001AAA","Subject","가상 고객 문의");
        var wire=new ExistingCaseRepliesTest.Wire(source);
        var portal=row.deepCopy();
        portal.add("salesforce_case",source);
        try(var service=new ExistingCaseReplies(root,wire,"00D000000000001",Set.of(source.get("Id").getAsString()),()->{},java.time.Clock.systemUTC())){
            var view=new JsonObject();
            service.decorate(portal,view);
            check(row.get("draft").equals(view.get("customer_reply_draft")),"Salesforce 접수도 두 주문의 조사 초안을 그대로 표시");
            var pending=portal.deepCopy();
            pending.getAsJsonArray("completion_check").get(0).getAsJsonObject().addProperty("status","UNCONFIRMED");
            check(service.customerDraft(pending).isBlank(),"미확인 주문이 있으면 초안 숨김");
            var internal=portal.deepCopy();
            internal.addProperty("draft","내부 검토 전용");
            check(service.customerDraft(internal).isBlank(),"검증 결과와 다른 내부 초안 제외");
            var edited=portal.deepCopy();
            edited.addProperty("customer_reply_draft","담당자가 작성한 고객용 문장");
            check(service.customerDraft(edited).equals("담당자가 작성한 고객용 문장"),"직접 작성한 고객용 초안 보존");
            table(inventory,INVENTORY.replace("11","10").replace(":8",":7"));
            check(service.customerDraft(portal).isBlank(),"재고가 바뀌면 이전 초안 숨김");
            table(inventory,INVENTORY);
            check(wire.posts==0,"초안 조회 중 댓글 작성 금지");
        }
    }
    private static JsonObject staffView(ResolutionWorkflow flow,ResolutionWorkflow.Actor staff,String id)throws Exception {
        for(var raw:flow.consoleList(staff).getAsJsonArray("cases")){
            var row=raw.getAsJsonObject();
            if(id.equals(row.get("case_identity").getAsString()))return row;
        }
        throw new AssertionError("직원 문의를 찾지 못했습니다");
    }
    public static void main(String[] args)throws Exception{
        Path root=ResolutionPortalTest.fixture(),dir=root.resolve("systems"),inventory=dir.resolve("inventory.json"),carrier=dir.resolve("carrier-events.json");
        table(dir.resolve("shipment.json"),"{\"order_id\":\"F-AMB-S\",\"tracking\":\"T-S\",\"status\":\"IN_TRANSIT\"}");
        table(inventory,INVENTORY);table(carrier,CARRIER);
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->VocIntake.parseObject("""
            {"requests":[{"link":2,"request":1,"lookup":"DELIVERY"},{"link":1,"request":2,"lookup":"STOCK"}],"other_requests":false}
            """));
        try(var flow=new ResolutionWorkflow(root,model)){
            var customer=flow.actor("customer-ambiguous");
            for(int n=0;n<2;n++){
                if(n==1)table(carrier,CARRIER.replace("T-S","T-other"));
                var res=flow.submitReviewed(customer,obj("submission_id",UUID.randomUUID().toString(),"body",BODY,"context_ref","order:F-AMB-L"),review());
                var id=res.get("case_identity").getAsString();
                var row=await(root,id,1);
                if(n==0){
                    check("READY".equals(row.get("status").getAsString()),"두 주문 근거가 있을 때만 답변 준비: "+row.get("status"));
                    String draft=row.get("draft").getAsString();
                    check(draft.contains("8")&&draft.contains("동부 센터")&&draft.contains("13:00")&&draft.contains("15:00"),"원본의 수량·위치·예정 시간대");
                    check(ResolutionCompletion.complete(row)&&!row.has("operation"),"조회만 허용");
                    checkPortalDraft(root,row,inventory);
                    var staff=flow.actor("order");
                    var editor=staffView(flow,staff,id).getAsJsonObject("draft_edit");
                    String edited="직원이 검토한 구버전 안내\n"+draft;
                    var savedDraft=obj("workflow_id",id,"basis",editor.get("basis").getAsString(),
                        "text",edited,"save_id","draft-before-stock-change");
                    savedDraft.addProperty("version",0);
                    flow.saveDraft(staff,savedDraft);
                    String initialBasis=staffView(flow,staff,id).get("reply_basis").getAsString();
                    flow.publicReply(staff,obj("case_identity",id,"id",UUID.randomUUID().toString(),
                        "body",edited,"reply_basis",initialBasis));
                    table(inventory,INVENTORY.replace("11","10").replace(":8",":7"));
                    var stale=staffView(flow,staff,id);
                    var staleDraft=stale.getAsJsonObject("draft_edit");
                    check(!stale.get("can_public_reply").getAsBoolean()&&staleDraft.get("text").getAsString().isBlank()
                        &&staleDraft.get("history").getAsJsonArray().get(0).getAsJsonObject().get("text").getAsString().equals(edited),
                        "재고가 바뀌면 등록을 막고 직원 문안은 이력에 보존");
                    check(stale.get("can_recheck_order_evidence").getAsBoolean(),"현재 담당자의 재확인 허용");
                    boolean blocked=false;
                    try{flow.publicReply(staff,obj("case_identity",id,"id",UUID.randomUUID().toString(),"body",edited,"reply_basis",initialBasis));}
                    catch(IllegalArgumentException expected){blocked=true;}
                    check(blocked,"변경 전 재고 답변 차단");
                    blocked=false;
                    try{flow.recheckOrderEvidence(flow.actor("shipping"),obj("case_identity",id));}
                    catch(IllegalArgumentException expected){blocked=true;}
                    check(blocked,"다른 팀의 원본 재조사 거부");
                    var refreshed=flow.recheckOrderEvidence(staff,obj("case_identity",id));
                    var refreshedDraft=refreshed.getAsJsonObject("draft_edit");
                    check(refreshed.getAsJsonObject("completion").get("customer_delivery").getAsString().equals("NOT_RECORDED"),
                        "이전 근거로 보낸 답변만으로는 새 조사 결과를 안내한 것으로 보지 않음");
                    check(refreshed.get("can_public_reply").getAsBoolean()&&refreshedDraft.get("stale").getAsBoolean()
                        &&refreshedDraft.get("text").getAsString().contains("가용 재고는 7개"),"새 조사 결과로 답변 재개");
                    blocked=false;
                    try{flow.publicReply(staff,obj("case_identity",id,"id",UUID.randomUUID().toString(),"body",edited,"reply_basis",initialBasis));}
                    catch(IllegalArgumentException expected){blocked=true;}
                    check(blocked,"다른 창에서 만든 이전 근거의 답변 차단");
                    flow.publicReply(staff,obj("case_identity",id,"id",UUID.randomUUID().toString(),
                        "body",refreshedDraft.get("text").getAsString(),"reply_basis",refreshed.get("reply_basis").getAsString()));
                    Path file=root.resolve("cases/"+id+".json");
                    flow.lifecycle(staff,obj("case_identity",id,"id",UUID.randomUUID().toString(),"action","RECORD_RESULT",
                        "basis",ResolutionOperations.basis(VocInboxRunner.read(file)),"reason","재고 및 배송 결과 기록"));
                    var close=obj("case_identity",id,"id",UUID.randomUUID().toString(),"action","CLOSE_RESOLVED",
                        "basis",ResolutionOperations.basis(VocInboxRunner.read(file)),"reason","고객 안내 대조 완료");
                    table(carrier,CARRIER.replace("동부 센터","남부 센터"));blocked=false;
                    try{flow.lifecycle(staff,close);}catch(IllegalArgumentException expected){blocked=true;}
                    check(blocked&&!ResolutionOperations.closed(VocInboxRunner.read(file)),"위치 변경 시 마감 차단");
                    table(carrier,CARRIER);
                    flow.lifecycle(staff,close);
                    check(ResolutionOperations.closed(VocInboxRunner.read(file)),"동일 근거와 답변 및 결과 기록 검증 후 마감");
                }else{
                    for(int phase=1;phase<=4;phase++){
                        check("WAITING_TEAM".equals(row.get("status").getAsString())&&!ResolutionCompletion.complete(row),"다른 운송장과 보고만으로 완료 금지");
                        if(phase==4)table(carrier,CARRIER);
                        var payload=obj("case_identity",id,"task_id",row.getAsJsonObject("staff_task").get("id").getAsString(),"report","배송 자료 대조 "+phase);
                        var staff=flow.actor("shipping");
                        if(phase==1){
                            boolean denied=false;
                            try{flow.teamReport(flow.actor("order"),payload);}catch(IllegalArgumentException expected){denied=true;}
                            check(denied,"다른 팀 보고 거부");
                        }
                        flow.teamReport(staff,payload);
                        row=await(root,id,phase+1);
                    }
                    check("READY".equals(row.get("status").getAsString())&&row.getAsJsonArray("staff_reports").size()==4,"후속 보고 보존 및 독립 재조회");
                }
            }
        }
        System.out.println("PASS multi-order independent evidence, stale reply, tracking mismatch, follow-up reports");
    }
}
