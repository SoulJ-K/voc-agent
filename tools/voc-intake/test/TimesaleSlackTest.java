import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** No network: explicit run-scoped policy and synthetic Slack receipts. */
public final class TimesaleSlackTest {
    private TimesaleSlackTest() { }
    static String link(String run){return "http://127.0.0.1:45678/timesale?run_id="+run+"#issue-panel";}
    static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
    static final class Fake implements TimesaleSlackNotifications.Transport {
        final AtomicInteger posts=new AtomicInteger(),updates=new AtomicInteger(),reads=new AtomicInteger();
        volatile String text="";volatile boolean unknownPost,unknownUpdate;volatile CountDownLatch entered,release;
        volatile CountDownLatch updateEntered,updateRelease;
        @Override public StaffNotifications.Delivery post(String user,String body,StaffNotifications.Permission permission)throws Exception {
            check(permission.active(),"permission immediately before post");posts.incrementAndGet();text=body;
            if(entered!=null){entered.countDown();check(release.await(10,TimeUnit.SECONDS),"release post");}
            if(unknownPost)throw new java.io.IOException("synthetic lost receipt");return new StaffNotifications.Delivery("D12345678","1234567890.123456");
        }
        @Override public StaffNotifications.Delivery update(StaffNotifications.Delivery original,String body,StaffNotifications.Permission permission)throws Exception {
            check(permission.active(),"permission before update");updates.incrementAndGet();text=body;
            if(updateEntered!=null&&updates.get()==1){updateEntered.countDown();check(updateRelease.await(10,TimeUnit.SECONDS),"release analysis update");}
            if(unknownUpdate)throw new java.io.IOException("synthetic lost update receipt");return original;
        }
        @Override public boolean verify(StaffNotifications.Delivery original,String body){reads.incrementAndGet();return text.equals(body);}
    }
    static JsonObject policy(Path root,String run,Instant expiry)throws Exception {
        var p=ResolutionWorkflow.json("run_id",run,"campaign_id","TS-WINTER","self_recipient","U12345678","expires_at",expiry.toString());
        p.addProperty("enabled",true);p.addProperty("max_issues",1);p.addProperty("max_posts",1);p.addProperty("max_updates",1);
        TimesaleStateStore.write(root.resolve(TimesaleSlackNotifications.POLICY),p);return p;
    }
    static JsonObject issue(boolean ready){
        var n=ResolutionWorkflow.json("at",Instant.now().toString());n.addProperty("sent",true);n.addProperty("confirmed_count",20);
        var i=ResolutionWorkflow.json("id","TS-WINTER:group","title","행사 가격 차이");i.add("notification",n);
        var a=ResolutionWorkflow.json("state",ready?"READY":"PENDING","recommendation","행사 할인 대상 설정을 확인하고 30% 혜택을 승인해 주세요. <!here> <https://example.invalid|다른 화면>");
        var facts=new JsonArray();facts.add(ResolutionWorkflow.json("text","현재 할인 대상 목록이 비어 있습니다."));a.add("facts",facts);
        var hypotheses=new JsonArray();hypotheses.add(ResolutionWorkflow.json("text","행사 대상 등록이 빠졌을 수 있습니다."));a.add("hypotheses",hypotheses);i.add("analysis",a);return i;
    }
    static void await(TimesaleSlackNotifications s,String field,String expected)throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);do{if(s.view().get(field).getAsString().equals(expected))return;Thread.sleep(10);}while(System.nanoTime()<end);throw new AssertionError(s.view());
    }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("timesale-slack-test-").toRealPath();String run=UUID.randomUUID().toString();policy(root,run,Instant.now().plusSeconds(600));var f=new Fake();
        var campaign=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
        try(var s=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){
            var below=issue(false);below.getAsJsonObject("notification").addProperty("confirmed_count",19);s.observe(run,campaign,below,true);Thread.sleep(50);check(f.posts.get()==0,"nineteen confirmed do not post");
            f.entered=new CountDownLatch(1);f.release=new CountDownLatch(1);s.observe(run,campaign,issue(false),true);check(f.entered.await(3,TimeUnit.SECONDS),"worker posted");
            check(f.text.contains("<"+link(run)+"|긴급 이슈 확인하기>"),"initial text must use an explicit clickable Slack link while automatic URL parsing is disabled");
            check(f.text.startsWith("🚨 *긴급 | 타임세일 할인 미적용*\n*같은 이슈 20건 확인*"),"lead with urgent emoji, concrete issue and threshold");
            check(f.text.contains("<@U12345678> 담당자 확인을 부탁드립니다."),"automatic initial alert mentions the recipient authorized by this run");
            check(f.text.contains("(해당 알람은 같은 문의가 20개 이상인 경우 보내지는 메시지입니다.)"),"display the alert threshold separately from the observed count");
            check(f.text.contains("*상태:* AI 원인 분석 중")&&f.text.contains("가상 시연"),"pending analysis is explicit and the alert remains fictional");
            long start=System.nanoTime();s.view();s.observe(run,campaign,issue(true),true);check(System.nanoTime()-start<TimeUnit.MILLISECONDS.toNanos(250),"transport holds no service or view lock");
            check(Files.readString(root.resolve(TimesaleSlackNotifications.OUTBOX)).contains("SENDING"),"unknown durable attempt precedes post");f.release.countDown();
            await(s,"update_state","UPDATED");check(f.posts.get()==1&&f.updates.get()==1&&f.reads.get()==2,"one post and same-message update independently read");
            check(f.text.contains("<"+link(run)+"|긴급 이슈 확인하기>"),"updated text preserves the explicit trusted Slack link");
            check(f.text.chars().filter(c->c=='<').count()==2&&f.text.contains("<@U12345678>")&&f.text.contains("&lt;!here&gt;")&&f.text.contains("&lt;https://example.invalid|다른 화면&gt;"),"only the approved recipient and pinned URL get Slack markup; model mentions and links remain escaped");
            check(f.text.startsWith("🚨 *긴급 | 타임세일 할인 미적용*"),"same-message update preserves the urgent lead");
            check(f.text.contains("*원인 추정:*")&&f.text.contains("*대응안:*")&&f.text.contains("*할 일:* 근거 확인 후 규칙 승인"),"concise update keeps uncertain cause, actual proposal and human action distinct");
            check(f.text.lines().count()<=10&&f.text.length()<700,"notification stays short; full evidence remains in the linked issue");
            for(int k=0;k<5;k++){s.observe(run,campaign,issue(true),true);s.view();}check(f.posts.get()==1&&f.updates.get()==1,"duplicate observation and GET never resend");
        }
        try(var s=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){s.observe(run,campaign,issue(true),true);Thread.sleep(40);check(f.posts.get()==1&&f.updates.get()==1,"restart never replays");}
        System.out.println("PASS 20 confirmed: asynchronous one DM, same receipt update, evidence separation, immutable retry and restart");
        for(boolean updateFailure:List.of(false,true)){
            Path r=Files.createTempDirectory("timesale-slack-unknown-").toRealPath();String id=UUID.randomUUID().toString();policy(r,id,Instant.now().plusSeconds(600));var x=new Fake();x.unknownPost=!updateFailure;x.unknownUpdate=updateFailure;
            try(var s=new TimesaleSlackNotifications(r,id,"TS-WINTER",link(id),Clock.systemUTC(),x)){s.observe(id,campaign,issue(true),true);await(s,updateFailure?"update_state":"state","UNKNOWN");s.observe(id,campaign,issue(true),true);Thread.sleep(40);check(x.posts.get()==1&&x.updates.get()==(updateFailure?1:0),"unknown never retries");}
        }
        System.out.println("PASS post/update lost receipts remain UNKNOWN without automatic retry");
        Path denied=Files.createTempDirectory("timesale-slack-denied-").toRealPath();String id=UUID.randomUUID().toString();var p=policy(denied,id,Instant.now().plusSeconds(600));var d=new Fake();
        try(var s=new TimesaleSlackNotifications(denied,id,"TS-WINTER",link(id),Clock.systemUTC(),d)){
            p.addProperty("self_recipient","U87654321");TimesaleStateStore.write(denied.resolve(TimesaleSlackNotifications.POLICY),p);s.observe(id,campaign,issue(true),true);await(s,"state","NOT_SENT");check(d.posts.get()==0,"recipient drift rejected before post");
        }
        System.out.println("PASS policy recipient mutation blocks post");
        serviceHookKeepsClassificationIndependent();
        expiryAndHistoryScopeAreSeparated();
        storageAndUrlGuards();
        restartKeepsOriginalPolicyBinding();
        actualCountsAndFinalCountRefresh();
        finalCountArrivingDuringAnalysisUpdate();
        serviceFinalCountUsesClassifiedReports();
    }
    static void actualCountsAndFinalCountRefresh()throws Exception {
        var campaign=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
        for(int quota:List.of(1,2)){
            Path root=Files.createTempDirectory("timesale-slack-counts-").toRealPath();String run=UUID.randomUUID().toString();var grant=policy(root,run,Instant.now().plusSeconds(600));grant.addProperty("max_updates",quota);TimesaleStateStore.write(root.resolve(TimesaleSlackNotifications.POLICY),grant);var f=new Fake();
            try(var s=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){
                var first=issue(false);first.addProperty("total_confirmed_count",23);s.observe(run,campaign,first,true);await(s,"state","SENT");check(f.text.contains("같은 이슈 23건 확인"),"first observed group count can exceed threshold and must not be hardcoded twenty");
                var analyzed=issue(true);analyzed.addProperty("total_confirmed_count",37);s.observe(run,campaign,analyzed,true);await(s,"update_state","UPDATED");check(f.text.contains("같은 이슈 37건 확인"),"analysis update displays its actual group count");
                var complete=issue(true);complete.addProperty("total_confirmed_count",100);complete.addProperty("classification_complete",true);complete.addProperty("count",0);s.observe(run,campaign,complete,true);
                if(quota==2){long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(f.updates.get()<2&&System.nanoTime()<end)Thread.sleep(10);await(s,"update_state","UPDATED");check(f.updates.get()==2&&f.text.contains("같은 이슈 100건 확인"),"same message reflects final one hundred confirmed reports even after the five-minute window expires");check(s.view().get("confirmed_count").getAsInt()==100,"stored displayed count equals the updated message");}
                else{Thread.sleep(50);check(f.updates.get()==1&&f.text.contains("같은 이슈 37건 확인"),"an old one-update grant never gains another external write");}
                for(int k=0;k<4;k++)s.observe(run,campaign,complete,true);Thread.sleep(50);check(f.posts.get()==1&&f.updates.get()==quota,"no duplicate alert or unbounded count refresh");
            }
            try(var restarted=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){var newer=issue(true);newer.addProperty("total_confirmed_count",123);newer.addProperty("classification_complete",true);restarted.observe(run,campaign,newer,true);Thread.sleep(40);check(f.posts.get()==1&&f.updates.get()==quota,"completed runtime restart never replays count updates");}
        }
        System.out.println("PASS actual 23/37/100 counts, separate threshold notice, bounded same-message refresh, legacy quota and restart preservation");
    }
    static void finalCountArrivingDuringAnalysisUpdate()throws Exception {
        Path root=Files.createTempDirectory("timesale-slack-count-race-").toRealPath();String run=UUID.randomUUID().toString();var grant=policy(root,run,Instant.now().plusSeconds(600));grant.addProperty("max_updates",2);TimesaleStateStore.write(root.resolve(TimesaleSlackNotifications.POLICY),grant);var f=new Fake();f.updateEntered=new CountDownLatch(1);f.updateRelease=new CountDownLatch(1);var campaign=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
        try(var s=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){
            var first=issue(true);first.addProperty("total_confirmed_count",37);s.observe(run,campaign,first,true);check(f.updateEntered.await(3,TimeUnit.SECONDS),"analysis update is in flight");var complete=issue(true);complete.addProperty("total_confirmed_count",83);complete.addProperty("classification_complete",true);s.observe(run,campaign,complete,true);f.updateRelease.countDown();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(f.updates.get()<2&&System.nanoTime()<end)Thread.sleep(10);await(s,"update_state","UPDATED");check(f.posts.get()==1&&f.updates.get()==2&&f.text.contains("같은 이슈 83건 확인"),"in-flight update cannot lose the actual final count or invent one hundred");
        }finally{f.updateRelease.countDown();}
        System.out.println("PASS final 83 count arriving during first update is retained and sent once to the original receipt");
    }
    static void serviceFinalCountUsesClassifiedReports()throws Exception {
        Path root=ResolutionPortalTest.fixture();var f=new Fake();var ai=new TimesaleAi(TimesaleAiFlowTest::response);
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),ai,TimesaleCorpus.reports(),false)){
            String run=service.view().get("run_id").getAsString();var grant=policy(root,run,Instant.now().plusSeconds(600));grant.addProperty("max_updates",2);TimesaleStateStore.write(root.resolve(TimesaleSlackNotifications.POLICY),grant);var slack=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f);service.attachSlack(slack);service.start(10000);TimesaleAiFlowTest.await(service,v->v.getAsJsonArray("inquiries").size()==1,5);
            for(int i=1;i<24;i++)service.deliverNext();await(slack,"update_state","UPDATED");check(f.posts.get()==1&&f.updates.get()==1,"analysis response arrives before all reports");
            while(service.view().getAsJsonObject("scenario").get("delivered").getAsInt()<100)service.deliverNext();TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100,10);long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(f.updates.get()<2&&System.nanoTime()<end)Thread.sleep(10);await(slack,"update_state","UPDATED");check(f.posts.get()==1&&f.updates.get()==2&&f.text.contains("같은 이슈 100건 확인"),"service notifies final one hundred AI-confirmed issue assignments after the last classifier finishes");
        }
        System.out.println("PASS service classification completion projects actual same-issue total and refreshes original Slack message");
    }
    static void serviceHookKeepsClassificationIndependent()throws Exception {
        Path root=ResolutionPortalTest.fixture();var analysisEntered=new CountDownLatch(1);var analysisRelease=new CountDownLatch(1);
        var ai=new TimesaleAi(input->{if(input.get("task").getAsString().equals("ANALYZE_ISSUE")){analysisEntered.countDown();check(analysisRelease.await(10,TimeUnit.SECONDS),"release analysis");}return TimesaleAiFlowTest.response(input);});
        var f=new Fake();f.entered=new CountDownLatch(1);f.release=new CountDownLatch(1);
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","",Clock.systemUTC(),ai,TimesaleCorpus.reports(),false)){
            var initial=service.view();String run=initial.get("run_id").getAsString();policy(root,run,Instant.now().plusSeconds(600));
            var slack=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f);service.attachSlack(slack);
            for(int i=0;i<19;i++)service.submit(TimesaleCorpus.reports().get(i),i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","slack-"+i);
            TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==19,5);check(f.posts.get()==0,"only nineteen AI assignments: no DM");
            service.submit(TimesaleCorpus.reports().get(19),"TS-DENIM","TS-WINTER","slack-19");check(f.entered.await(5,TimeUnit.SECONDS),"twentieth AI-confirmed assignment queues DM");
            check(analysisEntered.await(5,TimeUnit.SECONDS),"analysis runs independently from Slack");long at=System.nanoTime();service.view();service.submit(TimesaleCorpus.reports().get(20),"TS-KNIT","TS-WINTER","slack-20");check(System.nanoTime()-at<TimeUnit.SECONDS.toNanos(1),"blocked Slack does not block intake or GET");
            f.release.countDown();await(slack,"state","SENT");check(f.updates.get()==0,"pending analysis has no invented recommendation");analysisRelease.countDown();await(slack,"update_state","UPDATED");
            check(service.view().getAsJsonObject("issue").getAsJsonObject("notification").get("sent").getAsBoolean(),"original operations notification preserved");
            check(service.view().getAsJsonObject("slack_notification").get("verification_state").getAsString().equals("VERIFIED"),"service projects independent Slack state");
        }finally{analysisRelease.countDown();f.release.countDown();}
        System.out.println("PASS service AI threshold hook, separate analysis update, nonblocking Slack, original notification preserved");
    }
    static void expiryAndHistoryScopeAreSeparated()throws Exception {
        Path root=Files.createTempDirectory("timesale-slack-scope-").toRealPath();String run=UUID.randomUUID().toString();policy(root,run,Instant.now().minusSeconds(1));var f=new Fake();var c=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
        try(var s=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),f)){s.observe(run,c,issue(true),true);await(s,"state","NOT_SENT");check(f.posts.get()==0,"expired policy posts zero");}
        Path other=Files.createTempDirectory("timesale-slack-history-").toRealPath();String id=UUID.randomUUID().toString();policy(other,id,Instant.now().plusSeconds(600));var calls=new ArrayList<String>();
        StaffNotifications.SlackApi api=(method,payload)->{
            calls.add(method);if(method.equals("conversations.open")){var result=new JsonObject();result.add("channel",ResolutionWorkflow.json("id","D12345678"));return result;}
            if(method.equals("conversations.history"))throw new java.io.IOException("synthetic unavailable read scope");
            check(payload.get("text").getAsString().contains("<"+link(id)+"|긴급 이슈 확인하기>"),"transport preserves explicit trusted link markup");
            check(payload.get("parse").getAsString().equals("none")&&!payload.get("unfurl_links").getAsBoolean(),"no link rewriting or previews");return ResolutionWorkflow.json("channel","D12345678","ts","1234567890.123456");
        };
        try(var s=new TimesaleSlackNotifications(other,id,"TS-WINTER",link(id),Clock.systemUTC(),TimesaleSlackNotifications.transport(api))){s.observe(id,c,issue(true),true);await(s,"update_state","UPDATED");long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!s.view().get("verification_state").getAsString().equals("UNAVAILABLE")&&System.nanoTime()<until)Thread.sleep(10);check(s.view().get("verification_state").getAsString().equals("UNAVAILABLE"),"ACK separate from independent read permission");check(Collections.frequency(calls,"chat.postMessage")==1&&Collections.frequency(calls,"chat.update")==1,"missing read scope never resends post and does not hide acknowledged same-message update");}
        System.out.println("PASS expiry blocks outbound writes; missing history scope preserves accurate ACK and verification distinction");
    }
    static void storageAndUrlGuards()throws Exception {
        Path root=Files.createTempDirectory("timesale-slack-storage-").toRealPath();String run=UUID.randomUUID().toString();policy(root,run,Instant.now().plusSeconds(600));var fake=new Fake();var campaign=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
        for(String bad:List.of("http://127.0.0.1:45678/timesale",link(UUID.randomUUID().toString()),link(run).replace("127.0.0.1","example.invalid"),link(run).replace("/timesale","/other"),link(run).replace("#issue-panel","&other=x#issue-panel"))){
            boolean refused=false;try(var rejected=new TimesaleSlackNotifications(root,run,"TS-WINTER",bad,Clock.systemUTC(),fake)){rejected.view();}catch(IllegalArgumentException expected){refused=true;}check(refused,"only pinned local issue link accepted");
        }
        byte[] original;Path file=root.resolve(TimesaleSlackNotifications.OUTBOX),backup=root.resolve("saved-outbox.json");
        try(var slack=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),fake)){
            original=Files.readAllBytes(file);slack.observe(run,campaign,issue(true),false);check(Arrays.equals(original,Files.readAllBytes(file))&&fake.posts.get()==0,"code grouping never masquerades as AI confirmation");
            Files.move(file,backup);Files.createDirectory(file);boolean rejected=false;try{slack.observe(run,campaign,issue(true),true);}catch(Exception expected){rejected=true;}
            check(rejected&&fake.posts.get()==0&&slack.view().get("state").getAsString().equals("UNKNOWN"),"failed durable outbox never posts or fabricates success");Files.delete(file);Files.move(backup,file);
        }
        check(Arrays.equals(original,Files.readAllBytes(file)),"storage failure preserves prior durable evidence");
        System.out.println("PASS run-pinned local URLs, AI-only threshold and failed outbox persistence prevent unintended transmission");
    }

    static void restartKeepsOriginalPolicyBinding()throws Exception {
        Path root=Files.createTempDirectory("timesale-slack-restart-scope-").toRealPath();String run=UUID.randomUUID().toString();var original=policy(root,run,Instant.now().plusSeconds(600));var fake=new Fake();
        try(var first=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),fake)){check(first.view().get("state").getAsString().equals("READY"),"original grant has not posted yet");}
        for(String key:List.of("self_recipient","expires_at")){
            var changed=original.deepCopy();changed.addProperty(key,key.equals("self_recipient")?"U87654321":Instant.now().plusSeconds(1200).toString());TimesaleStateStore.write(root.resolve(TimesaleSlackNotifications.POLICY),changed);
            boolean refused=false;try(var restarted=new TimesaleSlackNotifications(root,run,"TS-WINTER",link(run),Clock.systemUTC(),fake)){restarted.view();}catch(IllegalArgumentException expected){refused=true;}check(refused,"restart must retain the original recipient and expiry binding");
        }
        check(fake.posts.get()==0,"changed policy across restart sends zero");
        System.out.println("PASS durable policy fingerprint rejects recipient or expiry mutation across restart");
    }

}
