import com.google.gson.*;
import java.nio.file.*;

public final class MultiDepartmentTest {
    static void run(boolean visible, boolean mismatch, boolean scoped) throws Exception {
        var fixture=VocWorkflowTest.fixture();
        JsonObject input=VocWorkflowTest.read(fixture.input());
        input.addProperty("description", scoped ? "점포에서 주문을 찾지 못했고 주문 금액과 결제 금액이 다릅니다." : "점포에 주문이 안 보이고 두 번 청구됐습니다.");
        WorkLifecycle.persist(fixture.input(),input);
        VocWorkflowTest.origins(fixture,source->{
            if(mismatch) source.getAsJsonObject("payment").addProperty("amount",19000);
            if(visible) for(String key:new String[]{"accepted_orders","visible_orders"})
                source.getAsJsonObject("merchant").getAsJsonArray(key).add("ORDER-TEST-001");
        });
        VocIntake.Transport model=model(input,scoped);
        Path flow=VocWorkflow.start(fixture.input(),fixture.config(),fixture.dir().resolve("flow"),VocWorkflowTest.TOOL,model);
        JsonObject summary=VocWorkflow.show(flow);
        if(scoped && !mismatch) {
            WorkflowTest.require("PAYMENT_COMPARISON_VERIFIED".equals(summary.getAsJsonObject("department_work").getAsJsonObject("payment").get("status").getAsString()),"원본 일치 확인");
            WorkflowTest.require(!summary.has("review_request") && summary.has("human_request") && !NextAction.bool(summary,"resolved"),"결제 검토 반복 없이 남은 화면 업무");
            WorkflowTest.require(VocWorkflowTest.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"선행 결과 확인 후 허용된 가상 접수");
            System.out.println("PASS verified payment comparison before authorized order action "+flow);
            return;
        }
        WorkflowTest.require("WAITING_HUMAN".equals(summary.get("status").getAsString()),"복합 문의 결제 검토에 도달해야 함: "+summary.get("error"));
        JsonObject departments=summary.getAsJsonObject("department_work");
        JsonObject order=departments.getAsJsonObject("order"),payment=departments.getAsJsonObject("payment");
        WorkflowTest.require(order.get("depends_on").equals(payment.get("work_id")) && !NextAction.bool(summary,"resolved"),"선행 업무·열린 문의");
        WorkflowTest.require(order.get("status").getAsString().equals(visible?"DISPLAY_VERIFIED":"AWAITING_PAYMENT_RESULT"),"개별 주문 상태");
        JsonObject before=VocWorkflow.load(flow);
        WorkflowTest.require("VOC_INTAKE".equals(payment.get("responsible_role").getAsString()),"결제 인수 전 접수 책임");
        try {
            ExecutionSafety.context(VocWorkflow.safetyInputs(flow,before));
            throw new AssertionError("결제 확인 전 개별 안전 검사 진입 금지");
        } catch(IllegalArgumentException held) {
            WorkflowTest.require(held.getMessage().contains("결제 검토 결과"),"동일 문의 선행조건을 개별 진입점에서도 확인");
        }
        WorkflowTest.rejected(()->VocWorkflow.acceptReview(flow,"UNASSIGNED"));
        WorkflowTest.require(before.equals(VocWorkflow.load(flow)),"권한 없는 인수 거부");
        JsonObject request=VocWorkflow.acceptReview(flow,"REVIEWER-TEST-001");
        WorkflowTest.require(request.get("payment_work_id").equals(payment.get("work_id")),"인수한 요청이 같은 결제 업무에 연결됨");
        String item=mismatch?"AMOUNT_REVIEW":"PAYMENT_CLAIM_REVIEW";
        JsonObject reply=new JsonObject(),row=new JsonObject();JsonArray items=new JsonArray();
        for(String key:new String[]{"request_id","work_id"}) reply.add(key,request.get(key));
        reply.addProperty("request_version",1);reply.addProperty("reply_id","report-1");
        row.addProperty("item_id",item);row.addProperty("kind","CORRECTION_REPORTED");row.addProperty("message","가상 검토 결과 보고");items.add(row);reply.add("items",items);
        var noModel=(VocIntake.Transport)(a,b,c)->{throw new AssertionError("미확인 결과 재개 금지");};
        JsonObject ack=VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,VocWorkflowTest.TOOL,noModel);
        WorkflowTest.require("WAITING_REMAINING_CONDITIONS".equals(ack.get("receipt_state").getAsString()),"결과보고만으로 선행 결과 완료 금지");
        WorkflowTest.require("EXISTING_REPLY_REFERENCE_NO_NEW_QUERY".equals(VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,VocWorkflowTest.TOOL,noModel).get("receipt_state").getAsString()),"재수신 보존");
        summary=VocWorkflow.show(flow);
        WorkflowTest.require("PAYMENT_OPERATIONS".equals(summary.getAsJsonObject("department_work").getAsJsonObject("payment").get("responsible_role").getAsString()),"실제 인수 뒤 책임 이동");
        WorkflowTest.require(VocWorkflowTest.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"결제 판단 전 재전송 없음");
        if(scoped && mismatch) {
            SyntheticOrderService.locked(WorkflowTest.orderBackend(flow),(service,file)->{
                service.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",18000);
                WorkLifecycle.persist(file,service);return null;
            });
            reply.addProperty("reply_id","corrected-report");
            JsonObject corrected=VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,VocWorkflowTest.TOOL,model);
            WorkflowTest.require("READ_ONLY_NEXT_ACTION_RECORDED".equals(corrected.get("receipt_state").getAsString()),"원본 재확인 후 기존 읽기 전용 재개");
            summary=VocWorkflow.show(flow);
            WorkflowTest.require("PAYMENT_COMPARISON_VERIFIED".equals(summary.getAsJsonObject("department_work").getAsJsonObject("payment").get("status").getAsString()),"검증한 결제 업무 완료");
            String outcome=VocIntake.string(summary.getAsJsonObject("payment_followup"),"outcome");
            WorkflowTest.require((visible?"ALREADY_ACCEPTED":"CHECKED_NOT_ACCEPTED").equals(outcome),"접수·전송 이력을 자동 대조");
            WorkflowTest.require(!NextAction.bool(summary,"resolved"),"결제 결과 확인으로 문의 자동 종결 금지");
            int expectedReceipts=visible?0:1;
            WorkflowTest.require(VocWorkflowTest.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==expectedReceipts,"기접수 주문 보존·미접수 주문은 정책에 따라 한 번만 접수");
            VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,VocWorkflowTest.TOOL,noModel);
            WorkflowTest.require(VocWorkflowTest.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==expectedReceipts,"같은 결제 보고 재수신은 추가 접수 없음");
        }
        JsonObject detail=InquirySummary.view(flow,"REVIEWER-TEST-001");
        WorkflowTest.require(detail.getAsJsonObject("summary").get("department_work").equals(summary.get("department_work")),"상세 조회의 업무 및 책임 보존");
        WorkflowTest.require(detail.getAsJsonObject("evidence").getAsJsonObject("receipt").get("visible").getAsBoolean()==visible,"실행 전 점포 조회와 상세 화면 표시 일치");
        if(!scoped && visible) WorkLifecycle.persist(Path.of(System.getenv("TMPDIR"),"multi-detail.json"),detail);
        System.out.println("PASS mixed visible="+visible+" mismatch="+mismatch+" scoped="+scoped+" "+flow);
    }
    static VocIntake.Transport model(JsonObject input,boolean scoped) {
        return (command,dir,timeout)->{
            if(!Files.exists(dir.resolve("input.json"))) return VocWorkflowTest.model().call(command,dir,timeout);
            JsonObject answer=VocWorkflowTest.read(VocWorkflowTest.TOOL.resolve("test/fixtures/intake-runner-001/live-run-1/response.json"));
            answer.add("voc_id",input.get("source_record_id").deepCopy());
            JsonArray codes=answer.getAsJsonArray("classifications");
            JsonObject order=codes.remove(0).getAsJsonObject(),payment=new JsonObject();
            payment.addProperty("code","PAYMENT_ISSUE");payment.addProperty("reason",input.get("description").getAsString());
            if(scoped) payment.addProperty("payment_scope","ORDER_PAYMENT_AMOUNT_CURRENCY");
            codes.add(payment);codes.add(order);
            JsonObject assignment=new JsonObject();assignment.addProperty("team","PAYMENT_OPERATIONS");assignment.addProperty("status","PROPOSED");
            answer.getAsJsonArray("assignments").add(assignment);
            WorkflowTest.emit(dir,answer,"synthetic-mixed-classification");
            return new VocIntake.CallResult(0,false);
        };
    }

    static void siblingBeforePaymentReport(boolean uncertain) throws Exception {
        var fixture=VocWorkflowTest.fixture();
        var tool=VocWorkflowTest.TOOL;
        VocWorkflowTest.origins(fixture,o->o.getAsJsonObject("payment").addProperty("amount",19000));
        JsonObject mixed=VocWorkflowTest.read(fixture.input());
        mixed.addProperty("source_record_id","VOC-MIXED-PAYMENT-001");
        mixed.addProperty("description","점포에 주문이 안 보이고 주문 금액과 결제 금액이 다릅니다.");
        Path mixedInput=fixture.dir().resolve("mixed.json");
        WorkLifecycle.persist(mixedInput,mixed);
        var model=model(mixed,true);
        Path first=VocWorkflow.start(mixedInput,fixture.config(),fixture.dir().resolve("mixed"),tool,model);
        JsonObject request=VocWorkflow.acceptReview(first,"REVIEWER-TEST-001");
        SyntheticOrderService.locked(WorkflowTest.orderBackend(first),(service,file)->{
            service.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",18000);
            WorkLifecycle.persist(file,service);return null;
        });
        var attempts=new java.util.concurrent.atomic.AtomicInteger();
        OrderResend.Wire wire=(service,method,payload)->{
            if(method.equals("POST")) {
                attempts.incrementAndGet();
                if(uncertain) throw new java.net.http.HttpTimeoutException("가상 전송 결과 미확인");
            }
            return service.call(method,payload);
        };
        Path second=VocWorkflow.start(fixture.input(),fixture.config(),fixture.dir().resolve("order"),tool,
            new VocWorkflow.Hooks(VocWorkflowTest.model(),wire,()->{}));
        JsonObject report=HumanReviewTest.reply(request,"corrected-amount","AMOUNT_REVIEW","CORRECTION_REPORTED");
        VocWorkflow.handleReview(first,"REVIEWER-TEST-001",report,tool,model);
        var summary=VocWorkflow.show(first);
        var followup=summary.getAsJsonObject("payment_followup");
        WorkflowTest.require(followup!=null,"다른 문의의 선행 전송도 자동 대조");
        WorkflowTest.require((uncertain?"PRIOR_ATTEMPT_UNCONFIRMED":"ALREADY_ACCEPTED").equals(VocIntake.string(followup,"outcome")),"선행 전송 결과에 맞는 대조 판단: "+followup);
        WorkflowTest.require(attempts.get()==1 && ScreenReviewTest.http(first,"POST")==0,"중복 문의의 전송은 한 번만 시도");
        var receipts=VocWorkflowTest.read(WorkflowTest.orderBackend(first).resolve("service.json")).getAsJsonArray("receipts");
        WorkflowTest.require(receipts.size()==(uncertain?0:1),"점포 접수증 확인");
        WorkflowTest.require(!summary.get("inquiry_id").equals(VocWorkflow.show(second).get("inquiry_id")),"문의별 업무 보존");
        System.out.println("PASS mixed payment report after previous "+(uncertain?"unconfirmed":"accepted")+" send");
    }

    public static void main(String[] args) throws Exception {
        run(true,true,true);run(false,true,true);run(false,false,false);run(false,false,true);run(true,true,false);
        siblingBeforePaymentReport(false);siblingBeforePaymentReport(true);
    }
}
