import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Synthetic inquiry, actual read-only projection and loopback detail API. */
public final class CustomerDraftTest {
    static final String ACTOR="HUMAN-TEST-001";
    static void check(boolean value,String why){if(!value) throw new AssertionError(why);}
    static JsonObject draft(InquiryServer server) throws Exception {
        JsonObject v=server.view(); check(v.has("customer_draft"),"authorized detail must include the customer draft");return v.getAsJsonObject("customer_draft");
    }
    static void projection() throws Exception {
        Path flow=ScreenReviewTest.fixture();var before=InquirySummaryTest.fingerprint(flow);
        try(var server=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            String text=draft(server).get("suggestion").getAsString();
            for(String fact:List.of("ORDER-TEST-001","결제","다시 전달","접수","보이지","조회 조건")) check(text.contains(fact),"missing customer-facing fact: "+fact);
            check(!text.contains("WAITING_HUMAN") && !text.contains(flow.toString()),"no internal log language");
            System.out.println("PROGRESS "+text);
        }
        check(before.equals(InquirySummaryTest.fingerprint(flow)),"opening draft must not mutate workflow");
        System.out.println("PASS customer-draft.projection");
    }
    static JsonObject edit(InquiryServer server,String text) throws Exception {
        JsonObject d=draft(server),p=new JsonObject();for(String k:List.of("workflow_id","basis","version")) p.add(k,d.get(k));
        p.addProperty("text",text);p.addProperty("save_id",UUID.randomUUID().toString());return p;
    }
    static int post(InquiryServer s,JsonObject p) throws Exception {return InquirySummaryTest.http(s,"POST","/api/draft",p,s.origin(),s.token).statusCode();}
    static void storage() throws Exception {
        Path flow=ScreenReviewTest.fixture();Map<String,String> original=InquirySummaryTest.fingerprint(flow);
        try(var s=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL);var second=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL);var ro=new InquiryServer(flow,null,VocWorkflowTest.TOOL)) {
            JsonObject p=edit(s,"담당자가 검토한 첫 문장"),competing=edit(second,"동시 편집");
            check(post(s,p)==200,"local draft save endpoint required");check(post(second,p)==200,"lost acknowledgment: exact replay");
            check(post(second,competing)==409,"same base cannot overwrite saved edit");JsonObject changed=p.deepCopy();changed.addProperty("text","다른 내용");check(post(s,changed)==409,"same key different text");
            check(!ro.view().has("customer_draft") && post(ro,p)==403,"no reviewer, no draft read/write");
            check(draft(second).get("text").getAsString().equals(p.get("text").getAsString()) && draft(second).get("version").getAsInt()==1,"reopen saved text");
            check(!InquirySummaryTest.http(second,"GET","/",null,null,null).body().contains("담당자가 검토한 첫 문장"),"private draft must not be embedded in the navigation document before current API authorization");
            check(InquirySummaryTest.http(s,"POST","/api/draft",p,null,null).statusCode()==403,"no draft write without Origin and token");
            check(post(second,edit(second,"두 번째 검토 문장"))==200 && draft(s).getAsJsonArray("history").size()==2,"version history retained");
            var after=InquirySummaryTest.fingerprint(flow);after.keySet().removeIf(k->k.startsWith("customer-drafts/"));check(after.equals(original),"only draft files changed: no work/CRM/reply/order calls");
            Path other=ScreenReviewTest.fixture();try(var wrong=new InquiryServer(other,ACTOR,VocWorkflowTest.TOOL)){check(post(wrong,p)!=200 && draft(wrong).get("version").getAsInt()==0,"same order but different workflow");}
            JsonObject stale=edit(s,"과거 근거");InquirySummaryTest.alterReceipt(flow,"null");check(post(s,stale)==409 && draft(s).get("stale").getAsBoolean(),"changed proof without state change must conflict and mark old text");
            Path policy=flow.resolve("screen-review-policy.json");JsonObject pol=Investigator.read(policy);pol.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",false);WorkLifecycle.persist(policy,pol);
            check(post(s,p)==403 && !s.view().has("customer_draft"),"revoked reviewer cannot replay or see earlier drafts");
            pol.getAsJsonArray("reviewers").get(0).getAsJsonObject().addProperty("active",true);WorkLifecycle.persist(policy,pol);
            Path ledger=flow.resolve("customer-drafts/versions.json");String bytes=Files.readString(ledger);Files.writeString(ledger,bytes.replace("두 번째 검토 문장","바뀐 기록"));String corrupt=VocWorkflow.digest(ledger);
            var refused=InquirySummaryTest.http(s,"POST","/api/draft",p,s.origin(),s.token);check(refused.statusCode()==503 && refused.body().contains("DRAFT_LEDGER_UNAVAILABLE"),"corrupt history explicitly refuses draft writes");for(String path:List.of("/","/api/view")){var read=InquirySummaryTest.http(s,"GET",path,null,null,null);check(read.statusCode()==200 && !read.body().contains("바뀐 기록"),"draft corruption must not block inquiry detail "+path);}
            JsonObject accessible=s.view();check(!accessible.has("customer_draft") && accessible.has("customer_draft_error") && accessible.getAsJsonObject("actions").get("question").getAsBoolean(),"only draft quarantined; current actions still available");
            JsonObject question=ScreenReviewTest.reply(flow,"draft-view-failed","QUESTION");var response=InquirySummaryTest.http(s,"POST","/api/reply",question,s.origin(),s.token);JsonObject ack=VocIntake.parseObject(response.body());check(response.statusCode()==200 && ack.has("receipt") && ack.getAsJsonObject("view").has("customer_draft_error"),"accepted question and current view preserved");
            InquiryReflectionTest.post(s,"/api/accept",InquiryReflectionTest.accept(flow));JsonObject report=InquiryReflectionTest.post(s,"/api/reply",ScreenReviewTest.reply(flow,"draft-held-report","CORRECTION_REPORTED"));check(report.has("receipt") && report.getAsJsonObject("view").has("customer_draft_error") && corrupt.equals(VocWorkflow.digest(ledger)),"report succeeds without touching corrupt draft");
            Files.move(ledger,ledger.resolveSibling("preserved.json"));check(post(s,p)==503 && s.view().has("customer_draft_error"),"missing ledger must not reset initialized history");
            Files.move(ScreenReview.journal(flow),flow.resolve("preserved-required.json"));check(InquirySummaryTest.http(s,"GET","/api/view",null,null,null).statusCode()==403 && InquirySummaryTest.http(s,"GET","/",null,null,null).statusCode()==403,"missing required review still blocks entire detail");
            System.out.println("PASS customer-draft.quarantine-detail-question-report-and-required-ledger-boundary "+flow);
            System.out.println("PASS customer-draft.persist-reopen-history-conflict-replay-scope-revocation-corruption-no-work-replay");
        }
    }
    static void payment() throws Exception {
        var c=VocWorkflowTest.fixture();VocWorkflowTest.origins(c,o->o.getAsJsonObject("payment").addProperty("amount",19000));
        Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
        try(var s=new InquiryServer(flow,"REVIEWER-TEST-001",VocWorkflowTest.TOOL);var wrong=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            JsonObject d=draft(s);String text=d.get("suggestion").getAsString();check(text.contains("주문 금액") && text.contains("결제 금액") && text.contains("달라"),"current payment review explains actual mismatch");
            JsonObject p=edit(s,"금액 차이 확인 중");check(post(s,p)==200 && !wrong.view().has("customer_draft") && post(wrong,p)==403,"payment grant scoped to work/order/store");
            System.out.println("PAYMENT "+text);System.out.println("PASS customer-draft.payment-review-grant-and-grounded-difference");
        }
    }
    static void categories() throws Exception {
        // Project validated view shapes, not a simulated human correction or a live resolution.
        JsonObject v=InquirySummary.view(ScreenReviewTest.fixture(),ACTOR),r=v.getAsJsonObject("evidence").getAsJsonObject("receipt"),s=v.getAsJsonObject("summary");s.addProperty("status","READY_FOR_CLOSEOUT");r.addProperty("visible",true);
        String ready=CustomerDraft.compose(v);check(ready.contains("표시됐습니다") && !ready.contains("문의가 해결") && ready.contains("\n\n"),"symptom vs overall status");System.out.println("SYMPTOM (projection only) "+ready);
        r.add("accepted",JsonNull.INSTANCE);r.add("visible",JsonNull.INSTANCE);s.addProperty("status","RESULT_UNKNOWN");String unknown=CustomerDraft.compose(v);check(unknown.contains("확인하지 못했") && !unknown.contains("접수를 확인했습니다"),"unknown never claims success");System.out.println("UNKNOWN (projection only) "+unknown);
        System.out.println("PASS customer-draft.symptom-not-closeout-and-unknown-projection");
    }
    static void attribution() throws Exception {
        Path flow=ScreenReviewTest.fixture();JsonObject state=VocWorkflow.load(flow);Path sent=InquirySummary.savedFile(flow,state,"resend_run").resolve("send-response.json");Files.move(sent,sent.resolveSibling("preserved-send-response.json"));
        try(var d=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {String text=draft(d).get("text").getAsString();check(!text.contains("다시 전달한 뒤") && text.contains("접수를 확인"),"a verified receipt alone is not proof our transmission completed");}
        System.out.println("PASS customer-draft.receipt-without-transmission-proof");
    }
    static void portal() throws Exception {
        var f=InquiryPortalReflectionTest.fixture();try(var portal=InquiryPortalReflectionTest.configured(f)) {
            String detail=InquiryPortalReflectionTest.open(portal,"500000000000001"),token=InquiryPortalTest.token(InquiryPortalTest.request(detail,"GET","/",null,null,null));
            var original=InquirySummaryTest.fingerprint(f.flow());JsonObject p=new JsonObject();JsonObject d=InquiryPortalTest.json(InquiryPortalTest.request(detail,"GET","/api/view",null,null,null)).getAsJsonObject("customer_draft");
            for(String k:List.of("version","workflow_id","basis"))p.add(k,d.get(k));p.addProperty("text","담당자 검토 완료 · 발송 전");p.addProperty("save_id","portal-draft");
            InquiryPortalReflectionTest.post(detail,token,"/api/draft",p);String reopened=InquiryPortalReflectionTest.open(portal,"500000000000001");
            JsonObject v=InquiryPortalTest.json(InquiryPortalTest.request(reopened,"GET","/api/view",null,null,null));check(v.getAsJsonObject("customer_draft").get("text").equals(p.get("text")),"portal reopened correct draft");
            check(!v.getAsJsonObject("summary").get("resolved").getAsBoolean() && v.getAsJsonObject("summary").get("customer_response_status").getAsString().equals("NOT_SENT"),"draft does not close or send");
            var after=InquirySummaryTest.fingerprint(f.flow());after.keySet().removeIf(k->k.startsWith("customer-drafts/"));check(original.equals(after) && Files.size(f.audit())==0,"connected bridge has zero fake-sf calls and unchanged business records");System.out.println("PASS customer-draft.portal-reopen-zero-crm-zero-business-changes "+f.flow());
        }
    }
    static void partialPayment() throws Exception {
        var c=VocWorkflowTest.fixture();VocWorkflowTest.origins(c,o->{o.getAsJsonObject("payment").addProperty("amount",19000);o.getAsJsonObject("payment").addProperty("currency","USD");});
        Path flow=VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());JsonObject state=VocWorkflow.load(flow),request=state.getAsJsonObject("review_request");
        String wid=state.get("work_id").getAsString(),rid=request.get("request_id").getAsString(),actor="REVIEWER-TEST-001";Path file=InquirySummary.savedFile(flow,state,"work_record"),rp=flow.resolve("review-policy.json");
        HumanReview.accept(file,wid,rid,1,rp,actor);JsonObject report=HumanReviewTest.reply(request,"mixed","AMOUNT_REVIEW","CORRECTION_REPORTED");report.getAsJsonArray("items").add(HumanReviewTest.reply(request,"unused","CURRENCY_REVIEW","CORRECTION_REPORTED").getAsJsonArray("items").get(0));HumanReview.reply(file,wid,HumanReviewTest.replyFile(file,report),rp,actor);
        try(var server=new InquiryServer(flow,actor,VocWorkflowTest.TOOL)) {
            JsonObject pending=edit(server,"확인 전 초안");check(post(server,pending)==200,"pending draft saved");JsonObject before=edit(server,"확인 전 추가 편집");
            // Separate synthetic read fixture, not a payment operation or workflow resume.
            JsonObject fixture=Investigator.read(VocWorkflowTest.DATA.resolve("origins.json"));fixture.getAsJsonObject("payment").addProperty("currency","USD");Path source=c.dir().resolve("partial-observations.json");WorkLifecycle.persist(source,fixture);
            HumanReview.verify(file,wid,rid,1,flow.resolve("read-policy.json"),rp,source,c.dir().resolve("checks"),"ORDER_READ_AGENT");
            JsonObject v=server.view(),review=v.getAsJsonObject("summary").getAsJsonObject("review_request");check(review.get("status").getAsString().equals("PARTIALLY_VERIFIED"),"mixed result precondition");
            String text=v.getAsJsonObject("customer_draft").get("suggestion").getAsString();System.out.println("PARTIAL "+text);check(text.contains("금액이 일치") && !text.contains("금액이 달라") && text.contains("통화가 달라"),"verified amount and still-conflicting currency must have different customer sentences");check(post(server,before)==409,"actual payment verification invalidates edit");
            System.out.println("PASS customer-draft.partial-payment-verified-amount-unverified-currency "+flow);
        }
    }
    static void semanticBasis() throws Exception {
        Path flow=ScreenReviewTest.fixture();ScreenReview.accept(flow,ACTOR);
        try(var server=new InquiryServer(flow,ACTOR,VocWorkflowTest.TOOL)) {
            JsonObject saved=edit(server,"검토한 안내 문장");check(post(server,saved)==200,"draft save");JsonObject editing=edit(server,"이어서 수정한 문장");
            for(String kind:List.of("QUESTION","JUDGEMENT")) {
                ScreenReview.handle(flow,ACTOR,ScreenReviewTest.reply(flow,"basis-"+kind,kind));JsonObject next=draft(server);
                check(!next.get("stale").getAsBoolean() && next.get("text").equals(saved.get("text")) && next.get("basis").equals(editing.get("basis")),"question or note without a new result must preserve the edited draft: "+kind);
            }
            check(post(server,editing)==200,"in-flight edit still valid after note only");JsonObject prior=edit(server,"과거 편집");
            ScreenReview.handle(flow,ACTOR,ScreenReviewTest.reply(flow,"basis-report","CORRECTION_REPORTED"));check(post(server,prior)==409 && draft(server).get("stale").getAsBoolean(),"new independent verification must still conflict");System.out.println("PASS customer-draft.semantic-basis-question-note-stable-verification-conflicts "+flow);
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1){switch(args[0]){case "partial"->partialPayment();case "basis"->semanticBasis();case "storage"->storage();default->throw new IllegalArgumentException();}return;}
        partialPayment();semanticBasis();attribution();payment();projection();storage();categories();portal();
    }
}
