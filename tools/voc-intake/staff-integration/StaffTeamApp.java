import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/** Compiled with the team-questions source set. The team directory owns the reviewer mapping. */
public final class StaffTeamApp {
    static StaffLogin start(Path registry,Path tool) throws Exception {
        var pins=new HashMap<String,String>();
        for(String account:TeamQuestions.ACCOUNTS.keySet())
            pins.put(account,System.getenv("VOC_DEMO_"+account.toUpperCase(Locale.ROOT)+"_PASSWORD"));
        return new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
            account->InquiryPortal.forTeam(registry,account,tool));
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=1) throw new IllegalArgumentException("합성 수신 장부 경로가 필요합니다.");
        try(var app=start(Path.of(args[0]),Path.of(System.getProperty("voc.tool.home")))){
            System.out.println(app.origin());System.out.flush();new CountDownLatch(1).await();
        }
    }
}
