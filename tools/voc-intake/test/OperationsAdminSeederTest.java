import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fake CRM only; no external credentials, model or network. */
public final class OperationsAdminSeederTest {
    private OperationsAdminSeederTest(){}
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static void denied(WorkflowTest.Check action)throws Exception{try{action.run();throw new AssertionError("must hold");}catch(IllegalArgumentException expected){}}
    static final class Wire implements SalesforceTimesaleTransport.Transport {
        final JsonArray rows=new JsonArray();int posts,limit=25;boolean lose;
        Wire(){rows.add(original("500000000009999AAA","기존 문의","원래 본문"));}
        static JsonObject original(String id,String subject,String body){var o=SalesforceTimesaleTransport.json("Id",id,"CaseNumber",id.substring(3,10),"Subject",subject,"Description",body,"OwnerId","005000000000001AAA","Status","New","Origin","Web");o.add("ContactId",JsonNull.INSTANCE);o.add("SuppliedEmail",JsonNull.INSTANCE);return o;}
        public JsonObject organization(VisibilityFollowup.Step g)throws Exception{g.run();return SalesforceTimesaleTransport.json("Id",SalesforceAdapter.APPROVED_ORG,"OrganizationType","Developer Edition","IsSandbox",false);}
        public JsonArray query(String q,VisibilityFollowup.Step g)throws Exception{g.run();var out=new JsonArray();boolean scoped=q.contains("Subject IN"),protectedOnly=q.contains("Id NOT IN");if(scoped)check(q.contains("\\'"),"apostrophe escaped in SOQL");for(var raw:rows){boolean generated=raw.getAsJsonObject().get("Subject").getAsString().startsWith("[VOC-ADMIN-");if(scoped?generated:!protectedOnly||!generated)out.add(raw.deepCopy());}return out;}
        public void createCases(JsonArray records,VisibilityFollowup.Step g)throws Exception{g.run();posts++;check(records.size()==25,"one batch exactly25");for(int i=0;i<Math.min(limit,records.size());i++){var r=records.get(i).getAsJsonObject();rows.add(original(String.format(Locale.ROOT,"500%012dAAA",i+1),r.get("Subject").getAsString(),r.get("Description").getAsString()));}if(lose)throw new java.io.IOException("acknowledgement lost");}
        public void createComment(JsonObject p,VisibilityFollowup.Step g){throw new AssertionError("no comments during seed");}
    }
    private static JsonArray definitions(){var a=new JsonArray();for(int i=0;i<25;i++)a.add(SalesforceTimesaleTransport.json("key","OP-"+i,"subject","고객's 문의 "+i,"body","다양한 가상 문의 원문 "+i,"synthetic",true));return a;}
    private static JsonObject drafts(JsonArray a){var rows=new JsonArray();for(var raw:a)rows.add(SalesforceTimesaleTransport.json("key",raw.getAsJsonObject().get("key").getAsString(),"draft","검토용 고객 초안"));var out=new JsonObject();out.add("cases",rows);return out;}
    private static Path fresh()throws Exception{return Files.createTempDirectory(Path.of(System.getenv("HERMES_HOME"),"cache/scratch"),"admin-seed-test-");}
    private static JsonArray seed(Path root,Wire w,JsonArray d,JsonObject drafts)throws Exception{return OperationsAdminSeeder.seed(d,drafts,root,w,SalesforceAdapter.APPROVED_ORG,"005000000000001AAA","TEST1234","staff-admin",()->{});}
    public static void main(String[] args)throws Exception{
        var d=definitions();var replies=drafts(d);var w=new Wire();w.lose=true;Path root=fresh();JsonObject old=w.rows.get(0).getAsJsonObject().deepCopy();var result=seed(root,w,d,replies);check(result.size()==25&&w.posts==1&&w.rows.get(0).equals(old),"25 exact originals and old Case preservation despite lost response");seed(root,w,d,replies);check(w.posts==1,"same run never reposts");var changed=d.deepCopy();changed.get(0).getAsJsonObject().addProperty("body","다른 원문");denied(()->seed(root,w,changed,replies));check(w.posts==1,"changed scope blocks");w.rows.get(0).getAsJsonObject().addProperty("Description","기존 문의 외부 변경");denied(()->seed(root,w,d,replies));check(w.posts==1,"old original change blocks even retry");
        var partial=new Wire();partial.limit=12;Path partialRoot=fresh();denied(()->seed(partialRoot,partial,d,replies));denied(()->seed(partialRoot,partial,d,replies));check(partial.posts==1,"partial creation stays held without another POST");var invalid=d.deepCopy();invalid.get(0).getAsJsonObject().addProperty("synthetic",false);var never=new Wire();denied(()->seed(fresh(),never,invalid,replies));check(never.posts==0,"nonfictional corpus cannot create");
        System.out.println("PASS single25 batch, exact original preservation, lost acknowledgement, immutable scope, partial hold and no duplicate POST; external calls0");
    }
}
