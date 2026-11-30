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
    static void staleApproval(boolean visible) throws Exception {
        var f=received();
        Path flow=SalesforceDiscoveryTest.flow(f,CASE);
        try(var portal=new InquiryPortal(InquiryCatalogTest.registry(f),OWNER,VocWorkflowTest.TOOL)) {
            String url=portal.open(CASE);
            var old=get(url).getAsJsonObject("display_policy");
            var decision=new JsonObject();
            decision.add("request_id",old.get("request_id"));
            decision.add("version",old.get("version"));
            decision.addProperty("decision","APPROVE");
            long sends=ScreenReviewTest.http(flow,"POST");
            String registry=VocWorkflow.digest(f.dir().resolve("display-policy.json"));
            var originalRun=VocWorkflow.load(flow).get("screen_run");
            if(visible) ScreenReviewTest.humanFix(flow);
            else SyntheticDisplayService.locked(flow.resolve("display"),(screen,file)->{
                screen.getAsJsonObject("result").addProperty("evaluated_at",java.time.Instant.now().toString());
                WorkLifecycle.persist(file,screen);
                return null;
            });
            var token=InquiryPortalTest.token(InquiryPortalTest.request(url,"GET","/",null,null,null));
            var response=InquiryPortalTest.request(url,"POST","/api/display-policy-decision",decision,token,url);
            WorkflowTest.require(response.statusCode()==200,"승인 제출 자리에서 변경된 근거 재확인: visible="+visible);
            var data=InquiryPortalTest.json(response);
            WorkflowTest.require("EVIDENCE_REFRESHED".equals(VocIntake.string(data.getAsJsonObject("receipt"),"receipt_state")),"이전 결정 미적용 안내");
            var view=data.getAsJsonObject("view");
            WorkflowTest.require(registry.equals(VocWorkflow.digest(f.dir().resolve("display-policy.json")))
                && sends==ScreenReviewTest.http(flow,"POST") && !originalRun.equals(VocWorkflow.load(flow).get("screen_run")),"새 조회만 수행");
            if(visible) {
                WorkflowTest.require(!view.has("display_policy") && todo(portal)==0
                    && "READY_FOR_CLOSEOUT".equals(VocIntake.string(view.getAsJsonObject("summary"),"status"))
                    && NextAction.bool(view.getAsJsonObject("summary").getAsJsonObject("last_verified_facts"),"visible"),"접수·표시 확인 후 승인 종료");
            } else {
                var renewed=view.getAsJsonObject("display_policy");
                WorkflowTest.require("WAITING_APPROVAL".equals(VocIntake.string(renewed,"status")) && todo(portal)==1
                    && !old.get("request_id").equals(renewed.get("request_id"))
                    && !old.get("observed_at").equals(renewed.get("observed_at")),"새 요청과 조회 시각 표시");
                WorkflowTest.require(post(url,decision)==403,"기존 요청 재제출 차단");
                decision.add("request_id",renewed.get("request_id"));
                WorkflowTest.require(post(url,decision)==200 && todo(portal)==0,"새 근거로 별도 승인 가능");
            }
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].startsWith("stale-")) {staleApproval(args[0].equals("stale-visible"));return;}
        if(args.length==0) {staleApproval(true);staleApproval(false);}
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
