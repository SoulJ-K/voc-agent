import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Host-only fake clock, timer and reset: preparation never schedules or starts source intake. */
public final class TimesalePreparedStartTest {
    private TimesalePreparedStartTest(){ }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static final class Timer implements TimesalePresentation.Timer {
        Runnable action;int calls;long delay;
        @Override public void schedule(Runnable task,long millis){action=task;calls++;delay=millis;}
        @Override public void close(){ }
    }
    private static JsonObject request(String document,String run,String mode){return ResolutionWorkflow.json("document_id",document,"expected_run",run,"mode",mode);}
    private static JsonObject post(TimesaleReplayHost host,ConsoleConnectedTest.StaffBrowser actor,JsonObject body,int code)throws Exception {
        var response=StaffSessionTest.request(host.operations(),"/api/timesale/presentation/open",actor.cookie(),body.toString(),host.round().app.presentationToken());
        WorkflowTest.require(response.statusCode()==code,"prepared mode expected "+code+" actual "+response.statusCode()+" "+response.body());return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    private static void ready(JsonObject response,String run,boolean expected){
        var workspace=response.getAsJsonObject("workspace");WorkflowTest.require(workspace.get("staged_preparation_enabled").getAsBoolean()&&workspace.get("preparation_ready").getAsBoolean()==expected&&workspace.get("preparation_run_id").getAsString().equals(expected?run:""),"preparation metadata identifies only the prepared current run");
    }
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){Path out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var clock=new Time();Instant initial=clock.now;var approval=TimesaleReplaySlackParentTest.approval(container,clock,20);var timers=new ArrayList<Timer>();var resets=new AtomicInteger();var starts=new AtomicInteger();var modelCalls=new AtomicInteger();boolean[] sourceAllowed={true};
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","synthetic-prepared-admin","staff-agent-1","synthetic-prepared-staff"),(directory,operations,customerOrigin)->{
            var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{modelCalls.incrementAndGet();throw new AssertionError("preparation cannot call a model");});var flow=new ResolutionWorkflow(directory,model);var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
            var service=new TimesaleDemoService(directory,flow,operations,customerOrigin);var timer=new Timer();timers.add(timer);
            var presentation=new TimesalePresentation(directory,service,clock,timer,ignored->{starts.incrementAndGet();var scenario=ResolutionWorkflow.json("started_at",clock.now.toString());scenario.addProperty("started",true);var result=new JsonObject();result.add("scenario",scenario);return result;});
            var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);return new TimesaleReplayHost.Round(directory,model,flow,customer,service,presentation,app,null);
        },approval,"U12345678","xoxb-synthetic-test-token",clock,false,true,()->VocIntake.require(sourceAllowed[0],"synthetic source policy expired"),previous->{resets.incrementAndGet();var receipt=new JsonObject();receipt.addProperty("verified",true);receipt.addProperty("archived",true);receipt.add("deleted_case_ids",new JsonArray());return receipt;})) {
            var staff=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-agent-1","synthetic-prepared-staff");var admin=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-admin","synthetic-prepared-admin");String run=host.round().run(),document=UUID.randomUUID().toString();
            WorkflowTest.require(timers.size()==1&&timers.getFirst().calls==0,"host preparation schedules nothing");post(host,staff,request(UUID.randomUUID().toString(),run,"start"),409);
            var prepared=post(host,staff,request(document,run,"prepare"),200);ready(prepared,run,true);WorkflowTest.require(!prepared.getAsJsonObject("workspace").get("can_manage").getAsBoolean(),"staff preparation does not grant management");
            clock.now=clock.now.plusSeconds(45);WorkflowTest.require(timers.getFirst().calls==0&&starts.get()==0&&modelCalls.get()==0&&host.round().service.view().getAsJsonArray("inquiries").isEmpty(),"prepare remains READY after more than ten seconds without a timer, source or model call");
            post(host,staff,request(document,run,"prepare"),200);post(host,staff,request(UUID.randomUUID().toString(),run,"prepare"),200);WorkflowTest.require(timers.size()==1&&resets.get()==0&&timers.getFirst().calls==0,"retries and READY duplicate preparation preserve the same round");
            post(host,staff,request(UUID.randomUUID().toString(),UUID.randomUUID().toString(),"start"),409);
            var denied=StaffSessionTest.request(host.operations(),"/api/timesale/approve",staff.cookie(),"{}",host.round().app.presentationToken());WorkflowTest.require(denied.statusCode()==403,"prepare nonce cannot approve a rule");
            sourceAllowed[0]=false;post(host,staff,request(UUID.randomUUID().toString(),run,"start"),409);sourceAllowed[0]=true;clock.now=initial.plusSeconds(3601);post(host,staff,request(UUID.randomUUID().toString(),run,"start"),409);WorkflowTest.require(timers.getFirst().calls==0,"source and Slack expiry never schedule a start");clock.now=initial.plusSeconds(45);
            var started=post(host,staff,request(document,run,"start"),200);ready(started,run,true);WorkflowTest.require(timers.getFirst().calls==1&&timers.getFirst().delay==10000&&starts.get()==0,"start after prepare schedules exactly ten seconds without redoing preparation");
            try(var workers=Executors.newFixedThreadPool(4)){
                var tasks=new ArrayList<Future<JsonObject>>();for(int i=0;i<4;i++)tasks.add(workers.submit(()->host.open(request(UUID.randomUUID().toString(),host.round().run(),"start"))));for(var task:tasks)ready(task.get(5,TimeUnit.SECONDS),run,true);
            }
            post(host,staff,request(document,run,"start"),200);WorkflowTest.require(timers.getFirst().calls==1&&resets.get()==0&&timers.size()==1,"duplicate and concurrent starts cannot reset or reserve a second timer");
            Instant deadline=clock.now.plusMillis(10000);WorkflowTest.require(Instant.parse(started.getAsJsonObject("presentation").get("scheduled_at").getAsString()).equals(deadline),"start persists a deadline exactly 10000ms after the button request");
            clock.now=clock.now.plusMillis(9999);timers.getFirst().action.run();WorkflowTest.require(starts.get()==0&&timers.getFirst().delay==1&&host.round().service.view().getAsJsonArray("inquiries").isEmpty(),"9999ms cannot start source intake and an early callback preserves the final millisecond");
            clock.now=clock.now.plusMillis(1);timers.getFirst().action.run();timers.getFirst().action.run();WorkflowTest.require(starts.get()==1&&host.round().presentation.view().get("state").getAsString().equals("STARTED"),"10000ms invokes the source starter exactly once, even if the callback is repeated");ready(wrap(host.round().app.workspaceView()),run,true);
            post(host,staff,request(document,run,"prepare"),200);WorkflowTest.require(resets.get()==0,"original preparation retransmission remains idempotent after starting");
            var next=post(host,admin,request(UUID.randomUUID().toString(),run,"prepare"),200);String second=host.round().run();ready(next,second,true);WorkflowTest.require(!second.equals(run)&&resets.get()==1&&timers.size()==2&&timers.get(1).calls==0,"new preparation after starting resets only the previous round and waits READY");
            post(host,staff,request(UUID.randomUUID().toString(),run,"start"),409);post(host,staff,request(UUID.randomUUID().toString(),second,"start"),200);WorkflowTest.require(timers.get(1).calls==1&&timers.get(1).delay==10000,"next prepared round starts with its own ten-second deadline");
            var scheduledPrepare=post(host,staff,request(UUID.randomUUID().toString(),second,"prepare"),200);String third=host.round().run();ready(scheduledPrepare,third,true);WorkflowTest.require(resets.get()==2&&timers.size()==3&&timers.get(2).calls==0,"new preparation during a pending countdown rotates once and does not reschedule");
            var replay=post(host,admin,request(UUID.randomUUID().toString(),third,"replay"),200);String fourth=host.round().run();ready(replay,fourth,false);WorkflowTest.require(resets.get()==3&&timers.size()==4&&timers.get(3).calls==1&&timers.get(3).delay==10000,"legacy F5 replay still resets and schedules while clearing staged preparation");post(host,staff,request(UUID.randomUUID().toString(),fourth,"start"),409);
            var inspected=post(host,staff,request(UUID.randomUUID().toString(),fourth,"inspect"),200);ready(inspected,fourth,false);WorkflowTest.require(resets.get()==3&&modelCalls.get()==0,"inspection is read only and no fake model ran");
        }
        System.out.println("PASS prepare waits READY without intake, start pins one ten-second timer, duplicate/concurrent requests, staff boundaries, policy expiry and legacy replay/inspect");
    }
    private static JsonObject wrap(JsonObject workspace){var result=new JsonObject();result.add("workspace",workspace);return result;}
}
