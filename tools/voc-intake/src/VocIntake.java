import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 접수 문의의 분류·담당 영역 제안을 검사한다. 실제 배정이나 조치는 수행하지 않는다. */
public final class VocIntake {
    public static void main(String[] args) { System.exit(cli(args,System.out,System.err)); }
    static final int MODEL_OUTPUT_LIMIT = 4 * 1024 * 1024;
    static final Gson JSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().setPrettyPrinting().create();
    static final Map<String,String> ROUTES = Map.of(
        "ORDER_VISIBILITY", "ORDER_OPERATIONS", "PAYMENT_ISSUE", "PAYMENT_OPERATIONS", "OTHER", "VOC_TRIAGE");
    static int cli(String[] args, PrintStream out, PrintStream err) {
        try {
            if(args.length==1 && args[0].equals("--help")) {
                out.println("사용법: bash tools/voc-intake/run.sh --input 문의.json [--runs-dir 기록폴더] [--timeout-seconds 180]");
                out.println("분류·담당 영역 제안만 수신합니다. 실제 배정·조회·조치·발송은 하지 않습니다."); return 0;
            }
            Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {
                require(Set.of("--input","--runs-dir","--timeout-seconds").contains(args[i]),"알 수 없는 옵션: "+args[i]);
                require(i+1<args.length && !options.containsKey(args[i]),"옵션 값 누락 또는 중복");
                options.put(args[i],args[i+1]);
            }
            require(options.containsKey("--input"),"--input 문의 파일이 필요합니다.");
            long seconds=Long.parseLong(options.getOrDefault("--timeout-seconds","180"));
            require(seconds>=1 && seconds<=600,"대기 한도는 1~600초여야 합니다.");
            String home=System.getenv("HERMES_HOME");
            require(home!=null && Files.isDirectory(Path.of(home)),"현재 사용할 HERMES_HOME 프로필 경로가 필요합니다.");
            String toolHome=System.getProperty("voc.tool.home");
            require(toolHome!=null,"run.sh 실행 스크립트를 이용해 주세요.");
            Path tool=Path.of(toolHome).toAbsolutePath();
            Path runs=Path.of(options.getOrDefault("--runs-dir",tool.resolve("runs").toString()));
            Path record=run(Path.of(options.get("--input")),runs,tool.resolve("prompt.txt"),VocIntake::callHermes,Duration.ofSeconds(seconds));
            out.println("성공: Hermes의 분류·담당 영역 제안을 검사하고 저장했습니다. 실제 배정은 아닙니다.");
            out.println("RESULT_DIR="+record); return 0;
        } catch(Exception e) {
            err.println("실패: "+e.getMessage());
            if(e.getCause()!=null) err.println("원인: "+e.getCause().getMessage());
            return 1;
        }
    }

    record CallResult(int exitCode, boolean timedOut) {}
    @FunctionalInterface interface Transport {
        CallResult call(List<String> command, Path directory, Duration timeout) throws Exception;
    }
    // Shared allowlist, kept here so the standalone intake compiler needs no CRM classes.
    static Map<String,String> childEnvironment(Map<String,String> parent) {
        Map<String,String> clean=new HashMap<>();for(String k:List.of("PATH","HOME","HERMES_HOME","TMPDIR","LANG","LC_ALL","JAVA_HOME")) if(parent.containsKey(k)) clean.put(k,parent.get(k));return Map.copyOf(clean);
    }
    static ProcessBuilder isolatedModelProcess(List<String> command,Path directory,Map<String,String> parent) {
        ProcessBuilder p=new ProcessBuilder(command).directory(directory.toFile());p.environment().clear();p.environment().putAll(childEnvironment(parent));return p;
    }
    static CallResult callHermes(List<String> command, Path directory, Duration timeout) throws Exception {
        return waitForModel(isolatedModelProcess(command,directory,System.getenv()),directory,timeout);
    }
    static CallResult waitForModel(ProcessBuilder builder, Path directory, Duration timeout) throws Exception {
        Process process=builder
            .redirectOutput(directory.resolve("stdout.jsonl").toFile())
            .redirectError(directory.resolve("stderr.txt").toFile()).start();
        try {
            if(process.waitFor(timeout.toMillis(),java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return new CallResult(process.exitValue(),false);
            }
            process.destroy();
            if(!process.waitFor(2,java.util.concurrent.TimeUnit.SECONDS)) {
                process.destroyForcibly(); process.waitFor(2,java.util.concurrent.TimeUnit.SECONDS);
            }
            // 종료 대상은 기다리던 CLI 클라이언트뿐이다. gateway 작업 취소를 보장하지 않는다.
            return new CallResult(-1,true);
        } catch(InterruptedException e) {
            process.destroy(); Thread.currentThread().interrupt(); throw e;
        }
    }
    static Path run(Path inputFile, Path runsRoot, Path template, Transport transport, Duration timeout) throws Exception {
        JsonObject input=validateInput(readSmall(inputFile,131072));
        String instructions=readSmall(template,65536);
        require(!timeout.isNegative() && !timeout.isZero(), "대기 한도는 양수여야 함");
        Files.createDirectories(runsRoot);
        Path dir=Files.createDirectory(runsRoot.toAbsolutePath().resolve("run-"+UUID.randomUUID()));
        JsonObject manifest=new JsonObject();
        manifest.addProperty("run_id",dir.getFileName().toString());
        manifest.addProperty("voc_id",string(input,"source_record_id"));
        manifest.addProperty("scope","CLASSIFICATION_PROPOSAL_ONLY");
        manifest.addProperty("started_at",java.time.Instant.now().toString());
        manifest.addProperty("automatic_retry",false);
        manifest.addProperty("state","PREPARED");
        writeNew(dir.resolve("manifest.json"),JSON.toJson(manifest));
        writeNew(dir.resolve("input.json"),JSON.toJson(input));
        writeNew(dir.resolve("request.txt"),instructions+"\n"+JSON.toJson(input));
        List<String> cmd=List.of("hermes","chat","--safe-mode","--provider","openai-codex",
            "--model","gpt-6.1-sol-900k","--toolsets","","--query-file",dir.resolve("request.txt").toString(),
            "--format","stream-json","--source","tool","--max-turns","2");
        manifest.add("command",JSON.toJsonTree(cmd));
        manifest.addProperty("state","CALL_STARTED"); saveManifest(dir,manifest);
        CallResult call;
        try { call=transport.call(cmd,dir,timeout); }
        catch(Exception e) {
            manifest.addProperty("state","CALL_FAILED_OR_UNKNOWN");
            manifest.addProperty("error","호출 종료를 확인하지 못했습니다. 자동 재시도하지 않습니다.");
            saveManifest(dir,manifest); throw new IllegalArgumentException("호출 실패 또는 결과불명. 기록: "+dir,e);
        }
        String stdout=readSmall(dir.resolve("stdout.jsonl"),VocIntake.MODEL_OUTPUT_LIMIT);
        String stderr=readSmall(dir.resolve("stderr.txt"),1048576);
        manifest.addProperty("client_exit_code",call.exitCode());
        manifest.addProperty("finished_at",java.time.Instant.now().toString());
        for(String line:stderr.lines().toList()) {
            if(line.startsWith("Session: ")) manifest.addProperty("session_id",line.substring(9).strip());
        }
        if(call.timedOut() || call.exitCode()!=0) {
            manifest.addProperty("state",call.timedOut()?"UNKNOWN_TIMEOUT":"CALL_FAILED_OR_UNKNOWN");
            manifest.addProperty("error","CLI 종료는 외부 실행 중단 확인이 아닙니다. 자동 재시도하지 않습니다.");
            saveManifest(dir,manifest); throw new IllegalArgumentException("호출 실패 또는 결과불명. 자동 재시도하지 않습니다. 기록: "+dir);
        }
        try {
            List<JsonObject> finals=new ArrayList<>();
            for(String line:stdout.lines().filter(s->!s.isBlank()).toList()) {
                JsonObject event=parseObject(line); String type=string(event,"type");
                require(!type.startsWith("tool"),"이 단계에서 도구 호출은 허용되지 않음");
                if(type.equals("result")) finals.add(event);
            }
            require(finals.size()==1,"최종 결과는 하나여야 함");
            JsonObject result=finals.getFirst();
            require(result.has("exit_code") && result.get("exit_code").isJsonPrimitive()
                && result.getAsJsonPrimitive("exit_code").isNumber()
                && result.get("exit_code").getAsBigDecimal().compareTo(BigDecimal.ZERO)==0,"Hermes가 성공 결과를 반환하지 않음");
            require(!result.has("error") || result.get("error").isJsonNull(),"Hermes 오류 결과");
            String sessionId=string(result,"session_id");
            JsonObject response=validateResponse(input,string(result,"text"));
            manifest.addProperty("session_id",sessionId);
            manifest.addProperty("state","VALIDATED_PROPOSAL");
            try {
                Path pending=dir.resolve("response.pending.json"); writeNew(pending,JSON.toJson(response));
                saveManifest(dir,manifest);
                // 최종 파일은 검사가 끝나고 내용을 온전히 쓴 뒤에만 노출한다.
                if(Files.exists(dir.resolve("response.json"))) throw new FileAlreadyExistsException("response.json");
                Files.move(pending,dir.resolve("response.json"),StandardCopyOption.ATOMIC_MOVE);
            } catch(IOException e) {
                manifest.addProperty("state","RECORD_WRITE_FAILED");
                manifest.addProperty("error","응답은 수신했지만 기록 저장이 실패했습니다. 호출을 자동 반복하지 않습니다.");
                try {saveManifest(dir,manifest);} catch(IOException more) {e.addSuppressed(more);}
                throw e;
            }
            return dir;
        } catch(IllegalArgumentException e) {
            manifest.addProperty("state","REJECTED_RESPONSE"); manifest.addProperty("error",e.getMessage());
            saveManifest(dir,manifest); throw new IllegalArgumentException("응답 검사 거부. 기록: "+dir,e);
        }
    }
    static String readSmall(Path path,long limit) throws IOException {
        require(Files.isRegularFile(path) && Files.size(path)<=limit,"파일 없음 또는 크기 한도 초과: "+path);
        return Files.readString(path,java.nio.charset.StandardCharsets.UTF_8);
    }
    static void writeNew(Path path,String content) throws IOException {
        Files.writeString(path,content+"\n",java.nio.charset.StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);
    }
    static void saveManifest(Path dir,JsonObject manifest) throws IOException {
        Path pending=dir.resolve("manifest.pending-"+UUID.randomUUID()+".json"); writeNew(pending,JSON.toJson(manifest));
        Files.move(pending,dir.resolve("manifest.json"),StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }

    public static JsonObject validateInput(String raw) {
        JsonObject v=parseObject(raw);
        fields(v,"fixture_version","synthetic","purpose","source_system","source_record_id","status","subject",
            "description","reporter","reported_order_id","intake_responsible_role","classification","assigned_team",
            "assigned_user","cause","resolution","customer_response_status");
        require(string(v,"fixture_version").equals("1"), "지원하지 않는 입력 버전");
        require(v.get("synthetic").isJsonPrimitive() && v.getAsJsonPrimitive("synthetic").isBoolean()
            && v.get("synthetic").getAsBoolean(), "가상 시험 문의만 허용");
        for(String key : List.of("purpose","source_system","source_record_id","subject","description","intake_responsible_role")) string(v,key);
        require(string(v,"status").equals("RECEIVED"), "접수 상태 문의만 허용");
        for(String key : List.of("classification","assigned_team","assigned_user","cause","resolution")) {
            require(v.get(key).isJsonNull(), "미분류·미배정·미해결 문의만 허용: "+key);
        }
        require(string(v,"customer_response_status").equals("NOT_SENT"), "고객 미발송 문의만 허용");
        JsonObject reporter=object(v.get("reporter")); fields(reporter,"type","store_id");
        string(reporter,"type"); string(reporter,"store_id");
        if(!v.get("reported_order_id").isJsonNull()) string(v,"reported_order_id");
        return v;
    }
    public static JsonObject validateResponse(JsonObject input, String text) {
        JsonObject r = parseObject(text);
        fields(r, "voc_id", "classifications", "assignments", "intake_responsible_role", "reported_claims",
            "cause", "status", "next_checks", "action_permission", "customer_response_status");
        require(string(r,"voc_id").equals(string(input,"source_record_id")), "문의 번호 불일치");
        require(string(r,"intake_responsible_role").equals(string(input,"intake_responsible_role")), "접수 책임 불일치");
        Set<String> codes = new HashSet<>(), expectedTeams = new HashSet<>(), teams = new HashSet<>();
        for (JsonElement item : array(r,"classifications")) {
            JsonObject c = object(item); if(c.has("payment_scope")) {
                fields(c,"code","reason","payment_scope");
                require("PAYMENT_ISSUE".equals(string(c,"code")) && "ORDER_PAYMENT_AMOUNT_CURRENCY".equals(string(c,"payment_scope")),"결제 원본 금액·통화 비교 범위 필요");
            } else fields(c,"code","reason");
            String code=string(c,"code"); string(c,"reason");
            require(ROUTES.containsKey(code) && codes.add(code), "알 수 없거나 중복된 분류");
            expectedTeams.add(ROUTES.get(code));
        }
        require(!codes.contains("OTHER") || codes.size()==1, "추가 확인 분류와 확정 분류를 섞을 수 없음");
        for (JsonElement item : array(r,"assignments")) {
            JsonObject a=object(item); fields(a,"team","status");
            require(string(a,"status").equals("PROPOSED"), "배정 제안만 허용");
            require(teams.add(string(a,"team")), "중복 담당 영역");
        }
        require(teams.equals(expectedTeams), "분류와 담당 영역 불일치");
        for (JsonElement item : array(r,"reported_claims")) {
            JsonObject c=object(item); fields(c,"claim","source","verification"); string(c,"claim");
            require(string(c,"source").equals("VOC_REPORT"), "문의 외 조회를 주장할 수 없음");
            require(string(c,"verification").equals("UNVERIFIED"), "접수 주장을 검증 사실로 바꿀 수 없음");
        }
        require(r.get("cause").isJsonNull(), "원인 확정 금지");
        require(string(r,"status").equals("NEEDS_INVESTIGATION"), "조사 전 해결 처리 금지");
        for (JsonElement item : array(r,"next_checks")) text(item);
        require(string(r,"action_permission").equals("NONE"), "실행 권한 부여 금지");
        require(string(r,"customer_response_status").equals("NOT_SENT"), "고객 발송 금지");
        return r;
    }
    static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
    static JsonObject object(JsonElement e) {
        require(e!=null && e.isJsonObject(), "JSON 객체 필요"); return e.getAsJsonObject();
    }
    static void fields(JsonObject o, String... names) {
        require(o.keySet().equals(Set.of(names)), "필수 항목 누락 또는 허용되지 않은 항목");
    }
    static String text(JsonElement e) {
        require(e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString(), "문자열 필요");
        String s=e.getAsString(); require(!s.isBlank() && s.length()<=16000, "빈 값 또는 지나치게 긴 문자열"); return s;
    }
    static String string(JsonObject o, String key) { return text(o.get(key)); }
    static JsonArray array(JsonObject o, String key) {
        JsonElement e=o.get(key); require(e!=null && e.isJsonArray(), "배열 필요: "+key);
        JsonArray a=e.getAsJsonArray(); require(!a.isEmpty() && a.size()<=32, "빈 배열 또는 항목 한도 초과: "+key); return a;
    }
    static JsonObject parseObject(String text) {
        require(text!=null && text.length()<=131072, "JSON 크기 한도 초과");
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonObject result=object(readValue(reader,0));
            require(reader.peek()==JsonToken.END_DOCUMENT, "여러 JSON 문서 금지"); return result;
        } catch (IOException | JsonParseException | IllegalStateException e) {
            throw new IllegalArgumentException("올바른 JSON 객체가 아님",e);
        }
    }
    // Gson의 엄격한 토큰 읽기를 사용하며, 객체의 중복 키도 덮어쓰지 않고 거부한다.
    static JsonElement readValue(JsonReader r, int depth) throws IOException {
        require(depth<24, "JSON 중첩 한도 초과");
        return switch(r.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject o=new JsonObject(); r.beginObject();
                while(r.hasNext()) { String k=r.nextName(); require(!o.has(k), "중복 JSON 키: "+k); o.add(k,readValue(r,depth+1)); }
                r.endObject(); yield o;
            }
            case BEGIN_ARRAY -> {
                JsonArray a=new JsonArray(); r.beginArray();
                while(r.hasNext()) a.add(readValue(r,depth+1));
                r.endArray(); yield a;
            }
            case STRING -> new JsonPrimitive(r.nextString());
            case NUMBER -> new JsonPrimitive(new BigDecimal(r.nextString()));
            case BOOLEAN -> new JsonPrimitive(r.nextBoolean());
            case NULL -> {r.nextNull(); yield JsonNull.INSTANCE;}
            default -> throw new IllegalArgumentException("잘못된 JSON 토큰");
        };
    }
}
