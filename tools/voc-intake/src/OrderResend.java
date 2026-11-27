import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** 현재 안전 조건을 송신 경계에서 확인하고 POST 뒤 독립 GET으로 결과를 대조한다. */
public final class OrderResend {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법: bash tools/voc-intake/resend.sh <init|run|verify|show> [명령별 옵션]");out.println("init: --backend-dir 새합성원본폴더 --origins 합성초기원본.json (기존 폴더 초기화/덮어쓰기 금지)");out.println("run: --work-record 업무.json --work-id WORK-ID --policy 합성송신정책.json --store-dir 기존준비장부 --backend-dir 합성원본폴더 --action-id ACT-ID --actor 합성계정 [--runs-dir 폴더]");out.println("verify: --policy 정책.json --store-dir 장부 --backend-dir 합성원본폴더 --action-id ACT-ID --actor 합성계정 [--runs-dir 폴더]. GET으로만 재확인.");out.println("show: --policy 정책.json --store-dir 장부 --action-id ACT-ID --actor 합성계정. AI/HTTP 없이 이력 조회.");out.println("합성 루프백 서비스의 같은 원본 주문 접수만 지원합니다. 신규 주문·결제·환불·취소·고객 발송은 없습니다. 송신 불명 작업은 재전송하지 않습니다. 실제 직원 인증/운영 서비스 연결이 아닙니다.");return 0;}
        try {
            VocIntake.require(args.length>0,"재전송 명령 필요");String mode=args[0];VocIntake.require(Set.of("init","run","verify","show").contains(mode),"지원하지 않는 재전송 명령");Set<String> allowed=new HashSet<>();
            if(mode.equals("init")) allowed.addAll(Set.of("--backend-dir","--origins"));else {allowed.addAll(Set.of("--policy","--store-dir","--action-id","--actor"));if(!mode.equals("show")) allowed.addAll(Set.of("--backend-dir","--runs-dir"));if(mode.equals("run")) allowed.addAll(Set.of("--work-record","--work-id"));}
            Map<String,String> options=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(allowed.contains(args[i]) && i+1<args.length && !options.containsKey(args[i]),"옵션 허용 범위·누락·중복 오류: "+args[i]);options.put(args[i],args[i+1]);}for(String name:allowed) if(!name.equals("--runs-dir")) VocIntake.require(options.containsKey(name),"필수 옵션: "+name);
            JsonObject output=new JsonObject();output.addProperty("operation",mode);output.addProperty("scope","SYNTHETIC_LOOPBACK_ONLY");output.addProperty("customer_response_status","NOT_SENT");output.addProperty("resolved",false);output.addProperty("output_is_execution_authorization",false);
            if(mode.equals("init")) {Path backend=Path.of(options.get("--backend-dir"));SyntheticOrderService.initialize(backend,Path.of(options.get("--origins")));output.addProperty("state","SYNTHETIC_BACKEND_CREATED");output.addProperty("backend_directory",backend.toAbsolutePath().toString());}
            else {String id=options.get("--action-id"),actor=options.get("--actor");VocIntake.require(id.matches("ACT-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"실행 번호 형식 오류");Path policy=Path.of(options.get("--policy")),store=Path.of(options.get("--store-dir"));
                if(mode.equals("show")) {JsonObject view=SafetyLedger.locked(store,(state,file)-> {JsonObject prepared=null;for(JsonElement e:state.getAsJsonArray("events")) {JsonObject event=e.getAsJsonObject();if(VocIntake.string(event,"type").equals("PREPARED") && VocIntake.string(event.getAsJsonObject("data"),"action_id").equals(id)) prepared=event.getAsJsonObject("data");}VocIntake.require(prepared!=null,"연결된 실행 의도 없음");ExecutionSafety.rights(policy,prepared.getAsJsonObject("target"),actor,"READ_SAFETY");JsonObject v=new JsonObject();v.add("prepared",prepared.deepCopy());v.add("dispatch",ResendLedger.view(state,id));v.add("current_control",SafetyLedger.scope(state,prepared.getAsJsonObject("target")));return v;});for(String name:view.keySet()) output.add(name,view.get(name).deepCopy());output.addProperty("history_is_not_current_verification",true);}
                else {Path backend=Path.of(options.get("--backend-dir")),runs=Path.of(options.getOrDefault("--runs-dir",Path.of(System.getProperty("voc.tool.home",store.toAbsolutePath().getParent().toString())).resolve("resend-runs").toString()));Path run;
                    if(mode.equals("verify")) run=verify(policy,store,backend,runs,actor,id);else run=run(new ExecutionSafety.Inputs(Path.of(options.get("--work-record")),options.get("--work-id"),policy,backend.resolve("service.json"),store,runs,actor),backend,id);
                    output.addProperty("result_directory",run.toString());output.add("manifest",Investigator.read(run.resolve("manifest.json")));output.add("outcome",Investigator.read(run.resolve("result.json")).get("outcome").deepCopy());output.addProperty("action_id",id);
                }
            }
            out.println(VocIntake.JSON.toJson(output));return 0;
        } catch(Exception failure) {err.println("합성 주문 처리 보류: "+failure.getMessage());if(failure.getCause()!=null) err.println("원인: "+failure.getCause().getMessage());return 1;}
    }
    @FunctionalInterface interface Step {void run() throws Exception;}
    @FunctionalInterface interface Wire {SyntheticOrderService.Reply call(SyntheticOrderService api,String method,JsonObject request) throws Exception;}
    record Hooks(Step beforeBoundary,Wire wire,Step afterVerification,Step afterIntent,Step afterIntentRecorded) {
        Hooks(Step beforeBoundary,Wire wire,Step afterVerification,Step afterIntent) {this(beforeBoundary,wire,afterVerification,afterIntent,()->{});}
        Hooks(Step beforeBoundary,Wire wire,Step afterVerification) {this(beforeBoundary,wire,afterVerification,()->{},()->{});}
    }

    static void observed(JsonObject entry,JsonObject snapshot) {
        String value=outcome(snapshot,entry.getAsJsonObject("target"),VocIntake.string(entry,"backend_instance"),VocIntake.string(entry,"original_order_digest"));entry.addProperty("phase","OBSERVED");entry.addProperty("outcome",value);entry.add("verification",snapshot.deepCopy());entry.addProperty("recorded_at",Instant.now().toString());
        String next=value.equals("ACCEPTED_VERIFIED")?(snapshot.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").contains(entry.getAsJsonObject("target").get("order_id"))?"VERIFY_RESOLUTION":"INVESTIGATE_VISIBILITY"):"REASSESS_CURRENT_ORIGINS_NO_RESEND";entry.addProperty("next_action",next);
    }
    static Path verify(Path policy,Path store,Path backend,Path runs,String actor,String actionId) throws Exception {
        VocIntake.require(actionId!=null && actionId.matches("ACT-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"실행 번호 형식 오류");JsonObject entry=SafetyLedger.locked(store,(state,file)-> {JsonObject e=ResendLedger.view(state,actionId);VocIntake.require(e!=null,"재확인할 송신 의도 기록 필요");ExecutionSafety.rights(policy,e.getAsJsonObject("target"),actor,"READ_SAFETY");return e;});
        Files.createDirectories(runs);Path dir=Files.createDirectory(runs.toAbsolutePath().resolve("resend-verify-"+UUID.randomUUID()));JsonObject manifest=new JsonObject();manifest.addProperty("state","READ_ONLY_VERIFICATION");manifest.addProperty("action_id",actionId);manifest.addProperty("verified_by",actor);manifest.addProperty("ai_called",false);manifest.addProperty("automatic_retry",false);manifest.addProperty("new_post_requests",0);save(dir,"manifest.json",manifest);
        try(SyntheticOrderService api=new SyntheticOrderService(backend,entry.getAsJsonObject("target"))) {
            try {ExecutionSafety.rights(policy,entry.getAsJsonObject("target"),actor,"READ_SAFETY");JsonObject snapshot=validateSnapshot(api.call("GET",null),entry.getAsJsonObject("target"),VocIntake.string(entry,"backend_instance"));ExecutionSafety.rights(policy,entry.getAsJsonObject("target"),actor,"READ_SAFETY");save(dir,"verification.json",snapshot);observed(entry,snapshot);
                SafetyLedger.locked(store,(state,file)-> {ExecutionSafety.rights(policy,entry.getAsJsonObject("target"),actor,"READ_SAFETY");ResendLedger.append(state,file,"SEND_RESULT_OBSERVED",entry);return null;});save(dir,"result.json",entry);manifest.addProperty("state","READ_ONLY_RESULT_RECORDED");manifest.add("outcome",entry.get("outcome").deepCopy());save(dir,"manifest.json",manifest);return dir;
            } finally {save(dir,"api-audit.json",api.auditSnapshot());}
        }
    }
    static JsonObject policy(ExecutionSafety.Inputs in,JsonObject target) throws Exception {
        JsonObject p=ExecutionSafety.rights(in.policy(),target,in.actor(),"PREPARE_RESEND");ExecutionSafety.validateGrant(p,target,in.actor(),"EXECUTE_RESEND");return p;
    }
    static JsonObject validateSnapshot(SyntheticOrderService.Reply reply,JsonObject target,String instance) {
        VocIntake.require(reply.code()==200,"외부 상태 조회 실패");JsonObject r=reply.body();VocIntake.fields(r,"result_id","source","observed_at","contract","status","instance_id","version","origins","receipt");
        VocIntake.require(VocIntake.string(r,"source").equals("SYNTHETIC_ORDER_SERVICE") && VocIntake.string(r,"contract").equals(SyntheticOrderService.CONTRACT) && VocIntake.string(r,"status").equals("SNAPSHOT"),"등록된 합성 외부 조회 계약 불일치");VocIntake.string(r,"result_id");Instant.parse(VocIntake.string(r,"observed_at"));
        VocIntake.require(VocIntake.string(r,"version").matches("[0-9a-f]{64}") && (instance==null || VocIntake.string(r,"instance_id").equals(instance)),"외부 인스턴스·버전 불일치");
        NextAction.route(target,SyntheticOrderService.observations(r.getAsJsonObject("origins"),target,VocIntake.string(r,"version")));return r;
    }
    static String outcome(JsonObject snapshot,JsonObject target,String instance,String orderDigest) {
        validateSnapshot(new SyntheticOrderService.Reply(200,snapshot),target,instance);JsonElement proof=snapshot.get("receipt");if(proof.isJsonNull()) return "NOT_CONFIRMED_NO_RESEND";
        JsonObject receipt=proof.getAsJsonObject();VocIntake.fields(receipt,"action","order_id","store_id","operation_key","instance_id","original_order_digest","receipt_id","accepted_at");
        for(String k:List.of("action","order_id","store_id")) VocIntake.require(receipt.get(k).equals(target.get(k)),"외부 접수증 대상·조치 불일치");VocIntake.require(VocIntake.string(receipt,"operation_key").equals(ExecutionSafety.key(target)) && VocIntake.string(receipt,"instance_id").equals(instance) && VocIntake.string(receipt,"original_order_digest").equals(orderDigest),"외부 접수증과 기존 송신 의도 불일치");VocIntake.string(receipt,"receipt_id");Instant.parse(VocIntake.string(receipt,"accepted_at"));
        JsonObject origins=snapshot.getAsJsonObject("origins");boolean accepted=origins.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").contains(target.get("order_id"));
        return accepted && ReviewLedger.hash(origins.get("order").toString()).equals(orderDigest)?"ACCEPTED_VERIFIED":"ACCEPTED_THEN_STATE_CHANGED";
    }
    static void save(Path dir,String name,JsonObject data) throws Exception {WorkLifecycle.persist(dir.resolve(name),data);}
    static void active(JsonObject scope) {
        VocIntake.require(!NextAction.bool(scope,"stopped") && (scope.get("handover").isJsonNull() || !VocIntake.string(scope.getAsJsonObject("handover"),"status").equals("ACCEPTED")),"현재 중지/사람 인수 범위의 자동 송신 금지");
    }
    /** 문의별 장부는 분리하고, 같은 가상 원본의 송신 경계만 직렬화한다. */
    static void dispatchOnce(ExecutionSafety.Inputs in, Path backend, JsonObject state, Path file,
            JsonObject entry, Path dir, JsonObject manifest, SyntheticOrderService api,
            JsonObject snapshot, Hooks hooks) throws Exception {
        JsonObject target = entry.getAsJsonObject("target");
        Path boundary = backend.resolve(".send.lock");
        Path reservation = backend.resolve("dispatch.json");
        try (FileChannel channel = FileChannel.open(boundary, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); FileLock lock = WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid() && !Files.isSymbolicLink(reservation), "조치 예약 잠금 필요");
            JsonObject recorded = null;
            for (JsonElement raw : state.getAsJsonArray("events")) {
                JsonObject event = raw.getAsJsonObject();
                if (!VocIntake.string(event,"type").equals("SEND_ATTEMPT_STARTED")) continue;
                JsonObject prior = event.getAsJsonObject("data").getAsJsonObject("entry");
                if (entry.get("operation_key").equals(prior.get("operation_key"))) recorded = prior;
            }
            if (Files.exists(reservation, LinkOption.NOFOLLOW_LINKS)) {
                JsonObject claim = Investigator.read(reservation);
                if (recorded != null) VocIntake.require(recorded.get("attempt_id").equals(claim.get("attempt_id")),
                    "원래 장부와 공유 송신 경계 불일치");
                recorded = claim;
            }
            if (recorded != null) {
                hooks.afterIntent().run();
                policy(in,target);
                active(SafetyLedger.scope(state,target));
                for (String key : List.of("target","operation_key","backend_instance","original_order_digest"))
                    VocIntake.require(entry.get(key).equals(recorded.get(key)), "기존 조치와 원본·의도 충돌");
                entry.add("shared_attempt_id",recorded.get("attempt_id").deepCopy());
                entry.addProperty("phase","SHARED_ATTEMPT");
                entry.addProperty("outcome","SEND_UNCERTAIN");
                entry.addProperty("next_action","VERIFY_EXTERNAL_RESULT");
                ResendLedger.append(state,file,"SHARED_ATTEMPT_LINKED",entry);
                manifest.add("shared_attempt_id",entry.get("shared_attempt_id").deepCopy());
                manifest.addProperty("transmission_status","EXISTING_ATTEMPT_READ_ONLY");
                return;
            }
            VocIntake.require(NextAction.route(target, SyntheticOrderService.observations(
                snapshot.getAsJsonObject("origins"),target,VocIntake.string(snapshot,"version")))
                .action().equals("CHECK_RESEND_SAFETY"), "현재 원본은 재전송 대상이 아닙니다");
            entry.addProperty("phase","ATTEMPT_RECORDED");
            entry.addProperty("outcome","SEND_UNCERTAIN");
            entry.addProperty("next_action","VERIFY_EXTERNAL_RESULT");
            ResendLedger.append(state,file,"SEND_ATTEMPT_STARTED",entry);
            manifest.addProperty("transmission_status","SEND_UNCERTAIN");
            save(dir,"manifest.json",manifest);
            JsonObject request = SyntheticOrderService.request(target,snapshot);
            save(dir,"request.json",request);
            try {
                hooks.afterIntent().run();
                VocIntake.require(ExecutionSafety.preparationScope(policy(in,target)).equals(
                    ExecutionSafety.preparationScope(entry.getAsJsonObject("policy"))), "송신 직전 권한·정책 변경");
                active(SafetyLedger.scope(state,target));
                JsonObject claim = new JsonObject();
                for (String key : List.of("action_id","target","operation_key","backend_instance","original_order_digest","attempt_id"))
                    claim.add(key,entry.get(key).deepCopy());
                WorkLifecycle.persist(reservation,claim);
                var reply = hooks.wire().call(api,"POST",request);
                save(dir,"send-response.json",reply.body());
                manifest.addProperty("send_http_status",reply.code());
            } catch (Exception lost) {
                manifest.addProperty("send_response_status","MISSING_OR_UNKNOWN");
                manifest.addProperty("send_response_error",lost.getClass().getSimpleName());
                save(dir,"manifest.json",manifest);
            }
        }
    }

    static Path run(ExecutionSafety.Inputs in,Path backend,String actionId) throws Exception {return run(in,backend,actionId,new Hooks(()->{},SyntheticOrderService::call,()->{}));}
    static Path run(ExecutionSafety.Inputs in,Path backend,String actionId,Hooks hooks) throws Exception {
        VocIntake.require(actionId!=null && actionId.matches("ACT-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"실행 번호 형식 오류");JsonObject context=ExecutionSafety.context(in),target=context.getAsJsonObject("target");ExecutionSafety.rights(in.policy(),target,in.actor(),"READ_SAFETY");
        JsonObject prepared=SafetyLedger.locked(in.store(),(state,file)-> {JsonObject p=SafetyLedger.preparation(state,context);VocIntake.require(p!=null && VocIntake.string(p,"action_id").equals(actionId),"6번 준비 의도와 연결된 실행 번호 필요");for(String k:List.of("work_id","decision_event_id","work_record")) VocIntake.require(p.get(k).equals(context.get(k)),"다른 업무·판단의 의도 재사용 금지");return p;});
        if(SafetyLedger.locked(in.store(),(state,file)->ResendLedger.view(state,actionId))!=null) return verify(in.policy(),in.store(),backend,in.runs(),in.actor(),actionId);
        JsonObject policy=policy(in,target);
        VocIntake.require(!in.work().toAbsolutePath().getParent().toRealPath().equals(in.store().toRealPath()),"업무와 실행 장부의 잠금 폴더 분리 필요");Files.createDirectories(in.runs());Path dir=Files.createDirectory(in.runs().toAbsolutePath().resolve("resend-"+UUID.randomUUID()));
        JsonObject manifest=new JsonObject();manifest.addProperty("state","PREFLIGHT");manifest.addProperty("action_id",actionId);manifest.addProperty("ai_called",false);manifest.addProperty("automatic_retry",false);manifest.addProperty("customer_response_status","NOT_SENT");manifest.addProperty("transmission_status","NOT_SENT");save(dir,"manifest.json",manifest);save(dir,"context.json",context);
        try(SyntheticOrderService api=new SyntheticOrderService(backend,target)) {
            try {
                JsonObject snapshot=validateSnapshot(hooks.wire().call(api,"GET",null),target,null);save(dir,"before.json",snapshot);String instance=VocIntake.string(snapshot,"instance_id"),orderDigest=ReviewLedger.hash(snapshot.getAsJsonObject("origins").get("order").toString());
                JsonObject original=ReviewLedger.response(prepared.getAsJsonObject("observations"),"get_order").getAsJsonObject("data");VocIntake.require(original.equals(snapshot.getAsJsonObject("origins").get("order")),"준비 뒤 원본 주문 내용 변경. 새 판단 필요");

                hooks.beforeBoundary().run();JsonObject result=SafetyLedger.locked(in.store(),(state,file)-> {
                    Path workLock=in.work().toAbsolutePath().getParent().resolve(".store.lock");VocIntake.require(!Files.isSymbolicLink(workLock),"업무 잠금 링크 금지");
                    try(FileChannel channel=FileChannel.open(workLock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
                        VocIntake.require(lock.isValid() && ExecutionSafety.context(in).equals(context),"송신 직전 업무·인수·판단 변경");VocIntake.require(ExecutionSafety.preparationScope(policy(in,target)).equals(ExecutionSafety.preparationScope(policy)),"송신 직전 관련 권한·정책 변경");active(SafetyLedger.scope(state,target));VocIntake.require(ResendLedger.view(state,actionId)==null,"기존 송신/결과불명 이력 재실행 금지");
                        Path claimFile=backend.resolve("dispatch.json");
                        if (Files.exists(claimFile,LinkOption.NOFOLLOW_LINKS)) {
                            VocIntake.require(Files.isRegularFile(claimFile,LinkOption.NOFOLLOW_LINKS)
                                && !VocIntake.string(Investigator.read(claimFile),"action_id").equals(actionId),
                                "이 문의의 송신 의도가 장부에서 사라졌습니다. 원래 장부 대조 필요");
                        }
                        JsonObject e=new JsonObject();e.addProperty("action_id",actionId);e.addProperty("operation_key",ExecutionSafety.key(target));e.addProperty("backend_instance",instance);e.add("work_id",context.get("work_id").deepCopy());e.add("decision_event_id",context.get("decision_event_id").deepCopy());e.addProperty("actor",in.actor());e.add("target",target.deepCopy());e.add("expected_version",snapshot.get("version").deepCopy());e.addProperty("original_order_digest",orderDigest);e.addProperty("attempt_id","ATTEMPT-"+UUID.randomUUID());e.add("policy",policy(in,target));JsonObject checks=new JsonObject();for(String gap:NextAction.SAFETY_GAPS) checks.add(gap,ExecutionSafety.check("PASS",switch(gap) {case "EXTERNAL_CONDITIONAL_EXECUTION","FRESH_STATE_AT_EXECUTION" -> "SERVER_COMPARE_VERSION_AND_ELIGIBILITY_UNDER_SINGLE_COMMIT_LOCK";case "EXTERNAL_IDEMPOTENCY" -> "SERVER_PERSISTENT_CANONICAL_KEY_AND_PAYLOAD_CHECK";case "PRE_SEND_RECORD" -> "INTENT_AND_ATTEMPT_MUST_BE_PERSISTED_BEFORE_POST";default -> "CURRENT_SCOPED_LOCAL_SYNTHETIC_CHECK";}));e.add("checks",checks);e.addProperty("phase","INTENT");e.addProperty("outcome","NOT_SENT");e.add("verification",JsonNull.INSTANCE);e.addProperty("recorded_at",Instant.now().toString());e.addProperty("resolved",false);e.addProperty("customer_response_status","NOT_SENT");e.addProperty("next_action","WAIT_FOR_EXECUTION");
                        ResendLedger.append(state,file,"SEND_INTENT_RECORDED",e);hooks.afterIntentRecorded().run();
                        dispatchOnce(in, backend, state, file, e, dir, manifest, api, snapshot, hooks);
                        JsonObject after;try {ExecutionSafety.rights(in.policy(),target,in.actor(),"READ_SAFETY");after=validateSnapshot(hooks.wire().call(api,"GET",null),target,instance);ExecutionSafety.rights(in.policy(),target,in.actor(),"READ_SAFETY");save(dir,"verification.json",after);}
                        catch(Exception unknown) {manifest.addProperty("record_status","ATTEMPT_RECORDED_RESULT_UNCONFIRMED");manifest.addProperty("verification_error",unknown.getClass().getSimpleName()+": "+unknown.getMessage());e.addProperty("outcome","RESULT_UNKNOWN");e.addProperty("next_action","READ_STATUS_ONLY_NO_RESEND");return e;}
                        observed(e,after);save(dir,"known-result-before-ledger.json",e);try {hooks.afterVerification().run();ResendLedger.append(state,file,"SEND_RESULT_OBSERVED",e);} catch(Exception recordFailure) {manifest.addProperty("record_status","FAILED_RESULT_KNOWN");manifest.addProperty("record_error",recordFailure.getClass().getSimpleName()+": "+recordFailure.getMessage());}return e;
                    }
                });
                save(dir,"result.json",result);manifest.addProperty("state",!manifest.has("record_status")?"EXTERNAL_RESULT_RECORDED":VocIntake.string(manifest,"record_status").equals("FAILED_RESULT_KNOWN")?"EXTERNAL_RESULT_KNOWN_RECORD_PENDING":"RESULT_UNKNOWN");manifest.add("outcome",result.get("outcome").deepCopy());if(!manifest.has("record_status")) manifest.addProperty("record_status","RECORDED");save(dir,"manifest.json",manifest);return dir;
            } finally {save(dir,"api-audit.json",api.auditSnapshot());}
        } catch(Exception failure) {manifest.addProperty("state","HELD_OR_RESULT_UNKNOWN_CHECK_EVIDENCE");manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());try {save(dir,"manifest.json",manifest);} catch(Exception recording) {failure.addSuppressed(recording);}throw new IllegalArgumentException("재전송 흐름 보류. 자동 재시도하지 않음. 기록: "+dir,failure);}
    }
}
