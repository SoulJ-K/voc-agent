import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Failure recovery against fresh fictional files, never existing runs. */
public final class TimesaleRecoveryTest {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            for(int i=0;i<20;i++)service.submit("광고 가격으로 구매가 안 돼요. 결제창은 정가예요.","TS-KNIT","TS-WINTER","r-"+i);
            service.approve(0);TimesaleAutomationTest.completed(service,20);
        }
        // A separate authoritative workflow receipt may exist before the display journal is saved.
        var restored=TimesaleStateStore.read(root.resolve("timesale-state.json"));
        var row=restored.getAsJsonArray("inquiries").get(0).getAsJsonObject();
        row.addProperty("status","WAITING_RULE");row.addProperty("draft","");row.remove("resolution");row.remove("rule_version");
        TimesaleStateStore.write(root.resolve("timesale-state.json"),restored);
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var recovered=new TimesaleDemoService(root,workflow,"","")){
            recovered.apply();TimesaleAutomationTest.completed(recovered,20);
            check(recovered.view().getAsJsonArray("inquiries").get(0).getAsJsonObject().get("status").getAsString().equals("RESOLVED"),"saved workflow receipt can be reconciled");
            var checkoutBefore=Files.readString(root.resolve("timesale-checkout.json"));
            // Force the approval journal commit to fail; the checkout source must remain untouched.
            Path state=root.resolve("timesale-state.json");Files.move(state,root.resolve("timesale-state-preserved.json"));Files.createDirectory(state);
            boolean failed=false;try{recovered.revise(1,30);}catch(Exception expected){failed=true;}
            check(failed,"journal write failure is visible");
            check(Files.readString(root.resolve("timesale-checkout.json")).equals(checkoutBefore),"failed approval commit never changes checkout");
            boolean held=false;try{recovered.apply();}catch(IllegalArgumentException expected){held=true;}
            check(held,"storage failure blocks subsequent operations");
            Files.delete(state);Files.move(root.resolve("timesale-state-preserved.json"),state);
        }
        System.out.println("PASS partial receipt recovery and failed revision commit isolation");
        Path missing=ResolutionPortalTest.fixture();
        try(var w=new ResolutionWorkflow(missing,ResolutionPortalTest.fixed());var s=new TimesaleDemoService(missing,w,"","")){check(s.view()!=null,"fresh fixture");}
        var checkout=Files.readString(missing.resolve("timesale-checkout.json"));Files.move(missing.resolve("timesale-state.json"),missing.resolve("preserved-state.json"));
        boolean held=false;
        try(var w=new ResolutionWorkflow(missing,ResolutionPortalTest.fixed());var s=new TimesaleDemoService(missing,w,"","")){s.view();}
        catch(IllegalArgumentException expected){held=true;}
        check(held,"missing journal cannot initialize an existing checkout");
        check(Files.readString(missing.resolve("timesale-checkout.json")).equals(checkout),"source unchanged after journal loss");
        System.out.println("PASS journal loss preserves existing checkout instead of resetting it");
    }
}
