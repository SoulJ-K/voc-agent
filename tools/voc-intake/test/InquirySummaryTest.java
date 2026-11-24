import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 모델 응답만 합성하고 화면 데이터는 실제 업무 기록에서 읽는다. */
public final class InquirySummaryTest {
    static void ok(boolean yes,String why) {WorkflowTest.require(yes,why);}
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static Map<String,String> fingerprint(Path root) throws Exception {Map<String,String> out=new TreeMap<>();try(var paths=Files.walk(root)) {for(Path p:paths.filter(Files::isRegularFile).toList()) out.put(root.relativize(p).toString(),ReviewLedger.hash(Files.readString(p)));}return out;}
    static void alterReceipt(Path root,String scenario) throws Exception {
        JsonObject state=read(root.resolve("state.json"));Path file=Path.of(VocIntake.string(state,"latest_snapshot"));JsonObject snapshot=read(file);
        if(scenario.equals("foreign")) {
            Path donor=ScreenReviewTest.fixture();JsonObject other=read(donor.resolve("state.json"));snapshot=read(Path.of(VocIntake.string(other,"latest_snapshot")));
            ok(OrderResend.outcome(snapshot,other.getAsJsonObject("target"),VocIntake.string(other,"backend_instance"),ReviewLedger.hash(snapshot.getAsJsonObject("origins").get("order").toString())).equals("ACCEPTED_VERIFIED"),"혼입 donor는 자체로 정상인 다른 실행의 snapshot");
            ok(!other.get("backend_instance").equals(state.get("backend_instance")),"서로 다른 backend 인스턴스");
        } else if(scenario.equals("changed-hash")) {
            snapshot.getAsJsonObject("origins").getAsJsonObject("order").addProperty("amount",19000);snapshot.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",19000);
            String digest=ReviewLedger.hash(snapshot.getAsJsonObject("origins").get("order").toString());snapshot.getAsJsonObject("receipt").addProperty("original_order_digest",digest);
            ok(OrderResend.outcome(snapshot,state.getAsJsonObject("target"),VocIntake.string(snapshot,"instance_id"),digest).equals("ACCEPTED_VERIFIED"),"기대값을 snapshot에서 고르면 변경 원본도 자체검증 통과");
        } else if(scenario.equals("wrong-order")) snapshot.getAsJsonObject("receipt").addProperty("order_id","ORDER-OTHER");
        else if(scenario.equals("null") || scenario.equals("not-accepted")) {
            snapshot.add("receipt",JsonNull.INSTANCE);
            if(scenario.equals("not-accepted")) {snapshot.getAsJsonObject("origins").getAsJsonObject("merchant").add("accepted_orders",new JsonArray());snapshot.getAsJsonObject("origins").getAsJsonObject("merchant").add("visible_orders",new JsonArray());}
        } else throw new IllegalArgumentException("알 수 없는 시험 상황");
        WorkLifecycle.persist(file,snapshot);
    }
    static void consistentUnknown(Path root,String reason) throws Exception {
        Map<String,String> before=fingerprint(root);JsonObject v=InquirySummary.view(root,null),facts=v.getAsJsonObject("summary").getAsJsonObject("last_verified_facts"),receipt=v.getAsJsonObject("evidence").getAsJsonObject("receipt");
        ok(facts.get("accepted").isJsonNull() && receipt.get("accepted").isJsonNull(),reason+": 전체 view와 상세 모두 미확인");
        ok(facts.get("visible").isJsonNull() && receipt.get("receipt_id").isJsonNull(),reason+": 접수 결속 불명에서 표시 성공·접수번호 확정 금지");
        ok(before.equals(fingerprint(root)),reason+": 읽기는 기록 불변");
        try(var server=new InquiryServer(root,null,VocWorkflowTest.TOOL)) {JsonObject api=VocIntake.parseObject(http(server,"GET","/api/view",null,null,null).body());ok(api.getAsJsonObject("summary").getAsJsonObject("last_verified_facts").get("accepted").isJsonNull(),reason+": 실제 HTTP view도 미확인");}
    }
    static void receiptConsistency() throws Exception {
        for(String scenario:List.of("null","wrong-order")) {Path root=ScreenReviewTest.fixture();alterReceipt(root,scenario);consistentUnknown(root,scenario);System.out.println("PASS inquiry-evidence.consistent-unknown-"+scenario);}
        Path root=ScreenReviewTest.fixture();alterReceipt(root,"not-accepted");JsonObject v=InquirySummary.view(root,null);
        ok(v.getAsJsonObject("summary").getAsJsonObject("last_verified_facts").get("accepted").equals(new JsonPrimitive(false)) && v.getAsJsonObject("evidence").getAsJsonObject("receipt").get("accepted").equals(new JsonPrimitive(false)),"검증된 미접수는 null 미확인과 다름");
        System.out.println("PASS inquiry-evidence.verified-not-accepted-is-not-unknown");
    }
    static void independentReceiptBinding() throws Exception {
        Path root=ScreenReviewTest.fixture();alterReceipt(root,"foreign");consistentUnknown(root,"동일 주문·점포의 다른 실행");System.out.println("PASS inquiry-evidence.foreign-valid-snapshot-rejected");
        root=ScreenReviewTest.fixture();alterReceipt(root,"changed-hash");consistentUnknown(root,"자체 일치하지만 원래 조치와 다른 주문 지문");System.out.println("PASS inquiry-evidence.original-dispatch-hash-is-independent");
        root=ScreenReviewTest.fixture();JsonObject state=read(root.resolve("state.json"));state.remove("backend_instance");WorkLifecycle.persist(root.resolve("state.json"),state);consistentUnknown(root,"기대 인스턴스 없음");
        root=ScreenReviewTest.fixture();Files.move(root.resolve("actions/state.json"),root.resolve("actions/missing-state-backup.json"));consistentUnknown(root,"원래 조치 장부 없음");
        System.out.println("PASS inquiry-evidence.missing-independent-binding-is-unknown");
    }
    static void readyWithInvalidReceipt() throws Exception {
        Path root=ScreenReviewTest.fixture();ScreenReview.accept(root,"HUMAN-TEST-001");ScreenReviewTest.humanFix(root);ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"invalid-ready","CORRECTION_REPORTED"));
        ok(VocIntake.string(read(root.resolve("state.json")),"status").equals("READY_FOR_CLOSEOUT"),"원래 core의 마무리준비 상태 유지");alterReceipt(root,"null");consistentUnknown(root,"마무리준비지만 접수증 소실");
        JsonObject v=InquirySummary.view(root,null);ok(VocIntake.string(v,"headline").equals("접수·표시 근거를 확인하지 못했습니다"),"저장 상태만으로 표시 성공 headline 금지");
        System.out.println("PASS inquiry-evidence.ready-state-does-not-override-invalid-proof");
    }
    static void receiptAndSettings() throws Exception {
        Path root=ScreenReviewTest.fixture();Map<String,String> before=fingerprint(root);long gets=ScreenReviewTest.http(root,"GET");
        JsonObject view=InquirySummary.view(root,null);
        ok(view.has("evidence"),"접수·설정의 읽기 전용 근거 투영 필요");
        JsonObject evidence=view.getAsJsonObject("evidence"),receipt=evidence.getAsJsonObject("receipt"),settings=evidence.getAsJsonObject("settings");
        JsonObject state=read(root.resolve("state.json")),snapshot=read(Path.of(VocIntake.string(state,"latest_snapshot")));
        ok(receipt.get("receipt_id").equals(snapshot.getAsJsonObject("receipt").get("receipt_id")) && NextAction.bool(receipt,"accepted"),"독립 GET의 실제 접수번호·접수 여부");
        ok(receipt.get("order_id").equals(state.getAsJsonObject("target").get("order_id")) && receipt.has("observed_at"),"접수 대상과 보조 조회시각 표시");
        ok(NextAction.bool(settings,"excluded") && VocIntake.string(settings,"order_status").equals("PAID") && settings.getAsJsonArray("allowed_statuses").contains(new JsonPrimitive("FULFILLED")),"이번 주문이 제외된 실제 상태조건");
        ok(VocIntake.string(settings,"configuration_location").equals(root.resolve("display/display.json").toRealPath()+"#/query") && VocIntake.string(settings,"code_location").equals("미확인") && VocIntake.string(settings,"misconfiguration").equals("미확인") && VocIntake.string(settings,"record_location").endsWith("#/display_response/data/query/statuses"),"검증된 가상 설정 원본과 조사 보관·미확인 코드·오설정 판단 분리");
        ok(before.equals(fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET"),"근거 열람은 외부 조회·파일 수정 없음");
        System.out.println("PASS inquiry-evidence.receipt-and-exclusion-from-saved-records");
        state.remove("screen_report");state.remove("latest_snapshot");WorkLifecycle.persist(root.resolve("state.json"),state);
        JsonObject missing=InquirySummary.view(root,null).getAsJsonObject("evidence");
        ok(missing.getAsJsonObject("receipt").get("receipt_id").isJsonNull() && missing.getAsJsonObject("settings").get("excluded").isJsonNull(),"자료 없으면 접수번호·제외조건 추측 금지");
        System.out.println("PASS inquiry-evidence.missing-records-remain-unknown");
    }
    static void evidenceBoundaries() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject state=read(root.resolve("state.json"));
        JsonObject bad=state.deepCopy();bad.addProperty("screen_report",root.getParent().resolve("not-this-inquiry.json").toString());bad.addProperty("latest_snapshot",root.getParent().resolve("not-this-inquiry.json").toString());
        JsonObject outside=InquirySummary.evidence(root,bad);ok(outside.getAsJsonObject("receipt").get("receipt_id").isJsonNull() && outside.getAsJsonObject("settings").get("excluded").isJsonNull(),"문의 밖 근거 경로는 읽거나 표시하지 않음");
        Path report=Path.of(VocIntake.string(state,"screen_report")),link=root.resolve("linked-report.json");Files.createSymbolicLink(link,report);bad=state.deepCopy();bad.addProperty("screen_report",link.toString());ok(InquirySummary.evidence(root,bad).getAsJsonObject("settings").get("excluded").isJsonNull(),"근거 링크 거부");
        Path snapshot=Path.of(VocIntake.string(state,"latest_snapshot"));JsonObject damaged=read(snapshot);damaged.getAsJsonObject("receipt").addProperty("order_id","ORDER-OTHER");WorkLifecycle.persist(snapshot,damaged);ok(InquirySummary.evidence(root,state).getAsJsonObject("receipt").get("receipt_id").isJsonNull(),"다른 주문 접수증 표시 금지");
        JsonObject tampered=read(report);tampered.getAsJsonObject("display_response").getAsJsonObject("data").getAsJsonObject("query").getAsJsonArray("statuses").add("PAID");WorkLifecycle.persist(report,tampered);ok(InquirySummary.evidence(root,state).getAsJsonObject("settings").get("excluded").isJsonNull(),"검증 불일치 조건은 확정 표시 금지");
        System.out.println("PASS inquiry-evidence.path-link-receipt-and-condition-boundaries");
    }
    static void pendingView() throws Exception {
        Path root=ScreenReviewTest.fixture();Map<String,String> before=fingerprint(root);long gets=ScreenReviewTest.http(root,"GET");JsonObject v=InquirySummary.view(root,"HUMAN-TEST-001");
        ok(v.getAsJsonObject("inquiry").get("description").equals(read(root.resolve("input.json")).get("description")),"접수 원문을 그대로 표시");
        ok(VocIntake.string(v,"headline").equals("화면 필터 검토가 필요합니다"),"지금 필요한 일을 먼저 표시");
        ok(v.getAsJsonArray("timeline").size()>=4 && NextAction.bool(v.getAsJsonObject("actions"),"accept") && NextAction.bool(v.getAsJsonObject("actions"),"question") && !NextAction.bool(v.getAsJsonObject("actions"),"report"),"실제 이력과 현재 인수 전 동작 구분");
        ok(!NextAction.bool(v.getAsJsonObject("summary"),"resolved") && VocIntake.string(v,"observation_notice").contains("마지막 조회"),"과거 관측과 전체 해결을 구분");
        ok(before.equals(fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET"),"화면 읽기는 AI·HTTP·업무 파일 변경 없음");
        System.out.println("PASS inquiry-summary.pending-view-is-grounded-and-read-only");
    }
    static void verifiedAndPending() throws Exception {
        Path root=ScreenReviewTest.fixture();ScreenReview.accept(root,"HUMAN-TEST-001");ScreenReviewTest.humanFix(root);ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"view-corrected","CORRECTION_REPORTED"));JsonObject v=InquirySummary.view(root,"HUMAN-TEST-001");
        ok(VocIntake.string(v,"headline").equals("표시 확인됨 · 문의 마무리는 남아 있습니다"),"증상 확인을 전체 완료로 표시하지 않음");ok(!NextAction.bool(v.getAsJsonObject("actions"),"accept") && !NextAction.bool(v.getAsJsonObject("actions"),"report"),"검증 뒤 불필요한 인수·보고 버튼 없음");
        ok(VocIntake.string(v.getAsJsonObject("summary"),"customer_response_status").equals("NOT_SENT") && VocIntake.string(v.getAsJsonObject("summary"),"crm_reflection_status").equals("NOT_CONNECTED"),"남은 안내·반영 보존");
        ok(!NextAction.bool(v.getAsJsonObject("evidence").getAsJsonObject("settings"),"excluded") && v.getAsJsonObject("evidence").getAsJsonObject("settings").getAsJsonArray("allowed_statuses").contains(new JsonPrimitive("PAID")) && VocIntake.string(v.getAsJsonObject("evidence").getAsJsonObject("settings"),"notice").contains("당시"),"후속 검증 기록의 포함조건도 현재 재조회와 분리");System.out.println("PASS inquiry-summary.verified-symptom-is-not-inquiry-closeout");
    }
    static void stoppedAndUnknown() throws Exception {
        Path root=ScreenReviewTest.fixture();VocWorkflow.stop(root,"화면 시험 중지");JsonObject v=InquirySummary.view(root,"HUMAN-TEST-001");ok(VocIntake.string(v,"headline").contains("중지") && !NextAction.bool(v.getAsJsonObject("actions"),"accept") && !NextAction.bool(v.getAsJsonObject("actions"),"question"),"중지가 사람 요청보다 먼저 보이고 동작 차단");
        var c=VocWorkflowTest.fixture();boolean[] sent={false};OrderResend.Wire lost=(api,method,request)->{var response=api.call(method,request);if(method.equals("POST")) sent[0]=true;if(sent[0]) throw new java.net.http.HttpTimeoutException("시험 응답 유실");return response;};Path f=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,new VocWorkflow.Hooks(VocWorkflowTest.model(),lost,()->{}));JsonObject unknown=InquirySummary.view(f,null);ok(VocIntake.string(unknown,"headline").contains("결과를 확인하지 못했습니다") && !NextAction.bool(unknown.getAsJsonObject("actions"),"report"),"송신 결과불명을 완료로 바꾸지 않음");System.out.println("PASS inquiry-summary.stop-and-unknown-do-not-look-complete");
    }
    static void questionsAndReadRights() throws Exception {
        Path root=ScreenReviewTest.fixture();ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"view-question","QUESTION"));long gets=ScreenReviewTest.http(root,"GET");JsonObject v=InquirySummary.view(root,"HUMAN-TEST-001");ok(v.has("explanation") && VocIntake.string(v.getAsJsonObject("explanation"),"basis").equals("HISTORICAL_REQUEST_SNAPSHOT") && gets==ScreenReviewTest.http(root,"GET"),"저장된 질문 답변 표시와 무조회");
        JsonObject policy=read(root.resolve("screen-review-policy.json"));policy.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(root.resolve("screen-review-policy.json"),policy);JsonObject revoked=InquirySummary.view(root,"HUMAN-TEST-001");ok(!NextAction.bool(revoked.getAsJsonObject("actions"),"accept") && !NextAction.bool(revoked.getAsJsonObject("actions"),"question"),"현재 검토자 권한 회수시 동작 숨김");policy.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(root.resolve("screen-review-policy.json"),policy);WorkflowTest.rejected(()->InquirySummary.view(root,null));System.out.println("PASS inquiry-summary.question-explanation-and-current-read-rights");
    }
    static void safeHtml() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject v=InquirySummary.view(root,null);v.getAsJsonObject("inquiry").addProperty("description","</script><img src=x onerror=alert(1)>");String html=InquirySummary.html(v,false,"test-nonce",VocWorkflowTest.TOOL);
        ok(html.contains("문의 내용") && html.contains("자동 처리 흐름") && html.contains("지금 필요한 일") && html.contains("근거·상세 이력"),"한눈에 보는 네 영역 렌더링");ok(!html.contains("</script><img") && html.contains("\\u003c/script"),"접수문이 HTML/스크립트로 실행되지 않음");ok(html.contains("const LIVE = false") && !html.contains("@@DATA@@") && !html.contains("https://"),"오프라인 읽기 전용 출력과 외부 자원 없음");System.out.println("PASS inquiry-summary.self-contained-html-escapes-untrusted-content");
    }
    static java.net.http.HttpResponse<String> http(InquiryServer server,String method,String path,JsonObject body,String origin,String token) throws Exception {
        var b=java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.origin()+path)).timeout(java.time.Duration.ofSeconds(30));if(origin!=null) b.header("Origin",origin);if(token!=null) b.header("X-VOC-Token",token);if(body!=null) b.header("Content-Type","application/json");b.method(method,body==null?java.net.http.HttpRequest.BodyPublishers.noBody():java.net.http.HttpRequest.BodyPublishers.ofString(body.toString()));return java.net.http.HttpClient.newHttpClient().send(b.build(),java.net.http.HttpResponse.BodyHandlers.ofString());
    }
    static void webReview() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject state=read(root.resolve("state.json"));long gets=ScreenReviewTest.http(root,"GET");
        try(var server=new InquiryServer(root,"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
            var page=http(server,"GET","/",null,null,null);ok(page.statusCode()==200 && page.body().contains("지금 필요한 일") && ScreenReviewTest.http(root,"GET")==gets,"실제 HTTP 화면 GET은 외부 조회가 아님");
            JsonObject question=ScreenReviewTest.reply(root,"web-question","QUESTION");ok(http(server,"POST","/api/reply",question,server.origin(),server.token).statusCode()==200 && gets==ScreenReviewTest.http(root,"GET"),"화면 질문은 기존 handle에 수신되고 새 조회 없음");
            JsonObject request=read(root.resolve("human-request.json")),accept=new JsonObject();accept.add("request_id",request.get("request_id"));accept.add("request_version",request.get("version"));accept.add("work_id",request.get("work_id"));ok(http(server,"POST","/api/accept",accept,server.origin(),server.token).statusCode()==200,"화면 버튼의 인수를 기존 제품 코드로 실행");
            ScreenReviewTest.humanFix(root);JsonObject report=ScreenReviewTest.reply(root,"web-report","CORRECTION_REPORTED");var response=http(server,"POST","/api/reply",report,server.origin(),server.token);ok(response.statusCode()==200 && VocIntake.string(VocIntake.parseObject(response.body()).getAsJsonObject("view").getAsJsonObject("summary"),"status").equals("READY_FOR_CLOSEOUT"),"한 HTTP 수신이 실제 검증과 화면 상태 갱신까지 연결");
            long verifiedGets=ScreenReviewTest.http(root,"GET");http(server,"POST","/api/reply",report,server.origin(),server.token);ok(verifiedGets==ScreenReviewTest.http(root,"GET") && ScreenReviewTest.http(root,"POST")==1,"웹 중복 보고는 추가 조회·주문 송신 없음");
            var readback=http(server,"GET","/api/view",null,null,null);ok(readback.statusCode()==200 && !NextAction.bool(VocIntake.parseObject(readback.body()).getAsJsonObject("summary"),"resolved"),"정확한 대상의 후속 상태를 다시 읽음");
        }
        JsonObject after=read(root.resolve("state.json"));for(String key:List.of("workflow_id","inquiry_id","work_id","action_id","ai_calls")) ok(state.get(key).equals(after.get(key)),"동일 식별·추론 횟수 유지");System.out.println("PASS inquiry-summary.web-review-connects-existing-handler-over-real-http");
    }
    static void exportCli() throws Exception {
        Path root=ScreenReviewTest.fixture(),out=WorkflowTest.scratch().resolve("inquiry.html");Map<String,String> before=fingerprint(root);var bytes=new java.io.ByteArrayOutputStream();try(var stream=new java.io.PrintStream(bytes)) {ok(InquiryScreen.cli(new String[]{"export","--workflow-dir",root.toString(),"--out",out.toString()},stream,stream)==0,"제품 CLI에서 읽기 전용 화면 내보내기");}
        ok(Files.readString(out).contains("const LIVE = false") && before.equals(fingerprint(root)),"내보내기가 원래 문의를 수정하지 않음");String digest=VocWorkflow.digest(out);try(var stream=new java.io.PrintStream(bytes)) {ok(InquiryScreen.cli(new String[]{"export","--workflow-dir",root.toString(),"--out",out.toString()},stream,stream)==1,"기존 화면 내보내기 덮어쓰기 거부");}ok(digest.equals(VocWorkflow.digest(out)),"기존 결과 보존");System.out.println("PASS inquiry-summary.cli-export-is-read-only-and-never-overwrites");
    }
    static void webGuardrails() throws Exception {
        Path root=ScreenReviewTest.fixture();Map<String,String> before=fingerprint(root);JsonObject q=ScreenReviewTest.reply(root,"guard-question","QUESTION");
        try(var server=new InquiryServer(root,"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
            ok(http(server,"POST","/api/reply",q,server.origin(),null).statusCode()==403,"토큰 없는 수신 거부");ok(http(server,"POST","/api/reply",q,"http://untrusted.invalid",server.token).statusCode()==403,"다른 출처 수신 거부");ok(http(server,"GET","/api/reply",null,null,null).statusCode()==403,"GET으로 응답 실행 금지");
            for(String path:List.of("/api/send","/api/close","/api/crm","/api/fix","/../state.json")) ok(http(server,"POST",path,q,server.origin(),server.token).statusCode()==404,"새 외부 동작·임의 파일 API 없음");
            JsonObject wrong=q.deepCopy();wrong.addProperty("actor","HUMAN-TEST-001");ok(http(server,"POST","/api/reply",wrong,server.origin(),server.token).statusCode()==403,"본문으로 신원 부여 금지");wrong=q.deepCopy();wrong.addProperty("request_version",0);ok(http(server,"POST","/api/reply",wrong,server.origin(),server.token).statusCode()==403,"과거 요청 버전 거부");
            ok(before.equals(fingerprint(root)),"모든 거부는 실제 업무·HTTP 증거 무변경");JsonObject p=read(root.resolve("screen-review-policy.json"));p.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(root.resolve("screen-review-policy.json"),p);ok(http(server,"POST","/api/reply",q,server.origin(),server.token).statusCode()==403,"열린 화면 뒤 권한 회수도 적용");p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(root.resolve("screen-review-policy.json"),p);ok(http(server,"GET","/api/view",null,null,null).statusCode()==403,"화면 API도 현재 읽기 권한 필요");
        }
        System.out.println("PASS inquiry-summary.web-origin-token-scope-permissions-and-no-extra-apis");
    }
    static void readonlyAndUnconfirmed() throws Exception {
        Path root=ScreenReviewTest.fixture();Map<String,String> before=fingerprint(root);try(var server=new InquiryServer(root,null,VocWorkflowTest.TOOL)) {ok(http(server,"POST","/api/reply",ScreenReviewTest.reply(root,"readonly-question","QUESTION"),server.origin(),server.token).statusCode()==403 && before.equals(fingerprint(root)),"읽기 전용 서버는 쓰기 거부");}
        ScreenReview.accept(root,"HUMAN-TEST-001");try(var server=new InquiryServer(root,"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {var response=http(server,"POST","/api/reply",ScreenReviewTest.reply(root,"not-corrected","CORRECTION_REPORTED"),server.origin(),server.token);JsonObject view=VocIntake.parseObject(response.body()).getAsJsonObject("view");ok(response.statusCode()==200 && VocIntake.string(view.getAsJsonObject("summary"),"status").equals("WAITING_HUMAN") && VocIntake.string(view.getAsJsonObject("summary").getAsJsonObject("human_request"),"verification_status").equals("UNVERIFIED"),"화면 보고만으로 성공 표시하지 않음");}
        System.out.println("PASS inquiry-summary.read-only-server-and-report-without-correction");
    }
    static void damagedInput() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject input=read(root.resolve("input.json"));input.addProperty("description","변경된 접수문");WorkLifecycle.persist(root.resolve("input.json"),input);WorkflowTest.rejected(()->InquirySummary.view(root,null));System.out.println("PASS inquiry-summary.changed-original-input-is-not-presented-as-verified");
    }
    static void prepareBrowser(Path destination) throws Exception {
        var c=VocWorkflowTest.fixture();JsonObject config=read(c.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(c.config(),config);Path root=VocWorkflow.start(c.input(),c.config(),destination,VocWorkflowTest.TOOL,VocWorkflowTest.model());JsonObject meta=new JsonObject();meta.addProperty("workflow_dir",root.toString());meta.addProperty("model_responses","SYNTHETIC_NOT_LIVE_AI");meta.addProperty("human_action","SYNTHETIC_DRIVER_ONLY");meta.add("before",read(root.resolve("state.json")));WorkLifecycle.persist(root.getParent().resolve("browser-fixture.json"),meta);System.out.println(meta);
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("receipt-consistency")) {receiptConsistency();return;}
        if(args.length==1 && args[0].equals("independent-binding")) {independentReceiptBinding();return;}
        if(args.length>=2 && args[0].equals("prepare-browser")) {Path root=Path.of(args[1]);prepareBrowser(root);if(args.length==3) {if(args[2].equals("ready-null")) {ScreenReview.accept(root,"HUMAN-TEST-001");ScreenReviewTest.humanFix(root);ScreenReview.handle(root,"HUMAN-TEST-001",ScreenReviewTest.reply(root,"browser-ready","CORRECTION_REPORTED"));alterReceipt(root,"null");}else alterReceipt(root,args[2]);}return;}
        receiptConsistency();independentReceiptBinding();readyWithInvalidReceipt();receiptAndSettings();evidenceBoundaries();pendingView();verifiedAndPending();stoppedAndUnknown();questionsAndReadRights();safeHtml();webReview();exportCli();webGuardrails();readonlyAndUnconfirmed();damagedInput();
    }
}
