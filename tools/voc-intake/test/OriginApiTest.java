import com.google.gson.*;
import java.nio.file.*;
import java.net.http.*;
import java.util.List;

/** 합성 원본으로 실제 루프백 HTTP 요청을 보내는 시험. 실제 기업 자료를 사용하지 않는다. */
public final class OriginApiTest {
    static final Path ROOT=Path.of(System.getProperty("voc.root", ".")).toAbsolutePath();
    static Path scratch() throws Exception {
        String home=System.getenv("HERMES_HOME");require(home!=null,"활성 프로필 경로 필요");
        Path root=Path.of(home,"cache","scratch");Files.createDirectories(root);return Files.createTempDirectory(root,"voc-origin-test-");
    }
    static Path origins() throws Exception {
        JsonObject fixture=VocIntake.parseObject(Files.readString(ROOT.resolve("data/connection-check/intake-only/reference-state.json")));
        JsonObject state=fixture.getAsJsonObject("initial_state").deepCopy();state.remove("execution_records");
        state.addProperty("schema_version",1);state.addProperty("synthetic",true);
        Path file=scratch().resolve("origins.json");Files.writeString(file,state.toString());return file;
    }
    static JsonObject args(String tool) {
        JsonObject a=new JsonObject();a.addProperty("order_id","ORDER-TEST-001");
        if(tool.equals("get_merchant_status")) a.addProperty("store_id","STORE-TEST-001");return a;
    }
    static void require(boolean ok,String message) {if(!ok) throw new AssertionError(message);}
    public static void main(String[] ignored) throws Exception {
        try(OriginApi api=new OriginApi(origins(),new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            JsonObject order=api.lookup("get_order",args("get_order"));
            require(order.get("status").getAsString().equals("FOUND"),"실제 API 조회로 주문 확인");
            require(order.getAsJsonObject("data").get("id").getAsString().equals("ORDER-TEST-001"),"요청한 주문 원본 반환");
            require(order.has("source_version") && order.has("observed_at"),"출처 버전·조회 시각 보존");
            System.out.println("PASS api.order-is-read-over-http");
            JsonObject payment=api.lookup("get_payment",args("get_payment"));
            require(payment.getAsJsonObject("data").get("status").getAsString().equals("SUCCEEDED"),"결제 원본 조회");
            JsonObject merchant=api.lookup("get_merchant_status",args("get_merchant_status"));
            require(!merchant.getAsJsonObject("data").get("accepted").getAsBoolean() && !merchant.getAsJsonObject("data").get("visible").getAsBoolean(),"접수와 화면 표시를 별도로 반환");
            System.out.println("PASS api.payment-and-merchant-read");
            try(HttpClient client=HttpClient.newHttpClient()) {
                var denied=client.send(HttpRequest.newBuilder(api.endpoint("get_order",args("get_order"))).GET().build(),HttpResponse.BodyHandlers.ofString());
                require(denied.statusCode()==403 && !denied.body().contains("PAYMENT-TEST-001"),"인증 없이 원본을 반환하면 안 됨");
                var write=client.send(HttpRequest.newBuilder(api.endpoint("get_order",args("get_order"))).header("Authorization","Bearer "+api.token()).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());
                require(write.statusCode()==405,"쓰기 요청 거부");
                System.out.println("PASS api.capability-and-read-only-route");
                String base=api.endpoint("get_order",args("get_order")).toString();
                for(String uri:new String[]{base.replace("ORDER-TEST-001","ORDER-TEST-999"),base+"&role=admin",base+"&order_id=ORDER-TEST-001"}) {
                    var blocked=client.send(HttpRequest.newBuilder(java.net.URI.create(uri)).header("Authorization","Bearer "+api.token()).GET().build(),HttpResponse.BodyHandlers.ofString());
                    require(blocked.statusCode()==403 && !blocked.body().contains("PAYMENT-TEST-001"),"범위 밖 대상·과잉 인자를 거부: "+uri);
                }
                System.out.println("PASS api.server-rejects-out-of-scope-parameters");
            }
        }
        Path wrongStore=origins();JsonObject other=VocIntake.parseObject(Files.readString(wrongStore));
        other.getAsJsonObject("order").addProperty("store_id","STORE-TEST-OTHER");Files.writeString(wrongStore,other.toString());
        try(OriginApi api=new OriginApi(wrongStore,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            for(String tool:OriginApi.SOURCES.keySet()) {
                JsonObject blocked=api.lookup(tool,args(tool));
                require(blocked.get("status").getAsString().equals("FORBIDDEN") && blocked.get("data").isJsonNull(),"원본 점포 연결을 확인한 범위만 조회");
            }
            System.out.println("PASS api.original-store-binding");
        }
        Path absent=origins();JsonObject missing=VocIntake.parseObject(Files.readString(absent));missing.add("order",JsonNull.INSTANCE);Files.writeString(absent,missing.toString());
        try(OriginApi api=new OriginApi(absent,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            JsonObject notFound=api.lookup("get_order",args("get_order"));
            require(notFound.get("status").getAsString().equals("NOT_FOUND") && notFound.get("data").isJsonNull(),"조회 성공 후 원본 없음과 통신/원본 장애를 구별");
            require(!notFound.get("source_version").isJsonNull(),"원본 없음도 실제 조회 버전 보존");
            require(api.lookup("get_payment",args("get_payment")).get("status").getAsString().equals("TARGET_UNVERIFIED"),"주문 부재로 결제 연결을 확인하지 못한 것을 결제 부재로 단정하지 않음");
            Files.writeString(absent,"broken-json");
            require(api.lookup("get_order",args("get_order")).get("status").getAsString().equals("UNAVAILABLE"),"읽기 실패를 원본 없음으로 바꾸지 않음");
            System.out.println("PASS api.absent-versus-unavailable");
        }
        for(String mutation:new String[]{"non-synthetic","answer-in-source","bad-order-type"}) {
            Path unsafe=origins();JsonObject document=VocIntake.parseObject(Files.readString(unsafe));
            if(mutation.equals("non-synthetic")) document.addProperty("synthetic",false);
            else if(mutation.equals("answer-in-source")) document.addProperty("expected_behavior","정답을 미리 보내면 안 됨");
            else document.getAsJsonObject("order").addProperty("amount","not-a-number");
            Files.writeString(unsafe,document.toString());
            try(OriginApi api=new OriginApi(unsafe,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
                JsonObject blocked=api.lookup("get_order",args("get_order"));
                require(blocked.get("status").getAsString().equals("UNAVAILABLE") && blocked.get("data").isJsonNull(),"시험 원본 형식 검사: "+mutation);
            }
            System.out.println("PASS api."+mutation);
        }
        Path conflict=origins();JsonObject state=VocIntake.parseObject(Files.readString(conflict));state.getAsJsonObject("payment").addProperty("order_id","ORDER-TEST-OTHER");Files.writeString(conflict,state.toString());
        try(OriginApi api=new OriginApi(conflict,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            JsonObject result=api.lookup("get_payment",args("get_payment"));
            require(result.get("status").getAsString().equals("LINK_CONFLICT") && result.get("data").isJsonNull(),"다른 주문의 결제 원문을 반환하지 않음");
            System.out.println("PASS api.payment-link-conflict");
        }
        Path wrongMerchant=origins();JsonObject merchantState=VocIntake.parseObject(Files.readString(wrongMerchant));merchantState.getAsJsonObject("merchant").addProperty("store_id","STORE-TEST-OTHER");Files.writeString(wrongMerchant,merchantState.toString());
        try(OriginApi api=new OriginApi(wrongMerchant,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            JsonObject result=api.lookup("get_merchant_status",args("get_merchant_status"));
            require(result.get("status").getAsString().equals("FORBIDDEN") && result.get("data").isJsonNull(),"원본 가맹점 연결 검사");
            System.out.println("PASS api.merchant-store-binding");
        }
        for(String missingSource:List.of("payment","merchant")) {
            Path file=origins();JsonObject missingState=VocIntake.parseObject(Files.readString(file));missingState.add(missingSource,JsonNull.INSTANCE);Files.writeString(file,missingState.toString());
            String tool=missingSource.equals("payment")?"get_payment":"get_merchant_status";
            try(OriginApi api=new OriginApi(file,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
                require(api.lookup(tool,args(tool)).get("status").getAsString().equals("NOT_FOUND"),"조회 가능한 원본의 실제 부재 구분");
            }
            System.out.println("PASS api.absent-"+missingSource);
        }
        Path malformed=origins();JsonObject broken=VocIntake.parseObject(Files.readString(malformed));JsonArray invalidIds=new JsonArray();invalidIds.add(true);broken.getAsJsonObject("merchant").add("accepted_orders",invalidIds);Files.writeString(malformed,broken.toString());
        try(OriginApi api=new OriginApi(malformed,new OriginApi.Scope("WORK-TEST","ORDER-TEST-001","STORE-TEST-001"))) {
            JsonObject result=api.lookup("get_merchant_status",args("get_merchant_status"));
            require(result.get("status").getAsString().equals("UNAVAILABLE") && result.get("data").isJsonNull(),"깨진 접수 목록을 미접수로 바꾸지 않음");
            System.out.println("PASS api.malformed-receipt-is-not-nonreceipt");
        }
    }
}
