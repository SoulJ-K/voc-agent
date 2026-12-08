import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** The existing console is the entry point; GET never creates inquiries or approves rules. */
public final class TimesaleWorkspaceTest {
    private static final HttpClient CLIENT=HttpClient.newHttpClient();
    private TimesaleWorkspaceTest() { }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static final class Timer implements TimesalePresentation.Timer {
        Runnable action;int calls;
        @Override public void schedule(Runnable action,long delay){this.action=action;calls++;}
        @Override public void close(){ }
    }
    private static void check(boolean okay,String message){if(!okay)throw new AssertionError(message);}
    private static HttpResponse<String> call(String base,String path,String token,String origin)throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base+path));
        if(token==null)request.GET();else request.header("Content-Type","application/json").header("Origin",origin).header("X-VOC-Token",token).POST(HttpRequest.BodyPublishers.ofString("{}"));
        return CLIENT.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");var time=new Time();var timer=new Timer();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var operations=InquiryPortal.forResolution(root,"catalog",tool,ResolutionPortalTest.fixed());
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,operations.origin(),customer.origin(),time);
            var presentation=new TimesalePresentation(root,service,time,timer);
            var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation)){
            operations.enableTimesale(app);
            var html=call(operations.origin(),"/",null,null);check(html.statusCode()==200&&html.body().contains("timesale-tab")&&html.body().contains("전체 문의"),"existing console contains its original list and the contextual control tab");
            check(html.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-src 'self'"),"only the same-origin control view may be embedded");
            var view=JsonParser.parseString(call(operations.origin(),"/api/console",null,null).body()).getAsJsonObject();var meta=view.getAsJsonObject("timesale_demo");String run=meta.get("run_id").getAsString();
            check(meta.get("received_count").getAsInt()==0&&timer.calls==0,"opening or polling console GET does not itself mutate the scenario");
            check(!JsonParser.parseString(call(customer.origin(),"/api/view",null,null).body()).getAsJsonObject().has("timesale_demo"),"customer views do not gain staff controls");
            try{customer.enableTimesale(app);throw new AssertionError("customer cannot attach control authority");}catch(IllegalArgumentException expected){/* expected */}
            var state=JsonParser.parseString(call(operations.origin(),"/api/timesale",null,null).body()).getAsJsonObject();String token=state.get("request_token").getAsString();
            check(call(operations.origin(),"/api/timesale/presentation/open","wrong",operations.origin()).statusCode()==403&&timer.calls==0,"wrong token cannot arm inquiry intake");
            check(call(operations.origin(),"/api/timesale/presentation/open",token,"http://example.invalid").statusCode()==403&&timer.calls==0,"foreign origin cannot arm inquiry intake");
            check(call(operations.origin(),"/api/timesale/presentation/open",token,operations.origin()).statusCode()==200&&timer.calls==1,"the console's initial client request arms the existing one-shot timer");
            call(operations.origin(),"/api/timesale/presentation/open",token,operations.origin());check(timer.calls==1,"reopening or multiple console tabs do not schedule twice");
            var frame=call(operations.origin(),"/timesale?embedded=1&run_id="+run,null,null);check(frame.statusCode()==200&&frame.body().contains("embedded-workspace"),"control content is served inside the same console origin");
            check(frame.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'self'"),"control view can be framed by its own console only");
            check(call(operations.origin(),"/?run_id="+UUID.randomUUID(),null,null).statusCode()==403,"a Slack link for another run cannot start this scenario");
            check(call(operations.origin(),"/?run_id="+run,null,null).statusCode()==200,"a pinned Slack link returns to this same console");
            time.now=time.now.plusSeconds(30);timer.action.run();long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);while(service.view().getAsJsonArray("inquiries").isEmpty()&&System.nanoTime()<end)Thread.sleep(10);service.pause();
            var after=JsonParser.parseString(call(operations.origin(),"/api/console",null,null).body()).getAsJsonObject();check(after.getAsJsonObject("timesale_demo").get("received_count").getAsInt()>0,"new inquiries update the existing console before opening the control tab");
            check(!after.getAsJsonArray("cases").isEmpty(),"the new inquiries are real entries in the existing VOC list");
            check(call(operations.origin(),"/timesale.js",null,null).statusCode()==200,"control assets resolve from the console origin");
        }
        System.out.println("PASS existing VOC console entry, contextual tab, shared-origin control, one-shot intake, pinned Slack links and authority guards");
    }
}
