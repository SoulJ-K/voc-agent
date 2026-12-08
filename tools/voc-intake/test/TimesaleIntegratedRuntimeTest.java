import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Authenticated shared workspace retains original inquiries and confines campaign controls to ADMIN. */
public final class TimesaleIntegratedRuntimeTest {
    private TimesaleIntegratedRuntimeTest() { }
    private static void check(boolean value,String reason){WorkflowTest.require(value,reason);}
    public static void main(String[] args)throws Exception {
        Path root=StaffManagementTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var pins=Map.of("staff-admin","integration-admin-pin","staff-agent-1","integration-agent-pin");
        var ref=new AtomicReference<TimesaleDemoApp>();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var staff=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),account->{
                var portal=InquiryPortal.forResolution(root,account,tool,ResolutionPortalTest.fixed());
                if(account.equals("staff-admin"))portal.enableTimesale(ref.get());
                return portal;
            },0,true);
            var service=new TimesaleDemoService(root,flow,staff.origin(),customer.origin());
            var presentation=new TimesalePresentation(root,service);
            var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation)) {
            staff.bindTimesale(app);ref.set(app);
            var admin=ConsoleConnectedTest.StaffBrowser.signIn(staff,"staff-admin",pins.get("staff-admin"));
            var original=admin.send("/api/console",null,200);
            check(original.getAsJsonArray("cases").size()==6,"all six original inquiries remain in authenticated workspace");
            check(original.has("timesale_demo")&&original.getAsJsonObject("timesale_demo").get("received_count").getAsInt()==0,"administrator control is attached without generating inquiries on GET");
            var state=admin.send("/api/timesale",null,200);String token=state.get("request_token").getAsString();
            var embedded=StaffSessionTest.request(staff.origin(),"/timesale?embedded=1&run_id="+state.get("run_id").getAsString(),admin.cookie(),null,null);
            check(embedded.statusCode()==200&&embedded.body().contains("embedded-workspace"),"same-run iframe renders through the authenticated shared origin");
            check(StaffSessionTest.request(staff.origin(),"/timesale?embedded=1&run_id="+UUID.randomUUID(),admin.cookie(),null,null).statusCode()==403,"another run cannot render the iframe");
            check(StaffSessionTest.request(app.origin(),"/api/timesale",null,null,null).statusCode()==403,"internal standalone port cannot bypass staff authentication");
            var started=StaffSessionTest.request(staff.origin(),"/api/timesale/start",admin.cookie(),"{\"interval_ms\":100}",token);
            check(started.statusCode()==200,"authenticated administrator can start the local campaign");
            long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while(service.view().getAsJsonArray("inquiries").size()<2&&System.nanoTime()<end)Thread.sleep(20);
            service.pause();var combined=admin.send("/api/console",null,200);
            check(combined.getAsJsonArray("cases").size()>6,"incoming reports append to the original inquiry list");
            var worker=ConsoleConnectedTest.StaffBrowser.signIn(staff,"staff-agent-1",pins.get("staff-agent-1"));
            check(!worker.send("/api/console",null,200).has("timesale_demo"),"ordinary staff do not gain campaign authority");
            worker.send("/api/timesale",null,403);
            check(StaffSessionTest.request(staff.origin(),"/api/timesale",null,null,null).statusCode()==401,"logged-out caller cannot read campaign data");
            var pinned=StaffSessionTest.request(staff.origin(),"/?run_id="+state.get("run_id").getAsString(),admin.cookie(),null,null);
            check(pinned.statusCode()==200,"same-run Slack link opens the authenticated shared operations page");
            System.out.println("PASS original inquiry preservation, new intake in same workspace, ADMIN controls, session and pinned links");
        }
    }
}
