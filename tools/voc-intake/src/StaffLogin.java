import com.google.gson.JsonObject;
import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Synthetic, loopback-only sign-in. Each login owns its workspace and every detail it opens. */
final class StaffLogin implements AutoCloseable {
    interface WorkspaceFactory { InquiryPortal open(String authenticatedAccount) throws Exception; }

    static final class Credentials {
        private final Map<String,byte[]> hashes=new HashMap<>();
        Credentials(Map<String,String> pins) {
            pins.forEach((account,pin)->{
                if(pin==null || pin.length()<12) throw new IllegalArgumentException("가상 계정 전용 인증값이 필요합니다.");
                hashes.put(account,digest(pin));
            });
        }
        private static byte[] digest(String value) {
            try{return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));}
            catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        }
        boolean matches(String account,String pin) {
            byte[] expected=hashes.get(account);
            return expected!=null && MessageDigest.isEqual(expected,digest(pin));
        }
    }

    // Only the synchronous, host-owned factory may bind a new portal. No worker inherits this scope.
    private static final ThreadLocal<Session> OPENING=new ThreadLocal<>();
    static Session openingSession(){return OPENING.get();}

    final class Session {
        final String id=UUID.randomUUID().toString();
        final Instant expires=Instant.now().plus(Duration.ofHours(1));
        Instant revokedAt;
        InquiryPortal workspace;
        String account,logoutToken;
        long generation;
        boolean sharedWorkspace(){return sharedWorkspace;}
        String hubOrigin(){return origin();}
        synchronized boolean active(HttpExchange x) {
            return revokedAt==null && Instant.now().isBefore(expires) && id.equals(cookie(x));
        }
        synchronized void revoke(){if(revokedAt==null)revokedAt=Instant.now();}
        synchronized boolean disposable(){
            Instant end=revokedAt==null?expires:revokedAt;
            return Instant.now().isAfter(end.plusSeconds(120));
        }

        synchronized void dispatch(HttpExchange x,String local,String nonce,HttpHandler handler) throws IOException {
            if(!active(x)) {
                if("GET".equals(x.getRequestMethod()) && "/".equals(x.getRequestURI().toString())) redirect(x,origin());
                else send(x,401,"text/plain","다시 로그인해 주세요.");
                return;
            }
            String path=x.getRequestURI().toString();
            if(path.equals("/staff/status") || path.equals("/staff/logout")) {
                boolean logout=path.endsWith("logout");
                if(!local.substring(7).equals(x.getRequestHeaders().getFirst("Host")) ||
                    !(logout?"POST":"GET").equals(x.getRequestMethod()) ||
                    (logout && !(local.equals(x.getRequestHeaders().getFirst("Origin")) &&
                        Objects.equals(logoutToken,x.getRequestHeaders().getFirst("X-VOC-Token"))))) {
                    send(x,403,"text/plain","요청을 확인해 주세요.");return;
                }
                if(logout){revoke();setCookie(x,"",0);}
                send(x,200,"text/plain","확인");return;
            }
            handler.handle(x);
        }

        String decorate(String html,String nonce) {
            String controls="<section id=staff-controls><button type=button id=staff-out>로그아웃</button></section>";
            String script="""
                <style nonce="NONCE">#staff-controls{position:fixed;right:18px;bottom:16px;z-index:30}#staff-out{font:inherit;color:white;background:#173d32;border:1px solid #63847a;border-radius:8px;padding:8px 16px;cursor:pointer}</style>
                <script nonce="NONCE">
                (()=>{const root=document.documentElement,home='HUB'+(location.hash==='#login-ready'?'#login-ready':'');
                  const goHome=()=>{if(location.href===home){location.reload();return;}location.replace(home);};
                  let version=0;
                  const hide=()=>{version++;root.hidden=true;};
                  async function check(){
                    const v=++version;root.hidden=true;
                    try{const r=await fetch('/staff/status',{cache:'no-store'});if(v!==version)return;
                      if(!r.ok){goHome();return;}root.hidden=false;
                    }catch{if(v===version)goHome();}
                  }
                  document.getElementById('staff-out').onclick=async()=>{
                    hide();try{const r=await fetch('/staff/logout',{method:'POST',headers:{'X-VOC-Token':'LOGOUT_TOKEN'}});
                      if(r.ok){goHome();return;}
                    }catch{}await check();
                  };
                  addEventListener('pagehide',hide);addEventListener('pageshow',check);
                  document.addEventListener('visibilitychange',()=>document.hidden?hide():check());
                  setInterval(async()=>{if(document.hidden)return;try{if(!(await fetch('/staff/status',{cache:'no-store'})).ok){hide();goHome();}}catch{hide();goHome();}},2500);
                })();</script>
                """.replace("NONCE",nonce).replace("LOGOUT_TOKEN",logoutToken).replace("HUB",origin()+"/");
            return html.replace("</html>",controls+script+"</html>");
        }
    }

    final HttpServer server;
    final String cookieName="voc_staff_"+UUID.randomUUID().toString().replace("-","");
    final Credentials accounts;
    final WorkspaceFactory factory;
    final Path ui;
    final boolean sharedWorkspace;
    private TimesaleDemoApp timesaleWorkspace;
    private long generation;
    private boolean workspacesFrozen;
    private final List<HttpServer> aliases=new ArrayList<>();
    final Map<String,Session> sessions=new HashMap<>();
    final ScheduledExecutorService cleaner=Executors.newSingleThreadScheduledExecutor();
    StaffLogin(Credentials accounts,Path ui,WorkspaceFactory factory) throws IOException {
        this(accounts,ui,factory,0);
    }

    StaffLogin(Credentials accounts,Path ui,WorkspaceFactory factory,int port) throws IOException {
        this(accounts,ui,factory,port,false);
    }

    StaffLogin(Credentials accounts,Path ui,WorkspaceFactory factory,int port,boolean sharedWorkspace) throws IOException {
        this.accounts=accounts;this.factory=factory;this.ui=ui;this.sharedWorkspace=sharedWorkspace;
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",port),16);
        server.createContext("/",this::handle);server.start();
        cleaner.scheduleWithFixedDelay(this::clean,1,1,TimeUnit.MINUTES);
    }
    String origin(){return "http://127.0.0.1:"+server.getAddress().getPort();}
    synchronized void bindTimesale(TimesaleDemoApp app) {
        VocIntake.require(sharedWorkspace&&timesaleWorkspace==null,"공유 직원 운영실에만 관제를 연결합니다.");
        app.bindAuthenticatedWorkspace(origin());timesaleWorkspace=app;
    }
    synchronized void replaceTimesale(TimesaleDemoApp app) {
        VocIntake.require(sharedWorkspace&&timesaleWorkspace!=null,"기존 재연 운영실 연결이 필요합니다.");
        app.bindAuthenticatedWorkspace(origin());timesaleWorkspace=app;generation++;workspacesFrozen=false;
    }
    /** Preserve credentials and sessions while stopping every old portal before a scoped source reset. */
    synchronized void freezeWorkspaces()throws Exception {
        VocIntake.require(sharedWorkspace,"공유 운영실에만 회차 동결을 적용합니다.");workspacesFrozen=true;
        for(var session:sessions.values())session.workspace.close();
    }
    synchronized void awaitWorkspacesStopped()throws Exception {
        VocIntake.require(workspacesFrozen,"이전 운영실의 새 작업을 먼저 중단해야 합니다.");
        for(var session:sessions.values())session.workspace.awaitStopped();
    }
    private void refreshWorkspace(Session session)throws Exception {
        if(session.generation==generation)return;
        InquiryPortal next;OPENING.set(session);
        try{next=factory.open(session.account);}finally{OPENING.remove();}
        var previous=session.workspace;session.workspace=next;session.generation=generation;previous.close();
    }
    void addSharedAlias(int port) throws IOException {
        if(!sharedWorkspace || port<=0 || port==server.getAddress().getPort())return;
        var alias=HttpServer.create(new InetSocketAddress("127.0.0.1",port),8);
        alias.createContext("/",x->{
            if(("127.0.0.1:"+port).equals(x.getRequestHeaders().getFirst("Host")) &&
               "/".equals(x.getRequestURI().toString()) && "GET".equals(x.getRequestMethod()))
                redirect(x,origin()+"/");
            else send(x,404,"text/plain","고정 운영실에서 로그인해 주세요.");
        });
        alias.start();aliases.add(alias);
    }

    private String cookie(HttpExchange x){
        for(String header:x.getRequestHeaders().getOrDefault("Cookie",List.of()))
            for(String pair:header.split(";")) if(pair.strip().startsWith(cookieName+"=")) return pair.strip().substring(cookieName.length()+1);
        return "";
    }
    private void setCookie(HttpExchange x,String value,int seconds){
        x.getResponseHeaders().add("Set-Cookie",cookieName+"="+value+"; Path=/; HttpOnly; SameSite=Strict; Max-Age="+seconds);
    }
    static void send(HttpExchange x,int status,String type,String body) throws IOException {
        x.getResponseHeaders().set("Cache-Control","no-store");
        x.getResponseHeaders().set("Content-Type",type+"; charset=utf-8");
        x.getResponseHeaders().set("Referrer-Policy","no-referrer");
        x.getResponseHeaders().set("X-Content-Type-Options","nosniff");
        byte[] data=body.getBytes(StandardCharsets.UTF_8);
        try{x.sendResponseHeaders(status,data.length);x.getResponseBody().write(data);}finally{x.close();}
    }
    static void redirect(HttpExchange x,String url) throws IOException {
        x.getResponseHeaders().set("Location",url);x.getResponseHeaders().set("Cache-Control","no-store");
        try{x.sendResponseHeaders(303,-1);}finally{x.close();}
    }
    private static String destination(Session session,String caseId) throws Exception {
        if(caseId == null) return session.workspace.origin()+"/";
        VocIntake.require(session.workspace.canOpenStaffNotification(caseId),"현재 개인 판단 권한이 필요합니다");
        return session.workspace.origin()+"/#case/"+caseId;
    }

    private synchronized void handle(HttpExchange x) throws IOException {
        try {
            VocIntake.require(origin().substring(7).equals(x.getRequestHeaders().getFirst("Host")),"호스트 오류");
            if(workspacesFrozen){send(x,503,"text/plain","기존 문의와 직원 계정은 보존되어 있습니다. 화면 전환에 실패해 새 문의 유입은 보류합니다.");return;}
            String path=x.getRequestURI().getRawPath(),query=x.getRequestURI().getRawQuery();
            VocIntake.require(query==null||timesaleWorkspace!=null&&("GET".equals(x.getRequestMethod())&&(path.equals("/")&&timesaleWorkspace.matchesRunQuery(query)||path.equals("/timesale")&&timesaleWorkspace.matchesEmbeddedQuery(query))),"현재 실행의 화면 링크만 허용합니다.");
            String caseId=path.startsWith(StaffNotifications.CASE_PATH)?path.substring(StaffNotifications.CASE_PATH.length()):null;
            VocIntake.require(caseId==null || StaffNotifications.uuid(caseId),"문의 링크 확인 필요");
            var current=sessions.get(cookie(x));
            if(sharedWorkspace && !path.equals("/staff/login") && caseId==null &&
               (current!=null && current.active(x) || !path.equals("/"))) {
                if(current==null){send(x,401,"text/plain","다시 로그인해 주세요.");return;}
                if(current.active(x))refreshWorkspace(current);
                current.dispatch(x,origin(),current.workspace.token,current.workspace::handle);
                return;
            }
            if((path.equals("/") || caseId!=null) && "GET".equals(x.getRequestMethod())){
                if(current!=null && current.active(x)){redirect(x,destination(current,caseId));return;}
                String nonce=UUID.randomUUID().toString();
                x.getResponseHeaders().set("Content-Security-Policy","default-src 'none'; style-src 'nonce-"+nonce+"'; script-src 'nonce-"+nonce+"'; connect-src 'self'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'");
                send(x,200,"text/html",Files.readString(ui.resolve("staff-login.html")).replace("@@TOKEN@@",nonce));return;
            }
            VocIntake.require((path.equals("/staff/login") || caseId!=null) && "POST".equals(x.getRequestMethod()) &&
                origin().equals(x.getRequestHeaders().getFirst("Origin")) &&
                "application/json".equals(x.getRequestHeaders().getFirst("Content-Type")),"로그인 요청 오류");
            byte[] body=x.getRequestBody().readNBytes(2049);VocIntake.require(body.length<=2048,"본문 한도");
            JsonObject fields=VocIntake.parseObject(new String(body,StandardCharsets.UTF_8));VocIntake.fields(fields,"account","password");
            String account=VocIntake.string(fields,"account");
            if(!accounts.matches(account,VocIntake.string(fields,"password"))){send(x,401,"text/plain","계정과 비밀번호를 확인해 주세요.");return;}
            clean();VocIntake.require(sessions.size()<32,"동시 로그인 한도");
            Session session=new Session();session.account=account;session.generation=generation;OPENING.set(session);
            try{session.workspace=factory.open(account);session.logoutToken=session.workspace.token;}finally{OPENING.remove();}
            String url;
            try{url=destination(session,caseId);}
            catch(Exception denied){session.workspace.close();throw denied;}
            var old=sessions.get(cookie(x));if(old!=null)old.revoke();
            sessions.put(session.id,session);setCookie(x,session.id,3600);
            send(x,200,"application/json",InquiryServer.object("url",url).toString());
        } catch(Exception failure){send(x,403,"text/plain","현재 로그인 요청을 처리할 수 없습니다.");}
    }
    private synchronized void clean(){
        sessions.values().removeIf(s->{if(!s.disposable())return false;s.workspace.close();return true;});
    }
    @Override public synchronized void close(){
        cleaner.shutdownNow();for(var alias:aliases)alias.stop(0);server.stop(0);
        for(var session:sessions.values()){session.revoke();session.workspace.close();}sessions.clear();
    }
}
