import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** Local public reply registration reuses the original workflow; no email, CRM or model calls. */
public final class TimesalePublicReplyTest {
    private static final HttpClient CLIENT=HttpClient.newHttpClient();
    private TimesalePublicReplyTest() { }
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static JsonObject payload(String identity,String id,String text){return ResolutionWorkflow.json("case_identity",identity,"id",id,"body",text);}
    private static JsonObject row(JsonObject view,String id){return view.getAsJsonArray("inquiries").asList().stream().map(JsonElement::getAsJsonObject).filter(r->r.get("case_identity").getAsString().equals(id)).findFirst().orElseThrow();}
    private static HttpResponse<String> post(TimesaleDemoApp app,JsonObject body,String token,String origin)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(app.origin()+"/api/timesale/public-reply")).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");
        if(token!=null)request.header("X-VOC-Token",token);if(origin!=null)request.header("Origin",origin);
        return CLIENT.send(request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),HttpResponse.BodyHandlers.ofString());
    }
    private static JsonObject customerView(InquiryPortal customer)throws Exception {
        var response=InquiryPortalTest.request(customer.origin(),"GET","/api/view",null,null,null);check(response.statusCode()==200,"existing customer endpoint");return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    private static JsonObject customerCase(InquiryPortal customer,String id)throws Exception {
        return customerView(customer).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject).filter(r->r.get("case_identity").getAsString().equals(id)).findFirst().orElseThrow();
    }
    public static void main(String[] args)throws Exception {
        stalePriceRequiresFreshReview();
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var fixed=ResolutionPortalTest.fixed();
        try(var workflow=new ResolutionWorkflow(root,fixed);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed);
            var other=InquiryPortal.forResolution(root,"customer-other",tool,fixed);
            var service=new TimesaleDemoService(root,workflow,"",customer.origin());
            var app=new TimesaleDemoApp(service,tool.resolve("ui"))){
            var first=service.submit("행사 금액이 결제 전에 사라졌어요.","TS-KNIT","TS-WINTER","reply-target");String firstId=first.get("case_identity").getAsString();
            var beforeApproval=payload(firstId,UUID.randomUUID().toString(),"검토한 고객 답변입니다.");
            check(post(app,beforeApproval,app.token,app.origin()).statusCode()==409,"unresolved inquiry cannot receive a timesale public reply");
            var second=service.submit("데님을 고르면 행사 금액인데 마지막엔 정가예요.","TS-DENIM","TS-WINTER","reply-control");String secondId=second.get("case_identity").getAsString();
            for(int i=2;i<20;i++)service.submit("행사 가격보다 결제 전 금액이 높아요. 할인이 없어졌어요.","TS-KNIT","TS-WINTER","reply-related-"+i);
            check(service.view().getAsJsonObject("issue").get("count").getAsInt()==20,"twenty positive synthetic reports satisfy the emergency threshold");
            var unrelated=service.submit("배송 주소는 어디서 바꾸나요?","TS-KNIT","TS-WINTER","reply-noise");
            var foreign=workflow.submit(workflow.actor("customer-other"),ResolutionWorkflow.json("submission_id",UUID.randomUUID().toString(),"body","반품 규정을 알려주세요."));
            service.approve(0);TimesaleAutomationTest.completed(service,20);
            var ready=service.view();var target=row(ready,firstId);
            check(target.get("can_public_reply").getAsBoolean(),"permission comes from real owning workflow and prepared draft");
            check(target.get("public_reply_count").getAsInt()==0,"initial reply count is authoritative zero");
            check(target.get("customer_case_url").getAsString().equals(customer.origin()+"/#case/"+firstId),"customer link uses constructor origin and exact original case");
            check(!row(ready,unrelated.get("case_identity").getAsString()).get("can_public_reply").getAsBoolean(),"unrelated row stays separate without breaking GET");
            String originalDraft=target.get("draft").getAsString();Path targetFile=root.resolve("cases").resolve(firstId+".json");
            var original=VocInboxRunner.read(targetFile);byte[] aggregate=Files.readAllBytes(root.resolve("timesale-state.json"));
            String edited="문의하신 소프트 립 니트의 행사 적용을 확인했습니다. 현재 결제 전 금액은 28,000원입니다. 화면을 새로고침한 뒤 금액을 확인해 주세요.";
            String replyId=UUID.randomUUID().toString();var request=payload(firstId,replyId,edited);
            check(post(app,request,null,app.origin()).statusCode()==403,"missing token rejected");
            check(post(app,request,"wrong",app.origin()).statusCode()==403,"wrong token rejected");
            check(post(app,request,app.token,null).statusCode()==403,"missing origin rejected");
            check(post(app,request,app.token,"http://example.invalid").statusCode()==403,"other origin rejected");
            wrongHost(app,request);
            var injected=request.deepCopy();injected.addProperty("actor","catalog");check(post(app,injected,app.token,app.origin()).statusCode()==409,"client-supplied actor rejected");
            check(post(app,payload(unrelated.get("case_identity").getAsString(),UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"unrelated inquiry is not a reply target");
            check(post(app,payload(foreign.get("case_identity").getAsString(),UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"other customer's external case is not a reply target");
            check(post(app,payload(UUID.randomUUID().toString(),UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"unknown external identity rejected");
            check(post(app,payload(firstId,"not-a-uuid",edited),app.token,app.origin()).statusCode()==409,"invalid retry identity rejected");
            check(post(app,payload(firstId,UUID.randomUUID().toString(),"X".repeat(2001)),app.token,app.origin()).statusCode()==409,"oversized edited reply rejected");
            check(post(app,request,app.token,app.origin()).statusCode()==200,"edited reply registered through actual endpoint");
            var after=service.view();var registered=row(after,firstId);
            check(registered.get("public_reply_count").getAsInt()==1,"source reply independently read after registration");
            check(registered.getAsJsonArray("public_replies").get(0).getAsJsonObject().get("id").getAsString().equals(replyId),"exact reply id confirmed");
            check(registered.getAsJsonArray("public_replies").get(0).getAsJsonObject().get("body").getAsString().equals(edited),"edited reply body confirmed from authoritative case");
            check(!registered.getAsJsonArray("public_replies").get(0).getAsJsonObject().has("account"),"private account key is not projected");
            check(registered.get("draft").getAsString().equals(originalDraft),"editing publication does not modify original generated draft");
            check(!registered.get("customer_sent").getAsBoolean(),"public registration is not a real email send");
            var visible=customerCase(customer,firstId);check(visible.getAsJsonArray("public_replies").size()==1,"same customer sees registered reply on existing endpoint");
            check(visible.get("description").equals(original.get("body")),"customer original inquiry text remains unchanged");
            check(customerCase(customer,secondId).getAsJsonArray("public_replies").isEmpty(),"other related inquiry remains unanswered");
            check(customerView(other).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject).noneMatch(r->r.get("case_identity").getAsString().equals(firstId)),"other customer cannot read target inquiry");
            check(post(app,request,app.token,app.origin()).statusCode()==200,"lost response can retry exact same request");
            check(row(service.view(),firstId).get("public_reply_count").getAsInt()==1,"same request produces exactly one source reply");
            check(post(app,payload(firstId,replyId,"다른 내용으로 바꾼 답변입니다."),app.token,app.origin()).statusCode()==409,"same id with changed content rejected");
            var stored=VocInboxRunner.read(targetFile);stored.remove("public_replies");check(stored.equals(original),"reply alone changes, with no automatic close, proof or draft rewrite");
            check(Arrays.equals(aggregate,Files.readAllBytes(root.resolve("timesale-state.json"))),"public replies are not copied or stored in the aggregate ledger");
            for(var raw:TimesaleStateStore.read(root.resolve("timesale-state.json")).getAsJsonArray("inquiries"))check(!raw.getAsJsonObject().has("public_replies"),"aggregate contains no duplicate public reply store");
            authorityComesFromOriginal(root,service,app,secondId,edited);
        }
        System.out.println("PASS edited public reply uses authoritative original case, exact customer view, immutable draft and single retry receipt");
        System.out.println("PASS unresolved/unrelated/foreign targets and revoked source permission rejected; Host/Origin/token guards preserved");
    }
    private static void stalePriceRequiresFreshReview()throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","");
            var app=new TimesaleDemoApp(service,tool.resolve("ui"))){
            var ids=new ArrayList<String>();
            for(int i=0;i<20;i++)ids.add(service.submit("행사 할인 금액이 결제 전에 사라졌어요.","TS-KNIT","TS-WINTER","fresh-price-"+i).get("case_identity").getAsString());
            service.approve(0);TimesaleAutomationTest.completed(service,20);
            String target=ids.get(1),oldDraft=row(service.view(),target).get("draft").getAsString();
            check(oldDraft.contains("28,000"),"first draft records the original verified amount");
            var sent=payload(ids.getFirst(),UUID.randomUUID().toString(),oldDraft);
            check(post(app,sent,app.token,app.origin()).statusCode()==200,"publish the original reply before changing the rule");
            Path firstFile=root.resolve("cases").resolve(ids.getFirst()+".json"),targetFile=root.resolve("cases").resolve(target+".json");
            byte[] originalTarget=Files.readAllBytes(targetFile),originalSent=Files.readAllBytes(firstFile);
            service.revise(1,25);var revised=TimesaleAutomationTest.completed(service,20);
            check(revised.getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==30000,"new approved rule changes the current amount to 30000");
            check(row(revised,target).get("draft").getAsString().equals(oldDraft),"old draft is preserved as historical evidence");
            check(!row(revised,target).get("can_public_reply").getAsBoolean(),"stale 28000 draft must not be publishable under the current 30000 rule");
            check(post(app,payload(target,UUID.randomUUID().toString(),oldDraft),app.token,app.origin()).statusCode()==409,"direct POST must reject a stale draft even with valid operator authority");
            check(Arrays.equals(originalTarget,Files.readAllBytes(targetFile)),"rejecting a stale reply preserves the original draft, history and replies");
            check(post(app,sent,app.token,app.origin()).statusCode()==200,"exact confirmation of an already saved reply remains possible after a price change");
            check(Arrays.equals(originalSent,Files.readAllBytes(firstFile)),"confirming the original saved reply never republishes it");
            var bulk=service.bulkPreview("확인된 최신 금액을 안내드립니다.","결제 전에 다시 확인해 주세요.");
            check(bulk.getAsJsonArray("entries").size()==19,"fresh bulk review remains available and excludes the already answered inquiry");
            for(var raw:bulk.getAsJsonArray("entries"))check(raw.getAsJsonObject().get("amount").getAsInt()==30000,"new preview uses current verified amounts rather than historical drafts");
            String fresh=service.followup().get("case_identity").getAsString();TimesaleAutomationTest.completed(service,21);
            var current=row(service.view(),fresh);check(current.get("can_public_reply").getAsBoolean(),"a newly verified draft at the latest amount can still be published");
            Path checkout=root.resolve("timesale-checkout.json");byte[] checkoutBefore=Files.readAllBytes(checkout);var changed=VocInboxRunner.read(checkout);changed.add("eligible_products",new JsonArray());WorkLifecycle.persist(checkout,changed);
            var freshRequest=payload(fresh,UUID.randomUUID().toString(),current.get("draft").getAsString());
            check(!row(service.view(),fresh).get("can_public_reply").getAsBoolean(),"unapplied checkout source hides publishing eligibility");
            check(post(app,freshRequest,app.token,app.origin()).statusCode()==409,"source mismatch blocks a new reply");
            Files.delete(checkout);
            check(!row(service.view(),fresh).get("can_public_reply").getAsBoolean(),"missing current source also hides publishing eligibility");
            check(post(app,freshRequest,app.token,app.origin()).statusCode()==409&&!Files.exists(checkout),"missing source is not recreated while checking a public reply");
            Files.write(checkout,checkoutBefore);
            check(post(app,freshRequest,app.token,app.origin()).statusCode()==200,"restoring the exact verified source permits the current draft");
        }
        System.out.println("PASS stale rule/amount and missing checkout block new individual replies; historical proof, exact retries and fresh bulk review are preserved");
    }
    private static void authorityComesFromOriginal(Path root,TimesaleDemoService service,TimesaleDemoApp app,String id,String edited)throws Exception {
        Path file=root.resolve("cases").resolve(id+".json");var original=VocInboxRunner.read(file);
        var missingDraft=original.deepCopy();missingDraft.remove("draft");WorkLifecycle.persist(file,missingDraft);
        check(!row(service.view(),id).get("can_public_reply").getAsBoolean(),"aggregate's old prepared flag cannot override missing original draft");
        check(post(app,payload(id,UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"missing authoritative draft refuses registration");
        var differentCustomer=original.deepCopy();differentCustomer.addProperty("customer","customer-other");WorkLifecycle.persist(file,differentCustomer);
        check(!row(service.view(),id).get("can_public_reply").getAsBoolean(),"original customer ownership cannot be replaced by aggregate flags");
        check(post(app,payload(id,UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"different authoritative customer refuses registration");
        var transferred=original.deepCopy();transferred.addProperty("owner","배송팀");WorkLifecycle.persist(file,transferred);
        check(!row(service.view(),id).get("can_public_reply").getAsBoolean(),"current original owner controls permission");
        check(post(app,payload(id,UUID.randomUUID().toString(),edited),app.token,app.origin()).statusCode()==409,"current owner change blocks stale publishing permission");
        WorkLifecycle.persist(file,original);
    }
    private static void wrongHost(TimesaleDemoApp app,JsonObject payload)throws Exception {
        URI uri=URI.create(app.origin());byte[] body=payload.toString().getBytes(StandardCharsets.UTF_8);
        try(var socket=new Socket("127.0.0.1",uri.getPort())){
            socket.setSoTimeout(5000);String headers="POST /api/timesale/public-reply HTTP/1.1\r\nHost: attacker.invalid\r\nOrigin: "+app.origin()+"\r\nX-VOC-Token: "+app.token+"\r\nContent-Type: application/json\r\nContent-Length: "+body.length+"\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().write(body);socket.getOutputStream().flush();
            String response=new String(socket.getInputStream().readAllBytes(),StandardCharsets.UTF_8);check(response.startsWith("HTTP/1.1 403"),"wrong Host rejected");
        }
    }
}
