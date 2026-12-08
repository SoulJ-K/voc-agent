import java.nio.file.*;

/** The public runtime must never select a synthetic response adapter. */
public final class LiveConsoleRuntimeTest {
    public static void main(String[] args) throws Exception {
        WorkflowTest.require(VocConsoleApp.status()==null,"inactive runtime must not advertise actual AI or automatic intake");
        Path root=WorkflowTest.scratch();
        var live=ResolutionAgent.live(root);var intake=ResolutionAgent.live(root,CustomerIntake.PROMPT);
        WorkflowTest.require(live.mode().equals(ResolutionAgent.LIVE)&&intake.mode().equals(ResolutionAgent.INTAKE_LIVE),"actual runtime adapters keep their real transport identities");
        WorkflowTest.require(intake.model() instanceof CustomerIntakeConnection,"intake uses the dedicated isolated real connection");
        ((CustomerIntakeConnection)intake.model()).close();
        WorkflowTest.require(Files.notExists(root.resolve("model-runs")),"opening a runtime or viewing health must not invoke AI");
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        Path scope=ResolutionPortalTest.fixture();
        var unavailable=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{calls.incrementAndGet();throw new java.io.IOException("synthetic unanswered first decision");});
        try(var workflow=new ResolutionWorkflow(scope,unavailable)){
            var customer=workflow.actor("customer-verified");
            var created=workflow.submit(customer,ResolutionWorkflow.json("submission_id",java.util.UUID.randomUUID().toString(),"body","이 상품 한 짝의 무게를 알려 주세요.","context_ref","product:trail-flex:fog-270"));
            String id=created.get("case_identity").getAsString();Path file=scope.resolve("cases/"+id+".json");
            for(int i=0;i<200&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(10);
            workflow.resumeUnconfirmedInitialInvestigation(id);
            for(int i=0;i<200&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(10);
            WorkflowTest.require(calls.get()==2,"one host resume uses same inquiry without another intake");
            boolean rejected=false;try{workflow.resumeUnconfirmedInitialInvestigation(id);}catch(IllegalArgumentException expected){rejected=true;}
            WorkflowTest.require(rejected&&calls.get()==2,"recovery cannot repeatedly execute an unresolved inquiry");
        }
        System.out.println("PASS live runtime: inactive health, real transport identity, isolated intake connection and no model-on-view side effect");
    }
}
