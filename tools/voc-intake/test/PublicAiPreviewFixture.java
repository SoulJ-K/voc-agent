import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Local-only review fixture. --live needs explicit host approval; never a deployment entry point. */
public final class PublicAiPreviewFixture {
    private static final String BLOCKED = "이 시험은 실제 Salesforce를 호출하지 않습니다";
    private PublicAiPreviewFixture() {}
    private static ResolutionWorkflow.CaseReader noSalesforce() {
        return selected -> {throw new IllegalArgumentException(BLOCKED);};
    }
    private static void policy(Path root,int limit,Instant expires) throws Exception {
        var policy=ResolutionWorkflow.json("version","public-ai-trial-"+UUID.randomUUID(),"not_after",expires.toString());
        policy.addProperty("synthetic",true);policy.addProperty("max_model_calls",limit);
        VocIntake.writeNew(root.resolve("automation-budget.json"),policy.toString());
    }
    private static ResolutionAgent.Adapter boundedIntake(Path root,ResolutionAgent.Adapter delegate) {
        return new ResolutionAgent.Adapter(delegate.mode(),input->{
            ResolutionBudget.reserve(root,ResolutionWorkflow.json("id","public-intake"));
            return delegate.model().decide(input);
        });
    }
    private static void check() throws Exception {
        Path root=ResolutionPortalTest.fixture();policy(root,2,Instant.now().plusSeconds(300));
        var count=new AtomicInteger();var delegate=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{count.incrementAndGet();return new JsonObject();});
        var adapter=boundedIntake(root,delegate);
        adapter.model().decide(new JsonObject());adapter.model().decide(new JsonObject());
        boolean denied=false;
        try{adapter.model().decide(new JsonObject());}catch(IllegalArgumentException expected){denied=true;}
        WorkflowTest.require(denied && count.get()==2,"한도 밖 접수 모델 호출은 실행 전에 차단");
        denied=false;
        try{ResolutionBudget.reserve(root,ResolutionWorkflow.json("id","investigation"));}catch(IllegalArgumentException expected){denied=true;}
        WorkflowTest.require(denied,"조사와 접수가 같은 호출 한도를 사용");
        Path expired=ResolutionPortalTest.fixture();policy(expired,5,Instant.now().minusSeconds(1));
        denied=false;
        try{boundedIntake(expired,delegate).model().decide(new JsonObject());}catch(IllegalArgumentException expected){denied=true;}
        WorkflowTest.require(denied && count.get()==2,"만료 뒤 실제 모델에 도달하지 않음");
        for(String id:Arrays.asList(null,"500QQQ000000001AAA")) {
            denied=false;
            try{noSalesforce().query(id);}catch(IllegalArgumentException expected){denied=expected.getMessage().equals(BLOCKED);}
            WorkflowTest.require(denied,"전체·개별 Salesforce 조회 모두 실행 전 차단");
        }
        System.out.println("PASS local AI fixture: shared finite call limit, expiry, all Salesforce reads blocked; actual AI calls=0");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==1 && args[0].equals("--check")){check();return;}
        VocIntake.require(args.length==2 && Set.of("--synthetic","--live").contains(args[0]),
            "사용법: PublicAiPreviewFixture --check 또는 --synthetic|--live 새_시험_URL_파일");
        boolean live=args[0].equals("--live");
        Path urls=Path.of(args[1]).toAbsolutePath();
        VocIntake.require(Files.notExists(urls),"기존 시험 URL 기록을 덮어쓰지 않습니다");
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        Instant expires=Instant.now().plusSeconds(1200);policy(root,5,expires);
        var stop=new CountDownLatch(1);
        Thread timer=Thread.ofPlatform().daemon().name("public-ai-trial-expiry").start(()->{
            try{Thread.sleep(1200000);stop.countDown();}catch(InterruptedException ignored){Thread.currentThread().interrupt();}
        });
        try(var connection=live?new CustomerIntakeConnection(root.resolve("intake-ai"),CustomerIntake.PROMPT):null) {
            var intake=live?new ResolutionAgent.Adapter(ResolutionAgent.INTAKE_LIVE,connection):CustomerIntakeTest.synthetic();
            var investigation=live?null:ConsoleIntakeIntegrationTest.storeConsultationModel();
            try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,investigation,boundedIntake(root,intake),noSalesforce(),null);
                var operator=InquiryPortal.forResolution(root,"order",tool,investigation,null,noSalesforce(),null);
                var product=InquiryPortal.forResolution(root,"product",tool,investigation,null,noSalesforce(),null)) {
                customer.enablePublicPreview(WorkflowTest.ROOT.resolve("public/voc"));
                var result=ResolutionWorkflow.json("customer",customer.origin(),"operations",operator.origin(),"root",root.toString(),
                    "mode",live?"LIVE_AI_SYNTHETIC_SYSTEMS":"FIXED_MODELS_SYNTHETIC_SYSTEMS","expires_at",expires.toString(),
                    "salesforce","BLOCKED","purpose","LOCAL_REVIEW_ONLY_NOT_PUBLIC_HOSTING");
                result.addProperty("preview",customer.origin()+"/showcase/");
                result.addProperty("product_review",product.origin());
                result.addProperty("max_model_calls",5);VocIntake.writeNew(urls,result.toString());
                System.out.println(result);stop.await();
            }
        }finally{timer.interrupt();}
    }
}
