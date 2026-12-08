import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** Independent local bulk-publication contract checks; all fixtures are fresh and no live AI/org is used. */
public final class TimesaleBulkBoundaryTest {
    private static final HttpClient CLIENT=HttpClient.newHttpClient();
    private static final Path TOOL=WorkflowTest.ROOT.resolve("tools/voc-intake");
    private static int passed;
    private static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    private static String str(JsonObject object,String key){return object.get(key).getAsString();}
    private static JsonObject obj(String... values){var object=new JsonObject();for(int i=0;i<values.length;i+=2)object.addProperty(values[i],values[i+1]);return object;}
    private static JsonObject json(HttpResponse<String> response){return JsonParser.parseString(response.body()).getAsJsonObject();}
    private static HttpResponse<String> call(TimesaleDemoApp app,String route,JsonObject body,boolean authorized)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(app.origin()+route)).timeout(Duration.ofSeconds(15));
        if(body==null)request.GET();else{request.header("Origin",app.origin()).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString()));if(authorized)request.header("X-VOC-Token",app.token);}
        return CLIENT.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    private static JsonObject customer(InquiryPortal portal)throws Exception {
        var response=InquiryPortalTest.request(portal.origin(),"GET","/api/view",null,null,portal.origin());check(response.statusCode()==200,"고객별 조회");return json(response);
    }
    private static JsonObject find(JsonArray rows,String id){for(var raw:rows){var row=raw.getAsJsonObject();if(id.equals(str(row,"case_identity")))return row;}throw new AssertionError("정확한 문의 조회");}
    private static JsonObject batch(JsonObject view){check(view.has("bulk_reply")&&view.get("bulk_reply").isJsonObject(),"서버가 고정한 일괄 미리보기 필요");return view.getAsJsonObject("bulk_reply");}
    private static JsonObject ticket(JsonObject frozen){return obj("batch_id",str(frozen,"batch_id"),"preview_fingerprint",str(frozen,"preview_fingerprint"));}
    private static void awaitDrafts(TimesaleDemoService service)throws Exception {
        long until=System.nanoTime()+10_000_000_000L;while(System.nanoTime()<until){if("COMPLETED".equals(str(service.view().getAsJsonObject("automation"),"state")))return;Thread.sleep(20);}throw new AssertionError("일괄 답변 시험 전 할인 해결·초안 준비");
    }
    private static JsonObject awaitBatch(TimesaleDemoApp app)throws Exception {
        long until=System.nanoTime()+10_000_000_000L;JsonObject last=null;while(System.nanoTime()<until){last=batch(json(call(app,"/api/timesale",null,false)));if(Set.of("COMPLETED","PARTIAL","INTERRUPTED").contains(str(last,"state")))return last;Thread.sleep(20);}throw new AssertionError("일괄 실행 종료 확인: "+last);
    }
    private static int replyCount(JsonObject view){int n=0;for(var raw:view.getAsJsonArray("cases"))n+=raw.getAsJsonObject().getAsJsonArray("public_replies").size();return n;}
    private static Map<String,String> originalCases(Path root,JsonArray rows)throws Exception {
        var originals=new TreeMap<String,String>();for(var raw:rows){var row=raw.getAsJsonObject();String id=str(row,"case_identity");originals.put(id,Files.readString(root.resolve("cases").resolve(id+".json")));}return originals;
    }
    private static JsonObject read(Path path)throws Exception{return JsonParser.parseString(Files.readString(path)).getAsJsonObject();}
    private static final class Scenario implements AutoCloseable {
        final Path root;
        final ResolutionWorkflow workflow;
        final InquiryPortal customer,other;
        final TimesaleDemoService service;
        final TimesaleDemoApp app;
        Scenario()throws Exception {
            root=ResolutionPortalTest.fixture();var fixed=ResolutionPortalTest.fixed();workflow=new ResolutionWorkflow(root,fixed);
            customer=InquiryPortal.forResolution(root,"customer-verified",TOOL,fixed);other=InquiryPortal.forResolution(root,"customer-other",TOOL,fixed);
            service=new TimesaleDemoService(root,workflow,"",customer.origin());app=new TimesaleDemoApp(service,TOOL.resolve("ui"));
            for(int i=0;i<20;i++)service.submit("행사 할인 안 돼요. 결제 화면이 정가예요.",i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","independent-bulk-"+i);
            service.approve(0);awaitDrafts(service);
        }
        @Override public void close(){app.close();service.close();other.close();customer.close();workflow.close();}
    }
    private static void frozenPreviewCorrectPricesAndUnknownReceipt()throws Exception {
        Path persisted;JsonObject frozen;Map<String,String> completedFiles;JsonArray inquiries;
        try(var s=new Scenario()) {
            persisted=s.root;var state=s.service.view();inquiries=state.getAsJsonArray("inquiries").deepCopy();
            String priorId=str(inquiries.get(0).getAsJsonObject(),"case_identity"),priorBody="이미 담당자가 개별 검토해 등록한 답변입니다.";
            s.service.publicReply(obj("case_identity",priorId,"id",UUID.randomUUID().toString(),"body",priorBody));
            var before=originalCases(s.root,inquiries);
            var opening=obj("opening","안녕하세요. 문의하신 행사 혜택을 확인했습니다.","closing","결제 전 할인 금액을 다시 확인해 주세요.");
            check(call(s.app,"/api/timesale/bulk-preview",opening,false).statusCode()==403,"미확인 담당자 요청 거부");
            var response=call(s.app,"/api/timesale/bulk-preview",opening,true);
            check(response.statusCode()==200,"실제 서버의 일괄 미리보기 경로 필요. actual="+response.statusCode());frozen=batch(json(response));
            check("PREVIEW".equals(str(frozen,"state")),"미리보기만으로 등록 시작 금지");
            check(frozen.get("total_count").getAsInt()==19&&frozen.getAsJsonArray("entries").size()==19,"기존 답변이 있는 한 건을 제외한 19건 미리보기");
            check(originalCases(s.root,inquiries).equals(before),"미리보기는 원래 문의·댓글·이력을 변경하지 않음");
            var products=new HashMap<String,JsonObject>();for(var raw:state.getAsJsonObject("campaign").getAsJsonArray("products")){var p=raw.getAsJsonObject();products.put(str(p,"id"),p);}
            var seen=new HashSet<String>();for(var raw:frozen.getAsJsonArray("entries")) {
                var entry=raw.getAsJsonObject();String id=str(entry,"case_identity");check(!id.equals(priorId)&&seen.add(id),"기존 답변 제외·대상 중복 없음");
                var source=find(inquiries,id);check(str(source,"product_id").equals(str(entry,"product_id")),"원래 문의 상품 연결 보존");
                var product=products.get(str(entry,"product_id"));long expected=product.get("price").getAsLong()*(100-state.getAsJsonObject("campaign").get("discount_percent").getAsInt())/100;
                check(entry.get("amount").getAsLong()==expected,"서버가 상품별 확인 금액 삽입");String body=str(entry,"body"),compact=body.replace(",","").replaceAll("\\s+","");
                check(body.contains(str(product,"name"))&&compact.contains(expected+"원"),"미리보기에 해당 상품명·올바른 금액 포함");
                for(var other:products.values())if(!str(other,"id").equals(str(product,"id")))check(!body.contains(str(other,"name")),"다른 상품명을 같은 고객 답변에 섞지 않음");
                check(UUID.fromString(str(entry,"request_id")).toString().equals(str(entry,"request_id")),"각건에 고정 요청 식별자 필요");
            }
            var forged=ticket(frozen);forged.addProperty("body","임의 본문과 1원");forged.addProperty("amount",1);forged.add("case_identities",new JsonArray());
            check(call(s.app,"/api/timesale/bulk-publish",forged,true).statusCode()==409,"클라이언트의 임의 본문·대상·금액 주입 거부");
            var wrong=ticket(frozen);wrong.addProperty("preview_fingerprint","0".repeat(64));check(call(s.app,"/api/timesale/bulk-publish",wrong,true).statusCode()==409,"검토한 미리보기 지문과 다르면 거부");
            for(int i=0;i<3;i++){call(s.app,"/api/timesale",null,false);customer(s.customer);}
            check(originalCases(s.root,inquiries).equals(before),"GET 반복이나 위조 요청은 등록하지 않음");
            // An earlier per-case write succeeded but its bulk acknowledgement was lost. Preserve the frozen UUID/body.
            var unknown=frozen.getAsJsonArray("entries").get(0).getAsJsonObject();
            s.workflow.publicReply(s.workflow.actor("catalog"),obj("case_identity",str(unknown,"case_identity"),"id",str(unknown,"request_id"),"body",str(unknown,"body")));
            check(call(s.app,"/api/timesale/bulk-publish",ticket(frozen),true).statusCode()==200,"명시한 미리보기만 실행하고 이미 성공한 같은 요청은 확인 재사용");
            var done=awaitBatch(s.app);check("COMPLETED".equals(str(done,"state")),"확인된 전체 대상의 등록 완료");
            var visible=customer(s.customer);check(replyCount(visible)==20,"기존 한 건과 새 19건이 각각 한 개씩 존재");
            check(str(find(visible.getAsJsonArray("cases"),priorId).getAsJsonArray("public_replies").get(0).getAsJsonObject(),"body").equals(priorBody),"기존 개별 답변 원문 보존");
            for(var raw:frozen.getAsJsonArray("entries")) {
                var entry=raw.getAsJsonObject();var row=find(visible.getAsJsonArray("cases"),str(entry,"case_identity"));var replies=row.getAsJsonArray("public_replies");
                check(replies.size()==1&&str(replies.get(0).getAsJsonObject(),"body").equals(str(entry,"body")),"고객의 같은 문의에 검토한 해당 상품·금액 본문만 등록");
                for(String hidden:List.of("draft","history","staff_task","timesale_resolution"))check(!row.has(hidden),"고객 내부 자료 비공개");
            }
            check(customer(s.other).getAsJsonArray("cases").isEmpty(),"다른 고객에게 일괄 답변·문의 노출 금지");
            completedFiles=originalCases(s.root,inquiries);
            for(String route:List.of("bulk-publish","bulk-retry")) {
                var repeat=call(s.app,"/api/timesale/"+route,ticket(frozen),true);check(repeat.statusCode()==200||repeat.statusCode()==409,"중복 요청은 원결과 재사용 또는 명확한 거부");
            }
            check(originalCases(s.root,inquiries).equals(completedFiles),"중복 실행·재시도는 기존 댓글·이력을 변경하지 않음");
            passed++;System.out.println("PASS fixed 19-target previews, product-specific customer replies, existing reply preservation, forged input refusal and unknown-result reconciliation");
        }
        try(var workflow=new ResolutionWorkflow(persisted,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(persisted,workflow,"","");var app=new TimesaleDemoApp(service,TOOL.resolve("ui"))) {
            var recovered=batch(json(call(app,"/api/timesale",null,false)));check(str(recovered,"batch_id").equals(str(frozen,"batch_id")),"재시작은 원래 일괄 요청을 보존");
            var retried=call(app,"/api/timesale/bulk-retry",ticket(frozen),true);check(retried.statusCode()==200||retried.statusCode()==409,"재시작 후 완료 요청은 재등록하지 않음");
            check(originalCases(persisted,inquiries).equals(completedFiles),"재시작·같은 요청 확인 뒤 성공 댓글·초안·이력 불변");
            passed++;System.out.println("PASS restart preserves frozen request identifiers and completed customer replies without replay");
        }
    }
    private static void changedAuthorityBlocksAllTargetsBeforeRegistration()throws Exception {
        try(var s=new Scenario()) {
            var response=call(s.app,"/api/timesale/bulk-preview",obj("opening","안녕하세요.","closing","확인해 주세요."),true);check(response.statusCode()==200,"미리보기 준비");var frozen=batch(json(response));
            var target=frozen.getAsJsonArray("entries").get(19).getAsJsonObject();Path original=s.root.resolve("cases").resolve(str(target,"case_identity")+".json");
            var changed=read(original);changed.addProperty("owner","품질팀");WorkLifecycle.persist(original,changed);
            var attempted=call(s.app,"/api/timesale/bulk-publish",ticket(frozen),true);check(attempted.statusCode()==409,"실행 전 전체 대상 권한을 다시 확인하고 하나라도 바뀌면 모두 보류");
            check(replyCount(customer(s.customer))==0,"뒤쪽 대상의 권한 변경을 알기 전에 앞쪽 대상부터 등록하면 안 됨");
            passed++;System.out.println("PASS a changed target authority blocks the full batch before any public reply is written");
        }
    }
    private static void interruptedSuccessfulWriteReconcilesBeforeRetry()throws Exception {
        Path persisted;JsonObject frozen;JsonArray originals;
        try(var s=new Scenario()) {
            persisted=s.root;originals=s.service.view().getAsJsonArray("inquiries").deepCopy();
            var response=call(s.app,"/api/timesale/bulk-preview",obj("opening","안녕하세요.","closing","할인 금액을 확인해 주세요."),true);check(response.statusCode()==200,"중단 복구 미리보기 준비");frozen=batch(json(response));
            var first=frozen.getAsJsonArray("entries").get(0).getAsJsonObject();
            // Reproduce the durable order of a worker whose case write succeeded but acknowledgement was lost.
            Path manifest=s.root.resolve("timesale-bulk-replies").resolve(str(frozen,"batch_id")+".json");
            var running=read(manifest);running.addProperty("state","RUNNING");running.addProperty("started_at",java.time.Instant.now().toString());
            running.getAsJsonArray("entries").get(0).getAsJsonObject().addProperty("attempted_at",java.time.Instant.now().toString());TimesaleStateStore.write(manifest,running);
            s.workflow.publicReply(s.workflow.actor("catalog"),obj("case_identity",str(first,"case_identity"),"id",str(first,"request_id"),"body",str(first,"body")));
            check(replyCount(customer(s.customer))==1,"원래 시도 한 건이 성공한 상태로 중단 모사");
        }
        try(var workflow=new ResolutionWorkflow(persisted,ResolutionPortalTest.fixed());
            var owner=InquiryPortal.forResolution(persisted,"customer-verified",TOOL,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(persisted,workflow,"",owner.origin());var app=new TimesaleDemoApp(service,TOOL.resolve("ui"))) {
            var interrupted=batch(json(call(app,"/api/timesale",null,false)));check("INTERRUPTED".equals(str(interrupted,"state")),"재시작은 미확인 RUNNING을 보류해야 함");
            for(int i=0;i<3;i++)call(app,"/api/timesale",null,false);
            check(replyCount(customer(owner))==1,"GET이나 재시작만으로 나머지 등록을 재실행하지 않음");
            check(call(app,"/api/timesale/bulk-retry",ticket(frozen),true).statusCode()==200,"명시적 같은 일괄 작업 재확인");
            var done=awaitBatch(app);check("COMPLETED".equals(str(done,"state"))&&done.get("registered_count").getAsInt()==20,"기존 성공을 확인한 뒤 남은 대상만 등록");
            var visible=customer(owner);check(replyCount(visible)==20,"성공 후 응답 유실 건도 중복 없이 각 한 개 등록");
            for(var raw:frozen.getAsJsonArray("entries")){
                var entry=raw.getAsJsonObject();var replies=find(visible.getAsJsonArray("cases"),str(entry,"case_identity")).getAsJsonArray("public_replies");
                check(replies.size()==1&&str(replies.get(0).getAsJsonObject(),"id").equals(str(entry,"request_id"))&&str(replies.get(0).getAsJsonObject(),"body").equals(str(entry,"body")),"재시작 뒤에도 고정 UUID와 검토 본문을 유지");
            }
            check(originals.size()==20,"원래 문의 대상 수 보존");passed++;System.out.println("PASS interrupted successful writes are reconciled by original UUID/body before explicit retry publishes remaining targets");
        }
    }
    public static void main(String[] args)throws Exception {
        frozenPreviewCorrectPricesAndUnknownReceipt();changedAuthorityBlocksAllTargetsBeforeRegistration();interruptedSuccessfulWriteReconcilesBeforeRetry();System.out.println("RESULT passed="+passed+" failed=0");
    }
}
