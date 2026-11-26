import com.google.gson.*;
import java.nio.file.*;

/** New local synthetic inquiries only; never invokes humanFix or a live model. */
public final class InquiryCloseoutAssessmentTest {
    static void ok(boolean yes,String why) {WorkflowTest.require(yes,why);}
    static JsonObject assessment(Path root) throws Exception {
        return InquiryCloseoutAssessment.assess(root,VocIntake.string(VocWorkflow.load(root),"workflow_id"));
    }
    static void deliveryAbsence() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject result=assessment(root);
        String status=result.has("customer_delivery")?VocIntake.string(result.getAsJsonObject("customer_delivery"),"status"):
            VocIntake.string(result,"customer_response_status");
        ok(status.equals("UNKNOWN"),"미발송 명시기록 부재: 기존 NOT_SENT 기본값을 발송 사실로 확정하면 안 됨; actual="+status);
        System.out.println("PASS closeout.delivery-absence-is-unknown-not-legacy-not-sent");
    }
    static void pendingAssessment() throws Exception {
        Path root=ScreenReviewTest.fixture();var before=InquirySummaryTest.fingerprint(root);long gets=ScreenReviewTest.http(root,"GET"),posts=ScreenReviewTest.http(root,"POST");
        JsonObject result=assessment(root);
        ok(result.has("symptom"),"저장된 접수와 최초 증상·남은 일을 나누는 실제 완료판단이 필요");
        ok(VocIntake.string(result.getAsJsonObject("symptom"),"status").equals("UNRESOLVED"),"접수됐지만 안 보임은 미해결");
        ok(result.getAsJsonObject("symptom").getAsJsonArray("evidence").get(0).getAsString().endsWith("#/origins/merchant"),"미표시 판단도 접수증 대신 실제 접수·표시 목록을 근거로 연결");
        ok(VocIntake.string(result.getAsJsonObject("automatic_work"),"status").equals("WAITING_HUMAN"),"자동업무 대기와 증상 분리");
        ok(result.getAsJsonObject("automatic_work").has("recorded_progress") && !result.getAsJsonObject("automatic_work").getAsJsonArray("recorded_progress").isEmpty(),"기존 확인된 단계·시각을 같은 판단에서 함께 반환");
        ok(VocIntake.string(result.getAsJsonObject("human_work"),"status").equals("OPEN"),"현재 검토 이력 재사용");
        ok(VocIntake.string(result.getAsJsonObject("customer_draft"),"status").equals("UNAVAILABLE"),"검토자 없는 읽기는 실제 초안 계약의 현재 열람불가이며 미작성·미연결 단정 금지");
        ok(VocIntake.string(result.getAsJsonObject("crm_reflection"),"status").equals("NOT_CONNECTED"),"CRM 미연결은 업무실패 아님");
        ok(VocIntake.string(result.getAsJsonObject("case_closeout"),"status").equals("UNKNOWN"),"Case 종료를 READY와 혼동 금지");
        ok(!NextAction.bool(result,"overall_success") && VocIntake.string(result,"closeout_decision").equals("NOT_DETERMINED"),"종료 정책 임의 확정 없음");
        for(String key:java.util.List.of("symptom","automatic_work","human_work","external_work","customer_draft","customer_delivery","crm_reflection","case_closeout")) {
            JsonObject section=result.getAsJsonObject(key);ok(section.has("evidence") && section.has("observed_at") && section.has("next_action") && section.has("reason"),key+" 근거·관측시각·다음행동 필수");
        }
        ok(before.equals(InquirySummaryTest.fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET") && posts==ScreenReviewTest.http(root,"POST"),"읽기는 업무/HTTP/파일 변경 없음");
        System.out.println("PASS closeout.pending-separates-eight-axes-and-readonly");
    }
    static void parentLinkDenied() throws Exception {
        Path root=ScreenReviewTest.fixture(),outside=root.getParent().resolve("moved-work-records");
        Files.move(root.resolve("work-records"),outside);Files.createSymbolicLink(root.resolve("work-records"),outside);
        boolean denied=false;try {assessment(root);}catch(Exception failure) {denied=true;}
        ok(denied,"증거 부모 symlink에서 과거 업무·문의 내용 노출 금지");
        System.out.println("PASS closeout.symlink-parent-is-denied-before-content");
    }
    static Path initiallyVisible() throws Exception {
        var c=VocWorkflowTest.fixture();VocWorkflowTest.origins(c,source->{
            source.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");
            source.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");
        });
        // Initial synthetic data, not a filter modification or human correction simulation.
        return VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
    }
    static void visibleWithoutDispatch() throws Exception {
        Path root=initiallyVisible();JsonObject result=assessment(root);
        ok(VocIntake.string(result.getAsJsonObject("symptom"),"status").equals("RESOLVED"),"송신하지 않은 이미 표시된 주문도 독립 관측·원래 조사 결속으로 증상만 해소 판단");
        ok(!NextAction.bool(result,"overall_success") && VocIntake.string(result.getAsJsonObject("customer_delivery"),"status").equals("UNKNOWN"),"표시 확인은 고객 안내·종결 성공 아님");
        ok(ScreenReviewTest.http(root,"POST")==0,"초기 표시 상황은 새 주문 POST 없음");
        ok(result.getAsJsonObject("symptom").getAsJsonArray("evidence").get(0).getAsString().endsWith("#/origins/merchant"),"증상 근거는 실제 접수·표시 목록 위치");
        for(JsonElement ref:result.getAsJsonObject("human_work").getAsJsonArray("evidence")) ok(Files.exists(root.resolve(ref.getAsString().split("#",2)[0])),"사람 요청 없는 문의에 없는 검토 장부 참조 발명 금지");
        System.out.println("PASS closeout.initial-visible-no-dispatch-is-only-symptom-resolved");
    }
    static void cliEntry() throws Exception {
        Path command=VocWorkflowTest.TOOL.resolve("closeout-assessment.sh");
        ok(Files.isRegularFile(command),"문서가 아니라 실제 전용 읽기 CLI가 필요");
        Path root=ScreenReviewTest.fixture();var before=InquirySummaryTest.fingerprint(root);
        ProcessBuilder builder=new ProcessBuilder("bash",command.toString(),"show","--workflow-dir",root.toString(),"--workflow-id",VocIntake.string(VocWorkflow.load(root),"workflow_id"));
        Process child=builder.start();String stdout=new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),stderr=new String(child.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        ok(child.waitFor()==0 && stderr.isBlank(),"실제 wrapper는 경고 없는 exit0: "+stderr);
        JsonObject result=VocIntake.parseObject(stdout);ok(VocIntake.string(result.getAsJsonObject("symptom"),"status").equals("UNRESOLVED"),"실제 wrapper JSON 판단");
        ok(before.equals(InquirySummaryTest.fingerprint(root)),"실제 CLI도 문의 파일 무변경");
        System.out.println("PASS closeout.real-shell-cli-json-and-readonly");
    }
    static void concurrentChangeDenied() throws Exception {
        Path root=ScreenReviewTest.fixture();String id=VocIntake.string(VocWorkflow.load(root),"workflow_id");boolean denied=false;
        VisibilityFollowup.Step revoke=()->{JsonObject p=Investigator.read(root.resolve("screen-review-policy.json"));p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(root.resolve("screen-review-policy.json"),p);};
        try {InquiryCloseoutAssessment.assess(root,id,revoke);} catch(IllegalArgumentException failure) {denied=true;}
        ok(denied,"읽는 중 권한회수 뒤 결과 반환·과거 노출 금지");
        System.out.println("PASS closeout.concurrent-permission-revocation-denies-content");
    }
    static void configChangeDenied() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject c=Investigator.read(root.resolve("config.json"));c.addProperty("version","tampered");WorkLifecycle.persist(root.resolve("config.json"),c);
        boolean denied=false;try {assessment(root);}catch(IllegalArgumentException expected) {denied=true;}
        ok(denied,"최초 통합 설정의 고정 지문과 다르면 과거 문의 표시를 보류");System.out.println("PASS closeout.config-integrity-denies-content");
    }
    static String flowId(Path root) throws Exception {return VocIntake.string(Investigator.read(root.resolve("state.json")),"workflow_id");}
    static void deniedCli(Path root) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();var errors=new java.io.ByteArrayOutputStream();
        try(var out=new java.io.PrintStream(bytes);var err=new java.io.PrintStream(errors)) {
            ok(InquiryCloseoutAssessment.cli(new String[]{"show","--workflow-dir",root.toString(),"--workflow-id",flowId(root)},out,err)==1,"읽기 거부 exit1");
        }
        ok(bytes.size()==0 && !errors.toString(java.nio.charset.StandardCharsets.UTF_8).contains(root.toString()),"거부 때 stdout 및 이전 문의·경로 노출 없음");
    }
    static void savedProofBoundaries() throws Exception {
        for(String mode:java.util.List.of("missing","tamper","foreign","malformed")) {
            Path root=ScreenReviewTest.fixture();JsonObject state=Investigator.read(root.resolve("state.json"));Path proof=Path.of(VocIntake.string(state,"latest_snapshot"));
            if(mode.equals("missing")) {state.remove("latest_snapshot");WorkLifecycle.persist(root.resolve("state.json"),state);}
            else if(mode.equals("malformed")) Files.writeString(proof,"{broken");
            else if(mode.equals("foreign")) {Path donor=ScreenReviewTest.fixture();JsonObject other=Investigator.read(donor.resolve("state.json"));Files.writeString(proof,Files.readString(Path.of(VocIntake.string(other,"latest_snapshot")))) ;}
            else {JsonObject snapshot=Investigator.read(proof);snapshot.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");WorkLifecycle.persist(proof,snapshot);}
            if(mode.equals("malformed")) deniedCli(root);
            else {JsonObject result=assessment(root);ok(VocIntake.string(result.getAsJsonObject("symptom"),"status").equals("UNKNOWN") && !NextAction.bool(result,"overall_success"),"손상·부족·다른 실행 증거를 성공화 금지: "+mode);}
            System.out.println("PASS closeout.proof-"+mode);
        }
    }
    static void readBoundaries() throws Exception {
        for(String mode:java.util.List.of("input","screen-read","safety-read","journal-missing","cross-path","snapshot-link","workflow-id")) {
            Path root=ScreenReviewTest.fixture();JsonObject state=Investigator.read(root.resolve("state.json"));
            if(mode.equals("input")) {JsonObject input=Investigator.read(root.resolve("input.json"));input.addProperty("description","tampered-private-description");WorkLifecycle.persist(root.resolve("input.json"),input);}
            else if(mode.equals("screen-read")) {JsonObject p=Investigator.read(root.resolve("screen-review-policy.json"));p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(root.resolve("screen-review-policy.json"),p);}
            else if(mode.equals("safety-read")) {JsonObject p=Investigator.read(root.resolve("safety-policy.json"));for(JsonElement rule:p.getAsJsonArray("rules"))for(JsonElement grant:rule.getAsJsonObject().getAsJsonArray("grants"))grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(root.resolve("safety-policy.json"),p);}
            else if(mode.equals("journal-missing")) Files.move(root.resolve("screen-review.json"),root.resolve("screen-review-backup.json"));
            else if(mode.equals("cross-path")) {Path donor=ScreenReviewTest.fixture();state.addProperty("latest_snapshot",VocIntake.string(Investigator.read(donor.resolve("state.json")),"latest_snapshot"));WorkLifecycle.persist(root.resolve("state.json"),state);}
            else if(mode.equals("snapshot-link")) {Path snapshot=Path.of(VocIntake.string(state,"latest_snapshot")),copy=snapshot.resolveSibling("saved-copy.json");Files.move(snapshot,copy);Files.createSymbolicLink(snapshot,copy);}
            else {state.addProperty("workflow_id","WF-00000000-0000-0000-0000-000000000000");WorkLifecycle.persist(root.resolve("state.json"),state);JsonObject r=Investigator.read(root.resolve("human-request.json"));ok(!r.get("workflow_id").equals(state.get("workflow_id")),"원래 요청과 다른 WF fixture");}
            deniedCli(root);System.out.println("PASS closeout.read-boundary-"+mode);
        }
    }
    static void nonSuccessStates() throws Exception {
        for(String mode:java.util.List.of("RESULT_UNKNOWN","HELD","STOPPED","RUNNING","WAITING_EXTERNAL")) {
            Path root=initiallyVisible();JsonObject state=Investigator.read(root.resolve("state.json"));state.addProperty("status",mode);WorkLifecycle.persist(root.resolve("state.json"),state);
            JsonObject result=assessment(root);ok(!NextAction.bool(result,"overall_success"),"개별 상태는 문의 성공 아님: "+mode);
            if(!mode.equals("WAITING_EXTERNAL")) ok(VocIntake.string(result.getAsJsonObject("symptom"),"status").equals("UNKNOWN"),"보류·불명·중지 중에는 완료 판단 보류");
            if(mode.equals("RESULT_UNKNOWN")) ok(VocIntake.string(result.getAsJsonObject("external_work"),"status").equals("RESULT_UNKNOWN"),"원래 외부 확인 책임 유지");
            System.out.println("PASS closeout.non-success-"+mode);
        }
        Path root=ScreenReviewTest.fixture();JsonObject state=Investigator.read(root.resolve("state.json"));state.addProperty("status","READY_FOR_CLOSEOUT");WorkLifecycle.persist(root.resolve("state.json"),state);
        ok(VocIntake.string(assessment(root).getAsJsonObject("symptom"),"status").equals("UNRESOLVED"),"READY 이름은 미표시 근거를 덮지 못함");
        Files.writeString(root.resolve("untrusted-crm-summary.json"),"{\"status\":\"VERIFIED\",\"receipt_state\":\"completed\",\"IsClosed\":true}");
        JsonObject result=assessment(root);ok(!NextAction.bool(result,"overall_success") && VocIntake.string(result.getAsJsonObject("case_closeout"),"status").equals("UNKNOWN"),"미연결 CRM VERIFIED/completed/IsClosed 주장은 전체 성공·Case 종결 아님");
        System.out.println("PASS closeout.ready-and-unbound-crm-completed-never-close-inquiry");
    }
    static void reportPending() throws Exception {
        Path root=ScreenReviewTest.fixture();ScreenReview.accept(root,"HUMAN-TEST-001");
        ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"pending-closeout","CORRECTION_REPORTED"),new ScreenReview.Hooks(api->{api.lookup();throw new java.io.IOException("synthetic-read-loss-no-filter-change");},()->{}));
        var before=InquirySummaryTest.fingerprint(root);long gets=ScreenReviewTest.http(root,"GET");JsonObject result=assessment(root);
        ok(VocIntake.string(result.getAsJsonObject("human_work"),"status").equals("PENDING") && !NextAction.bool(result,"overall_success"),"완료보고는 검증대기 그대로; 이름·성공 발명 없음");
        ok(before.equals(InquirySummaryTest.fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET"),"완료판단은 handle/재검증 반복 없음");
        ok(VocIntake.string(result.getAsJsonObject("human_work"),"accepted_by").equals("HUMAN-TEST-001"),"실제로 기록된 합성 인수자만 반환");
        System.out.println("PASS closeout.report-pending-is-not-verified-and-no-reexecution");
    }
    static void concurrentEvidenceChange() throws Exception {
        Path root=ScreenReviewTest.fixture();boolean denied=false;
        try {InquiryCloseoutAssessment.assess(root,flowId(root),()->Files.writeString(root.resolve("new-evidence.json"),"{}"));}catch(IllegalArgumentException expected) {denied=true;}
        ok(denied,"읽는 중 파일 추가에서도 과거 판단 반환 금지");System.out.println("PASS closeout.concurrent-evidence-change-denies-content");
    }
    static void cliModes() throws Exception {
        for(String mode:java.util.List.of("start","resume","handle","send","close","reflect")) {
            var bytes=new java.io.ByteArrayOutputStream();try(var out=new java.io.PrintStream(bytes)) {ok(InquiryCloseoutAssessment.cli(new String[]{mode},out,out)==1,"읽기 외 명령 거부");}
        }
        System.out.println("PASS closeout.cli-rejects-all-action-modes");
    }
    static void example(Path destination) throws Exception {
        Path pending=ScreenReviewTest.fixture(),visible=initiallyVisible();
        Files.createDirectory(destination);Files.writeString(destination.resolve("pending-directory.txt"),pending.toString());Files.writeString(destination.resolve("visible-directory.txt"),visible.toString());
        for(Path root:java.util.List.of(pending,visible)) {
            String label=root.equals(pending)?"pending":"visible";var before=InquirySummaryTest.fingerprint(root);
            WorkLifecycle.persist(destination.resolve(label+"-before-hashes.json"),VocIntake.JSON.toJsonTree(before).getAsJsonObject());
            WorkLifecycle.persist(destination.resolve(label+"-assessment.json"),assessment(root));
            WorkLifecycle.persist(destination.resolve(label+"-after-hashes.json"),VocIntake.JSON.toJsonTree(InquirySummaryTest.fingerprint(root)).getAsJsonObject());
            Files.writeString(destination.resolve(label+"-workflow-id.txt"),flowId(root));
        }
        System.out.println("PASS closeout.examples-preserved "+destination);
    }
    static Path paymentReviewFixture() throws Exception {
        var c=VocWorkflowTest.fixture();VocWorkflowTest.origins(c,source->source.getAsJsonObject("payment").addProperty("amount",19000));
        return VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
    }
    static JsonObject paymentRequest(Path root) throws Exception {
        JsonObject s=VocWorkflow.load(root);return ReviewLedger.request(Investigator.read(Path.of(VocIntake.string(s,"work_record"))),VocIntake.string(s,"work_id"),VocIntake.string(s.getAsJsonObject("review_request"),"request_id"));
    }
    static void paymentReviewCurrentState() throws Exception {
        Path root=paymentReviewFixture();JsonObject s=VocWorkflow.load(root),r=paymentRequest(root);Path work=Path.of(VocIntake.string(s,"work_record")),policy=root.resolve("review-policy.json");
        HumanReview.accept(work,VocIntake.string(s,"work_id"),VocIntake.string(r,"request_id"),1,policy,"REVIEWER-TEST-001");
        JsonObject actual=paymentRequest(root),human=assessment(root).getAsJsonObject("human_work");
        ok(new JsonPrimitive("ACCEPTED").equals(human.get("acceptance_status")) && new JsonPrimitive("REVIEWER-TEST-001").equals(human.get("accepted_by")),"L1: 금액 검토의 현재 인수·인수자를 장부에서 읽어야 함; actual="+human);
        ok(human.get("observed_at").equals(actual.get("accepted_at")) && human.get("items").equals(actual.get("items")),"L1: 해당 요청 이벤트시각·항목별 상태 보존");
        HumanReview.withdraw(work,VocIntake.string(s,"work_id"),VocIntake.string(r,"request_id"),1,policy,VocIntake.string(s,"actor"),"synthetic-closeout-withdrawal");
        actual=paymentRequest(root);var before=InquirySummaryTest.fingerprint(root);human=assessment(root).getAsJsonObject("human_work");
        ok(new JsonPrimitive("WITHDRAWN").equals(human.get("status")) && human.get("version").equals(actual.get("version")) && human.get("observed_at").equals(actual.get("withdrawn_at")),"L1: 철회·현 버전·철회시각을 OPEN으로 되돌리면 안 됨");
        ok(new JsonPrimitive("REVIEW_WITHDRAWN_CHECK_REMAINING_WORK").equals(human.get("next_action")) && human.get("reason").equals(actual.get("withdrawal_reason")),"L1: 철회 후 이전 검토를 다시 요청하지 않음");
        ok(before.equals(InquirySummaryTest.fingerprint(root)),"L1: 판단은 장부/정책/외부 호출 무변경");
        System.out.println("PASS closeout.review-L1-current-payment-acceptance-and-withdrawal");
    }
    static void screenCurrentAction() throws Exception {
        Path root=ScreenReviewTest.fixture();ScreenReview.accept(root,"HUMAN-TEST-001");
        ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"L2-pending","CORRECTION_REPORTED"),new ScreenReview.Hooks(api->{api.lookup();throw new java.io.IOException("L2-synthetic-read-loss");},()->{}));
        JsonObject s=VocWorkflow.load(root),request=ScreenReview.request(root,s),human=assessment(root).getAsJsonObject("human_work");
        ok(new JsonPrimitive("CHECK_HELD_SCREEN_REVIEW_EVIDENCE").equals(human.get("next_action")) && human.get("reason").equals(request.get("hold_reason")),"L2: 검증대기는 현재 보류사유·현재 필요한 행동이어야 함; actual="+human);
        JsonArray events=Investigator.read(ScreenReview.journal(root)).getAsJsonArray("events");
        ok(human.get("observed_at").equals(events.get(events.size()-1).getAsJsonObject().get("at")),"L2: 워크플로 과거 시각 대신 해당 검토 이벤트 시각");
        // Projection-only unit input, never persisted as real verification or fed into assessment.
        JsonObject verified=request.deepCopy();verified.addProperty("verification_status","VERIFIED");
        JsonObject projected=InquiryCloseoutAssessment.screenHuman(root,s,VocWorkflow.show(root),verified);
        ok(new JsonPrimitive("CHECK_VERIFIED_REVIEW_AND_REMAINING_CLOSEOUT").equals(projected.get("next_action")) && !VocIntake.string(projected,"reason").equals(VocIntake.string(request,"explanation")),"L2: 검증된 검토에는 과거 필터검토를 재요청하지 않음 (표시 투영 단위시험)");
        ok(!projected.has("hold_reason"),"L2: 검증 완료 투영에 이전 보류사유를 현재 막힘으로 남기지 않음");
        System.out.println("PASS closeout.review-L2-current-screen-hold-reason-and-action");
    }
    static void paymentItemVerification() throws Exception {
        var c=VocWorkflowTest.fixture();VocWorkflowTest.origins(c,source->{source.getAsJsonObject("payment").addProperty("amount",19000);source.getAsJsonObject("payment").addProperty("currency","USD");});
        Path root=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());JsonObject s=VocWorkflow.load(root),r=paymentRequest(root);
        Path work=Path.of(VocIntake.string(s,"work_record")),policy=root.resolve("review-policy.json");String wid=VocIntake.string(s,"work_id"),rid=VocIntake.string(r,"request_id");
        HumanReview.accept(work,wid,rid,1,policy,"REVIEWER-TEST-001");
        JsonObject reply=HumanReviewTest.reply(r,"closeout-item-report","AMOUNT_REVIEW","CORRECTION_REPORTED");Path input=root.resolve("payment-reply-input.json");WorkLifecycle.persist(input,reply);HumanReview.reply(work,wid,input,policy,"REVIEWER-TEST-001");
        JsonObject human=assessment(root).getAsJsonObject("human_work"),actual=paymentRequest(root);
        ok(human.get("items").equals(actual.get("items")) && new JsonPrimitive("VERIFICATION_PENDING").equals(human.get("status")),"L1: 항목별 완료보고·미응답을 보존하며 검증대기로 표시");
        ok(new JsonPrimitive("CHECK_REVIEW_VERIFICATION_EVIDENCE").equals(human.get("next_action")),"L1: 완료보고 뒤 새 검토 인수 요청 대신 저장 검증 근거 확인");
        HumanReview.verify(work,wid,rid,1,root.resolve("read-policy.json"),policy,root.resolve("investigation-origins.json"),root.resolve("runs/payment-verification"),VocIntake.string(s,"actor"));
        actual=paymentRequest(root);var before=InquirySummaryTest.fingerprint(root);human=assessment(root).getAsJsonObject("human_work");
        ok(human.get("items").equals(actual.get("items")) && human.get("observed_at").equals(actual.get("verified_at")),"L1: 실제 저장 원본 검증의 항목 상태·검증시각 재사용");
        ok(new JsonPrimitive("UNVERIFIED").equals(ReviewLedger.findItem(actual,"AMOUNT_REVIEW").get("state")) && new JsonPrimitive("OPEN").equals(ReviewLedger.findItem(actual,"CURRENCY_REVIEW").get("state")),"L1: 보고만으로 금액 검증 완료·통화 완료 발명 금지");
        ok(human.getAsJsonArray("item_actions").size()==2 && before.equals(InquirySummaryTest.fingerprint(root)),"L1: 항목별 다음행동 반환 및 읽기 무변경");
        System.out.println("PASS closeout.review-L1-item-verification-and-event-time");
    }
    static void paymentReadBoundaries() throws Exception {
        for(String mode:java.util.List.of("policy-revoked","wrong-request","wrong-inquiry","late-policy-revoked")) {
            Path root=paymentReviewFixture();
            if(mode.equals("policy-revoked")) {JsonObject p=Investigator.read(root.resolve("review-policy.json"));p.add("service_permissions",new JsonArray());WorkLifecycle.persist(root.resolve("review-policy.json"),p);deniedCli(root);}
            else if(mode.equals("late-policy-revoked")) {boolean denied=false;try {InquiryCloseoutAssessment.assess(root,flowId(root),()->{JsonObject p=Investigator.read(root.resolve("review-policy.json"));p.add("service_permissions",new JsonArray());WorkLifecycle.persist(root.resolve("review-policy.json"),p);});}catch(IllegalArgumentException expected){denied=true;}ok(denied,"L1: 반환 직전 금액검토 정책 회수도 과거 노출 거부");}
            else {JsonObject state=Investigator.read(root.resolve("state.json"));state.getAsJsonObject("review_request").addProperty(mode.equals("wrong-request")?"request_id":"inquiry_id","OTHER-UNBOUND");WorkLifecycle.persist(root.resolve("state.json"),state);deniedCli(root);}
            System.out.println("PASS closeout.review-L1-boundary-"+mode);
        }
    }
    static void reviewExamples(Path destination) throws Exception {
        Files.createDirectory(destination);
        for(String label:java.util.List.of("payment-accepted","payment-withdrawn","screen-held")) {
            Path root;
            if(label.equals("screen-held")) {
                root=ScreenReviewTest.fixture();ScreenReview.accept(root,"HUMAN-TEST-001");
                ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"review-example-held","CORRECTION_REPORTED"),new ScreenReview.Hooks(api->{api.lookup();throw new java.io.IOException("saved-screen-read-loss");},()->{}));
            } else {
                root=paymentReviewFixture();JsonObject s=VocWorkflow.load(root),r=paymentRequest(root);Path work=Path.of(VocIntake.string(s,"work_record")),policy=root.resolve("review-policy.json");
                HumanReview.accept(work,VocIntake.string(s,"work_id"),VocIntake.string(r,"request_id"),1,policy,"REVIEWER-TEST-001");
                if(label.equals("payment-withdrawn")) HumanReview.withdraw(work,VocIntake.string(s,"work_id"),VocIntake.string(r,"request_id"),1,policy,VocIntake.string(s,"actor"),"saved-request-withdrawal");
            }
            Files.writeString(destination.resolve(label+"-directory.txt"),root.toString());Files.writeString(destination.resolve(label+"-workflow-id.txt"),flowId(root));
            WorkLifecycle.persist(destination.resolve(label+"-assessment.json"),assessment(root));
        }
        System.out.println("PASS closeout.review-examples "+destination);
    }
    static void paymentReadPolicyScopeN1() throws Exception {
        for(String key:java.util.List.of("store_id","order_id")) {
            Path root=paymentReviewFixture();JsonObject policy=Investigator.read(root.resolve("read-policy.json"));
            policy.addProperty(key,key.equals("store_id")?"STORE-OTHER-REVOKED-SCOPE":"ORDER-OTHER-REVOKED-SCOPE");WorkLifecycle.persist(root.resolve("read-policy.json"),policy);
            var before=InquirySummaryTest.fingerprint(root);boolean denied=false;
            try {assessment(root);}catch(IllegalArgumentException expected) {denied=true;}
            ok(denied,"N1: 현재 read-policy "+key+" 범위가 원래 문의·요청과 다르면 판단 반환 금지");
            deniedCli(root);ok(before.equals(InquirySummaryTest.fingerprint(root)),"N1: 범위 거부는 저장 문의·정책·증거 무변경");
            System.out.println("PASS closeout.N1-current-read-policy-"+key);
        }
        for(String key:java.util.List.of("store_id","order_id")) {
            Path root=paymentReviewFixture();boolean denied=false;java.util.List<java.util.Map<String,String>> expectedFiles=new java.util.ArrayList<>();
            try {InquiryCloseoutAssessment.assess(root,flowId(root),()->{
                JsonObject policy=Investigator.read(root.resolve("read-policy.json"));policy.addProperty(key,key.equals("store_id")?"STORE-OTHER-REVOKED-SCOPE":"ORDER-OTHER-REVOKED-SCOPE");
                WorkLifecycle.persist(root.resolve("read-policy.json"),policy);expectedFiles.add(InquirySummaryTest.fingerprint(root));
            });}catch(IllegalArgumentException expected) {denied=true;}
            ok(denied && expectedFiles.size()==1,"N1: 반환 직전 현재 read-policy "+key+" 변경도 판단 반환 금지");
            ok(expectedFiles.get(0).equals(InquirySummaryTest.fingerprint(root)),"N1: 의도한 정책 변경 외에 읽기 부수효과 없음");
            System.out.println("PASS closeout.N1-late-read-policy-"+key);
        }
        Path root=paymentReviewFixture();var before=InquirySummaryTest.fingerprint(root);JsonObject result=assessment(root);
        ok(new JsonPrimitive("OPEN").equals(result.getAsJsonObject("human_work").get("status")) && before.equals(InquirySummaryTest.fingerprint(root)),"N1: 일치하는 현재 정책은 무변경 읽기 허용");
        System.out.println("PASS closeout.N1-matching-read-policy-remains-readable");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("review-N1")) {paymentReadPolicyScopeN1();return;}
        if(args.length==2 && args[0].equals("review-examples")) {reviewExamples(Path.of(args[1]));return;}
        if(args.length==1 && args[0].equals("review-L1")) {paymentReviewCurrentState();return;}
        if(args.length==1 && args[0].equals("review-L2")) {screenCurrentAction();return;}
        if(args.length==2 && args[0].equals("example")) {example(Path.of(args[1]));return;}
        deliveryAbsence();pendingAssessment();parentLinkDenied();visibleWithoutDispatch();cliEntry();concurrentChangeDenied();configChangeDenied();
        savedProofBoundaries();readBoundaries();nonSuccessStates();reportPending();concurrentEvidenceChange();cliModes();
        paymentReviewCurrentState();screenCurrentAction();paymentItemVerification();paymentReadBoundaries();
    }
}
