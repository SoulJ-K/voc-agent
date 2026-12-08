import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Real local sessions with a synthetic clock; no external AI, Salesforce or Slack calls. */
public final class TimesaleReplayHostTest {
    private TimesaleReplayHostTest() { }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static final class Timer implements TimesalePresentation.Timer {
        Runnable action;long delay;int calls;
        @Override public void schedule(Runnable next,long millis){action=next;delay=millis;calls++;}
        @Override public void close(){ }
    }
    private static void check(boolean v,String message){WorkflowTest.require(v,message);}
    private static JsonObject console(ConsoleConnectedTest.StaffBrowser admin,int status)throws Exception {
        var response=StaffSessionTest.request(admin.origin(),"/api/console",admin.cookie(),null,null);
        check(response.statusCode()==status,"console response "+status);return status==200?JsonParser.parseString(response.body()).getAsJsonObject():new JsonObject();
    }
    private static JsonObject post(ConsoleConnectedTest.StaffBrowser admin,String token,JsonObject body,int status)throws Exception {
        var response=StaffSessionTest.request(admin.origin(),"/api/timesale/presentation/open",admin.cookie(),body.toString(),token);
        check(response.statusCode()==status,"prepare response "+status+" actual "+response.statusCode());return status==200?VocIntake.parseObject(response.body()):new JsonObject();
    }
    private static JsonObject request(String document,String run,String mode){return ResolutionWorkflow.json("document_id",document,"expected_run",run,"mode",mode);}
    private static TimesaleReplayHost.Round round(Path directory,String operations,String customerOrigin,Path tool,Time clock,List<Timer> timers,List<String> reports)throws Exception {
        var model=ConsoleIntakeIntegrationTest.storeConsultationModel();var flow=new ResolutionWorkflow(directory,model);
        var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
        var service=new TimesaleDemoService(directory,flow,operations,customerOrigin,clock,List.of(),null,reports,false);
        var timer=new Timer();timers.add(timer);var presentation=new TimesalePresentation(directory,service,clock,timer);
        var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
        return new TimesaleReplayHost.Round(directory,model,flow,customer,service,presentation,app,null);
    }
    private static void parentPreflight(Path tool)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){var out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var time=new Time();var initial=time.now;var timers=new ArrayList<Timer>();var approval=TimesaleReplaySlackParentTest.approval(container,time,20);
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","parent-preflight-password"),(directory,operations,customer)->round(directory,operations,customer,tool,time,timers,List.of("타임세일 할인 금액 미적용")),approval,"U12345678","xoxb-synthetic-test-token",time)) {
            var retained=host.round();String run=retained.run();host.open(request(UUID.randomUUID().toString(),run,"replay"));
            time.now=time.now.plusSeconds(3601);
            try{host.open(request(UUID.randomUUID().toString(),run,"replay"));throw new AssertionError("expired parent must deny replay");}catch(IllegalArgumentException expected){ /* known policy rejection */ }
            check(host.round()==retained&&timers.size()==1&&"SCHEDULED".equals(retained.presentation.view().get("state").getAsString()),"expiry rejection does not close or replace the current round");
            host.open(request(UUID.randomUUID().toString(),run,"inspect"));
            time.now=initial;var changed=JsonParser.parseString(Files.readString(approval)).getAsJsonObject();changed.addProperty("enabled",false);Files.writeString(approval,changed.toString());
            try{host.open(request(UUID.randomUUID().toString(),run,"replay"));throw new AssertionError("revoked parent must deny replay");}catch(IllegalArgumentException expected){ /* known policy rejection */ }
            check(host.round()==retained&&timers.size()==1,"parent revocation preserves the current round and creates no new child");
        }
    }
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){var out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var clock=new Time();var timers=new ArrayList<Timer>();var reports=new ArrayList<String>();for(int i=0;i<100;i++)reports.add("타임세일 할인 금액이 결제 전에 반영되지 않아요. 문의 "+i);
        var pins=Map.of("staff-admin","replay-admin-password","staff-agent-1","replay-agent-password");
        try(var host=new TimesaleReplayHost(base,tool,pins,(directory,operations,customerOrigin)->round(directory,operations,customerOrigin,tool,clock,timers,reports),null,null,null,clock)) {
            var admin=ConsoleConnectedTest.StaffBrowser.signIn(hostStaff(host),"staff-admin",pins.get("staff-admin"));
            var before=console(admin,200);check(before.getAsJsonArray("cases").size()==6,"initial workspace contains only preserved baseline inquiries");
            String initialPortalToken=before.get("request_token").getAsString();var first=host.round();String run1=first.run();
            var state=admin.send("/api/timesale",null,200);String token1=state.get("request_token").getAsString(),doc1=UUID.randomUUID().toString();
            check(before.getAsJsonObject("timesale_demo").get("replay_enabled").getAsBoolean()&&!before.getAsJsonObject("timesale_demo").get("auto_start_enabled").getAsBoolean()&&timers.getFirst().calls==0,"GET and sign-in leave READY with no scheduled intake");
            post(admin,token1,request(doc1,run1,"replay"),200);post(admin,token1,request(doc1,run1,"replay"),200);
            check(timers.getFirst().calls==1&&timers.getFirst().delay==30000,"one document schedules exactly once with a 30 second delay");
            check(console(admin,200).getAsJsonArray("cases").size()==6,"no incoming inquiry is shown before the timer fires");
            clock.now=clock.now.plusSeconds(30);timers.getFirst().action.run();
            synchronized(first.service){while(first.service.view().getAsJsonArray("inquiries").size()<100)first.service.deliverNext();}
            check(console(admin,200).getAsJsonArray("cases").size()==106,"100 inquiries append to the preserved baseline");
            String doc2=UUID.randomUUID().toString();var replayed=post(admin,token1,request(doc2,run1,"replay"),200);var second=host.round();String run2=second.run();
            check(!run2.equals(run1)&&!second.root.equals(first.root)&&Files.isRegularFile(first.root.resolve("timesale-state.json")),"refresh creates a new run and preserves old round records");
            var after=console(admin,200);
            check(after.getAsJsonArray("cases").size()==6&&after.getAsJsonObject("timesale_demo").get("received_count").getAsInt()==0,"same signed-in cookie now sees baseline and zero new inquiries");
            check(!initialPortalToken.equals(after.get("request_token").getAsString()),"rebound workspace gets a fresh business CSRF token");
            check(replayed.getAsJsonObject("workspace").get("run_id").getAsString().equals(run2)&&timers.get(1).delay==30000,"prepare returns the newly scheduled run metadata");
            post(admin,token1,request(UUID.randomUUID().toString(),run1,"replay"),403);
            String token2=replayed.get("request_token").getAsString();post(admin,token2,request(doc1,run1,"replay"),409);
            check(StaffSessionTest.request(host.operations(),"/?run_id="+run1,admin.cookie(),null,null).statusCode()==403,"old Slack run links are blocked");
            try{first.service.submit("타임세일 할인 문제","TS-KNIT","TS-WINTER","late-response");throw new AssertionError("closed old service must reject late work");}catch(IllegalArgumentException expected){ /* old round is held */ }
            check(second.service.view().getAsJsonArray("inquiries").isEmpty(),"late old work cannot contaminate the new round");
            var inspected=post(admin,token2,request(UUID.randomUUID().toString(),run2,"inspect"),200);check(!inspected.get("replayed").getAsBoolean()&&host.round()==second,"Slack inspection keeps the current run and timer");
            var executor=Executors.newFixedThreadPool(2);try {
                var a=executor.submit(()->host.open(request(UUID.randomUUID().toString(),run2,"replay")));
                var b=executor.submit(()->host.open(request(UUID.randomUUID().toString(),run2,"replay")));
                int passed=0,held=0;for(var task:List.of(a,b))try{task.get(15,TimeUnit.SECONDS);passed++;}catch(ExecutionException expected){check(expected.getCause() instanceof IllegalArgumentException,"stale expected run is a known conflict");held++;}
                check(passed==1&&held==1&&timers.size()==3,"two requests with the same expected run rotate once");
            }finally{executor.shutdownNow();}
            check(StaffSessionTest.request(host.customer(),"/api/view",null,null,null).statusCode()==200,"stable customer address points to the current round");
            var retained=host.round();Path changedBase=base.resolve("collaboration-staff.json");String originalText=Files.readString(changedBase);Files.writeString(changedBase,originalText+" ");
            try{host.open(request(UUID.randomUUID().toString(),retained.run(),"replay"));throw new AssertionError("changed baseline must reject replay");}catch(IllegalArgumentException expected){ /* current round remains */ }
            check(host.round()==retained&&"SCHEDULED".equals(host.round().presentation.view().get("state").getAsString()),"baseline rejection preserves the current active round");
            Files.writeString(changedBase,originalText);
            while(timers.size()<20)host.open(request(UUID.randomUUID().toString(),host.round().run(),"replay"));
            var limited=host.round();try{host.open(request(UUID.randomUUID().toString(),limited.run(),"replay"));throw new AssertionError("21st host round must be denied");}catch(IllegalArgumentException expected){ /* quota preflight */ }
            check(host.round()==limited&&timers.size()==20&&"SCHEDULED".equals(limited.presentation.view().get("state").getAsString()),"round-limit rejection preserves the current run");
            check(StaffSessionTest.request(host.operations(),"/staff/logout",admin.cookie(),"",initialPortalToken).statusCode()==200,"logout remains usable after multiple round changes");
            check(console(admin,401).isEmpty(),"logout revokes the preserved session");
            System.out.println("PASS READY zero, delayed intake, baseline+100 to baseline replay, same login, fresh tokens, stale links, old-run isolation, inspect, nonce and concurrent CAS");
        }
        parentPreflight(tool);
        System.out.println("PASS preflight expiry, parent revocation, baseline mutation and round cap preserve the active round");
    }
    private static StaffLogin hostStaff(TimesaleReplayHost host){return host.staffForTest();}
}
