import com.google.gson.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class HistoricalBackfillTest {
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture();
        WorkflowTest.require(ResolutionWorkflow.classifiedTeam("결제팀 · 인증·승인·매입·환불")==ResolutionAgent.Team.PAYMENT,"exact advertised team labels are accepted without guessing");
        WorkflowTest.rejected(()->ResolutionWorkflow.classifiedTeam("임의 팀"));
        WorkflowTest.rejected(()->new CustomerIntakeConnection(root,"가상 검사",29));
        WorkflowTest.rejected(()->new CustomerIntakeConnection(root,"가상 검사",91));
        new CustomerIntakeConnection(root,"가상 검사",60).close();
        var quoted=VocIntake.parseObject("""
            {"step":"HANDOFF","argument":"PAYMENT","evidence":[],"details":{
            "quote":"취소해 주세요.","target":"취소","check":"취소 요청의 거래 원본을 대조하세요","reason":"요청 대상 확인이 필요합니다",
            "missing_source":"거래 원본","required_lookup":"NONE"}}
            """);
        ResolutionAgent.ground(ResolutionAgent.validate(quoted),"취소해 주세요.",java.util.List.of());
        quoted.getAsJsonObject("details").addProperty("check","취소 실행해 주세요");
        WorkflowTest.rejected(()->ResolutionAgent.validate(quoted));
        // The generic intake array cap must not truncate or reject a 145-record host manifest.
        var manifest=ResolutionWorkflow.json("schema_version","1");manifest.addProperty("schema_version",1);manifest.addProperty("synthetic",true);
        var records=new JsonArray();
        for(int i=0;i<145;i++)records.add(ResolutionWorkflow.json("Id","500"+String.format("%015d",i),"CaseNumber",String.format("%08d",i),"Subject","가상 제목","Description","가상 원문","CreatedDate","2026-11-01T00:00:00Z"));
        records.get(144).getAsJsonObject().remove("Description");manifest.add("records",records);
        Path manifestFile=root.resolve("manifest.json");Files.writeString(manifestFile,manifest.toString());
        boolean checkedLast=false;
        try{SalesforceHistoricalBackfill.main(new String[]{root.toString(),manifestFile.toString(),ReviewLedger.hash(Files.readString(manifestFile)),root.resolve("report.json").toString()});}
        catch(IllegalArgumentException expected){checkedLast=expected.getMessage().contains("원문 누락");}
        WorkflowTest.require(checkedLast&&Files.notExists(root.resolve("cases")),"all 145 records are validated before any processing or partial writes");
        var calls=new AtomicInteger();
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            calls.incrementAndGet();
            try(var files=Files.list(root.resolve("cases"))){WorkflowTest.require(VocInboxRunner.read(files.findFirst().orElseThrow()).get("owner").getAsString().equals("미배정"),"no default team may be assigned before validated AI classification");}
            WorkflowTest.require(input.has("historical_classification"),"bounded historical classification is explicit");
            return VocIntake.parseObject("""
                {"classification":{"team":"QUALITY","quote":"단추가 없어요","reason":"받은 상품의 구성품 누락 확인"},
                 "scope":[{"segment":"S1","quote":"단추가 없어요","need":"PRODUCT_DEFECT","role":"REQUEST"}],
                 "step":"HANDOFF","argument":"QUALITY","evidence":[],
                 "details":{"quote":"단추가 없어요","target":"단추","check":"단추 구성품 누락을 확인해 주세요","reason":"누락 여부를 확인해야 하기 때문입니다","missing_source":"출고 검수 원본","required_lookup":"NONE"}}
                """);
        });
        var original=ResolutionWorkflow.json("Id","500000000000001AAA","CaseNumber","00001042","Subject","원문 제목","Description","단추가 없어요","CreatedDate","2026-11-01T00:00:00.000+0000","Status","Closed");
        try(var w=new ResolutionWorkflow(root,model)){
            var actor=w.actor("crm-intake");
            String id=ResolutionWorkflow.crmIdentity(original.get("Id").getAsString());
            w.ingestHistoricalSalesforce(actor,original);
            Path file=root.resolve("cases/"+id+".json");
            for(int n=0;n<300&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");n++)Thread.sleep(10);
            var saved=VocInboxRunner.read(file);
            WorkflowTest.require(saved.get("status").getAsString().equals("WAITING_TEAM")&&saved.get("owner").getAsString().equals("품질팀"),"closed original receives validated classification and read-only investigation");
            WorkflowTest.require(saved.has("classification")&&saved.get("body").getAsString().equals("단추가 없어요"),"classification evidence and exact original remain");
            String before=Files.readString(file);w.ingestHistoricalSalesforce(actor,original);
            WorkflowTest.require(calls.get()==1&&Files.readString(file).equals(before),"repeated delivery neither executes nor changes history");
            WorkflowTest.rejected(()->w.resumeHistoricalInvestigation(id));
            WorkflowTest.rejected(()->w.ingestHistoricalSalesforce(w.actor("customer-verified"),original));
        }
        Path resumedRoot=ResolutionPortalTest.fixture();var turns=new AtomicInteger();
        var resumable=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            int n=turns.incrementAndGet();
            if(n==2)throw new java.io.IOException("synthetic timeout after successful read");
            if(n==1)return VocIntake.parseObject("""
                {"classification":{"team":"QUALITY","quote":"반품 규정","reason":"반품 규정 확인"},
                 "scope":[{"segment":"S1","quote":"반품 규정 알려주세요","need":"RETURN_POLICY","role":"REQUEST"}],
                 "step":"READ_POLICY","argument":"RETURN_POLICY","evidence":[]}
                """);
            if(n==3){WorkflowTest.require(input.getAsJsonArray("earlier_observations").size()==1,"prior successful read survives continuation");return ResolutionWorkflow.json("step","READ_POLICY","argument","RETURN_POLICY");}
            var answer=ResolutionWorkflow.json("step","DRAFT","argument","NONE");var evidence=new JsonArray();evidence.add("O1");answer.add("evidence",evidence);return answer;
        });
        // Lookups require an empty evidence array on both attempts.
        var wrapped=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{var response=resumable.model().decide(input);if(!response.has("evidence"))response.add("evidence",new JsonArray());return response;});
        original.addProperty("Description","반품 규정 알려주세요");
        try(var w=new ResolutionWorkflow(resumedRoot,wrapped)){
            String id=ResolutionWorkflow.crmIdentity(original.get("Id").getAsString());Path file=resumedRoot.resolve("cases/"+id+".json");
            w.ingestHistoricalSalesforce(w.actor("crm-intake"),original);
            for(int i=0;i<300&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(10);
            WorkflowTest.require(VocInboxRunner.read(file).get("status").getAsString().equals("HELD"),"unanswered follow-up is held");
            w.resumeHistoricalInvestigation(id);
            for(int i=0;i<300&&VocInboxRunner.read(file).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(10);
            WorkflowTest.require(turns.get()==4&&VocInboxRunner.read(file).get("status").getAsString().equals("READY"),"only reads resume, with the original inquiry and retained history");
        }
        System.out.println("PASS historical: closed inclusion, actual classification contract, exact original, dedup and host-only access");
    }
}
