import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** A controlled server timer proves countdown behavior without waiting or calling external AI. */
public final class TimesalePresentationTest {
    private TimesalePresentationTest() { }
    private static final class MutableClock extends Clock {
        private Instant now=Instant.now();
        void advance(long seconds){now=now.plusSeconds(seconds);}
        @Override public Instant instant(){return now;}
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
    }
    private static final class ManualTimer implements TimesalePresentation.Timer {
        Runnable task;int calls;long delay;boolean closed;
        @Override public void schedule(Runnable action,long milliseconds){if(closed)throw new RejectedExecutionException();task=action;calls++;delay=milliseconds;}
        void fire(){var current=task;task=null;if(current!=null)current.run();}
        @Override public void close(){closed=true;task=null;}
    }
    private static void check(boolean value,String why){if(!value)throw new AssertionError(why);}
    private static void stopSource(TimesaleDemoService source){source.close();}
    private static HttpResponse<String> post(TimesaleDemoApp app,String token,String origin,JsonObject body)throws Exception {
        var b=HttpRequest.newBuilder(URI.create(app.origin()+"/api/timesale/presentation/open")).header("Content-Type","application/json");
        if(token!=null)b.header("X-VOC-Token",token);if(origin!=null)b.header("Origin",origin);
        return HttpClient.newHttpClient().send(b.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build(),HttpResponse.BodyHandlers.ofString());
    }
    private static JsonObject view(TimesaleDemoApp app)throws Exception{return TimesaleHttpTest.state(app);}
    public static void main(String[] args)throws Exception {
        readOnlyGetAndAuthenticatedOneShotSchedule();
        interruptedScheduleNeverReplaysOnRestart();
        manualModeAndFailureArePreserved();
        storageFailureNeverLooksScheduled();
        System.out.println("RESULT presentation passed=4 failed=0");
    }
    private static void readOnlyGetAndAuthenticatedOneShotSchedule()throws Exception {
        Path root=ResolutionPortalTest.fixture(),ui=WorkflowTest.ROOT.resolve("tools/voc-intake/ui");var clock=new MutableClock();var timer=new ManualTimer();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",clock);
            var presentation=new TimesalePresentation(root,service,clock,timer);var app=new TimesaleDemoApp(service,ui,presentation)){
            var initial=view(app);check(initial.getAsJsonObject("presentation").get("enabled").getAsBoolean(),"optional presentation enabled");
            check(initial.getAsJsonObject("presentation").get("delay_seconds").getAsInt()==10,"ten-second server countdown");
            byte[] journal=Files.readAllBytes(root.resolve("timesale-presentation.json"));byte[] scenario=Files.readAllBytes(root.resolve("timesale-state.json"));
            check(TimesaleHttpTest.call(app,"/presentation",null,false).statusCode()==200,"presentation serves existing screen");view(app);view(app);
            check(Arrays.equals(journal,Files.readAllBytes(root.resolve("timesale-presentation.json")))&&Arrays.equals(scenario,Files.readAllBytes(root.resolve("timesale-state.json"))),"GET never schedules or changes journals");
            check(timer.calls==0,"GET never arms the server timer");
            check(post(app,null,app.origin(),new JsonObject()).statusCode()==403,"open requires token");
            check(post(app,app.token,"http://example.invalid",new JsonObject()).statusCode()==403,"open requires same origin");
            var altered=new JsonObject();altered.addProperty("delay_seconds",0);check(post(app,app.token,app.origin(),altered).statusCode()==409,"client cannot choose delay or interval");
            List<CompletableFuture<HttpResponse<String>>> tabs=new ArrayList<>();
            for(int i=0;i<4;i++)tabs.add(CompletableFuture.supplyAsync(()->{try{return post(app,app.token,app.origin(),new JsonObject());}catch(Exception e){throw new CompletionException(e);}}));
            for(var tab:tabs)check(tab.get(5,TimeUnit.SECONDS).statusCode()==200,"each tab sees same accepted schedule");
            var scheduled=view(app).getAsJsonObject("presentation");check(scheduled.get("state").getAsString().equals("SCHEDULED")&&timer.calls==1&&timer.delay==10000,"multiple tabs arm one ten-second timer only");
            check(Instant.parse(scheduled.get("scheduled_at").getAsString()).equals(clock.instant().plusSeconds(10)),"exact scheduled start is persisted");
            check(scheduled.get("server_now").getAsString().equals(clock.instant().toString()),"read-only server clock is provided");
            clock.advance(9);timer.fire();check(!service.view().getAsJsonObject("scenario").get("running").getAsBoolean(),"early callback cannot start before recorded time");
            check(timer.delay==1000,"remaining second is independently rescheduled");
            clock.advance(1);timer.fire();check(presentation.view().get("state").getAsString().equals("STARTED"),"server starts without any browser polling or visibility event");
            check(service.view().getAsJsonObject("scenario").get("interval_ms").getAsInt()==300,"server owns fixed 300ms interval");
            service.pause();post(app,app.token,app.origin(),new JsonObject());timer.fire();
            check(!service.view().getAsJsonObject("scenario").get("running").getAsBoolean(),"reload after started never resumes or starts another generator");
            long settled=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            while(workflow.list(workflow.actor("customer-verified")).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject).anyMatch(r->Set.of("RECEIVED","INVESTIGATING").contains(r.get("status").getAsString()))&&System.nanoTime()<settled)Thread.sleep(10);
        }
        System.out.println("PASS read-only GET, authenticated open, one schedule across tabs, exact server deadline and independent start");
    }
    private static void interruptedScheduleNeverReplaysOnRestart()throws Exception {
        Path root=ResolutionPortalTest.fixture();var clock=new MutableClock();var oldTimer=new ManualTimer();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",clock)){
            try(var first=new TimesalePresentation(root,service,clock,oldTimer)){first.open();}
            var saved=TimesaleStateStore.read(root.resolve("timesale-presentation.json"));saved.addProperty("state","SCHEDULED");TimesaleStateStore.write(root.resolve("timesale-presentation.json"),saved);
            var restartedTimer=new ManualTimer();
            try(var restarted=new TimesalePresentation(root,service,clock,restartedTimer)){
                check(restarted.view().get("state").getAsString().equals("INTERRUPTED"),"persisted scheduled intent is held on restart");
                clock.advance(30);restarted.open();restartedTimer.fire();check(restartedTimer.calls==0&&!service.view().getAsJsonObject("scenario").get("running").getAsBoolean(),"past schedule cannot replay automatically or through reload");
            }
        }
        System.out.println("PASS restart preserves scheduling evidence and holds unfinished countdown instead of replaying");
    }
    private static void manualModeAndFailureArePreserved()throws Exception {
        Path root=ResolutionPortalTest.fixture(),ui=WorkflowTest.ROOT.resolve("tools/voc-intake/ui");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","");var manual=new TimesaleDemoApp(service,ui)){
            check(!view(manual).getAsJsonObject("presentation").get("enabled").getAsBoolean(),"existing two-argument app stays manual");
            check(TimesaleHttpTest.call(manual,"/timesale",null,false).statusCode()==200,"manual screen remains available");
            check(TimesaleHttpTest.call(manual,"/presentation",null,false).statusCode()==404,"presentation is opt-in");
            check(post(manual,manual.token,manual.origin(),new JsonObject()).statusCode()==409,"disabled mode cannot schedule");
        }
        Path failed=ResolutionPortalTest.fixture();var clock=new MutableClock();var timer=new ManualTimer();
        try(var workflow=new ResolutionWorkflow(failed,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(failed,workflow,"","",clock);var presentation=new TimesalePresentation(failed,service,clock,timer)){
            presentation.open();stopSource(service);clock.advance(30);timer.fire();
            check(presentation.view().get("state").getAsString().equals("FAILED"),"closed source cannot be reported as successfully started");
            int attempts=timer.calls;presentation.open();check(timer.calls==attempts,"failure does not silently retry intake");
        }
        System.out.println("PASS original manual mode remains opt-in and failures never fabricate a started stream");
    }
    private static void storageFailureNeverLooksScheduled()throws Exception {
        Path root=ResolutionPortalTest.fixture();var clock=new MutableClock();var timer=new ManualTimer();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",clock)){
            Path journal=root.resolve("timesale-presentation.json"),saved=root.resolve("preserved-presentation.json");byte[] original;
            try(var presentation=new TimesalePresentation(root,service,clock,timer)){
                original=Files.readAllBytes(journal);Files.move(journal,saved);Files.createDirectory(journal);
                boolean rejected=false;try{presentation.open();}catch(Exception expected){rejected=true;}
                check(rejected&&timer.calls==0,"failed durable intent never arms the timer");
                var failed=presentation.view();check(failed.get("state").getAsString().equals("FAILED")&&!failed.get("last_error").getAsString().isEmpty(),"read projection cannot claim SCHEDULED when persistence failed");
                clock.advance(20);timer.fire();check(!service.view().getAsJsonObject("scenario").get("running").getAsBoolean(),"storage failure never starts intake");
                Files.delete(journal);Files.move(saved,journal);
            }
            check(Arrays.equals(original,Files.readAllBytes(journal)),"closing after storage failure preserves the last durable original");
        }
        System.out.println("PASS failed schedule storage projects FAILED, arms no timer, and preserves durable original");
    }
}
