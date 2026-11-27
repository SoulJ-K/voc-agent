import com.google.gson.*;
import java.time.Instant;
import java.util.*;

/** 안전 장부에 송신 전 의도·송신 불명 경계·관측 결과를 추가한다. */
public final class ResendLedger {
    static final Set<String> EVENTS=Set.of("SEND_INTENT_RECORDED","SEND_ATTEMPT_STARTED","SHARED_ATTEMPT_LINKED","SEND_RESULT_OBSERVED");
    static final List<String> IDENTITY=List.of("action_id","operation_key","backend_instance","work_id","decision_event_id","actor","target","expected_version","original_order_digest","attempt_id","policy","checks");
    static JsonObject view(JsonObject state,String actionId) {
        JsonObject found=null;for(JsonElement raw:state.getAsJsonArray("events")) {JsonObject event=raw.getAsJsonObject();if(EVENTS.contains(VocIntake.string(event,"type")) && VocIntake.string(event.getAsJsonObject("data"),"action_id").equals(actionId)) found=event.getAsJsonObject("data").getAsJsonObject("entry");}return found==null?null:found.deepCopy();
    }
    static void apply(Map<String,JsonObject> entries,Map<String,JsonObject> prepared,String type,JsonObject data) {
        VocIntake.fields(data,"action_id","entry");String id=VocIntake.string(data,"action_id");JsonObject entry=VocIntake.object(data.get("entry"));
        JsonObject fields = entry.deepCopy();
        if (fields.has("shared_attempt_id")) {
            VocIntake.require(VocIntake.string(fields,"shared_attempt_id").matches("ATTEMPT-[0-9a-f-]{36}")
                && Set.of("SHARED_ATTEMPT_LINKED","SEND_RESULT_OBSERVED").contains(type), "공유 송신 참조 형식 오류");
            fields.remove("shared_attempt_id");
        }
        VocIntake.fields(fields,"action_id","operation_key","backend_instance","work_id","decision_event_id","actor","target","expected_version","original_order_digest","attempt_id","policy","checks","phase","outcome","verification","recorded_at","resolved","customer_response_status","next_action");
        VocIntake.require(prepared.containsKey(id) && VocIntake.string(entry,"action_id").equals(id),"준비된 의도에 연결된 송신만 기록");JsonObject source=prepared.get(id);for(String k:List.of("operation_key","work_id","decision_event_id","target")) VocIntake.require(entry.get(k).equals(source.get(k)),"송신 중 원래 실행 대상·판단 변경 금지");
        ExecutionSafety.validateGrant(entry.getAsJsonObject("policy"),entry.getAsJsonObject("target"),VocIntake.string(entry,"actor"),"PREPARE_RESEND");ExecutionSafety.validateGrant(entry.getAsJsonObject("policy"),entry.getAsJsonObject("target"),VocIntake.string(entry,"actor"),"EXECUTE_RESEND");
        VocIntake.require(!NextAction.bool(entry,"resolved") && VocIntake.string(entry,"customer_response_status").equals("NOT_SENT"),"외부 접수와 VOC 해결/고객 발송 구분");Instant.parse(VocIntake.string(entry,"recorded_at"));
        JsonObject checks=entry.getAsJsonObject("checks");VocIntake.require(checks.keySet().equals(new HashSet<>(NextAction.SAFETY_GAPS)),"송신 경계 8개 검사 근거 필요");for(String name:checks.keySet()) VocIntake.require(VocIntake.string(checks.getAsJsonObject(name),"state").equals("PASS"),"미확인 안전 조건에서 송신 이력 금지");
        JsonObject prior=entries.get(id);String phase=VocIntake.string(entry,"phase");
        if(type.equals("SEND_INTENT_RECORDED")) VocIntake.require(prior==null && phase.equals("INTENT") && VocIntake.string(entry,"outcome").equals("NOT_SENT") && entry.get("verification").isJsonNull(),"송신 전 의도 중복·잘못된 상태");
        else {VocIntake.require(prior!=null,"송신 전 의도 근거 필요");for(String k:IDENTITY) VocIntake.require(prior.get(k).equals(entry.get(k)),"송신 시도 정체성 변경 금지");
            if(type.equals("SHARED_ATTEMPT_LINKED"))
                VocIntake.require(VocIntake.string(prior,"phase").equals("INTENT") && phase.equals("SHARED_ATTEMPT")
                    && entry.has("shared_attempt_id") && VocIntake.string(entry,"outcome").equals("SEND_UNCERTAIN")
                    && entry.get("verification").isJsonNull(), "문의별 송신 의도에 기존 시도만 연결");
            else if(type.equals("SEND_ATTEMPT_STARTED")) VocIntake.require(VocIntake.string(prior,"phase").equals("INTENT") && phase.equals("ATTEMPT_RECORDED") && VocIntake.string(entry,"outcome").equals("SEND_UNCERTAIN") && entry.get("verification").isJsonNull(),"같은 의도의 반복 송신 시도 금지");
            // 복구 관측은 실제 HTTP 조회 근거다. 잃은 송신 시도 이력을 새로 만들지 않는다.
            else {VocIntake.require(Objects.equals(prior.get("shared_attempt_id"),entry.get("shared_attempt_id")), "기존 공유 송신 참조 변경 금지");VocIntake.require(Set.of("INTENT","ATTEMPT_RECORDED","SHARED_ATTEMPT","OBSERVED").contains(VocIntake.string(prior,"phase")) && phase.equals("OBSERVED") && !entry.get("verification").isJsonNull(),"송신 경계 이후 실제 조회 근거 필요");String observed=OrderResend.outcome(entry.getAsJsonObject("verification"),entry.getAsJsonObject("target"),VocIntake.string(entry,"backend_instance"),VocIntake.string(entry,"original_order_digest"));VocIntake.require(observed.equals(VocIntake.string(entry,"outcome")),"실제 외부 조회와 결과 표시 불일치");JsonObject expected=entry.deepCopy();OrderResend.observed(expected,entry.getAsJsonObject("verification"));VocIntake.require(expected.get("next_action").equals(entry.get("next_action")),"실제 외부 관측과 후속 행동 표시 불일치");}
        }
        entries.put(id,entry);
    }
    static void append(JsonObject state,java.nio.file.Path file,String type,JsonObject entry) throws Exception {JsonObject data=new JsonObject();data.add("action_id",entry.get("action_id").deepCopy());data.add("entry",entry.deepCopy());SafetyLedger.append(state,file,type,data);}
}
