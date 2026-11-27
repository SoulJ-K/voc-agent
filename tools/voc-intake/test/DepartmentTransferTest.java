import com.google.gson.*;
import java.nio.file.*;
import java.time.*;

public final class DepartmentTransferTest {
    static final String ORDER = "ORDER_READ_AGENT", PAYMENT = "REVIEWER-TEST-001";
    static String text(JsonObject row, String key) { return VocIntake.string(row,key); }
    static void check(boolean condition,String message) { WorkflowTest.require(condition,message); }

    public static void main(String[] args) throws Exception {
        for (String outcome : new String[]{"ACCEPTED","DECLINED","OVERDUE"}) {
            var c = VocWorkflowTest.fixture();
            JsonObject input = WorkflowTest.read(c.input());
            input.addProperty("source_record_id","VOC-TRANSFER-"+outcome);
            input.addProperty("subject","주문 금액과 결제 금액이 다릅니다");
            input.addProperty("description","점포 주문 금액과 결제 승인 금액이 달라 결제 내역 확인을 요청합니다. 주문 번호는 ORDER-TEST-001입니다.");
            WorkLifecycle.persist(c.input(),input);
            VocWorkflowTest.origins(c,o -> o.getAsJsonObject("payment").addProperty("amount",19000));
            Path flow = VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
            JsonObject before = VocWorkflow.show(flow);
            String id = text(before.getAsJsonObject("review_request"),"request_id");
            Instant start = Instant.now();
            Instant due = start.plusSeconds(3600);
            var clock = Clock.fixed(start,ZoneOffset.UTC);
            DepartmentTransfer.change(flow,"request",ORDER,id,due.toString(),clock);
            JsonObject pending = VocWorkflow.show(flow);
            check(text(pending,"work_responsible_role").equals("ORDER_OPERATIONS"),"수락 전 주문팀 책임");
            WorkflowTest.rejected(() -> DepartmentTransfer.change(flow,"decline",ORDER,id,"근거 부족",clock));
            WorkflowTest.rejected(() -> DepartmentTransfer.change(flow,"check",ORDER,id,"",clock));
            switch (outcome) {
                case "ACCEPTED" -> {
                    WorkflowTest.rejected(() -> VocWorkflow.acceptReview(flow,PAYMENT,new JsonPrimitive(id)));
                    try(var server=new InquiryServer(flow,PAYMENT,VocWorkflowTest.TOOL);
                        var client=java.net.http.HttpClient.newHttpClient()) {
                        JsonObject body=new JsonObject();
                        body.addProperty("scope","DEPARTMENT_TRANSFER");
                        body.add("work_id",before.get("work_id"));
                        body.addProperty("request_id",id);
                        body.add("request_version",before.getAsJsonObject("review_request").get("version"));
                        var post=java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.origin()+"/api/accept"))
                            .header("Content-Type","application/json").header("Origin",server.origin())
                            .header("X-VOC-Token",server.token)
                            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body.toString())).build();
                        for(int attempt=0;attempt<2;attempt++)
                            check(client.send(post,java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()==200,"화면 수락·중복 수락");
                    }
                }
                case "DECLINED" -> DepartmentTransfer.change(flow,"decline",PAYMENT,id,"결제 대조에 필요한 점포 영수증 누락",clock);
                default -> DepartmentTransfer.change(flow,"check",ORDER,id,"",Clock.fixed(due.plusSeconds(1),ZoneOffset.UTC));
            }
            JsonObject result = VocWorkflow.show(flow), transfer=result.getAsJsonObject("department_transfer");
            boolean accepted=outcome.equals("ACCEPTED");
            check(text(transfer,"status").equals(outcome),"이관 결과");
            check(text(result,"work_responsible_role").equals(accepted?"PAYMENT_OPERATIONS":"ORDER_OPERATIONS"),"업무 책임 부서");
            check(text(result.getAsJsonObject("review_request"),"followup_owner").equals(text(result,"work_responsible_role")),"후속 검토 책임 연결");
            check(text(transfer,"owner").equals(accepted?PAYMENT:ORDER),"장부의 현재 인수자");
            check(result.get("resolved").equals(new JsonPrimitive(false)) && result.get("action_id").isJsonNull(),"미해결·미송신");
            check(before.getAsJsonObject("review_request").get("observations").equals(result.getAsJsonObject("review_request").get("observations")),"조회 근거 보존");
            if (args.length==1) {
                String name=outcome.toLowerCase(java.util.Locale.ROOT);
                Path target=Path.of(args[0],name+".html");
                check(InquiryScreen.cli(new String[]{"export","--workflow-dir",flow.toString(),"--out",target.toString()},System.out,System.err)==0,"화면 내보내기");
                System.out.println("FLOW "+name+" "+flow);
            }
            System.out.println("PASS department-transfer."+outcome);
        }
    }
}
