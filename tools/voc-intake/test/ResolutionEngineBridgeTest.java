import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Configured existing engine, real synthetic service reads/writes, no external model or Salesforce. */
public final class ResolutionEngineBridgeTest {
    static JsonObject obj(String... fields){return ResolutionWorkflow.json(fields);}
    static void check(boolean value,String reason){WorkflowTest.require(value,reason);}
    static Path fixture(boolean alreadyVisible) throws Exception {
        Path root=ResolutionPortalTest.fixture();
        var old=VocWorkflowTest.fixture();var config=VocInboxRunner.read(old.config());
        Path origins=root.resolve("engine-origins.json");var original=VocInboxRunner.read(VocWorkflowTest.DATA.resolve("origins.json"));
        if(alreadyVisible) {
            original.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add("ORDER-TEST-001");
            original.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");
        }
        WorkLifecycle.persist(origins,original);config.addProperty("origins",origins.toString());
        config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());
        for(String key:List.of("read_policy","safety_policy","review_policy","screen_review_policy")) {
            Path copy=root.resolve(key+".json");Files.copy(Path.of(config.get(key).getAsString()),copy);config.addProperty(key,copy.toString());
        }
        Path settings=root.resolve("engine-config.json");WorkLifecycle.persist(settings,config);
        var orders=VocInboxRunner.read(root.resolve("systems/orders.json"));var order=orders.getAsJsonArray("records").get(0).getAsJsonObject().deepCopy();
        order.addProperty("id","ORDER-TEST-001");order.addProperty("amount",18000);order.addProperty("currency","KRW");order.addProperty("store_id","STORE-TEST-001");orders.getAsJsonArray("records").add(order);
        WorkLifecycle.persist(root.resolve("systems/orders.json"),orders);
        var routes=new JsonObject();routes.addProperty("synthetic",true);var targets=new JsonArray();
        targets.add(obj("order_id","ORDER-TEST-001","store_id","STORE-TEST-001","workflow_config",settings.toString(),"input_template",old.input().toString()));
        routes.add("targets",targets);WorkLifecycle.persist(root.resolve("engine-routes.json"),routes);return root;
    }
    static JsonObject submit(InquiryPortal customer,Path root) throws Exception {
        var response=ConsoleConnectedTest.request(customer,"POST","/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),
            "body","점포 주문 목록에 주문이 보이지 않고 결제 금액도 맞는지 확인해 주세요.","context_ref","order:ORDER-TEST-001"),200);
        String id=response.get("case_identity").getAsString();JsonObject saved=null;
        for(int n=0;n<400;n++) {
            saved=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
            if(saved.has("engine_binding") && !saved.get("status").getAsString().equals("INVESTIGATING"))return saved;
            Thread.sleep(20);
        }
        throw new AssertionError("new inquiry not connected to existing engine: "+(saved==null?"missing":saved.get("status")));
    }
    static void verifiedFlow() throws Exception {
        Path root=fixture(true),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())) {
            var saved=submit(customer,root);String id=saved.get("id").getAsString();
            check(saved.get("status").getAsString().equals("READY"),"already accepted and visible order reaches answer preparation");
            Path engine=Path.of(saved.getAsJsonObject("engine_binding").get("directory").getAsString());
            var state=VocWorkflow.load(engine);var work=VocInboxRunner.read(Path.of(state.get("work_record").getAsString()));
            check(work.getAsJsonArray("works").size()==2,"order and payment works are linked");
            check(VocWorkflow.show(engine).get("actual_ai_calls").getAsInt()==0,"code rules are not reported as actual AI");
            check(VocInboxRunner.read(VocWorkflow.backend(engine,state).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"already accepted order is never resent");
            var opened=ResolutionOperationsTest.call(order,"/api/resolution-engine-open",obj("case_identity",id),200);
            var detail=java.net.URI.create(opened.get("url").getAsString());
            var http=java.net.http.HttpClient.newHttpClient();
            check(http.send(java.net.http.HttpRequest.newBuilder(detail.resolve("/api/view")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()==200,"same-owner existing detail opens");
            ResolutionOperationsTest.call(customer,"/api/resolution-engine-open",obj("case_identity",id),403);
            var projection=ResolutionOperationsTest.view(order,id);check(projection.getAsJsonObject("engine").get("workflow_id").equals(state.get("workflow_id")),"same inquiry shows same engine work");
            ResolutionOperationsTest.call(order,"/api/resolution-public-reply",obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","점포 주문 접수·표시와 결제 원본 대조를 확인했습니다."),200);
            ResolutionOperationsTest.call(order,"/api/resolution-lifecycle",ResolutionOperationsTest.command(order,id,"RECORD_RESULT","근거와 답변 기록 대조"),200);
            SyntheticOrderService.locked(VocWorkflow.backend(engine,state),(source,file)->{source.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("amount",19000);WorkLifecycle.persist(file,source);return null;});
            ResolutionOperationsTest.call(order,"/api/resolution-lifecycle",ResolutionOperationsTest.command(order,id,"CLOSE_RESOLVED","현재 원본이 달라져 마감 거부 필요"),403);
            HumanResponseFollowupTest.correctPayment(engine,false);
            Path hostPolicy=root.resolve("safety_policy.json");var originalPolicy=VocInboxRunner.read(hostPolicy);var revoked=originalPolicy.deepCopy();revoked.addProperty("version","revoked-host-policy");WorkLifecycle.persist(hostPolicy,revoked);
            ResolutionOperationsTest.call(order,"/api/resolution-engine-open",obj("case_identity",id),403);
            ResolutionOperationsTest.call(order,"/api/resolution-lifecycle",ResolutionOperationsTest.command(order,id,"CLOSE_RESOLVED","호스트 권한 변경은 현재 연결을 보류해야 합니다."),403);
            WorkLifecycle.persist(hostPolicy,originalPolicy);
            ResolutionOperationsTest.call(order,"/api/resolution-lifecycle",ResolutionOperationsTest.command(order,id,"CLOSE_RESOLVED","네 확인 결과를 대조했습니다."),200);
            check(http.send(java.net.http.HttpRequest.newBuilder(detail.resolve("/api/view")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()==403,"old detail is denied after parent closeout");
            check(ResolutionOperationsTest.view(customer,id).get("case_state").getAsString().equals("CLOSED_RESOLVED"),"same customer inquiry has explicit local closeout");
        }
        System.out.println("PASS configured engine: new intake, two department works, no duplicate send, answer and local closeout");
    }
    static void paymentResponse() throws Exception {
        Path root=fixture(true),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var origin=VocInboxRunner.read(root.resolve("engine-origins.json"));origin.getAsJsonObject("payment").addProperty("amount",19000);WorkLifecycle.persist(root.resolve("engine-origins.json"),origin);
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var payment=InquiryPortal.forResolution(root,"payment",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())) {
            var saved=submit(customer,root);String id=saved.get("id").getAsString();Path engine=ResolutionEngineBridge.checked(root,saved);
            check(saved.get("status").getAsString().equals("WAITING_TEAM"),"payment mismatch cannot become whole-case complete");
            var opened=ResolutionOperationsTest.call(payment,"/api/resolution-engine-open",obj("case_identity",id),200);
            var url=java.net.URI.create(opened.get("url").getAsString());var http=java.net.http.HttpClient.newHttpClient();
            var request=VocWorkflow.show(engine).getAsJsonObject("review_request");
            var page=http.send(java.net.http.HttpRequest.newBuilder(url).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).body();
            var matcher=java.util.regex.Pattern.compile("csrf-token[^a-zA-Z0-9]+content[^a-zA-Z0-9]+([a-f0-9]{32})").matcher(page);
            check(matcher.find(),"old detail exposes its current CSRF token");String token=matcher.group(1);
            var accept=obj("request_id",request.get("request_id").getAsString(),"work_id",request.get("work_id").getAsString());accept.add("request_version",request.get("version"));
            post(http,url,token,"/api/accept",accept);
            HumanResponseFollowupTest.correctPayment(engine,false);
            var reply=HumanReviewTest.reply(request,"connected-payment-report","AMOUNT_REVIEW","CORRECTION_REPORTED");
            post(http,url,token,"/api/reply",reply);post(http,url,token,"/api/reply",reply);
            var projected=ResolutionOperationsTest.view(order,id);
            check(projected.get("status").getAsString().equals("READY"),"typed old-screen response automatically synchronizes same new inquiry");
            check(VocInboxRunner.read(VocWorkflow.backend(engine,VocWorkflow.load(engine)).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"already accepted order not sent after payment report");
        }
        System.out.println("PASS payment detail HTTP response: current source verification, same inquiry sync, duplicate reply no replay");
    }
    static void post(java.net.http.HttpClient http,java.net.URI url,String token,String path,JsonObject body)throws Exception {
        var response=http.send(java.net.http.HttpRequest.newBuilder(url.resolve(path)).header("Origin",url.toString()).header("X-VOC-Token",token).header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(body.toString())).build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        check(response.statusCode()==200,"old detail response "+path+": "+response.body());
    }
    static void headlessRecovery() throws Exception {
        Path root=fixture(true),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");String id;
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())){id=submit(customer,root).get("id").getAsString();}
        Path file=root.resolve("cases/"+id+".json");var row=VocInboxRunner.read(file);row.addProperty("status","INVESTIGATING");WorkLifecycle.persist(file,row);
        var cmd=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Dvoc.tool.home="+tool,"-cp",System.getProperty("java.class.path"),"ResolutionService","--root",root.toString());
        var process=new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(root.resolve("service-output.txt").toFile()).start();
        try {
            for(int n=0;n<400;n++){if(VocInboxRunner.read(file).get("status").getAsString().equals("READY"))break;Thread.sleep(20);}
            check(VocInboxRunner.read(file).get("status").getAsString().equals("READY"),"standalone process recovers with all HTTP portals closed");
            check(process.isAlive(),"recovery worker continues without UI process");
        }finally{process.destroy();if(!process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS))process.destroyForcibly();}
        System.out.println("PASS independent headless process: same inquiry resumes with all UI portals closed; code-only/no Salesforce");
    }
    public static void main(String[] args)throws Exception {verifiedFlow();paymentResponse();headlessRecovery();}
}
