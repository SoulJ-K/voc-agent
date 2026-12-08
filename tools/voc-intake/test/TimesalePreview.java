import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Local fictional preview: independent live model channels, with explicit offline synthetic checks. */
public final class TimesalePreview {
    private TimesalePreview() { }
    private static final class AiConnections implements AutoCloseable {
        final List<CustomerIntakeConnection> connections=new ArrayList<>();
        final List<TimesaleAi> classifiers=new ArrayList<>();
        final TimesaleAi analyst;
        AiConnections(Path root) {
            try {
                for(int lane=0;lane<4;lane++) {
                    var connection=new CustomerIntakeConnection(root.resolve("timesale-ai/classifier-"+lane),TimesaleAi.PROMPT,90);
                    connections.add(connection);classifiers.add(new TimesaleAi(connection));
                }
                var analysis=new CustomerIntakeConnection(root.resolve("timesale-ai/analysis"),TimesaleAi.PROMPT,90);
                connections.add(analysis);analyst=new TimesaleAi(analysis);
            }catch(RuntimeException failed){close();throw failed;}
        }
        @Override public void close(){for(int i=connections.size()-1;i>=0;i--)connections.get(i).close();}
    }
    public static void main(String[] args) throws Exception {
        VocIntake.require(args.length==2,"실행 주소 기록과 UI 경로 필요");
        Path root=ResolutionPortalTest.fixture(),tool=Path.of(args[1]);
        boolean live=Boolean.getBoolean("voc.timesale.live");
        boolean presentationEnabled=Boolean.getBoolean("voc.timesale.presentation");
        var model=live?null:ConsoleIntakeIntegrationTest.storeConsultationModel();
        var intake=live?ResolutionAgent.live(root.resolve("intake-ai"),CustomerIntake.PROMPT):CustomerIntakeTest.synthetic();
        Thread main=Thread.currentThread();var finished=new CountDownLatch(1);
        Thread shutdown=new Thread(()->{main.interrupt();try{finished.await(15,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}},"timesale-preview-close");
        Runtime.getRuntime().addShutdownHook(shutdown);
        try(var pool=live?new AiConnections(root):null;
            var workflow=new ResolutionWorkflow(root,model);
            var operations=InquiryPortal.forResolution(root,"catalog",tool,model);
            var original=InquiryPortal.forResolution(root,"order",tool,model);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,intake);
            var service=live?new TimesaleDemoService(root,workflow,operations.origin(),customer.origin(),java.time.Clock.systemUTC(),pool.classifiers,pool.analyst,TimesaleCorpus.reports(),true):new TimesaleDemoService(root,workflow,operations.origin(),customer.origin());
            var presentation=presentationEnabled?new TimesalePresentation(root,service):null;
            var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation)) {
            operations.enableTimesale(app);
            if(Boolean.getBoolean("voc.timesale.slack-self")) {
                String token=System.getenv("VOC_TIMESALE_SLACK_BOT_TOKEN"),recipient=System.getenv("VOC_TIMESALE_SLACK_SELF_RECIPIENT"),approval=System.getenv("VOC_TIMESALE_SLACK_POLICY_FILE");
                VocIntake.require(token!=null&&token.matches("xoxb-[A-Za-z0-9-]+")&&approval!=null&&!approval.isBlank(),"승인된 자기 알림용 Slack 실행 설정이 필요합니다");
                var scope=service.view();String runId=scope.get("run_id").getAsString(),campaignId=scope.getAsJsonObject("campaign").get("id").getAsString();
                TimesaleSlackBootstrap.bind(root,runId,campaignId,Path.of(approval),recipient,java.time.Clock.systemUTC());
                service.attachSlack(new TimesaleSlackNotifications(root,runId,campaignId,operations.origin()+"/?run_id="+runId+"#timesale",java.time.Clock.systemUTC(),TimesaleSlackNotifications.transport(token)));
            }
            if(!live)workflow.submit(workflow.actor("customer-verified"),ResolutionWorkflow.json("submission_id",UUID.randomUUID().toString(),"body","반품 신청 기간이 며칠인지 규정이 궁금합니다."));
            var urls=ResolutionWorkflow.json("timesale",app.origin()+"/timesale","operations",operations.origin(),"original_operations",original.origin(),"customer",customer.origin(),"runtime",root.toString(),"mode",live?"LIVE_AI_SEMANTIC":"LOCAL_SYNTHETIC_CODE_BASED");
            urls.addProperty("presentation",presentationEnabled?operations.origin()+"/":"");
            urls.addProperty("legacy_presentation",presentationEnabled?app.origin()+"/presentation":"");
            urls.addProperty("entry",operations.origin()+"/");
            urls.addProperty("slack_self_enabled",Boolean.getBoolean("voc.timesale.slack-self"));
            urls.addProperty("ai_profile",System.getProperty("voc.timesale.ai.profile","legacy"));
            urls.addProperty("classification_workers",live?4:0);urls.addProperty("analysis_workers",live?1:0);
            Files.writeString(Path.of(args[0]),urls.toString());System.out.println(urls);System.out.flush();new CountDownLatch(1).await();
        }finally{
            finished.countDown();try{Runtime.getRuntime().removeShutdownHook(shutdown);}catch(IllegalStateException ignored){ /* Shutdown hook is already waiting for resource cleanup. */ }
        }
    }
}
