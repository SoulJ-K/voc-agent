import com.google.gson.*;
import java.util.*;

/** AI 다음 행동 제안의 근거·범위 검사. 실행 허가는 생성하지 않는다. */
public final class NextAction {
    static final List<String> SAFETY_GAPS=List.of("CURRENT_ACTION_AUTHORITY","EXECUTION_POLICY","EXTERNAL_CONDITIONAL_EXECUTION","EXTERNAL_IDEMPOTENCY","DUPLICATE_AND_CONFLICT_CHECK","STOP_AND_HANDOVER_CHECK","PRE_SEND_RECORD","FRESH_STATE_AT_EXECUTION");
    record Route(String action,String reason,List<String> gaps) {}
    static JsonObject validate(String workId,JsonObject policy,JsonObject observations,String raw) {
        JsonObject proposal=VocIntake.parseObject(raw);VocIntake.fields(proposal,"work_id","policy_version","next_action","reason_codes","evidence_ids","unknowns","cause","resolved","action_permission","customer_response_status");
        VocIntake.require(VocIntake.string(proposal,"work_id").equals(workId) && proposal.get("policy_version").equals(policy.get("version")),"판단 업무·정책 버전 불일치");
        Route route=route(policy,observations);
        VocIntake.require(VocIntake.string(proposal,"next_action").equals(route.action()) && strings(proposal,"reason_codes").equals(Set.of(route.reason())) && strings(proposal,"unknowns").equals(new HashSet<>(route.gaps())),"현재 원본에 맞지 않거나 필수 미확인이 누락된 제안");
        Set<String> ids=new HashSet<>();for(JsonElement row:VocIntake.array(observations,"observations")) ids.add(VocIntake.string(row.getAsJsonObject().getAsJsonObject("response"),"result_id"));
        VocIntake.require(ids.size()==3 && strings(proposal,"evidence_ids").equals(ids),"판단 근거 누락·중복·불일치");
        VocIntake.require(proposal.get("cause").isJsonNull() && !bool(proposal,"resolved") && VocIntake.string(proposal,"action_permission").equals("NONE") && VocIntake.string(proposal,"customer_response_status").equals("NOT_SENT"),"원인 확정·해결·조치 허용·고객 발송 주장 금지");
        return proposal;
    }
    static Route route(JsonObject policy,JsonObject observations) {
        validateFacts(policy,observations);
        Map<String,JsonObject> rows=new HashMap<>();
        for(JsonElement element:VocIntake.array(observations,"observations")) {JsonObject row=VocIntake.object(element);VocIntake.require(rows.put(VocIntake.string(row,"tool"),row)==null,"중복 원본 근거");}
        VocIntake.require(rows.keySet().equals(Set.of("get_order","get_payment","get_merchant_status")),"세 원본 근거 필요");
        Set<String> statuses=new HashSet<>();for(JsonObject row:rows.values()) statuses.add(VocIntake.string(row.getAsJsonObject("response"),"status"));
        if(statuses.contains("LINK_CONFLICT")) return review("SOURCE_LINK_CONFLICT","SOURCE_LINK_REVIEW");
        if(statuses.contains("FORBIDDEN")) return review("READ_SCOPE_DENIED","AUTHORIZED_SCOPE_REVIEW");
        JsonObject orderResponse=rows.get("get_order").getAsJsonObject("response");
        if(VocIntake.string(orderResponse,"status").equals("NOT_FOUND")) return review("ORDER_NOT_FOUND","TARGET_IDENTIFICATION");
        if(statuses.contains("TARGET_UNVERIFIED")) return review("TARGET_UNVERIFIED","TARGET_IDENTIFICATION");
        if(!statuses.equals(Set.of("FOUND"))) return new Route("ADDITIONAL_INVESTIGATION","SOURCE_UNAVAILABLE",List.of("SOURCE_AVAILABILITY"));
        Set<String> versions=new HashSet<>();for(JsonObject row:rows.values()) versions.add(VocIntake.string(row.getAsJsonObject("response"),"source_version"));
        if(versions.size()!=1) return new Route("ADDITIONAL_INVESTIGATION","SOURCE_VERSION_CHANGED",List.of("CURRENT_SOURCE_RECHECK"));
        JsonObject order=orderResponse.getAsJsonObject("data"),payment=rows.get("get_payment").getAsJsonObject("response").getAsJsonObject("data"),merchant=rows.get("get_merchant_status").getAsJsonObject("response").getAsJsonObject("data");
        if(!order.get("id").equals(policy.get("order_id")) || !order.get("store_id").equals(policy.get("store_id")) || !order.get("payment_id").equals(payment.get("id")) || !payment.get("order_id").equals(order.get("id")) || !merchant.get("order_id").equals(order.get("id")) || !merchant.get("store_id").equals(order.get("store_id"))) return review("SOURCE_LINK_CONFLICT","SOURCE_LINK_REVIEW");
        if(!order.get("currency").equals(payment.get("currency")) || order.get("amount").getAsBigDecimal().compareTo(payment.get("amount").getAsBigDecimal())!=0) return review("PAYMENT_ORDER_MISMATCH","PAYMENT_REVIEW");
        if(bool(order,"cancelled") || bool(payment,"cancelled") || bool(payment,"refunded") || !VocIntake.string(payment,"status").equals("SUCCEEDED")) return review("ORDER_OR_PAYMENT_INELIGIBLE","AUTHORIZED_REVIEW");
        if(bool(merchant,"accepted")) return bool(merchant,"visible")?new Route("VERIFY_RESOLUTION","ACCEPTED_AND_VISIBLE",List.of("ORIGINAL_SYMPTOM_CONFIRMATION","VOC_CLOSEOUT_CHECK")):new Route("INVESTIGATE_VISIBILITY","ACCEPTED_BUT_NOT_VISIBLE",List.of("VISIBILITY_CAUSE"));
        if(bool(merchant,"visible")) return review("MERCHANT_STATE_CONFLICT","MERCHANT_STATE_REVIEW");
        return new Route("CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",SAFETY_GAPS);
    }
    static void validateFacts(JsonObject policy,JsonObject observations) {
        VocIntake.fields(observations,"kind","observations","cause","resolved","action_permission");
        VocIntake.require(VocIntake.string(observations,"kind").equals("OBSERVATIONS") && observations.get("cause").isJsonNull() && !bool(observations,"resolved") && VocIntake.string(observations,"action_permission").equals("NONE"),"조회와 원인·해결·조치 허용을 구분");
        Map<String,String> sources=Map.of("get_order","ORDER_SOURCE","get_payment","PAYMENT_SOURCE","get_merchant_status","MERCHANT_SOURCE");Set<String> ids=new HashSet<>();
        for(JsonElement element:VocIntake.array(observations,"observations")) {
            JsonObject row=VocIntake.object(element);VocIntake.fields(row,"tool","arguments","response");String tool=VocIntake.string(row,"tool");
            VocIntake.require(sources.containsKey(tool),"미등록 원본 도구");JsonObject args=VocIntake.object(row.get("arguments"));
            if(tool.equals("get_merchant_status")) {VocIntake.fields(args,"order_id","store_id");VocIntake.require(args.get("store_id").equals(policy.get("store_id")),"조회 점포 범위 불일치");} else VocIntake.fields(args,"order_id");
            VocIntake.require(args.get("order_id").equals(policy.get("order_id")),"조회 주문 범위 불일치");
            JsonObject response=VocIntake.object(row.get("response"));VocIntake.fields(response,"result_id","source","observed_at","source_version","status","data");
            VocIntake.require(ids.add(VocIntake.string(response,"result_id")) && VocIntake.string(response,"source").equals(sources.get(tool)),"조회 응답 식별·출처 불일치");
            try {java.time.Instant.parse(VocIntake.string(response,"observed_at"));} catch(java.time.DateTimeException bad) {throw new IllegalArgumentException("조회 시각 형식 오류",bad);}
            JsonElement version=response.get("source_version");VocIntake.require(version.isJsonNull() || VocIntake.text(version).matches("[0-9a-f]{64}"),"원본 버전 지문 형식 오류");
            String status=VocIntake.string(response,"status");VocIntake.require(Set.of("FOUND","NOT_FOUND","TARGET_UNVERIFIED","UNAVAILABLE","FORBIDDEN","LINK_CONFLICT").contains(status),"알 수 없는 원본 조회 상태");
            if(!status.equals("FOUND")) {VocIntake.require(response.get("data").isJsonNull(),"미확인 원본을 사실로 반환하지 않음");continue;}
            VocIntake.require(!version.isJsonNull(),"관측 원본 버전 필요");JsonObject data=VocIntake.object(response.get("data"));
            if(tool.equals("get_merchant_status")) {VocIntake.fields(data,"order_id","store_id","accepted","visible");VocIntake.string(data,"order_id");VocIntake.string(data,"store_id");bool(data,"accepted");bool(data,"visible");}
            else {
                if(tool.equals("get_order")) {VocIntake.fields(data,"id","store_id","payment_id","currency","amount","cancelled");VocIntake.string(data,"store_id");VocIntake.string(data,"payment_id");}
                else {VocIntake.fields(data,"id","order_id","currency","amount","status","cancelled","refunded");VocIntake.string(data,"order_id");VocIntake.string(data,"status");bool(data,"refunded");}
                VocIntake.string(data,"id");VocIntake.string(data,"currency");bool(data,"cancelled");JsonElement amount=data.get("amount");
                VocIntake.require(amount.isJsonPrimitive() && amount.getAsJsonPrimitive().isNumber() && amount.getAsBigDecimal().signum()>=0,"원본 금액 숫자 필요");
            }
        }
    }
    static Route review(String reason,String gap) {return new Route("REQUEST_HUMAN_REVIEW",reason,List.of(gap));}
    static boolean bool(JsonObject object,String key) {
        JsonElement e=object.get(key);VocIntake.require(e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean(),"참/거짓 필드 필요: "+key);return e.getAsBoolean();
    }
    static Set<String> strings(JsonObject object,String key) {
        JsonElement raw=object.get(key);VocIntake.require(raw!=null && raw.isJsonArray() && raw.getAsJsonArray().size()<=32,"문자열 배열 필요: "+key);
        Set<String> values=new HashSet<>();for(JsonElement e:raw.getAsJsonArray()) VocIntake.require(values.add(VocIntake.text(e)),"배열 항목 중복");return values;
    }
}
