import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.time.Instant;

/** One newly discovered synthetic order with mismatched payment totals. */
public final class StaffCollaborationTest {
    static final String CASE = TeamQuestionsTest.CASE;
    static SalesforceDiscoveryTest.Fixture receive() throws Exception {
        var f = SalesforceDiscoveryTest.fixture();
        var target = f.config().getAsJsonArray("targets").get(0).getAsJsonObject();
        Path config = Path.of(VocIntake.string(target,"workflow_config"));
        var scenario = new VocWorkflowTest.Case(f.dir(),Path.of(VocIntake.string(target,"template")),config);
        VocWorkflowTest.origins(scenario, o -> o.getAsJsonObject("payment").addProperty("amount",19000));
        f.config().addProperty("expires_at",Instant.now().plusSeconds(7200).toString());
        f.first().addProperty("Subject",VocIntake.string(f.config(),"namespace")+": 점포 주문 금액과 결제 승인 금액이 다릅니다");
        f.first().addProperty("Description","점포 단말의 주문 금액과 결제 금액이 달라 배송팀의 현장 확인과 결제 내역 검토를 요청합니다.");
        WorkLifecycle.persist(f.settings(),f.config());
        SalesforceDiscoveryTest.run(f,(s,since)->SalesforceDiscoveryTest.page(f.first()),scope->SalesforceConnectionTest.model());
        return f;
    }
    static void check(boolean condition,String message){WorkflowTest.require(condition,message);}
    public static void main(String[] args) throws Exception {
        var f=receive();
        Path registry=InquiryCatalogTest.registry(f);
        if(args.length==1 && args[0].equals("preview")) {System.out.println(registry);return;}
        try(var order=InquiryPortal.forTeam(registry,"order",VocWorkflowTest.TOOL);
            var shipping=InquiryPortal.forTeam(registry,"shipping",VocWorkflowTest.TOOL);
            var payment=InquiryPortal.forTeam(registry,"payment",VocWorkflowTest.TOOL)) {
            var q=TeamQuestionsTest.payload("배송팀","현장 주문 금액을 확인해 주세요.");
            order.teams.write(q,false);
            var reply=q.deepCopy();reply.remove("target");reply.addProperty("body","점포 주문 금액은 18000원입니다.");
            shipping.teams.write(reply,true);
            WorkflowTest.rejected(()->payment.teams.detail(CASE));
            var row=order.teams.detail(CASE);
            check(NextAction.bool(row,"can_request_transfer"),"로그인한 주문팀에서 결제 이관 요청 가능");
            var body=new JsonObject();body.addProperty("case_identity",CASE);body.add("request_id",row.get("transfer_request_id"));
            var original=order.open(CASE);
            body.addProperty("due_at",Instant.now().plusSeconds(3600).toString());
            Path stop=Path.of(VocIntake.string(f.config(),"stop_file"));
            java.nio.file.Files.createFile(stop);
            check(change(order,"request",body)==403,"수신 중지 중 인계 금지");
            java.nio.file.Files.delete(stop);
            check(change(shipping,"request",body)==403 && change(order,"request",body)==200,"주문팀만 이관 요청");
            check(NextAction.bool(order.teams.detail(CASE),"my_work") && NextAction.bool(payment.teams.detail(CASE),"can_accept_transfer"),"수락 전 주문팀 책임·결제팀 수신");
            body.remove("due_at");
            check(change(shipping,"accept",body)==403 && change(payment,"accept",body)==200,"결제팀만 수락");
            row=payment.teams.detail(CASE);
            check(NextAction.bool(row,"my_work") && row.getAsJsonArray("threads").get(0).getAsJsonObject().get("answer").getAsJsonObject().get("body").equals(reply.get("body")),"새 담당팀이 전달된 질문·답변 이력 확인");
            check(!NextAction.bool(order.teams.detail(CASE),"my_work") && InquiryPortalTest.request(original,"GET","/api/view",null,null,null).statusCode()==403,"이전 담당의 열린 상세 권한 회수");
            check(payment.open(CASE)!=null,"현재 담당의 처리 상세 접근");
            var summary=VocWorkflow.show(SalesforceDiscoveryTest.flow(f,CASE));
            check(VocIntake.string(summary,"work_responsible_role").equals("PAYMENT_OPERATIONS") &&
                VocIntake.string(summary.getAsJsonObject("department_transfer"),"owner").equals(payment.teams.account.reviewer()),"장부 책임과 로그인한 인수자 일치");
            System.out.println("PASS staff-collaboration.same-case-question-reply-transfer-owner-and-permissions");
        }
    }
    static int change(InquiryPortal portal,String command,JsonObject body) throws Exception {
        return InquiryPortalTest.request(portal.origin(),"POST","/api/transfer-"+command,body,portal.token,portal.origin()).statusCode();
    }
}
