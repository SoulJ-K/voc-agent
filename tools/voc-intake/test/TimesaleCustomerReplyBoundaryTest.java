import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** Independently checks local public-reply ownership, idempotency and customer-only projection. */
public final class TimesaleCustomerReplyBoundaryTest {
    private static final HttpClient CLIENT=HttpClient.newHttpClient();
    private static void check(boolean condition,String reason){if(!condition)throw new AssertionError(reason);}
    private static String str(JsonObject object,String key){return object.get(key).getAsString();}
    private static JsonObject obj(String... values){var result=new JsonObject();for(int i=0;i<values.length;i+=2)result.addProperty(values[i],values[i+1]);return result;}
    private static HttpResponse<String> call(TimesaleDemoApp app,String route,JsonObject payload,boolean token)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(app.origin()+route)).timeout(Duration.ofSeconds(10));
        if(payload==null)request.GET();else{
            request.header("Content-Type","application/json").header("Origin",app.origin()).POST(HttpRequest.BodyPublishers.ofString(payload.toString()));
            if(token)request.header("X-VOC-Token",app.token);
        }
        return CLIENT.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    private static JsonObject customerView(InquiryPortal portal)throws Exception {
        var response=InquiryPortalTest.request(portal.origin(),"GET","/api/view",null,null,portal.origin());
        check(response.statusCode()==200,"고객별 읽기 조회가 가능해야 합니다.");return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    private static JsonObject find(JsonArray rows,String identity){
        for(var raw:rows){var row=raw.getAsJsonObject();if(identity.equals(str(row,"case_identity")))return row;}
        throw new AssertionError("현재 고객의 정확한 문의가 조회돼야 합니다.");
    }
    private static void privateWorkHidden(JsonObject row){
        for(String hidden:List.of("draft","draft_edit","history","model_history","staff_task","timesale_resolution","completion_check","ai_reason","ai_quote","collaboration"))
            check(!row.has(hidden),"내부 처리 자료는 고객 화면에 노출하면 안 됩니다: "+hidden);
        check(!row.get("can_public_reply").getAsBoolean(),"고객은 직원 공개 답변 등록 권한이 없습니다.");
        for(var raw:row.getAsJsonArray("public_replies"))check(!raw.getAsJsonObject().has("account"),"공개 답변에서 내부 계정 식별자를 숨겨야 합니다.");
    }
    private static void waitForDrafts(TimesaleDemoService service)throws Exception {
        long deadline=System.nanoTime()+10_000_000_000L;
        while(System.nanoTime()<deadline){var view=service.view();if("COMPLETED".equals(str(view.getAsJsonObject("automation"),"state")))return;Thread.sleep(25);}
        throw new AssertionError("고객 답변 시험 전 승인된 할인 적용과 초안 준비가 완료돼야 합니다.");
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var fixed=ResolutionPortalTest.fixed();
        try(var workflow=new ResolutionWorkflow(root,fixed);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed);
            var other=InquiryPortal.forResolution(root,"customer-other",tool,fixed);
            var service=new TimesaleDemoService(root,workflow,"",customer.origin());
            var app=new TimesaleDemoApp(service,tool.resolve("ui"))) {
            for(int i=0;i<20;i++)service.submit("행사 할인 안 돼요. 마지막 결제창은 정가예요.",i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","reply-boundary-"+i);
            service.approve(0);waitForDrafts(service);
            var before=service.view();String identity=str(before.getAsJsonArray("inquiries").get(0).getAsJsonObject(),"case_identity");
            String untouchedIdentity=str(before.getAsJsonArray("inquiries").get(1).getAsJsonObject(),"case_identity");
            var beforeCustomer=find(customerView(customer).getAsJsonArray("cases"),identity);
            check(beforeCustomer.getAsJsonArray("public_replies").isEmpty(),"초안 작성만으로 고객 답변을 자동 등록하면 안 됩니다.");privateWorkHidden(beforeCustomer);
            check(customerView(other).getAsJsonArray("cases").isEmpty(),"다른 고객은 타인의 문의 원문을 조회하면 안 됩니다.");
            String edited="할인 금액이 정상 반영된 것을 확인했습니다. 결제 화면에서 다시 확인해 주세요. 직원이 검토해 수정한 안내입니다.";
            String requestId=UUID.randomUUID().toString();var payload=obj("case_identity",identity,"id",requestId,"body",edited);
            check(call(app,"/api/timesale/public-reply",payload,false).statusCode()==403,"현재 담당자의 요청 확인 없이 공개 답변을 등록하면 안 됩니다.");
            var posted=call(app,"/api/timesale/public-reply",payload,true);
            check(posted.statusCode()==200,"직원이 검토·수정한 답변을 선택한 문의에 등록할 수 있어야 합니다. actual="+posted.statusCode());
            var customerAfter=find(customerView(customer).getAsJsonArray("cases"),identity);privateWorkHidden(customerAfter);
            check(customerAfter.getAsJsonArray("public_replies").size()==1,"선택한 문의에 공개 답변이 한 개 보여야 합니다.");
            check(edited.equals(str(customerAfter.getAsJsonArray("public_replies").get(0).getAsJsonObject(),"body")),"초안이 아니라 직원이 수정한 본문이 고객에게 보여야 합니다.");
            check(find(customerView(customer).getAsJsonArray("cases"),untouchedIdentity).getAsJsonArray("public_replies").isEmpty(),"같은 고객의 다른 문의에 답변을 복사하면 안 됩니다.");
            check(customerView(other).getAsJsonArray("cases").isEmpty(),"등록 후에도 다른 고객에게 문의·답변을 보여주면 안 됩니다.");
            var visible=JsonParser.parseString(call(app,"/api/timesale",null,false).body()).getAsJsonObject();
            var selected=find(visible.getAsJsonArray("inquiries"),identity);
            check(selected.getAsJsonArray("public_replies").size()==1,"직원 화면도 같은 문의의 등록 답변을 조회해야 합니다.");
            check(selected.has("public_reply_count")&&selected.get("public_reply_count").getAsInt()==1,"직원 화면의 등록 답변 개수는 실제 답변과 같아야 합니다.");
            check(selected.has("can_public_reply")&&selected.get("can_public_reply").getAsBoolean(),"현재 담당자의 답변 등록 가능 상태가 필요합니다.");
            check(selected.has("customer_case_url")&&str(selected,"customer_case_url").equals(customer.origin()+"/#case/"+identity),"고객 확인 링크는 해당 문의로 정확히 연결돼야 합니다.");
            System.out.println("PASS edited reply appears only on the owning customer's selected inquiry with internal work hidden");
            Path original=root.resolve("cases").resolve(identity+".json");String saved=Files.readString(original);
            for(int i=0;i<3;i++) {customerView(customer);customerView(other);call(app,"/api/timesale",null,false);}
            check(Files.readString(original).equals(saved),"공개 답변 확인 GET을 반복해도 원본 이력·답변을 변경하면 안 됩니다.");
            check(call(app,"/api/timesale/public-reply",payload,true).statusCode()==200,"같은 요청 식별자의 확인 재전달은 성공 결과를 재사용해야 합니다.");
            check(Files.readString(original).equals(saved),"응답 유실 후 같은 요청을 재전달해도 답변·이력을 추가하면 안 됩니다.");
            var changed=payload.deepCopy();changed.addProperty("body","같은 식별자의 다른 본문");
            check(call(app,"/api/timesale/public-reply",changed,true).statusCode()==409,"같은 요청 식별자를 다른 본문에 재사용하면 거부해야 합니다.");
            check(Files.readString(original).equals(saved),"충돌 요청 뒤에도 처음 등록한 답변을 보존해야 합니다.");
            System.out.println("PASS read-only polling and repeated request identity preserve one public reply without changing drafts or history");
        }
        System.out.println("RESULT passed=2 failed=0");
    }
}
