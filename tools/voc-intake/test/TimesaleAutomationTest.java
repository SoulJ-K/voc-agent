import com.google.gson.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** Approval-only automatic execution against fresh fictional files; no external model or business calls. */
public final class TimesaleAutomationTest {
    private TimesaleAutomationTest() { }
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static JsonObject await(TimesaleDemoService service,Predicate<JsonObject> test,int seconds)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);JsonObject view;
        do{view=service.view();if(test.test(view))return view;Thread.sleep(20);}while(System.nanoTime()<deadline);
        throw new AssertionError("automatic execution timed out: "+view.get("automation"));
    }
    static JsonObject completed(TimesaleDemoService service,int expected)throws Exception {
        return await(service,v->v.has("automation")&&v.getAsJsonObject("automation").get("state").getAsString().equals("COMPLETED")&&v.getAsJsonObject("automation").get("draft_count").getAsInt()==expected,15);
    }
    static void originals(TimesaleDemoService service,int count)throws Exception {
        for(int i=0;i<count;i++)service.submit("행사 가격보다 결제 전 금액이 높아요. 할인이 없어졌어요.","TS-KNIT","TS-WINTER","automatic-"+i);
    }
    public static void main(String[] args)throws Exception {
        approvalAloneCompletesOneHundredAndKeepsGetReadOnly();
        pendingAiCompletesLaterWithoutSecondApproval();
        failedExecutionDoesNotCreateDraftsAndRequiresExplicitRecovery();
        interruptedExecutionDoesNotRestartOnRead();
        pausedGeneratorDoesNotPretendAllInputArrived();
        System.out.println("RESULT automation passed=5 failed=0");
    }
    private static void approvalAloneCompletesOneHundredAndKeepsGetReadOnly()throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            originals(service,100);service.submit("배송 언제 오나요?","TS-KNIT","TS-WINTER","unrelated");
            byte[] before=Files.readAllBytes(root.resolve("timesale-checkout.json"));
            byte[] journalBefore=Files.readAllBytes(root.resolve("timesale-state.json"));
            for(int i=0;i<5;i++)service.view();
            check(Arrays.equals(before,Files.readAllBytes(root.resolve("timesale-checkout.json"))),"GET cannot execute unapproved pricing");
            check(Arrays.equals(journalBefore,Files.readAllBytes(root.resolve("timesale-state.json"))),"GET does not rewrite state or schedule work");
            check(service.view().getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==40000,"original amount unchanged before approval");
            service.approve(0);var done=completed(service,100);var auto=done.getAsJsonObject("automation");
            check(auto.get("confirmed_count").getAsInt()==100&&auto.get("resolved_count").getAsInt()==100,"all related originals resolved with one approval");
            check(auto.get("pending_ai_count").getAsInt()==0&&!auto.get("completed_at").getAsString().isEmpty(),"completion is explicit and timestamped");
            check(done.getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==28000,"corrected source independently re-read");
            boolean duplicate=false;try{service.approve(1);}catch(IllegalArgumentException expected){duplicate=true;}
            check(duplicate&&service.view().getAsJsonObject("pricing").get("version").getAsInt()==1,"approval retry cannot create another rule version");
            for(var raw:done.getAsJsonArray("inquiries")){var row=raw.getAsJsonObject();
                if(!row.get("matched").getAsBoolean()){check("LEGACY_WORKFLOW".equals(row.get("status").getAsString()),"unrelated inquiry stays on existing path");continue;}
                var stored=VocInboxRunner.read(root.resolve("cases").resolve(row.get("case_identity").getAsString()+".json"));
                check("READY".equals(stored.get("status").getAsString())&&stored.has("timesale_resolution"),"existing inquiry has verified result and draft");
                check(!row.get("draft").getAsString().isBlank()&&!row.get("customer_sent").getAsBoolean(),"draft exists without customer send");
            }
        }
        System.out.println("PASS one approval automatically verifies 100 inquiries and prepares 100 independent drafts; GET remains read-only");
    }
    private static void pendingAiCompletesLaterWithoutSecondApproval()throws Exception {
        Path root=ResolutionPortalTest.fixture();var release=new CountDownLatch(1);var seen=new AtomicInteger();
        var classifier=new TimesaleAi(input->{if(seen.get()>=23)check(release.await(15,TimeUnit.SECONDS),"release remaining model work");
            seen.addAndGet(input.getAsJsonArray("reports").size());return TimesaleAiFlowTest.response(input);});
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),List.of(classifier),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false)){
            try{
                originals(service,100);
                await(service,v->!v.get("issue").isJsonNull()&&v.getAsJsonObject("issue").getAsJsonObject("analysis").get("state").getAsString().equals("READY"),8);
                service.approve(0);
                var waiting=await(service,v->v.has("automation")&&v.getAsJsonObject("automation").get("state").getAsString().equals("WAITING_AI"),8);
                check(waiting.getAsJsonObject("automation").get("pending_ai_count").getAsInt()>0,"unconfirmed input prevents whole completion");
                check(waiting.getAsJsonObject("automation").get("completed_at").getAsString().isEmpty(),"no premature completed timestamp");
                release.countDown();var done=completed(service,100);
                check(done.getAsJsonObject("automation").get("rule_version").getAsInt()==1,"late classifications use the same single approved rule");
            }finally{release.countDown();}
        }
        System.out.println("PASS later AI assignments automatically resolve and finish the initial approved run");
    }
    private static void failedExecutionDoesNotCreateDraftsAndRequiresExplicitRecovery()throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            originals(service,20);Path checkout=root.resolve("timesale-checkout.json"),saved=root.resolve("preserved-checkout.json");
            Files.move(checkout,saved);Files.createDirectory(checkout);service.approve(0);
            var failed=await(service,v->v.has("automation")&&v.getAsJsonObject("automation").get("state").getAsString().equals("FAILED"),5);
            check(failed.getAsJsonObject("automation").get("draft_count").getAsInt()==0,"failed apply cannot invent verified drafts");
            check(failed.getAsJsonObject("automation").get("completed_at").getAsString().isEmpty(),"failed work is never marked complete");
            Files.delete(checkout);Files.move(saved,checkout);Thread.sleep(100);
            check(service.view().getAsJsonObject("automation").get("state").getAsString().equals("FAILED"),"restoring source and GET do not silently replay failed work");
            service.apply();completed(service,20);
        }
        System.out.println("PASS failed execution has no fake completion or drafts and only explicit retry recovers");
    }
    private static void interruptedExecutionDoesNotRestartOnRead()throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            originals(service,20);service.approve(0);completed(service,20);
        }
        var state=TimesaleStateStore.read(root.resolve("timesale-state.json"));
        state.getAsJsonObject("automation").addProperty("state","PREPARING_DRAFTS");state.getAsJsonObject("automation").addProperty("completed_at","");
        TimesaleStateStore.write(root.resolve("timesale-state.json"),state);byte[] source=Files.readAllBytes(root.resolve("timesale-checkout.json"));
        var modified=Files.getLastModifiedTime(root.resolve("timesale-checkout.json"));
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var reopened=new TimesaleDemoService(root,workflow,"","")){
            check(reopened.view().getAsJsonObject("automation").get("state").getAsString().equals("INTERRUPTED"),"unfinished run is held at restart");
            Thread.sleep(100);reopened.view();check(Arrays.equals(source,Files.readAllBytes(root.resolve("timesale-checkout.json"))),"restart and read never repeat an unknown operation");
            reopened.apply();completed(reopened,20);
            check(modified.equals(Files.getLastModifiedTime(root.resolve("timesale-checkout.json"))),"recovery reads an already applied source instead of repeating the write");
        }
        System.out.println("PASS unfinished execution survives restart as INTERRUPTED until explicit retry");
    }
    private static void pausedGeneratorDoesNotPretendAllInputArrived()throws Exception {
        Path root=ResolutionPortalTest.fixture();List<TimesaleAi> classifiers=new ArrayList<>();for(int i=0;i<4;i++)classifiers.add(new TimesaleAi(TimesaleAiFlowTest::response));
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),classifiers,new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false)){
            service.start(100);await(service,v->!v.get("issue").isJsonNull()&&v.getAsJsonObject("issue").getAsJsonObject("analysis").get("state").getAsString().equals("READY"),8);
            service.pause();service.approve(0);
            var waiting=await(service,v->v.has("automation")&&v.getAsJsonObject("automation").get("state").getAsString().equals("WAITING_AI"),5);
            check(waiting.getAsJsonObject("scenario").get("delivered").getAsInt()<100,"paused stream has remaining input");
            check(waiting.getAsJsonObject("automation").get("completed_at").getAsString().isEmpty(),"pause does not count as all input received");
            service.start(100);completed(service,100);
        }
        System.out.println("PASS pausing before all scheduled originals arrive cannot display whole completion");
    }
}
