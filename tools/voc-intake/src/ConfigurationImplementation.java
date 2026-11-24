import com.google.gson.*;
import java.util.*;

/** 재평가 실행 중 프레임만 채집한다. 현재 소스/.class 리소스를 읽지 않는다. */
final class ConfigurationImplementation {
    private ConfigurationImplementation() {}
    static final String SCOPE="INVESTIGATION_REEVALUATION_NOT_INITIAL_QUERY_OR_SOURCE_VERSION";
    static JsonElement observe(JsonObject usage) {
        try {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(frames->
                frames.filter(f->f.getDeclaringClass()==SyntheticDisplayService.class).findFirst()
                    .<JsonElement>map(f->{
                        JsonObject o=new JsonObject();o.addProperty("schema_version",1);o.addProperty("scope",SCOPE);
                        o.addProperty("class_name",f.getDeclaringClass().getName());o.addProperty("method_name",f.getMethodName());o.addProperty("method_descriptor",f.getDescriptor());
                        o.addProperty("usage_digest",ReviewLedger.hash(usage.toString()));
                        o.add("debug_file",f.getFileName()==null?JsonNull.INSTANCE:new JsonPrimitive(f.getFileName()));
                        o.add("debug_line",f.getLineNumber()<0?JsonNull.INSTANCE:new JsonPrimitive(f.getLineNumber()));
                        o.addProperty("source_version","미확인");return o;
                    }).orElse(JsonNull.INSTANCE));
        } catch(SecurityException|UnsupportedOperationException unavailable) {return JsonNull.INSTANCE;}
    }
    /** 저장된 계약만 검사. 새 프레임 채집·현재 파일/행 대조를 하지 않는다. */
    static void validate(JsonElement raw,JsonObject usage) {
        if(raw.isJsonNull()) return;
        JsonObject o=raw.getAsJsonObject();VocIntake.fields(o,"schema_version","scope","class_name","method_name","method_descriptor","usage_digest","debug_file","debug_line","source_version");
        VocIntake.require(WorkLedger.integer(o,"schema_version")==1 && VocIntake.string(o,"scope").equals(SCOPE),"재평가 관측 지원 버전·범위 불일치");
        VocIntake.require(VocIntake.string(o,"class_name").equals("SyntheticDisplayService") && VocIntake.string(o,"method_name").equals("evaluation") && VocIntake.string(o,"method_descriptor").equals("(Lcom/google/gson/JsonElement;Lcom/google/gson/JsonObject;Lcom/google/gson/JsonObject;)Lcom/google/gson/JsonObject;"),"지원된 재평가 실행 메서드 관측 불일치");
        VocIntake.require(VocIntake.string(o,"usage_digest").equals(ReviewLedger.hash(usage.toString())) && VocIntake.string(o,"source_version").equals("미확인"),"재평가 결과 결속·소스 미확인 경계 불일치");
        VocIntake.require(o.get("debug_file").isJsonNull() || (o.get("debug_file").isJsonPrimitive() && o.getAsJsonPrimitive("debug_file").isString() && VocIntake.string(o,"debug_file").matches("[A-Za-z0-9_$.-]{1,200}")),"실행 클래스 디버그 파일명 형식 오류");
        VocIntake.require(o.get("debug_line").isJsonNull() || WorkLedger.integer(o,"debug_line")>=0,"실행 클래스 디버그 행 형식 오류");
    }
}
