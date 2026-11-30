import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.Set;

/** 결제 응답의 검증이 끝난 뒤, 서비스 계정으로 점포 접수와 같은 주문의 송신 이력을 대조한다. */
final class PaymentOrderFollowup {
    static void run(Path root,JsonObject state,Path tool,VocIntake.Transport model,JsonObject manifest) throws Exception {
        JsonObject check=new JsonObject();
        state.add("payment_followup",check);
        JsonObject source;
        try {
            VocWorkflow.active(root,state);
            Path backend=VocWorkflow.backend(root,state);
            // 송신 직전의 장부 기록과 접수 반영 사이를 관측해 허위 불일치를 만들지 않는다.
            try(FileChannel channel=FileChannel.open(backend.resolve(".send.lock"),StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
                VocIntake.require(lock.isValid(),"주문 송신 이력 잠금 필요");
                source=VocWorkflow.snapshot(root,state,"after-payment-confirmation",false);
                check.add("observed_at",source.get("observed_at").deepCopy());
                check.add("observation",state.get("latest_snapshot").deepCopy());
                Path claimFile=backend.resolve("dispatch.json");
                JsonObject claim=null;
                if(Files.exists(claimFile,LinkOption.NOFOLLOW_LINKS)) {
                    VocIntake.require(Files.isRegularFile(claimFile,LinkOption.NOFOLLOW_LINKS),"주문 전송 기록 확인 필요");
                    claim=VocWorkflow.read(claimFile);
                }
                String outcome;
                try {
                    outcome=compare(state,source,claim,manifest);
                } catch(IllegalArgumentException invalid) {
                    outcome="EVIDENCE_CONFLICT";
                }
                check.addProperty("outcome",outcome);
                if(claim!=null && !outcome.equals("EVIDENCE_CONFLICT")) check.add("prior_attempt_id",claim.get("attempt_id").deepCopy());
                if(outcome.equals("ALREADY_ACCEPTED") && !source.get("receipt").isJsonNull())
                    check.add("receipt_id",source.getAsJsonObject("receipt").get("receipt_id").deepCopy());
                if(claim!=null && outcome.equals("ALREADY_ACCEPTED")) VocWorkflow.linkPrior(state,source,claim,"ACCEPTED_VERIFIED");
            }
        } catch(Exception missing) {
            check.addProperty("outcome","EVIDENCE_UNAVAILABLE");
            state.addProperty("error",missing.getClass().getSimpleName()+": "+missing.getMessage());
            hold(root,state,"HELD","VERIFY_PAYMENT_FOLLOWUP_EVIDENCE");
            return;
        }

        String outcome=VocIntake.string(check,"outcome");
        if(outcome.equals("EVIDENCE_CONFLICT")) {hold(root,state,"HELD","VERIFY_PAYMENT_FOLLOWUP_EVIDENCE");return;}
        if(outcome.equals("PRIOR_ATTEMPT_UNCONFIRMED")) {hold(root,state,"RESULT_UNKNOWN","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");return;}
        try {
            VocWorkflow.active(root,state);
            if(outcome.equals("ALREADY_ACCEPTED")) {
                JsonObject merchant=source.getAsJsonObject("origins").getAsJsonObject("merchant");
                if(merchant.getAsJsonArray("visible_orders").contains(state.getAsJsonObject("target").get("order_id"))) {
                    state.addProperty("status","READY_FOR_CLOSEOUT");
                    state.addProperty("next_action","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");
                    VocWorkflow.event(root,state,"SYMPTOM_CLEAR_NOT_CLOSED");
                } else VocWorkflow.waitForHuman(root,state,"REQUEST_DISPLAY_EVIDENCE","점포에 접수됐지만 주문 목록에서 보이지 않습니다. 점포가 사용한 조회 조건과 화면 표시 기록이 필요합니다.");
                return;
            }
            // 보관 중인 최초 조사 자료를 유지하고, 후속 안전 검사에는 새로 대조한 원본을 사용한다.
            WorkLifecycle.persist(root.resolve("payment-order-origins.json"),source.getAsJsonObject("origins"));
            state.addProperty("status","RUNNING");
            VocWorkflow.prepareResend(root,state);
            VocWorkflow.advance(root,tool,state,new VocWorkflow.Hooks(model,SyntheticOrderService::call,()->{}));
        } catch(Exception blocked) {
            state.addProperty("status",Files.exists(root.resolve("stop.json"))?"STOPPED":"HELD");
            state.addProperty("error",blocked.getClass().getSimpleName()+": "+blocked.getMessage());
            VocWorkflow.heldNextAction(root,state);
            VocWorkflow.event(root,state,"HELD_CHECK_COMPONENT_EVIDENCE");
        }
    }

    private static String compare(JsonObject state,JsonObject snapshot,JsonObject claim,JsonObject manifest) {
        JsonObject target=state.getAsJsonObject("target"),origins=snapshot.getAsJsonObject("origins");
        String orderDigest=ReviewLedger.hash(origins.get("order").toString());
        boolean hasReceipt=!snapshot.get("receipt").isJsonNull();
        if(claim!=null && (!target.equals(claim.get("target")) || !state.get("backend_instance").equals(claim.get("backend_instance"))
                || !new JsonPrimitive(orderDigest).equals(claim.get("original_order_digest"))
                || !new JsonPrimitive(ExecutionSafety.key(target)).equals(claim.get("operation_key"))
                || !VocIntake.string(claim,"attempt_id").matches("ATTEMPT-[0-9a-f-]{36}"))) return "EVIDENCE_CONFLICT";
        if(hasReceipt && !"ACCEPTED_VERIFIED".equals(OrderResend.outcome(snapshot,target,
                VocIntake.string(state,"backend_instance"),orderDigest))) return "EVIDENCE_CONFLICT";
        NextAction.Route route=NextAction.route(target,SyntheticOrderService.observations(origins,target,VocIntake.string(snapshot,"version")));
        if(!Set.of("CHECK_RESEND_SAFETY","VERIFY_RESOLUTION","INVESTIGATE_VISIBILITY").contains(route.action())) return "EVIDENCE_CONFLICT";
        if(claim!=null && !hasReceipt) return "PRIOR_ATTEMPT_UNCONFIRMED";
        if(!route.action().equals("CHECK_RESEND_SAFETY")) return "ALREADY_ACCEPTED";
        // 상태가 바뀌어 최근 판단과 반대가 된 경우 자동 송신하지 않는다.
        return route.action().equals(VocIntake.string(manifest,"next_action"))?"CHECKED_NOT_ACCEPTED":"EVIDENCE_CONFLICT";
    }

    private static void hold(Path root,JsonObject state,String status,String next) throws Exception {
        state.addProperty("status",Files.exists(root.resolve("stop.json"))?"STOPPED":status);
        state.addProperty("next_action",Files.exists(root.resolve("stop.json"))?"REVIEW_STOPPED_WORKFLOW_NO_SEND":next);
        VocWorkflow.event(root,state,"PAYMENT_ORDER_CHECK_HELD");
    }
}
