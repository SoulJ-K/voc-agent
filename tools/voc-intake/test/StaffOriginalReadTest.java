import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Every registered employee may read originals; workflow authority stays unchanged. */
public final class StaffOriginalReadTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static void denied(VisibilityFollowup.Step action) throws Exception {
        try{action.run();throw new AssertionError("write unexpectedly permitted");}catch(IllegalArgumentException expected){/* existing write guard */}
    }
    public static void main(String[] args) throws Exception {
        Path root=StaffManagementTest.fixture();var source=new ArrayList<JsonObject>();
        for(int i=1000;i<1003;i++)source.add(SalesforceCaseCatalogTest.row(i));
        var reads=new AtomicInteger();var catalog=new SalesforceCaseCatalog(root,SalesforceCaseCatalogTest.fixture(source,reads),Clock.systemUTC(),Runnable::run,SalesforceAdapter.APPROVED_ORG);
        var bytes=new HashMap<Path,String>();try(var files=Files.list(root.resolve("cases"))){for(var p:files.toList())bytes.put(p,Files.readString(p));}
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            for(String account:List.of("staff-admin","staff-lead-1","staff-agent-1")) {
                var actor=flow.actor(account);var view=flow.consoleList(actor,catalog);var rows=view.getAsJsonArray("cases");
                check(rows.size()==9,account+" sees six local originals and three Salesforce originals");
                check(view.get("default_source").getAsString().equals("work"),"initial view excludes preserved demo");
                check(view.get("default_team").getAsString().equals(account.equals("staff-admin")?"":"상품팀"),"initial team belongs to viewer");
                for(var raw:rows) {
                    var row=raw.getAsJsonObject();check(row.get("accessible").getAsBoolean()&&row.has("description"),"original readable for all teams");
                    if(row.has("catalog_only"))check(!row.has("management")&&!row.has("collaboration"),"display-only CRM grants no actions");
                }
            }
            var agent=flow.actor("staff-agent-1");var lead=flow.actor("staff-lead-1");
            var own=StaffManagementTest.row(flow,agent,1);var foreign=StaffManagementTest.row(flow,agent,0);
            check(own.get("assigned_to_me").getAsBoolean(),"exact individual assignment is marked");
            check(!StaffManagementTest.row(flow,lead,1).get("assigned_to_me").getAsBoolean(),"team membership alone is not personal assignment");
            check(foreign.get("original_only").getAsBoolean()&&!foreign.has("history")&&!foreign.has("collaboration")&&!foreign.has("management"),"cross-team original does not expose private work or action authority");
            check(!foreign.get("can_public_reply").getAsBoolean(),"cross-team original grants no public reply");
            denied(()->flow.publicReply(agent,ResolutionWorkflow.json("case_identity",foreign.get("case_identity").getAsString(),"id",UUID.randomUUID().toString(),"body","권한 없는 시험 답변")));
            var adminForeign=StaffManagementTest.row(flow,flow.actor("staff-admin"),0);
            denied(()->flow.manage(lead,StaffManagementTest.assignment(adminForeign,"staff-agent-0","다른 팀 배정 시도")));
            check(flow.list(flow.actor("customer-other")).getAsJsonArray("cases").isEmpty(),"customer does not gain employee original scope");
            denied(()->flow.consoleList(flow.actor("customer-verified"),catalog));
            for(var entry:bytes.entrySet())check(Files.readString(entry.getKey()).equals(entry.getValue()),"read does not mutate a case");
        }
        System.out.println("PASS employee originals: all roles, exact assignment, team defaults, read-only cross-team, unchanged writes and customer boundary");
    }
}
