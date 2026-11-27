import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

/** Real loopback HTTP -> existing InquiryServer -> ScreenReview, synthetic data only. */
public final class InquiryPortalTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static final HttpClient CLIENT=HttpClient.newHttpClient();
    static Object portal(Path registry,String reviewer) throws Exception {
        try {return Class.forName("InquiryPortal").getDeclaredConstructor(Path.class,String.class,Path.class).newInstance(registry,reviewer,VocWorkflowTest.TOOL);}
        catch(ClassNotFoundException missing) {throw new AssertionError("목록 선택에서 기존 상세 서버로 들어가는 입구가 없습니다",missing);}
    }
    static String origin(Object server) throws Exception {return (String)server.getClass().getDeclaredMethod("origin").invoke(server);}
    static HttpResponse<String> request(String base,String method,String path,JsonObject body,String token,String origin) throws Exception {
        var b=HttpRequest.newBuilder(URI.create(base+path));if(token!=null)b.header("X-VOC-Token",token);if(origin!=null)b.header("Origin",origin);
        if(method.equals("GET"))b.GET();else b.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(body==null?"{}":body.toString()));
        return CLIENT.send(b.build(),HttpResponse.BodyHandlers.ofString());
    }
    static String token(HttpResponse<String> response) {String csp=response.headers().firstValue("Content-Security-Policy").orElseThrow();return csp.split("script-src 'nonce-",2)[1].split("'",2)[0];}
    static JsonObject json(HttpResponse<String> response) {return VocIntake.parseObject(response.body());}
    static JsonObject payload(String key,String value) {JsonObject o=new JsonObject();o.addProperty(key,value);return o;}
    static HttpResponse<String> metadata(String base,String method,String path,String site,String mode,String dest,String origin,String csrf,JsonObject body) throws Exception {
        var b=HttpRequest.newBuilder(URI.create(base+path));if(site!=null)b.header("Sec-Fetch-Site",site);if(mode!=null)b.header("Sec-Fetch-Mode",mode);if(dest!=null)b.header("Sec-Fetch-Dest",dest);if(origin!=null)b.header("Origin",origin);if(csrf!=null)b.header("X-VOC-Token",csrf);
        if(method.equals("GET"))b.GET();else b.header("Content-Type","application/json").method(method,HttpRequest.BodyPublishers.ofString(body==null?"{}":body.toString()));return CLIENT.send(b.build(),HttpResponse.BodyHandlers.ofString());
    }
    static void navigationSecurity(String detail,String csrf,Path fixture,JsonObject question) throws Exception {
        Map<String,String> before=InquiryCatalogTest.hashes(fixture);
        ok(metadata(detail,"GET","/","same-site","navigate","document",null,null,null).statusCode()==200,"문서 이동은 Sec-Fetch-User가 없어도 허용");
        for(String path:List.of("/","/api/view")) ok(metadata(detail,"GET",path,"cross-site","navigate","document",null,null,null).statusCode()==403,"cross-site 문서/API 거부: "+path);
        for(String path:List.of("/api/view","/?case_identity=500000000000001")) ok(metadata(detail,"GET",path,"same-site","navigate","document",null,null,null).statusCode()==403,"same-site API/Query 거부: "+path);
        for(String mode:List.of("cors","no-cors","same-origin")) ok(metadata(detail,"GET","/","same-site",mode,"document",null,null,null).statusCode()==403,"navigate 아닌 same-site 거부");
        for(String dest:List.of("empty","iframe","script")) ok(metadata(detail,"GET","/","same-site","navigate",dest,null,null,null).statusCode()==403,"document 아닌 same-site 거부");
        ok(metadata(detail,"GET","/","same-site",null,null,null,null,null).statusCode()==403,"메타데이터 없는 same-site 거부");
        ok(metadata(detail,"GET","/","same-site","navigate","document",detail,null,null).statusCode()==403,"Origin 있는 same-site 문서는 예외 아님");
        ok(metadata(detail,"GET","/","same-site","navigate","document","http://attacker.invalid",null,null).statusCode()==403,"잘못된 Origin은 예외 전에 거부");
        for(String site:List.of("same-site","cross-site")) ok(metadata(detail,"POST","/api/reply",site,"navigate","document",detail,csrf,question).statusCode()==403,"문서 헤더를 넣은 API POST도 거부");
        for(String absent:List.of("token","origin","wrong-token")) ok(request(detail,"POST","/api/reply",question,absent.equals("token")?null:absent.equals("wrong-token")?"wrong":csrf,absent.equals("origin")?null:detail).statusCode()==403,"상세 CSRF/Origin 경계 유지: "+absent);
        URI uri=URI.create(detail);try(var socket=new Socket("127.0.0.1",uri.getPort())) {
            socket.setSoTimeout(5000);String wire="GET / HTTP/1.1\r\nHost: attacker.invalid:"+uri.getPort()+"\r\nSec-Fetch-Site: same-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nConnection: close\r\n\r\n";socket.getOutputStream().write(wire.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().flush();String response=new String(socket.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);ok(response.startsWith("HTTP/1.1 403"),"문서 이동 예외도 잘못된 Host 거부");
        }
        ok(before.equals(InquiryCatalogTest.hashes(fixture)),"허용 문서 GET/거부 matrix는 모든 업무 파일 무변경");System.out.println("PASS portal.navigation-exact-document-only-host-origin-query-csrf-security-matrix");
    }
    static void clickAndRespond() throws Exception {
        var f=InquiryCatalogTest.waiting();Path registry=InquiryCatalogTest.registry(f);Map<String,String> before=InquiryCatalogTest.hashes(f.dir());
        try(var server=(AutoCloseable)portal(registry,"HUMAN-TEST-001")) {
            String base=origin(server);var home=request(base,"GET","/",null,null,null);ok(home.statusCode()==200 && home.body().contains("문의 작업함"),"작업함 HTML 제공");String csrf=token(home);
            var list=request(base,"GET","/api/view",null,null,null);ok(list.statusCode()==200 && json(list).getAsJsonArray("inquiries").size()==2,"여러 문의 표시");
            request(base,"GET","/api/view",null,null,null);ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"GET은 업무/장부/원본 흔적 무변경");
            ok(request(base,"GET","/api/open",null,null,null).statusCode()!=200,"GET으로 상세 서버 시작 금지");
            JsonObject select=payload("case_identity","500000000000001");ok(request(base,"POST","/api/open",select,null,base).statusCode()==403,"열기 CSRF 필수");
            ok(request(base,"POST","/api/open",select,csrf,"http://attacker.invalid").statusCode()==403,"다른 Origin 차단");
            JsonObject injected=select.deepCopy();injected.addProperty("workflow_dir",f.dir().toString());ok(request(base,"POST","/api/open",injected,csrf,base).statusCode()==403,"브라우저가 경로 지정 금지");
            ok(request(base,"POST","/api/open",payload("case_identity","500000000000001AAB"),csrf,base).statusCode()==403,"틀린 체크섬 ID는 보정하지 않음");
            ok(request(base,"POST","/api/open",payload("case_identity","500000000000099"),csrf,base).statusCode()==403,"장부 밖 문의 금지");
            ok(request(base,"GET","/?workflow_dir=anything",null,null,null).statusCode()==403,"URL의 경로/실행 옵션 거부");
            var opened=request(base,"POST","/api/open",select,csrf,base);ok(opened.statusCode()==200,"선택 문의의 기존 상세 열기");String detail=VocIntake.string(json(opened),"url");
            ok(detail.matches("http://127\\.0\\.0\\.1:[0-9]+") && VocIntake.string(json(request(base,"POST","/api/open",select,csrf,base)),"url").equals(detail),"서버 생성 URL만 반환/중복 열기는 기존 서버 재사용");
            var navigation=CLIENT.send(HttpRequest.newBuilder(URI.create(detail)).header("Sec-Fetch-Site","same-site").header("Sec-Fetch-Mode","navigate").header("Sec-Fetch-Dest","document").header("Sec-Fetch-User","?1").GET().build(),HttpResponse.BodyHandlers.ofString());
            ok(navigation.statusCode()==200,"실제 목록 버튼의 포트 간 같은사이트 문서 이동도 기존 상세에 도달해야 함: "+navigation.body());
            var detailHome=request(detail,"GET","/",null,null,null);String detailToken=token(detailHome);JsonObject displayed=json(request(detail,"GET","/api/view",null,null,null));
            ok(displayed.getAsJsonObject("inquiry").get("source_record_id").getAsString().equals("500000000000001") && displayed.getAsJsonObject("actions").get("question").getAsBoolean(),"기존 원문/사람응답 버튼 연결");
            ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"열기/상세 GET도 업무 파일 무변경");
            Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");JsonObject q=ScreenReviewTest.reply(flow,"portal-question-001","QUESTION");navigationSecurity(detail,detailToken,f.dir(),q);JsonObject stateBefore=VocWorkflow.load(flow);String backendBefore=VocWorkflow.digest(WorkflowTest.orderBackend(flow).resolve("service.json"));
            var receipt=request(detail,"POST","/api/reply",q,detailToken,detail);ok(receipt.statusCode()==200 && json(receipt).getAsJsonObject("view").has("explanation"),"기존 질문 처리기 응답 연결");
            String hash=VocWorkflow.digest(flow.resolve("screen-review.json"));ok(request(detail,"POST","/api/reply",q,detailToken,detail).statusCode()==200 && hash.equals(VocWorkflow.digest(flow.resolve("screen-review.json"))),"같은 응답 재제출은 기존 중복 경계 적용");
            JsonObject human=json(request(detail,"GET","/api/view",null,null,null)).getAsJsonObject("summary").getAsJsonObject("human_request"),accept=new JsonObject();accept.add("request_id",human.get("request_id"));accept.add("request_version",human.get("version"));accept.add("work_id",human.get("work_id"));
            ok(request(detail,"POST","/api/accept",accept,detailToken,detail).statusCode()==200 && VocWorkflow.show(flow).getAsJsonObject("human_request").get("acceptance_status").getAsString().equals("ACCEPTED"),"기존 검토 인수 경로 그대로 사용");
            JsonObject stateAfter=VocWorkflow.load(flow);for(String key:List.of("workflow_id","inquiry_id","work_id","action_id","ai_calls")) ok(stateBefore.get(key).equals(stateAfter.get(key)),"질문·중복·인수에서 기존 엔진 식별/AI 횟수 보존: "+key);ok(backendBefore.equals(VocWorkflow.digest(WorkflowTest.orderBackend(flow).resolve("service.json"))),"질문·인수·중복에서 주문 상태/접수 무변경");
            JsonObject related=json(request(base,"POST","/api/related",payload("order_id","ORDER-TEST-001"),csrf,base));ok(related.getAsJsonArray("inquiries").size()==2 && !related.get("current_external_verified").getAsBoolean(),"B의 정확 주문 조회를 허용 행에 연결");
            ok(request(base,"POST","/api/related",payload("url","file:///etc/passwd"),csrf,base).statusCode()==403,"관련조회에 경로/URL 금지");
            JsonObject policy=VocInboxRunner.read(flow.resolve("screen-review-policy.json"));policy.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(flow.resolve("screen-review-policy.json"),policy);
            ok(request(base,"POST","/api/open",select,csrf,base).statusCode()==403 && json(request(base,"GET","/api/view",null,null,null)).getAsJsonArray("inquiries").size()==1 && request(detail,"GET","/api/view",null,null,null).statusCode()==403,"재열기/목록/상세도 현재 읽기 권한 재확인");
            System.out.println("PASS portal.http-list-select-existing-detail-question-accept-dedup-get-no-writes");System.out.println("PASS portal.http-csrf-origin-path-scope-related-current-permission");
        }
    }
    static void readonly() throws Exception {
        var f=InquiryCatalogTest.waiting();try(var server=(AutoCloseable)portal(InquiryCatalogTest.registry(f),null)) {
            String base=origin(server),csrf=token(request(base,"GET","/",null,null,null));String detail=VocIntake.string(json(request(base,"POST","/api/open",payload("case_identity","500000000000001"),csrf,base)),"url");
            String dt=token(request(detail,"GET","/",null,null,null));JsonObject v=json(request(detail,"GET","/api/view",null,null,null));
            ok(!v.getAsJsonObject("actions").get("question").getAsBoolean() && request(detail,"POST","/api/reply",ScreenReviewTest.reply(SalesforceDiscoveryTest.flow(f,"500000000000001"),"read-only-question","QUESTION"),dt,detail).statusCode()==403,"null reviewer는 기존 상세도 읽기 전용");
            System.out.println("PASS portal.null-reviewer-readonly");
        }
    }
    static void resumesDisplayObservation() throws Exception {
        var f=SalesforceDiscoveryTest.fixture();
        Path config=Path.of(VocIntake.string(f.config().getAsJsonArray("targets").get(0).getAsJsonObject(),"workflow_config"));
        JsonObject engine=VocWorkflow.read(config);
        engine.addProperty("screen_fixture","PENDING");
        WorkLifecycle.persist(config,engine);
        SalesforceDiscoveryTest.run(f,(settings,since)->SalesforceDiscoveryTest.page(f.first()),scope->SalesforceConnectionTest.model());
        Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001"),registry=InquiryCatalogTest.registry(f);
        JsonObject state=VocWorkflow.load(flow);
        ok(VocIntake.string(state,"status").equals("WAITING_EXTERNAL"),"포털에 반영 대기 문의 수신");
        try(var running=new InquiryPortal(registry,null,VocWorkflowTest.TOOL)) {
            running.observePending();
            ok(state.equals(VocWorkflow.load(flow)),"다음 조회 시각 전에 포털이 조회하지 않음");
        }
        state.getAsJsonObject("display_recheck").addProperty("due_at",java.time.Instant.now().minusSeconds(1).toString());
        VocWorkflow.save(flow,state);
        try(var restarted=new InquiryPortal(registry,null,VocWorkflowTest.TOOL)) {
            ok(restarted.server.getAddress().getPort()>0,"포털 재시작");
            long timeout=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
            JsonObject current;
            do {
                current=VocWorkflow.load(flow);
                if(WorkLedger.integer(current.getAsJsonObject("display_recheck"),"attempts")==1 &&
                    "WAITING_EXTERNAL_PROCESSING".equals(VocIntake.string(current,"stage"))) break;
                Thread.sleep(25);
            } while(System.nanoTime()<timeout);
            ok(WorkLedger.integer(current.getAsJsonObject("display_recheck"),"attempts")==1 &&
                "WAITING_EXTERNAL_PROCESSING".equals(VocIntake.string(current,"stage")),"포털 재시작 시 화면을 열지 않아도 같은 문의를 실제 재조회");
            Path stop=Path.of(VocIntake.string(f.config(),"stop_file"));
            Files.createFile(stop);
            current.getAsJsonObject("display_recheck").addProperty("due_at",java.time.Instant.now().minusSeconds(1).toString());
            VocWorkflow.save(flow,current);
            restarted.observePending();
            ok(current.equals(VocWorkflow.load(flow)),"장부 중지 뒤 재조회 금지");
        }
        System.out.println("PASS portal.persisted-display-recheck-on-restart-without-page-get-and-registry-stop");
    }
    static void demo() throws Exception {
        var f=InquiryCatalogTest.waiting();var settings=new SalesforceDiscoveryRunner.Settings(f.settings(),true);var runner=new SalesforceDiscoveryRunner(settings,(s,t)->SalesforceDiscoveryTest.page(),scope->{throw new AssertionError("화면 시연에서 엔진 재실행 금지");});
        JsonObject received=f.first().deepCopy();received.addProperty("Id","500000000000003");received.addProperty("Subject",VocIntake.string(f.config(),"namespace")+": 주문이 접수됐는지 알 수 없어요");received.addProperty("Description","결제 후 주문 접수 안내를 받지 못했습니다. 점포에서 주문을 받았는지 궁금합니다.");runner.store(received);
        JsonObject unknown=received.deepCopy();unknown.addProperty("Id","500000000000004");unknown.addProperty("Subject",VocIntake.string(f.config(),"namespace")+": 주문을 다시 보내면 두 번 접수되나요?");unknown.addProperty("Description","점포에서 주문이 안 보인다고 해서요. 다시 보내기 전에 먼저 접수된 건이 있는지 확인해 주세요.");runner.store(unknown);Path job=InquiryCatalogTest.registry(f).resolve("jobs/500000000000004");VocInboxRunner.create(job.resolve("attempt.json"),VocInboxRunner.read(job.resolve("record.json")));
        try(var server=(AutoCloseable)portal(InquiryCatalogTest.registry(f),"HUMAN-TEST-001")) {JsonObject out=new JsonObject();out.addProperty("url",origin(server));out.addProperty("registry",InquiryCatalogTest.registry(f).toString());System.out.println(out);System.out.flush();new java.util.concurrent.CountDownLatch(1).await();}
    }
    public static void main(String[] args) throws Exception {if(args.length==1 && args[0].equals("demo")) {demo();return;}resumesDisplayObservation();clickAndRespond();readonly();}
}
