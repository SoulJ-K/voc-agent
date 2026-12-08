import com.google.gson.*;
import java.io.IOException;
import java.lang.reflect.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Synthetic Slack API only. No credentials, real Slack, actual AI, org or existing runtime is accessed. */
public final class TimesaleSlackBoundaryTest {
    private static final String RECIPIENT="U999999999",CHANNEL="D999999999",TS="1234567890.000001",LINK_BASE="http://127.0.0.1:54321/timesale";
    private static int passed;
    private static String link(String run){return LINK_BASE+"?run_id="+run+"#issue-panel";}
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static String str(JsonObject o,String k){return o.get(k).getAsString();}
    private static JsonObject obj(String... pairs){return ResolutionWorkflow.json(pairs);}
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now=new AtomicReference<>(Instant.now());
        void advance(long seconds){now.updateAndGet(t->t.plusSeconds(seconds));}
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now.get();}
    }
    @FunctionalInterface private interface Action {void run()throws Exception;}
    private static final class Slack implements StaffNotifications.SlackApi {
        final AtomicInteger posts=new AtomicInteger(),updates=new AtomicInteger(),opens=new AtomicInteger(),reads=new AtomicInteger();
        final CountDownLatch postEntered=new CountDownLatch(1);volatile CountDownLatch releasePost;
        volatile boolean losePost,loseUpdate;volatile String currentText="";volatile JsonObject posted,updated;volatile Action onOpen=()->{};
        @Override public JsonObject call(String method,JsonObject payload)throws Exception {
            switch(method){
                case "conversations.open"->{opens.incrementAndGet();check(RECIPIENT.equals(str(payload,"users")),"only explicitly scoped recipient may receive a DM");onOpen.run();var r=new JsonObject();r.add("channel",obj("id",CHANNEL));return r;}
                case "chat.postMessage"->{posts.incrementAndGet();posted=payload.deepCopy();check(CHANNEL.equals(str(payload,"channel")),"registered self DM channel");postEntered.countDown();var latch=releasePost;if(latch!=null)check(latch.await(15,TimeUnit.SECONDS),"release synthetic blocked Slack API");currentText=str(payload,"text");if(losePost)throw new IOException("synthetic post response lost");return obj("channel",CHANNEL,"ts",TS);}
                case "chat.update"->{updates.incrementAndGet();updated=payload.deepCopy();check(CHANNEL.equals(str(payload,"channel"))&&TS.equals(str(payload,"ts")),"update exactly the original message");currentText=str(payload,"text");if(loseUpdate)throw new IOException("synthetic update response lost");return obj("channel",CHANNEL,"ts",TS);}
                case "conversations.history"->{reads.incrementAndGet();var r=new JsonObject();var a=new JsonArray();if(!currentText.isEmpty())a.add(obj("ts",TS,"text",currentText));r.add("messages",a);return r;}
                default->throw new AssertionError("unexpected external method in synthetic adapter: "+method);
            }
        }
    }
    private static final class Notifications implements AutoCloseable {
        final Object instance;final Class<?> type;
        Notifications(Path root,String run,String campaign,String link,Clock clock,Slack api)throws Exception {
            type=Class.forName("TimesaleSlackNotifications");Class<?> transport=Class.forName("TimesaleSlackNotifications$Transport");
            var create=type.getDeclaredMethod("transport",StaffNotifications.SlackApi.class);Object wire=create.invoke(null,api);
            instance=type.getDeclaredConstructor(Path.class,String.class,String.class,String.class,Clock.class,transport).newInstance(root,run,campaign,link,clock,wire);
        }
        void observe(String run,JsonObject campaign,JsonObject issue,boolean ai)throws Exception {invoke("observe",new Class<?>[]{String.class,JsonObject.class,JsonObject.class,boolean.class},run,campaign,issue,ai);}
        JsonObject view()throws Exception{return (JsonObject)invoke("view",new Class<?>[0]);}
        private Object invoke(String name,Class<?>[] types,Object...args)throws Exception {
            try{return type.getDeclaredMethod(name,types).invoke(instance,args);}catch(InvocationTargetException error){if(error.getCause() instanceof Exception cause)throw cause;throw error;}
        }
        @Override public void close(){try{invoke("close",new Class<?>[0]);}catch(Exception failure){throw new IllegalStateException("synthetic notifier close failed",failure);}}
    }
    private static JsonObject campaign(){var c=obj("id","TS-WINTER","title","가상 타임세일");var p=new JsonArray();p.add(obj("id","TS-KNIT","name","가상 니트"));c.add("products",p);return c;}
    private static JsonObject issue(int count,boolean ready){
        var issue=obj("id","TS-WINTER:actual-semantic-group","title","결제 단계 행사 혜택 누락");
        var n=new JsonObject();n.addProperty("sent",count>=20);n.addProperty("confirmed_count",count);issue.add("notification",n);
        var analysis=obj("state",ready?"READY":"PENDING","recommendation","행사 대상 상품에 확인된 할인 조건을 적용하도록 승인해 주세요.");
        var facts=new JsonArray();facts.add("현재 할인 적용 대상 목록이 비어 있습니다.");var guesses=new JsonArray();guesses.add("대상 누락이 가격 차이의 원인일 가능성이 있습니다.");analysis.add("facts",facts);analysis.add("hypotheses",guesses);issue.add("analysis",analysis);return issue;
    }
    private static void policy(Path root,String run,String campaign,Clock clock)throws Exception {
        var p=obj("run_id",run,"campaign_id",campaign,"self_recipient",RECIPIENT,"expires_at",clock.instant().plusSeconds(3600).toString());p.addProperty("enabled",true);
        for(String key:List.of("max_issues","max_posts","max_updates"))p.addProperty(key,1);TimesaleStateStore.write(root.resolve("timesale-slack-policy.json"),p);
    }
    private static JsonObject await(Notifications n,java.util.function.Predicate<JsonObject> predicate)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);JsonObject last;
        do{last=n.view();if(predicate.test(last))return last;Thread.sleep(10);}while(System.nanoTime()<end);throw new AssertionError("Slack state not reached: "+last);
    }
    private static void immediateTwentiethThenOneUpdatedMessage()throws Exception {
        Path root=WorkflowTest.scratch();String run=UUID.randomUUID().toString();var clock=new MutableClock();policy(root,run,"TS-WINTER",clock);var api=new Slack();api.releasePost=new CountDownLatch(1);
        try(var n=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){
            n.observe(run,campaign(),issue(19,false),true);n.observe(run,campaign(),issue(20,false),false);check(api.posts.get()==0,"nineteen or unconfirmed reports never send");
            long started=System.nanoTime();n.observe(run,campaign(),issue(20,false),true);check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)<700,"queueing Slack must not block alert processing");
            check(api.postEntered.await(3,TimeUnit.SECONDS),"initial Slack call starts before analysis");
            for(int i=0;i<5;i++){n.observe(run,campaign(),issue(20,true),true);n.view();}
            check(api.posts.get()==1&&api.updates.get()==0,"blocked initial receipt does not cause a second post or early update");
            check(str(api.posted,"text").contains(link(run))&&!str(api.posted,"text").contains("현재 할인 적용 대상 목록이 비어 있습니다"),"initial message uses actual local link and marks analysis pending");
            api.releasePost.countDown();await(n,s->"UPDATED".equals(str(s,"update_state")));
            check(api.posts.get()==1&&api.updates.get()==1,"one DM plus one update, never an extra post");
            check(str(api.updated,"text").contains("대상 누락이 가격 차이의 원인일 가능성이 있습니다")&&str(api.updated,"text").contains(link(run)),"concise uncertain cause and actual run link in updated original message; full facts remain on the issue page");
            for(int i=0;i<5;i++){n.observe(run,campaign(),issue(30,true),true);n.view();}
            check(api.posts.get()==1&&api.updates.get()==1,"repeated observations and GET projections do not send again");
        }finally{api.releasePost.countDown();}
        try(var reopened=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){reopened.observe(run,campaign(),issue(100,true),true);reopened.view();}
        check(api.posts.get()==1&&api.updates.get()==1,"restart does not replay a completed notification");passed++;System.out.println("PASS twentieth confirmed report queues one nonblocking DM and normalized analysis updates the same message once");
    }
    private static void lostResponseNeverAutomaticallyRetries(boolean update)throws Exception {
        Path root=WorkflowTest.scratch();String run=UUID.randomUUID().toString();var clock=new MutableClock();policy(root,run,"TS-WINTER",clock);var api=new Slack();api.losePost=!update;api.loseUpdate=update;
        try(var n=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){
            n.observe(run,campaign(),issue(20,false),true);
            if(update){await(n,s->"SENT".equals(str(s,"state")));n.observe(run,campaign(),issue(20,true),true);}
            await(n,s->"UNKNOWN".equals(str(s,update?"update_state":"state")));
            String saved=Files.readString(root.resolve("timesale-slack-notifications.json"));for(int i=0;i<5;i++)n.view();check(Files.readString(root.resolve("timesale-slack-notifications.json")).equals(saved),"GET is read-only even after an uncertain response");
            for(int i=0;i<3;i++)n.observe(run,campaign(),issue(30,true),true);
        }
        try(var n=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){for(int i=0;i<3;i++){n.view();n.observe(run,campaign(),issue(100,true),true);}}
        check(api.posts.get()==1&&api.updates.get()==(update?1:0),"uncertain original attempt is preserved across GET, repeated events and restart");
        passed++;System.out.println("PASS lost "+(update?"UPDATE":"POST")+" response is held without automatic resend or update replay");
    }
    private static void expirationAndRecipientMutationBlockNextWrite()throws Exception {
        for(int mode=0;mode<3;mode++){
            Path root=WorkflowTest.scratch();String run=UUID.randomUUID().toString();var clock=new MutableClock();policy(root,run,"TS-WINTER",clock);var api=new Slack();final int selected=mode;
            if(mode<2)api.onOpen=()->{if(selected==0)clock.advance(3601);else{var p=TimesaleStateStore.read(root.resolve("timesale-slack-policy.json"));p.addProperty("self_recipient","U888888888");TimesaleStateStore.write(root.resolve("timesale-slack-policy.json"),p);}};
            try(var n=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){
                n.observe(run,campaign(),issue(20,false),true);
                if(mode<2){await(n,s->Set.of("NOT_SENT","UNKNOWN").contains(str(s,"state")));check(api.posts.get()==0,"authorization is checked again after opening DM");}
                else{await(n,s->"SENT".equals(str(s,"state")));clock.advance(3601);n.observe(run,campaign(),issue(20,true),true);await(n,s->"NOT_SENT".equals(str(s,"update_state")));check(api.posts.get()==1&&api.updates.get()==0,"expired update authority preserves prior message without another write");}
            }
        }
        passed++;System.out.println("PASS expiration or recipient changes are checked at the next write boundary");
    }
    private static void blockedSlackDoesNotBlockActualServiceClassification()throws Exception {
        Path root=ResolutionPortalTest.fixture();var fixed=ResolutionPortalTest.fixed();var api=new Slack();api.releasePost=new CountDownLatch(1);var releaseAnalysis=new CountDownLatch(1);
        var lanes=new ArrayList<TimesaleAi>();for(int i=0;i<4;i++)lanes.add(new TimesaleAi(TimesaleAiFlowTest::response,false));
        var analyst=new TimesaleAi(input->{check(releaseAnalysis.await(15,TimeUnit.SECONDS),"release synthetic analysis");return TimesaleAiFlowTest.response(input);},false);
        try(var workflow=new ResolutionWorkflow(root,fixed);var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),lanes,analyst,TimesaleCorpus.reports(),false);var app=new TimesaleDemoApp(service,WorkflowTest.ROOT.resolve("tools/voc-intake/ui"))){
            var start=service.view();String run=str(start,"run_id");String link=app.origin()+"/timesale?run_id="+run+"#issue-panel";var clock=new MutableClock();policy(root,run,"TS-WINTER",clock);
            try(var n=new Notifications(root,run,"TS-WINTER",link,clock,api)){
                var attach=TimesaleDemoService.class.getDeclaredMethod("attachSlack",n.type);attach.invoke(service,n.instance);
                for(int i=0;i<100;i++)service.submit(TimesaleCorpus.reports().get(i),i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","slack-service-"+i);
                check(api.postEntered.await(5,TimeUnit.SECONDS),"twentieth AI-confirmed report starts notification");
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);JsonObject view;
                do{view=service.view();if(view.getAsJsonObject("ai").get("classified").getAsInt()==100)break;Thread.sleep(20);}while(System.nanoTime()<end);
                check(view.getAsJsonObject("ai").get("classified").getAsInt()==100,"all model decisions continue while Slack post and analysis are blocked");
                check(view.getAsJsonObject("issue").getAsJsonObject("notification").get("confirmed_count").getAsInt()==20,"alert is based on twentieth confirmed decision");
                check("PENDING".equals(str(view.getAsJsonObject("issue").getAsJsonObject("analysis"),"state")),"urgent DM does not wait for analysis");
                long t=System.nanoTime();service.view();check(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-t)<700,"Slack I/O holds no service/view lock");
                check(str(api.posted,"text").contains(link),"notification link is the actual running app URL");
                api.releasePost.countDown();await(n,s->"SENT".equals(str(s,"state")));releaseAnalysis.countDown();await(n,s->"UPDATED".equals(str(s,"update_state")));
                check(api.posts.get()==1&&api.updates.get()==1,"service hooks publish no additional DM");
                service.approve(0);TimesaleAutomationTest.completed(service,100);check(service.view().getAsJsonObject("automation").get("draft_count").getAsInt()==100,"existing approval-to-resolution and draft preparation remain usable");
            }finally{api.releasePost.countDown();releaseAnalysis.countDown();}
        }
        passed++;System.out.println("PASS blocked Slack I/O does not block 100 synthetic semantic decisions, alert display, approval or drafts");
    }
    private static void restartCannotRepinAnotherRecipientBeforeFirstAlert()throws Exception {
      for(int mode=0;mode<2;mode++){
        Path root=WorkflowTest.scratch();String run=UUID.randomUUID().toString();var clock=new MutableClock();policy(root,run,"TS-WINTER",clock);var api=new Slack();
        try(var first=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){check("READY".equals(str(first.view(),"state")),"fresh scope has not sent anything");}
        Path outbox=root.resolve("timesale-slack-notifications.json");String preserved=Files.readString(outbox);
        var changed=TimesaleStateStore.read(root.resolve("timesale-slack-policy.json"));if(mode==0)changed.addProperty("self_recipient","U888888888");else changed.addProperty("expires_at",clock.instant().plusSeconds(7200).toString());TimesaleStateStore.write(root.resolve("timesale-slack-policy.json"),changed);
        boolean denied=false;
        try(var repinned=new Notifications(root,run,"TS-WINTER",link(run),clock,api)){repinned.view();}
        catch(Exception expected){Throwable cause=expected;while(cause.getCause()!=null)cause=cause.getCause();if(cause instanceof IllegalArgumentException)denied=true;else throw expected;}
        check(denied,"READY restart must reject a different recipient rather than treating the modified file as fresh authorization");
        check(api.opens.get()==0&&api.posts.get()==0&&api.updates.get()==0,"scope mismatch performs no Slack API operation");
        check(Files.readString(outbox).equals(preserved),"rejected scope repin preserves original durable outbox");
      }
        passed++;System.out.println("PASS READY restart cannot replace the originally authorized recipient or expiry or mutate its outbox");
    }
    public static void main(String[]args)throws Exception {
        restartCannotRepinAnotherRecipientBeforeFirstAlert();immediateTwentiethThenOneUpdatedMessage();lostResponseNeverAutomaticallyRetries(false);lostResponseNeverAutomaticallyRetries(true);
        expirationAndRecipientMutationBlockNextWrite();blockedSlackDoesNotBlockActualServiceClassification();System.out.println("RESULT passed="+passed+" failed=0");
    }
}
