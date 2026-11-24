import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

/** 합성 원본만 읽는 루프백 API. 원본은 요청 때 읽으며 변경 경로는 제공하지 않는다. */
public final class OriginApi implements AutoCloseable {
    static final Map<String,String> SOURCES=Map.of("get_order","ORDER_SOURCE","get_payment","PAYMENT_SOURCE","get_merchant_status","MERCHANT_SOURCE");
    record Scope(String workId,String orderId,String storeId) {}
    final Path origins;
    final Scope scope;
    final HttpServer server;
    final String capability=UUID.randomUUID().toString();
    final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final JsonArray audit=new JsonArray();
    OriginApi(Path origins,Scope scope) throws IOException {
        this.origins=origins;this.scope=scope;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",this::handle);server.start();
    }
    URI endpoint(String tool,JsonObject args) {
        validateArguments(scope,tool,args);
        String query="order_id="+URLEncoder.encode(VocIntake.string(args,"order_id"),StandardCharsets.UTF_8);
        if(tool.equals("get_merchant_status")) query+="&store_id="+URLEncoder.encode(VocIntake.string(args,"store_id"),StandardCharsets.UTF_8);
        return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/"+tool+"?"+query);
    }
    String token() {return capability;}
    JsonObject lookup(String tool,JsonObject args) throws Exception {
        HttpRequest request=HttpRequest.newBuilder(endpoint(tool,args)).timeout(Duration.ofSeconds(3))
            .header("Authorization","Bearer "+capability).GET().build();
        HttpResponse<String> response=client.send(request,HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return VocIntake.parseObject(response.body());
    }
    void handle(HttpExchange exchange) throws IOException {
        JsonObject result=new JsonObject();result.addProperty("result_id","READ-"+UUID.randomUUID());
        String tool=exchange.getRequestURI().getPath().substring(1);
        result.addProperty("source",SOURCES.get(tool));result.addProperty("observed_at",Instant.now().toString());
        int code=200;
        try {
            if(!SOURCES.containsKey(tool)) throw new Rejected(404,"ROUTE_NOT_FOUND");
            if(!exchange.getRequestMethod().equals("GET")) throw new Rejected(405,"METHOD_NOT_ALLOWED");
            String supplied=exchange.getRequestHeaders().getFirst("Authorization");
            if(supplied==null || !MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),("Bearer "+capability).getBytes(StandardCharsets.UTF_8))) throw new Rejected(403,"FORBIDDEN");
            try {
                JsonObject arguments=new JsonObject();String query=exchange.getRequestURI().getRawQuery();
                VocIntake.require(query!=null && query.length()<2048,"조회 인자 누락");
                for(String pair:query.split("&",-1)) {
                    String[] parts=pair.split("=",-1);VocIntake.require(parts.length==2,"잘못된 조회 인자");
                    String key=URLDecoder.decode(parts[0],StandardCharsets.UTF_8);
                    VocIntake.require(!arguments.has(key),"중복 조회 인자");arguments.addProperty(key,URLDecoder.decode(parts[1],StandardCharsets.UTF_8));
                }
                validateArguments(scope,tool,arguments);
            } catch(IllegalArgumentException invalid) {throw new Rejected(403,"FORBIDDEN");}
            VocIntake.require(!Files.isSymbolicLink(origins),"원본 외부 링크 금지");
            String raw=VocIntake.readSmall(origins,131072);JsonObject state=VocIntake.parseObject(raw);
            VocIntake.fields(state,"schema_version","synthetic","order","payment","merchant");
            VocIntake.require(isVersionOne(state.get("schema_version")) && booleanValue(state,"synthetic"),"합성 원본 버전 표시 필요");
            result.addProperty("source_version",HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8))));
            if(state.get("order").isJsonNull()) throw new Rejected(200,tool.equals("get_order")?"NOT_FOUND":"TARGET_UNVERIFIED");
            JsonObject original=VocIntake.object(state.get("order"));
            VocIntake.fields(original,"id","store_id","payment_id","currency","amount","cancelled");
            for(String key:List.of("id","store_id","payment_id","currency")) VocIntake.string(original,key);
            amount(original);booleanValue(original,"cancelled");
            if(!VocIntake.string(original,"id").equals(scope.orderId()) || !VocIntake.string(original,"store_id").equals(scope.storeId())) throw new Rejected(403,"FORBIDDEN");
            JsonElement data;
            if(tool.equals("get_payment") && state.get("payment").isJsonNull() || tool.equals("get_merchant_status") && state.get("merchant").isJsonNull()) throw new Rejected(200,"NOT_FOUND");
            if(tool.equals("get_order")) data=state.get("order").deepCopy();
            else if(tool.equals("get_payment")) {
                JsonObject payment=VocIntake.object(state.get("payment"));
                VocIntake.fields(payment,"id","order_id","currency","amount","status","cancelled","refunded");
                for(String key:List.of("id","order_id","currency","status")) VocIntake.string(payment,key);
                amount(payment);booleanValue(payment,"cancelled");booleanValue(payment,"refunded");
                if(!payment.get("id").equals(original.get("payment_id")) || !VocIntake.string(payment,"order_id").equals(scope.orderId())) throw new Rejected(409,"LINK_CONFLICT");
                data=payment.deepCopy();
            }
            else {
                JsonObject merchant=state.getAsJsonObject("merchant"),value=new JsonObject();
                VocIntake.fields(merchant,"store_id","accepted_orders","visible_orders");
                if(!VocIntake.string(merchant,"store_id").equals(scope.storeId())) throw new Rejected(403,"FORBIDDEN");
                for(String key:List.of("accepted_orders","visible_orders")) {
                    VocIntake.require(merchant.get(key).isJsonArray(),"가맹점 목록 배열 필요");
                    for(JsonElement id:merchant.getAsJsonArray(key)) VocIntake.text(id);
                }
                value.addProperty("order_id",scope.orderId());value.addProperty("store_id",scope.storeId());
                value.addProperty("accepted",merchant.getAsJsonArray("accepted_orders").contains(new JsonPrimitive(scope.orderId())));
                value.addProperty("visible",merchant.getAsJsonArray("visible_orders").contains(new JsonPrimitive(scope.orderId())));data=value;
            }
            result.addProperty("status","FOUND");result.add("data",data);
        } catch(Rejected rejected) {
            code=rejected.httpStatus;if(code!=200) result.add("source_version",JsonNull.INSTANCE);result.addProperty("status",rejected.getMessage());result.add("data",JsonNull.INSTANCE);
        } catch(Exception failure) {
            code=503;result.add("source_version",JsonNull.INSTANCE);result.addProperty("status","UNAVAILABLE");result.add("data",JsonNull.INSTANCE);
        }
        byte[] bytes=VocIntake.JSON.toJson(result).getBytes(StandardCharsets.UTF_8);
        synchronized(audit) {JsonObject event=result.deepCopy();event.remove("data");event.addProperty("http_status",code);audit.add(event);}
        exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        exchange.sendResponseHeaders(code,bytes.length);
        try(var stream=exchange.getResponseBody()) {stream.write(bytes);}
    }
    JsonArray auditSnapshot() {synchronized(audit) {return audit.deepCopy();}}
    static boolean booleanValue(JsonObject object,String key) {
        JsonElement value=object.get(key);VocIntake.require(value!=null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(),"참/거짓 필드 필요: "+key);return value.getAsBoolean();
    }
    static void amount(JsonObject object) {
        JsonElement value=object.get("amount");VocIntake.require(value!=null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() && value.getAsBigDecimal().signum()>=0,"금액 숫자 필요");
    }
    static boolean isVersionOne(JsonElement value) {return value!=null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber() && value.getAsBigDecimal().compareTo(java.math.BigDecimal.ONE)==0;}
    static void validateArguments(Scope scope,String tool,JsonObject args) {
        VocIntake.require(SOURCES.containsKey(tool),"허용되지 않은 조회 도구");
        if(tool.equals("get_merchant_status")) {
            VocIntake.fields(args,"order_id","store_id");
            VocIntake.require(VocIntake.string(args,"store_id").equals(scope.storeId()),"조회 허용 점포가 아님");
        } else VocIntake.fields(args,"order_id");
        VocIntake.require(VocIntake.string(args,"order_id").equals(scope.orderId()),"조회 허용 주문이 아님");
    }
    static final class Rejected extends RuntimeException {
        private static final long serialVersionUID=1L;
        final int httpStatus;
        Rejected(int httpStatus,String code) {super(code);this.httpStatus=httpStatus;}
    }
    public void close() {server.stop(0);client.close();}
}
