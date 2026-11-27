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
    final String token=UUID.randomUUID().toString().replace("-","");
    final HttpServer server;
    final ExecutorService executor=Executors.newFixedThreadPool(4);
    private final Map<String,InquiryServer> opened=new HashMap<>();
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
    private InquiryPortal(Path registry,String reviewer,Path toolDirectory,Path reflectionSettings,Path testSf,VocIntake.Transport transport,String account) throws Exception {
        reviewTransport=Objects.requireNonNull(transport);
        catalog=new InquiryCatalog(registry,reviewer);catalog.view();tool=toolDirectory.toAbsolutePath().normalize();VocInboxRunner.noLinks(tool);
        teams=account==null?null:new TeamQuestions(catalog,account);
        reflections=reflectionSettings==null?Map.of():loadReflections(reflectionSettings,testSf);
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),16);
        server.setExecutor(executor);server.createContext("/",x->{
            var session=staffSession;
            if(session==null) handle(x);else session.dispatch(x,origin(),token,this::handle);
        });server.start();
        // Employee sign-in opens a view. Only the host portal owns the background recheck job.
        if(staffSession==null) displayWorker.scheduleWithFixedDelay(this::observePending,0,10,TimeUnit.SECONDS);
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
    String origin() {return "http://127.0.0.1:"+server.getAddress().getPort();}
    synchronized String open(String identity) throws Exception {
        if(teams!=null) VocIntake.require(NextAction.bool(teams.detail(identity),"my_work"),"원 담당 팀만 처리 가능");
        InquiryCatalog.Entry selected=catalog.select(identity);InquiryServer detail=opened.get(identity);
        if(detail==null) {detail=new InquiryServer(selected.flow(),catalog.reviewer,tool,reflections.get(identity),this,reviewTransport);opened.put(identity,detail);}
        VocIntake.require(detail.root.equals(selected.flow()),"기존 상세 연결 변경");detail.view();return detail.origin();
    }
    void respond(HttpExchange x,int status,String type,String text) throws java.io.IOException {
        var session=staffSession;
        if(session!=null && type.equals("text/html")) text=session.decorate(text,token);
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);var h=x.getResponseHeaders();h.set("Content-Type",type+"; charset=utf-8");h.set("Cache-Control","no-store");h.set("X-Content-Type-Options","nosniff");h.set("Referrer-Policy","no-referrer");
        h.set("Content-Security-Policy","default-src 'none'; script-src 'nonce-"+token+"'; style-src 'nonce-"+token+"'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
    }
    synchronized void handle(HttpExchange x) throws java.io.IOException {
        try {
            String host=x.getRequestHeaders().getFirst("Host"),origin=x.getRequestHeaders().getFirst("Origin"),site=x.getRequestHeaders().getFirst("Sec-Fetch-Site");
            VocIntake.require(("127.0.0.1:"+server.getAddress().getPort()).equals(host),"로컬 Host 필요");
            VocIntake.require(origin==null || origin.equals(origin()),"다른 출처 차단");
            boolean documentNavigation=origin==null && x.getRequestMethod().equals("GET") && x.getRequestURI().getRawPath().equals("/") && x.getRequestURI().getRawQuery()==null
                && "navigate".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Mode")) && "document".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Dest"));
            VocIntake.require(site==null || (!site.equals("cross-site") && (!site.equals("same-site") || documentNavigation)),"다른 사이트 차단");
            VocIntake.require(x.getRequestURI().getRawQuery()==null,"URL 옵션 금지");String method=x.getRequestMethod(),path=x.getRequestURI().getRawPath();
            if(method.equals("GET") && Set.of("/","/api/view").contains(path)) {
                if(teams!=null) {
                    boolean html=path.equals("/");
                    respond(x,200,html?"text/html":"application/json",html?Files.readString(tool.resolve("ui/team-workspace.html")).replace("@@TOKEN@@",token):teams.list().toString());return;
                }
                JsonObject view=InquiryDashboard.view(catalog);respond(x,200,path.equals("/")?"text/html":"application/json",path.equals("/")?html(view):view.toString());return;
            }
            if(!(teams==null?Set.of("/api/open","/api/related"):Set.of("/api/open","/api/team-question","/api/team-answer","/api/transfer-request","/api/transfer-accept")).contains(path)) {respond(x,404,"application/json","{\"error\":\"제공하지 않는 동작입니다.\"}");return;}
            VocIntake.require(method.equals("POST"),"열기·조회 요청은 POST 필요");
            String csrf=x.getRequestHeaders().getFirst("X-VOC-Token");VocIntake.require(origin().equals(origin) && csrf!=null && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),csrf.getBytes(StandardCharsets.UTF_8)),"출처·화면 토큰 필요");
            VocIntake.require("application/json".equalsIgnoreCase(Optional.ofNullable(x.getRequestHeaders().getFirst("Content-Type")).orElse("").split(";",2)[0].strip()),"JSON 필요");
            byte[] bytes=x.getRequestBody().readNBytes(16385);VocIntake.require(bytes.length<=16384,"요청 크기 한도");JsonObject payload=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8)),result;
            if(path.equals("/api/open")) {VocIntake.fields(payload,"case_identity");result=new JsonObject();result.addProperty("url",open(VocIntake.string(payload,"case_identity")));}
            else if(path.startsWith("/api/transfer-")) result=teams.transfer(payload,path.equals("/api/transfer-accept"));
            else if(teams!=null) result=teams.write(payload,path.equals("/api/team-answer"));
            else {VocIntake.fields(payload,"order_id");String order=payload.get("order_id").isJsonNull()?null:VocIntake.string(payload,"order_id");result=RelatedInquiryLookup.select(catalog.view().getAsJsonArray("inquiries"),order);}
            respond(x,200,"application/json",result.toString());
        } catch(Exception inaccessible) {respond(x,403,"application/json","{\"error\":\"조회·열기를 확인하지 못했습니다. 현재 권한과 보존된 기록을 확인하세요. 업무는 다시 실행하지 않았습니다.\"}");}
        finally {x.close();}
    }
    String html(JsonObject view) throws Exception {return InquiryWorkspace.html(view,token,tool);}
    @Override public synchronized void close() {displayWorker.shutdownNow();for(InquiryServer detail:opened.values())detail.close();opened.clear();server.stop(0);executor.shutdownNow();}
    public static void main(String[] args) {
        try {
            Set<String> allowed=Set.of("--registry","--reviewer","--reflection-settings","--review-ai-policy","--team-account");Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !options.containsKey(args[i]),"작업함 옵션 오류");options.put(args[i],args[i+1]);}
            VocIntake.require(options.containsKey("--registry"),"신뢰된 수신 장부 필요");
            Path tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake"));
            boolean team=options.containsKey("--team-account");
            VocIntake.require(!team || options.size()==2,"팀 계정 모드는 단일 로컬 장부만 사용합니다");
            try(var portal=team?forTeam(Path.of(options.get("--registry")),options.get("--team-account"),tool):new InquiryPortal(Path.of(options.get("--registry")),options.get("--reviewer"),tool,options.containsKey("--reflection-settings")?Path.of(options.get("--reflection-settings")):null,null,InquiryReviewAi.selected(options))) {
                JsonObject out=new JsonObject();out.addProperty("url",portal.origin());out.addProperty("review_ai_enabled",options.containsKey("--review-ai-policy"));out.addProperty("mode",team?"HOST_SELECTED_TEAM_ACCOUNT":options.containsKey("--reviewer")?"HOST_SELECTED_SYNTHETIC_REVIEWER":"READ_ONLY");System.out.println(out);System.out.flush();Runtime.getRuntime().addShutdownHook(new Thread(portal::close));new CountDownLatch(1).await();
            }
        }catch(Exception unavailable) {System.err.println("문의 작업함을 열지 못했습니다. 신뢰된 장부·현재 읽기 권한을 확인하세요.");System.exit(1);}
    }
}
