import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Local inquiry lifecycle. A local receipt never claims an actual Salesforce mutation. */
final class ResolutionOperations {
    private ResolutionOperations() {}
    private static String text(JsonObject row,String key) { return VocIntake.string(row,key); }
    static String state(JsonObject row) { return row.has("case_state")?text(row,"case_state"):"OPEN"; }
    static boolean closed(JsonObject row) { return state(row).startsWith("CLOSED_"); }
    static boolean stopped(JsonObject row) { return new JsonPrimitive(true).equals(row.get("case_stopped")); }
    static void editable(JsonObject row) {
        VocIntake.require(!closed(row) && !stopped(row) && !row.has("source_hold"),"문의가 마감되었거나 중지됐습니다. 저장된 진행과 남은 일을 먼저 확인해 주세요");
    }
    static JsonObject result(JsonObject row) {
        var result=new JsonObject();
        for(String key:List.of("id","body","owner","order_id","origin_context","crm_source","status","kind",
                "completion_check","order_plan","order_evidence_revision","staff_reports","policy_basis","facts_basis","product_answers","draft","operation","public_replies","amendments","reopen_pending","reopened_at","engine","processing_generation","order_correction","crm_observation","source_hold","source_pending","source_missing","request_revisions"))
            if(row.has(key))result.add(key,row.get(key).deepCopy());
        if(row.has("engine_binding")){
            var publicBinding=new JsonObject();var binding=row.getAsJsonObject("engine_binding");
            for(String key:List.of("routes_digest","configuration_digest","policy_digest","decision_provider"))if(binding.has(key))publicBinding.add(key,binding.get(key).deepCopy());
            result.add("engine_binding",publicBinding);
        }
        return result;
    }
    static String resultBasis(JsonObject row) { return VocInboxRunner.digest(result(row)); }
    static String basis(JsonObject row) {
        var value=ResolutionWorkflow.json("result",resultBasis(row),"case_state",state(row));
        value.addProperty("stopped",stopped(row));
        value.addProperty("revision",row.has("lifecycle")?row.getAsJsonArray("lifecycle").size():0);
        return VocInboxRunner.digest(value);
    }
    private static Path receipt(Path root,JsonObject row) throws Exception {
        String id=text(row,"id");VocIntake.require(UUID.fromString(id).toString().equals(id),"문의 번호 확인 필요");
        return root.resolve("systems/inquiry-results").resolve(id).resolve(recordSystem(root)).resolve(resultBasis(row)+".json");
    }
    private static String recordSystem(Path root) throws Exception {
        Path policy=root.resolve("result-system-policy.json");VocInboxRunner.noLinks(policy);
        if(Files.notExists(policy))return "LOCAL_INQUIRY";
        var settings=VocInboxRunner.read(policy);VocIntake.fields(settings,"synthetic","system");
        VocIntake.require(new JsonPrimitive(true).equals(settings.get("synthetic")) && text(settings,"system").equals("SYNTHETIC_CRM"),"가상 결과 기록 정책 필요");
        return "SYNTHETIC_CRM";
    }
    static boolean recordVerified(Path root,JsonObject row) throws Exception {
        Path file=receipt(root,row);VocInboxRunner.noLinks(file);
        if(Files.notExists(file))return false;
        JsonObject stored;try{stored=VocInboxRunner.read(file);}catch(java.io.IOException|IllegalArgumentException|com.google.gson.JsonParseException invalid){return false;}
        return stored.has("result") && stored.has("basis") && stored.has("system") && stored.get("result").equals(result(row)) && text(stored,"basis").equals(resultBasis(row)) &&
            text(stored,"system").equals(recordSystem(root));
    }
    static JsonObject assessment(Path root,JsonObject row) throws Exception {
        String status=text(row,"status");
        boolean problem=ResolutionCompletion.complete(row) && !new JsonPrimitive(true).equals(row.get("reopen_pending")) && Set.of("READY","GUIDANCE_SENT","PRODUCT_ANSWERED","COMPLETED").contains(status);
        Instant reopened=row.has("reopened_at")?Instant.parse(text(row,"reopened_at")):Instant.EPOCH;
        boolean delivered=row.has("public_replies") && row.getAsJsonArray("public_replies").asList().stream()
            .map(JsonElement::getAsJsonObject)
            .anyMatch(reply->Instant.parse(text(reply,"at")).isAfter(reopened)
                && (!row.has("order_evidence_revision") ||
                    row.get("order_evidence_revision").equals(reply.get("order_evidence_revision"))));
        if(row.has("operation")) {
            var operation=row.getAsJsonObject("operation");
            delivered|="CUSTOMER_GUIDANCE".equals(text(operation,"kind")) && operation.has("verified_receipt") && status.equals("GUIDANCE_SENT") &&
                Instant.parse(text(operation.getAsJsonObject("verified_receipt"),"received_at")).isAfter(reopened);
        }
        var transfer=CaseTransfer.current(row);
        boolean pending=row.has("source_hold") || Set.of("RESULT_UNKNOWN","WAITING_EXTERNAL","WAITING_TEAM","WAITING_STORE","WAITING_APPROVAL","INVESTIGATING").contains(status)
            || transfer!=null && text(transfer,"status").equals("PENDING");
        boolean recorded=recordVerified(root,row);
        String system=recordSystem(root);
        boolean requiredSystem=!row.has("crm_source") || system.equals("SYNTHETIC_CRM");
        var out=ResolutionWorkflow.json("basis",basis(row),"problem",problem?"VERIFIED_RECORDED":"UNCONFIRMED",
            "customer_delivery",delivered?"RECORDED":"NOT_RECORDED",
            "result_record",recorded?(requiredSystem?"VERIFIED":"LOCAL_ONLY"):"NOT_RECORDED",
            "record_system",system,"actual_salesforce","NOT_CALLED","external_work",pending?"PENDING":"NO_PENDING_RECORDED",
            "case_state",state(row));
        out.addProperty("can_close_resolved",problem && delivered && recorded && requiredSystem && !pending && !stopped(row) && !closed(row));
        out.addProperty("case_stopped",stopped(row));
        out.addProperty("stored_observations_only",true);
        return out;
    }
    static boolean duplicate(JsonObject row,String actor,JsonObject payload) {
        if(!row.has("lifecycle"))return false;
        for(var item:row.getAsJsonArray("lifecycle")) {
            var prior=item.getAsJsonObject();
            if(!text(prior,"id").equals(text(payload,"id")))continue;
            VocIntake.require(text(prior,"actor").equals(actor) && prior.get("request").equals(payload),"동일 작업 번호의 내용이 변경되었습니다");
            return true;
        }
        return false;
    }
    static void apply(Path root,JsonObject row,String actor,JsonObject payload) throws Exception {
        VocIntake.fields(payload,"case_identity","id","action","basis","reason");
        String id=text(payload,"id"),reason=text(payload,"reason").strip(),action=text(payload,"action");
        VocIntake.require(UUID.fromString(id).toString().equals(id) && !reason.isEmpty() && reason.length()<=600,"처리 사유와 작업 번호 필요");
        if(duplicate(row,actor,payload))return;
        VocIntake.require(text(payload,"basis").equals(basis(row)),"진행 근거가 바뀌었습니다. 최신 내용을 확인해 주세요");
        VocIntake.require((!text(row,"status").equals("INVESTIGATING") || action.equals("STOP")),"조사 중에는 문의 상태를 변경할 수 없습니다");
        if(action.equals("RECORD_RESULT")) {
            VocIntake.require(!closed(row),"마감한 문의는 기록된 결과를 먼저 확인해 주세요");
            Path file=receipt(root,row);VocInboxRunner.noLinks(file);Files.createDirectories(file.getParent());
            var saved=ResolutionWorkflow.json("basis",resultBasis(row),"system",recordSystem(root),"actor",actor,"at",Instant.now().toString());
            saved.add("result",result(row));
            if(Files.notExists(file))WorkLifecycle.writeNewRecord(file,saved);
            VocIntake.require(recordVerified(root,row),"독립 결과 기록 확인을 마치지 못했습니다. 업무를 반복 실행하지 마세요");
        } else if(action.equals("CLOSE_RESOLVED")) {
            VocIntake.require(assessment(root,row).get("can_close_resolved").getAsBoolean(),"문제·안내·결과 기록·남은 작업을 각각 확인해야 해결 마감할 수 있습니다");
            row.addProperty("case_state","CLOSED_RESOLVED");
        } else if(Set.of("CLOSE_UNRESOLVED","WITHDRAW").contains(action)) {
            VocIntake.require(!closed(row),"이미 마감한 문의입니다");
            row.addProperty("case_state",action.equals("WITHDRAW")?"CLOSED_WITHDRAWN":"CLOSED_UNRESOLVED");
            row.addProperty("remaining_responsibility",text(row,"owner"));
        } else if(action.equals("REOPEN")) {
            VocIntake.require(closed(row),"마감된 문의만 다시 열 수 있습니다");
            row.addProperty("case_state","OPEN");
            row.addProperty("reopen_pending",true);row.addProperty("reopened_at",Instant.now().toString());
        } else if(action.equals("STOP") || action.equals("RESUME")) {
            VocIntake.require(!closed(row),"마감 상태를 먼저 확인해 주세요");
            row.addProperty("case_stopped",action.equals("STOP"));
        } else throw new IllegalArgumentException("지원하지 않는 문의 상태 변경입니다");
        var event=ResolutionWorkflow.json("id",id,"actor",actor,"action",action,"reason",reason,"at",Instant.now().toString());
        event.add("request",payload.deepCopy());
        if(!row.has("lifecycle"))row.add("lifecycle",new JsonArray());
        VocIntake.require(row.getAsJsonArray("lifecycle").size()<200,"문의 상태 변경 이력 한도. 담당자가 보존·분리 정책을 확인해 주세요");
        row.getAsJsonArray("lifecycle").add(event);
    }
}
