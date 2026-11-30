import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Salesforce 성공 시험이 아니다. 모델과 CRM 서버만 합성하고 기존 엔진을 실행한다. */
public final class SalesforceConnectionTest {
    static final String ORG="00D000000000001", CASE="500000000000001";
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static void pass(String name) {System.out.println("PASS salesforce."+name);}
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static final class Crm implements AutoCloseable {
        final HttpServer server; final List<JsonObject> comments=new ArrayList<>();
        JsonObject source; String org=ORG; int posts,gets; boolean lose,fail,hide,published,wrongParent,partial;
        Crm() throws Exception {
            source=new JsonObject();source.addProperty("Id",CASE);source.addProperty("Subject","결제된 주문이 점포 주문 목록에 없습니다");
            source.addProperty("Description","결제 완료했으나 주문이 안 보입니다. ORDER-TEST-001 확인 부탁드립니다.");
            source.addProperty("Order_Number__c","ORDER-TEST-001");source.addProperty("LastModifiedDate","2026-11-20T01:00:00.000+0000");
            source.addProperty("IsClosed",false);
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.createContext("/",this::handle);server.start();
        }
        String endpoint() {return "http://127.0.0.1:"+server.getAddress().getPort();}
        void handle(HttpExchange x) throws java.io.IOException {
            try {
                String path=x.getRequestURI().getPath();String method=x.getRequestMethod();JsonObject response=new JsonObject();int status=200;
                ok(x.getRequestHeaders().getFirst("Authorization")==null && x.getRequestHeaders().getFirst("Cookie")==null,"계약에 인증정보 전달 금지");
                if(method.equals("GET")) gets++;
                if(method.equals("GET") && path.equals(SalesforceConnection.API+"sobjects/Organization/"+ORG)) response.addProperty("Id",org);
                else if(method.equals("GET") && path.equals(SalesforceConnection.API+"sobjects/Case/"+CASE)) response=source.deepCopy();
                else if(method.equals("GET") && path.equals(SalesforceConnection.API+"query/")) {
                    String q=URLDecoder.decode(x.getRequestURI().getRawQuery(),StandardCharsets.UTF_8);
                    ok(q.contains("ParentId = '"+CASE+"'"),"조회 범위는 같은 Case");JsonArray records=new JsonArray();
                    if(!hide) for(JsonObject c:comments) {JsonObject row=c.deepCopy();if(published) row.addProperty("IsPublished",true);if(wrongParent) row.addProperty("ParentId","500000000000002");records.add(row);}
                    response.add("records",records);response.addProperty("done",!partial);response.addProperty("totalSize",records.size());
                } else if(method.equals("POST") && path.equals(SalesforceConnection.API+"sobjects/CaseComment")) {
                    posts++;JsonObject body=VocIntake.parseObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                    VocIntake.fields(body,"ParentId","CommentBody","IsPublished");ok(!NextAction.bool(body,"IsPublished") && VocIntake.string(body,"ParentId").equals(CASE),"비공개 같은 Case만 기록");
                    if(fail) {status=500;response.addProperty("error","SYNTHETIC_FAILURE");}
                    else {body.addProperty("Id","00a000000000001");comments.add(body);source.addProperty("LastModifiedDate","2026-11-20T02:00:00.000+0000");if(lose) {x.close();return;}response.addProperty("id","00a000000000001");response.addProperty("success",true);response.add("errors",new JsonArray());status=201;}
                } else {status=404;response.addProperty("error","NOT_ALLOWED");}
                byte[] bytes=response.toString().getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
            } finally {x.close();}
        }
        public void close() {server.stop(0);}
    }
    record Fixture(Path root,Path config,Path input,SalesforceConnection.Scope scope,SalesforceConnection connection) {}
    static Fixture fixture(Crm crm) throws Exception {
        var f=VocWorkflowTest.fixture();Path root=f.dir().resolve("connection");
        var scope=new SalesforceConnection.Scope(crm.endpoint(),ORG,CASE,true);
        return new Fixture(root,f.config(),f.input(),scope,new SalesforceConnection(root,scope));
    }
    static VocIntake.Transport model() {
        var rest=VocWorkflowTest.model();return (command,dir,timeout)-> {
            if(!Files.exists(dir.resolve("input.json"))) return rest.call(command,dir,timeout);
            JsonObject input=read(dir.resolve("input.json"));JsonObject answer=read(WorkflowTest.ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-1/response.json"));
            answer.add("voc_id",input.get("source_record_id"));WorkflowTest.emit(dir,answer,"synthetic-sf-classifier");return new VocIntake.CallResult(0,false);
        };
    }
    static Path receive(Fixture f) throws Exception {return f.connection().receive(f.input(),f.config(),VocWorkflowTest.TOOL,model());}
    static JsonObject reflect(Fixture f,boolean allow) throws Exception {return f.connection().reflect(allow);}
    static void roundtrip() throws Exception {
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);JsonObject before=read(flow.resolve("state.json"));
            ok(VocIntake.string(before,"status").equals("WAITING_HUMAN"),"기존 엔진 전체 한 경로 실행");
            JsonObject input=read(flow.resolve("input.json"));ok(VocIntake.string(input,"source_system").equals("salesforce-contract:"+ORG) && VocIntake.string(input,"source_record_id").equals(CASE),"org/Case가 WorkLedger 원접수까지 연결");
            ok(input.get("description").equals(crm.source.get("Description")),"원문 그대로 전달");
            ok(VocIntake.string(reflect(f,false),"crm_status").equals("DRY_RUN") && crm.posts==0,"기본 쓰기 차단");
            JsonObject reflected=reflect(f,true);ok(VocIntake.string(reflected,"crm_status").equals("VERIFIED") && crm.posts==1 && crm.comments.size()==1,"실제 HTTP POST와 독립 GET 검증");
            JsonObject combined=f.connection().show();ok(VocIntake.string(combined,"actual_salesforce_status").equals("NOT_CONNECTED")
                && VocIntake.string(combined,"contract_reflection_status").equals("VERIFIED"),"실제 Salesforce 미연결과 로컬 계약 성공을 함께 표시");
            ok(new SalesforceConnection(f.root(),f.scope()).receive(f.input(),f.config(),VocWorkflowTest.TOOL,(a,b,t)->{throw new AssertionError("장부 재연결에 새 엔진 호출 금지");}).equals(flow),"고정 장부 재연결에서도 같은 참조");
            String state=VocWorkflow.digest(flow.resolve("state.json"));ok(receive(f).equals(flow),"댓글로 수정시각 바뀌어도 같은 workflow 반환");reflect(f,true);
            ok(crm.posts==1 && state.equals(VocWorkflow.digest(flow.resolve("state.json"))),"중복 반영에 엔진/주문 재실행 없음");
            ok(read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"원본 주문 접수증 하나");
            ok(!NextAction.bool(InquirySummary.view(flow,null).getAsJsonObject("summary"),"resolved"),"기존 요약 사용, 해결/발송/CRM 구분");
            JsonObject evidence=new JsonObject();evidence.addProperty("scope","SYNTHETIC_SALESFORCE_SHAPED_LOOPBACK_NOT_REAL_ORG");
            evidence.addProperty("crm_gets",crm.gets);evidence.addProperty("crm_posts",crm.posts);evidence.add("comments",VocIntake.JSON.toJsonTree(crm.comments));
            evidence.add("workflow_state",read(flow.resolve("state.json")));evidence.addProperty("new_live_ai_calls",0);WorkLifecycle.persist(f.root().resolve("contract-evidence.json"),evidence);
            WorkLifecycle.persist(f.root().resolve("connection-view.json"),combined);
            System.out.println("LOCAL_EVIDENCE="+f.root());pass("roundtrip-default-dry-run-and-same-case-readback");}
    }
    static void conflicts() throws Exception {
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);String hash=VocWorkflow.digest(flow.resolve("state.json"));
            crm.source.addProperty("Description","변경된 원문");WorkflowTest.rejected(()->receive(f));WorkflowTest.rejected(()->reflect(f,true));
            ok(hash.equals(VocWorkflow.digest(flow.resolve("state.json"))) && crm.posts==0,"원문 변경 무단 덮어쓰기/반영 금지");pass("source-change-is-not-overwritten");}
        try(var crm=new Crm()) {var f=fixture(crm);crm.org="00D000000000002";WorkflowTest.rejected(()->receive(f));ok(!Files.exists(f.root().resolve("workflow")),"다른 org에서 start 금지");pass("wrong-org-rejected-before-engine");}
        WorkflowTest.rejected(()->new SalesforceConnection.Scope("https://example.salesforce.com",ORG,CASE,true));
        WorkflowTest.rejected(()->new SalesforceConnection.Scope("http://127.0.0.1:1",ORG,CASE,false));
        WorkflowTest.rejected(()->new SalesforceConnection.Scope("http://127.0.0.1:1",ORG,"500000000000001'",true));pass("live-real-data-and-malformed-identity-blocked");
    }
    static void lostAndFailure() throws Exception {
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);String before=VocWorkflow.digest(flow.resolve("state.json"));crm.lose=true;crm.hide=true;
            ok(VocIntake.string(reflect(f,true),"crm_status").equals("RESULT_UNKNOWN"),"응답 유실 불명");reflect(f,true);ok(crm.posts==1,"불명에서 POST 반복 금지");crm.hide=false;
            ok(VocIntake.string(reflect(f,true),"crm_status").equals("VERIFIED") && crm.posts==1,"marker와 본문 readback 복구");
            ok(before.equals(VocWorkflow.digest(flow.resolve("state.json"))),"CRM 복구는 엔진 상태 불변");pass("lost-response-reconciles-with-get-only");}
        try(var crm=new Crm()) {var f=fixture(crm);receive(f);crm.fail=true;reflect(f,true);reflect(f,true);ok(crm.posts==1 && crm.comments.isEmpty(),"500도 무조건 재전송하지 않음");pass("crm-error-does-not-repeat-business-or-post");}
    }
    static void readbackGuard() throws Exception {
        for(String mode:List.of("published","parent","body","partial")) try(var crm=new Crm()) {var f=fixture(crm);receive(f);crm.lose=true;crm.hide=true;reflect(f,true);crm.hide=false;
            if(mode.equals("published")) crm.published=true;if(mode.equals("parent")) crm.wrongParent=true;if(mode.equals("body")) crm.comments.get(0).addProperty("CommentBody",VocIntake.string(crm.comments.get(0),"CommentBody")+"\n변조된 뒷본문");if(mode.equals("partial")) crm.partial=true;
            ok(!VocIntake.string(reflect(f,true),"crm_status").equals("VERIFIED") && crm.posts==1,"본문/부모/공개/전체조회 검증 필요");pass("readback-rejects-"+mode);}
    }
    static void concurrencyAndCrash() throws Exception {
        try(var crm=new Crm()) {var f=fixture(crm);try(var pool=Executors.newFixedThreadPool(2)) {var a=pool.submit(()->receive(f));var b=pool.submit(()->receive(f));ok(a.get().equals(b.get()),"동시 수신 같은 workflow");}ok(crm.posts==0,"수신에 CRM 쓰기 없음");pass("concurrent-receive-one-workflow");}
        try(var crm=new Crm()) {var f=fixture(crm);boolean[] called={false};try {f.connection().receive(f.input(),f.config(),VocWorkflowTest.TOOL,(a,b,t)->{called[0]=true;throw new java.io.IOException("합성 중단");});}catch(Exception expected) {ok(called[0],"엔진 경계 후 중단");}
            Path flow=f.connection().receive(f.input(),f.config(),VocWorkflowTest.TOOL,(a,b,t)->{throw new AssertionError("중복 수신에 재호출 금지");});ok(Files.exists(flow.resolve("state.json")),"중단된 원래 실행 보존");pass("interrupted-start-not-restarted");}
    }
    static void bindingIntegrity() throws Exception {
        for(String mode:List.of("original","input","config","workflow")) try(var crm=new Crm()) {
            var f=fixture(crm);Path flow=receive(f);Path bindingFile=flow.getParent().resolve("binding.json");JsonObject binding=read(bindingFile);
            if(mode.equals("original")) binding.getAsJsonObject("source_original").addProperty("Description","변조 원문");
            if(mode.equals("input")) binding.getAsJsonObject("engine_input").addProperty("description","변조 입력");
            if(mode.equals("config")) binding.addProperty("config_digest","변조 설정");
            if(mode.equals("workflow")) binding.addProperty("workflow_directory","other-workflow");
            WorkLifecycle.persist(bindingFile,binding);WorkflowTest.rejected(()->reflect(f,true));ok(crm.posts==0,"변조된 연결장부로 반영 금지");pass("binding-rejects-"+mode);
        }
    }
    static void reviewBoundaries() throws Exception {
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);reflect(f,true);Path file=flow.getParent().resolve("reflection.json");JsonObject r=read(file);
            r.addProperty("attempted",false);WorkLifecycle.persist(file,r);int posts=crm.posts;WorkflowTest.rejected(()->reflect(f,true));ok(crm.posts==posts,"모순된 시도 상태에서 POST 차단");pass("attempt-state-contradiction-blocked");}
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);reflect(f,true);Path file=flow.getParent().resolve("reflection.json");JsonObject r=read(file);
            r.addProperty("attempted",false);r.addProperty("crm_status","DRY_RUN");r.remove("comment_id");WorkLifecycle.persist(file,r);crm.hide=true;int posts=crm.posts;
            WorkflowTest.rejected(()->reflect(f,true));ok(crm.posts==posts,"전송시도 장벽은 reflection 되감기로 해제 불가");pass("durable-attempt-barrier-survives-reflection-rewind");}
        try(var crm=new Crm()) {var f=fixture(crm);crm.source.addProperty("IsClosed",true);WorkflowTest.rejected(()->receive(f));ok(crm.posts==0,"종료 Case 수신 보류");pass("closed-case-intake-held");}
        try(var crm=new Crm()) {var f=fixture(crm);receive(f);crm.source.addProperty("IsClosed",true);WorkflowTest.rejected(()->reflect(f,true));ok(crm.posts==0,"종료 Case 반영 보류");pass("closed-case-reflection-held");}
        try(var crm=new Crm()) {var f=fixture(crm);Path flow=receive(f);Path evidence=flow.resolve("work-records");Path outside=f.root().resolve("external-records");
            Files.move(evidence,outside);Files.createSymbolicLink(evidence,outside);WorkflowTest.rejected(()->reflect(f,true));ok(crm.posts==0,"증거 부모 링크 차단");pass("evidence-parent-symlink-blocked");}
    }
    public static void main(String[] args) throws Exception {roundtrip();conflicts();lostAndFailure();readbackGuard();concurrencyAndCrash();bindingIntegrity();reviewBoundaries();}
}
