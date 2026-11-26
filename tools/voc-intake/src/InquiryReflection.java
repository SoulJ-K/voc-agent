import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 호스트 startup에서 고정한 한 문의의 결과 기록만 연결한다. 엔진/검증을 실행하지 않는다. */
public final class InquiryReflection {
    private final SalesforceAdapter.Scope scope;
    private final Path registry,flow,bindingFile;
    private final String bindingDigest;
    private final SalesforceAdapter.ExecutionPolicy policy;
    private final SalesforceAdapter adapter;
    private final Path testSf;
    private String failureStatus;

    public InquiryReflection(Path directory,SalesforceAdapter.Scope scope,Path registry,SalesforceAdapter.ExecutionPolicy policy) throws Exception {
        this(directory,scope,registry,policy,new SalesforceAdapter.SfReader(scope),null);
    }
    /** 신뢰된 Java 시험 전용. CLI에서 reader/writer/endpoint를 주입할 수 없다. */
    InquiryReflection(Path directory,SalesforceAdapter.Scope scope,Path registry,SalesforceAdapter.ExecutionPolicy policy,SalesforceAdapter.Reader reader,Path testSf) throws Exception {
        this.scope=Objects.requireNonNull(scope);this.registry=registry.toAbsolutePath().normalize();this.policy=Objects.requireNonNull(policy);this.testSf=testSf;
        flow=directory.toAbsolutePath().normalize();SalesforceConnection.safe(flow);policy.requireBinding(scope,this.registry);policy.check(false,true);
        adapter=new SalesforceAdapter(this.registry,scope,reader);bindingFile=this.registry.resolve(scope.key()).resolve("binding.json");
        Path entry=this.registry.resolve(scope.key());VocIntake.require(SalesforceConnection.checkedFlow(entry,adapter.binding(entry)).equals(flow),"화면과 CRM의 현재 workflow 결속 불일치");
        bindingDigest=VocWorkflow.digest(bindingFile);
    }
    void requireFlow(Path directory) {VocIntake.require(flow.equals(directory.toAbsolutePath().normalize()),"화면과 반영 연결의 문의 불일치");}
    private void bound() throws Exception {
        SalesforceConnection.safe(flow);SalesforceConnection.safe(bindingFile);
        VocIntake.require(bindingDigest.equals(VocWorkflow.digest(bindingFile)),"startup 이후 Scope/원문의 결속 변경");policy.requireBinding(scope,registry);
    }
    static JsonObject disconnected() {
        JsonObject out=new JsonObject();out.addProperty("status","NOT_CONNECTED");out.addProperty("message","CRM 자동 반영이 연결되지 않았습니다.");out.add("source_case_id",JsonNull.INSTANCE);out.add("last_verified_at",JsonNull.INSTANCE);return out;
    }
    /** 저장기록만 읽는다. GET으로 sf 조회·POST·복구·모델 실행을 하지 않는다. */
    synchronized JsonObject assessment() {
        try {
            bound();JsonObject out=new InquiryCloseoutAssessment.CrmRead(registry,scope,policy,adapter).projection(flow);bound();
            if(failureStatus!=null) {out.addProperty("status",failureStatus);out.addProperty("reason",message(failureStatus));}
            return out;
        } catch(Exception failure) {
            JsonObject out=InquiryCloseoutAssessment.section("HELD",message("HELD"),null,"고정 CRM 정책·저장 연결 확인; 업무·응답·송신 반복 금지");out.addProperty("source_case_id",scope.caseId());return out;
        }
    }
    static JsonObject display(JsonObject assessment) {
        JsonObject out=assessment.deepCopy();out.add("message",out.get("reason").deepCopy());out.add("last_verified_at",out.get("observed_at").deepCopy());return out;
    }
    synchronized JsonObject view() {
        return display(assessment());
    }
    private static String message(String status) {
        return switch(status) {
            case "VERIFIED" -> "같은 문의의 결과를 CRM 내부 댓글과 독립 조회로 확인했습니다. 저장된 확인이며 현재 외부 재조회는 아닙니다.";
            case "RESULT_UNKNOWN" -> "응답은 수신됐지만 CRM 반영 결과는 불명입니다. 다시 제출하지 말고 원래 시도의 readback 복구를 확인하세요.";
            case "STALE_REFLECTION" -> "CRM에는 과거 결과만 확인됐습니다. 현재 결과의 반영 성공은 아닙니다.";
            case "HELD" -> "응답 수신과 별개로 CRM 반영을 보류했습니다. 현재 권한·고정 정책·원래 기록을 확인하세요. 업무를 다시 실행하지 마세요.";
            default -> "이 결과의 CRM 반영 기록은 아직 없습니다.";
        };
    }
    /** 성공한 새 사람 응답 이후에만 호출. 실패를 업무 수신 오류로 전파하지 않는다. */
    synchronized void afterResponse() {
        try {
            bound();policy.check(false,true);JsonObject shown=adapter.show();
            if(NextAction.bool(shown,"reflection_matches_current_result") && VocIntake.string(shown,"reflection_status").equals("VERIFIED")) {failureStatus=null;return;}
            // 과거 불명 시도를 새 수신으로 재조회/송신하지 않는다. 복구는 기존 recover-readback CLI에서만 한다.
            Path versions=registry.resolve(scope.key()).resolve("policy-reflections");SalesforceConnection.safe(versions);
            if(Files.exists(versions,LinkOption.NOFOLLOW_LINKS)) try(var paths=Files.list(versions)) {
                for(Path version:paths.toList()) {
                    SalesforceConnection.safe(version);JsonObject record=SalesforceConnection.read(version.resolve("reflection.json"));
                    if(!VocIntake.string(record,"status").equals("VERIFIED") && NextAction.bool(record,"attempted")) {failureStatus=VocIntake.string(shown,"reflection_status").equals("STALE_REFLECTION")?"STALE_REFLECTION":"RESULT_UNKNOWN";return;}
                }
            }
            JsonObject reflected=testSf==null?adapter.reflect(policy):adapter.reflectWithPolicy(policy,testSf);failureStatus=VocIntake.string(reflected,"status").equals("VERIFIED")?null:VocIntake.string(reflected,"status");
        } catch(Exception failure) {failureStatus="HELD";}
    }
}
