import com.google.gson.*;
import java.nio.file.*;

/** 신뢰된 합성 transport만 사용. 실제 org/AI 호출 없음. */
public final class InquiryReflectionTest {
    static void ok(boolean yes,String why) {WorkflowTest.require(yes,why);}
    static VocIntake.Transport model() {
        var rest=VocWorkflowTest.model();
        return (command,dir,timeout)-> {
            if(!Files.exists(dir.resolve("input.json"))) return rest.call(command,dir,timeout);
            JsonObject answer=VocIntake.parseObject("""
                {"voc_id":"placeholder","classifications":[{"code":"ORDER_VISIBILITY","reason":"합성 주문 미표시 시험"}],"assignments":[{"team":"ORDER_OPERATIONS","status":"PROPOSED"}],"intake_responsible_role":"VOC_INTAKE","reported_claims":[{"claim":"합성 접수자의 주문 미표시 주장","source":"VOC_REPORT","verification":"UNVERIFIED"}],"cause":null,"status":"NEEDS_INVESTIGATION","next_checks":["주문 결제 접수 조회"],"action_permission":"NONE","customer_response_status":"NOT_SENT"}
                """);
            answer.add("voc_id",Investigator.read(dir.resolve("input.json")).get("source_record_id"));
            WorkflowTest.emit(dir,answer,"synthetic-inquiry-bridge-classifier");return new VocIntake.CallResult(0,false);
        };
    }
    static Path flow() throws Exception {
        var f=VocWorkflowTest.fixture();JsonObject config=Investigator.read(f.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(f.config(),config);
        Path root=VocWorkflow.start(f.input(),f.config(),f.dir().resolve("flow"),VocWorkflowTest.TOOL,model());
        ok(VocIntake.string(VocWorkflow.load(root),"status").equals("WAITING_HUMAN"),"합성 fixture 화면 검토 대기");return root;
    }
    static void defaults() throws Exception {
        Path flow=flow();
        try(var server=new InquiryServer(flow,null,VocWorkflowTest.TOOL)) {
            JsonObject view=VocIntake.parseObject(InquirySummaryTest.http(server,"GET","/api/view",null,null,null).body());
            ok(view.has("crm_reflection"),"연결 안 된 기본 화면도 CRM 미연결을 별도 표시해야 함");
            ok(VocIntake.string(view.getAsJsonObject("crm_reflection"),"status").equals("NOT_CONNECTED"),"기본 CRM 미연결 유지");
        }
        System.out.println("PASS inquiry-reflection.default-readonly-not-connected");
    }
    record Fixture(SalesforceAdapterTest.TransportFixture sf,Path registry,Path policyFile,Path flow,SalesforceAdapter adapter,SalesforceAdapter.ExecutionPolicy policy,InquiryReflection bridge) {}
    static Fixture fixture() throws Exception {
        var sf=SalesforceAdapterTest.transportFixture();var wf=VocWorkflowTest.fixture();JsonObject config=Investigator.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
        Path registry=sf.dir().resolve("registry"),pf=sf.dir().resolve("policy.json");var reader=SalesforceAdapter.SfReader.forTest(sf.scope(),sf.sf());var adapter=new SalesforceAdapter(registry,sf.scope(),reader);
        Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,model());
        WorkLifecycle.persist(pf,SalesforceAdapterTest.executionPolicy(sf.scope(),registry,sf.dir().resolve("STOP")));var policy=SalesforceAdapter.ExecutionPolicy.load(pf,sf.scope(),registry);
        return new Fixture(sf,registry,pf,flow,adapter,policy,new InquiryReflection(flow,sf.scope(),registry,policy,reader,sf.sf()));
    }
    static JsonObject post(InquiryServer server,String path,JsonObject payload) throws Exception {
        var response=InquirySummaryTest.http(server,"POST",path,payload,server.origin(),server.token);
        ok(response.statusCode()==200,"성공한 사람 응답은 CRM과 독립 HTTP200: "+response.body());return VocIntake.parseObject(response.body());
    }
    static int posts(Fixture f) throws Exception {JsonObject state=Investigator.read(f.sf().state());return state.has("posts")?WorkLedger.integer(state,"posts"):0;}
    static JsonObject accept(Path flow) throws Exception {JsonObject r=Investigator.read(flow.resolve("human-request.json")),a=new JsonObject();a.add("request_id",r.get("request_id"));a.add("request_version",r.get("version"));a.add("work_id",r.get("work_id"));return a;}
    static String crm(JsonObject response) {return VocIntake.string(response.getAsJsonObject("view").getAsJsonObject("crm_reflection"),"status");}
    static void automatic() throws Exception {
        Fixture f=fixture();JsonObject before=VocWorkflow.load(f.flow());
        try(var server=new InquiryServer(f.flow(),"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.bridge())) {
            JsonObject q=ScreenReviewTest.reply(f.flow(),"bridge-question","QUESTION");long gets=ScreenReviewTest.http(f.flow(),"GET");
            post(server,"/api/reply",q);ok(posts(f)==0,"화면 질문은 CRM 댓글 송신을 시작하지 않음");
            ok(ScreenReviewTest.http(f.flow(),"GET")==gets,"질문은 원본 재조회하지 않음");
            post(server,"/api/accept",accept(f.flow()));long acceptedAudit=Files.size(f.sf().audit());post(server,"/api/accept",accept(f.flow()));ok(acceptedAudit==Files.size(f.sf().audit()),"대기 중 같은 인수의 중복은 CRM 호출0");
            JsonObject r=ScreenReviewTest.reply(f.flow(),"bridge-report","CORRECTION_REPORTED");JsonObject response=post(server,"/api/reply",r);
            ok(crm(response).equals("VERIFIED") && posts(f)==1 && VocIntake.string(response.getAsJsonObject("view").getAsJsonObject("summary"),"status").equals("WAITING_HUMAN"),"미확인 완료보고의 검증 결과도 그대로 자동 CRM 반영하며 해결로 올리지 않음");
            JsonObject shown=f.adapter().show();ok(shown.getAsJsonObject("business_result").get("workflow_id").equals(before.get("workflow_id")),"같은 원문의 workflow 결과 유지");
            JsonObject state=Investigator.read(f.sf().state());JsonObject last=state.getAsJsonArray("comments").get(state.getAsJsonArray("comments").size()-1).getAsJsonObject();
            ok(last.get("ParentId").equals(new JsonPrimitive(f.sf().scope().caseId())) && VocIntake.string(last,"CommentBody").contains("WAITING_HUMAN"),"같은 Salesforce 원문의 실제 미확인 결과 직렬화");
            long audit=Files.size(f.sf().audit()),verifiedGets=ScreenReviewTest.http(f.flow(),"GET");int p=posts(f);String journal=VocWorkflow.digest(f.flow().resolve("screen-review.json"));
            post(server,"/api/reply",r);post(server,"/api/reply",q);
            ok(audit==Files.size(f.sf().audit()) && p==posts(f) && verifiedGets==ScreenReviewTest.http(f.flow(),"GET") && journal.equals(VocWorkflow.digest(f.flow().resolve("screen-review.json"))),"유실 후 중복 보고·질문은 업무/CRM 재실행0");
            InquirySummaryTest.http(server,"GET","/api/view",null,null,null);ok(audit==Files.size(f.sf().audit()),"view는 저장상태만 표시하고 sf 호출0");
        }
        JsonObject after=VocWorkflow.load(f.flow());for(String k:new String[]{"workflow_id","inquiry_id","work_id","action_id","ai_calls"}) ok(before.get(k).equals(after.get(k)),"원래 식별/AI 횟수 보존 "+k);
        ok(ScreenReviewTest.http(f.flow(),"POST")==1,"사람응답 이후 주문 재송신0");System.out.println("PASS inquiry-reflection.automatic-original-case-and-duplicate-no-reexecution");
    }
    static void failureIsolation(String mode) throws Exception {
        Fixture f=fixture();JsonObject transport=Investigator.read(f.sf().state());
        if(mode.equals("query-error")) transport.addProperty("query_error",true);else transport.addProperty("mode",mode);
        WorkLifecycle.persist(f.sf().state(),transport);
        try(var server=new InquiryServer(f.flow(),"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.bridge())) {
            post(server,"/api/accept",accept(f.flow()));JsonObject q=ScreenReviewTest.reply(f.flow(),"failure-result","CORRECTION_REPORTED"),response=post(server,"/api/reply",q);
            ok(crm(response).equals(mode.equals("query-error")?"HELD":"RESULT_UNKNOWN"),"CRM "+mode+"는 성공 receipt와 별도로 정확히 표시");
            ok(response.has("receipt") && VocIntake.string(response.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_AND_VERIFICATION_ATTEMPTED"),"실패 뒤 수신 성공을 되돌리지 않음");
            long calls=Files.size(f.sf().audit());int p=posts(f);post(server,"/api/reply",q);InquirySummaryTest.http(server,"GET","/api/view",null,null,null);
            ok(calls==Files.size(f.sf().audit()) && p==posts(f),"CRM 실패/유실 뒤 중복과 view는 재호출0");
            post(server,"/api/accept",accept(f.flow()));JsonObject report=post(server,"/api/reply",ScreenReviewTest.reply(f.flow(),"failure-report","CORRECTION_REPORTED"));
            ok(VocIntake.string(report.getAsJsonObject("view").getAsJsonObject("summary"),"status").equals("WAITING_HUMAN"),"CRM 실패와 별개로 같은 문의 후속검증 결과의 미확인 상태를 보존");
            ok(posts(f)==p && WorkLedger.integer(VocWorkflow.load(f.flow()),"ai_calls")==4 && ScreenReviewTest.http(f.flow(),"POST")==1,"오류 후 새로운 보고도 모델/주문/불명 CRM POST 반복0");
        }
        System.out.println("PASS inquiry-reflection.crm-"+mode+"-does-not-reject-response-or-reexecute");
    }
    static void boundary(String mode) throws Exception {
        Fixture f=fixture();long calls=Files.size(f.sf().audit());String journal=VocWorkflow.digest(f.flow().resolve("screen-review.json"));
        try(var server=new InquiryServer(f.flow(),"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.bridge())) {
            if(mode.equals("reviewer-revoked")) {Path pf=f.flow().resolve("screen-review-policy.json");JsonObject p=Investigator.read(pf);p.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(pf,p);}
            else if(mode.equals("workflow-stop")) VocWorkflow.stop(f.flow(),"시험 중지");
            else if(mode.equals("policy-stop")) Files.writeString(f.sf().dir().resolve("STOP"),"stop");
            else if(mode.equals("binding-scope-changed")) {Path bf=f.registry().resolve(f.sf().scope().key()).resolve("binding.json");JsonObject b=Investigator.read(bf);b.getAsJsonObject("scope").addProperty("case_id","500000000000002");WorkLifecycle.persist(bf,b);}
            else {JsonObject p=Investigator.read(f.policyFile());p.add(mode.equals("policy-expired")?"expires_at":"allow_internal_comment",mode.equals("policy-expired")?new JsonPrimitive("2020-01-01T00:00:00Z"):new JsonPrimitive(false));WorkLifecycle.persist(f.policyFile(),p);}
            JsonObject q=ScreenReviewTest.reply(f.flow(),"boundary-question","QUESTION");var response=InquirySummaryTest.http(server,"POST","/api/reply",q,server.origin(),server.token);
            if(mode.equals("reviewer-revoked") || mode.equals("workflow-stop")) ok(response.statusCode()==403 && journal.equals(VocWorkflow.digest(f.flow().resolve("screen-review.json"))),"미허용 업무응답 거부/무수신");
            else {ok(response.statusCode()==200,"CRM 정책/결속 문제는 응답 수신과 독립");ok(crm(VocIntake.parseObject(response.body())).equals("HELD"),"CRM 정책/결속 차단의 명시적 보류");}
            ok(calls==Files.size(f.sf().audit()) && posts(f)==0,"현재 경계 위반에서 sf 호출/POST0");
        }
        System.out.println("PASS inquiry-reflection.boundary-"+mode);
    }
    static void startupBindings() throws Exception {
        Fixture f=fixture();Path other=flow();long audit=Files.size(f.sf().audit());
        WorkflowTest.rejected(()->new InquiryReflection(other,f.sf().scope(),f.registry(),f.policy(),SalesforceAdapter.SfReader.forTest(f.sf().scope(),f.sf().sf()),f.sf().sf()));
        WorkflowTest.rejected(()->new InquiryServer(other,"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.bridge()));
        WorkflowTest.rejected(()->new InquiryServer(f.flow(),null,VocWorkflowTest.TOOL,f.bridge()));
        JsonObject raw=f.sf().scope().json();var wrong=new SalesforceAdapter.Scope(VocIntake.string(raw,"org_id"),"500000000000002",true,VocIntake.string(raw,"subject"),VocIntake.string(raw,"description"),VocIntake.string(raw,"order_id"));
        WorkflowTest.rejected(()->new InquiryReflection(f.flow(),wrong,f.registry(),f.policy(),SalesforceAdapter.SfReader.forTest(wrong,f.sf().sf()),f.sf().sf()));
        ok(audit==Files.size(f.sf().audit()) && posts(f)==0,"startup 다른 flow/Case/읽기전용 연결은 외부호출0");
        System.out.println("PASS inquiry-reflection.startup-fixed-scope-registry-workflow");
    }
    static void cliContract() throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
        var output=new java.io.PrintStream(bytes,true,java.nio.charset.StandardCharsets.UTF_8);var errors=new java.io.PrintStream(err,true,java.nio.charset.StandardCharsets.UTF_8);
        ok(InquiryScreen.cli(new String[]{"--help"},output,errors)==0 && bytes.toString(java.nio.charset.StandardCharsets.UTF_8).contains("--execution-policy"),"실제 화면 CLI에 고정 CRM 연결 옵션이 안내돼야 함");
        Fixture f=fixture();Path scope=f.sf().dir().resolve("cli-scope.json");JsonObject rawScope=new JsonObject();for(String key:new String[]{"org_id","case_id","approved_synthetic","subject","description","order_id"}) rawScope.add(key,f.sf().scope().json().get(key));WorkLifecycle.persist(scope,rawScope);
        ok(InquiryScreen.cli(new String[]{"serve","--workflow-dir",f.flow().toString(),"--scope",scope.toString()},output,errors)==1,"일부 연결 옵션만 있으면 startup 거부");
        String javaExe=Path.of(System.getProperty("java.home"),"bin/java").toString();
        var command=new java.util.ArrayList<>(java.util.List.of(javaExe,"--add-modules","jdk.httpserver","-Dvoc.tool.home="+VocWorkflowTest.TOOL,"-cp",System.getProperty("java.class.path"),"InquiryScreen","serve","--workflow-dir",f.flow().toString(),"--reviewer","HUMAN-TEST-001","--scope",scope.toString(),"--registry",f.registry().toString(),"--execution-policy",f.policyFile().toString()));
        ProcessBuilder builder=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);builder.environment().remove("JAVA_TOOL_OPTIONS");
        Process child=builder.start();var executor=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var line=executor.submit(()->new java.io.BufferedReader(new java.io.InputStreamReader(child.getInputStream(),java.nio.charset.StandardCharsets.UTF_8)).readLine());
            String text=line.get(15,java.util.concurrent.TimeUnit.SECONDS);JsonObject ready=VocIntake.parseObject(text);
            ok(VocIntake.string(ready,"mode").equals("SCOPED_CRM_SCREEN_REVIEW"),"제품 shell/CLI의 실제 CRM bridge startup 연결");
            ok(posts(f)==0,"startup 자체는 CRM 송신하지 않음");
        } finally {child.destroy();if(!child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)) child.destroyForcibly();executor.shutdownNow();}
        System.out.println("PASS inquiry-reflection.cli-fixed-policy-connected-startup");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("cli")) {cliContract();return;}
        if(args.length==1 && args[0].equals("automatic")) {automatic();return;}
        if(args.length==1 && args[0].equals("defaults")) {defaults();return;}
        if(args.length==1 && args[0].equals("bindings")) {startupBindings();return;}
        if(args.length==2 && args[0].equals("failure")) {failureIsolation(args[1]);return;}
        if(args.length==2 && args[0].equals("boundary")) {boundary(args[1]);return;}
        defaults();cliContract();automatic();for(String m:new String[]{"lost","error","query-error"}) failureIsolation(m);
        for(String m:new String[]{"reviewer-revoked","workflow-stop","policy-stop","policy-expired","write-revoked","binding-scope-changed"}) boundary(m);startupBindings();
    }
}
