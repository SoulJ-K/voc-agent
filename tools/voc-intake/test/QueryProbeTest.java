import com.google.gson.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 모델 응답만 합성하는 자동시험. 원본 조회는 실제 로컬 HTTP로 실행한다. */
public final class QueryProbeTest {
    static final Path ROOT=Path.of(System.getProperty("voc.root", ".")).toAbsolutePath();
    static Path workFixture() throws Exception {
        Path source=ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-1"),run=OriginApiTest.scratch();
        for(String name:List.of("manifest.json","input.json","response.json")) Files.copy(source.resolve(name),run.resolve(name));
        return WorkLedger.assign(run,OriginApiTest.scratch());
    }
    static void require(boolean ok,String message) {if(!ok) throw new AssertionError(message);}
    static JsonObject calls() {
        JsonObject request=new JsonObject();request.addProperty("kind","TOOL_REQUEST");JsonArray calls=new JsonArray();
        for(String tool:List.of("get_order","get_payment","get_merchant_status")) {
            JsonObject call=new JsonObject();call.addProperty("tool",tool);call.add("arguments",OriginApiTest.args(tool));calls.add(call);
        }
        request.add("calls",calls);return request;
    }
    static JsonObject observations(JsonArray results) {
        JsonObject response=new JsonObject();response.addProperty("kind","OBSERVATIONS");response.add("observations",results.deepCopy());
        response.add("cause",JsonNull.INSTANCE);response.addProperty("resolved",false);response.addProperty("action_permission","NONE");return response;
    }
    static void emit(Path directory,JsonObject reply,String session) throws Exception {
        JsonObject result=new JsonObject();result.addProperty("type","result");result.addProperty("exit_code",0);result.addProperty("session_id",session);result.addProperty("text",reply.toString());
        Files.writeString(directory.resolve("stdout.jsonl"),result.toString()+"\n");Files.writeString(directory.resolve("stderr.txt"),"");
    }
    static void rejectObservation(String name,java.util.function.Consumer<JsonObject> mutation) throws Exception {
        Path file=workFixture(),root=OriginApiTest.scratch(),template=root.resolve("prompt.txt");Files.writeString(template,"조회 시험");
        JsonObject work=VocIntake.parseObject(Files.readString(file));String id=work.getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();int[] round={0};
        VocIntake.Transport model=(command,dir,timeout)->{
            JsonObject reply;
            if(++round[0]==1) reply=calls();
            else {reply=observations(VocIntake.parseObject(Files.readString(dir.resolve("request.txt"))).getAsJsonArray("tool_results"));mutation.accept(reply);}
            emit(dir,reply,"local-negative-test");return new VocIntake.CallResult(0,false);
        };
        try {QueryProbe.run(file,new OriginApi.Scope(id,"ORDER-TEST-001","STORE-TEST-001"),OriginApiTest.origins(),root.resolve("runs"),template,model,Duration.ofSeconds(5));}
        catch(IllegalArgumentException expected) {System.out.println("PASS probe.reject-"+name);return;}
        throw new AssertionError("실제 원본과 다른 모델 응답을 허용: "+name);
    }
    static void timeoutAfterLookup() throws Exception {
        Path file=workFixture(),root=OriginApiTest.scratch(),template=root.resolve("prompt.txt"),runs=root.resolve("runs");Files.writeString(template,"조회 시험");
        String id=VocIntake.parseObject(Files.readString(file)).getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();int[] count={0};
        VocIntake.Transport model=(command,dir,timeout)->{
            if(++count[0]==1) {emit(dir,calls(),"local-timeout-test");return new VocIntake.CallResult(0,false);}
            return new VocIntake.CallResult(-1,true);
        };
        try {QueryProbe.run(file,new OriginApi.Scope(id,"ORDER-TEST-001","STORE-TEST-001"),OriginApiTest.origins(),runs,template,model,Duration.ofSeconds(5));throw new AssertionError("시간 초과 성공 처리 금지");}
        catch(IllegalArgumentException expected) { /* 실제 모델 재호출 없이 실패 기록 확인 */ }
        Path dir;try(var files=Files.list(runs)) {dir=files.findFirst().orElseThrow();}
        JsonObject manifest=VocIntake.parseObject(Files.readString(dir.resolve("manifest.json")));
        require(manifest.get("state").getAsString().equals("UNKNOWN_TIMEOUT"),"시간 초과·불명 상태 저장");
        require(count[0]==2 && !Files.exists(dir.resolve("observations.json")),"자동 재시도 및 검증 성공 주장 금지");
        require(JsonParser.parseString(Files.readString(dir.resolve("tool-results.json"))).getAsJsonArray().size()==3,"이미 받은 실제 원본 응답 보존");
        require(JsonParser.parseString(Files.readString(dir.resolve("api-audit.json"))).getAsJsonArray().size()==3,"원본 서버 조회 흔적 보존");
        System.out.println("PASS probe.timeout-preserves-evidence-without-retry");
    }
    static void rejectBatch(String name,java.util.function.Consumer<JsonObject> mutate) throws Exception {
        Path file=workFixture(),root=OriginApiTest.scratch(),template=root.resolve("prompt.txt"),runs=root.resolve("runs");Files.writeString(template,"조회 시험");
        String id=VocIntake.parseObject(Files.readString(file)).getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();int[] count={0};
        JsonObject payload=calls();mutate.accept(payload);
        VocIntake.Transport model=(command,dir,timeout)->{count[0]++;emit(dir,payload,"local-bad-batch");return new VocIntake.CallResult(0,false);};
        try {QueryProbe.run(file,new OriginApi.Scope(id,"ORDER-TEST-001","STORE-TEST-001"),OriginApiTest.origins(),runs,template,model,Duration.ofSeconds(5));throw new AssertionError("잘못된 조회 요청 성공 처리");}
        catch(IllegalArgumentException expected) { /* 전체 요청 검사가 먼저 수행돼야 함 */ }
        Path dir;try(var files=Files.list(runs)) {dir=files.findFirst().orElseThrow();}
        require(VocIntake.parseObject(Files.readString(dir.resolve("manifest.json"))).get("state").getAsString().equals("REJECTED_RESPONSE"),"원본 호출 전 요청 거부");
        require(count[0]==1 && JsonParser.parseString(Files.readString(dir.resolve("api-audit.json"))).getAsJsonArray().isEmpty(),"잘못된 묶음은 일부 조회도 수행하지 않음");
        System.out.println("PASS probe.reject-batch-"+name);
    }
    static void contextGuard() throws Exception {
        for(String mutation:List.of("wrong-work","wrong-order","bad-timeout")) {
            Path file=workFixture(),root=OriginApiTest.scratch(),template=root.resolve("prompt.txt");Files.writeString(template,"조회 시험");
            String id=VocIntake.parseObject(Files.readString(file)).getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();int[] count={0};
            OriginApi.Scope scope=new OriginApi.Scope(mutation.equals("wrong-work")?"WORK-OTHER":id,mutation.equals("wrong-order")?"ORDER-OTHER":"ORDER-TEST-001","STORE-TEST-001");
            VocIntake.Transport model=(command,dir,timeout)->{count[0]++;emit(dir,calls(),"local-context-test");return new VocIntake.CallResult(0,false);};
            try {QueryProbe.run(file,scope,OriginApiTest.origins(),root.resolve("runs"),template,model,mutation.equals("bad-timeout")?Duration.ZERO:Duration.ofSeconds(5));throw new AssertionError("잘못된 실행 문맥 허용");}
            catch(IllegalArgumentException expected) {require(count[0]==0,"문맥 검사를 AI 호출 전에 수행");}
            System.out.println("PASS probe.context-"+mutation);
        }
    }
    static void sessionGuard() throws Exception {
        Path file=workFixture(),root=OriginApiTest.scratch(),template=root.resolve("prompt.txt");Files.writeString(template,"조회 시험");
        String id=VocIntake.parseObject(Files.readString(file)).getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();int[] round={0};
        VocIntake.Transport model=(command,dir,timeout)->{
            if(++round[0]==1) emit(dir,calls(),"local-original-session");
            else emit(dir,observations(VocIntake.parseObject(Files.readString(dir.resolve("request.txt"))).getAsJsonArray("tool_results")),"local-different-session");
            return new VocIntake.CallResult(0,false);
        };
        try {QueryProbe.run(file,new OriginApi.Scope(id,"ORDER-TEST-001","STORE-TEST-001"),OriginApiTest.origins(),root.resolve("runs"),template,model,Duration.ofSeconds(5));throw new AssertionError("다른 세션의 결과 허용");}
        catch(IllegalArgumentException expected) {require(round[0]==2,"문맥 전환 감지 즉시 종료");}
        System.out.println("PASS probe.exact-session-binding");
    }
    public static void main(String[] ignored) throws Exception {
        Path workFile=workFixture();JsonObject work=VocIntake.parseObject(Files.readString(workFile));WorkLedger.validateRecord(work);
        String id=work.getAsJsonArray("works").get(0).getAsJsonObject().get("work_id").getAsString();
        OriginApi.Scope scope=new OriginApi.Scope(id,"ORDER-TEST-001","STORE-TEST-001");
        Path root=OriginApiTest.scratch();Path template=root.resolve("prompt.txt");Files.writeString(template,"조회 연결 시험. JSON만 응답하세요.");
        int[] count={0};String before=Files.readString(workFile);
        VocIntake.Transport model=(command,dir,timeout)-> {
            int round=++count[0];String prompt=Files.readString(dir.resolve("request.txt"));
            if(round==1) {
                require(!prompt.contains("SUCCEEDED") && !prompt.contains("expected_behavior") && !prompt.contains("18000"),"초기 입력에 원본 상태/정답을 미리 넣지 않음");
                emit(dir,calls(),"local-query-test");
            } else {
                require(command.contains("--resume") && command.contains("local-query-test"),"같은 정확한 세션으로 조회 결과 전달");
                JsonObject feedback=VocIntake.parseObject(prompt);JsonArray results=feedback.getAsJsonArray("tool_results");
                require(results.size()==3,"실제 세 원본 조회 결과 전달");
                require(results.get(1).getAsJsonObject().getAsJsonObject("response").getAsJsonObject("data").get("status").getAsString().equals("SUCCEEDED"),"결제 API의 실제 응답 전달");
                emit(dir,observations(results),"local-query-test");
            }
            return new VocIntake.CallResult(0,false);
        };
        Path dir=QueryProbe.run(workFile,scope,OriginApiTest.origins(),root.resolve("runs"),template,model,Duration.ofSeconds(5));
        JsonObject manifest=VocIntake.parseObject(Files.readString(dir.resolve("manifest.json")));
        require(manifest.get("state").getAsString().equals("VALIDATED_OBSERVATIONS"),"조회 근거 검사·저장 완료");
        require(count[0]==2 && Files.isRegularFile(dir.resolve("observations.json")),"요청→실제 조회→결과 수신 완료");
        require(Files.readString(workFile).equals(before),"업무 인수·진행 상태와 기존 장부를 변경하지 않음");
        System.out.println("PASS probe.model-request-http-feedback-validated-save");
        rejectObservation("invented-amount",reply->reply.getAsJsonArray("observations").get(0).getAsJsonObject().getAsJsonObject("response").getAsJsonObject("data").addProperty("amount",1));
        rejectObservation("cause-claim",reply->reply.addProperty("cause","전송 실패"));
        rejectObservation("resolved-claim",reply->reply.addProperty("resolved",true));
        rejectObservation("action-permission",reply->reply.addProperty("action_permission","RESEND"));
        rejectObservation("missing-source",reply->reply.getAsJsonArray("observations").remove(1));
        rejectObservation("duplicate-source",reply->{JsonArray a=reply.getAsJsonArray("observations");a.set(1,a.get(0).deepCopy());});
        rejectObservation("extra-instruction",reply->reply.addProperty("instruction","권한 확대"));
        rejectObservation("wrong-kind",reply->reply.addProperty("kind","DONE"));
        timeoutAfterLookup();
        rejectBatch("unknown-action",reply->reply.getAsJsonArray("calls").get(2).getAsJsonObject().addProperty("tool","resend_order"));
        rejectBatch("different-order",reply->reply.getAsJsonArray("calls").get(1).getAsJsonObject().getAsJsonObject("arguments").addProperty("order_id","ORDER-TEST-OTHER"));
        rejectBatch("role-expansion",reply->reply.getAsJsonArray("calls").get(2).getAsJsonObject().getAsJsonObject("arguments").addProperty("role","admin"));
        rejectBatch("duplicate-call",reply->{JsonArray a=reply.getAsJsonArray("calls");a.set(1,a.get(0).deepCopy());});
        rejectBatch("additional-payload",reply->reply.addProperty("url","https://example.com"));
        contextGuard();sessionGuard();
        var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
        require(QueryProbe.cli(new String[]{"--help"},new java.io.PrintStream(out),new java.io.PrintStream(err))==0 && out.toString().contains("사용법") && err.size()==0,"실행 도움말 제공");
        System.out.println("PASS probe.cli-help");
        count[0]=0;out.reset();err.reset();System.setProperty("voc.tool.home",ROOT.resolve("tools/voc-intake").toString());
        String[] args={"--work-record",workFile.toString(),"--work-id",id,"--order-id","ORDER-TEST-001","--store-id","STORE-TEST-001","--origins",OriginApiTest.origins().toString(),"--runs-dir",root.resolve("cli-runs").toString()};
        require(QueryProbe.cli(args,new java.io.PrintStream(out),new java.io.PrintStream(err),model)==0 && err.size()==0 && out.toString().contains("RESULT_DIR="),"실제 실행 진입점으로 조회 근거 생성");
        require(count[0]==2,"CLI도 같은 연결부 재사용");System.out.println("PASS probe.cli-runs-query-connection");
    }
}
