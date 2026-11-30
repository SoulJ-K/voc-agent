import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** All accounts use the same newly received synthetic cases and the normal portal. */
public final class TeamQuestionsTest {
    static final String CASE="500000000000001", OTHER="500000000000002";
    static JsonObject payload(String target,String body) {
        JsonObject p=new JsonObject(); p.addProperty("case_identity",CASE);
        p.addProperty("id",UUID.randomUUID().toString());p.addProperty("target",target);p.addProperty("body",body);return p;
    }
    public static void main(String[] args) throws Exception {
        var fixture=SalesforceDiscoveryTest.fixture();
        boolean demo=args.length>0 && args[0].equals("demo");
        if(demo) {
            // Bound a fresh local preview before intake pins its configuration.
            var config=fixture.config().deepCopy();
            config.addProperty("expires_at",java.time.Instant.now().plusSeconds(7200).toString());
            WorkLifecycle.persist(fixture.settings(),config);
        }
        SalesforceDiscoveryTest.run(fixture,(settings,since)->SalesforceDiscoveryTest.page(
            fixture.first(),SalesforceDiscoveryTest.second(fixture)),scope->SalesforceConnectionTest.model());
        Path registry=InquiryCatalogTest.registry(fixture);
        if(demo) {
            ScreenReviewTest.humanFix(SalesforceDiscoveryTest.flow(fixture,CASE));
            for(String account:TeamQuestions.ACCOUNTS.keySet()) {
                var portal=InquiryPortal.forTeam(registry,account,VocWorkflowTest.TOOL);
                System.out.println(account+" "+portal.origin());
            }
            System.out.flush();new CountDownLatch(1).await();return;
        }
        var catalog=new InquiryCatalog(registry,"HUMAN-TEST-001");
        TeamQuestions order=new TeamQuestions(catalog,"order"),ship=new TeamQuestions(new InquiryCatalog(registry,"SHIPPING-TEST-001"),"shipping"),third=new TeamQuestions(new InquiryCatalog(registry,"PAYMENT-TEST-001"),"payment");
        JsonObject ask=payload("배송팀","단말에서 표시 상태를 확인해 주세요.");
        Path flow=SalesforceDiscoveryTest.flow(fixture,CASE);
        var stateBefore=VocWorkflow.load(flow);
        order.write(ask,false);order.write(ask,false);
        JsonObject answer=ask.deepCopy();answer.remove("target");answer.addProperty("body","단말 확인을 보고합니다.");
        var waiting=order.detail(CASE);
        var before=InquiryCatalogTest.hashes(registry);
        WorkflowTest.rejected(()->order.write(answer,true));
        WorkflowTest.rejected(()->third.write(answer,true));
        var forged=answer.deepCopy();forged.addProperty("author","배송팀 담당자");
        WorkflowTest.rejected(()->order.write(forged,true));
        var other=answer.deepCopy();other.addProperty("case_identity",OTHER);WorkflowTest.rejected(()->ship.write(other,true));
        WorkflowTest.require(before.equals(InquiryCatalogTest.hashes(registry)),"거부 후 모든 원장 지문 보존");
        WorkflowTest.require(waiting.equals(order.detail(CASE)) && waiting.getAsJsonArray("threads").size()==1 &&
            waiting.getAsJsonArray("threads").get(0).getAsJsonObject().get("status").getAsString().equals("답변 대기"),"질문 작성자·상태·담당과 후속 업무 불변");
        ship.write(answer,true);var once=InquiryCatalogTest.hashes(registry);ship.write(answer,true);
        WorkflowTest.require(once.equals(InquiryCatalogTest.hashes(registry)) && stateBefore.equals(VocWorkflow.load(flow)),"중복 답변 무변경 · 담당과 처리 상태 유지");
        var row=order.detail(CASE);var qs=row.getAsJsonArray("threads");
        WorkflowTest.require(qs.size()==1 && qs.get(0).getAsJsonObject().getAsJsonObject("answer").get("author").getAsString().equals("배송 담당자"),"정상 답변 한 건");
        WorkflowTest.require(third.list().getAsJsonArray("cases").isEmpty(),"제3팀 작업함 차단");
        WorkflowTest.rejected(()->third.detail(CASE));
        WorkflowTest.rejected(()->ship.detail(OTHER));
        ship.write(payload("주문팀","주문 접수 근거를 확인해 주세요."),false);
        WorkflowTest.require(order.detail(CASE).getAsJsonArray("threads").size()==2,"반대 방향 질문");
        var resumed=ScreenReviewTest.reply(flow,"team-result","CORRECTION_REPORTED");
        var item=resumed.getAsJsonArray("items").get(0).getAsJsonObject();
        item.add("message",qs.get(0).getAsJsonObject().getAsJsonObject("answer").get("body"));
        ScreenReview.accept(flow,"HUMAN-TEST-001");
        ScreenReview.handle(flow,"HUMAN-TEST-001",resumed);
        WorkflowTest.require("UNVERIFIED".equals(VocIntake.string(VocWorkflow.show(flow).getAsJsonObject("human_request"),"verification_status")),"원본 표시를 확인할 수 없는 보고는 미검증");
        System.out.println("PASS 양방향 질문·계정별 접근·타 문의 격리·작성자 판정·중복·거부 전후 전체 원장 지문");
    }
}
