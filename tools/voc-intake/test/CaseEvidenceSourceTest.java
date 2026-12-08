import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

public final class CaseEvidenceSourceTest {
    static final String ID="500000000000001AAA",OTHER="500000000000002AAA";
    static JsonObject result(JsonObject... rows){var o=new JsonObject();o.addProperty("done",true);o.addProperty("totalSize",rows.length);o.add("records",VocIntake.JSON.toJsonTree(rows));return o;}
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture();var original=ResolutionWorkflow.json("Id",ID,"CaseNumber","00001042","Subject","원문","Description","주문이 안 보여요","Order_Number__c","ORDER-001","Error_Code__c","ORD-500");
        var requests=new ArrayList<String>();
        var source=new SalesforceCaseEvidence(root,q->{
            requests.add(q);WorkflowTest.require(!q.contains("Expected_SOP")&&!q.contains("Resolved_SOP")&&!q.contains("Resolution_Suggestion"),"evaluation labels never cross into investigation");
            if(q.contains("FROM Organization"))return result(ResolutionWorkflow.json("Id","00D000000000001","OrganizationType","Developer Edition"));
            if(q.contains("FROM Case "))return result(original);
            if(q.contains("FROM Incident_Log__c"))return result(ResolutionWorkflow.json("Id","a00000000000001AAA","Case__c",ID,"Order_Number__c","ORDER-001","Error_Code__c","ORD-500","Message__c","주문 저장 응답 지연","Occurred_At__c","2026-10-01T00:00:00Z","Log_Level__c","ERROR"));
            if(q.contains("FROM SOP__c"))return result(ResolutionWorkflow.json("Id","a01000000000001AAA","Name","주문 지연 절차","Error_Code__c","ORD-500","Category__c","주문","Steps__c","주문 원본을 대조하세요. 취소는 별도 권한이 필요합니다."));
            return result();
        },Clock.systemUTC(),"00D000000000001");
        var row=ResolutionWorkflow.json("id",ResolutionWorkflow.crmIdentity(ID),"body","주문이 안 보여요","crm_subject","원문","owner","주문팀","customer","guest:"+"0".repeat(32));
        row.add("crm_source",ResolutionWorkflow.json("Id",ID,"CaseNumber","00001042"));
        var input=new LinkedHashMap<String,JsonObject>();input.put(ID,row);
        source.refresh(input);var evidence=source.read(row);
        WorkflowTest.require(evidence.getAsJsonArray("logs").size()==1&&evidence.getAsJsonArray("procedures").size()==1,"actual case/order links expose source rows");
        WorkflowTest.require(evidence.getAsJsonArray("orders").isEmpty(),"logs do not create an order or authorize a customer");
        int before=requests.size();source.read(row);WorkflowTest.require(requests.size()==before,"viewing cached evidence never polls Salesforce again");
        var other=row.deepCopy();other.getAsJsonObject("crm_source").addProperty("Id",OTHER);WorkflowTest.rejected(()->source.read(other));
        var changed=row.deepCopy();changed.addProperty("body","다른 원문");WorkflowTest.rejected(()->source.read(changed));
        var stale=new SalesforceCaseEvidence(root,q->{throw new AssertionError("cache reads cannot query");},Clock.offset(Clock.systemUTC(),Duration.ofSeconds(601)),"00D000000000001");
        WorkflowTest.rejected(()->stale.read(row));
        var fail=new SalesforceCaseEvidence(root,q->{var broken=result();broken.addProperty("done",false);return broken;},Clock.systemUTC(),"00D000000000001");
        boolean unavailable=false;try{fail.refresh(input);}catch(IllegalArgumentException expected){unavailable=true;}
        WorkflowTest.require(unavailable,"partial reads fail the entire refresh");
        WorkflowTest.rejected(()->source.read(row));
        WorkflowTest.require(Files.notExists(root.resolve("cases")),"source discovery neither ingests nor executes business work");
        System.out.println("PASS case evidence: scoped original joins, missing orders, complete reads, cache, source revision and evaluation isolation");
    }
}
