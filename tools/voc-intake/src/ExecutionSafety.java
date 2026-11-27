import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** 준비/재검사만 수행한다. 외부 전송 기능 및 재사용 가능한 실행 허가증은 없다. */
public final class ExecutionSafety {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법: bash tools/voc-intake/safety.sh <prepare|recheck|show|stop|request-handover|accept-handover> --policy 합성안전정책.json --store-dir 단일장부폴더 --actor 합성계정 [명령별 옵션]");out.println("prepare/recheck: --work-record 업무.json --work-id WORK-ID --origins 합성원본.json [--runs-dir 폴더]. recheck는 --action-id ACT-ID 필수.");out.println("show/stop/request-handover/accept-handover: --order-id ORDER-ID --store-id STORE-ID. 제어에는 --reason 사유, 인계에는 --request-id 요청번호, 인계 요청에는 --to-actor 인수계정 필수.");out.println("준비와 현재 재검사만 하며 전송하지 않습니다. 검사 결과는 실행 허가증이 아닙니다. AI·고객 발송·외부 쓰기·자동 재시도·자동 재개는 없습니다. --actor는 실제 직원 인증이 아닙니다.");return 0;}
        try {
            VocIntake.require(args.length>0,"안전 명령 필요");String mode=args[0];boolean prepare=Set.of("prepare","recheck").contains(mode);Set<String> allowed=new HashSet<>(Set.of("--policy","--store-dir","--actor"));
            if(prepare) {allowed.addAll(Set.of("--work-record","--work-id","--origins","--runs-dir"));if(mode.equals("recheck")) allowed.add("--action-id");}
            else {VocIntake.require(Set.of("show","stop","request-handover","accept-handover").contains(mode),"지원하지 않는 안전 명령. send/execute 없음");allowed.addAll(Set.of("--order-id","--store-id"));if(!mode.equals("show")) allowed.add("--reason");if(mode.endsWith("handover")) allowed.add("--request-id");if(mode.equals("request-handover")) allowed.add("--to-actor");}
            Map<String,String> options=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(allowed.contains(args[i]) && i+1<args.length && !options.containsKey(args[i]),"옵션 허용 범위·누락·중복 오류: "+args[i]);options.put(args[i],args[i+1]);}
            for(String needed:allowed) if(!needed.equals("--runs-dir")) VocIntake.require(options.containsKey(needed),"필수 옵션: "+needed);
            Path policy=Path.of(options.get("--policy")),store=Path.of(options.get("--store-dir"));String actor=options.get("--actor");JsonObject output=new JsonObject();output.addProperty("operation",mode);output.addProperty("external_action_permission","NONE");output.addProperty("transmission_status","NOT_SENT");output.addProperty("customer_response_status","NOT_SENT");
            if(prepare) {String tool=System.getProperty("voc.tool.home",store.toAbsolutePath().getParent().toString());Path run=run(new Inputs(Path.of(options.get("--work-record")),options.get("--work-id"),policy,Path.of(options.get("--origins")),store,Path.of(options.getOrDefault("--runs-dir",Path.of(tool).resolve("safety-runs").toString())),actor),options.get("--action-id"));JsonObject result=Investigator.read(run.resolve("result.json"));output.addProperty("result_directory",run.toString());output.add("action_id",result.get("action_id").deepCopy());output.add("status",result.get("status").deepCopy());output.add("manifest",Investigator.read(run.resolve("manifest.json")));}
            else {JsonObject t=target(options.get("--order-id"),options.get("--store-id"));
                if(mode.equals("show")) {rights(policy,t,actor,"READ_SAFETY");JsonObject view=SafetyLedger.locked(store,(state,path)-> {rights(policy,t,actor,"READ_SAFETY");JsonObject v=new JsonObject();v.add("record",SafetyLedger.existing(state,key(t)));v.add("current_control",SafetyLedger.scope(state,t));v.addProperty("store_revision",WorkLedger.integer(state,"revision"));return v;});for(String name:view.keySet()) output.add(name,view.get(name).deepCopy());output.addProperty("record_is_historical_not_clearance",true);}
                else {String type=mode.equals("stop")?"STOPPED":mode.equals("request-handover")?"HANDOVER_REQUESTED":"HANDOVER_ACCEPTED";output.add("current_control",control(store,policy,t,actor,type,options.get("--request-id"),options.get("--to-actor"),options.get("--reason")));}
            }
            out.println(VocIntake.JSON.toJson(output));return 0;
        } catch(Exception failure) {err.println("실행 안전 검사/제어 보류: "+failure.getMessage());if(failure.getCause()!=null) err.println("원인: "+failure.getCause().getMessage());return 1;}
    }
    static final String ACTION="RESEND_ORIGINAL_ORDER",ADAPTER="LOOPBACK_SYNTHETIC_ORIGINS";
    static final Set<String> RIGHTS=Set.of("PREPARE_RESEND","EXECUTE_RESEND","READ_SAFETY","STOP_AUTOMATION","REQUEST_HANDOVER","ACCEPT_HANDOVER");
    record Inputs(Path work,String workId,Path policy,Path origins,Path store,Path runs,String actor) {}
    static JsonObject context(Inputs in) throws Exception {
        JsonObject record=Investigator.read(in.work());WorkLedger.validateRecord(record);JsonObject work=WorkLifecycle.selected(record,in.workId());
        JsonObject payment=DepartmentWork.find(record,"PAYMENT_ISSUE");
        VocIntake.require(payment==null || "PAYMENT_COMPARISON_VERIFIED".equals(VocIntake.string(payment,"execution_status")),
            "같은 문의의 결제 검토 결과가 필요합니다.");
        VocIntake.require(VocIntake.string(work,"execution_status").equals("NEXT_ACTION_RECORDED") && VocIntake.string(work,"acceptance_status").equals("ACCEPTED"),"인수와 다음 행동 판단이 완료된 업무만 준비 가능");
        JsonObject decision=ReviewLedger.last(record,in.workId(),"NEXT_ACTION_RECORDED"),observed=ReviewLedger.last(record,in.workId(),"OBSERVATIONS_RECORDED").getAsJsonObject("data").getAsJsonObject("observations"),policy=WorkLifecycle.startPolicy(WorkLifecycle.startEvent(record,in.workId()));
        JsonObject intake=record.getAsJsonObject("source_input");
        VocIntake.require(intake.getAsJsonObject("reporter").get("store_id").equals(policy.get("store_id")),
            "문의 점포와 현재 조치 정책 대상 불일치");
        JsonObject proposal=NextAction.validate(in.workId(),policy,observed,decision.getAsJsonObject("data").get("proposal").toString());VocIntake.require(VocIntake.string(proposal,"next_action").equals("CHECK_RESEND_SAFETY"),"재전송 안전 확인 대상이 아닌 현재 판단");
        JsonObject result=new JsonObject();result.add("inquiry_id",record.get("inquiry_id").deepCopy());result.addProperty("work_id",in.workId());result.addProperty("work_record",in.work().toAbsolutePath().normalize().toString());result.add("work",work.deepCopy());result.add("decision_event_id",decision.get("event_id").deepCopy());result.add("workflow_policy",policy.deepCopy());
        result.add("target",target(VocIntake.string(policy,"order_id"),VocIntake.string(policy,"store_id")));return result;
    }
    static JsonObject target(String order,String store) {
        for(String id:List.of(order,store)) VocIntake.require(id.matches("[A-Za-z0-9_-]{1,100}"),"대상 식별자 형식 오류");
        JsonObject t=new JsonObject();t.addProperty("adapter",ADAPTER);t.addProperty("order_id",order);t.addProperty("store_id",store);t.addProperty("action",ACTION);return t;
    }
    static String key(JsonObject target) {
        VocIntake.fields(target,"adapter","order_id","store_id","action");VocIntake.require(VocIntake.string(target,"adapter").equals(ADAPTER) && VocIntake.string(target,"action").equals(ACTION),"허용된 원본 주문 재전송 의도만 검사");
        return ReviewLedger.hash(ADAPTER+"\u0000"+VocIntake.string(target,"order_id")+"\u0000"+VocIntake.string(target,"store_id")+"\u0000"+ACTION);
    }
    static JsonObject rights(Path file,JsonObject target,String actor,String needed) throws Exception {
        JsonObject policy=Investigator.read(file);VocIntake.fields(policy,"schema_version","synthetic","version","rules");
        VocIntake.require(WorkLedger.integer(policy,"schema_version")==1 && NextAction.bool(policy,"synthetic"),"합성 안전 정책만 허용");VocIntake.string(policy,"version");
        JsonObject selected=null;Set<String> ruleIds=new HashSet<>(),scopes=new HashSet<>();
        for(JsonElement raw:VocIntake.array(policy,"rules")) {
            JsonObject r=VocIntake.object(raw);VocIntake.fields(r,"rule_id","version","enabled","action","order_id","store_id","grants");
            VocIntake.require(ruleIds.add(VocIntake.string(r,"rule_id")),"정책 규칙 중복");VocIntake.string(r,"version");NextAction.bool(r,"enabled");VocIntake.require(VocIntake.string(r,"action").equals(ACTION),"현재 정책은 원본 주문 재전송 준비만 지원");
            JsonObject t=target(VocIntake.string(r,"order_id"),VocIntake.string(r,"store_id"));VocIntake.require(scopes.add(key(t)),"대상별 모호한 정책 중복");Set<String> actors=new HashSet<>();
            JsonObject grant=null;for(JsonElement g:VocIntake.array(r,"grants")) {JsonObject row=VocIntake.object(g);VocIntake.fields(row,"actor","permissions");VocIntake.require(actors.add(VocIntake.string(row,"actor")) && RIGHTS.containsAll(NextAction.strings(row,"permissions")),"계정 중복·알 수 없는 안전 권한");if(VocIntake.string(row,"actor").equals(actor)) grant=row;}
            if(t.equals(target) && grant!=null) {selected=new JsonObject();for(String name:List.of("rule_id","version","enabled","action","order_id","store_id")) selected.add(name,r.get(name).deepCopy());selected.add("grant",grant.deepCopy());}
        }
        VocIntake.require(selected!=null,"현재 대상·계정·정책 불일치");validateGrant(selected,target,actor,needed);return selected;
    }
    static void validateGrant(JsonObject p,JsonObject t,String actor,String right) {
        VocIntake.fields(p,"rule_id","version","enabled","action","order_id","store_id","grant");VocIntake.string(p,"rule_id");VocIntake.string(p,"version");JsonObject g=VocIntake.object(p.get("grant"));VocIntake.fields(g,"actor","permissions");
        VocIntake.require((NextAction.bool(p,"enabled") || !right.equals("PREPARE_RESEND")) && p.get("action").equals(t.get("action")) && p.get("order_id").equals(t.get("order_id")) && p.get("store_id").equals(t.get("store_id")) && VocIntake.string(g,"actor").equals(actor) && RIGHTS.containsAll(NextAction.strings(g,"permissions")) && NextAction.strings(g,"permissions").contains(right),"현재 작업에 적합하지 않은 정책 근거: "+right);
    }
    static JsonObject preparationScope(JsonObject policy) {
        JsonObject relevant=policy.deepCopy(),grant=relevant.getAsJsonObject("grant");Set<String> rights=NextAction.strings(grant,"permissions");JsonArray checked=new JsonArray();for(String name:List.of("PREPARE_RESEND","EXECUTE_RESEND")) if(rights.contains(name)) checked.add(name);grant.add("permissions",checked);return relevant;
    }
    static JsonObject check(String state,String reason) {JsonObject r=new JsonObject();r.addProperty("state",state);r.addProperty("reason",reason);return r;}
    static void validateResult(JsonObject r) {
        VocIntake.fields(r,"action_id","operation_key","inquiry_id","work_id","work_record","decision_event_id","target","actor","intent","policy","source_version","observations","evidence_directory","checked_at","checks","status","external_action_permission","transmission_status","customer_response_status","resolved");
        VocIntake.require(VocIntake.string(r,"action_id").matches("ACT-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") && VocIntake.string(r,"operation_key").equals(key(r.getAsJsonObject("target"))),"실행 번호·대상 지문 불일치");
        for(String n:List.of("inquiry_id","work_id","work_record","decision_event_id","actor","evidence_directory")) VocIntake.string(r,n);Instant.parse(VocIntake.string(r,"checked_at"));VocIntake.string(r,"source_version");
        VocIntake.require(VocIntake.string(r,"intent").equals("RESEND_THE_SAME_ORIGINAL_ORDER_ONLY") && VocIntake.string(r,"status").equals("HELD") && VocIntake.string(r,"external_action_permission").equals("NONE") && VocIntake.string(r,"transmission_status").equals("NOT_SENT") && VocIntake.string(r,"customer_response_status").equals("NOT_SENT") && !NextAction.bool(r,"resolved"),"준비 기록을 전송·허가·해결로 올리지 않음");
        JsonObject checks=VocIntake.object(r.get("checks"));VocIntake.require(checks.keySet().equals(new HashSet<>(NextAction.SAFETY_GAPS)),"8개 안전 조건 필요");
        for(String name:checks.keySet()) {JsonObject c=VocIntake.object(checks.get(name));VocIntake.fields(c,"state","reason");VocIntake.require(Set.of("PASS","BLOCKED","UNKNOWN").contains(VocIntake.string(c,"state")),"안전 검사 상태 오류");VocIntake.string(c,"reason");}
        JsonObject t=r.getAsJsonObject("target"),policy=r.getAsJsonObject("policy");validateGrant(policy,t,VocIntake.string(r,"actor"),"PREPARE_RESEND");
        boolean authority=NextAction.strings(policy.getAsJsonObject("grant"),"permissions").contains("EXECUTE_RESEND");VocIntake.require(VocIntake.string(checks.getAsJsonObject("CURRENT_ACTION_AUTHORITY"),"state").equals(authority?"PASS":"UNKNOWN"),"권한 검사 결과·당시 정책 근거 불일치");
        NextAction.Route route=NextAction.route(t,r.getAsJsonObject("observations"));VocIntake.require(VocIntake.string(checks.getAsJsonObject("EXECUTION_POLICY"),"state").equals(route.action().equals("CHECK_RESEND_SAFETY")?"PASS":"BLOCKED") && VocIntake.string(checks.getAsJsonObject("EXECUTION_POLICY"),"reason").equals(route.reason()),"원본 조건과 실행 정책 검사 결과 불일치");
        String version=VocIntake.string(r,"source_version");VocIntake.require(version.equals("UNAVAILABLE") || version.matches("[0-9a-f]{64}"),"원본 지문 형식 오류");for(JsonElement row:r.getAsJsonObject("observations").getAsJsonArray("observations")) {JsonElement observed=row.getAsJsonObject().getAsJsonObject("response").get("source_version");VocIntake.require(observed.isJsonNull() || observed.getAsString().equals(version),"다른 원본 버전의 조회 근거를 준비 기록에 혼합하지 않음");}
        for(String n:List.of("DUPLICATE_AND_CONFLICT_CHECK","PRE_SEND_RECORD")) VocIntake.require(VocIntake.string(checks.getAsJsonObject(n),"state").equals("PASS"),"잠금·선기록 조건 없이 준비 완료 기록 금지");
        for(String n:List.of("EXTERNAL_CONDITIONAL_EXECUTION","EXTERNAL_IDEMPOTENCY","FRESH_STATE_AT_EXECUTION")) VocIntake.require(VocIntake.string(checks.getAsJsonObject(n),"state").equals("UNKNOWN"),"읽기 연결만으로 외부 실행 안전을 입증하지 않음");
    }
    static JsonObject control(Path store,Path policy,JsonObject target,String actor,String type,String requestId,String toActor,String reason) throws Exception {
        VocIntake.require(Set.of("STOPPED","HANDOVER_REQUESTED","HANDOVER_ACCEPTED").contains(type),"지원하지 않는 범위 제어");VocIntake.require(reason!=null && !reason.isBlank() && reason.length()<=2000,"범위 제어 사유 필요·길이 한도");boolean stop=type.equals("STOPPED");String needed=stop?"STOP_AUTOMATION":type.equals("HANDOVER_REQUESTED")?"REQUEST_HANDOVER":"ACCEPT_HANDOVER";rights(policy,target,actor,needed);
        return SafetyLedger.locked(store,(state,path)-> {JsonObject grant=rights(policy,target,actor,needed),scope=SafetyLedger.scope(state,target);if(stop && NextAction.bool(scope,"stopped")) return scope;
            JsonObject data=new JsonObject();data.add("target",target.deepCopy());data.addProperty("actor",actor);data.addProperty("reason",reason);data.add("policy",grant);
            if(!stop) {VocIntake.require(requestId!=null && requestId.matches("[A-Za-z0-9_-]{1,100}"),"인계 요청 번호 형식 오류");String destination=type.equals("HANDOVER_ACCEPTED")?actor:toActor;VocIntake.require(destination!=null && destination.matches("[A-Za-z0-9_-]{1,100}"),"인계 대상 계정 형식 오류");rights(policy,target,destination,"ACCEPT_HANDOVER");data.addProperty("request_id",requestId);data.addProperty("to_actor",destination);
                if(!scope.get("handover").isJsonNull()) {JsonObject h=scope.getAsJsonObject("handover");boolean sameRequest=VocIntake.string(h,"request_id").equals(requestId) && VocIntake.string(h,"to_actor").equals(destination);
                    if(type.equals("HANDOVER_REQUESTED") && sameRequest && VocIntake.string(h,"requested_by").equals(actor) && VocIntake.string(h,"reason").equals(reason)) return scope;
                    if(type.equals("HANDOVER_ACCEPTED") && sameRequest && VocIntake.string(h,"status").equals("ACCEPTED") && VocIntake.string(h,"accepted_by").equals(actor) && VocIntake.string(h,"acceptance_reason").equals(reason)) return scope;
                }
            }
            SafetyLedger.append(state,path,type,data);return SafetyLedger.scope(state,target);
        });
    }
    static Path run(Inputs in,String actionId) throws Exception {return run(in,actionId,OriginApi::lookup);}
    static Path run(Inputs in,String actionId,HumanReview.SourceRead reader) throws Exception {
        if(actionId!=null) VocIntake.require(actionId.matches("ACT-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"실행 번호 형식 오류");JsonObject ctx=context(in),t=ctx.getAsJsonObject("target"),policy=rights(in.policy(),t,in.actor(),"PREPARE_RESEND");String fingerprint=Investigator.fingerprint(in.origins());
        JsonObject prior=SafetyLedger.locked(in.store(),(state,path)->SafetyLedger.preparation(state,ctx));
        if(actionId!=null) {VocIntake.require(prior!=null && VocIntake.string(prior,"action_id").equals(actionId),"해당 대상에 연결된 실행 번호가 아님");for(String name:List.of("inquiry_id","work_id","work_record","decision_event_id")) VocIntake.require(prior.get(name).equals(ctx.get(name)),"다른 업무·이전 판단으로 실행 의도 재사용 금지");}
        Files.createDirectories(in.runs());Path dir=Files.createDirectory(in.runs().toAbsolutePath().resolve("safety-"+UUID.randomUUID()));JsonObject manifest=new JsonObject();manifest.addProperty("state","CHECKING");manifest.addProperty("ai_called",false);manifest.addProperty("automatic_retry",false);manifest.addProperty("external_action_permission","NONE");manifest.addProperty("transmission_status","NOT_SENT");HumanReview.save(dir,"manifest.json",manifest);HumanReview.save(dir,"context.json",ctx);
        if(actionId==null && prior!=null) {HumanReview.save(dir,"result.json",prior);manifest.addProperty("state","EXISTING_INTENT_REFERENCE_ONLY");manifest.addProperty("historical_reference_not_current_clearance",true);manifest.add("action_id",prior.get("action_id").deepCopy());manifest.addProperty("http_results",0);HumanReview.save(dir,"manifest.json",manifest);return dir;}
        JsonObject observations=new JsonObject();observations.addProperty("kind","OBSERVATIONS");JsonArray rows=new JsonArray();observations.add("observations",rows);observations.add("cause",JsonNull.INSTANCE);observations.addProperty("resolved",false);observations.addProperty("action_permission","NONE");
        QueryProbe.Guard guard=()->{VocIntake.require(context(in).equals(ctx),"안전 검사 중 담당 업무·판단 변경");VocIntake.require(preparationScope(rights(in.policy(),t,in.actor(),"PREPARE_RESEND")).equals(preparationScope(policy)),"안전 검사 중 현재 권한·해당 정책 변경");VocIntake.require(Investigator.fingerprint(in.origins()).equals(fingerprint),"안전 검사 중 원본 변경");};
        try {
            try(OriginApi api=new OriginApi(in.origins(),new OriginApi.Scope(in.workId(),VocIntake.string(t,"order_id"),VocIntake.string(t,"store_id")))) {
                try {for(String tool:List.of("get_order","get_payment","get_merchant_status")) {guard.check();JsonObject args=new JsonObject();args.add("order_id",t.get("order_id").deepCopy());if(tool.equals("get_merchant_status")) args.add("store_id",t.get("store_id").deepCopy());JsonObject row=new JsonObject();row.addProperty("tool",tool);row.add("arguments",args);row.add("response",reader.read(api,tool,args));rows.add(row);HumanReview.save(dir,"observations.json",observations);}}
                finally {HumanReview.save(dir,"api-audit.json",api.auditSnapshot());}
            }
            NextAction.Route route=NextAction.route(ctx.getAsJsonObject("workflow_policy"),observations);guard.check();
            JsonObject result=SafetyLedger.locked(in.store(),(state,path)-> {
                guard.check();JsonObject concurrent=SafetyLedger.preparation(state,ctx);if(actionId==null && concurrent!=null) {manifest.addProperty("historical_reference_not_current_clearance",true);return concurrent;}JsonObject r=new JsonObject();r.addProperty("action_id",actionId==null?"ACT-"+UUID.randomUUID():actionId);r.addProperty("operation_key",key(t));for(String n:List.of("inquiry_id","work_id","work_record","decision_event_id","target")) r.add(n,ctx.get(n).deepCopy());
                r.addProperty("actor",in.actor());r.addProperty("intent","RESEND_THE_SAME_ORIGINAL_ORDER_ONLY");r.add("policy",rights(in.policy(),t,in.actor(),"PREPARE_RESEND"));r.addProperty("source_version",fingerprint);r.add("observations",observations.deepCopy());r.addProperty("evidence_directory",dir.toString());r.addProperty("checked_at",Instant.now().toString());
                JsonObject checks=new JsonObject();boolean authority=NextAction.strings(policy.getAsJsonObject("grant"),"permissions").contains("EXECUTE_RESEND");checks.add("CURRENT_ACTION_AUTHORITY",check(authority?"PASS":"UNKNOWN",authority?"SYNTHETIC_POLICY_ONLY_NOT_ENTERPRISE_AUTHENTICATION":"PREPARATION_PERMISSION_ONLY_NO_EXECUTION_AUTHORITY"));
                checks.add("EXECUTION_POLICY",check(route.action().equals("CHECK_RESEND_SAFETY")?"PASS":"BLOCKED",route.reason()));checks.add("EXTERNAL_CONDITIONAL_EXECUTION",check("UNKNOWN","READ_ONLY_ADAPTER_HAS_NO_CONDITIONAL_EXECUTION"));checks.add("EXTERNAL_IDEMPOTENCY",check("UNKNOWN","READ_ONLY_ADAPTER_HAS_NO_EXTERNAL_IDEMPOTENCY"));
                checks.add("DUPLICATE_AND_CONFLICT_CHECK",check("PASS","LOCAL_SINGLE_STORE_RESERVATION_ONLY"));JsonObject control=SafetyLedger.scope(state,t);boolean stopped=NextAction.bool(control,"stopped"),handed=!control.get("handover").isJsonNull() && VocIntake.string(control.getAsJsonObject("handover"),"status").equals("ACCEPTED");checks.add("STOP_AND_HANDOVER_CHECK",check(stopped || handed?"BLOCKED":"PASS",stopped?"SCOPED_AUTOMATION_STOPPED":handed?"SCOPED_ACTION_ACCEPTED_BY_HUMAN":"NO_LOCAL_STOP_OR_ACCEPTED_HANDOVER"));checks.add("PRE_SEND_RECORD",check("PASS","LOCAL_INTENT_PERSISTED_WITH_EVIDENCE_SNAPSHOT_NO_SEND"));checks.add("FRESH_STATE_AT_EXECUTION",check("UNKNOWN","READ_SNAPSHOT_IS_NOT_AN_ATOMIC_SEND_PRECONDITION"));
                r.add("checks",checks);r.addProperty("status","HELD");r.addProperty("external_action_permission","NONE");r.addProperty("transmission_status","NOT_SENT");r.addProperty("customer_response_status","NOT_SENT");r.addProperty("resolved",false);SafetyLedger.append(state,path,actionId==null?"PREPARED":"RECHECKED",r);manifest.addProperty("intent_record_status","RECORDED");manifest.add("action_id",r.get("action_id").deepCopy());return r;
            });
            HumanReview.save(dir,"result.json",result);manifest.addProperty("state",manifest.has("historical_reference_not_current_clearance")?"EXISTING_INTENT_REFERENCE_ONLY":"HELD_RECORDED");manifest.add("action_id",result.get("action_id").deepCopy());manifest.addProperty("http_results",rows.size());HumanReview.save(dir,"manifest.json",manifest);return dir;
        } catch(Exception failure) {manifest.addProperty("state",manifest.has("intent_record_status")?"RESULT_OUTPUT_FAILED_INTENT_RECORDED":"BLOCKED_CHECK_RECORD");manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());manifest.addProperty("http_results",rows.size());try {HumanReview.save(dir,"manifest.json",manifest);} catch(Exception recording) {failure.addSuppressed(recording);}throw new IllegalArgumentException("실행 전 안전 검사 보류. 전송 없음·자동 재시도 없음. 기록: "+dir,failure);}
    }
}
