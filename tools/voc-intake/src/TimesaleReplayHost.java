import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Stable authenticated entrance; a document replay creates a new preserved round from the immutable baseline. */
final class TimesaleReplayHost implements AutoCloseable {
    @FunctionalInterface interface RoundFactory {Round open(Path root,String operations,String customer)throws Exception;}
    @FunctionalInterface interface ReplayGuard {void check()throws Exception;}
    @FunctionalInterface interface PreviousReset {JsonObject reset(Round previous)throws Exception;}
    static final class Round implements AutoCloseable {
        final Path root;
        final ResolutionAgent.Adapter model;
        final ResolutionWorkflow flow;
        final InquiryPortal customer;
        final TimesaleDemoService service;
        final TimesalePresentation presentation;
        final TimesaleDemoApp app;
        final AutoCloseable pool;
        final AutoCloseable source;
        private boolean closed;
        private String freezeFailureStage="";
        Round(Path root,ResolutionAgent.Adapter model,ResolutionWorkflow flow,InquiryPortal customer,TimesaleDemoService service,TimesalePresentation presentation,TimesaleDemoApp app,AutoCloseable pool){
            this(root,model,flow,customer,service,presentation,app,pool,null);
        }
        Round(Path root,ResolutionAgent.Adapter model,ResolutionWorkflow flow,InquiryPortal customer,TimesaleDemoService service,TimesalePresentation presentation,TimesaleDemoApp app,AutoCloseable pool,AutoCloseable source){
            this.root=root;this.model=model;this.flow=flow;this.customer=customer;this.service=service;this.presentation=presentation;this.app=app;this.pool=pool;this.source=source;
        }
        String run()throws Exception{return service.view().get("run_id").getAsString();}
        void freeze()throws Exception {
            if(closed)return;app.close();Exception failure=null;
            try{if(source!=null)source.close();}catch(Exception blocked){failure=blocked;freezeFailureStage="SOURCE_CLOSE";}
            String stage="SERVICE_CLOSE";
            try{
                service.close();stage="CUSTOMER_CLOSE";customer.close();stage="FLOW_CLOSE";flow.close();stage="AI_POOL_CLOSE";if(pool!=null)pool.close();
                stage="SERVICE_AWAIT";service.awaitStopped();stage="CUSTOMER_AWAIT";customer.awaitStopped();stage="FLOW_AWAIT";flow.awaitStopped();
            }catch(Exception blocked){if(failure==null){failure=blocked;freezeFailureStage=stage;}else failure.addSuppressed(blocked);}
            if(failure!=null)throw failure;closed=true;
        }
        @Override public void close(){
            if(closed)return;closed=true;
            if(source!=null)try{source.close();}catch(Exception ignored){System.err.println("Salesforce 수집 연결 종료를 확인해 주세요.");}
            app.close();service.close();customer.close();flow.close();
            if(pool!=null)try{pool.close();}catch(Exception ignored){System.err.println("이전 회차의 AI 연결 종료를 확인해 주세요.");}
        }
    }
    private final Path base,root,rounds,ledger,tool;
    private final Map<String,String> baseline=new LinkedHashMap<>();
    private final RoundFactory factory;
    private final JsonObject state=new JsonObject();
    private final StaffLogin staff;
    private final HttpServer customers;
    private final ExecutorService customerWorkers=Executors.newFixedThreadPool(4);
    private final TimesaleReplaySlackParent slackParent;
    private final String slackToken;
    private final boolean singleRun,preservePrevious;
    private final ReplayGuard replayGuard;
    private final PreviousReset previousReset;
    private volatile Round current;
    private volatile boolean preparing,failed,closed;
    private int roundCount;
    private volatile String preparedRun="";
    TimesaleReplayHost(Path baselineRoot,Path toolDirectory,Map<String,String> credentials,RoundFactory roundFactory,
                       Path parentApproval,String recipient,String botToken,Clock clock)throws Exception {
        this(baselineRoot,toolDirectory,credentials,roundFactory,parentApproval,recipient,botToken,clock,false);
    }
    /** Salesforce mode preserves its one approved source cohort across document reloads. */
    TimesaleReplayHost(Path baselineRoot,Path toolDirectory,Map<String,String> credentials,RoundFactory roundFactory,
                       Path parentApproval,String recipient,String botToken,Clock clock,boolean singleRun)throws Exception {
        this(baselineRoot,toolDirectory,credentials,roundFactory,parentApproval,recipient,botToken,clock,singleRun,false,()->{});
    }
    /** Approved Salesforce replays keep business records while replacing only round-owned controls. */
    TimesaleReplayHost(Path baselineRoot,Path toolDirectory,Map<String,String> credentials,RoundFactory roundFactory,
                       Path parentApproval,String recipient,String botToken,Clock clock,boolean singleRun,boolean preservePrevious,ReplayGuard replayGuard)throws Exception {
        this(baselineRoot,toolDirectory,credentials,roundFactory,parentApproval,recipient,botToken,clock,singleRun,preservePrevious,replayGuard,null);
    }
    TimesaleReplayHost(Path baselineRoot,Path toolDirectory,Map<String,String> credentials,RoundFactory roundFactory,
                       Path parentApproval,String recipient,String botToken,Clock clock,boolean singleRun,boolean preservePrevious,ReplayGuard replayGuard,PreviousReset previousReset)throws Exception {
        base=baselineRoot;root=base.getParent();tool=toolDirectory;factory=roundFactory;
        this.singleRun=singleRun;this.preservePrevious=preservePrevious;this.replayGuard=Objects.requireNonNull(replayGuard);this.previousReset=previousReset;
        VocIntake.require(previousReset==null||preservePrevious&&!singleRun,"시험 문의 교체에는 이전 업무 보존과 반복 승인이 필요합니다.");
        VocIntake.require(!singleRun||!preservePrevious,"단일 회차와 새 회차 보존 모드를 동시에 선택할 수 없습니다.");
        rounds=root.resolve("replay-rounds");Files.createDirectory(rounds);Files.setPosixFilePermissions(rounds,PosixFilePermissions.fromString("rwx------"));
        ledger=root.resolve("replay-host.json");VocIntake.require(!Files.exists(ledger)&&!Files.exists(base.resolve("timesale-state.json")),"새 호스트와 문의 유입 전 원본만 재연에 사용할 수 있습니다.");
        try(var paths=Files.walk(base)) {for(var file:paths.sorted().toList()) {
            VocIntake.require(!Files.isSymbolicLink(file),"재연 원본에 링크가 있습니다.");if(Files.isRegularFile(file))baseline.put(base.relativize(file).toString(),hash(file));
        }}
        state.addProperty("schema_version",1);state.addProperty("worker_wait_millis",WorkerStop.TIMEOUT_MILLIS);state.addProperty("catalog_wait_millis",SalesforceCaseCatalog.FREEZE_TIMEOUT_MILLIS);state.addProperty("max_runs",singleRun?1:20);state.addProperty("single_source_run",singleRun);state.addProperty("preserve_previous_business",preservePrevious);state.addProperty("replace_previous_test_cases",previousReset!=null);state.add("documents",new JsonArray());state.add("rounds",new JsonArray());
        slackParent=parentApproval==null?null:new TimesaleReplaySlackParent(root,parentApproval,recipient,clock);slackToken=botToken;
        VocIntake.require(slackParent==null||botToken!=null&&botToken.matches("xoxb-[A-Za-z0-9-]+"),"재연 Slack 연결 설정 필요");
        customers=HttpServer.create(new InetSocketAddress("127.0.0.1",Integer.getInteger("voc.timesale.customer.port",0)),16);customers.setExecutor(customerWorkers);customers.createContext("/",exchange->{
            var round=current;if(round==null||preparing||failed||closed){StaffLogin.send(exchange,503,"text/plain","현재 시연 회차를 준비하고 있습니다.");return;}
            if(ExistingCaseCustomerView.route(exchange.getRequestURI().getRawPath())){ExistingCaseCustomerView.handle(exchange,ExistingCaseReplies.selected(round.root),tool,customer());return;}if(TimesaleCustomerView.route(exchange.getRequestURI().getRawPath())){TimesaleCustomerView.handle(exchange,round.service,tool,customer());return;}round.customer.handle(exchange);
        });customers.start();
        staff=new StaffLogin(new StaffLogin.Credentials(credentials),tool.resolve("ui"),account->{
            var round=Objects.requireNonNull(current,"현재 회차 준비 중");var portal=InquiryPortal.forResolution(round.root,account,tool,round.model);
            try {var member=CaseStaffAccess.load(round.root).get(account);if(member!=null){if(member.administrator())portal.enableTimesale(round.app);else portal.enableTimesaleObserver(round.app);}return portal;}
            catch(Exception failure){portal.close();throw failure;}
        },Integer.getInteger("voc.timesale.operations.port",0),true);
        try{current=createRound();staff.bindTimesale(current.app);save();}
        catch(Exception failure){staff.close();customers.stop(0);customerWorkers.shutdownNow();throw failure;}
    }
    StaffLogin staffForTest(){return staff;}
    String operations(){return staff.origin();}
    String customer(){return "http://127.0.0.1:"+customers.getAddress().getPort();}
    Round round(){return current;}
    private static String hash(Path file)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));}
    private void save()throws Exception {try{TimesaleStateStore.write(ledger,state);}catch(Exception failure){failed=true;throw failure;}}
    private void verifyBaseline()throws Exception {
        try(var paths=Files.walk(base)) {
            var files=paths.filter(Files::isRegularFile).toList();VocIntake.require(files.size()==baseline.size(),"재연 기준 자료 목록이 변경됐습니다.");
            for(var file:files){VocInboxRunner.noLinks(file);String expected=baseline.get(base.relativize(file).toString());VocIntake.require(expected!=null&&hash(file).equals(expected),"재연 기준 자료가 변경되어 현재 회차를 유지합니다.");}
        }
    }
    private Round createRound()throws Exception {return createRound(Set.of());}
    private Round createRound(Set<String> excludedIdentities)throws Exception {
        VocIntake.require(roundCount<(singleRun?1:20),"승인된 시연 회차 한도에 도달했습니다.");
        Path directory=Files.createTempDirectory(rounds,"round-");Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
        Path previous=preservePrevious&&current!=null?current.root:base;
        VocIntake.require(previous.equals(base)||current.closed,"이전 업무 기록을 닫은 뒤 새 회차로 보존합니다.");
        var snapshot=new LinkedHashMap<String,String>();
        if(previous.equals(base))snapshot.putAll(baseline);
        else snapshot.putAll(businessSnapshot(previous));
        for(var entry:snapshot.entrySet()) {
            String name=entry.getKey();
            if(previousReset!=null&&(name.equals("salesforce-catalog-cache.json")||excludedIdentities.stream().anyMatch(id->name.equals("cases/"+id+".json"))))continue;
            Path source=previous.resolve(entry.getKey()),target=directory.resolve(entry.getKey());VocInboxRunner.noLinks(source);
            VocIntake.require(hash(source).equals(entry.getValue()),"보존할 업무 자료가 변경되어 시작을 보류합니다.");Files.createDirectories(target.getParent());Files.copy(source,target);Files.setPosixFilePermissions(target,PosixFilePermissions.fromString("rw-------"));
            VocIntake.require(hash(target).equals(entry.getValue())&&hash(source).equals(entry.getValue()),"회차 업무 자료 복제를 확인하지 못했습니다.");
        }
        if(!previous.equals(base)){
            var after=businessSnapshot(previous);VocIntake.require(snapshot.equals(after),"업무 자료가 복제 중 변경되어 새 회차를 보류합니다.");
        }
        var round=factory.open(directory,operations(),customer());round.customer.bindCustomerWorkspaceOrigin(customer());round.app.bindAuthenticatedWorkspace(operations());round.app.enableReplay(this::open,()->preparationView(round));
        roundCount++;var record=ResolutionWorkflow.json("run_id",round.run(),"directory",directory.toString(),"state","READY");state.getAsJsonArray("rounds").add(record);return round;
    }
    private JsonObject preparationView(Round round)throws Exception {
        String run=round.run();var view=ResolutionWorkflow.json("preparation_run_id",preparedRun.equals(run)?run:"");view.addProperty("preparation_ready",preparedRun.equals(run));return view;
    }
    private void checkStartPermission()throws Exception {
        replayGuard.check();VocIntake.require(slackParent==null||slackParent.active(),"Slack 재연 승인이 만료되거나 중지되어 새 유입 예약을 보류합니다.");
    }
    private void remember(JsonObject request,String phase)throws Exception {
        VocIntake.require(state.getAsJsonArray("documents").size()<1000,"문서 요청 기록 한도에 도달했습니다.");
        var record=request.deepCopy();record.addProperty("state",phase);record.addProperty("run_id",current.run());state.getAsJsonArray("documents").add(record);save();
    }
    private JsonObject startPrepared(JsonObject request)throws Exception {
        VocIntake.require(preparedRun.equals(current.run()),"먼저 현재 회차의 시연 준비를 완료해 주세요.");checkStartPermission();
        remember(request,"START_RESERVED");var record=state.getAsJsonArray("documents").get(state.getAsJsonArray("documents").size()-1).getAsJsonObject();
        var scheduled=current.presentation.open();String phase=text(scheduled,"state");record.addProperty("state",phase);save();
        VocIntake.require(Set.of("SCHEDULED","STARTED").contains(phase),"시작 예약 결과를 확인하지 못했습니다. 기존 문의를 보존하고 새 준비를 확인해 주세요.");return result(false);
    }
    private static Map<String,String> businessSnapshot(Path previous)throws Exception {
        var result=new LinkedHashMap<String,String>();try(var paths=Files.walk(previous)){for(var path:paths.sorted().toList()){
            VocIntake.require(!Files.isSymbolicLink(path),"이전 회차에 링크가 있어 보존을 보류합니다.");
            if(Files.isRegularFile(path)){Path relative=previous.relativize(path);String top=relative.getName(0).toString();if(!top.startsWith("timesale-")&&!top.startsWith("salesforce-timesale"))result.put(relative.toString(),hash(path));}
        }}return result;
    }
    private static String text(JsonObject object,String key){return VocIntake.string(object,key);}
    private static void uuid(String value){VocIntake.require(UUID.fromString(value).toString().equals(value),"문서와 실행의 고유 식별자가 필요합니다.");}
    synchronized JsonObject open(JsonObject request)throws Exception {
        VocIntake.fields(request,"document_id","expected_run","mode");String document=text(request,"document_id"),expected=text(request,"expected_run"),mode=text(request,"mode");uuid(document);uuid(expected);
        VocIntake.require(Set.of("replay","inspect","prepare","start").contains(mode),"준비·시작·재연 또는 기존 알림 열람만 허용합니다.");
        VocIntake.require(!closed&&!failed&&!preparing,"회차 전환 결과를 확인하지 못했습니다. 자동 재시도하지 않습니다.");
        for(var raw:state.getAsJsonArray("documents")) {
            var prior=raw.getAsJsonObject();if(!document.equals(text(prior,"document_id")))continue;
            if(!mode.equals(text(prior,"mode"))){VocIntake.require(Set.of("prepare","start").contains(mode)&&Set.of("prepare","start").contains(text(prior,"mode")),"같은 문서 요청의 동작을 바꿀 수 없습니다.");continue;}
            VocIntake.require(expected.equals(text(prior,"expected_run"))&&prior.has("run_id")&&current.run().equals(text(prior,"run_id")),"이전 문서의 회차 변경 요청은 반복하지 않습니다.");
            if(mode.equals("start"))checkStartPermission();return result(false);
        }
        VocIntake.require(current.run().equals(expected),"다른 회차의 화면입니다. 현재 운영실에서 새로 열어 주세요.");
        if(mode.equals("inspect"))return result(false);
        if(mode.equals("start"))return startPrepared(request);
        if(mode.equals("prepare")&&preparedRun.equals(current.run())&&"READY".equals(text(current.presentation.view(),"state"))){checkStartPermission();remember(request,"PREPARED");return result(false);}
        if(singleRun&&!state.getAsJsonArray("documents").isEmpty()){
            VocIntake.require(mode.equals("replay"),"단일 승인 회차는 새로 준비하지 않고 현재 준비된 회차를 확인해 주세요.");
            VocIntake.require(state.getAsJsonArray("documents").size()<1000,"문서 재접속 기록 한도에 도달했습니다.");
            var resumed=ResolutionWorkflow.json("document_id",document,"expected_run",expected,"mode",mode,"state","RESUMED","run_id",current.run());
            state.getAsJsonArray("documents").add(resumed);save();return result(false);
        }
        boolean first=state.getAsJsonArray("documents").isEmpty()&&"READY".equals(text(current.presentation.view(),"state"))&&current.service.view().getAsJsonArray("inquiries").isEmpty();
        VocIntake.require(first||roundCount<20,"재연 회차는 호스트당 최대 20회입니다.");verifyBaseline();replayGuard.check();if(slackParent!=null)slackParent.checkAvailable(document);
        var record=ResolutionWorkflow.json("document_id",document,"expected_run",expected,"mode",mode,"state","RESERVED","transition_stage","PREPARE");state.getAsJsonArray("documents").add(record);save();preparing=true;
        try {
            if(!first){
                Set<String> excluded=Set.of();
                if(previousReset==null)current.close();
                else {
                    record.addProperty("state","STOPPING_PREVIOUS");record.addProperty("transition_stage","STAFF_CLOSE");save();staff.freezeWorkspaces();
                    record.addProperty("transition_stage","ROUND_FREEZE");current.freeze();record.addProperty("transition_stage","STAFF_AWAIT");staff.awaitWorkspacesStopped();
                    record.addProperty("transition_stage","SEED_VERIFY");Set<String> seeded=seededCases(current.root);record.addProperty("state","RESETTING_PREVIOUS");record.addProperty("transition_stage","RESET");save();
                    var reset=previousReset.reset(current);
                    VocIntake.require(new JsonPrimitive(true).equals(reset.get("verified"))&&new JsonPrimitive(true).equals(reset.get("archived")),"이전 시험 문의의 백업·삭제 확인이 필요합니다.");
                    var deleted=new LinkedHashSet<String>();for(var raw:reset.getAsJsonArray("deleted_case_ids")){String id=raw.getAsString();VocIntake.require(id.matches("500[A-Za-z0-9]{15}")&&deleted.add(id),"삭제한 시험 문의 범위를 확인해 주세요.");}
                    VocIntake.require(deleted.equals(seeded),"직전 회차에서 직접 만든 시험 문의만 정리해야 합니다.");
                    var identities=new LinkedHashSet<String>();for(String id:deleted)identities.add(ResolutionWorkflow.crmIdentity(id));excluded=Set.copyOf(identities);record.addProperty("deleted_test_cases",deleted.size());save();
                }
                preparedRun="";state.addProperty("prepared_run_id","");record.addProperty("transition_stage","COPY_NEXT");var next=createRound(excluded);current=next;staff.replaceTimesale(next.app);
            }
            record.addProperty("run_id",current.run());
            if(slackParent!=null) {
                record.addProperty("transition_stage","SLACK_BIND");slackParent.bind(current.root,current.run(),document);var campaign=text(current.service.view().getAsJsonObject("campaign"),"id");
                current.service.attachSlack(new TimesaleSlackNotifications(current.root,current.run(),campaign,TimesaleWorkspaceLinks.issue(operations(),current.run()),Clock.systemUTC(),slackParent.guard(TimesaleSlackNotifications.transport(slackToken))));
            }
            if(mode.equals("prepare")){
                preparedRun=current.run();state.addProperty("prepared_run_id",preparedRun);record.addProperty("state","PREPARED");
            }else{
                preparedRun="";state.addProperty("prepared_run_id","");record.addProperty("transition_stage","SCHEDULE");current.presentation.open();record.addProperty("state","SCHEDULED");
            }
            save();preparing=false;return result(!first);
        }catch(Exception failure){
            failed=true;preparing=false;
            if(previousReset!=null){
                record.addProperty("state","RESET_HELD");record.addProperty("last_error","기존 문의와 직원 계정은 보존되어 있습니다. 화면 전환에 실패해 새 문의 유입을 보류했습니다.");
                record.addProperty("failure_stage",text(record,"transition_stage")+(current.freezeFailureStage.isEmpty()?"":"/"+current.freezeFailureStage));
                var types=new JsonArray();Throwable cause=failure;for(int i=0;i<8&&cause!=null;i++,cause=cause.getCause())types.add(cause.getClass().getName());record.add("failure_types",types);
                var frames=new JsonArray();for(var frame:failure.getStackTrace()){if(frames.size()==8)break;frames.add(frame.getClassName()+"."+frame.getMethodName()+":"+frame.getLineNumber());}record.add("failure_locations",frames);
                try{save();}catch(Exception storage){failure.addSuppressed(storage);}throw new IllegalArgumentException("기존 문의와 직원 계정은 보존되어 있습니다. 화면 전환에 실패해 새 문의 유입을 시작하지 않았습니다. 보존 기록을 확인해 주세요.",failure);
            }
            throw failure;
        }
    }
    private static Set<String> seededCases(Path round)throws Exception {
        var ids=new LinkedHashSet<String>();Path seeds=round.resolve("salesforce-timesale/seeds");VocInboxRunner.noLinks(seeds);if(!Files.exists(seeds))return ids;
        try(var paths=Files.list(seeds)){for(var directory:paths.toList()){
            VocInboxRunner.noLinks(directory);Path verified=directory.resolve("verified.json"),attempt=directory.resolve("attempt.json");VocInboxRunner.noLinks(verified);VocInboxRunner.noLinks(attempt);
            VocIntake.require(!Files.exists(attempt)||Files.isRegularFile(verified),"생성 결과가 미확인인 시험 문의가 있어 새 회차를 보류합니다.");
            if(Files.isRegularFile(verified)){String id=VocIntake.string(TimesaleStateStore.read(verified),"Id");VocIntake.require(id.matches("500[A-Za-z0-9]{15}")&&ids.add(id)&&ids.size()<=100,"직전 회차의 시험 문의 식별 기록을 확인해 주세요.");}
        }}return ids;
    }
    private JsonObject result(boolean replayed)throws Exception {var result=current.app.view();result.add("workspace",current.app.workspaceView());result.addProperty("presentation_request_token",current.app.presentationToken());result.addProperty("replayed",replayed);return result;}
    @Override public void close(){Round round;synchronized(this){if(closed)return;closed=true;round=current;}staff.close();if(round!=null)round.close();customers.stop(0);customerWorkers.shutdownNow();}
}
