import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

public final class SalesforceAutoIntakeTest {
    public static void main(String[] args) throws Exception {
        Path root = ResolutionPortalTest.fixture();
        var rows = new LinkedHashMap<String, JsonObject>();
        String timestamp = "2026-11-30T06:00:00.000+0000";
        var old = make("500AAAAAAAAAAAAAAA",timestamp);
        var fresh = make("500BBBBBBBBBBBBBBB",timestamp);
        rows.put(old.get("Id").getAsString(),old);
        var fixed = ResolutionPortalTest.fixed();
        try (var flow = new ResolutionWorkflow(root,fixed)) {
            var actor=flow.actor("crm-intake");
            SalesforceAutoIntake.Reader reader = query -> {
                var result = new JsonArray();
                for(var record:rows.values()) result.add(record);
                return result;
            };
            var watcher = new SalesforceAutoIntake(root,flow,actor,reader);
            watcher.poll();
            check(flow.list(actor).getAsJsonArray("cases").isEmpty(),"기존 문의 제외");
            rows.put(fresh.get("Id").getAsString(),fresh);
            watcher.poll();
            new SalesforceAutoIntake(root,flow,actor,reader).poll();
            var cases = flow.list(actor).getAsJsonArray("cases");
            check(cases.size()==1,"재시작과 중복 수신 후에도 한 건");
            var file=root.resolve("cases").resolve(cases.get(0).getAsJsonObject().get("case_identity").getAsString()+".json");
            var deadline=java.time.Instant.now().plusSeconds(12);
            var stored=VocInboxRunner.read(file);
            while(stored.get("status").getAsString().equals("INVESTIGATING") && java.time.Instant.now().isBefore(deadline)){
                Thread.sleep(20);
                stored=VocInboxRunner.read(file);
            }
            check(!stored.get("status").getAsString().equals("INVESTIGATING"),"조사 종료 확인");
            check(stored.get("model_phase").getAsInt()==1,"조사 한 번만 시작");
        }
        System.out.println("PASS 신규 문의, 시작 시각 경계, 중복 수신, 재시작");
    }
    static JsonObject make(String id,String time) {
        var row=ResolutionWorkflow.json("Id",id,"Subject","[FASHION-AUTO-TEST] 가상 문의","CaseNumber","00000","Description","반품 신청 기간이 며칠인지 규정이 궁금합니다.","Origin","Web","CreatedDate",time);
        for(String key:List.of("Product__c","Order_Number__c","ContactId","AccountId","AssetId")) row.add(key,JsonNull.INSTANCE);
        return row;
    }
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
