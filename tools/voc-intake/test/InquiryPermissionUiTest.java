import com.google.gson.*;
import java.nio.file.*;

/** New synthetic UI fixture only. No humanFix, live AI, sf subprocess or display mutation. */
public final class InquiryPermissionUiTest {
    public static void main(String[] args) throws Exception {
        if(args.length!=1) throw new IllegalArgumentException("metadata path required");
        var fixture=InquiryCatalogTest.waiting();
        Path flow=SalesforceDiscoveryTest.flow(fixture,"500000000000001");
        try(var portal=new InquiryPortal(InquiryCatalogTest.registry(fixture),"HUMAN-TEST-001",VocWorkflowTest.TOOL);
            var detail=new InquiryServer(flow,"HUMAN-TEST-001",VocWorkflowTest.TOOL);
            var readonly=new InquiryServer(flow,null,VocWorkflowTest.TOOL)) {
            JsonObject meta=new JsonObject();meta.addProperty("origin",detail.origin());meta.addProperty("portal",portal.origin());meta.addProperty("readonly",readonly.origin());meta.addProperty("workflow",flow.toString());meta.addProperty("fixture",fixture.dir().toString());meta.addProperty("model","SYNTHETIC_REPLAY_ONLY");meta.addProperty("sf_subprocess_calls",0);
            WorkLifecycle.persist(Path.of(args[0]),meta);System.out.println(meta);System.out.flush();
            new java.util.concurrent.CountDownLatch(1).await();
        }
    }
}
