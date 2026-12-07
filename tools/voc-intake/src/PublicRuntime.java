import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** Host policy, tenant initialization and durable quotas for the fictional public service. */
final class PublicRuntime {
    private PublicRuntime() {}
    record Settings(URI origin,int port,int maxSessions,int sessionHours,int dailyCalls,int tenantCalls,
                    int tenantRequests,int maxDataMiB,int maxOutput,String model,Path secret,boolean test) {
        Settings {
            if(origin.toString().endsWith("/"))origin=URI.create(origin.toString().substring(0,origin.toString().length()-1));
            VocIntake.require(origin.getHost()!=null && origin.getUserInfo()==null && origin.getRawQuery()==null && origin.getRawFragment()==null && (origin.getPath().isEmpty()||origin.getPath().equals("/")),"고정 공개 출처 필요");
            VocIntake.require(test ? origin.getScheme().equals("http")&&origin.getHost().equals("127.0.0.1") : origin.getScheme().equals("https")&&origin.getPort()==-1,"운영 공개 출처는 HTTPS 필요");
            VocIntake.require(port>=0 && port<=65535 && (test||port>=1024)&&maxSessions>=1&&maxSessions<=16&&sessionHours>=1&&sessionHours<=168,"공개 실행 범위 한도 필요");
            VocIntake.require(dailyCalls>=1&&dailyCalls<=10000&&tenantCalls>=1&&tenantCalls<=dailyCalls&&tenantRequests>=1&&tenantRequests<=100&&maxDataMiB>=1&&maxDataMiB<=512,"명시적 호출·입력·자료 한도 필요");
            VocIntake.require(model.matches("[A-Za-z0-9._-]{1,100}")&&!model.startsWith("__")&&maxOutput>=128&&maxOutput<=4096,"사용 모델과 출력 한도를 확정해야 합니다");
        }
        static Settings read(Path path) throws Exception {
            var p=VocInboxRunner.read(path);VocIntake.fields(p,"synthetic","public_origin","listen_port","max_sessions","session_hours","global_calls_per_day","session_calls_per_day","session_requests_per_day","max_data_mib","max_output_tokens","api_model","api_key_file");
            VocIntake.require(NextAction.bool(p,"synthetic"),"공개 실행도 가상 자료만 허용합니다");
            return new Settings(URI.create(VocIntake.string(p,"public_origin")),WorkLedger.integer(p,"listen_port"),WorkLedger.integer(p,"max_sessions"),WorkLedger.integer(p,"session_hours"),WorkLedger.integer(p,"global_calls_per_day"),WorkLedger.integer(p,"session_calls_per_day"),WorkLedger.integer(p,"session_requests_per_day"),WorkLedger.integer(p,"max_data_mib"),WorkLedger.integer(p,"max_output_tokens"),VocIntake.string(p,"api_model"),Path.of(VocIntake.string(p,"api_key_file")),false);
        }
    }
    record Context(URI origin,String csrf,boolean proxy) {
        void verify(HttpExchange x) {
            VocIntake.require(x.getRemoteAddress().getAddress().isLoopbackAddress(),"신뢰한 내부 웹 서버 연결 필요");
            var h=x.getRequestHeaders();String host=h.getFirst("Host"),requestOrigin=h.getFirst("Origin"),site=h.getFirst("Sec-Fetch-Site");
            VocIntake.require(origin.getRawAuthority().equalsIgnoreCase(host),"허용한 공개 Host 필요");
            VocIntake.require(requestOrigin==null||requestOrigin.equals(origin.toString()),"다른 공개 출처 차단");
            if(proxy)VocIntake.require("https".equals(h.getFirst("X-Forwarded-Proto"))&&origin.getRawAuthority().equals(h.getFirst("X-Forwarded-Host")),"신뢰한 HTTPS 전달 필요");
            boolean document=requestOrigin==null&&x.getRequestMethod().equals("GET")&&Set.of("/","/showcase/","/showcase/index.html").contains(x.getRequestURI().getRawPath())&&"navigate".equals(h.getFirst("Sec-Fetch-Mode"))&&"document".equals(h.getFirst("Sec-Fetch-Dest"));
            VocIntake.require(site==null||site.equals("none")||site.equals("same-origin")||document,"다른 사이트 요청 차단");
        }
    }
    static boolean route(String method,String path) {
        if(method.equals("GET"))return Set.of("/","/api/view").contains(path)||path.startsWith("/showcase/");
        return method.equals("POST")&&Set.of("/api/resolution-intake-preview","/api/resolution-intake-confirm","/api/resolution-submit","/api/resolution-answer").contains(path);
    }
    static void privateDirectory(Path path) throws Exception {
        VocInboxRunner.noLinks(path);Files.createDirectories(path);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rwx------"));
    }
    static void privateWrite(Path path,JsonObject data) throws Exception {
        WorkLifecycle.persist(path,data);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    static JsonObject seed(Path path) throws Exception {
        var seed=VocInboxRunner.read(path);VocIntake.fields(seed,"schema_version","synthetic","version","anchor","source_customer","scope","systems");
        VocIntake.require(WorkLedger.integer(seed,"schema_version")==1&&NextAction.bool(seed,"synthetic")&&VocIntake.string(seed,"source_customer").equals("customer-verified"),"검토한 가상 공개 seed 필요");
        Instant.parse(VocIntake.string(seed,"anchor"));
        var scope=seed.getAsJsonObject("scope");VocIntake.require(NextAction.bool(scope,"synthetic")&&VocIntake.array(scope,"customers").size()==1&&VocIntake.array(scope,"customers").get(0).getAsString().equals("customer-verified"),"단일 가상 고객 seed 필요");
        var systems=seed.getAsJsonObject("systems");VocIntake.require(!systems.isEmpty()&&systems.size()<=24,"가상 자료 묶음 크기 한도");
        for(String name:systems.keySet()) {
            VocIntake.require(name.matches("[a-z][a-z0-9-]{0,60}\\.json"),"가상 자료 파일명 필요");
            var records=systems.getAsJsonObject(name).getAsJsonArray("records");VocIntake.require(records!=null&&records.size()<=1000,"가상 원본 행 한도");
            for(JsonElement row:records)if(row.getAsJsonObject().has("customer"))VocIntake.require(VocIntake.string(row.getAsJsonObject(),"customer").equals("customer-verified"),"다른 고객 자료는 공개 seed에 포함하지 않습니다");
        }
        return seed;
    }
    static void initialize(Path root,JsonObject seed,Instant now) throws Exception {
        privateDirectory(root);String digest=VocInboxRunner.digest(seed);Path marker=root.resolve("public-seed.json");
        JsonObject state;
        if(Files.exists(marker))state=VocInboxRunner.read(marker);
        else {state=ResolutionWorkflow.json("seed_digest",digest,"created_at",now.toString());privateWrite(marker,state);}
        VocIntake.require(VocIntake.string(state,"seed_digest").equals(digest),"기존 가상 자료의 seed가 다릅니다. 자동으로 덮어쓰지 않습니다");
        if(Files.exists(root.resolve("seed-ready")))return;
        VocIntake.require(Files.notExists(root.resolve("cases")),"기존 문의가 있는 미완료 초기화는 자동 덮어쓰지 않습니다");
        Duration shift=Duration.between(Instant.parse(VocIntake.string(seed,"anchor")),Instant.parse(VocIntake.string(state,"created_at")));
        privateDirectory(root.resolve("systems"));
        var systems=seed.getAsJsonObject("systems");
        for(String name:systems.keySet())writeInitial(root.resolve("systems").resolve(name),shifted(systems.get(name),shift).getAsJsonObject());
        writeInitial(root.resolve("resolution-scope.json"),seed.getAsJsonObject("scope"));
        privateWrite(root.resolve("seed-ready"),ResolutionWorkflow.json("seed_digest",digest));
    }
    private static void writeInitial(Path file,JsonObject value) throws Exception {
        if(Files.exists(file))VocIntake.require(VocInboxRunner.read(file).equals(value),"미완료 초기화의 기존 자료가 달라 자동 덮어쓰지 않습니다");
        else privateWrite(file,value);
    }
    private static JsonElement shifted(JsonElement source,Duration shift) {
        if(source.isJsonObject()){var out=new JsonObject();source.getAsJsonObject().entrySet().forEach(e->out.add(e.getKey(),shifted(e.getValue(),shift)));return out;}
        if(source.isJsonArray()){var out=new JsonArray();source.getAsJsonArray().forEach(e->out.add(shifted(e,shift)));return out;}
        if(source.isJsonPrimitive()&&source.getAsJsonPrimitive().isString()) {
            String text=source.getAsString();if(text.matches("\\d{4}-\\d{2}-\\d{2}T.*(?:Z|[+-]\\d{2}:\\d{2})"))try{return new JsonPrimitive(Instant.parse(text).plus(shift).toString());}catch(java.time.format.DateTimeParseException ignored){/* Ordinary text remains unchanged. */}
        }
        return source.deepCopy();
    }
    static void reserve(Path root,String tenant,Settings settings,boolean model) throws Exception {
        ResolutionStore.locked(root,()->{
            String day=LocalDate.now(ResolutionSources.SEOUL).toString();Path file=root.resolve("usage-"+day+".json");
            var usage=Files.exists(file)?VocInboxRunner.read(file):new JsonObject();if(!usage.has("tenants"))usage.add("tenants",new JsonObject());
            var tenants=usage.getAsJsonObject("tenants");var row=tenants.has(tenant)?tenants.getAsJsonObject(tenant):new JsonObject();String key=model?"calls":"requests";
            int used=row.has(key)?row.get(key).getAsInt():0,total=usage.has("calls")?usage.get("calls").getAsInt():0;
            VocIntake.require(used>=0 && used<(model?settings.tenantCalls():settings.tenantRequests())&&(!model||total<settings.dailyCalls()),"오늘의 공개 체험 한도에 도달했습니다. 자동 재시도하지 않습니다");
            row.addProperty(key,used+1);tenants.add(tenant,row);if(model)usage.addProperty("calls",total+1);privateWrite(file,usage);return null;
        });
    }
}
