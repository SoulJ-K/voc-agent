import com.google.gson.*;
import java.nio.file.*;

/** 근거는 실제 합성 처리기/조회기와 HTTP에서 생성한다. 정답 이름은 API에 넣지 않는다. */
public final class DisplayEvidenceTest {
    static void ok(boolean v,String why) {WorkflowTest.require(v,why);}
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static void service() throws Exception {
        var in=VisibilityFollowupTest.fixture();Path dir=in.backend().getParent().resolve("display-filter");String original=Files.readString(in.backend().resolve("service.json"));
        SyntheticDisplayService.initialize(dir,in.backend(),"FILTER");JsonObject response;
        try(var api=new SyntheticDisplayService(dir)) {response=api.lookup();ok(api.auditSnapshot().getAsJsonArray("events").size()==1,"실제 화면 원본 GET 흔적");}
        JsonObject data=response.getAsJsonObject("data");ok(VocIntake.string(data.getAsJsonObject("processing"),"status").equals("APPLIED") && !NextAction.bool(data.getAsJsonObject("result"),"included"),"실제 합성 반영은 성공했지만 조회 조건에서 제외됨");
        ok(VocIntake.string(data.getAsJsonObject("model"),"status").equals("PAID") && data.getAsJsonObject("query").getAsJsonArray("statuses").contains(new JsonPrimitive("FULFILLED")),"화면용 주문과 필터 조건의 차이 보존");ok(!data.has("scenario") && !data.has("cause") && Files.readString(in.backend().resolve("service.json")).equals(original),"정답 주입·기존 원본 변경 없음");System.out.println("PASS display.actual-projection-query-and-http-without-answer-label");
    }
    record Case(VisibilityFollowup.Inputs inputs,Path display,JsonObject visibility) {}
    static Case fixture(String scenario) throws Exception {
        var source=VisibilityFollowupTest.fixture();Path display=source.backend().getParent().resolve("display-"+scenario);SyntheticDisplayService.initialize(display,source.backend(),scenario);var in=new VisibilityFollowup.Inputs(source.work(),source.workId(),source.policy(),source.safety(),display.resolve("backend"),display.resolve("followups"),display.resolve("runs"),source.actor(),source.actionId());Path dir=VisibilityFollowup.run(in);return new Case(in,display,read(dir.resolve("report.json")));
    }
    static void diagnosis(String scenario,String code,String cause) throws Exception {
        var c=fixture(scenario);JsonObject response;try(var api=new SyntheticDisplayService(c.display())) {response=api.lookup();}JsonObject result=DisplayInvestigation.analyze(c.visibility(),response);ok(VocIntake.string(result,"diagnostic_code").equals(code),"화면 처리 기록·조건으로 상황 구분: "+result);ok(cause==null?result.get("cause").isJsonNull():VocIntake.string(result,"cause").equals(cause),"원인 확인과 미확인 구분");ok(!NextAction.bool(result,"resolved") && VocIntake.string(result,"external_action_permission").equals("NONE"),"진단은 해결/실행 허가가 아님");System.out.println("PASS display.evidence-diagnosis-"+scenario.toLowerCase(java.util.Locale.ROOT));
    }
    static void matrix() throws Exception {
        int failed=0;String[][] rows={{"FAILURE","PROCESSING_FAILURE_CONFIRMED","DISPLAY_PROCESSING_FAILURE"},{"PENDING","PROCESSING_PENDING",null},{"VISIBLE","DISPLAY_QUERY_VISIBLE",null},{"MISSING","DISPLAY_EVIDENCE_INCOMPLETE",null},{"CONFLICT","DISPLAY_EVIDENCE_CONFLICT",null},{"STALE","STALE_DISPLAY_EVIDENCE",null}};
        for(String[] row:rows) try {diagnosis(row[0],row[1],row[2]);} catch(AssertionError|IllegalArgumentException error) {failed++;System.out.println("FAIL display."+row[0]+": "+error.getMessage());}ok(failed==0,"화면 근거 상태별 구분 실패: "+failed);
    }
    static Path policy(Case c) throws Exception {
        JsonObject p=new JsonObject();p.addProperty("schema_version",1);p.addProperty("synthetic",true);p.addProperty("version","trial-display-read-v1");p.addProperty("actor",c.inputs().actor());p.addProperty("work_id",c.inputs().workId());p.addProperty("order_id","ORDER-TEST-001");p.addProperty("store_id","STORE-TEST-001");JsonArray permissions=new JsonArray();permissions.add("READ_DISPLAY_EVIDENCE");permissions.add("RECORD_DISPLAY_DIAGNOSIS");p.add("permissions",permissions);Path file=c.display().resolve("display-policy.json");WorkLifecycle.persist(file,p);return file;
    }
    static void connected() throws Exception {
        var c=fixture("FILTER");Path policy=policy(c);String source=Files.readString(c.inputs().backend().resolve("service.json")),original=Files.readString(c.inputs().work());Path run=DisplayInvestigation.run(c.inputs(),c.display(),policy);JsonObject report=read(run.resolve("report.json"));ok(VocIntake.string(report.getAsJsonObject("analysis"),"cause").equals("SCREEN_FILTER_EXCLUSION"),"화면 근거와 기존 업무 결과를 실제 연결");ok(DisplayInvestigation.show(c.inputs(),policy).getAsJsonArray("display_diagnoses").size()==1,"현재 권한으로 기록 다시 읽기");ok(Files.readString(c.inputs().backend().resolve("service.json")).equals(source) && Files.readString(c.inputs().work()).equals(original),"조사 과정에서 주문이나 업무 원문 수정 금지");System.out.println("PASS display.product-readonly-diagnosis-linked-to-same-work");
    }
    static void authorizedVerifier() throws Exception {
        var c=fixture("FILTER");Path p=policy(c);DisplayInvestigation.run(c.inputs(),c.display(),p);JsonObject changed=read(p);changed.addProperty("actor","HUMAN-TEST-001");WorkLifecycle.persist(p,changed);var a=c.inputs();var other=new VisibilityFollowup.Inputs(a.work(),a.workId(),a.policy(),a.safety(),a.backend(),a.followups(),a.runs(),"HUMAN-TEST-001",a.actionId());ok(DisplayInvestigation.show(other,p).getAsJsonArray("display_diagnoses").size()==1,"과거 조사자와 현재 권한 있는 조회자를 구분");System.out.println("PASS display.current-authorized-verifier-can-read-history");
    }
    static int linkedCount(Case c) throws Exception {try(var files=Files.newDirectoryStream(c.inputs().followups(),DisplayInvestigation.prefix(c.inputs())+"*.json")) {int n=0;for(Path ignored:files) n++;return n;}}
    static void repeat() throws Exception {
        var c=fixture("FILTER");Path p=policy(c);DisplayInvestigation.run(c.inputs(),c.display(),p);Path next=DisplayInvestigation.run(c.inputs(),c.display(),p);ok(VocIntake.string(read(next.resolve("manifest.json")),"state").equals("EXISTING_DIAGNOSIS_REFERENCE") && linkedCount(c)==1,"동일 근거 반복은 기존 판단 참조");System.out.println("PASS display.repeat-no-duplicate-diagnosis");
    }
    static void denied(String type) throws Exception {
        var c=fixture("FILTER");Path p=policy(c);JsonObject grant=read(p);
        if(type.equals("scope")) grant.addProperty("store_id","OTHER-STORE");
        else grant.getAsJsonArray("permissions").remove(new JsonPrimitive(type.equals("read")?"READ_DISPLAY_EVIDENCE":"RECORD_DISPLAY_DIAGNOSIS"));
        WorkLifecycle.persist(p,grant);WorkflowTest.rejected(()->DisplayInvestigation.run(c.inputs(),c.display(),p));ok(linkedCount(c)==0,"권한 없는 판단 연결 금지");System.out.println("PASS display.current-"+type+"-denied");
    }
    static void boundary(String type) throws Exception {
        var c=fixture("FILTER");Path p=policy(c);VisibilityFollowup.Step change=()-> {
            if(type.equals("display")) SyntheticDisplayService.locked(c.display(),(s,f)->{s.getAsJsonObject("query").getAsJsonArray("statuses").set(0,new JsonPrimitive("PAID"));WorkLifecycle.persist(f,s);return null;});
            if(type.equals("origin")) SyntheticOrderService.locked(c.inputs().backend(),(s,f)->{s.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("refunded",true);WorkLifecycle.persist(f,s);return null;});
            if(type.equals("policy")) {JsonObject grant=read(p);grant.getAsJsonArray("permissions").remove(new JsonPrimitive("RECORD_DISPLAY_DIAGNOSIS"));WorkLifecycle.persist(p,grant);}
            if(type.equals("work")) {JsonObject work=read(c.inputs().work());work.addProperty("updated_at","2000-01-01T00:00:00Z");WorkLifecycle.persist(c.inputs().work(),work);}
            if(type.equals("handover")) {ExecutionSafety.control(c.inputs().safety(),c.inputs().policy(),OrderResendTest.target(),"ORDER_READ_AGENT","HANDOVER_REQUESTED","display-test","HUMAN-TEST-001","조회 중 인계");ExecutionSafety.control(c.inputs().safety(),c.inputs().policy(),OrderResendTest.target(),"HUMAN-TEST-001","HANDOVER_ACCEPTED","display-test","HUMAN-TEST-001","조회 중 인수");}
        };
        WorkflowTest.rejected(()->DisplayInvestigation.run(c.inputs(),c.display(),p,new DisplayInvestigation.Hooks(SyntheticDisplayService::lookup,change)));ok(linkedCount(c)==0,"늦게 바뀐 현재 상태를 이전 진단으로 덮어쓰지 않음");System.out.println("PASS display.late-"+type+"-change-held");
    }
    static void faults(String type) throws Exception {
        var c=fixture("FILTER");Path p=policy(c);DisplayInvestigation.Reader reader=api->{JsonObject r=api.lookup();if(type.equals("timeout")) throw new java.net.http.HttpTimeoutException("합성 화면 응답 유실");return r;};VisibilityFollowup.Step step=()->{if(type.equals("record")) throw new java.io.IOException("합성 판단 연결 기록 실패");};
        WorkflowTest.rejected(()->DisplayInvestigation.run(c.inputs(),c.display(),p,new DisplayInvestigation.Hooks(reader,step)));ok(linkedCount(c)==0,"오류를 연결 완료로 만들지 않음");if(type.equals("record")) {try(var dirs=Files.list(c.inputs().runs())) {Path d=dirs.filter(f->f.getFileName().toString().startsWith("display-investigation-")).findFirst().orElseThrow();ok(VocIntake.string(read(d.resolve("report.json")).getAsJsonObject("analysis"),"cause").equals("SCREEN_FILTER_EXCLUSION") && VocIntake.string(read(d.resolve("manifest.json")),"state").equals("ANALYSIS_KNOWN_LINK_PENDING_OR_OUTPUT_FAILED"),"확인한 판단과 저장 실패 구분");}DisplayInvestigation.run(c.inputs(),c.display(),p);ok(linkedCount(c)==1,"읽기 전용 재조사로 연결만 복구");}System.out.println("PASS display."+type+"-evidence-preserved");
    }
    static void tamper() throws Exception {
        var c=fixture("FILTER");Path p=policy(c),run=DisplayInvestigation.run(c.inputs(),c.display(),p),file=Path.of(VocIntake.string(read(run.resolve("manifest.json")),"record_file"));JsonObject r=read(file);r.getAsJsonObject("analysis").addProperty("cause","UNPROVEN_CAUSE");WorkLifecycle.persist(file,r);WorkflowTest.rejected(()->DisplayInvestigation.show(c.inputs(),p));System.out.println("PASS display.invented-cause-denied-on-readback");
    }
    static void malformed(String type) throws Exception {
        var c=fixture("FILTER");JsonObject response;try(var api=new SyntheticDisplayService(c.display())) {response=api.lookup();}JsonObject d=response.getAsJsonObject("data");
        if(type.equals("scope")) d.getAsJsonObject("target").addProperty("store_id","OTHER-STORE");
        if(type.equals("instance")) d.getAsJsonObject("backend_anchor").addProperty("instance_id","SIM-"+java.util.UUID.randomUUID());
        if(type.equals("digest")) d.getAsJsonObject("backend_anchor").addProperty("order_digest","0".repeat(64));
        if(type.equals("time")) response.addProperty("observed_at","2000-01-01T00:00:00Z");
        response.addProperty("version",SyntheticDisplayService.version(d));if(type.equals("version")) response.addProperty("version","0".repeat(64));WorkflowTest.rejected(()->DisplayInvestigation.analyze(c.visibility(),response));System.out.println("PASS display.invalid-"+type+"-evidence-denied");
    }
    static void unauthorizedHttp() throws Exception {
        var c=fixture("FILTER");String before=Files.readString(c.display().resolve("display.json"));try(var api=new SyntheticDisplayService(c.display());var client=java.net.http.HttpClient.newHttpClient()) {var request=java.net.http.HttpRequest.newBuilder(api.endpoint()).GET().build();ok(client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()==403,"서버 자체 임시 인증 검사");}ok(Files.readString(c.display().resolve("display.json")).equals(before),"무권한 요청은 자료 변경 없음");System.out.println("PASS display.http-authentication-denied");
    }
    static void initialization() throws Exception {
        var c=fixture("FILTER");WorkflowTest.rejected(()->SyntheticDisplayService.initialize(c.display(),c.inputs().backend(),"FILTER"));Path bad=c.display().resolveSibling("invalid-mode");WorkflowTest.rejected(()->SyntheticDisplayService.initialize(bad,c.inputs().backend(),"filter"));ok(!Files.exists(bad),"상황 식별자를 임의로 정규화하지 않음");System.out.println("PASS display.existing-init-and-malformed-scenario-refused");
    }
    static void concurrent() throws Exception {
        var c=fixture("FILTER");Path p=policy(c);try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {var a=pool.submit(()->DisplayInvestigation.run(c.inputs(),c.display(),p));var b=pool.submit(()->DisplayInvestigation.run(c.inputs(),c.display(),p));a.get();b.get();}ok(linkedCount(c)==1,"동시 판단은 같은 기록 한 개");System.out.println("PASS display.concurrent-single-diagnosis");
    }
    static void cli() throws Exception {
        var c=fixture("FILTER");Path p=policy(c);var in=c.inputs();String[] args={"run","--work-record",in.work().toString(),"--work-id",in.workId(),"--policy",in.policy().toString(),"--store-dir",in.safety().toString(),"--display-dir",c.display().toString(),"--display-policy",p.toString(),"--followup-dir",in.followups().toString(),"--runs-dir",in.runs().toString(),"--action-id",in.actionId(),"--actor",in.actor()};var bytes=new java.io.ByteArrayOutputStream();try(var out=new java.io.PrintStream(bytes)) {ok(DisplayInvestigation.cli(args,out,out)==0,"제품 CLI 연결");}ok(VocIntake.string(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject("analysis"),"diagnostic_code").equals("FILTER_EXCLUSION_CONFIRMED"),"CLI 실제 진단 출력");args[0]="show";bytes.reset();try(var out=new java.io.PrintStream(bytes)) {ok(DisplayInvestigation.cli(args,out,out)==0,"AI/HTTP 없는 진단 조회");}ok(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray("display_diagnoses").size()==1,"CLI 기록 읽기 확인");System.out.println("PASS display.cli-run-show");
    }
    public static void main(String[] args) throws Exception {if(args.length>0 && args[0].equals("verifier")) {authorizedVerifier();return;}if(args.length>0 && args[0].equals("cli")) {cli();return;}if(args.length>0 && args[0].equals("connected")) {connected();return;}service();diagnosis("FILTER","FILTER_EXCLUSION_CONFIRMED","SCREEN_FILTER_EXCLUSION");matrix();connected();cli();authorizedVerifier();repeat();for(String type:java.util.List.of("scope","read","record")) denied(type);for(String type:java.util.List.of("display","origin","policy","work","handover")) boundary(type);faults("timeout");faults("record");tamper();for(String type:java.util.List.of("scope","instance","digest","time","version")) malformed(type);unauthorizedHttp();initialization();concurrent();}
}
