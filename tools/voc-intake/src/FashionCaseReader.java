import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Only the host-approved synthetic fashion cohort may cross the CRM-to-model boundary. */
final class FashionCaseReader {
    private static Map<String,String> cohort() throws Exception {
        Path source = Path.of(Objects.requireNonNull(System.getenv("VOC_FASHION_CANDIDATES"),
            "가상 문의 후보 파일 설정 필요"));
        var subjects = new LinkedHashMap<String,String>();
        for (var element : VocInboxRunner.read(source).getAsJsonArray("records")) {
            var record = element.getAsJsonObject();
            String subject = record.get("Subject").getAsString();
            VocIntake.require(subject.matches("\\[FASHION-(?:VOC-(?:00[1-9]|0[1-9][0-9]|100)|DEMO-0[1-9])\\] .+") &&
                subjects.put(subject, record.get("Description").getAsString()) == null, "가상 문의 식별표 확인 필요");
        }
        VocIntake.require(subjects.size()==109,"검증된 109건의 후보 파일 필요");
        return subjects;
    }

    static JsonArray query(String selected) throws Exception {
        var allowed = cohort();
        boolean detail = selected != null;
        if (detail) VocIntake.require(selected.matches("500[A-Za-z0-9]{15}"), "Case 식별자 오류");
        String fields = "Id,Subject,CaseNumber" + (detail ? ",CreatedDate,SystemModstamp,LastModifiedDate,OwnerId,Status,Description,Origin,Product__c,Order_Number__c,ContactId,AccountId,AssetId" : "");
        String filter = detail ? "Id = '" + selected + "'" : "(Subject LIKE '[FASHION-VOC-%' OR Subject LIKE '[FASHION-DEMO-%')";
        var result = readQuery("SELECT "+fields+" FROM Case WHERE "+filter+" ORDER BY Subject LIMIT 2000");
        var rows = new JsonArray();
        var seen = new HashSet<String>();
        for (var entry : result) {
            var row = entry.getAsJsonObject();
            String name = row.get("Subject").getAsString();
            if (!allowed.containsKey(name)) continue;
            VocIntake.require(seen.add(name),"동일한 패션 문의 제목이 여러 건입니다");
            if (detail) VocIntake.require(allowed.get(name).equals(row.get("Description").getAsString()),
                "승인된 가상 원문과 현재 Case가 다릅니다");
            row.remove("attributes");
            rows.add(row);
        }
        return rows;
    }

    static JsonArray readQuery(String soql) throws Exception {
        Path output = Files.createTempFile("voc-case-read-", ".json");
        try {
            var proc = new ProcessBuilder("sf","data","query","-o","voc","--json","-q",
                soql)
                .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!proc.waitFor(30,TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                throw new IllegalStateException("Salesforce 조회 시간 초과");
            }
            VocIntake.require(proc.exitValue()==0,"Salesforce voc 조회 실패");
            return JsonParser.parseString(Files.readString(output)).getAsJsonObject()
                .getAsJsonObject("result").getAsJsonArray("records");
        } finally { Files.deleteIfExists(output); }
    }
}
