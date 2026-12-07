import java.nio.file.*;
import java.util.concurrent.CountDownLatch;

/** Fresh offline browser fixture. Original fixed ports and data are never used. */
public final class CompletionBrowserFixture {
    public static void main(String[] args) throws Exception {
        Path root=ResolutionEngineBridgeTest.fixture(true),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        Path paymentRoot=ResolutionEngineBridgeTest.fixture(true);
        var source=VocInboxRunner.read(paymentRoot.resolve("engine-origins.json"));source.getAsJsonObject("payment").addProperty("amount",19000);WorkLifecycle.persist(paymentRoot.resolve("engine-origins.json"),source);
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());
            var paymentCustomer=InquiryPortal.forResolution(paymentRoot,"customer-verified",tool,ResolutionPortalTest.fixed());
            var payment=InquiryPortal.forResolution(paymentRoot,"payment",tool,ResolutionPortalTest.fixed());
            var paymentOrder=InquiryPortal.forResolution(paymentRoot,"order",tool,ResolutionPortalTest.fixed())) {
            String policy=ResolutionOperationsTest.submit(customer,root);
            var ready=ResolutionEngineBridgeTest.submit(customer,root);var waiting=ResolutionEngineBridgeTest.submit(paymentCustomer,paymentRoot);
            var output=ResolutionWorkflow.json("root",root.toString(),"payment_root",paymentRoot.toString(),"customer",customer.origin(),"order",order.origin(),
                "payment",payment.origin(),"payment_order",paymentOrder.origin(),"policy",policy,"ready",ready.get("id").getAsString(),"waiting",waiting.get("id").getAsString());
            WorkLifecycle.persist(Path.of(args[0]),output);System.out.println("READY offline browser fixture");
            var worker=java.util.concurrent.Executors.newSingleThreadScheduledExecutor();
            worker.scheduleWithFixedDelay(()->{try {
                Path trigger=paymentRoot.resolve("correct-payment-request");if(Files.exists(trigger)) {
                    HumanResponseFollowupTest.correctPayment(ResolutionEngineBridge.checked(paymentRoot,waiting),false);Files.move(trigger,paymentRoot.resolve("correct-payment-complete"));
                }
            }catch(Exception failure){System.err.println(failure.getClass().getSimpleName());}},0,100,java.util.concurrent.TimeUnit.MILLISECONDS);
            try{new CountDownLatch(1).await();}finally{worker.shutdownNow();}
        }
    }
}
