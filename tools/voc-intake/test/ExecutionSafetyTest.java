import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 모델을 호출하지 않고 기존 분류 응답을 재생한다. 원본 조회는 실제 루프백 HTTP다. */
public final class ExecutionSafetyTest {
    static final Path ROOT=WorkflowTest.ROOT;
    record Fixture(Path dir,Path work,String id,Path policy,Path origins,Path store,Path runs) {
        ExecutionSafety.Inputs inputs() {return new ExecutionSafety.Inputs(work,id,policy,origins,store,runs,"ORDER_READ_AGENT");}
    }
    static Fixture fixture() throws Exception {
        Path d=WorkflowTest.scratch(),w=WorkflowTest.workFixture();String id=WorkflowTest.id(w);
        WorkLifecycle.start(w,id,"safety-fixture",WorkflowTest.policy());
        JsonObject obs=WorkflowTest.observations(),data=new JsonObject();data.addProperty("query_run_id","replayed-query");data.addProperty("query_session_id","replayed-query");data.add("observations",obs);
        WorkLifecycle.change(w,id,"safety-fixture","OBSERVATIONS_RECORDED",data);data=new JsonObject();data.addProperty("session_id","replayed-decision");data.add("proposal",WorkflowTest.proposal(id,obs,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps()));
        WorkLifecycle.change(w,id,"safety-fixture","NEXT_ACTION_RECORDED",data);
        Path policy=d.resolve("policy.json"),origins=d.resolve("origins.json");Files.writeString(policy,policy().toString());Files.copy(ROOT.resolve("data/connection-check/intake-only/origins.json"),origins);
        return new Fixture(d,w,id,policy,origins,d.resolve("actions"),d.resolve("runs"));
    }
    static JsonObject policy() {
        return VocIntake.parseObject("{\"schema_version\":1,\"synthetic\":true,\"version\":\"trial-safety-v1\",\"rules\":[{\"rule_id\":\"resend-test-001\",\"version\":\"1\",\"enabled\":true,\"action\":\"RESEND_ORIGINAL_ORDER\",\"order_id\":\"ORDER-TEST-001\",\"store_id\":\"STORE-TEST-001\",\"grants\":[{\"actor\":\"ORDER_READ_AGENT\",\"permissions\":[\"PREPARE_RESEND\",\"READ_SAFETY\",\"STOP_AUTOMATION\",\"REQUEST_HANDOVER\"]},{\"actor\":\"HUMAN-TEST-001\",\"permissions\":[\"READ_SAFETY\",\"ACCEPT_HANDOVER\"]}]}]}");
    }
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static void ok(boolean value,String reason) {WorkflowTest.require(value,reason);}
    static void preparation() throws Exception {
        Fixture f=fixture();String before=Files.readString(f.work()),origin=Files.readString(f.origins());
        Path run=ExecutionSafety.run(f.inputs(),null);JsonObject result=read(run.resolve("result.json"));
        ok(VocIntake.string(result,"status").equals("HELD"),"미확인 외부 안전 기능/실행 권한은 보류해야 함");
        ok(VocIntake.string(result,"external_action_permission").equals("NONE") && VocIntake.string(result,"transmission_status").equals("NOT_SENT"),"준비를 전송 허가로 바꾸면 안 됨");
        ok(result.getAsJsonObject("checks").keySet().equals(new HashSet<>(NextAction.SAFETY_GAPS)),"8개 안전 조건을 모두 따로 기록");
        for(String name:List.of("EXTERNAL_CONDITIONAL_EXECUTION","EXTERNAL_IDEMPOTENCY","FRESH_STATE_AT_EXECUTION")) ok(VocIntake.string(result.getAsJsonObject("checks").getAsJsonObject(name),"state").equals("UNKNOWN"),"읽기 API가 외부 실행 안전을 입증하지 않음");
        ok(read(run.resolve("manifest.json")).get("ai_called").getAsBoolean()==false && read(run.resolve("observations.json")).getAsJsonArray("observations").size()==3,"AI 없이 실제 세 원본 조회");
        ok(JsonParser.parseString(Files.readString(run.resolve("api-audit.json"))).getAsJsonArray().size()==3,"실제 HTTP 근거 보존");
        ok(Files.readString(f.work()).equals(before) && Files.readString(f.origins()).equals(origin),"기존 업무 및 원본 보존");
        JsonObject store=read(f.store().resolve("state.json"));ok(store.getAsJsonArray("events").size()==1,"보내기 전 실행 의도·근거 장부 확보");
        System.out.println("PASS safety.prepare-current-origins-eight-checks-no-send");
    }
    static void duplicates() throws Exception {
        Fixture f=fixture();Path first=ExecutionSafety.run(f.inputs(),null);JsonObject result=read(first.resolve("result.json"));String ledger=Files.readString(f.store().resolve("state.json"));
        Path again=ExecutionSafety.run(f.inputs(),null);ok(read(again.resolve("result.json")).equals(result),"동일 의도를 새 작업으로 만들지 않음");
        ok(VocIntake.string(read(again.resolve("manifest.json")),"state").equals("EXISTING_INTENT_REFERENCE_ONLY") && !Files.exists(again.resolve("api-audit.json")),"중복 전달은 새 조회/실행을 시작하지 않음");
        ok(Files.readString(f.store().resolve("state.json")).equals(ledger),"중복은 실행 이력을 덧붙이지 않음");System.out.println("PASS safety.duplicate-intent-no-new-query-or-write");
        Fixture other=fixture();ExecutionSafety.Inputs shared=new ExecutionSafety.Inputs(other.work(),other.id(),other.policy(),other.origins(),f.store(),other.runs(),"ORDER_READ_AGENT");Path sharedRun=ExecutionSafety.run(shared,null);
        ok(!read(sharedRun.resolve("result.json")).get("action_id").equals(result.get("action_id")) && !other.id().equals(f.id()),"서로 다른 문의여도 동일 외부 작업의 문의별 준비 근거 보존");
        ok(VocIntake.string(read(sharedRun.resolve("context.json")),"work_id").equals(other.id()) && VocIntake.string(read(sharedRun.resolve("result.json")),"work_id").equals(other.id()),"문의 번호는 합치지 않고 요청 업무와 최초 실행 업무를 구분");System.out.println("PASS safety.same-target-across-inquiries-retains-local-intents");
        WorkflowTest.rejected(()->SafetyLedger.existing(read(f.store().resolve("state.json")),ExecutionSafety.key(ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001"))));
        Fixture parallel=fixture();var start=new java.util.concurrent.CountDownLatch(1);Set<String> ids=new HashSet<>();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)) {
            List<java.util.concurrent.Future<Path>> jobs=new ArrayList<>();for(int i=0;i<8;i++) jobs.add(pool.submit(()->{start.await();return ExecutionSafety.run(parallel.inputs(),null);}));start.countDown();
            for(var job:jobs) ids.add(VocIntake.string(read(job.get().resolve("result.json")),"action_id"));
        }
        ok(ids.size()==1 && read(parallel.store().resolve("state.json")).getAsJsonArray("events").size()==1,"동시 준비를 하나의 로컬 의도로 제한");System.out.println("PASS safety.concurrent-preparation-one-local-intent");
    }
    static void recheck() throws Exception {
        Fixture f=fixture();JsonObject original=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json"));String id=VocIntake.string(original,"action_id");
        JsonObject origins=read(f.origins());origins.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");Files.writeString(f.origins(),origins.toString());
        JsonObject checked=read(ExecutionSafety.run(f.inputs(),id).resolve("result.json"));ok(checked.get("action_id").equals(original.get("action_id")),"재검사는 새 실행 번호를 만들지 않음");
        ok(VocIntake.string(checked.getAsJsonObject("checks").getAsJsonObject("EXECUTION_POLICY"),"state").equals("BLOCKED"),"접수된 원본 주문은 재전송 준비에서 차단");ok(!checked.get("source_version").equals(original.get("source_version")),"과거 읽기 결과가 아닌 현재 원본 지문");
        ok(read(f.store().resolve("state.json")).getAsJsonArray("events").size()==2,"원래 의도 보존하고 재검사 이력만 추가");System.out.println("PASS safety.recheck-current-acceptance-with-same-action-id");
        Fixture granted=fixture();JsonObject policy=read(granted.policy());policy.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions").add("EXECUTE_RESEND");Files.writeString(granted.policy(),policy.toString());
        JsonObject allowed=read(ExecutionSafety.run(granted.inputs(),null).resolve("result.json"));
        ok(VocIntake.string(allowed.getAsJsonObject("checks").getAsJsonObject("CURRENT_ACTION_AUTHORITY"),"state").equals("PASS") && VocIntake.string(allowed,"external_action_permission").equals("NONE"),"합성 정책 권한만 있어도 외부 보장은 미확인이므로 미허가");System.out.println("PASS safety.synthetic-authority-cannot-bypass-external-guarantees");
        WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),"ACT-not-valid"));WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),"ACT-00000000-0000-0000-0000-000000000000"));System.out.println("PASS safety.recheck-rejects-malformed-and-unknown-action-id");
    }
    static void stop() throws Exception {
        Fixture f=fixture();JsonObject t=ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001");
        JsonObject control=ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","STOPPED",null,null,"합성 중지 시험");ok(control.get("stopped").getAsBoolean(),"대상 범위 중지 저장");
        JsonObject result=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json"));ok(VocIntake.string(result.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals("BLOCKED"),"중지한 대상은 이전 판단이 있어도 보류");
        String before=Files.readString(f.store().resolve("state.json"));ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","STOPPED",null,null,"합성 중지 시험");ok(Files.readString(f.store().resolve("state.json")).equals(before),"같은 중지를 중복 기록하지 않음");System.out.println("PASS safety.scoped-stop-blocks-prepared-action");
    }
    static void handover() throws Exception {
        Fixture f=fixture();JsonObject t=ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001");String request="HANDOVER-TEST-001",before=Files.readString(f.work());
        JsonObject scope=ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","HANDOVER_REQUESTED",request,"HUMAN-TEST-001","재전송 조치 범위 인계 시험");
        ok(VocIntake.string(scope,"responsible_role").equals("ORDER_OPERATIONS") && VocIntake.string(scope.getAsJsonObject("handover"),"status").equals("PENDING"),"인계 요청만으로 책임을 넘기지 않음");
        JsonObject result=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json"));ok(VocIntake.string(result.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals("PASS"),"미인수 요청을 인수 수락으로 치환하지 않음");System.out.println("PASS safety.handover-request-keeps-existing-responsibility");
        WorkflowTest.rejected(()->ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","HANDOVER_ACCEPTED",request,null,"잘못된 인수"));
        scope=ExecutionSafety.control(f.store(),f.policy(),t,"HUMAN-TEST-001","HANDOVER_ACCEPTED",request,null,"합성 운영자 명시 인수");ok(VocIntake.string(scope,"responsible_role").equals("HUMAN-TEST-001"),"해당 조치 범위의 사람 인수만 기록");
        JsonObject checked=read(ExecutionSafety.run(f.inputs(),VocIntake.string(result,"action_id")).resolve("result.json"));ok(VocIntake.string(checked.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals("BLOCKED"),"사람이 인수한 조치 범위 자동화 보류");ok(Files.readString(f.work()).equals(before),"문의 전체/원래 조사 담당 인수를 바꾸지 않음");
        String state=Files.readString(f.store().resolve("state.json"));ExecutionSafety.control(f.store(),f.policy(),t,"HUMAN-TEST-001","HANDOVER_ACCEPTED",request,null,"합성 운영자 명시 인수");ok(Files.readString(f.store().resolve("state.json")).equals(state),"인수 중복 수신은 무변경");
        WorkflowTest.rejected(()->ExecutionSafety.control(f.store(),f.policy(),t,"HUMAN-TEST-001","HANDOVER_ACCEPTED","OLD-REQUEST",null,"늦은 다른 요청 인수"));System.out.println("PASS safety.accepted-scoped-handover-blocks-automation-without-whole-work-transfer");
    }
    static void lateBoundary(String mutation) throws Exception {
        Fixture f=fixture();int[] calls={0};HumanReview.SourceRead reader=(api,tool,args)-> {
            JsonObject response=api.lookup(tool,args);int n=++calls[0];
            if(mutation.equals("read-timeout")) throw new java.net.http.HttpTimeoutException("합성 응답 유실");
            if(n==(mutation.equals("revoked") || mutation.equals("source-changed")?1:3)) {
                if(mutation.equals("revoked")) {JsonObject p=read(f.policy());p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().add("permissions",new JsonArray());Files.writeString(f.policy(),p.toString());}
                if(mutation.equals("source-changed")) {JsonObject o=read(f.origins());o.getAsJsonObject("payment").addProperty("refunded",true);Files.writeString(f.origins(),o.toString());}
                if(mutation.equals("policy-changed")) {JsonObject p=read(f.policy());p.getAsJsonArray("rules").get(0).getAsJsonObject().addProperty("version","2");Files.writeString(f.policy(),p.toString());}
                if(mutation.equals("late-stop")) ExecutionSafety.control(f.store(),f.policy(),ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001"),"ORDER_READ_AGENT","STOPPED",null,null,"최종 조회 후 중지");
                if(mutation.equals("unrelated-policy")) {JsonObject p=read(f.policy());p.addProperty("version","unrelated-update");p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(1).getAsJsonObject().getAsJsonArray("permissions").add("REQUEST_HANDOVER");Files.writeString(f.policy(),p.toString());}
                if(mutation.equals("unrelated-service-right")) {JsonObject p=read(f.policy());JsonArray rights=p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions");rights.remove(new JsonPrimitive("STOP_AUTOMATION"));Files.writeString(f.policy(),p.toString());}
                if(mutation.equals("record-write-failure")) Files.createDirectory(f.store().resolve("state.json"));
                if(mutation.equals("result-output-failure")) {try(var children=Files.list(f.runs())) {Path run=children.findFirst().orElseThrow();Files.createDirectory(run.resolve("result.json"));}}
            }
            return response;
        };
        boolean success=Set.of("late-stop","unrelated-policy","unrelated-service-right").contains(mutation);Path run=null;
        try {run=ExecutionSafety.run(f.inputs(),null,reader);ok(success,"변경·장애 검사를 성공 처리하면 안 됨");}
        catch(IllegalArgumentException failure) {if(success) throw failure;}
        if(success) {JsonObject r=read(run.resolve("result.json"));ok(VocIntake.string(r.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals(mutation.equals("late-stop")?"BLOCKED":"PASS"),"최종 중지 적용·무관한 권한 변경은 해당 검사에 영향 없음");}
        else {int expected=Set.of("read-timeout","revoked","source-changed").contains(mutation)?1:3;ok(calls[0]==expected,"실패 후 자동 반복 조회 금지");
            try(var children=Files.list(f.runs())) {run=children.findFirst().orElseThrow();}JsonArray audit=JsonParser.parseString(Files.readString(run.resolve("api-audit.json"))).getAsJsonArray();ok(audit.size()==expected,"받은/유실된 마지막 서버 흔적 보존");
            if(mutation.equals("result-output-failure")) {ok(read(f.store().resolve("state.json")).getAsJsonArray("events").size()==1,"출력 저장 실패와 실행 의도 저장 성공을 구분");JsonObject m=read(run.resolve("manifest.json"));ok(VocIntake.string(m,"state").equals("RESULT_OUTPUT_FAILED_INTENT_RECORDED"),"어느 기록이 성공했는지 표시");int old=calls[0];Path duplicate=ExecutionSafety.run(f.inputs(),null,reader);ok(calls[0]==old && VocIntake.string(read(duplicate.resolve("manifest.json")),"state").equals("EXISTING_INTENT_REFERENCE_ONLY"),"저장된 의도를 다시 만들거나 조회하지 않음");}
            else ok(!Files.exists(f.store().resolve("state.json")) || Files.isDirectory(f.store().resolve("state.json")),"실패한 검사를 준비 성공 이력으로 남기지 않음");
        }
        System.out.println("PASS safety.boundary-"+mutation);
    }
    static void invalidStoredEvidence() throws Exception {
        Fixture f=fixture();JsonObject result=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json"));
        JsonObject policy=result.deepCopy();policy.getAsJsonObject("policy").getAsJsonObject("grant").getAsJsonArray("permissions").add("EXECUTE_RESEND");
        WorkflowTest.rejected(()->ExecutionSafety.validateResult(policy));System.out.println("PASS safety.record-cannot-contradict-current-authority-proof");
        JsonObject source=result.deepCopy();source.getAsJsonObject("observations").getAsJsonArray("observations").get(0).getAsJsonObject().getAsJsonObject("response").addProperty("source_version","a".repeat(64));
        WorkflowTest.rejected(()->ExecutionSafety.validateResult(source));System.out.println("PASS safety.record-cannot-mix-source-versions");
    }
    static void commandLine() throws Exception {
        var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();ok(ExecutionSafety.cli(new String[]{"--help"},new java.io.PrintStream(out),new java.io.PrintStream(err))==0 && out.toString().contains("전송하지 않습니다"),"명령 도움말과 미전송 범위");
        Fixture f=fixture();String[] prepare={"prepare","--work-record",f.work().toString(),"--work-id",f.id(),"--policy",f.policy().toString(),"--origins",f.origins().toString(),"--store-dir",f.store().toString(),"--runs-dir",f.runs().toString(),"--actor","ORDER_READ_AGENT"};out.reset();
        ok(ExecutionSafety.cli(prepare,new java.io.PrintStream(out),new java.io.PrintStream(err))==0 && err.size()==0,"단일 진입점에서 현재 업무→현재 원본→안전 기록 연결");JsonObject prepared=VocIntake.parseObject(out.toString());String id=VocIntake.string(prepared,"action_id");
        String[] show={"show","--policy",f.policy().toString(),"--store-dir",f.store().toString(),"--actor","HUMAN-TEST-001","--order-id","ORDER-TEST-001","--store-id","STORE-TEST-001"};out.reset();String before=Files.readString(f.store().resolve("state.json"));
        ok(ExecutionSafety.cli(show,new java.io.PrintStream(out),new java.io.PrintStream(err))==0,"AI·원본 연결 없이 현재 실행 이력·중지·인계 조회");JsonObject shown=VocIntake.parseObject(out.toString());ok(shown.getAsJsonObject("record").get("action_id").getAsString().equals(id) && shown.get("record_is_historical_not_clearance").getAsBoolean(),"지난 검사 결과가 지금 허가는 아님을 표시");ok(Files.readString(f.store().resolve("state.json")).equals(before),"조회는 상태를 갱신하지 않음");System.out.println("PASS safety.cli-prepare-and-authorized-no-ai-show");
        for(String[] bad:List.of(new String[]{"send"},new String[]{"prepare","--execute","true"},new String[]{"prepare","--actor","ORDER_READ_AGENT","--actor","ORDER_READ_AGENT"},new String[]{"show"})) {out.reset();ok(ExecutionSafety.cli(bad,new java.io.PrintStream(out),new java.io.PrintStream(err))==1,"미지원 실행/옵션/필수 누락은 거부");}
        System.out.println("PASS safety.cli-rejects-send-overrides-duplicates-and-missing-options");
    }
    static void disabledPolicyReadAndStop() throws Exception {
        Fixture f=fixture();ExecutionSafety.run(f.inputs(),null);JsonObject p=read(f.policy());p.getAsJsonArray("rules").get(0).getAsJsonObject().addProperty("enabled",false);Files.writeString(f.policy(),p.toString());
        JsonObject t=ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001");ExecutionSafety.rights(f.policy(),t,"HUMAN-TEST-001","READ_SAFETY");JsonObject stopped=ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","STOPPED",null,null,"자동 조치 정책 비활성 중에도 중지 가능");ok(NextAction.bool(stopped,"stopped"),"조치 비활성화와 권한 있는 이력 조회·중지는 분리");
        WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),null));System.out.println("PASS safety.disabled-action-policy-preserves-authorized-read-and-stop");
    }
    static void malformedIdAndStopHistory() throws Exception {
        Fixture f=fixture();JsonObject t=ExecutionSafety.target("ORDER-TEST-001","STORE-TEST-001");ExecutionSafety.control(f.store(),f.policy(),t,"ORDER_READ_AGENT","STOPPED",null,null,"중지 이력 일관성 시험");ExecutionSafety.run(f.inputs(),null);JsonObject ledger=read(f.store().resolve("state.json")),copy=ledger.deepCopy();JsonObject result=copy.getAsJsonArray("events").get(1).getAsJsonObject().getAsJsonObject("data");result.addProperty("action_id","ACT-"+"-".repeat(36));WorkflowTest.rejected(()->SafetyLedger.validate(copy));System.out.println("PASS safety.strict-action-id-format-before-lookup");
        JsonObject bad=ledger.deepCopy();bad.getAsJsonArray("events").get(1).getAsJsonObject().getAsJsonObject("data").getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK").addProperty("state","PASS");WorkflowTest.rejected(()->SafetyLedger.validate(bad));System.out.println("PASS safety.history-cannot-reopen-stopped-target");
    }
    static void sourceCase(String name,java.util.function.Consumer<JsonObject> mutate,String reason) throws Exception {
        Fixture f=fixture();JsonObject o=read(f.origins());mutate.accept(o);Files.writeString(f.origins(),o.toString());JsonObject result=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json")),check=result.getAsJsonObject("checks").getAsJsonObject("EXECUTION_POLICY");
        ok(VocIntake.string(check,"state").equals("BLOCKED") && VocIntake.string(check,"reason").equals(reason) && VocIntake.string(result,"transmission_status").equals("NOT_SENT"),"부적격/미확인 원본에서 조치 보류: "+name);System.out.println("PASS safety.source-"+name);
    }
    static void invalidPolicy(String name,java.util.function.Consumer<JsonObject> mutate) throws Exception {
        Fixture f=fixture();JsonObject p=read(f.policy());mutate.accept(p);Files.writeString(f.policy(),p.toString());WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),null));ok(!Files.exists(f.runs()) && !Files.exists(f.store().resolve("state.json")),"부적격 정책은 조회/준비 기록 전에 차단");System.out.println("PASS safety.policy-"+name);
    }
    static void coverage() throws Exception {
        sourceCase("refunded",o->o.getAsJsonObject("payment").addProperty("refunded",true),"ORDER_OR_PAYMENT_INELIGIBLE");
        sourceCase("order-cancelled",o->o.getAsJsonObject("order").addProperty("cancelled",true),"ORDER_OR_PAYMENT_INELIGIBLE");
        sourceCase("payment-cancelled",o->o.getAsJsonObject("payment").addProperty("cancelled",true),"ORDER_OR_PAYMENT_INELIGIBLE");
        sourceCase("payment-pending",o->o.getAsJsonObject("payment").addProperty("status","PENDING"),"ORDER_OR_PAYMENT_INELIGIBLE");
        sourceCase("amount-mismatch",o->o.getAsJsonObject("payment").addProperty("amount",19000),"PAYMENT_ORDER_MISMATCH");
        sourceCase("currency-mismatch",o->o.getAsJsonObject("payment").addProperty("currency","USD"),"PAYMENT_ORDER_MISMATCH");
        sourceCase("accepted-hidden",o->o.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001"),"ACCEPTED_BUT_NOT_VISIBLE");
        sourceCase("accepted-visible",o->{o.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");o.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");},"ACCEPTED_AND_VISIBLE");
        sourceCase("merchant-conflict",o->o.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001"),"MERCHANT_STATE_CONFLICT");
        sourceCase("order-not-found",o->o.add("order",JsonNull.INSTANCE),"ORDER_NOT_FOUND");
        sourceCase("payment-link-conflict",o->o.getAsJsonObject("payment").addProperty("order_id","ORDER-OTHER"),"SOURCE_LINK_CONFLICT");
        sourceCase("store-scope-conflict",o->o.getAsJsonObject("order").addProperty("store_id","STORE-OTHER"),"READ_SCOPE_DENIED");
        sourceCase("payment-not-found",o->o.add("payment",JsonNull.INSTANCE),"SOURCE_UNAVAILABLE");
        sourceCase("malformed-merchant-list",o->o.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add(42),"SOURCE_UNAVAILABLE");
        sourceCase("real-data-prohibited",o->o.addProperty("synthetic",false),"SOURCE_UNAVAILABLE");
        invalidPolicy("not-synthetic",p->p.addProperty("synthetic",false));
        invalidPolicy("unknown-override",p->p.addProperty("external_safety_verified",true));
        invalidPolicy("wrong-action",p->p.getAsJsonArray("rules").get(0).getAsJsonObject().addProperty("action","REFUND"));
        invalidPolicy("wrong-target",p->p.getAsJsonArray("rules").get(0).getAsJsonObject().addProperty("order_id","ORDER-OTHER"));
        invalidPolicy("no-prepare-right",p->p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().add("permissions",new JsonArray()));
        invalidPolicy("duplicate-scope",p->{JsonObject second=p.getAsJsonArray("rules").get(0).getAsJsonObject().deepCopy();second.addProperty("rule_id","another-rule");p.getAsJsonArray("rules").add(second);});
        for(String symlink:List.of("state.json",".store.lock")) {Fixture f=fixture();Files.createDirectories(f.store());Files.createSymbolicLink(f.store().resolve(symlink),f.origins());WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),null));System.out.println("PASS safety.reject-symlink-"+symlink);}
        Fixture f=fixture();JsonObject p=read(f.policy()),other=p.getAsJsonArray("rules").get(0).getAsJsonObject().deepCopy();other.addProperty("rule_id","unrelated-order");other.addProperty("order_id","ORDER-OTHER");p.getAsJsonArray("rules").add(other);Files.writeString(f.policy(),p.toString());ExecutionSafety.control(f.store(),f.policy(),ExecutionSafety.target("ORDER-OTHER","STORE-TEST-001"),"ORDER_READ_AGENT","STOPPED",null,null,"무관한 주문 중지");JsonObject r=read(ExecutionSafety.run(f.inputs(),null).resolve("result.json"));ok(VocIntake.string(r.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals("PASS"),"무관한 주문 중지가 해당 주문을 중지하지 않음");System.out.println("PASS safety.stop-affects-only-selected-order-action-scope");
    }
    static void crossProcess() throws Exception {
        Fixture f=fixture();List<Process> jobs=new ArrayList<>();String javaBin=Path.of(System.getProperty("java.home"),"bin","java").toString();
        for(int i=0;i<4;i++) jobs.add(new ProcessBuilder(javaBin,"--add-modules","jdk.httpserver","-cp",System.getProperty("java.class.path"),"ExecutionSafety","prepare","--work-record",f.work().toString(),"--work-id",f.id(),"--policy",f.policy().toString(),"--origins",f.origins().toString(),"--store-dir",f.store().toString(),"--runs-dir",f.runs().toString(),"--actor","ORDER_READ_AGENT").redirectErrorStream(true).start());
        Set<String> ids=new HashSet<>();for(Process job:jobs) {ok(job.waitFor(60,java.util.concurrent.TimeUnit.SECONDS),"로컬 자식 프로세스 완료 한도");String output=new String(job.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);ok(job.exitValue()==0,"독립 프로세스 준비 실패: "+output);ids.add(VocIntake.string(VocIntake.parseObject(output),"action_id"));}ok(ids.size()==1 && read(f.store().resolve("state.json")).getAsJsonArray("events").size()==1,"별도 JVM의 동시 준비에서 한 의도만 저장");System.out.println("PASS safety.four-processes-one-local-intent");
    }
    static void unknownActionPreflight() throws Exception {
        Fixture f=fixture();WorkflowTest.rejected(()->ExecutionSafety.run(f.inputs(),"ACT-00000000-0000-0000-0000-000000000000"));ok(!Files.exists(f.runs()),"없는 실행 번호는 검사 시작 기록을 만들기 전에 거부");System.out.println("PASS safety.unknown-action-rejected-before-starting-run");
    }
    public static void main(String[] args) throws Exception {preparation();duplicates();recheck();stop();handover();for(String m:List.of("late-stop","revoked","source-changed","policy-changed","unrelated-policy","unrelated-service-right","read-timeout","record-write-failure","result-output-failure")) lateBoundary(m);invalidStoredEvidence();commandLine();disabledPolicyReadAndStop();malformedIdAndStopHistory();coverage();crossProcess();unknownActionPreflight();}
}
