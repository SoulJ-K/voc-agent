import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** A loopback-only host-selected fictional operator; no real employee authentication claim. */
final class TimesaleDemoApp implements AutoCloseable {
    private final TimesaleDemoService service;
    private final TimesalePresentation presentation;
    private final Path ui;
    private final HttpServer server;
    private final ExecutorService workers=Executors.newFixedThreadPool(4);
    private String workspaceOrigin;
    private boolean authenticatedWorkspaceOnly;
    @FunctionalInterface interface Replay {JsonObject open(JsonObject request)throws Exception;}
    @FunctionalInterface interface Preparation {JsonObject view()throws Exception;}
    private Replay replay;
    private Preparation preparation;
    final String token=UUID.randomUUID().toString().replace("-","");
    private final String prepareToken=UUID.randomUUID().toString().replace("-","");
    TimesaleDemoApp(TimesaleDemoService service,Path ui) throws Exception {
        this(service,ui,null);
    }
    TimesaleDemoApp(TimesaleDemoService service,Path ui,TimesalePresentation presentation) throws Exception {
        this.service=service;this.ui=ui;this.presentation=presentation;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),16);
        server.setExecutor(workers);server.createContext("/",this::handle);server.start();
    }
    String origin(){return "http://127.0.0.1:"+server.getAddress().getPort();}
    synchronized void bindWorkspace(String origin){
        VocIntake.require((workspaceOrigin==null||workspaceOrigin.equals(origin))&&origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}"),"하나의 로컬 운영실에만 관제를 연결합니다.");workspaceOrigin=origin;
    }
    synchronized void bindAuthenticatedWorkspace(String origin){bindWorkspace(origin);authenticatedWorkspaceOnly=true;}
    boolean matchesRunQuery(String query)throws Exception{return query!=null&&query.equals("run_id="+workspaceView().get("run_id").getAsString());}
    boolean matchesEmbeddedQuery(String query)throws Exception{return query!=null&&query.equals("embedded=1&run_id="+workspaceView().get("run_id").getAsString());}
    void enableReplay(Replay host){enableReplay(host,null);}
    void enableReplay(Replay host,Preparation stage){VocIntake.require(replay==null,"재연 호스트는 한 번만 연결합니다.");replay=Objects.requireNonNull(host);preparation=stage;}
    static boolean workspaceRoute(String path){return path.equals("/timesale")||path.equals("/timesale.js")||path.equals("/timesale.css")||path.equals("/api/timesale")||path.startsWith("/api/timesale/");}
    JsonObject workspaceView()throws Exception {
        var source=service.view();int confirmed=0;for(var raw:source.getAsJsonArray("inquiries"))if(new JsonPrimitive(true).equals(raw.getAsJsonObject().get("matched")))confirmed++;
        String run=source.get("run_id").getAsString();var value=ResolutionWorkflow.json("run_id",run,"embedded_url","/timesale?embedded=1&run_id="+run+"#issue-panel");
        boolean held=Boolean.getBoolean("voc.timesale.presentation-hold");
        value.addProperty("presentation_held",held);
        value.addProperty("enabled",true);value.addProperty("auto_start_enabled",!held&&presentation!=null&&replay==null);value.addProperty("received_count",source.getAsJsonArray("inquiries").size());value.addProperty("confirmed_count",confirmed);
        var issue=source.get("issue");value.addProperty("urgent",issue.isJsonObject()&&new JsonPrimitive(true).equals(issue.getAsJsonObject().getAsJsonObject("notification").get("sent")));
        if(source.has("source_mode"))value.add("source_mode",source.get("source_mode").deepCopy());
        if(preparation!=null){var stage=preparation.view();value.addProperty("staged_preparation_enabled",true);value.add("preparation_ready",stage.get("preparation_ready").deepCopy());value.add("preparation_run_id",stage.get("preparation_run_id").deepCopy());}
        value.addProperty("can_manage",true);value.addProperty("can_prepare",!held&&presentation!=null);value.addProperty("replay_enabled",!held&&replay!=null);value.addProperty("phase",presentation==null?"MANUAL":presentation.view().get("state").getAsString());return value;
    }
    JsonObject workspaceView(boolean canManage)throws Exception {var value=workspaceView();value.addProperty("can_manage",canManage);return value;}
    String presentationToken(){return prepareToken;}
    private JsonObject presentationView(JsonObject source,boolean canManage)throws Exception {
        var value=new JsonObject();value.add("run_id",source.get("run_id").deepCopy());
        value.addProperty("request_token",source.has("presentation_request_token")?source.get("presentation_request_token").getAsString():prepareToken);
        value.add("presentation",source.get("presentation").deepCopy());
        var workspace=source.has("workspace")?source.getAsJsonObject("workspace").deepCopy():workspaceView();workspace.addProperty("can_manage",canManage);value.add("workspace",workspace);
        if(source.has("replayed"))value.add("replayed",source.get("replayed").deepCopy());return value;
    }
    void handleWorkspace(HttpExchange x)throws java.io.IOException {handleWorkspace(x,true);}
    void handleWorkspace(HttpExchange x,boolean canManage)throws java.io.IOException {handle(x,Objects.requireNonNull(workspaceOrigin),canManage);}
    private void send(HttpExchange x,int status,String type,String value) throws java.io.IOException {
        var h=x.getResponseHeaders();h.set("Content-Type",type+"; charset=utf-8");h.set("Cache-Control","no-store");
        h.set("X-Content-Type-Options","nosniff");h.set("Referrer-Policy","no-referrer");
        boolean embedded=workspaceOrigin!=null&&URI.create(workspaceOrigin).getAuthority().equals(x.getRequestHeaders().getFirst("Host"));
        h.set("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; frame-ancestors "+(embedded?"'self'":"'none'")+"; base-uri 'none'; form-action 'none'");
        var data=value.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(status,data.length);x.getResponseBody().write(data);
    }
    JsonObject view() throws Exception {var value=service.view();value.addProperty("request_token",token);value.add("presentation",presentation==null?TimesalePresentation.disabled():presentation.view());return value;}
    private void handle(HttpExchange x) throws java.io.IOException {
        if(authenticatedWorkspaceOnly){try{send(x,403,"text/plain","직원 운영실에서 로그인해 주세요.");}finally{x.close();}return;}
        handle(x,origin(),true);
    }
    private void handle(HttpExchange x,String expectedOrigin,boolean canManage) throws java.io.IOException {
        try {
            if(!URI.create(expectedOrigin).getAuthority().equals(x.getRequestHeaders().getFirst("Host"))){send(x,403,"text/plain","로컬 시험 주소에서 접속해 주세요.");return;}
            String route=x.getRequestURI().getPath(), method=x.getRequestMethod();
            if(method.equals("GET")) {
                if(route.equals("/api/timesale/presentation/state")){send(x,200,"application/json",presentationView(view(),canManage).toString());return;}
                if(route.equals("/api/timesale")){send(x,200,"application/json",view().toString());return;}
                String asset=switch(route){case "/","/timesale"->"timesale.html";case "/presentation"->presentation==null?null:"timesale.html";case "/timesale.css"->"timesale.css";case "/timesale.js"->"timesale.js";default->null;};
                if(asset!=null){String content=Files.readString(ui.resolve(asset)).replace("@@TOKEN@@",token);if(asset.endsWith("html")&&expectedOrigin.equals(workspaceOrigin))content=content.replace("<body>","<body class=\"embedded-workspace\">");send(x,200,asset.endsWith("css")?"text/css":asset.endsWith("js")?"text/javascript":"text/html",content);return;}
                send(x,404,"text/plain","화면을 찾을 수 없습니다.");return;
            }
            if(!method.equals("POST")){send(x,405,"text/plain","허용되지 않은 요청입니다.");return;}
            if(!expectedOrigin.equals(x.getRequestHeaders().getFirst("Origin")) || !(canManage&&token.equals(x.getRequestHeaders().getFirst("X-VOC-Token"))||route.equals("/api/timesale/presentation/open")&&prepareToken.equals(x.getRequestHeaders().getFirst("X-VOC-Token")))){send(x,403,"text/plain","현재 로컬 가상 담당자의 요청인지 확인해 주세요.");return;}
            if(Boolean.getBoolean("voc.timesale.presentation-hold")){send(x,423,"application/json",ResolutionWorkflow.json("error","문의 유입 검증을 대기 중입니다. 기존 문의는 계속 확인할 수 있습니다.").toString());return;}
            if(!Objects.toString(x.getRequestHeaders().getFirst("Content-Type"),"").startsWith("application/json")){send(x,415,"text/plain","JSON 요청이 필요합니다.");return;}
            byte[] input=x.getRequestBody().readNBytes(16385);if(input.length>16384){send(x,413,"text/plain","요청 크기를 줄여 주세요.");return;}
            var body=VocIntake.parseObject(new String(input,StandardCharsets.UTF_8));
            switch(route) {
                case "/api/timesale/presentation/open"->{if(replay!=null){var result=replay.open(body);send(x,200,"application/json",presentationView(result,canManage).toString());return;}VocIntake.fields(body);VocIntake.require(presentation!=null,"발표 자동 시작 모드가 켜져 있지 않습니다.");presentation.open();}
                case "/api/timesale/start"->{VocIntake.fields(body,"interval_ms");service.start(integer(body,"interval_ms"));}
                case "/api/timesale/retry-ai"->{VocIntake.fields(body);service.retryAi();}
                case "/api/timesale/pause"->{VocIntake.fields(body);service.pause();}
                case "/api/timesale/rule-preview"->{service.rulePreview(body);}
                case "/api/timesale/approve"->{if(body.has("review_fingerprint")){VocIntake.fields(body,"expected_version","review_fingerprint");service.approve(integer(body,"expected_version"),VocIntake.string(body,"review_fingerprint"));}else{VocIntake.fields(body,"expected_version");service.approve(integer(body,"expected_version"));}}
                case "/api/timesale/apply"->{VocIntake.fields(body);service.apply();}
                case "/api/timesale/followup"->{VocIntake.fields(body);service.followup();}
                case "/api/timesale/revise"->{VocIntake.fields(body,"expected_version","discount_percent");service.revise(integer(body,"expected_version"),integer(body,"discount_percent"));}
                case "/api/timesale/bulk-preview"->{VocIntake.fields(body,"opening","closing");service.bulkPreview(VocIntake.string(body,"opening"),VocIntake.string(body,"closing"));}
                case "/api/timesale/bulk-publish"->{VocIntake.fields(body,"batch_id","preview_fingerprint");service.bulkPublish(VocIntake.string(body,"batch_id"),VocIntake.string(body,"preview_fingerprint"));}
                case "/api/timesale/bulk-retry"->{VocIntake.fields(body,"batch_id","preview_fingerprint");service.bulkRetry(VocIntake.string(body,"batch_id"),VocIntake.string(body,"preview_fingerprint"));}
                case "/api/timesale/public-reply"->{
                    VocIntake.fields(body,"case_identity","id","body");var receipt=service.publicReply(body);
                    var result=view();result.add("public_reply_receipt",receipt);send(x,200,"application/json",result.toString());return;
                }
                case "/api/timesale/submit"->{VocIntake.fields(body,"body","product_id");service.submit(VocIntake.string(body,"body"),VocIntake.string(body,"product_id"),"TS-WINTER",UUID.randomUUID().toString());}
                default->{send(x,404,"text/plain","요청 경로를 찾을 수 없습니다.");return;}
            }
            send(x,200,"application/json",view().toString());
        } catch(IllegalArgumentException invalid){send(x,409,"application/json",ResolutionWorkflow.json("error",Objects.toString(invalid.getMessage(),"요청을 확인해 주세요.")).toString());}
        catch(Exception unavailable){send(x,500,"application/json",ResolutionWorkflow.json("error","저장 또는 처리 결과를 확인하지 못했습니다. 자동 재시도하지 말고 기록을 확인해 주세요.").toString());}
        finally{x.close();}
    }
    private static int integer(JsonObject o,String key){
        var e=o.get(key);VocIntake.require(e!=null&&e.isJsonPrimitive()&&e.getAsJsonPrimitive().isNumber(),"정수 설정값 필요");
        try{return new java.math.BigDecimal(e.getAsString()).intValueExact();}catch(ArithmeticException|NumberFormatException invalid){throw new IllegalArgumentException("정수 설정값 필요");}
    }
    @Override public void close(){server.stop(0);workers.shutdownNow();if(presentation!=null)presentation.close();}
}
