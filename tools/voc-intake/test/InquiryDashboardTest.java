import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Only new scratch inquiries and synthetic transports; no live sf/model or filter edits. */
public final class InquiryDashboardTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static JsonObject view(InquiryCatalog c) throws Exception {
        try {return (JsonObject)Class.forName("InquiryDashboard").getDeclaredMethod("view",InquiryCatalog.class).invoke(null,c);}
        catch(ClassNotFoundException absent) {throw new AssertionError("대시보드 집계 투영이 없습니다",absent);}
    }
    static void received() throws Exception {
        var f=InquiryCatalogTest.received();var c=new InquiryCatalog(InquiryCatalogTest.registry(f),null);var before=InquiryCatalogTest.hashes(f.dir());JsonObject v=view(c),d=v.getAsJsonObject("dashboard"),p=v.getAsJsonObject("personal"),facet=v.getAsJsonObject("facets").getAsJsonObject("500000000000001");
        ok(v.getAsJsonArray("inquiries").equals(c.view().get("inquiries")),"기존 7필드 행 보존");
        ok(d.get("total_voc").getAsInt()==1 && d.get("total_works").getAsInt()==0 && d.get("resolution_unconfirmed").getAsInt()==1 && d.get("resolved").getAsInt()==0,"업무 없는 정상 수신은 미확인/미분류이며 해결 아님");
        ok(facet.getAsJsonArray("teams").isEmpty() && facet.getAsJsonArray("types").isEmpty() && facet.get("last_recorded_event_at").isJsonNull(),"수신만 된 문의의 부서/유형/이벤트를 만들지 않음");
        ok(p.get("assigned_voc_count").isJsonNull() && p.get("ownership_status").getAsString().equals("NOT_CONNECTED") && p.get("identity_mode").getAsString().equals("READ_ONLY"),"미연결 개인 배정을 0으로 둔갑하지 않음");
        ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"집계는 파일 무변경");System.out.println("PASS dashboard.received-seven-fields-unconfirmed-not-connected-readonly");
    }
    static JsonObject facet(JsonObject v) {return v.getAsJsonObject("facets").getAsJsonObject("500000000000001");}
    static void waiting() throws Exception {
        var f=InquiryCatalogTest.waiting();var before=InquiryCatalogTest.hashes(f.dir());JsonObject v=view(new InquiryCatalog(InquiryCatalogTest.registry(f),"HUMAN-TEST-001")),d=v.getAsJsonObject("dashboard"),x=facet(v);
        ok(d.get("total_voc").getAsInt()==2 && d.get("total_works").getAsInt()==2 && d.get("unresolved").getAsInt()==2 && d.get("human_wait").getAsInt()==2 && d.get("reflection_attention").getAsInt()==2,"검증된 하위 업무·미해결·사람대기·반영을 집계");
        ok(x.getAsJsonArray("teams").contains(new JsonPrimitive("ORDER_OPERATIONS")) && x.getAsJsonArray("types").contains(new JsonPrimitive("ORDER_VISIBILITY")) && !x.get("last_recorded_event_at").isJsonNull(),"저장된 배정/분류·실제 이벤트 시각 투영");
        ok(x.get("claimable_review").getAsBoolean() && !x.get("my_response_required").getAsBoolean(),"질문 가능은 내 응답 필요가 아니며 공용 검토만 인수 가능");
        ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"업무 집계 GET 무변경");System.out.println("PASS dashboard.validated-works-human-wait-event-and-claimable");
    }
    static void personal() throws Exception {
        var f=InquiryCatalogTest.waiting();Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");ScreenReview.accept(flow,"HUMAN-TEST-001");var c=new InquiryCatalog(InquiryCatalogTest.registry(f),"HUMAN-TEST-001");JsonObject x=facet(view(c));
        ok(x.get("my_review_accepted").getAsBoolean() && x.get("my_response_required").getAsBoolean() && !x.get("claimable_review").getAsBoolean(),"현재 권한 있는 검토 인수자는 내 검토·응답 필요에 연결");
        JsonObject s=VocWorkflow.load(flow),reply=ScreenReviewTest.reply(flow,"dashboard-pending","CORRECTION_REPORTED"),data=new JsonObject();Path evidence=Files.createDirectory(flow.resolve("runs/dashboard-pending"));data.addProperty("actor","HUMAN-TEST-001");data.add("policy",ScreenReview.policy(flow,s,"READ_SCREEN_REVIEW"));data.add("reply",reply);data.addProperty("evidence_directory",evidence.toString());ScreenReview.append(flow,s,"REPLY_RECEIVED",data);
        x=facet(view(c));ok(x.get("my_review_accepted").getAsBoolean() && !x.get("my_response_required").getAsBoolean(),"완료보고 검증대기 PENDING은 재보고 필요 아님");
        JsonObject policy=ScreenReview.read(flow.resolve("screen-review-policy.json"));policy.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(flow.resolve("screen-review-policy.json"),policy);
        x=facet(view(c));ok(!x.get("my_review_accepted").getAsBoolean() && !x.get("my_response_required").getAsBoolean(),"개인 검토 투영도 현재 권한 재검사");System.out.println("PASS dashboard.personal-accepted-response-pending-revoked");
    }
    static SalesforceDiscoveryTest.Fixture compoundFixture(boolean bind) throws Exception {
        var f=SalesforceDiscoveryTest.fixture();SalesforceDiscoveryTest.run(f,(s,t)->SalesforceDiscoveryTest.page(f.first()),scope->{var base=SalesforceConnectionTest.model();return (command,dir,timeout)->{var result=base.call(command,dir,timeout);if(Files.exists(dir.resolve("input.json"))) {JsonObject envelope=VocIntake.parseObject(Files.readString(dir.resolve("stdout.jsonl")).strip()),answer=VocIntake.parseObject(VocIntake.string(envelope,"text"));JsonObject code=new JsonObject();code.addProperty("code","PAYMENT_ISSUE");code.addProperty("reason","합성 복합문의의 결제 문의");answer.getAsJsonArray("classifications").add(code);JsonObject assignment=new JsonObject();assignment.addProperty("team","PAYMENT_OPERATIONS");assignment.addProperty("status","PROPOSED");answer.getAsJsonArray("assignments").add(assignment);WorkflowTest.emit(dir,answer,"synthetic-compound-classification");}return result;};});
        if(!bind) return f;
        // The current single-work engine holds compound automation. Bind its actually saved,
        // validated multi-work record as an explicit synthetic projection fixture, not engine completion.
        Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001"),record;
        try(var files=Files.walk(flow.resolve("work-records"))) {record=files.filter(p->p.toString().endsWith(".json")).findFirst().orElseThrow();}
        JsonObject saved=Investigator.read(record);WorkLedger.validateRecord(saved);JsonObject s=VocWorkflow.load(flow);s.addProperty("work_record",record.toString());s.add("inquiry_id",saved.get("inquiry_id"));s.add("work_id",saved.getAsJsonArray("works").get(0).getAsJsonObject().get("work_id"));VocWorkflow.event(flow,s,"SYNTHETIC_MULTI_WORK_BINDING");return f;
    }
    static void boundaries() throws Exception {
        var f=compoundFixture(true);var c=new InquiryCatalog(InquiryCatalogTest.registry(f),null);var before=InquiryCatalogTest.hashes(f.dir());JsonObject v=view(c),d=v.getAsJsonObject("dashboard");
        ok(d.get("total_voc").getAsInt()==1 && d.get("total_works").getAsInt()==2 && facet(v).getAsJsonArray("teams").size()==2 && d.getAsJsonArray("teams").size()==2 && d.getAsJsonArray("types").size()==2,"복합문의의 검증된 두 업무·부서·유형을 모두 포함");
        double shares=0;for(JsonElement group:d.getAsJsonArray("teams")) {JsonObject g=group.getAsJsonObject();shares+=g.get("share_percent").getAsDouble();ok(g.get("voc_count").getAsInt()==1 && g.get("work_count").getAsInt()==1 && g.get("unresolved_count").getAsInt()==1,"부서별 문의·업무·미해결 분리");}ok(shares==200.0 && d.get("share_notice").getAsString().contains("100%"),"복합문의 중복포함 비율과 주의문");ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"복합 집계도 무변경");
        Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");JsonObject state=VocWorkflow.load(flow);state.addProperty("status","READY_FOR_CLOSEOUT");VocWorkflow.event(flow,state,"SYMPTOM_CLEAR_NOT_CLOSED");d=view(c).getAsJsonObject("dashboard");ok(d.get("resolved").getAsInt()==0 && d.get("unresolved").getAsInt()==1,"마무리 준비는 해결 확정 아님");
        JsonObject record=Investigator.read(Path.of(VocIntake.string(state,"work_record")));record.getAsJsonArray("works").get(0).getAsJsonObject().addProperty("assigned_team","PAYMENT_OPERATIONS");WorkLifecycle.persist(Path.of(VocIntake.string(state,"work_record")),record);v=view(c);ok(v.getAsJsonArray("inquiries").isEmpty() && v.get("unavailable_count").getAsInt()==1 && v.getAsJsonObject("dashboard").get("total_voc").getAsInt()==0,"손상 업무 연결은 정상 미분류나 분모에 넣지 않음");
        System.out.println("PASS dashboard.compound-shares-closeout-not-resolved-corrupt-isolation");
    }
    static void unbound() throws Exception {var f=compoundFixture(false);JsonObject v=view(new InquiryCatalog(InquiryCatalogTest.registry(f),null));ok(v.getAsJsonArray("inquiries").isEmpty() && v.get("unavailable_count").getAsInt()==1,"이미 저장된 업무의 연결 유실을 정상 미분류·미배정으로 숨기지 않음");System.out.println("PASS dashboard.unbound-saved-work-is-not-normal-unclassified");}
    static void closed(String url) throws Exception {
        try(var socket=new java.net.Socket()) {socket.connect(new java.net.InetSocketAddress("127.0.0.1",java.net.URI.create(url).getPort()),500);throw new AssertionError("owned server still listening: "+url);}catch(java.io.IOException expected) { /* listener closed */ }
    }
    static void reviewStatus(Path flow,InquiryCatalog catalog,String expected,boolean responseRequired,String why) throws Exception {
        JsonObject request=ScreenReview.request(flow,VocWorkflow.load(flow)),v=view(catalog),f=facet(v);
        ok(VocIntake.string(request,"verification_status").equals(expected),why+": verification must stay "+expected+", got "+request.get("verification_status"));
        ok(f.get("my_review_accepted").getAsBoolean() && f.get("my_response_required").getAsBoolean()==responseRequired && v.getAsJsonObject("personal").get("response_required_count").getAsInt()==(responseRequired?1:0),why+": dashboard response obligation");
    }
    /** PENDING is created by a legal reader failure, never by changing the external filter. */
    static void pendingSequence(String firstKind) throws Exception {
        var f=InquiryCatalogTest.waiting();Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");System.out.println("FIXTURE_ROOT "+f.dir());
        ScreenReview.accept(flow,"HUMAN-TEST-001");var catalog=new InquiryCatalog(InquiryCatalogTest.registry(f),"HUMAN-TEST-001");
        reviewStatus(flow,catalog,"OPEN",true,"before first report");
        int[] reads={0};JsonObject report=ScreenReviewTest.reply(flow,"pending-report","CORRECTION_REPORTED");
        ScreenReview.handle(flow,"HUMAN-TEST-001",report,new ScreenReview.Hooks(api->{reads[0]++;throw new java.io.IOException("SYNTHETIC_READER_FAILURE_NO_FILTER_CHANGE");},()->{}));
        ok(reads[0]==1 && VocIntake.string(VocWorkflow.load(flow),"status").equals("WAITING_HUMAN"),"legal failed-read seam actually reached");reviewStatus(flow,catalog,"PENDING",false,"held report");
        JsonObject state=VocWorkflow.load(flow);long gets=ScreenReviewTest.http(flow,"GET"),posts=ScreenReviewTest.http(flow,"POST");String backend=VocWorkflow.digest(flow.resolve("backend/service.json")),display=VocWorkflow.digest(flow.resolve("display/display.json"));
        String base,detail;
        try(var portal=new InquiryPortal(InquiryCatalogTest.registry(f),"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
            base=portal.origin();String csrf=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));
            detail=VocIntake.string(InquiryPortalTest.json(InquiryPortalTest.request(base,"POST","/api/open",InquiryPortalTest.payload("case_identity","500000000000001"),csrf,base)),"url");String token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));
            for(String kind:List.of(firstKind,firstKind.equals("QUESTION")?"JUDGEMENT":"QUESTION")) {
                JsonObject reply=ScreenReviewTest.reply(flow,"pending-"+kind,kind);ok(InquiryPortalTest.request(detail,"POST","/api/reply",reply,token,detail).statusCode()==200,"reply receipt succeeds");
                reviewStatus(flow,catalog,"PENDING",false,"E-L1 after "+kind);
                JsonObject current=InquiryPortalTest.json(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null));ok(VocIntake.string(current.getAsJsonObject("summary").getAsJsonObject("human_request"),"verification_status").equals("PENDING"),"HTTP current request preserves pending");
                if(kind.equals("QUESTION")) ok(current.has("explanation") && !NextAction.bool(current.getAsJsonObject("explanation"),"new_query_performed"),"question only explains historical evidence");
                String journal=VocWorkflow.digest(ScreenReview.journal(flow));ok(InquiryPortalTest.request(detail,"POST","/api/reply",reply,token,detail).statusCode()==200 && journal.equals(VocWorkflow.digest(ScreenReview.journal(flow))),"same reply_id is not recorded again");reviewStatus(flow,catalog,"PENDING",false,"duplicate "+kind);
            }
            ok(InquiryPortalTest.request(detail,"POST","/api/reply",report,token,detail).statusCode()==200,"duplicate held completion report receipt");reviewStatus(flow,catalog,"PENDING",false,"duplicate held completion report");
        }
        closed(base);closed(detail);
        ok(state.get("ai_calls").equals(VocWorkflow.load(flow).get("ai_calls")) && gets==ScreenReviewTest.http(flow,"GET") && posts==ScreenReviewTest.http(flow,"POST") && backend.equals(VocWorkflow.digest(flow.resolve("backend/service.json"))) && display.equals(VocWorkflow.digest(flow.resolve("display/display.json"))),"passive replies make zero model/new business GET/POST and never change filters");
        System.out.println("PASS dashboard.E-L1-pending-"+firstKind.toLowerCase(Locale.ROOT)+"-note-question-duplicates-zero-query-model-crm-cleanup");
    }
    static void passiveStates() throws Exception {
        var f=InquiryCatalogTest.waiting();Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");ScreenReview.accept(flow,"HUMAN-TEST-001");var c=new InquiryCatalog(InquiryCatalogTest.registry(f),"HUMAN-TEST-001");
        for(String kind:List.of("QUESTION","JUDGEMENT")) {ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"open-"+kind,kind));reviewStatus(flow,c,"OPEN",true,"open "+kind);}
        ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"not-fixed","CORRECTION_REPORTED"));reviewStatus(flow,c,"UNVERIFIED",true,"normal unchanged filter report");
        for(String kind:List.of("QUESTION","JUDGEMENT")) {JsonObject reply=ScreenReviewTest.reply(flow,"unverified-"+kind,kind);ScreenReview.handle(flow,"HUMAN-TEST-001",reply);reviewStatus(flow,c,"UNVERIFIED",true,"unverified "+kind);ScreenReview.handle(flow,"HUMAN-TEST-001",reply);reviewStatus(flow,c,"UNVERIFIED",true,"duplicate unverified "+kind);}
        System.out.println("PASS dashboard.open-and-normal-unverified-survive-passive-replies");
    }
    public static void main(String[] args) throws Exception {String mode=args.length==0?"all":args[0];switch(mode) {case "pending-question" -> pendingSequence("QUESTION");case "pending-judgement" -> pendingSequence("JUDGEMENT");case "passive-states" -> passiveStates();case "waiting" -> waiting();case "personal" -> personal();case "boundaries" -> boundaries();case "unbound" -> unbound();default -> {received();waiting();personal();boundaries();unbound();}}}
}
