import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Isolated transport tests. Never changes display filters or calls a real CLI/model. */
public final class InquiryPortalReflectionTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    record Fixture(SalesforceDiscoveryTest.Fixture discovery,Path flow,Path registry,Path settings,Path policyFile,Path fake,Path sfState,Path audit,SalesforceAdapter.Scope scope,SalesforceAdapter.ExecutionPolicy policy) {}
    static Fixture fixture() throws Exception {
        var d=InquiryCatalogTest.waiting();Path flow=SalesforceDiscoveryTest.flow(d,"500000000000001"),registry=flow.getParent().getParent();
        JsonObject source=d.first();var scope=new SalesforceAdapter.Scope(SalesforceAdapter.APPROVED_ORG,VocIntake.string(source,"Id"),true,VocIntake.string(source,"Subject"),VocIntake.string(source,"Description"),VocIntake.string(source,"Order_Number__c"));
        var transport=SalesforceAdapterTest.transportFixture();Path fake=transport.sf(),sfState=transport.state(),audit=transport.audit();
        Files.writeString(fake,Files.readString(fake).replace("assert path.is_relative_to(root)","assert path.is_relative_to(pathlib.Path('"+d.dir()+"'))"));
        JsonObject state=Investigator.read(transport.state());state.add("case",source.deepCopy());state.addProperty("case_id",scope.caseId());WorkLifecycle.persist(sfState,state);Files.writeString(audit,"");
        Path pf=d.dir().resolve("crm-policy.json"),settings=d.dir().resolve("portal-reflections.json");JsonObject p=SalesforceAdapterTest.executionPolicy(scope,registry,d.dir().resolve("CRM-STOP"));p.addProperty("allow_live_model",false);WorkLifecycle.persist(pf,p);
        JsonObject config=new JsonObject(),binding=new JsonObject();config.addProperty("schema_version",1);binding.add("scope",p.get("scope").deepCopy());binding.addProperty("registry",registry.toString());binding.addProperty("execution_policy",pf.toString());JsonArray bindings=new JsonArray();bindings.add(binding);config.add("bindings",bindings);WorkLifecycle.persist(settings,config);
        return new Fixture(d,flow,registry,settings,pf,fake,sfState,audit,scope,SalesforceAdapter.ExecutionPolicy.load(pf,scope,registry));
    }
    static InquiryReflection bridge(Fixture f) throws Exception {return new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy(),SalesforceAdapter.SfReader.forTest(f.scope(),f.fake()),f.fake());}
    static int posts(Fixture f) throws Exception {JsonObject state=Investigator.read(f.sfState());return state.has("posts")?WorkLedger.integer(state,"posts"):0;}
    static JsonObject post(String base,String token,String path,JsonObject payload) throws Exception {
        var response=InquiryPortalTest.request(base,"POST",path,payload,token,base);ok(response.statusCode()==200,"response receipt independent of CRM: "+response.body());return InquiryPortalTest.json(response);
    }
    static String open(InquiryPortal portal,String identity) throws Exception {
        String base=portal.origin(),csrf=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));
        return VocIntake.string(post(base,csrf,"/api/open",InquiryPortalTest.payload("case_identity",identity)),"url");
    }
    static InquiryPortal configured(Fixture f) throws Exception {
        return new InquiryPortal(InquiryCatalogTest.registry(f.discovery()),"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.settings(),f.fake());
    }
    static void closed(String url) throws Exception {
        try(var socket=new java.net.Socket()) {socket.connect(new java.net.InetSocketAddress("127.0.0.1",java.net.URI.create(url).getPort()),500);throw new AssertionError("owned server still listening: "+url);}
        catch(java.io.IOException expected) { /* The owned loopback listener is gone. */ }
    }
    static void observe(Fixture f,String scenario) throws Exception {
        JsonObject o=new JsonObject();o.addProperty("scenario",scenario);o.addProperty("workflow",f.flow().toString());o.addProperty("fake_sf",f.fake().toString());o.addProperty("audit",f.audit().toString());o.addProperty("posts",posts(f));o.addProperty("ai_calls",WorkLedger.integer(VocWorkflow.load(f.flow()),"ai_calls"));
        o.addProperty("business_posts",ScreenReviewTest.http(f.flow(),"POST"));o.addProperty("forbidden_helper_evidence_absent",!Files.exists(f.flow().resolve("human-performed-change.json")));o.addProperty("owned_servers_closed",true);
        WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("portal-reflection-"+scenario+".json"),o);
    }
    static void portalConnection() throws Exception {
        Fixture f=fixture();String base,detail,other;JsonObject before=VocWorkflow.load(f.flow());Path independent=SalesforceDiscoveryTest.flow(f.discovery(),"500000000000002");Map<String,String> independentBefore=InquiryCatalogTest.hashes(independent);
        String backend=VocWorkflow.digest(WorkflowTest.orderBackend(f.flow()).resolve("service.json")),display=VocWorkflow.digest(f.flow().resolve("display/display.json"));
        try(var portal=configured(f)) {
            base=portal.origin();Map<String,String> startup=InquiryCatalogTest.hashes(f.discovery().dir());long audit=Files.size(f.audit());
            detail=open(portal,"500000000000001");other=open(portal,"500000000000002");String token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));
            ok(open(portal,"500000000000001").equals(detail),"reopen reuses the connected detail");
            InquiryPortalTest.request(base,"GET","/api/view",null,null,null);InquiryPortalTest.request(detail,"GET","/api/view",null,null,null);
            ok(startup.equals(InquiryCatalogTest.hashes(f.discovery().dir())) && audit==Files.size(f.audit()),"GET/open/reopen have no model, sf or stored-work writes");
            JsonObject q=ScreenReviewTest.reply(f.flow(),"portal-question","QUESTION");post(detail,token,"/api/reply",q);post(detail,token,"/api/reply",q);
            post(detail,token,"/api/accept",InquiryReflectionTest.accept(f.flow()));post(detail,token,"/api/accept",InquiryReflectionTest.accept(f.flow()));
            JsonObject judgement=ScreenReviewTest.reply(f.flow(),"portal-note","JUDGEMENT");post(detail,token,"/api/reply",judgement);
            ok(posts(f)==0 && Files.size(f.audit())==audit,"questions, duplicate receipts, review acceptance and notes do not contact CRM");
            JsonObject report=ScreenReviewTest.reply(f.flow(),"portal-result","CORRECTION_REPORTED"),response=post(detail,token,"/api/reply",report);
            ok(InquiryReflectionTest.crm(response).equals("VERIFIED") && posts(f)==1,"portal human result must reach the existing same-Case CRM reflection/readback path");
            JsonObject summary=response.getAsJsonObject("view").getAsJsonObject("summary");ok(VocIntake.string(summary,"status").equals("WAITING_HUMAN") && !NextAction.bool(summary,"resolved") && VocIntake.string(summary,"customer_response_status").equals("NOT_SENT"),"reflection of an unconfirmed report is not resolution or sending/closing");
            var adapter=new SalesforceAdapter(f.registry(),f.scope(),SalesforceAdapter.SfReader.forTest(f.scope(),f.fake()));JsonObject shown=adapter.show(),expected=SalesforceAdapter.policyPayload(f.scope(),shown.getAsJsonObject("business_result"));
            JsonObject comment=Investigator.read(f.sfState()).getAsJsonArray("comments").get(0).getAsJsonObject();for(String key:List.of("ParentId","CommentBody","IsPublished")) ok(comment.get(key).equals(expected.get(key)),"independent readback contains exact same-Case payload: "+key);
            audit=Files.size(f.audit());long gets=ScreenReviewTest.http(f.flow(),"GET");String journal=VocWorkflow.digest(f.flow().resolve("screen-review.json"));
            post(detail,token,"/api/reply",report);post(detail,token,"/api/reply",q);open(portal,"500000000000001");InquiryPortalTest.request(detail,"GET","/api/view",null,null,null);
            ok(posts(f)==1 && audit==Files.size(f.audit()) && gets==ScreenReviewTest.http(f.flow(),"GET") && journal.equals(VocWorkflow.digest(f.flow().resolve("screen-review.json"))),"duplicates and GET after reflection do not query, post or process again");
            String otherStatus=VocIntake.string(InquiryPortalTest.json(InquiryPortalTest.request(other,"GET","/api/view",null,null,null)).getAsJsonObject("crm_reflection"),"status");
            ok(otherStatus.equals("NOT_CONNECTED") && independentBefore.equals(InquiryCatalogTest.hashes(independent)),"unconfigured independent Case remains disconnected and unchanged");
            String csrf=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));
            for(String key:List.of("scope","registry","execution_policy","reviewer","url")) {JsonObject injection=InquiryPortalTest.payload("case_identity","500000000000001");injection.addProperty(key,"injected");ok(InquiryPortalTest.request(base,"POST","/api/open",injection,csrf,base).statusCode()==403,"browser cannot select reflection configuration: "+key);}
        }
        closed(base);closed(detail);closed(other);JsonObject after=VocWorkflow.load(f.flow());for(String key:List.of("workflow_id","inquiry_id","work_id","action_id","ai_calls")) ok(before.get(key).equals(after.get(key)),"original binding/model count preserved: "+key);
        ok(backend.equals(VocWorkflow.digest(WorkflowTest.orderBackend(f.flow()).resolve("service.json"))) && display.equals(VocWorkflow.digest(f.flow().resolve("display/display.json"))) && ScreenReviewTest.http(f.flow(),"POST")==1,"human result only reads existing sources; no filter change or business POST");
        observe(f,"same-case");System.out.println("PASS portal-reflection.same-case-response-readback-passive-dedup-isolation-cleanup");
    }
    static void passive() throws Exception {
        Fixture f=fixture();try(var detail=new InquiryServer(f.flow(),"HUMAN-TEST-001",VocWorkflowTest.TOOL,bridge(f))) {
            long calls=Files.size(f.audit());JsonObject before=VocWorkflow.load(f.flow());long gets=ScreenReviewTest.http(f.flow(),"GET");
            JsonObject q=ScreenReviewTest.reply(f.flow(),"passive-question","QUESTION");post(detail.origin(),detail.token,"/api/reply",q);
            ok(posts(f)==0 && Files.size(f.audit())==calls,"question must not POST a CRM comment or query sf");
            post(detail.origin(),detail.token,"/api/accept",InquiryReflectionTest.accept(f.flow()));
            ok(posts(f)==0 && Files.size(f.audit())==calls,"review acceptance must not POST a CRM comment or query sf");
            ok(before.get("ai_calls").equals(VocWorkflow.load(f.flow()).get("ai_calls")) && gets==ScreenReviewTest.http(f.flow(),"GET"),"passive review actions do not run models or business queries");
        }
        System.out.println("PASS portal-reflection.question-accept-no-crm-or-model");
    }
    static void failure(String mode) throws Exception {
        Fixture f=fixture();String base,detail;String filter=VocWorkflow.digest(f.flow().resolve("display/display.json")),backend=VocWorkflow.digest(WorkflowTest.orderBackend(f.flow()).resolve("service.json"));
        try(var portal=configured(f)) {
            base=portal.origin();detail=open(portal,"500000000000001");String token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));post(detail,token,"/api/accept",InquiryReflectionTest.accept(f.flow()));
            JsonObject sf=Investigator.read(f.sfState());if(mode.equals("query-error"))sf.addProperty("query_error",true);else sf.addProperty("mode",mode);WorkLifecycle.persist(f.sfState(),sf);
            JsonObject report=ScreenReviewTest.reply(f.flow(),"failure-result","CORRECTION_REPORTED"),response=post(detail,token,"/api/reply",report);
            ok(InquiryReflectionTest.crm(response).equals(mode.equals("query-error")?"HELD":"RESULT_UNKNOWN"),"CRM failure remains separate from received report: "+mode);
            ok(VocIntake.string(response.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_AND_VERIFICATION_ATTEMPTED"),"received result not rolled back by CRM failure");
            int sent=posts(f);long calls=Files.size(f.audit()),gets=ScreenReviewTest.http(f.flow(),"GET");post(detail,token,"/api/reply",report);InquiryPortalTest.request(detail,"GET","/api/view",null,null,null);open(portal,"500000000000001");
            ok(calls==Files.size(f.audit()) && sent==posts(f) && gets==ScreenReviewTest.http(f.flow(),"GET"),"duplicate/open/GET after CRM failure do not automatically retry");
            if(!mode.equals("query-error")) {
                post(detail,token,"/api/reply",ScreenReviewTest.reply(f.flow(),"new-result-after-unknown","CORRECTION_REPORTED"));
                ok(sent==posts(f) && calls==Files.size(f.audit()),"a newer valid result cannot repost or auto-readback an unknown prior attempt");
            }
            ok(WorkLedger.integer(VocWorkflow.load(f.flow()),"ai_calls")==4 && ScreenReviewTest.http(f.flow(),"POST")==1,"CRM failure never reruns model/business action");
        }
        closed(base);closed(detail);ok(filter.equals(VocWorkflow.digest(f.flow().resolve("display/display.json"))) && backend.equals(VocWorkflow.digest(WorkflowTest.orderBackend(f.flow()).resolve("service.json"))),"failure tests never modify sources");observe(f,mode);System.out.println("PASS portal-reflection.failure-"+mode+"-receipt-preserved-no-repost");
    }
    static void boundary(String mode) throws Exception {
        Fixture f=fixture();String base,detail;
        if(mode.equals("expired")) {JsonObject policy=Investigator.read(f.policyFile());policy.addProperty("expires_at",java.time.Instant.now().plusSeconds(4).toString());WorkLifecycle.persist(f.policyFile(),policy);}
        try(var portal=configured(f)) {
            base=portal.origin();detail=open(portal,"500000000000001");String token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));post(detail,token,"/api/accept",InquiryReflectionTest.accept(f.flow()));
            long calls=Files.size(f.audit());String journal=VocWorkflow.digest(f.flow().resolve("screen-review.json"));
            switch(mode) {
                case "expired" -> {long millis=java.time.Duration.between(java.time.Instant.now(),java.time.Instant.parse(VocIntake.string(Investigator.read(f.policyFile()),"expires_at"))).toMillis();if(millis>=0)Thread.sleep(millis+30);}
                case "stop" -> Files.writeString(f.discovery().dir().resolve("CRM-STOP"),"synthetic stop");
                case "write-revoked" -> {JsonObject policy=Investigator.read(f.policyFile());policy.addProperty("allow_internal_comment",false);WorkLifecycle.persist(f.policyFile(),policy);}
                case "binding-changed" -> {Path p=f.registry().resolve(f.scope().key()).resolve("binding.json");JsonObject b=Investigator.read(p);b.getAsJsonObject("scope").addProperty("case_id","500000000000002");WorkLifecycle.persist(p,b);}
                case "reviewer-revoked" -> {Path p=f.flow().resolve("screen-review-policy.json");JsonObject policy=Investigator.read(p);policy.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(p,policy);}
                case "missing-fake" -> Files.move(f.fake(),f.fake().resolveSibling("preserved-fake-sf"));
                default -> throw new AssertionError(mode);
            }
            JsonObject report=ScreenReviewTest.reply(f.flow(),"boundary-result","CORRECTION_REPORTED");var response=InquiryPortalTest.request(detail,"POST","/api/reply",report,token,detail);
            if(mode.equals("reviewer-revoked")) ok(response.statusCode()==403 && journal.equals(VocWorkflow.digest(f.flow().resolve("screen-review.json"))),"unauthorized reviewer is not recorded");
            else {ok(response.statusCode()==200,"CRM hold must not reject already received result");ok(InquiryReflectionTest.crm(InquiryPortalTest.json(response)).equals("HELD"),"held CRM scope/policy shown independently: "+mode);}
            ok(posts(f)==0 && calls==Files.size(f.audit()),"policy/scope/fake boundary blocks sf entirely: "+mode);
        }
        closed(base);closed(detail);observe(f,mode);System.out.println("PASS portal-reflection.boundary-"+mode+"-zero-sf");
    }
    static void startup() throws Exception {
        for(String mode:List.of("readonly","registry","scope","duplicate","unknown","symlink","extra-field")) {
            Fixture f=fixture();JsonObject settings=Investigator.read(f.settings()),b=settings.getAsJsonArray("bindings").get(0).getAsJsonObject();
            switch(mode) {
                case "registry" -> b.addProperty("registry",f.registry().resolveSibling("other-adapter").toString());
                case "scope" -> b.getAsJsonObject("scope").addProperty("case_id","500000000000002");
                case "duplicate" -> settings.getAsJsonArray("bindings").add(b.deepCopy());
                case "unknown" -> Files.move(f.discovery().dir().resolve("discovery/jobs/500000000000001/outcome.json"),f.discovery().dir().resolve("preserved-outcome.json"));
                case "extra-field" -> b.addProperty("url","http://attacker.invalid");
                default -> { }
            }
            WorkLifecycle.persist(f.settings(),settings);
            if(mode.equals("symlink")) {Path original=f.settings().resolveSibling("original-settings.json");Files.move(f.settings(),original);Files.createSymbolicLink(f.settings(),original);}
            WorkflowTest.rejected(()->{try(var ignored=new InquiryPortal(InquiryCatalogTest.registry(f.discovery()),mode.equals("readonly")?null:"HUMAN-TEST-001",VocWorkflowTest.TOOL,f.settings(),f.fake())) {ok(ignored.server.getAddress()!=null,"server allocated");}});
            ok(Files.size(f.audit())==0 && posts(f)==0,"invalid host connection rejected before external calls: "+mode);System.out.println("PASS portal-reflection.startup-reject-"+mode);
        }
    }
    static void cli() throws Exception {
        Fixture f=fixture();List<String> command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Dvoc.tool.home="+VocWorkflowTest.TOOL,"-cp",System.getProperty("java.class.path"),"InquiryPortal","--registry",InquiryCatalogTest.registry(f.discovery()).toString(),"--reviewer","HUMAN-TEST-001","--reflection-settings",f.settings().toString()));
        Path errors=Path.of(System.getenv("TMPDIR")).resolve("portal-cli-stderr.txt");Process child=new ProcessBuilder(command).redirectError(errors.toFile()).start();var executor=java.util.concurrent.Executors.newSingleThreadExecutor();String base=null,detail=null;
        try {
            String line=executor.submit(()->new java.io.BufferedReader(new java.io.InputStreamReader(child.getInputStream(),java.nio.charset.StandardCharsets.UTF_8)).readLine()).get(15,java.util.concurrent.TimeUnit.SECONDS);ok(line!=null,"product CLI must start with host reflection settings");base=VocIntake.string(VocIntake.parseObject(line),"url");String token=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));detail=VocIntake.string(post(base,token,"/api/open",InquiryPortalTest.payload("case_identity","500000000000001")),"url");
            JsonObject view=InquiryPortalTest.json(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null));ok(VocIntake.string(view.getAsJsonObject("crm_reflection"),"source_case_id").equals(f.scope().caseId()),"production CLI actually passes configured bridge to selected detail");
            String dt=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));post(detail,dt,"/api/reply",ScreenReviewTest.reply(f.flow(),"cli-question","QUESTION"));post(detail,dt,"/api/accept",InquiryReflectionTest.accept(f.flow()));ok(Files.size(f.audit())==0 && posts(f)==0,"production startup/open/question/accept have no external CLI calls");
        } finally {child.destroy();if(!child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)) {child.destroyForcibly();ok(child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS),"owned CLI child exits");}executor.shutdownNow();}
        if(base!=null)closed(base);if(detail!=null)closed(detail);ok(!child.isAlive(),"owned subprocess cleaned up");observe(f,"cli");System.out.println("PASS portal-reflection.production-cli-startup-open-passive-no-external-cleanup");
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("passive")) {passive();return;}
        if(args.length>0 && args[0].equals("connection")) {portalConnection();return;}
        portalConnection();passive();for(String mode:List.of("lost","error","body","query-error")) failure(mode);
        for(String mode:List.of("expired","stop","write-revoked","binding-changed","reviewer-revoked","missing-fake"))boundary(mode);startup();cli();
    }
}
