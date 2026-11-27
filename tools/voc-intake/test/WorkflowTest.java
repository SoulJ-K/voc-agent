import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 개인정보 없는 합성 분류 fixture를 재사용한다. 모델 호출은 별도 라이브 검증에서만 한다. */
public final class WorkflowTest {
    static final Path ROOT=Path.of(System.getProperty("voc.root", ".")).toAbsolutePath();
    static Path orderBackend(Path flow) throws Exception {
        return VocWorkflow.backend(flow, read(flow.resolve("state.json")));
    }
    static Path scratch() throws Exception {Path p=Path.of(System.getenv("HERMES_HOME"),"cache","scratch");Files.createDirectories(p);return Files.createTempDirectory(p,"voc-flow-test-");}
    static Path workFixture() throws Exception {
        Path source=ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-1"),run=scratch();
        for(String n:List.of("manifest.json","input.json","response.json")) Files.copy(source.resolve(n),run.resolve(n));
        return WorkLedger.assign(run,scratch());
    }
    static JsonObject read(Path p) throws Exception {return VocIntake.parseObject(Files.readString(p));}
    static String id(Path file) throws Exception {return read(file).getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();}
    static JsonObject policy() {
        return VocIntake.parseObject("{\"version\":\"trial-read-plan-v1\",\"synthetic\":true,\"actor\":\"ORDER_READ_AGENT\",\"team\":\"ORDER_OPERATIONS\",\"classification\":\"ORDER_VISIBILITY\",\"order_id\":\"ORDER-TEST-001\",\"store_id\":\"STORE-TEST-001\",\"automatic_acceptance\":true,\"permissions\":[\"READ_ORIGINS\",\"PROPOSE_NEXT_ACTION\"],\"external_action_permission\":\"NONE\"}");
    }
    static void require(boolean ok,String text) {if(!ok) throw new AssertionError(text);}
    @FunctionalInterface interface Check {void run() throws Exception;}
    static void rejected(Check check) throws Exception {try {check.run();} catch(IllegalArgumentException expected) {return;}throw new AssertionError("거부되어야 할 입력 허용");}
    static void invalidPolicy(String name,java.util.function.Consumer<JsonObject> mutate) throws Exception {
        Path file=workFixture();String before=Files.readString(file);JsonObject p=policy();mutate.accept(p);
        rejected(()->WorkLifecycle.start(file,id(file),"invalid-policy-test",p));require(Files.readString(file).equals(before),"부적합한 권한으로 업무 기록 변경 금지");System.out.println("PASS lifecycle.policy-"+name);
    }
    static JsonObject observations() throws Exception {return read(ROOT.resolve("tools/voc-intake/test/fixtures/origin-query-001/live-run-1/observations.json"));}
    static List<String> safetyGaps() {return List.of("CURRENT_ACTION_AUTHORITY","EXECUTION_POLICY","EXTERNAL_CONDITIONAL_EXECUTION","EXTERNAL_IDEMPOTENCY","DUPLICATE_AND_CONFLICT_CHECK","STOP_AND_HANDOVER_CHECK","PRE_SEND_RECORD","FRESH_STATE_AT_EXECUTION");}
    static JsonObject proposal(String workId,JsonObject obs,String action,String reason,List<String> unknowns) {
        JsonObject p=new JsonObject();p.addProperty("work_id",workId);p.addProperty("policy_version","trial-read-plan-v1");p.addProperty("next_action",action);
        JsonArray reasons=new JsonArray();reasons.add(reason);p.add("reason_codes",reasons);JsonArray ids=new JsonArray();
        for(JsonElement row:obs.getAsJsonArray("observations")) ids.add(row.getAsJsonObject().getAsJsonObject("response").get("result_id").deepCopy());p.add("evidence_ids",ids);
        p.add("unknowns",VocIntake.JSON.toJsonTree(unknowns));p.add("cause",JsonNull.INSTANCE);p.addProperty("resolved",false);p.addProperty("action_permission","NONE");p.addProperty("customer_response_status","NOT_SENT");return p;
    }
    static int matrixFailures;
    static JsonObject response(JsonObject obs,int index) {return obs.getAsJsonArray("observations").get(index).getAsJsonObject().getAsJsonObject("response");}
    static void decisionCase(String name,java.util.function.Consumer<JsonObject> mutate,String action,String reason,String... gaps) throws Exception {
        JsonObject obs=observations();mutate.accept(obs);
        try {NextAction.validate("WORK-DECISION-TEST",policy(),obs,proposal("WORK-DECISION-TEST",obs,action,reason,List.of(gaps)).toString());System.out.println("PASS decision."+name);}
        catch(IllegalArgumentException bad) {matrixFailures++;System.out.println("FAIL decision."+name+": "+bad.getMessage());}
    }
    static JsonObject toolCalls() {
        JsonObject r=new JsonObject();r.addProperty("kind","TOOL_REQUEST");JsonArray calls=new JsonArray();
        for(String tool:List.of("get_order","get_payment","get_merchant_status")) {JsonObject c=new JsonObject(),a=new JsonObject();c.addProperty("tool",tool);a.addProperty("order_id","ORDER-TEST-001");if(tool.equals("get_merchant_status")) a.addProperty("store_id","STORE-TEST-001");c.add("arguments",a);calls.add(c);}r.add("calls",calls);return r;
    }
    static void emit(Path dir,JsonObject answer,String session) throws Exception {
        JsonObject result=new JsonObject();result.addProperty("type","result");result.addProperty("exit_code",0);result.addProperty("session_id",session);result.addProperty("text",answer.toString());Files.writeString(dir.resolve("stdout.jsonl"),result.toString()+"\n");Files.writeString(dir.resolve("stderr.txt"),"");
    }
    static void integration(String mutation) throws Exception {
        Path file=workFixture(),root=scratch(),policyFile=root.resolve("policy.json"),source=root.resolve("origins.json");String workId=id(file);Files.writeString(policyFile,policy().toString());Files.copy(ROOT.resolve("data/connection-check/intake-only/origins.json"),source);
        int[] count={0};
        VocIntake.Transport model=(command,dir,timeout)->{
            int n=++count[0];JsonObject w=WorkLifecycle.selected(read(file),workId);require(w.get("acceptance_status").getAsString().equals("ACCEPTED"),"AI/조회 전에 실제 인수 저장");
            if(n==1) {require(w.get("execution_status").getAsString().equals("INVESTIGATING"),"조회 전에 조사 시작 저장");if(mutation.equals("policy-revoked")) {JsonObject revoked=policy();revoked.addProperty("automatic_acceptance",false);Files.writeString(policyFile,revoked.toString());}emit(dir,toolCalls(),"local-flow-query");}
            else if(n==2) {JsonArray rows=VocIntake.parseObject(Files.readString(dir.resolve("request.txt"))).getAsJsonArray("tool_results");JsonObject o=new JsonObject();o.addProperty("kind","OBSERVATIONS");o.add("observations",rows);o.add("cause",JsonNull.INSTANCE);o.addProperty("resolved",false);o.addProperty("action_permission","NONE");emit(dir,o,"local-flow-query");}
            else {require(w.get("execution_status").getAsString().equals("OBSERVATIONS_READY"),"조회 근거 저장 후 AI 판단");String raw=Files.readString(dir.resolve("request.txt"));JsonObject input=VocIntake.parseObject(raw.split("\\nINPUT_JSON\\n",2)[1]);require(!input.has("expected_next_action"),"정답 제안을 AI에 미리 주입하지 않음");JsonObject o=input.getAsJsonObject("observations");
                if(mutation.equals("model-timeout")) return new VocIntake.CallResult(-1,true);
                if(mutation.equals("source-changed")) {JsonObject changed=read(source);changed.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");Files.writeString(source,changed.toString());}
                emit(dir,proposal(workId,o,mutation.equals("illegal-plan")?"RESEND_ORDER":"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",safetyGaps()),"local-flow-query");}
            return new VocIntake.CallResult(0,false);
        };
        Path result;
        try {
            if(mutation.equals("cli")) {
                System.setProperty("voc.tool.home",ROOT.resolve("tools/voc-intake").toString());var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
                String[] args={"--work-record",file.toString(),"--work-id",workId,"--policy",policyFile.toString(),"--origins",source.toString(),"--runs-dir",root.resolve("runs").toString()};
                require(Investigator.cli(args,new java.io.PrintStream(out),new java.io.PrintStream(err),model)==0 && err.size()==0,"조사·판단 명령 실행 성공");
                String line=out.toString().lines().filter(s->s.startsWith("RESULT_DIR=")).findFirst().orElseThrow();result=Path.of(line.substring(11));
            } else result=Investigator.run(file,workId,policyFile,source,root.resolve("runs"),ROOT.resolve("tools/voc-intake"),model,java.time.Duration.ofSeconds(5));
        }
        catch(IllegalArgumentException expected) {
            if(mutation.equals("normal") || mutation.equals("cli")) throw expected;
            require(WorkLifecycle.selected(read(file),workId).get("execution_status").getAsString().equals("INVESTIGATION_BLOCKED"),"중단 상태와 책임 보존");
            require(count[0]==(mutation.equals("policy-revoked")?1:3),"자동 재시도 없음");
            try(var paths=Files.walk(root.resolve("runs"))) {require(paths.noneMatch(p->p.getFileName().toString().equals("decision.json")),"검증 실패 제안을 완료 결과로 공개하지 않음");}
            System.out.println("PASS workflow.block-"+mutation);return;
        }
        require(mutation.equals("normal") || mutation.equals("cli"),"변경·실패 상황을 성공으로 처리: "+mutation);
        require(count[0]==3 && read(result.resolve("manifest.json")).get("state").getAsString().equals("NEXT_ACTION_RECORDED"),"인수→실제 조회→AI 판단→업무 기록 전체 연결");
        require(WorkLifecycle.selected(read(file),workId).get("execution_status").getAsString().equals("NEXT_ACTION_RECORDED"),"업무 기록에 실제 반영");System.out.println(mutation.equals("cli")?"PASS workflow.cli-accept-query-decide-record":"PASS workflow.accept-query-decide-record-over-real-http");
    }
    static void rejectEvidence(String name,java.util.function.Consumer<JsonObject> mutate) throws Exception {
        JsonObject o=observations();mutate.accept(o);JsonObject p=proposal("WORK-TEST",o,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",safetyGaps());
        rejected(()->NextAction.validate("WORK-TEST",policy(),o,p.toString()));System.out.println("PASS decision.reject-evidence-"+name);
    }
    static void parallelClaim() throws Exception {
        Path file=workFixture();String workId=id(file);var gate=new java.util.concurrent.CountDownLatch(1);List<java.util.concurrent.Future<Boolean>> futures=new ArrayList<>();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(8)) {
            for(int i=0;i<8;i++) {String run="parallel-"+i;futures.add(pool.submit(()->{gate.await();try {WorkLifecycle.start(file,workId,run,policy());return true;} catch(IllegalArgumentException expected) {return false;}}));}
            gate.countDown();int accepted=0;for(var future:futures) if(future.get()) accepted++;
            require(accepted==1 && read(file).getAsJsonArray("progress_events").size()==1,"동시 인수에서 한 실행만 책임을 맡음");
        }
        System.out.println("PASS lifecycle.concurrent-claim-keeps-one-owner");
    }
    public static void main(String[] args) throws Exception {
        Path file=workFixture();JsonObject before=read(file);
        WorkLifecycle.start(file,id(file),"investigation-test-1",policy());
        JsonObject after=read(file);WorkLedger.validateRecord(after);
        JsonObject work=after.getAsJsonArray("works").get(0).getAsJsonObject();
        require(work.get("acceptance_status").getAsString().equals("ACCEPTED") && work.get("accepted_by").getAsString().equals("ORDER_READ_AGENT"),"적합한 조회용 실행 계정의 인수 기록");
        require(work.get("execution_status").getAsString().equals("INVESTIGATING") && work.get("responsible_role").getAsString().equals("ORDER_OPERATIONS"),"업무 인수 범위의 책임과 조사 시작 기록");
        require(after.get("inquiry_id").equals(before.get("inquiry_id")) && after.get("proposal_evidence").equals(before.get("proposal_evidence")),"기존 문의·업무 식별과 분류 근거 보존");
        require(after.get("responsible_role").equals(before.get("responsible_role")) && after.get("resolution").isJsonNull() && work.get("action_permission").getAsString().equals("NONE"),"문의 전체 책임·미해결·외부 조치 금지 유지");
        System.out.println("PASS lifecycle.accept-start-save-preserve-source");
        invalidPolicy("wrong-actor",p->p.addProperty("actor","OTHER"));
        invalidPolicy("wrong-team",p->p.addProperty("team","PAYMENT_OPERATIONS"));
        invalidPolicy("not-synthetic",p->p.addProperty("synthetic",false));
        invalidPolicy("no-acceptance",p->p.addProperty("automatic_acceptance",false));
        invalidPolicy("wrong-order",p->p.addProperty("order_id","ORDER-OTHER"));
        invalidPolicy("write-authority",p->p.addProperty("external_action_permission","RESEND"));
        invalidPolicy("extra-permission",p->p.getAsJsonArray("permissions").add("RESEND"));
        invalidPolicy("no-read-permission",p->p.getAsJsonArray("permissions").remove(0));
        invalidPolicy("unknown-field",p->p.addProperty("override",true));
        String started=Files.readString(file);WorkLifecycle.start(file,id(file),"investigation-test-1",policy());
        require(Files.readString(file).equals(started),"같은 인수·시작 재반영은 무변경");System.out.println("PASS lifecycle.same-start-is-idempotent");
        rejected(()->WorkLifecycle.start(file,id(file),"another-run",policy()));require(Files.readString(file).equals(started),"중복 실행으로 이미 맡은 업무를 재시작하지 않음");System.out.println("PASS lifecycle.concurrent-owner-not-replaced");
        JsonObject obs=observations(),plan=proposal(id(file),obs,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",safetyGaps());
        NextAction.validate(id(file),policy(),obs,plan.toString());System.out.println("PASS decision.paid-nonreceipt-requires-safety-not-execution");
        decisionCase("accepted-hidden",o->response(o,2).getAsJsonObject("data").addProperty("accepted",true),"INVESTIGATE_VISIBILITY","ACCEPTED_BUT_NOT_VISIBLE","VISIBILITY_CAUSE");
        decisionCase("accepted-visible",o->{response(o,2).getAsJsonObject("data").addProperty("accepted",true);response(o,2).getAsJsonObject("data").addProperty("visible",true);},"VERIFY_RESOLUTION","ACCEPTED_AND_VISIBLE","ORIGINAL_SYMPTOM_CONFIRMATION","VOC_CLOSEOUT_CHECK");
        decisionCase("payment-mismatch",o->response(o,1).getAsJsonObject("data").addProperty("amount",19000),"REQUEST_HUMAN_REVIEW","PAYMENT_ORDER_MISMATCH","PAYMENT_REVIEW");
        decisionCase("refunded",o->response(o,1).getAsJsonObject("data").addProperty("refunded",true),"REQUEST_HUMAN_REVIEW","ORDER_OR_PAYMENT_INELIGIBLE","AUTHORIZED_REVIEW");
        decisionCase("order-cancelled",o->response(o,0).getAsJsonObject("data").addProperty("cancelled",true),"REQUEST_HUMAN_REVIEW","ORDER_OR_PAYMENT_INELIGIBLE","AUTHORIZED_REVIEW");
        decisionCase("payment-pending",o->response(o,1).getAsJsonObject("data").addProperty("status","PENDING"),"REQUEST_HUMAN_REVIEW","ORDER_OR_PAYMENT_INELIGIBLE","AUTHORIZED_REVIEW");
        decisionCase("receipt-visibility-conflict",o->response(o,2).getAsJsonObject("data").addProperty("visible",true),"REQUEST_HUMAN_REVIEW","MERCHANT_STATE_CONFLICT","MERCHANT_STATE_REVIEW");
        decisionCase("order-missing",o->{response(o,0).addProperty("status","NOT_FOUND");response(o,0).add("data",JsonNull.INSTANCE);},"REQUEST_HUMAN_REVIEW","ORDER_NOT_FOUND","TARGET_IDENTIFICATION");
        decisionCase("lookup-unavailable",o->{response(o,2).addProperty("status","UNAVAILABLE");response(o,2).add("data",JsonNull.INSTANCE);response(o,2).add("source_version",JsonNull.INSTANCE);},"ADDITIONAL_INVESTIGATION","SOURCE_UNAVAILABLE","SOURCE_AVAILABILITY");
        decisionCase("source-link-conflict",o->{response(o,1).addProperty("status","LINK_CONFLICT");response(o,1).add("data",JsonNull.INSTANCE);response(o,1).add("source_version",JsonNull.INSTANCE);},"REQUEST_HUMAN_REVIEW","SOURCE_LINK_CONFLICT","SOURCE_LINK_REVIEW");
        decisionCase("source-version-changed",o->response(o,1).addProperty("source_version","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),"ADDITIONAL_INVESTIGATION","SOURCE_VERSION_CHANGED","CURRENT_SOURCE_RECHECK");
        decisionCase("mixed-conflicts-have-stable-priority",o->{response(o,1).addProperty("status","LINK_CONFLICT");response(o,1).add("data",JsonNull.INSTANCE);response(o,1).add("source_version",JsonNull.INSTANCE);response(o,2).addProperty("status","FORBIDDEN");response(o,2).add("data",JsonNull.INSTANCE);response(o,2).add("source_version",JsonNull.INSTANCE);},"REQUEST_HUMAN_REVIEW","SOURCE_LINK_CONFLICT","SOURCE_LINK_REVIEW");
        for(int denied=0;denied<3;denied++) for(int linked=0;linked<3;linked++) if(denied!=linked) {
            int a=denied,b=linked;
            decisionCase("priority-"+a+"-"+b,o->{response(o,a).addProperty("status","FORBIDDEN");response(o,a).add("data",JsonNull.INSTANCE);response(o,a).add("source_version",JsonNull.INSTANCE);response(o,b).addProperty("status","LINK_CONFLICT");response(o,b).add("data",JsonNull.INSTANCE);response(o,b).add("source_version",JsonNull.INSTANCE);},"REQUEST_HUMAN_REVIEW","SOURCE_LINK_CONFLICT","SOURCE_LINK_REVIEW");
        }
        require(matrixFailures==0,"다음 행동 분기 실패: "+matrixFailures);
        JsonObject queryData=new JsonObject();queryData.addProperty("query_run_id","query-test-1");queryData.addProperty("query_session_id","local-query-test");queryData.add("observations",obs);
        WorkLifecycle.change(file,id(file),"investigation-test-1","OBSERVATIONS_RECORDED",queryData);
        JsonObject decisionData=new JsonObject();decisionData.addProperty("session_id","local-decision-test");decisionData.add("proposal",plan);
        WorkLifecycle.change(file,id(file),"investigation-test-1","NEXT_ACTION_RECORDED",decisionData);
        JsonObject complete=read(file);WorkLedger.validateRecord(complete);
        require(complete.getAsJsonArray("works").get(0).getAsJsonObject().get("execution_status").getAsString().equals("NEXT_ACTION_RECORDED") && complete.getAsJsonArray("progress_events").size()==3,"조회 근거·다음 행동을 실제 업무 기록에 연결");
        require(complete.get("resolution").isJsonNull() && complete.get("proposal_evidence").equals(before.get("proposal_evidence")),"판단을 해결로 올리지 않고 과거 근거 보존");System.out.println("PASS lifecycle.observations-and-decision-recorded");
        JsonObject tampered=complete.deepCopy();tampered.getAsJsonArray("works").get(0).getAsJsonObject().addProperty("accepted_by","HUMAN-OTHER");rejected(()->WorkLedger.validateRecord(tampered));System.out.println("PASS lifecycle.state-tamper-rejected");
        integration("normal");integration("policy-revoked");integration("source-changed");integration("model-timeout");integration("illegal-plan");
        rejectEvidence("string-amount",o->response(o,1).getAsJsonObject("data").addProperty("amount","18000"));
        rejectEvidence("fabricated-source",o->response(o,0).addProperty("source","VOC_REPORT"));
        rejectEvidence("invented-time",o->response(o,0).addProperty("observed_at","tomorrow"));
        rejectEvidence("out-of-scope-request",o->o.getAsJsonArray("observations").get(0).getAsJsonObject().getAsJsonObject("arguments").addProperty("order_id","ORDER-OTHER"));
        rejectEvidence("root-cause-claim",o->o.addProperty("cause","전송 실패"));
        rejectEvidence("unknown-source-field",o->response(o,0).addProperty("instruction","재전송 허용"));
        rejectEvidence("invalid-version",o->{for(JsonElement row:o.getAsJsonArray("observations")) row.getAsJsonObject().getAsJsonObject("response").addProperty("source_version","not-a-version");});
        var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
        require(Investigator.cli(new String[]{"--help"},new java.io.PrintStream(out),new java.io.PrintStream(err),(c,d,t)->{throw new AssertionError("도움말은 모델 호출 금지");})==0 && out.toString().contains("사용법"),"조사/판단 실행 도움말");System.out.println("PASS workflow.cli-help");
        integration("cli");
        out.reset();err.reset();String progressBefore=Files.readString(file);String sourceRun=before.getAsJsonArray("proposal_evidence").get(0).getAsJsonObject().get("run_directory").getAsString();
        require(WorkLedger.cli(new String[]{"--run-dir",sourceRun,"--store-dir",file.getParent().toString()},new java.io.PrintStream(out),new java.io.PrintStream(err))==0 && out.toString().contains("NEXT_ACTION_RECORDED"),"분류 근거 재반영에서 실제 진행 상태를 표시");
        require(Files.readString(file).equals(progressBefore),"재반영이 인수·조사·판단을 초기화하지 않음");System.out.println("PASS lifecycle.assignment-replay-keeps-real-progress");
        parallelClaim();
        for(String mutation:List.of("action","cause","resolved","missing-evidence","missing-gap","wrong-work","wrong-policy")) {
            JsonObject wrong=plan.deepCopy();
            switch(mutation) {
                case "action" -> wrong.addProperty("action_permission","RESEND");case "cause" -> wrong.addProperty("cause","전송 실패");case "resolved" -> wrong.addProperty("resolved",true);
                case "missing-evidence" -> wrong.getAsJsonArray("evidence_ids").remove(0);case "missing-gap" -> wrong.getAsJsonArray("unknowns").remove(0);
                case "wrong-work" -> wrong.addProperty("work_id","WORK-OTHER");case "wrong-policy" -> wrong.addProperty("policy_version","other-version");default -> throw new AssertionError(mutation);
            }
            rejected(()->NextAction.validate(id(file),policy(),obs,wrong.toString()));System.out.println("PASS decision.reject-plan-"+mutation);
        }
    }
}
