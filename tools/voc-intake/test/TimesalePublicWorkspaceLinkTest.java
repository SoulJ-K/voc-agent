import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Public workspace links are host-pinned strings; all Slack delivery here is synthetic. */
public final class TimesalePublicWorkspaceLinkTest {
    private TimesalePublicWorkspaceLinkTest() { }
    private static final String PROPERTY="voc.timesale.public-workspace-base",BASE="https://ohwhatif.fun/voc/";
    private static void check(boolean value,String message){WorkflowTest.require(value,message);}
    private static boolean messageAccepted(String link){try{TimesaleSlackNotifications.message(link,20,null);return true;}catch(IllegalArgumentException denied){return false;}}
    public static void main(String[] args)throws Exception {
        String original=System.getProperty(PROPERTY),run=UUID.randomUUID().toString(),link=BASE+"?run_id="+run+"#timesale";
        try {
            System.clearProperty(PROPERTY);check(!messageAccepted(link),"public links require explicit host configuration");
            System.setProperty(PROPERTY,BASE);
            check(messageAccepted(link),"configured HTTPS origin and path prefix allow the current issue link");
            check(TimesaleWorkspaceLinks.issue("http://127.0.0.1:45678",run).equals(link),"host generates the exact configured public path, run and issue anchor");
            for(String bad:List.of(
                link.replace("ohwhatif.fun","other.invalid"),link.replace("ohwhatif.fun","ohwhatif.fun.evil.invalid"),link.replace("ohwhatif.fun","sub.ohwhatif.fun"),
                link.replace("https:","http:"),link.replace("ohwhatif.fun","user@ohwhatif.fun"),link.replace("ohwhatif.fun","ohwhatif.fun:443"),
                link.replace("/voc/","/"),link.replace("/voc/","/voc/other/"),link.replace("/voc/","/voc/../"),link.replace("/voc/","/voc//"),link.replace("/voc/","/voc/%2e%2e/"),
                link.replace("/voc/","/voc%2f"),link.replace("?run_id=","?other=x&run_id="),link.replace("#timesale","&run_id="+run+"#timesale"),
                link.replace("#timesale","#other"),link.replace(run,UUID.randomUUID().toString())+"&run_id="+run,
                "https://ohwhatif.fun/voc/http://other.invalid/?run_id="+run+"#timesale","http://127.0.0.1:45678/?run_id="+run+"#timesale"))check(!messageAccepted(bad),"unapproved origin, escaped prefix or nonexact query is rejected: "+bad);
            Path root=Files.createTempDirectory("timesale-public-link-").toRealPath();TimesaleSlackTest.policy(root,run,Instant.now().plusSeconds(600));var fake=new TimesaleSlackTest.Fake();
            var campaign=TimesaleDemoService.initial(Instant.now()).getAsJsonObject("campaign");
            try(var slack=new TimesaleSlackNotifications(root,run,"TS-WINTER",link,Clock.systemUTC(),fake)){
                var below=TimesaleSlackTest.issue(false);below.getAsJsonObject("notification").addProperty("confirmed_count",19);slack.observe(run,campaign,below,true);check(fake.posts.get()==0,"public links do not bypass the twenty-confirmed threshold");
                slack.observe(run,campaign,TimesaleSlackTest.issue(true),false);check(fake.posts.get()==0,"public links do not bypass real AI confirmation");
                slack.observe(run,campaign,TimesaleSlackTest.issue(true),true);TimesaleSlackTest.await(slack,"update_state","UPDATED");
                check(fake.posts.get()==1&&fake.updates.get()==1&&fake.text.contains("<"+link+"|긴급 이슈 확인하기>")&&fake.text.contains("<@U12345678>"),"initial alert and same-message update retain public link and approved recipient mention");
            }
            Path wrong=Files.createTempDirectory("timesale-public-run-").toRealPath();String another=UUID.randomUUID().toString();TimesaleSlackTest.policy(wrong,another,Instant.now().plusSeconds(600));
            boolean denied=false;try(var notifier=new TimesaleSlackNotifications(wrong,another,"TS-WINTER",link,Clock.systemUTC(),fake)){notifier.view();}catch(IllegalArgumentException expected){denied=true;}check(denied,"public links stay bound to the exact approved run");
            for(String badBase:List.of("", "http://ohwhatif.fun/voc/", "https://user@ohwhatif.fun/voc/", "https://ohwhatif.fun:443/voc/", "https://ohwhatif.fun/voc/?x=1", "https://ohwhatif.fun/voc/#x", "https://ohwhatif.fun/voc", "https://ohwhatif.fun//voc/", "https://ohwhatif.fun/voc/../", "https://ohwhatif.fun/%76oc/", "https://ohwhatif.fun/voc/https://evil.invalid/", "https://ohwhatif.fun/voc/\\evil/", "https://127.0.0.1/voc/", "https://OHWHATIF.fun/voc/")){
                System.setProperty(PROPERTY,badBase);boolean refused=false;try{TimesaleWorkspaceLinks.issue("http://127.0.0.1:45678",run);}catch(IllegalArgumentException expected){refused=true;}check(refused,"invalid public base fails closed");
            }
            System.setProperty(PROPERTY,"https://ohwhatif.fun/");check(TimesaleWorkspaceLinks.issue("http://127.0.0.1:45678",run).equals("https://ohwhatif.fun/?run_id="+run+"#timesale"),"explicit root base also stays exact");
            System.clearProperty(PROPERTY);check(TimesaleWorkspaceLinks.issue("http://127.0.0.1:45678",run).equals("http://127.0.0.1:45678/?run_id="+run+"#timesale"),"default local host generation stays unchanged");check(messageAccepted(TimesaleSlackTest.link(run)),"legacy local issue-panel link remains valid");
        }finally{if(original==null)System.clearProperty(PROPERTY);else System.setProperty(PROPERTY,original);}
        System.out.println("PASS host-only HTTPS base pinning, exact origin/path/run/query/anchor, rejected URL escapes, synthetic same-message alert and local compatibility");
    }
}
