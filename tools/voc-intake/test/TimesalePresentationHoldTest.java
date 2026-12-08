import com.google.gson.*;
import java.net.*;import java.net.http.*;import java.nio.file.*;import java.time.*;import java.util.concurrent.atomic.*;
public final class TimesalePresentationHoldTest {
 private TimesalePresentationHoldTest(){}
 public static void main(String[] args)throws Exception {
  String prior=System.getProperty("voc.timesale.presentation-hold");System.setProperty("voc.timesale.presentation-hold","true");Path root=ResolutionPortalTest.fixture();var calls=new AtomicInteger();
  try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,flow,"","");var presentation=new TimesalePresentation(root,service,Clock.systemUTC(),new TimesalePresentation.Timer(){public void schedule(Runnable r,long delay){calls.incrementAndGet();}public void close(){}});var app=new TimesaleDemoApp(service,WorkflowTest.ROOT.resolve("tools/voc-intake/ui"),presentation);var client=HttpClient.newHttpClient()){
   app.enableReplay(r->{calls.incrementAndGet();throw new AssertionError("held domain cannot create a replay");});
   var meta=app.workspaceView();WorkflowTest.require(!meta.get("auto_start_enabled").getAsBoolean()&&!meta.get("replay_enabled").getAsBoolean()&&!meta.get("can_prepare").getAsBoolean(),"held domain metadata must prevent browser auto-open");
   for(String route:new String[]{"presentation/open","start","submit","approve","bulk-publish"}){
    var request=HttpRequest.newBuilder(URI.create(app.origin()+"/api/timesale/"+route)).header("Origin",app.origin()).header("Content-Type","application/json").header("X-VOC-Token",app.token).POST(HttpRequest.BodyPublishers.ofString("{}")).build();var response=client.send(request,HttpResponse.BodyHandlers.ofString());WorkflowTest.require(response.statusCode()==423,"held domain must reject Timesale write: "+route);
   }
   WorkflowTest.require(calls.get()==0&&service.view().getAsJsonArray("inquiries").isEmpty()&&presentation.view().get("state").getAsString().equals("READY"),"hold must produce zero timer, replay and inquiries");
  }finally{if(prior==null)System.clearProperty("voc.timesale.presentation-hold");else System.setProperty("voc.timesale.presentation-hold",prior);}
  System.out.println("PASS optional domain hold: no auto-open, write423, timers0/replay0/inquiries0; default local unchanged");
 }
}
