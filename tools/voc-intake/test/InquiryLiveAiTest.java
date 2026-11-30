import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Synthetic child processes and transports only; never invokes Hermes inference. */
public final class InquiryLiveAiTest {
    static void ok(boolean value,String why){WorkflowTest.require(value,why);}
    static void isolation() throws Exception {
        Path dir=WorkflowTest.scratch();
        var result=VocIntake.callHermes(List.of("/bin/sh","-c","printf '%s' \"${VOC_ISOLATION_SENTINEL-unset}\"; test -n \"$HERMES_HOME\""),dir,Duration.ofSeconds(5));
        ok(result.exitCode()==0 && !result.timedOut(),"synthetic subprocess runs with current profile");
        ok(Files.readString(dir.resolve("stdout.jsonl")).equals("unset"),"production AI subprocess must not inherit unrelated parent credentials/sentinel");
        System.out.println("PASS live-ai.actual-production-process-environment-isolation");
    }
    static JsonObject policy(Path flow) throws Exception {
        JsonObject p=new JsonObject();p.addProperty("schema_version",1);p.addProperty("approved_synthetic",true);
        p.addProperty("profile_home",System.getenv("HERMES_HOME"));p.addProperty("expires_at",Instant.now().plusSeconds(3600).toString());
        p.addProperty("stop_file",flow.getParent().resolve("AI-STOP").toString());p.addProperty("max_model_calls",3);
        JsonArray a=new JsonArray();JsonObject b=new JsonObject();b.addProperty("workflow_dir",flow.toString());b.addProperty("input_sha256",VocWorkflow.digest(flow.resolve("input.json")));a.add(b);p.add("bindings",a);return p;
    }
    static VocIntake.Transport transport(Path policy,VocIntake.Transport underlying) throws Exception {
        try {return (VocIntake.Transport)Class.forName("InquiryReviewAi").getDeclaredMethod("connect",Path.class,VocIntake.Transport.class).invoke(null,policy,underlying);}
        catch(ClassNotFoundException missing){throw new AssertionError("host-approved real review AI connection is missing",missing);}
    }
    static void connection() throws Exception {
        Path flow=InquiryHumanResponseIntegrationTest.fixture(),p=flow.getParent().resolve("ai-policy.json");WorkLifecycle.persist(p,policy(flow));int[] calls={0};var base=VocWorkflowTest.model();
        var model=transport(p,(a,b,t)->{calls[0]++;return base.call(a,b,t);});
        try(var server=new InquiryServer(flow,InquiryHumanResponseIntegrationTest.ACTOR,VocWorkflowTest.TOOL,null,null,model)) {
            JsonObject request=InquiryHumanResponseIntegrationTest.get(server).getAsJsonObject("summary").getAsJsonObject("review_request");
            InquiryHumanResponseIntegrationTest.post(server,"/api/accept",InquiryHumanResponseIntegrationTest.accept(request));
            InquiryHumanResponseIntegrationTest.post(server,"/api/reply",HumanReviewTest.reply(request,"host-q","AMOUNT_REVIEW","QUESTION"));
            CustomerDraftTest.post(server,CustomerDraftTest.edit(server,"검토 중입니다."));
            ok(calls[0]==0,"GET/accept/question/draft do not start AI");
            InquiryHumanResponseIntegrationTest.correct(flow,false);
            InquiryHumanResponseIntegrationTest.post(server,"/api/reply",HumanReviewTest.reply(request,"host-amount","AMOUNT_REVIEW","CORRECTION_REPORTED"));
            ok(calls[0]==0,"partial report does not start AI");InquiryHumanResponseIntegrationTest.correct(flow,true);
            JsonObject report=HumanReviewTest.reply(request,"host-currency","CURRENCY_REVIEW","CORRECTION_REPORTED");
            JsonObject result=InquiryHumanResponseIntegrationTest.post(server,"/api/reply",report);
            ok(calls[0]==3 && VocIntake.string(result.getAsJsonObject("receipt"),"receipt_state").equals("READ_ONLY_NEXT_ACTION_RECORDED"),"approved host connection resumes real product path once");
            InquiryHumanResponseIntegrationTest.post(server,"/api/reply",report);InquiryHumanResponseIntegrationTest.get(server);
            ok(calls[0]==3 && ScreenReviewTest.http(flow,"POST")==1,"duplicate and GET preserve the single authorized send");
        }
        System.out.println("PASS live-ai.host-bound-payment-readonly-resume-and-no-repeat");
    }
    static void cliStartup(String main,List<String> args,Path flow) throws Exception {
        Path d=WorkflowTest.scratch();List<String> command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Dvoc.tool.home="+VocWorkflowTest.TOOL,"-cp",System.getProperty("java.class.path"),main));command.addAll(args);
        Process process=new ProcessBuilder(command).redirectOutput(d.resolve("startup.json").toFile()).redirectError(d.resolve("stderr.txt").toFile()).start();
        try {
            long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
            while(process.isAlive() && Files.size(d.resolve("startup.json"))==0 && System.nanoTime()<end) Thread.sleep(25);
            String output=Files.readString(d.resolve("startup.json"));
            ok(!output.isBlank(),"product "+main+" CLI must accept explicit host --review-ai-policy and open without AI: "+Files.readString(d.resolve("stderr.txt")));
            String url=VocIntake.string(VocIntake.parseObject(output),"url");
            ok(url.startsWith("http://127.0.0.1:"),"loopback only");
            ok(!Files.exists(flow.resolve("runs/review-ai-call-1.json")),"startup must not call live model");
        } finally {process.destroy();if(!process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS)){process.destroyForcibly();process.waitFor();}}
    }
    static void cli() throws Exception {
        Path flow=InquiryHumanResponseIntegrationTest.fixture(),p=flow.getParent().resolve("host-policy.json");WorkLifecycle.persist(p,policy(flow));
        cliStartup("InquiryScreen",List.of("serve","--workflow-dir",flow.toString(),"--reviewer",InquiryHumanResponseIntegrationTest.ACTOR,"--review-ai-policy",p.toString()),flow);
        var f=InquiryPortalReflectionTest.fixture();p=f.discovery().dir().resolve("host-policy.json");WorkLifecycle.persist(p,policy(f.flow()));
        cliStartup("InquiryPortal",List.of("--registry",InquiryCatalogTest.registry(f.discovery()).toString(),"--reviewer","HUMAN-TEST-001","--review-ai-policy",p.toString()),f.flow());
        System.out.println("PASS live-ai.product-detail-and-portal-cli-optin-startup-zero-ai");
    }
    static void lateStop() throws Exception {
        Path flow=InquiryHumanResponseIntegrationTest.fixture(),p=flow.getParent().resolve("ai-policy.json");JsonObject authorization=policy(flow);WorkLifecycle.persist(p,authorization);int[] calls={0};var base=VocWorkflowTest.model();
        var model=transport(p,(a,b,t)->{var result=base.call(a,b,t);if(++calls[0]==3) Files.writeString(Path.of(VocIntake.string(authorization,"stop_file")),"host stopped during final model call");return result;});
        try(var s=new InquiryServer(flow,InquiryHumanResponseIntegrationTest.ACTOR,VocWorkflowTest.TOOL,null,null,model)) {
            JsonObject r=InquiryHumanResponseIntegrationTest.get(s).getAsJsonObject("summary").getAsJsonObject("review_request");InquiryHumanResponseIntegrationTest.post(s,"/api/accept",InquiryHumanResponseIntegrationTest.accept(r));InquiryHumanResponseIntegrationTest.correct(flow,false);InquiryHumanResponseIntegrationTest.correct(flow,true);
            JsonObject reply=InquiryHumanResponseIntegrationTest.allReport(r,"late-stop"),out=InquiryHumanResponseIntegrationTest.post(s,"/api/reply",reply);
            ok(VocIntake.string(out.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_FOLLOWUP_HELD_NO_RETRY"),"host stop during model call must reject late result without losing receipt");
            InquiryHumanResponseIntegrationTest.post(s,"/api/reply",reply);ok(calls[0]==3,"late stop does not retry model");
        }
        System.out.println("PASS live-ai.host-stop-during-last-call-holds-late-result");
    }
    static void held(String mode) throws Exception {
        Path flow=InquiryHumanResponseIntegrationTest.fixture(),p=flow.getParent().resolve("ai-policy.json");JsonObject authorization=policy(flow);if(mode.equals("budget"))authorization.addProperty("max_model_calls",1);WorkLifecycle.persist(p,authorization);int[] calls={0};var base=VocWorkflowTest.model();
        var model=transport(p,(a,b,t)->{calls[0]++;var result=base.call(a,b,t);
            if(mode.equals("timeout"))return new VocIntake.CallResult(-1,true);
            if(mode.equals("changed-policy"))Files.writeString(p,Files.readString(p)+"\n");
            if(mode.equals("late-revocation")){JsonObject rights=Investigator.read(flow.resolve("review-policy.json"));rights.add("service_permissions",new JsonArray());WorkLifecycle.persist(flow.resolve("review-policy.json"),rights);}
            return result;
        });
        if(mode.equals("stopped"))Files.writeString(Path.of(VocIntake.string(authorization,"stop_file")),"stop");
        try(var s=new InquiryServer(flow,InquiryHumanResponseIntegrationTest.ACTOR,VocWorkflowTest.TOOL,null,null,model)) {
            JsonObject r=InquiryHumanResponseIntegrationTest.get(s).getAsJsonObject("summary").getAsJsonObject("review_request");InquiryHumanResponseIntegrationTest.post(s,"/api/accept",InquiryHumanResponseIntegrationTest.accept(r));InquiryHumanResponseIntegrationTest.correct(flow,false);InquiryHumanResponseIntegrationTest.correct(flow,true);
            JsonObject report=InquiryHumanResponseIntegrationTest.allReport(r,"held-"+mode),out=InquiryHumanResponseIntegrationTest.post(s,"/api/reply",report);
            ok(VocIntake.string(out.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_FOLLOWUP_HELD_NO_RETRY"),"failure preserves received report: "+mode);
            int count=calls[0];if(!mode.equals("late-revocation")){InquiryHumanResponseIntegrationTest.post(s,"/api/reply",report);InquiryHumanResponseIntegrationTest.get(s);}
            ok(calls[0]==count && count==(mode.equals("stopped")?0:1) && ScreenReviewTest.http(flow,"POST")==0,"held receipt never repeats AI or orders: "+mode);
        }
        System.out.println("PASS live-ai."+mode+"-receipt-held-no-retry");
    }
    static void preparedFixture() throws Exception {
        JsonObject meta=InquiryLiveAiFixture.prepare("payment");
        Path flow=Path.of(VocIntake.string(meta,"workflow")),other=Path.of(VocIntake.string(meta,"independent_workflow"));var before=InquiryCatalogTest.hashes(other);
        VocIntake.Transport model=transport(Path.of(VocIntake.string(meta,"ai_policy")),VocWorkflowTest.model());
        try(var portal=new InquiryPortal(Path.of(VocIntake.string(meta,"registry")),"HUMAN-TEST-001",VocWorkflowTest.TOOL,Path.of(VocIntake.string(meta,"reflection_settings")),Path.of(VocIntake.string(meta,"fake_sf")),model)) {
            String detail=InquiryPortalReflectionTest.open(portal,"500000000000001"),token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));
            JsonObject r=InquiryPortalTest.json(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null)).getAsJsonObject("summary").getAsJsonObject("review_request");
            ok(VocIntake.string(r,"acceptance_status").equals("PENDING") && r.getAsJsonArray("replies").isEmpty(),"prepared browser fixture starts BEFORE acceptance and replies");
            InquiryPortalReflectionTest.post(detail,token,"/api/accept",InquiryHumanResponseIntegrationTest.accept(r));InquiryHumanResponseIntegrationTest.correct(flow,false);InquiryHumanResponseIntegrationTest.correct(flow,true);
            JsonObject out=InquiryPortalReflectionTest.post(detail,token,"/api/reply",InquiryHumanResponseIntegrationTest.allReport(r,"fixture-final"));
            ok(InquiryReflectionTest.crm(out).equals("VERIFIED") && VocIntake.string(out.getAsJsonObject("receipt"),"receipt_state").equals("READ_ONLY_NEXT_ACTION_RECORDED"),"fresh full-journey fixture connects same Case fake CRM and bounded AI seam");
            ok(before.equals(InquiryCatalogTest.hashes(other)),"independent prepared inquiry unchanged");
            ok(ScreenReviewTest.http(flow,"POST")==1 && Investigator.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,
                    "prepared synthetic order is received exactly once after payment verification");
        }
        System.out.println("PASS live-ai.fresh-journey-fixture-unaccepted-fixed-fake-crm-isolation");
    }
    static void policyBoundaries() throws Exception {
        Path flow=InquiryHumanResponseIntegrationTest.fixture(),p=flow.getParent().resolve("invalid-policy.json");
        for(String kind:List.of("expired","profile","input","unapproved","cap","unknown-option")) {
            JsonObject a=policy(flow);
            switch(kind){case "expired" -> a.addProperty("expires_at","2020-01-01T00:00:00Z");case "profile" -> a.addProperty("profile_home",flow.toString());case "input" -> a.getAsJsonArray("bindings").get(0).getAsJsonObject().addProperty("input_sha256","bad-token");case "unapproved" -> a.addProperty("approved_synthetic",false);case "cap" -> a.addProperty("max_model_calls",4);default -> a.addProperty("model","browser-selected");}
            WorkLifecycle.persist(p,a);WorkflowTest.rejected(()->InquiryReviewAi.connect(p,(x,y,t)->{throw new AssertionError("invalid host policy invoked model");}));
        }
        ok(InquiryReviewAi.selected(Map.of())==InquiryServer.NO_MODEL,"no opt-in retains safe default");
        WorkLifecycle.persist(p,policy(flow));var transport=InquiryReviewAi.connect(p,(x,y,t)->{throw new AssertionError("unbound flow invoked model");});
        Path outside=WorkflowTest.scratch();WorkflowTest.rejected(()->transport.call(List.of("not-executed"),outside,Duration.ofSeconds(180)));
        System.out.println("PASS live-ai.host-policy-expiry-profile-scope-input-cap-default-rejection");
    }
    public static void main(String[] args)throws Exception {isolation();connection();cli();lateStop();for(String mode:List.of("budget","timeout","changed-policy","stopped","late-revocation"))held(mode);preparedFixture();policyBoundaries();}
}
