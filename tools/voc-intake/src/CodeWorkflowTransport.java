import com.google.gson.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** Deterministic routing through the existing validated tool protocol. It starts no model process. */
final class CodeWorkflowTransport implements VocIntake.Transport {
    private final VisibilityFollowup.Step guard;
    CodeWorkflowTransport(VisibilityFollowup.Step guard){this.guard=guard;}
    private static String text(JsonObject row,String key){return VocIntake.string(row,key);}
    private static JsonObject json(String... fields){return ResolutionWorkflow.json(fields);}
    private static JsonObject classification(JsonObject input) {
        String body=text(input,"description");
        VocIntake.require(ResolutionEngineBridge.supported(body),"코드 규칙의 주문 목록 확인 범위를 벗어났습니다");
        var result=json("voc_id",text(input,"source_record_id"),"intake_responsible_role",text(input,"intake_responsible_role"),
            "status","NEEDS_INVESTIGATION","action_permission","NONE","customer_response_status","NOT_SENT");
        var classes=new JsonArray();var assignments=new JsonArray();
        classes.add(json("code","ORDER_VISIBILITY","reason","원문에서 점포 주문 목록의 표시 확인을 요청했습니다."));
        assignments.add(json("team","ORDER_OPERATIONS","status","PROPOSED"));
        if(ResolutionEngineBridge.paymentRequested(body)) {
            classes.add(json("code","PAYMENT_ISSUE","reason","같은 문의에서 주문 금액과 결제 원본 대조를 요청했습니다.","payment_scope","ORDER_PAYMENT_AMOUNT_CURRENCY"));
            assignments.add(json("team","PAYMENT_OPERATIONS","status","PROPOSED"));
        }
        result.add("classifications",classes);result.add("assignments",assignments);
        var claims=new JsonArray();claims.add(json("claim",body,"source","VOC_REPORT","verification","UNVERIFIED"));result.add("reported_claims",claims);
        result.add("cause",JsonNull.INSTANCE);result.add("next_checks",VocIntake.JSON.toJsonTree(List.of("주문 원본 확인","결제 원본 대조","점포 접수와 목록 표시 확인")));
        return result;
    }
    @Override public VocIntake.CallResult call(List<String> command,Path directory,Duration timeout) throws Exception {
        guard.run();JsonObject answer;
        String session=command.contains("--resume")?command.get(command.indexOf("--resume")+1):"code-rules-"+UUID.randomUUID();
        if(Files.exists(directory.resolve("input.json")))answer=classification(VocInboxRunner.read(directory.resolve("input.json")));
        else if(directory.getFileName().toString().equals("decision")) {
            String prompt=Files.readString(directory.resolve("request.txt")),separator="\nINPUT_JSON\n";int index=prompt.lastIndexOf(separator);
            VocIntake.require(index>=0,"검증된 다음 행동 입력 필요");
            var input=VocIntake.parseObject(prompt.substring(index+separator.length()));var observations=input.getAsJsonObject("observations");
            var route=NextAction.route(input.getAsJsonObject("policy"),observations);
            answer=json("work_id",text(input,"work_id"),"policy_version",text(input.getAsJsonObject("policy"),"version"),
                "next_action",route.action(),"action_permission","NONE","customer_response_status","NOT_SENT");
            answer.add("reason_codes",VocIntake.JSON.toJsonTree(List.of(route.reason())));answer.add("unknowns",VocIntake.JSON.toJsonTree(route.gaps()));
            var ids=new JsonArray();for(var raw:observations.getAsJsonArray("observations"))ids.add(raw.getAsJsonObject().getAsJsonObject("response").get("result_id").deepCopy());
            answer.add("evidence_ids",ids);answer.add("cause",JsonNull.INSTANCE);answer.addProperty("resolved",false);
        } else if(directory.getFileName().toString().equals("round-1")) {
            var work=VocInboxRunner.read(directory.getParent().resolve("work-snapshot.json"));var original=work.getAsJsonObject("source_input");
            answer=json("kind","TOOL_REQUEST");var calls=new JsonArray();
            for(String name:List.of("get_order","get_payment","get_merchant_status")) {
                var call=json("tool",name);var arguments=json("order_id",text(original,"reported_order_id"));
                if(name.equals("get_merchant_status"))arguments.addProperty("store_id",text(original.getAsJsonObject("reporter"),"store_id"));
                call.add("arguments",arguments);calls.add(call);
            }
            answer.add("calls",calls);
        } else {
            var feedback=VocIntake.parseObject(Files.readString(directory.resolve("request.txt")));
            VocIntake.require(feedback.has("tool_results"),"독립 조회 응답이 필요합니다");
            answer=json("kind","OBSERVATIONS","action_permission","NONE");answer.add("observations",feedback.get("tool_results").deepCopy());
            answer.add("cause",JsonNull.INSTANCE);answer.addProperty("resolved",false);
        }
        guard.run();var event=json("type","result","session_id",session,"text",answer.toString());event.addProperty("exit_code",0);
        VocIntake.writeNew(directory.resolve("stdout.jsonl"),event+"\n");VocIntake.writeNew(directory.resolve("stderr.txt"),"");
        var receipt=json("provider","CODE_RULES","actual_model_calls","0");receipt.addProperty("external_command_executed",false);
        WorkLifecycle.persist(directory.resolve("transport-receipt.json"),receipt);return new VocIntake.CallResult(0,false);
    }
}
