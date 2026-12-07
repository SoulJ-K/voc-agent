import java.nio.file.*;
import java.util.concurrent.*;

/** New synthetic workspace only. Model responses are fixed; no AI or Salesforce calls. */
public final class CustomerReplyRefreshBrowserFixture {
    private CustomerReplyRefreshBrowserFixture() {}
    public static void main(String[] args) throws Exception {
        if(args.length!=1)throw new IllegalArgumentException("new URL file required");
        Path output=Path.of(args[0]);if(Files.exists(output))throw new IllegalArgumentException("do not overwrite a prior trial");
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        ResolutionWorkflow.CaseReader blocked=id->{throw new IllegalArgumentException("Salesforce blocked for synthetic UI QA");};
        var model=ResolutionPortalTest.fixed();
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,CustomerIntakeTest.synthetic(),blocked,null);
            var product=InquiryPortal.forResolution(root,"product",tool,model,null,blocked,null)){
            var result=ResolutionWorkflow.json("customer",customer.origin(),"product",product.origin(),"root",root.toString(),"mode","FIXED_TEST_RESPONSE","salesforce","BLOCKED");
            WorkLifecycle.persist(output,result);System.out.println(result);System.out.flush();new CountDownLatch(1).await(20,TimeUnit.MINUTES);
        }
    }
}
