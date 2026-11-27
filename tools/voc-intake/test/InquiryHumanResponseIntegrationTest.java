import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fresh payment inquiry through the same detail HTTP, explicit synthetic model only. */
public final class InquiryHumanResponseIntegrationTest {
    static final String ACTOR="REVIEWER-TEST-001";
    static void check(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static JsonObject read(Path p)throws Exception{return Investigator.read(p);}
    static Path fixture()throws Exception{return fixture(false);}
    static Path fixture(boolean enableScreenReview)throws Exception{
        var c=VocWorkflowTest.fixture();JsonObject input=read(c.input());input.addProperty("source_record_id","VOC-DETAIL-PAYMENT-"+UUID.randomUUID());WorkLifecycle.persist(c.input(),input);
        if(enableScreenReview) {
            JsonObject config=read(c.config());
            config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());
            WorkLifecycle.persist(c.config(),config);
        }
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
            JsonObject verified=v.getAsJsonObject("summary").getAsJsonObject("review_request");
            JsonObject ask=HumanReviewTest.reply(r,"detail-receipt-question","AMOUNT_REVIEW","QUESTION");
            ask.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message","점포에서 주문을 접수했나요?");
            post(s,"/api/reply",ask);
            JsonObject investigate=HumanReviewTest.reply(r,"detail-receipt-investigation","AMOUNT_REVIEW","INVESTIGATE");
            investigate.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message","점포 접수 내역과 주문 전송 이력을 다시 확인해 주세요.");
            JsonObject held=post(s,"/api/reply",investigate).getAsJsonObject("view").getAsJsonObject("summary");
            check(held.getAsJsonObject("reinvestigation").get("status").getAsString().equals("HELD"),"추가조사용 AI 미연결이면 요청 보류");
            JsonObject remaining=held.getAsJsonObject("review_request");
            check(verified.get("items").equals(remaining.get("items")) && verified.get("status").equals(remaining.get("status")),
                "점포 접수 추가조사로 이미 검증한 결제 항목 또는 남은 통화 조건 변경 금지");
            JsonObject legacy=read(work);
            String wid=VocIntake.string(original,"work_id");
            JsonObject recorded=ReviewLedger.last(legacy,wid,"HUMAN_REPLY_RECEIVED");
            check(WorkLedger.integer(recorded,"review_projection_version")==4,"새 추가조사 수신 규칙을 기록");
            recorded.addProperty("review_projection_version",2);
            WorkLedger.validateRecord(legacy);
            JsonObject legacyRequest=ReviewLedger.request(legacy,wid,VocIntake.string(r,"request_id"));
            check("NEEDS_MORE_INVESTIGATION".equals(VocIntake.string(ReviewLedger.findItem(legacyRequest,"AMOUNT_REVIEW"),"state")),
                "기존 이력을 읽을 때 과거 기록의 검증 기준을 유지");
            correct(flow,true);JsonObject finalReply=HumanReviewTest.reply(r,"detail-currency","CURRENCY_REVIEW","CORRECTION_REPORTED"),done=post(s,"/api/reply",finalReply),receipt=done.getAsJsonObject("receipt");
            check(calls[0]==3 && VocIntake.string(receipt.getAsJsonObject("manifest"),"state").equals("READ_ONLY_NEXT_ACTION_RECORDED") && VocIntake.string(receipt.getAsJsonObject("request"),"status").equals("RESUMED"),"single HTTP receipt current verification and real readonly resume");
            JsonObject summary=done.getAsJsonObject("view").getAsJsonObject("summary");
            check(VocIntake.string(receipt,"external_action_permission").equals("NONE"),"결제 보고는 주문 송신 권한을 부여하지 않음");
            check(VocIntake.string(summary.getAsJsonObject("payment_followup"),"outcome").equals("CHECKED_NOT_ACCEPTED"),"현재 점포 접수와 전송 이력 자동 대조");
            gets=ScreenReviewTest.http(flow,"GET");String hash=VocWorkflow.digest(work);post(s,"/api/reply",finalReply);check(calls[0]==3 && gets==ScreenReviewTest.http(flow,"GET") && hash.equals(VocWorkflow.digest(work)),"completed duplicate no GET/AI/work repeat");
            for(String key:List.of("inquiry_id","source_input","responsible_role","proposal_evidence"))check(read(work).get(key).equals(workBefore.get(key)),"original intake/responsibility preserved "+key);
            check(ScreenReviewTest.http(flow,"POST")==1 && read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"허용된 주문 하나만 접수. 같은 결제 보고 재수신은 추가 송신 없음");
            WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-success.json"),done);
        }
        System.out.println("PASS human-detail.payment-http-single-receipt");
    }
    static void switchReviewer() throws Exception {
        Path flow=fixture(true);
        var tool=VocWorkflowTest.TOOL;
        try(var payment=new InquiryServer(flow,ACTOR,tool,null,null,VocWorkflowTest.model());
            var display=new InquiryServer(flow,"HUMAN-TEST-001",tool,null,null,NEVER)) {
            JsonObject original=get(payment).getAsJsonObject("summary").getAsJsonObject("review_request");
            post(payment,"/api/accept",accept(original));
            correct(flow,false);correct(flow,true);
            var reply=allReport(original,"payment-done");
            post(payment,"/api/reply",reply);
            var projected=get(display);
            var current=projected.getAsJsonObject("summary").getAsJsonObject("human_request");
            check(!current.get("request_id").equals(original.get("request_id")) && NextAction.bool(projected.getAsJsonObject("actions"),"accept"),"화면 담당자에게 별도 검토 요청 인계");
            denied(payment,"/api/accept",accept(original));
            var duplicate=post(payment,"/api/reply",reply);
            check("EXISTING_REPLY_REFERENCE_NO_NEW_QUERY".equals(VocIntake.string(duplicate.getAsJsonObject("receipt"),"receipt_state")),"원래 결제 재보고는 이미 받은 응답으로 확인");
            check("PENDING".equals(VocIntake.string(get(display).getAsJsonObject("summary").getAsJsonObject("human_request"),"acceptance_status")),"늦은 결제 이벤트가 화면 요청을 인수하지 않음");
            post(display,"/api/accept",accept(current));
            check(ScreenReviewTest.http(flow,"POST")==1,"두 요청을 거친 뒤 주문 송신은 한 번");
        }
        System.out.println("PASS human-detail.payment-to-screen-handoff-across-two-reviewers");
    }

    static void correct(Path flow,boolean currency)throws Exception{SyntheticOrderService.locked(WorkflowTest.orderBackend(flow),(s,f)->{s.getAsJsonObject("origins").getAsJsonObject("payment").add(currency?"currency":"amount",currency?new JsonPrimitive("KRW"):new JsonPrimitive(18000));WorkLifecycle.persist(f,s);return null;});}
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
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));Files.move(WorkflowTest.orderBackend(flow).resolve("service.json"),flow.resolve("backend-unavailable.json"));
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
    static String ask(InquiryServer server,JsonObject reply,String question) throws Exception {
        reply.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message",question);
        var answer=post(server,"/api/reply",reply).getAsJsonObject("view").getAsJsonObject("explanation");
        check(answer.get("reply_id").equals(reply.get("reply_id")) && question.equals(VocIntake.string(answer,"question")),"답변이 제출한 질문에 연결됨");
        return VocIntake.string(answer,"explanation");
    }
    static void freeQuestions() throws Exception {
        Path flow=ScreenReviewTest.fixture();
        try(var server=new InquiryServer(flow,"HUMAN-TEST-001",VocWorkflowTest.TOOL,null,null,NEVER)) {
            long reads=ScreenReviewTest.http(flow,"GET"),writes=ScreenReviewTest.http(flow,"POST");
            String[] questions={"뭘 봐야 해?","점포에 다시 보내야 하나요?","금액은 얼마였어?","배송은 언제 도착해?","그거 내 맘대로 정해도 돼?","누가 결정하는 거예요?"};
            String[] expected={"상태 필터","다시 보낼 필요가 없습니다","18000","확인할 수 없습니다","바꿀 권한은 확인되지","승인 담당자"};
            for(int i=0;i<questions.length;i++) check(ask(server,ScreenReviewTest.reply(flow,"free-"+i,"QUESTION"),questions[i]).contains(expected[i]),"같은 문의에서 서로 다른 자연어 질문 "+i);
            check(ScreenReviewTest.http(flow,"GET")==reads && ScreenReviewTest.http(flow,"POST")==writes,"질문은 주문 재조회나 송신 없음");
        }
        flow=fixture();
        try(var server=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,NEVER)) {
            JsonObject r=get(server).getAsJsonObject("summary").getAsJsonObject("review_request");
            String answer=ask(server,HumanReviewTest.reply(r,"free-money","AMOUNT_REVIEW","QUESTION"),"주문이랑 실제 결제 금액이 각각 얼마야?");
            check(answer.contains("18000 KRW") && answer.contains("19000 USD"),"현재 문의의 주문·결제 금액과 통화");
            check(ask(server,HumanReviewTest.reply(r,"free-store","AMOUNT_REVIEW","QUESTION"),"점포에 접수됐어?").contains("접수 내역에는"),"선택한 결제 항목 대신 실제 질문에 답함");
        }
        System.out.println("PASS human-detail.free-text-answers-from-case-evidence");
    }
    static void browser()throws Exception{
        Path flow=fixture();try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL,null,null,NEVER)){
            JsonObject r=get(s).getAsJsonObject("summary").getAsJsonObject("review_request");post(s,"/api/accept",accept(r));correct(flow,false);post(s,"/api/reply",HumanReviewTest.reply(r,"browser-partial","AMOUNT_REVIEW","CORRECTION_REPORTED"));
            JsonObject meta=new JsonObject();meta.addProperty("url",s.origin());meta.addProperty("workflow",flow.toString());meta.addProperty("mode","NEW_SYNTHETIC_PAYMENT_PARTIAL_NO_LIVE_AI_NO_FILTER_CHANGE");meta.addProperty("input_sha256",VocWorkflow.digest(flow.resolve("input.json")));WorkLifecycle.persist(Path.of(System.getenv("TMPDIR")).resolve("human-detail-browser.json"),meta);System.out.println(meta);System.out.flush();new java.util.concurrent.CountDownLatch(1).await();
        }
    }
    static void requestedInvestigations() throws Exception {
        String screenActor="HUMAN-TEST-001";
        Path screen=ScreenReviewTest.fixture();
        VocWorkflow.acceptReview(screen,screenActor);
        JsonObject filter=ScreenReviewTest.reply(screen,"filter-check","INVESTIGATE");
        String question="결제 완료 주문이 어떤 조회 조건 때문에 빠졌나요?";
        filter.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message",question);
        int[] calls={0};
        RequestedInvestigation.Model model=(args,dir,limit)->{
            check(Files.readString(dir.resolve("request.txt")).contains(question),"담당자의 실제 질문을 읽음");
            calls[0]++;
            WorkflowTest.emit(dir,VocIntake.parseObject("{\"checks\":[\"DISPLAY_FILTER\"],\"unsupported\":false}"),"synthetic-filter");
            return new VocIntake.CallResult(0,false);
        };
        long before=ScreenReviewTest.http(screen,"GET"),posts=ScreenReviewTest.http(screen,"POST");
        VocWorkflow.handleReview(screen,screenActor,filter,VocWorkflowTest.TOOL,model);
        JsonObject result=VocWorkflow.show(screen).getAsJsonObject("reinvestigation");
        check(result.get("status").getAsString().equals("CHECKED") && result.get("active").getAsBoolean() && result.get("human_required").getAsBoolean(),"표시 기준 확인이 남음: "+result);
        check(VocIntake.string(result,"task").contains("승인된 표시 기준") && !VocIntake.string(result,"task").contains("결정해 주세요"),"화면 검토자에게 정책 결정 권한을 가정하지 않음");
        JsonObject evidence=result.getAsJsonArray("evidence").get(0).getAsJsonObject();
        check(evidence.get("finding").getAsString().contains("결제 완료") && evidence.has("result_id") && evidence.has("observed_at"),"대조한 실제 필터 근거 제공");
        Path policy=screen.getParent().resolve("requested-investigation-policy.json");
        JsonObject host=InquiryLiveAiTest.policy(screen);
        WorkLifecycle.persist(policy,host);
        check(!(InquiryReviewAi.connect(policy,model) instanceof RequestedInvestigation.Model),"기존 AI 승인으로 추가조사 불가");
        host.addProperty("allow_requested_investigation",true);
        WorkLifecycle.persist(policy,host);
        check(InquiryReviewAi.connect(policy,model) instanceof RequestedInvestigation.Model,"명시적으로 추가조사를 허용한 문의만 연결");
        long after=ScreenReviewTest.http(screen,"GET");
        VocWorkflow.handleReview(screen,screenActor,filter,VocWorkflowTest.TOOL,model);
        check(after>before && ScreenReviewTest.http(screen,"GET")==after && calls[0]==1 && posts==ScreenReviewTest.http(screen,"POST"),"요청 시 새 조회, 중복 시 재실행·주문 변경 없음");
        filter.addProperty("reply_id","partial-reinvestigation");
        filter.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message","접수와 목록 제외 원인, 실제 직원 전화번호를 확인해 주세요.");
        RequestedInvestigation.Model partial=(args,dir,limit)->{
            WorkflowTest.emit(dir,VocIntake.parseObject("{\"checks\":[\"ORDER_RECEIPT\",\"DISPLAY_FILTER\"],\"unsupported\":true,\"unsupported_items\":[\"실제 직원 전화번호\"]}"),"synthetic-partial");
            return new VocIntake.CallResult(0,false);
        };
        VocWorkflow.handleReview(screen,screenActor,filter,VocWorkflowTest.TOOL,partial);
        result=VocWorkflow.show(screen).getAsJsonObject("reinvestigation");
        check(result.getAsJsonArray("evidence").size()==2 && result.get("owner").getAsString().equals("화면 검토 담당")
            && result.get("result").getAsString().contains("실제 직원 전화번호"),"부분 조사에서도 확인된 화면 조치와 확인할 수 없는 항목 구분");
        filter.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message",question);
        ScreenReviewTest.humanFix(screen);
        filter.addProperty("reply_id","filter-check-after-change");
        VocWorkflow.handleReview(screen,screenActor,filter,VocWorkflowTest.TOOL,model);
        check(VocWorkflow.show(screen).get("status").getAsString().equals("READY_FOR_CLOSEOUT"),"원본이 달라지면 최신 결과 사용");

        Path payment=fixture();VocWorkflow.acceptReview(payment,ACTOR);
        JsonObject req=VocWorkflow.show(payment).getAsJsonObject("review_request");
        JsonObject money=HumanReviewTest.reply(req,"payment-check","AMOUNT_REVIEW","INVESTIGATE");
        money.getAsJsonArray("items").get(0).getAsJsonObject().addProperty("message","결제 금액과 통화를 다시 조회해주세요");
        correct(payment,false);
        RequestedInvestigation.Model paymentModel=(args,dir,limit)->{
            WorkflowTest.emit(dir,VocIntake.parseObject("{\"checks\":[\"ORDER_PAYMENT\"],\"unsupported\":false}"),"synthetic-payment");return new VocIntake.CallResult(0,false);
        };
        VocWorkflow.handleReview(payment,ACTOR,money,VocWorkflowTest.TOOL,paymentModel);
        result=VocWorkflow.show(payment).getAsJsonObject("reinvestigation");
        check(result.get("status").getAsString().equals("CHECKED") && result.get("preserve_case_task").getAsBoolean() && result.getAsJsonArray("evidence").toString().contains("18000"),"최신 결제 조회와 미해결 검토 유지: "+result);
        JsonObject note=HumanReviewTest.reply(req,"payment-handoff-note","AMOUNT_REVIEW","JUDGEMENT");
        VocWorkflow.handleReview(payment,ACTOR,note,VocWorkflowTest.TOOL,NEVER);
        check(!VocWorkflow.show(payment).getAsJsonObject("reinvestigation").get("active").getAsBoolean(),"새 검토 뒤 이전 근거는 보존하고 이전 안내 종료");
        money.addProperty("reply_id","unsupported-check");
        RequestedInvestigation.Model forbidden=(args,dir,limit)->{WorkflowTest.emit(dir,VocIntake.parseObject("{\"checks\":[\"ORDER_RESEND\"],\"unsupported\":false}"),"synthetic-invalid");return new VocIntake.CallResult(0,false);};
        before=ScreenReviewTest.http(payment,"GET");posts=ScreenReviewTest.http(payment,"POST");
        VocWorkflow.handleReview(payment,ACTOR,money,VocWorkflowTest.TOOL,forbidden);
        result=VocWorkflow.show(payment).getAsJsonObject("reinvestigation");
        check(result.get("status").getAsString().equals("HELD") && result.getAsJsonArray("evidence").isEmpty() && ScreenReviewTest.http(payment,"GET")==before && ScreenReviewTest.http(payment,"POST")==posts,"허용 범위 밖의 모델 계획은 실행 전 보류");
        System.out.println("PASS requested-investigation.screen-payment-current-sources-human-handoff-no-duplicate");
    }
    public static void main(String[] args)throws Exception{if(args.length==1 && args[0].equals("browser-serve")){browser();return;}requestedInvestigations();if(args.length==1 && args[0].equals("requested-investigation"))return;freeQuestions();paymentView();paymentReceipt();switchReviewer();boundaries();displayFailure();unavailable();crm();screen();}
}
