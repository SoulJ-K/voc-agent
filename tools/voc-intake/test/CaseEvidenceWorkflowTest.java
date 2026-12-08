import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class CaseEvidenceWorkflowTest {
    static JsonObject advice(boolean first){
        var out=VocIntake.parseObject("""
            {"step":"HANDOFF","argument":"ORDER","evidence":[],"details":{"quote":"주문이 안 보여요","target":"주문","check":"주문 원본의 존재와 앱 표시 기록을 대조해 주세요","reason":"현재 거래 원본을 추가로 확인해야 합니다","missing_source":"주문 원본과 앱 표시 기록","required_lookup":"NONE"}}
            """);
        if(first){out.add("classification",ResolutionWorkflow.json("team","ORDER","quote","주문이 안 보여요","reason","주문 표시 확인"));out.add("scope",JsonParser.parseString("[{\"segment\":\"S1\",\"quote\":\"주문이 안 보여요\",\"need\":\"ORDER_VISIBILITY\",\"role\":\"REQUEST\"}]"));}
        else out.getAsJsonArray("evidence").add("O1");return out;
    }
    static void done(Path file)throws Exception{for(int i=0;i<400&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(10);}
    public static void main(String[] args)throws Exception{
        Path root=ResolutionPortalTest.fixture();String sf=CaseEvidenceSourceTest.ID;
        var original=ResolutionWorkflow.json("Id",sf,"CaseNumber","00001042","Subject","원문","Description","주문이 안 보여요","Order_Number__c","ORDER-001","Error_Code__c","ORD-500","CreatedDate","2026-11-01T00:00:00Z");
        var source=new SalesforceCaseEvidence(root,q->{
            if(q.contains("FROM Organization"))return CaseEvidenceSourceTest.result(ResolutionWorkflow.json("Id","00D000000000001","OrganizationType","Developer Edition"));
            if(q.contains("FROM Case "))return CaseEvidenceSourceTest.result(original);
            if(q.contains("FROM Incident_Log__c"))return CaseEvidenceSourceTest.result(ResolutionWorkflow.json("Id","a00000000000001AAA","Case__c",sf,"Order_Number__c","ORDER-001","Error_Code__c","ORD-500","Message__c","주문 저장 응답 지연"));
            return CaseEvidenceSourceTest.result();
        },Clock.systemUTC(),"00D000000000001");
        var calls=new AtomicInteger();var adapter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            int n=calls.incrementAndGet();if(n==1)return advice(true);
            var observations=input.getAsJsonArray("observations");
            WorkflowTest.require(observations.size()==1&&observations.get(0).getAsJsonObject().get("tool").getAsString().equals("READ_CASE_RECORDS"),"connected facts are actually read before another model handoff");
            WorkflowTest.require(observations.get(0).getAsJsonObject().get("finding").getAsString().contains("주문 저장 응답 지연"),"model receives the independently queried raw observation");
            WorkflowTest.require(observations.get(0).getAsJsonObject().getAsJsonArray("confirms").isEmpty(),"a log cannot prove payment, ownership or the entire request");return advice(false);
        });
        try(var w=new ResolutionWorkflow(root,adapter,null,x->new JsonArray(),null,source)){
            var actor=w.actor("crm-intake");w.ingestHistoricalSalesforce(actor,original);String id=ResolutionWorkflow.crmIdentity(sf);Path file=root.resolve("cases/"+id+".json");done(file);
            var before=VocInboxRunner.read(file);var previousHistory=before.getAsJsonArray("history").deepCopy();int phase=before.get("model_phase").getAsInt();
            source.refresh(Map.of(sf,before));WorkflowTest.require(w.reviewConnectedSources(actor,id),"new source revision starts a real investigation");done(file);var after=VocInboxRunner.read(file);
            WorkflowTest.require(calls.get()==2&&after.get("status").getAsString().equals("WAITING_TEAM"),"actual model review completes after source read");
            WorkflowTest.require(after.get("model_phase").getAsInt()==phase&&after.get("customer").equals(before.get("customer")),"source review cannot consume customer phases or create verified ownership");
            for(int i=0;i<previousHistory.size();i++)WorkflowTest.require(previousHistory.get(i).equals(after.getAsJsonArray("history").get(i)),"prior history remains an exact prefix");
            WorkflowTest.require(after.getAsJsonArray("staff_task_history").size()==1&&after.get("body").equals(before.get("body")),"prior staff work and exact body remain");
            String saved=Files.readString(file);source.refresh(Map.of(sf,after));WorkflowTest.require(!w.reviewConnectedSources(actor,id)&&calls.get()==2&&Files.readString(file).equals(saved),"another successful source refresh cannot execute unchanged evidence again or rewrite history");
            WorkflowTest.rejected(()->w.reviewConnectedSources(w.actor("customer-verified"),id));
            var empty=new SalesforceCaseEvidence(root,q->{
                if(q.contains("FROM Organization"))return CaseEvidenceSourceTest.result(ResolutionWorkflow.json("Id","00D000000000001","OrganizationType","Developer Edition"));
                if(q.contains("FROM Case "))return CaseEvidenceSourceTest.result(original);return CaseEvidenceSourceTest.result();
            },Clock.systemUTC(),"00D000000000001");
            empty.refresh(Map.of(sf,after));WorkflowTest.require(!w.reviewConnectedSources(actor,id)&&calls.get()==2,"missing source records are reported without another pointless model run");
        }
        System.out.println("PASS source review: actual lookup before AI, scope isolation, history prefix, unchanged customer phase and idempotent revisions");
    }
}
