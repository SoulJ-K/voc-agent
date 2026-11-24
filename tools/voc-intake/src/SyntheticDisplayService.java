import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

/** 격리된 합성 화면 반영 처리기·조회기와 GET 전용 근거 API. */
public final class SyntheticDisplayService implements AutoCloseable {
    static final String CONTRACT="synthetic-display-evidence-v1";
    static final Set<String> SCENARIOS=Set.of("FILTER","FAILURE","PENDING","MISSING","VISIBLE","CONFLICT","STALE");
    final Path directory;final HttpServer server;final HttpClient client;
    private final String capability=UUID.randomUUID().toString();private final JsonArray audit=new JsonArray();
    @FunctionalInterface interface Locked<T> {T use(JsonObject state,Path file) throws Exception;}
    static String version(JsonObject state) {return ReviewLedger.hash(state.toString());}
    static <T> T locked(Path directory,Locked<T> use) throws Exception {
        ConfigurationProvenance.noLinks(directory);VocIntake.require(!Files.isSymbolicLink(directory),"화면 원본 폴더 링크 금지");Path root=directory.toRealPath(),file=root.resolve("display.json"),lockFile=root.resolve(".display.lock");VocIntake.require(!Files.isSymbolicLink(file) && !Files.isSymbolicLink(lockFile),"화면 원본/잠금 링크 금지");
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {VocIntake.require(lock.isValid(),"화면 원본 잠금 필요");JsonObject state=Investigator.read(file);validate(state);return use.use(state,file);}
    }
    static void validate(JsonObject state) {
        VocIntake.fields(state,"schema_version","synthetic","instance_id","target","backend_anchor","processing","model","query","result");VocIntake.require(Set.of(1,2).contains(WorkLedger.integer(state,"schema_version")) && NextAction.bool(state,"synthetic") && VocIntake.string(state,"instance_id").matches("DISP-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"합성 화면 근거 원본만 허용");ExecutionSafety.key(state.getAsJsonObject("target"));
        JsonObject anchor=state.getAsJsonObject("backend_anchor");VocIntake.fields(anchor,"instance_id","version","order_digest","receipt_id");for(String k:List.of("version","order_digest")) VocIntake.require(VocIntake.string(anchor,k).matches("[0-9a-f]{64}"),"화면 근거 원본 지문 형식 오류");VocIntake.string(anchor,"instance_id");VocIntake.string(anchor,"receipt_id");
        for(String key:List.of("processing","model","query","result")) VocIntake.require(state.get(key).isJsonNull() || state.get(key).isJsonObject(),"화면 근거 객체/미확인 구분 필요");
    }
    static void event(JsonArray history,String type) {JsonObject e=new JsonObject();e.addProperty("type",type);e.addProperty("at",Instant.now().toString());history.add(e);}
    static JsonObject materialize(JsonObject order,String jobId,boolean fail) throws java.io.IOException {
        if(fail) throw new java.io.IOException("SYNTHETIC_STORAGE_WRITE_FAILED");JsonObject row=new JsonObject();row.add("order_id",order.get("id").deepCopy());row.add("store_id",order.get("store_id").deepCopy());row.addProperty("status","PAID");row.addProperty("order_digest",ReviewLedger.hash(order.toString()));row.addProperty("projection_id",jobId);return row;
    }
    static boolean evaluate(JsonElement model,JsonObject query) {return NextAction.bool(evaluation(model,query),"included");}
    /** 실제 조회와 출처의 조건 설명이 같은 평가 결과를 사용한다. 별도 조회기를 만들지 않는다. */
    static JsonObject evaluation(JsonElement model,JsonObject query) {return evaluation(model,query,null);}
    /** observation이 있을 때만 이번 조사 재평가 호출에서 실행 프레임을 채집한다. */
    static JsonObject evaluation(JsonElement model,JsonObject query,JsonObject observation) {
        VocIntake.fields(query,"query_id","order_id","store_id","statuses");VocIntake.string(query,"query_id");Set<String> statuses=NextAction.strings(query,"statuses");VocIntake.require(!statuses.isEmpty() && Set.of("PAID","FULFILLED").containsAll(statuses),"시험 화면 상태 필터 범위 오류");
        JsonObject result=new JsonObject();boolean order=false,store=false,status=false;
        if(!model.isJsonNull()) {JsonObject row=model.getAsJsonObject();VocIntake.fields(row,"order_id","store_id","status","order_digest","projection_id");order=row.get("order_id").equals(query.get("order_id"));store=row.get("store_id").equals(query.get("store_id"));status=statuses.contains(VocIntake.string(row,"status"));}
        result.addProperty("order_matches",order);result.addProperty("store_matches",store);result.addProperty("status_included",status);result.addProperty("included",order && store && status);
        if(observation!=null) observation.add("implementation_observation",ConfigurationImplementation.observe(result));
        return result;
    }
    static void initialize(Path directory,Path sourceBackend,String scenario) throws Exception {
        VocIntake.require(SCENARIOS.contains(scenario),"시험 상황 식별자 형식/허용 범위 오류");VocIntake.require(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS),"기존 화면 시험 폴더 초기화·덮어쓰기 금지");JsonObject source=SyntheticOrderService.locked(sourceBackend,(s,p)->s.deepCopy()),target=source.getAsJsonObject("target"),order=source.getAsJsonObject("origins").getAsJsonObject("order");
        String route=NextAction.route(target,SyntheticOrderService.observations(source.getAsJsonObject("origins"),target,SyntheticOrderService.version(source))).action();VocIntake.require(Set.of("INVESTIGATE_VISIBILITY","VERIFY_RESOLUTION").contains(route) && SyntheticOrderService.receipt(source)!=null,"접수가 확인된 적격 합성 주문만 화면 시험에 복사");
        Path parent=directory.toAbsolutePath().getParent();VocIntake.require(parent!=null,"화면 시험 폴더 경로 필요");Files.createDirectories(parent);Files.createDirectory(directory);Path backend=Files.createDirectory(directory.resolve("backend"));JsonObject copy=source.deepCopy(),state=new JsonObject();state.addProperty("schema_version",2);state.addProperty("synthetic",true);state.addProperty("instance_id","DISP-"+UUID.randomUUID());state.add("target",target.deepCopy());
        JsonElement model=JsonNull.INSTANCE,job=JsonNull.INSTANCE,query=JsonNull.INSTANCE,result=JsonNull.INSTANCE;
        if(!scenario.equals("MISSING")) {
            JsonObject processing=new JsonObject();String jobId="JOB-"+UUID.randomUUID();processing.addProperty("job_id",jobId);processing.add("order_id",order.get("id").deepCopy());processing.add("store_id",order.get("store_id").deepCopy());processing.addProperty("order_digest",ReviewLedger.hash(order.toString()));JsonArray history=new JsonArray();event(history,"ENQUEUED");processing.addProperty("status","PENDING");processing.add("error_code",JsonNull.INSTANCE);
            if(!scenario.equals("PENDING")) {event(history,"ATTEMPT_STARTED");try {model=materialize(order,jobId,scenario.equals("FAILURE"));processing.addProperty("status","APPLIED");event(history,"APPLIED");} catch(java.io.IOException injected) {processing.addProperty("status","FAILED");processing.addProperty("error_code",injected.getMessage());event(history,"FAILED");}}
            processing.add("history",history);job=processing;JsonObject q=new JsonObject();q.addProperty("query_id","QUERY-"+UUID.randomUUID());q.add("order_id",order.get("id").deepCopy());q.add("store_id",order.get("store_id").deepCopy());JsonArray statuses=new JsonArray();statuses.add(scenario.equals("FILTER")?"FULFILLED":"PAID");q.add("statuses",statuses);query=q;
            boolean included=evaluate(model,q);JsonObject evaluated=new JsonObject();evaluated.addProperty("included",included);evaluated.addProperty("evaluated_at",Instant.now().toString());evaluated.addProperty("query_digest",ReviewLedger.hash(q.toString()));evaluated.addProperty("model_digest",ReviewLedger.hash(model.toString()));result=evaluated;
            JsonArray visible=copy.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders");JsonPrimitive id=new JsonPrimitive(VocIntake.string(order,"id"));while(visible.remove(id)) { /* 격리 복사본의 표시 상태만 조회 결과에 맞춘다. */ }if(included) visible.add(id);
            if(scenario.equals("CONFLICT")) evaluated.addProperty("included",!included); // 모순된 근거를 판별하는 별도 시험 입력
        }
        SyntheticOrderService.validate(copy);WorkLifecycle.persist(backend.resolve("service.json"),copy);JsonObject anchor=new JsonObject();anchor.add("instance_id",copy.get("instance_id").deepCopy());anchor.addProperty("version",SyntheticOrderService.version(scenario.equals("STALE")?source:copy));anchor.addProperty("order_digest",ReviewLedger.hash(order.toString()));anchor.add("receipt_id",SyntheticOrderService.receipt(copy).get("receipt_id").deepCopy());state.add("backend_anchor",anchor);state.add("processing",job);state.add("model",model);state.add("query",query);state.add("result",result);validate(state);WorkLifecycle.persist(directory.resolve("display.json"),state);
        JsonObject setup=new JsonObject();setup.addProperty("synthetic",true);setup.addProperty("scenario",scenario);setup.addProperty("source_backend",sourceBackend.toAbsolutePath().normalize().toString());setup.addProperty("source_version",SyntheticOrderService.version(source));setup.addProperty("scope","ISOLATED_TEST_SETUP_NOT_PRODUCTION_DISCOVERY");WorkLifecycle.persist(directory.resolve("setup.json"),setup);
    }
    SyntheticDisplayService(Path directory) throws Exception {
        this.directory=directory;locked(directory,(s,p)->null);client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",this::handle);server.start();
    }
    URI endpoint() {return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/display-state");}
    JsonObject lookup() throws Exception {
        HttpRequest request=HttpRequest.newBuilder(endpoint()).timeout(Duration.ofSeconds(3)).header("Authorization","Bearer "+capability).GET().build();HttpResponse<String> response=client.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));VocIntake.require(response.statusCode()==200,"화면 근거 GET 실패: "+response.statusCode());return VocIntake.parseObject(response.body());
    }
    void handle(HttpExchange exchange) throws java.io.IOException {
        int code=200;JsonObject response;
        try {
            String auth=exchange.getRequestHeaders().getFirst("Authorization");VocIntake.require(auth!=null && MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),("Bearer "+capability).getBytes(StandardCharsets.UTF_8)),"FORBIDDEN");VocIntake.require(exchange.getRequestMethod().equals("GET") && exchange.getRequestURI().getPath().equals("/display-state") && exchange.getRequestURI().getRawQuery()==null,"METHOD_OR_ROUTE_DENIED");
            response=locked(directory,(state,file)->{JsonObject r=new JsonObject();r.addProperty("result_id","DISPLAY-"+UUID.randomUUID());r.addProperty("source","SYNTHETIC_DISPLAY_SERVICE");r.addProperty("contract",CONTRACT);r.addProperty("observed_at",Instant.now().toString());r.addProperty("version",version(state));r.add("data",state.deepCopy());if(WorkLedger.integer(state,"schema_version")==2 && !state.get("query").isJsonNull() && !state.get("result").isJsonNull() && ConfigurationProvenance.usage(state).get("included").equals(state.getAsJsonObject("result").get("included"))) r.add("configuration_origin",ConfigurationProvenance.capture(state,file));return r;});
        } catch(Exception error) {code="FORBIDDEN".equals(error.getMessage())?403:409;response=new JsonObject();response.addProperty("status",error.getMessage()==null?"UNAVAILABLE":error.getMessage());}
        JsonObject e=new JsonObject();e.addProperty("method",exchange.getRequestMethod());e.addProperty("path",exchange.getRequestURI().getPath());e.addProperty("http_status",code);e.add("response",response.deepCopy());synchronized(audit) {audit.add(e);}byte[] body=VocIntake.JSON.toJson(response).getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");exchange.sendResponseHeaders(code,body.length);try(var out=exchange.getResponseBody()) {out.write(body);}
    }
    JsonObject auditSnapshot() {JsonObject r=new JsonObject();synchronized(audit) {r.add("events",audit.deepCopy());}return r;}
    public void close() {server.stop(0);client.close();}
}
