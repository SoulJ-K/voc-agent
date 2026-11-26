import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fresh payment inquiry through the same detail HTTP, explicit synthetic model only. */
public final class InquiryHumanResponseIntegrationTest {
    static final String ACTOR="REVIEWER-TEST-001";
    static void check(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static JsonObject read(Path p)throws Exception{return Investigator.read(p);}
    static Path fixture()throws Exception{
        var c=VocWorkflowTest.fixture();JsonObject input=read(c.input());input.addProperty("source_record_id","VOC-DETAIL-PAYMENT-"+UUID.randomUUID());WorkLifecycle.persist(c.input(),input);
        VocWorkflowTest.origins(c,o->{o.getAsJsonObject("payment").addProperty("amount",19000);o.getAsJsonObject("payment").addProperty("currency","USD");});
        VocIntake.Transport base=VocWorkflowTest.model(),model=(a,b,t)->{if(Files.exists(b.resolve("input.json"))){JsonObject answer=read(VocWorkflowTest.TOOL.resolve("test/fixtures/intake-runner-001/live-run-1/response.json"));answer.add("voc_id",input.get("source_record_id"));WorkflowTest.emit(b,answer,"synthetic-detail-classification");return new VocIntake.CallResult(0,false);}return base.call(a,b,t);};
        Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,model);
        check(VocWorkflow.show(flow).has("review_request"),"fixture must use actual payment request");
        System.out.println("FIXTURE "+flow+" input_sha256="+VocWorkflow.digest(flow.resolve("input.json")));return flow;
    }
    static JsonObject get(InquiryServer s)throws Exception{return DraftCloseoutIntegrationTest.get(s);}
    static void paymentView()throws Exception{
        Path flow=fixture();var before=InquirySummaryTest.fingerprint(flow);
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)){
            JsonObject v=get(s);check(NextAction.bool(v.getAsJsonObject("actions"),"accept"),"same detail GET must expose payment review acceptance via current request-kind policy");
            check(v.getAsJsonObject("summary").getAsJsonObject("review_request").getAsJsonArray("items").size()==2,"both required payment items");
            check(v.has("customer_draft") && v.has("closeout_assessment"),"1/2 draft and closeout remain connected");
            check(before.equals(InquirySummaryTest.fingerprint(flow)),"GET is strictly stored readonly");
        }
        System.out.println("PASS human-detail.payment-current-request-actions-readonly");
    }
    static JsonObject accept(JsonObject request){JsonObject p=new JsonObject();p.add("request_id",request.get("request_id"));p.add("request_version",request.get("version"));p.add("work_id",request.get("work_id"));return p;}
    static JsonObject post(InquiryServer s,String path,JsonObject p)throws Exception{
        var response=InquirySummaryTest.http(s,"POST",path,p,s.origin(),s.token);
        check(response.statusCode()==200,"same detail HTTP must dispatch payment "+path+": "+response.body());return VocIntake.parseObject(response.body());
    }
    static void paymentReceipt()throws Exception{
        Path flow=fixture();int[] calls={0};VocIntake.Transport base=VocWorkflowTest.model(),model=(a,b,t)->{calls[0]++;return base.call(a,b,t);};
        JsonObject original=VocWorkflow.load(flow);Path work=Path.of(VocIntake.string(original,"work_record"));JsonObject workBefore=read(work);
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,model)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));
            JsonObject draft=CustomerDraftTest.edit(s,"원본 금액과 통화 차이를 담당자가 확인 중입니다.");check(CustomerDraftTest.post(s,draft)==200,"same detail saves draft");String basis=VocIntake.string(get(s).getAsJsonObject("customer_draft"),"basis");long gets=ScreenReviewTest.http(flow,"GET");
            for(String kind:List.of("QUESTION","JUDGEMENT")){
                JsonObject p=HumanReviewTest.reply(r,"detail-"+kind,"AMOUNT_REVIEW",kind),ack=post(s,"/api/reply",p);
                check(VocIntake.string(ack.getAsJsonObject("receipt"),"handler_kind").equals("PAYMENT_CONSISTENCY_REVIEW_ONLY"),"same original payment handler receipt");post(s,"/api/reply",p);
                if(kind.equals("QUESTION"))check(ack.getAsJsonObject("view").has("explanation"),"payment question must expose existing stored explanation, not a second input or new AI");
                check(basis.equals(VocIntake.string(get(s).getAsJsonObject("customer_draft"),"basis")),"question/note alone must preserve draft basis");
            }
            check(calls[0]==0 && gets==ScreenReviewTest.http(flow,"GET"),"question/note/duplicate no source GET or AI");
            JsonObject edit=CustomerDraftTest.edit(s,"사실 변경 전 편집");correct(flow,false);
            JsonObject partial=post(s,"/api/reply",HumanReviewTest.reply(r,"detail-amount","AMOUNT_REVIEW","CORRECTION_REPORTED"));
            check(VocIntake.string(partial.getAsJsonObject("receipt").getAsJsonObject("manifest"),"state").equals("WAITING_REMAINING_CONDITIONS"),"one report only verifies partial conditions");
            JsonObject v=partial.getAsJsonObject("view");check(v.getAsJsonObject("summary").getAsJsonObject("review_request").get("status").equals(new JsonPrimitive("PARTIALLY_VERIFIED")),"current request partial state");
            check(DraftCloseoutIntegrationTest.state(v,"customer_draft").equals("REVIEW_REQUIRED") && CustomerDraftTest.post(s,edit)==409,"changed verification refuses old draft edit");
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-partial-view.json"),v);
            correct(flow,true);JsonObject finalReply=HumanReviewTest.reply(r,"detail-currency","CURRENCY_REVIEW","CORRECTION_REPORTED"),done=post(s,"/api/reply",finalReply),receipt=done.getAsJsonObject("receipt");
            check(calls[0]==3 && VocIntake.string(receipt.getAsJsonObject("manifest"),"state").equals("READ_ONLY_NEXT_ACTION_RECORDED") && VocIntake.string(receipt.getAsJsonObject("request"),"status").equals("RESUMED"),"single HTTP receipt current verification and real readonly resume");
            check(VocIntake.string(receipt,"external_action_permission").equals("NONE") && VocIntake.string(done.getAsJsonObject("view").getAsJsonObject("summary"),"status").equals("HELD"),"resume is no external execution");
            gets=ScreenReviewTest.http(flow,"GET");String hash=VocWorkflow.digest(work);post(s,"/api/reply",finalReply);check(calls[0]==3 && gets==ScreenReviewTest.http(flow,"GET") && hash.equals(VocWorkflow.digest(work)),"completed duplicate no GET/AI/work repeat");
            for(String key:List.of("inquiry_id","source_input","responsible_role","proposal_evidence"))check(read(work).get(key).equals(workBefore.get(key)),"original intake/responsibility preserved "+key);
            check(ScreenReviewTest.http(flow,"POST")==0 && read(flow.resolve("backend/service.json")).getAsJsonArray("receipts").isEmpty(),"payment detail never resends order");
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-success.json"),done);
        }
        System.out.println("PASS human-detail.payment-http-single-receipt");
    }
    static void correct(Path flow,boolean currency)throws Exception{SyntheticOrderService.locked(flow.resolve("backend"),(s,f)->{s.getAsJsonObject("origins").getAsJsonObject("payment").add(currency?"currency":"amount",currency?new JsonPrimitive("KRW"):new JsonPrimitive(18000));WorkLifecycle.persist(f,s);return null;});}
    static final VocIntake.Transport NEVER=(a,b,t)->{throw new AssertionError("explicit synthetic no-model boundary");};
    static void denied(InquiryServer s,String path,JsonObject p)throws Exception{var response=InquirySummaryTest.http(s,"POST",path,p,s.origin(),s.token);check(response.statusCode()==403,"invalid/current revoked request must be refused "+response.body());}
    static void boundaries()throws Exception{
        Path flow=fixture();
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,NEVER)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request"),q=HumanReviewTest.reply(r,"boundary-question","AMOUNT_REVIEW","QUESTION");
            var before=InquirySummaryTest.fingerprint(flow);
            for(String key:List.of("request_id","work_id","request_version")){JsonObject bad=accept(r);if(key.equals("request_version"))bad.addProperty(key,99);else bad.addProperty(key,"OTHER");denied(s,"/api/accept",bad);}
            check(InquirySummaryTest.http(s,"POST","/api/reply",q,"http://other.invalid",s.token).statusCode()==403,"Origin fence");
            check(InquirySummaryTest.http(s,"POST","/api/reply",q,s.origin(),"wrong").statusCode()==403,"CSRF fence");
            JsonObject actor=q.deepCopy();actor.addProperty("actor",ACTOR);denied(s,"/api/reply",actor);check(before.equals(InquirySummaryTest.fingerprint(flow)),"rejected payloads no writes");
            post(s,"/api/accept",accept(r));post(s,"/api/reply",q);long gets=ScreenReviewTest.http(flow,"GET");
            post(s,"/api/reply",HumanReviewTest.reply(r,"detail-investigate","CURRENCY_REVIEW","INVESTIGATE"));
            check(VocIntake.string(ReviewLedger.findItem(get(s).getAsJsonObject("summary").getAsJsonObject("review_request"),"CURRENCY_REVIEW"),"state").equals("NEEDS_MORE_INVESTIGATION") && gets==ScreenReviewTest.http(flow,"GET"),"selected investigate remains unresolved without new GET/AI");
            Path p=flow.resolve("review-policy.json");JsonObject policy=read(p);JsonObject revoked=policy.deepCopy();revoked.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(p,revoked);
            check(!NextAction.bool(get(s).getAsJsonObject("actions"),"question"),"current reviewer revocation removes actions");before=InquirySummaryTest.fingerprint(flow);denied(s,"/api/reply",q);check(before.equals(InquirySummaryTest.fingerprint(flow)),"revoked duplicate no writes");
            WorkLifecycle.persist(p,policy);JsonObject noRead=policy.deepCopy();noRead.add("service_permissions",new JsonArray());WorkLifecycle.persist(p,noRead);
            check(InquirySummaryTest.http(s,"GET","/api/view",null,null,null).statusCode()==403,"current READ service revocation denies detail");denied(s,"/api/reply",q);
        }
        System.out.println("PASS human-detail.http-origin-csrf-current-permissions-items-no-repeat");
    }
    static JsonObject allReport(JsonObject r,String id){JsonObject reply=HumanReviewTest.reply(r,id,"AMOUNT_REVIEW","CORRECTION_REPORTED");reply.getAsJsonArray("items").add(HumanReviewTest.reply(r,"unused","CURRENCY_REVIEW","CORRECTION_REPORTED").getAsJsonArray("items").get(0));return reply;}
    static void displayFailure()throws Exception{
        Path flow=fixture();int[] calls={0};var base=VocWorkflowTest.model();VocIntake.Transport model=(a,b,t)->{var out=base.call(a,b,t);if(++calls[0]==3){JsonObject policy=read(flow.resolve("safety-policy.json"));for(JsonElement row:policy.getAsJsonArray("rules"))for(JsonElement grant:row.getAsJsonObject().getAsJsonArray("grants"))grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(flow.resolve("safety-policy.json"),policy);}return out;};
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,model)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));correct(flow,false);correct(flow,true);
            JsonObject ack=post(s,"/api/reply",allReport(r,"success-display-read-loss"));check(ack.get("view").isJsonNull() && NextAction.bool(ack,"view_refresh_required"),"receipt preserved while later view denied");
            check(VocIntake.string(ack.getAsJsonObject("receipt").getAsJsonObject("manifest"),"state").equals("READ_ONLY_NEXT_ACTION_RECORDED") && calls[0]==3,"true success manifest separate from later display failure");
        }
        System.out.println("PASS human-detail.success-receipt-survives-later-display-denial");
    }
    static void unavailable()throws Exception{
        Path flow=fixture();try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,NEVER)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));Files.move(flow.resolve("backend/service.json"),flow.resolve("backend-unavailable.json"));
            JsonObject report=allReport(r,"source-unavailable"),held=post(s,"/api/reply",report);check(VocIntake.string(held.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_FOLLOWUP_HELD_NO_RETRY"),"source failure is recorded receipt, not HTTP rejection");
            long gets=ScreenReviewTest.http(flow,"GET");for(String kind:List.of("QUESTION","JUDGEMENT")){post(s,"/api/reply",HumanReviewTest.reply(r,"held-"+kind,"AMOUNT_REVIEW",kind));check(VocIntake.string(get(s).getAsJsonObject("summary").getAsJsonObject("review_request"),"status").equals("VERIFICATION_PENDING"),"held note preserves pending");}post(s,"/api/reply",report);check(gets==ScreenReviewTest.http(flow,"GET"),"held question/note/duplicate never retries source");
        }
        Path normal=fixture();try(var s=new InquiryServer(normal,ACTOR,VocWorkflowTest.TOOL)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));correct(normal,false);correct(normal,true);JsonObject ack=post(s,"/api/reply",allReport(r,"default-model-disabled"));check(VocIntake.string(ack.getAsJsonObject("receipt"),"receipt_state").equals("RECORDED_FOLLOWUP_HELD_NO_RETRY"),"unconfigured host never calls live AI by default");check(ScreenReviewTest.http(normal,"POST")==0,"unconfigured host no order POST");
        }
        System.out.println("PASS human-detail.pending-notes-no-retry-and-no-default-live-model");
    }
    static void crm()throws Exception{
        var sf=SalesforceAdapterTest.transportFixture();var wf=VocWorkflowTest.fixture();VocWorkflowTest.origins(wf,o->{o.getAsJsonObject("payment").addProperty("amount",19000);o.getAsJsonObject("payment").addProperty("currency","USD");});
        Path registry=sf.dir().resolve("registry"),pf=sf.dir().resolve("policy.json");var reader=SalesforceAdapter.SfReader.forTest(sf.scope(),sf.sf());var adapter=new SalesforceAdapter(registry,sf.scope(),reader);Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,InquiryReflectionTest.model());
        WorkLifecycle.persist(pf,SalesforceAdapterTest.executionPolicy(sf.scope(),registry,sf.dir().resolve("STOP")));var policy=SalesforceAdapter.ExecutionPolicy.load(pf,sf.scope(),registry);adapter.reflectWithPolicy(policy,sf.sf());var bridge=new InquiryReflection(flow,sf.scope(),registry,policy,reader,sf.sf());
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,bridge,null,VocWorkflowTest.model())){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));String before=Files.readString(sf.state());
            for(String kind:List.of("QUESTION","JUDGEMENT")){JsonObject p=HumanReviewTest.reply(r,"crm-"+kind,"AMOUNT_REVIEW",kind);post(s,"/api/reply",p);post(s,"/api/reply",p);}
            check(before.equals(Files.readString(sf.state())),"questions/notes/duplicates no CRM read or POST");
            correct(flow,false);JsonObject p=HumanReviewTest.reply(r,"crm-partial","AMOUNT_REVIEW","CORRECTION_REPORTED"),ack=post(s,"/api/reply",p);check(VocIntake.string(ack.getAsJsonObject("view").getAsJsonObject("crm_reflection"),"status").equals("VERIFIED"),"new verification result connected to fixed fake CRM");
            before=Files.readString(sf.state());post(s,"/api/reply",p);check(before.equals(Files.readString(sf.state())),"verified duplicate no CRM retry");
            correct(flow,true);JsonObject source=read(sf.state());source.addProperty("query_error",true);WorkLifecycle.persist(sf.state(),source);
            JsonObject failure=post(s,"/api/reply",HumanReviewTest.reply(r,"crm-failed-verification","CURRENCY_REVIEW","CORRECTION_REPORTED"));check(failure.has("receipt") && Set.of("HELD","RESULT_UNKNOWN","STALE_REFLECTION").contains(VocIntake.string(failure.getAsJsonObject("view").getAsJsonObject("crm_reflection"),"status")),"CRM failure never rejects already received business response: "+failure.get("crm_reflection"));
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-crm-failure.json"),failure);
        }
        System.out.println("PASS human-detail.fixed-fake-crm-result-and-failure-separate-from-receipt");
    }
    static void screen()throws Exception{
        Path flow=ScreenReviewTest.fixture();String display=VocWorkflow.digest(flow.resolve("display/display.json"));
        try(var s=new InquiryServer(flow,"HUMAN-TEST-001",VocWorkflowTest.TOOL,null,null,NEVER)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("human_request");post(s,"/api/accept",accept(r));long gets=ScreenReviewTest.http(flow,"GET"),posts=ScreenReviewTest.http(flow,"POST");
            for(String kind:List.of("QUESTION","JUDGEMENT","INVESTIGATE")){JsonObject p=ScreenReviewTest.reply(flow,"shared-screen-"+kind,kind);post(s,"/api/reply",p);post(s,"/api/reply",p);}
            check(gets==ScreenReviewTest.http(flow,"GET"),"screen question/note/investigate/duplicate no GET");post(s,"/api/reply",ScreenReviewTest.reply(flow,"shared-screen-report","CORRECTION_REPORTED"));
            check(VocIntake.string(get(s).getAsJsonObject("summary"),"status").equals("WAITING_HUMAN") && posts==ScreenReviewTest.http(flow,"POST") && display.equals(VocWorkflow.digest(flow.resolve("display/display.json"))),"same screen dispatch no filter change or new POST, report alone is not proof");
        }
        System.out.println("PASS human-detail.common-screen-dispatch-no-filter-change");
    }
    static void browser()throws Exception{
        Path flow=fixture();try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,NEVER)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));correct(flow,false);post(s,"/api/reply",HumanReviewTest.reply(r,"browser-partial","AMOUNT_REVIEW","CORRECTION_REPORTED"));
            JsonObject meta=new JsonObject();meta.addProperty("url",s.origin());meta.addProperty("workflow",flow.toString());meta.addProperty("mode","NEW_SYNTHETIC_PAYMENT_PARTIAL_NO_LIVE_AI_NO_FILTER_CHANGE");meta.addProperty("input_sha256",VocWorkflow.digest(flow.resolve("input.json")));WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-browser.json"),meta);System.out.println(meta);System.out.flush();new java.util.concurrent.CountDownLatch(1).await();
        }
    }
    public static void main(String[] args)throws Exception{if(args.length==1 && args[0].equals("browser-serve")){browser();return;}paymentView();paymentReceipt();boundaries();displayFailure();unavailable();crm();screen();}
}
