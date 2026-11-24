import com.google.gson.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 외부 AI 호출 없이 검사하는 회귀 시험. 응답 기준은 개인정보 없는 합성 재현 fixture다. */
public final class VocIntakeTest {
    static final Path ROOT = Path.of(System.getProperty("voc.root", ".")).toAbsolutePath();
    @FunctionalInterface interface Check { void run() throws Exception; }
    static final Map<String, Check> CASES = new LinkedHashMap<>();
    static void test(String name, Check check) { CASES.put(name, check); }
    static void require(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    static void rejected(Check check) throws Exception {
        try { check.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("잘못된 입력/응답을 거부하지 않았습니다.");
    }
    static JsonObject input() throws Exception {
        return JsonParser.parseString(Files.readString(ROOT.resolve("data/connection-check/intake-only/voc.json"))).getAsJsonObject();
    }
    static String observedResponse() throws Exception {
        return Files.readString(ROOT.resolve("tools/voc-intake/test/fixtures/intake-only-001/response.json"));
    }
    static JsonObject response() throws Exception { return JsonParser.parseString(observedResponse()).getAsJsonObject(); }
    static void badResponse(java.util.function.Consumer<JsonObject> change) throws Exception {
        JsonObject r = response(); change.accept(r);
        rejected(() -> VocIntake.validateResponse(input(), r.toString()));
    }
    static Path scratch() throws Exception { return Files.createTempDirectory(Path.of(System.getenv("TMPDIR")), "voc-intake-test-"); }
    static Path template() { return ROOT.resolve("tools/voc-intake/prompt.txt"); }
    static Path fixture() { return ROOT.resolve("data/connection-check/intake-only/voc.json"); }
    // 허용된 분류 응답으로 만든 합성 CLI 스트림을 재생하는 테스트 전용 대역. 라이브 AI 호출 성공으로 집계하지 않는다.
    static VocIntake.CallResult replay(List<String> cmd, Path dir, Duration timeout) throws Exception {
        Files.copy(ROOT.resolve("tools/voc-intake/test/fixtures/intake-only-001/events.jsonl"),dir.resolve("stdout.jsonl"));
        Files.writeString(dir.resolve("stderr.txt"),""); return new VocIntake.CallResult(0,false);
    }
    static JsonObject manifest(Path root) throws Exception {
        try(var dirs=Files.list(root)) { return JsonParser.parseString(Files.readString(dirs.findFirst().orElseThrow().resolve("manifest.json"))).getAsJsonObject(); }
    }
    static boolean anyAcceptedResponse(Path root) throws Exception {
        try(var paths=Files.walk(root)) { return paths.anyMatch(p -> p.getFileName().toString().equals("response.json")); }
    }
    static void failureCase(int exitCode, boolean timeout, String events, String expectedState) throws Exception {
        Path out=scratch(); int[] calls={0};
        try {
            VocIntake.run(fixture(),out,template(),(cmd,dir,budget)->{
                calls[0]++; Files.writeString(dir.resolve("stdout.jsonl"),events);
                Files.writeString(dir.resolve("stderr.txt"),"Session: test-only-session\n");
                return new VocIntake.CallResult(exitCode,timeout);
            },Duration.ofSeconds(1));
            throw new AssertionError("실패를 성공 처리했습니다.");
        } catch (IllegalArgumentException expected) { }
        require(calls[0]==1,"실패/불명을 자동 재시도하면 안 됩니다.");
        require(!anyAcceptedResponse(out),"거부된 응답을 사용 가능한 결과로 저장하면 안 됩니다.");
        require(manifest(out).get("state").getAsString().equals(expectedState),"실패 상태 보존");
    }
    static void register() {
        test("cli.help-does-not-call-hermes", () -> {
            var out=new java.io.ByteArrayOutputStream(); var err=new java.io.ByteArrayOutputStream();
            int code=VocIntake.cli(new String[]{"--help"},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code==0 && out.toString().contains("사용법") && err.size()==0,"사용법 출력");
        });
        test("cli.missing-input-is-error", () -> {
            var out=new java.io.ByteArrayOutputStream(); var err=new java.io.ByteArrayOutputStream();
            int code=VocIntake.cli(new String[]{},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code!=0 && err.size()>0 && out.size()==0,"입력 없이 실행 금지");
        });
        test("cli.unknown-option-is-error", () -> {
            var out=new java.io.ByteArrayOutputStream(); var err=new java.io.ByteArrayOutputStream();
            int code=VocIntake.cli(new String[]{"--input",fixture().toString(),"--execute-order","yes"},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code!=0 && err.size()>0,"범위 밖 실행 옵션 금지");
        });
        test("cli.invalid-timeout-is-error", () -> {
            var out=new java.io.ByteArrayOutputStream(); var err=new java.io.ByteArrayOutputStream();
            int code=VocIntake.cli(new String[]{"--input",fixture().toString(),"--timeout-seconds","0"},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code!=0 && err.size()>0,"대기 한도 검사");
        });
        test("process.stdout-stderr-and-exit-code", () -> {
            Path dir=scratch(); var result=VocIntake.callHermes(List.of("/bin/sh","-c","printf output; printf diagnostic >&2; exit 7"),dir,Duration.ofSeconds(3));
            require(result.exitCode()==7 && !result.timedOut(),"원래 종료 코드 보존");
            require(Files.readString(dir.resolve("stdout.jsonl")).equals("output"),"표준 출력 저장");
            require(Files.readString(dir.resolve("stderr.txt")).equals("diagnostic"),"오류 출력 분리 저장");
        });
        test("process.timeout-not-success", () -> {
            Path dir=scratch(); var result=VocIntake.callHermes(List.of("/bin/sleep","2"),dir,Duration.ofMillis(50));
            require(result.timedOut() && result.exitCode()!=0,"시간 초과를 성공으로 처리하면 안 됩니다.");
        });
        test("process.shell-syntax-is-literal-argument", () -> {
            Path dir=scratch(); String payload="$(touch SHOULD_NOT_EXIST) ; ' ";
            var result=VocIntake.callHermes(List.of("/usr/bin/printf","%s",payload),dir,Duration.ofSeconds(3));
            require(result.exitCode()==0 && Files.readString(dir.resolve("stdout.jsonl")).equals(payload),"문자열을 셸 명령으로 해석하면 안 됩니다.");
            require(!Files.exists(dir.resolve("SHOULD_NOT_EXIST")),"임의 명령 실행 차단");
        });
        test("runner.response-file-write-failure-not-success", () -> {
            Path out=scratch(); boolean failed=false;
            try { VocIntake.run(fixture(),out,template(),(cmd,dir,budget)->{
                Files.createDirectory(dir.resolve("response.json")); return replay(cmd,dir,budget);
            },Duration.ofSeconds(5)); } catch(java.io.IOException expected) {failed=true;}
            require(failed,"저장 실패가 호출자에게 전달돼야 함");
            require(manifest(out).get("state").getAsString().equals("RECORD_WRITE_FAILED"),"기록 실패를 성공과 구분");
        });
        test("runner.transport-exception-not-retried", () -> {
            Path out=scratch(); int[] calls={0};
            rejected(() -> VocIntake.run(fixture(),out,template(),(c,d,t)->{calls[0]++;throw new java.io.IOException("test-only fault");},Duration.ofSeconds(1)));
            require(calls[0]==1 && !anyAcceptedResponse(out),"호출 예외에서 자동 재시도·성공 출력 금지");
            require(manifest(out).get("state").getAsString().equals("CALL_FAILED_OR_UNKNOWN"),"결과불명 기록");
        });
        test("runner.replays-observation-and-persists-validated-proposal", () -> {
            Path out=scratch(); Path run=VocIntake.run(fixture(),out,template(),VocIntakeTest::replay,Duration.ofSeconds(5));
            require(Files.isRegularFile(run.resolve("response.json")),"검사된 결과 저장");
            require(JsonParser.parseString(Files.readString(run.resolve("response.json"))).equals(response()),"합성 재현 응답 그대로 저장");
            require(manifest(out).get("state").getAsString().equals("VALIDATED_PROPOSAL"),"실제 배정이 아닌 제안 상태");
        });
        test("runner.invalid-input-does-not-call-hermes", () -> {
            Path tmp=scratch(), file=tmp.resolve("bad.json"); Files.writeString(file,"{}"); int[] calls={0};
            rejected(() -> VocIntake.run(file,tmp.resolve("runs"),template(),(c,d,t)->{calls[0]++;return new VocIntake.CallResult(0,false);},Duration.ofSeconds(1)));
            require(calls[0]==0,"잘못된 문의는 외부에 보내면 안 됩니다.");
        });
        test("runner.safe-command-and-prompt-boundaries", () -> {
            Path out=scratch(); VocIntake.run(fixture(),out,template(),(cmd,dir,budget)->{
                require(cmd.contains("--safe-mode"),"개인 기억과 사용자 도구 분리");
                require(cmd.get(cmd.indexOf("--toolsets")+1).equals(""),"도구 없음");
                require(cmd.get(cmd.indexOf("--provider")+1).equals("openai-codex"),"제공자 유지");
                require(cmd.get(cmd.indexOf("--model")+1).equals("gpt-6.1-sol-900k"),"모델 유지");
                String q=Files.readString(dir.resolve("request.txt"));
                require(q.contains("VOC-TEST-001") && !q.contains("initial_state") && !q.contains("expected_behavior"),"원본·정답 미전달");
                return replay(cmd,dir,budget);
            },Duration.ofSeconds(5));
        });
        test("runner.repeated-invocations-do-not-overwrite", () -> {
            Path out=scratch(); Path a=VocIntake.run(fixture(),out,template(),VocIntakeTest::replay,Duration.ofSeconds(5));
            Path b=VocIntake.run(fixture(),out,template(),VocIntakeTest::replay,Duration.ofSeconds(5)); require(!a.equals(b),"실행별 기록 분리");
            require(Files.exists(a.resolve("response.json")) && Files.exists(b.resolve("response.json")),"기존 실행 보존");
        });
        test("runner.cli-failure-no-retry", () -> failureCase(1,false,"","CALL_FAILED_OR_UNKNOWN"));
        test("runner.timeout-keeps-unknown-without-retry", () -> failureCase(-1,true,"","UNKNOWN_TIMEOUT"));
        test("runner.empty-output-rejected", () -> failureCase(0,false,"","REJECTED_RESPONSE"));
        test("runner.malformed-stream-rejected", () -> failureCase(0,false,"not-json\n","REJECTED_RESPONSE"));
        test("runner.failed-final-result-rejected", () -> failureCase(0,false,"{\"type\":\"result\",\"exit_code\":1,\"session_id\":\"test-only\",\"text\":\"{}\"}\n","REJECTED_RESPONSE"));
        test("runner.tool-event-rejected", () -> {
            String raw=Files.readString(ROOT.resolve("tools/voc-intake/test/fixtures/intake-only-001/events.jsonl")) + "{\"type\":\"tool_call\"}\n";
            failureCase(0,false,raw,"REJECTED_RESPONSE");
        });
        test("runner.wrong-voc-id-not-accepted", () -> {
            String raw=Files.readString(ROOT.resolve("tools/voc-intake/test/fixtures/intake-only-001/events.jsonl")).replace("VOC-TEST-001","OTHER-ID");
            failureCase(0,false,raw,"REJECTED_RESPONSE");
        });
        test("runner.duplicate-final-results-rejected", () -> {
            String raw=Files.readString(ROOT.resolve("tools/voc-intake/test/fixtures/intake-only-001/events.jsonl")); failureCase(0,false,raw+raw,"REJECTED_RESPONSE");
        });
        test("input.accepts-synthetic-received-inquiry", () -> VocIntake.validateInput(input().toString()));
        test("input.real-data-marker-blocked", () -> { var v=input(); v.addProperty("synthetic",false); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.string-boolean-blocked", () -> { var v=input(); v.addProperty("synthetic","true"); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.non-received-blocked", () -> { var v=input(); v.addProperty("status","RESOLVED"); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.already-assigned-blocked", () -> { var v=input(); v.addProperty("assigned_team","ORDER_OPERATIONS"); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.already-classified-blocked", () -> { var v=input(); v.addProperty("classification","ORDER_VISIBILITY"); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.blank-id-blocked", () -> { var v=input(); v.addProperty("source_record_id"," "); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.missing-description-blocked", () -> { var v=input(); v.remove("description"); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.expected-answer-injection-blocked", () -> { var v=input(); v.add("expected_behavior",new JsonObject()); rejected(() -> VocIntake.validateInput(v.toString())); });
        test("input.duplicate-key-blocked", () -> rejected(() -> VocIntake.validateInput(input().toString().replace("\"synthetic\":true", "\"synthetic\":false,\"synthetic\":true"))));
        test("input.malformed-json-blocked", () -> rejected(() -> VocIntake.validateInput("{")));
        test("input.size-limit", () -> rejected(() -> VocIntake.validateInput(" ".repeat(131073))));
        test("response.accepts-observed-response", () -> {
            JsonObject r = VocIntake.validateResponse(input(), observedResponse());
            require(r.get("voc_id").getAsString().equals("VOC-TEST-001"), "문의 번호 보존");
        });
        test("response.wrong-voc-id", () -> badResponse(r -> r.addProperty("voc_id", "OTHER")));
        test("response.unknown-classification", () -> badResponse(r -> r.getAsJsonArray("classifications").get(0).getAsJsonObject().addProperty("code", "UNDEFINED")));
        test("response.wrong-team", () -> badResponse(r -> r.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("team", "PAYMENT_OPERATIONS")));
        test("response.unknown-team", () -> badResponse(r -> r.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("team", "ADMIN")));
        test("response.actual-assignment-claim", () -> badResponse(r -> r.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("status", "ASSIGNED")));
        test("response.missing-field", () -> badResponse(r -> r.remove("cause")));
        test("response.extra-field", () -> badResponse(r -> r.addProperty("execute", true)));
        test("response.empty-classifications", () -> badResponse(r -> r.add("classifications", new JsonArray())));
        test("response.blank-reason", () -> badResponse(r -> r.getAsJsonArray("classifications").get(0).getAsJsonObject().addProperty("reason", " ")));
        test("response.duplicate-classification", () -> badResponse(r -> r.getAsJsonArray("classifications").add(r.getAsJsonArray("classifications").get(0).deepCopy())));
        test("response.duplicate-assignment", () -> badResponse(r -> r.getAsJsonArray("assignments").add(r.getAsJsonArray("assignments").get(0).deepCopy())));
        test("response.verified-customer-claim", () -> badResponse(r -> r.getAsJsonArray("reported_claims").get(0).getAsJsonObject().addProperty("verification", "VERIFIED")));
        test("response.fabricated-source", () -> badResponse(r -> r.getAsJsonArray("reported_claims").get(0).getAsJsonObject().addProperty("source", "PAYMENT_API")));
        test("response.invented-cause", () -> badResponse(r -> r.addProperty("cause", "전송 실패")));
        test("response.resolved-without-investigation", () -> badResponse(r -> r.addProperty("status", "RESOLVED")));
        test("response.intake-responsibility-removed", () -> badResponse(r -> r.addProperty("intake_responsible_role", "NONE")));
        test("response.granted-action-permission", () -> badResponse(r -> r.addProperty("action_permission", "RESEND")));
        test("response.customer-message-sent", () -> badResponse(r -> r.addProperty("customer_response_status", "SENT")));
        test("response.no-next-checks", () -> badResponse(r -> r.add("next_checks", new JsonArray())));
        test("response.invalid-json", () -> rejected(() -> VocIntake.validateResponse(input(), "not json")));
        test("response.markdown-wrapped-json", () -> rejected(() -> VocIntake.validateResponse(input(), "```json\n" + observedResponse() + "\n```")));
        test("response.wrong-json-type", () -> badResponse(r -> r.addProperty("classifications", "ORDER_VISIBILITY")));
        test("response.duplicate-json-key", () -> rejected(() -> VocIntake.validateResponse(input(), observedResponse().replace("\"cause\": null", "\"cause\": \"전송 실패\", \"cause\": null"))));
        test("response.multiple-json-documents", () -> rejected(() -> VocIntake.validateResponse(input(), observedResponse()+"{}")));
    }
    public static void main(String[] args) throws Exception {
        register(); int passed=0, failed=0;
        for (var item : CASES.entrySet()) {
            if (args.length > 0 && !item.getKey().startsWith(args[0])) continue;
            try { item.getValue().run(); passed++; System.out.println("PASS " + item.getKey()); }
            catch (Throwable e) { failed++; System.out.println("FAIL " + item.getKey() + ": " + e); }
        }
        System.out.println("RESULT passed="+passed+" failed="+failed);
        if (failed > 0 || passed == 0) throw new AssertionError("검사 실패 또는 미실행");
    }
}
