import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** New main features survive order correction; all sources and Salesforce transports are synthetic. */
public final class MainDevelopmentIntegrationTest {
    private MainDevelopmentIntegrationTest() {}
    private static void correctionPreservesMain(boolean portal) throws Exception {
        Path root=StaffManagementTest.fixture();
        String id=UUID.nameUUIDFromBytes("role-test:0".getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        Path file=root.resolve("cases").resolve(id+".json");var row=VocInboxRunner.read(file);
        if(portal){
            row.add("salesforce_case",ResolutionWorkflow.json("Id",SalesforcePortalIntakeTest.CASE,"CaseNumber","SYNTHETIC-001","Subject","가상 고객 접수"));
            row.add("intake_review",ResolutionWorkflow.json("summary","고객이 확인한 가상 원문"));
        }else row.addProperty("crm_subject","가상 수동 접수 문의");
        WorkLifecycle.persist(file,row);var release=new CountDownLatch(1);
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{release.await();return ResolutionPortalTest.fixed().model().decide(input);});
        try(var flow=new ResolutionWorkflow(root,model)){
            var admin=flow.actor("staff-admin");var owner=flow.actor("staff-agent-0");
            var before=StaffManagementTest.row(flow,admin,0);
            flow.manage(admin,StaffManagementTest.assignment(before,"staff-agent-0","정정 후 담당 이력 보존 확인"));
            var saved=VocInboxRunner.read(file);
            var request=ResolutionWorkflow.json("case_identity",id,"id",UUID.randomUUID().toString(),
                "basis",ResolutionOperations.basis(saved),"order_id","F-ONE","reason","본인 주문 원본을 확인해 정정");
            flow.correctOrder(owner,request);
            var corrected=VocInboxRunner.read(file);
            WorkflowTest.require(saved.get("management_history").equals(corrected.get("management_history")),"order correction preserves latest-main manager assignment history");
            WorkflowTest.require(saved.get("owner_account").equals(corrected.get("owner_account")),"assigned staff preserved");
            if(portal)for(String key:List.of("salesforce_case","intake_review"))
                WorkflowTest.require(saved.get(key).equals(corrected.get(key)),"portal intake identity and customer-confirmed context preserved: "+key);
            var view=StaffManagementTest.row(flow,admin,0);
            WorkflowTest.require(view.has("management")&&view.getAsJsonObject("management").getAsJsonArray("history").size()==1,"manager can still audit the same inquiry");
            if(portal)WorkflowTest.require(view.get("case_number").getAsString().equals("SYNTHETIC-001"),"same Salesforce Case number after correction");
        }finally{release.countDown();}
    }
    private static void portalAndImportedScopes() throws Exception {
        Path root=ResolutionPortalTest.fixture();SalesforcePortalIntakeTest.policy(root);var transport=new SalesforcePortalIntakeTest.Fake(root);
        try(var flow=SalesforcePortalIntakeTest.flow(root,transport)){
            var received=flow.submit(flow.actor("customer-verified"),SalesforcePortalIntakeTest.payload(UUID.randomUUID().toString()));
            String id=received.get("case_identity").getAsString();CaseRevisionTest.await(root,id,"PRODUCT_ANSWERED");
            var duplicate=flow.ingestSalesforce(flow.actor("crm-intake"),transport.cases.get(0),true);
            WorkflowTest.require(duplicate.get("case_identity").getAsString().equals(id)&&transport.creates==1,"CRM duplicate cannot replace or recreate a portal intake");
            WorkflowTest.require(!flow.trackedSalesforceIds(flow.actor("crm-intake")).contains(SalesforcePortalIntakeTest.CASE),"separate portal approval does not grant imported-cohort polling access");
        }
    }
    public static void main(String[] args) throws Exception {
        String prior=System.getProperty("voc.console.staff-collaboration");System.setProperty("voc.console.staff-collaboration","true");
        try{correctionPreservesMain(false);correctionPreservesMain(true);portalAndImportedScopes();}
        finally{if(prior==null)System.clearProperty("voc.console.staff-collaboration");else System.setProperty("voc.console.staff-collaboration",prior);}
        System.out.println("PASS main integration: assignment history, assigned staff, portal identity and independent CRM scope survive correction/deduplication; external calls=0");
    }
}
