import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Looks up an approved synthetic store rule. A reviewer cannot grant their own authority. */
final class DisplayPolicyRouting {
    private static final int MAX_REGISTRY_ENTRIES=100;
    private DisplayPolicyRouting() {}
    private static String str(JsonObject o,String k) {return VocIntake.string(o,k);}
    private static void require(boolean value,String message) {VocIntake.require(value,message);}
    private static Path registry(Path root) throws Exception {
        JsonObject config=VocWorkflow.read(root.resolve("config.json"));
        return VocInboxRunner.scratchPath(Path.of(str(config,"display_policy_registry")));
    }
    @FunctionalInterface private interface Operation<T> {T run() throws Exception;}
    private static <T> T lock(Path file,Operation<T> operation) throws Exception {
        VocInboxRunner.noLinks(file);
        try(FileChannel channel=FileChannel.open(file,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            FileLock guard=WorkLedger.acquire(channel)) {
            require(guard.isValid(),"표시 기준 잠금 필요");
            return operation.run();
        }
    }
    private static JsonObject readSource(Path file,JsonObject state) throws Exception {
        JsonObject source=VocInboxRunner.read(file);
        require(NextAction.bool(source,"synthetic") && WorkLedger.integer(source,"schema_version")==1 &&
            source.get("service_actor").equals(state.get("actor")),"가상 표시 기준과 서비스 계정을 확인해 주세요.");
        VocIntake.string(source,"name");
        for(String group:List.of("approvers","rules","change_requests","service_grants"))
            require(source.has(group) && source.get(group).isJsonArray() && source.getAsJsonArray(group).size()<=MAX_REGISTRY_ENTRIES,"표시 기준 원본 항목이 올바르지 않습니다.");
        return source;
    }
    private static boolean mayApply(JsonObject src,JsonObject state,JsonObject w) {
        for(JsonElement raw:src.getAsJsonArray("service_grants")) {
            JsonObject row=raw.getAsJsonObject();
            if(state.get("actor").equals(row.get("actor")) && w.get("store_id").equals(row.get("store_id")) &&
                w.get("order_status").equals(row.get("order_status")) && "APPLY_APPROVED_DISPLAY_RULE".equals(str(row,"permission")) &&
                NextAction.bool(row,"active")) return true;
        }
        return false;
    }
    private static JsonObject scoped(JsonObject src,String group,JsonObject work,String inquiry) {
        JsonObject match=null;
        for(JsonElement raw:src.getAsJsonArray(group)) {
            JsonObject row=raw.getAsJsonObject();
            if(!row.get("store_id").equals(work.get("store_id")) || !row.get("order_status").equals(work.get("order_status"))) continue;
            if(group.equals("approvers") && (!NextAction.bool(row,"active") || !"DECIDE_DISPLAY_POLICY".equals(str(row,"permission")))) continue;
            if(group.equals("change_requests") && (!inquiry.equals(str(row,"inquiry_source_id")) || !"SHOW".equals(str(row,"requested_visibility")))) continue;
            require(match==null,"같은 범위의 표시 기준 또는 승인 담당자가 중복됩니다.");
            match=row;
        }
        return match;
    }
    private static JsonObject report(Path root,JsonObject s) throws Exception {
        Path file=Path.of(str(s,"screen_run")).resolve("report.json");
        require(file.normalize().startsWith(root.resolve("runs")),"문의의 원래 조사 기록 필요");
        JsonObject report=VocInboxRunner.read(file);
        DisplayInvestigation.validateRecord(report);
        require(report.getAsJsonObject("context").get("work_id").equals(s.get("work_id")) &&
            report.getAsJsonObject("display_response").getAsJsonObject("data").get("target").equals(s.get("target")) &&
            "FILTER_EXCLUSION_CONFIRMED".equals(str(report.getAsJsonObject("analysis"),"diagnostic_code")),"같은 주문의 화면 필터 제외 근거 필요");
        return report;
    }
    private static void active(Path root,JsonObject s) throws Exception {
        VocWorkflow.active(root,s);
        JsonObject context=VisibilityFollowup.context(VocWorkflow.followupInputs(root,s));
        JsonObject controls=context.getAsJsonObject("control");
        require(!NextAction.bool(controls,"stopped") && (controls.get("handover").isJsonNull() ||
            !"ACCEPTED".equals(str(controls.getAsJsonObject("handover"),"status"))),"중지 또는 인수된 문의는 변경할 수 없습니다.");
        DisplayInvestigation.rights(root.resolve("display-policy.json"),context,"RECORD_DISPLAY_DIAGNOSIS");
    }
    private static boolean evidenceCurrent(Path root,JsonObject s,JsonObject r) throws Exception {
        active(root,s);
        return SyntheticOrderService.locked(VocWorkflow.backend(root,s),(backend,file)->{
            require(backend.get("instance_id").equals(s.get("backend_instance")),"조사 대상 주문 원본이 다릅니다.");
            return SyntheticOrderService.version(backend).equals(str(r.getAsJsonObject("visibility").getAsJsonObject("verification"),"version"))
                && SyntheticDisplayService.locked(root.resolve("display"),(screen,path)->
                    SyntheticDisplayService.version(screen).equals(str(r.getAsJsonObject("display_response"),"version")));
        });
    }
    private static void current(Path root,JsonObject s,JsonObject r) throws Exception {
        require(evidenceCurrent(root,s,r),"조사 뒤 주문 또는 목록 설정이 바뀌었습니다. 다시 조사해 주세요.");
    }
    private static void refreshEvidence(Path root,JsonObject s) throws Exception {
        Path run=DisplayInvestigation.run(VocWorkflow.followupInputs(root,s),root.resolve("display"),root.resolve("display-policy.json"));
        JsonObject checked=VocWorkflow.read(run.resolve("report.json"));
        DisplayInvestigation.validateRecord(checked);
        JsonObject observed=checked.getAsJsonObject("visibility").getAsJsonObject("verification");
        Path proof=run.resolve("policy-refresh-snapshot.json");
        WorkLifecycle.persist(proof,observed);
        current(root,s,checked);
        JsonObject analysis=checked.getAsJsonObject("analysis");
        s.addProperty("latest_snapshot",proof.toString());
        s.addProperty("screen_run",run.toString());
        s.add("screen_report",VocWorkflow.read(run.resolve("manifest.json")).get("record_file").deepCopy());
        s.add("screen_analysis",analysis.deepCopy());
        s.remove("display_policy");
        String next=str(analysis,"next_action");
        if(ScreenReview.cleared(checked)) {
            s.addProperty("initial_symptom_status","CLEARED_VERIFIED_IN_SYNTHETIC_QUERY");
            s.addProperty("status","READY_FOR_CLOSEOUT");
            s.addProperty("next_action","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");
            VocWorkflow.event(root,s,"SYMPTOM_CLEAR_NOT_CLOSED");
        } else if("WAIT_FOR_DISPLAY_PROCESSING".equals(next)) {
            s.addProperty("status","WAITING_EXTERNAL");
            s.addProperty("next_action",next);
            DisplayRecheck.register(s,Instant.now());
            VocWorkflow.event(root,s,"WAITING_EXTERNAL_PROCESSING");
        } else VocWorkflow.waitForHuman(root,s,next,str(analysis,"explanation"));
    }
    /** Caller owns the workflow lock. Existing flows without a source use their original screen review. */
    static boolean route(Path root,JsonObject s) throws Exception {
        if(!VocWorkflow.read(root.resolve("config.json")).has("display_policy_registry") ||
            !s.has("screen_analysis") || !"FILTER_EXCLUSION_CONFIRMED".equals(str(s.getAsJsonObject("screen_analysis"),"diagnostic_code"))) return false;
        try {return lookup(root,s);}
        catch(Exception unavailable) {
            JsonObject w=s.getAsJsonObject("display_policy");
            if(w!=null && "APPLYING".equals(w.has("status")?str(w,"status"):"")) throw unavailable;
            if(w==null) {w=new JsonObject();s.add("display_policy",w);}
            w.addProperty("source","점포 주문 목록 표시 기준");
            w.addProperty("reason","이 점포의 최신 표시 기준 또는 조회 근거를 확인할 수 없습니다.");
            w.addProperty("lookup_failed",true);
            finish(root,s,w,"HELD","HELD","CHECK_DISPLAY_POLICY_SOURCE");
            return true;
        }
    }
    private static boolean lookup(Path root,JsonObject s) throws Exception {
        Path file=registry(root);
        return lock(file.resolveSibling(file.getFileName()+".lock"),()->{
            JsonObject src=readSource(file,s),r=report(root,s),w=new JsonObject();
            current(root,s,r);
            JsonObject data=r.getAsJsonObject("display_response").getAsJsonObject("data");
            w.add("store_id",data.getAsJsonObject("target").get("store_id").deepCopy());
            w.add("order_status",data.getAsJsonObject("model").get("status").deepCopy());
            require("PAID".equals(str(w,"order_status")),"결제 완료 상태용 표시 기준만 지원합니다.");
            w.add("source",src.get("name").deepCopy());
            w.addProperty("registry_version",ReviewLedger.hash(src.toString()));
            w.addProperty("version",1);
            w.addProperty("request_id","DISPLAY-POLICY-"+UUID.randomUUID());
            w.add("observed_at",r.getAsJsonObject("display_response").get("observed_at").deepCopy());
            w.add("evidence_ids",r.getAsJsonObject("analysis").get("evidence_ids").deepCopy());
            List<String> shown=new ArrayList<>();
            for(JsonElement raw:data.getAsJsonObject("query").getAsJsonArray("statuses"))
                shown.add(switch(raw.getAsString()){case "PAID"->"결제 완료";case "FULFILLED"->"처리 완료";default->raw.getAsString();});
            w.addProperty("evidence","점포가 주문을 받았습니다. 주문 상태는 결제 완료이고, 현재 목록의 표시 조건은 "+String.join(", ",shown)+"입니다.");
            w.addProperty("scope",str(w,"store_id")+"의 결제 완료 주문");
            w.addProperty("looked_up_at",Instant.now().toString());
            s.add("display_policy",w);
            JsonObject rule=scoped(src,"rules",w,null);
            if(rule!=null) {
                require(Set.of("SHOW","HIDE").contains(str(rule,"visibility")),"기존 표시 기준 값 오류");
                str(rule,"approved_by");str(rule,"decision_id");
                w.add("existing_rule",rule.deepCopy());
                if("SHOW".equals(str(rule,"visibility"))) {
                    w.addProperty("reason","기존 기준은 결제 완료 주문을 표시하도록 정하고 있습니다.");
                    if(!mayApply(src,s,w)) {
                        w.addProperty("reason","이 점포의 승인 기준을 적용할 서비스 권한이 없습니다.");
                        finish(root,s,w,"HELD","HELD","CHECK_DISPLAY_POLICY_AUTHORITY");
                        return true;
                    }
                    beginApply(root,s,w);
                    apply(root,s,w,r);
                    return true;
                }
            }
            var ticket=scoped(src,"change_requests",w,str(VocWorkflow.read(root.resolve("input.json")),"source_record_id"));
            if(rule!=null && ticket==null) {
                w.addProperty("reason","현재 기준은 이 점포의 결제 완료 주문을 목록에서 제외합니다. 이 문의에 등록된 기준 변경 요청은 없습니다.");
                finish(root,s,w,"POLICY_CONFIRMED","READY_FOR_CLOSEOUT","EXPLAIN_DISPLAY_POLICY");
                return true;
            }
            if(ticket!=null) {w.add("change_request",ticket.deepCopy()); w.addProperty("reason",str(ticket,"reason"));}
            else w.addProperty("reason","이 점포의 결제 완료 주문에 적용할 표시 기준이 등록돼 있지 않습니다.");
            w.addProperty("decision_needed","이 점포의 결제 완료 주문을 주문 목록에 표시할까요?");
            JsonObject owner=scoped(src,"approvers",w,null);
            if(!mayApply(src,s,w)) {
                w.addProperty("reason","승인 후 이 점포에 표시 기준을 적용할 서비스 권한이 없습니다.");
                finish(root,s,w,"HELD","HELD","CHECK_DISPLAY_POLICY_AUTHORITY");
            } else if(owner==null) {
                w.addProperty("reason","이 점포의 표시 기준을 승인할 담당자가 지정돼 있지 않습니다.");
                finish(root,s,w,"HELD","HELD","CHECK_DISPLAY_POLICY_AUTHORITY");
            } else {
                w.add("assignee",owner.get("actor").deepCopy());w.add("assignee_label",owner.get("label").deepCopy());
                finish(root,s,w,"WAITING_APPROVAL","WAITING_HUMAN","DECIDE_DISPLAY_POLICY");
            }
            return true;
        });
    }
    private static void finish(Path root,JsonObject s,JsonObject w,String outcome,String state,String next) throws Exception {
        w.addProperty("status",outcome);s.addProperty("status",state);s.addProperty("next_action",next);
        VocWorkflow.event(root,s,"DISPLAY_POLICY_"+outcome);
    }
    static boolean canDecide(Path root,JsonObject s,String actor) throws Exception {
        JsonObject w=s.getAsJsonObject("display_policy");
        if(actor==null || w==null || !"WAITING_APPROVAL".equals(str(w,"status")) || !new JsonPrimitive(actor).equals(w.get("assignee"))) return false;
        try {
            VocWorkflow.active(root,s);
            JsonObject src=readSource(registry(root),s),owner=scoped(src,"approvers",w,null);
            return owner!=null && actor.equals(str(owner,"actor")) && mayApply(src,s,w);
        } catch(Exception unavailable) {return false;}
    }
    private static final class StaleApproval extends Exception {
        private static final long serialVersionUID=1L;
    }
    static JsonObject decide(Path root,String actor,JsonObject payload) throws Exception {
        VocIntake.fields(payload,"request_id","decision");
        String choice=str(payload,"decision");
        require(actor!=null && Set.of("APPROVE","DECLINE","SAVE_EXCLUSION").contains(choice),"허용된 승인 응답이 필요합니다.");
        return lock(root.resolve(".workflow.lock"),()->{
            JsonObject s=VocWorkflow.load(root),w=s.getAsJsonObject("display_policy");Path file=registry(root);
            require(w!=null && payload.get("request_id").equals(w.get("request_id")) && new JsonPrimitive(actor).equals(w.get("assignee")),"승인 요청 또는 담당자가 다릅니다.");
            try {
                return lock(file.resolveSibling(file.getFileName()+".lock"),()->decision(root,s,w,file,actor,choice));
            } catch(StaleApproval changed) {
                // Re-routing can acquire the registry lock again. Keep the workflow lock throughout.
                refreshEvidence(root,s);
                JsonObject receipt=new JsonObject();
                receipt.addProperty("receipt_state","EVIDENCE_REFRESHED");
                return receipt;
            }
        });
    }
    private static JsonObject decision(Path root,JsonObject s,JsonObject w,Path file,String actor,String choice) throws Exception {
        JsonObject src=readSource(file,s);
        JsonObject owner=scoped(src,"approvers",w,null);
        require(owner!=null && actor.equals(str(owner,"actor")),"현재 표시 기준 승인 권한이 없습니다.");
        if(w.has("decision")) {
            require(choice.equals(str(w,"decision")),"이미 다른 결정을 기록했습니다.");
            if(!"APPLYING".equals(str(w,"status"))) return w.deepCopy();
        }
        require(Set.of("WAITING_APPROVAL","APPLYING").contains(str(w,"status")),"현재 승인 대기 요청이 아닙니다.");
        active(root,s);
        JsonObject r=report(root,s);
        JsonObject rule=scoped(src,"rules",w,null);
        boolean exclusion=choice.equals("SAVE_EXCLUSION");
        require(!exclusion || !w.has("existing_rule"),"이미 승인된 기준이 있습니다.");
        String visibility=exclusion ? "HIDE" : "SHOW";
        boolean recorded=rule!=null && w.get("request_id").equals(rule.get("decision_id"));
        if(recorded) require(visibility.equals(str(rule,"visibility")) && actor.equals(str(rule,"approved_by")) &&
            w.has("decision") && choice.equals(str(w,"decision")),"보존된 결정과 현재 기준이 다릅니다.");
        if(!recorded) {
            boolean sameRegistry=str(w,"registry_version").equals(ReviewLedger.hash(src.toString()));
            boolean sameEvidence=evidenceCurrent(root,s,r);
            if(!sameRegistry || !sameEvidence) {
                if("WAITING_APPROVAL".equals(str(w,"status")) && !w.has("decision")) throw new StaleApproval();
                throw new IllegalArgumentException("기록된 결정 이후 표시 기준 또는 조사 근거가 바뀌었습니다.");
            }
        }
        if(choice.equals("DECLINE")) {
            w.addProperty("decision",choice);w.addProperty("decided_by",actor);w.addProperty("decided_at",Instant.now().toString());
            finish(root,s,w,"DECLINED","READY_FOR_CLOSEOUT","EXPLAIN_DISPLAY_POLICY");
        } else {
            require(mayApply(src,s,w),"현재 이 점포의 승인 기준 적용 권한이 없습니다.");
            require(rule!=null || src.getAsJsonArray("rules").size()<MAX_REGISTRY_ENTRIES,"표시 기준 저장 한도에 도달했습니다.");
            if(!w.has("decision")) {
                w.addProperty("decision",choice);w.addProperty("decided_by",actor);w.addProperty("decided_at",Instant.now().toString());
                beginApply(root,s,w);
            }
            if(!recorded) {
                JsonObject approved=new JsonObject();
                for(String key:List.of("store_id","order_status")) approved.add(key,w.get(key).deepCopy());
                approved.addProperty("visibility",visibility);approved.addProperty("approved_by",actor);
                approved.add("decision_id",w.get("request_id").deepCopy());approved.add("approved_at",w.get("decided_at").deepCopy());
                if(rule!=null) src.getAsJsonArray("rules").remove(rule);
                src.getAsJsonArray("rules").add(approved);
                WorkLifecycle.persist(file,src);
            }
            if(exclusion) finish(root,s,w,"EXCLUSION_SAVED","READY_FOR_CLOSEOUT","EXPLAIN_DISPLAY_POLICY");
            else apply(root,s,w,r);
        }
        return w.deepCopy();
    }
    /** Caller owns the workflow lock. Resume only a recorded decision or refresh a stale assignment. */
    static boolean resume(Path root,JsonObject s) throws Exception {
        JsonObject w=s.getAsJsonObject("display_policy");
        if(w==null) return false;
        String status=str(w,"status");
        if("WAITING_APPROVAL".equals(status) || "HELD".equals(status)) {
            if(!evidenceCurrent(root,s,report(root,s))) {
                refreshEvidence(root,s);
                return true;
            }
            if(w.has("lookup_failed")) return route(root,s);
            Path file=registry(root);
            var src=readSource(file,s);
            if(!ReviewLedger.hash(src.toString()).equals(str(w,"registry_version"))) route(root,s);
            return true;
        }
        if(!"APPLYING".equals(status)) return false;
        Path file=registry(root);
        return lock(file.resolveSibling(file.getFileName()+".lock"),()->{
            if(w.has("decision")) decision(root,s,w,file,str(w,"decided_by"),str(w,"decision"));
            else {
                var src=readSource(file,s);var rule=scoped(src,"rules",w,null);
                require(rule!=null && rule.equals(w.get("existing_rule")) && "SHOW".equals(str(rule,"visibility")),"적용 전에 승인 기준이 변경됐습니다.");
                apply(root,s,w,report(root,s));
            }
            return true;
        });
    }
    private static void beginApply(Path root,JsonObject s,JsonObject w) throws Exception {
        w.addProperty("applied_at",Instant.now().toString());
        finish(root,s,w,"APPLYING","RUNNING","VERIFY_DISPLAY_POLICY");
    }
    private static void apply(Path root,JsonObject s,JsonObject w,JsonObject observed) throws Exception {
        active(root,s);
        require(mayApply(readSource(registry(root),s),s,w),"현재 이 점포의 승인 기준 적용 권한이 없습니다.");
        JsonObject original=observed.getAsJsonObject("display_response"),verification=observed.getAsJsonObject("visibility").getAsJsonObject("verification");
        JsonObject expected=original.getAsJsonObject("data").deepCopy();
        JsonObject query=expected.getAsJsonObject("query"),result=expected.getAsJsonObject("result");
        query.getAsJsonArray("statuses").add(w.get("order_status").deepCopy());
        require(SyntheticDisplayService.evaluate(expected.get("model"),query),"해당 주문을 표시할 수 없는 조건입니다.");
        result.addProperty("included",true);result.add("evaluated_at",w.get("applied_at").deepCopy());
        result.addProperty("query_digest",ReviewLedger.hash(query.toString()));
        JsonObject context=VisibilityFollowup.context(VocWorkflow.followupInputs(root,s));
        SafetyLedger.locked(root.resolve("actions"),(ledger,ledgerFile)-> {
            require(context.get("control").equals(SafetyLedger.scope(ledger,s.getAsJsonObject("target"))),"주문 중지·인수 상태가 변경됐습니다.");
            DisplayInvestigation.rights(root.resolve("display-policy.json"),context,"RECORD_DISPLAY_DIAGNOSIS");
            return SyntheticOrderService.locked(VocWorkflow.backend(root,s),(backend,backendFile)->SyntheticDisplayService.locked(root.resolve("display"),(screen,screenFile)->{
                VocWorkflow.active(root,s);
                require(mayApply(readSource(registry(root),s),s,w),"표시 조건 적용 전에 권한이 회수됐습니다.");
                JsonObject before=backend.deepCopy();
                JsonArray oldVisible=before.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders");
                JsonElement order=s.getAsJsonObject("target").get("order_id");
                oldVisible.remove(order);
                require(SyntheticOrderService.version(before).equals(str(verification,"version")),"승인 요청 이후 주문 원본이 바뀌었습니다.");
                JsonArray visible=backend.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders");
                boolean needsUpdate=!visible.contains(order);
                if(needsUpdate) visible.add(order.deepCopy());
                expected.getAsJsonObject("backend_anchor").addProperty("version",SyntheticOrderService.version(backend));
                require(screen.equals(expected) || SyntheticDisplayService.version(screen).equals(str(original,"version")),"승인 요청 이후 점포 목록 조건이 바뀌었습니다.");
                SyntheticOrderService.validate(backend);SyntheticDisplayService.validate(expected);
                if(needsUpdate) WorkLifecycle.persist(backendFile,backend);
                if(!screen.equals(expected)) WorkLifecycle.persist(screenFile,expected);
                return null;
            }));
        });
        Path run=DisplayInvestigation.run(VocWorkflow.followupInputs(root,s),root.resolve("display"),root.resolve("display-policy.json"));
        JsonObject checked=VocWorkflow.read(run.resolve("report.json"));
        require(ScreenReview.cleared(checked),"기준 적용 뒤 점포 접수와 목록 표시가 확인되지 않았습니다.");
        active(root,s);
        JsonObject fresh=VocWorkflow.snapshot(root,s,"policy-result",false);
        require(fresh.get("version").equals(checked.getAsJsonObject("visibility").getAsJsonObject("verification").get("version")),"최종 확인 중 점포 주문이 변경됐습니다.");
        s.addProperty("screen_run",run.toString());s.add("screen_report",VocWorkflow.read(run.resolve("manifest.json")).get("record_file").deepCopy());
        s.add("screen_analysis",checked.get("analysis").deepCopy());
        s.addProperty("initial_symptom_status","CLEARED_VERIFIED_IN_SYNTHETIC_QUERY");
        w.add("result_evidence_ids",checked.getAsJsonObject("analysis").get("evidence_ids").deepCopy());
        w.addProperty("result","점포 접수 기록과 주문 목록에서 이 주문을 다시 확인했습니다.");
        SyntheticDisplayService.locked(root.resolve("display"),(screen,file)->{
            require(SyntheticDisplayService.version(screen).equals(str(checked.getAsJsonObject("display_response"),"version")),"최종 확인 중 점포 목록이 변경됐습니다.");
            return null;
        });
        finish(root,s,w,"VERIFIED","READY_FOR_CLOSEOUT","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");
    }
}
