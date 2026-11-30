import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 모델 응답만 합성 운전한다. 업무·조회·송신·화면 처리·연결 기록은 제품 코드를 실행한다. */
public final class VocWorkflowTest {
    static final Path ROOT=WorkflowTest.ROOT,TOOL=ROOT.resolve("tools/voc-intake"),DATA=ROOT.resolve("data/connection-check/intake-only");
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static JsonObject read(Path file) throws Exception {return Investigator.read(file);}
    record Case(Path dir,Path input,Path config) {}
    static Case fixture() throws Exception {
        Path d=WorkflowTest.scratch();JsonObject c=new JsonObject();c.addProperty("schema_version",1);c.addProperty("synthetic",true);c.addProperty("version","trial-workflow-v1");c.addProperty("origins",DATA.resolve("origins.json").toString());c.addProperty("read_policy",DATA.resolve("trial-read-policy.json").toString());c.addProperty("safety_policy",DATA.resolve("trial-order-resend-policy.json").toString());c.addProperty("review_policy",DATA.resolve("trial-human-review-policy.json").toString());c.addProperty("actor","ORDER_READ_AGENT");c.addProperty("screen_fixture","FILTER");c.addProperty("max_model_calls",6);c.addProperty("timeout_seconds",180);Path config=d.resolve("config.json"),input=d.resolve("input.json");WorkLifecycle.persist(config,c);Files.copy(DATA.resolve("voc.json"),input);return new Case(d,input,config);
    }
    static VocIntake.Transport model() {
        return (command,dir,timeout)-> {
            JsonObject answer;String session;
            if(Files.exists(dir.resolve("input.json"))) {answer=read(ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-1/response.json"));JsonObject raw=read(dir.resolve("input.json"));answer.add("voc_id",raw.get("source_record_id"));answer.add("intake_responsible_role",raw.get("intake_responsible_role"));session="local-workflow-classifier";}
            else if(dir.getFileName().toString().equals("decision")) {String text=Files.readString(dir.resolve("request.txt"));JsonObject input=VocIntake.parseObject(text.split("\\nINPUT_JSON\\n",2)[1]),observations=input.getAsJsonObject("observations");var route=NextAction.route(input.getAsJsonObject("policy"),observations);answer=WorkflowTest.proposal(VocIntake.string(input,"work_id"),observations,route.action(),route.reason(),route.gaps());session="local-workflow-query";}
            else if(dir.getFileName().toString().equals("round-1")) {answer=WorkflowTest.toolCalls();session="local-workflow-query";}
            else {JsonObject feedback=VocIntake.parseObject(Files.readString(dir.resolve("request.txt")));answer=new JsonObject();answer.addProperty("kind","OBSERVATIONS");answer.add("observations",feedback.get("tool_results").deepCopy());answer.add("cause",JsonNull.INSTANCE);answer.addProperty("resolved",false);answer.addProperty("action_permission","NONE");session="local-workflow-query";}
            WorkflowTest.emit(dir,answer,session);return new VocIntake.CallResult(0,false);
        };
    }
    static void oneEntry() throws Exception {
        Case c=fixture();Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),TOOL,model());JsonObject state=read(flow.resolve("state.json"));ok(VocIntake.string(state,"status").equals("WAITING_HUMAN"),"문의 하나로 분류→조사→허용 접수→화면 원인 조사→사람 대기까지 자동 연결");
        ok(WorkLedger.integer(state,"ai_calls")==4 && VocIntake.string(state.getAsJsonObject("screen_analysis"),"cause").equals("SCREEN_FILTER_EXCLUSION"),"AI 판단과 실제 화면 원인 비교를 연결");JsonObject backend=read(WorkflowTest.orderBackend(flow).resolve("service.json"));ok(backend.getAsJsonArray("receipts").size()==1,"같은 기존 주문 접수 1건");
        JsonObject request=read(flow.resolve("human-request.json"));ok(request.get("work_id").equals(state.get("work_id")) && VocIntake.string(request,"acceptance_status").equals("PENDING"),"같은 업무의 실제 로컬 요청, 인수 전 책임 유지");ok(Files.exists(flow.resolve("summary.json")) && !NextAction.bool(read(flow.resolve("summary.json")),"resolved"),"미해결과 사람 대기를 한 결과에서 확인");JsonObject summary=VocWorkflow.show(flow);ok(VocIntake.string(summary,"inquiry_responsible_role").equals("VOC_INTAKE") && VocIntake.string(summary,"work_responsible_role").equals("ORDER_OPERATIONS"),"문의 응대 책임과 담당 업무 책임을 함께 보존");System.out.println("PASS workflow.one-input-to-authorized-action-display-investigation-and-human-wait");
    }
    static void recoverUnknown() throws Exception {
        Case c=fixture();boolean[] sent={false};OrderResend.Wire lost=(api,method,request)->{var r=api.call(method,request);if(method.equals("POST")) sent[0]=true;if(sent[0]) throw new java.net.http.HttpTimeoutException("합성 송신/확인 응답 유실");return r;};Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),TOOL,new VocWorkflow.Hooks(model(),lost,()->{}));JsonObject before=read(flow.resolve("state.json"));ok(VocIntake.string(before,"status").equals("RESULT_UNKNOWN"),"불명 상태와 자동 실행 중단");String work=VocIntake.string(before,"work_id"),action=VocIntake.string(before,"action_id");VocWorkflow.resume(flow,TOOL,new VocWorkflow.Hooks((a,b,t)->{throw new AssertionError("복구에 새 AI 호출 금지");},SyntheticOrderService::call,()->{}));JsonObject after=read(flow.resolve("state.json"));ok(VocIntake.string(after,"status").equals("WAITING_HUMAN") && WorkLedger.integer(after,"ai_calls")==4 && work.equals(VocIntake.string(after,"work_id")) && action.equals(VocIntake.string(after,"action_id")),"같은 문의/조치의 GET 확인 후 남은 화면 조사만 연결");ok(read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"복구에 주문 재송신 없음");System.out.println("PASS workflow.unknown-send-resumes-without-ai-or-post-replay");
    }
    static void stopped() throws Exception {
        Case c=fixture();Path flow=c.dir().resolve("flow");VocWorkflow.start(c.input(),c.config(),flow,TOOL,new VocWorkflow.Hooks(model(),SyntheticOrderService::call,()->VocWorkflow.stop(flow,"송신 직전 중지")));ok(VocIntake.string(read(flow.resolve("state.json")),"status").equals("STOPPED") && read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"현재 중지 요청은 송신 직전에도 적용");System.out.println("PASS workflow.stop-before-post-no-external-send");
    }
    static void cli() throws Exception {
        Case c=fixture();Path flow=c.dir().resolve("flow");var bytes=new java.io.ByteArrayOutputStream();String[] args={"start","--input",c.input().toString(),"--config",c.config().toString(),"--workflow-dir",flow.toString()};try(var out=new java.io.PrintStream(bytes)) {ok(VocWorkflow.cli(args,out,out,model())==0,"한 명령 통합 실행");}ok(VocIntake.string(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)),"status").equals("WAITING_HUMAN"),"제품 CLI 처리 결과 출력");bytes.reset();try(var out=new java.io.PrintStream(bytes)) {ok(VocWorkflow.cli(new String[]{"show","--workflow-dir",flow.toString()},out,out,(a,b,t)->{throw new AssertionError("조회에 AI 금지");})==0,"새 실행 없이 같은 문의 요약 조회");}ok(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject("human_request").get("work_id").equals(read(flow.resolve("state.json")).get("work_id")),"CLI 요청 번호와 업무 연결");System.out.println("PASS workflow.cli-single-start-and-summary-readback");
    }
    static void origins(Case c,java.util.function.Consumer<JsonObject> change) throws Exception {JsonObject source=read(DATA.resolve("origins.json"));change.accept(source);Path p=c.dir().resolve("origins.json");WorkLifecycle.persist(p,source);JsonObject config=read(c.config());config.addProperty("origins",p.toString());WorkLifecycle.persist(c.config(),config);}
    static void branching() throws Exception {
        Case accepted=fixture();origins(accepted,source->source.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001"));Path a=VocWorkflow.start(accepted.input(),accepted.config(),accepted.dir().resolve("flow"),TOOL,model());JsonObject as=read(a.resolve("state.json"));ok(as.get("action_id").isJsonNull() && VocIntake.string(as,"status").equals("WAITING_HUMAN") && VocIntake.string(as,"next_action").equals("REQUEST_DISPLAY_EVIDENCE"),"已접수면 송신 건너뛰고 화면 자료 요청");ok(read(WorkflowTest.orderBackend(a).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"이미 접수된 주문에 새 접수증 없음");System.out.println("PASS workflow.already-accepted-skips-resend");
        Case visible=fixture();origins(visible,source->{source.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");source.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");});Path v=VocWorkflow.start(visible.input(),visible.config(),visible.dir().resolve("flow"),TOOL,model());ok(VocIntake.string(read(v.resolve("state.json")),"status").equals("READY_FOR_CLOSEOUT") && !NextAction.bool(VocWorkflow.show(v),"resolved") && read(v.resolve("state.json")).get("action_id").isJsonNull(),"현재 표시 확인을 자동 전체 종결/추가 송신으로 바꾸지 않음");System.out.println("PASS workflow.visible-symptom-confirmation-is-not-customer-closeout");
        Case mismatch=fixture();origins(mismatch,source->source.getAsJsonObject("payment").addProperty("amount",19000));Path m=VocWorkflow.start(mismatch.input(),mismatch.config(),mismatch.dir().resolve("flow"),TOOL,model());JsonObject ms=read(m.resolve("state.json"));ok(VocIntake.string(ms,"status").equals("WAITING_HUMAN") && ms.has("review_request") && ms.get("action_id").isJsonNull(),"금액 불일치는 기존 사람 검토 요청 생성으로 연결");System.out.println("PASS workflow.payment-mismatch-creates-existing-human-review-request");
    }
    static void boundaries() throws Exception {
        Case cap=fixture();JsonObject config=read(cap.config());config.addProperty("max_model_calls",3);WorkLifecycle.persist(cap.config(),config);Path f=VocWorkflow.start(cap.input(),cap.config(),cap.dir().resolve("flow"),TOOL,model());ok(VocIntake.string(read(f.resolve("state.json")),"status").equals("HELD") && WorkLedger.integer(read(f.resolve("state.json")),"ai_calls")==3 && read(WorkflowTest.orderBackend(f).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"한도에서는 새 AI/송신 중단");VocWorkflow.resume(f,TOOL,new VocWorkflow.Hooks((a,b,t)->{throw new AssertionError("실패한 AI의 맹목 재호출 금지");},SyntheticOrderService::call,()->{}));ok(WorkLedger.integer(read(f.resolve("state.json")),"ai_calls")==3,"모델 실패/한도에서 자동 재시도 없음");System.out.println("PASS workflow.model-budget-and-unknown-ai-state-no-blind-retry");
        Case duplicate=fixture();Path d=VocWorkflow.start(duplicate.input(),duplicate.config(),duplicate.dir().resolve("flow"),TOOL,model());String hash=VocWorkflow.digest(d.resolve("state.json"));boolean rejected=false;try {VocWorkflow.start(duplicate.input(),duplicate.config(),d,TOOL,model());}catch(IllegalArgumentException expected) {rejected=true;}VocWorkflow.resume(d,TOOL,new VocWorkflow.Hooks((a,b,t)->{throw new AssertionError("대기 중 재분류 금지");},SyntheticOrderService::call,()->{}));ok(rejected && hash.equals(VocWorkflow.digest(d.resolve("state.json"))),"기존 문의 재초기화/대기 중 자동 재개 금지");System.out.println("PASS workflow.duplicate-start-and-pending-resume-preserve-same-work");
        Case revoked=fixture();Path r=revoked.dir().resolve("flow");var delegate=model();VocIntake.Transport revoke=(command,dir,timeout)->{var result=delegate.call(command,dir,timeout);if(dir.getFileName().toString().equals("decision")) {JsonObject policy=read(r.resolve("safety-policy.json"));for(JsonElement grant:policy.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants")) if(VocIntake.string(grant.getAsJsonObject(),"actor").equals("ORDER_READ_AGENT")) grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("EXECUTE_RESEND"));WorkLifecycle.persist(r.resolve("safety-policy.json"),policy);}return result;};VocWorkflow.start(revoked.input(),revoked.config(),r,TOOL,revoke);ok(VocIntake.string(read(r.resolve("state.json")),"status").equals("HELD") && WorkLedger.integer(read(r.resolve("state.json")),"ai_calls")==4 && read(r.resolve("state.json")).has("decision") && read(WorkflowTest.orderBackend(r).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"판단 후 실행 권한 회수 시 접수 금지");JsonObject stopPolicy=read(r.resolve("safety-policy.json"));for(JsonElement grant:stopPolicy.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants")) if(VocIntake.string(grant.getAsJsonObject(),"actor").equals("ORDER_READ_AGENT")) grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("STOP_AUTOMATION"));WorkLifecycle.persist(r.resolve("safety-policy.json"),stopPolicy);boolean stopDenied=false;try {VocWorkflow.stop(r,"중지 권한 회수 후 요청");}catch(IllegalArgumentException expected) {stopDenied=true;}ok(stopDenied && !Files.exists(r.resolve("stop.json")),"조회 권한만으로 중지 권한 우회 금지");System.out.println("PASS workflow.execution-permission-revoked-no-post");
    }
    static void twoInquiries() throws Exception {
        Case c = fixture();
        Path secondInput = c.dir().resolve("second-input.json");
        JsonObject other = read(c.input());
        other.addProperty("source_record_id", "VOC-TEST-002");
        other.addProperty("intake_responsible_role","SYNTHETIC_SECOND_INTAKE");
        WorkLifecycle.persist(secondInput, other);
        int[] posts = {0};
        OrderResend.Wire count = (api, method, request) -> {
            if (method.equals("POST")) posts[0]++;
            return api.call(method, request);
        };
        var hooks = new VocWorkflow.Hooks(model(), count, () -> {});
        Path first = VocWorkflow.start(c.input(), c.config(), c.dir().resolve("first"), TOOL, hooks);
        Path second = VocWorkflow.start(secondInput, c.config(), c.dir().resolve("second"), TOOL, hooks);
        JsonObject a = VocWorkflow.load(first), b = VocWorkflow.load(second);
        ok(posts[0] == 1, "두 문의의 실제 재전송 요청 수 = " + posts[0]);
        ok(!a.get("inquiry_id").equals(b.get("inquiry_id")) && !a.get("work_id").equals(b.get("work_id")), "문의와 담당 업무 분리");
        ok(VocIntake.string(VocWorkflow.show(first),"inquiry_responsible_role").equals("VOC_INTAKE")
            && VocIntake.string(VocWorkflow.show(second),"inquiry_responsible_role").equals("SYNTHETIC_SECOND_INTAKE"),
            "각 문의가 지정한 별도 응대 책임 유지");
        ok(a.get("backend_instance").equals(b.get("backend_instance")), "같은 가상 플랫폼 주문 원본");
        ok(InquirySummary.originalDispatch(first,a).get("attempt_id").equals(b.getAsJsonObject("observed_prior_resend").get("attempt_id")), "후속 문의는 자기 조회 및 원래 송신 번호만 기록");
        ok(b.get("status").getAsString().equals("WAITING_HUMAN"), "두 번째 문의도 현재 접수 상태에서 후속 조사");
        String before = VocWorkflow.digest(second.resolve("state.json"));
        VocWorkflow.stop(first, "첫 문의 철회");
        ok(!Files.exists(second.resolve("stop.json")) && before.equals(VocWorkflow.digest(second.resolve("state.json"))), "철회 범위 분리");
        System.out.println("PASS workflow.two-inquiries-independent-work-and-one-send");
    }
    static void overlappingInquiries(boolean lose, boolean withdraw) throws Exception {
        Case c = fixture();
        JsonObject other = read(c.input());
        other.addProperty("source_record_id","VOC-TEST-002");
        Path input = c.dir().resolve("second.json");
        WorkLifecycle.persist(input,other);
        var both = new java.util.concurrent.CyclicBarrier(2);
        var posts = new java.util.concurrent.atomic.AtomicInteger();
        Path first = c.dir().resolve("first"), second = c.dir().resolve("second");
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var jobs = new ArrayList<java.util.concurrent.Future<Path>>();
            for (Path flow : List.of(first,second)) {
                boolean[] initial = {true};
                OrderResend.Wire wire = (api, method, request) -> {
                    if (method.equals("GET") && initial[0]) {
                        initial[0] = false;
                        var result = api.call(method,request);
                        both.await(15, java.util.concurrent.TimeUnit.SECONDS);
                        return result;
                    }
                    if (method.equals("POST")) {
                        posts.incrementAndGet();
                        if (lose) throw new java.net.http.HttpTimeoutException("서버 접수 여부 불명");
                    }
                    return api.call(method,request);
                };
                jobs.add(pool.submit(() -> VocWorkflow.start(flow.equals(first) ? c.input() : input,
                    c.config(),flow,TOOL,new VocWorkflow.Hooks(model(),wire,() -> {
                        if (withdraw && flow.equals(first)) VocWorkflow.stop(flow,"첫 문의 철회");
                    }))));
            }
            for (var job : jobs) job.get();
        }
        ok(posts.get()==1, "두 동시 문의 송신 요청 합계");
        JsonObject a=VocWorkflow.load(first), b=VocWorkflow.load(second);
        ok(!a.get("work_id").equals(b.get("work_id")) && !a.get("action_id").equals(b.get("action_id")), "문의별 업무와 조치 근거");
        JsonObject ae=InquirySummary.originalDispatch(first,a), be=InquirySummary.originalDispatch(second,b);
        if (withdraw) {
            ok(Files.exists(first.resolve("stop.json")) && !Files.exists(second.resolve("stop.json"))
                && b.get("send_outcome").getAsString().equals("ACCEPTED_VERIFIED"), "철회 뒤 남은 문의가 독립 확인");
        } else {
            JsonObject linked=ae.has("shared_attempt_id")?ae:be, sender=ae.has("shared_attempt_id")?be:ae;
            ok(linked.get("shared_attempt_id").equals(sender.get("attempt_id")), "문의별 장부에서 동일 송신 시도 추적");
            String expected=lose?"NOT_CONFIRMED_NO_RESEND":"ACCEPTED_VERIFIED";
            ok(a.get("send_outcome").getAsString().equals(expected) && b.get("send_outcome").getAsString().equals(expected),
                "두 문의 모두 독립 조회 결과 사용");
        }
        OrderResend.Wire noPost=(api,method,req)->{ok(method.equals("GET"),"재전달 후 송신 금지");return api.call(method,req);};
        Path replay=OrderResend.run(VocWorkflow.safetyInputs(second,b),VocWorkflow.backend(second,b),
            VocIntake.string(b,"action_id"),new OrderResend.Hooks(()->{},noPost,()->{}));
        ok(read(replay.resolve("manifest.json")).get("new_post_requests").getAsInt()==0,"재전달은 기존 시도 조회");
        ok(read(VocWorkflow.backend(second,b).resolve("service.json")).getAsJsonArray("receipts").size()==(lose?0:1),"실제 접수증 수 대조");
        System.out.println("PASS workflow.overlap-"+(withdraw?"withdrawn":lose?"uncertain":"accepted"));
    }
    static void separateTargetsAndLegacy() throws Exception {
        Case c=fixture();
        Path flow=c.dir().resolve("flow");
        JsonObject state=new JsonObject();
        state.addProperty("order_scope","local");
        state.add("target",ExecutionSafety.target("ORDER-A","STORE-A"));
        Path base=VocWorkflow.backend(flow,state);
        state.add("target",ExecutionSafety.target("ORDER-B","STORE-A"));
        ok(!base.equals(VocWorkflow.backend(flow,state)), "다른 주문 분리");
        state.add("target",ExecutionSafety.target("ORDER-A","STORE-B"));
        ok(!base.equals(VocWorkflow.backend(flow,state)), "다른 점포 분리");
        state.getAsJsonObject("target").addProperty("action","REFUND");
        WorkflowTest.rejected(()->VocWorkflow.backend(flow,state));
        JsonObject wrong=read(c.input());
        wrong.getAsJsonObject("reporter").addProperty("store_id","STORE-OTHER");
        Path wrongInput=c.dir().resolve("wrong.json");
        WorkLifecycle.persist(wrongInput,wrong);
        WorkflowTest.rejected(()->VocWorkflow.start(wrongInput,c.config(),flow,TOOL,model()));
        ok(!Files.exists(flow),"잘못 연결된 점포는 실행 전 차단");
        Path legacy=Files.createDirectory(c.dir().resolve("old"));
        Files.copy(c.config(),legacy.resolve("config.json"));
        SyntheticOrderService.initialize(legacy.resolve("backend"),DATA.resolve("origins.json"));
        String old=VocWorkflow.digest(legacy.resolve("backend/service.json"));
        WorkflowTest.rejected(()->VocWorkflow.start(c.input(),c.config(),flow,TOOL,model()));
        ok(old.equals(VocWorkflow.digest(legacy.resolve("backend/service.json"))),"이전 장부 보존 및 중복 원본 생성 보류");
        System.out.println("PASS workflow.order-store-action-and-legacy-isolation");
    }
    static JsonObject paymentReply(JsonObject review) {
        JsonObject reply=new JsonObject(),item=new JsonObject();
        reply.add("request_id",review.get("request_id").deepCopy());
        reply.add("request_version",review.get("version").deepCopy());
        reply.add("work_id",review.get("work_id").deepCopy());
        reply.addProperty("reply_id","payment-complete");
        item.addProperty("item_id","AMOUNT_REVIEW");item.addProperty("kind","CORRECTION_REPORTED");
        item.addProperty("message","가상 주문과 결제 금액 확인 완료");
        JsonArray items=new JsonArray();items.add(item);reply.add("items",items);
        return reply;
    }

    static void paymentFollowupBlocked(String expected) throws Exception {
        Case c=fixture();
        origins(c,source->source.getAsJsonObject("payment").addProperty("amount",19000));
        Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("review"),TOOL,model());
        JsonObject review=VocWorkflow.acceptReview(flow,"REVIEWER-TEST-001");
        Path backend=WorkflowTest.orderBackend(flow);
        SyntheticOrderService.locked(backend,(source,file)->{
            source.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",18000);
            WorkLifecycle.persist(file,source);
            return null;
        });
        Path policy=flow.resolve("safety-policy.json");
        JsonObject original=read(policy);
        VocIntake.Transport delegate=model(),transport=(command,dir,timeout)->{
            var result=delegate.call(command,dir,timeout);
            if(dir.getFileName().toString().equals("decision")) {
                if(expected.equals("EVIDENCE_CONFLICT")) {
                    JsonObject wrong=new JsonObject();
                    wrong.add("target",ExecutionSafety.target("ORDER-OTHER","STORE-OTHER"));
                    WorkLifecycle.persist(backend.resolve("dispatch.json"),wrong);
                } else {
                    JsonObject revoked=original.deepCopy();
                    String permission=expected.equals("EVIDENCE_UNAVAILABLE")?"READ_SAFETY":"EXECUTE_RESEND";
                    for(JsonElement grant:revoked.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants")) {
                        if(VocIntake.string(grant.getAsJsonObject(),"actor").equals("ORDER_READ_AGENT"))
                            grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive(permission));
                    }
                    WorkLifecycle.persist(policy,revoked);
                }
            }
            return result;
        };
        JsonObject ack=VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",paymentReply(review),TOOL,transport);
        ok("RESUMED".equals(VocIntake.string(ack.getAsJsonObject("request"),"status")),"결제 검토는 완료");
        // 검증 전용 읽기 권한을 복원한 뒤 저장된 최종 결과를 확인한다.
        if(expected.equals("EVIDENCE_UNAVAILABLE")) WorkLifecycle.persist(policy,original);
        JsonObject shown=VocWorkflow.show(flow);
        ok(expected.equals(VocIntake.string(shown.getAsJsonObject("payment_followup"),"outcome"))
            && "HELD".equals(VocIntake.string(shown,"status")),"검사 실패 이유와 보류 상태 보존");
        if(expected.equals("CHECKED_NOT_ACCEPTED"))
            ok("REQUEST_EXECUTION_AUTHORITY_REVIEW".equals(VocIntake.string(shown,"next_action"))
                && "EXECUTE_RESEND".equals(VocIntake.string(shown.getAsJsonObject("hold_guidance"),"required_permission")),"현재 실행 권한 요청");
        else ok("VERIFY_PAYMENT_FOLLOWUP_EVIDENCE".equals(VocIntake.string(shown,"next_action")),"누락·충돌 근거 확인 요청");
        ok(read(backend.resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"확정되지 않은 조치 실행 금지");
        try(var files=Files.walk(flow.resolve("runs"))) {
            for(Path file:files.filter(p->p.getFileName().toString().equals("api-audit.json")).toList()) {
                JsonElement log=JsonParser.parseString(Files.readString(file));
                if(log.isJsonObject()) for(JsonElement event:log.getAsJsonObject().getAsJsonArray("events"))
                    ok(!new JsonPrimitive("POST").equals(event.getAsJsonObject().get("method")),"차단된 조치 POST 없음");
            }
        }
        System.out.println("PASS workflow.payment-blocked-"+expected);
    }
    static void paymentAfterSharedAttempt(boolean received) throws Exception {
        Case c=fixture();
        origins(c,source->source.getAsJsonObject("payment").addProperty("amount",19000));
        Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("review"),TOOL,model());
        JsonObject review=VocWorkflow.acceptReview(flow,"REVIEWER-TEST-001");
        Path backend=WorkflowTest.orderBackend(flow);
        SyntheticOrderService.locked(backend,(source,file)->{
            source.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",18000);
            WorkLifecycle.persist(file,source);
            return null;
        });
        JsonObject other=read(c.input());other.addProperty("source_record_id","VOC-OTHER-REQUEST");
        Path otherInput=c.dir().resolve("second.json");WorkLifecycle.persist(otherInput,other);
        int[] posts={0};
        OrderResend.Wire wire=(api,method,payload)->{
            if("POST".equals(method)) {
                posts[0]++;
                if(!received) throw new java.io.IOException("합성 전송 결과 유실");
            }
            return api.call(method,payload);
        };
        VocWorkflow.start(otherInput,c.config(),c.dir().resolve("other"),TOOL,new VocWorkflow.Hooks(model(),wire,()->{}));
        JsonObject reply=paymentReply(review);
        VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,TOOL,model());
        JsonObject summary=VocWorkflow.show(flow);
        ok(summary.has("payment_followup"),"결제 완료 뒤 점포 접수와 공유 송신 이력을 독립 대조");
        String expected=received?"ALREADY_ACCEPTED":"PRIOR_ATTEMPT_UNCONFIRMED";
        ok(expected.equals(VocIntake.string(summary.getAsJsonObject("payment_followup"),"outcome")),"실제 접수와 송신 결과 불명 구분");
        ok(summary.getAsJsonObject("payment_followup").get("prior_attempt_id").equals(read(backend.resolve("dispatch.json")).get("attempt_id")),"원래 시도 번호를 확인 근거에 보존");
        ok(posts[0]==1 && summary.get("action_id").isJsonNull() && read(backend.resolve("service.json")).getAsJsonArray("receipts").size()==(received?1:0),"다른 문의의 기존 송신 재실행 금지");
        String digest=VocWorkflow.digest(flow.resolve("state.json"));
        VocWorkflow.handleReview(flow,"REVIEWER-TEST-001",reply,TOOL,model());
        ok(digest.equals(VocWorkflow.digest(flow.resolve("state.json"))),"중복 결제 응답은 재조회/송신 없음");
        System.out.println("PASS workflow.payment-checks-prior-attempt-"+expected);
    }
    static Path pendingDisplay() throws Exception {
        Case c=fixture();
        JsonObject config=read(c.config());
        config.addProperty("screen_fixture","PENDING");
        config.addProperty("screen_review_policy",DATA.resolve("trial-screen-review-policy.json").toString());
        WorkLifecycle.persist(c.config(),config);
        return VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),TOOL,model());
    }
    static void displayRecheck() throws Exception {
        Path flow=pendingDisplay();
        JsonObject state=read(flow.resolve("state.json"));
        ok(state.has("display_recheck"),"점포 반영 대기 시 다음 조회 시각을 저장해야 합니다");
        var first=java.time.Instant.parse(VocIntake.string(state.getAsJsonObject("display_recheck"),"due_at"));
        Path backend=WorkflowTest.orderBackend(flow).resolve("service.json");
        String original=VocWorkflow.digest(backend);
        DisplayRecheck.check(flow,first.minusSeconds(1),()->{});
        ok(state.equals(VocWorkflow.load(flow)),"예약 전 재조회 금지");
        DisplayRecheck.check(flow,first,()->{});
        DisplayRecheck.check(flow,first,()->{});
        ok(WorkLedger.integer(VocWorkflow.load(flow).getAsJsonObject("display_recheck"),"attempts")==1,"같은 예약 시각 단 한 번만 조회");
        DisplayRecheck.check(flow,first.plusSeconds(30),()->{});
        DisplayRecheck.check(flow,first.plusSeconds(60),()->{});
        JsonObject last=VocWorkflow.load(flow);
        ok("WAITING_HUMAN".equals(VocIntake.string(last,"status")) &&
            "REVIEW_DISPLAY_PROCESSING_QUEUE".equals(VocIntake.string(last,"next_action")),"지속 대기는 정확히 3회 후 담당 인계");
        DisplayRecheck.check(flow,first.plusSeconds(100),()->{});
        ok(last.equals(VocWorkflow.load(flow)) && original.equals(VocWorkflow.digest(backend)) &&
           last.get("ai_calls").equals(state.get("ai_calls")),"중복 조회·재전송·AI 호출 없음");
        System.out.println("PASS display-recheck.persisted-schedule-due-once-bounded-handoff-no-post");
        Path visible=pendingDisplay();
        applyDisplay(visible,true);
        DisplayRecheck.check(visible,java.time.Instant.now().plusSeconds(31),()->{});
        JsonObject cleared=VocWorkflow.show(visible);
        ok("READY_FOR_CLOSEOUT".equals(VocIntake.string(cleared,"status")) &&
            NextAction.bool(cleared.getAsJsonObject("last_verified_facts"),"visible") &&
            "CLEARED_VERIFIED_IN_SYNTHETIC_QUERY".equals(VocIntake.string(cleared,"initial_symptom_status")),"독립 조회로 접수와 실제 표시가 확인되어야 마무리 가능");
        ok(!Files.exists(visible.resolve("human-request.json")),"표시 확인 뒤 불필요한 화면 검토 없음");
        System.out.println("PASS display-recheck.original-order-and-current-display-confirmed");
        Path filtered=pendingDisplay();
        JsonObject pendingSource=read(filtered.resolve("display/display.json"));
        applyDisplay(filtered,false);
        DisplayRecheck.check(filtered,java.time.Instant.now().plusSeconds(31),()->{});
        JsonObject waiting=VocWorkflow.load(filtered);
        ok("REQUEST_SCREEN_FILTER_REVIEW".equals(VocIntake.string(waiting,"next_action")) &&
            ScreenReview.connected(filtered),"반영 대기 뒤 필터 제외를 확인하면 실제 화면 검토 업무 생성");
        VocWorkflow.acceptReview(filtered,"HUMAN-TEST-001");
        ok("ACCEPTED".equals(VocIntake.string(ScreenReview.request(filtered,VocWorkflow.load(filtered)),"acceptance_status")),"검토자가 요청 인수 가능");
        Path originalRequest=filtered.resolve("human-request.json");
        String baseDigest=VocWorkflow.digest(originalRequest);
        int revision=WorkLedger.integer(ScreenReview.request(filtered,VocWorkflow.load(filtered)),"revision");
        enterDisplayWait(filtered);
        DisplayRecheck.check(filtered,java.time.Instant.now().plusSeconds(31),()->{});
        JsonObject reopened=ScreenReview.request(filtered,VocWorkflow.load(filtered));
        ok("OPEN".equals(VocIntake.string(reopened,"verification_status")) && "ACCEPTED".equals(VocIntake.string(reopened,"acceptance_status")) &&
            WorkLedger.integer(reopened,"revision")==revision+1 && baseDigest.equals(VocWorkflow.digest(originalRequest)),"기존 필터 검토를 새 근거로 재개하고 원본·인수 이력 보존");
        WorkLifecycle.persist(filtered.resolve("display/display.json"),pendingSource);
        enterDisplayWait(filtered);
        var due=java.time.Instant.now().plusSeconds(31);
        for(int i=0;i<3;i++) DisplayRecheck.check(filtered,due.plusSeconds(i*31),()->{});
        JsonObject displayView=InquirySummary.view(filtered,"HUMAN-TEST-001");
        ok("REVIEW_DISPLAY_PROCESSING_QUEUE".equals(VocIntake.string(displayView.getAsJsonObject("summary"),"next_action")) &&
            !NextAction.bool(displayView.getAsJsonObject("actions"),"report") &&
            baseDigest.equals(VocWorkflow.digest(originalRequest)), "반영 대기 한도 뒤 다른 담당 업무는 이전 필터 검토 권한과 분리");
        boolean deniedOld=false;
        try {ScreenReview.accept(filtered,"HUMAN-TEST-001");}catch(IllegalArgumentException expected) {deniedOld=true;}
        ok(deniedOld,"종료된 화면 검토의 직접 응답 금지");
        Files.move(filtered.resolve("display-handoff.json"),filtered.resolve("preserved-display-handoff.json"));
        boolean missingHeld=false;
        try {ScreenReview.connected(filtered);}catch(IllegalArgumentException expected) {missingHeld=true;}
        ok(missingHeld,"현재 요청 유실 시 이전 검토 요청으로 자동 전환 금지");
        System.out.println("PASS display-recheck.pending-to-filter-review-and-accept-reopen-preserve-handoff");
        Path stopped=pendingDisplay();VocWorkflow.stop(stopped,"시험 중지");
        DisplayRecheck.check(stopped,java.time.Instant.now().plusSeconds(31),()->{});
        ok("STOPPED".equals(VocIntake.string(VocWorkflow.load(stopped),"status")),"중지한 문의 조회 금지");
        Path denied=pendingDisplay();
        JsonObject permission=read(denied.resolve("display-policy.json"));
        permission.getAsJsonArray("permissions").remove(new JsonPrimitive("RECORD_DISPLAY_DIAGNOSIS"));
        WorkLifecycle.persist(denied.resolve("display-policy.json"),permission);
        DisplayRecheck.check(denied,java.time.Instant.now().plusSeconds(31),()->{});
        ok("REQUEST_DISPLAY_EVIDENCE".equals(VocIntake.string(VocWorkflow.load(denied),"next_action")),"권한 회수 시 원본 조사 금지");
        System.out.println("PASS display-recheck.workflow-stop-and-revoked-evidence-rights");
    }
    static void enterDisplayWait(Path root) throws Exception {
        JsonObject state=VocWorkflow.load(root);state.addProperty("status","WAITING_EXTERNAL");
        state.addProperty("next_action","WAIT_FOR_DISPLAY_PROCESSING");
        DisplayRecheck.register(state,java.time.Instant.now());
        VocWorkflow.event(root,state,"WAITING_EXTERNAL_PROCESSING");
    }
    static void applyDisplay(Path visible,boolean included) throws Exception {
        Path displayFile=visible.resolve("display/display.json");
        JsonObject display=read(displayFile), source=read(WorkflowTest.orderBackend(visible).resolve("service.json"));
        JsonObject order=source.getAsJsonObject("origins").getAsJsonObject("order"), job=display.getAsJsonObject("processing");
        JsonObject model=SyntheticDisplayService.materialize(order,VocIntake.string(job,"job_id"),false);
        if(included) source.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").add(order.get("id").deepCopy());
        WorkLifecycle.persist(WorkflowTest.orderBackend(visible).resolve("service.json"),source);
        display.getAsJsonObject("backend_anchor").addProperty("version",SyntheticOrderService.version(source));
        display.add("model",model);job.addProperty("status","APPLIED");
        SyntheticDisplayService.event(job.getAsJsonArray("history"),"ATTEMPT_STARTED");SyntheticDisplayService.event(job.getAsJsonArray("history"),"APPLIED");
        JsonObject result=display.getAsJsonObject("result");
        if(!included) {
            JsonObject query=display.getAsJsonObject("query");JsonArray statuses=new JsonArray();statuses.add("FULFILLED");
            query.add("statuses",statuses);result.addProperty("query_digest",ReviewLedger.hash(query.toString()));
        }
        result.addProperty("included",included);result.addProperty("evaluated_at",java.time.Instant.now().toString());
        result.addProperty("model_digest",ReviewLedger.hash(model.toString()));WorkLifecycle.persist(displayFile,display);
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("display-recheck")) {displayRecheck();return;}
        if(args.length>0 && args[0].equals("recover")) {recoverUnknown();return;}if(args.length>0 && args[0].equals("stop")) {stopped();return;}if(args.length>0 && args[0].equals("cli")) {cli();return;}
        displayRecheck();paymentAfterSharedAttempt(false);paymentAfterSharedAttempt(true);
        for(String blocked:List.of("EVIDENCE_CONFLICT","EVIDENCE_UNAVAILABLE","CHECKED_NOT_ACCEPTED")) paymentFollowupBlocked(blocked);
        separateTargetsAndLegacy();twoInquiries();overlappingInquiries(false,false);overlappingInquiries(true,false);overlappingInquiries(false,true);oneEntry();recoverUnknown();stopped();cli();branching();boundaries();
    }
}
