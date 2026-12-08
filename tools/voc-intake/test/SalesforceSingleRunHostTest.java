import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Reloading a Salesforce-backed source cannot mint another cohort or discard the current answers. */
public final class SalesforceSingleRunHostTest {
    private SalesforceSingleRunHostTest() { }
    private static final class Timer implements TimesalePresentation.Timer {
        int calls;long delay;
        @Override public void schedule(Runnable action,long delayMillis){calls++;delay=delayMillis;}
        @Override public void close(){ }
    }
    private static JsonObject request(String run){return ResolutionWorkflow.json("document_id",UUID.randomUUID().toString(),"expected_run",run,"mode","replay");}
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){Path out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var timers=new ArrayList<Timer>();
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","single-source-password"),(directory,operations,customerOrigin)->{
            var flow=new ResolutionWorkflow(directory,ResolutionPortalTest.fixed());var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(directory,flow,operations,customerOrigin);var timer=new Timer();timers.add(timer);
            var presentation=new TimesalePresentation(directory,service,Clock.systemUTC(),timer);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
            return new TimesaleReplayHost.Round(directory,ResolutionPortalTest.fixed(),flow,customer,service,presentation,app,null);
        },null,null,null,Clock.systemUTC(),true)) {
            var first=host.round();String run=first.run();host.open(request(run));
            WorkflowTest.require(timers.getFirst().calls==1&&timers.getFirst().delay==10000,"first document schedules one 10 second source start");
            for(int i=0;i<25;i++)host.open(request(run));
            WorkflowTest.require(host.round()==first&&first.run().equals(run)&&timers.size()==1&&timers.getFirst().calls==1,"refresh stays in the same source run and never generates another 100 Cases");
            WorkflowTest.require(VocIntake.string(first.presentation.view(),"state").equals("SCHEDULED"),"refresh preserves the original countdown");
        }
        System.out.println("PASS Salesforce single-source run, 10 second first start and reload-safe preservation without a second cohort");
    }
}
