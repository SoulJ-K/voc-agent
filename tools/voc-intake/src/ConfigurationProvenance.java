import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 유한한 합성 조회 설정 결속. 소스 파일/행번호를 추측하거나 열지 않는다. */
final class ConfigurationProvenance {
    private ConfigurationProvenance() {}
    static void noLinks(Path path) {
        for(Path p=path.toAbsolutePath();p!=null;p=p.getParent()) VocIntake.require(!Files.isSymbolicLink(p),"설정 원본 경로 링크 금지");
    }
    static JsonObject capture(JsonObject state,Path file) throws Exception {
        noLinks(file);JsonObject p=new JsonObject();p.addProperty("schema_version",2);
        p.addProperty("scope","PRD_SYNTHETIC_PLATFORM_SAVED_READ_NOT_PRODUCTION");
        p.addProperty("source_file",file.toRealPath().toString());p.addProperty("pointer","/query");
        p.addProperty("source_bytes_sha256",VocWorkflow.digest(file));p.addProperty("state_version",SyntheticDisplayService.version(state));
        p.add("instance_id",state.get("instance_id").deepCopy());p.add("target",state.get("target").deepCopy());p.add("backend_anchor",state.get("backend_anchor").deepCopy());
        p.addProperty("query_digest",ReviewLedger.hash(state.get("query").toString()));
        p.add("query_id",state.getAsJsonObject("query").get("query_id").deepCopy());
        p.add("usage",SyntheticDisplayService.evaluation(state.get("model"),state.getAsJsonObject("query"),p));p.addProperty("code_location","미확인");
        return p;
    }
    static JsonObject usage(JsonObject state) {
        return SyntheticDisplayService.evaluation(state.get("model"),state.getAsJsonObject("query"));
    }
    static void validate(JsonObject response,Path expectedFile) {
        JsonObject p=response.getAsJsonObject("configuration_origin"),s=response.getAsJsonObject("data");
        int version=WorkLedger.integer(p,"schema_version");
        String[] fields={"schema_version","scope","source_file","pointer","source_bytes_sha256","state_version","instance_id","target","backend_anchor","query_digest","query_id","usage","code_location"};
        if(version==2) {java.util.List<String> names=new java.util.ArrayList<>(List.of(fields));names.add("implementation_observation");VocIntake.fields(p,names.toArray(String[]::new));ConfigurationImplementation.validate(p.get("implementation_observation"),p.getAsJsonObject("usage"));}
        else VocIntake.fields(p,fields);
        VocIntake.require(Set.of(1,2).contains(version) && WorkLedger.integer(s,"schema_version")==2,"설정 출처 지원 버전 불일치");
        VocIntake.require(VocIntake.string(p,"scope").equals("PRD_SYNTHETIC_PLATFORM_SAVED_READ_NOT_PRODUCTION") && VocIntake.string(p,"pointer").equals("/query") && VocIntake.string(p,"code_location").equals("미확인"),"설정 출처 범위·구현 위치 불명");
        String raw=VocIntake.string(p,"source_file");Path path=Path.of(raw);
        VocIntake.require(path.isAbsolute() && path.normalize().toString().equals(raw) && path.getFileName().toString().equals("display.json"),"설정 원본 경로 형식 오류");
        if(expectedFile!=null) {VocIntake.require(path.equals(expectedFile.toAbsolutePath().normalize()),"신뢰된 서비스 설정 원본 경로 불일치");noLinks(expectedFile);}
        for(String k:List.of("instance_id","target","backend_anchor")) VocIntake.require(p.get(k).equals(s.get(k)),"설정 출처 서비스·대상·원접수 연결 불일치");
        VocIntake.require(VocIntake.string(p,"source_bytes_sha256").matches("[0-9a-f]{64}") && VocIntake.string(p,"state_version").equals(VocIntake.string(response,"version")) && VocIntake.string(p,"state_version").equals(SyntheticDisplayService.version(s)),"설정 원본 지문·응답 버전 불일치");
        VocIntake.require(VocIntake.string(p,"query_digest").equals(ReviewLedger.hash(s.get("query").toString())) && p.get("query_id").equals(s.getAsJsonObject("query").get("query_id")),"다른 조회 조건 출처 금지");
        VocIntake.require(p.get("usage").equals(usage(s)) && p.getAsJsonObject("usage").get("included").equals(s.getAsJsonObject("result").get("included")),"실사용 조건과 저장 결과 모순");
    }
}
