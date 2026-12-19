import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Shared case workflow for the synthetic fashion sources. All writes stay under its scratch scope. */
final class ResolutionWorkflow implements AutoCloseable {
    private final Path root;
    private final ResolutionSources sources;
    private final ResolutionAgent.Adapter adapter;
    private final ResolutionProduct products;
    private final CustomerIntake customerIntake;
    @FunctionalInterface interface CaseReader { JsonArray query(String selected) throws Exception; }
    record ReplyRecovery(String state,JsonObject receipt) {}
    @FunctionalInterface interface SalesforceReplyWriter {
        JsonObject publish(JsonObject row,Actor actor,JsonObject payload)throws Exception;
        default ReplyRecovery recover(JsonObject row,Actor actor,JsonObject payload)throws Exception {
            return new ReplyRecovery("UNKNOWN",null);
        }
        default void decorate(JsonObject row,JsonObject view)throws Exception { }
        default String customerDraft(JsonObject row)throws Exception {return optional(row,"customer_reply_draft");}
    }
    private volatile SalesforceReplyWriter salesforceReplyWriter;
    private final CaseReader caseReader;
    private final SalesforcePortalIntake portalIntake;
    private String timesaleSalesforceTag;
    private Map<String,String> timesaleSalesforceProducts=Map.of();
    private final Map<String,String> timesaleSalesforceClaims=new HashMap<>();
    private final ConcurrentMap<String,ResolutionRunLease> runs=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(12));

    ResolutionWorkflow(Path directory) throws Exception { this(directory, null); }

    ResolutionWorkflow(Path directory, ResolutionAgent.Adapter fixedTest) throws Exception { this(directory, fixedTest, null); }

    ResolutionWorkflow(Path directory, ResolutionAgent.Adapter fixedTest, ResolutionAgent.Adapter intakeModel) throws Exception {
        this(directory,fixedTest,intakeModel,FashionCaseReader::query);
    }

    /** Trusted host test seam; no browser parameter can replace the Salesforce reader. */
    ResolutionWorkflow(Path directory, ResolutionAgent.Adapter fixedTest, ResolutionAgent.Adapter intakeModel, CaseReader reader) throws Exception {
        this(directory,fixedTest,intakeModel,reader,SalesforcePortalIntake.fromHost(directory));
    }

    ResolutionWorkflow(Path directory, ResolutionAgent.Adapter fixedTest, ResolutionAgent.Adapter intakeModel,
                       CaseReader reader, SalesforcePortalIntake portalConnection) throws Exception {
        this(directory,fixedTest,intakeModel,reader,portalConnection,SalesforceCaseEvidence.fromHost(directory));
    }
    ResolutionWorkflow(Path directory, ResolutionAgent.Adapter fixedTest, ResolutionAgent.Adapter intakeModel,
                       CaseReader reader, SalesforcePortalIntake portalConnection,SalesforceCaseEvidence evidence) throws Exception {
        this(directory,fixedTest,intakeModel,reader,portalConnection,false,evidence);
    }
    static ResolutionWorkflow hosted(Path root,ResolutionAgent.Adapter model,ResolutionAgent.Adapter intake) throws Exception {
        VocIntake.require(model!=null&&intake!=null&&model.mode().equals(ResolutionAgent.API)&&intake.mode().equals(ResolutionAgent.API),"공개 실행은 서버용 API 연결만 허용합니다");
        return new ResolutionWorkflow(root,model,intake,selected->{throw new IllegalArgumentException("공개 실행에서 실제 Salesforce 조회는 금지합니다");},null,true,null);
    }
    private ResolutionWorkflow(Path directory,ResolutionAgent.Adapter fixedTest,ResolutionAgent.Adapter intakeModel,
                               CaseReader reader,SalesforcePortalIntake portalConnection,boolean hosted,SalesforceCaseEvidence evidence) throws Exception {
        caseReader=Objects.requireNonNull(reader);
        portalIntake=portalConnection;
        root = VocInboxRunner.scratchPath(directory);
        var scope = VocInboxRunner.read(root.resolve("resolution-scope.json"));
        VocIntake.fields(scope, "schema_version", "synthetic", "customers", "stores");
        VocIntake.require(WorkLedger.integer(scope, "schema_version") == 1 && NextAction.bool(scope, "synthetic"),
            "승인된 가상 처리 자료가 필요합니다");
        sources = new ResolutionSources(root.resolve("systems"),evidence);
        products = new ResolutionProduct(sources);
        customerIntake = new CustomerIntake(sources, products, intakeModel);
        if (fixedTest != null) VocIntake.require(hosted?fixedTest.mode().equals(ResolutionAgent.API):Set.of(ResolutionAgent.FIXED,ResolutionAgent.CODE).contains(fixedTest.mode()), "호스트가 선택한 검증된 연결 필요");
        adapter = fixedTest == null ? ResolutionAgent.live(root) : fixedTest;
    }

    @Override public void close() {
        worker.shutdownNow();
        for(var lease:runs.values())try{lease.cancelQueued();}catch(java.io.IOException failure){System.err.println("대기 작업 잠금을 정리하지 못했습니다.");}
        customerIntake.close();
        if(adapter.model() instanceof CustomerIntakeConnection connection)connection.close();
    }

    void awaitStopped()throws InterruptedException{awaitStopped(WorkerStop.TIMEOUT_MILLIS,SalesforceCaseCatalog.FREEZE_TIMEOUT_MILLIS);}
    void awaitStopped(long timeoutMillis)throws InterruptedException{awaitStopped(timeoutMillis,timeoutMillis);}
    void awaitStopped(long workerTimeoutMillis,long catalogTimeoutMillis)throws InterruptedException{
        WorkerStop.await("문의 조사",this,workerTimeoutMillis,worker);
        SalesforceCaseCatalog.freezeAndAwait(root,catalogTimeoutMillis);
    }

    Path rootDirectory(){return root;}

    void enableSalesforceReplies(SalesforceReplyWriter writer){
        Objects.requireNonNull(writer);synchronized(ResolutionWorkflow.class){active();VocIntake.require(salesforceReplyWriter==null||salesforceReplyWriter==writer,"Salesforce 답변 연결은 한 번만 지정합니다.");salesforceReplyWriter=writer;}
    }

    record Actor(String key, String team, String author, String customer, String store) {
        boolean isCustomer() { return customer != null; }
        boolean isGuest() { return isCustomer() && customer.startsWith("guest:"); }
        boolean isPersonalReviewer() { return key.startsWith("staff-"); }
    }

    Actor actor(String account) throws Exception {
        var scope = VocInboxRunner.read(root.resolve("resolution-scope.json"));
        VocIntake.require(NextAction.bool(scope, "synthetic"), "가상 계정 범위 확인 필요");
        if (account.matches("guest:[0-9a-f]{32}"))
            return new Actor(account,"고객 문의함","비로그인 가상 고객",account,null);
        if (account.equals("crm-intake")) return new Actor(account,"Salesforce 문의함","가상 고객운영 담당자",null,null);
        if (account.startsWith("staff-")) {
            var member = CaseStaffAccess.load(root).get(account);
            if (member != null) return new Actor(account, member.team(), member.displayName(), null, null);
            var grant = StaffNotifications.Grant.load(root);
            VocIntake.require(grant != null && grant.active() && grant.account().equals(account), "현재 개인 판단 권한이 필요합니다");
            return new Actor(account, StaffNotifications.PAYMENT, "가상 결제 판단 담당자", null, null);
        }
        var team = TeamQuestions.ACCOUNTS.get(account);
        if (team != null) return new Actor(team.reviewer(), team.team(), team.author(), null, null);
        ResolutionAgent.Team additional = switch (account) {
            case "store-operations" -> ResolutionAgent.Team.STORE_OPERATIONS;
            case "quality" -> ResolutionAgent.Team.QUALITY;
            case "catalog" -> ResolutionAgent.Team.CATALOG;
            case "product" -> ResolutionAgent.Team.PRODUCT;
            default -> null;
        };
        if (additional != null) return new Actor(account, additional.label, "가상 " + additional.label + " 담당자", null, null);
        VocIntake.require(account.matches("(?:store|customer)-[a-z0-9-]{1,36}"), "가상 작업함 계정 필요");
        if (account.startsWith("customer-")) {
            VocIntake.require(VocIntake.array(scope, "customers").contains(new JsonPrimitive(account)), "가상 고객 범위 밖");
            return new Actor(account, "고객 문의함", "가상 고객", account, null);
        }
        String store = VocIntake.string(VocIntake.object(scope.get("stores")), account);
        return new Actor(account, store, "가상 매장 담당자", null, store);
    }

    private void active() {
        VocIntake.require(Files.notExists(root.resolve("stop"), NOFOLLOW_LINKS), "가상 문의 처리가 중지되었습니다");
    }

    private void current(Actor actor) throws Exception {
        if (actor.store() != null || actor.isCustomer() || actor.isPersonalReviewer())
            VocIntake.require(actor.equals(actor(actor.key())), "가상 계정 권한이 변경되었습니다");
    }

    private boolean assignedReviewer(JsonObject row, Actor actor) throws Exception {
        if (!actor.isPersonalReviewer() || !StaffNotifications.paymentReview(row) ||
            row.has("owner_account") && !actor.key().equals(value(row, "owner_account"))) return false;
        var grant = StaffNotifications.Grant.load(root);
        return grant != null && grant.active() && grant.account().equals(actor.key()) && grant.caseId().equals(value(row, "id"));
    }

    boolean notificationDetail(Actor actor, String caseId) throws Exception {
        current(actor);
        var row = read(caseId);
        var member = collaborationMember(row, actor);
        if (storefrontPaymentReview(row)) return storefrontNotificationRecipient(row, actor.key());
        return assignedReviewer(row, actor) || member != null && CaseStaffAccess.participant(row, member);
    }

    private static boolean storefrontPaymentReview(JsonObject row) {
        return !row.has("crm_subject") && !row.has("crm_source") && row.has("staff_task") &&
            StaffNotifications.PAYMENT.equals(value(row, "owner")) &&
            pendingPaymentDecision(value(row, "status"), row.getAsJsonObject("staff_task"));
    }

    private boolean storefrontNotificationRecipient(JsonObject row, String account) throws Exception {
        if (!Boolean.getBoolean("voc.console.staff-collaboration")) return false;
        var member = CaseStaffAccess.load(root).get(account);
        return member != null && collaborationOwner(row, member) &&
            member.permissions().contains(CaseStaffAccess.PAYMENT_REVIEW);
    }

    void notifyStaff(StaffNotifications.Grant grant, String loginOrigin, StaffNotifications.Transport transport) throws Exception {
        if (!grant.active() || !grant.equals(StaffNotifications.Grant.load(root)) || Files.notExists(file(grant.caseId()), NOFOLLOW_LINKS)
            || Files.exists(root.resolve("stop"), NOFOLLOW_LINKS)) return;
        change(actor("crm-intake"), () -> {
            var row = read(grant.caseId());
            boolean storefront = storefrontPaymentReview(row);
            if (storefront ? !storefrontNotificationRecipient(row, grant.account()) :
                !StaffNotifications.paymentReview(row) ||
                row.has("owner_account") && !grant.account().equals(value(row, "owner_account"))) return null;
            var task = VocIntake.object(row.get("staff_task"));
            String status = value(row, "status");
            boolean pendingReadOnly = status.equals("WAITING_TEAM") && value(task, "state").equals("WAITING") &&
                value(task, "permission").equals("READ_ONLY_REVIEW");
            if (!pendingReadOnly && !pendingPaymentDecision(status, task)) return null;
            StaffNotifications.sendOnce(root, grant, value(task, "id"), loginOrigin, transport,
                () -> grant.active() && grant.equals(StaffNotifications.Grant.load(root)) &&
                    Files.notExists(root.resolve("stop"), NOFOLLOW_LINKS) &&
                    (!storefront || storefrontNotificationRecipient(row, grant.account())));
            return null;
        });
    }

    static JsonObject json(String... strings) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < strings.length; i += 2) result.addProperty(strings[i], strings[i + 1]);
        return result;
    }

    private static String value(JsonObject row, String key) { return VocIntake.string(row, key); }

    private Path file(String id) {
        VocIntake.require(UUID.fromString(id).toString().equals(id), "문의 식별자 확인 필요");
        return root.resolve("cases").resolve(id + ".json");
    }

    private JsonObject read(String id) throws Exception {
        JsonObject row = VocInboxRunner.read(file(id));
        VocIntake.require(id.equals(value(row, "id")), "문의 기록 식별자 불일치");
        return row;
    }

    private void save(JsonObject row) throws Exception {
        ResolutionStore.locked(root,()->{
            Path target=file(value(row,"id"));VocInboxRunner.noLinks(target);
            if(Files.exists(target,NOFOLLOW_LINKS)) {
                var latest=read(value(row,"id"));
                VocIntake.require(ResolutionRevisions.generation(row)>=ResolutionRevisions.generation(latest),"문의가 정정되어 이전 조사 결과를 적용하지 않습니다");
                if(latest.has("crm_observation") && row.has("crm_observation") &&
                    Instant.parse(value(latest.getAsJsonObject("crm_observation"),"at")).isAfter(Instant.parse(value(row.getAsJsonObject("crm_observation"),"at"))))
                    row.add("crm_observation",latest.get("crm_observation").deepCopy());
                int current=latest.has("lifecycle")?latest.getAsJsonArray("lifecycle").size():0;
                int proposed=row.has("lifecycle")?row.getAsJsonArray("lifecycle").size():0;
                if(current>proposed)for(String key:List.of("lifecycle","case_state","case_stopped","remaining_responsibility","amendments","reopen_pending","reopened_at")) {
                    if(latest.has(key))row.add(key,latest.get(key).deepCopy());else row.remove(key);
                }
            }
            WorkLifecycle.persist(target,row);return null;
        });
    }

    private void activeCase(JsonObject row) throws Exception {
        active();var current=read(value(row,"id"));ResolutionOperations.editable(current);
        VocIntake.require(ResolutionRevisions.generation(row)==ResolutionRevisions.generation(current),"문의 변경 전 조사를 새 대상에 적용하지 않습니다");
    }

    @FunctionalInterface private interface Change { JsonObject run() throws Exception; }

    private JsonObject change(Actor actor, Change work) throws Exception {
        return ResolutionStore.locked(root,()->{current(actor);active();return work.run();});
    }

    private static void event(JsonObject row, String kind, String text) {
        row.getAsJsonArray("history").add(json("at", Instant.now().toString(), "kind", kind, "text", text));
    }

    private static void status(JsonObject row, String status, String reason) {
        if(Set.of("READY","PRODUCT_ANSWERED").contains(status))row.remove("reopen_pending");
        row.addProperty("status", status);
        row.addProperty("headline", reason);
        event(row, status, reason);
    }

    JsonObject intake(Actor actor, JsonObject payload, boolean confirm) throws Exception {
        current(actor); active();
        return confirm ? customerIntake.confirm(this,actor,payload) : customerIntake.preview(actor,payload);
    }

    int recoverPortalSubmissions() throws Exception {
        if(portalIntake==null)return 0;
        int recovered=0;
        for(var binding:portalIntake.pendingReceipts()) {
            var customer=actor(value(binding,"customer"));
            submitReviewed(customer,binding.getAsJsonObject("payload"),binding.has("intake_review")?binding.getAsJsonObject("intake_review"):null);
            recovered++;
        }
        return recovered;
    }

    /** Host recovery for an unanswered first decision only; never repeats an applied operation. */
    JsonObject resumeUnconfirmedInitialInvestigation(String id) throws Exception {
        var saved=read(id);var customer=actor(value(saved,"customer"));
        return change(customer,()->{
            var row=read(id);
            VocIntake.require(value(row,"status").equals("HELD")&&WorkLedger.integer(row,"model_phase")==1&&
                !row.has("customer_scope")&&!row.has("operation")&&!row.has("task"),"처리 결과가 없는 최초 AI 조사만 재개할 수 있습니다");
            var history=row.getAsJsonArray("model_history");
            VocIntake.require(history!=null&&!history.isEmpty()&&value(history.get(history.size()-1).getAsJsonObject(),"type").equals("NOT_CONFIRMED"),"미확인 조사 기록이 필요합니다");
            event(row,"HOST_RESUME","최초 AI 응답 미확인 뒤 같은 문의의 읽기 조사를 재개했습니다. 기존 접수·업무 조치는 반복하지 않습니다.");
            enqueue(row,customer);return project(row,customer);
        });
    }

    JsonObject submit(Actor actor, JsonObject payload) throws Exception {
        return submitReviewed(actor,payload,null);
    }

    /** Host-only admission for a bounded new fictional Salesforce cohort; unrelated intake is unchanged. */
    synchronized void bindSalesforceTimesale(String tag,Map<String,String> products)throws Exception {
        active();VocIntake.require(tag!=null&&tag.matches("FASHION-TRIAL-[A-Z0-9]{8,32}")&&products!=null&&!products.isEmpty()&&products.size()<=100,"승인된 Salesforce 행사 태그와 최대 100개 원문이 필요합니다");
        for(var entry:products.entrySet())VocIntake.require(entry.getKey()!=null&&!entry.getKey().isBlank()&&entry.getKey().length()<=4000&&Set.of("TS-KNIT","TS-DENIM").contains(entry.getValue()),"승인한 행사 원문과 상품 연결이 필요합니다");
        VocIntake.require(timesaleSalesforceTag==null||timesaleSalesforceTag.equals(tag)&&timesaleSalesforceProducts.equals(products),"Salesforce 행사 수집 범위는 한 번만 고정합니다");
        timesaleSalesforceTag=tag;timesaleSalesforceProducts=Map.copyOf(products);
    }
    private boolean scopedTimesaleSalesforce(JsonObject original){
        if(timesaleSalesforceTag==null||!optional(original,"Subject").startsWith("["+timesaleSalesforceTag+"] "))return false;
        String body=optional(original,"Description"),sourceId=value(original,"Id");
        VocIntake.require(timesaleSalesforceProducts.containsKey(body),"행사 태그의 원문이 승인된 100건 범위와 다릅니다");
        String product=optional(original,"Product__c");VocIntake.require(product.isEmpty()||product.equals(timesaleSalesforceProducts.get(body)),"Salesforce 원래 문의의 상품이 승인한 행사 원문·상품 연결과 다릅니다");
        VocIntake.require(optional(original,"ContactId").isEmpty()&&optional(original,"SuppliedEmail").isEmpty(),"실제 연락처가 연결된 문의는 가상 행사 수집에 사용할 수 없습니다");
        String prior=timesaleSalesforceClaims.putIfAbsent(body,sourceId);VocIntake.require(prior==null||prior.equals(sourceId),"같은 행사 원문에 서로 다른 Salesforce 문의가 있어 중복 집계를 보류합니다");return true;
    }
    private static boolean timesaleSource(JsonObject row){
        return "LOCAL_TIMESALE_SIMULATION".equals(optional(row,"source"))||"SALESFORCE_TIMESALE".equals(optional(row,"source"))&&row.has("timesale_salesforce")&&row.has("crm_source")&&row.getAsJsonObject("timesale_salesforce").get("case_id").equals(row.getAsJsonObject("crm_source").get("Id"));
    }
    JsonObject salesforceTimesaleOriginal(JsonObject original)throws Exception {
        var actor=actor("crm-intake");return change(actor,()->{
            VocIntake.require(scopedTimesaleSalesforce(original),"현재 Salesforce 행사 수집 범위가 아닙니다");String id=crmIdentity(value(original,"Id"));var row=read(id);
            VocIntake.require(timesaleSource(row)&&row.has("timesale_finding")&&value(row,"body").equals(value(original,"Description"))&&value(row,"crm_subject").equals(value(original,"Subject"))&&!row.has("source_hold")&&!row.has("source_pending")&&!row.has("source_missing"),"기존 수집기가 확인한 동일 Salesforce 문의 원본이 필요합니다");
            var result=row.getAsJsonObject("timesale_finding").deepCopy();result.addProperty("case_identity",id);result.addProperty("source_case_id",value(original,"Id"));result.addProperty("case_number",value(original,"CaseNumber"));result.addProperty("customer_key",value(row,"customer"));return result;
        });
    }

    /** Host-only bridge for the isolated fictional campaign. Original cases and drafts stay separate. */
    JsonObject receiveTimesale(Actor customer, String submission, String original, JsonObject finding) throws Exception {
        VocIntake.require(customer.isCustomer() && original != null && !original.isBlank() && original.length() <= 4000,
            "가상 행사 문의의 원문과 고객 범위가 필요합니다");
        String id=UUID.nameUUIDFromBytes((customer.customer()+":timesale:"+submission)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return change(customer,()->{
            if(Files.exists(file(id),NOFOLLOW_LINKS)) {
                var prior=read(id);var binding=prior.getAsJsonObject("timesale_finding");
                VocIntake.require(original.equals(value(prior,"body")) &&
                    binding.get("report_id").equals(finding.get("report_id")) && binding.get("campaign_id").equals(finding.get("campaign_id")) &&
                    binding.get("product_id").equals(finding.get("product_id")),"동일 접수의 원문 또는 행사 연결 충돌");
                return project(prior,customer);
            }
            Files.createDirectories(file(id).getParent());
            var row=json("id",id,"customer",customer.customer(),"body",original,"owner",ResolutionAgent.Team.CATALOG.label,
                "received_at",Instant.now().toString(),"source","LOCAL_TIMESALE_SIMULATION");
            row.add("history",new JsonArray());row.add("timesale_finding",finding.deepCopy());
            boolean pending=new JsonPrimitive(true).equals(finding.get("pending"));
            row.addProperty("category",pending?"AI 분류 대기":"프로모션/가격");
            row.add("staff_task",json("id",UUID.randomUUID().toString(),"kind","TIMESALE_RULE",
                "state","WAITING","target",ResolutionAgent.Team.CATALOG.label,"body","공통 이슈와 근거를 확인한 뒤 행사 처리 규칙을 확정해 주세요."));
            if(pending)row.getAsJsonObject("staff_task").addProperty("body","실제 AI의 의미 분류와 공통 이슈 확인을 기다립니다.");
            status(row,pending?"RECEIVED":"WAITING_TEAM",pending?"원문을 접수했습니다. 실제 AI가 관련 이슈를 확인할 차례입니다.":"타임세일 공통 이슈에 연결했습니다. 담당자의 규칙 판단을 기다립니다.");
            save(row);return project(row,customer);
        });
    }

    /** Only model-validated assignments enter here; raw intake never implies a common issue. */
    JsonObject classifyTimesale(Actor staff,String id,JsonObject finding)throws Exception {
        return change(staff,()->{
            VocIntake.require(!staff.isCustomer() && staff.team().equals(ResolutionAgent.Team.CATALOG.label),"가상 이슈 조사 담당 권한이 필요합니다");
            var row=read(id);var prior=row.getAsJsonObject("timesale_finding");
            VocIntake.require(timesaleSource(row) &&
                prior.get("report_id").equals(finding.get("report_id")) && prior.get("campaign_id").equals(finding.get("campaign_id")) &&
                prior.get("product_id").equals(finding.get("product_id")) && "LIVE_LLM".equals(value(finding,"engine")),"실제 AI 결과와 원래 문의 연결이 다릅니다");
            boolean same=prior.has("request_fingerprint")&&prior.get("request_fingerprint").equals(finding.get("request_fingerprint"));
            if(same){VocIntake.require(prior.equals(finding),"같은 AI 입력에 다른 판단이 수신됐습니다. 보존 결과 확인이 필요합니다");return project(row,staff);}
            row.add("timesale_finding",finding.deepCopy());row.add("category",finding.get("category").deepCopy());
            if(new JsonPrimitive(true).equals(finding.get("matched"))) {
                row.getAsJsonObject("staff_task").addProperty("body","실제 AI의 공통 이슈 분석과 근거를 확인한 뒤 처리 규칙을 판단해 주세요.");
                status(row,"WAITING_TEAM","실제 AI가 원문의 의미를 읽고 공통 이슈에 연결했습니다. 유효한 회사 대응 규칙을 확인합니다.");save(row);
            } else if(finding.get("group_key").getAsString().isEmpty()) {
                row.remove("staff_task");if(row.has("timesale_salesforce")){row.remove("timesale_salesforce");row.remove("source");}event(row,"AI_SEPARATE","실제 AI가 이 공통 이슈와 구분했습니다. 기존 개별 문의 조사로 이어갑니다.");
                enqueue(row,row.has("crm_source")?actor("crm-intake"):actor(value(row,"customer")));
            } else {
                row.getAsJsonObject("staff_task").addProperty("body","실제 AI가 다른 공통 문제로 구분했습니다. 별도 담당 판단이 필요합니다.");
                status(row,"WAITING_TEAM","다른 공통 이슈로 구분했습니다. 현재 행사 이슈에 강제로 합치지 않습니다.");save(row);
            }
            return project(row,staff);
        });
    }

    /** Called only after the campaign service independently recalculates the approved quote. Never sends. */
    JsonObject recordTimesaleResolution(Actor staff,String id,JsonObject proof) throws Exception {
        return change(staff,()->{
            VocIntake.require(!staff.isCustomer() && staff.team().equals(ResolutionAgent.Team.CATALOG.label),"가상 전시운영 담당자 권한 필요");
            var row=read(id);requireVisible(row,staff);
            VocIntake.require(timesaleSource(row) &&
                "RESOLVED".equals(value(proof,"status")) && proof.get("rule_version").getAsInt()>0,
                "같은 가상 행사 문의의 승인 규칙과 해결 증거가 필요합니다");
            var binding=row.getAsJsonObject("timesale_finding");
            VocIntake.require(binding.get("report_id").equals(proof.get("inquiry_id")) &&
                binding.get("campaign_id").equals(proof.get("campaign_id")) && binding.get("product_id").equals(proof.get("product_id")),
                "해결 근거와 문의의 행사·상품 연결이 다릅니다");
            if(row.has("timesale_resolution")) {
                var prior=row.getAsJsonObject("timesale_resolution");
                VocIntake.require(prior.get("rule_version").equals(proof.get("rule_version")) &&
                    prior.get("draft").equals(proof.get("draft")),"이미 기록한 해결 결과를 덮어쓸 수 없습니다");
                return project(row,staff);
            }
            row.add("timesale_resolution",proof.deepCopy());row.addProperty("draft",value(proof,"draft"));
            row.addProperty("policy_version",proof.get("rule_version").getAsString());
            var checks=new JsonArray();var check=json("id","Q1","need","OTHER","status","CONFIRMED",
                "text","가상 행사 할인과 결제 전 금액의 일치 확인");
            check.add("evidence",proof.get("evidence").deepCopy());checks.add(check);row.add("completion_check",checks);
            row.getAsJsonObject("staff_task").addProperty("state","CONFIRMED");
            row.getAsJsonObject("staff_task").addProperty("body","가상 할인 적용은 확인됐습니다. 고객별 답변 초안을 검토해 주세요. 고객 답변은 아직 등록하지 않았습니다.");
            status(row,"READY","가상 할인 적용을 확인했습니다. 고객별 답변 초안 검토가 남아 있습니다.");
            save(row);return project(row,staff);
        });
    }

    JsonObject submitReviewed(Actor actor, JsonObject payload, JsonObject review) throws Exception {
        VocIntake.fields(payload, payload.has("context_ref")?new String[]{"submission_id","body","context_ref"}:
            new String[]{"submission_id","body"});
        String submission = value(payload, "submission_id"), body = value(payload, "body").strip();
        VocIntake.require(actor.isCustomer() && submission.equals(UUID.fromString(submission).toString())
            && !body.isBlank() && body.length() <= 4000, "현재 가상 고객의 문의 원문이 필요합니다");
        String id = UUID.nameUUIDFromBytes((actor.customer() + ":" + submission)
            .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return change(actor, () -> {
            JsonObject context=products.bind(actor,payload.has("context_ref")?value(payload,"context_ref"):"");
            Path file = file(id);
            VocInboxRunner.noLinks(file);
            if (Files.exists(file, NOFOLLOW_LINKS)) {
                JsonObject pending = read(id);
                VocIntake.require(body.equals(value(pending, "body")) &&
                    (!pending.has("origin_context")&&!payload.has("context_ref") || context.equals(pending.get("origin_context"))),
                    "기존 수신 원문 또는 접수 화면 불일치");
                if (value(pending, "status").equals("RECEIVED")) enqueue(pending, actor);
                return project(pending, actor);
            }
            if(portalIntake!=null) {
                var receipt=portalIntake.submit(actor,payload,context,review);
                return receiveSalesforce(actor,receipt.original(),false,receipt);
            }
            Files.createDirectories(file.getParent());
            var row = json("id", id, "customer", actor.customer(), "body", body, "owner", "주문팀",
                "received_at", Instant.now().toString());
            row.add("origin_context",context);
            if(review!=null) row.add("intake_review",review);
            row.add("history", new JsonArray());
            status(row, "RECEIVED", "문의 원문을 접수했습니다.");
            enqueue(row, actor);
            return project(row, actor);
        });
    }

    JsonObject salesforce(Actor actor, JsonObject payload, boolean importCase) throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"), "고객운영 문의함 권한 필요");
        VocIntake.fields(payload, importCase ? new String[]{"id"} : new String[]{});
        if (!importCase) {
            var out = new JsonObject();
            out.add("records", caseReader.query(null));
            return out;
        }
        String sourceId = value(payload,"id");
        var found = caseReader.query(sourceId);
        VocIntake.require(found.size()==1,"승인된 패션 문의를 찾지 못했습니다");
        return ingestSalesforce(actor,found.get(0).getAsJsonObject(),false);
    }

    static String crmIdentity(String sourceId) {
        VocIntake.require(sourceId.matches("500[A-Za-z0-9]{15}"),"Case 식별자 오류");
        return UUID.nameUUIDFromBytes(("voc:Case:"+sourceId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    JsonObject ingestSalesforce(Actor actor, JsonObject original, boolean auto) throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"),"고객운영 문의함 권한 필요");
        return change(actor, () -> receiveSalesforce(actor,original,auto,null));
    }

    /** Host-only, explicitly selected historical batch. It never enters the new-intake poller's backlog. */
    JsonObject ingestHistoricalSalesforce(Actor actor, JsonObject original) throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"),"과거 문의 처리의 호스트 권한 필요");
        return change(actor, () -> receiveSalesforce(actor,original,false,null,true));
    }

    /** Bounded continuation of a historical read-only investigation before an outcome or action was applied. */
    void resumeHistoricalInvestigation(String id) throws Exception {
        change(actor("crm-intake"),()->{
            var row=read(id);
            VocIntake.require(row.has("historical_backfill") && value(row,"status").equals("HELD") &&
                WorkLedger.integer(row,"model_phase")<=2 && !row.has("operation") &&
                !row.has("task") && !row.has("staff_task") && row.getAsJsonArray("model_history").asList().stream()
                    .noneMatch(e->value(e.getAsJsonObject(),"type").equals("APPLIED")),
                "조치나 처리 결과가 적용되지 않은 과거 문의의 읽기 조사만 재개할 수 있습니다");
            event(row,"HOST_RESUME","적용된 조치 없이 중단된 과거 문의의 읽기 조사를 재개합니다. 이전 호출·분류·조회 이력은 보존하고 필요한 원본을 다시 대조합니다.");
            if(!row.has("classification")){assignTeam(row,"미배정");row.remove("customer_scope");row.remove("completion_check");}
            enqueue(row,actor("crm-intake"));return row;
        });
    }

    static ResolutionAgent.Team classifiedTeam(String name) {
        for(var team:ResolutionAgent.Team.values())
            if(name.equals(team.name()) || name.equals(team.label) || name.equals(team.label+" · "+team.scope))return team;
        throw new IllegalArgumentException("허용된 담당 팀 이름 필요");
    }

    private static String sourceCounts(JsonObject bundle) {
        return "장애 로그 "+bundle.getAsJsonArray("logs").size()+"건 · 관련 절차 "+bundle.getAsJsonArray("procedures").size()+
            "건 · 연결 주문 "+bundle.getAsJsonArray("orders").size()+"건 · 연결 상품 "+bundle.getAsJsonArray("products").size()+"건";
    }

    /** New source revisions trigger a separate read-only review, without consuming customer-response phases. */
    boolean reviewConnectedSources(Actor actor,String id) throws Exception {
        VocIntake.require(actor.key().equals("crm-intake")&&sources.caseEvidence!=null,"원본 연결 재조사의 호스트 권한 필요");
        var selected=read(id);var bundle=sources.caseEvidence.read(selected);String fingerprint=SalesforceCaseEvidence.fingerprint(bundle);
        return change(actor,()->{
            var row=read(id);VocIntake.require(value(row,"body").equals(value(selected,"body")),"재조사 중 원문 변경");
            if(value(row,"status").equals("INVESTIGATING"))return json("started","false");
            boolean available=SalesforceCaseEvidence.available(bundle);
            boolean discovered=!row.has("source_availability")||!value(row.getAsJsonObject("source_availability"),"fingerprint").equals(fingerprint);
            if(discovered){
                var availability=json("fingerprint",fingerprint,"checked_at",bundle.get("queried_at").getAsString(),"status",available?"CONNECTED":"NO_MATCH");
                availability.addProperty("logs",bundle.getAsJsonArray("logs").size());availability.addProperty("procedures",bundle.getAsJsonArray("procedures").size());
                availability.addProperty("orders",bundle.getAsJsonArray("orders").size());availability.addProperty("products",bundle.getAsJsonArray("products").size());
                availability.addProperty("missing","연결 주문 원본 "+(bundle.getAsJsonArray("orders").isEmpty()?"없음":"있음")+" · 결제사·배송사·매장 원본 연결 미설정 · 고객 본인 확인 미확인");
                row.add("source_availability",availability);
                event(row,"SOURCE_AVAILABILITY","현재 문의 식별자·저장된 주문번호로 원본을 대조했습니다. "+sourceCounts(bundle)+" · "+value(availability,"missing"));
            }
            var previous=row.has("source_review")?row.getAsJsonObject("source_review"):null;
            boolean same=previous!=null&&value(previous,"fingerprint").equals(fingerprint);
            boolean retry=same&&value(row,"status").equals("HELD")&&WorkLedger.integer(previous,"attempts")<2;
            if(!available || same&&!retry || !Set.of("WAITING_TEAM","HELD").contains(value(row,"status")) ||
                row.has("operation")||row.has("task")||row.has("staff_report")||row.has("owner_account")){
                if(discovered)save(row);return json("started","false");
            }
            if(!same){
                int round=previous==null?1:WorkLedger.integer(previous,"round")+1;
                if(round>3){if(discovered)save(row);return json("started","false");}
                if(row.has("staff_task")){
                    VocIntake.require(value(row.getAsJsonObject("staff_task"),"permission").equals("READ_ONLY_REVIEW")&&
                        value(row.getAsJsonObject("staff_task"),"state").equals("WAITING"),"사람이 진행 중인 업무는 자동 교체하지 않습니다");
                    if(!row.has("staff_task_history"))row.add("staff_task_history",new JsonArray());
                    row.getAsJsonArray("staff_task_history").add(row.get("staff_task").deepCopy());row.remove("staff_task");
                }
                var review=json("id",UUID.randomUUID().toString(),"fingerprint",fingerprint);
                review.addProperty("round",round);review.addProperty("attempts",0);row.add("source_review",review);previous=review;
            }
            VocIntake.require(worker.getQueue().remainingCapacity()>0&&!worker.isShutdown(),"원본 재조사 대기열 확인 필요");
            previous.addProperty("attempts",WorkLedger.integer(previous,"attempts")+1);previous.addProperty("active",true);
            row.addProperty("model_run_kind","SOURCE_REVIEW");row.addProperty("model_mode",adapter.mode());row.addProperty("model_started_at",Instant.now().toString());row.remove("blocked_decision");
            if(row.has("customer_scope"))row.add("completion_check",ResolutionCompletion.compare(row,Map.of()));
            event(row,"SOURCE_REVIEW_STARTED","새로 연결된 원본으로 같은 문의를 읽기 전용 재조사합니다. 이전 담당 업무·분류·응답 이력과 고객 응답 단계는 보존합니다.");
            status(row,"INVESTIGATING","연결된 Salesforce 원본을 직접 읽고 추가 확인할 일을 다시 판단하고 있습니다.");save(row);
            int phase=WorkLedger.integer(row,"model_phase");worker.execute(()->investigate(id,actor,phase));return json("started","true");
        }).get("started").getAsString().equals("true");
    }

    /** Host-only, versioned fictional replay. No enqueue, customer phase, credential or external write changes. */
    boolean reviewSyntheticSources(Actor actor,String id,SyntheticOperations source,ResolutionAgent.Adapter model)throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"),"가상 원본 재조사의 호스트 권한 필요");
        var selected=read(id);var input=source.read(selected);
        boolean started=change(actor,()->{
            var row=read(id);source.read(row);
            if(row.has("simulation_review")&&optional(row.getAsJsonObject("simulation_review"),"fingerprint").equals(source.fingerprint)&&
                Set.of("COMPLETE","RUNNING").contains(optional(row.getAsJsonObject("simulation_review"),"state")))return json("started","false");
            VocIntake.require(Set.of("WAITING_TEAM","HELD").contains(value(row,"status"))&&!row.has("operation")&&!row.has("task")&&!row.has("staff_report")&&!row.has("owner_account"),"진행 중인 사람 업무와 자동 조사를 교체할 수 없습니다");
            var review=json("id",UUID.randomUUID().toString(),"fingerprint",source.fingerprint,"version",value(source.manifest,"version"),"state","RUNNING","mode",model.mode());
            row.add("simulation_review",review);row.addProperty("model_run_kind","SYNTHETIC_SOURCE_REVIEW");row.addProperty("model_started_at",Instant.now().toString());
            event(row,"SYNTHETIC_SOURCE_CONNECTED",value(source.manifest,"meaning")+" · 원본 지문 "+source.fingerprint);
            status(row,"INVESTIGATING","새로 제작한 가상 주문·결제·배송·재고 원본을 대조해 조사하고 있습니다.");save(row);return json("started","true");
        }).get("started").getAsString().equals("true");
        if(!started)return false;
        try {
            JsonObject result=null;
            for(int attempt=1;attempt<=3;attempt++) {
                final int turn=attempt;final JsonObject request=input.deepCopy();
                if(result!=null)request.add("previous_invalid_response",result.deepCopy());
                change(actor,()->{var row=read(id);investigationEvent(row,turn,"SYNTHETIC_REQUEST",request,model.mode());return row;});
                result=model.model().decide(request);final JsonObject response=result;
                change(actor,()->{var row=read(id);investigationEvent(row,turn,"SYNTHETIC_RESPONSE",response,model.mode());return row;});
                try {source.validate(input,result);break;}
                catch(IllegalArgumentException invalid){if(attempt==3||invalid instanceof SyntheticOperations.DataGap)throw invalid;input.addProperty("validation_error",invalid.getMessage());}
            }
            final JsonObject checked=source.validate(input,Objects.requireNonNull(result));
            change(actor,()->{
                var row=read(id);source.read(row);VocIntake.require(value(row,"status").equals("INVESTIGATING")&&
                    value(row.getAsJsonObject("simulation_review"),"fingerprint").equals(source.fingerprint),"가상 조사 중 문의 상태 변경");
                if(row.has("staff_task")){
                    VocIntake.require(optional(row.getAsJsonObject("staff_task"),"permission").equals("READ_ONLY_REVIEW")&&
                        optional(row.getAsJsonObject("staff_task"),"state").equals("WAITING"),"사람 진행 업무 보존 필요");
                    if(!row.has("staff_task_history"))row.add("staff_task_history",new JsonArray());row.getAsJsonArray("staff_task_history").add(row.get("staff_task").deepCopy());row.remove("staff_task");
                }
                var team=ResolutionAgent.Team.valueOf(value(checked,"team"));assignTeam(row,team.label);
                var review=row.getAsJsonObject("simulation_review");review.addProperty("state","COMPLETE");review.addProperty("completed_at",Instant.now().toString());review.add("report",checked.deepCopy());
                row.addProperty("model_mode",model.mode());
                String provenance="[새로 제작한 가상 운영 원본 "+value(source.manifest,"version")+" 기준 · 과거 거래 실증 아님 · 실제 조치/고객 발송 미실행]";
                row.addProperty("draft",provenance+"\n"+value(checked,"draft"));
                var evidenceText=new StringJoiner("\n");var completion=new JsonArray();
                for(var raw:checked.getAsJsonArray("checks")){
                    var c=raw.getAsJsonObject();evidenceText.add(value(c,"question_id")+" · "+value(c,"finding")+" · 근거 "+c.get("citations"));
                    var cc=json("id",value(c,"question_id"),"status",value(c,"status").equals("HUMAN_REQUIRED")?"WAITING_TEAM":"CONFIRMED","finding",value(c,"finding"));
                    for(var q:row.getAsJsonArray("customer_scope"))if(q.getAsJsonObject().get("id").equals(c.get("question_id"))){cc.add("quote",q.getAsJsonObject().get("quote"));cc.add("need",q.getAsJsonObject().get("need"));cc.add("role",q.getAsJsonObject().get("role"));}
                    cc.add("evidence",c.get("citations").deepCopy());cc.addProperty("origin",SyntheticOperations.ORIGIN);cc.addProperty("assessment",value(c,"status"));
                    if(!value(c,"status").equals("BACKGROUND"))completion.add(cc);
                }
                if(!row.has("completion_check_history"))row.add("completion_check_history",new JsonArray());
                if(row.has("completion_check"))row.getAsJsonArray("completion_check_history").add(row.get("completion_check").deepCopy());
                row.add("completion_check",completion);
                event(row,"SYNTHETIC_SOURCE_FINDINGS",provenance+"\n"+evidenceText);
                var actions=checked.getAsJsonArray("human_actions");
                if(actions.isEmpty())status(row,"READY","가상 원본 자동 조사와 답변 초안을 준비했습니다. 시스템 수정·고객 발송·문의 종결은 별도입니다.");
                else {
                    var work=new StringJoiner("\n");for(var raw:actions){var action=raw.getAsJsonObject();work.add(value(action,"reason")+" → "+value(action,"next_step"));}
                    var questions=row.getAsJsonArray("customer_scope");String quote=value(questions.get(0).getAsJsonObject(),"quote");
                    var task=json("id",UUID.randomUUID().toString(),"target",team.label,"body",provenance+"\n"+work,"state","WAITING","permission","READ_ONLY_REVIEW");
                    task.add("review",json("quote",quote,"target","자동 조사 후 남은 승인·실물·정책 판단","check",work.toString(),"reason","연결 원본과 권한 정책에 따라 에이전트가 대신 확정할 수 없는 부분만 남았습니다.","missing_source","추가 단순 조회 요청 없음 · 구체적인 승인 또는 현장 판단 필요","required_lookup","NONE"));
                    task.add("evidence",input.get("authority_gates").deepCopy());row.add("staff_task",task);
                    status(row,"WAITING_TEAM",team.label+"의 승인·실물·정책 판단이 필요합니다. 나머지 원본 조사는 마쳤습니다.");
                }
                save(row);return row;
            });
        } catch(Exception failure){
            change(actor,()->{var row=read(id);row.getAsJsonObject("simulation_review").addProperty("state","FAILED");event(row,"SYNTHETIC_REVIEW_FAILED","가상 원본 조사 결과 검증 실패 · "+failure.getClass().getSimpleName());status(row,"HELD","가상 원본 조사 결과를 검증하지 못했습니다. 기존 이력은 보존되며 성공으로 표시하지 않습니다.");save(row);return row;});throw failure;
        }
        return true;
    }

    /** Shared receive, deduplication and investigation path; portal ownership comes from the host journal. */
    private JsonObject receiveSalesforce(Actor actor,JsonObject original,boolean auto,SalesforcePortalIntake.Receipt receipt) throws Exception {
        return receiveSalesforce(actor,original,auto,receipt,false);
    }

    private JsonObject receiveSalesforce(Actor actor,JsonObject original,boolean auto,SalesforcePortalIntake.Receipt receipt,boolean historical) throws Exception {
        String sourceId=value(original,"Id");
        String id = crmIdentity(sourceId);
        boolean timesaleOriginal=scopedTimesaleSalesforce(original);
        VocInboxRunner.noLinks(file(id));
        if (Files.exists(file(id))) {
            var existing=read(id);
            if(receipt!=null) VocIntake.require(existing.has("salesforce_case") &&
                value(existing,"customer").equals(actor.customer()) &&
                value(existing,"body").equals(value(original,"Description")),"동일 Salesforce 문의의 수신 기록이 다릅니다");
            // Customer portal receipts remain in their separately approved intake scope.
            // Only independently imported CRM inquiries use the change-observation path.
            if(receipt==null && existing.has("crm_source"))return observeSalesforce(actor,existing,ResolutionRevisions.packet(original));
            return project(existing,actor);
        }
        Files.createDirectories(file(id).getParent());
        if(receipt!=null) {
            var binding=receipt.binding();
            VocIntake.require(actor.isCustomer() && value(binding,"customer").equals(actor.customer()),"접수 고객 연결 확인 필요");
            var row=json("id",id,"customer",actor.customer(),"owner","주문팀","body",value(original,"Description"),
                "received_at",SalesforceAutoIntake.created(original).toString());
            row.add("origin_context",binding.get("origin_context").deepCopy());
            if(binding.has("intake_review"))row.add("intake_review",binding.get("intake_review").deepCopy());
            row.add("salesforce_case",json("Id",sourceId,"CaseNumber",value(original,"CaseNumber"),
                "Subject",value(original,"Subject"),"verified_at",Instant.now().toString()));
            row.add("history",new JsonArray());
            event(row,"CRM_READ","고객 홈페이지에서 등록한 Salesforce 문의의 원문과 저장 결과를 확인했습니다.");
            status(row,"RECEIVED","Salesforce에 저장된 문의를 접수했습니다.");
            enqueue(row,actor);
            SalesforceCaseCatalog.invalidate(root);
            return project(row,actor);
        }
        var source=json("Id",sourceId,"CaseNumber",value(original,"CaseNumber"));
        for (var field : List.of("ContactId","AccountId","Order_Number__c")) {
            if (original.has(field) && !original.get(field).isJsonNull()) source.add(field,original.get(field));
        }
        String customer = "guest:"+id.replace("-","");
        try {
            String linked = sources.salesforceCustomer(source);
            if (linked != null && linked.startsWith("customer-")) customer = actor(linked).customer();
        } catch (java.io.IOException | IllegalArgumentException | IllegalStateException unavailable) {
            // A missing or invalid independent link leaves the Case eligible only for public investigation.
        }
        String received = auto || historical ? SalesforceAutoIntake.created(original).toString() : Instant.now().toString();
        String body = original.has("Description") && !original.get("Description").isJsonNull()
            ? original.get("Description").getAsString() : "";
        var row=json("id",id,"customer",customer,"owner","주문팀",
            "body",body,"received_at",received);
        row.add("crm_source",source);
        var packet=ResolutionRevisions.packet(original);ResolutionRevisions.sourceRecord(root,row,packet);row.add("crm_observation",ResolutionRevisions.head(packet));
        var origin=json("entry","SALESFORCE_CASE","case_number",value(original,"CaseNumber"));
        if (original.has("Origin") && !original.get("Origin").isJsonNull()) origin.add("channel",original.get("Origin"));
        for (String field:List.of("Product__c","Order_Number__c","ContactId","AccountId","AssetId"))
            origin.addProperty(field+"_linked",original.has(field) && !original.get(field).isJsonNull());
        origin.addProperty("customer_verified_at_intake", !customer.startsWith("guest:"));
        row.add("origin_context",origin);
        row.addProperty("crm_subject",value(original,"Subject"));
        row.add("history",new JsonArray());
        if(historical) {
            row.addProperty("historical_backfill",true);
            assignTeam(row,"미배정");
            event(row,"HISTORICAL_RECEIVED","승인된 과거 문의의 원문을 연결했습니다. 읽기 전용 AI 분류·조사를 진행합니다.");
        }
        if(auto) {
            row.addProperty("auto_intake",true);
            event(row,"AUTO_RECEIVED","Salesforce 새 문의를 자동으로 접수했습니다.");
        }
        event(row,"CRM_READ","Salesforce 문의 원문과 연결 필드를 접수했습니다.");
        if (body.isBlank() || body.length() > 16000) {
            assignTeam(row, actor.team());
            status(row,"HELD","본문이 비어 있거나 조사 입력 한도를 넘었습니다. Salesforce 원문을 확인해 주세요.");
            save(row);
            return project(row,actor);
        }
        if(timesaleOriginal) {
            String product=timesaleSalesforceProducts.get(body);row.addProperty("source","SALESFORCE_TIMESALE");assignTeam(row,ResolutionAgent.Team.CATALOG.label);
            var binding=json("engine","LIVE_LLM_PENDING","report_id",id,"campaign_id","TS-WINTER","product_id",product);binding.addProperty("pending",true);row.add("timesale_finding",binding);
            row.add("timesale_salesforce",json("case_id",sourceId,"case_number",value(original,"CaseNumber"),"run_tag",timesaleSalesforceTag));
            row.add("staff_task",json("id",UUID.randomUUID().toString(),"kind","TIMESALE_RULE","state","WAITING","target",ResolutionAgent.Team.CATALOG.label,"body","실제 AI의 의미 분류와 공통 이슈 확인을 기다립니다."));
            status(row,"RECEIVED","Salesforce 원문을 접수했습니다. 공통 이슈 AI의 의미 확인을 기다립니다.");save(row);
        } else {
            status(row,"RECEIVED","문의 원문을 접수했습니다. 자동 조사 순서를 기다립니다.");enqueue(row,actor);
        }
        SalesforceCaseCatalog.invalidate(root);
        return project(row,actor);
    }

    List<String> trackedSalesforceIds(Actor actor)throws Exception {
        current(actor);VocIntake.require(actor.key().equals("crm-intake"),"고객운영 문의함 권한 필요");var ids=new ArrayList<String>();
        Path cases=root.resolve("cases");VocInboxRunner.noLinks(cases);if(!Files.isDirectory(cases,NOFOLLOW_LINKS))return ids;
        try(var files=Files.list(cases)){
            for(Path path:files.sorted().toList())if(path.getFileName().toString().matches("[0-9a-f-]{36}\\.json")){
                var row=read(path.getFileName().toString().substring(0,36));if(row.has("crm_source")){
                    String id=value(row.getAsJsonObject("crm_source"),"Id");crmIdentity(id);ids.add(id);
                }
            }
        }
        return ids;
    }

    void missingSalesforce(Actor actor,String sourceId)throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"),"고객운영 문의함 권한 필요");
        change(actor,()->{var row=read(crmIdentity(sourceId));if(!row.has("source_missing")){
            row.add("source_missing",json("prior_status",value(row,"status"),"at",Instant.now().toString()));row.addProperty("source_hold",true);row.addProperty("processing_generation",ResolutionRevisions.generation(row)+1);
            status(row,"HELD","현재 승인된 범위에서 원래 문의를 다시 확인하지 못했습니다. 조치를 보류하고 원본 연결을 확인해 주세요.");save(row);
        }return row;});
    }

    private JsonObject observeSalesforce(Actor actor,JsonObject row,JsonObject packet)throws Exception {
        var head=ResolutionRevisions.head(packet);var prior=row.has("crm_observation")?row.getAsJsonObject("crm_observation"):null;
        if(prior!=null&&Instant.parse(value(head,"at")).isBefore(Instant.parse(value(prior,"at"))))return project(row,actor);
        boolean restored=false;
        if(row.has("source_missing")){
            String previous=value(row.getAsJsonObject("source_missing"),"prior_status");row.remove("source_missing");
            if(!row.has("source_pending")){row.remove("source_hold");status(row,Set.of("INVESTIGATING","RECEIVED").contains(previous)?"RECEIVED":previous,"동일 문의 원본을 다시 확인했습니다. 기존 결과와 조치는 보존합니다.");}
            if(Set.of("INVESTIGATING","RECEIVED").contains(previous)&&!row.has("source_pending"))row.addProperty("source_resume",true);
            restored=true;
        }
        if(row.has("source_pending")&&value(row.getAsJsonObject("source_pending"),"digest").equals(value(head,"digest"))){if(restored)save(row);return project(row,actor);}
        if(prior!=null){
            int order=Instant.parse(value(head,"at")).compareTo(Instant.parse(value(prior,"at")));
            if(order<0 || value(head,"digest").equals(value(prior,"digest"))){if(restored)save(row);return project(row,actor);}
            if(order==0 && !value(head,"material").equals(value(prior,"material"))){
                stageSource(row,packet,"SOURCE_CONFLICT");save(row);return project(row,actor);
            }
        }
        ResolutionRevisions.sourceRecord(root,row,packet);
        if(prior!=null && value(head,"material").equals(value(prior,"material"))){row.add("crm_observation",head);save(row);return project(row,actor);}
        String reason="BODY_CHANGED";var source=ResolutionRevisions.source(packet);var current=row.getAsJsonObject("crm_source");
        String linked=sources.salesforceCustomer(source);
        if(!Objects.equals(linked,value(row,"customer")) && !(value(row,"customer").startsWith("guest:")&&linked==null&&
            optional(source,"ContactId").equals(optional(current,"ContactId"))&&optional(source,"AccountId").equals(optional(current,"AccountId"))))reason="CUSTOMER_LINK_CHANGED";
        else if(!optional(source,"Order_Number__c").equals(optional(current,"Order_Number__c")))reason="ORDER_CHANGED";
        else if(prior!=null && !optional(prior,"owner_id").equals(optional(packet,"OwnerId")))reason="OWNER_CHANGED";
        row.add("crm_observation",head);stageSource(row,packet,reason);save(row);
        return project(row,actor);
    }

    private void stageSource(JsonObject row,JsonObject packet,String reason)throws Exception {
        ResolutionRevisions.sourceRecord(root,row,packet);
        String priorStatus=row.has("source_pending")?optional(row.getAsJsonObject("source_pending"),"prior_status"):value(row,"status");
        var pending=json("reason",reason,"digest",VocInboxRunner.digest(packet),"prior_status",priorStatus);pending.add("record",packet.deepCopy());
        row.add("source_pending",pending);row.addProperty("source_hold",true);row.addProperty("processing_generation",ResolutionRevisions.generation(row)+1);
        status(row,"HELD",reason.equals("ORDER_CHANGED")?"Salesforce 문의의 주문 대상이 바뀌었습니다. 현재 주문 원본과 이전 조치를 확인한 뒤 정정해 주세요.":
            reason.equals("BODY_CHANGED")?"문의 변경을 보존했습니다. 이전 조치와 현재 연결을 확인하고 같은 문의에서 이어갑니다.":"문의 연결·담당 또는 원본 버전을 확인해야 합니다. 변경 전 조치는 재개하지 않습니다.");
    }

    private void priorResult(JsonObject row)throws Exception {
        var transfer=CaseTransfer.current(row);VocIntake.require(transfer==null||!value(transfer,"status").equals("PENDING"),"이전 담당 이관의 수락·반려를 먼저 확인해야 합니다");
        if(row.has("operation")){
            var op=row.getAsJsonObject("operation");VocIntake.require(op.has("verified_receipt"),"이전 조치 결과가 불명입니다. 같은 조치의 수신 결과부터 확인해 주세요");
            if(value(op,"kind").equals("CUSTOMER_GUIDANCE"))VocIntake.require(Objects.equals(sources.guidance(value(row,"id"),value(row,"customer")),op.get("verified_receipt")),"이전 고객 안내 수신 기록 확인 필요");
            else VocIntake.require(!Set.of("WAITING_EXTERNAL","RESULT_UNKNOWN").contains(row.has("source_pending")?value(row.getAsJsonObject("source_pending"),"prior_status"):value(row,"status")) && sources.trace(value(op,"order_id"),value(op,"tracking"),false).record().equals(op.get("verified_receipt")),"이전 외부 업무의 확인 책임을 먼저 처리해 주세요");
        }
        if(row.has("engine_binding")){
            Path flow=ResolutionEngineBridge.checked(root,row);var state=VocWorkflow.load(flow);
            if(!state.get("action_id").isJsonNull()){
                Path check=OrderResend.verify(flow.resolve("safety-policy.json"),flow.resolve("actions"),VocWorkflow.backend(flow,state),flow.resolve("runs/target-correction-readback"),value(state,"actor"),value(state,"action_id"));
                var result=VocInboxRunner.read(check.resolve("result.json"));
                VocIntake.require(value(result,"outcome").equals("ACCEPTED_VERIFIED"),"이전 요청의 독립 수신 결과를 확인하지 못했습니다. 원래 조치를 반복하지 않습니다");
                row.add("prior_engine_result",json("workflow_id",value(state,"workflow_id"),"action_id",value(state,"action_id"),"outcome","ACCEPTED_VERIFIED","proof_digest",VocInboxRunner.digest(result)));
            }else VocIntake.require(!Set.of("RUNNING","RESULT_UNKNOWN","WAITING_EXTERNAL").contains(value(state,"status")),"이전 엔진의 진행·결과불명부터 확인해야 합니다");
            if(value(state,"status").equals("READY_FOR_CLOSEOUT"))ResolutionEngineBridge.verifyCurrent(root,row);
        }
    }

    private boolean activateSource(Actor actor,JsonObject row)throws Exception {
        if(!row.has("source_pending") || !value(row.getAsJsonObject("source_pending"),"reason").equals("BODY_CHANGED") || ResolutionOperations.stopped(row))return false;
        var lease=ResolutionRunLease.acquire(root,value(row,"id"));if(lease==null)return false;
        try{
            priorResult(row);VocIntake.require(!row.has("model_phase")||WorkLedger.integer(row,"model_phase")<3,"문의별 조사 재개 한도");
            var pending=row.getAsJsonObject("source_pending");var packet=pending.getAsJsonObject("record");
            String body=ResolutionRevisions.optional(packet,"Description");VocIntake.require(!body.isBlank()&&body.length()<=16000,"현재 변경 원문의 조사 입력 한도 확인 필요");
            String request=UUID.nameUUIDFromBytes(("crm-revision:"+value(pending,"digest")+":"+ResolutionOperations.basis(row)).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            ResolutionRevisions.archive(root,row,request,"SOURCE_CHANGED",actor.key(),"독립 수신한 최신 문의 변경",optional(row,"order_id"));
            ResolutionRevisions.reset(row);if(!body.equals(value(row,"body")))row.addProperty("investigation_at",ResolutionRevisions.modified(packet).toString());row.addProperty("body",body);row.add("crm_source",ResolutionRevisions.source(packet));row.add("crm_subject",packet.get("Subject").deepCopy());row.add("origin_context",ResolutionRevisions.origin(packet,!value(row,"customer").startsWith("guest:")));
            row.remove("source_pending");row.remove("source_hold");status(row,"RECEIVED","보존한 최신 문의 변경으로 조사를 이어갑니다.");save(row);
        }catch(IllegalArgumentException held){row.addProperty("headline",held.getMessage());save(row);return false;}finally{lease.close();}
        return true;
    }

    JsonObject correctOrder(Actor actor,JsonObject payload)throws Exception {
        VocIntake.fields(payload,"case_identity","id","basis","order_id","reason");
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));requireVisible(row,actor);
            VocIntake.require(lifecycleOwner(row,actor),"현재 문의 담당자만 주문 대상을 정정할 수 있습니다");
            String request=value(payload,"id"),reason=value(payload,"reason").strip(),target=value(payload,"order_id");
            VocIntake.require(UUID.fromString(request).toString().equals(request)&&!reason.isBlank()&&reason.length()<=600,"정정 요청 번호와 사유 필요");
            if(row.has("correction_history"))for(var raw:row.getAsJsonArray("correction_history")){
                var prior=raw.getAsJsonObject();if(value(prior,"id").equals(request)){
                    VocIntake.require(prior.get("request").equals(payload)&&value(prior,"actor").equals(actor.key()),"같은 정정 요청의 내용·담당자 불일치");return project(row,actor);
                }
            }
            VocIntake.require(!row.has("source_missing")&&!ResolutionOperations.stopped(row)&&value(payload,"basis").equals(ResolutionOperations.basis(row)),"현재 진행과 중지 상태를 먼저 확인해 주세요");
            VocIntake.require(!MultiOrderResolution.applies(row),"여러 주문을 한 주문으로 덮어쓸 수 없습니다");
            var order=sources.ownOrder(value(row,"customer"),target);VocIntake.require(order!=null&&target.equals(value(order,"id")),"다른 고객의 주문·미확인 주문 또는 원본과 다른 주문번호로 정정할 수 없습니다");
            if(row.has("crm_source")){
                var source=row.has("source_pending")?ResolutionRevisions.source(row.getAsJsonObject("source_pending").getAsJsonObject("record")):row.getAsJsonObject("crm_source");
                VocIntake.require(value(row,"customer").equals(sources.salesforceCustomer(source)),"현재 Salesforce 연락처·계정의 본인 연결을 확인해야 합니다");
                if(row.has("source_pending"))VocIntake.require(Set.of("ORDER_CHANGED","BODY_CHANGED").contains(value(row.getAsJsonObject("source_pending"),"reason")),"담당 또는 충돌 원본의 현재 연결을 먼저 확인해 주세요");
            }
            VocIntake.require(!row.has("model_phase")||WorkLedger.integer(row,"model_phase")<3,"문의별 조사 재개 한도");
            var lease=ResolutionRunLease.acquire(root,value(row,"id"));VocIntake.require(lease!=null,"이전 조사가 실행 중입니다. 종료와 기존 결과를 먼저 확인해 주세요");
            try{
                priorResult(row);ResolutionRevisions.archive(root,row,request,"ORDER_CORRECTED",actor.key(),reason,target);
                JsonObject packet=row.has("source_pending")?row.getAsJsonObject("source_pending").getAsJsonObject("record").deepCopy():null;
                ResolutionRevisions.reset(row);row.addProperty("processing_generation",ResolutionRevisions.generation(row)+1);
                if(packet!=null){String body=ResolutionRevisions.optional(packet,"Description");VocIntake.require(!body.isBlank()&&body.length()<=16000,"변경 원문 확인 필요");if(!body.equals(value(row,"body")))row.addProperty("investigation_at",ResolutionRevisions.modified(packet).toString());row.addProperty("body",body);row.add("crm_source",ResolutionRevisions.source(packet));row.add("crm_subject",packet.get("Subject").deepCopy());row.add("origin_context",ResolutionRevisions.origin(packet,!value(row,"customer").startsWith("guest:")));}
                row.remove("source_pending");row.remove("source_hold");
                var correction=json("order_id",target,"basis",VocInboxRunner.digest(order),"actor",actor.key(),"reason",reason,"at",Instant.now().toString());row.add("order_correction",correction);row.addProperty("order_id",target);
                if(!row.has("crm_source"))row.add("origin_context",json("entry","ORDER_CORRECTION","order_id",target,"product",optional(order,"item"),"option",optional(order,"size")));
                if(!row.has("correction_history"))row.add("correction_history",new JsonArray());var receipt=json("id",request,"actor",actor.key());receipt.add("request",payload.deepCopy());row.getAsJsonArray("correction_history").add(receipt);
                status(row,"RECEIVED","현재 본인 주문 원본을 확인해 대상을 정정했습니다. 같은 문의의 조사를 재개합니다.");
                row.addProperty("headline","현재 본인 주문 원본을 확인해 대상을 정정했습니다. 같은 문의의 조사를 재개합니다.");save(row);
            }finally{lease.close();}
            enqueue(row,actor);return project(row,actor);
        });
    }

    private void enqueue(JsonObject row, Actor actor) throws Exception {
        row.addProperty("model_run_kind","STANDARD");
        if (row.has("auto_intake") && worker.getQueue().remainingCapacity() == 0 && !worker.isShutdown()) {
            if (!value(row,"status").equals("RECEIVED"))
                status(row,"RECEIVED","문의 원문을 접수했습니다. 자동 조사 순서를 기다립니다.");
            save(row);
            return;
        }
        ResolutionOperations.editable(row);
        String caseId=value(row,"id");
        var lease=ResolutionRunLease.acquire(root,caseId);
        VocIntake.require(lease!=null,"이 문의는 다른 실행자가 처리 중입니다. 현재 진행을 확인해 주세요");
        boolean scheduled=false;
        try {
        int phase = row.has("model_phase") ? WorkLedger.integer(row, "model_phase") + 1 : 1;
        VocIntake.require(phase <= phaseLimit(row), "문의별 조사 재개 한도");
        row.addProperty("model_phase", phase);
        row.addProperty("model_mode", adapter.mode());
        row.addProperty("model_started_at", Instant.now().toString());
        row.remove("blocked_decision");
        if (row.has("customer_scope")) row.add("completion_check",ResolutionCompletion.compare(row,Map.of()));
        if (!row.has("model_history")) row.add("model_history", new JsonArray());
        status(row, "INVESTIGATING", "원문과 현재 조회 근거를 확인 중입니다.");
        save(row);
        String id = value(row, "id");
        try {
            runs.put(id,lease);
            worker.execute(()->{
                if(!lease.begin())return;
                try{investigate(id,actor,phase);}finally{
                    runs.remove(id,lease);try{lease.close();}catch(java.io.IOException failure){System.err.println("문의 실행 잠금 해제 확인 필요");}
                }
            });
            scheduled=true;
        } catch (RejectedExecutionException full) {
            status(row, "HELD", "가상 조사 대기열을 사용할 수 없습니다. 담당자가 실행 상태를 확인해 주세요.");
            save(row);
        }
        } finally {
            if(!scheduled){runs.remove(caseId,lease);lease.close();}
        }
    }

    void dispatchSalesforceBacklog(Actor actor) throws Exception {
        VocIntake.require(actor.key().equals("crm-intake"), "고객운영 문의함 권한 필요");
        Path dir = root.resolve("cases");
        VocInboxRunner.noLinks(dir);
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return;
        change(actor, () -> {
            try (var paths = Files.list(dir)) {
                for (Path path : paths.sorted().toList()) {
                    if (worker.getQueue().remainingCapacity() == 0) break;
                    String name = path.getFileName().toString();
                    if (!name.matches("[0-9a-f-]{36}\\.json")) continue;
                    var row = read(name.substring(0,36));
                    if(row.has("timesale_salesforce"))continue;
                    boolean activated=activateSource(actor,row);
                    if ((row.has("auto_intake")||activated||row.has("source_resume")) && value(row,"status").equals("RECEIVED") && !ResolutionOperations.stopped(row) && !row.has("source_hold"))
                        if(row.has("model_phase")&&WorkLedger.integer(row,"model_phase")>=3){status(row,"HELD","문의별 조사 재개 한도에 도달했습니다. 현재 원문·조치·호출 기록을 보존하고 담당자 확인을 기다립니다.");save(row);}
                        else try{row.remove("source_resume");enqueue(row,actor);}catch(IllegalArgumentException activeOrCapped){/* A live worker or the call budget owns the next step. */}
                }
            }
            return new JsonObject();
        });
    }

    private void modelEvent(JsonObject row, int turn, String type, JsonObject detail) throws Exception {
        investigationEvent(row, turn, type, detail, adapter.mode());
    }

    private void investigationEvent(JsonObject row, int turn, String type, JsonObject detail, String mode) throws Exception {
        var event = json("type", type, "at", Instant.now().toString(), "mode", mode);
        if(optional(row,"model_run_kind").equals("SOURCE_REVIEW")&&row.has("source_review")) {
            event.add("source_review_id",row.getAsJsonObject("source_review").get("id"));
            event.add("source_attempt",row.getAsJsonObject("source_review").get("attempts"));
        }
        event.add("phase", row.get("model_phase"));
        event.addProperty("turn", turn);
        event.add("data", detail);
        row.getAsJsonArray("model_history").add(event);
        save(row);
    }

    private enum PortalOrderIssue {
        PAYMENT(ResolutionAgent.Team.PAYMENT, ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION,
            "중복 결제 여부", "주문과 결제 기록을 대조해 중복 매입 여부를 확인해 주세요.", "결제 매입 및 카드 표시 대조 결과"),
        REFUND(ResolutionAgent.Team.PAYMENT, ResolutionAgent.Step.READ_REFUND,
            "환불 요청", "반품 및 결제 환불 기록을 대조하고 가능한 절차를 확인해 주세요.", "반품 정산 및 실제 환불 기록"),
        SHIPPING(ResolutionAgent.Team.SHIPPING, ResolutionAgent.Step.READ_SHIPMENT,
            "상품 미수령", "해당 주문의 배송사 원본과 수령 상태를 확인해 주세요.", "배송사 원본과 실제 수령 상태"),
        QUALITY(ResolutionAgent.Team.QUALITY, null,
            "단추 누락", "해당 상품의 단추 누락 여부를 검수 기록과 대조해 주세요.", "상품 검수 기록"),
        ORDER(ResolutionAgent.Team.ORDER, null,
            "주문 생성 여부", "확인 알림과 가상 결제 시도를 주문 원본과 대조해 주세요.", "주문 생성 및 주문 확인 알림 기록"),
        MULTIPLE(ResolutionAgent.Team.ORDER, null,
            "여러 요청이 포함된 문의", "원문에 남긴 요청별로 확인할 자료와 담당 팀을 정해 주세요.", "요청별 담당과 조회 근거");

        final ResolutionAgent.Team team;
        final ResolutionAgent.Step lookup;
        final String target;
        final String check;
        final String missingSource;

        PortalOrderIssue(ResolutionAgent.Team team, ResolutionAgent.Step lookup,
                         String target, String check, String missingSource) {
            this.team=team;
            this.lookup=lookup;
            this.target=target;
            this.check=check;
            this.missingSource=missingSource;
        }
    }

    private static final Pattern ISSUE_CLAUSES=Pattern.compile("[.!?。？！,;\\r\\n]+|(?<=아니고|아니라|없고|됐고)\\s+");
    private static final String DOUBLE_COUNT="(?:두\\s*(?:번|건)|2\\s*(?:번|건))";
    private static final Pattern EXPLICIT_PAYMENT=Pattern.compile(
        "(?:이중|중복)\\s*결제\\s*(?:만|인지|됐|된|되었|가\\s*(?:됐|의심)|아닌지|확인)|" +
        DOUBLE_COUNT+"\\s*결제(?:됐|된|되었|되나|인지)|결제(?:가|는)?\\s*"+DOUBLE_COUNT+"\\s*(?:됐|된|되었|잡|찍|승인)|" +
        "(?:카드|결제).{0,35}(?:같은|똑같은|동일한?)\\s*금액.{0,15}"+DOUBLE_COUNT+"\\s*(?:표시|찍|잡|결제|승인)|" +
        "결제(?:가|는)?\\s*겹(?:친\\s*건지|쳤는지)|이중\\s*청구\\s*(?:인지|된|됐|가\\s*의심)");
    private static final Pattern PAYMENT_DENIAL=Pattern.compile(
        "(?:(?:이중|중복)\\s*결제(?:가|는)?|"+DOUBLE_COUNT+"\\s*결제(?:된)?(?:\\s*건|\\s*것)?|결제가\\s*"+
        DOUBLE_COUNT+"\\s*된\\s*건)\\s*(?:아니(?:에요|예요|고|라|라고|었습니다)|아닙니다|아닌데|필요 없)");
    private static final Pattern DELIVERY_NOT_RECEIVED=Pattern.compile(
        "(?:배송|택배)(?:이|가|도|은|는)?\\s*(?:아직\\s*)?(?:안\\s*(?:왔|와)|오지\\s*않|도착하지\\s*않)");
    private static final Pattern MISSING_BUTTON=Pattern.compile(
        "단추(?:가|는)?\\s*(?:(?:하나|한 개)\\s*)?(?:없어요|없습니다|빠졌어요|빠졌습니다)");
    private static final Pattern REFUND_REQUEST=Pattern.compile(
        "환불(?:을|도|은|로)?\\s*(?:해\\s*주|부탁|받고\\s*싶|요청|가능한지)");

    private static boolean hasOrderReference(JsonObject row) {
        return row.has("answer") && "order_reference".equals(value(row.getAsJsonObject("answer"), "field"));
    }

    private static PortalOrderIssue classifyPortalOrderIssue(String original) {
        var issues=EnumSet.noneOf(PortalOrderIssue.class);
        for(String clause:ISSUE_CLAUSES.split(original)){
            if(EXPLICIT_PAYMENT.matcher(clause).find() && !PAYMENT_DENIAL.matcher(clause).find())
                issues.add(PortalOrderIssue.PAYMENT);
            if(DELIVERY_NOT_RECEIVED.matcher(clause).find())issues.add(PortalOrderIssue.SHIPPING);
            if(MISSING_BUTTON.matcher(clause).find())issues.add(PortalOrderIssue.QUALITY);
            if(REFUND_REQUEST.matcher(clause).find())issues.add(PortalOrderIssue.REFUND);
        }
        if(issues.isEmpty())return null;
        return issues.size()>1 ? PortalOrderIssue.MULTIPLE : issues.iterator().next();
    }

    private static PortalOrderIssue portalScopeIssue(JsonObject row) {
        if(row.has("crm_source") || !row.has("customer_scope"))return null;
        var issues=EnumSet.noneOf(PortalOrderIssue.class);
        for(var raw:row.getAsJsonArray("customer_scope")){
            var need=ResolutionCompletion.Need.valueOf(value(raw.getAsJsonObject(),"need"));
            var issue=switch(need){
                case PAYMENT_RECONCILIATION -> PortalOrderIssue.PAYMENT;
                case REFUND_BREAKDOWN -> PortalOrderIssue.REFUND;
                case SHIPMENT_STATUS,SHIPMENT_LOCATION -> PortalOrderIssue.SHIPPING;
                case PRODUCT_DEFECT -> PortalOrderIssue.QUALITY;
                default -> null;
            };
            if(issue!=null)issues.add(issue);
        }
        if(issues.isEmpty())return ResolutionAgent.reportedMissingOrderReference(value(row,"body"))?PortalOrderIssue.ORDER:null;
        return issues.size()==1?issues.iterator().next():PortalOrderIssue.MULTIPLE;
    }

    private ResolutionInvestigation.Lookup observePortalIssue(JsonObject row, ResolutionInvestigation investigation,
                                                              ResolutionAgent.Step step) throws Exception {
        var observation=investigation.observe(new ResolutionAgent.Decision(step,"NONE",List.of()));
        var evidence=observation.publicObservation();
        if(observation.verified())evidence.addProperty("source_fingerprint",observation.proof());
        investigationEvent(row,0,"TOOL_OBSERVATION",evidence,"CODE_RULE");
        return observation;
    }

    private boolean routePortalOrderIssue(JsonObject row, ResolutionInvestigation investigation,
                                          Actor initiator) throws Exception {
        if(row.has("crm_source") || value(row,"customer").startsWith("guest:"))return false;
        var issue=row.has("portal_order_issue")?PortalOrderIssue.valueOf(value(row,"portal_order_issue")):
            classifyPortalOrderIssue(value(row,"body"));
        if(issue==null && hasOrderReference(row))issue=portalScopeIssue(row);
        if(issue==null)return false;
        return routePortalOrderIssue(row,investigation,initiator,issue);
    }

    private boolean routePortalOrderIssue(JsonObject row,ResolutionInvestigation investigation,
                                         Actor initiator,PortalOrderIssue issue) throws Exception {
        row.addProperty("portal_order_issue",issue.name());
        var order=observePortalIssue(row,investigation,ResolutionAgent.Step.SEARCH_OWN_ORDER);
        boolean missingReference=ResolutionAgent.reportedMissingOrderReference(value(row,"body"));
        if(!order.verified() && !row.has("answer") && !missingReference){
            change(initiator,()->{
                assignTeam(row,issue.team.label);
                row.addProperty("question_field","order_reference");
                row.addProperty("question","어떤 주문의 문의인지 확인할 수 있도록 주문번호를 입력해 주세요.");
                row.add("answer_lookup",json("step","SEARCH_OWN_ORDER","argument","NONE"));
                status(row,"WAITING_CUSTOMER","고객의 주문번호를 기다리고 있습니다.");
                investigationEvent(row,0,"RULE_ROUTED",json("team",issue.team.label,"issue",issue.name(),
                    "reason","원문의 요청으로 확인할 업무를 정하고 본인 주문번호를 요청했습니다."),"CODE_RULE");
                return row;
            });
            return true;
        }
        var finding=order.verified() && issue.lookup!=null ? observePortalIssue(row,investigation,issue.lookup) : null;
        var checkout=!order.verified() && missingReference ?
            observePortalIssue(row,investigation,ResolutionAgent.Step.SEARCH_OWN_CHECKOUT):null;
        change(initiator,()->{
            if(order.verified()){
                investigation.revalidate(order);
                row.addProperty("order_id",value(order.binding(),"id"));
            }
            if(finding!=null && finding.verified())investigation.revalidate(finding);
            if(checkout!=null && checkout.verified())investigation.revalidate(checkout);
            if(row.has("customer_scope"))row.add("completion_check",investigation.assess());
            if(issue==PortalOrderIssue.PAYMENT && finding!=null && finding.verified() &&
                NextAction.bool(finding.binding(),"requires_payment_review")){
                requestPaymentApproval(row,finding);
            }else if(finding!=null && finding.options().contains("DRAFT:NONE") &&
                (issue==PortalOrderIssue.SHIPPING || issue==PortalOrderIssue.REFUND) && row.has("customer_scope") &&
                ResolutionCompletion.complete(row)){
                var draft=new ResolutionAgent.Decision(ResolutionAgent.Step.DRAFT,"NONE",List.of(finding.id()));
                applyDecision(row,investigation,draft,List.of(finding));
            }else{
                var evidence=new ArrayList<>(List.of(order));
                if(finding!=null)evidence.add(finding);
                if(checkout!=null)evidence.add(checkout);
                var review=json("quote",ResolutionAgent.withoutCardLikeData(value(row,"body")),"target",issue.target,
                    "check",checkout==null?issue.check:
                        "고객이 주문번호를 받지 못했다고 했습니다. 가상 결제 시도와 주문 생성 여부를 먼저 대조한 뒤 "+issue.check,
                    "reason","고객이 원문에서 요청한 확인입니다.",
                    "missing_source",order.verified()?issue.missingSource:"본인 주문 연결 및 "+issue.missingSource,
                    "required_lookup","NONE");
                var ids=evidence.stream().map(ResolutionInvestigation.Lookup::id).toList();
                handoff(row,new ResolutionAgent.Decision(ResolutionAgent.Step.HANDOFF,issue.team.name(),ids,review),evidence);
            }
            var transfer=CaseTransfer.current(row);
            if(issue==PortalOrderIssue.PAYMENT && transfer!=null && value(transfer,"status").equals("ACCEPTED") &&
                value(transfer,"to_team").equals(ResolutionAgent.Team.PAYMENT.label)){
                var recipient=CaseStaffAccess.load(root).get(value(transfer,"to_account"));
                if(recipient!=null && recipient.team().equals(ResolutionAgent.Team.PAYMENT.label) &&
                    recipient.permissions().contains("PAYMENT_REVIEW"))row.addProperty("owner_account",recipient.account());
            }
            investigationEvent(row,0,"RULE_ROUTED",json("team",issue.team.label,"issue",issue.name(),
                "reason","원문의 요청을 유지하며 본인 주문과 해당 업무의 기록을 확인했습니다."),"CODE_RULE");
            return row;
        });
        return true;
    }

    void retryMisroutedPortalPayment(String id) throws Exception {
        var saved=read(id);
        var customer=actor(value(saved,"customer"));
        change(customer,()->{
            var row=read(id);
            VocIntake.require(!row.has("crm_source") && hasOrderReference(row) && classifyPortalOrderIssue(value(row,"body"))==PortalOrderIssue.PAYMENT &&
                value(row,"status").equals("WAITING_TEAM") && value(row,"owner").equals("배송팀"),
                "저장된 오배정 가상 결제 문의만 다시 확인할 수 있습니다");
            enqueue(row,customer);
            return row;
        });
    }

    private boolean runEngine(JsonObject row,Actor actor) throws Exception {
        var route=ResolutionEngineBridge.route(root,row,sources);if(route==null)return false;
        change(actor,()->{
            activeCase(row);assignTeam(row,ResolutionAgent.Team.ORDER.label);row.addProperty("order_id",value(route,"order_id"));
            var binding=json("directory",ResolutionEngineBridge.directory(root,row).toString(),"routes_digest",value(route,"routes_digest"),
                "configuration_digest",value(route,"configuration_digest"),"policy_digest",value(route,"policy_digest"),"decision_provider","CODE_RULES");
            row.add("engine_binding",binding);row.addProperty("model_mode","CODE_RULES");save(row);return row;
        });
        ResolutionEngineBridge.run(root,row,route,Path.of(System.getProperty("voc.tool.home","tools/voc-intake")),()->{
            activeCase(row);current(actor);actor(value(row,"customer"));
            var latest=ResolutionEngineBridge.route(root,row,sources);
            VocIntake.require(latest!=null,"기존 엔진의 현재 주문 연결을 확인해야 합니다");
            for(String key:List.of("routes_digest","configuration_digest","policy_digest"))
                VocIntake.require(latest.get(key).equals(route.get(key)),"실행 중 주문 연결·권한·정책이 변경되었습니다");
        });
        change(actor,()->{activeCase(row);ResolutionEngineBridge.sync(root,row);event(row,"ENGINE_RESULT_CONNECTED","같은 문의의 기존 주문·결제 처리 결과를 연결했습니다.");save(row);return row;});
        return true;
    }

    Path engineDirectory(Actor actor,String id) throws Exception {
        current(actor);var row=read(id);requireVisible(row,actor);
        VocIntake.require(!actor.isCustomer() && actor.store()==null && row.has("engine_binding"),"담당 직원의 기존 처리 상세 연결 필요");
        return ResolutionEngineBridge.checked(root,row);
    }

    void checkEngineAccess(Actor actor,String id) throws Exception {
        engineDirectory(actor,id);ResolutionOperations.editable(read(id));
    }
    void checkEngineAccess(Actor actor,String id,Path expected)throws Exception {
        checkEngineAccess(actor,id);VocIntake.require(engineDirectory(actor,id).equals(expected),"정정 전 처리 화면에서는 새 업무를 진행할 수 없습니다");
    }
    ResolutionRunLease engineMutationLease(Actor actor,String id,Path expected)throws Exception {
        checkEngineAccess(actor,id,expected);var lease=ResolutionRunLease.acquire(root,id);
        VocIntake.require(lease!=null,"현재 문의의 다른 조사가 진행 중입니다");return lease;
    }

    JsonObject syncEngine(Actor actor,String id) throws Exception {
        return change(actor,()->{
            var row=read(id);requireVisible(row,actor);
            VocIntake.require(!actor.isCustomer() && row.has("engine_binding"),"같은 문의의 처리 결과 연결 필요");
            ResolutionOperations.editable(row);ResolutionEngineBridge.sync(root,row);save(row);return project(row,actor);
        });
    }

    private void investigateOrders(JsonObject row,Actor initiator)throws Exception {
        actor(value(row,"customer"));
        if(!row.has("order_plan")){
            var input=MultiOrderResolution.input(row);
            modelEvent(row,1,"MODEL_REQUEST",json("input_fingerprint",VocInboxRunner.digest(input)));
            ResolutionBudget.reserve(root,row);
            var plan=MultiOrderResolution.plan(row,adapter.model().decide(input));
            row.add("order_plan",plan);
            modelEvent(row,1,"MODEL_DECISION",json("step",MultiOrderResolution.KIND));
        }
        change(initiator,()->{
            activeCase(row);
            actor(value(row,"customer"));
            applyOrderFindings(row, inspectOrders(row));
            return row;
        });
    }

    private MultiOrderResolution.Result inspectOrders(JsonObject row) {
        return MultiOrderResolution.inspect(sources,row,row.getAsJsonArray("order_plan"));
    }

    private void applyOrderFindings(JsonObject row,MultiOrderResolution.Result result)throws Exception {
        row.add("completion_check",result.checks());
        row.addProperty("kind",MultiOrderResolution.KIND);
        row.addProperty("facts_basis",result.basis());
        row.remove("staff_task");
        row.remove("draft");
        String pendingOrder="";
        for(var raw:result.checks()){
            var check=raw.getAsJsonObject();
            if(pendingOrder.isEmpty()&&value(check,"status").equals("UNCONFIRMED"))pendingOrder=value(check,"order_id");
            var detail=check.deepCopy();
            detail.addProperty("tool",value(check,"need"));
            detail.addProperty("source",value(check,"need").equals("EXCHANGE_STOCK")?"주문·재고 장부":"주문·배송사 운송장과 이동 기록");
            investigationEvent(row,1,"TOOL_OBSERVATION",detail,"CODE_RULE");
        }
        if(result.complete()&&ResolutionCompletion.complete(row)){
            assignTeam(row,"주문팀");
            row.addProperty("draft",result.draft());
            status(row,"READY","주문별 재고와 배송 기록을 확인했습니다. 고객 답변을 검토해 주세요.");
        }else{
            assignTeam(row,result.team());
            row.add("staff_task",json("id",UUID.randomUUID().toString(),"target",result.team(),
                "order_id",pendingOrder,"body",result.missing(),"state","WAITING","permission","READ_ONLY_REVIEW"));
            status(row,"WAITING_TEAM",result.missing());
        }
        investigationEvent(row,1,"APPLIED",json("status",value(row,"status")),"CODE_RULE");
    }

    private static boolean hasOrderFindings(JsonObject row) {
        return MultiOrderResolution.KIND.equals(optional(row,"kind")) && row.has("order_plan")
            && "READY".equals(value(row,"status")) && ResolutionCompletion.complete(row);
    }

    private static String replyBasis(JsonObject row) {
        return ReviewLedger.hash(optional(row,"facts_basis")+"\n"+optional(row,"order_evidence_revision"));
    }

    JsonObject recheckOrderEvidence(Actor actor,JsonObject payload)throws Exception {
        VocIntake.fields(payload,"case_identity");
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));
            requireVisible(row,actor);
            ResolutionOperations.editable(row);
            VocIntake.require(lifecycleOwner(row,actor) && !new JsonPrimitive(true).equals(row.get("reopen_pending")) && hasOrderFindings(row),
                "현재 담당자의 주문별 확인 기록이 필요합니다");
            activeCase(row);
            actor(value(row,"customer"));
            var current=inspectOrders(row);
            if(!current.matches(row)){
                row.addProperty("order_evidence_revision",UUID.randomUUID().toString());
                applyOrderFindings(row,current);
            }
            return project(row,actor);
        });
    }

    private void investigate(String id, Actor initiator, int phase) {
        JsonObject row = null;
        int turn = 0;
        try {
            row = read(id);
            VocIntake.require(value(row, "status").equals("INVESTIGATING") && WorkLedger.integer(row, "model_phase") == phase,
                "현재 조사의 연결을 확인하지 못했습니다");
            var investigation = new ResolutionInvestigation(sources, row);
            activeCase(row);
            current(initiator);
            if(MultiOrderResolution.applies(row)){investigateOrders(row,initiator);return;}
            if(runEngine(row,initiator))return;
            if (routePortalOrderIssue(row,investigation,initiator)) return;
            if(row.has("source_review") && row.getAsJsonObject("source_review").get("active").getAsBoolean()) {
                var observed=investigation.observe(new ResolutionAgent.Decision(ResolutionAgent.Step.READ_CASE_RECORDS,"NONE",List.of()));
                VocIntake.require(observed.verified(),"새로 연결된 원본을 확인하지 못했습니다");
                var detail=observed.publicObservation();detail.addProperty("source_fingerprint",observed.proof());
                event(row,"SOURCE_OBSERVED","Salesforce 원본을 직접 조회했습니다. "+sourceCounts(observed.binding())+" · 기록 발생 시각은 원본에 보존하고 현재 거래 결과와 구분합니다.");
                modelEvent(row,0,"TOOL_OBSERVATION",detail);
            }
            for (turn = 1; turn <= ResolutionAgent.MAX_TURNS; turn++) {
                activeCase(row);
                current(initiator);
                actor(value(row, "customer"));
                JsonObject input = ResolutionAgent.input(row, investigation.context(), turn);
                var sent = json("input_fingerprint", VocInboxRunner.digest(input));
                sent.add("observation_ids", VocIntake.JSON.toJsonTree(investigation.context().asList().stream()
                    .map(observation -> observation.getAsJsonObject().get("id").getAsString()).toList()));
                modelEvent(row, turn, "MODEL_REQUEST", sent);
                ResolutionBudget.reserve(root,row);
                var raw = adapter.model().decide(input);
                var classification=raw.remove("classification");
                JsonElement proposedScope = raw.remove("scope");
                if (!row.has("customer_scope")) {
                    ResolutionCompletion.accept(row,proposedScope);
                    if(row.has("historical_backfill")) {
                        var classified=VocIntake.object(classification);
                        VocIntake.fields(classified,"team","quote","reason");
                        var team=classifiedTeam(value(classified,"team"));
                        classified.addProperty("team",team.name());
                        String quote=value(classified,"quote"),reason=value(classified,"reason");
                        VocIntake.require(!quote.isBlank() && value(row,"body").contains(quote) &&
                            !reason.isBlank() && reason.length()<=1000,"원문에 근거한 담당 팀 분류 필요");
                        row.add("classification",classified.deepCopy());
                        assignTeam(row,team.label);
                        event(row,"AI_CLASSIFIED",team.label+" · "+reason+" · 원문 “"+quote+"”");
                    }
                    row.add("completion_check",investigation.assess());
                    modelEvent(row,turn,"CUSTOMER_SCOPE",json("state","RECORDED"));
                }
                var decision = ResolutionAgent.validate(raw);
                VocIntake.require(!(Boolean.getBoolean("voc.investigation.read-only") || row.has("historical_backfill")) || decision.step().lookup() ||
                    Set.of(ResolutionAgent.Step.DRAFT,ResolutionAgent.Step.ASK,ResolutionAgent.Step.HANDOFF).contains(decision.step()),
                    "현재 실행은 분류·조회·조사 범위입니다. 추가 조치는 담당자 확인이 필요합니다");
                activeCase(row);
                current(initiator);
                if (decision.step().lookup() && investigation.tried(decision)) {
                    var blocked = json("step",decision.step().name(),"reason","같은 조회의 관측이 이미 있습니다. 다른 조회, 질문 또는 인계를 판단하세요.");
                    row.add("blocked_decision",blocked);
                    modelEvent(row,turn,"LOOKUP_ALREADY_OBSERVED",blocked);
                    continue;
                }
                var cited = investigation.references(decision);
                ResolutionAgent.ground(decision, value(row, "body"), cited.stream()
                    .map(o -> o.source() + " " + o.finding()).toList());
                var selected = json("step", decision.step().name(), "argument", decision.argument());
                selected.add("evidence", VocIntake.JSON.toJsonTree(decision.evidence()));
                if (decision.details() != null) selected.add("details", decision.details());
                modelEvent(row, turn, "MODEL_DECISION", selected);
                var portalIssue=portalScopeIssue(row);
                if(portalIssue!=null && !value(row,"customer").startsWith("guest:") && !row.has("answer") &&
                    !ResolutionProduct.origin(row).has("order_id") &&
                    (portalIssue!=PortalOrderIssue.REFUND || investigation.tried(
                        new ResolutionAgent.Decision(ResolutionAgent.Step.READ_REFUND,"NONE",List.of()))
                        && investigation.context().asList().stream().noneMatch(o->
                            value(o.getAsJsonObject(),"tool").equals("READ_REFUND") &&
                            value(o.getAsJsonObject(),"status").equals("VERIFIED"))) &&
                    ResolutionInvestigation.orderSearch(sources,row).orders().isEmpty()){
                    routePortalOrderIssue(row,investigation,initiator,portalIssue);
                    return;
                }
                var required = ResolutionAgent.requiredLookup(decision);
                if (!decision.step().lookup() && row.has("crm_source") && !value(row,"customer").startsWith("guest:") &&
                    row.getAsJsonArray("customer_scope").asList().stream().anyMatch(item ->
                        value(item.getAsJsonObject(),"need").equals("PAYMENT_RECONCILIATION"))) {
                    var compare = new ResolutionAgent.Decision(ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION,"NONE",List.of());
                    if (!investigation.tried(compare)) required = compare;
                }
                if (!decision.step().lookup() && ResolutionProduct.hasSelection(row)) {
                    var pending=row.getAsJsonArray("customer_scope").asList().stream().map(JsonElement::getAsJsonObject)
                        .map(item -> ResolutionProduct.Attribute.fromNeed(value(item,"need"))).filter(Objects::nonNull)
                        .map(attr -> new ResolutionAgent.Decision(ResolutionAgent.Step.READ_PRODUCT_SPEC,attr.name(),List.of()))
                        .filter(d -> !investigation.tried(d)).findFirst();
                    if(pending.isPresent()) required=pending.get();
                }
                if (required == null && row.has("answer") && row.has("answer_lookup")) {
                    var resume = row.getAsJsonObject("answer_lookup");
                    var planned = new ResolutionAgent.Decision(ResolutionAgent.Step.valueOf(value(resume,"step")),
                        value(resume,"argument"),List.of());
                    if (!decision.step().lookup() && !investigation.tried(planned)) required = planned;
                }
                var lookup = decision.step().lookup() ? decision : required;
                if (lookup != null && (decision.step().lookup() || !investigation.tried(lookup))) {
                    if (!decision.step().lookup())
                        modelEvent(row, turn, "REQUIRED_LOOKUP", json("step", lookup.step().name(), "argument", lookup.argument()));
                    var observation = investigation.observe(lookup);
                    var saved = observation.publicObservation();
                    if (observation.verified()) saved.addProperty("source_fingerprint", observation.proof());
                    row.add("completion_check",investigation.assess());
                    row.remove("blocked_decision");
                    modelEvent(row, turn, "TOOL_OBSERVATION", saved);
                    if (observation.step() == ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION && observation.verified() &&
                        NextAction.bool(observation.binding(), "requires_payment_review")) {
                        final var currentRow = row;
                        final int finalTurn = turn;
                        change(initiator, () -> {
                            investigation.revalidate(observation);
                            requestPaymentApproval(currentRow,observation);
                            modelEvent(currentRow,finalTurn,"APPLIED",json("status",value(currentRow,"status")));
                            return currentRow;
                        });
                        return;
                    }
                    continue;
                }

                // A model's proposed final status cannot substitute for the customer's verified outcome.
                var completionSources = cited;
                if (decision.step() == ResolutionAgent.Step.DRAFT && cited.stream().anyMatch(o -> o.options().contains("DRAFT:NONE"))) {
                    var basis=investigation.basis(decision,cited);
                    completionSources = basis.step()==ResolutionAgent.Step.READ_PRODUCT_SPEC?
                        cited.stream().filter(o -> o.step()==ResolutionAgent.Step.READ_PRODUCT_SPEC).toList():List.of(basis);
                }
                row.add("completion_check",investigation.assess(completionSources));
                if (decision.step() == ResolutionAgent.Step.DRAFT && !ResolutionCompletion.complete(row) ||
                    decision.step() == ResolutionAgent.Step.REQUEST_STORE && !ResolutionCompletion.onlyStorePending(row)) {
                    var blocked = json("step",decision.step().name(),"reason","원문 확인 항목 중 미확인 근거가 있습니다. 현재 도구·가능한 질문·인계를 다시 선택하세요.");
                    blocked.add("unconfirmed",row.get("completion_check").deepCopy());
                    row.add("blocked_decision",blocked);
                    modelEvent(row,turn,"COMPLETION_BLOCKED",blocked);
                    continue;
                }
                investigation.select(decision, cited);
                row.remove("blocked_decision");
                if (decision.step() == ResolutionAgent.Step.ASK || decision.step() == ResolutionAgent.Step.HANDOFF)
                    row.add("completion_check",investigation.assess());
                final var currentRow = row;
                final int finalTurn = turn;
                change(initiator, () -> {
                    activeCase(currentRow);actor(value(currentRow, "customer"));
                    applyDecision(currentRow, investigation, decision, cited);
                    if(currentRow.has("source_review")&&optional(currentRow,"model_run_kind").equals("SOURCE_REVIEW"))currentRow.getAsJsonObject("source_review").addProperty("active",false);
                    modelEvent(currentRow, finalTurn, "APPLIED", json("status", value(currentRow, "status")));
                    return currentRow;
                });
                return;
            }
            throw new IllegalArgumentException("도구 결정 한도에 도달했습니다");
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {Thread.currentThread().interrupt();if(row!=null)row.addProperty("interrupted_investigation",true);}
            if (row == null) return;
            try {if(ResolutionRevisions.generation(row)<ResolutionRevisions.generation(read(id)))return;}
            catch(Exception unavailable){/* Preserve the original failure path if current state cannot be read. */}
            try {
                String state = value(row, "status");
                if (state.equals("INVESTIGATING"))
                    status(row, "HELD", "AI 결정 또는 원본 연결을 검증하지 못했습니다. 처리 기록을 확인해 주세요.");
                var rejected=json("error_type", failure.getClass().getSimpleName(),"status", value(row, "status"));
                if(row.has("source_review")&&optional(row,"model_run_kind").equals("SOURCE_REVIEW"))row.getAsJsonObject("source_review").addProperty("active",false);
                if(row.has("historical_backfill") && failure instanceof IllegalArgumentException && failure.getMessage()!=null)
                    rejected.addProperty("validation_error",ResolutionAgent.withoutCardLikeData(failure.getMessage()).substring(0,Math.min(250,ResolutionAgent.withoutCardLikeData(failure.getMessage()).length())));
                modelEvent(row, turn, "NOT_CONFIRMED", rejected);
            } catch (Exception persistenceFailure) {
                System.err.println("가상 VOC의 조사 중단 기록을 저장하지 못했습니다.");
            }
        }
    }

    private void applyDecision(JsonObject row, ResolutionInvestigation investigation, ResolutionAgent.Decision decision,
                               List<ResolutionInvestigation.Lookup> cited) throws Exception {
        if (decision.step() == ResolutionAgent.Step.HANDOFF) {
            handoff(row, decision, cited);
            return;
        }
        if (decision.step() == ResolutionAgent.Step.ASK) {
            VocIntake.require(!row.has("answer"), "이 문의에는 이미 답변을 받았습니다");
            VocIntake.require(!decision.argument().equals("order_reference") ||
                !ResolutionAgent.reportedMissingOrderReference(value(row,"body")),
                "고객이 받지 못한 주문번호를 다시 요청하지 않습니다");
            var context=ResolutionProduct.origin(row);
            VocIntake.require(!((context.has("product") && decision.argument().equals("item")) ||
                ((context.has("order_id") || (row.has("crm_source") && row.getAsJsonObject("crm_source").has("Order_Number__c"))
                    || value(row,"customer").startsWith("guest:") || ResolutionProduct.hasSelection(row))
                    && decision.argument().equals("order_reference"))),"접수 화면에 있는 정보 또는 구매 전 주문번호를 다시 묻지 않습니다");
            row.addProperty("question_field", decision.argument());
            cited.stream().filter(o -> o.options().contains("ASK:" + decision.argument())).findFirst().ifPresent(o ->
                row.add("answer_lookup",json("step",o.step().name(),"argument",o.argument())));
            row.addProperty("question", "‘" + value(decision.details(), "target") + "’ 문의를 확인하려고 합니다. "
                + ResolutionAgent.QUESTIONS.get(decision.argument()));
            status(row, "WAITING_CUSTOMER", "본인 문의를 구분할 정보 한 가지가 필요합니다.");
            return;
        }
        var basis = investigation.basis(decision, cited);
        // A later model turn is not permission to act on stale source data.
        for (var source : cited) investigation.revalidate(source);
        switch (basis.step()) {
            case READ_PRODUCT_SPEC -> {
                VocIntake.require(ResolutionCompletion.complete(row),"공식 상품 사양이 모두 확인되어야 답을 표시할 수 있습니다");
                JsonArray answers=new JsonArray();
                for (var fact:cited) if(fact.step()==ResolutionAgent.Step.READ_PRODUCT_SPEC && fact.verified())
                    answers.add(ResolutionProduct.answer(row,ResolutionProduct.Attribute.valueOf(fact.argument()),fact.binding()));
                row.add("product_answers",answers);
                assignTeam(row, ResolutionAgent.Team.PRODUCT.label);
                if(row.has("staff_task")) row.getAsJsonObject("staff_task").addProperty("state","REVIEWED");
                status(row,"PRODUCT_ANSWERED","공식 사양을 확인해 같은 문의 화면에 답변을 표시했습니다.");
            }
            case READ_PICKUP -> {
                bindPolicy(row, "PICKUP", basis.binding().getAsJsonObject("policy"));
                applyOrderDecision(row, decision.step(), basis.binding().getAsJsonObject("policy"),
                    basis.binding().getAsJsonObject("order"), basis.binding().getAsJsonObject("pickup"));
            }
            case READ_SHIPMENT -> {
                bindPolicy(row, "SHIPPING", basis.binding().getAsJsonObject("policy"));
                applyOrderDecision(row, decision.step(), basis.binding().getAsJsonObject("policy"),
                    basis.binding().getAsJsonObject("order"), basis.binding().getAsJsonObject("shipment"));
            }
            case READ_REFUND -> {
                var invoice = basis.binding().getAsJsonObject("invoice");
                var payment = basis.binding().getAsJsonObject("payment");
                bindPolicy(row, "REFUND_READ", basis.binding().getAsJsonObject("policy"));
                assignTeam(row, "결제팀");
                row.addProperty("order_id", value(invoice, "order_id"));
                row.addProperty("facts_basis", ReviewLedger.hash(invoice.toString() + "\n" + payment));
                event(row, "REFUND_READ", "반품 정산 원본과 별도 결제 환불 원본이 일치합니다. " + basis.finding());
                ready(row, "안녕하세요. 문의하신 반품 금액을 확인했습니다. " + basis.finding());
            }
            case READ_POLICY -> {
                bindPolicy(row, basis.argument(), basis.binding());
                if (basis.argument().equals("PAYMENT_GUIDANCE")) assignTeam(row, "결제팀");
                event(row, "POLICY_READ", basis.finding());
                ready(row, value(basis.binding(), "guidance"));
            }
            case READ_PAYMENT_RECONCILIATION -> {
                assignTeam(row, "결제팀");
                row.addProperty("facts_basis",basis.proof());
                event(row,"PAYMENT_RECONCILED",basis.finding());
                ready(row,"안녕하세요. 확인한 주문 금액과 해당 주문에 연결된 결제사 매입 금액이 일치합니다. " + basis.finding());
            }
            case SEARCH_OWN_CHECKOUT -> {
                row.addProperty("kind", "CHECKOUT");
                assignTeam(row, "결제팀");
                row.addProperty("facts_basis", basis.proof());
                event(row, "CHECKOUT_READ", basis.finding());
                var gateway = basis.binding().getAsJsonObject("gateway");
                String authorization = gateway.has("authorization") ? switch (value(gateway,"authorization")) {
                    case "AUTHORIZED" -> "이 시도에 대해 결제사의 승인 기록을 확인했습니다. ";
                    case "NOT_AUTHORIZED" -> "결제사 기록에서 이 시도의 승인이 이루어지지 않은 것을 확인했습니다. ";
                    case "DECLINED" -> "결제사 기록에서 이 시도의 승인이 거절된 것을 확인했습니다. ";
                    default -> "";
                } : "";
                ready(row, "안녕하세요. 확인한 결제 시도에서는 카드 본인 인증이 제한 시간 안에 끝나지 않았고, "
                    + "결제사 기록에서 이 시도의 결제 매입은 확인되지 않았습니다. 주문 원본에서도 이 시도에 연결된 주문을 찾지 못했습니다. "
                    + authorization + "다른 시도나 카드사에 남은 별도의 승인 표시는 추가 확인이 필요합니다.");
            }
            default -> throw new IllegalArgumentException("현재 관측으로 이 행동을 실행할 수 없습니다");
        }
        if (row.has("staff_task")) row.getAsJsonObject("staff_task").addProperty("state", "REVIEWED");
    }

    private static void bindPolicy(JsonObject row, String kind, JsonObject policy) {
        row.addProperty("kind", kind);
        row.addProperty("policy_version", value(policy, "version"));
        row.addProperty("policy_basis", VocInboxRunner.digest(policy));
    }

    private static void ready(JsonObject row, String text) {
        VocIntake.require(ResolutionCompletion.complete(row),"미확인 항목이 남아 있어 초안을 준비할 수 없습니다");
        row.addProperty("draft", text);
        status(row, "READY", "고객이 확인할 모든 항목의 근거를 확인해 안내 초안을 준비했습니다.");
    }

    private static void requestPaymentApproval(JsonObject row, ResolutionInvestigation.Lookup observation) {
        assignTeam(row, ResolutionAgent.Team.PAYMENT.label);
        var previous = row.has("staff_task") ? row.getAsJsonObject("staff_task") : new JsonObject();
        if (new JsonPrimitive(observation.proof()).equals(previous.get("evidence_fingerprint")) &&
            new JsonPrimitive("APPROVED").equals(previous.get("state"))) {
            status(row,"HELD","원본을 다시 조회했으며 결제 확인이 필요합니다. 결제 조치는 보류 상태입니다.");
            return;
        }
        var task = json("id", UUID.randomUUID().toString(), "kind","PAYMENT_APPROVAL",
            "target", ResolutionAgent.Team.PAYMENT.label, "assignee", TeamQuestions.ACCOUNTS.get("payment").reviewer(),
            "state","PENDING_APPROVAL","permission","PAYMENT_REVIEW",
            "body", observation.finding() + " 결제팀 권한자가 같은 주문의 매입 기록을 확인하고 재조사 여부를 판단해 주세요.",
            "evidence_fingerprint",observation.proof());
        task.add("evidence",VocIntake.JSON.toJsonTree(List.of(observation.id())));
        row.add("staff_task",task);
        status(row,"WAITING_APPROVAL","동일 주문의 매입 기록에 대해 결제팀 판단을 기다립니다.");
    }

    private static void handoff(JsonObject row, ResolutionAgent.Decision decision, List<ResolutionInvestigation.Lookup> cited) {
        var team = ResolutionAgent.Team.valueOf(decision.argument());
        var review = decision.details();
        var work = new StringJoiner("\n");
        work.add("확인 대상 · " + value(review, "target"));
        work.add("확인 항목 · " + value(review, "check"));
        work.add("확인 이유 · " + value(review, "reason"));
        work.add("고객 원문 · “" + value(review, "quote") + "”");
        work.add("아직 확인하지 못한 자료 · " + value(review, "missing_source"));
        if (row.has("answer")) {
            var answer = row.getAsJsonObject("answer");
            work.add("고객 추가 답변 · " + ResolutionAgent.withoutCardLikeData(value(answer, "value")));
        }
        if (cited.isEmpty()) work.add("조회로 확인한 시스템 원본은 없습니다.");
        else for (var source : cited) work.add(source.id() + " · " + source.source() + " [" + source.status() + "] " + source.finding());
        boolean storeConsultation = team == ResolutionAgent.Team.STORE_OPERATIONS &&
            ResolutionAgent.Team.ORDER.label.equals(value(row, "owner"));
        if (!storeConsultation) assignTeam(row, team.label);
        var task = json("id", UUID.randomUUID().toString(), "target", team.label, "body", work.toString(),
            "state", "WAITING", "permission", "READ_ONLY_REVIEW");
        if (storeConsultation) task.addProperty("consultation", true);
        task.add("review", review);
        task.add("evidence", VocIntake.JSON.toJsonTree(decision.evidence()));
        if (team==ResolutionAgent.Team.PRODUCT) {
            var attributes=cited.stream().filter(o->o.step()==ResolutionAgent.Step.READ_PRODUCT_SPEC&&!o.verified())
                .map(ResolutionInvestigation.Lookup::argument).distinct().toList();
            if(!attributes.isEmpty()) {
                task.add("product_attributes",VocIntake.JSON.toJsonTree(attributes));
                task.addProperty("state","WAITING");
            }
        }
        row.add("staff_task", task);
        status(row, "WAITING_TEAM", team==ResolutionAgent.Team.PRODUCT?
            "상품팀이 선택 옵션의 사양과 기준을 확인 중입니다. 고객이 추가로 제출할 정보는 없습니다.":
            team.label + "에서 원본과 남은 조치를 확인해야 합니다.");
    }

    JsonObject productReport(Actor actor,JsonObject payload) throws Exception {
        VocIntake.fields(payload,"case_identity","task_id","attribute","reference","fingerprint");
        VocIntake.require(!actor.isCustomer()&&actor.team().equals(ResolutionAgent.Team.PRODUCT.label),"상품팀 원본 확인 권한이 필요합니다");
        return change(actor,()->{
            JsonObject row=read(value(payload,"case_identity"));
            requireVisible(row,actor);ResolutionOperations.editable(row);
            var task=VocIntake.object(row.get("staff_task"));
            VocIntake.require(value(task,"id").equals(value(payload,"task_id")),"현재 상품팀 업무가 필요합니다");
            var attribute=ResolutionProduct.Attribute.valueOf(value(payload,"attribute"));
            if (row.has("product_reports")&&row.getAsJsonObject("product_reports").has(attribute.name())) {
                var previous=row.getAsJsonObject("product_reports").getAsJsonObject(attribute.name());
                VocIntake.require(value(previous,"task").equals(value(task,"id")) &&
                    value(previous,"fingerprint").equals(value(payload,"fingerprint")) &&
                    value(previous,"reference").equals(value(payload,"reference")),"이미 접수한 상품 확인과 다릅니다");
                return project(row,actor);
            }
            VocIntake.require(value(row,"status").equals("WAITING_TEAM")&&value(task,"state").equals("WAITING")&&
                task.has("product_attributes")&&task.getAsJsonArray("product_attributes").contains(new JsonPrimitive(attribute.name())),
                "이 업무가 기다리는 상품 사양을 확인해야 합니다");
            var spec=products.independent(row,attribute);
            VocIntake.require(spec!=null&&value(spec,"reference").equals(value(payload,"reference"))&&
                VocInboxRunner.digest(spec).equals(value(payload,"fingerprint")),"배정된 옵션의 최신 독립 원본이 필요합니다");
            if(!row.has("product_reports")) row.add("product_reports",new JsonObject());
            row.getAsJsonObject("product_reports").add(attribute.name(),json("attribute",attribute.name(),"task",value(task,"id"),
                "reference",value(spec,"reference"),"version",value(spec,"version"),"fingerprint",VocInboxRunner.digest(spec)));
            task.addProperty("state","REPORTED");
            event(row,"PRODUCT_REPORT","상품팀이 "+attribute.label+"의 독립 원본 "+value(spec,"reference")+" · "+value(spec,"version")+"을 확인했습니다.");
            enqueue(row,actor);
            return project(row,actor);
        });
    }

    private static int phaseLimit(JsonObject row){
        // Re-reading a confirmed plan is local and consumes no further model calls.
        return row.has("order_plan")&&MultiOrderResolution.applies(row)?12:3;
    }

    JsonObject teamReport(Actor actor, JsonObject payload) throws Exception {
        if (payload.has("decision")) return paymentDecision(actor,payload);
        VocIntake.fields(payload, "case_identity", "task_id", "report");
        String report = value(payload, "report").strip();
        VocIntake.require(!actor.isCustomer() && actor.store() == null && !report.isBlank() && report.length() <= 600,
            "담당 팀의 원본 확인 보고가 필요합니다");
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            requireVisible(row, actor);ResolutionOperations.editable(row);
            var task = VocIntake.object(row.get("staff_task"));
            VocIntake.require(!StaffNotifications.paymentReview(row) || assignedReviewer(row, actor),
                "이 문의에 배정된 개인 판단 권한이 필요합니다");
            VocIntake.require(canReportTask(row, task, actor) &&
                value(task, "id").equals(value(payload,"task_id")), "배정된 팀의 현재 인계 업무가 필요합니다");
            var history=row.has("staff_reports")?row.getAsJsonArray("staff_reports"):new JsonArray();
            if(history.isEmpty()&&row.has("staff_report"))history.add(row.get("staff_report").deepCopy());
            for(var raw:history){
                var prior=raw.getAsJsonObject();
                if(!value(prior,"task_id").equals(value(task,"id")))continue;
                VocIntake.require(value(prior,"report").equals(report)&&value(prior,"team").equals(actor.team()),"이미 다른 보고를 받았습니다");
                return project(row,actor);
            }
            VocIntake.require(value(row,"status").equals("WAITING_TEAM")&&Set.of("WAITING","FOLLOWUP_REQUIRED").contains(value(task,"state")), "보고 대기 상태가 아닙니다");
            VocIntake.require(!actor.isPersonalReviewer() || value(task,"permission").equals("READ_ONLY_REVIEW"), "현재 조회·판단 업무 권한이 필요합니다");
            task.addProperty("state", "REPORTED");
            var recorded = json("task_id", value(task,"id"), "team", actor.team(), "report", report);
            if (actor.isPersonalReviewer()) recorded.addProperty("reviewer", actor.key());
            row.add("staff_report", recorded);
            history.add(recorded.deepCopy());
            row.add("staff_reports",history);
            if(row.has("model_phase")&&WorkLedger.integer(row,"model_phase")>=phaseLimit(row)){
                String message="담당자 보고를 저장했습니다. 자동 재조사 한도에 도달해 담당자 확인이 필요합니다.";
                event(row,"TEAM_REPORT",message);
                status(row,"HELD",message);
                save(row);
                return project(row,actor);
            }
            event(row, "TEAM_REPORT", actor.team() + "의 보고를 받았습니다. 원본에서 다시 확인합니다.");
            enqueue(row, actor);
            return project(row, actor);
        });
    }

    private JsonObject paymentDecision(Actor actor, JsonObject payload) throws Exception {
        VocIntake.fields(payload,"case_identity","task_id","evidence_fingerprint","decision");
        String decision = value(payload,"decision");
        VocIntake.require(Set.of("KEEP_ON_HOLD","REINVESTIGATE").contains(decision),
            "결제팀 지정 담당자의 확인 결정이 필요합니다");
        return change(actor, () -> {
            var row = read(value(payload,"case_identity"));
            requireVisible(row,actor);ResolutionOperations.editable(row);
            var task = VocIntake.object(row.get("staff_task"));
            String fingerprint = value(payload,"evidence_fingerprint");
            VocIntake.require(value(task,"kind").equals("PAYMENT_APPROVAL") && value(task,"id").equals(value(payload,"task_id")) &&
                paymentReviewer(row, task, actor) && value(task,"evidence_fingerprint").equals(fingerprint),
                "같은 문의의 현재 결제팀 판단 요청과 조회 근거가 필요합니다");
            if (task.has("decision")) {
                VocIntake.require(decision.equals(value(task,"decision")),"이미 다른 결정을 받았습니다");
                return project(row,actor);
            }
            VocIntake.require(pendingPaymentDecision(value(row, "status"), task),
                "결제팀 판단 대기 상태가 아닙니다");
            var current = new ResolutionInvestigation(sources,row).observe(
                new ResolutionAgent.Decision(ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION,"NONE",List.of()));
            VocIntake.require(current.verified() && NextAction.bool(current.binding(), "requires_payment_review") &&
                fingerprint.equals(current.proof()), "조회한 원본이 변경되었습니다. 현재 근거를 확인해 주세요");
            task.addProperty("decision",decision);
            task.addProperty("decided_at",Instant.now().toString());
            if (decision.equals("REINVESTIGATE")) {
                task.addProperty("state","APPROVED");
                event(row,"PAYMENT_REVIEW","결제팀의 재조사 결정을 현재 원본에서 확인했습니다.");
                enqueue(row,actor);
            } else {
                task.addProperty("state","HELD");
                status(row,"HELD","결제팀이 현재 매입 기록을 확인하고 조치 보류를 결정했습니다.");
                save(row);
            }
            return project(row,actor);
        });
    }

    private static boolean pendingPaymentDecision(String status, JsonObject task) {
        return status.equals("WAITING_APPROVAL") && value(task, "kind").equals("PAYMENT_APPROVAL") &&
            value(task, "state").equals("PENDING_APPROVAL") && value(task, "permission").equals("PAYMENT_REVIEW");
    }

    private boolean paymentReviewer(JsonObject row, JsonObject task, Actor actor) throws Exception {
        if (StaffNotifications.paymentReview(row)) {
            var member = collaborationMember(row, actor);
            if (row.has("owner_account"))
                return member != null && member.permissions().contains("PAYMENT_REVIEW") &&
                    actor.key().equals(value(row, "owner_account"));
            return (member == null || member.permissions().contains("PAYMENT_REVIEW")) && assignedReviewer(row, actor);
        }
        if(!row.has("crm_source") && actor.isPersonalReviewer()){
            var member=collaborationMember(row,actor);
            return member!=null && collaborationOwner(row,member) && member.permissions().contains("PAYMENT_REVIEW");
        }
        var account = TeamQuestions.ACCOUNTS.get("payment");
        return account.reviewer().equals(actor.key()) && account.team().equals(actor.team()) &&
            value(task, "assignee").equals(actor.key());
    }

    static String refundExplanation(JsonObject refund, JsonObject payment) {
        long price = WorkLedger.integer(refund, "price"), coupon = WorkLedger.integer(refund, "coupon"),
            expected = WorkLedger.integer(refund, "preview_amount"), fee = WorkLedger.integer(refund, "return_fee");
        if (payment == null || !value(refund, "order_id").equals(value(payment, "order_id")) ||
            !value(payment, "status").equals("REFUNDED") || price < 0 || coupon < 0 || fee < 0 || fee > expected ||
            price - coupon != expected || expected - fee != WorkLedger.integer(payment, "amount")) return null;
        return "상품 판매가 " + won(price) + "에서 상품에 배분된 쿠폰 할인 " + won(coupon)
            + "을 반영한 예상액은 " + won(expected) + "입니다. 반품비 " + won(fee)
            + "가 한 번 차감돼 결제 원본에서 " + won(expected - fee) + "이 환불된 것을 확인했습니다.";
    }

    private static String won(long number) { return String.format(Locale.KOREA, "%,d원", number); }

    private ResolutionSources.Search search(JsonObject row) throws Exception {
        return ResolutionInvestigation.orderSearch(sources,row);
    }

    private void applyOrderDecision(JsonObject row, ResolutionAgent.Step selected, JsonObject policy,
                                    JsonObject order, JsonObject source) throws Exception {
        String id = value(order, "id");
        row.addProperty("order_id", id);
        if (selected == ResolutionAgent.Step.REQUEST_STORE) {
            var pickup = source;
            if (pickup == null || !value(order, "payment").equals("APPROVED") ||
                !value(order, "store").equals(value(pickup, "store")) || !value(order, "item").equals(value(pickup, "item")) ||
                !value(order, "size").equals(value(pickup, "size"))) {
                status(row, "HELD", "결제 승인과 해당 주문의 매장 원본을 함께 확인할 수 없습니다.");
                return;
            }
            int stock = WorkLedger.integer(pickup, "available_stock");
            boolean reserved = NextAction.bool(pickup, "reserved");
            Instant earliest = Instant.parse(value(pickup, "earliest_at"));
            event(row, "PICKUP_READ", "주문 원본 결제 승인, 매장 재고 원본 " + stock + "개, 해당 주문 확보 "
                + (reserved ? "확인" : "미확인") + ", 전산상 가능 시각 " + displayTime(earliest) + ".");
            if (stock < 0 || !reserved && stock == 0) {
                status(row, "HELD", "해당 주문을 확보하지 못했고 가용 재고도 확인되지 않아 수령을 안내할 수 없습니다.");
                return;
            }
            String receipt = value(pickup, "store_receipt"), dispatch = value(pickup, "platform_dispatch");
            boolean visible = NextAction.bool(pickup, "pickup_visible");
            event(row, "PICKUP_READ", "매장 접수증 " + receipt + ", 본사 전송 기록 " + (dispatch.equals("TIMEOUT") ? "시간 초과" : dispatch)
                + ", 픽업 목록 표시 " + (visible ? "확인" : "미확인") + ". 이 처리 유형에는 주문 재전송 조치가 없습니다.");
            row.addProperty("store", value(pickup, "store"));
            row.addProperty("pickup_basis", VocInboxRunner.digest(pickup));
            row.addProperty("draft", "안녕하세요. 문의하신 주문의 결제 승인을 확인했습니다. "
                + value(pickup, "store") + "에서 실제 준비를 확인한 뒤 최종 수령 시각을 안내드리겠습니다.");
            row.add("task", json("id", UUID.randomUUID().toString(), "target", value(pickup, "store"),
                "body", "문의 원문과 매장 조회 근거를 확인해 주세요. 해당 주문을 실제로 확보했으면 최종 픽업 시각을 입력해 가상 고객에게 안내해 주세요."));
            status(row, "WAITING_STORE", "매장에서 실제 확보 여부와 최종 픽업 시각을 확인해야 합니다.");
            return;
        }

        assignTeam(row, "배송팀");
        JsonObject shipment = source;
        if (shipment == null) {
            status(row, "HELD", "배송사 원본에서 운송장과 배송 상태를 확인하지 못했습니다.");
            return;
        }
        row.addProperty("facts_basis", VocInboxRunner.digest(shipment));
        String tracking = value(shipment, "tracking"), state = value(shipment, "status");
        event(row, "SHIPMENT_READ", "배송사 원본 확인 · 운송장 " + tracking + " · " + state + ".");
        if (selected == ResolutionAgent.Step.DRAFT && state.equals("IN_TRANSIT")) {
            ready(row, "안녕하세요. 배송사 원본에서 문의하신 주문이 이동 중인 것을 확인했습니다.");
        } else if (selected == ResolutionAgent.Step.REQUEST_CARRIER_TRACE && state.equals("OVERDUE")
            && NextAction.bool(policy, "allow_trace")) {
            row.add("operation", json("kind", "CARRIER_TRACE", "order_id", id, "tracking", tracking));
            status(row, "RESULT_UNKNOWN", "배송 조회 요청의 접수 결과를 확인 중입니다.");
            save(row);
            completeOperation(row, true);
        } else {
            status(row, "HELD", "확인한 배송 상태에 적용할 자동 조치가 없습니다.");
        }
    }

    static String displayTime(Instant at) {
        return java.time.format.DateTimeFormatter.ofPattern("M월 d일 HH:mm").withZone(ResolutionSources.SEOUL).format(at);
    }

    private boolean canRequestOrderReference(JsonObject row, Actor actor) throws Exception {
        return canPublicReply(row, actor) && !row.has("crm_source") &&
            !ResolutionAgent.reportedMissingOrderReference(value(row,"body")) &&
            Set.of("WAITING_TEAM", "HELD").contains(value(row, "status")) &&
            !value(row, "customer").startsWith("guest:") && !row.has("order_id") && !row.has("answer") &&
            !ResolutionProduct.origin(row).has("order_id") && row.has("model_phase") && WorkLedger.integer(row, "model_phase") < 3;
    }

    JsonObject requestOrderReference(Actor actor, JsonObject payload) throws Exception {
        VocIntake.fields(payload, "case_identity");
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            requireVisible(row, actor);ResolutionOperations.editable(row);
            if (canPublicReply(row, actor) && value(row, "status").equals("WAITING_CUSTOMER") &&
                new JsonPrimitive(true).equals(row.get("staff_order_reference_requested"))) return project(row, actor);
            VocIntake.require(canRequestOrderReference(row, actor), "현재 담당 팀의 주문번호 확인 요청 권한이 필요합니다");
            row.addProperty("staff_order_reference_requested", true);
            row.addProperty("question_field", "order_reference");
            row.addProperty("question", "어떤 주문의 상품인지 확인할 수 있도록 주문번호를 입력해 주세요.");
            row.add("answer_lookup", json("step", "SEARCH_OWN_ORDER", "argument", "NONE"));
            event(row, "STAFF_ORDER_REFERENCE_REQUEST", actor.team() + "이 고객에게 주문번호를 요청했습니다.");
            status(row, "WAITING_CUSTOMER", "고객의 주문번호를 기다리고 있습니다.");
            save(row);
            return project(row, actor);
        });
    }

    JsonObject answer(Actor actor, JsonObject payload) throws Exception {
        VocIntake.fields(payload, "case_identity", "answer");
        String answer = value(payload, "answer").strip();
        VocIntake.require(actor.isCustomer() && !answer.isBlank() && answer.length() <= 100, "질문에 대한 가상 고객 답변이 필요합니다");
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            requireVisible(row, actor);ResolutionOperations.editable(row);
            if (row.has("answer")) {
                VocIntake.require(answer.equals(value(row.getAsJsonObject("answer"), "value")), "이 문의는 이미 다른 답변을 받았습니다");
                if (value(row, "status").equals("RECEIVED")) enqueue(row, actor);
                return project(row, actor);
            }
            VocIntake.require(value(row, "status").equals("WAITING_CUSTOMER"), "현재 고객 답변 대기 상태가 아닙니다");
            String field = value(row, "question_field");
            if (new JsonPrimitive(true).equals(row.get("staff_order_reference_requested")) ||
                "order_reference".equals(field) && row.has("portal_order_issue")) {
                VocIntake.require(answer.matches("[A-Za-z0-9-]{3,64}") &&
                    ResolutionAgent.withoutCardLikeData(answer).equals(answer) &&
                    sources.ownOrder(actor.customer(), answer) != null, "내 주문에서 확인할 수 있는 주문번호를 입력해 주세요.");
            }
            if (row.has("crm_source")) {
                VocIntake.require(!answer.codePoints().anyMatch(Character::isISOControl)
                    && (!field.equals("order_reference") || answer.matches("[A-Za-z0-9-]{3,64}"))
                    && (!field.equals("attempt_period") || answer.matches("\\d{2}-\\d{2} \\d{2}:\\d{2}"))
                    && ResolutionAgent.withoutCardLikeData(answer).equals(answer), "문의에서 요청한 비민감 확인 단서 한 가지가 필요합니다");
            }
            row.add("answer", json("field", field, "value", answer));
            event(row, "CUSTOMER_REPLY", "요청한 한 가지 단서에 대한 답변을 받았습니다.");
            enqueue(row, actor);
            return project(row, actor);
        });
    }

    JsonObject finish(Actor actor, JsonObject payload) throws Exception {
        VocIntake.require(!actor.isPersonalReviewer(), "개인 판단 권한은 고객 안내를 포함하지 않습니다");
        VocIntake.fields(payload, "case_identity", "task_id", "basis", "pickup_at", "draft_version");
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            requireVisible(row, actor);ResolutionOperations.editable(row);
            VocIntake.require(!row.has("reopened_at"),"재개한 문의의 안내는 같은 문의의 공개 답변으로 등록해 주세요");
            VocIntake.require(!row.has("crm_subject"), "Salesforce 문의의 고객 안내는 기존 문의 창구에서 진행합니다");
            String task = value(payload, "task_id");
            boolean store = actor.store() != null;
            VocIntake.require(!actor.isCustomer() && (store ? actor.store().equals(value(row, "store")) &&
                task.equals(value(row.getAsJsonObject("task"), "id")) : actor.team().equals(value(row, "owner")) &&
                task.equals(value(row, "id"))), "대상 업무 담당자만 고객 안내를 진행할 수 있습니다");
            String submittedBasis = value(payload, "basis");
            JsonElement at = payload.get("pickup_at");
            if (row.has("operation") && value(row.getAsJsonObject("operation"), "kind").equals("CUSTOMER_GUIDANCE")) {
                var op = row.getAsJsonObject("operation");
                VocIntake.require(actor.key().equals(value(op, "actor")) && at.equals(op.get("pickup_at")) &&
                    submittedBasis.equals(value(op, "basis")) && op.get("draft_version").equals(payload.get("draft_version")), "이미 다른 안내를 기록한 문의입니다");
                if (!value(row, "status").equals("GUIDANCE_SENT")) {
                    completeOperation(row, false);
                    save(row);
                }
                return project(row, actor);
            }
            VocIntake.require(value(row, "status").equals(store ? "WAITING_STORE" : "READY")
                && submittedBasis.equals(basis(row)) && (store ? ResolutionCompletion.onlyStorePending(row) :
                    ResolutionCompletion.complete(row)), "근거, 완료 조건 또는 초안 버전이 변경되었습니다");
            requireCurrentSources(row);
            JsonObject draft = draftProjection(row, false);
            VocIntake.require(draft.get("version").equals(payload.get("draft_version")), "현재 초안 버전을 다시 확인해 주세요");
            String text = value(draft, "text");
            if (store) {
                Instant finalTime = Instant.parse(VocIntake.text(at));
                var current = sources.pickup(value(row, "order_id"));
                VocIntake.require(current != null && value(row, "pickup_basis").equals(VocInboxRunner.digest(current)),
                    "매장 원본이 변경되었습니다. 최신 근거 확인이 필요합니다");
                var matches = ResolutionInvestigation.matchingOrders(sources, row, search(row));
                VocIntake.require(matches.size() == 1 && value(row, "order_id").equals(value(matches.getFirst(), "id"))
                    && value(matches.getFirst(), "payment").equals("APPROVED"), "현재 주문 또는 결제 승인을 확인하지 못했습니다");
                VocIntake.require(!finalTime.isBefore(Instant.parse(value(current, "earliest_at"))) &&
                    !finalTime.isBefore(Instant.now()) && finalTime.atZone(ResolutionSources.SEOUL).toLocalDate()
                        .equals(ResolutionRevisions.asOf(row).atZone(ResolutionSources.SEOUL).toLocalDate()),
                    "문의 당일의 전산 가능 시각 이후로 최종 픽업 시각을 입력해 주세요");
                ResolutionCompletion.confirmStore(row.getAsJsonArray("completion_check"));
                VocIntake.require(ResolutionCompletion.complete(row),"아직 확인하지 못한 문의 항목이 있습니다");
                event(row, "STORE_REPLY", actor.author() + "가 해당 주문 확보 및 최종 수령 시각 " + displayTime(finalTime) + "을 보고했습니다.");
                text = "안녕하세요. " + actor.store() + "에서 문의하신 주문을 확보했다고 확인했습니다. "
                    + displayTime(finalTime) + "부터 수령하실 수 있습니다.";
            } else {
                VocIntake.require(at.isJsonNull(), "픽업 시각은 매장 작업에만 입력합니다");
                if (row.has("operation") && row.getAsJsonObject("operation").has("verified_receipt"))
                    row.add("carrier_receipt",row.getAsJsonObject("operation").get("verified_receipt"));
            }
            row.add("operation", json("kind", "CUSTOMER_GUIDANCE", "actor", actor.key(), "basis", submittedBasis,
                "text", text));
            row.getAsJsonObject("operation").add("pickup_at", at);
            row.getAsJsonObject("operation").add("draft_version", payload.get("draft_version"));
            status(row, "RESULT_UNKNOWN", "가상 고객함의 안내 수신 여부를 확인 중입니다.");
            save(row);
            completeOperation(row, true);
            save(row);
            return project(row, actor);
        });
    }

    private void requireCurrentSources(JsonObject row) throws Exception {
        String kind = value(row, "kind");
        if(kind.equals(MultiOrderResolution.KIND)){MultiOrderResolution.revalidate(sources,row);return;}
        if (kind.equals("CHECKOUT")) {
            var decision = new ResolutionAgent.Decision(ResolutionAgent.Step.SEARCH_OWN_CHECKOUT, "NONE", List.of());
            var latest = new ResolutionInvestigation(sources, row).observe(decision);
            VocIntake.require(latest.verified() && latest.proof().equals(value(row, "facts_basis")),
                "결제사 원본이 변경되었습니다. 최신 근거 확인이 필요합니다");
            return;
        }
        var policy = sources.policy(kind);
        VocIntake.require(policy != null && VocInboxRunner.digest(policy).equals(value(row, "policy_basis")),
            "업무 기준이 변경되었습니다. 최신 근거 확인이 필요합니다");
        if (kind.equals("SHIPPING")) {
            var shipment = sources.shipment(value(row, "order_id"));
            VocIntake.require(shipment != null && VocInboxRunner.digest(shipment).equals(value(row, "facts_basis")),
                "배송 원본이 변경되었습니다. 최신 근거 확인이 필요합니다");
        } else if (kind.equals("REFUND_READ")) {
            var matches = ResolutionInvestigation.matchingRefunds(sources, row);
            VocIntake.require(matches.size() == 1, "현재 반품 원본이 변경되었습니다");
            var refund = matches.getFirst();
            var payment = sources.refundPayment(value(refund, "refund_id"));
            VocIntake.require(payment != null && ReviewLedger.hash(refund.toString() + "\n" + payment).equals(value(row, "facts_basis")),
                "환불 원본이 변경되었습니다. 최신 근거 확인이 필요합니다");
        }
    }

    private void completeOperation(JsonObject row, boolean dispatch) throws Exception {
        active();
        var op = row.getAsJsonObject("operation");
        boolean trace = value(op, "kind").equals("CARRIER_TRACE");
        var readback = trace ? sources.trace(value(op, "order_id"), value(op, "tracking"), dispatch)
            : sources.guide(value(row, "id"), value(row, "customer"), value(op, "text"), dispatch);
        if (!readback.verified()) {
            status(row, "RESULT_UNKNOWN", "시스템 수신 기록과 요청 내용이 일치하지 않아 결과 확인을 보류했습니다.");
            return;
        }
        op.add("verified_receipt", readback.record());
        if (trace) {
            if (ResolutionCompletion.complete(row)) ready(row,
                "안녕하세요. 배송사 기록에서 배송 지연을 확인했고 위치 확인 요청이 접수됐습니다.");
            else status(row,"WAITING_EXTERNAL","가상 배송사함이 조회 요청을 받았습니다. 요청하신 배송 위치나 도착 시각은 아직 확인하지 못했습니다.");
        } else {
            row.addProperty("draft", value(op, "text"));
            status(row, "GUIDANCE_SENT", "별도 가상 고객함에서 같은 문의의 안내 수신을 확인했습니다."
                + (row.has("carrier_receipt") ? " 배송 위치는 확인 대기입니다." : ""));
        }
    }

    JsonObject recheck(Actor actor, JsonObject payload) throws Exception {
        VocIntake.require(!actor.isPersonalReviewer(), "개인 판단 권한은 조치 재확인을 포함하지 않습니다");
        VocIntake.fields(payload, "case_identity");
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            requireVisible(row, actor);
            VocIntake.require(!actor.isCustomer() && (value(row,"status").equals("RESULT_UNKNOWN")||row.has("source_pending")&&optional(row.getAsJsonObject("source_pending"),"prior_status").equals("RESULT_UNKNOWN")) && row.has("operation"),
                "재확인이 필요한 기존 조치가 없습니다");
            var op = row.getAsJsonObject("operation");
            if (value(op, "kind").equals("CUSTOMER_GUIDANCE")) {
                VocIntake.require(actor.key().equals(value(op, "actor")), "처음 안내한 담당자만 결과를 재확인할 수 있습니다");
            } else {
                VocIntake.require(actor.team().equals(value(row, "owner")), "현재 담당 팀만 조치를 재확인할 수 있습니다");
            }
            completeOperation(row, false);
            if(row.has("source_pending")){row.getAsJsonObject("source_pending").addProperty("prior_status",value(row,"status"));status(row,"HELD","이전 조치의 수신 결과를 확인했습니다. 보존한 문의 변경과 주문 대상을 확인해 주세요.");}
            save(row);
            return project(row, actor);
        });
    }

    private static boolean isStoreConsultant(JsonObject task, Actor actor) {
        return !actor.isCustomer() && actor.store() == null && new JsonPrimitive(true).equals(task.get("consultation")) &&
            ResolutionAgent.Team.STORE_OPERATIONS.label.equals(actor.team()) && actor.team().equals(value(task, "target"));
    }

    private static boolean canReportTask(JsonObject row, JsonObject task, Actor actor) {
        return !actor.isCustomer() && actor.store() == null && !task.has("product_attributes") && !task.has("kind") &&
            actor.team().equals(value(task, "target")) &&
            (actor.team().equals(value(row, "owner")) || isStoreConsultant(task, actor));
    }

    private boolean visible(JsonObject row, Actor actor) throws Exception {
        if (actor.key().equals("crm-intake")) return row.has("crm_subject");
        if(!actor.isCustomer() && actor.store()==null && row.has("engine_binding") && ResolutionEngineBridge.reviewer(root,row,actor.key()))return true;
        if(actor.isCustomer()&&row.has("source_missing"))return false;
        if(actor.isCustomer()&&row.has("source_pending")&&row.has("crm_source") &&
            !actor.customer().equals(sources.salesforceCustomer(ResolutionRevisions.source(row.getAsJsonObject("source_pending").getAsJsonObject("record")))))return false;
        if (actor.isCustomer()) return actor.customer().equals(value(row, "customer")) &&
            (!row.has("crm_subject") || ResolutionInvestigation.salesforceOwner(sources,row));
        if (row.has("staff_task") && isStoreConsultant(row.getAsJsonObject("staff_task"), actor)) {
            String state = value(row.getAsJsonObject("staff_task"), "state");
            if (state.equals("WAITING") || state.equals("REPORTED")) return true;
        }
        if (actor.isPersonalReviewer()) {
            var member = collaborationMember(row, actor);
            return assignedReviewer(row, actor) || member != null && CaseStaffAccess.participant(row, member);
        }
        if (actor.store() != null && row.has("store")) return actor.store().equals(value(row, "store"));
        return actor.team().equals(value(row, "owner"));
    }

    private void requireVisible(JsonObject row, Actor actor) throws Exception {
        VocIntake.require(visible(row, actor), "현재 계정의 문의 범위 밖입니다");
    }

    JsonObject related(Actor actor,JsonObject payload) throws Exception {
        current(actor);VocIntake.fields(payload,"order_id");
        String order=value(payload,"order_id");var minimum=new JsonArray();
        for(var raw:list(actor).getAsJsonArray("cases")) {
            var row=raw.getAsJsonObject();String linked=optional(row,"order_id");
            if(linked.isEmpty())linked=optional(row.getAsJsonObject("origin_context"),"order_id");
            if(linked.isEmpty())continue;
            var entry=json("case_identity",value(row,"case_identity"),"inquiry_id",value(row,"case_identity"),
                "order_id",linked,"subject",value(row,"subject"),"status",value(row,"case_state").equals("OPEN")?value(row,"status"):value(row,"case_state"),
                "reported_at",value(row,"received_at"));
            entry.addProperty("detail_available",true);minimum.add(entry);
        }
        VocIntake.require(minimum.asList().stream().anyMatch(r->order.equals(value(r.getAsJsonObject(),"order_id"))),"권한 있는 같은 주문 문의가 필요합니다");
        return RelatedInquiryLookup.select(minimum,order);
    }

    private boolean lifecycleOwner(JsonObject row,Actor actor) throws Exception {
        if(actor.isCustomer() || actor.store()!=null || !visible(row,actor) || !actor.team().equals(value(row,"owner")))return false;
        if(!actor.isPersonalReviewer())return true;
        var member=collaborationMember(row,actor);
        return member!=null && collaborationOwner(row,member) && eligibleStaff(row,member);
    }

    JsonObject lifecycle(Actor actor,JsonObject payload) throws Exception {
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));requireVisible(row,actor);
            VocIntake.require(lifecycleOwner(row,actor),"현재 문의 담당자만 마감·재개·결과 기록을 처리할 수 있습니다");
            if(!ResolutionOperations.duplicate(row,actor.key(),payload) && value(payload,"action").equals("CLOSE_RESOLVED")) {
                if(row.has("engine_binding"))ResolutionEngineBridge.verifyCurrent(root,row);
                else if(row.has("kind"))requireCurrentSources(row);
                else if(row.has("facts_basis")) {
                    var latest=new ResolutionInvestigation(sources,row).observe(new ResolutionAgent.Decision(ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION,"NONE",List.of()));
                    VocIntake.require(latest.verified() && latest.proof().equals(value(row,"facts_basis")),"현재 결제 원본을 다시 확인해 주세요");
                }
                if(row.has("product_answers")) for(var raw:row.getAsJsonArray("product_answers")) {
                    var answer=raw.getAsJsonObject();
                    var attribute=Arrays.stream(ResolutionProduct.Attribute.values()).filter(a->a.label.equals(value(answer,"attribute"))).findFirst().orElseThrow();
                    var current=products.confirmed(row,attribute);
                    VocIntake.require(current!=null && ResolutionProduct.answer(row,attribute,current).equals(answer),"상품 원본이 변경되었습니다. 다시 확인해 주세요");
                }
            }
            ResolutionOperations.apply(root,row,actor.key(),payload);save(row);return project(row,actor);
        });
    }

    JsonObject recover(Actor actor,JsonObject payload) throws Exception {
        VocIntake.fields(payload,"case_identity","id","basis");
        String requestId=value(payload,"id");VocIntake.require(UUID.fromString(requestId).toString().equals(requestId),"복구 요청 번호 필요");
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));requireVisible(row,actor);
            VocIntake.require(lifecycleOwner(row,actor),"현재 문의 담당자만 중단된 조사를 재개할 수 있습니다");
            if(row.has("recovery_history"))for(var raw:row.getAsJsonArray("recovery_history")) {
                var prior=raw.getAsJsonObject();if(!value(prior,"id").equals(requestId))continue;
                VocIntake.require(value(prior,"actor").equals(actor.key()) && prior.get("request").equals(payload),"기존 복구 요청의 내용이 다릅니다");
                return project(row,actor);
            }
            ResolutionOperations.editable(row);
            VocIntake.require(value(payload,"basis").equals(ResolutionOperations.basis(row)),"복구 대상의 진행이 변경되었습니다");
            if(new JsonPrimitive(true).equals(row.get("reopen_pending")) && row.has("operation")) {
                var operation=row.getAsJsonObject("operation");
                if(value(operation,"kind").equals("CUSTOMER_GUIDANCE") && operation.has("verified_receipt")) {
                    var receipt=sources.guidance(value(row,"id"),value(row,"customer"));
                    VocIntake.require(receipt!=null && receipt.equals(operation.get("verified_receipt")),"기존 안내의 수신 기록을 먼저 확인해야 합니다");
                    if(!row.has("prior_operations"))row.add("prior_operations",new JsonArray());
                    row.getAsJsonArray("prior_operations").add(operation.deepCopy());row.remove("operation");
                }
            }
            VocIntake.require(!row.has("operation") && (Set.of("INVESTIGATING","RECEIVED","HELD").contains(value(row,"status")) || new JsonPrimitive(true).equals(row.get("reopen_pending"))),
                "기존 외부 조치가 있으면 같은 수신 기록부터 확인해야 합니다");
            var event=json("id",requestId,"actor",actor.key(),"at",Instant.now().toString());event.add("request",payload.deepCopy());
            if(!row.has("recovery_history"))row.add("recovery_history",new JsonArray());row.getAsJsonArray("recovery_history").add(event);
            enqueue(row,actor);return project(row,actor);
        });
    }

    int recoverPending(Actor actor) throws Exception {
        int scheduled=0;
        for(var raw:list(actor).getAsJsonArray("cases")) {
            var row=read(value(raw.getAsJsonObject(),"case_identity"));
            if(row.has("source_hold"))continue;
            if(!lifecycleOwner(row,actor) || ResolutionOperations.closed(row) || ResolutionOperations.stopped(row) || row.has("operation") ||
                !(Set.of("RECEIVED","INVESTIGATING").contains(value(row,"status")) || value(row,"status").equals("HELD") && new JsonPrimitive(true).equals(row.get("interrupted_investigation"))))continue;
            try {
                if(adapter.mode().equals(ResolutionAgent.CODE) && ResolutionEngineBridge.route(root,row,sources)==null)continue;
                recover(actor,json("case_identity",value(row,"id"),"id",UUID.randomUUID().toString(),"basis",ResolutionOperations.basis(row)));scheduled++;
            }catch(IllegalArgumentException held) { /* A live lease, revoked policy or exhausted budget is not bypassed. */ }
        }
        return scheduled;
    }

    private static String basis(JsonObject row) {
        if (!row.has("collaboration_comments") && !row.has("collaboration_transfer") &&
            !row.has("collaboration_transfer_history")) return ReviewLedger.hash(row.toString());
        var evidence = row.deepCopy();
        evidence.remove("collaboration_comments");
        evidence.remove("collaboration_transfer");
        evidence.remove("collaboration_transfer_history");
        return ReviewLedger.hash(evidence.toString());
    }

    private CaseStaffAccess.Member collaborationMember(JsonObject row, Actor actor) throws Exception {
        if(!actor.isPersonalReviewer())return null;
        var member=CaseStaffAccess.load(root).get(actor.key());
        if(member!=null && member.role()!=CaseStaffAccess.Role.STAFF)return member;
        boolean crmIntake = row.has("auto_intake") && NextAction.bool(row, "auto_intake") && row.has("crm_subject");
        // An explicit manager handoff enables the same roster boundaries for a manually imported Case.
        boolean managedCrmIntake = row.has("crm_subject") && row.has("management_history") &&
            !row.getAsJsonArray("management_history").isEmpty();
        boolean portalIntake = Boolean.getBoolean("voc.console.staff-collaboration") && !row.has("crm_subject");
        boolean manualCrmReply = salesforceReplyWriter!=null && crmReplyNeedsWriter(row) && row.has("crm_subject") &&
            member!=null && collaborationOwner(row,member);
        return crmIntake || managedCrmIntake || portalIntake || manualCrmReply ? member : null;
    }

    private static void assignTeam(JsonObject row, String team) {
        if (!team.equals(value(row, "owner"))) row.remove("owner_account");
        row.addProperty("owner", team);
    }

    private static boolean collaborationOwner(JsonObject row, CaseStaffAccess.Member member) {
        return member.team().equals(value(row, "owner")) &&
            (!row.has("owner_account") || member.account().equals(value(row, "owner_account")));
    }

    private static boolean collaborationEditable(JsonObject row) {
        return !value(row, "status").equals("INVESTIGATING") && !ResolutionOperations.closed(row) && !ResolutionOperations.stopped(row);
    }

    private static boolean eligibleStaff(JsonObject row, CaseStaffAccess.Member member) {
        if(member.administrator())return presentationAdminAssigned(row,member);
        return !value(row, "status").equals("WAITING_APPROVAL") || member.permissions().contains("PAYMENT_REVIEW");
    }
    private static boolean presentationAdminAssigned(JsonObject row,CaseStaffAccess.Member member){
        return member!=null&&member.administrator()&&row.has("crm_source")&&!row.has("timesale_salesforce")&&new JsonPrimitive(true).equals(row.get("synthetic"))&&
            new JsonPrimitive(true).equals(row.get("presentation_admin_assigned"))&&member.account().equals(optional(row,"owner_account"));
    }
    private static boolean crmReplyNeedsWriter(JsonObject row){return (row.has("crm_source")||row.has("salesforce_case"))&&!row.has("timesale_salesforce");}
    private String customerDraftOriginal(JsonObject row)throws Exception{
        if(crmReplyNeedsWriter(row)){var writer=salesforceReplyWriter;return writer==null?optional(row,"customer_reply_draft"):writer.customerDraft(row.deepCopy());}return value(row,"draft");
    }

    private JsonObject managementView(JsonObject row,CaseStaffAccess.Member manager) throws Exception {
        var result=json("role",manager.role().name(),"role_label",manager.role().label,"basis",basis(row));
        var assigned=new JsonArray();var transferred=new JsonArray();
        for(var target:CaseStaffAccess.load(root).values().stream().sorted(Comparator.comparing(CaseStaffAccess.Member::account)).toList()) {
            if(!eligibleStaff(row,target))continue;
            var option=json("account",target.account(),"team",target.team(),"display_name",target.displayName(),"role_label",target.role().label);
            if(target.team().equals(value(row,"owner")))assigned.add(option);
            else if(manager.administrator())transferred.add(option);
        }
        var transfer=CaseTransfer.current(row);
        boolean editable=collaborationEditable(row) && (transfer==null || !value(transfer,"status").equals("PENDING"));
        result.addProperty("can_assign",editable && !assigned.isEmpty());
        result.addProperty("can_transfer",editable && !transferred.isEmpty());
        result.add("assign_targets",assigned);result.add("transfer_targets",transferred);
        result.add("history",row.has("management_history")?row.get("management_history").deepCopy():new JsonArray());
        return result;
    }

    JsonObject manage(Actor actor,JsonObject payload) throws Exception {
        String action=value(payload,"action");
        VocIntake.fields(payload,action.equals("TRANSFER")?new String[]{"case_identity","id","basis","action","to_account","reason","due_at"}:
            new String[]{"case_identity","id","basis","action","to_account","reason"});
        VocIntake.require(Set.of("ASSIGN","TRANSFER").contains(action),"관리 동작 확인 필요");
        String request=value(payload,"id"),reason=value(payload,"reason").strip();
        VocIntake.require(UUID.fromString(request).toString().equals(request) && !reason.isEmpty() && reason.length()<=500,"배정 이유와 요청 식별자 필요");
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));
            var manager=collaborationMember(row,actor);
            VocIntake.require(manager!=null && manager.manages(row),"현재 관리자 또는 해당 팀장 권한이 필요합니다");
            var history=row.has("management_history")?row.getAsJsonArray("management_history"):new JsonArray();
            String signature=VocInboxRunner.digest(payload);
            for(var raw:history) {
                var old=raw.getAsJsonObject();
                if(value(old,"id").equals(request)) {
                    VocIntake.require(value(old,"account").equals(actor.key()) && value(old,"request_digest").equals(signature),"기존 관리 요청과 내용이 다릅니다");
                    return project(row,actor);
                }
            }
            VocIntake.require(value(payload,"basis").equals(basis(row)),"문의 진행이 바뀌었습니다. 최신 진행 확인 후 다시 배정해 주세요");
            var access=managementView(row,manager);
            var recipient=CaseStaffAccess.load(root).get(value(payload,"to_account"));
            VocIntake.require(recipient!=null && eligibleStaff(row,recipient),"현재 문의를 담당할 권한이 있는 직원이 필요합니다");
            String oldTeam=value(row,"owner"),oldAccount=optional(row,"owner_account");
            if(action.equals("ASSIGN")) {
                VocIntake.require(NextAction.bool(access,"can_assign") && recipient.team().equals(oldTeam),"같은 팀의 배정 가능한 직원이 필요합니다");
                row.addProperty("owner_account",recipient.account());
            } else {
                VocIntake.require(manager.administrator() && NextAction.bool(access,"can_transfer") && !recipient.team().equals(oldTeam),"전체 관리자만 다른 팀에 이관을 요청할 수 있습니다");
                CaseTransfer.requestManaged(row,manager.account(),manager.team(),recipient.account(),recipient.team(),
                    json("case_identity",value(row,"id"),"id",request,"to_account",recipient.account(),"due_at",value(payload,"due_at")));
            }
            var entry=json("id",request,"account",actor.key(),"author",actor.author(),"role",manager.role().name(),
                "action",action,"from_team",oldTeam,"from_account",oldAccount,"to_team",recipient.team(),"to_account",recipient.account(),
                "to_name",recipient.displayName(),
                "reason",reason,"at",Instant.now().toString(),"request_digest",signature);
            history.add(entry);row.add("management_history",history);
            event(row,"MANAGEMENT",manager.role().label+" "+actor.author()+" · "+(action.equals("ASSIGN")?"담당자 배정":"다른 팀 이관 요청")+" · "+reason);
            save(row);return project(row,actor);
        });
    }

    private static boolean listedTarget(JsonArray targets, String account) {
        return targets.asList().stream().anyMatch(raw -> value(raw.getAsJsonObject(), "account").equals(account));
    }

    private JsonObject collaborationView(JsonObject row, CaseStaffAccess.Member member) throws Exception {
        var members = CaseStaffAccess.load(root);
        var targets = CaseStaffAccess.mentionTargets(row, members);
        var teamTargets = new TreeSet<String>();
        boolean owner = collaborationOwner(row, member);
        if (owner) for (var target : members.values())
            if (!target.team().equals(member.team())) teamTargets.add(target.team());
        boolean editable = collaborationEditable(row);
        var data = new JsonObject();
        var comments = CaseConversation.comments(row);
        data.add("comments", comments);
        data.add("team_targets", VocIntake.JSON.toJsonTree(teamTargets));
        var otherTargets = new JsonArray();
        for (var target : targets)
            if (!value(target.getAsJsonObject(), "account").equals(member.account())) otherTargets.add(target);
        data.add("person_targets", otherTargets);
        data.addProperty("can_comment", editable);
        data.addProperty("can_request_transfer", editable && owner && !otherTargets.isEmpty());
        boolean mentioned = comments.asList().stream().map(JsonElement::getAsJsonObject).anyMatch(comment ->
            member.account().equals(optional(comment, "target_account")) || member.team().equals(optional(comment, "target_team")));
        data.addProperty("mentioned", mentioned);
        var transfer = CaseTransfer.current(row);
        if (transfer != null) {
            data.add("transfer", transfer);
            var recipient=members.get(value(transfer,"to_account"));
            if(recipient!=null)data.addProperty("transfer_recipient",recipient.displayName());
            boolean pending = value(transfer, "status").equals("PENDING");
            data.addProperty("can_accept_transfer", editable && pending &&
                member.account().equals(value(transfer, "to_account")) && eligibleStaff(row, member));
            if (pending) data.addProperty("can_request_transfer", false);
        }
        return data;
    }

    private static String optional(JsonObject object, String key) {
        var entry = object.get(key);
        if (entry == null || entry.isJsonNull()) return "";
        VocIntake.require(entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString(), "문자열 입력이 필요합니다");
        return entry.getAsString();
    }

    JsonObject collaborate(Actor actor, String action, JsonObject payload) throws Exception {
        return change(actor, () -> {
            var row = read(value(payload, "case_identity"));
            var member = collaborationMember(row, actor);
            VocIntake.require(member != null && collaborationEditable(row) && CaseStaffAccess.participant(row, member),
                "현재 이 문의의 협업 권한이 필요합니다");
            var access = collaborationView(row, member);
            var members = CaseStaffAccess.load(root);
            switch (action) {
                case "comment" -> {
                    String team = optional(payload, "target_team"), person = optional(payload, "target_account");
                    VocIntake.require(team.isEmpty() || VocIntake.array(access, "team_targets").contains(new JsonPrimitive(team)),
                        "현재 문의에서 태그할 수 있는 팀이 필요합니다");
                    VocIntake.require(person.isEmpty() || listedTarget(VocIntake.array(access, "person_targets"), person),
                        "현재 문의에 필요한 권한을 가진 개인만 태그할 수 있습니다");
                    CaseConversation.post(row, actor.key(), actor.team(), actor.author(), payload);
                }
                case "transfer-request" -> {
                    String target = value(payload, "to_account");
                    var recipient = members.get(target);
                    VocIntake.require(collaborationOwner(row, member) && recipient != null &&
                        listedTarget(VocIntake.array(access, "person_targets"), target) && eligibleStaff(row, recipient),
                        "이관하려면 현재 담당자와 대상자의 권한이 필요합니다");
                    CaseTransfer.request(row, actor.key(), actor.team(), target, recipient.team(), payload);
                }
                case "transfer-decision" -> {
                    VocIntake.require(eligibleStaff(row, member), "현재 문의를 인수할 권한이 필요합니다");
                    CaseTransfer.decide(row, actor.key(), payload);
                }
                default -> throw new IllegalArgumentException("협업 동작을 확인해 주세요.");
            }
            save(row);
            return project(row, actor);
        });
    }

    private Path draftPath(JsonObject row) { return root.resolve("drafts").resolve(value(row, "id")); }

    private static JsonObject draftScope(JsonObject row) {
        String id = value(row, "id");
        JsonObject scope = json("workflow_id", id, "inquiry_id", id, "work_id", id,
            "source_system", "synthetic-fashion", "source_record_id", id);
        scope.add("target", row.has("order_id") ? row.get("order_id") : JsonNull.INSTANCE);
        return scope;
    }

    private JsonObject draftProjection(JsonObject row, boolean editable) throws Exception {
        return draftProjection(row,editable,false);
    }

    private JsonObject draftProjection(JsonObject row, boolean editable, boolean orderEvidenceChanged) throws Exception {
        var draft=CustomerDraft.projection(draftPath(row),draftScope(row),basis(row),
            orderEvidenceChanged?"":customerDraftOriginal(row),editable&&!orderEvidenceChanged);
        if(orderEvidenceChanged){
            draft.addProperty("text","");
            draft.addProperty("stale",true);
        }
        return draft;
    }

    private boolean canEditDraft(JsonObject row, Actor actor) throws Exception {
        if(row.has("source_hold")||ResolutionOperations.closed(row)||ResolutionOperations.stopped(row)||new JsonPrimitive(true).equals(row.get("reopen_pending")))return false;
        if (actor.isCustomer() || actor.store() != null) return false;
        if (!actor.isPersonalReviewer()) return true;
        var member = collaborationMember(row, actor);
        return member != null && (collaborationOwner(row, member)||presentationAdminAssigned(row,member));
    }

    JsonObject saveDraft(Actor actor, JsonObject payload) throws Exception {
        return change(actor, () -> {
            var row = read(value(payload, "workflow_id"));
            requireVisible(row, actor);ResolutionOperations.editable(row);
            VocIntake.require(canEditDraft(row, actor) && value(row, "status").equals("READY") && ResolutionCompletion.complete(row),
                "현재 고객 안내 담당자만 초안을 저장할 수 있습니다");
            if(hasOrderFindings(row))MultiOrderResolution.revalidate(sources,row);
            Path directory = draftPath(row);
            VocInboxRunner.noLinks(directory);
            Files.createDirectories(directory);
            return CustomerDraft.saveVersion(directory, actor.key(), payload, draftScope(row), basis(row), customerDraftOriginal(row));
        });
    }

    private static String title(String body) {
        String first = body.split("[.?!\\n]", 2)[0].strip();
        if (first.isEmpty()) return "새 문의";
        return first.length() <= 52 ? first : first.substring(0, 51) + "…";
    }

    private static String customerProgress(String status) {
        return switch (status) {
            case "RECEIVED" -> "문의가 접수됐습니다.";
            case "WAITING_CUSTOMER" -> "정확한 확인을 위해 아래 정보가 필요합니다.";
            case "COMPLETED", "GUIDANCE_SENT" -> "문의 확인이 완료됐습니다.";
            case "HELD", "STOPPED", "INVESTIGATION_UNCONFIRMED", "RESULT_UNKNOWN" ->
                "문의는 접수되었지만 확인이 잠시 멈춰 있습니다.";
            default -> "문의하신 내용을 확인하고 있습니다.";
        };
    }

    /** Display metadata only: original subjects, business states and publication evidence are never rewritten. */
    private static void timesaleDisplay(JsonObject row,JsonObject result,boolean details){
        String subject=optional(result,"subject");
        boolean scoped=timesaleSource(row)&&row.has("timesale_finding");
        if(!scoped&&!subject.matches("\\[FASHION-TRIAL-[A-Z0-9]{8,32}\\] TS-[0-9]{3} · 타임세일 문의"))return;
        result.addProperty("display_subject",title(optional(result,"description")));
        if(!scoped)return; // A catalog original alone is not proof of workflow progress.
        boolean salesforce=row.has("timesale_salesforce"),published=false;
        var replies=row.has("public_replies")?row.getAsJsonArray("public_replies"):new JsonArray();
        if(salesforce&&row.has("crm_source")&&row.has("salesforce_reply_receipts")){
            String caseId=optional(row.getAsJsonObject("crm_source"),"Id");
            if(caseId.equals(optional(row.getAsJsonObject("timesale_salesforce"),"case_id")))for(var raw:row.getAsJsonArray("salesforce_reply_receipts")){
                var receipt=raw.getAsJsonObject();
                if(!new JsonPrimitive(true).equals(receipt.get("registered"))||!new JsonPrimitive(true).equals(receipt.get("published"))||!new JsonPrimitive(true).equals(receipt.get("result_recorded"))||
                    !caseId.equals(optional(receipt,"case_id"))||!optional(receipt,"comment_id").matches("00a[A-Za-z0-9]{15}")||!optional(receipt,"result_comment_id").matches("00a[A-Za-z0-9]{15}"))continue;
                for(var replyRaw:replies){var reply=replyRaw.getAsJsonObject();if(!optional(reply,"id").isBlank()&&!optional(reply,"body").isBlank()&&optional(reply,"id").equals(optional(receipt,"request_id"))&&optional(reply,"body").equals(optional(receipt,"body")))published=true;}
            }
        }else if(!salesforce)published=!replies.isEmpty();
        var finding=row.getAsJsonObject("timesale_finding");var proof=row.has("timesale_resolution")?row.getAsJsonObject("timesale_resolution"):new JsonObject();
        boolean verified=new JsonPrimitive(true).equals(finding.get("matched"))&&"RESOLVED".equals(optional(proof,"status"))&&
            optional(row,"id").equals(optional(proof,"inquiry_id"))&&optional(finding,"campaign_id").equals(optional(proof,"campaign_id"))&&
            optional(finding,"product_id").equals(optional(proof,"product_id"))&&proof.has("rule_version")&&proof.get("rule_version").getAsInt()>0&&!optional(row,"draft").isBlank()&&ResolutionCompletion.complete(row);
        String state,label,instruction;
        if(published){state="REPLY_REGISTERED";label="답변 등록 완료";instruction=salesforce?"직원이 검토한 답변과 처리 결과가 원래 Salesforce 문의에 등록된 것을 확인했습니다. 문의 종결과는 별개입니다.":"직원이 검토한 답변이 같은 문의에 등록됐습니다. 문의 종결과는 별개입니다.";}
        else if(!replies.isEmpty()){state="REPLY_UNCONFIRMED";label="답변 등록 확인 필요";instruction="보존된 답변과 원래 Salesforce 문의의 등록 확인 기록이 일치하지 않습니다. 다시 보내기 전에 등록 결과를 확인해 주세요.";}
        else if(verified&&"READY".equals(optional(row,"status"))){state="REPLY_REVIEW";label="답변 검토 대기";instruction="할인 적용 결과와 상품별 초안이 준비됐습니다. 직원이 검토한 뒤 답변을 등록해 주세요.";}
        else if(new JsonPrimitive(true).equals(finding.get("matched"))&&"WAITING_TEAM".equals(optional(row,"status"))){state="WAITING_RULE";label="규칙 승인 대기";instruction="같은 할인 문제로 확인된 문의입니다. 관제 화면에서 근거와 대응안을 검토하고 규칙을 승인해 주세요.";}
        else return;
        var display=json("state",state,"label",label);display.addProperty("reply_registered",published);result.add("timesale_display",display);
        if(!details)return;
        if(!row.has("source_hold")&&!ResolutionOperations.closed(row)&&!ResolutionOperations.stopped(row)){
            result.addProperty("headline",instruction);
            if(result.has("staff_task")){var task=result.getAsJsonObject("staff_task").deepCopy();task.addProperty("body",instruction);result.add("staff_task",task);}
        }
        if(salesforce&&result.has("completion")){
            var completion=result.getAsJsonObject("completion");completion.addProperty("customer_delivery",published?"RECORDED":"NOT_RECORDED");
            if(published){completion.addProperty("result_record","SALESFORCE_VERIFIED");completion.addProperty("record_system","SALESFORCE");completion.addProperty("actual_salesforce","VERIFIED");}
        }
    }

    private JsonObject project(JsonObject row, Actor actor) throws Exception {
        String id = value(row, "id"), status = value(row, "status");
        String body = row.get("body").getAsString();
        var result = json("case_identity", id, "subject", title(body),
            "description", body, "status", status, "owner", value(row, "owner"),
            "headline", value(row, "headline"));
        result.addProperty("case_state",ResolutionOperations.state(row));result.addProperty("revision_pending",row.has("source_hold"));
        result.addProperty("source_unavailable",row.has("source_missing"));
        if(row.has("initial_request"))result.addProperty("original_description",value(row.getAsJsonObject("initial_request"),"body"));
        if(!actor.isCustomer()){
            if(row.has("source_pending")){
                var pending=row.getAsJsonObject("source_pending");var record=pending.getAsJsonObject("record");
                result.add("source_change",json("reason",value(pending,"reason"),"at",ResolutionRevisions.modified(record).toString(),"order_id",optional(record,"Order_Number__c"),"description",Set.of("BODY_CHANGED","ORDER_CHANGED").contains(value(pending,"reason"))?ResolutionRevisions.optional(record,"Description"):"연결을 확인하기 전에는 변경 원문을 표시하지 않습니다."));
            }
            if(row.has("crm_observation")){var head=row.getAsJsonObject("crm_observation");result.add("source_version",json("at",value(head,"at"),"digest",value(head,"digest"),"status",optional(head,"source_status")));}
            if(row.has("request_revisions"))result.add("request_revisions",row.get("request_revisions").deepCopy());
            if(row.has("correction_history")){var receipts=new JsonArray();for(var raw:row.getAsJsonArray("correction_history"))receipts.add(json("id",value(raw.getAsJsonObject(),"id")));result.add("correction_receipts",receipts);}
            boolean correct=!MultiOrderResolution.applies(row)&&lifecycleOwner(row,actor)&&!row.has("source_missing")&&!ResolutionOperations.stopped(row)&&!status.equals("INVESTIGATING")&&!value(row,"customer").startsWith("guest:")&&
                (!row.has("source_pending")||Set.of("BODY_CHANGED","ORDER_CHANGED").contains(value(row.getAsJsonObject("source_pending"),"reason")));
            result.addProperty("can_correct_order",correct);var targets=new JsonArray();
            if(correct)for(var own:sources.ownedOrders(value(row,"customer"))){var target=new JsonObject();for(String key:List.of("id","item","size","store","amount","currency"))if(own.has(key))target.add(key,own.get(key).deepCopy());targets.add(target);}
            result.add("order_targets",targets);
        }
        if(ResolutionOperations.closed(row)&&!row.has("source_hold"))result.addProperty("headline",switch(ResolutionOperations.state(row)){
            case "CLOSED_RESOLVED" -> "문제·안내·결과 기록을 확인하고 이 문의를 해결 마감했습니다.";
            case "CLOSED_WITHDRAWN" -> "문의 철회를 기록했습니다. 남은 확인 책임과 기존 기록은 보존합니다.";
            default -> "미해결 사유와 남은 확인 담당을 남기고 마감했습니다.";
        });
        if(row.has("engine_binding") && !actor.isCustomer()) {
            try{result.add("engine",ResolutionEngineBridge.projection(root,row,row.has("source_hold")||ResolutionOperations.closed(row)||ResolutionOperations.stopped(row)?null:actor.key()));}
            catch(Exception unavailable){result.add("engine",json("status","UNAVAILABLE","headline","기존 처리 기록을 확인하지 못했습니다. 업무를 반복 실행하지 마세요."));}
        }
        result.add("received_at",row.get("received_at"));
        result.add("completion",ResolutionOperations.assessment(root,row));
        result.addProperty("can_lifecycle",lifecycleOwner(row,actor));
        result.addProperty("can_recover",!row.has("source_hold") && lifecycleOwner(row,actor) && !ResolutionOperations.closed(row) && !ResolutionOperations.stopped(row) &&
            !row.has("operation") && (Set.of("INVESTIGATING","RECEIVED","HELD").contains(status) || new JsonPrimitive(true).equals(row.get("reopen_pending"))) && (!row.has("model_phase") || WorkLedger.integer(row,"model_phase")<phaseLimit(row)));
        if(row.has("lifecycle") && !actor.isCustomer())result.add("lifecycle_history",row.get("lifecycle").deepCopy());
        result.addProperty("resolution", true);
        var replies=new JsonArray();
        if(row.has("public_replies")) for(var raw:row.getAsJsonArray("public_replies")) {
            var reply=raw.getAsJsonObject().deepCopy();reply.remove("account");replies.add(reply);
        }
        result.add("public_replies",replies);
        result.addProperty("can_public_reply",canPublicReply(row,actor));
        if(!actor.isCustomer()&&crmReplyNeedsWriter(row)&&salesforceReplyWriter==null)result.addProperty("public_reply_block_reason","Salesforce 답변 등록 연결이 준비되지 않았습니다. 담당자에게 연결 확인을 요청해 주세요.");
        if(row.has("salesforce_case"))result.add("case_number",row.getAsJsonObject("salesforce_case").get("CaseNumber"));
        result.addProperty("can_request_order_reference",canRequestOrderReference(row,actor));
        if(row.has("auto_intake")) result.addProperty("auto_intake",true);
        if (row.has("crm_subject")) {
            result.add("subject",row.get("crm_subject"));
            result.add("case_number",ResolutionProduct.origin(row).get("case_number"));
            if (row.has("question")) result.add("customer_question",row.get("question"));
        }
        result.add("origin_context",ResolutionProduct.safeOrigin(row));
        if(row.has("product_answers")) result.add("product_answers",row.get("product_answers"));
        result.add("threads", new JsonArray());
        var member = collaborationMember(row, actor);
        result.addProperty("my_work", member == null ? actor.store() == null : collaborationOwner(row, member)||presentationAdminAssigned(row,member));
        if (member != null) {
            result.add("collaboration", collaborationView(row, member));
            if(member.manages(row))result.add("management",managementView(row,member));
            var assignee = CaseStaffAccess.load(root).get(optional(row, "owner_account"));
            if (assignee != null) result.addProperty("assigned_staff", assignee.displayName());
        }
        if (status.equals("INVESTIGATING") && Instant.parse(value(row, "model_started_at")).plus(Duration.ofMinutes(15)).isBefore(Instant.now())) {
            result.addProperty("status", "INVESTIGATION_UNCONFIRMED");
            result.addProperty("headline", "조사 종료를 확인하지 못했습니다. 저장된 결정 이력을 확인해 주세요.");
        }
        if (actor.isCustomer()) {
            result.remove("completion");result.remove("can_lifecycle");
            result.remove("headline");
            result.remove("owner");
            result.remove("customer_question");
            result.addProperty("customer_progress",row.has("source_hold")?"새로 수신한 변경 또는 현재 원본 연결을 확인하고 있습니다. 이전 처리 결과와 구분해 안내하겠습니다.":ResolutionOperations.closed(row)?switch(ResolutionOperations.state(row)){
                case "CLOSED_RESOLVED" -> "확인한 결과와 안내 기록을 대조하고 이 문의를 해결 마감했습니다.";
                case "CLOSED_WITHDRAWN" -> "문의 철회를 기록했습니다. 기존 답변과 기록은 보존합니다.";
                default -> "해결되지 않은 사유와 남은 확인 책임을 남기고 이 문의를 마감했습니다.";
            }:customerProgress(value(result,"status")));
            if(MultiOrderResolution.applies(row)){
                var refs=new JsonArray();var labels=new JsonArray();
                for(var raw:row.getAsJsonObject("intake_review").getAsJsonArray("confirmed_relationships")){
                    var link=raw.getAsJsonObject();
                    refs.add(value(link,"ref"));labels.add(value(link,"label"));
                }
                result.add("intake_context_refs",refs);result.add("intake_order_labels",labels);
            }
            var intakeOrigin=ResolutionProduct.origin(row);
            if (intakeOrigin.has("order_id")) result.addProperty("intake_context_ref","order:"+value(intakeOrigin,"order_id"));
            else if (intakeOrigin.has("product_id") && intakeOrigin.has("option_id"))
                result.addProperty("intake_context_ref","product:"+value(intakeOrigin,"product_id")+":"+value(intakeOrigin,"option_id"));
            if (status.equals("WAITING_CUSTOMER")) result.add("question", row.get("question"));
            var received = sources.guidance(id, actor.customer());
            if (received != null) result.add("guidance", received.get("text"));
            return result;
        }
        boolean restrictPayment = member != null && row.has("staff_task") &&
            member.role()==CaseStaffAccess.Role.STAFF &&
            optional(row.getAsJsonObject("staff_task"), "kind").equals("PAYMENT_APPROVAL") &&
            !member.permissions().contains("PAYMENT_REVIEW");
        if (!restrictPayment) {
            if (row.has("intake_review")) result.add("intake_claims",ResolutionAgent.intakeClaims(row));
            if (row.has("staff_report")) {
                var report = row.getAsJsonObject("staff_report");
                result.add("staff_report", json("team", value(report, "team"),
                    "report", ResolutionAgent.withoutCardLikeData(value(report, "report"))));
            }
            if(row.has("staff_reports")){
                var reports=new JsonArray();
                for(var raw:row.getAsJsonArray("staff_reports")){
                    var entry=raw.getAsJsonObject();
                    reports.add(json("team",value(entry,"team"),"report",ResolutionAgent.withoutCardLikeData(value(entry,"report"))));
                }
                result.add("staff_reports",reports);
            }
            result.add("history", row.get("history"));
            if (row.has("completion_check")) result.add("completion_check", row.get("completion_check"));
            if (row.has("model_history")) {
                result.add("model_history", row.get("model_history"));
                result.add("model_mode", row.get("model_mode"));
            }
        }
        if (row.has("staff_task")) {
            var staffTask = row.getAsJsonObject("staff_task");
            result.add("staff_task", restrictPayment ? json("kind", "PAYMENT_APPROVAL",
                "state", value(staffTask, "state"), "target", value(staffTask, "target"),
                "body", "결제 권한자의 확인이 필요합니다.") : staffTask);
            result.addProperty("can_team_report", status.equals("WAITING_TEAM") &&
                Set.of("WAITING","FOLLOWUP_REQUIRED").contains(value(staffTask,"state")) && canReportTask(row, staffTask, actor) &&
                (!StaffNotifications.paymentReview(row) || assignedReviewer(row, actor) &&
                    value(staffTask, "permission").equals("READ_ONLY_REVIEW")));
            var task=row.getAsJsonObject("staff_task");
            if (task.has("kind") && value(task,"kind").equals("PAYMENT_APPROVAL"))
                result.addProperty("can_payment_decide", pendingPaymentDecision(status, task) && paymentReviewer(row, task, actor));
            if (status.equals("WAITING_TEAM") && actor.team().equals(ResolutionAgent.Team.PRODUCT.label)&&task.has("product_attributes")) {
                JsonArray references=new JsonArray();
                for(var raw:task.getAsJsonArray("product_attributes")) {
                    var attribute=ResolutionProduct.Attribute.valueOf(raw.getAsString());
                    try {
                        var spec=products.independent(row,attribute);
                        if(spec==null) continue;
                        var proof=ResolutionProduct.answer(row,attribute,spec);
                        proof.addProperty("attribute_id",attribute.name());
                        proof.addProperty("fingerprint",VocInboxRunner.digest(spec));
                        references.add(proof);
                    } catch(java.io.IOException | IllegalArgumentException unavailable) {
                        // The case remains visible when a reference is absent, invalid or conflicts.
                    }
                }
                result.add("product_references",references);
            }
        }
        if(row.has("order_plan")){
            if(row.has("staff_task")&&row.getAsJsonObject("staff_task").has("order_id"))
                result.add("order_id",row.getAsJsonObject("staff_task").get("order_id"));
        }else if (row.has("order_id")) result.add("order_id", row.get("order_id"));
        else if(ResolutionProduct.origin(row).has("order_id"))result.add("order_id",ResolutionProduct.origin(row).get("order_id"));
        if (row.has("policy_version")) result.add("policy_version", row.get("policy_version"));
        if (row.has("task")) {
            var task = row.getAsJsonObject("task");
            result.add("task", task);
            JsonObject thread = task.deepCopy();
            thread.addProperty("from", value(row, "owner"));
            thread.addProperty("author", "VOC 처리 기록");
            thread.addProperty("at", value(row, "received_at"));
            thread.addProperty("pending", status.equals("WAITING_STORE"));
            thread.addProperty("status", status.equals("WAITING_STORE") ? "시각 확인 대기" : "매장 업무 응답 기록");
            result.getAsJsonArray("threads").add(thread);
        }
        boolean orderEvidenceChanged=hasOrderFindings(row) && !ResolutionOperations.closed(row)
            && !inspectOrders(row).matches(row);
        if(row.has("order_plan") && MultiOrderResolution.KIND.equals(optional(row,"kind")))
            result.addProperty("reply_basis",replyBasis(row));
        if (row.has("draft") && ResolutionCompletion.complete(row)) {
            result.addProperty("draft", value(row, "draft"));
            if (status.equals("READY") && (!actor.isPersonalReviewer() || canEditDraft(row, actor)))
                result.add("draft_edit", draftProjection(row,canEditDraft(row,actor),orderEvidenceChanged));
        }
        if (row.has("carrier_receipt")) result.add("carrier_receipt", row.get("carrier_receipt"));
        if (row.has("operation") && row.getAsJsonObject("operation").has("verified_receipt"))
            result.add("verified_receipt", row.getAsJsonObject("operation").get("verified_receipt"));
        result.addProperty("basis", basis(row));
        result.addProperty("can_finish", !row.has("crm_subject") && !actor.isPersonalReviewer() && (actor.store() != null ?
            status.equals("WAITING_STORE") && ResolutionCompletion.onlyStorePending(row) :
            status.equals("READY") && ResolutionCompletion.complete(row) && actor.team().equals(value(row, "owner"))));
        result.addProperty("can_recheck", !actor.isPersonalReviewer() && (status.equals("RESULT_UNKNOWN")||row.has("source_pending")&&optional(row.getAsJsonObject("source_pending"),"prior_status").equals("RESULT_UNKNOWN")) && row.has("operation") &&
            (actor.key().equals(row.getAsJsonObject("operation").has("actor") ? value(row.getAsJsonObject("operation"), "actor") : "") ||
                value(row.getAsJsonObject("operation"), "kind").equals("CARRIER_TRACE") && actor.team().equals(value(row, "owner"))));
        if(row.has("source_hold")||ResolutionOperations.closed(row)||ResolutionOperations.stopped(row))
            for(String permission:List.of("can_finish","can_team_report","can_payment_decide","can_request_order_reference"))result.addProperty(permission,false);
        if(row.has("reopened_at"))result.addProperty("can_finish",false);
        if(row.has("engine_binding")){result.addProperty("can_finish",false);result.addProperty("can_team_report",false);}
        timesaleDisplay(row,result,true);
        if(salesforceReplyWriter!=null&&crmReplyNeedsWriter(row))salesforceReplyWriter.decorate(row.deepCopy(),result);
        if(orderEvidenceChanged){
            result.addProperty("order_evidence_changed",true);
            result.addProperty("can_recheck_order_evidence",lifecycleOwner(row,actor)
                && !row.has("source_hold") && !ResolutionOperations.stopped(row) && !new JsonPrimitive(true).equals(row.get("reopen_pending")));
            result.addProperty("can_public_reply",false);
            result.addProperty("can_finish",false);
            result.getAsJsonObject("completion").addProperty("can_close_resolved",false);
            result.remove("customer_reply_draft");
        }
        return result;
    }

    SalesforceAutoIntake autoIntake(Actor actor) {
        return new SalesforceAutoIntake(root,this,actor,FashionCaseReader::readQuery,System.getenv("VOC_AUTO_TRIAL_TAG"));
    }

    private boolean canPublicReplyAuthority(JsonObject row, Actor actor) throws Exception {
        if(row.has("source_hold")||ResolutionOperations.closed(row) || ResolutionOperations.stopped(row))return false;
        if(MultiOrderResolution.applies(row)&&!ResolutionCompletion.complete(row))return false;
        var member=actor.isPersonalReviewer()?collaborationMember(row,actor):null;boolean presentation=presentationAdminAssigned(row,member);
        if (actor.isCustomer() || actor.store()!=null || !visible(row,actor) ||
            !actor.team().equals(value(row,"owner"))&&!presentation || value(row,"status").equals("INVESTIGATING")) return false;
        if (!actor.isPersonalReviewer()) return true;
        return member!=null && (collaborationOwner(row,member)||presentation) && eligibleStaff(row,member);
    }
    private boolean canPublicReply(JsonObject row,Actor actor)throws Exception{return canPublicReplyAuthority(row,actor)&&(!crmReplyNeedsWriter(row)||salesforceReplyWriter!=null);}

    /** Read-only minimum projection of original public replies and existing publication authority. */
    JsonObject replySummary(Actor actor,String id) throws Exception {
        current(actor);active();var row=read(id);requireVisible(row,actor);
        var result=json("case_identity",value(row,"id"),"status",value(row,"status"),"source",optional(row,"source"));
        result.addProperty("customer_key",value(row,"customer"));
        if(row.has("timesale_salesforce")){result.add("salesforce_case_id",row.getAsJsonObject("timesale_salesforce").get("case_id").deepCopy());result.add("salesforce_case_number",row.getAsJsonObject("timesale_salesforce").get("case_number").deepCopy());}
        var replies=new JsonArray();
        if(row.has("public_replies"))for(var raw:row.getAsJsonArray("public_replies")){
            var reply=raw.getAsJsonObject().deepCopy();reply.remove("account");replies.add(reply);
        }
        result.add("public_replies",replies);result.addProperty("public_reply_count",replies.size());
        if(row.has("salesforce_reply_receipts")&&!row.getAsJsonArray("salesforce_reply_receipts").isEmpty())result.add("salesforce_receipt",row.getAsJsonArray("salesforce_reply_receipts").get(row.getAsJsonArray("salesforce_reply_receipts").size()-1).deepCopy());
        result.addProperty("can_public_reply",canPublicReply(row,actor));
        if(!actor.isCustomer()&&crmReplyNeedsWriter(row)&&salesforceReplyWriter==null)result.addProperty("public_reply_block_reason","Salesforce 답변 등록 연결이 준비되지 않았습니다. 담당자에게 연결 확인을 요청해 주세요.");
        String draft=row.has("draft")&&!row.get("draft").isJsonNull()?row.get("draft").getAsString():"";
        result.addProperty("draft",draft);
        var binding=new JsonObject();
        if(row.has("timesale_finding"))for(String field:List.of("report_id","campaign_id","product_id")){
            var finding=row.getAsJsonObject("timesale_finding");if(finding.has(field))binding.add(field,finding.get(field).deepCopy());
        }
        result.add("timesale_binding",binding);
        boolean verified=false;
        if(row.has("timesale_resolution")&&row.has("timesale_finding")){
            var proof=row.getAsJsonObject("timesale_resolution");
            verified=new JsonPrimitive(true).equals(row.getAsJsonObject("timesale_finding").get("matched"))&&
                new JsonPrimitive("RESOLVED").equals(proof.get("status"))&&
                binding.has("report_id")&&binding.get("report_id").equals(proof.get("inquiry_id"))&&
                binding.has("campaign_id")&&binding.get("campaign_id").equals(proof.get("campaign_id"))&&
                binding.has("product_id")&&binding.get("product_id").equals(proof.get("product_id"));
        }
        result.addProperty("draft_ready",verified&&!draft.isBlank()&&value(row,"status").equals("READY")&&ResolutionCompletion.complete(row));
        return result;
    }

    JsonObject recoverPublicReply(Actor actor,JsonObject request)throws Exception {
        VocIntake.fields(request,"case_identity","id","body","reply_basis");
        String id=value(request,"id"),body=value(request,"body"),previousBasis=value(request,"reply_basis");
        VocIntake.require(UUID.fromString(id).toString().equals(id)&&!body.isBlank()&&body.length()<=2000
            &&previousBasis.matches("[0-9a-f]{64}"),"이전 답변 등록 요청이 필요합니다.");
        return change(actor,()->{
            var row=read(value(request,"case_identity"));
            VocIntake.require(canPublicReplyAuthority(row,actor)&&hasOrderFindings(row)
                &&row.has("order_evidence_revision")&&!previousBasis.equals(replyBasis(row)),
                "최신 주문 정보를 다시 조회한 뒤 이전 답변을 확인해 주세요.");
            var replies=row.has("public_replies")?row.getAsJsonArray("public_replies"):new JsonArray();
            boolean crm=crmReplyNeedsWriter(row);
            String publishedBody=crm?body:body.strip();
            for(var raw:replies){
                var reply=raw.getAsJsonObject();
                if(!id.equals(value(reply,"id")))continue;
                VocIntake.require(publishedBody.equals(value(reply,"body"))&&actor.key().equals(value(reply,"account")),
                    "원래 직원·본문과 동일한 답변 요청이 필요합니다.");
                if(!crm)return json("state","CONFIRMED");
                if(row.has("salesforce_reply_receipts"))for(var receipt:row.getAsJsonArray("salesforce_reply_receipts"))
                    if(confirmedCrmReply(row,receipt.getAsJsonObject(),id,publishedBody))return json("state","CONFIRMED");
                return json("state","UNKNOWN");
            }
            if(!crm)return json("state","NOT_SENT");
            var writer=salesforceReplyWriter;
            VocIntake.require(writer!=null,"Salesforce 답변 등록 연결을 확인해 주세요.");
            var result=writer.recover(row.deepCopy(),actor,request.deepCopy());
            if(result.receipt()==null)return json("state",result.state());
            VocIntake.require(confirmedCrmReply(row,result.receipt(),id,publishedBody),"원래 문의의 이전 답변 확인 기록이 필요합니다.");
            storePublicReply(row,actor,replies,id,publishedBody,result.receipt(),false);
            return json("state","CONFIRMED");
        });
    }

    JsonObject publicReply(Actor actor,JsonObject payload) throws Exception {return recordPublicReply(actor,payload,null);}
    JsonObject publicReplyFromSalesforceTimesale(Actor actor,JsonObject payload,JsonObject receipt)throws Exception {return recordPublicReply(actor,payload,Objects.requireNonNull(receipt));}
    private JsonObject recordPublicReply(Actor actor,JsonObject payload,JsonObject externalReceipt) throws Exception {
        VocIntake.fields(payload,payload.has("reply_basis")?new String[]{"case_identity","id","body","reply_basis"}:
            new String[]{"case_identity","id","body"});
        String id=value(payload,"id"),body=value(payload,"body").strip();
        VocIntake.require(UUID.fromString(id).toString().equals(id) && !body.isBlank() && body.length()<=2000,"댓글 내용 필요");
        return change(actor,()->{
            var row=read(value(payload,"case_identity"));
            VocIntake.require(canPublicReplyAuthority(row,actor),"현재 담당자의 고객 답변 권한 필요");
            boolean crm=crmReplyNeedsWriter(row);String publishedBody=crm?value(payload,"body"):body;VocIntake.require(!publishedBody.isBlank()&&publishedBody.length()<=2000,"고객 답변은 2000자 이내로 입력해 주세요.");
            if(row.has("timesale_salesforce"))VocIntake.require(externalReceipt!=null&&NextAction.bool(externalReceipt,"registered")&&NextAction.bool(externalReceipt,"published")&&NextAction.bool(externalReceipt,"result_recorded")&&value(externalReceipt,"case_id").equals(value(row.getAsJsonObject("crm_source"),"Id"))&&value(externalReceipt,"request_id").equals(id)&&value(externalReceipt,"body").equals(body)&&value(externalReceipt,"comment_id").matches("00a[A-Za-z0-9]{15}")&&value(externalReceipt,"result_comment_id").matches("00a[A-Za-z0-9]{15}"),"원래 Salesforce 문의의 공개 답변·결과 기록 재조회 확인이 필요합니다");
            else VocIntake.require(externalReceipt==null,"다른 문의의 Salesforce 결과를 연결할 수 없습니다");
            var replies=row.has("public_replies")?row.getAsJsonArray("public_replies"):new JsonArray();
            for(var raw:replies) {
                var reply=raw.getAsJsonObject();
                if(value(reply,"id").equals(id)) {
                    VocIntake.require(value(reply,"body").equals(publishedBody)&&value(reply,"account").equals(actor.key()),"동일 댓글 요청 불일치");
                    if(crm){boolean confirmed=false;if(row.has("salesforce_reply_receipts"))for(var rawReceipt:row.getAsJsonArray("salesforce_reply_receipts"))if(confirmedCrmReply(row,rawReceipt.getAsJsonObject(),id,publishedBody))confirmed=true;VocIntake.require(confirmed,"이전 답변의 Salesforce 등록 확인 기록이 없습니다. 다시 보내기 전에 원래 문의를 확인해 주세요.");}
                    return project(row,actor);
                }
            }
            if(MultiOrderResolution.applies(row)){
                VocIntake.require(MultiOrderResolution.KIND.equals(optional(row,"kind"))&&ResolutionCompletion.complete(row),"모든 주문의 확인 결과가 필요합니다");
                requireCurrentSources(row);
                if(!replyBasis(row).equals(optional(payload,"reply_basis")))throw new MultiOrderResolution.SourcesChanged();
            }
            JsonObject receipt=externalReceipt;
            if(crm){VocIntake.require(salesforceReplyWriter!=null,"Salesforce 답변 등록 연결이 준비되지 않았습니다. 로컬 기록만으로 등록 완료 처리하지 않습니다.");receipt=salesforceReplyWriter.publish(row.deepCopy(),actor,payload.deepCopy());VocIntake.require(confirmedCrmReply(row,receipt,id,publishedBody),"원래 Salesforce 문의의 공개 답변 등록을 확인하지 못했습니다. 같은 요청으로 원본을 다시 확인해 주세요.");}
            storePublicReply(row,actor,replies,id,publishedBody,receipt,true);
            return project(row,actor);
        });
    }

    private void storePublicReply(JsonObject row,Actor actor,JsonArray replies,String id,String body,
                                  JsonObject receipt,boolean currentEvidence)throws Exception {
        String at=!currentEvidence&&receipt!=null&&receipt.has("verified_at")?value(receipt,"verified_at"):Instant.now().toString();
        var reply=json("id",id,"body",body,"account",actor.key(),"author",actor.author(),"team",actor.team(),"at",at);
        if(currentEvidence&&row.has("order_evidence_revision"))reply.add("order_evidence_revision",row.get("order_evidence_revision"));
        replies.add(reply);
        row.add("public_replies",replies);
        if(receipt!=null){
            if(!row.has("salesforce_reply_receipts"))row.add("salesforce_reply_receipts",new JsonArray());
            row.getAsJsonArray("salesforce_reply_receipts").add(receipt.deepCopy());
        }
        save(row);
    }
    private static boolean confirmedCrmReply(JsonObject row,JsonObject receipt,String request,String body){
        return receipt!=null&&new JsonPrimitive(true).equals(receipt.get("registered"))&&new JsonPrimitive(true).equals(receipt.get("published"))&&new JsonPrimitive(true).equals(receipt.get("result_recorded"))&&optional(receipt,"result_comment_id").matches("00a[A-Za-z0-9]{15}")&&
            (row.has("crm_source")?row.getAsJsonObject("crm_source"):row.getAsJsonObject("salesforce_case")).get("Id").equals(receipt.get("case_id"))&&new JsonPrimitive(request).equals(receipt.get("request_id"))&&new JsonPrimitive(body).equals(receipt.get("body"))&&optional(receipt,"comment_id").matches("00a[A-Za-z0-9]{15}");
    }

    // Original text is shared with registered staff; work details and mutations keep their own guards.
    JsonObject consoleList(Actor actor) throws Exception {
        current(actor);
        var member=actor.isPersonalReviewer()?CaseStaffAccess.load(root).get(actor.key()):null;
        return consoleList(actor,member!=null?SalesforceCaseCatalog.fromHost(root):null);
    }

    JsonObject consoleList(Actor actor,SalesforceCaseCatalog catalog) throws Exception {
        current(actor);VocIntake.require(!actor.isCustomer() && actor.store()==null,"직원 목록 권한 필요");
        var out=json("team",actor.team(),"author",actor.author());var rows=new JsonArray();
        var member=actor.isPersonalReviewer()?CaseStaffAccess.load(root).get(actor.key()):null;
        boolean employee=member!=null;
        if(employee) {
            out.addProperty("default_team",member.administrator()?"":member.team());
            out.addProperty("default_source","work");
        }
        var linked=new HashMap<String,JsonObject>();
        if(actor.isPersonalReviewer()) {
            if(member!=null) {out.addProperty("viewer_role",member.role().name());out.addProperty("role_label",member.role().label);}
        }
        out.addProperty("crm_intake",actor.key().equals("crm-intake"));
        Path dir=root.resolve("cases");VocInboxRunner.noLinks(dir);
        if(Files.isDirectory(dir,NOFOLLOW_LINKS)) try(var paths=Files.list(dir)) {
            for(var path:paths.sorted().toList()) {
                String name=path.getFileName().toString();if(!name.matches("[0-9a-f-]{36}\\.json"))continue;
                var row=read(name.substring(0,36));boolean access=visible(row,actor);
                var projected=access?project(row,actor):json("case_identity",value(row,"id"),"subject","상세 권한이 필요한 문의","owner",value(row,"owner"),"status",value(row,"status"));
                if(employee&&!access) {
                    projected=json("case_identity",value(row,"id"),"subject",row.has("crm_subject")?value(row,"crm_subject"):title(value(row,"body")),
                        "description",value(row,"body"),"owner",value(row,"owner"),"status",value(row,"status"));
                    projected.addProperty("original_only",true);projected.addProperty("can_public_reply",false);
                    projected.addProperty("my_work",false);
                }
                projected.addProperty("accessible",access||employee);projected.addProperty("priority",optional(row,"priority").isEmpty()?"보통":value(row,"priority"));
                projected.addProperty("assigned_to_me",employee&&actor.key().equals(optional(row,"owner_account")));
                if(employee&&row.has("owner_account")) {
                    var assignee=CaseStaffAccess.load(root).get(value(row,"owner_account"));
                    if(assignee!=null)projected.addProperty("assigned_staff",assignee.displayName());
                }
                projected.addProperty("source","local");
                for(String binding:List.of("salesforce_case","crm_source"))if(row.has(binding)) {
                    var source=row.getAsJsonObject(binding);String id=value(source,"Id");
                    projected.addProperty("source","salesforce");projected.addProperty("salesforce_id",id);
                    projected.add("case_number",source.get("CaseNumber"));
                    if(employee&&catalog!=null)
                        VocIntake.require(linked.put(SalesforceAdapter.identity(id,"500"),projected)==null,"동일 Salesforce 문의의 로컬 연결 중복이 있습니다");
                }
                projected.add("received_at",row.get("received_at"));timesaleDisplay(row,projected,access);rows.add(projected);
            }
        }
        if(employee&&catalog!=null) {
            var snapshot=catalog.view();
            for(var raw:snapshot.getAsJsonArray("records")) {
                var record=raw.getAsJsonObject();String id=value(record,"Id");
                var row=linked.get(SalesforceAdapter.identity(id,"500"));
                if(row==null) {
                    row=json("case_identity","sf:"+id,"owner","미배정","status","CATALOG_ONLY",
                        "headline","표시를 위한 읽기 연결입니다. 자동 접수·조사·업무 실행은 시작하지 않았습니다.");
                    row.addProperty("accessible",true);row.addProperty("catalog_only",true);
                    row.add("received_at",record.get("CreatedDate"));rows.add(row);
                }
                row.addProperty("source","salesforce");row.addProperty("salesforce_id",id);
                row.add("case_number",record.get("CaseNumber"));row.add("subject",record.get("Subject"));
                row.add("description",record.get("Description"));row.add("salesforce_status",record.get("Status"));
                row.add("salesforce_priority",record.get("Priority"));
                timesaleDisplay(record,row,false);
                if(row.has("catalog_only"))row.addProperty("priority",switch(value(record,"Priority")){case "High"->"높음";case "Low"->"낮음";default->"보통";});
            }
            snapshot.remove("records");out.add("salesforce_catalog",snapshot);
        }
        out.add("cases",rows);return out;
    }

    JsonObject list(Actor actor) throws Exception {
        current(actor);
        var out = json("team", actor.team(), "author", actor.author());
        out.addProperty("resolution_mode", true);
        out.addProperty("crm_intake",actor.key().equals("crm-intake"));
        out.addProperty("customer_mode", actor.isCustomer());
        if(actor.isCustomer()) out.add("entry_contexts",products.entries(actor));
        JsonArray rows = new JsonArray();
        Path dir = root.resolve("cases");
        VocInboxRunner.noLinks(dir);
        if (Files.isDirectory(dir, NOFOLLOW_LINKS)) {
            try (var paths = Files.list(dir)) {
                for (Path path : paths.sorted().toList()) {
                    String name = path.getFileName().toString();
                    if (!name.matches("[0-9a-f-]{36}\\.json")) continue;
                    var row = read(name.substring(0, 36));
                    if (visible(row, actor)) rows.add(project(row, actor));
                }
            }
        }
        out.add("cases", rows);
        return out;
    }
}
