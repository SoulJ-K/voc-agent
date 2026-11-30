import java.nio.file.*;
import com.google.gson.*;

public final class DisplayPolicyRoutingTest {
    static Path fixture(String rule,boolean change) throws Exception {
        var c=VocWorkflowTest.fixture();
        Path catalog=c.dir().resolve("registry.json");
        var source=VocWorkflow.read(VocWorkflowTest.DATA.resolve("trial-display-policy-registry.json"));
        if(!"MISSING".equals(rule)) {
            JsonObject entry=new JsonObject();
            entry.addProperty("store_id","STORE-TEST-001");
            entry.addProperty("order_status","PAID");
            entry.addProperty("visibility",rule);
            entry.addProperty("approved_by","POLICY-TEST-001");
            entry.addProperty("decision_id","TEST-ESTABLISHED-RULE");
            source.getAsJsonArray("rules").add(entry);
        }
        if(change) {
            JsonObject ticket=new JsonObject();
            ticket.addProperty("inquiry_source_id","VOC-TEST-001");
            ticket.addProperty("store_id","STORE-TEST-001");
            ticket.addProperty("order_status","PAID");
            ticket.addProperty("requested_visibility","SHOW");
            ticket.addProperty("reason","결제 완료 주문부터 준비하도록 점포 운영 절차가 변경됐습니다.");
            source.getAsJsonArray("change_requests").add(ticket);
        }
        WorkLifecycle.persist(catalog,source);
        return start(c,catalog);
    }
    static Path start(VocWorkflowTest.Case c,Path catalog) throws Exception {
        var cfg=VocWorkflow.read(c.config());
        cfg.addProperty("display_policy_registry",catalog.toString());
        WorkLifecycle.persist(c.config(),cfg);
        return VocWorkflow.start(c.input(),c.config(),c.dir().resolve("flow"),VocWorkflowTest.TOOL,VocWorkflowTest.model());
    }
    static JsonObject work(Path f) throws Exception {return VocWorkflow.load(f).getAsJsonObject("display_policy");}
    static JsonObject decision(Path f,String choice) throws Exception {
        var payload=new JsonObject();
        payload.add("request_id",work(f).get("request_id"));
        payload.addProperty("decision",choice);
        return payload;
    }
    static void ok(boolean v,String msg){WorkflowTest.require(v,msg);}
    public static void main(String[] args) throws Exception {
        Path missing=fixture("MISSING",false);
        ok(work(missing)!=null,"기준이 없는 문의가 승인 요청을 생성");
        ok("WAITING_APPROVAL".equals(VocIntake.string(work(missing),"status")),"기준 없음 인계");
        var approve=decision(missing,"APPROVE");
        var pendingState=VocWorkflow.load(missing);
        try {DisplayPolicyRouting.decide(missing,"HUMAN-TEST-001",approve);throw new AssertionError("일반 직원의 승인 거절");}catch(IllegalArgumentException expected) {}
        long sends=ScreenReviewTest.http(missing,"POST");
        DisplayPolicyRouting.decide(missing,"POLICY-TEST-001",approve);
        var after=VocWorkflow.load(missing);
        ok("VERIFIED".equals(VocIntake.string(work(missing),"status")) && "READY_FOR_CLOSEOUT".equals(VocIntake.string(after,"status")),"승인 후 새 점포 조회까지 연결");
        ok(NextAction.bool(VocWorkflow.show(missing).getAsJsonObject("last_verified_facts"),"visible"),"같은 주문·점포 현재 표시 확인");
        DisplayPolicyRouting.decide(missing,"POLICY-TEST-001",approve);
        ok(after.equals(VocWorkflow.load(missing)) && sends==ScreenReviewTest.http(missing,"POST"),"승인 중복·주문 재전송 없음");
        var recovery=pendingState.deepCopy();
        recovery.addProperty("status","RUNNING");
        var persisted=after.getAsJsonObject("display_policy").deepCopy();
        persisted.addProperty("status","APPLYING");
        persisted.remove("result");persisted.remove("result_evidence_ids");
        recovery.add("display_policy",persisted);
        VocWorkflow.save(missing,recovery); // Crash after the two synthetic sources were updated.
        var hash=VocWorkflow.digest(missing.getParent().resolve("registry.json"));
        VocWorkflow.resume(missing,VocWorkflowTest.TOOL,new VocWorkflow.Hooks(VocWorkflowTest.model(),SyntheticOrderService::call,()->{}));
        ok("VERIFIED".equals(VocIntake.string(work(missing),"status")) && hash.equals(VocWorkflow.digest(missing.getParent().resolve("registry.json"))) &&
            sends==ScreenReviewTest.http(missing,"POST"),"중단 뒤 기존 결정으로 독립 재조회, 규칙·주문 재전송 없음");
        var next=start(VocWorkflowTest.fixture(),missing.getParent().resolve("registry.json"));
        ok("VERIFIED".equals(VocIntake.string(work(next),"status")) && !work(next).has("decision"),"승인한 기준이 다음 문의에 적용");
        var hidden=fixture("HIDE",false);
        ok("POLICY_CONFIRMED".equals(VocIntake.string(work(hidden),"status")),"기준에 맞게 숨겨진 주문은 승인 요청 불필요");
        var change=fixture("HIDE",true);
        ok("WAITING_APPROVAL".equals(VocIntake.string(work(change),"status")),"변경 사유가 있는 기존 기준만 승인 인계");
        DisplayPolicyRouting.decide(change,"POLICY-TEST-001",decision(change,"DECLINE"));
        ok("DECLINED".equals(VocIntake.string(work(change),"status")) && !NextAction.bool(VocWorkflow.show(change).getAsJsonObject("last_verified_facts"),"visible"),"거절 후 기존 기준 유지");
        Path noRule=fixture("MISSING",false);
        DisplayPolicyRouting.decide(noRule,"POLICY-TEST-001",decision(noRule,"DECLINE"));
        for(Path flow:java.util.List.of(change,noRule)) {
            var view=InquirySummary.view(flow,null);
            CustomerDraft.attach(flow,null,view);
            var projected=view.getAsJsonObject("display_policy");
            String draft=VocIntake.string(view,"customer_guidance_draft");
            boolean hasRule=flow.equals(change);
            ok(VocIntake.string(projected,"status").equals(hasRule?"RETAINED":"FILTER_RETAINED"),"반려 당시 승인 기준 유무 반영");
            ok(hasRule ? draft.contains("점포의 표시 기준") : draft.contains("목록의 필터") && !draft.contains("기준"),"초안에 적용한 근거 구분");
        }
        Path onceNext=start(VocWorkflowTest.fixture(),noRule.getParent().resolve("registry.json"));
        ok("WAITING_APPROVAL".equals(VocIntake.string(work(onceNext),"status")), "이번 요청만 반려하면 다음 문의는 승인 대기");
        var exclude=decision(onceNext,"SAVE_EXCLUSION");
        DisplayPolicyRouting.decide(onceNext,"POLICY-TEST-001",exclude);
        String savedHash=VocWorkflow.digest(onceNext.resolve("state.json"));
        DisplayPolicyRouting.decide(onceNext,"POLICY-TEST-001",exclude);
        ok(savedHash.equals(VocWorkflow.digest(onceNext.resolve("state.json"))),"제외 기준 중복 제출은 기존 결정 반환");
        var reuse=start(VocWorkflowTest.fixture(),noRule.getParent().resolve("registry.json"));
        ok("POLICY_CONFIRMED".equals(VocIntake.string(work(reuse),"status"))
            && work(reuse).getAsJsonObject("existing_rule").get("decision_id").equals(exclude.get("request_id")),"다음 문의는 새 승인 없이 저장한 제외 기준 적용");
        var revoked=fixture("MISSING",false);
        var registry=revoked.getParent().resolve("registry.json");
        var source=VocWorkflow.read(registry);
        source.getAsJsonArray("approvers").get(0).getAsJsonObject().addProperty("active",false);
        WorkLifecycle.persist(registry,source);
        ok(!DisplayPolicyRouting.canDecide(revoked,VocWorkflow.load(revoked),"POLICY-TEST-001"),"회수 반영");
        try {DisplayPolicyRouting.decide(revoked,"POLICY-TEST-001",decision(revoked,"APPROVE"));throw new AssertionError("회수된 승인 거절");}catch(IllegalArgumentException expected) {}
        var reassigned=source.getAsJsonArray("approvers").get(0).getAsJsonObject();
        reassigned.addProperty("actor","POLICY-TEST-002");reassigned.addProperty("active",true);
        WorkLifecycle.persist(registry,source);
        VocWorkflow.resume(revoked,VocWorkflowTest.TOOL,new VocWorkflow.Hooks(VocWorkflowTest.model(),SyntheticOrderService::call,()->{}));
        ok("POLICY-TEST-002".equals(VocIntake.string(work(revoked),"assignee")) && DisplayPolicyRouting.canDecide(revoked,VocWorkflow.load(revoked),"POLICY-TEST-002"),"원본 변경 후 현재 승인자에게 새 근거로 인계");
        var deniedService=fixture("MISSING",false);
        var serviceFile=deniedService.getParent().resolve("registry.json");
        var noWrite=VocWorkflow.read(serviceFile);noWrite.getAsJsonArray("service_grants").get(0).getAsJsonObject().addProperty("active",false);
        WorkLifecycle.persist(serviceFile,noWrite);
        VocWorkflow.resume(deniedService,VocWorkflowTest.TOOL,new VocWorkflow.Hooks(VocWorkflowTest.model(),SyntheticOrderService::call,()->{}));
        try {DisplayPolicyRouting.decide(deniedService,"POLICY-TEST-001",decision(deniedService,"APPROVE"));throw new AssertionError("별도 가상 표시 쓰기 권한 필요");}catch(IllegalArgumentException expected) {}
        ok(noWrite.equals(VocWorkflow.read(serviceFile)) && !NextAction.bool(VocWorkflow.show(deniedService).getAsJsonObject("last_verified_facts"),"visible"),"조회 권한만으로 기준·목록 변경 금지");
        var stale=fixture("MISSING",false);
        ScreenReviewTest.humanFix(stale);
        var refreshed=DisplayPolicyRouting.decide(stale,"POLICY-TEST-001",decision(stale,"APPROVE"));
        ok("EVIDENCE_REFRESHED".equals(VocIntake.string(refreshed,"receipt_state")) && !refreshed.has("decision"),"낡은 승인 대신 최신 근거 반환");
        ok(VocWorkflow.read(stale.getParent().resolve("registry.json")).getAsJsonArray("rules").isEmpty(),"낡은 근거에서 기준 원본 변경 없음");
        System.out.println("PASS policy-routing.lookup-approval-independent-read-decline-reuse-replay-revocation");
    }
}
