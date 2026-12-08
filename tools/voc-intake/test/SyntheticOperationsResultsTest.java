import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Revalidates saved actual model results against immutable per-Case facts, using the final validator. */
public final class SyntheticOperationsResultsTest {
    public static void main(String[] args)throws Exception {
        var versions=new HashMap<String,SyntheticOperations>();SyntheticOperations first=null;
        for(int i=1;i<args.length;i++){var s=new SyntheticOperations(Path.of(args[i]));versions.put(s.fingerprint,s);if(first==null)first=s;else VocIntake.require(first.identities().equals(s.identities()),"가상 원본 버전별 대상 불일치");}
        var counts=new TreeMap<String,Integer>();
        for(String id:Objects.requireNonNull(first).identities()){
            var row=VocInboxRunner.read(Path.of(args[0]).resolve("cases/"+id+".json"));
            VocIntake.require(row.has("simulation_review"),"전체 132건 조사 미완료");var review=row.getAsJsonObject("simulation_review");
            var source=versions.get(VocIntake.string(review,"fingerprint"));
            VocIntake.require(VocIntake.string(review,"state").equals("COMPLETE")&&source!=null,"일부 실패·미완료를 전체 성공으로 볼 수 없습니다");
            var report=source.validate(source.read(row),review.getAsJsonObject("report"));
            String status=report.getAsJsonArray("human_actions").isEmpty()?"READY":"WAITING_TEAM";
            VocIntake.require(VocIntake.string(row,"status").equals(status)&&!row.has("operation")&&!row.has("task")&&!row.has("staff_report"),"조회 결과와 상태·무실행 경계 불일치");
            VocIntake.require(row.getAsJsonArray("model_history").asList().stream().anyMatch(raw->{var e=raw.getAsJsonObject();return e.get("type").getAsString().equals("SYNTHETIC_RESPONSE")&&e.get("data").equals(report);}),"실제 모델 응답과 저장 결과 불일치");counts.merge(status,1,Integer::sum);
        }
        System.out.println("PASS actual 132-case results revalidated with final source: "+counts);
    }
}
