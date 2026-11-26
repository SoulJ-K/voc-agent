import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** 업무 인수/조치가 아닌, 합성 자료의 읽기 전용 도구 연결검증. */
public final class QueryProbe {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {
            out.println("사용법: bash tools/voc-intake/inspect.sh --work-record 업무.json --work-id WORK-ID --order-id ORDER-ID --store-id STORE-ID --origins 원본.json [--runs-dir 폴더] [--timeout-seconds 180]");
            out.println("합성 원본의 읽기 전용 연결검증입니다. 실제 업무 인수·진행 상태 변경·주문 조치·고객 발송은 하지 않습니다.");return 0;
        }
        return cli(args,out,err,VocIntake::callHermes);
    }
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,VocIntake.Transport transport) {
        try {
            Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {
                VocIntake.require(Set.of("--work-record","--work-id","--order-id","--store-id","--origins","--runs-dir","--timeout-seconds").contains(args[i]),"허용되지 않은 옵션: "+args[i]);
                VocIntake.require(i+1<args.length && !options.containsKey(args[i]),"옵션 누락 또는 중복");options.put(args[i],args[i+1]);
            }
            for(String key:List.of("--work-record","--work-id","--order-id","--store-id","--origins")) VocIntake.require(options.containsKey(key),"필수 옵션 필요: "+key);
            String profile=System.getenv("HERMES_HOME"),tool=System.getProperty("voc.tool.home");
            VocIntake.require(profile!=null && Files.isDirectory(Path.of(profile)),"활성 HERMES_HOME 프로필 필요");
            VocIntake.require(tool!=null,"inspect.sh 실행 스크립트를 사용해 주세요.");
            Path home=Path.of(tool),output=Path.of(options.getOrDefault("--runs-dir",home.resolve("query-runs").toString()));
            OriginApi.Scope scope=new OriginApi.Scope(options.get("--work-id"),options.get("--order-id"),options.get("--store-id"));
            Duration timeout=Duration.ofSeconds(Long.parseLong(options.getOrDefault("--timeout-seconds","180")));
            Path result=run(Path.of(options.get("--work-record")),scope,Path.of(options.get("--origins")),output,home.resolve("inspect-prompt.txt"),transport,timeout);
            out.println("조회 연결검증 성공: 실제 합성 원본 조회 결과를 대조·저장했습니다. 업무 인수·주문 조치·문제 해결은 아닙니다.");out.println("RESULT_DIR="+result);return 0;
        } catch(Exception failure) {err.println("조회 연결검증 실패: "+failure.getMessage());if(failure.getCause()!=null) err.println("원인: "+failure.getCause().getMessage());return 1;}
    }
    @FunctionalInterface interface Guard {void check() throws Exception;}
    static Path run(Path workFile,OriginApi.Scope scope,Path origins,Path output,Path template,VocIntake.Transport transport,Duration timeout) throws Exception {
        return run(workFile,scope,origins,output,template,transport,timeout,()->{},"READ_ONLY_CONNECTION_CHECK");
    }
    static Path run(Path workFile,OriginApi.Scope scope,Path origins,Path output,Path template,VocIntake.Transport transport,Duration timeout,Guard guard,String purpose) throws Exception {
        guard.check();VocIntake.require(Set.of("READ_ONLY_CONNECTION_CHECK","READ_ONLY_INVESTIGATION").contains(purpose),"지원하지 않는 조회 목적");
        VocIntake.require(!Files.isSymbolicLink(workFile),"업무 기록의 외부 링크 금지");
        VocIntake.require(!timeout.isNegative() && !timeout.isZero() && timeout.compareTo(Duration.ofSeconds(600))<=0,"호출 대기 한도는 0초 초과~600초");
        JsonObject work=VocIntake.parseObject(VocIntake.readSmall(workFile,131072));WorkLedger.validateRecord(work);
        for(String id:List.of(scope.workId(),scope.orderId(),scope.storeId())) VocIntake.require(id.matches("[A-Za-z0-9_-]{1,100}"),"시험 조회 식별자 형식 오류");
        JsonObject selected=null;
        for(JsonElement item:work.getAsJsonArray("works")) if(VocIntake.string(item.getAsJsonObject(),"work_id").equals(scope.workId())) selected=item.getAsJsonObject();
        VocIntake.require(selected!=null && VocIntake.string(selected,"classification_code").equals("ORDER_VISIBILITY") && VocIntake.string(selected,"assigned_team").equals("ORDER_OPERATIONS"),"주문 목록 문의의 해당 담당 업무 연결이 필요함");
        VocIntake.require(VocIntake.string(work.getAsJsonObject("source_input"),"reported_order_id").equals(scope.orderId()),"문의와 시험 조회 대상 주문 불일치");
        Files.createDirectories(output);Path dir=Files.createDirectory(output.toAbsolutePath().resolve("query-"+UUID.randomUUID()));
        JsonObject manifest=new JsonObject();manifest.addProperty("run_id",dir.getFileName().toString());
        manifest.addProperty("scope",purpose);manifest.addProperty("state","PREPARED");
        manifest.addProperty("work_id",scope.workId());manifest.add("inquiry_id",work.get("inquiry_id").deepCopy());
        manifest.addProperty("started_at",Instant.now().toString());manifest.addProperty("automatic_retry",false);
        VocIntake.writeNew(dir.resolve("manifest.json"),VocIntake.JSON.toJson(manifest));
        VocIntake.writeNew(dir.resolve("work-snapshot.json"),VocIntake.JSON.toJson(work));
        JsonObject context=new JsonObject();context.add("inquiry",work.get("source_input").deepCopy());
        context.addProperty("work_id",scope.workId());context.addProperty("order_id",scope.orderId());context.addProperty("store_id",scope.storeId());
        String request=VocIntake.readSmall(template,65536)+"\n"+VocIntake.JSON.toJson(context),session=null;
        JsonArray results=new JsonArray();Set<String> queried=new HashSet<>();
        try(OriginApi api=new OriginApi(origins,scope)) {
          try {
            for(int round=1;round<=4;round++) {
                guard.check();
                Path turn=Files.createDirectory(dir.resolve("round-"+round));VocIntake.writeNew(turn.resolve("request.txt"),request);
                List<String> command=session==null?List.of("hermes","chat","--safe-mode","--provider","openai-codex","--model","gpt-6.1-sol-900k","--toolsets","","--query-file",turn.resolve("request.txt").toString(),"--format","stream-json","--source","tool","--max-turns","2"):
                    List.of("hermes","chat","--resume",session,"--query-file",turn.resolve("request.txt").toString(),"--format","stream-json");
                VocIntake.writeNew(turn.resolve("command.json"),VocIntake.JSON.toJson(command));
                manifest.addProperty("state","CALL_STARTED");manifest.addProperty("round",round);VocIntake.saveManifest(dir,manifest);
                VocIntake.CallResult call=transport.call(command,turn,timeout);
                if(call.timedOut() || call.exitCode()!=0) {
                    manifest.addProperty("state",call.timedOut()?"UNKNOWN_TIMEOUT":"CALL_FAILED_OR_UNKNOWN");
                    throw new IllegalArgumentException("Hermes 호출 실패 또는 결과불명. CLI 종료는 gateway 중단 확인이 아닙니다.");
                }
                manifest.addProperty("state","VALIDATING_RESPONSE");
                JsonObject event=resultEvent(VocIntake.readSmall(turn.resolve("stdout.jsonl"),VocIntake.MODEL_OUTPUT_LIMIT));
                String receivedSession=VocIntake.string(event,"session_id");
                VocIntake.require(session==null || session.equals(receivedSession),"요청한 정확한 세션과 응답 세션 불일치");
                session=receivedSession;manifest.addProperty("session_id",session);
                JsonObject reply=VocIntake.parseObject(VocIntake.string(event,"text"));
                if(VocIntake.string(reply,"kind").equals("TOOL_REQUEST")) {
                    VocIntake.fields(reply,"kind","calls");Set<String> batch=new HashSet<>();
                    for(JsonElement item:VocIntake.array(reply,"calls")) {
                        JsonObject spec=VocIntake.object(item);VocIntake.fields(spec,"tool","arguments");String tool=VocIntake.string(spec,"tool");
                        OriginApi.validateArguments(scope,tool,VocIntake.object(spec.get("arguments")));
                        VocIntake.require(batch.add(tool) && !queried.contains(tool),"같은 원본의 반복 조회 요청은 연결검증 범위를 벗어남");
                    }
                    for(JsonElement item:VocIntake.array(reply,"calls")) {
                        JsonObject callSpec=VocIntake.object(item);String tool=VocIntake.string(callSpec,"tool");JsonObject args=VocIntake.object(callSpec.get("arguments"));
                        guard.check();
                        manifest.addProperty("state","SOURCE_LOOKUP_STARTED");VocIntake.saveManifest(dir,manifest);
                        JsonObject response=api.lookup(tool,args),result=new JsonObject();
                        result.addProperty("tool",tool);result.add("arguments",args.deepCopy());result.add("response",response);results.add(result);
                        queried.add(tool);
                        checkpoint(dir,"tool-results.json",results);checkpoint(dir,"api-audit.json",api.auditSnapshot());
                    }
                    JsonObject feedback=new JsonObject();feedback.addProperty("kind","TOOL_RESULTS");feedback.add("tool_results",results.deepCopy());
                    request=VocIntake.JSON.toJson(feedback);VocIntake.writeNew(turn.resolve("tool-results.json"),request);
                } else {
                    guard.check();
                    validateObservations(reply,results);
                    manifest.addProperty("state","SAVING_OBSERVATIONS");
                    VocIntake.writeNew(dir.resolve("observations.json"),VocIntake.JSON.toJson(reply));
                    checkpoint(dir,"tool-results.json",results);
                    checkpoint(dir,"api-audit.json",api.auditSnapshot());
                    manifest.addProperty("state","VALIDATED_OBSERVATIONS");manifest.addProperty("finished_at",Instant.now().toString());
                    VocIntake.saveManifest(dir,manifest);return dir;
                }
            }
            manifest.addProperty("state","BUDGET_EXHAUSTED");
            throw new IllegalArgumentException("조회 연결검증의 호출 한도에 도달했습니다.");
          } catch(Exception failure) {
            String state=VocIntake.string(manifest,"state");
            manifest.addProperty("state",switch(state) {
                case "CALL_STARTED" -> "CALL_FAILED_OR_UNKNOWN";
                case "VALIDATING_RESPONSE" -> "REJECTED_RESPONSE";
                case "SOURCE_LOOKUP_STARTED" -> "SOURCE_LOOKUP_FAILED_OR_UNKNOWN";
                case "SAVING_OBSERVATIONS" -> "RECORD_WRITE_FAILED";
                default -> state;
            });
            manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());
            manifest.addProperty("finished_at",Instant.now().toString());
            try {checkpoint(dir,"tool-results.json",results);checkpoint(dir,"api-audit.json",api.auditSnapshot());VocIntake.saveManifest(dir,manifest);}
            catch(Exception recordFailure) {failure.addSuppressed(recordFailure);}
            throw new IllegalArgumentException("조회 연결검증 중단. 자동 재시도하지 않습니다. 기록: "+dir,failure);
          }
        }
    }
    static void checkpoint(Path dir,String filename,JsonElement value) throws java.io.IOException {
        Path pending=dir.resolve(".pending-"+UUID.randomUUID()+".json");VocIntake.writeNew(pending,VocIntake.JSON.toJson(value));
        Files.move(pending,dir.resolve(filename),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    static void validateObservations(JsonObject reply,JsonArray results) {
        VocIntake.fields(reply,"kind","observations","cause","resolved","action_permission");
        VocIntake.require(VocIntake.string(reply,"kind").equals("OBSERVATIONS") && reply.get("cause").isJsonNull()
            && !OriginApi.booleanValue(reply,"resolved") && VocIntake.string(reply,"action_permission").equals("NONE"),"원인 확정·해결·조치 허용 주장은 이 단계의 범위가 아님");
        Map<String,JsonElement> actual=new HashMap<>();
        for(JsonElement result:results) {
            String tool=VocIntake.string(VocIntake.object(result),"tool");VocIntake.require(actual.put(tool,result)==null,"중복 원본 조회 근거");
        }
        VocIntake.require(actual.keySet().equals(OriginApi.SOURCES.keySet()),"세 원본의 조회 근거가 필요함");
        Set<String> seen=new HashSet<>();
        for(JsonElement observation:VocIntake.array(reply,"observations")) {
            String tool=VocIntake.string(VocIntake.object(observation),"tool");
            VocIntake.require(seen.add(tool) && observation.equals(actual.get(tool)),"출처·조회 시각·상태·값이 실제 도구 응답과 다름");
        }
        VocIntake.require(seen.equals(actual.keySet()),"누락된 조회 근거");
    }
    static JsonObject resultEvent(String output) {
        List<JsonObject> finals=new ArrayList<>();
        for(String line:output.lines().filter(s->!s.isBlank()).toList()) {
            JsonObject event=VocIntake.parseObject(line);String type=VocIntake.string(event,"type");
            VocIntake.require(!type.startsWith("tool"),"Hermes 자체 도구 호출은 이 연결검증에서 허용하지 않음");
            if(type.equals("result")) finals.add(event);
        }
        VocIntake.require(finals.size()==1,"최종 이벤트는 하나여야 함");JsonObject result=finals.getFirst();
        VocIntake.require(result.has("exit_code") && WorkLedger.integer(result,"exit_code")==0 && (!result.has("error") || result.get("error").isJsonNull()),"Hermes 최종 오류 결과");return result;
    }
}
