import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Local HTTP only: thirteen staff accounts, stale generations and a cold display query longer than five seconds. */
public final class TimesaleConsecutiveRefreshTest {
    private TimesaleConsecutiveRefreshTest(){ }
    private static final class Timer implements TimesalePresentation.Timer {
        int calls;long delay;
        @Override public void schedule(Runnable action,long millis){calls++;delay=millis;}
        @Override public void close(){ }
    }
    @SuppressWarnings("unchecked")
    private static void bindCatalog(Path root,SalesforceCaseCatalog catalog)throws Exception {
        var field=SalesforceCaseCatalog.class.getDeclaredField("SHARED");field.setAccessible(true);
        ((Map<Path,SalesforceCaseCatalog>)field.get(null)).put(root.toAbsolutePath().normalize(),catalog);
    }
    private static JsonObject open(TimesaleReplayHost host,ConsoleConnectedTest.StaffBrowser actor,int status)throws Exception {
        var request=ResolutionWorkflow.json("document_id",UUID.randomUUID().toString(),"expected_run",host.round().run(),"mode","replay");
        var response=StaffSessionTest.request(host.operations(),"/api/timesale/presentation/open",actor.cookie(),request.toString(),host.round().app.presentationToken());
        WorkflowTest.require(response.statusCode()==status,"consecutive refresh expected "+status+" actual "+response.statusCode()+" "+response.body());return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    public static void main(String[] args)throws Exception {
        Path original=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(original)){for(var path:paths.sorted().toList()){Path out=base.resolve(original.relativize(path));if(Files.isDirectory(path))Files.createDirectories(out);else Files.copy(path,out);}}
        var roster=TimesaleStateStore.read(base.resolve("collaboration-staff.json"));roster.getAsJsonArray("staff").asList().removeIf(raw->raw.getAsJsonObject().get("account").getAsString().equals("staff-product-extra"));TimesaleStateStore.write(base.resolve("collaboration-staff.json"),roster);
        String rosterText=Files.readString(base.resolve("collaboration-staff.json"));var pins=new LinkedHashMap<String,String>();int pin=0;for(String account:CaseStaffAccess.load(base).keySet())pins.put(account,"synthetic-refresh-pin-"+pin++);
        var timers=new ArrayList<Timer>();var queries=new ArrayList<ExecutorService>();var sourceClosed=new AtomicInteger();var resets=new AtomicInteger();var slowEntered=new CountDownLatch(1);boolean[] failReset={false};
        try(var host=new TimesaleReplayHost(base,tool,pins,(directory,operations,customerOrigin)->{
            int round=timers.size();var executor=Executors.newSingleThreadExecutor();queries.add(executor);var reads=new AtomicInteger();var fixture=SalesforceCaseCatalogTest.fixture(List.of(),reads);
            var catalog=new SalesforceCaseCatalog(directory,q->{if(round==1&&reads.get()==0){slowEntered.countDown();Thread.sleep(6500);}return fixture.read(q);},Clock.systemUTC(),executor,SalesforceAdapter.APPROVED_ORG);bindCatalog(directory,catalog);catalog.view();
            var model=ConsoleIntakeIntegrationTest.storeConsultationModel();var flow=new ResolutionWorkflow(directory,model);var customer=InquiryPortal.forResolution(directory,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
            var service=new TimesaleDemoService(directory,flow,operations,customerOrigin);var timer=new Timer();timers.add(timer);var presentation=new TimesalePresentation(directory,service,Clock.systemUTC(),timer);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
            return new TimesaleReplayHost.Round(directory,model,flow,customer,service,presentation,app,null,sourceClosed::incrementAndGet);
        },null,null,null,Clock.systemUTC(),false,true,()->{},previous->{
            resets.incrementAndGet();if(failReset[0])throw new java.io.IOException("synthetic-private-detail-must-not-be-recorded");
            var receipt=new JsonObject();receipt.addProperty("verified",true);receipt.addProperty("archived",true);receipt.add("deleted_case_ids",new JsonArray());return receipt;
        })) {
            var actors=new LinkedHashMap<String,ConsoleConnectedTest.StaffBrowser>();for(var row:pins.entrySet())actors.put(row.getKey(),ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),row.getKey(),row.getValue()));
            WorkflowTest.require(actors.size()==13&&timers.getFirst().calls==0,"thirteen staff sessions prepare zero timed intake");
            var admin=actors.get("staff-admin");open(host,admin,200);open(host,admin,200);WorkflowTest.require(slowEntered.await(2,TimeUnit.SECONDS),"second round cold catalog query actually starts");
            // Twelve sessions still point at the closed first generation; the additional browser opens the second.
            var additional=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-admin",pins.get("staff-admin"));
            open(host,additional,200);
            WorkflowTest.require(timers.size()==3&&resets.get()==2&&sourceClosed.get()==2,"two consecutive refreshes finish before their thirty-second timers and preserve stale session generations");
            for(var timer:timers)WorkflowTest.require(timer.calls==1&&timer.delay==30000,"each new document keeps one fixed thirty-second timer");
            for(var actor:actors.values()){
                var response=StaffSessionTest.request(host.operations(),"/api/timesale/presentation/state",actor.cookie(),null,null);WorkflowTest.require(response.statusCode()==200,"each of thirteen old cookies rebinds to the new generation");
            }
            WorkflowTest.require(Files.readString(host.round().root.resolve("collaboration-staff.json")).equals(rosterText)&&host.round().service.view().getAsJsonArray("inquiries").isEmpty(),"staff accounts and original inquiry workspace survive with zero generated inquiries");
            failReset[0]=true;var error=open(host,admin,409).get("error").getAsString();WorkflowTest.require(error.contains("기존 문의와 직원 계정은 보존")&&error.contains("새 문의 유입을 시작하지 않았습니다"),"failed transition explains preservation and held intake");
            var state=TimesaleStateStore.read(container.resolve("replay-host.json"));var held=state.getAsJsonArray("documents").get(3).getAsJsonObject();
            WorkflowTest.require(held.get("failure_stage").getAsString().equals("RESET")&&held.getAsJsonArray("failure_types").toString().contains("java.io.IOException")&&!held.toString().contains("synthetic-private-detail"),"diagnostic records only stage, exception types and code locations");
            var blocked=StaffSessionTest.request(host.operations(),"/api/console",additional.cookie(),null,null);WorkflowTest.require(blocked.statusCode()==503&&blocked.body().contains("기존 문의와 직원 계정은 보존"),"held workspace explicitly reports preserved data");
        }finally{for(var executor:queries){executor.shutdown();WorkflowTest.require(executor.awaitTermination(10,TimeUnit.SECONDS),"synthetic catalog queries finish");}}
        System.out.println("PASS cold 6.5-second catalog, consecutive scheduled refreshes, thirteen staff plus extra browser, generation rebinding, zero intake and secret-free held diagnostics");
    }
}
