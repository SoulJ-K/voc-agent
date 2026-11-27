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

/** 독립 합성 원본/접수증을 한 파일에 원자적으로 반영하는 루프백 시험 서비스. */
public final class SyntheticOrderService implements AutoCloseable {
    static final String CONTRACT="synthetic-conditional-resend-v1";
    record Reply(int code,JsonObject body) {}
    @FunctionalInterface interface Locked<T> {T run(JsonObject state,Path file) throws Exception;}
    final Path directory;
    final JsonObject target;
    final HttpServer server;
    final HttpClient client;
    private final String capability=UUID.randomUUID().toString();
    private final JsonArray audit=new JsonArray();

    static JsonElement openShared(Path directory, JsonObject target, Path origins, OrderResend.Step beforeCreate) throws Exception {
        Files.createDirectories(directory.getParent());
        Path lockFile = directory.resolveSibling(directory.getFileName() + ".lock");
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); FileLock lock = WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(), "주문 원본 생성 잠금 필요");
            Path seed = directory.resolve("seed.sha256");
            String digest = Investigator.fingerprint(origins);
            if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
                VocIntake.require(channel.size()==0, "등록된 공유 주문 원본 누락. 재초기화 금지");
                beforeCreate.run();
                initialize(directory, origins);
                Files.writeString(seed, digest, StandardOpenOption.CREATE_NEW);
                String instance = VocIntake.string(Investigator.read(directory.resolve("service.json")),"instance_id");
                java.nio.ByteBuffer value = StandardCharsets.UTF_8.encode(instance);
                while (value.hasRemaining()) channel.write(value);
                channel.force(true);
            }
            VocIntake.require(Files.isRegularFile(seed, LinkOption.NOFOLLOW_LINKS)
                && Files.readString(seed).equals(digest), "공유 합성 원본의 초기 자료 불일치");
            return locked(directory, (state, file) -> {
                VocIntake.require(target.equals(state.get("target"))
                    && Files.readString(lockFile).equals(VocIntake.string(state,"instance_id")), "공유 주문·점포·원본 불일치");
                return state.get("instance_id").deepCopy();
            });
        }
    }

    static void initialize(Path directory,Path origins) throws Exception {
        VocIntake.require(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS),"기존 외부 시험 원본 초기화·덮어쓰기 금지");
        JsonObject original=Investigator.read(origins),order=VocIntake.object(original.get("order"));
        JsonObject target=ExecutionSafety.target(VocIntake.string(order,"id"),VocIntake.string(order,"store_id"));
        NextAction.route(target,observations(original,target,"0".repeat(64)));
        Path parent=directory.toAbsolutePath().normalize().getParent();VocIntake.require(parent!=null,"외부 시험 원본 폴더 경로 필요");Files.createDirectories(parent);Files.createDirectory(directory);JsonObject state=new JsonObject();state.addProperty("schema_version",1);state.addProperty("synthetic",true);state.addProperty("instance_id","SIM-"+UUID.randomUUID());state.add("target",target);state.addProperty("revision",0);state.add("origins",original);state.add("receipts",new JsonArray());
        validate(state);WorkLifecycle.persist(directory.resolve("service.json"),state);
    }
    static <T> T locked(Path directory,Locked<T> operation) throws Exception {
        VocIntake.require(!Files.isSymbolicLink(directory),"외부 시험 폴더 링크 금지");Path root=directory.toRealPath(),file=root.resolve("service.json"),lockFile=root.resolve(".backend.lock");
        VocIntake.require(!Files.isSymbolicLink(file) && !Files.isSymbolicLink(lockFile),"외부 시험 상태/잠금 링크 금지");
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"외부 조건부 실행 잠금 필요");JsonObject state=Investigator.read(file);validate(state);return operation.run(state,file);
        }
    }
    static void validate(JsonObject s) {
        VocIntake.fields(s,"schema_version","synthetic","instance_id","target","revision","origins","receipts");VocIntake.require(WorkLedger.integer(s,"schema_version")==1 && NextAction.bool(s,"synthetic") && VocIntake.string(s,"instance_id").matches("SIM-[0-9a-f-]{36}"),"격리된 합성 주문 서비스만 허용");ExecutionSafety.key(s.getAsJsonObject("target"));
        NextAction.route(s.getAsJsonObject("target"),observations(s.getAsJsonObject("origins"),s.getAsJsonObject("target"),"0".repeat(64)));
        VocIntake.require(s.get("receipts").isJsonArray() && s.getAsJsonArray("receipts").size()<=1,"단일 합성 주문 접수증 한도");VocIntake.require(WorkLedger.integer(s,"revision")==s.getAsJsonArray("receipts").size(),"외부 접수 버전·접수증 수 불일치");
    }
    SyntheticOrderService(Path directory,JsonObject target) throws Exception {
        this.directory=directory;this.target=target.deepCopy();locked(directory,(s,f)-> {VocIntake.require(s.get("target").equals(target),"외부 서비스 허용 주문·점포 불일치");return null;});
        client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",this::handle);server.start();
    }
    URI endpoint(String method) {return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+(method.equals("GET")?"/state":"/resend"));}
    Reply call(String method,JsonObject request) throws Exception {
        VocIntake.require(Set.of("GET","POST").contains(method),"외부 시험 메서드 허용 범위");HttpRequest.Builder builder=HttpRequest.newBuilder(endpoint(method)).timeout(Duration.ofSeconds(3)).header("Authorization","Bearer "+capability);
        if(method.equals("GET")) builder.GET();else builder.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(request.toString(),StandardCharsets.UTF_8));
        HttpResponse<String> response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));return new Reply(response.statusCode(),VocIntake.parseObject(response.body()));
    }
    static JsonObject request(JsonObject target,JsonObject snapshot) {
        JsonObject r=new JsonObject();for(String key:List.of("action","order_id","store_id")) r.add(key,target.get(key).deepCopy());r.addProperty("operation_key",ExecutionSafety.key(target));r.add("instance_id",snapshot.get("instance_id").deepCopy());r.add("expected_version",snapshot.get("version").deepCopy());r.addProperty("original_order_digest",ReviewLedger.hash(snapshot.getAsJsonObject("origins").get("order").toString()));return r;
    }
    static String version(JsonObject state) {return ReviewLedger.hash(state.toString());}
    static JsonObject receipt(JsonObject state) {JsonArray receipts=state.getAsJsonArray("receipts");return receipts.isEmpty()?null:receipts.get(0).getAsJsonObject();}
    JsonObject response(JsonObject state,String status) {
        JsonObject r=new JsonObject();r.addProperty("result_id","REMOTE-"+UUID.randomUUID());r.addProperty("source","SYNTHETIC_ORDER_SERVICE");r.addProperty("observed_at",Instant.now().toString());r.addProperty("contract",CONTRACT);r.addProperty("status",status);
        r.add("instance_id",state.get("instance_id").deepCopy());r.addProperty("version",version(state));r.add("origins",state.get("origins").deepCopy());r.add("receipt",receipt(state)==null?JsonNull.INSTANCE:receipt(state).deepCopy());return r;
    }
    void handle(HttpExchange exchange) throws java.io.IOException {
        int code=200;JsonObject response;
        try {
            String supplied=exchange.getRequestHeaders().getFirst("Authorization");VocIntake.require(supplied!=null && MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),("Bearer "+capability).getBytes(StandardCharsets.UTF_8)),"FORBIDDEN");
            VocIntake.require(exchange.getRequestURI().getRawQuery()==null,"QUERY_NOT_ALLOWED");String method=exchange.getRequestMethod(),path=exchange.getRequestURI().getPath();
            if(method.equals("GET") && path.equals("/state")) response=locked(directory,(state,file)->response(state,"SNAPSHOT"));
            else {
                VocIntake.require(method.equals("POST") && path.equals("/resend"),"METHOD_OR_ROUTE_DENIED");VocIntake.require("application/json".equals(exchange.getRequestHeaders().getFirst("Content-Type")),"JSON_REQUIRED");byte[] bytes=exchange.getRequestBody().readNBytes(8193);VocIntake.require(bytes.length<=8192,"REQUEST_TOO_LARGE");JsonObject request=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
                response=locked(directory,(state,file)-> {
                    VocIntake.fields(request,"action","order_id","store_id","operation_key","instance_id","expected_version","original_order_digest");
                    for(String k:List.of("action","order_id","store_id")) VocIntake.require(request.get(k).equals(target.get(k)),"TARGET_OR_ACTION_DENIED");
                    VocIntake.require(VocIntake.string(request,"operation_key").equals(ExecutionSafety.key(target)) && request.get("instance_id").equals(state.get("instance_id")),"EXTERNAL_IDENTITY_MISMATCH");
                    for(String k:List.of("expected_version","original_order_digest","operation_key")) VocIntake.require(VocIntake.string(request,k).matches("[0-9a-f]{64}"),"REQUEST_DIGEST_FORMAT");
                    JsonObject prior=receipt(state);if(prior!=null) {for(String k:List.of("action","order_id","store_id","operation_key","instance_id","original_order_digest")) VocIntake.require(prior.get(k).equals(request.get(k)),"IDEMPOTENCY_PAYLOAD_CONFLICT");return response(state,"REPLAY");}
                    VocIntake.require(VocIntake.string(request,"expected_version").equals(version(state)),"PRECONDITION_FAILED");
                    JsonObject origins=state.getAsJsonObject("origins");NextAction.Route route=NextAction.route(target,observations(origins,target,version(state)));VocIntake.require(route.action().equals("CHECK_RESEND_SAFETY"),"INELIGIBLE_"+route.reason());
                    VocIntake.require(VocIntake.string(request,"original_order_digest").equals(ReviewLedger.hash(origins.get("order").toString())),"ORIGINAL_ORDER_CHANGED");
                    origins.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add(VocIntake.string(target,"order_id"));JsonObject receipt=new JsonObject();for(String k:List.of("action","order_id","store_id","operation_key","instance_id","original_order_digest")) receipt.add(k,request.get(k).deepCopy());receipt.addProperty("receipt_id","RECEIPT-"+UUID.randomUUID());receipt.addProperty("accepted_at",Instant.now().toString());state.getAsJsonArray("receipts").add(receipt);state.addProperty("revision",1);validate(state);WorkLifecycle.persist(file,state);return response(state,"ACCEPTED");
                });
            }
        } catch(Exception failure) {code=failure.getMessage()!=null && failure.getMessage().equals("FORBIDDEN")?403:409;response=new JsonObject();response.addProperty("result_id","REMOTE-"+UUID.randomUUID());response.addProperty("status",failure instanceof IllegalArgumentException?failure.getMessage():"UNAVAILABLE");}
        JsonObject event=new JsonObject();event.addProperty("method",exchange.getRequestMethod());event.addProperty("path",exchange.getRequestURI().getPath());event.addProperty("http_status",code);event.add("response",response.deepCopy());synchronized(audit) {audit.add(event);}
        byte[] bytes=VocIntake.JSON.toJson(response).getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");exchange.sendResponseHeaders(code,bytes.length);try(var output=exchange.getResponseBody()) {output.write(bytes);}
    }
    static JsonObject observations(JsonObject origins,JsonObject target,String version) {
        VocIntake.fields(origins,"schema_version","synthetic","order","payment","merchant");VocIntake.require(WorkLedger.integer(origins,"schema_version")==1 && NextAction.bool(origins,"synthetic"),"합성 원본만 허용");JsonArray rows=new JsonArray();
        for(String tool:List.of("get_order","get_payment","get_merchant_status")) {
            JsonObject row=new JsonObject(),args=new JsonObject(),r=new JsonObject();row.addProperty("tool",tool);args.add("order_id",target.get("order_id").deepCopy());if(tool.equals("get_merchant_status")) args.add("store_id",target.get("store_id").deepCopy());row.add("arguments",args);
            r.addProperty("result_id","SNAPSHOT-"+UUID.randomUUID());r.addProperty("source",OriginApi.SOURCES.get(tool));r.addProperty("observed_at",Instant.now().toString());r.addProperty("source_version",version);String status="FOUND";JsonElement data=JsonNull.INSTANCE;
            if(origins.get("order").isJsonNull()) status=tool.equals("get_order")?"NOT_FOUND":"TARGET_UNVERIFIED";
            else if(tool.equals("get_order")) data=origins.get("order").deepCopy();
            else if(tool.equals("get_payment")) {data=origins.get("payment").deepCopy();if(data.isJsonNull()) status="NOT_FOUND";}
            else if(origins.get("merchant").isJsonNull()) status="NOT_FOUND";
            else {JsonObject merchant=origins.getAsJsonObject("merchant"),m=new JsonObject();VocIntake.fields(merchant,"store_id","accepted_orders","visible_orders");m.add("order_id",target.get("order_id").deepCopy());m.add("store_id",merchant.get("store_id").deepCopy());for(String name:List.of("accepted_orders","visible_orders")) {VocIntake.require(merchant.get(name).isJsonArray(),"가맹점 목록 배열 필요");Set<String> ids=new HashSet<>();for(JsonElement id:merchant.getAsJsonArray(name)) VocIntake.require(ids.add(VocIntake.text(id)),"가맹점 목록 중복·자료형 오류");}m.addProperty("accepted",merchant.getAsJsonArray("accepted_orders").contains(target.get("order_id")));m.addProperty("visible",merchant.getAsJsonArray("visible_orders").contains(target.get("order_id")));data=m;}
            r.addProperty("status",status);r.add("data",data);row.add("response",r);rows.add(row);
        }
        JsonObject result=new JsonObject();result.addProperty("kind","OBSERVATIONS");result.add("observations",rows);result.add("cause",JsonNull.INSTANCE);result.addProperty("resolved",false);result.addProperty("action_permission","NONE");return result;
    }
    JsonObject auditSnapshot() {JsonObject r=new JsonObject();synchronized(audit) {r.add("events",audit.deepCopy());}return r;}
    public void close() {server.stop(0);client.close();}
}
