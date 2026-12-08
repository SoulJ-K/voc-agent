import java.time.*;
import java.nio.file.*;

/** Next-afternoon waiting keeps the fictional campaign open without starting any intake. */
public final class TimesalePresentationWindowTest {
    private TimesalePresentationWindowTest(){ }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();var time=new Time();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,flow,"","",time)){
            Instant until=time.instant().plusSeconds(31*3600);
            service.preparePresentationWindow(until);
            var ready=service.view();check(ready.getAsJsonArray("inquiries").isEmpty(),"preparing tomorrow cannot generate inquiries");
            check(ready.getAsJsonObject("campaign").get("ends_at").getAsString().equals(until.toString()),"host fixes the next-afternoon campaign period");
            try{service.preparePresentationWindow(time.instant().plusSeconds(49*3600));throw new AssertionError("unbounded campaign accepted");}catch(IllegalArgumentException expected){ }
            time.now=time.now.plusSeconds(26*3600);var quote=service.view().getAsJsonArray("quotes").get(0).getAsJsonObject();
            check(quote.get("expected_price").getAsInt()==28000&&quote.get("checkout_price").getAsInt()==40000,"discount error remains reproducible tomorrow afternoon");
            service.submit("타임세일인데 결제창은 왜 정가예요?","TS-KNIT","TS-WINTER",java.util.UUID.randomUUID().toString());
            try{service.preparePresentationWindow(until);throw new AssertionError("used campaign changed");}catch(IllegalArgumentException expected){ }
        }
        System.out.println("PASS next-afternoon campaign, no intake during preparation, bounded period and used-run preservation");
    }
}
