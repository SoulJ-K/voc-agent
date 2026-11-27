import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.Map;

/** 주문 단독 업무의 결제 이관. 조사 및 항목별 응답은 같은 업무·검토 요청에 유지한다. */
final class DepartmentTransfer {
    static final Map<String,String> TYPES = Map.of("request","TRANSFER_REQUESTED",
        "accept","TRANSFER_ACCEPTED","decline","TRANSFER_DECLINED","check","TRANSFER_OVERDUE");

    static JsonObject change(Path directory,String command,String actor,String id,String detail,Clock clock) throws Exception {
        Path root=directory.toAbsolutePath().normalize();
        try (var channel=java.nio.channels.FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,
                 StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
             var lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"문의 잠금 필요");
            JsonObject state=VocWorkflow.load(root);
            VocWorkflow.active(root,state);
            VocIntake.require("WAITING_HUMAN".equals(VocIntake.string(state,"status")) && state.has("review_request")
                && !state.has("payment_work_id") && !ScreenReview.connected(root),"주문 단독 업무의 결제 검토 대기 필요");
            JsonObject reference=state.getAsJsonObject("review_request");
            VocIntake.require(new JsonPrimitive(id).equals(reference.get("request_id")),"이관 요청 대상 불일치");
            Path path=InquirySummary.savedFile(root,state,"work_record");
            JsonObject record=VocWorkflow.read(path);
            String workId=VocIntake.string(state,"work_id");
            JsonObject data=new JsonObject();
            data.addProperty("request_id",id);
            data.add("version",reference.get("version"));
            data.addProperty("actor",actor);
            data.add("review_policy",VocWorkflow.paymentPolicy(root,state));
            data.addProperty("checked_at",clock.instant().toString());
            if(command.equals("request")) data.addProperty("due_at",Instant.parse(detail).toString());
            if(command.equals("decline")) data.addProperty("reason",detail);
            String type=TYPES.get(command);
            VocIntake.require(type!=null,"지원하지 않는 이관 명령");
            JsonObject prior=WorkLifecycle.selected(record,workId).getAsJsonObject("transfer");
            if(prior!=null && prior.has(type)) data.add("checked_at",prior.get(type));
            JsonObject updated=WorkLifecycle.change(path,workId,VocIntake.string(WorkLifecycle.startEvent(record,workId),"run_id"),type,data);
            return ReviewLedger.request(updated,workId,id);
        }
    }

    static void apply(JsonObject record,JsonObject work,String type,JsonObject data) {
        JsonObject request=ReviewLedger.active(record,VocIntake.string(work,"work_id"),data);
        VocIntake.require(!request.has("payment_work_id") && "ORDER_VISIBILITY".equals(VocIntake.string(work,"classification_code"))
            && "PENDING".equals(VocIntake.string(request,"acceptance_status")),"미인수 상태인 주문 업무의 결제 검토 필요");
        JsonObject policy=data.getAsJsonObject("review_policy");
        String actor=VocIntake.string(data,"actor");
        Instant checked=Instant.parse(VocIntake.string(data,"checked_at"));
        JsonObject t=work.getAsJsonObject("transfer");
        if(type.equals("TRANSFER_DECLINED") || type.equals("TRANSFER_ACCEPTED")) ReviewLedger.reviewer(policy,request,actor,"ACCEPT_REVIEW");
        else if(type.equals("TRANSFER_REQUESTED") && !new JsonPrimitive(actor).equals(work.get("accepted_by"))) {
            VocIntake.require("ORDER_OPERATIONS".equals(VocIntake.string(work,"assigned_team")),"현재 주문팀 담당 필요");
            ReviewLedger.scopedGrant(policy,request,actor,"REQUEST_TRANSFER","ORDER_TRANSFER_REQUESTER");
        } else {
            ReviewLedger.service(policy,actor);
            VocIntake.require(new JsonPrimitive(actor).equals(work.get("accepted_by")),"현재 주문 업무 인수자 필요");
        }
        if(type.equals("TRANSFER_REQUESTED")) {
            VocIntake.require(t==null && Instant.parse(VocIntake.string(data,"due_at")).isAfter(checked),"새 요청과 미래 확인 시각 필요");
            t=new JsonObject();
            t.add("request_id",request.get("request_id"));
            t.add("decision_event_id",request.get("decision_event_id"));
            t.add("due_at",data.get("due_at"));
            if(!new JsonPrimitive(actor).equals(work.get("accepted_by"))) t.add("requested_by",data.get("actor"));
            t.addProperty("status","PENDING");
            work.add("transfer",t);
        } else {
            VocIntake.require(t!=null && t.get("request_id").equals(request.get("request_id"))
                && "PENDING".equals(VocIntake.string(t,"status")),"응답 대기 중인 이관 요청 필요");
            if(type.equals("TRANSFER_ACCEPTED")) {
                VocIntake.require(checked.isBefore(Instant.parse(VocIntake.string(t,"due_at"))),"기한 경과 후 기존 담당 재확인 필요");
                work.addProperty("assigned_team","PAYMENT_OPERATIONS");
                work.add("responsible_role",work.get("assigned_team"));
                work.add("accepted_by",data.get("actor"));
                work.add("accepted_at",data.get("checked_at"));
                t.addProperty("status","ACCEPTED");
            } else if(type.equals("TRANSFER_DECLINED")) {
                String reason=VocIntake.string(data,"reason");
                VocIntake.require(!reason.isBlank() && reason.length()<=300,"거절 사유 1~300자 필요");
                t.addProperty("reason",reason);
                t.addProperty("status","DECLINED");
            } else {
                VocIntake.require(!checked.isBefore(Instant.parse(VocIntake.string(t,"due_at"))),"미응답 확인 시각 전");
                t.addProperty("status","OVERDUE");
            }
        }
        t.add(type,data.get("checked_at"));
    }

    static JsonObject view(JsonObject work) {
        JsonObject t=work.getAsJsonObject("transfer"),out=new JsonObject();
        for(String key:new String[]{"status","request_id","decision_event_id","due_at","reason","requested_by"})
            if(t.has(key)) out.add(key,t.get(key));
        if(t.has("TRANSFER_OVERDUE")) out.add("checked_at",t.get("TRANSFER_OVERDUE"));
        out.add("owner",work.get("accepted_by"));
        return out;
    }
}
