import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Single loopback listener; browser sessions own separate durable fictional workspaces. */
public final class PublicVocServer implements AutoCloseable {
    @FunctionalInterface interface Models {ResolutionAgent.Adapter create(String prompt,String tenant) throws Exception;}
    private record Tenant(JsonObject session,InquiryPortal portal) {}
    private final PublicRuntime.Settings settings;
    private final Path root,tool,assets;
    private final JsonObject seed;
    private final Models models;
    private final Map<String,Tenant> tenants=new ConcurrentHashMap<>();
    private final ScheduledExecutorService recovery=Executors.newSingleThreadScheduledExecutor();
    private final ThreadPoolExecutor requests=new ThreadPoolExecutor(4,4,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(16),new ThreadPoolExecutor.CallerRunsPolicy());
    private final Semaphore admission=new Semaphore(4);
    private FileChannel channel;
    private FileLock lock;
    private HttpServer server;
    private InquiryPortal showcase;
    private URI origin;
    private volatile boolean closed;
    private volatile boolean healthy=true;
    private boolean registered;
    private static final Set<Path> LIVE_ROOTS=ConcurrentHashMap.newKeySet();
    private final String cookieName;
    private static final SecureRandom RANDOM=new SecureRandom();

    PublicVocServer(PublicRuntime.Settings settings,Path root,Path tool,Path assets,JsonObject seed,Models models) throws Exception {
        this.settings=settings;this.root=VocInboxRunner.scratchPath(root);this.tool=tool;this.assets=assets;this.seed=seed.deepCopy();this.models=models;cookieName=settings.test()?"voc_public_test":"__Host-voc_session";
        try {
            if(Files.isDirectory(this.root)&&Files.notExists(this.root.resolve("service.json")))try(var entries=Files.list(this.root)){VocIntake.require(entries.findAny().isEmpty(),"기존 시험·자료 폴더를 공개 실행 자료로 전용하지 않습니다");}
            registered=LIVE_ROOTS.add(this.root);VocIntake.require(registered,"같은 공개 자료의 실행 프로그램이 이미 열려 있습니다");
            PublicRuntime.privateDirectory(this.root);channel=FileChannel.open(this.root.resolve(".public-instance.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);lock=channel.tryLock();VocIntake.require(lock!=null,"같은 공개 자료의 실행 프로그램이 이미 열려 있습니다");
            var identity=ResolutionWorkflow.json("seed_digest",VocInboxRunner.digest(seed),"api_model",settings.model(),"public_origin",settings.origin().toString());Path marker=this.root.resolve("service.json");
            if(Files.exists(marker))VocIntake.require(VocInboxRunner.read(marker).equals(identity),"기존 공개 자료의 모델·원본·출처를 자동 변경하지 않습니다");else PublicRuntime.privateWrite(marker,identity);
            PublicRuntime.privateDirectory(this.root.resolve("sessions"));PublicRuntime.privateDirectory(this.root.resolve("tenants"));
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",settings.port()),16);origin=settings.test()?URI.create("http://127.0.0.1:"+server.getAddress().getPort()):settings.origin();
            Path preview=this.root.resolve("showcase-state");PublicRuntime.initialize(preview,seed,Instant.now());showcase=portal(preview,"showcase",random());showcase.enablePublicPreview(assets);
            server.setExecutor(requests);server.createContext("/",this::handle);
            // Restore existing unfinished inquiries without waiting for a browser to return.
            try(var files=Files.list(this.root.resolve("sessions"))){for(Path file:files.filter(p->p.getFileName().toString().matches("[0-9a-f]{64}\\.json")).toList()) {
                var session=VocInboxRunner.read(file);if(valid(session))tenant(session);
            }}
            server.start();recovery.scheduleWithFixedDelay(this::tick,0,2,TimeUnit.SECONDS);
        }catch(Exception failure){close();throw failure;}
    }
    String origin(){return origin.toString();}
    private static String random(){byte[] bytes=new byte[32];RANDOM.nextBytes(bytes);return HexFormat.of().formatHex(bytes);}
    private boolean valid(JsonObject session) {
        return VocIntake.string(session,"tenant").matches("[0-9a-f]{32}")&&VocIntake.string(session,"csrf").matches("[0-9a-f]{64}")&&Instant.now().isBefore(Instant.parse(VocIntake.string(session,"expires_at")));
    }
    private InquiryPortal portal(Path path,String id,String csrf) throws Exception {
        ResolutionAgent.Adapter model=bounded(ResolutionAgent.PROMPT,id),intake=bounded(CustomerIntake.PROMPT,id);
        return InquiryPortal.forPublic(path,tool,model,intake,new PublicRuntime.Context(origin,csrf,!settings.test()));
    }
    private ResolutionAgent.Adapter bounded(String prompt,String id) throws Exception {
        var delegate=models.create(prompt,id);VocIntake.require(delegate.mode().equals(ResolutionAgent.API),"공개 모델은 API 연결만 허용합니다");
        return new ResolutionAgent.Adapter(ResolutionAgent.API,input->{PublicRuntime.reserve(root,id,settings,true);return delegate.model().decide(input);});
    }
    private synchronized Tenant tenant(JsonObject session) throws Exception {
        VocIntake.require(valid(session),"공개 세션이 만료되었습니다");String id=VocIntake.string(session,"tenant");Tenant known=tenants.get(id);if(known!=null)return known;
        VocIntake.require(tenants.size()<settings.maxSessions(),"공개 체험 세션 한도에 도달했습니다");Path data=root.resolve("tenants").resolve(id);PublicRuntime.initialize(data,seed,Instant.parse(VocIntake.string(session,"created_at")));var portal=portal(data,id,VocIntake.string(session,"csrf"));Tenant made=new Tenant(session,portal);tenants.put(id,made);return made;
    }
    private synchronized Tenant session(HttpExchange x) throws Exception {
        String cookie=x.getRequestHeaders().getFirst("Cookie"),value=null;
        if(cookie!=null)for(String part:cookie.split(";")) {
            String[] pair=part.strip().split("=",2);if(pair.length==2&&pair[0].equals(cookieName)){VocIntake.require(value==null,"중복 세션 쿠키 차단");value=pair[1];}
        }
        if(value!=null && value.matches("[0-9a-f]{64}")) {
            Path file=root.resolve("sessions").resolve(ReviewLedger.hash(value)+".json");if(Files.exists(file)){var saved=VocInboxRunner.read(file);if(valid(saved))return tenant(saved);}
        }
        VocIntake.require(x.getRequestMethod().equals("GET")&&x.getRequestURI().getRawPath().equals("/"),"고객 화면에서 유효한 체험 세션을 먼저 열어 주세요");
        tickExpired();int count=0;
        try(var stream=Files.list(root.resolve("sessions"))){for(Path file:stream.toList())if(file.getFileName().toString().matches("[0-9a-f]{64}\\.json")&&valid(VocInboxRunner.read(file)))count++;}
        VocIntake.require(count<settings.maxSessions(),"현재 공개 체험 세션이 가득 찼습니다");capacity();
        String key=random(),id=UUID.randomUUID().toString().replace("-","");Instant now=Instant.now();
        var made=ResolutionWorkflow.json("tenant",id,"csrf",random(),"created_at",now.toString(),"expires_at",now.plus(Duration.ofHours(settings.sessionHours())).toString());
        // Persist the identity first; interrupted initialization is completed from this same identity.
        PublicRuntime.privateWrite(root.resolve("sessions").resolve(ReviewLedger.hash(key)+".json"),made);
        Tenant result=tenant(made);x.getResponseHeaders().add("Set-Cookie",cookieName+"="+key+"; Path=/; HttpOnly; SameSite=Strict; Max-Age="+Duration.ofHours(settings.sessionHours()).toSeconds()+(settings.test()?"":"; Secure"));return result;
    }
    private void capacity() throws Exception {
        long bytes=0;try(var stream=Files.walk(root)){for(Path p:stream.toList())if(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS))bytes+=Files.size(p);}
        VocIntake.require(bytes<(long)settings.maxDataMiB()*1024*1024,"공개 자료 보관 한도에 도달했습니다. 기존 기록은 삭제하지 않았습니다");
    }
    private void handle(HttpExchange x) {
        boolean acquired=false;
        try {
            acquired=admission.tryAcquire();if(!acquired){reply(x,429,"현재 처리가 많습니다. 입력을 보존하고 잠시 후 확인해 주세요");return;}
            String method=x.getRequestMethod(),path=x.getRequestURI().getRawPath();VocIntake.require(x.getRequestURI().getRawQuery()==null,"URL 옵션 금지");
            if(method.equals("GET")&&Set.of("/healthz","/readyz").contains(path)&&x.getRequestHeaders().getFirst("Origin")==null&&x.getRemoteAddress().getAddress().isLoopbackAddress()) {
                reply(x,healthy?200:503,healthy?"ready":"recovery check pending");return;
            }
            new PublicRuntime.Context(origin,"",!settings.test()).verify(x);
            if(!PublicRuntime.route(method,path)){reply(x,404,"공개 고객 경로가 아닙니다");return;}
            if(path.startsWith("/showcase/")){showcase.publicPreview(x,method,path);return;}
            Tenant selected=session(x);
            if(method.equals("POST")) {
                String supplied=x.getRequestHeaders().getFirst("X-VOC-Token");VocIntake.require(supplied!=null&&java.security.MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),VocIntake.string(selected.session(),"csrf").getBytes(StandardCharsets.UTF_8)),"현재 세션의 화면 토큰 필요");
                capacity();try{PublicRuntime.reserve(root,VocIntake.string(selected.session(),"tenant"),settings,false);}catch(IllegalArgumentException limit){reply(x,429,limit.getMessage());return;}
            }
            selected.portal().handle(x);
        }catch(Exception failure){try{reply(x,403,"공개 요청을 확인하지 못했습니다. 기존 입력과 기록은 보존했습니다");}catch(IOException ignored){/* Connection may already have closed. */}}
        finally{if(acquired)admission.release();x.close();}
    }
    private static void reply(HttpExchange x,int status,String message) throws IOException {
        byte[] data=ResolutionWorkflow.json("message",message,"error",status>=400?message:"").toString().getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");x.getResponseHeaders().set("Cache-Control","no-store");x.getResponseHeaders().set("X-Content-Type-Options","nosniff");x.sendResponseHeaders(status,data.length);x.getResponseBody().write(data);
    }
    private synchronized void tickExpired() {
        for(var entry:new ArrayList<>(tenants.entrySet()))if(!valid(entry.getValue().session())){entry.getValue().portal().close();tenants.remove(entry.getKey());}
    }
    private void tick() {
        if(closed)return;
        try{tickExpired();for(var item:tenants.values())item.portal().recoverPublic();healthy=true;}catch(Exception failure){healthy=false;}
    }
    @Override public synchronized void close() {
        if(closed)return;closed=true;if(server!=null)server.stop(0);recovery.shutdownNow();requests.shutdownNow();for(var item:tenants.values())item.portal().close();tenants.clear();if(showcase!=null)showcase.close();
        try{if(lock!=null)lock.release();}catch(IOException ignored){/* Kernel also releases on process exit. */}
        try{if(channel!=null)channel.close();}catch(IOException ignored){/* No further writes. */}
        if(registered){LIVE_ROOTS.remove(root);registered=false;}
    }
    public static void main(String[] args) {
        try {
            boolean check=args.length==11&&args[0].equals("--check");if(check)args=Arrays.copyOfRange(args,1,args.length);
            VocIntake.require(args.length==10,"사용법: PublicVocServer --root 경로 --config 설정 --seed 가상자료 --tool 도구 --assets 공개파일");
            var options=new HashMap<String,Path>();for(int i=0;i<args.length;i+=2){VocIntake.require(Set.of("--root","--config","--seed","--tool","--assets").contains(args[i])&&options.put(args[i],Path.of(args[i+1]))==null,"공개 실행 옵션 오류");}
            Path scratch=Path.of(System.getenv("HERMES_HOME"),"cache","scratch");VocInboxRunner.noLinks(scratch);if(!check)Files.createDirectories(scratch);var settings=PublicRuntime.Settings.read(options.get("--config"));var seed=PublicRuntime.seed(options.get("--seed"));
            for(String file:List.of("team-workspace.html","customer-storefront.js","customer-storefront.css"))VocIntake.require(Files.isRegularFile(options.get("--tool").resolve("ui").resolve(file)),"고객 화면 자산 필요");
            for(String file:List.of("index.html","base.css","preview.css","cases.js","preview.js"))VocIntake.require(Files.isRegularFile(options.get("--assets").resolve(file)),"공개 화면 자산 필요");
            try(var model=ServerAiModel.production(settings.model(),settings.secret(),options.get("--root"),settings.maxOutput())) {
            if(check){System.out.println("공개 설정 형식과 파일 확인 완료 · 서버 시작·AI 인증·호출은 실행하지 않았습니다");return;}
            try(var service=new PublicVocServer(settings,options.get("--root"),options.get("--tool"),options.get("--assets"),seed,(prompt,tenant)->model.adapter(prompt))) {
                Runtime.getRuntime().addShutdownHook(new Thread(service::close));System.out.println("공개 가상 고객 서비스 준비됨 · 실제 Salesforce 차단 · 자동 고객 답장 비활성");new CountDownLatch(1).await();
            }
            }
        }catch(Exception failure){System.err.println("공개 서비스를 시작하지 못했습니다. 모델·비밀값·호출 한도·가상자료·기존 실행 잠금을 확인하세요.");System.exit(1);}
    }
}
