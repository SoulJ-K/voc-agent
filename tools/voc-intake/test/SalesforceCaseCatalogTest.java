import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Display-only catalog: no ingest, enqueue, model or CRM mutations. */
public final class SalesforceCaseCatalogTest {
    static void check(boolean ok,String message) { if(!ok)throw new AssertionError(message); }
    static JsonObject row(int n) {
        return ResolutionWorkflow.json("Id","500"+String.format("%012d",n),"CaseNumber",String.format("%08d",n),
            "Subject",n==1042?"배송조회 오류 shp-404":"제목 "+n,"Description"," 원문\n<태그> "+n+"  ",
            "Status","Closed","Priority","Low","CreatedDate","2026-11-01T00:00:00.000+0000");
    }
    static SalesforceCaseCatalog.Query fixture(List<JsonObject> rows,AtomicInteger reads) {
        return q->{
            reads.incrementAndGet();var result=new JsonObject();result.addProperty("done",true);var records=new JsonArray();
            if(q.contains("FROM Organization"))records.add(ResolutionWorkflow.json("Id",SalesforceAdapter.APPROVED_ORG,
                "OrganizationType","Developer Edition","IsSandbox","false"));
            else if(!q.contains("COUNT()")) {
                String after=q.contains("Id > '")?q.split("Id > '")[1].split("'")[0]:"";
                rows.stream().filter(r->r.get("Id").getAsString().compareTo(after)>0).limit(200).forEach(r->records.add(r.deepCopy()));
            }
            result.addProperty("totalSize",q.contains("COUNT()")?rows.size():records.size());result.add("records",records);return result;
        };
    }
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture();var reads=new AtomicInteger();var source=new ArrayList<JsonObject>();
        for(int i=1000;i<1451;i++)source.add(row(i));
        var query=fixture(source,reads);var now=new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-07T00:00:00Z"));
        Clock clock=new Clock(){public java.time.ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(java.time.ZoneId z){return this;}public Instant instant(){return now.get();}};
        var catalog=new SalesforceCaseCatalog(root,query,clock,Runnable::run,SalesforceAdapter.APPROVED_ORG);
        var view=catalog.view();check(view.getAsJsonArray("records").size()==451,"all keyset pages including Closed");
        check(view.get("state").getAsString().equals("CURRENT"),"complete success state");
        int before=reads.get();for(int i=0;i<20;i++)catalog.view();check(reads.get()==before,"four-second polls reuse server cache");
        var fixed=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new AssertionError("catalog must never call model");});
        var staff=new JsonArray();for(String role:List.of("ADMIN","TEAM_LEAD","STAFF")){
            var member=ResolutionWorkflow.json("account","staff-"+role.toLowerCase(Locale.ROOT).replace('_','-'),
                "team",role.equals("ADMIN")?"운영 관리자":"주문팀","display_name",role,"role",role);
            member.add("permissions",new JsonArray());staff.add(member);
        }
        var directory=new JsonObject();directory.addProperty("synthetic",true);directory.add("staff",staff);
        Files.writeString(root.resolve("collaboration-staff.json"),directory.toString());
        try(var workflow=new ResolutionWorkflow(root,fixed)) {
            var admin=workflow.actor("staff-admin");
            var data=workflow.consoleList(admin,catalog);check(data.getAsJsonArray("cases").size()==451,"admin sees entire catalog");
            var selected=data.getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(r->r.get("case_number").getAsString().equals("00001042")).findFirst().orElseThrow();
            check(selected.get("subject").getAsString().equals("배송조회 오류 shp-404"),"1042 is Salesforce shipping original");
            check(selected.get("description").equals(row(1042).get("Description")),"description whitespace preserved");
            check(selected.get("owner").getAsString().equals("미배정")&&!selected.has("management"),"no invented team or action rights");
            for(String account:List.of("staff-team-lead","staff-staff"))
                check(workflow.consoleList(workflow.actor(account),catalog).getAsJsonArray("cases").size()==451,"all registered staff read catalog originals: "+account);
            check(workflow.consoleList(workflow.actor("order"),catalog).getAsJsonArray("cases").isEmpty(),"synthetic host role does not inherit employee catalog access");
            check(workflow.list(admin).getAsJsonArray("cases").isEmpty(),"generic view has no full catalog");
            check(workflow.list(workflow.actor("customer-verified")).getAsJsonArray("cases").isEmpty(),"customer has no full catalog");
            check(Files.notExists(root.resolve("cases")),"no ingestion or workflow writes");
        }
        now.set(now.get().plusSeconds(301));
        source.remove(0); // a later complete snapshot replaces the former one, including deletions
        check(catalog.view().getAsJsonArray("records").size()==450,"successful refresh replaces snapshot");
        var failing=new SalesforceCaseCatalog(root,q->{throw new IllegalStateException("private CLI text");},clock,Runnable::run,SalesforceAdapter.APPROVED_ORG);
        var stale=failing.view();check(stale.get("state").getAsString().equals("STALE")&&stale.getAsJsonArray("records").size()==450,"failure preserves last complete cache");
        check(!stale.toString().contains("private CLI text"),"no raw CLI error leakage");
        var partial=new SalesforceCaseCatalog(ResolutionPortalTest.fixture(),q->{var r=query.read(q);if(!q.contains("Organization")&&!q.contains("COUNT()"))r.addProperty("done",false);return r;},clock,Runnable::run,SalesforceAdapter.APPROVED_ORG);
        check(partial.view().get("state").getAsString().equals("FAILED"),"partial page never succeeds");
        for(String fault:List.of("count","duplicate","missing-field","wrong-org")) {
            var rejected=new SalesforceCaseCatalog(ResolutionPortalTest.fixture(),q->{
                var r=query.read(q);
                if(fault.equals("count")&&q.contains("COUNT()"))r.addProperty("totalSize",999);
                var items=r.getAsJsonArray("records");
                if(!items.isEmpty()) {
                    if(fault.equals("wrong-org")&&q.contains("Organization"))items.get(0).getAsJsonObject().addProperty("OrganizationType","Enterprise Edition");
                    if(!q.contains("Organization")) {
                        if(fault.equals("duplicate"))items.get(1).getAsJsonObject().add("Id",items.get(0).getAsJsonObject().get("Id"));
                        if(fault.equals("missing-field"))items.get(0).getAsJsonObject().remove("Description");
                    }
                }
                return r;
            },clock,Runnable::run,SalesforceAdapter.APPROVED_ORG);
            check(rejected.view().get("state").getAsString().equals("FAILED"),fault+" cannot be a successful catalog");
        }
        System.out.println("PASS full catalog: 451 rows, pagination, closed originals, 1042, cache, failure and role boundaries");
    }
}
