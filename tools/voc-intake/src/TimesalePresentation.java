import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** A durable one-shot presentation countdown; browser visibility never owns intake execution. */
final class TimesalePresentation implements AutoCloseable {
    static final int DELAY_SECONDS=10;
    static final int INTERVAL_MS=300;
    @FunctionalInterface interface Starter { JsonObject start(int intervalMillis) throws Exception; }
    interface Timer extends AutoCloseable {
        void schedule(Runnable action,long delayMillis);
        @Override void close();
    }
    private static final class ServerTimer implements Timer {
        private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor();
        @Override public void schedule(Runnable action,long delayMillis){executor.schedule(action,delayMillis,TimeUnit.MILLISECONDS);}
        @Override public void close(){executor.shutdownNow();}
    }
    private final Path file;
    private final TimesaleDemoService service;
    private final Starter starter;
    private final Clock clock;
    private final Timer timer;
    private JsonObject state;
    private boolean closed,storageFailed;
    TimesalePresentation(Path root,TimesaleDemoService service)throws Exception {
        this(root,service,Clock.systemUTC(),new ServerTimer());
    }
    /** Host-selected external source. The browser cannot replace the source or shorten the delay. */
    TimesalePresentation(Path root,TimesaleDemoService service,Starter starter)throws Exception {
        this(root,service,Clock.systemUTC(),new ServerTimer(),starter);
    }
    /** Host-only clock/timer seam. Browser requests cannot select time, delay or interval. */
    TimesalePresentation(Path root,TimesaleDemoService service,Clock clock,Timer timer)throws Exception {
        this(root,service,clock,timer,service::start);
    }
    TimesalePresentation(Path root,TimesaleDemoService service,Clock clock,Timer timer,Starter starter)throws Exception {
        this.service=Objects.requireNonNull(service);this.clock=Objects.requireNonNull(clock);this.timer=Objects.requireNonNull(timer);
        this.starter=Objects.requireNonNull(starter);
        file=root.resolve("timesale-presentation.json");VocInboxRunner.noLinks(file);
        String run=VocIntake.string(service.view(),"run_id");
        if(Files.exists(file)){
            state=TimesaleStateStore.read(file);
            VocIntake.require(new JsonPrimitive(true).equals(state.get("synthetic"))&&state.get("schema_version").getAsInt()==1&&run.equals(VocIntake.string(state,"run_id"))&&
                state.get("delay_seconds").getAsInt()==DELAY_SECONDS&&state.get("interval_ms").getAsInt()==INTERVAL_MS,"발표 예약의 원본 자료와 고정 조건을 확인해 주세요.");
            String prior=VocIntake.string(state,"state");
            VocIntake.require(Set.of("READY","SCHEDULED","STARTED","FAILED","INTERRUPTED").contains(prior),"발표 예약 상태가 올바르지 않습니다.");
            if(prior.equals("SCHEDULED"))transition("INTERRUPTED","재시작 전 예약의 실행 결과를 확인하지 못했습니다. 발표용 새 자료로 시작해 주세요.");
        }else{
            state=ResolutionWorkflow.json("run_id",run,"state","READY","requested_at","","scheduled_at","","started_at","","last_error","");
            state.addProperty("schema_version",1);state.addProperty("synthetic",true);state.addProperty("enabled",true);
            state.addProperty("delay_seconds",DELAY_SECONDS);state.addProperty("interval_ms",INTERVAL_MS);state.add("events",new JsonArray());
            event("READY");save();
        }
    }
    static JsonObject disabled(){
        var result=ResolutionWorkflow.json("state","READY","scheduled_at","","started_at","","last_error","");
        result.addProperty("enabled",false);result.addProperty("delay_seconds",DELAY_SECONDS);result.addProperty("interval_ms",INTERVAL_MS);result.addProperty("server_now",Instant.now().toString());return result;
    }
    synchronized JsonObject view(){
        var result=state.deepCopy();result.addProperty("server_now",clock.instant().toString());
        if(storageFailed){result.addProperty("state","FAILED");result.addProperty("storage_failed",true);result.addProperty("last_error","발표 예약·시작 기록의 저장을 확인하지 못했습니다. 추가 시작을 보류하고 새 자료를 확인해 주세요.");}
        return result;
    }
    private void save()throws Exception {
        try{TimesaleStateStore.write(file,state);}catch(Exception failure){storageFailed=true;throw failure;}
    }
    private void event(String phase){
        var entry=ResolutionWorkflow.json("state",phase,"at",clock.instant().toString());
        if(!state.has("events"))state.add("events",new JsonArray());state.getAsJsonArray("events").add(entry);
    }
    private void transition(String phase,String error)throws Exception {
        state.addProperty("state",phase);state.addProperty("last_error",error);event(phase);save();
    }
    private static boolean alreadyUsed(JsonObject source){
        var scenario=source.getAsJsonObject("scenario");return new JsonPrimitive(true).equals(scenario.get("started"))||scenario.get("running").getAsBoolean()||scenario.get("delivered").getAsInt()>0;
    }
    synchronized JsonObject open()throws Exception {
        VocIntake.require(!closed&&!storageFailed,"발표 예약이 종료되었거나 저장 확인이 필요합니다. 새 자료를 사용해 주세요.");
        if(!VocIntake.string(state,"state").equals("READY"))return view();
        synchronized(service){
            if(alreadyUsed(service.view())){transition("INTERRUPTED","이미 문의 유입을 시작한 자료입니다. 발표용 새 자료로 시작해 주세요.");return view();}
            Instant requested=clock.instant();state.addProperty("requested_at",requested.toString());state.addProperty("scheduled_at",requested.plusSeconds(DELAY_SECONDS).toString());
            transition("SCHEDULED","");
        }
        try{timer.schedule(this::fire,DELAY_SECONDS*1000L);}
        catch(RuntimeException unavailable){transition("FAILED","자동 시작 예약을 만들지 못했습니다. 발표용 새 자료를 사용해 주세요.");}
        return view();
    }
    private synchronized void fire(){
        if(closed||storageFailed||!VocIntake.string(state,"state").equals("SCHEDULED"))return;
        try{
            Instant target=Instant.parse(VocIntake.string(state,"scheduled_at")),now=clock.instant();
            if(now.isBefore(target)){timer.schedule(this::fire,Math.max(1,Duration.between(now,target).toMillis()));return;}
            synchronized(service){
                if(alreadyUsed(service.view())){transition("INTERRUPTED","예약 이후 다른 화면에서 문의 유입이 시작되었습니다. 중복 실행하지 않습니다.");return;}
                state.addProperty("start_attempted_at",now.toString());event("START_ATTEMPT");save();
                var result=starter.start(INTERVAL_MS);var scenario=result.getAsJsonObject("scenario");
                VocIntake.require(new JsonPrimitive(true).equals(scenario.get("started")),"새 문의 유입을 시작했다는 상태를 확인하지 못했습니다.");
                state.addProperty("started_at",VocIntake.string(scenario,"started_at"));transition("STARTED","");
            }
        }catch(Exception failed){
            state.addProperty("state","FAILED");state.addProperty("last_error","자동 문의 유입의 시작 결과를 확인하지 못했습니다. 자동 재시도하지 않고 보류합니다.");event("FAILED");
            try{if(!storageFailed)save();}catch(Exception ignored){storageFailed=true;}
        }
    }
    @Override public synchronized void close(){
        if(closed)return;closed=true;
        if(VocIntake.string(state,"state").equals("SCHEDULED")){
            state.addProperty("state","INTERRUPTED");state.addProperty("last_error","서버 종료로 예약을 보류했습니다. 발표용 새 자료로 시작해 주세요.");event("INTERRUPTED");
            try{if(!storageFailed)save();}catch(Exception ignored){storageFailed=true;}
        }
        timer.close();
    }
}
