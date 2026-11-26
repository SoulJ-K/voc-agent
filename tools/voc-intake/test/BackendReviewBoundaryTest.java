import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** New synthetic inquiries only; never edits filters or calls live transports. */
public final class BackendReviewBoundaryTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static void inaccessible(WorkflowTest.Check check,String why) throws Exception {
        boolean denied=false;try {check.run();}catch(Exception expected) {denied=true;}ok(denied,why);
    }
    static void journal(String mode,boolean revoke) throws Exception {
        var f=InquiryCatalogTest.waiting();Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001"),other=SalesforceDiscoveryTest.flow(f,"500000000000002");
        var independent=InquiryCatalogTest.hashes(other);
        System.out.println("FIXTURE_ROOT "+f.dir());String base,detail;
        try(var portal=new InquiryPortal(InquiryCatalogTest.registry(f),"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
            base=portal.origin();String csrf=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));
            JsonObject select=InquiryPortalTest.payload("case_identity","500000000000001");
            detail=VocIntake.string(InquiryPortalTest.json(InquiryPortalTest.request(base,"POST","/api/open",select,csrf,base)),"url");
            ok(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null).statusCode()==200,"new connected inquiry opens before fault");
            JsonObject original=ScreenReview.read(flow.resolve("human-request.json"));
            Path log=ScreenReview.journal(flow),preserved=flow.resolve("preserved-journal.json");Files.move(log,preserved);
            switch(mode) {
                case "absent" -> { }
                case "directory" -> Files.createDirectory(log);
                case "link" -> Files.createSymbolicLink(log,preserved);
                case "corrupt" -> Files.writeString(log,"{}");
                default -> throw new AssertionError(mode);
            }
            if(revoke) {JsonObject p=ScreenReview.read(flow.resolve("screen-review-policy.json"));p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(flow.resolve("screen-review-policy.json"),p);}
            var before=InquiryCatalogTest.hashes(f.dir());long gets=ScreenReviewTest.http(flow,"GET"),posts=ScreenReviewTest.http(flow,"POST");JsonObject state=VocWorkflow.load(flow);
            JsonObject list=InquiryPortalTest.json(InquiryPortalTest.request(base,"GET","/api/view",null,null,null));
            ok(list.get("unavailable_count").getAsInt()==1 && list.getAsJsonArray("inquiries").size()==1,"E-S1 "+mode+" revoke="+revoke+": required journal must be unavailable, never legacy fallback");
            ok(!list.toString().contains(VocIntake.string(original,"request_id")) && !list.toString().contains(VocIntake.string(f.first(),"Subject")) && !list.toString().contains("500000000000001"),"hidden inquiry content and order row must not leak");
            JsonObject related=InquiryPortalTest.json(InquiryPortalTest.request(base,"POST","/api/related",InquiryPortalTest.payload("order_id","ORDER-TEST-001"),csrf,base));
            ok(related.getAsJsonArray("inquiries").size()==1 && !related.toString().contains("500000000000001"),"related search excludes hidden order row; independent same-order row stays");
            ok(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null).statusCode()==403 && InquiryPortalTest.request(detail,"GET","/",null,null,null).statusCode()==403,"already opened detail fails closed");
            ok(InquiryPortalTest.request(base,"POST","/api/open",select,csrf,base).statusCode()==403,"reopen fails closed");
            inaccessible(()->VocWorkflow.show(flow),"summary must not return stale request");inaccessible(()->InquirySummary.view(flow,null),"read-only service must not bypass journal");
            if(revoke) {boolean currentReadDenied=false;try {ScreenReview.request(flow,state);}catch(IllegalArgumentException denied) {currentReadDenied=denied.getMessage().contains("현재 화면 검토 서비스 권한");}ok(currentReadDenied,"current READ service policy is checked before unusable journal");}
            ok(gets==ScreenReviewTest.http(flow,"GET") && posts==ScreenReviewTest.http(flow,"POST") && state.get("ai_calls").equals(VocWorkflow.load(flow).get("ai_calls")),"fault reads perform zero model/transaction calls");
            ok(before.equals(InquiryCatalogTest.hashes(f.dir())) && independent.equals(InquiryCatalogTest.hashes(other)),"GETs leave all inquiry files and independent inquiry unchanged");
            System.out.println("PASS backend.E-S1-"+mode+"-revoke-"+revoke+"-portal-detail-related-zero-calls");
        }
        InquiryDashboardTest.closed(base);InquiryDashboardTest.closed(detail);
    }
    static void compatibility() throws Exception {
        var legacy=VocWorkflowTest.fixture();Path flow=VocWorkflow.start(legacy.input(),legacy.config(),legacy.dir().resolve("legacy"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
        ok(!ScreenReview.connected(flow) && !Files.exists(ScreenReview.journal(flow)) && VocWorkflow.show(flow).has("human_request") && !InquirySummary.view(flow,"HUMAN-TEST-001").getAsJsonObject("actions").get("report").getAsBoolean(),"true optional-policy-absent legacy remains readable without retroactive review");
        var other=VocWorkflowTest.fixture();JsonObject c=VocWorkflowTest.read(other.config());c.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(other.config(),c);VocWorkflowTest.origins(other,source->source.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001"));
        Path unrelated=VocWorkflow.start(other.input(),other.config(),other.dir().resolve("other-reason"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
        ok(!ScreenReview.connected(unrelated) && VocIntake.string(VocWorkflow.show(unrelated).getAsJsonObject("human_request"),"needed_action").equals("REQUEST_DISPLAY_EVIDENCE"),"optional screen policy does not turn other human requests into screen review");
        Path normal=ScreenReviewTest.fixture();ok(ScreenReview.connected(normal) && VocIntake.string(VocWorkflow.show(normal).getAsJsonObject("human_request"),"verification_status").equals("OPEN"),"bind -> original request -> initialize -> first summary succeeds");
        JsonObject p=ScreenReview.read(normal.resolve("screen-review-policy.json"));p.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(normal.resolve("screen-review-policy.json"),p);
        ok(InquirySummary.view(normal,"HUMAN-TEST-001").has("inquiry"),"service READ remains readable when only reviewer write permission is revoked");
        System.out.println("PASS backend.legacy-other-human-reason-first-save-service-read-not-reviewer-write");
    }
    static void connectedCrmPending() throws Exception {
        var f=InquiryPortalReflectionTest.fixture();Path flow=f.flow();System.out.println("FIXTURE_ROOT "+f.discovery().dir());System.out.println("ABSOLUTE_FAKE_SF "+f.fake());System.out.println("FAKE_SF_AUDIT "+f.audit());
        ScreenReview.accept(flow,"HUMAN-TEST-001");ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"crm-pending-report","CORRECTION_REPORTED"),new ScreenReview.Hooks(api->{throw new java.io.IOException("SYNTHETIC_READER_FAILURE");},()->{}));
        JsonObject state=VocWorkflow.load(flow);long gets=ScreenReviewTest.http(flow,"GET"),posts=ScreenReviewTest.http(flow,"POST");String base,detail;
        var catalog=new InquiryCatalog(InquiryCatalogTest.registry(f.discovery()),"HUMAN-TEST-001");
        try(var portal=InquiryPortalReflectionTest.configured(f)) {
            base=portal.origin();detail=InquiryPortalReflectionTest.open(portal,"500000000000001");String token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));long sf=Files.size(f.audit());
            for(String kind:List.of("QUESTION","JUDGEMENT")) {
                JsonObject r=ScreenReviewTest.reply(flow,"crm-pending-"+kind,kind);InquiryPortalReflectionTest.post(detail,token,"/api/reply",r);InquiryDashboardTest.reviewStatus(flow,catalog,"PENDING",false,"connected CRM "+kind);
                String journal=VocWorkflow.digest(ScreenReview.journal(flow));InquiryPortalReflectionTest.post(detail,token,"/api/reply",r);ok(journal.equals(VocWorkflow.digest(ScreenReview.journal(flow))),"connected CRM duplicate has no new event");InquiryDashboardTest.reviewStatus(flow,catalog,"PENDING",false,"connected duplicate "+kind);
            }
            ok(sf==Files.size(f.audit()) && InquiryPortalReflectionTest.posts(f)==0,"PENDING questions/notes/duplicates with a connected bridge invoke zero sf queries or POSTs");
        }
        InquiryDashboardTest.closed(base);InquiryDashboardTest.closed(detail);ok(gets==ScreenReviewTest.http(flow,"GET") && posts==ScreenReviewTest.http(flow,"POST") && state.get("ai_calls").equals(VocWorkflow.load(flow).get("ai_calls")),"connected passive replies have no business GET/POST or model");
        System.out.println("PASS backend.E-L1-connected-crm-pending-passive-duplicates-zero-sf-model-business-cleanup");
    }
    static void requiredSignals() throws Exception {
        for(String signal:List.of("marker","config")) {
            Path flow=ScreenReviewTest.fixture();System.out.println("FIXTURE_ROOT "+flow.getParent());Files.move(ScreenReview.journal(flow),flow.resolve("preserved-journal.json"));
            if(signal.equals("marker")) {JsonObject c=VocWorkflow.read(flow.resolve("config.json"));c.remove("screen_review_policy");WorkLifecycle.persist(flow.resolve("config.json"),c);}else {JsonObject r=ScreenReview.read(flow.resolve("human-request.json"));r.addProperty("response_handler_status","NOT_CONNECTED");WorkLifecycle.persist(flow.resolve("human-request.json"),r);}
            ok(ScreenReview.connected(flow),"required connection remains true from "+signal+" alone without journal");inaccessible(()->VocWorkflow.show(flow),"lost history never downgrades based on "+signal);
            System.out.println("PASS backend.required-connection-"+signal+"-independent-of-journal");
        }
    }
    static void safeExisting() throws Exception {
        ScreenReviewTest.noBlindApproval();ScreenReviewTest.questionAndDuplicate();ScreenReviewTest.scopeAndPermissions();
    }
    public static void main(String[] args) throws Exception {
        switch(args[0]) {case "compatibility" -> compatibility();case "crm-pending" -> connectedCrmPending();case "signals" -> requiredSignals();case "existing" -> safeExisting();default -> journal(args[0],Boolean.parseBoolean(args[1]));}
    }
}
