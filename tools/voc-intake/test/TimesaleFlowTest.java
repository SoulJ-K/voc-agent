import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Fresh, network-free end-to-end evidence; expected outcomes never enter intake. */
public final class TimesaleFlowTest {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static int count(JsonObject state) { return state.getAsJsonObject("issue").get("count").getAsInt(); }
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try (var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
             var service=new TimesaleDemoService(root,workflow,"","")) {
            var untouched=Files.readString(root.resolve("systems/orders.json"));
            var seen=new HashSet<String>();
            for(int i=0;i<19;i++) {
                var row=service.submit("광고 가격으로 구매가 안 돼요. 마지막 화면에서 정가가 나와요.","TS-KNIT","TS-WINTER", "case-"+i);
                check(seen.add(row.get("case_identity").getAsString()),"independent original inquiries");
            }
            check(count(service.view())==19,"nineteen remains below threshold");
            check(!service.view().getAsJsonObject("issue").getAsJsonObject("notification").get("sent").getAsBoolean(),"no early alert");
            service.submit("배송 언제 오나요?","TS-KNIT","TS-WINTER","noise");
            check(count(service.view())==19,"shipping excluded");
            service.submit("광고 가격으로 구매가 안 돼요. 마지막 화면에서 정가가 나와요.","TS-KNIT","TS-WINTER","case-0");
            check(count(service.view())==19,"replay does not increment");
            service.submit("장바구니에서는 싸게 나오다가 마지막에 금액이 바뀌어요.","TS-KNIT","TS-WINTER","twentieth");
            check(count(service.view())==20,"exact twentieth triggers");
            check(service.view().getAsJsonObject("issue").getAsJsonObject("notification").get("sent").getAsBoolean(),"urgent alert persisted");
            check(service.view().getAsJsonObject("issue").getAsJsonObject("analysis").getAsJsonArray("facts").size()>0,"derived evidence present");
            boolean refused=false;try {service.apply();}catch(IllegalArgumentException expected){refused=true;}
            check(refused,"cannot execute before approval");
            check(service.view().getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==40000,"source unchanged before approval");
            service.approve(0);
            var after=TimesaleAutomationTest.completed(service,20);
            check(after.getAsJsonObject("issue").get("status").getAsString().equals("RESOLVED"),"actual corrected quote verified");
            for(var raw:after.getAsJsonArray("inquiries")) {
                var row=raw.getAsJsonObject();if(!row.get("matched").getAsBoolean())continue;
                check(!row.get("draft").getAsString().isBlank(),"per-case unsent draft");
                var original=VocInboxRunner.read(root.resolve("cases").resolve(row.get("case_identity").getAsString()+".json"));
                check(original.get("status").getAsString().equals("READY"),"legacy draft review stage retained");
                check(original.getAsJsonArray("public_replies")==null,"no customer send");
            }
            service.followup();var followState=TimesaleAutomationTest.completed(service,21);
            var follow=followState.getAsJsonArray("inquiries").get(21).getAsJsonObject();
            check(follow.get("status").getAsString().equals("RESOLVED"),"future inquiry uses approved rule");
            check(follow.get("rule_version").getAsInt()==1,"first rule bound");
            service.revise(1,25);
            service.followup();var revisedState=TimesaleAutomationTest.completed(service,22);
            var next=revisedState.getAsJsonArray("inquiries").get(22).getAsJsonObject();
            check(next.get("rule_version").getAsInt()==2,"new inquiry uses revised rule");
            check(follow.get("rule_version").getAsInt()==1,"prior receipt remains unchanged");
            check(Files.readString(root.resolve("systems/orders.json")).equals(untouched),"legacy transactions unchanged");
            System.out.println("PASS timesale full flow: 19/20, noise, dedup, alert, approval, verified fix, legacy draft, followup, revised rule");
        }
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var reopened=new TimesaleDemoService(root,workflow,"","")) {
            check(reopened.view().getAsJsonObject("issue").getAsJsonObject("rule").get("version").getAsInt()==2,"rule survives restart");
            check(!reopened.view().getAsJsonObject("scenario").get("running").getAsBoolean(),"restart does not replay intake");
        }
        System.out.println("PASS restart preserves inquiries/rules without automatic replay");
    }
}
