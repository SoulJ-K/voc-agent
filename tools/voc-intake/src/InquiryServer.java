import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** 단일 합성 문의의 로컬 화면 어댑터. 외부 발송·금전·종결 API는 제공하지 않는다. */
public final class InquiryServer implements AutoCloseable {
    final Path root,tool;
    final String reviewer,token=UUID.randomUUID().toString().replace("-","");
    final HttpServer server;
    final ExecutorService executor=Executors.newFixedThreadPool(4);
    final InquiryReflection reflection;
    final InquiryPortal workspace;
    final VocIntake.Transport reviewTransport;
    final VisibilityFollowup.Step accessGuard, afterChange;
    java.util.concurrent.Callable<ResolutionRunLease> mutationLease;
    static final VocIntake.Transport NO_MODEL=(command,directory,timeout)->{throw new IllegalArgumentException("호스트가 승인한 조사 transport가 연결되지 않았습니다. 수신·검증 기록을 확인하며 자동 재시도하지 않습니다.");};
    InquiryServer(Path directory,String actor,Path toolDirectory) throws Exception {this(directory,actor,toolDirectory,null);}
    InquiryServer(Path directory,String actor,Path toolDirectory,InquiryReflection bridge) throws Exception {
        this(directory,actor,toolDirectory,bridge,null);
    }
    InquiryServer(Path directory,String actor,Path toolDirectory,InquiryReflection bridge,InquiryPortal portal) throws Exception {
        this(directory,actor,toolDirectory,bridge,portal,NO_MODEL);
    }
    /** Host-injected transport only. Browser cannot select it; CLI opt-in requires a scoped host policy. */
    InquiryServer(Path directory,String actor,Path toolDirectory,InquiryReflection bridge,InquiryPortal portal,VocIntake.Transport transport) throws Exception {
        this(directory,actor,toolDirectory,bridge,portal,transport,()->{},()->{});
    }
    InquiryServer(Path directory,String actor,Path toolDirectory,InquiryReflection bridge,InquiryPortal portal,VocIntake.Transport transport,
                  VisibilityFollowup.Step guard,VisibilityFollowup.Step changed) throws Exception {
        accessGuard=Objects.requireNonNull(guard);afterChange=Objects.requireNonNull(changed);accessGuard.run();
        root=directory.toAbsolutePath().normalize();tool=toolDirectory.toAbsolutePath().normalize();reviewer=actor;reflection=bridge;workspace=portal;
        reviewTransport=Objects.requireNonNull(transport);
        if(reflection!=null) {VocIntake.require(reviewer!=null,"CRM 응답 연결에는 명시 검토자 필요");reflection.requireFlow(root);}
        InquirySummary.view(root,reviewer);
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),16);server.setExecutor(executor);server.createContext("/",x->{
            var session=workspace==null?null:workspace.staffSession;
            if(session==null) handle(x);else session.dispatch(x,origin(),token,this::handle);
        });server.start();
    }
    JsonObject teamCase() throws Exception {
        if(workspace==null || workspace.teams==null) return null;
        String id=VocIntake.string(Investigator.read(root.resolve("input.json")),"source_record_id");
        JsonObject row=workspace.teams.detail(SalesforceAdapter.identity(id,"500"));
        VocIntake.require(NextAction.bool(row,"my_work"),"현재 담당 팀 권한이 필요합니다");return row;
    }
    JsonObject view() throws Exception {
        accessGuard.run();
        var teamCase=teamCase();
        var before=InquiryCloseoutAssessment.fingerprint(root);
        JsonObject view=InquirySummary.view(root,reviewer);CustomerDraft.attach(root,reviewer,view);
        if(teamCase!=null) view.add("team_threads",teamCase.get("threads"));
        JsonObject assessment=InquiryCloseoutAssessment.assess(root,VocIntake.string(view.getAsJsonObject("inquiry"),"workflow_id"),()->{},null,reviewer);
        if(reflection!=null) assessment.add("crm_reflection",reflection.assessment());
        view.add("closeout_assessment",assessment);view.add("crm_reflection",reflection==null?InquiryReflection.disconnected():InquiryReflection.display(assessment.getAsJsonObject("crm_reflection")));
        InquirySummary.view(root,reviewer);VocIntake.require(before.equals(InquiryCloseoutAssessment.fingerprint(root)),"읽는 중 문의·권한 변경");return view;
    }
    String origin() {return "http://127.0.0.1:"+server.getAddress().getPort();}
    static JsonObject object(String key,String value) {JsonObject out=new JsonObject();out.addProperty(key,value);return out;}
    void respond(HttpExchange x,int status,String type,String text) throws java.io.IOException {
        var session=workspace==null?null:workspace.staffSession;
        if(session!=null && type.equals("text/html")) text=session.decorate(text,token);
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type",type+"; charset=utf-8");x.getResponseHeaders().set("Cache-Control","no-store");x.getResponseHeaders().set("X-Content-Type-Options","nosniff");x.getResponseHeaders().set("Referrer-Policy","no-referrer");x.getResponseHeaders().set("Content-Security-Policy","default-src 'none'; script-src 'nonce-"+token+"'; style-src 'nonce-"+token+"'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
    }
    synchronized void handle(HttpExchange x) throws java.io.IOException {
        ResolutionRunLease lease=null;
        try {
            accessGuard.run();
            String host=x.getRequestHeaders().getFirst("Host"),originHeader=x.getRequestHeaders().getFirst("Origin"),site=x.getRequestHeaders().getFirst("Sec-Fetch-Site");
            VocIntake.require(("127.0.0.1:"+server.getAddress().getPort()).equals(host),"허용되지 않은 로컬 Host");
            VocIntake.require(originHeader==null || originHeader.equals(origin()),"다른 출처의 접근 차단");
            String method=x.getRequestMethod(),path=x.getRequestURI().getRawPath();
            // Portal -> detail crosses loopback ports. Only a top-level read-only document navigation may be same-site.
            boolean documentNavigation=originHeader==null && method.equals("GET") && path.equals("/") && x.getRequestURI().getRawQuery()==null
                && "navigate".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Mode")) && "document".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Dest"));
            VocIntake.require(site==null || (!site.equals("cross-site") && (!site.equals("same-site") || documentNavigation)),"다른 사이트의 접근 차단");
            VocIntake.require(x.getRequestURI().getRawQuery()==null,"URL로 문의 경로나 실행 옵션을 받지 않습니다.");
            if(method.equals("GET") && (path.equals("/") || path.equals("/api/view"))) {
                JsonObject view=view();
                if(path.equals("/")) {
                    // Live clients fetch the draft only after the current permission GET.
                    view.remove("customer_draft");respond(x,200,"text/html",InquiryWorkspace.detail(InquirySummary.html(view,true,token,tool),workspace));
                } else respond(x,200,"application/json",view.toString());
                return;
            }
            if(!Set.of("/api/accept","/api/reply","/api/draft","/api/display-policy-decision").contains(path)) {respond(x,404,"application/json",object("error","제공하지 않는 동작입니다.").toString());return;}
            VocIntake.require(method.equals("POST"),"검토 동작에는 POST만 허용합니다.");
            VocIntake.require(reviewer!=null,"읽기 전용 화면에서는 검토 동작을 받지 않습니다.");
            String csrf=x.getRequestHeaders().getFirst("X-VOC-Token");VocIntake.require(origin().equals(originHeader) && csrf!=null && MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),csrf.getBytes(StandardCharsets.UTF_8)),"현재 화면의 출처·요청 토큰 필요");
            VocIntake.require("application/json".equalsIgnoreCase(Optional.ofNullable(x.getRequestHeaders().getFirst("Content-Type")).orElse("").split(";",2)[0].strip()),"JSON 요청만 받습니다.");
            byte[] bytes=x.getRequestBody().readNBytes(16385);VocIntake.require(bytes.length<=16384,"응답 본문 한도 초과");JsonObject payload=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
            if(mutationLease!=null){lease=mutationLease.call();accessGuard.run();}
            VocWorkflow.HOST_GUARD.set(accessGuard);
            teamCase();
            if(path.equals("/api/draft")) {respond(x,200,"application/json",CustomerDraft.save(root,reviewer,payload).toString());return;}
            JsonObject current=InquirySummary.view(root,reviewer);VocIntake.require(!NextAction.bool(current.getAsJsonObject("summary"),"stop_requested"),"현재 문의의 자동 진행이 중지됐습니다.");
            JsonObject receipt;boolean newResponse=false;
            if(path.equals("/api/display-policy-decision")) {
                VocIntake.fields(payload,"request_id","version","decision");
                VocIntake.require(WorkLedger.integer(payload,"version")==1,"승인 요청 버전을 확인해 주세요.");
                JsonObject choice=payload.deepCopy();choice.remove("version");
                receipt=DisplayPolicyRouting.decide(root,reviewer,choice);
            } else if(path.equals("/api/accept")) {
                boolean transfer=new JsonPrimitive("DEPARTMENT_TRANSFER").equals(payload.get("scope"));
                VocIntake.fields(payload,transfer ? new String[]{"request_id","request_version","work_id","scope"} : new String[]{"request_id","request_version","work_id"});
                JsonObject request=VocWorkflow.reviewRequest(root,VocWorkflow.load(root));VocIntake.require(request.get("request_id").equals(payload.get("request_id")) && request.get("work_id").equals(payload.get("work_id")) && WorkLedger.integer(request,"version")==WorkLedger.integer(payload,"request_version"),"검토 인수의 요청·버전·업무 불일치");receipt=transfer ? DepartmentTransfer.change(root,"accept",reviewer,VocIntake.string(payload,"request_id"),"",java.time.Clock.systemUTC())
                    : VocWorkflow.acceptReview(root,reviewer,payload.get("request_id"));
            } else {receipt=VocWorkflow.handleReview(root,reviewer,payload,tool,reviewTransport);String state=VocIntake.string(receipt,"receipt_state");newResponse=state.equals("RECORDED_AND_VERIFICATION_ATTEMPTED") || (new JsonPrimitive("PAYMENT_CONSISTENCY_REVIEW_ONLY").equals(receipt.get("handler_kind")) && Set.of("WAITING_REMAINING_CONDITIONS","READ_ONLY_NEXT_ACTION_RECORDED","RECORDED_FOLLOWUP_HELD_NO_RETRY").contains(state));}
            if(reflection!=null && newResponse) reflection.afterResponse();
            try {afterChange.run();} catch(Exception syncFailure) { /* Committed reply remains committed; explicit refresh retries only the read. */ }
            JsonObject out=new JsonObject();out.add("receipt",receipt);
            // Once the response is committed, a later display/read failure is not a rejected response.
            try {out.add("view",view());} catch(Exception displayFailure) {out.add("view",JsonNull.INSTANCE);out.addProperty("view_refresh_required",true);out.addProperty("message","응답은 수신됐지만 최신 화면을 확인하지 못했습니다. 다시 제출하지 말고 기록을 확인하세요.");}
            respond(x,200,"application/json",out.toString());
        } catch(CustomerDraft.Conflict conflict) {respond(x,409,"application/json",object("error","초안 버전 또는 확인 근거가 변경되었습니다.").toString());}
        catch(CustomerDraft.LedgerUnavailable unavailable) {respond(x,503,"application/json",object("code","DRAFT_LEDGER_UNAVAILABLE").toString());}
        catch(Exception failure) {respond(x,403,"application/json",object("error","표시·수신을 완료로 확인하지 못했습니다: "+failure.getMessage()).toString());}
        finally {VocWorkflow.HOST_GUARD.remove();if(lease!=null)lease.close();x.close();}
    }
    void awaitStopped(long timeoutMillis)throws InterruptedException{WorkerStop.await("문의 상세",this,timeoutMillis,executor);}
    @Override public void close() {server.stop(0);executor.shutdownNow();}
}
