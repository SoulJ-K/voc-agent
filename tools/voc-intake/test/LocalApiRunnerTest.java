import com.google.gson.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Virtual time and fixed providers only; never calls paid API, Codex or Salesforce. */
public final class LocalApiRunnerTest {
    private LocalApiRunnerTest() {}
    private static final Instant BEFORE_MIDNIGHT=Instant.parse("2026-12-07T14:59:00Z");
    private static final Instant AFTER_MIDNIGHT=Instant.parse("2026-12-07T15:01:00Z");
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now=new AtomicReference<>(BEFORE_MIDNIGHT);
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return Clock.fixed(instant(),zone);}
        @Override public Instant instant(){return now.get();}
        void set(Instant value){now.set(value);}
    }
    private static ResolutionAgent.Adapter provider(AtomicInteger calls) {
        return new ResolutionAgent.Adapter(ResolutionAgent.API,input->{calls.incrementAndGet();return new JsonObject();});
    }
    private static void call(ResolutionAgent.Adapter adapter) throws Exception {adapter.model().decide(new JsonObject());}
    private static void denied(ResolutionAgent.Adapter adapter) throws Exception {WorkflowTest.rejected(()->call(adapter));}
    private static LocalApiRunner.RunBudget budget(MutableClock clock,int maximum) {
        return new LocalApiRunner.RunBudget(BEFORE_MIDNIGHT.plusSeconds(1200),maximum,clock);
    }
    private static void midnight() throws Exception {
        var clock=new MutableClock();var calls=new AtomicInteger();var budget=budget(clock,5);
        var intake=budget.wrap(provider(calls));var investigation=budget.wrap(provider(calls));
        WorkflowTest.require(!clock.instant().atZone(ResolutionSources.SEOUL).toLocalDate().equals(AFTER_MIDNIGHT.atZone(ResolutionSources.SEOUL).toLocalDate()),"virtual clock crosses Seoul midnight");
        for(int i=0;i<5;i++)call(i%2==0?intake:investigation);
        clock.set(AFTER_MIDNIGHT);denied(intake);denied(investigation);
        WorkflowTest.require(calls.get()==5,"midnight must not replenish the exhausted shared allowance");
        clock=new MutableClock();calls=new AtomicInteger();budget=budget(clock,5);intake=budget.wrap(provider(calls));investigation=budget.wrap(provider(calls));
        call(intake);call(investigation);clock.set(AFTER_MIDNIGHT);
        for(int i=0;i<3;i++)call(investigation);denied(intake);
        WorkflowTest.require(calls.get()==5,"two before midnight plus three after midnight is five in total");
        System.out.println("PASS API run budget: Seoul midnight, exhausted and partially used allowance shared by intake/investigation");
    }
    private static void expiryAndFailures() throws Exception {
        var clock=new MutableClock();var calls=new AtomicInteger();var delegate=provider(calls);
        var limited=budget(clock,2).wrap(delegate);call(limited);clock.set(BEFORE_MIDNIGHT.plusSeconds(1200));denied(limited);
        WorkflowTest.require(calls.get()==1,"exact expiry blocks before the provider");
        clock=new MutableClock();var budget=budget(clock,1);var failedCalls=new AtomicInteger();
        var failing=budget.wrap(new ResolutionAgent.Adapter(ResolutionAgent.API,input->{failedCalls.incrementAndGet();throw new java.io.IOException("synthetic lost response");}));
        try{call(failing);throw new AssertionError("synthetic provider should fail");}catch(java.io.IOException expected){/* Failed attempt remains reserved. */}
        denied(budget.wrap(provider(failedCalls)));WorkflowTest.require(failedCalls.get()==1,"failure must not refund the allowance");
        WorkflowTest.rejected(()->new LocalApiRunner.RunBudget(AFTER_MIDNIGHT,0,Clock.systemUTC()));
        WorkflowTest.rejected(()->new LocalApiRunner.RunBudget(AFTER_MIDNIGHT,9,Clock.systemUTC()));
        WorkflowTest.rejected(()->budget.wrap(new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->new JsonObject())));
        System.out.println("PASS API run budget: exact expiry, failed attempt consumption, invalid limits and provider mode");
    }
    private static void concurrent() throws Exception {
        var clock=new MutableClock();clock.set(AFTER_MIDNIGHT);var calls=new AtomicInteger();var budget=budget(clock,5);
        var first=budget.wrap(provider(calls));var second=budget.wrap(provider(calls));var gate=new CountDownLatch(1);var accepted=new AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(12)) {
            var work=new ArrayList<Future<?>>();
            for(int i=0;i<40;i++){var adapter=i%2==0?first:second;work.add(pool.submit(()->{try{gate.await();call(adapter);accepted.incrementAndGet();}catch(IllegalArgumentException expected){/* Quota exhausted. */}catch(Exception failure){throw new RuntimeException(failure);}}));}
            gate.countDown();for(var future:work)future.get(5,TimeUnit.SECONDS);
        }
        WorkflowTest.require(accepted.get()==5&&calls.get()==5,"concurrent intake/investigation requests must allow exactly five provider entries");
        System.out.println("PASS API run budget: 40 concurrent attempts, exactly 5 provider entries");
    }
    public static void main(String[] args) throws Exception {
        midnight();expiryAndFailures();concurrent();System.out.println("PASS local API run budget; actual AI/API/Salesforce calls=0");
    }
}
