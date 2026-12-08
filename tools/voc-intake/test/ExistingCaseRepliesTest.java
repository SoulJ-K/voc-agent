import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** No real CRM/model calls: verifies original Case binding and uncertain-send recovery. */
public final class ExistingCaseRepliesTest {
    private ExistingCaseRepliesTest(){}
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static final class Wire implements SalesforceTimesaleTransport.Transport {
        JsonObject source;final JsonArray comments=new JsonArray();int posts;boolean loseResponse;
        Wire(JsonObject value){source=value.deepCopy();}
        public JsonObject organization(VisibilityFollowup.Step guard)throws Exception{guard.run();return SalesforceTimesaleTransport.json("Id","00D000000000001","OrganizationType","Developer Edition","IsSandbox",false);}
        public JsonArray query(String q,VisibilityFollowup.Step guard)throws Exception{guard.run();var out=new JsonArray();if(q.contains("FROM CaseComment")){for(var x:comments)out.add(x.deepCopy());}else out.add(source.deepCopy());return out;}
        public void createCases(JsonArray rows,VisibilityFollowup.Step guard){throw new AssertionError("reply path cannot create Cases");}
        public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception{guard.run();posts++;var row=payload.deepCopy();row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",posts));comments.add(row);if(loseResponse){loseResponse=false;throw new java.io.IOException("synthetic response loss");}}
    }
    static JsonObject row(){var row=SalesforceTimesaleTransport.json("id",UUID.randomUUID().toString(),"owner","주문팀","status","READY","body","주문 내역이 안 보여요.","draft","내부 검증 원문 보존","customer_reply_draft","주문은 접수되어 있습니다. 추가 결제를 하지 말아 주세요.");row.add("crm_source",SalesforceTimesaleTransport.json("Id","500000000000001AAA","Subject","주문 확인","Description","주문 내역이 안 보여요.","Order_Number__c",null));return row;}
    public static void main(String[] args)throws Exception{
        var root=Files.createTempDirectory(Path.of(System.getenv("HERMES_HOME"),"cache/scratch"),"existing-reply-test-");var row=row();var wire=new Wire(row.getAsJsonObject("crm_source"));var enabled=new java.util.concurrent.atomic.AtomicBoolean(true);var guard=new VisibilityFollowup.Step(){public void run(){VocIntake.require(enabled.get(),"synthetic approval revoked");}};var service=new ExistingCaseReplies(root,wire,"00D000000000001",Set.of("500000000000001AAA"),guard,Clock.systemUTC());String request=UUID.randomUUID().toString();var payload=SalesforceTimesaleTransport.json("case_identity",row.get("id").getAsString(),"id",request,"body","\n 담당자가 수정했습니다. 주문은 접수되어 있으니 추가 결제하지 말아 주세요. \n");wire.loseResponse=true;
        var receipt=service.publish(row,null,payload);check(receipt.get("registered").getAsBoolean()&&receipt.get("result_recorded").getAsBoolean(),"public and internal receipts independently verified");check(wire.posts==2,"lost POST response is reconciled without duplicate");service.publish(row,null,payload);check(wire.posts==2,"same request reads original receipts");
        check(wire.comments.get(0).getAsJsonObject().get("CommentBody").equals(payload.get("body")),"exact human body unchanged");check(wire.comments.get(0).getAsJsonObject().get("IsPublished").getAsBoolean()&&!wire.comments.get(1).getAsJsonObject().get("IsPublished").getAsBoolean(),"public answer and internal audit separated");
        var changed=payload.deepCopy();changed.addProperty("body","다른 본문");try{service.publish(row,null,changed);throw new AssertionError("changed retry must fail");}catch(IllegalArgumentException expected){ }
        var other=row.deepCopy();other.getAsJsonObject("crm_source").addProperty("Description","원문이 바뀜");try{service.publish(other,null,payload);throw new AssertionError("changed source must fail");}catch(IllegalArgumentException expected){ }
        var legacy=row.deepCopy();legacy.addProperty("crm_subject",row.getAsJsonObject("crm_source").get("Subject").getAsString());legacy.getAsJsonObject("crm_source").remove("Subject");legacy.getAsJsonObject("crm_source").remove("Description");service.publish(legacy,null,payload);check(wire.posts==2,"legacy sparse CRM identity uses unchanged stored subject and body");
        service.customerOrigin("http://127.0.0.1:12345");var projected=new JsonObject();service.decorate(row,projected);String url=projected.get("customer_case_url").getAsString();var path=java.net.URI.create(url).getPath();var visible=service.customerView(path);check(visible.getAsJsonArray("public_replies").size()==1,"customer reads verified Salesforce answer");check(!visible.toString().contains("내부 검증")&&!visible.toString().contains("VOC-CASE-RESULT"),"customer never sees internal audit");
        try{service.customerView(path.replace(row.get("id").getAsString(),UUID.randomUUID().toString()));throw new AssertionError("other case link forbidden");}catch(IllegalArgumentException expected){ }
        check(wire.posts==2,"all customer reads are read only");enabled.set(false);try{var fresh=payload.deepCopy();fresh.addProperty("id",UUID.randomUUID().toString());service.publish(row,null,fresh);throw new AssertionError("revoked guard cannot POST");}catch(IllegalArgumentException expected){ }check(wire.posts==2,"revoked policy sends nothing");service.close();System.out.println("PASS existing Case exact human reply, lost response/no duplicate, immutable source, customer capability and internal evidence exclusion; real external calls0");
    }
}
