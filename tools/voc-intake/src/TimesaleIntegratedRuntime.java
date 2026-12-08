import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Existing inquiry records and staff sign-in, with one new local fictional campaign. */
public final class TimesaleIntegratedRuntime {
    private TimesaleIntegratedRuntime() { }
    private static final class AiConnections implements AutoCloseable {
        final List<CustomerIntakeConnection> connections=new ArrayList<>();
        final List<TimesaleAi> classifiers=new ArrayList<>();
        final TimesaleAi analyst;
        AiConnections(Path root) {
            try {
                for(int lane=0;lane<4;lane++) {
                    var channel=new CustomerIntakeConnection(root.resolve("timesale-ai/classifier-"+lane),TimesaleAi.PROMPT,90);
                    connections.add(channel);classifiers.add(new TimesaleAi(channel));
                }
                var channel=new CustomerIntakeConnection(root.resolve("timesale-ai/analysis"),TimesaleAi.PROMPT,90);
                connections.add(channel);analyst=new TimesaleAi(channel);
            }catch(RuntimeException failure){close();throw failure;}
        }
        @Override public void close(){for(int i=connections.size()-1;i>=0;i--)connections.get(i).close();}
    }
    private static TimesaleReplayHost.Round replayRound(Path root,Path tool,boolean live,String operations,String customerOrigin,SalesforceTimesaleReplayParent salesforceParent)throws Exception {
        var model=live?null:ConsoleIntakeIntegrationTest.storeConsultationModel();
        AiConnections pool=null;ResolutionWorkflow flow=null;InquiryPortal customer=null;TimesaleDemoService service=null;TimesalePresentation presentation=null;TimesaleDemoApp app=null;SalesforceTimesalePipeline source=null;
        try {
            if(live)pool=new AiConnections(root);
            flow=new ResolutionWorkflow(root,model);
            var existingReplies=ExistingCaseReplies.fromHost(root);if(existingReplies!=null){flow.enableSalesforceReplies(existingReplies);existingReplies.customerOrigin(customerOrigin);}
            var intake=live?ResolutionAgent.live(root.resolve("intake-ai"),CustomerIntake.PROMPT):CustomerIntakeTest.synthetic();
            customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,intake);
            service=live?new TimesaleDemoService(root,flow,operations,customerOrigin,java.time.Clock.systemUTC(),pool.classifiers,pool.analyst,TimesaleCorpus.reports(),true):new TimesaleDemoService(root,flow,operations,customerOrigin);
            if(Boolean.getBoolean("voc.timesale.salesforce-source")){
                if(salesforceParent!=null)service.preparePresentationWindow(salesforceParent.expiresAt());
                VocIntake.require(live,"Salesforce 문의 수집은 실제 AI 연결 모드가 필요합니다.");
                String policy=System.getenv("VOC_TIMESALE_SALESFORCE_POLICY_FILE");
                VocIntake.require(salesforceParent!=null||policy!=null&&!policy.isBlank(),"할인 문의 100건의 Salesforce 등록·결과기록 승인 설정이 필요합니다.");
                Path child=salesforceParent==null?Path.of(policy):salesforceParent.bind(root);
                var transport=salesforceParent==null?SalesforceTimesaleTransport.openLive(root,child):SalesforceTimesaleTransport.openLive(root,child,salesforceParent::check);
                try{source=new SalesforceTimesalePipeline(root,flow,service,transport);}catch(Exception failure){transport.close();throw failure;}
                presentation=new TimesalePresentation(root,service,source::start);
            }else presentation=new TimesalePresentation(root,service);
            app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
            return new TimesaleReplayHost.Round(root,model,flow,customer,service,presentation,app,pool,source);
        }catch(Exception failure){if(source!=null)source.close();if(app!=null)app.close();else if(presentation!=null)presentation.close();if(service!=null)service.close();if(customer!=null)customer.close();if(flow!=null)flow.close();if(pool!=null)pool.close();throw failure;}
    }
    private static void replay(Path base,Path output,Path tool,Map<String,String> pins,boolean live)throws Exception {
        boolean slack=Boolean.getBoolean("voc.timesale.slack-self");String approval=System.getenv("VOC_TIMESALE_SLACK_REPLAY_POLICY_FILE");
        VocIntake.require(!slack||approval!=null&&!approval.isBlank()&&System.getenv("VOC_TIMESALE_SLACK_POLICY_FILE")==null,"재연용 부모 승인만 한 가지 연결해 주세요. 이전 단일 실행 승인은 재사용하지 않습니다.");
        String salesforceReplayPolicy=System.getenv("VOC_TIMESALE_SALESFORCE_REPLAY_POLICY_FILE");
        boolean salesforceReplay=salesforceReplayPolicy!=null&&!salesforceReplayPolicy.isBlank();
        VocIntake.require(!salesforceReplay||Boolean.getBoolean("voc.timesale.salesforce-source")&&live&&System.getenv("VOC_TIMESALE_SALESFORCE_POLICY_FILE")==null,"Salesforce 재연용 부모 승인만 한 가지 연결해 주세요.");
        var salesforceParent=salesforceReplay?new SalesforceTimesaleReplayParent(base.getParent(),Path.of(salesforceReplayPolicy)):null;
        Thread main=Thread.currentThread();var finished=new CountDownLatch(1);
        Thread shutdown=new Thread(()->{main.interrupt();try{finished.await(15,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}},"timesale-replay-close");Runtime.getRuntime().addShutdownHook(shutdown);
        try(var host=new TimesaleReplayHost(base,tool,pins,(root,operations,customer)->replayRound(root,tool,live,operations,customer,salesforceParent),
                slack?Path.of(approval):null,System.getenv("VOC_TIMESALE_SLACK_SELF_RECIPIENT"),slack?System.getenv("VOC_TIMESALE_SLACK_BOT_TOKEN"):null,java.time.Clock.systemUTC(),Boolean.getBoolean("voc.timesale.salesforce-source")&&!salesforceReplay,salesforceReplay,()->{if(salesforceParent!=null)salesforceParent.check();},
                salesforceParent!=null&&salesforceParent.allowPreviousCaseDelete()?previous->{
                    Path resetRoot=Files.createTempDirectory(base.getParent(),"salesforce-timesale-reset-");Path resetPolicy=salesforceParent.resetPolicy(previous.root,resetRoot);
                    try(var reset=SalesforceTimesaleReset.openLive(resetRoot,resetPolicy,salesforceParent::check)){return reset.execute();}
                }:null)) {
            var urls=ResolutionWorkflow.json("operations",host.operations(),"customer",host.customer(),"runtime",host.round().root.toString(),"baseline",base.toString(),"entry",host.operations()+"/","mode",live?"EXISTING_SALESFORCE_WORKSPACE_LIVE_REPLAY":"EXISTING_WORKSPACE_SYNTHETIC_REPLAY");
            urls.addProperty("replay_enabled",true);urls.addProperty("slack_self_enabled",slack);urls.addProperty("salesforce_catalog_enabled",Boolean.getBoolean("voc.console.salesforce-catalog"));urls.addProperty("staff_accounts",pins.size());urls.addProperty("classification_workers",live?4:0);urls.addProperty("analysis_workers",live?1:0);
            urls.addProperty("source_mode",Boolean.getBoolean("voc.timesale.salesforce-source")?"SALESFORCE":"LOCAL_SIMULATION");urls.addProperty("refresh_preserves_source_run",Boolean.getBoolean("voc.timesale.salesforce-source")&&!salesforceReplay);urls.addProperty("salesforce_replay_enabled",salesforceReplay);urls.addProperty("replace_previous_test_cases",salesforceParent!=null&&salesforceParent.allowPreviousCaseDelete());
            Files.writeString(output,urls.toString(),StandardOpenOption.CREATE_NEW);System.out.println(urls);System.out.flush();new CountDownLatch(1).await();
        }finally{finished.countDown();try{Runtime.getRuntime().removeShutdownHook(shutdown);}catch(IllegalStateException ignored){ /* Shutdown cleanup is already waiting. */ }}
    }
    public static void main(String[] args)throws Exception {
        VocIntake.require(args.length==3,"복제한 기존 자료·주소 기록·프로그램 경로 필요");
        Path root=VocInboxRunner.scratchPath(Path.of(args[0])),output=Path.of(args[1]),tool=Path.of(args[2]);
        VocIntake.require(!Boolean.getBoolean("voc.portal.salesforce"),"통합 시연은 Salesforce 쓰기 연결을 열지 않습니다");
        VocIntake.require(!Files.exists(root.resolve("timesale-state.json")),"이미 사용한 행사 자료는 다시 실행하지 않습니다");
        VocIntake.require(Files.isDirectory(root.resolve("cases"))&&Files.isRegularFile(root.resolve("collaboration-staff.json")),"기존 문의와 직원 명부의 복제 자료가 필요합니다");
        var pins=VocConsoleApp.credentials(root);
        boolean live=Boolean.getBoolean("voc.timesale.live");
        VocIntake.require(!Boolean.getBoolean("voc.timesale.salesforce-source")||live&&Boolean.getBoolean("voc.timesale.replay"),"Salesforce 할인 문의는 실제 AI·단일 수집 회차 모드로 실행해 주세요.");
        System.setProperty("voc.console.staff-collaboration","true");
        System.setProperty("voc.investigation.read-only","true");
        System.setProperty("voc.model.transport","app-server");
        if(Boolean.getBoolean("voc.timesale.replay")){replay(root,output,tool,pins,live);return;}
        var model=live?null:ConsoleIntakeIntegrationTest.storeConsultationModel();
        var intake=live?ResolutionAgent.live(root.resolve("intake-ai"),CustomerIntake.PROMPT):CustomerIntakeTest.synthetic();
        var workspace=new AtomicReference<TimesaleDemoApp>();
        Thread main=Thread.currentThread();var finished=new CountDownLatch(1);
        Thread shutdown=new Thread(()->{main.interrupt();try{finished.await(15,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}},"integrated-timesale-close");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try(var pool=live?new AiConnections(root):null;
            var flow=new ResolutionWorkflow(root,model);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,intake);
            var staff=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),account->{
                var portal=InquiryPortal.forResolution(root,account,tool,model);
                try {
                    var member=CaseStaffAccess.load(root).get(account);
                    if(member!=null&&member.administrator())portal.enableTimesale(Objects.requireNonNull(workspace.get(),"관제 연결 준비 중"));
                    return portal;
                }catch(Exception failure){portal.close();throw failure;}
            },Integer.getInteger("voc.timesale.operations.port",0),true);
            var service=live?new TimesaleDemoService(root,flow,staff.origin(),customer.origin(),java.time.Clock.systemUTC(),pool.classifiers,pool.analyst,TimesaleCorpus.reports(),true):new TimesaleDemoService(root,flow,staff.origin(),customer.origin());
            var presentation=new TimesalePresentation(root,service);
            var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation)) {
            staff.bindTimesale(app);workspace.set(app);
            if(Boolean.getBoolean("voc.timesale.slack-self")) {
                String token=System.getenv("VOC_TIMESALE_SLACK_BOT_TOKEN"),recipient=System.getenv("VOC_TIMESALE_SLACK_SELF_RECIPIENT"),approval=System.getenv("VOC_TIMESALE_SLACK_POLICY_FILE");
                VocIntake.require(token!=null&&token.matches("xoxb-[A-Za-z0-9-]+")&&approval!=null&&!approval.isBlank(),"승인된 담당자 Slack 설정 필요");
                var state=service.view();String run=state.get("run_id").getAsString(),campaign=state.getAsJsonObject("campaign").get("id").getAsString();
                TimesaleSlackBootstrap.bind(root,run,campaign,Path.of(approval),recipient,java.time.Clock.systemUTC());
                service.attachSlack(new TimesaleSlackNotifications(root,run,campaign,TimesaleWorkspaceLinks.issue(staff.origin(),run),java.time.Clock.systemUTC(),TimesaleSlackNotifications.transport(token)));
            }
            var urls=ResolutionWorkflow.json("operations",staff.origin(),"customer",customer.origin(),"runtime",root.toString(),"entry",staff.origin()+"/","mode",live?"EXISTING_SALESFORCE_WORKSPACE_WITH_LIVE_TIMESALE":"EXISTING_WORKSPACE_SYNTHETIC_TIMESALE");
            urls.addProperty("slack_self_enabled",Boolean.getBoolean("voc.timesale.slack-self"));urls.addProperty("salesforce_catalog_enabled",Boolean.getBoolean("voc.console.salesforce-catalog"));
            urls.addProperty("staff_accounts",pins.size());urls.addProperty("classification_workers",live?4:0);urls.addProperty("analysis_workers",live?1:0);
            Files.writeString(output,urls.toString(),StandardOpenOption.CREATE_NEW);System.out.println(urls);System.out.flush();new CountDownLatch(1).await();
        }finally{finished.countDown();try{Runtime.getRuntime().removeShutdownHook(shutdown);}catch(IllegalStateException ignored){ /* Shutdown cleanup is already waiting. */ }}
    }
}
