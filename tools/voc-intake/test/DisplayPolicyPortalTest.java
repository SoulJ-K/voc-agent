import com.google.gson.*;
import java.nio.file.*;

/** Synthetic intake through the portal, assignment, decision, and independent order visibility. */
public final class DisplayPolicyPortalTest {
    private static final String CASE="500000000000001", OWNER="POLICY-TEST-001";
    static SalesforceDiscoveryTest.Fixture received() throws Exception {
        var f=SalesforceDiscoveryTest.fixture();
        Path config=Path.of(VocIntake.string(f.config().getAsJsonArray("targets").get(0).getAsJsonObject(),"workflow_config"));
        Path catalog=f.dir().resolve("display-policy.json");
        Files.copy(VocWorkflowTest.DATA.resolve("trial-display-policy-registry.json"),catalog);
        JsonObject settings=VocWorkflow.read(config);
        settings.addProperty("display_policy_registry",catalog.toString());
        WorkLifecycle.persist(config,settings);
        SalesforceDiscoveryTest.run(f,(s,t)->SalesforceDiscoveryTest.page(f.first()),scope->SalesforceConnectionTest.model());
        return f;
    }
    static JsonObject get(String url) throws Exception {
        return InquiryPortalTest.json(InquiryPortalTest.request(url,"GET","/api/view",null,null,null));
    }
    static int post(String url,JsonObject body) throws Exception {
        var page=InquiryPortalTest.request(url,"GET","/",null,null,null);
        return InquiryPortalTest.request(url,"POST","/api/display-policy-decision",body,InquiryPortalTest.token(page),url).statusCode();
    }
    static int todo(InquiryPortal portal) throws Exception {
        return WorkLedger.integer(get(portal.origin()).getAsJsonObject("personal"),"response_required_count");
    }
    public static void main(String[] args) throws Exception {
        var f=received();Path registry=InquiryCatalogTest.registry(f),flow=SalesforceDiscoveryTest.flow(f,CASE);
        try(var policy=new InquiryPortal(registry,OWNER,VocWorkflowTest.TOOL);
            var reviewer=new InquiryPortal(registry,"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
            WorkflowTest.require(todo(policy)==1 && todo(reviewer)==0,"승인자 개인 작업함에만 결정 요청 표시");
            String url=policy.open(CASE),staff=reviewer.open(CASE);
            if(args.length>0 && args[0].equals("demo")) {
                System.out.println("DETAIL "+url);System.out.println("INBOX "+policy.origin()+"/#personal");
                System.out.println("STAFF "+staff);System.out.println("FLOW "+flow);System.out.flush();
                new java.util.concurrent.CountDownLatch(1).await();return;
            }
            var pending=get(url).getAsJsonObject("display_policy");
            JsonObject decision=new JsonObject();decision.add("request_id",pending.get("request_id"));
            decision.add("version",pending.get("version"));decision.addProperty("decision","APPROVE");
            long sends=ScreenReviewTest.http(flow,"POST");String before=VocWorkflow.digest(flow.resolve("state.json"));
            WorkflowTest.require(post(staff,decision)==403 && before.equals(VocWorkflow.digest(flow.resolve("state.json"))),"검토자의 승인 거부");
            WorkflowTest.require(post(url,decision)==200,"지정 승인자 응답");
            JsonObject view=get(url);
            WorkflowTest.require(VocIntake.string(view.getAsJsonObject("display_policy"),"status").equals("APPLIED")
                && NextAction.bool(view.getAsJsonObject("summary").getAsJsonObject("last_verified_facts"),"visible")
                && todo(policy)==0 && ScreenReviewTest.http(flow,"POST")==sends,"같은 문의에서 표시 확인, 작업함 정리, 주문 재전송 없음");
            WorkflowTest.require(view.has("customer_guidance_draft") && view.get("customer_guidance_draft").getAsString().contains("ORDER-TEST-001")
                && !view.has("customer_draft") && !get(staff).has("customer_draft"),"고객 안내 단계에서 자동 초안을 제공하고 편집 이력은 보호");
            System.out.println("PASS portal.policy-owner-inbox-authorized-decision-verified-same-order");
        }
    }
}
