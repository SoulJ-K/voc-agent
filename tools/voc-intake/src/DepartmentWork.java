import com.google.gson.*;
import java.util.Set;
import java.nio.file.Path;

/** 한 문의의 주문 조사와 결제 신고를 원래 업무 번호로 연결한다. */
final class DepartmentWork {
    static JsonObject find(JsonObject record,String code) {
        for(JsonElement raw:record.getAsJsonArray("works")) {
            JsonObject work=raw.getAsJsonObject();
            if(VocIntake.string(work,"classification_code").equals(code)) return work;
        }
        return null;
    }
    static boolean amountOnly(JsonObject record) {
        // 최초 배정 제안이 지정한 확인 범위. 구형·불명확한 청구 신고는 수동 확인한다.
        JsonObject proposal=record.getAsJsonArray("proposal_evidence").get(0).getAsJsonObject().getAsJsonObject("proposal");
        return amountComparisonScope(proposal);
    }
    static boolean amountComparisonScope(JsonObject proposal) {
        for(JsonElement raw:proposal.getAsJsonArray("classifications")) {
            JsonObject c=raw.getAsJsonObject();
            if("PAYMENT_ISSUE".equals(VocIntake.string(c,"code")))
                return new JsonPrimitive("ORDER_PAYMENT_AMOUNT_CURRENCY").equals(c.get("payment_scope"));
        }
        return false;
    }
    static boolean consistent(JsonObject proposal) {
        return Set.of("CHECK_RESEND_SAFETY","VERIFY_RESOLUTION","INVESTIGATE_VISIBILITY").contains(VocIntake.string(proposal,"next_action"));
    }
    static boolean needsReview(JsonObject record,JsonObject proposal) {
        return !amountOnly(record) || !consistent(proposal);
    }
    static JsonObject row(JsonObject work) {
        JsonObject row=new JsonObject();
        for(String key:new String[]{"work_id","assigned_team","responsible_role","accepted_by","acceptance_status"})
            row.add(key,work.get(key).deepCopy());
        row.add("status",work.get("execution_status").deepCopy());
        return row;
    }
    static JsonObject summary(Path root,JsonObject record,JsonObject state,JsonObject review) throws Exception {
        JsonObject order=row(find(record,"ORDER_VISIBILITY")),payment=row(find(record,"PAYMENT_ISSUE"));
        order.add("depends_on",payment.get("work_id").deepCopy());
        JsonObject result=new JsonObject();result.add("order",order);result.add("payment",payment);
        order.add("next_action",state.get("next_action").deepCopy());
        payment.addProperty("next_action","결제 신고와 주문·결제 원본을 확인하세요.");
        if(!state.has("decision")) return result;
        JsonObject event=ReviewLedger.last(record,VocIntake.string(order,"work_id"),"OBSERVATIONS_RECORDED");
        JsonObject observations=event.getAsJsonObject("data").getAsJsonObject("observations");
        if(review!=null && review.has("latest_verification") && !"RESUMED".equals(VocIntake.string(review,"status"))) observations=review.getAsJsonObject("latest_verification").getAsJsonObject("observations");
        JsonObject merchant=ReviewLedger.response(observations,"get_merchant_status");

        boolean visible=false;
        if(new JsonPrimitive("FOUND").equals(merchant.get("status"))) {
            JsonObject data=merchant.getAsJsonObject("data");
            JsonObject target=state.getAsJsonObject("target");
            visible=data.get("order_id").equals(target.get("order_id")) && data.get("store_id").equals(target.get("store_id"))
                && NextAction.bool(data,"accepted") && NextAction.bool(data,"visible");
        }
        order.add("evidence_id",merchant.get("result_id").deepCopy());order.add("observed_at",merchant.get("observed_at").deepCopy());
        JsonObject paymentObservation=ReviewLedger.response(observations,"get_payment");
        payment.add("evidence_id",paymentObservation.get("result_id").deepCopy());
        payment.add("observed_at",paymentObservation.get("observed_at").deepCopy());
        if(!state.get("action_id").isJsonNull() && state.has("latest_snapshot")) {
            JsonObject snapshot=VocWorkflow.read(InquirySummary.savedFile(root,state,"latest_snapshot"));
            OrderResend.validateSnapshot(new SyntheticOrderService.Reply(200,snapshot),state.getAsJsonObject("target"),VocIntake.string(state,"backend_instance"));
            JsonObject store=snapshot.getAsJsonObject("origins").getAsJsonObject("merchant");
            JsonElement id=state.getAsJsonObject("target").get("order_id");
            visible=store.getAsJsonArray("accepted_orders").contains(id) && store.getAsJsonArray("visible_orders").contains(id);
            order.add("evidence_id",snapshot.get("result_id").deepCopy());order.add("observed_at",snapshot.get("observed_at").deepCopy());
        }
        if(review!=null) {
            payment.add("request_id",review.get("request_id").deepCopy());
            payment.add("review_status",review.get("status").deepCopy());
            payment.add("items",review.get("items").deepCopy());
            payment.add("next_action",review.get("needed_action").deepCopy());
        }
        boolean verified="PAYMENT_COMPARISON_VERIFIED".equals(VocIntake.string(payment,"status"));
        if("CHECK_RESEND_SAFETY".equals(VocIntake.string(state,"next_action")))
            order.addProperty("next_action","시스템이 전송 기록과 현재 실행 권한을 확인할 차례입니다.");
        if("REQUEST_SCREEN_FILTER_REVIEW".equals(VocIntake.string(state,"next_action")))
            order.addProperty("next_action","점포 화면의 주문 상태 필터를 검토하세요.");
        if("INVESTIGATE_VISIBILITY".equals(VocIntake.string(state,"next_action")))
            order.addProperty("next_action","주문 담당자가 점포 화면의 표시 조건을 확인해야 합니다.");
        if(state.has("payment_followup")) {
            switch(VocIntake.string(state,"next_action")) {
                case "VERIFY_PAYMENT_FOLLOWUP_EVIDENCE" -> order.addProperty("next_action","주문 운영 담당자가 접수 내역과 전송 기록의 불일치 또는 누락을 확인해야 합니다.");
                case "READ_EXTERNAL_STATUS_ONLY_NO_RESEND" -> order.addProperty("next_action","기존 전송의 접수 결과를 확인해야 합니다.");
                case "REQUEST_DISPLAY_EVIDENCE" -> order.addProperty("next_action","점포에서 주문을 찾을 때 사용한 조회 조건과 화면 표시 기록이 필요합니다.");
                case "WAIT_FOR_DISPLAY_PROCESSING" -> order.addProperty("next_action","점포 목록에 반영되기를 기다리고 있습니다.");
                default -> { }
            }
        }
        if(verified) payment.addProperty("next_action","주문 업무에 확인 결과를 전달했습니다.");
        if(visible) {
            order.addProperty("status","DISPLAY_VERIFIED");
            order.addProperty("next_action","점포 원본에서 접수와 표시를 확인했습니다.");
        } else if(!verified) {
            order.addProperty("status","AWAITING_PAYMENT_RESULT");
            order.addProperty("next_action","결제 검토 결과 확인 후 주문 접수·표시를 다시 판단하세요.");
        }
        return result;
    }
}
