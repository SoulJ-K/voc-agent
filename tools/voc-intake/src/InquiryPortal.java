import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** Small loopback entrance to existing single-inquiry screens. No new work/reply engine. */
public final class InquiryPortal implements AutoCloseable {
    private final ScheduledExecutorService displayWorker=Executors.newSingleThreadScheduledExecutor();
    final InquiryCatalog catalog;
    final StaffLogin.Session staffSession=StaffLogin.openingSession();
    final TeamQuestions teams;
    final Path tool;
    private final ResolutionWorkflow resolution;
    private SalesforceAutoIntake autoIntake;
    private TimesaleDemoApp timesaleWorkspace;
    private String loopbackWorkspaceOrigin;
    private Path publicPreviewDirectory;
    private final PublicRuntime.Context publicContext;
    private final ResolutionWorkflow.Actor resolutionActor;
    private final boolean guestPortal;
    private final Set<String> guestSessions=new HashSet<>();
    final String token;
    final HttpServer server;
    final ExecutorService executor=Executors.newFixedThreadPool(4);
    private final Map<String,InquiryServer> opened=new HashMap<>();
    private final Set<InquiryServer> allDetails=new HashSet<>();
    private boolean closed;
    private final Map<String,InquiryReflection> reflections;
    private final VocIntake.Transport reviewTransport;
    InquiryPortal(Path registry,String reviewer,Path toolDirectory) throws Exception {this(registry,reviewer,toolDirectory,null);}
    InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings) throws Exception {this(registry,reviewer,toolDirectory,reflectionSettings,null);}
    /** Explicit fake executable is a trusted Java test seam, never a CLI/browser option. */
    InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf) throws Exception {
        this(registry,reviewer,toolDirectory,reflectionSettings,testSf,InquiryServer.NO_MODEL);
    }
    /** Trusted host seam; synthetic tests inject explicitly, browser cannot select it. */
    InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf,VocIntake.Transport transport) throws Exception {
        this(registry,reviewer,toolDirectory,reflectionSettings,testSf,transport,null);
    }
    static InquiryPortal forTeam(Path registry,String account,Path tool) throws Exception {
        var actor=Objects.requireNonNull(TeamQuestions.ACCOUNTS.get(account));
        return new InquiryPortal(registry,actor.reviewer(),tool,null,null,InquiryServer.NO_MODEL,account);
    }
    static InquiryPortal forResolution(Path directory,String account,Path tool) throws Exception {
        return forResolution(directory,account,tool,null);
    }
    static InquiryPortal forResolution(Path directory,String account,Path tool,ResolutionAgent.Adapter fixedTest) throws Exception {
        return forResolution(directory,account,tool,fixedTest,null);
    }
    static InquiryPortal forResolution(Path directory,String account,Path tool,ResolutionAgent.Adapter fixedTest,ResolutionAgent.Adapter intakeModel) throws Exception {
        return forResolution(directory,account,tool,fixedTest,intakeModel,FashionCaseReader::query);
    }
    /** Explicit host-only reader injection for isolated, network-free integration tests. */
    static InquiryPortal forResolution(Path directory,String account,Path tool,ResolutionAgent.Adapter fixedTest,ResolutionAgent.Adapter intakeModel,ResolutionWorkflow.CaseReader reader) throws Exception {
        var portalConnection=account.startsWith("customer-") || account.equals("guest")
            ? SalesforcePortalIntake.fromHost(directory) : null;
        return forResolution(directory,account,tool,fixedTest,intakeModel,reader,portalConnection);
    }
    static InquiryPortal forResolution(Path directory,String account,Path tool,ResolutionAgent.Adapter fixedTest,ResolutionAgent.Adapter intakeModel,
                                       ResolutionWorkflow.CaseReader reader,SalesforcePortalIntake portalConnection) throws Exception {
        VocIntake.require(!account.startsWith("staff-") || StaffLogin.openingSession()!=null,
            "개인 판단 계정은 직원 로그인으로만 열 수 있습니다");
        var flow=new ResolutionWorkflow(directory,fixedTest,intakeModel,reader,portalConnection);try{ExistingCaseReplies.attach(directory,flow);var portal=new InquiryPortal(null,null,tool,null,null,InquiryServer.NO_MODEL,account,flow);var replies=ExistingCaseReplies.selected(directory);if(replies!=null&&account.startsWith("customer-"))replies.customerOriginIfAbsent(portal.origin());return portal;}catch(Exception failure){flow.close();throw failure;}
    }
    static InquiryPortal forPublic(Path root,Path tool,ResolutionAgent.Adapter model,ResolutionAgent.Adapter intake,PublicRuntime.Context context) throws Exception {
        return new InquiryPortal(null,null,tool,null,null,InquiryServer.NO_MODEL,"customer-verified",ResolutionWorkflow.hosted(root,model,intake),context);
    }
    private InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf,VocIntake.Transport transport,String account) throws Exception {
        this(registry,reviewer,toolDirectory,reflectionSettings,testSf,transport,account,null);
    }
    private static int consolePreviewPort(String account) {
        if ("order".equals(account)) return Integer.getInteger("voc.console.port", 0);
        if (Set.of("customer-verified", "product", "payment", "shipping", "store-operations", "quality").contains(account))
            return Integer.getInteger("voc.console." + account + ".port", 0);
        return 0;
    }

    private InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf,VocIntake.Transport transport,String account,ResolutionWorkflow resolution) throws Exception {
        this(registry,reviewer,toolDirectory,reflectionSettings,testSf,transport,account,resolution,null);
    }
    private InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf,VocIntake.Transport transport,String account,ResolutionWorkflow resolution,PublicRuntime.Context context) throws Exception {
        publicContext=context;token=context==null?UUID.randomUUID().toString().replace("-",""):context.csrf();
        VocIntake.require(context==null||staffSession==null,"공개 고객 서버와 직원 세션을 혼합하지 않습니다");
        reviewTransport=Objects.requireNonNull(transport);
        this.resolution=resolution;
        guestPortal=resolution!=null && "guest".equals(account);
        VocIntake.require(resolution==null || !account.startsWith("guest:"),"익명 세션은 브라우저에서만 발급합니다");
        resolutionActor=resolution==null||guestPortal?null:resolution.actor("crm-auto-intake".equals(account)?"crm-intake":account);
        catalog=resolution==null?new InquiryCatalog(registry,reviewer):null;
        if(catalog!=null) catalog.view();
        tool=toolDirectory.toAbsolutePath().normalize();VocInboxRunner.noLinks(tool);
        teams=account==null || resolution!=null?null:new TeamQuestions(catalog,account);
        reflections=reflectionSettings==null?Map.of():loadReflections(reflectionSettings,testSf);
        if(context!=null || staffSession!=null && staffSession.sharedWorkspace()) {
            server=null;
        } else {
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),resolution!=null ? consolePreviewPort(account) : 0),16);
            server.setExecutor(executor);server.createContext("/",x->{
                var session=staffSession;
                if(session==null) handle(x);else session.dispatch(x,origin(),token,this::handle);
            });server.start();
        }
        if ("crm-auto-intake".equals(account) && resolution != null) {
            autoIntake = resolution.autoIntake(resolutionActor);
            displayWorker.scheduleWithFixedDelay(autoIntake::tick,0,20,TimeUnit.SECONDS);
        }
        // Employee sign-in opens a view. Only the host portal owns the background recheck job.
        if(staffSession==null && catalog!=null) displayWorker.scheduleWithFixedDelay(this::observePending,0,10,TimeUnit.SECONDS);
    }
    void observePending() {
        try {
            catalog.verifyRecheckWindow();
            for(var entry:catalog.snapshot().entries()) {
                if(!new JsonPrimitive("WAITING_EXTERNAL").equals(entry.row().get("status"))) continue;
                try {DisplayRecheck.check(entry.flow(),java.time.Instant.now(),()->{
                    VocIntake.require(!displayWorker.isShutdown(),"작업함이 종료되었습니다");
                    catalog.verifyRecheckWindow();
                });}
                catch(Exception unavailable) {System.err.println("점포 목록 재확인을 진행하지 못했습니다. 해당 문의의 실행 권한과 기록을 확인해 주세요.");}
            }
        } catch(Exception inactive) { /* Revoked/closed registry is never used to start a recheck. */ }
    }
    private Map<String,InquiryReflection> loadReflections(Path file,Path testSf) throws Exception {
        VocIntake.require(catalog.reviewer!=null,"CRM 연결에는 호스트가 고정한 검토자 필요");
        JsonObject settings=VocInboxRunner.read(VocInboxRunner.scratchPath(file));VocIntake.fields(settings,"schema_version","bindings");
        VocIntake.require(WorkLedger.integer(settings,"schema_version")==1,"CRM 연결 설정 버전 오류");
        JsonArray bindings=VocIntake.array(settings,"bindings");VocIntake.require(bindings.size()>0 && bindings.size()<=1000,"CRM 연결 범위 한도");
        Map<String,InquiryReflection> result=new HashMap<>();
        for(JsonElement raw:bindings) {
            JsonObject binding=VocIntake.object(raw);VocIntake.fields(binding,"scope","registry","execution_policy");
            JsonObject s=VocIntake.object(binding.get("scope"));VocIntake.fields(s,"org_id","case_id","approved_synthetic","subject","description","order_id");
            var scope=new SalesforceAdapter.Scope(VocIntake.string(s,"org_id"),VocIntake.string(s,"case_id"),NextAction.bool(s,"approved_synthetic"),VocIntake.string(s,"subject"),VocIntake.string(s,"description"),VocIntake.string(s,"order_id"));
            String identity=SalesforceAdapter.identity(scope.caseId(),"500");VocIntake.require(!result.containsKey(identity),"CRM 연결 문의 중복");
            InquiryCatalog.Entry selected=catalog.select(identity);VocIntake.require(!VocIntake.string(selected.row(),"status").equals("RESULT_UNKNOWN"),"수신 결과불명 문의의 새 CRM 연결 보류");
            Path registry=Path.of(VocIntake.string(binding,"registry")),policyFile=Path.of(VocIntake.string(binding,"execution_policy"));
            VocIntake.require(registry.isAbsolute() && policyFile.isAbsolute() && registry.equals(selected.flow().getParent().getParent()),"수신 장부의 기존 adapter 경로만 연결 가능");
            var policy=SalesforceAdapter.ExecutionPolicy.load(policyFile,scope,registry);
            InquiryReflection bridge=testSf==null?new InquiryReflection(selected.flow(),scope,registry,policy):new InquiryReflection(selected.flow(),scope,registry,policy,SalesforceAdapter.SfReader.forTest(scope,testSf),testSf);
            result.put(identity,bridge);
        }
        return Map.copyOf(result);
    }
    String origin() {if(loopbackWorkspaceOrigin!=null)return loopbackWorkspaceOrigin;return publicContext!=null?publicContext.origin().toString():server==null ? staffSession.hubOrigin() : "http://127.0.0.1:"+server.getAddress().getPort();}
    synchronized void bindCustomerWorkspaceOrigin(String origin) {
        VocIntake.require(publicContext==null&&staffSession==null&&resolutionActor!=null&&resolutionActor.isCustomer()&&loopbackWorkspaceOrigin==null&&origin.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}"),"고객 포털의 고정 로컬 주소만 연결합니다.");loopbackWorkspaceOrigin=origin;
    }
    /** Host registration only. Registered ADMIN sessions may control the shared local campaign. */
    private boolean timesaleAuthority() throws Exception {
        if(publicContext!=null||resolutionActor==null||resolutionActor.isCustomer()||resolutionActor.store()!=null)return false;
        if(staffSession==null)return resolutionActor.team().equals(ResolutionAgent.Team.CATALOG.label);
        var member=CaseStaffAccess.load(resolution.rootDirectory()).get(resolutionActor.key());
        return member!=null&&member.administrator();
    }
    private boolean timesaleObserverAuthority() throws Exception {
        if(publicContext!=null||resolutionActor==null||resolutionActor.isCustomer()||resolutionActor.store()!=null)return false;
        if(staffSession==null)return timesaleAuthority();
        return CaseStaffAccess.load(resolution.rootDirectory()).containsKey(resolutionActor.key());
    }
    synchronized void enableTimesaleObserver(TimesaleDemoApp app) throws Exception {
        VocIntake.require(timesaleWorkspace==null&&staffSession!=null&&timesaleObserverAuthority(),"등록된 직원 운영실에만 시연 준비와 요약을 연결합니다.");
        Objects.requireNonNull(app).bindAuthenticatedWorkspace(origin());timesaleWorkspace=app;
    }
    synchronized void enableTimesale(TimesaleDemoApp app) throws Exception {
        VocIntake.require(timesaleWorkspace==null&&timesaleAuthority(),"현재 운영실의 등록된 관리자만 타임세일 관제를 연결합니다.");
        Objects.requireNonNull(app);
        if(staffSession==null)app.bindWorkspace(origin());else app.bindAuthenticatedWorkspace(origin());
        timesaleWorkspace=app;
    }
    int recoverPublic() throws Exception {
        VocIntake.require(publicContext!=null,"공개 호스트의 복구 확인만 허용");int count=0;
        for(String account:List.of("order","payment","shipping","store-operations","quality","product","catalog"))count+=resolution.recoverPending(resolution.actor(account));
        return count;
    }
    synchronized String open(String identity) throws Exception {
        if(teams!=null) VocIntake.require(NextAction.bool(teams.detail(identity),"my_work"),"원 담당 팀만 처리 가능");
        InquiryCatalog.Entry selected=catalog.select(identity);InquiryServer detail=opened.get(identity);
        if(detail==null) {detail=new InquiryServer(selected.flow(),catalog.reviewer,tool,reflections.get(identity),this,reviewTransport);opened.put(identity,detail);allDetails.add(detail);}
        VocIntake.require(detail.root.equals(selected.flow()),"기존 상세 연결 변경");detail.view();return detail.origin();
    }
    synchronized JsonObject openEngine(ResolutionWorkflow.Actor actor,JsonObject payload) throws Exception {
        VocIntake.fields(payload,"case_identity");String id=VocIntake.string(payload,"case_identity");
        Path flow=resolution.engineDirectory(actor,id);resolution.checkEngineAccess(actor,id);
        InquiryServer detail=opened.get(id);
        if(detail==null || !detail.root.equals(flow)) {
            if(detail!=null)detail.close();
            VisibilityFollowup.Step guard=()->resolution.checkEngineAccess(actor,id,flow);
            detail=new InquiryServer(flow,actor.key(),tool,null,this,new CodeWorkflowTransport(guard),guard,()->resolution.syncEngine(actor,id));
            detail.mutationLease=()->resolution.engineMutationLease(actor,id,flow);
            opened.put(id,detail);allDetails.add(detail);
        }
        VocIntake.require(detail.root.equals(flow) && detail.reviewer.equals(actor.key()),"담당자 처리 연결 불일치");detail.view();
        var result=new JsonObject();result.addProperty("url",detail.origin());return result;
    }
    void respond(HttpExchange x,int status,String type,String text) throws java.io.IOException {
        var session=staffSession;
        if(session!=null && type.equals("text/html")) text=session.decorate(text,token);
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);var h=x.getResponseHeaders();h.set("Content-Type",type+"; charset=utf-8");h.set("Cache-Control","no-store");h.set("X-Content-Type-Options","nosniff");h.set("Referrer-Policy","no-referrer");
        h.set("Content-Security-Policy","default-src 'none'; script-src 'nonce-"+token+"'; style-src 'nonce-"+token+"'; connect-src 'self'; "+(timesaleWorkspace==null?"":"frame-src 'self'; ")+"frame-ancestors 'none'; base-uri 'none'; form-action 'none'");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
    }
    private ResolutionWorkflow.Actor requestActor(HttpExchange exchange) throws Exception {
        if (!guestPortal) return resolutionActor;
        String name="voc_guest_"+server.getAddress().getPort();
        String cookie=exchange.getRequestHeaders().getFirst("Cookie");
        if (cookie!=null) for (String entry:cookie.split(";")) {
            String[] pair=entry.strip().split("=",2);
            if(pair.length==2 && pair[0].equals(name) && guestSessions.contains(pair[1]))
                return resolution.actor("guest:"+pair[1]);
        }
        VocIntake.require(exchange.getRequestMethod().equals("GET") && guestSessions.size()<256,"비로그인 브라우저 세션을 먼저 열어 주세요");
        String key=UUID.randomUUID().toString().replace("-","");
        guestSessions.add(key);
        exchange.getResponseHeaders().add("Set-Cookie",name+"="+key+"; Path=/; HttpOnly; SameSite=Strict");
        return resolution.actor("guest:"+key);
    }
    private String workspaceHtml() throws java.io.IOException {
        boolean customer = resolution != null && (guestPortal || resolutionActor != null && resolutionActor.isCustomer());
        if(resolution != null && !customer && resolutionActor.store()==null) return InquiryConsole.html(tool,token,staffSession!=null);
        String navigation = customer
            ? "<strong>OVREET</strong><small>오브릿</small><a href=\"#shop\">쇼핑</a><a href=\"#orders\">주문내역</a><a href=\"#new\">문의하기</a><a href=\"#personal\">내 문의</a><footer>가상 패션 쇼핑몰</footer>"
            : "<strong>VOC 운영실</strong><small>작업 공간</small><a href=\"#dashboard\">대시보드</a><a href=\"#personal\">내 작업함</a><footer>주문 · 결제 운영지원</footer>";
        return Files.readString(tool.resolve("ui/team-workspace.html")).replace("@@TOKEN@@",token)
            .replace("@@PAGE_TITLE@@",customer ? "OVREET · 고객센터" : "부서 협업 · VOC 운영실")
            .replace("@@BODY_CLASS@@",customer ? "shop" : "")
            .replace("/*@@CUSTOMER_STYLE@@*/",customer ? Files.readString(tool.resolve("ui/customer-storefront.css")) : "")
            .replace("/*@@CUSTOMER_SCRIPT@@*/",customer ? Files.readString(tool.resolve("ui/customer-storefront.js")) : "")
            .replace("@@NAVIGATION@@",navigation).replace("@@INITIAL_CRUMB@@",customer ? "오브릿 고객센터" : "운영지원");
    }

    private JsonObject resolutionView(HttpExchange exchange) throws Exception {
        var view=resolution.list(requestActor(exchange));
        if(publicContext!=null)for(JsonElement entry:view.getAsJsonArray("cases")) {
            var row=entry.getAsJsonObject();String state=VocIntake.string(row,"status");
            if(Set.of("READY","PRODUCT_ANSWERED").contains(state)&&row.getAsJsonArray("public_replies").isEmpty())row.addProperty("customer_progress","조사를 마쳤습니다. 담당자의 답변 등록을 기다리고 있습니다.");
            var allowed=Set.of("case_identity","subject","description","original_description","status","case_state","revision_pending","source_unavailable","resolution","public_replies","origin_context","intake_context_ref","question","guidance","customer_progress","received_at");
            row.keySet().removeIf(key->!allowed.contains(key));
        }
        view.addProperty("request_token",token);
        if(autoIntake!=null) view.add("auto_intake",autoIntake.view());
        return view;
    }
    private JsonObject consoleView(HttpExchange exchange) throws Exception {
        var actor=requestActor(exchange);
        var data = resolution.consoleList(actor);
        data.addProperty("request_token",token);
        if(timesaleWorkspace!=null&&timesaleObserverAuthority())data.add("timesale_demo",timesaleWorkspace.workspaceView(timesaleAuthority()));
        var runtime=VocConsoleApp.status();if(runtime!=null)data.add("runtime",runtime);
        if(staffSession!=null) data.addProperty("viewer_account",actor.key());
        if (!Boolean.getBoolean("voc.console.fixed-preview") || staffSession!=null) return data;
        var teamUrls = new JsonObject();
        var accounts = Map.of("주문팀", "order", "상품팀", "product", "결제팀", "payment",
            "배송팀", "shipping", "매장운영팀", "store-operations", "품질팀", "quality");
        for (var entry : accounts.entrySet()) {
            int port = consolePreviewPort(entry.getValue());
            if (port > 0) teamUrls.addProperty(entry.getKey(), "http://127.0.0.1:" + port + "/");
        }
        data.add("preview_team_urls", teamUrls);
        return data;
    }

    JsonObject automationView() throws Exception {return autoIntake==null?new JsonObject():autoIntake.view();}
    int recoverPortalSubmissions() throws Exception {return resolution==null?0:resolution.recoverPortalSubmissions();}

    boolean canOpenStaffNotification(String caseId) throws Exception {
        return staffSession != null && resolution != null && resolutionActor != null &&
            resolution.notificationDetail(resolutionActor, caseId);
    }
    /** Host-only registration of a reviewed static bundle, never a browser-selected path. */
    synchronized void enablePublicPreview(Path directory) throws Exception {
        VocIntake.require(resolution!=null && staffSession==null && (guestPortal || resolutionActor!=null && resolutionActor.customer()!=null),"고객 포털에서만 공개 화면을 연결합니다");
        Path selected=directory.toAbsolutePath().normalize();VocInboxRunner.noLinks(selected);
        for(String name:Set.of("index.html","base.css","preview.css","cases.js","preview.js")) {
            Path file=selected.resolve(name);VocInboxRunner.noLinks(file);
            VocIntake.require(Files.isRegularFile(file) && Files.size(file)<=524288,"검토한 공개 정적 파일 필요");
        }
        publicPreviewDirectory=selected;
    }
    boolean publicPreview(HttpExchange x,String method,String path) throws Exception {
        if(publicPreviewDirectory==null || !path.startsWith("/showcase/"))return false;
        String name=path.substring("/showcase/".length());if(name.isEmpty())name="index.html";
        if(!Set.of("index.html","base.css","preview.css","cases.js","preview.js").contains(name)){respond(x,404,"text/plain","제공하지 않는 파일입니다.");return true;}
        if(!method.equals("GET")){respond(x,405,"text/plain","이 화면은 읽기 전용입니다.");return true;}
        Path file=publicPreviewDirectory.resolve(name);VocInboxRunner.noLinks(file);
        VocIntake.require(Files.isRegularFile(file) && Files.size(file)<=524288,"공개 자산 확인 필요");
        String body=Files.readString(file,StandardCharsets.UTF_8);
        if(name.equals("index.html"))body=body.replace("<!--VOC_CUSTOMER_ENTRY-->","<a class=\"public-entry\" href=\"/#new\">고객 문의 화면 →</a>")
            .replace("모든 문의와 기록은 가상 예시입니다. 실제 AI·Salesforce·메시지 발송은 연결하지 않습니다.","작업함은 고정 가상 사례입니다. 문의 입력과 진행 확인은 고객 문의 화면에서 이용하세요. 실제 Salesforce·메시지 발송은 없습니다.");
        String type=name.endsWith(".html")?"text/html":name.endsWith(".css")?"text/css":"text/javascript";
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);var headers=x.getResponseHeaders();
        headers.set("Content-Type",type+"; charset=utf-8");headers.set("Cache-Control","no-store");headers.set("X-Content-Type-Options","nosniff");headers.set("Referrer-Policy","no-referrer");
        headers.set("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);return true;
    }
    private void verifyRequestOrigin(HttpExchange x)throws Exception {
        VocIntake.require(!closed,"이전 운영실 연결이 종료됐습니다. 현재 회차에서 다시 확인해 주세요.");
            String host=x.getRequestHeaders().getFirst("Host"),origin=x.getRequestHeaders().getFirst("Origin"),site=x.getRequestHeaders().getFirst("Sec-Fetch-Site");
            if(publicContext!=null)publicContext.verify(x);
            else {
            VocIntake.require(origin().substring(7).equals(host),"로컬 Host 필요");
            VocIntake.require(origin==null || origin.equals(origin()),"다른 출처 차단");
            boolean pinnedWorkspace=timesaleWorkspace!=null&&("run_id="+timesaleWorkspace.workspaceView().get("run_id").getAsString()).equals(x.getRequestURI().getRawQuery());
            boolean documentNavigation=origin==null && x.getRequestMethod().equals("GET") && x.getRequestURI().getRawPath().equals("/") && (x.getRequestURI().getRawQuery()==null||pinnedWorkspace)
                && "navigate".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Mode")) && "document".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Dest"));
            // A presentation file may open the customer home document. APIs, writes,
            // embedded requests, and staff portals keep their existing origin guards.
            boolean customerDocumentNavigation=documentNavigation && (guestPortal || resolutionActor!=null&&resolutionActor.isCustomer());
            VocIntake.require(site==null || (!site.equals("cross-site") && (!site.equals("same-site") || documentNavigation)) || (pinnedWorkspace||customerDocumentNavigation)&&documentNavigation,"다른 사이트 차단");
            }
    }
    void handle(HttpExchange x) throws java.io.IOException {
        if(ExistingCaseCustomerView.route(x.getRequestURI().getRawPath())){ExistingCaseCustomerView.handle(x,resolution!=null&&resolutionActor!=null&&resolutionActor.isCustomer()?ExistingCaseReplies.selected(resolution.rootDirectory()):null,tool,origin());return;}
        if("POST".equals(x.getRequestMethod())&&"/api/timesale/presentation/open".equals(x.getRequestURI().getRawPath())){
            try{
                TimesaleDemoApp workspace;boolean manage;
                synchronized(this){verifyRequestOrigin(x);VocIntake.require(timesaleWorkspace!=null&&timesaleObserverAuthority(),"등록된 직원 운영실 권한이 필요합니다.");workspace=timesaleWorkspace;manage=timesaleAuthority();}
                // Reset closes and awaits this portal; delegate only after releasing its request monitor.
                workspace.handleWorkspace(x,manage);
            }catch(Exception failure){respond(x,403,"application/json","{\"error\":\"발표 회차 요청의 권한과 종료 상태를 확인해 주세요.\"}");}finally{x.close();}
            return;
        }
        synchronized(this){handleLocked(x);}
    }
    private void handleLocked(HttpExchange x) throws java.io.IOException {
        try {
            verifyRequestOrigin(x);
            String origin=x.getRequestHeaders().getFirst("Origin");
            String method=x.getRequestMethod(),path=x.getRequestURI().getRawPath();
            if(TimesaleDemoApp.workspaceRoute(path)){
                VocIntake.require(timesaleWorkspace!=null&&timesaleObserverAuthority(),"등록된 직원 운영실 권한이 필요합니다.");boolean manage=timesaleAuthority();
                VocIntake.require(manage||method.equals("GET")&&path.equals("/api/timesale/presentation/state")||method.equals("POST")&&path.equals("/api/timesale/presentation/open"),"관제 상세와 승인·답변 등록에는 관리자 권한이 필요합니다.");
                timesaleWorkspace.handleWorkspace(x,manage);return;
            }
            String query=x.getRequestURI().getRawQuery();
            VocIntake.require(query==null||timesaleWorkspace!=null&&path.equals("/")&&query.equals("run_id="+timesaleWorkspace.workspaceView().get("run_id").getAsString()),"현재 실행의 고정된 화면 주소만 허용합니다.");
            if(publicContext!=null&&!PublicRuntime.route(method,path)){respond(x,404,"application/json","{\"error\":\"공개 고객 경로가 아닙니다.\"}");return;}
            if(publicPreview(x,method,path))return;
            if(method.equals("GET") && path.equals("/api/console") && resolution!=null) {respond(x,200,"application/json",consoleView(x).toString());return;}
            if(method.equals("GET") && Set.of("/","/api/view").contains(path)) {
                if(teams!=null || resolution!=null) {
                    boolean html=path.equals("/");
                    if(html&&guestPortal) requestActor(x);
                    respond(x,200,html?"text/html":"application/json",html?workspaceHtml()
                        :(resolution!=null?resolutionView(x):teams.list()).toString());return;
                }
                JsonObject view=InquiryDashboard.view(catalog);respond(x,200,path.equals("/")?"text/html":"application/json",path.equals("/")?html(view):view.toString());return;
            }
            if(!(resolution!=null?Set.of("/api/resolution-management","/api/resolution-correct-order","/api/resolution-engine-open","/api/resolution-engine-sync","/api/resolution-related","/api/resolution-recover","/api/resolution-lifecycle","/api/resolution-request-order-reference","/api/resolution-public-reply","/api/resolution-public-reply-check","/api/resolution-intake-preview","/api/resolution-intake-confirm","/api/resolution-sf-list","/api/resolution-sf-import","/api/resolution-submit","/api/resolution-answer","/api/resolution-finish","/api/resolution-recheck","/api/resolution-recheck-orders","/api/resolution-draft","/api/resolution-team-report","/api/resolution-product-report","/api/resolution-comment","/api/resolution-transfer-request","/api/resolution-transfer-decision"):teams==null?Set.of("/api/open","/api/related"):Set.of("/api/open","/api/team-question","/api/team-answer","/api/transfer-request","/api/transfer-accept")).contains(path)) {respond(x,404,"application/json","{\"error\":\"제공하지 않는 동작입니다.\"}");return;}
            VocIntake.require(method.equals("POST"),"열기·조회 요청은 POST 필요");
            String csrf=x.getRequestHeaders().getFirst("X-VOC-Token");VocIntake.require(origin().equals(origin) && csrf!=null && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),csrf.getBytes(StandardCharsets.UTF_8)),"출처·화면 토큰 필요");
            VocIntake.require("application/json".equalsIgnoreCase(Optional.ofNullable(x.getRequestHeaders().getFirst("Content-Type")).orElse("").split(";",2)[0].strip()),"JSON 필요");
            byte[] bytes=x.getRequestBody().readNBytes(16385);VocIntake.require(bytes.length<=16384,"요청 크기 한도");JsonObject payload=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8)),result;
            if(resolution!=null) result=switch(path) {
                case "/api/resolution-engine-open" -> openEngine(requestActor(x),payload);
                case "/api/resolution-engine-sync" -> {
                    VocIntake.fields(payload,"case_identity");yield resolution.syncEngine(requestActor(x),VocIntake.string(payload,"case_identity"));
                }
                case "/api/resolution-correct-order" -> resolution.correctOrder(requestActor(x),payload);
                case "/api/resolution-related" -> resolution.related(requestActor(x),payload);
                case "/api/resolution-recover" -> resolution.recover(requestActor(x),payload);
                case "/api/resolution-lifecycle" -> resolution.lifecycle(requestActor(x),payload);
                case "/api/resolution-sf-list", "/api/resolution-sf-import" -> resolution.salesforce(requestActor(x),payload,path.endsWith("-import"));
                case "/api/resolution-intake-preview", "/api/resolution-intake-confirm" -> resolution.intake(requestActor(x),payload,path.endsWith("-confirm"));
                case "/api/resolution-public-reply" -> resolution.publicReply(requestActor(x),payload);
                case "/api/resolution-public-reply-check" -> resolution.recoverPublicReply(requestActor(x),payload);
                case "/api/resolution-management" -> {
                    VocIntake.require(staffSession!=null,"직원 로그인 후 관리할 수 있습니다");
                    yield resolution.manage(requestActor(x),payload);
                }
                case "/api/resolution-request-order-reference" -> resolution.requestOrderReference(requestActor(x),payload);
                case "/api/resolution-submit" -> resolution.submit(requestActor(x),payload);
                case "/api/resolution-answer" -> resolution.answer(requestActor(x),payload);
                case "/api/resolution-finish" -> resolution.finish(requestActor(x),payload);
                case "/api/resolution-recheck" -> resolution.recheck(requestActor(x),payload);
                case "/api/resolution-recheck-orders" -> resolution.recheckOrderEvidence(requestActor(x),payload);
                case "/api/resolution-draft" -> resolution.saveDraft(requestActor(x),payload);
                case "/api/resolution-team-report" -> resolution.teamReport(requestActor(x),payload);
                case "/api/resolution-product-report" -> resolution.productReport(requestActor(x),payload);
                case "/api/resolution-comment", "/api/resolution-transfer-request", "/api/resolution-transfer-decision" -> {
                    VocIntake.require(staffSession != null, "직원 로그인 후 협업할 수 있습니다");
                    yield resolution.collaborate(requestActor(x), path.substring("/api/resolution-".length()), payload);
                }
                default -> throw new IllegalArgumentException("제공하지 않는 동작입니다.");
            };
            else if(path.equals("/api/open")) {VocIntake.fields(payload,"case_identity");result=new JsonObject();result.addProperty("url",open(VocIntake.string(payload,"case_identity")));}
            else if(path.startsWith("/api/transfer-")) result=teams.transfer(payload,path.equals("/api/transfer-accept"));
            else if(teams!=null) result=teams.write(payload,path.equals("/api/team-answer"));
            else {VocIntake.fields(payload,"order_id");String order=payload.get("order_id").isJsonNull()?null:VocIntake.string(payload,"order_id");result=RelatedInquiryLookup.select(catalog.view().getAsJsonArray("inquiries"),order);}
            respond(x,200,"application/json",result.toString());
        } catch(MultiOrderResolution.SourcesChanged changed) {
            respond(x,409,"application/json",ResolutionWorkflow.json("code","ORDER_EVIDENCE_CHANGED",
                "error","재고 또는 배송 정보가 바뀌었습니다. 최신 주문 정보를 확인하고 답변을 검토해 주세요.").toString());
        } catch(CustomerDraft.Conflict conflict) {
            respond(x,409,"application/json","{\"error\":\"초안 버전 또는 확인 근거가 변경되었습니다.\"}");
        } catch(Exception inaccessible) {respond(x,403,"application/json","{\"error\":\"조회·열기를 확인하지 못했습니다. 현재 권한과 보존된 기록을 확인하세요. 업무는 다시 실행하지 않았습니다.\"}");}
        finally {x.close();}
    }
    String html(JsonObject view) throws Exception {return InquiryWorkspace.html(view,token,tool);}
    void awaitStopped()throws InterruptedException{awaitStopped(WorkerStop.TIMEOUT_MILLIS,SalesforceCaseCatalog.FREEZE_TIMEOUT_MILLIS);}
    void awaitStopped(long timeoutMillis)throws InterruptedException{awaitStopped(timeoutMillis,timeoutMillis);}
    void awaitStopped(long workerTimeoutMillis,long catalogTimeoutMillis)throws InterruptedException{
        WorkerStop.unlocked(this);List<InquiryServer> details;synchronized(this){if(!closed)throw new IllegalStateException("운영실 종료 요청을 먼저 수행해 주세요.");details=List.copyOf(allDetails);}
        WorkerStop.await("운영실 화면",this,workerTimeoutMillis,displayWorker,executor);
        for(var detail:details)detail.awaitStopped(workerTimeoutMillis);if(resolution!=null)resolution.awaitStopped(workerTimeoutMillis,catalogTimeoutMillis);
    }
    @Override public synchronized void close() {if(closed)return;closed=true;if(resolution!=null) resolution.close();displayWorker.shutdownNow();for(InquiryServer detail:allDetails)detail.close();opened.clear();if(server!=null)server.stop(0);executor.shutdownNow();}
    public static void main(String[] args) {
        try {
            Set<String> allowed=Set.of("--registry","--reviewer","--reflection-settings","--review-ai-policy","--team-account","--synthetic-resolution");Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !options.containsKey(args[i]),"작업함 옵션 오류");options.put(args[i],args[i+1]);}
            boolean synthetic=options.containsKey("--synthetic-resolution");
            VocIntake.require(synthetic ? options.keySet().equals(Set.of("--synthetic-resolution","--team-account"))
                : options.containsKey("--registry"),"신뢰된 수신 장부 또는 가상 문의 범위 필요");
            Path tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake"));
            boolean team=options.containsKey("--team-account");
            VocIntake.require(!team || options.size()==2,"팀 계정 모드는 단일 로컬 장부만 사용합니다");
            try(var portal=synthetic?forResolution(Path.of(options.get("--synthetic-resolution")),options.get("--team-account"),tool):team?forTeam(Path.of(options.get("--registry")),options.get("--team-account"),tool):new InquiryPortal(Path.of(options.get("--registry")),options.get("--reviewer"),tool,options.containsKey("--reflection-settings")?Path.of(options.get("--reflection-settings")):null,null,InquiryReviewAi.selected(options))) {
                JsonObject out=new JsonObject();out.addProperty("url",portal.origin());out.addProperty("review_ai_enabled",options.containsKey("--review-ai-policy"));out.addProperty("mode",synthetic?"HOST_SELECTED_SYNTHETIC_RESOLUTION":team?"HOST_SELECTED_TEAM_ACCOUNT":options.containsKey("--reviewer")?"HOST_SELECTED_SYNTHETIC_REVIEWER":"READ_ONLY");System.out.println(out);System.out.flush();Runtime.getRuntime().addShutdownHook(new Thread(portal::close));new CountDownLatch(1).await();
            }
        }catch(Exception unavailable) {System.err.println("문의 작업함을 열지 못했습니다. 신뢰된 장부·현재 읽기 권한을 확인하세요.");System.exit(1);}
    }
}
