import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Salesforce is the only producer. The existing observer owns receiving and the AI consumes its verified originals. */
final class SalesforceTimesalePipeline implements AutoCloseable {
    static final int BATCH_SIZE=10,BATCH_INTERVAL_MS=3000,POLL_INTERVAL_MS=2000;
    interface Source extends AutoCloseable {
        JsonArray seedBatch(int from,int count,List<String> reports)throws Exception;
        JsonArray query(String soql)throws Exception;
        JsonObject view()throws Exception;
        JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution)throws Exception;
        default boolean supportsBulkReplies(){return false;}
        default JsonArray publicReceipts(JsonArray requests)throws Exception{throw new IllegalArgumentException("묶음 답변 연결이 필요합니다.");}
        @Override default void close(){ }
    }
    private final TimesaleDemoService service;
    private final Source source;
    private final SalesforceAutoIntake collector;
    private final List<String> reports;
    private final Path journal;
    private final JsonObject state;
    private final int batchIntervalMillis,pollIntervalMillis;
    private final ScheduledExecutorService producer=Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService observer=Executors.newSingleThreadScheduledExecutor();
    private volatile boolean closed,failed;
    private ScheduledFuture<?> generation,observation;

    SalesforceTimesalePipeline(Path root,ResolutionWorkflow workflow,TimesaleDemoService service,SalesforceTimesaleTransport transport)throws Exception {
        this(root,workflow,service,new Source(){
            @Override public JsonArray seedBatch(int from,int count,List<String> reports)throws Exception{return transport.seedBatch(from,count,reports);}
            @Override public JsonArray query(String soql)throws Exception{return transport.query(soql);}
            @Override public JsonObject view()throws Exception{return transport.view();}
            @Override public JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution)throws Exception{return transport.publicReceipt(caseId,requestId,body,resolution);}
            @Override public boolean supportsBulkReplies(){return true;}
            @Override public JsonArray publicReceipts(JsonArray requests)throws Exception{return transport.publicReceipts(requests);}
            @Override public void close(){transport.close();}
        },products());
    }
    static Map<String,String> products(){
        var result=new LinkedHashMap<String,String>();var reports=TimesaleCorpus.reports();
        for(int i=0;i<reports.size();i++)result.put(reports.get(i),SalesforceTimesaleTransport.productFor(i,reports.get(i)));
        return result;
    }
    /** Java-only seam for a synthetic CRM; HTTP clients cannot replace the source. */
    SalesforceTimesalePipeline(Path root,ResolutionWorkflow workflow,TimesaleDemoService service,Source source,Map<String,String> products)throws Exception {
        this(root,workflow,service,source,products,BATCH_INTERVAL_MS,POLL_INTERVAL_MS);
    }
    /** Bounded scheduler intervals are a Java-only synthetic-test seam. */
    SalesforceTimesalePipeline(Path root,ResolutionWorkflow workflow,TimesaleDemoService service,Source source,Map<String,String> products,int batchIntervalMillis,int pollIntervalMillis)throws Exception {
        this.service=Objects.requireNonNull(service);this.source=Objects.requireNonNull(source);reports=List.copyOf(TimesaleCorpus.reports());
        VocIntake.require(batchIntervalMillis>=1&&batchIntervalMillis<=BATCH_INTERVAL_MS&&pollIntervalMillis>=1&&pollIntervalMillis<=POLL_INTERVAL_MS,"수집 실행 간격 확인 필요");this.batchIntervalMillis=batchIntervalMillis;this.pollIntervalMillis=pollIntervalMillis;
        VocIntake.require(reports.size()==100&&products.size()==100,"승인된 가상 문의 100건 원문이 필요합니다.");
        var sourceView=source.view();String tag=VocIntake.string(sourceView,"trial_tag");
        VocIntake.require(tag.matches("FASHION-TRIAL-[A-Z0-9]{8,32}"),"Salesforce 문의의 고정 수집 범위가 필요합니다.");
        journal=root.resolve("timesale-salesforce-pipeline.json");VocInboxRunner.noLinks(journal);
        VocIntake.require(!Files.exists(journal),"이미 사용한 Salesforce 발생기를 자동으로 재시작하지 않습니다.");
        service.configureSalesforce(tag,products,new TimesaleDemoService.SalesforceReplies(){
            @Override public JsonObject register(String caseId,String requestId,String body,JsonObject resolution)throws Exception{return source.publicReceipt(caseId,requestId,body,resolution);}
            @Override public boolean supportsBatch(){return source.supportsBulkReplies();}
            @Override public JsonArray registerBatch(JsonArray requests)throws Exception{return source.publicReceipts(requests);}
        });
        collector=new SalesforceAutoIntake(root,workflow,workflow.actor("crm-intake"),source::query,tag,service::ingestSalesforce);
        // The boundary must be durable before the first external POST. Creating the host cannot create Cases.
        collector.poll();
        state=ResolutionWorkflow.json("state","READY","trial_tag",tag,"started_at","","last_error","");state.addProperty("started",false);state.addProperty("running",false);state.addProperty("total",100);state.addProperty("delivered",0);
        save();publish();
    }
    private void save()throws Exception {TimesaleStateStore.write(journal,state);}
    synchronized JsonObject view(){return state.deepCopy();}
    synchronized JsonObject start(int ignoredInterval)throws Exception {
        VocIntake.require(!closed,"Salesforce 문의 발생기가 종료됐습니다.");
        if(state.get("started").getAsBoolean())return service.view();
        VocIntake.require("READY".equals(VocIntake.string(state,"state")),"발생기의 이전 실행 결과를 확인해 주세요.");
        try{
            service.beginSalesforceIntake();state.addProperty("started",true);state.addProperty("running",true);state.addProperty("started_at",Instant.now().toString());state.addProperty("state","RUNNING");save();publish();
            generation=producer.scheduleWithFixedDelay(this::seed,0,batchIntervalMillis,TimeUnit.MILLISECONDS);
            observation=observer.scheduleWithFixedDelay(this::collect,0,pollIntervalMillis,TimeUnit.MILLISECONDS);
        }catch(Exception unavailable){fail();throw unavailable;}
        return service.view();
    }
    private void seed(){
        if(closed||failed)return;
        try{
            int from=sourceCount();
            if(from>=reports.size()){if(generation!=null)generation.cancel(false);publish();return;}
            // Verify the first external Case on its own before any larger batch.
            source.seedBatch(from,from==0?1:Math.min(BATCH_SIZE,reports.size()-from),reports);publish();
        }catch(Exception unavailable){fail();}
    }
    private void collect(){
        if(closed)return;
        try{
            collector.poll();
            if(service.view().getAsJsonArray("inquiries").size()==reports.size()){
                service.finishSalesforceIntake();synchronized(this){if(!"FAILED".equals(VocIntake.string(state,"state"))){state.addProperty("state","COMPLETE");state.addProperty("running",false);save();if(observation!=null)observation.cancel(false);}}
            }
            publish();
        }catch(Exception unavailable){fail();}
    }
    private int sourceCount()throws Exception {
        var sourceView=source.view();String key=sourceView.has("created_count")?"created_count":"delivered";
        int count=sourceView.get(key).getAsInt();VocIntake.require(count>=0&&count<=100,"Salesforce 등록 수 확인 필요");return count;
    }
    private synchronized void publish()throws Exception {
        state.addProperty("delivered",sourceCount());save();project();
    }
    private void project()throws Exception {
        var info=state.deepCopy();info.addProperty("created_count",state.get("delivered").getAsInt());info.add("collector",collector.view());service.updateSalesforceSource(info);
    }
    private synchronized void fail(){
        if(closed)return;failed=true;state.addProperty("state","FAILED");state.addProperty("running",false);state.addProperty("last_error","Salesforce 문의 등록·수집 결과를 확인하지 못했습니다. 원래 실행 기록을 보존했으며 자동 재등록하지 않습니다.");
        if(generation!=null)generation.cancel(false);try{save();project();}catch(Exception ignored){ /* No mutation retry after an uncertain result. */ }
    }
    @Override public void close(){close(30000);}
    /** Java-only bounded wait seam; an in-flight external write is never interrupted by a normal refresh. */
    void close(long timeoutMillis){
        VocIntake.require(timeoutMillis>=1&&timeoutMillis<=30000,"작업 종료 확인 시간 범위 오류");closed=true;producer.shutdown();observer.shutdown();
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        try{
            boolean produced=producer.awaitTermination(timeoutMillis,TimeUnit.MILLISECONDS);
            boolean observed=observer.awaitTermination(Math.max(0,deadline-System.nanoTime()),TimeUnit.NANOSECONDS);
            VocIntake.require(produced&&observed,"이전 Salesforce 생성·수집 작업의 종료를 확인하지 못해 새 회차를 보류합니다.");
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException("이전 Salesforce 작업 종료 확인이 중단됐습니다.",interrupted);}
        source.close();
    }
}
