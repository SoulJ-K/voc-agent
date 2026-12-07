import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.*;

public final class PublicVocServerTest {
    private static final Path TOOL=WorkflowTest.ROOT.resolve("tools/voc-intake"),ASSETS=WorkflowTest.ROOT.resolve("public/voc");
    private PublicVocServerTest() {}
    private static final List<Process> CHILDREN=new ArrayList<>();
    static PublicRuntime.Settings settings(int sessions,int calls) {return new PublicRuntime.Settings(URI.create("http://127.0.0.1:0"),0,sessions,24,calls,calls,40,32,1200,"fixture-model",Path.of("unused-key"),true);}
    private static class Browser {
        final HttpClient client=HttpClient.newHttpClient();String base,cookie="",csrf="";
        Browser(String base){this.base=base;}
        HttpResponse<String> request(String method,String path,JsonObject body,String token,String origin) throws Exception {
            var b=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(8));
            if(!cookie.isEmpty())b.header("Cookie",cookie);
            if(method.equals("POST")){b.header("Content-Type","application/json").header("X-VOC-Token",token).header("Origin",origin);b.POST(HttpRequest.BodyPublishers.ofString(body.toString()));}else b.GET();
            return client.send(b.build(),HttpResponse.BodyHandlers.ofString());
        }
        JsonObject post(String path,JsonObject body,int status) throws Exception {var r=request("POST",path,body,csrf,base);WorkflowTest.require(r.statusCode()==status,path+" status "+r.statusCode());return VocIntake.parseObject(r.body());}
        void open() throws Exception {
            var r=request("GET","/",null,"","");WorkflowTest.require(r.statusCode()==200,"customer entry");cookie=r.headers().firstValue("set-cookie").orElse(cookie).split(";",2)[0];Matcher m=Pattern.compile("nonce=\"([0-9a-f]{64})\"").matcher(r.body());WorkflowTest.require(m.find(),"session-scoped nonce");csrf=m.group(1);
        }
        JsonObject view() throws Exception {var r=request("GET","/api/view",null,"","");WorkflowTest.require(r.statusCode()==200,"scoped view");return VocIntake.parseObject(r.body());}
        String submit() throws Exception {
            String id=UUID.randomUUID().toString(),body="상품 사양 무게는 한 짝 기준인가요?";
            var p=post("/api/resolution-intake-preview",ResolutionWorkflow.json("submission_id",id,"body",body,"context_ref","product:trail-flex:fog-270"),200);
            p=post("/api/resolution-intake-preview",ResolutionWorkflow.json("submission_id",id,"body",body,"revision",p.get("revision").getAsString(),"action","skip"),200);
            var confirm=ResolutionWorkflow.json("submission_id",id,"revision",p.get("revision").getAsString());var first=post("/api/resolution-intake-confirm",confirm,200);
            WorkflowTest.require(first.get("case_identity").equals(post("/api/resolution-intake-confirm",confirm,200).get("case_identity")),"same confirmation remains one inquiry");return first.get("case_identity").getAsString();
        }
    }
    private static JsonObject await(Browser browser,String id) throws Exception {
        for(int i=0;i<160;i++){
            for(JsonElement e:browser.view().getAsJsonArray("cases")){var r=e.getAsJsonObject();if(r.get("case_identity").getAsString().equals(id)&&!Set.of("RECEIVED","INVESTIGATING").contains(r.get("status").getAsString()))return r;}
            Thread.sleep(30);
        }
        throw new IllegalStateException("inquiry did not leave investigation");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==3&&args[0].equals("child")) {
            Path root=Path.of(args[1]);URI endpoint=URI.create(args[2]);var model=ServerAiModel.forTest(endpoint,"fixture-model",()->"fixture-private-key",root,1200,Duration.ofSeconds(4));
            try(var service=new PublicVocServer(settings(2,30),root,TOOL,ASSETS,PublicRuntime.seed(TOOL.resolve("public-seed/seed.json")),(prompt,tenant)->model.adapter(prompt))) {
                WorkLifecycle.persist(root.resolve("child-url-"+ProcessHandle.current().pid()+".json"),ResolutionWorkflow.json("origin",service.origin()));new CountDownLatch(1).await();
            }return;
        }
        var calls=new AtomicInteger();var block=new AtomicBoolean();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(4);
        var api=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);api.setExecutor(pool);api.createContext("/v1/responses",x->{
            try {
                calls.incrementAndGet();var request=VocIntake.parseObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));String prompt=VocIntake.string(request,"instructions");var input=VocIntake.parseObject(VocIntake.string(request,"input"));
                if(!prompt.equals(CustomerIntake.PROMPT)&&block.compareAndSet(true,false)){entered.countDown();release.await(5,TimeUnit.SECONDS);}
                var result=(prompt.equals(CustomerIntake.PROMPT)?CustomerIntakeTest.synthetic():ResolutionPortalTest.fixed()).model().decide(input);
                var text=ResolutionWorkflow.json("type","output_text","text",result.toString());var content=new JsonArray();content.add(text);var message=ResolutionWorkflow.json("type","message");message.add("content",content);var output=new JsonArray();output.add(message);var response=ResolutionWorkflow.json("status","completed");response.add("output",output);byte[] bytes=response.toString().getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);
            }catch(Exception ignored){/* A deliberately killed child loses its response. */}finally{x.close();}
        });api.start();
        try {
            Path root=WorkflowTest.scratch();URI endpoint=URI.create("http://127.0.0.1:"+api.getAddress().getPort()+"/v1/responses");var model=ServerAiModel.forTest(endpoint,"fixture-model",()->"fixture-private-key",root,1200,Duration.ofSeconds(4));var seed=PublicRuntime.seed(TOOL.resolve("public-seed/seed.json"));
            String cookie,csrf,id;int beforeRestart;
            try(var service=new PublicVocServer(settings(2,30),root,TOOL,ASSETS,seed,(prompt,tenant)->model.adapter(prompt))) {
                var a=new Browser(service.origin());a.open();var b=new Browser(service.origin());b.open();WorkflowTest.require(!a.cookie.equals(b.cookie)&&!a.csrf.equals(b.csrf),"independent persistent sessions and CSRF");
                WorkflowTest.require(a.request("GET","/showcase/",null,"","").body().contains("고객 문의 화면"),"same-origin public entrance");
                for(String route:List.of("/api/resolution-sf-list","/api/resolution-sf-import","/api/resolution-public-reply","/api/resolution-lifecycle","/api/resolution-engine-open"))a.post(route,new JsonObject(),404);
                WorkflowTest.require(a.request("GET","/api/console",null,"","").statusCode()==404,"staff console denied");
                WorkflowTest.require(b.request("POST","/api/resolution-submit",new JsonObject(),a.csrf,b.base).statusCode()==403,"other session nonce denied");
                WorkflowTest.require(a.request("POST","/api/resolution-submit",new JsonObject(),a.csrf,"https://untrusted.invalid").statusCode()==403,"foreign Origin denied");
                WorkflowTest.require(a.request("POST","/api/resolution-submit",ResolutionWorkflow.json("body","x".repeat(20000)),a.csrf,a.base).statusCode()==403,"large body is rejected before model use");
                var third=new Browser(service.origin());WorkflowTest.require(third.request("GET","/",null,"","").statusCode()==403,"finite active session cap");
                boolean denied=false;try{new PublicVocServer(settings(2,30),root,TOOL,ASSETS,seed,(prompt,tenant)->model.adapter(prompt));}catch(Exception expected){denied=true;}WorkflowTest.require(denied,"one process owns a public workspace");
                id=a.submit();var answer=await(a,id);WorkflowTest.require(answer.get("status").getAsString().equals("PRODUCT_ANSWERED")&&answer.get("customer_progress").getAsString().contains("답변 등록"),"investigation completes but auto-publishing stays disabled");WorkflowTest.require(!answer.has("product_answers")&&!answer.has("owner")&&!answer.has("model_history"),"public projection hides unpublished investigation and staff data");
                WorkflowTest.require(b.view().getAsJsonArray("cases").isEmpty(),"another visitor sees no case");b.post("/api/resolution-answer",ResolutionWorkflow.json("case_identity",id,"answer","not mine"),403);
                cookie=a.cookie;csrf=a.csrf;beforeRestart=calls.get();
            }
            try(var service=new PublicVocServer(settings(2,30),root,TOOL,ASSETS,seed,(prompt,tenant)->model.adapter(prompt))) {
                var a=new Browser(service.origin());a.cookie=cookie;a.open();WorkflowTest.require(a.csrf.equals(csrf)&&a.view().getAsJsonArray("cases").size()==1,"restart preserves cookie, nonce and inquiry");WorkflowTest.require(calls.get()==beforeRestart,"reading completed inquiry does not repeat AI");
            }
            Path limits=WorkflowTest.scratch();for(int i=0;i<2;i++)PublicRuntime.reserve(limits,"a",settings(2,2),true);boolean denied=false;try{PublicRuntime.reserve(limits,"b",settings(2,2),true);}catch(IllegalArgumentException expected){denied=true;}WorkflowTest.require(denied,"global budget shared across visitors");
            var individual=new PublicRuntime.Settings(URI.create("http://127.0.0.1:0"),0,2,24,10,1,2,32,1200,"fixture-model",Path.of("unused"),true);Path per=WorkflowTest.scratch();PublicRuntime.reserve(per,"a",individual,true);denied=false;try{PublicRuntime.reserve(per,"a",individual,true);}catch(IllegalArgumentException expected){denied=true;}WorkflowTest.require(denied,"per-visitor model limit");PublicRuntime.reserve(per,"b",individual,true);
            Path occupied=ResolutionPortalTest.fixture();String original=Files.readString(occupied.resolve("systems/orders.json"));denied=false;try{new PublicVocServer(settings(2,30),occupied,TOOL,ASSETS,seed,(prompt,tenant)->model.adapter(prompt));}catch(Exception expected){denied=true;}WorkflowTest.require(denied&&Files.notExists(occupied.resolve(".public-instance.lock"))&&Files.readString(occupied.resolve("systems/orders.json")).equals(original),"existing project/test data cannot become public runtime");
            proxyChecks(seed,model);
            Path childRoot=WorkflowTest.scratch();block.set(true);Process child=startChild(childRoot,endpoint);Browser a=childBrowser(childRoot,child);a.open();String pending=a.submit();WorkflowTest.require(entered.await(4,TimeUnit.SECONDS),"child reached model before forced termination");String oldCookie=a.cookie;child.destroyForcibly();WorkflowTest.require(child.waitFor(5,TimeUnit.SECONDS),"child terminated");release.countDown();
            Process restored=startChild(childRoot,endpoint);
            try {Browser again=childBrowser(childRoot,restored);again.cookie=oldCookie;again.open();WorkflowTest.require(await(again,pending).get("status").getAsString().equals("PRODUCT_ANSWERED"),"OS restart resumes the same inquiry");WorkflowTest.require(again.view().getAsJsonArray("cases").size()==1,"restart creates no duplicate inquiry");}
            finally{restored.destroyForcibly();restored.waitFor(5,TimeUnit.SECONDS);}
            System.out.println("PASS public runtime: scoped sessions, CSRF/Origin, forbidden staff/CRM routes, no auto reply, durable quota, restart and forced-kill recovery; real AI/Salesforce=0");
        }finally{release.countDown();for(Process child:CHILDREN)if(child.isAlive()){child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS);}api.stop(0);pool.shutdownNow();}
    }
    private static String raw(int port,String headers) throws Exception {
        try(var socket=new java.net.Socket("127.0.0.1",port)) {socket.setSoTimeout(4000);socket.getOutputStream().write(("GET / HTTP/1.1\r\n"+headers+"Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));return new String(socket.getInputStream().readAllBytes(),StandardCharsets.UTF_8);}
    }
    private static void proxyChecks(JsonObject seed,ServerAiModel model) throws Exception {
        int port;try(var reservation=new java.net.ServerSocket(0)){port=reservation.getLocalPort();}
        var production=new PublicRuntime.Settings(URI.create("https://voc.ohwhatif.fun"),port,2,24,10,5,10,32,1200,"fixture-model",Path.of("unused"),false);
        try(var service=new PublicVocServer(production,WorkflowTest.scratch(),TOOL,ASSETS,seed,(prompt,tenant)->model.adapter(prompt))) {
            WorkflowTest.require(service.origin().equals("https://voc.ohwhatif.fun"),"configured public origin");
            String correct="Host: voc.ohwhatif.fun\r\nX-Forwarded-Proto: https\r\nX-Forwarded-Host: voc.ohwhatif.fun\r\n";
            String page=raw(port,correct);WorkflowTest.require(page.startsWith("HTTP/1.1 200")&&page.contains("__Host-voc_session=")&&page.contains("; Secure")&&page.contains("HttpOnly"),"trusted HTTPS proxy and protected cookie");
            WorkflowTest.require(raw(port,"Host: voc.ohwhatif.fun\r\n").startsWith("HTTP/1.1 403"),"missing proxy headers denied");
            WorkflowTest.require(raw(port,correct.replace("https","http")).startsWith("HTTP/1.1 403"),"forwarded plaintext denied");
            WorkflowTest.require(raw(port,correct.replace("Host: voc.ohwhatif.fun","Host: other.invalid")).startsWith("HTTP/1.1 403"),"wrong Host denied");
        }
    }
    private static Process startChild(Path root,URI endpoint) throws Exception {
        var command=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Xmx192m","-XX:MaxMetaspaceSize=96m","-Dvoc.root="+WorkflowTest.ROOT,"-cp",System.getProperty("java.class.path"),"PublicVocServerTest","child",root.toString(),endpoint.toString());Process child=new ProcessBuilder(command).redirectError(root.resolveSibling(root.getFileName()+"-child.err").toFile()).redirectOutput(root.resolveSibling(root.getFileName()+"-child.out").toFile()).start();CHILDREN.add(child);return child;
    }
    private static Browser childBrowser(Path root,Process child) throws Exception {
        Path file=root.resolve("child-url-"+child.pid()+".json");for(int i=0;i<180;i++){if(Files.exists(file))return new Browser(VocIntake.string(VocInboxRunner.read(file),"origin"));if(!child.isAlive())throw new IllegalStateException("child start failed: "+Files.readString(root.resolveSibling(root.getFileName()+"-child.err")));Thread.sleep(20);}throw new IllegalStateException("child start timeout");
    }
}
