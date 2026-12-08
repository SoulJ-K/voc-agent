import com.google.gson.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;

/** Synthetic scheduler checks: one real-time discovery gate then larger batches, with no live model call. */
public final class TimesaleFastProfileTest {
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static JsonObject await(TimesaleDemoService service,java.util.function.Predicate<JsonObject> condition,int seconds)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);JsonObject last;
        do{last=service.view();if(condition.test(last))return last;Thread.sleep(20);}while(System.nanoTime()<until);throw new AssertionError("scheduler condition not reached: "+last.get("ai"));
    }
    private static void restored(String key,String value){if(value==null)System.clearProperty(key);else System.setProperty(key,value);}
    private static void defaultsAndExplicitMode()throws Exception {
        String profile=System.getProperty("voc.timesale.ai.profile"),compact=System.getProperty("voc.timesale.ai.compact");
        try{
            System.clearProperty("voc.timesale.ai.profile");System.clearProperty("voc.timesale.ai.compact");check(TimesaleAi.profileName().equals("legacy"),"old mode is the default");
            check(!new TimesaleAi(TimesaleAiFlowTest::response).compactWire(),"default wire remains canonical");
            System.setProperty("voc.timesale.ai.profile","fast");check(new TimesaleAi(TimesaleAiFlowTest::response).compactWire(),"fast chooses compact wire");
            System.setProperty("voc.timesale.ai.compact","false");check(!new TimesaleAi(TimesaleAiFlowTest::response).compactWire(),"wire may be isolated from batch policy for a fair comparison");
            boolean invalid=false;System.setProperty("voc.timesale.ai.profile","unknown");try{TimesaleAi.profileName();}catch(IllegalArgumentException expected){invalid=true;}check(invalid,"unknown profiles are never silently accepted");
        }finally{restored("voc.timesale.ai.profile",profile);restored("voc.timesale.ai.compact",compact);}
        System.out.println("PASS legacy defaults, fast opt-in and explicit compact comparison keep the model and transport unchanged");
    }
    private static void fourThenEightNoPrematureConfirmation()throws Exception {
        String profile=System.getProperty("voc.timesale.ai.profile");System.setProperty("voc.timesale.ai.profile","fast");
        var discoveryEntered=new CountDownLatch(1);var release=new CountDownLatch(1);var sizes=Collections.synchronizedList(new ArrayList<Integer>());var calls=new java.util.concurrent.atomic.AtomicInteger();
        List<TimesaleAi> classifiers=new ArrayList<>();
        for(int i=0;i<4;i++)classifiers.add(new TimesaleAi(input->{
            int index=calls.incrementAndGet();int count=input.getAsJsonArray("reports").size();sizes.add(count);
            if(index==1){check(input.getAsJsonArray("known_issues").isEmpty(),"first semantic grouping has no injected answer");check(count==4,"fast discovery waits for exactly four originals");discoveryEntered.countDown();check(release.await(15,TimeUnit.SECONDS),"release first model decision");}
            return TimesaleAiFlowTest.response(input);
        },false));
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),classifiers,new TimesaleAi(TimesaleAiFlowTest::response,false),TimesaleCorpus.reports(),false)) {
            try{
                for(int i=0;i<100;i++)service.submit(TimesaleCorpus.reports().get(i),i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","fast-independent-"+i);
                check(discoveryEntered.await(5,TimeUnit.SECONDS),"one initial model job starts");
                var pending=service.view();check(pending.getAsJsonObject("ai").get("classification_calls").getAsInt()==1,"other lanes do not start before model discovery");
                check(pending.getAsJsonObject("ai").get("classified").getAsInt()==0&&pending.get("issue").isJsonNull(),"received originals do not become confirmed before an AI decision");
                release.countDown();
                var done=await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("active_classifiers").getAsInt()==0,15);
                check(sizes.size()==13&&sizes.get(0)==4&&sizes.subList(1,sizes.size()).stream().allMatch(n->n==8),"100 reports use one four-report discovery plus twelve eight-report calls");
                check(done.getAsJsonObject("ai").get("classification_calls").getAsInt()==13,"actual reserved model-call count is thirteen");
                check(done.getAsJsonObject("ai").get("discovery_size").getAsInt()==4&&done.getAsJsonObject("ai").get("batch_size").getAsInt()==8,"visible profile metadata matches actual jobs");
                check(done.getAsJsonObject("issue").getAsJsonObject("notification").get("confirmed_count").getAsInt()==20,"urgent alert still waits for the twentieth confirmed decision");
                check(done.getAsJsonArray("inquiries").size()==100&&done.getAsJsonObject("issue").get("count").getAsInt()==100,"every original is preserved and confirmed separately");
            }finally{release.countDown();}
        }finally{restored("voc.timesale.ai.profile",profile);}
        System.out.println("PASS four-report discovery gate then 8x4 scheduling: 100 semantic assignments in thirteen calls with no pre-AI confirmation");
    }
    private static void receivingWaitsForAFullFastBatch()throws Exception {
        String profile=System.getProperty("voc.timesale.ai.profile");System.setProperty("voc.timesale.ai.profile","fast");
        var sizes=Collections.synchronizedList(new ArrayList<Integer>());List<TimesaleAi> lanes=new ArrayList<>();
        for(int i=0;i<4;i++)lanes.add(new TimesaleAi(input->{sizes.add(input.getAsJsonArray("reports").size());return TimesaleAiFlowTest.response(input);},false));
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,new TimesaleAi(TimesaleAiFlowTest::response,false),TimesaleCorpus.reports(),false)) {
            service.start(10000);await(service,v->v.getAsJsonArray("inquiries").size()==1,5);
            for(int i=0;i<3;i++)service.submit("행사 가격과 마지막 결제 금액이 달라요.","TS-KNIT","TS-WINTER","full-discovery-"+i);
            await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==4,5);
            for(int i=0;i<7;i++)service.submit("광고 할인 가격이 결제창에 안 나와요.","TS-KNIT","TS-WINTER","waiting-fast-"+i);
            Thread.sleep(1250);
            check(service.view().getAsJsonObject("ai").get("classification_calls").getAsInt()==1,"receiving fast mode does not flush a 7-row batch after the legacy one-second age");
            service.submit("할인 금액이 마지막에 사라졌어요.","TS-KNIT","TS-WINTER","waiting-fast-eighth");
            await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==12,5);
            check(sizes.equals(List.of(4,8)),"only complete four-then-eight batches reach the model while intake is running");service.pause();
        }finally{restored("voc.timesale.ai.profile",profile);}
        System.out.println("PASS receiving fast mode waits for eight originals instead of prematurely flushing after one second");
    }
    public static void main(String[]args)throws Exception {defaultsAndExplicitMode();fourThenEightNoPrematureConfirmation();receivingWaitsForAFullFastBatch();System.out.println("RESULT passed=3 failed=0");}
}
