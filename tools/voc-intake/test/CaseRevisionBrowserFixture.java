import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Host-controlled synthetic CRM event stream; every Salesforce query is injected in memory. */
public final class CaseRevisionBrowserFixture {
    public static void main(String[] args)throws Exception {
        Path root=CaseRevisionTest.engineFixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        Files.copy(CaseRevisionTest.fixture().resolve("systems/salesforce-customer-links.json"),root.resolve("systems/salesforce-customer-links.json"));
        var feed=new ArrayList<JsonObject>();var queries=new java.util.concurrent.atomic.AtomicInteger();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())){
            var watcher=new SalesforceAutoIntake(root,flow,flow.actor("crm-intake"),query->{queries.incrementAndGet();return VocIntake.JSON.toJsonTree(feed).getAsJsonArray();});watcher.poll();
            String body="점포 주문 목록에 주문이 보이지 않고 결제 금액도 맞는지 확인해 주세요.";
            var first=CaseRevisionTest.crm("500QQQQQQQQQQQQQQQ",body,"2026-12-02T00:00:00Z","ORDER-TEST-001");first.addProperty("CreatedDate",java.time.Instant.now().minusSeconds(5).toString());first.addProperty("SystemModstamp",java.time.Instant.now().toString());feed.add(first);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));CaseRevisionTest.await(root,id,"READY");
            var output=ResolutionWorkflow.json("root",root.toString(),"case_identity",id,"owner",owner.origin(),"customer",customer.origin(),"mode","SYNTHETIC_CRM_STREAM_NO_REAL_CALLS");WorkLifecycle.persist(Path.of(args[0]),output);System.out.println("READY synthetic source change browser fixture");
            var worker=Executors.newSingleThreadScheduledExecutor();
            worker.scheduleWithFixedDelay(()->{try{
                for(String command:List.of("change-description","change-order")){
                    Path request=root.resolve(command+"-request");if(Files.exists(request)){
                        var record=feed.get(0).deepCopy();
                        if(command.equals("change-description")){record.addProperty("Description","점포 주문 목록에 주문이 보이지 않습니다. 결제 금액과 통화를 다시 확인해 주세요.");record.addProperty("SystemModstamp",java.time.Instant.now().toString());}
                        else {record.addProperty("Order_Number__c","ORDER-TEST-002");record.addProperty("SystemModstamp",java.time.Instant.now().toString());}
                        feed.set(0,record);Files.move(request,root.resolve(command+"-complete"));
                    }
                }
                watcher.poll();var health=watcher.view();health.addProperty("synthetic_queries",queries.get());WorkLifecycle.persist(root.resolve("synthetic-feed-health.json"),health);
            }catch(Exception failed){System.err.println(failed.getClass().getSimpleName()+": "+failed.getMessage());}},0,200,TimeUnit.MILLISECONDS);
            try{new CountDownLatch(1).await();}finally{worker.shutdownNow();}
        }
    }
}
