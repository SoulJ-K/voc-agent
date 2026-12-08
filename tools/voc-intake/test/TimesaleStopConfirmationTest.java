import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Real executors deliberately ignore cancellation until released; no live model or external service. */
@SuppressWarnings("try")
public final class TimesaleStopConfirmationTest {
    private TimesaleStopConfirmationTest(){ }
    private static void check(boolean value,String why){if(!value)throw new AssertionError(why);}
    @FunctionalInterface interface Wait {void run()throws Exception;}
    private static void rejected(Wait wait)throws Exception{try{wait.run();throw new AssertionError("unfinished/locked owner must not be reported stopped");}catch(IllegalStateException expected){ /* Strict freeze remains blocked. */ }}
    private static ExecutorService executor(Object owner,String field)throws Exception{var f=owner.getClass().getDeclaredField(field);f.setAccessible(true);return (ExecutorService)f.get(owner);}
    private static CountDownLatch block(Object owner,String field,Object monitor)throws Exception {
        var began=new CountDownLatch(1);var release=new CountDownLatch(1);executor(owner,field).execute(()->{
            began.countDown();boolean finished=false;while(!finished)try{release.await();finished=true;}catch(InterruptedException ignored){ /* Simulate transport still unwinding after cancellation. */ }
            synchronized(monitor){check(true,"worker completion can reacquire its owner monitor");}
        });check(began.await(2,TimeUnit.SECONDS),"synthetic worker starts");return release;
    }
    private static void catalogFreeze()throws Exception {
        Path root=WorkflowTest.scratch();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var reads=new AtomicInteger();var queries=SalesforceCaseCatalogTest.fixture(List.of(),reads);
        try(var worker=Executors.newSingleThreadExecutor()){
            var catalog=new SalesforceCaseCatalog(root,q->{if(reads.get()==0){entered.countDown();release.await();}return queries.read(q);},Clock.systemUTC(),worker,SalesforceAdapter.APPROVED_ORG);
            catalog.view();check(entered.await(2,TimeUnit.SECONDS),"catalog refresh starts");rejected(()->catalog.freezeAndAwait(20));release.countDown();catalog.freezeAndAwait(2000);
            int before=reads.get();var next=catalog.getClass().getDeclaredField("next");next.setAccessible(true);next.set(catalog,Instant.MIN);catalog.view();check(reads.get()==before,"frozen catalog cannot schedule another refresh");
            check(!catalog.view().get("refreshing").getAsBoolean(),"catalog writes finish before freeze succeeds");
        }
    }
    private static void replayDelegationReleasesPortal()throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var portal=InquiryPortal.forResolution(root,"catalog",tool,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,flow,portal.origin(),"");var presentation=new TimesalePresentation(root,service);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation)){
            portal.enableTimesale(app);var calls=new AtomicInteger();app.enableReplay(request->{
                check(!Thread.holdsLock(portal),"reset delegate holds no current portal monitor");
                try(var thread=Executors.newSingleThreadExecutor()){thread.submit(()->{synchronized(portal){calls.incrementAndGet();}}).get(1,TimeUnit.SECONDS);}return app.view();
            });
            var denied=StaffSessionTest.request(portal.origin(),"/api/timesale/presentation/open",null,"{}","wrong");check(denied.statusCode()==403&&calls.get()==0,"wrong token cannot reach the monitor-free reset delegate");
            var opened=StaffSessionTest.request(portal.origin(),"/api/timesale/presentation/open",null,"{}",app.presentationToken());check(opened.statusCode()==200&&calls.get()==1,"authorized real HTTP reset permits another worker to acquire the portal monitor");
            check(presentation.view().get("state").getAsString().equals("READY")&&service.view().getAsJsonArray("inquiries").isEmpty(),"delegation check creates no timer or inquiry");
        }
    }
    public static void main(String[] args)throws Exception {
        catalogFreeze();replayDelegationReleasesPortal();
        Path root=ResolutionPortalTest.fixture();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,flow,"","")){
            rejected(()->service.awaitStopped(20));var release=block(service,"aiWorker",service);service.close();
            rejected(()->service.awaitStopped(20));synchronized(service){rejected(service::awaitStopped);}release.countDown();service.awaitStopped();
            var work=block(flow,"worker",ResolutionWorkflow.class);flow.close();rejected(()->flow.awaitStopped(20));synchronized(ResolutionWorkflow.class){rejected(flow::awaitStopped);}work.countDown();flow.awaitStopped();
        }
        Object monitor=new Object();var host=new TimesaleBulkReplies.Host(){public Object monitor(){return monitor;}public com.google.gson.JsonObject context(){throw new AssertionError("no business run");}public com.google.gson.JsonObject candidate(String id){throw new AssertionError("no publication");}public com.google.gson.JsonArray replies(String id){throw new AssertionError("no publication");}public com.google.gson.JsonObject register(com.google.gson.JsonObject entry){throw new AssertionError("no publication");}};
        try(var bulk=new TimesaleBulkReplies(WorkflowTest.scratch(),host)){var release=block(bulk,"worker",monitor);bulk.close();rejected(()->bulk.awaitStopped(20));synchronized(monitor){rejected(bulk::awaitStopped);}release.countDown();bulk.awaitStopped();}
        Path slackRoot=WorkflowTest.scratch();String run=UUID.randomUUID().toString();TimesaleSlackTest.policy(slackRoot,run,Instant.now().plusSeconds(600));var fake=new TimesaleSlackTest.Fake();
        try(var slack=new TimesaleSlackNotifications(slackRoot,run,"TS-WINTER",TimesaleSlackTest.link(run),Clock.systemUTC(),fake)){var release=block(slack,"worker",slack);slack.close();rejected(()->slack.awaitStopped(20));synchronized(slack){rejected(slack::awaitStopped);}release.countDown();slack.awaitStopped();check(fake.posts.get()==0,"stop verification sends no Slack request");}
        Path portalRoot=ResolutionPortalTest.fixture();try(var portal=InquiryPortal.forResolution(portalRoot,"customer-verified",WorkflowTest.ROOT.resolve("tools/voc-intake"),ResolutionPortalTest.fixed())){
            var release=block(portal,"executor",portal);portal.close();rejected(()->portal.awaitStopped(20));synchronized(portal){rejected(portal::awaitStopped);}release.countDown();portal.awaitStopped();
        }
        System.out.println("PASS strict stop rejects unfinished work and held monitors; service/flow/bulk/Slack/portal finish after release without business calls");
    }
}
