import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fresh synthetic inquiries; no Salesforce, model process, or completed runtime is used. */
public final class ResolutionOperationsTest {
    static JsonObject obj(String... values) { return ResolutionWorkflow.json(values); }
    static void check(boolean value,String reason) { WorkflowTest.require(value,reason); }
    static JsonObject call(InquiryPortal portal,String route,JsonObject payload,int status) throws Exception {
        return ConsoleConnectedTest.request(portal,"POST",route,payload,status);
    }
    static JsonObject view(InquiryPortal portal,String id) throws Exception {
        for(var item:ConsoleConnectedTest.request(portal,"GET","/api/view",null,200).getAsJsonArray("cases"))
            if(item.getAsJsonObject().get("case_identity").getAsString().equals(id))return item.getAsJsonObject();
        throw new AssertionError("inquiry missing");
    }
    static String submit(InquiryPortal portal,Path root) throws Exception {
        var result=call(portal,"/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),
            "body","반품 신청 기간이 며칠인지 규정이 궁금합니다.","context_ref","order:F-ONE"),200);
        String id=result.get("case_identity").getAsString();
        for(int n=0;n<300;n++) {
            var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
            if(row.get("status").getAsString().equals("READY"))return id;
            Thread.sleep(20);
        }
        throw new AssertionError("policy inquiry not ready");
    }
    static JsonObject command(InquiryPortal portal,String id,String action,String reason) throws Exception {
        var current=view(portal,id);
        return obj("case_identity",id,"id",UUID.randomUUID().toString(),"action",action,
            "basis",current.getAsJsonObject("completion").get("basis").getAsString(),"reason",reason);
    }
    static void related() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());
            var wrong=InquiryPortal.forResolution(root,"customer-other",tool,ResolutionPortalTest.fixed())) {
            String first=submit(customer,root),second=submit(customer,root);
            var result=call(order,"/api/resolution-related",obj("order_id","F-ONE"),200);
            check(result.getAsJsonArray("inquiries").size()==2,"same order across inquiry identities");
            check(!first.equals(second),"related inquiries are not merged");
            call(wrong,"/api/resolution-related",obj("order_id","F-ONE"),403);
            check(result.getAsJsonArray("inquiries").asList().stream().noneMatch(r->r.getAsJsonObject().has("description")),"related list is minimum information");
        }
        System.out.println("PASS related: same order, independent cases, permission and minimum fields");
    }
    static void lifecycle() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())) {
            String id=submit(customer,root);
            call(order,"/api/resolution-lifecycle",command(order,id,"CLOSE_RESOLVED","정책 확인"),403);
            call(customer,"/api/resolution-lifecycle",command(order,id,"RECORD_RESULT","결과 기록"),403);
            call(order,"/api/resolution-public-reply",obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","수령 후 7일 안에 반품을 신청할 수 있습니다."),200);
            var record=command(order,id,"RECORD_RESULT","원문과 확인된 결과 기록");
            call(order,"/api/resolution-lifecycle",record,200);call(order,"/api/resolution-lifecycle",record,200);
            var close=command(order,id,"CLOSE_RESOLVED","확인·안내·기록을 대조했습니다.");
            call(order,"/api/resolution-lifecycle",close,200);call(order,"/api/resolution-lifecycle",close,200);
            var closed=view(order,id);check(closed.get("case_state").getAsString().equals("CLOSED_RESOLVED"),"explicit local closeout");
            check(!closed.get("can_public_reply").getAsBoolean(),"closed inquiry blocks new response");
            check(view(customer,id).get("customer_progress").getAsString().contains("해결 마감"),"customer progress agrees with explicit closeout");
            call(order,"/api/resolution-lifecycle",command(order,id,"REOPEN","고객의 추가 확인 요청"),200);
            check(view(order,id).get("case_state").getAsString().equals("OPEN"),"same inquiry reopened");
            check(!view(order,id).getAsJsonObject("completion").get("can_close_resolved").getAsBoolean(),"reopen needs fresh evidence and response");
            check(view(order,id).getAsJsonObject("completion").get("customer_delivery").getAsString().equals("NOT_RECORDED"),"old response is not a new response");
            check(view(customer,id).getAsJsonArray("public_replies").size()==1,"reply and original preserved");
            call(order,"/api/resolution-lifecycle",command(order,id,"CLOSE_UNRESOLVED","추가 원본 확인은 주문팀이 맡습니다."),200);
            check(view(order,id).get("case_state").getAsString().equals("CLOSED_UNRESOLVED"),"unsuccessful closeout is distinct");
        }
        System.out.println("PASS lifecycle: separate completion axes, denied premature close, idempotency and reopen");
    }
    static void recovery() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");String id;
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())) {id=submit(customer,root);}
        Path file=root.resolve("cases/"+id+".json");var old=VocInboxRunner.read(file);
        old.addProperty("status","INVESTIGATING");old.addProperty("model_started_at","2026-01-01T00:00:00Z");WorkLifecycle.persist(file,old);
        try(var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());
            var wrong=InquiryPortal.forResolution(root,"shipping",tool,ResolutionPortalTest.fixed())) {
            var request=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",view(order,id).getAsJsonObject("completion").get("basis").getAsString());
            call(wrong,"/api/resolution-recover",request,403);
            call(order,"/api/resolution-recover",request,200);call(order,"/api/resolution-recover",request,200);
            for(int n=0;n<300;n++) {if(VocInboxRunner.read(file).get("status").getAsString().equals("READY"))break;Thread.sleep(20);}
            var recovered=VocInboxRunner.read(file);check(recovered.get("status").getAsString().equals("READY"),"orphaned investigation resumes");
            check(recovered.get("model_phase").getAsInt()==2,"same recovery request schedules only once");
            check(recovered.get("body").equals(old.get("body")),"recovery preserves original");
            check(recovered.getAsJsonArray("model_history").size()>old.getAsJsonArray("model_history").size(),"prior observations preserved");
            check(Files.notExists(root.resolve("systems/customer-inbox/"+id+".json")),"investigation recovery does not deliver guidance");
        }
        System.out.println("PASS recovery: owner-only orphan recovery, durable request identity, no new guidance");
    }
    static void stopActive() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        var fixed=ResolutionPortalTest.fixed();var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{entered.countDown();release.await();return fixed.model().decide(input);});
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model);
            var order=InquiryPortal.forResolution(root,"order",tool,model)) {
            var created=call(customer,"/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),"body","반품 신청 기간이 며칠인지 규정이 궁금합니다."),200);
            String id=created.get("case_identity").getAsString();check(entered.await(5,java.util.concurrent.TimeUnit.SECONDS),"fixed model entered");
            var request=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",view(order,id).getAsJsonObject("completion").get("basis").getAsString());
            call(order,"/api/resolution-recover",request,403);
            call(order,"/api/resolution-lifecycle",command(order,id,"STOP","중지 뒤의 늦은 결과를 적용하지 않습니다."),200);release.countDown();
            Path file=root.resolve("cases/"+id+".json");
            for(int n=0;n<300;n++){if(VocInboxRunner.read(file).get("status").getAsString().equals("HELD"))break;Thread.sleep(20);}
            var saved=VocInboxRunner.read(file);check(saved.get("case_stopped").getAsBoolean(),"late model write preserves stop");
            check(saved.getAsJsonArray("lifecycle").size()==1 && saved.get("status").getAsString().equals("HELD"),"stop history and held investigation preserved");
            check(!saved.has("operation"),"late response never sends an action");
        }finally{release.countDown();}
        System.out.println("PASS active investigation: live lease blocks duplicate recovery and late response respects stop");
    }
    static void crashChild(Path root) throws Exception {
        var blocked=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            Files.writeString(root.resolve("child-blocked"),"blocked");Thread.sleep(20000);throw new IllegalArgumentException("child deadline");
        });
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",WorkflowTest.ROOT.resolve("tools/voc-intake"),blocked)) {
            var created=call(customer,"/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),"body","반품 신청 기간이 며칠인지 규정이 궁금합니다."),200);
            Files.writeString(root.resolve("child-case"),created.get("case_identity").getAsString());Thread.sleep(20000);
        }
    }
    static void crashRecovery() throws Exception {
        Path root=ResolutionPortalTest.fixture();
        var command=List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver",
            "-Dvoc.root="+WorkflowTest.ROOT,"-cp",System.getProperty("java.class.path"),"ResolutionOperationsTest","crash-child",root.toString());
        var process=new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(root.resolve("child-output.txt").toFile()).start();
        try {
            for(int n=0;n<400 && (!Files.exists(root.resolve("child-blocked")) || !Files.exists(root.resolve("child-case")));n++)Thread.sleep(20);
            check(Files.exists(root.resolve("child-case")) && Files.exists(root.resolve("child-blocked")),"child persisted investigation before kill");
            String id=Files.readString(root.resolve("child-case"));process.destroyForcibly();check(process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS),"child terminated");
            try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
                check(flow.recoverPending(flow.actor("order"))==1,"new process owner recovers orphan lease");
                Path file=root.resolve("cases/"+id+".json");
                for(int n=0;n<300;n++){if(VocInboxRunner.read(file).get("status").getAsString().equals("READY"))break;Thread.sleep(20);}
                var saved=VocInboxRunner.read(file);check(saved.get("status").getAsString().equals("READY") && saved.get("model_phase").getAsInt()==2,"same persisted inquiry resumes after actual process death");
                check(!saved.has("operation"),"crash recovery does not deliver customer guidance");
            }
        }finally{if(process.isAlive())process.destroyForcibly();}
        System.out.println("PASS real child process termination: persisted inquiry and OS lease recovery");
    }
    static void budget() throws Exception {
        Path root=ResolutionPortalTest.fixture();var policy=obj("version","budget-test-v1","not_after",java.time.Instant.now().plusSeconds(120).toString());
        policy.addProperty("synthetic",true);policy.addProperty("max_model_calls",1);WorkLifecycle.persist(root.resolve("automation-budget.json"),policy);
        var row=obj("id",UUID.randomUUID().toString());ResolutionBudget.reserve(root,row);
        HumanReviewTest.rejected(()->ResolutionBudget.reserve(root,row));
        var ledger=VocInboxRunner.read(root.resolve("automation-budget-ledger.json"));check(ledger.getAsJsonObject("counts").get(ReviewLedger.hash("budget-test-v1")).getAsInt()==1,"exhausted budget does not increment or launch model");
        policy.addProperty("not_after",java.time.Instant.now().minusSeconds(1).toString());WorkLifecycle.persist(root.resolve("automation-budget.json"),policy);HumanReviewTest.rejected(()->ResolutionBudget.reserve(root,row));
        System.out.println("PASS durable budget: reserve before call, limit and expiry block further calls");
    }
    static void resultSystems() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");String id;
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())){id=submit(customer,root);}
        Path file=root.resolve("cases/"+id+".json");
        try(var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())) {
            call(order,"/api/resolution-public-reply",obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","공식 가상 반품 기준을 확인했습니다."),200);
            var row=VocInboxRunner.read(file);row.add("crm_source",obj("case_id","SYNTHETIC-CASE-ONLY"));WorkLifecycle.persist(file,row);
            call(order,"/api/resolution-public-reply",obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","CRM 연결 없이 새 답변을 등록하면 안 됩니다."),403);
            call(order,"/api/resolution-lifecycle",command(order,id,"RECORD_RESULT","로컬 결과 기록"),200);
            check(view(order,id).getAsJsonObject("completion").get("result_record").getAsString().equals("LOCAL_ONLY"),"CRM inquiry local copy is not CRM reflection");
            call(order,"/api/resolution-lifecycle",command(order,id,"CLOSE_RESOLVED","실제 반영을 주장하면 안 됩니다."),403);
            var policy=obj("system","SYNTHETIC_CRM");policy.addProperty("synthetic",true);WorkLifecycle.persist(root.resolve("result-system-policy.json"),policy);
            call(order,"/api/resolution-lifecycle",command(order,id,"RECORD_RESULT","별도 가상 CRM 결과를 기록하고 다시 조회"),200);
            var completion=view(order,id).getAsJsonObject("completion");check(completion.get("result_record").getAsString().equals("VERIFIED") && completion.get("actual_salesforce").getAsString().equals("NOT_CALLED"),"synthetic CRM is explicitly separate from actual Salesforce");
            Path receipt=root.resolve("systems/inquiry-results/"+id+"/SYNTHETIC_CRM/"+ResolutionOperations.resultBasis(VocInboxRunner.read(file))+".json");
            Files.writeString(receipt,"{broken");check(!view(order,id).getAsJsonObject("completion").get("can_close_resolved").getAsBoolean(),"corrupt result receipt blocks closeout without hiding inquiry");
            call(order,"/api/resolution-lifecycle",command(order,id,"CLOSE_RESOLVED","손상된 기록으로 마감 금지"),403);
        }
        System.out.println("PASS result systems: local vs synthetic CRM separate, no actual Salesforce, corrupt receipt cannot close");
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("crash-child")){crashChild(Path.of(args[1]));return;}
        if(args.length==0||args[0].equals("related"))related();
        if(args.length==0||args[0].equals("lifecycle"))lifecycle();
        if(args.length==0||args[0].equals("recovery"))recovery();
        if(args.length==0||args[0].equals("stop"))stopActive();
        if(args.length==0||args[0].equals("crash"))crashRecovery();
        if(args.length==0||args[0].equals("budget"))budget();
        if(args.length==0||args[0].equals("result-systems"))resultSystems();
    }
}
