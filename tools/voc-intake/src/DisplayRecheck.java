import com.google.gson.JsonObject;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;

/** Bounded, persisted observations of a pending synthetic display job. Never sends orders. */
final class DisplayRecheck {
    static final int LIMIT=3, INTERVAL_SECONDS=30;
    static void register(JsonObject state,Instant now) {
        JsonObject plan=new JsonObject();
        plan.addProperty("attempts",0);
        plan.addProperty("limit",LIMIT);
        plan.addProperty("due_at",now.plusSeconds(INTERVAL_SECONDS).toString());
        state.add("display_recheck",plan);
    }

    static void check(Path root,Instant now,VisibilityFollowup.Step registryGrant) throws Exception {
        try(FileChannel file=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS); FileLock lock=file.tryLock()) {
            if(lock==null) return;
            JsonObject state=VocWorkflow.load(root);
            if(!"WAITING_EXTERNAL".equals(VocIntake.string(state,"status")) ||
                !"WAIT_FOR_DISPLAY_PROCESSING".equals(VocIntake.string(state,"next_action"))) return;
            registryGrant.run();
            if(stopped(root,state)) return;
            if(!state.has("display_recheck")) {
                register(state,now);
                VocWorkflow.event(root,state,"DISPLAY_RECHECK_SCHEDULED");
                return;
            }
            JsonObject plan=state.getAsJsonObject("display_recheck");
            int count=WorkLedger.integer(plan,"attempts");
            VocIntake.require(count>=0 && count<=LIMIT,"화면 재확인 횟수 오류");
            if(now.isBefore(Instant.parse(VocIntake.string(plan,"due_at")))) return;
            if(count==LIMIT) {
                handoff(root,state);
                return;
            }
            VocWorkflow.active(root,state);
            plan.addProperty("attempts",count+1);
            plan.addProperty("due_at",now.plusSeconds(INTERVAL_SECONDS).toString());
            VocWorkflow.event(root,state,"DISPLAY_RECHECK_STARTED");
            VisibilityFollowup.Step guard=()->{
                registryGrant.run();
                VocWorkflow.active(root,state);
                VocIntake.require(!scopeStopped(root,state),"주문 자동 처리 중지 또는 인수");
            };
            Path run;
            try {
                guard.run();
                run=DisplayInvestigation.run(VocWorkflow.followupInputs(root,state),root.resolve("display"),
                    root.resolve("display-policy.json"),new DisplayInvestigation.Hooks(api->{guard.run();return api.lookup();},guard));
            } catch(Exception unavailable) {
                registryGrant.run();
                if(stopped(root,state)) return;
                VocWorkflow.waitForHuman(root,state,"REQUEST_DISPLAY_EVIDENCE",
                    "주문 접수·점포 표시 기록을 함께 확인하지 못했습니다. 주문 운영 담당자가 조회 권한과 같은 주문의 화면 기록을 확인해 주세요.");
                return;
            }
            registryGrant.run();
            if(stopped(root,state)) return;
            VocWorkflow.active(root,state);
            JsonObject report=VocWorkflow.read(run.resolve("report.json"));
            JsonObject analysis=report.getAsJsonObject("analysis");
            Path manifest=run.resolve("manifest.json");
            state.addProperty("screen_run",run.toString());
            state.add("screen_report",VocWorkflow.read(manifest).get("record_file").deepCopy());
            state.add("screen_analysis",analysis.deepCopy());
            JsonObject fresh=VocWorkflow.snapshot(root,state,"display-recheck",false);
            JsonObject observed=report.getAsJsonObject("visibility").getAsJsonObject("verification");
            String next=VocIntake.string(analysis,"next_action");
            guard.run();
            boolean sameDisplay=SyntheticDisplayService.locked(root.resolve("display"),(screen,filePath)->
                SyntheticDisplayService.version(screen).equals(VocIntake.string(report.getAsJsonObject("display_response"),"version")));
            if(!fresh.get("version").equals(observed.get("version")) || !sameDisplay) {
                VocWorkflow.waitForHuman(root,state,"REQUEST_FRESH_DISPLAY_EVIDENCE","조회 중 주문 기록이 바뀌었습니다. 같은 시각의 점포 접수와 표시 기록을 확인해 주세요.");
            } else if(ScreenReview.cleared(report)) {
                state.addProperty("initial_symptom_status","CLEARED_VERIFIED_IN_SYNTHETIC_QUERY");
                state.addProperty("status","READY_FOR_CLOSEOUT");
                state.addProperty("next_action","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");
                VocWorkflow.event(root,state,"SYMPTOM_CLEAR_NOT_CLOSED");
            } else if("WAIT_FOR_DISPLAY_PROCESSING".equals(next)) {
                if(count+1==LIMIT) handoff(root,state);
                else VocWorkflow.event(root,state,"WAITING_EXTERNAL_PROCESSING");
            } else {
                VocWorkflow.waitForHuman(root,state,next,VocIntake.string(analysis,"explanation"));
            }
        } catch(OverlappingFileLockException busy) { /* Another portal or the workflow owns this inquiry. */ }
    }
    private static boolean scopeStopped(Path root,JsonObject state) throws Exception {
        JsonObject control=SafetyLedger.locked(root.resolve("actions"),(ledger,path)->
            SafetyLedger.scope(ledger,state.getAsJsonObject("target")));
        return NextAction.bool(control,"stopped") || (!control.get("handover").isJsonNull() &&
            "ACCEPTED".equals(VocIntake.string(control.getAsJsonObject("handover"),"status")));
    }
    private static boolean stopped(Path root,JsonObject state) throws Exception {
        if(!Files.exists(root.resolve("stop.json"),LinkOption.NOFOLLOW_LINKS) && !scopeStopped(root,state)) return false;
        state.addProperty("status","STOPPED");
        state.addProperty("next_action","CHECK_STOPPED_WORKFLOW");
        VocWorkflow.event(root,state,"DISPLAY_RECHECK_STOPPED");
        return true;
    }
    private static void handoff(Path root,JsonObject state) throws Exception {
        VocWorkflow.waitForHuman(root,state,"REVIEW_DISPLAY_PROCESSING_QUEUE",
            "자동 재확인 한도에 도달했습니다. 점포 화면 담당자에게 해당 주문의 반영 작업이 계속 대기 중인지 확인해 주세요.");
    }
}
