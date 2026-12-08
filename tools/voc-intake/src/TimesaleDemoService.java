import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** One fictional campaign. Optional live AI reads only scoped synthetic evidence; no business writes. */
final class TimesaleDemoService implements AutoCloseable {
    private final Path file;
    private final Path checkoutFile;
    private final Path aiFailureFile;
    private final TimesaleBulkReplies bulkReplies;
    private TimesaleSlackNotifications slackNotifications;
    private String slackHookError="";
    private final ResolutionWorkflow workflow;
    private final Clock clock;
    private final TimesaleAi semantic;
    private final List<String> reports;
    private final boolean actualAi;
    private final List<TimesaleAi> classifiers;
    private final TimesaleAi analyst;
    private final ExecutorService aiWorker;
    private final ExecutorService analysisWorker=Executors.newSingleThreadExecutor();
    private final ExecutorService automationWorker=Executors.newSingleThreadExecutor();
    private boolean automationScheduled;
    private final boolean[] laneBusy;
    private final Map<String,Long> queuedAt=new HashMap<>();
    private boolean analysisScheduled,flushRequested,closed;
    private static final int DISCOVERY_SIZE=3;
    private static final int BATCH_SIZE=5;
    private final String batchProfile;
    private final int discoverySize,batchSize;
    private static final long FLUSH_NANOS=TimeUnit.MILLISECONDS.toNanos(500);
    private final String operations,customer;
    private final TimesaleCustomerView customerViews;
    private final ScheduledExecutorService ticker=Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> pending;
    private JsonObject state;
    private boolean storageFailed;
    @FunctionalInterface interface SalesforceReplies {
        JsonObject register(String caseId,String requestId,String body,JsonObject resolution)throws Exception;
        default boolean supportsBatch(){return false;}
        default JsonArray registerBatch(JsonArray requests)throws Exception{throw new IllegalArgumentException("Salesforce 묶음 게시 연결이 필요합니다.");}
    }
    private String salesforceTag;
    private Map<String,String> salesforceProducts=Map.of();
    private SalesforceReplies salesforceReplies;
    private static final int THRESHOLD=20;
    private static final int WINDOW=300;
    private static final String MANAGER="staff-timesale-manager";
    private static final List<String> REPORTS=List.of(
        "배송 언제 오나요?",
        "분명 30% 할인이라고 봤는데 왜 정가로 나와요?",
        "장바구니에서는 싸게 나오다가 마지막에 금액이 바뀌어요.",
        "라이브 보고 들어왔는데 혜택이 안 들어가네요.",
        "광고에 나온 가격으로 구매가 안 돼요.",
        "반품 신청 기간이 며칠인지 규정이 궁금합니다.",
        "이벤트 상품 맞는데 할인 안 들어가네요.",
        "타임세일이라고 했는데 결제창에선 원래 금액이에요.",
        "할인된 가격이 주문 직전에 사라졌어요.",
        "행사 가격보다 최종 금액이 더 비싸요.",
        "분명 특가였는데 계산할 때는 정가네요.",
        "배송 주소는 어디서 바꾸나요?",
        "니트 행사 중이라고 해서 샀는데 결제 전 금액이 이상해요. 할인이 빠졌어요.",
        "장바구니 금액과 결제 화면 금액이 달라요.",
        "30퍼 혜택이 적용 안 되고 있어요.",
        "라이브 특가로 들어왔는데 마지막 화면은 정상가예요.",
        "행사 대상 바지인데 가격이 안 내려가요.",
        "이벤트 할인은 결제 전에 없어지는 건가요? 지금 정가로 보여요.",
        "세일 적용이 안 됩니다. 표시된 금액보다 많이 나와요.",
        "가격이 마지막 단계에서 올라갑니다. 행사 상품이에요.",
        "타임세일 할인 금액이 반영되지 않아요.",
        "광고는 30%인데 결제는 원래 값으로 뜹니다.",
        "할인가 보고 왔는데 최종 결제 금액에는 할인이 없어요.");

    TimesaleDemoService(Path root,ResolutionWorkflow workflow,String operations,String customer) throws Exception {
        this(root,workflow,operations,customer,Clock.systemUTC());
    }
    TimesaleDemoService(Path root,ResolutionWorkflow workflow,String operations,String customer,Clock clock) throws Exception {
        this(root,workflow,operations,customer,clock,null,REPORTS,false);
    }
    TimesaleDemoService(Path root,ResolutionWorkflow workflow,String operations,String customer,Clock clock,
                        TimesaleAi semantic,List<String> reports,boolean actualAi) throws Exception {
        this(root,workflow,operations,customer,clock,semantic==null?List.of():List.of(semantic),semantic,reports,actualAi);
    }
    TimesaleDemoService(Path root,ResolutionWorkflow workflow,String operations,String customer,Clock clock,
                        List<TimesaleAi> classifiers,TimesaleAi analyst,List<String> reports,boolean actualAi)throws Exception {
        this.workflow=workflow;this.clock=clock;this.operations=operations;this.customer=customer;this.customerViews=new TimesaleCustomerView(clock);
        this.classifiers=List.copyOf(classifiers);this.analyst=analyst;
        this.batchProfile=TimesaleAi.profileName();this.discoverySize=batchProfile.equals("fast")?4:DISCOVERY_SIZE;this.batchSize=batchProfile.equals("fast")?8:BATCH_SIZE;
        VocIntake.require(this.classifiers.size()<=4 && (this.classifiers.isEmpty()==(analyst==null)),"분류 연결 1~4개와 별도 분석 연결이 필요합니다");
        this.semantic=this.classifiers.isEmpty()?null:this.classifiers.get(0);
        this.reports=List.copyOf(reports);this.actualAi=actualAi;
        this.laneBusy=new boolean[this.classifiers.size()];
        this.aiWorker=Executors.newFixedThreadPool(Math.max(1,this.classifiers.size()));
        VocIntake.require(!actualAi || semantic!=null,"실제 AI 모드에는 AI 연결이 필요합니다");
        this.file=root.resolve("timesale-state.json");this.checkoutFile=root.resolve("timesale-checkout.json");this.aiFailureFile=root.resolve("timesale-ai-failure.json");
        VocInboxRunner.noLinks(file);VocInboxRunner.noLinks(checkoutFile);
        VocIntake.require(Files.exists(file)==Files.exists(checkoutFile),"가상 장부와 결제 원본의 보존 상태가 다릅니다. 초기화하지 않고 보류합니다");
        if(Files.exists(file)) {
            state=TimesaleStateStore.read(file);
            VocIntake.require(state.get("schema_version").getAsInt()==1 && state.get("synthetic").getAsBoolean(),"가상 행사 장부 확인 필요");
            state.getAsJsonObject("scenario").addProperty("running",false);
            persist();
        } else {
            state=initial(clock.instant());state.getAsJsonObject("scenario").addProperty("total",reports.size());
            if(semantic!=null) {
                var ai=new JsonObject();ai.addProperty("mode",actualAi?"LIVE_LLM":"SYNTHETIC_TEST");ai.addProperty("state","WAITING");
                ai.addProperty("pending",0);ai.addProperty("classified",0);ai.addProperty("classification_calls",0);ai.addProperty("analysis_calls",0);
                ai.addProperty("model",ResolutionAgent.MODEL);ai.addProperty("last_error","");state.add("ai",ai);state.add("groups",new JsonArray());
            }
            WorkLifecycle.persist(checkoutFile,state.getAsJsonObject("pricing").deepCopy());persist();
        }
        VocIntake.require((semantic!=null)==state.has("ai"),"기존 시연의 분석 모드를 바꿔 재사용하지 않습니다");
        if(semantic!=null) {
            VocIntake.require(str(state.getAsJsonObject("ai"),"mode").equals(actualAi?"LIVE_LLM":"SYNTHETIC_TEST"),"보존된 AI 모드가 다릅니다");
            var ai=state.getAsJsonObject("ai");
            for(var raw:inquiries())if("AI_CLASSIFYING".equals(str(raw.getAsJsonObject(),"status"))){
                raw.getAsJsonObject().addProperty("status","AI_HELD");raw.getAsJsonObject().add("matched",JsonNull.INSTANCE);
            }
            if(pendingCount()>0){ai.addProperty("classification_failed",true);ai.addProperty("last_error","재시작 전 미확인 분류는 자동 재호출하지 않습니다. 보류 기록을 확인해 주세요.");}
            if(ai.has("analysis_running")&&ai.get("analysis_running").getAsBoolean()&&!state.get("issue").isJsonNull()){
                ai.addProperty("analysis_failed",true);state.getAsJsonObject("issue").getAsJsonObject("analysis").addProperty("state","FAILED");
            }
            updateAiSummary();persist();
        }
        if(!state.has("automation"))state.add("automation",initialAutomation());
        if(unfinishedAutomation(str(automation(),"state"))){
            automation().addProperty("state","INTERRUPTED");automation().addProperty("completed_at","");
            automation().addProperty("last_error","재시작 전 자동 실행이 끝났는지 확인되지 않았습니다. 담당자의 명시적 재확인 전에는 다시 실행하지 않습니다.");
            automationEvent("INTERRUPTED","재시작으로 미완료 실행 보류");
        }
        updateAutomationCounts();
        if("COMPLETED".equals(str(automation(),"state"))&&!completionReady()){
            automation().addProperty("state","INTERRUPTED");automation().addProperty("completed_at","");
            automation().addProperty("last_error","보존된 완료 표시와 문의별 결과가 일치하지 않아 재확인을 보류합니다.");automationEvent("INTERRUPTED","완료 기록과 개별 결과 불일치");
        }
        persist();
        VocIntake.require(Files.exists(checkoutFile),"가상 결제 원본이 없습니다. 재생성하지 않고 확인을 보류합니다");
        bulkReplies=new TimesaleBulkReplies(root,bulkHost());
        if(semantic!=null)ticker.scheduleWithFixedDelay(()->{
            synchronized(this){if(closed||storageFailed)return;try{scheduleAi();}catch(Exception failed){recordFailure(failed,"분류 예약 기록을 확인하지 못했습니다.");}}
        },100,100,TimeUnit.MILLISECONDS);
    }
    static JsonObject initial(Instant now) {
        var s=new JsonObject();s.addProperty("schema_version",1);s.addProperty("synthetic",true);
        s.addProperty("run_id",UUID.randomUUID().toString());
        var campaign=ResolutionWorkflow.json("id","TS-WINTER","title","윈터 라이브 타임세일",
            "starts_at",now.minusSeconds(60).toString(),"ends_at",now.plusSeconds(86400).toString());
        campaign.addProperty("discount_percent",30);
        var products=new JsonArray();
        for(var p:List.of(List.of("TS-KNIT","소프트 립 니트","40000"),List.of("TS-DENIM","스트레이트 데님","59000"))) {
            var row=ResolutionWorkflow.json("id",p.get(0),"name",p.get(1));int price=Integer.parseInt(p.get(2));
            row.addProperty("price",price);row.addProperty("advertised_price",price*70/100);products.add(row);
        }
        campaign.add("products",products);s.add("campaign",campaign);
        var pricing=ResolutionWorkflow.json("status","DRAFT","approved_by","","effective_at",now.minusSeconds(60).toString());
        pricing.addProperty("version",0);pricing.addProperty("discount_percent",30);pricing.add("eligible_products",new JsonArray());
        s.add("pricing",pricing);s.add("rule_history",new JsonArray());s.add("inquiries",new JsonArray());
        var scenario=new JsonObject();scenario.addProperty("running",false);scenario.addProperty("delivered",0);
        scenario.addProperty("total",REPORTS.size());scenario.addProperty("interval_ms",900);s.add("scenario",scenario);
        scenario.addProperty("started",false);scenario.addProperty("started_at","");
        s.add("automation",initialAutomation());s.add("automation_history",new JsonArray());
        s.add("issue",JsonNull.INSTANCE);return s;
    }
    private void persist() throws Exception {
        try {TimesaleStateStore.write(file,state);}catch(Exception failure){storageFailed=true;throw failure;}
    }
    private void healthy() {VocIntake.require(!closed,"시연이 종료되었습니다");VocIntake.require(!storageFailed,"저장 실패 이후에는 새 조치를 보류합니다. 보존 기록을 확인해 주세요");}
    private void writeCheckout(JsonObject rule) throws Exception {
        // A business-source failure belongs to automation; valid AI classification records stay independent.
        ruleCurrent();VocInboxRunner.noLinks(checkoutFile);WorkLifecycle.persist(checkoutFile,rule);
    }
    private static String str(JsonObject o,String k) {return VocIntake.string(o,k);}
    private JsonObject campaign() {return state.getAsJsonObject("campaign");}
    private JsonObject pricing() {return state.getAsJsonObject("pricing");}
    private JsonArray inquiries() {return state.getAsJsonArray("inquiries");}
    private JsonObject quote(String product) throws Exception {
        // Read the checkout source afresh; approval alone does not mutate this source.
        var source=VocInboxRunner.read(checkoutFile);
        Instant at=clock.instant();var observed=TimesaleRules.quote(campaign(),source,product,at);
        var currentTerms=TimesaleRules.quote(campaign(),pricing(),product,at);
        // During asynchronous rule changes, expectation comes from current approved terms, not stale checkout configuration.
        observed.add("expected_price",currentTerms.get("expected_price").deepCopy());
        for(String field:List.of("advertised_price","included","comparison_basis"))observed.add(field,currentTerms.get(field).deepCopy());
        boolean agrees=observed.get("checkout_price").equals(currentTerms.get("expected_price")),active=currentTerms.get("rule_active").getAsBoolean()&&observed.get("rule_active").getAsBoolean()&&observed.get("rule_version").equals(currentTerms.get("rule_version"));observed.addProperty("rule_active",active);observed.addProperty("verified",agrees&&(!"ACTIVE".equals(str(pricing(),"status"))||active));
        if(!agrees)observed.addProperty("reason","현재 행사 기준 금액과 결제 원본의 금액이 다릅니다. 적용 결과를 확인 중입니다.");
        return observed;
    }
    private boolean applied() throws Exception {
        var source=VocInboxRunner.read(checkoutFile);
        return "ACTIVE".equals(str(pricing(),"status")) && source.get("version").equals(pricing().get("version"));
    }
    synchronized void attachSlack(TimesaleSlackNotifications notifications)throws Exception {
        healthy();VocIntake.require(slackNotifications==null,"현재 실행의 Slack 연결은 한 번만 지정할 수 있습니다.");
        slackNotifications=Objects.requireNonNull(notifications);notifySlack();
    }
    private void notifySlack(){
        if(slackNotifications==null||closed||storageFailed)return;
        try{
            JsonObject snapshot=state.get("issue").isJsonNull()?null:state.getAsJsonObject("issue").deepCopy();
            if(snapshot!=null){int confirmed=0;for(var raw:inquiries())if(matched(raw.getAsJsonObject()))confirmed++;snapshot.addProperty("total_confirmed_count",confirmed);snapshot.addProperty("classification_complete",state.getAsJsonObject("scenario").get("delivered").getAsInt()>=expectedTotal()&&pendingCount()==0&&activeClassifiers()==0&&!flag("classification_failed"));}
            slackNotifications.observe(str(state,"run_id"),campaign().deepCopy(),snapshot,semantic!=null);
        }
        catch(Exception failed){slackHookError="Slack 알림 준비 기록을 확인하지 못해 추가 발송을 보류합니다.";}
    }
    /** The host fixes a future presentation period before any inquiry or rule is used. */
    synchronized void preparePresentationWindow(Instant endsAt)throws Exception {
        healthy();var scenario=state.getAsJsonObject("scenario");
        VocIntake.require(inquiries().isEmpty()&&!NextAction.bool(scenario,"started")&&"DRAFT".equals(str(pricing(),"status")),"이미 사용한 행사의 기간은 변경하지 않습니다");
        Instant now=clock.instant();VocIntake.require(endsAt!=null&&endsAt.isAfter(now)&&!endsAt.isAfter(now.plusSeconds(48*3600)),"발표용 행사 기간은 앞으로 최대 48시간입니다");
        campaign().addProperty("ends_at",endsAt.toString());persist();
    }
    /** Trusted host configuration; browser requests cannot opt into or widen a Salesforce cohort. */
    synchronized void configureSalesforce(String trialTag,Map<String,String> productByBody,SalesforceReplies writer)throws Exception {
        healthy();VocIntake.require(semantic!=null,"Salesforce 문의는 실제 의미 분류 연결 또는 명시한 합성 AI 시험 연결이 필요합니다");
        VocIntake.require(salesforceTag==null||salesforceTag.equals(trialTag)&&salesforceProducts.equals(productByBody),"Salesforce 행사 범위는 한 번만 연결합니다");
        for(var raw:inquiries())VocIntake.require(raw.getAsJsonObject().has("salesforce_case_id"),"로컬 가상 문의 실행을 Salesforce 실행으로 바꾸지 않습니다");
        workflow.bindSalesforceTimesale(trialTag,productByBody);salesforceTag=trialTag;salesforceProducts=Map.copyOf(productByBody);salesforceReplies=Objects.requireNonNull(writer);
        if(state.has("source_mode"))VocIntake.require("SALESFORCE".equals(str(state,"source_mode"))&&state.getAsJsonObject("salesforce_intake").get("run_tag").getAsString().equals(trialTag),"보존한 Salesforce 실행의 범위가 다릅니다");
        else {
            state.addProperty("source_mode","SALESFORCE");var source=ResolutionWorkflow.json("state","READY","last_error","","run_tag",trialTag);
            source.addProperty("created_count",0);source.addProperty("received_count",inquiries().size());source.addProperty("total_count",productByBody.size());state.add("salesforce_intake",source);
        }
        state.getAsJsonObject("scenario").addProperty("total",productByBody.size());persist();
    }
    synchronized void beginSalesforceIntake()throws Exception {
        healthy();VocIntake.require(salesforceTag!=null,"Salesforce 수집 연결 필요");var scenario=state.getAsJsonObject("scenario");
        scenario.addProperty("started",true);if(scenario.get("started_at").getAsString().isEmpty())scenario.addProperty("started_at",clock.instant().toString());scenario.addProperty("running",inquiries().size()<expectedTotal());state.getAsJsonObject("salesforce_intake").addProperty("state","RECEIVING");persist();
    }
    synchronized void finishSalesforceIntake()throws Exception {
        healthy();VocIntake.require(salesforceTag!=null,"Salesforce 수집 연결 필요");state.getAsJsonObject("scenario").addProperty("running",false);flushRequested=true;
        state.getAsJsonObject("salesforce_intake").addProperty("state",inquiries().size()==expectedTotal()?"RECEIVED":"WAITING_COLLECTION");automationChanged();persist();scheduleAi();
    }
    synchronized void updateSalesforceSource(JsonObject observation)throws Exception {
        healthy();VocIntake.require(salesforceTag!=null&&observation!=null,"Salesforce 수집 관측 필요");var source=state.getAsJsonObject("salesforce_intake");
        String count=observation.has("created_count")?"created_count":observation.has("delivered")?"delivered":"";
        if(!count.isEmpty()){int created=observation.get(count).getAsInt();VocIntake.require(created>=source.get("created_count").getAsInt()&&created<=expectedTotal(),"Salesforce 생성 관측 건수가 범위를 벗어났습니다");source.addProperty("created_count",created);}
        if(observation.has("last_error"))source.add("last_error",observation.get("last_error").deepCopy());
        if(observation.has("state"))source.add("state",observation.get("state").deepCopy());source.addProperty("received_count",inquiries().size());persist();
    }
    private int expectedTotal(){return salesforceTag==null?reports.size():salesforceProducts.size();}
    synchronized JsonObject ingestSalesforce(JsonObject original)throws Exception {
        healthy();VocIntake.require(salesforceTag!=null,"먼저 승인한 Salesforce 코호트 수집을 연결해 주세요");
        var binding=workflow.salesforceTimesaleOriginal(original);String id=str(binding,"case_identity"),body=str(original,"Description"),product=str(binding,"product_id");
        VocIntake.require(product.equals(salesforceProducts.get(body)),"Salesforce 원문과 승인된 상품 연결이 다릅니다");
        for(var raw:inquiries()){var prior=raw.getAsJsonObject();if(id.equals(str(prior,"case_identity"))){VocIntake.require(body.equals(str(prior,"body"))&&product.equals(str(prior,"product_id"))&&str(original,"Id").equals(str(prior,"salesforce_case_id")),"동일 Salesforce 문의의 원문이나 연결이 바뀌었습니다");return prior.deepCopy();}}
        VocIntake.require(inquiries().size()<expectedTotal(),"승인된 Salesforce 문의 수집 한도에 도달했습니다");
        var row=ResolutionWorkflow.json("id",id,"case_identity",id,"body",body,"product_id",product,"campaign_id","TS-WINTER","received_at",SalesforceAutoIntake.created(original).toString(),"status","AI_PENDING","draft","","salesforce_case_id",str(original,"Id"),"salesforce_case_number",str(original,"CaseNumber"),"case_number",str(original,"CaseNumber"),"source","SALESFORCE");
        row.add("matched",JsonNull.INSTANCE);row.addProperty("category","AI 분류 대기");row.addProperty("cluster_key","");row.add("before_quote",quote(product));
        inquiries().add(row);queuedAt.put(id,System.nanoTime());if(!state.has("timing"))state.add("timing",new JsonObject());if(inquiries().size()==1)state.getAsJsonObject("timing").addProperty("first_received_at",str(row,"received_at"));
        var scenario=state.getAsJsonObject("scenario");scenario.addProperty("delivered",inquiries().size());scenario.addProperty("running",inquiries().size()<expectedTotal());
        var source=state.getAsJsonObject("salesforce_intake");source.addProperty("received_count",inquiries().size());if(inquiries().size()==expectedTotal()){source.addProperty("state","RECEIVED");flushRequested=true;}
        automationChanged();persist();scheduleAi();return row.deepCopy();
    }
    private boolean originalReplyScope(JsonObject row,JsonObject summary){
        if(row.has("salesforce_case_id"))return salesforceTag!=null&&"SALESFORCE_TIMESALE".equals(str(summary,"source"))&&row.get("salesforce_case_id").equals(summary.get("salesforce_case_id"));
        return new JsonPrimitive("customer-verified").equals(summary.get("customer_key"))&&new JsonPrimitive("LOCAL_TIMESALE_SIMULATION").equals(summary.get("source"));
    }

    synchronized JsonObject view() throws Exception {
        // GET is a projection only: no rule execution, AI scheduling, or journal mutation.
        var out=state.deepCopy();var quotes=new JsonArray();
        if(!out.get("issue").isJsonNull())out.getAsJsonObject("issue").addProperty("count",currentWindowCount());
        for(var raw:campaign().getAsJsonArray("products")){
            var p=raw.getAsJsonObject();try{quotes.add(quote(str(p,"id")));}catch(Exception unavailable){
                var missing=ResolutionWorkflow.json("product_id",str(p,"id"),"reason","결제 원본을 확인할 수 없어 할인 적용 여부를 보류합니다.");
                missing.add("original_price",p.get("price").deepCopy());missing.add("expected_price",p.get("advertised_price").deepCopy());
                missing.add("checkout_price",JsonNull.INSTANCE);missing.addProperty("verified",false);missing.addProperty("source_verified",false);missing.addProperty("discount_applied",false);
                quotes.add(missing);out.addProperty("quote_error","결제 원본 확인 보류");
            }
        }
        out.add("quotes",quotes);out.addProperty("legacy_operations_url",operations);out.addProperty("legacy_customer_url",customer);
        out.addProperty("analysis_mode",semantic==null?"코드 기반 자연어 단서와 원본 대조 · 실제 AI 미호출":
            actualAi?"실제 AI 의미 분류·원인 분석 · "+ResolutionAgent.MODEL:"합성 AI 응답 검사 · 실제 AI 미호출");
        if(semantic!=null){out.getAsJsonObject("ai").addProperty("pending",pendingCount());out.getAsJsonObject("ai").addProperty("classified",classifiedCount());}
        for(var raw:out.getAsJsonArray("inquiries"))projectPublicReplies(raw.getAsJsonObject());
        out.addProperty("simulation_notice","가상 자료 · 결제 전 할인 계산 · 메일·문자 발송 없음");
        out.add("bulk_reply_defaults",TimesaleBulkReplies.defaults());out.add("bulk_reply",bulkReplies.view());
        var slack=slackNotifications==null?TimesaleSlackNotifications.disabled():slackNotifications.view();
        if(!slackHookError.isEmpty())slack.addProperty("last_error",slackHookError);out.add("slack_notification",slack);
        out.addProperty("legacy_revision_allowed",legacyRevisionAllowed());out.addProperty("approver","로컬 가상 전시운영 담당자");return out;
    }
    private boolean canPublish(JsonObject row,JsonObject summary){
        if(!selected(row)||!"RESOLVED".equals(str(row,"status"))||!row.has("draft")||row.get("draft").getAsString().isBlank())return false;
        if(!new JsonPrimitive(true).equals(summary.get("can_public_reply"))||!new JsonPrimitive(true).equals(summary.get("draft_ready"))||
            !originalReplyScope(row,summary)||!row.get("case_identity").equals(summary.get("case_identity"))||
            !row.get("draft").equals(summary.get("draft")))return false;
        var binding=summary.getAsJsonObject("timesale_binding");
        return binding!=null&&binding.has("report_id")&&binding.has("campaign_id")&&binding.has("product_id")&&
            row.get("id").equals(binding.get("report_id"))&&row.get("campaign_id").equals(binding.get("campaign_id"))&&row.get("product_id").equals(binding.get("product_id"));
    }
    private boolean currentDraftMatches(JsonObject row){
        try{
            var observed=quote(str(row,"product_id"));var recorded=row.getAsJsonObject("after_quote");
            if(recorded==null||!new JsonPrimitive(true).equals(observed.get("verified"))||
                !new JsonPrimitive(true).equals(observed.get("source_verified"))||!new JsonPrimitive(true).equals(observed.get("rule_active"))||
                !pricing().get("version").equals(row.get("rule_version"))||!pricing().get("version").equals(observed.get("rule_version")))return false;
            for(String field:List.of("campaign_id","product_id","product_name","original_price","expected_price","checkout_price","rule_version"))
                if(!observed.get(field).equals(recorded.get(field)))return false;
            return true;
        }catch(Exception unavailable){return false;}
    }
    private String customerCaseUrl(String id){
        try{
            var origin=java.net.URI.create(customer);
            if(!"http".equals(origin.getScheme())||!"127.0.0.1".equals(origin.getHost())||origin.getPort()<1||origin.getPort()>65535||
                origin.getRawUserInfo()!=null||origin.getRawQuery()!=null||origin.getRawFragment()!=null||
                !(origin.getRawPath().isEmpty()||origin.getRawPath().equals("/")))return "";
            return "http://"+origin.getRawAuthority()+"/#case/"+id;
        }catch(IllegalArgumentException invalid){return "";}
    }
    private String customerCaseUrl(JsonObject row,JsonObject summary){
        if(!row.has("salesforce_case_id"))return customerCaseUrl(str(row,"case_identity"));
        try{
            String legacy=customerCaseUrl(str(row,"case_identity"));if(legacy.isEmpty())return "";
            var origin=java.net.URI.create(legacy);String binding=publicCustomerBinding(row,summary);
            return "http://"+origin.getRawAuthority()+customerViews.path(str(state,"run_id"),str(row,"case_identity"),binding,Instant.parse(str(campaign(),"ends_at")));
        }catch(Exception unavailable){return "";}
    }
    /** Exact host-owned cohort and original-mirror binding; this does not assign customer ownership. */
    private String publicCustomerBinding(JsonObject row,JsonObject summary){
        VocIntake.require(salesforceTag!=null&&matched(row)&&row.has("salesforce_case_id")&&"SALESFORCE".equals(str(row,"source"))&&
            salesforceProducts.containsKey(str(row,"body"))&&Objects.equals(salesforceProducts.get(str(row,"body")),str(row,"product_id"))&&
            str(row,"id").equals(str(row,"case_identity"))&&ResolutionWorkflow.crmIdentity(str(row,"salesforce_case_id")).equals(str(row,"case_identity"))&&
            originalReplyScope(row,summary)&&row.get("case_identity").equals(summary.get("case_identity"))&&row.get("case_number").equals(summary.get("salesforce_case_number"))&&
            new JsonPrimitive(true).equals(summary.get("can_public_reply")),"현재 회차의 정확한 가상 문의 원본 연결이 필요합니다.");
        var original=summary.getAsJsonObject("timesale_binding");VocIntake.require(original!=null&&row.get("id").equals(original.get("report_id"))&&row.get("campaign_id").equals(original.get("campaign_id"))&&row.get("product_id").equals(original.get("product_id")),"현재 문의의 행사·상품 연결이 다릅니다.");
        var binding=ResolutionWorkflow.json("run",str(state,"run_id"),"run_tag",salesforceTag,"case_identity",str(row,"case_identity"),"salesforce_case_id",str(row,"salesforce_case_id"),"case_number",str(row,"case_number"),"report_id",str(row,"id"),"campaign_id",str(row,"campaign_id"),"product_id",str(row,"product_id"),"body_digest",ReviewLedger.hash(str(row,"body")));
        return VocInboxRunner.digest(binding);
    }
    private void projectPublicReplies(JsonObject row){
        row.add("public_replies",new JsonArray());row.addProperty("public_reply_count",0);row.addProperty("can_public_reply",false);row.addProperty("customer_case_url","");
        if(!matched(row))return; // Unrelated cases may legitimately belong to a different owning team.
        try{
            var summary=workflow.replySummary(workflow.actor("catalog"),str(row,"case_identity"));
            VocIntake.require(originalReplyScope(row,summary),"현재 시연 범위와 원본 문의의 출처가 다릅니다.");
            row.add("public_replies",summary.get("public_replies").deepCopy());row.add("public_reply_count",summary.get("public_reply_count").deepCopy());
            if(summary.has("salesforce_receipt"))row.add("salesforce_receipt",summary.get("salesforce_receipt").deepCopy());
            row.addProperty("can_public_reply",canPublish(row,summary)&&currentDraftMatches(row));row.addProperty("customer_case_url",customerCaseUrl(row,summary));
        }catch(Exception unavailable){row.addProperty("public_reply_unavailable",true);}
    }
    /** Read-only, capability-scoped public fields; never returns a workflow projection or a staff credential. */
    synchronized JsonObject publicCustomerCaseView(String run,String identity,String capability)throws Exception {
        healthy();VocIntake.require(run.equals(str(state,"run_id")),"현재 회차의 고객 문의 링크가 필요합니다.");var row=bulkRow(identity);
        var summary=workflow.replySummary(workflow.actor("catalog"),identity);String binding=publicCustomerBinding(row,summary);
        customerViews.verify(run,identity,binding,capability,Instant.parse(str(campaign(),"ends_at")));
        JsonObject product=null;for(var raw:campaign().getAsJsonArray("products"))if(row.get("product_id").equals(raw.getAsJsonObject().get("id"))){product=raw.getAsJsonObject();break;}
        VocIntake.require(product!=null,"문의한 상품을 확인하지 못했습니다.");String original=str(row,"body"),subject=original.split("[.?!\\n]",2)[0].strip();if(subject.length()>52)subject=subject.substring(0,51)+"…";
        var result=ResolutionWorkflow.json("case_number",str(row,"case_number"),"subject",subject.isEmpty()?"내 문의":subject,"description",original,"product_name",str(product,"name"),"status","WAITING");
        result.add("original_price",product.get("price").deepCopy());result.add("confirmed_amount",JsonNull.INSTANCE);var visible=new JsonArray();
        var receipt=summary.getAsJsonObject("salesforce_receipt");
        if(receipt!=null&&new JsonPrimitive(true).equals(receipt.get("registered"))&&new JsonPrimitive(true).equals(receipt.get("published"))&&new JsonPrimitive(true).equals(receipt.get("result_recorded"))&&
            row.get("salesforce_case_id").equals(receipt.get("case_id"))&&receipt.has("comment_id")&&str(receipt,"comment_id").matches("00a[A-Za-z0-9]{15}")&&receipt.has("result_comment_id")&&str(receipt,"result_comment_id").matches("00a[A-Za-z0-9]{15}")){
            for(var raw:summary.getAsJsonArray("public_replies")){
                var reply=raw.getAsJsonObject();if(!reply.get("id").equals(receipt.get("request_id"))||!reply.get("body").equals(receipt.get("body")))continue;
                var proof=publicCustomerReplyProof(row,reply);if(proof==null)continue;
                Instant.parse(str(reply,"at"));visible.add(ResolutionWorkflow.json("body",str(reply,"body"),"registered_at",str(reply,"at")));result.add("confirmed_amount",proof.get("checkout_price").deepCopy());
            }
        }
        result.add("public_replies",visible);if(!visible.isEmpty())result.addProperty("status","ANSWERED");return result;
    }
    private JsonObject publicCustomerReplyProof(JsonObject row,JsonObject reply){
        if(!state.has("salesforce_reply_requests"))return null;
        for(var raw:state.getAsJsonArray("salesforce_reply_requests")){
            var request=raw.getAsJsonObject();if(!row.get("case_identity").equals(request.get("case_identity"))||!reply.get("id").equals(request.get("request_id"))||!reply.get("body").equals(request.get("body")))continue;
            var proof=request.getAsJsonObject("resolution");if(proof!=null&&new JsonPrimitive("RESOLVED").equals(proof.get("status"))&&row.get("id").equals(proof.get("inquiry_id"))&&row.get("campaign_id").equals(proof.get("campaign_id"))&&row.get("product_id").equals(proof.get("product_id"))&&proof.has("rule_version")&&proof.get("rule_version").getAsInt()>0&&proof.has("checkout_price")&&proof.get("checkout_price").getAsLong()>0)return proof;
        }return null;
    }
    synchronized JsonObject publicReply(JsonObject payload) throws Exception {
        healthy();VocIntake.fields(payload,"case_identity","id","body");
        String selected=str(payload,"case_identity"),id=str(payload,"id"),body=str(payload,"body").strip();
        VocIntake.require(UUID.fromString(selected).toString().equals(selected)&&UUID.fromString(id).toString().equals(id)&&!body.isBlank()&&body.length()<=2000,"현재 문의와 답변 식별자·2000자 이내 내용을 확인해 주세요.");
        JsonObject target=null;
        for(var raw:inquiries()){var row=raw.getAsJsonObject();if(selected.equals(str(row,"case_identity"))){target=row;break;}}
        VocIntake.require(target!=null&&matched(target),"이번 공통 이슈에 연결된 문의만 답변을 등록할 수 있습니다.");
        var actor=workflow.actor("catalog");var before=workflow.replySummary(actor,selected);
        VocIntake.require(canPublish(target,before),"현재 담당 권한과 원본의 해결 확인·답변 초안 준비 상태를 다시 확인해 주세요.");
        boolean alreadyRecorded=false;
        for(var raw:before.getAsJsonArray("public_replies")){
            var reply=raw.getAsJsonObject();if(id.equals(str(reply,"id"))&&body.equals(str(reply,"body"))){alreadyRecorded=true;break;}
        }
        VocIntake.require(alreadyRecorded||currentDraftMatches(target),"현재 할인 금액 또는 규칙이 초안 생성 당시와 다릅니다. 최신 일괄 미리보기에서 금액을 다시 확인해 주세요.");
        return recordPublicReply(actor,selected,id,body);
    }
    private JsonObject recordPublicReply(ResolutionWorkflow.Actor actor,String selected,String id,String body)throws Exception{
        var request=ResolutionWorkflow.json("case_identity",selected,"id",id,"body",body);var row=bulkRow(selected);
        if(row.has("salesforce_case_id")) {
            VocIntake.require(salesforceReplies!=null,"Salesforce 원래 문의의 답변 기록 연결이 필요합니다");
            var requestRecord=salesforceReplyRequest(row,selected,id,body);persist();
            var receipt=salesforceReplies.register(str(row,"salesforce_case_id"),id,body,requestRecord.getAsJsonObject("resolution").deepCopy());
            workflow.publicReplyFromSalesforceTimesale(actor,request,receipt);
        } else workflow.publicReply(actor,request);
        var after=workflow.replySummary(actor,selected);JsonObject confirmed=null;
        for(var raw:after.getAsJsonArray("public_replies")){var reply=raw.getAsJsonObject();if(id.equals(str(reply,"id"))&&body.equals(str(reply,"body"))){confirmed=reply;break;}}
        VocIntake.require(confirmed!=null,"원본 문의에서 등록한 답변을 확인하지 못했습니다. 같은 식별자로 등록 결과를 다시 확인해 주세요.");
        var receipt=ResolutionWorkflow.json("case_identity",selected,"id",id,"body",str(confirmed,"body"));
        receipt.addProperty("registered",true);receipt.add("public_reply_count",after.get("public_reply_count").deepCopy());
        return receipt;
    }
    private JsonObject salesforceReplyRequest(JsonObject row,String selected,String id,String body)throws Exception {
        if(!state.has("salesforce_reply_requests"))state.add("salesforce_reply_requests",new JsonArray());var requests=state.getAsJsonArray("salesforce_reply_requests");JsonObject requestRecord=null;
        for(var raw:requests){var candidate=raw.getAsJsonObject();if(id.equals(str(candidate,"request_id"))){VocIntake.require(selected.equals(str(candidate,"case_identity"))&&body.equals(str(candidate,"body")),"같은 Salesforce 답변 요청의 대상이나 본문이 달라졌습니다");requestRecord=candidate;break;}}
        if(requestRecord==null){requestRecord=ResolutionWorkflow.json("request_id",id,"case_identity",selected,"body",body);requestRecord.add("resolution",TimesaleRules.resolution(row,row.getAsJsonObject("before_quote"),quote(str(row,"product_id")),pricing()));requests.add(requestRecord);}
        return requestRecord;
    }
    private synchronized void bulkRegisterBatch(JsonArray entries)throws Exception {
        healthy();VocIntake.require(salesforceReplies!=null&&salesforceReplies.supportsBatch()&&entries.size()<=100,"승인한 Salesforce 문의 최대 100건의 묶음 연결이 필요합니다.");
        synchronized(ResolutionWorkflow.class){
            var requests=new JsonArray();var byCase=new LinkedHashMap<String,JsonObject>();
            for(var raw:entries){var entry=raw.getAsJsonObject();String identity=str(entry,"case_identity");
                if(TimesaleBulkReplies.ownReply(bulkOriginalReplies(identity),entry))continue;
                TimesaleBulkReplies.candidateMatches(bulkCandidate(identity),entry);var row=bulkRow(identity);VocIntake.require(row.has("salesforce_case_id"),"같은 Salesforce 원래 문의만 묶음 게시합니다.");
                var request=salesforceReplyRequest(row,identity,str(entry,"request_id"),str(entry,"body")).deepCopy();request.addProperty("case_id",str(row,"salesforce_case_id"));
                VocIntake.require(byCase.put(str(row,"salesforce_case_id"),entry.deepCopy())==null,"묶음 원래 문의가 중복됐습니다.");requests.add(request);
            }
            persist();if(requests.isEmpty())return;var receipts=salesforceReplies.registerBatch(requests);var seen=new HashSet<String>();
            for(var raw:receipts){var receipt=raw.getAsJsonObject();String caseId=str(receipt,"case_id");var entry=byCase.get(caseId);
                VocIntake.require(entry!=null&&seen.add(caseId)&&str(entry,"request_id").equals(str(receipt,"request_id"))&&str(entry,"body").equals(str(receipt,"body")),"묶음 영수증은 검토한 원래 문의·요청·답변과 같아야 합니다.");
            }
            for(var raw:receipts){var receipt=raw.getAsJsonObject();var entry=byCase.get(str(receipt,"case_id"));workflow.publicReplyFromSalesforceTimesale(workflow.actor("catalog"),ResolutionWorkflow.json("case_identity",str(entry,"case_identity"),"id",str(entry,"request_id"),"body",str(entry,"body")),receipt);}
        }
    }
    TimesaleBulkReplies.Host bulkHost(){
        return new TimesaleBulkReplies.Host(){
            @Override public Object monitor(){return TimesaleDemoService.this;}
            @Override public JsonObject context()throws Exception{return bulkContext();}
            @Override public JsonObject candidate(String identity)throws Exception{return bulkCandidate(identity);}
            @Override public JsonArray replies(String identity)throws Exception{return bulkOriginalReplies(identity);}
            @Override public JsonObject register(JsonObject entry)throws Exception{return bulkRegister(entry);}
            @Override public boolean batchRegistration(){return salesforceReplies!=null&&salesforceReplies.supportsBatch();}
            @Override public void registerBatch(JsonArray entries)throws Exception{bulkRegisterBatch(entries);}
        };
    }
    private JsonObject bulkRow(String identity){
        for(var raw:inquiries()){var row=raw.getAsJsonObject();if(identity.equals(str(row,"case_identity")))return row;}
        throw new IllegalArgumentException("이번 시연에 연결된 문의가 아닙니다.");
    }
    private synchronized JsonObject bulkContext()throws Exception{
        healthy();VocIntake.require(!state.get("issue").isJsonNull()&&"ACTIVE".equals(str(pricing(),"status")),"공통 이슈와 승인 규칙을 먼저 확인해 주세요.");ruleCurrent();
        var context=ResolutionWorkflow.json("issue_id",str(state.getAsJsonObject("issue"),"id"));context.add("rule_version",pricing().get("version").deepCopy());var included=new JsonArray();for(var raw:inquiries())if(selected(raw.getAsJsonObject()))included.add(raw.deepCopy());context.add("inquiries",included);return context;
    }
    private synchronized JsonArray bulkOriginalReplies(String identity)throws Exception{
        healthy();var row=bulkRow(identity);VocIntake.require(matched(row),"현재 공통 이슈에 연결된 문의가 아닙니다.");
        var summary=workflow.replySummary(workflow.actor("catalog"),identity);var binding=summary.getAsJsonObject("timesale_binding");
        VocIntake.require(originalReplyScope(row,summary)&&binding!=null&&
            row.get("id").equals(binding.get("report_id"))&&row.get("campaign_id").equals(binding.get("campaign_id"))&&row.get("product_id").equals(binding.get("product_id")),"현재 문의와 원본 고객·행사 연결이 다릅니다.");
        return summary.getAsJsonArray("public_replies").deepCopy();
    }
    private synchronized JsonObject bulkCandidate(String identity)throws Exception{
        healthy();var row=bulkRow(identity);var summary=workflow.replySummary(workflow.actor("catalog"),identity);
        VocIntake.require(canPublish(row,summary),"현재 원본의 해결·초안 준비와 답변 등록 권한을 확인해 주세요.");
        var observed=quote(str(row,"product_id"));
        VocIntake.require(observed.get("verified").getAsBoolean()&&observed.get("source_verified").getAsBoolean()&&observed.get("rule_active").getAsBoolean()&&
            observed.get("rule_version").equals(pricing().get("version")),"현재 상품의 승인된 할인 금액을 확인할 수 없습니다.");
        var result=ResolutionWorkflow.json("case_identity",identity,"product_id",str(row,"product_id"),"product_name",str(observed,"product_name"),"customer_case_url",customerCaseUrl(row,summary));
        result.add("amount",observed.get("checkout_price").deepCopy());result.add("public_replies",summary.get("public_replies").deepCopy());
        var basis=summary.deepCopy();var facts=new JsonObject();
        for(String field:List.of("product_id","product_name","original_price","expected_price","checkout_price","source_verified","rule_active","rule_version"))facts.add(field,observed.get(field).deepCopy());
        basis.add("current_quote",facts);basis.add("issue_id",state.getAsJsonObject("issue").get("id").deepCopy());
        result.addProperty("basis_fingerprint",VocInboxRunner.digest(basis));return result;
    }
    private synchronized JsonObject bulkRegister(JsonObject entry)throws Exception{
        healthy();synchronized(ResolutionWorkflow.class){
            String identity=str(entry,"case_identity");
            if(TimesaleBulkReplies.ownReply(bulkOriginalReplies(identity),entry)){
                var receipt=ResolutionWorkflow.json("case_identity",identity,"id",str(entry,"request_id"),"body",str(entry,"body"));receipt.addProperty("registered",true);return receipt;
            }
            TimesaleBulkReplies.candidateMatches(bulkCandidate(identity),entry);
            // A frozen bulk review validates current prices independently of the historical single-case draft.
            return recordPublicReply(workflow.actor("catalog"),identity,str(entry,"request_id"),str(entry,"body"));
        }
    }
    synchronized JsonObject bulkPreview(String opening,String closing)throws Exception{healthy();return bulkReplies.preview(opening,closing);}
    synchronized JsonObject bulkPublish(String id,String fingerprint)throws Exception{healthy();return bulkReplies.publish(id,fingerprint,false);}
    synchronized JsonObject bulkRetry(String id,String fingerprint)throws Exception{healthy();return bulkReplies.publish(id,fingerprint,true);}
    synchronized JsonObject start(int interval) throws Exception {
        healthy();VocIntake.require(salesforceTag==null,"Salesforce 실행에서는 승인한 원래 시스템 유입기를 사용합니다");
        VocIntake.require(interval>=100 && interval<=10000,"유입 간격은 100~10000ms 범위입니다");
        var scenario=state.getAsJsonObject("scenario");
        if(scenario.get("running").getAsBoolean() || scenario.get("delivered").getAsInt()>=reports.size())return view();
        flushRequested=false;scenario.addProperty("started",true);
        if(!scenario.has("started_at")||scenario.get("started_at").getAsString().isEmpty())scenario.addProperty("started_at",clock.instant().toString());
        scenario.addProperty("interval_ms",interval);scenario.addProperty("running",true);automationChanged();persist();
        pending=ticker.scheduleWithFixedDelay(()->{
            synchronized(this) {
                try {deliverNext();}catch(Exception failure) {
                    scenario.addProperty("running",false);scenario.addProperty("error","문의 유입이 중단됐습니다. 저장 기록을 확인해 주세요.");
                    try{persist();}catch(Exception ignored){ /* Keep held in memory; never fake a successful intake. */ }
                    if(pending!=null)pending.cancel(false);
                }
            }
        },0,interval,TimeUnit.MILLISECONDS);return view();
    }
    synchronized JsonObject pause() throws Exception {
        flushRequested=true;state.getAsJsonObject("scenario").addProperty("running",false);if(pending!=null)pending.cancel(false);automationChanged();persist();if(semantic!=null)scheduleAi();return view();
    }
    synchronized void deliverNext() throws Exception {
        var sc=state.getAsJsonObject("scenario");if(!sc.get("running").getAsBoolean())return;
        int i=sc.get("delivered").getAsInt();if(i>=reports.size()){pause();return;}
        String body=reports.get(i);String product=body.contains("니트")?"TS-KNIT":body.contains("데님")||body.contains("바지")?"TS-DENIM":i%2==0?"TS-KNIT":"TS-DENIM";
        submit(body,product,"TS-WINTER",str(state,"run_id")+":"+i);
        sc.addProperty("delivered",i+1);if(i+1==reports.size()){sc.addProperty("running",false);if(pending!=null)pending.cancel(false);}automationChanged();persist();if(semantic!=null)scheduleAi();
    }
    synchronized JsonObject submit(String body,String product,String campaignId,String submission) throws Exception {
        healthy();VocIntake.require(salesforceTag==null,"Salesforce 문의를 로컬 가상 접수로 우회할 수 없습니다");
        VocIntake.require(body!=null && !body.isBlank() && body.length()<=4000 && submission!=null && submission.length()<=150,"문의 원문과 접수 식별자 확인 필요");
        String id=UUID.nameUUIDFromBytes((str(state,"run_id")+":"+submission).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        for(var raw:inquiries()) {
            var existing=raw.getAsJsonObject();if(!str(existing,"id").equals(id))continue;
            VocIntake.require(body.equals(str(existing,"body"))&&product.equals(str(existing,"product_id"))&&campaignId.equals(str(existing,"campaign_id")),"동일 문의의 원문 또는 연결 충돌");
            return existing.deepCopy();
        }
        var row=ResolutionWorkflow.json("id",id,"body",body,"product_id",product,"campaign_id",campaignId,
            "received_at",clock.instant().toString(),"status","RECEIVED","draft","");
        var context=quote(product);
        if(!state.has("timing"))state.add("timing",new JsonObject());
        if(inquiries().isEmpty())state.getAsJsonObject("timing").addProperty("first_received_at",str(row,"received_at"));
        if(semantic!=null) {
            row.add("matched",JsonNull.INSTANCE);row.addProperty("category","AI 분류 대기");row.addProperty("cluster_key","");
            row.addProperty("status","AI_PENDING");row.add("before_quote",context);
            var binding=ResolutionWorkflow.json("engine","LIVE_LLM_PENDING","report_id",id,"campaign_id",campaignId,"product_id",product);
            binding.addProperty("pending",true);
            var original=workflow.receiveTimesale(workflow.actor("customer-verified"),id,body,binding);
            row.add("case_identity",original.get("case_identity"));inquiries().add(row);queuedAt.put(id,System.nanoTime());automationChanged();persist();scheduleAi();return row.deepCopy();
        }
        // Symptom grouping still compares the original advertisement; execution retains the approved quote.
        var detection=context.deepCopy();if(detection.has("advertised_price"))detection.add("expected_price",detection.get("advertised_price").deepCopy());
        var assessed=TimesaleDetector.assess(row,campaign(),detection);
        row.add("assessment",assessed);row.add("before_quote",context);row.addProperty("matched",assessed.get("matched").getAsBoolean());
        row.add("category",assessed.get("category"));row.add("cluster_key",assessed.get("cluster_key"));
        var customerActor=workflow.actor("customer-verified");JsonObject original;
        if(assessed.get("matched").getAsBoolean()) {
            var binding=assessed.deepCopy();binding.addProperty("report_id",id);binding.addProperty("campaign_id",campaignId);binding.addProperty("product_id",product);
            original=workflow.receiveTimesale(customerActor,id,body,binding);
            row.addProperty("status","WAITING_RULE");
        } else {
            original=workflow.submit(customerActor,ResolutionWorkflow.json("submission_id",id,"body",body));
            row.addProperty("status","LEGACY_WORKFLOW");
        }
        row.add("case_identity",original.get("case_identity"));inquiries().add(row);
        if(assessed.get("matched").getAsBoolean() && state.get("issue").isJsonNull()) {
            var issue=ResolutionWorkflow.json("id",str(campaign(),"id")+":DISCOUNT_NOT_APPLIED","title","타임세일 할인 미적용","status","MONITORING");
            issue.addProperty("count",0);issue.addProperty("threshold",THRESHOLD);issue.addProperty("window_seconds",WINDOW);
            var notification=new JsonObject();notification.addProperty("sent",false);notification.addProperty("channel","운영실 알림");notification.addProperty("at","");
            issue.add("notification",notification);issue.add("analysis",TimesaleDetector.analyze(campaign(),pricing()));
            issue.add("rule",pricing().deepCopy());state.add("issue",issue);
        }
        refreshCount();
        automationChanged();persist();return row.deepCopy();
    }
    private void refreshCount() throws Exception {
        if(state.get("issue").isJsonNull())return;
        var issue=state.getAsJsonObject("issue");int count=currentWindowCount();
        issue.addProperty("count",count);
        if(count>=THRESHOLD && !issue.getAsJsonObject("notification").get("sent").getAsBoolean()) {
            issue.addProperty("status","URGENT");var n=issue.getAsJsonObject("notification");n.addProperty("sent",true);n.addProperty("at",clock.instant().toString());
            n.addProperty("confirmed_count",count);n.addProperty("received_count",inquiries().size());
            if(!state.has("timing"))state.add("timing",new JsonObject());var timing=state.getAsJsonObject("timing");
            timing.addProperty("alert_confirmed_count",count);timing.addProperty("alert_received_count",inquiries().size());timing.add("alert_at",n.get("at").deepCopy());
            if(semantic==null)issue.add("analysis",TimesaleDetector.analyze(campaign(),pricing()));persist();notifySlack();
            if(semantic!=null)scheduleAnalysis();
        }
    }
    private int currentWindowCount(){
        Instant now=clock.instant(),cutoff=now.minusSeconds(WINDOW);int count=0;
        for(var raw:inquiries()){var row=raw.getAsJsonObject();Instant at=Instant.parse(str(row,"received_at"));
            if(matched(row)&&!at.isBefore(cutoff)&&!at.isAfter(now))count++;}
        return count;
    }
    private void approvalGate(int expected)throws Exception {
        healthy();VocIntake.require(!"ACTIVE".equals(str(pricing(),"status")),"이미 승인된 규칙입니다. 재요청으로 새 버전을 만들지 않습니다.");
        VocIntake.require(expected==pricing().get("version").getAsInt(),"규칙 버전이 바뀌었습니다. 최신 규칙을 확인해 주세요.");
        VocIntake.require(!state.get("issue").isJsonNull(),"먼저 공통 이슈를 확인해 주세요");var issue=state.getAsJsonObject("issue");
        VocIntake.require(issue.getAsJsonObject("notification").get("sent").getAsBoolean(),"긴급 기준 도달 후 대응 규칙을 확정해 주세요");
        if(semantic!=null)VocIntake.require(issue.has("analysis")&&"READY".equals(str(issue.getAsJsonObject("analysis"),"state")),"AI의 근거 분석과 제안이 준비된 뒤 승인해 주세요");
    }
    private JsonObject sourceProposal(){
        var analysis=state.getAsJsonObject("issue").getAsJsonObject("analysis");
        if(semantic!=null){
            var proposal=analysis.getAsJsonObject("proposed_rule");VocIntake.require(proposal!=null&&campaign().get("id").equals(proposal.get("campaign_id"))&&campaign().get("discount_percent").equals(proposal.get("discount_percent")),"AI 원제안과 원래 행사 조건이 다릅니다.");
            var expected=new HashSet<String>();for(var raw:campaign().getAsJsonArray("products"))expected.add(str(raw.getAsJsonObject(),"id"));var ids=new HashSet<String>();for(var raw:proposal.getAsJsonArray("product_ids"))VocIntake.require(ids.add(raw.getAsString()),"AI 원제안에 중복 상품이 있습니다.");VocIntake.require(!ids.isEmpty()&&expected.containsAll(ids),"AI 원제안의 상품 범위를 확인해 주세요.");
            for(String field:List.of("starts_at","ends_at"))if(proposal.has(field))VocIntake.require(proposal.get(field).equals(campaign().get(field)),"AI 원제안의 원래 기간이 다릅니다.");return proposal.deepCopy();
        }
        var proposal=ResolutionWorkflow.json("campaign_id",str(campaign(),"id"),"starts_at",str(campaign(),"starts_at"),"ends_at",str(campaign(),"ends_at"));proposal.add("discount_percent",campaign().get("discount_percent").deepCopy());var ids=new JsonArray();for(var raw:campaign().getAsJsonArray("products"))ids.add(raw.getAsJsonObject().get("id").deepCopy());proposal.add("product_ids",ids);return proposal;
    }
    private String approvalBasis(){
        var basis=new JsonObject();basis.add("campaign",campaign().deepCopy());basis.add("pricing",pricing().deepCopy());basis.add("issue_id",state.getAsJsonObject("issue").get("id").deepCopy());basis.add("analysis",state.getAsJsonObject("issue").get("analysis").deepCopy());return VocInboxRunner.digest(basis);
    }
    private static int reviewVersion(JsonObject request){
        var value=request.get("expected_version");VocIntake.require(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isNumber(),"규칙 버전은 정수여야 합니다.");try{return value.getAsBigDecimal().intValueExact();}catch(ArithmeticException invalid){throw new IllegalArgumentException("규칙 버전은 정수여야 합니다.");}
    }
    private static String reviewFingerprint(JsonObject review){var value=review.deepCopy();value.remove("fingerprint");return VocInboxRunner.digest(value);}
    synchronized JsonObject rulePreview(JsonObject request)throws Exception {
        VocIntake.require(Set.of("expected_version","mode","rule","reason").containsAll(request.keySet())&&request.has("expected_version")&&request.has("mode"),"규칙 검토 항목을 확인해 주세요.");int expected=reviewVersion(request);approvalGate(expected);String mode=str(request,"mode");VocIntake.require(Set.of("AI","EDITED").contains(mode),"AI 원안 또는 담당자 수정안을 선택해 주세요.");
        var stored=TimesaleStateStore.read(file);VocIntake.require(stored.get("campaign").equals(campaign())&&stored.get("pricing").equals(pricing())&&stored.getAsJsonObject("issue").get("analysis").equals(state.getAsJsonObject("issue").get("analysis")),"저장된 원제안·상품 가격이 바뀌었습니다. 현재 원본을 확인해 주세요.");
        var proposal=sourceProposal();String reason=request.has("reason")?str(request,"reason").strip():"";VocIntake.require(reason.length()<=500&&(!mode.equals("EDITED")||!reason.isBlank()),"수정 사유는 1~500자로 입력해 주세요.");
        JsonObject requested;
        if(mode.equals("AI")){VocIntake.require(!request.has("rule"),"AI 원안은 조건을 바꾸지 않습니다.");requested=new JsonObject();requested.add("discount_percent",proposal.get("discount_percent").deepCopy());requested.add("product_ids",proposal.get("product_ids").deepCopy());requested.add("ends_at",proposal.has("ends_at")?proposal.get("ends_at").deepCopy():campaign().get("ends_at").deepCopy());}
        else {VocIntake.require(request.has("rule")&&request.get("rule").isJsonObject(),"수정한 할인 조건이 필요합니다.");requested=request.getAsJsonObject("rule").deepCopy();}
        var rule=TimesaleRules.reviewRule(campaign(),pricing(),expected,requested,clock.instant());var review=ResolutionWorkflow.json("mode",mode,"issue_id",str(state.getAsJsonObject("issue"),"id"),"campaign_id",str(campaign(),"id"),"reason",reason,"reviewed_at",clock.instant().toString(),"basis_fingerprint",approvalBasis());review.addProperty("expected_version",expected);review.add("source_proposal",proposal);review.add("rule",rule);review.add("prices",TimesaleRules.reviewPrices(campaign(),rule));review.addProperty("fingerprint",reviewFingerprint(review));state.add("rule_review",review);persist();return view();
    }
    synchronized JsonObject approve(int expected)throws Exception {var request=ResolutionWorkflow.json("mode","AI");request.addProperty("expected_version",expected);rulePreview(request);return approve(expected,str(state.getAsJsonObject("rule_review"),"fingerprint"));}
    synchronized JsonObject approve(int expected,String fingerprint)throws Exception {
        approvalGate(expected);VocIntake.require(state.has("rule_review"),"최종 조건을 먼저 검토해 주세요.");var review=state.getAsJsonObject("rule_review");
        VocIntake.require(review.get("expected_version").getAsInt()==expected&&fingerprint.equals(str(review,"fingerprint"))&&fingerprint.equals(reviewFingerprint(review))&&approvalBasis().equals(str(review,"basis_fingerprint"))&&sourceProposal().equals(review.get("source_proposal")),"검토한 원안·가격·버전 또는 조건이 달라졌습니다. 미리보기를 다시 확인해 주세요.");
        var saved=TimesaleStateStore.read(file);VocIntake.require(saved.get("campaign").equals(campaign())&&saved.get("pricing").equals(pricing())&&saved.getAsJsonObject("issue").get("analysis").equals(state.getAsJsonObject("issue").get("analysis"))&&saved.get("rule_review").equals(review),"저장된 원제안·가격·검토 기록이 바뀌었습니다. 승인을 보류합니다.");
        var approved=TimesaleRules.approveReviewed(campaign(),pricing(),MANAGER,expected,review.getAsJsonObject("rule"),clock.instant());var history=approved.deepCopy();history.add("source_proposal",review.get("source_proposal").deepCopy());history.add("source_analysis",state.getAsJsonObject("issue").get("analysis").deepCopy());history.add("reason",review.get("reason").deepCopy());history.add("mode",review.get("mode").deepCopy());history.addProperty("review_fingerprint",fingerprint);history.add("reviewed_conditions",review.get("rule").deepCopy());var finalRule=review.getAsJsonObject("rule").deepCopy();finalRule.add("starts_at",approved.get("effective_at").deepCopy());history.add("final_conditions",finalRule);var changes=new JsonObject();for(String field:List.of("discount_percent","product_ids","ends_at")){JsonElement before=review.getAsJsonObject("source_proposal").get(field);if(before==null&&field.equals("ends_at"))before=campaign().get("ends_at");if(!Objects.equals(before,finalRule.get(field))){var change=new JsonObject();change.add("from",before==null?JsonNull.INSTANCE:before.deepCopy());change.add("to",finalRule.get(field).deepCopy());changes.add(field,change);}}history.add("changes",changes);
        state.getAsJsonArray("rule_history").add(history);state.add("pricing",approved);state.addProperty("approved_review_fingerprint",fingerprint);var issue=state.getAsJsonObject("issue");issue.add("rule",approved.deepCopy());issue.addProperty("status","APPROVED");beginAutomation();return view();
    }
    private boolean selected(JsonObject row){return matched(row)&&"ACTIVE".equals(str(pricing(),"status"))&&pricing().getAsJsonArray("eligible_products").contains(row.get("product_id"));}
    private void ruleCurrent(){Instant now=clock.instant();VocIntake.require("ACTIVE".equals(str(pricing(),"status"))&&!now.isBefore(Instant.parse(str(pricing(),"effective_at")))&&now.isBefore(Instant.parse(pricing().has("ends_at")?str(pricing(),"ends_at"):str(campaign(),"ends_at")))&&now.isBefore(Instant.parse(str(campaign(),"ends_at"))),"승인 규칙의 유효기간이 끝났습니다. 새 게시와 처리를 보류합니다.");}
    private void resolve(JsonObject row) throws Exception {
        ruleCurrent();VocIntake.require(selected(row),"승인된 대상 상품만 처리합니다.");if("RESOLVED".equals(str(row,"status")))return;
        var fresh=quote(str(row,"product_id"));var proof=TimesaleRules.resolution(row,row.getAsJsonObject("before_quote"),fresh,pricing());
        ruleCurrent();workflow.recordTimesaleResolution(workflow.actor("catalog"),str(row,"case_identity"),proof);
        row.add("resolution",proof);row.add("draft",proof.get("draft"));row.add("rule_version",proof.get("rule_version"));
        row.addProperty("status","RESOLVED");row.addProperty("customer_sent",false);row.add("after_quote",fresh);
    }
    synchronized JsonObject apply() throws Exception {
        healthy();
        VocIntake.require("ACTIVE".equals(str(pricing(),"status")),"담당자 승인 전에는 할인 규칙을 실행할 수 없습니다");
        String mode=str(automation(),"state");
        if(!Set.of("FAILED","INTERRUPTED").contains(mode))return view();
        VocIntake.require(!automationScheduled,"실패한 실행기의 종료를 확인한 뒤 다시 요청해 주세요.");
        beginAutomation();return view();
    }
    synchronized JsonObject followup() throws Exception {
        return submit("라이브 특가로 들어왔는데 마지막 화면에 할인이 안 들어가는 것 같아요.","TS-KNIT","TS-WINTER",UUID.randomUUID().toString());
    }
    synchronized JsonObject revise(int expected,int discount) throws Exception {
        healthy();VocIntake.require(!automationScheduled,"현재 자동 처리가 끝난 뒤 규칙을 변경해 주세요.");
        VocIntake.require(legacyRevisionAllowed(),"이 수정 규칙은 승인 전 검토 흐름으로 관리합니다. 기존 규칙 변경으로 대상과 기간을 바꿀 수 없습니다.");
        var revised=TimesaleRules.revise(campaign(),pricing(),MANAGER,expected,discount,clock.instant());
        state.add("pricing",revised);state.getAsJsonArray("rule_history").add(revised.deepCopy());
        state.getAsJsonObject("issue").add("rule",revised.deepCopy());
        beginAutomation();return view();
    }
    private boolean legacyRevisionAllowed(){
        var history=state.getAsJsonArray("rule_history");if(!history.isEmpty()){var latest=history.get(history.size()-1).getAsJsonObject();if(new JsonPrimitive("EDITED").equals(latest.get("mode")))return false;}
        var all=new HashSet<String>();for(var raw:campaign().getAsJsonArray("products"))all.add(str(raw.getAsJsonObject(),"id"));var chosen=new HashSet<String>();for(var raw:pricing().getAsJsonArray("eligible_products"))chosen.add(raw.getAsString());return "ACTIVE".equals(str(pricing(),"status"))&&all.equals(chosen);
    }
    private static JsonObject initialAutomation(){
        var a=ResolutionWorkflow.json("state","IDLE","started_at","","completed_at","","last_error","");
        for(String key:List.of("rule_version","confirmed_count","eligible_count","excluded_count","resolved_count","draft_count","pending_ai_count","verified_rule_version"))a.addProperty(key,0);
        return a;
    }
    private JsonObject automation(){return state.getAsJsonObject("automation");}
    private static boolean unfinishedAutomation(String mode){return Set.of("APPLYING","VERIFYING","PREPARING_DRAFTS","WAITING_AI").contains(mode);}
    private void automationEvent(String mode,String detail){
        if(!state.has("automation_history"))state.add("automation_history",new JsonArray());
        var event=ResolutionWorkflow.json("at",clock.instant().toString(),"state",mode,"detail",detail);
        event.add("rule_version",automation().get("rule_version").deepCopy());state.getAsJsonArray("automation_history").add(event);
    }
    private void updateAutomationCounts(){
        if(!state.has("automation"))return;int confirmed=0,eligible=0,resolved=0,drafts=0;
        for(var raw:inquiries()){
            var row=raw.getAsJsonObject();if(!matched(row))continue;confirmed++;if(!selected(row))continue;eligible++;
            boolean proof="RESOLVED".equals(str(row,"status"))&&row.has("resolution")&&"RESOLVED".equals(str(row.getAsJsonObject("resolution"),"status"));
            if(proof)resolved++;if(proof&&row.has("draft")&&!row.get("draft").getAsString().isBlank())drafts++;
        }
        var a=automation();a.addProperty("confirmed_count",confirmed);a.addProperty("eligible_count",eligible);a.addProperty("excluded_count","ACTIVE".equals(str(pricing(),"status"))?confirmed-eligible:0);a.addProperty("resolved_count",resolved);a.addProperty("draft_count",drafts);a.addProperty("pending_ai_count",semantic==null?0:pendingCount());
    }
    private boolean completionReady(){
        var scenario=state.getAsJsonObject("scenario");
        boolean started=scenario.has("started")&&scenario.get("started").getAsBoolean()||scenario.get("delivered").getAsInt()>0;
        if(scenario.get("running").getAsBoolean()||started&&scenario.get("delivered").getAsInt()<scenario.get("total").getAsInt())return false;
        if(semantic!=null&&(pendingCount()>0||activeClassifiers()>0||analysisScheduled||flag("classification_failed")||flag("analysis_failed")))return false;
        var a=automation();return a.get("eligible_count").getAsInt()==a.get("resolved_count").getAsInt()&&a.get("eligible_count").getAsInt()==a.get("draft_count").getAsInt();
    }
    private boolean automaticAuthority(){
        if(!state.has("automation")||!"ACTIVE".equals(str(pricing(),"status")))return false;
        String mode=str(automation(),"state");
        return !Set.of("IDLE","FAILED","INTERRUPTED").contains(mode)&&automation().get("rule_version").equals(pricing().get("version"));
    }
    private JsonObject unresolvedMatch(){
        for(var raw:inquiries()){var row=raw.getAsJsonObject();if(selected(row)&&!"RESOLVED".equals(str(row,"status")))return row;}return null;
    }
    private void beginAutomation()throws Exception {
        var previous=automation();var next=initialAutomation();
        next.addProperty("state","APPLYING");next.add("rule_version",pricing().get("version").deepCopy());next.addProperty("started_at",clock.instant().toString());
        state.add("automation",next);updateAutomationCounts();
        automationEvent("APPLYING",Set.of("FAILED","INTERRUPTED").contains(str(previous,"state"))?"담당자가 실패·중단 실행의 재확인을 요청했습니다.":"승인된 규칙의 자동 실행 의도를 저장했습니다.");
        persist();queueAutomation();
    }
    private void queueAutomation()throws Exception {
        if(automationScheduled||closed||storageFailed||!automaticAuthority())return;
        final int version=automation().get("rule_version").getAsInt();automationScheduled=true;
        automationWorker.execute(()->runAutomation(version));
    }
    private void automationChanged()throws Exception {
        updateAutomationCounts();if(!automaticAuthority()||storageFailed||closed||automationScheduled)return;
        var a=automation();
        if(unresolvedMatch()!=null||a.get("verified_rule_version").getAsInt()!=a.get("rule_version").getAsInt()){
            if(!"APPLYING".equals(str(a,"state")))a.addProperty("state","PREPARING_DRAFTS");
            a.addProperty("completed_at","");persist();queueAutomation();return;
        }
        if(completionReady()){
            String finalState=a.get("excluded_count").getAsInt()>0?"PARTIAL":"COMPLETED";
            if(!finalState.equals(str(a,"state"))){
                a.addProperty("state",finalState);a.addProperty("completed_at",clock.instant().toString());a.addProperty("last_error","");
                state.getAsJsonObject("issue").addProperty("status",finalState.equals("PARTIAL")?"PARTIAL":"RESOLVED");automationEvent(finalState,finalState.equals("PARTIAL")?"승인된 대상 문의만 처리했습니다. 제외한 문의는 미해결로 남아 있습니다.":"관련 문의의 해결 확인과 답변 초안 준비를 모두 마쳤습니다.");
            }
        }else{
            a.addProperty("state","WAITING_AI");a.addProperty("completed_at","");
            state.getAsJsonObject("issue").addProperty("status","APPROVED");
        }
    }
    private void verifyAutomationQuotes(int version)throws Exception {
        ruleCurrent();for(var raw:campaign().getAsJsonArray("products")){
            if(!pricing().getAsJsonArray("eligible_products").contains(raw.getAsJsonObject().get("id")))continue;
            var checked=quote(str(raw.getAsJsonObject(),"id"));
            VocIntake.require(checked.get("verified").getAsBoolean()&&checked.get("source_verified").getAsBoolean()&&checked.get("rule_active").getAsBoolean()&&checked.get("rule_version").getAsInt()==version,
                "승인 규칙과 현재 결제 원본의 금액·버전이 일치하지 않아 해결 확인을 보류합니다.");
        }
    }
    private void runAutomation(int version){
        try{
            synchronized(this){
                if(closed||storageFailed||!automaticAuthority()||automation().get("rule_version").getAsInt()!=version)return;
                ruleCurrent();if("APPLYING".equals(str(automation(),"state"))){
                    // Recovery first observes the prior outcome; an already-applied source is never written again.
                    var observed=VocInboxRunner.read(checkoutFile);
                    if(!observed.equals(pricing()))writeCheckout(pricing().deepCopy());
                }
                automation().addProperty("state","VERIFYING");automationEvent("VERIFYING","적용 요청과 별도로 결제 원본을 다시 조회합니다.");persist();
            }
            synchronized(this){
                if(closed||storageFailed)return;verifyAutomationQuotes(version);
                automation().addProperty("verified_rule_version",version);automation().addProperty("state","PREPARING_DRAFTS");
                automationEvent("PREPARING_DRAFTS","현재 금액 확인 후 고객별 처리 기록과 초안을 준비합니다.");persist();
            }
            while(true){
                synchronized(this){
                    if(closed||storageFailed||!automaticAuthority()||automation().get("rule_version").getAsInt()!=version)return;
                    var next=unresolvedMatch();if(next==null){updateAutomationCounts();break;}
                    resolve(next);updateAutomationCounts();persist();
                }
                Thread.yield();
            }
        }catch(Exception failure){synchronized(this){if(!closed){
            automation().addProperty("state","FAILED");automation().addProperty("completed_at","");
            automation().addProperty("last_error","자동 적용 또는 결과 확인을 완료하지 못했습니다. 원본과 기록을 확인한 뒤 재확인해 주세요.");
            updateAutomationCounts();automationEvent("FAILED",failure.getClass().getSimpleName());
            try{persist();}catch(Exception ignored){storageFailed=true;}
        }}}
        finally{synchronized(this){automationScheduled=false;if(!closed&&!storageFailed){
            try{automationChanged();persist();}catch(Exception failure){automation().addProperty("state","FAILED");automation().addProperty("completed_at","");automation().addProperty("last_error","자동 실행 결과의 기록 확인을 보류합니다.");}
        }}}
    }
    private static boolean matched(JsonObject row){return new JsonPrimitive(true).equals(row.get("matched"));}
    private int pendingCount(){int n=0;for(var raw:inquiries())if(raw.getAsJsonObject().get("matched").isJsonNull())n++;return n;}
    private int classifiedCount(){return inquiries().size()-pendingCount();}
    private JsonArray cleanReports(JsonArray rows){
        var out=new JsonArray();for(var raw:rows){var row=raw.getAsJsonObject();var clean=new JsonObject();
            for(String f:List.of("id","body","product_id","campaign_id","received_at"))clean.add(f,row.get(f).deepCopy());
            if(row.has("before_quote")){
                var source=row.getAsJsonObject("before_quote");var observation=new JsonObject();
                for(String f:List.of("campaign_id","product_id","expected_price","checkout_price","quoted_at","source_verified")){
                    VocIntake.require(source.has(f)&&!source.get(f).isJsonNull(),"분류에 전달할 결제 가격 관측이 부족합니다");
                    observation.add(f,source.get(f).deepCopy());
                }
                clean.add("checkout_observation",observation);
            }
            out.add(clean);}return out;
    }
    private static String assignmentGroupKey(JsonObject assignment){
        var key=assignment.get("group_key");
        VocIntake.require(key!=null&&key.isJsonPrimitive()&&key.getAsJsonPrimitive().isString(),"AI 분류의 그룹 키 형식을 확인해 주세요");
        return key.getAsString(); // Empty is a validated unmatched decision, not a malformed declared group.
    }
    private boolean flag(String key){return state.getAsJsonObject("ai").has(key)&&state.getAsJsonObject("ai").get(key).getAsBoolean();}
    private int activeClassifiers(){int n=0;for(boolean busy:laneBusy)if(busy)n++;return n;}
    private boolean discovered(){return !state.get("issue").isJsonNull();}
    private boolean analysisNeeded(){
        if(!discovered())return false;var issue=state.getAsJsonObject("issue");
        return issue.getAsJsonObject("notification").get("sent").getAsBoolean() &&
            !"READY".equals(str(issue.getAsJsonObject("analysis"),"state"));
    }
    private void updateAiSummary(){
        if(semantic==null)return;var ai=state.getAsJsonObject("ai");
        ai.addProperty("pending",pendingCount());ai.addProperty("classified",classifiedCount());
        ai.addProperty("active_classifiers",activeClassifiers());ai.addProperty("classification_workers",classifiers.size());
        ai.addProperty("batch_profile",batchProfile);ai.addProperty("discovery_size",discoverySize);ai.addProperty("batch_size",batchSize);
        ai.addProperty("wire_format",classifiers.stream().anyMatch(TimesaleAi::compactWire)?"COMPACT_TUPLE_V1":"CANONICAL_JSON");
        ai.addProperty("analysis_running",analysisScheduled);
        String summary=storageFailed||flag("classification_failed")||flag("analysis_failed")?"FAILED":
            analysisScheduled?"ANALYZING":activeClassifiers()>0?"CLASSIFYING":pendingCount()>0?"WAITING":"READY";
        ai.addProperty("state",summary);
    }
    private boolean reserveCall(String kind)throws Exception {
        var ai=state.getAsJsonObject("ai");
        if(ai.get("classification_calls").getAsInt()+ai.get("analysis_calls").getAsInt()>=40){
            ai.addProperty(kind.equals("analysis_calls")?"analysis_failed":"classification_failed",true);
            ai.addProperty("last_error","허용된 AI 호출 횟수에 도달했습니다. 자동 재호출하지 않습니다.");
            if(kind.equals("analysis_calls")&&discovered())state.getAsJsonObject("issue").getAsJsonObject("analysis").addProperty("state","FAILED");
            updateAiSummary();persist();return false;
        }
        ai.addProperty(kind,ai.get(kind).getAsInt()+1);return true;
    }
    private JsonArray waitingRows(){
        var result=new JsonArray();for(var raw:inquiries())if("AI_PENDING".equals(str(raw.getAsJsonObject(),"status")))result.add(raw.getAsJsonObject());return result;
    }
    private void scheduleAi()throws Exception {
        if(semantic==null||closed||storageFailed)return;
        scheduleAnalysis();
        if(flag("classification_failed"))return;
        for(int lane=0;lane<classifiers.size();lane++){
            if(laneBusy[lane])continue;
            boolean discovery=!discovered();if(discovery&&activeClassifiers()>0)return;
            var waiting=waitingRows();if(waiting.isEmpty())return;
            int limit=discovery?discoverySize:batchSize;
            String first=str(waiting.get(0).getAsJsonObject(),"id");long since=queuedAt.computeIfAbsent(first,key->System.nanoTime());
            var scenario=state.getAsJsonObject("scenario");boolean finished=scenario.get("delivered").getAsInt()>=expectedTotal();
            boolean receiving=scenario.get("running").getAsBoolean();long age=System.nanoTime()-since;
            if(waiting.size()<limit&&!flushRequested&&!finished){
                if(discovery){if(receiving||age<FLUSH_NANOS)return;}
                else if(receiving){if(batchProfile.equals("fast")||waiting.size()<discoverySize||age<TimeUnit.SECONDS.toNanos(1))return;}
                else if(age<FLUSH_NANOS)return;
            }
            if(!reserveCall("classification_calls"))return;
            var batch=new JsonArray();
            for(int i=0;i<Math.min(limit,waiting.size());i++){
                var row=waiting.get(i).getAsJsonObject();row.addProperty("status","AI_CLASSIFYING");batch.add(row.deepCopy());
            }
            final int selected=lane;laneBusy[lane]=true;updateAiSummary();persist();
            JsonObject campaignSnapshot=campaign().deepCopy();JsonArray known=state.getAsJsonArray("groups").deepCopy();
            aiWorker.execute(()->runClassification(selected,batch,campaignSnapshot,known));
            if(discovery)return;
        }
    }
    private void scheduleAnalysis()throws Exception {
        if(semantic==null||closed||storageFailed||analysisScheduled||flag("analysis_failed")||!analysisNeeded())return;
        if(!reserveCall("analysis_calls"))return;
        var batch=new JsonArray();for(var raw:inquiries())if(matched(raw.getAsJsonObject()))batch.add(raw.getAsJsonObject().deepCopy());
        JsonObject campaignSnapshot=campaign().deepCopy(),source=VocInboxRunner.read(checkoutFile);var quotes=new JsonArray();
        for(var raw:campaign().getAsJsonArray("products"))quotes.add(quote(str(raw.getAsJsonObject(),"id")));
        analysisScheduled=true;state.getAsJsonObject("issue").getAsJsonObject("analysis").addProperty("state","PENDING");updateAiSummary();persist();
        analysisWorker.execute(()->runAnalysis(batch,campaignSnapshot,source,quotes));
    }
    private void runClassification(int lane,JsonArray batch,JsonObject campaignSnapshot,JsonArray known){
        try{
            // Each lane has its own model connection. No service lock is held during model execution.
            JsonObject result=classifiers.get(lane).classify(cleanReports(batch),campaignSnapshot,known);
            synchronized(this){if(closed||storageFailed)return;healthy();
                VocIntake.require(campaignSnapshot.get("id").equals(campaign().get("id")),"분류 도중 행사가 변경됐습니다");
                applyAiClassification(result);
            }
        }catch(Exception failure){synchronized(this){if(!closed)failClassifier(batch,failure);}}
        finally{synchronized(this){laneBusy[lane]=false;if(!closed){updateAiSummary();try{automationChanged();persist();notifySlack();scheduleAi();}catch(Exception failure){recordFailure(failure,"AI 분류 결과의 저장을 확인하지 못했습니다.");}}}}
    }
    private void runAnalysis(JsonArray batch,JsonObject campaignSnapshot,JsonObject source,JsonArray quotes){
        try{
            JsonObject result=analyst.analyze(cleanReports(batch),campaignSnapshot,source,quotes);
            synchronized(this){if(closed||storageFailed)return;healthy();
                VocIntake.require(campaignSnapshot.equals(campaign())&&source.equals(VocInboxRunner.read(checkoutFile)),"AI 분석 도중 행사 조건 또는 할인 원본이 바뀌었습니다");
                result.addProperty("state","READY");result.addProperty("observed_at",clock.instant().toString());result.addProperty("report_count",batch.size());
                state.getAsJsonObject("issue").add("analysis",result);
            }
        }catch(Exception failure){synchronized(this){if(!closed){
            state.getAsJsonObject("ai").addProperty("analysis_failed",true);
            if(discovered())state.getAsJsonObject("issue").getAsJsonObject("analysis").addProperty("state","FAILED");
            recordFailure(failure,"AI 원인 분석이 완료되지 않았습니다. 승인하지 않고 보류합니다.");
        }}}
        finally{synchronized(this){analysisScheduled=false;if(!closed){updateAiSummary();try{automationChanged();persist();notifySlack();scheduleAi();}catch(Exception failure){recordFailure(failure,"AI 분석 결과의 저장을 확인하지 못했습니다.");}}}}
    }
    private void failClassifier(JsonArray batch,Exception failure){
        for(var raw:batch){String id=str(raw.getAsJsonObject(),"id");for(var actual:inquiries()){
            var row=actual.getAsJsonObject();if(id.equals(str(row,"id"))&&"AI_CLASSIFYING".equals(str(row,"status"))){
                row.addProperty("status","AI_HELD");row.add("matched",JsonNull.INSTANCE);queuedAt.remove(id);
            }
        }}
        state.getAsJsonObject("ai").addProperty("classification_failed",true);
        recordFailure(failure,"해당 AI 분류 묶음을 보류했습니다. 다른 연결의 확인 결과는 보존하며 코드로 대신 분류하지 않습니다.");
    }
    private void recordFailure(Exception failure,String reason){
        if(closed)return;var ai=state.getAsJsonObject("ai");ai.addProperty("last_error",reason);updateAiSummary();
        try{String message=Objects.toString(failure.getMessage(),"AI 응답 확인 실패");
            WorkLifecycle.persist(aiFailureFile,ResolutionWorkflow.json("type",failure.getClass().getSimpleName(),"message",message.substring(0,Math.min(message.length(),2000)),"at",clock.instant().toString()));
        }catch(Exception ignored){ /* Diagnostic storage does not authorize a replacement decision. */ }
        try{persist();}catch(Exception ignored){storageFailed=true;}
    }
    private void applyAiClassification(JsonObject result)throws Exception {
        for(var raw:result.getAsJsonArray("groups")) {
            var group=raw.getAsJsonObject();boolean exists=false;
            for(var prior:state.getAsJsonArray("groups"))if(str(prior.getAsJsonObject(),"group_key").equals(str(group,"group_key"))){
                VocIntake.require(prior.equals(group),"동시 AI 응답이 같은 그룹 이름에 서로 다른 의미를 제안했습니다");exists=true;break;
            }
            if(!exists)state.getAsJsonArray("groups").add(group.deepCopy());
        }
        // Pick the first model-discovered common problem, never a predetermined discount label or key.
        if(state.get("issue").isJsonNull()) {
            var counts=new LinkedHashMap<String,Integer>();
            for(var raw:result.getAsJsonArray("assignments")){String key=assignmentGroupKey(raw.getAsJsonObject());if(!key.isEmpty())counts.merge(key,1,Integer::sum);}
            String key=counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
            if(!key.isEmpty()) {
                JsonObject group=null;for(var raw:state.getAsJsonArray("groups"))if(key.equals(str(raw.getAsJsonObject(),"group_key")))group=raw.getAsJsonObject();
                VocIntake.require(group!=null,"AI가 제안한 공통 이슈를 확인할 수 없습니다");
                var issue=ResolutionWorkflow.json("id",str(campaign(),"id")+":"+key,"group_key",key,"title",str(group,"title"),"summary",str(group,"summary"),"status","MONITORING");
                issue.addProperty("count",0);issue.addProperty("threshold",THRESHOLD);issue.addProperty("window_seconds",WINDOW);
                var notification=new JsonObject();notification.addProperty("sent",false);notification.addProperty("at","");notification.addProperty("channel","운영실 알림");issue.add("notification",notification);
                var analysis=ResolutionWorkflow.json("state","PENDING","recommendation","실제 AI가 원본을 조사한 뒤 대응안을 제안합니다.");analysis.add("facts",new JsonArray());analysis.add("hypotheses",new JsonArray());
                issue.add("analysis",analysis);issue.add("rule",pricing().deepCopy());state.add("issue",issue);
            }
        }
        for(var raw:result.getAsJsonArray("assignments")) {
            var assignment=raw.getAsJsonObject();JsonObject row=null;
            for(var r:inquiries())if(str(r.getAsJsonObject(),"id").equals(str(assignment,"id")))row=r.getAsJsonObject();
            VocIntake.require(row!=null && "AI_CLASSIFYING".equals(str(row,"status")),"AI 응답의 현재 문의 연결을 확인해 주세요");
            String groupKey=assignmentGroupKey(assignment);boolean related=!state.get("issue").isJsonNull()&&groupKey.equals(str(state.getAsJsonObject("issue"),"group_key"));
            if(related)VocIntake.require(str(row,"campaign_id").equals(str(campaign(),"id")),"다른 행사를 공통 이슈로 합칠 수 없습니다");
            row.addProperty("matched",related);row.addProperty("cluster_key",groupKey);row.addProperty("group_key",groupKey);
            row.add("category",assignment.get("category").deepCopy());row.add("ai_reason",assignment.get("reason").deepCopy());row.add("ai_quote",assignment.get("quote").deepCopy());
            var finding=assignment.deepCopy();finding.addProperty("engine","LIVE_LLM");finding.addProperty("report_id",str(row,"id"));finding.addProperty("campaign_id",str(row,"campaign_id"));finding.addProperty("product_id",str(row,"product_id"));finding.addProperty("matched",related);
            finding.add("request_fingerprint",result.get("request_fingerprint"));if(result.has("wire_trace"))finding.add("wire_trace",result.get("wire_trace").deepCopy());row.add("assessment",finding);
            workflow.classifyTimesale(workflow.actor("catalog"),str(row,"case_identity"),finding);
            row.addProperty("status",related?"WAITING_RULE":groupKey.isEmpty()?"LEGACY_WORKFLOW":"OTHER_ISSUE");
            queuedAt.remove(str(row,"id"));
            refreshCount(); // The twentieth confirmed assignment emits its alert before analysis or the rest of this batch.
            // Model decisions are durable independently; execution failures cannot become classification failures.
        }
        persist();automationChanged();persist();
    }
    synchronized JsonObject retryAi()throws Exception {
        healthy();VocIntake.require(semantic!=null&&(flag("classification_failed")||flag("analysis_failed")),"다시 확인할 AI 보류가 없습니다");
        for(var raw:inquiries()){var row=raw.getAsJsonObject();if("AI_HELD".equals(str(row,"status"))){row.addProperty("status","AI_PENDING");row.add("matched",JsonNull.INSTANCE);queuedAt.put(str(row,"id"),System.nanoTime());}}
        var ai=state.getAsJsonObject("ai");ai.addProperty("classification_failed",false);ai.addProperty("analysis_failed",false);ai.addProperty("last_error","");
        updateAiSummary();persist();scheduleAi();return view();
    }

    void awaitStopped()throws InterruptedException{awaitStopped(WorkerStop.TIMEOUT_MILLIS);}
    void awaitStopped(long timeoutMillis)throws InterruptedException{
        WorkerStop.unlocked(this);TimesaleSlackNotifications notifications;synchronized(this){if(!closed)throw new IllegalStateException("행사 종료 요청을 먼저 수행해 주세요.");notifications=slackNotifications;}
        WorkerStop.await("행사 처리",this,timeoutMillis,ticker,aiWorker,analysisWorker,automationWorker);
        bulkReplies.awaitStopped(timeoutMillis);if(notifications!=null)notifications.awaitStopped(timeoutMillis);
    }
    @Override public synchronized void close(){
        if(closed)return;bulkReplies.close();if(slackNotifications!=null)slackNotifications.close();closed=true;if(pending!=null)pending.cancel(false);
        state.getAsJsonObject("scenario").addProperty("running",false);
        if(state.has("automation")&&unfinishedAutomation(str(automation(),"state"))){
            automation().addProperty("state","INTERRUPTED");automation().addProperty("completed_at","");automation().addProperty("last_error","종료 전 자동 실행의 완료를 확인하지 못했습니다. 다시 실행하려면 명시적 재확인이 필요합니다.");
            automationEvent("INTERRUPTED","실행 종료로 미완료 작업 보류");
        }
        if(semantic!=null){
            for(var raw:inquiries()){var row=raw.getAsJsonObject();if("AI_CLASSIFYING".equals(str(row,"status"))){row.addProperty("status","AI_HELD");row.add("matched",JsonNull.INSTANCE);}}
            if(analysisScheduled&&discovered()){state.getAsJsonObject("ai").addProperty("analysis_failed",true);state.getAsJsonObject("issue").getAsJsonObject("analysis").addProperty("state","FAILED");}
            Arrays.fill(laneBusy,false);analysisScheduled=false;updateAiSummary();
        }
        try{if(!storageFailed)persist();}catch(Exception ignored){ /* Preserve prior durable state; constructor will hold unknown attempts. */ }
        ticker.shutdownNow();aiWorker.shutdownNow();analysisWorker.shutdownNow();automationWorker.shutdownNow();
    }
}
