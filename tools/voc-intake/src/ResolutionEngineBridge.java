import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Host-configured bridge to the existing workflow and shared order service. No CRM transport. */
final class ResolutionEngineBridge {
    private ResolutionEngineBridge() {}
    private static String text(JsonObject row,String key){return VocIntake.string(row,key);}
    static boolean supported(String body) {
        return !body.matches("(?s).*(?:배송|환불|교환|하자|불량|취소|소재|무게|사이즈|원인|왜).*") && body.matches("(?s).*(?:점포|매장|가맹점).{0,12}주문.{0,12}(?:목록|리스트).*") &&
            body.matches("(?s).*(?:보이지|안\\s*보|없|누락|표시).*");
    }
    static boolean paymentRequested(String body) {
        return body.matches("(?s).*(?:결제|청구).{0,12}(?:금액|통화).*");
    }
    static JsonObject route(Path root,JsonObject row,ResolutionSources sources) throws Exception {
        Path file=root.resolve("engine-routes.json");VocInboxRunner.noLinks(file);
        if(Files.notExists(file) || !supported(text(row,"body")) || text(row,"customer").startsWith("guest:"))return null;
        var routes=VocInboxRunner.read(file);VocIntake.fields(routes,"synthetic","targets");
        VocIntake.require(new JsonPrimitive(true).equals(routes.get("synthetic")),"가상 처리 엔진 연결 정책 필요");
        var matches=ResolutionInvestigation.matchingOrders(sources,row,ResolutionInvestigation.orderSearch(sources,row));
        if(matches.size()!=1)return null;
        var order=matches.getFirst();JsonObject selected=null;
        for(var raw:routes.getAsJsonArray("targets")) {
            var target=raw.getAsJsonObject();VocIntake.fields(target,"order_id","store_id","workflow_config","input_template");
            if(!text(target,"order_id").equals(text(order,"id")))continue;
            VocIntake.require(selected==null,"같은 주문의 처리 정책 중복");selected=target.deepCopy();
        }
        if(selected==null)return null;
        VocIntake.require(order.has("store_id") && order.get("store_id").equals(selected.get("store_id")),"독립 주문 원본의 점포 연결이 필요합니다");
        Path config=VocInboxRunner.scratchPath(Path.of(text(selected,"workflow_config")));
        var settings=VocInboxRunner.read(config);var policy=VocInboxRunner.read(VocWorkflow.resolve(config,text(settings,"read_policy")));
        VocIntake.require(policy.get("order_id").equals(order.get("id")) && policy.get("store_id").equals(selected.get("store_id")),"기존 엔진의 주문·점포 정책 불일치");
        var origins=VocInboxRunner.read(VocWorkflow.resolve(config,text(settings,"origins")));
        var counterpart=origins.getAsJsonObject("order");
        VocIntake.require(counterpart.get("id").equals(order.get("id")) && counterpart.get("store_id").equals(order.get("store_id")) &&
            counterpart.get("amount").getAsBigDecimal().compareTo(order.get("amount").getAsBigDecimal())==0 &&
            order.has("currency") && counterpart.get("currency").equals(order.get("currency")),"두 연결부의 현재 주문 원본이 일치해야 합니다");
        var policySources=new JsonObject();
        for(String key:List.of("read_policy","safety_policy","review_policy","screen_review_policy"))if(settings.has(key)) {
            Path source=VocWorkflow.resolve(config,text(settings,key));VocInboxRunner.noLinks(source);policySources.add(key,VocInboxRunner.read(source));
        }
        selected.addProperty("policy_digest",VocInboxRunner.digest(policySources));
        selected.addProperty("routes_digest",VocInboxRunner.digest(routes));selected.addProperty("configuration_digest",VocInboxRunner.digest(settings));
        return selected;
    }
    static Path directory(Path root,JsonObject row) throws Exception {
        String id=text(row,"id");VocIntake.require(UUID.fromString(id).toString().equals(id),"문의 번호 확인 필요");
        Path expected=root.resolve("engines").resolve(id+(row.has("engine_revision")?"-r"+WorkLedger.integer(row,"engine_revision"):"")).toAbsolutePath().normalize();VocInboxRunner.noLinks(expected);
        if(row.has("engine_binding"))VocIntake.require(Path.of(text(row.getAsJsonObject("engine_binding"),"directory")).equals(expected),"문의 처리 엔진 연결 변경");
        return expected;
    }
    static JsonObject input(JsonObject row,JsonObject route) throws Exception {
        var original=VocIntake.validateInput(Files.readString(VocInboxRunner.scratchPath(Path.of(text(route,"input_template")))));
        VocIntake.require(original.get("reported_order_id").equals(route.get("order_id")) && original.getAsJsonObject("reporter").get("store_id").equals(route.get("store_id")),"원문 템플릿의 승인 대상 불일치");
        original.addProperty("source_system","connected-synthetic-inquiry");original.add("source_record_id",row.get("id").deepCopy());
        original.addProperty("subject",text(row,"body").substring(0,Math.min(text(row,"body").length(),120)));
        original.add("description",row.get("body").deepCopy());return VocIntake.validateInput(original.toString());
    }
    static void run(Path root,JsonObject row,JsonObject route,Path tool,VisibilityFollowup.Step guard) throws Exception {
        Path flow=directory(root,row),config=Path.of(text(route,"workflow_config"));
        VisibilityFollowup.Step current=()->{
            guard.run();
            VocIntake.require(VocInboxRunner.digest(VocInboxRunner.read(root.resolve("engine-routes.json"))).equals(text(route,"routes_digest")) &&
                VocInboxRunner.digest(VocInboxRunner.read(config)).equals(text(route,"configuration_digest")),"현재 처리 엔진 연결 정책이 변경되었습니다");
        };
        var hooks=new VocWorkflow.Hooks(new CodeWorkflowTransport(current),SyntheticOrderService::call,current);
        if(Files.exists(flow)) {
            VocIntake.require(Files.isRegularFile(flow.resolve("state.json")),"기존 처리 시작 기록이 불명입니다. 새 처리를 만들지 않습니다");
            checked(root,row);VocWorkflow.resume(flow,tool,hooks);
        } else {
            Path original=root.resolve("engine-inputs").resolve(text(row,"id")+(row.has("engine_revision")?"-r"+WorkLedger.integer(row,"engine_revision"):"")+".json");VocInboxRunner.noLinks(original);Files.createDirectories(original.getParent());
            var input=input(row,route);
            if(Files.notExists(original))WorkLifecycle.writeNewRecord(original,input);
            VocIntake.require(VocInboxRunner.read(original).equals(input),"보존된 엔진 접수 원문이 다릅니다");
            VocWorkflow.start(original,config,flow,tool,hooks);
        }
    }
    static Path checked(Path root,JsonObject row) throws Exception {
        var current=route(root,row,new ResolutionSources(root.resolve("systems")));var binding=row.getAsJsonObject("engine_binding");
        VocIntake.require(current!=null && binding!=null,"현재 처리 엔진 연결 정책과 주문 원본이 필요합니다");
        for(String key:List.of("routes_digest","configuration_digest","policy_digest"))
            VocIntake.require(current.get(key).equals(binding.get(key)),"현재 처리 엔진 권한·정책이 변경됐습니다. 새 조치를 실행하지 않습니다");
        Path flow=directory(root,row);var input=VocInboxRunner.read(flow.resolve("input.json"));
        VocIntake.require(input.get("source_record_id").equals(row.get("id")) && input.get("description").equals(row.get("body")),"같은 문의의 원문이 아닌 처리 연결입니다");
        VocWorkflow.load(flow);return flow;
    }
    static JsonObject projection(Path root,JsonObject row,String reviewer) throws Exception {
        Path flow=checked(root,row);var state=VocWorkflow.load(flow);var summary=VocWorkflow.show(flow);
        var result=ResolutionWorkflow.json("workflow_id",text(state,"workflow_id"),"status",text(state,"status"),"headline",InquirySummary.headline(summary),
            "decision_provider","CODE_RULES","actual_ai_calls","0","next_action",text(state,"next_action"));
        if(summary.has("departments"))result.add("departments",summary.get("departments").deepCopy());
        if(state.has("work_record")&&!state.get("work_record").isJsonNull()) {
            var record=VocInboxRunner.read(Path.of(text(state,"work_record")));var works=new JsonArray();
            for(var raw:record.getAsJsonArray("works"))works.add(DepartmentWork.row(raw.getAsJsonObject()));
            result.add("works",works);
        }
        result.addProperty("can_open",reviewer!=null);
        return result;
    }
    static boolean reviewer(Path root,JsonObject row,String account) {
        try {
            Path flow=checked(root,row);var state=VocWorkflow.load(flow);
            if(state.has("review_request")) {
                var request=VocWorkflow.reviewRequest(flow,state);VocWorkflow.validateReviewActor(flow,state,request,account,"RESPOND_REVIEW",null);return true;
            }
            if(ScreenReview.connected(flow)) {
                var request=ScreenReview.request(flow,state);ScreenReview.reviewer(VocWorkflow.reviewPolicy(flow,state),request,account,"RESPOND_REVIEW");return true;
            }
        }catch(Exception denied){return false;}
        return false;
    }
    static void sync(Path root,JsonObject row) throws Exception {
        Path flow=checked(root,row);var state=VocWorkflow.load(flow);var summary=VocWorkflow.show(flow);
        row.addProperty("model_mode","CODE_RULES");row.addProperty("kind","CONNECTED_ENGINE");
        row.add("engine",projection(root,row,null));
        String status=text(state,"status");boolean ready=status.equals("READY_FOR_CLOSEOUT");
        boolean paymentVerified=false;
        if(state.has("work_record")&&!state.get("work_record").isJsonNull()) {
            var record=VocInboxRunner.read(Path.of(text(state,"work_record")));
            var payment=DepartmentWork.find(record,"PAYMENT_ISSUE");
            paymentVerified=payment!=null && "PAYMENT_COMPARISON_VERIFIED".equals(text(payment,"execution_status"));
        }
        var checks=new JsonArray();var scope=new JsonArray();int index=1;
        for(String span:ResolutionCompletion.spans(text(row,"body"))) {
            var need=ResolutionWorkflow.json("segment","S"+index++,"quote",span.substring(0,Math.min(260,span.length())),"need","ORDER_VISIBILITY","role","REQUEST");
            scope.add(need);
            if(paymentRequested(span)){var payment=need.deepCopy();payment.addProperty("need","PAYMENT_RECONCILIATION");scope.add(payment);}
        }
        ResolutionCompletion.accept(row,scope);
        for(var raw:row.getAsJsonArray("customer_scope")) {
            var check=raw.getAsJsonObject().deepCopy();boolean confirmed=ready && (!text(check,"need").equals("PAYMENT_RECONCILIATION") || paymentVerified);
            check.addProperty("status",confirmed?"CONFIRMED":"UNCONFIRMED");
            check.add("evidence",VocIntake.JSON.toJsonTree(confirmed?List.of(text(state,"workflow_id")):List.of()));checks.add(check);
        }
        row.add("completion_check",checks);
        ready=ready && ResolutionCompletion.complete(row);
        row.addProperty("status",ready?"READY":status.equals("RESULT_UNKNOWN")?"RESULT_UNKNOWN":status.equals("WAITING_EXTERNAL")?"WAITING_EXTERNAL":status.equals("STOPPED")?"HELD":"WAITING_TEAM");
        row.addProperty("headline",InquirySummary.headline(summary));
        if(ready) {
            verifyCurrent(root,row);
            row.remove("reopen_pending");row.remove("staff_task");
            row.addProperty("draft","안녕하세요. 문의하신 같은 주문의 점포 접수와 목록 표시를 독립 조회로 확인했습니다."+(paymentRequested(text(row,"body"))?" 같은 주문의 결제 금액·통화 대조 결과도 처리 근거에서 확인할 수 있습니다.":""));
        }
    }
    static void verifyCurrent(Path root,JsonObject row) throws Exception {
        Path flow=checked(root,row);var state=VocWorkflow.load(flow);
        VocIntake.require(text(state,"status").equals("READY_FOR_CLOSEOUT"),"기존 처리 엔진에 남은 확인이 있습니다");
        var latest=VocWorkflow.snapshot(flow,state,"closeout-readback",false);var merchant=latest.getAsJsonObject("origins").getAsJsonObject("merchant");
        var target=state.getAsJsonObject("target");
        var origin=latest.getAsJsonObject("origins");var order=origin.getAsJsonObject("order");var payment=origin.getAsJsonObject("payment");
        VocIntake.require(order.get("id").equals(target.get("order_id")) && order.get("store_id").equals(target.get("store_id")) &&
            order.get("payment_id").equals(payment.get("id")) && payment.get("order_id").equals(order.get("id")) &&
            order.get("currency").equals(payment.get("currency")) && order.get("amount").getAsBigDecimal().compareTo(payment.get("amount").getAsBigDecimal())==0 &&
            !NextAction.bool(order,"cancelled") && !NextAction.bool(payment,"cancelled") && !NextAction.bool(payment,"refunded") && text(payment,"status").equals("SUCCEEDED"),
            "현재 주문·결제 연결, 금액·통화와 유효 상태를 확인하지 못했습니다");
        VocIntake.require(merchant.getAsJsonArray("accepted_orders").contains(target.get("order_id")) && merchant.getAsJsonArray("visible_orders").contains(target.get("order_id")),"현재 점포 원본에서 접수·표시를 확인하지 못했습니다");
    }
}
