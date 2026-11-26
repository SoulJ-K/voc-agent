import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fresh synthetic inquiry, actual detail HTTP; no humanFix, live AI or real sf. */
public final class DraftCloseoutIntegrationTest {
    static final String ACTOR="HUMAN-TEST-001";
    static void check(boolean yes,String why) {if(!yes)throw new AssertionError(why);}
    static JsonObject get(InquiryServer s) throws Exception {
        var response=InquirySummaryTest.http(s,"GET","/api/view",null,null,null);
        check(response.statusCode()==200,"detail read must succeed: "+response.body());
        check(response.headers().firstValue("Cache-Control").orElse("").equals("no-store"),"private assessment is no-store");
        return VocIntake.parseObject(response.body());
    }
    static String state(JsonObject v,String key) {return VocIntake.string(v.getAsJsonObject("closeout_assessment").getAsJsonObject(key),"status");}
    static void detail() throws Exception {
        Path flow=ScreenReviewTest.fixture();var before=InquirySummaryTest.fingerprint(flow);
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            JsonObject v=get(s);check(v.has("closeout_assessment"),"same authorized detail GET must connect closeout assessment");
            check(state(v,"customer_draft").equals("UNSAVED"),"real draft version zero must be UNSAVED, not NOT_CONNECTED");
            check(state(v,"symptom").equals("UNRESOLVED") && state(v,"crm_reflection").equals("NOT_CONNECTED"),"independent axes connected");
            check(before.equals(InquirySummaryTest.fingerprint(flow)),"assessment and draft read are strictly non-mutating");
        }
        System.out.println("PASS draft-closeout.detail-http-connected-unsaved-readonly");
    }
    static void crm() throws Exception {
        var f=InquiryCloseoutCrmTest.fixture("verified");
        try(var s=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy()))) {
            JsonObject v=get(s);check(state(v,"crm_reflection").equals("VERIFIED"),"same detail assessment must reuse stored CRM readback instead of NOT_CONNECTED");
            check(v.getAsJsonObject("crm_reflection").get("last_verified_at").isJsonNull(),"missing external observation time must never use reflection mtime");
        }
        System.out.println("PASS draft-closeout.crm-same-assessment-stored-readback-no-mtime");
    }
    static void noWriteBridge() throws Exception {
        var f=InquiryCloseoutCrmTest.fixture("verified");Path entry=f.registry().resolve(f.scope().key());
        Files.delete(entry.resolve(".adapter.lock"));Files.delete(entry.resolve(".write.lock"));
        var before=InquirySummaryTest.fingerprint(f.dir());
        try(var s=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy()))) {
            get(s);check(before.equals(InquirySummaryTest.fingerprint(f.dir())),"CRM startup and detail GET must not create show locks, pin, query sf or mutate stored evidence");
            var p=CustomerDraftTest.edit(s,"이 문의의 검토 중 안내 문장");check(CustomerDraftTest.post(s,p)==200,"save local draft with connected CRM");
            var after=InquirySummaryTest.fingerprint(f.dir());after.keySet().removeIf(k->k.contains("/customer-drafts/"));check(before.equals(after),"draft save must not create CRM locks or invoke reflect");
        }
        System.out.println("PASS draft-closeout.crm-startup-get-save-no-show-lock-or-write");
    }
    static void journey() throws Exception {
        Path flow=ScreenReviewTest.fixture();JsonObject original=VocWorkflow.load(flow);long posts=ScreenReviewTest.http(flow,"POST");
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            check(state(get(s),"customer_draft").equals("UNSAVED"),"GET before first save");
            InquiryReflectionTest.post(s,"/api/accept",InquiryReflectionTest.accept(flow));
            JsonObject saved=CustomerDraftTest.edit(s,"확인된 접수 사실을 안내하고 표시 문제는 확인 중입니다.");
            check(CustomerDraftTest.post(s,saved)==200 && state(get(s),"customer_draft").equals("SAVED"),"edit-save-readback connects assessment");
            try(var reopened=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
                JsonObject v=get(reopened);check(v.getAsJsonObject("customer_draft").get("text").equals(saved.get("text")),"reopen exact saved text");
                check(VocIntake.string(v.getAsJsonObject("closeout_assessment").getAsJsonObject("customer_draft"),"review_approval").equals("NOT_RECORDED"),"save is not review approval");
            }
            long reads=ScreenReviewTest.http(flow,"GET");String basis=VocIntake.string(get(s).getAsJsonObject("customer_draft"),"basis");
            for(String kind:List.of("QUESTION","JUDGEMENT")) {
                JsonObject ack=InquiryReflectionTest.post(s,"/api/reply",ScreenReviewTest.reply(flow,"integration-"+kind,kind));
                check(state(ack.getAsJsonObject("view"),"customer_draft").equals("SAVED") && basis.equals(VocIntake.string(get(s).getAsJsonObject("customer_draft"),"basis")),"question/note alone is not stale: "+kind);
            }
            check(reads==ScreenReviewTest.http(flow,"GET"),"question/note/assessment do not query business sources");
            JsonObject prior=CustomerDraftTest.edit(s,"이전 사실을 바탕으로 편집 중인 문장");
            JsonObject ack=InquiryReflectionTest.post(s,"/api/reply",ScreenReviewTest.reply(flow,"integration-uncorrected-report","CORRECTION_REPORTED"));
            check(ack.has("receipt") && state(ack.getAsJsonObject("view"),"customer_draft").equals("REVIEW_REQUIRED"),"actual independent verification change requires draft review");
            check(CustomerDraftTest.post(s,prior)==409,"fact change refuses old edit instead of overwriting");
            JsonObject v=get(s);check(!NextAction.bool(v.getAsJsonObject("summary"),"resolved") && state(v,"case_closeout").equals("UNKNOWN") && state(v,"customer_delivery").equals("UNKNOWN"),"save/report do not send, solve or close");
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("draft-closeout-http-view.json"),v);
            Path ledger=flow.resolve("customer-drafts/versions.json");Files.writeString(ledger,"{unreadable synthetic draft ledger");
            v=get(s);check(state(v,"customer_draft").equals("UNAVAILABLE") && v.has("customer_draft_error") && NextAction.bool(v.getAsJsonObject("actions"),"question"),"draft-only unavailable does not block inquiry or responses");
            Path policy=flow.resolve("screen-review-policy.json");JsonObject p=Investigator.read(policy);p.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(policy,p);
            check(!get(s).has("customer_draft") && CustomerDraftTest.post(s,prior)==403,"current editor permission revoked");
            p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(policy,p);
            var denied=InquirySummaryTest.http(s,"GET","/api/view",null,null,null);check(denied.statusCode()==403 && !denied.body().contains("closeout_assessment") && !denied.body().contains("확인된 접수 사실"),"current READ denial has no past assessment or draft content");
        }
        check(posts==ScreenReviewTest.http(flow,"POST") && original.get("ai_calls").equals(VocWorkflow.load(flow).get("ai_calls")),"no extra order POST or AI calls");
        System.out.println("PASS draft-closeout.http-save-reopen-notes-fact-change-conflict-unavailable-current-read "+flow);
    }
    static void crmStatuses() throws Exception {
        for(String mode:List.of("unreflected","unknown","held","stale")) {
            var f=InquiryCloseoutCrmTest.fixture(mode.equals("stale")?"verified":mode);if(mode.equals("stale"))InquiryCloseoutCrmTest.stale(f);
            var before=InquirySummaryTest.fingerprint(f.dir());
            try(var s=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy()))) {
                JsonObject v=get(s);String expected=switch(mode){case "unreflected"->"NOT_REFLECTED";case "unknown"->"RESULT_UNKNOWN";case "held"->"HELD";default->"STALE_REFLECTION";};
                check(state(v,"crm_reflection").equals(expected) && VocIntake.string(v.getAsJsonObject("crm_reflection"),"status").equals(expected),"same status in assessment and existing reflection: "+mode);
                check(v.getAsJsonObject("crm_reflection").get("last_verified_at").isJsonNull() && before.equals(InquirySummaryTest.fingerprint(f.dir())),"all CRM stored statuses are read-only, no mtime: "+mode);
            }
            System.out.println("PASS draft-closeout.crm-status-"+mode);
        }
    }
    static void draftLinkQuarantine() throws Exception {
        Path flow=ScreenReviewTest.fixture();
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            check(CustomerDraftTest.post(s,CustomerDraftTest.edit(s,"초안 링크 경계용 가상 문장"))==200,"prepare draft ledger");
            Path ledger=flow.resolve("customer-drafts/versions.json"),preserved=ledger.resolveSibling("preserved.json");Files.move(ledger,preserved);Files.createSymbolicLink(ledger,preserved);
            JsonObject v=get(s);check(state(v,"customer_draft").equals("UNAVAILABLE") && v.has("customer_draft_error") && !v.has("customer_draft"),"draft ledger link is quarantined locally, not followed or fatal to inquiry READ");
        }
        System.out.println("PASS draft-closeout.draft-link-unavailable-inquiry-stays-readable");
    }
    static void browserServe() throws Exception {
        var f=InquiryCloseoutCrmTest.fixture("verified");
        var bridge=new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy(),SalesforceAdapter.SfReader.forTest(f.scope(),f.transport().sf()),f.transport().sf());
        try(var s=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,bridge)) {
            JsonObject v=get(s),meta=new JsonObject();meta.addProperty("url",s.origin());meta.addProperty("workflow_directory",f.flow().toString());meta.addProperty("fixture_directory",f.dir().toString());meta.addProperty("mode","NEW_SYNTHETIC_ONLY_FAKE_SF_NO_LIVE_AI_NO_FILTER_CHANGE");meta.add("workflow_id",v.getAsJsonObject("inquiry").get("workflow_id"));
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("draft-closeout-browser-meta.json"),meta);System.out.println(meta);System.out.flush();new java.util.concurrent.CountDownLatch(1).await();
        }
    }
    static void startupIntegrity() throws Exception {
        var f=InquiryCloseoutCrmTest.fixture("verified");Path file=f.registry().resolve(f.scope().key()).resolve("binding.json");JsonObject changed=Investigator.read(file);changed.getAsJsonObject("source_original").addProperty("Subject","tampered synthetic original");WorkLifecycle.persist(file,changed);
        boolean denied=false;try {new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy());}catch(IllegalArgumentException expected){denied=true;}
        check(denied,"pure startup must retain original adapter binding/source integrity validation without show locks");System.out.println("PASS draft-closeout.startup-retains-source-binding-integrity");
    }
    static void p2DraftCrm(boolean reopen) throws Exception {
        var f=InquiryCloseoutCrmTest.fixture("verified");
        try(var existing=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy()))) {
            check(state(get(existing),"crm_reflection").equals("VERIFIED"),"P2 precondition: valid connected CRM stored readback");
            check(CustomerDraftTest.post(existing,CustomerDraftTest.edit(existing,"P2 가상 고객 초안"))==200,"P2 precondition: saved draft");
            Path ledger=f.flow().resolve("customer-drafts/versions.json"),preserved=ledger.resolveSibling("preserved.json");Files.move(ledger,preserved);Files.createSymbolicLink(ledger,preserved);
            var before=InquirySummaryTest.fingerprint(f.dir());JsonObject v;
            if(reopen) {
                try(var fresh=new InquiryServer(f.flow(),ACTOR,VocWorkflowTest.TOOL,new InquiryReflection(f.flow(),f.scope(),f.registry(),f.policy()))) {v=get(fresh);}
                catch(IllegalArgumentException rejected) {throw new AssertionError("P2 draft-only ledger link must not reject a new connected server startup",rejected);}
            } else v=get(existing);
            check(state(v,"customer_draft").equals("UNAVAILABLE") && !v.has("customer_draft") && v.has("customer_draft_error"),"P2 draft-only ledger remains unavailable");
            check(state(v,"crm_reflection").equals("VERIFIED"),"P2 draft-only ledger link must not turn valid stored CRM readback into HELD");
            check(before.equals(InquirySummaryTest.fingerprint(f.dir())),"P2 quarantine GET/startup must not write, repair, query or send");
            check(VocIntake.string(f.adapter().readStored(f.flow(),f.policy()),"reflection_status").equals("VERIFIED"),"P2 strict stored CRM read keeps validated readback");
            Path entry=f.registry().resolve(f.scope().key()),drafts=f.flow().resolve(CustomerDraft.DIRECTORY);
            check(SalesforceConnection.businessEvidencePaths(entry,f.flow(),8192).stream().noneMatch(path->path.startsWith(drafts)),"P2 draft-only subtree is not traversed or returned as business evidence");
            JsonObject binding=Investigator.read(entry.resolve("binding.json"));Path shadow=f.flow().resolve("customer-drafts-shadow");Files.createDirectory(shadow);Files.createSymbolicLink(shadow.resolve("versions.json"),preserved);
            WorkflowTest.rejected(()->SalesforceConnection.checkedFlow(entry,binding));WorkflowTest.rejected(()->f.adapter().readStored(f.flow(),f.policy()));
            // Only the new synthetic shadow fixture is removed; original completed evidence is untouched.
            Files.delete(shadow.resolve("versions.json"));Files.delete(shadow);
            Path work=f.flow().resolve("work-records"),moved=f.dir().resolve("preserved-work-records");Files.move(work,moved);Files.createSymbolicLink(work,moved);
            WorkflowTest.rejected(()->SalesforceConnection.checkedFlow(entry,binding));WorkflowTest.rejected(()->f.adapter().readStored(f.flow(),f.policy()));
        }
        System.out.println("PASS draft-closeout.P2-connected-draft-link-"+(reopen?"new-startup":"existing-get"));
    }
    static void largeModelOutput() throws Exception {
        var model=SalesforceConnectionTest.model();
        var fixture=InquiryCloseoutCrmTest.fixture("verified",(command,dir,timeout)->{
            var result=model.call(command,dir,timeout);
            if(dir.getFileName().toString().equals("round-1")) {
                JsonObject progress=new JsonObject();
                progress.addProperty("type","progress");
                progress.addProperty("text","x".repeat(8170));
                Files.writeString(dir.resolve("stdout.jsonl"),(progress+"\n").repeat(256),StandardOpenOption.APPEND);
            }
            return result;
        });
        Path flow=fixture.flow();
        check(VocIntake.string(VocWorkflow.load(flow),"status").equals("WAITING_HUMAN"),"valid large model output must complete investigation");
        var reflection=new InquiryReflection(flow,fixture.scope(),fixture.registry(),fixture.policy());
        try(var server=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,reflection)) {
            JsonObject view=get(server);
            check(state(view,"crm_reflection").equals("VERIFIED"),"large valid output must preserve confirmed CRM status");
            check(view.has("customer_draft"),"authorized detail includes draft after large model output");
            check(InquirySummaryTest.http(server,"GET","/",null,null,null).statusCode()==200,"detail page opens");
            Files.writeString(flow.resolve("unrelated.json")," ".repeat(1048577));
            check(InquirySummaryTest.http(server,"GET","/api/view",null,null,null).statusCode()==403,"other evidence keeps its original size limit");
        }
        System.out.println("PASS draft-closeout.large-model-output");
    }
    static void interruptedFirstSave() throws Exception {
        Path flow=ScreenReviewTest.fixture();
        try(var server=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            JsonObject payload=CustomerDraftTest.edit(server,"첫 저장 재시도");
            Path input=flow.resolveSibling("draft-request.json");
            WorkLifecycle.persist(input,payload);
            // Deny writes inside newly created directories in the child process only.
            var child=new ProcessBuilder("sh","-c","umask 0777; exec \"$@\"","draft-writer",
                Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",System.getProperty("java.class.path"),
                DraftCloseoutIntegrationTest.class.getName(),"fail-first-write",flow.toString(),input.toString()).inheritIO().start();
            check(child.waitFor()==0,"first write must reach a filesystem permission failure");
            check(CustomerDraftTest.post(server,payload)==200,"same request must succeed after first write interruption");
            check(CustomerDraftTest.post(server,payload)==200,"duplicate must return original save");
            check(get(server).getAsJsonObject("customer_draft").getAsJsonArray("history").size()==1,"exactly one saved version");
            Files.delete(flow.resolve(CustomerDraft.DIRECTORY).resolve(CustomerDraft.FILE));
            check(CustomerDraftTest.post(server,payload)==503,"lost published ledger must remain unavailable");
        }
        System.out.println("PASS draft-closeout.interrupted-first-save");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==3 && args[0].equals("fail-first-write")) {
            try {CustomerDraft.save(Path.of(args[1]),ACTOR,Investigator.read(Path.of(args[2])));}
            catch(AccessDeniedException expected) {return;}
            throw new AssertionError("filesystem fault was not injected");
        }
        if(args.length==1){switch(args[0]){case "large-output"->largeModelOutput();case "first-save"->interruptedFirstSave();case "crm"->crm();case "no-write"->noWriteBridge();case "draft-link"->draftLinkQuarantine();case "startup-integrity"->startupIntegrity();case "p2-get"->p2DraftCrm(false);case "p2-startup"->p2DraftCrm(true);case "browser-serve"->browserServe();default->throw new IllegalArgumentException();}return;}
        largeModelOutput();interruptedFirstSave();detail();crm();noWriteBridge();journey();crmStatuses();draftLinkQuarantine();startupIntegrity();p2DraftCrm(false);p2DraftCrm(true);
    }
}
