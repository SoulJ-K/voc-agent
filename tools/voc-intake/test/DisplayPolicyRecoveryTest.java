import java.nio.file.Path;
import com.google.gson.*;

public final class DisplayPolicyRecoveryTest {
    static void resume(Path flow) throws Exception {
        VocWorkflow.resume(flow,VocWorkflowTest.TOOL,new VocWorkflow.Hooks(VocWorkflowTest.model(),SyntheticOrderService::call,()->{}));
    }

    static void changedEvidence() throws Exception {
        Path flow=DisplayPolicyRoutingTest.fixture("MISSING",false);
        var old=DisplayPolicyRoutingTest.decision(flow,"APPROVE");
        String source=VocWorkflow.digest(flow.getParent().resolve("registry.json"));
        SyntheticDisplayService.locked(flow.resolve("display"),(screen,file)->{
            screen.getAsJsonObject("result").addProperty("evaluated_at",java.time.Instant.now().toString());
            WorkLifecycle.persist(file,screen);
            return null;
        });
        resume(flow);
        var renewed=DisplayPolicyRoutingTest.decision(flow,"APPROVE");
        WorkflowTest.require(!old.equals(renewed),"화면 기록만 바뀌어도 새 승인 요청 발급");
        ScreenReviewTest.denied(()->DisplayPolicyRouting.decide(flow,"POLICY-TEST-001",old),"교체된 승인 요청 거절");
        resume(flow);
        WorkflowTest.require(renewed.equals(DisplayPolicyRoutingTest.decision(flow,"APPROVE")),"같은 근거로 요청 중복 생성 금지");
        ScreenReviewTest.humanFix(flow);
        resume(flow);
        JsonObject state=VocWorkflow.show(flow);
        WorkflowTest.require("READY_FOR_CLOSEOUT".equals(VocIntake.string(state,"status"))
            && NextAction.bool(state.getAsJsonObject("last_verified_facts"),"visible"),"새 근거로 승인 대기 해제");
        ScreenReviewTest.denied(()->DisplayPolicyRouting.decide(flow,"POLICY-TEST-001",renewed),"이전 요청 무효");
        WorkflowTest.require(source.equals(VocWorkflow.digest(flow.getParent().resolve("registry.json"))),"표시 복구는 기준 승인과 별개");
    }

    static void registryCapacity() throws Exception {
        Path base=DisplayPolicyRoutingTest.fixture("MISSING",false);
        Path file=base.getParent().resolve("registry.json");
        var src=VocWorkflow.read(file);
        for(int i=0;i<100;i++) {
            JsonObject rule=new JsonObject();
            rule.addProperty("store_id","OTHER-"+i);rule.addProperty("order_status","PAID");
            rule.addProperty("visibility","HIDE");rule.addProperty("approved_by","POLICY-TEST-001");
            rule.addProperty("decision_id","OTHER-RULE-"+i);
            src.getAsJsonArray("rules").add(rule);
        }
        WorkLifecycle.persist(file,src);
        Path flow=DisplayPolicyRoutingTest.start(VocWorkflowTest.fixture(),file);
        for(String choice:new String[]{"SAVE_EXCLUSION","APPROVE"}) {
            ScreenReviewTest.denied(()->DisplayPolicyRouting.decide(flow,"POLICY-TEST-001",DisplayPolicyRoutingTest.decision(flow,choice)),"101번째 기준 저장 거절");
            WorkflowTest.require(src.equals(VocWorkflow.read(file)) && !DisplayPolicyRoutingTest.work(flow).has("decision"),"거절 후 기준과 승인 요청 보존");
        }
        DisplayPolicyRouting.decide(flow,"POLICY-TEST-001",DisplayPolicyRoutingTest.decision(flow,"DECLINE"));
        WorkflowTest.require(src.equals(VocWorkflow.read(file)),"단건 반려는 용량과 무관");
        Path change=DisplayPolicyRoutingTest.fixture("HIDE",true);
        Path changeFile=change.getParent().resolve("registry.json");
        var full=VocWorkflow.read(changeFile);
        for(int i=0;i<99;i++) full.getAsJsonArray("rules").add(src.getAsJsonArray("rules").get(i).deepCopy());
        WorkLifecycle.persist(changeFile,full);
        resume(change);
        DisplayPolicyRouting.decide(change,"POLICY-TEST-001",DisplayPolicyRoutingTest.decision(change,"APPROVE"));
        WorkflowTest.require(VocWorkflow.read(changeFile).getAsJsonArray("rules").size()==100
            && "VERIFIED".equals(VocIntake.string(DisplayPolicyRoutingTest.work(change),"status")),"한도 내 기존 기준 교체 가능");
    }

    static void reinvestigate() throws Exception {
        for(String rule:new String[]{"HIDE","MISSING","SHOW"}) {
            Path flow=ScreenReviewTest.fixture();
            // Model a legacy open screen review now connected to a scoped registry.
            Path file=DisplayPolicyRoutingTest.fixture(rule,false).getParent().resolve("registry.json");
            Path config=flow.resolve("config.json");
            var cfg=VocWorkflow.read(config);cfg.addProperty("display_policy_registry",file.toString());
            WorkLifecycle.persist(config,cfg);
            var state=VocWorkflow.load(flow);state.addProperty("config_digest",VocWorkflow.digest(config));VocWorkflow.save(flow,state);
            VocWorkflow.acceptReview(flow,"HUMAN-TEST-001");
            var reply=ScreenReviewTest.reply(flow,"check-filter","INVESTIGATE");
            RequestedInvestigation.Model model=(args,dir,limit)->{
                WorkflowTest.emit(dir,VocIntake.parseObject("{\"checks\":[\"DISPLAY_FILTER\"],\"unsupported\":false}"),"filter");
                return new VocIntake.CallResult(0,false);
            };
            VocWorkflow.handleReview(flow,"HUMAN-TEST-001",reply,VocWorkflowTest.TOOL,model);
            var policy=DisplayPolicyRoutingTest.work(flow);
            String expected=switch(rule){case "HIDE"->"POLICY_CONFIRMED";case "SHOW"->"VERIFIED";default->"WAITING_APPROVAL";};
            WorkflowTest.require(policy!=null && expected.equals(VocIntake.string(policy,"status")),"추가조사 뒤 점포 기준 적용: "+rule);
            var result=VocWorkflow.load(flow).getAsJsonObject("reinvestigation");
            WorkflowTest.require(!NextAction.bool(result,"human_required") && NextAction.bool(result,"preserve_case_task"),"중복 수동 검토 제거");
            if(rule.equals("MISSING")) WorkflowTest.require("POLICY-TEST-001".equals(VocIntake.string(policy,"assignee")),"승인자 배정");
        }
    }

    public static void main(String[] args) throws Exception {
        if(args.length==0 || args[0].equals("changed")) changedEvidence();
        if(args.length==0 || args[0].equals("capacity")) registryCapacity();
        if(args.length==0 || args[0].equals("investigate")) reinvestigate();
    }
}
