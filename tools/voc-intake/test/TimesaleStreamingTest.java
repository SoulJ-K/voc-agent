import com.google.gson.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** Blocking fake adapters verify actual concurrency; no external model call is made. */
public final class TimesaleStreamingTest {
    private TimesaleStreamingTest() { }
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static JsonObject await(TimesaleDemoService service,Predicate<JsonObject> test,int seconds)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);JsonObject view;
        do{view=service.view();if(test.test(view))return view;Thread.sleep(20);}while(System.nanoTime()<end);
        throw new AssertionError("stream timeout: "+view.getAsJsonObject("ai"));
    }
    private static TimesaleAi analyst(){return new TimesaleAi(TimesaleAiFlowTest::response);}
    public static void main(String[] args)throws Exception {
        if(args.length==1&&args[0].equals("empty")){emptyAssignmentRoutesToLegacyWithScopedObservation();return;}
        fourIndependentLanesAfterDiscovery();
        alertDuringIntakeWhileAnalysisDoesNotBlockClassification();
        failedBatchNeverReplacesOtherInflightResults();
        analysisFailureKeepsApprovalClosed();
        manualPartialFlushesAfterDiscovery();
        emptyAssignmentRoutesToLegacyWithScopedObservation();
        System.out.println("RESULT streaming passed=6 failed=0");
    }
    private static void fourIndependentLanesAfterDiscovery()throws Exception {
        Path root=ResolutionPortalTest.fixture();var entered=new CountDownLatch(4);var release=new CountDownLatch(1);
        var active=new AtomicInteger();var maximum=new AtomicInteger();var discoveries=new AtomicInteger();
        List<TimesaleAi> lanes=new ArrayList<>();
        for(int lane=0;lane<4;lane++)lanes.add(new TimesaleAi(input->{
            if(input.getAsJsonArray("known_issues").isEmpty()){
                discoveries.incrementAndGet();check(input.getAsJsonArray("reports").size()==3,"first discovery has exactly three reports");
            } else {
                int n=active.incrementAndGet();maximum.accumulateAndGet(n,Math::max);entered.countDown();
                try{check(release.await(10,TimeUnit.SECONDS),"release four model calls");}finally{active.decrementAndGet();}
            }
            return TimesaleAiFlowTest.response(input);
        }));
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,analyst(),TimesaleCorpus.reports(),false)) {
            try {
                service.start(100);check(entered.await(7,TimeUnit.SECONDS),"four independent model calls run at once");
                long before=System.nanoTime();var during=service.view();
                check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-before)<700,"view is not locked by model calls");
                check(during.getAsJsonObject("scenario").get("running").getAsBoolean(),"intake continues while classifiers are blocked");
                check(maximum.get()==4&&discoveries.get()==1,"one discovery precedes four lanes");
                check(during.getAsJsonObject("ai").get("active_classifiers").getAsInt()==4,"active worker metadata reflects four lanes");
                service.pause();release.countDown();
                await(service,v->v.getAsJsonObject("ai").get("pending").getAsInt()==0,10);
            } finally {release.countDown();}
        }
        System.out.println("PASS three-report discovery then four concurrent classifiers with nonblocking intake/view");
    }
    private static void alertDuringIntakeWhileAnalysisDoesNotBlockClassification()throws Exception {
        Path root=ResolutionPortalTest.fixture();var analyzing=new CountDownLatch(1);var releaseAnalysis=new CountDownLatch(1);
        List<TimesaleAi> lanes=new ArrayList<>();for(int i=0;i<4;i++)lanes.add(new TimesaleAi(input->{Thread.sleep(100);return TimesaleAiFlowTest.response(input);}));
        var analyst=new TimesaleAi(input->{analyzing.countDown();check(releaseAnalysis.await(20,TimeUnit.SECONDS),"release analysis");return TimesaleAiFlowTest.response(input);});
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,analyst,TimesaleCorpus.reports(),false)) {
            try {
                service.start(100);check(analyzing.await(8,TimeUnit.SECONDS),"analysis starts at confirmed threshold during intake");
                JsonObject alert=service.view(),notification=alert.getAsJsonObject("issue").getAsJsonObject("notification");
                check(notification.get("confirmed_count").getAsInt()==20,"notification records exactly the twentieth confirmed report");
                check(notification.get("received_count").getAsInt()<100,"alert occurs before all one hundred are received");
                check(alert.getAsJsonObject("scenario").get("running").getAsBoolean(),"alert appears while original reports are arriving");
                boolean refused=false;try{service.approve(0);}catch(IllegalArgumentException expected){refused=true;}
                check(refused,"analysis pending keeps approval closed");
                await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()>=40,6);
                check(service.view().getAsJsonObject("issue").getAsJsonObject("analysis").get("state").getAsString().equals("PENDING"),"classification continues independently of blocked analysis");
                releaseAnalysis.countDown();
                var done=await(service,v->v.getAsJsonObject("scenario").get("delivered").getAsInt()==100&&v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),20);
                for(int i=0;i<100;i++)check(done.getAsJsonArray("inquiries").get(i).getAsJsonObject().get("body").getAsString().equals(TimesaleCorpus.reports().get(i)),"all original bodies preserved in receive order");
                check(done.getAsJsonObject("ai").get("classification_calls").getAsInt()+done.getAsJsonObject("ai").get("analysis_calls").getAsInt()<=40,"shared model budget honored");
                check(done.getAsJsonObject("issue").get("count").getAsInt()==100,"only confirmed model classifications counted");
                service.followup();service.followup();
                var withFollowups=await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==102,5);
                check(withFollowups.getAsJsonObject("ai").get("classification_calls").getAsInt()+
                    withFollowups.getAsJsonObject("ai").get("analysis_calls").getAsInt()<=40,"one hundred reports plus two followups stay below shared budget");
            } finally {releaseAnalysis.countDown();}
        }
        System.out.println("PASS alert at 20 during intake; analysis block does not block classification; 100 bodies preserved");
    }
    private static void failedBatchNeverReplacesOtherInflightResults()throws Exception {
        Path root=ResolutionPortalTest.fixture();var entered=new CountDownLatch(4);var release=new CountDownLatch(1);
        List<TimesaleAi> lanes=new ArrayList<>();
        for(int i=0;i<4;i++){final int lane=i;lanes.add(new TimesaleAi(input->{
            if(!input.getAsJsonArray("known_issues").isEmpty()){
                entered.countDown();check(release.await(10,TimeUnit.SECONDS),"release mixed success/failure");
                if(lane==1)throw new java.io.IOException("explicit fake batch failure");
            }
            return TimesaleAiFlowTest.response(input);
        }));}
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,analyst(),TimesaleCorpus.reports(),false)) {
            try {
                service.start(100);check(entered.await(7,TimeUnit.SECONDS),"four batches reserved before failure");service.pause();release.countDown();
                var done=await(service,v->v.getAsJsonObject("ai").get("active_classifiers").getAsInt()==0&&v.getAsJsonObject("ai").get("state").getAsString().equals("FAILED"),10);
                int held=0,matched=0;
                for(var raw:done.getAsJsonArray("inquiries")){var row=raw.getAsJsonObject();
                    if("AI_HELD".equals(row.get("status").getAsString())){held++;check(row.get("matched").isJsonNull(),"failed batch never becomes classified");}
                    if(new JsonPrimitive(true).equals(row.get("matched")))matched++;
                }
                check(held>0&&matched>3,"failed batch held while other inflight successful assignments survive");
                check(done.getAsJsonObject("issue").get("count").getAsInt()==matched,"held originals never enter confirmed count");
            }finally{release.countDown();}
        }
        System.out.println("PASS failed batch held without fallback; independent inflight successes preserved");
    }
    private static void analysisFailureKeepsApprovalClosed()throws Exception {
        Path root=ResolutionPortalTest.fixture();List<TimesaleAi> lanes=new ArrayList<>();
        for(int i=0;i<4;i++)lanes.add(new TimesaleAi(TimesaleAiFlowTest::response));
        var failedAnalyst=new TimesaleAi(input->{throw new java.io.IOException("explicit fake analyst failure");});
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,failedAnalyst,TimesaleCorpus.reports(),false)){
            for(int i=0;i<25;i++)service.submit(TimesaleCorpus.reports().get(i),"TS-KNIT","TS-WINTER","analysis-failure-"+i);
            var done=await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==25&&v.getAsJsonObject("ai").get("state").getAsString().equals("FAILED"),8);
            check(done.getAsJsonObject("issue").getAsJsonObject("analysis").get("state").getAsString().equals("FAILED"),"analyst failure does not manufacture ready evidence");
            boolean refused=false;try{service.approve(0);}catch(IllegalArgumentException expected){refused=true;}
            check(refused,"failed analysis blocks approval while classifications stay preserved");
        }
        System.out.println("PASS analyst failure leaves confirmed classifications intact and blocks approval");
    }
    private static void manualPartialFlushesAfterDiscovery()throws Exception {
        Path root=ResolutionPortalTest.fixture();var called=new CountDownLatch(1);
        var classifier=new TimesaleAi(input->{if(!input.getAsJsonArray("known_issues").isEmpty())called.countDown();return TimesaleAiFlowTest.response(input);});
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),List.of(classifier),analyst(),TimesaleCorpus.reports(),false)){
            for(int i=0;i<3;i++)service.submit(TimesaleCorpus.reports().get(i),"TS-KNIT","TS-WINTER","manual-discovery-"+i);
            await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==3,3);
            long start=System.nanoTime();service.submit(TimesaleCorpus.reports().get(3),"TS-KNIT","TS-WINTER","manual-followup");
            check(called.await(1600,TimeUnit.MILLISECONDS),"manual partial batch flushes instead of waiting for five inputs");
            check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1600,"bounded partial-batch wait");
        }
        System.out.println("PASS manual partial batch flushes without waiting for five inputs");
    }
    private static void emptyAssignmentRoutesToLegacyWithScopedObservation()throws Exception {
        Path root=ResolutionPortalTest.fixture();var ai=new TimesaleAi(input->{
            JsonObject response=TimesaleAiFlowTest.response(input);
            response.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("group_key","");
            return response;
        });
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),List.of(ai),analyst(),TimesaleCorpus.reports(),false)){
            service.submit("라방 보고 왔는데 혜택은 어디서 받나요?","TS-KNIT","TS-WINTER","empty-group");
            service.submit("마지막 화면의 가격이 광고 가격보다 비싸요.","TS-KNIT","TS-WINTER","related-one");
            service.submit("세일 상품인데 구매 직전에는 정상가예요.","TS-DENIM","TS-WINTER","related-two");
            var done=await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==3&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),5);
            check(done.getAsJsonObject("issue").get("count").getAsInt()==2,"valid empty assignment is excluded without losing other classifications");
            var separate=done.getAsJsonArray("inquiries").get(0).getAsJsonObject();
            check("LEGACY_WORKFLOW".equals(separate.get("status").getAsString())&&!separate.get("matched").getAsBoolean(),"valid unmatched report reaches existing workflow instead of batch failure");
            var rows=done.getAsJsonArray("inquiries").deepCopy();rows.get(0).getAsJsonObject().getAsJsonObject("before_quote").addProperty("cause","must never enter model input");
            var clean=TimesaleDemoService.class.getDeclaredMethod("cleanReports",JsonArray.class);clean.setAccessible(true);
            var copied=(JsonArray)clean.invoke(service,rows);
            Set<String> allowed=Set.of("campaign_id","product_id","expected_price","checkout_price","quoted_at","source_verified");
            for(var raw:copied){var report=raw.getAsJsonObject();check(!report.has("matched")&&!report.has("assessment")&&!report.has("category"),"classification labels are not passed as input");
                var observation=report.getAsJsonObject("checkout_observation");check(observation!=null&&observation.keySet().equals(allowed),"only the six permitted observed checkout fields are copied");
                check(observation.get("source_verified").getAsBoolean(),"observed local quote source is retained");
            }
        }
        System.out.println("PASS valid empty group follows legacy path; checkout observation contains no cause, rule or expected classification");
    }
}
