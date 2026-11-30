import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** 별도 JVM을 강제 종료하고 새 JVM의 제품 CLI로 복구한다. AI는 호출하지 않는다. */
public final class RecoveryTest {
    static final Path ROOT=WorkflowTest.ROOT;
    static Path evidence;
    record Case(Path dir,Path work,String workId,Path policy,Path origins,Path store,Path runs,Path backend,String actionId) {
        ExecutionSafety.Inputs inputs() {return new ExecutionSafety.Inputs(work,workId,policy,origins,store,runs,"ORDER_READ_AGENT");}
    }
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static void save(Path p,JsonObject v) throws Exception {WorkLifecycle.persist(p,v);}
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static Case fixture(String name) throws Exception {
        Path dir=Files.createDirectory(evidence.resolve(name)),classification=Files.createDirectory(dir.resolve("classification"));
        for(String file:List.of("manifest.json","input.json","response.json")) Files.copy(ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-1").resolve(file),classification.resolve(file));
        Path work=WorkLedger.assign(classification,dir.resolve("work"));String workId=WorkflowTest.id(work);WorkLifecycle.start(work,workId,"recovery-fixture",WorkflowTest.policy());
        JsonObject obs=WorkflowTest.observations(),data=new JsonObject();data.addProperty("query_run_id","replayed-query");data.addProperty("query_session_id","replayed-query");data.add("observations",obs);WorkLifecycle.change(work,workId,"recovery-fixture","OBSERVATIONS_RECORDED",data);
        data=new JsonObject();data.addProperty("session_id","replayed-decision");data.add("proposal",WorkflowTest.proposal(workId,obs,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps()));WorkLifecycle.change(work,workId,"recovery-fixture","NEXT_ACTION_RECORDED",data);
        Path policy=dir.resolve("policy.json"),origins=dir.resolve("origins.json"),store=dir.resolve("actions"),runs=dir.resolve("runs"),backend=dir.resolve("backend");JsonObject grants=ExecutionSafetyTest.policy();grants.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions").add("EXECUTE_RESEND");save(policy,grants);Files.copy(ROOT.resolve("data/connection-check/intake-only/origins.json"),origins);
        Path prepared=ExecutionSafety.run(new ExecutionSafety.Inputs(work,workId,policy,origins,store,runs,"ORDER_READ_AGENT"),null);String actionId=VocIntake.string(read(prepared.resolve("result.json")),"action_id");SyntheticOrderService.initialize(backend,origins);
        JsonObject c=new JsonObject();for(var item:Map.of("dir",dir,"work",work,"policy",policy,"origins",origins,"store",store,"runs",runs,"backend",backend).entrySet()) c.addProperty(item.getKey(),item.getValue().toString());
        c.addProperty("work_id",workId);c.addProperty("action_id",actionId);save(dir.resolve("case.json"),c);
        return load(dir);
    }
    static Case load(Path dir) throws Exception {
        JsonObject c=read(dir.resolve("case.json"));return new Case(dir,Path.of(VocIntake.string(c,"work")),VocIntake.string(c,"work_id"),Path.of(VocIntake.string(c,"policy")),Path.of(VocIntake.string(c,"origins")),Path.of(VocIntake.string(c,"store")),Path.of(VocIntake.string(c,"runs")),Path.of(VocIntake.string(c,"backend")),VocIntake.string(c,"action_id"));
    }
    static Process spawn(Case c,String mode,String checkpoint,String actor) throws Exception {
        List<String> cmd=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),"--add-modules","jdk.httpserver","-Dvoc.root="+ROOT,"-cp",System.getProperty("java.class.path"),"RecoveryTest","worker",c.dir().toString(),mode,checkpoint,actor));
        return new ProcessBuilder(cmd).redirectOutput(c.dir().resolve(mode+"-"+checkpoint+".stdout").toFile()).redirectError(c.dir().resolve(mode+"-"+checkpoint+".stderr").toFile()).start();
    }
    static void pause(Case c,String phase) throws Exception {
        JsonObject marker=new JsonObject();marker.addProperty("pid",ProcessHandle.current().pid());marker.addProperty("checkpoint",phase);marker.addProperty("at",Instant.now().toString());
        save(c.dir().resolve("ready.json"),marker);new CountDownLatch(1).await();
    }
    static void killAt(Case c,String checkpoint) throws Exception {
        Process p=spawn(c,"crash",checkpoint,"ORDER_READ_AGENT");
        try {
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(30);while(!Files.exists(c.dir().resolve("ready.json")) && p.isAlive() && System.nanoTime()<deadline) Thread.sleep(25);
            ok(Files.exists(c.dir().resolve("ready.json")),"중단 지점 도착 실패: "+c.dir());JsonObject marker=read(c.dir().resolve("ready.json"));ok(VocIntake.string(marker,"checkpoint").equals(checkpoint) && marker.get("pid").getAsLong()==p.pid(),"실제 자식 JVM 경계 신호 검증");
            p.destroyForcibly();ok(p.waitFor(10,TimeUnit.SECONDS) && !p.isAlive() && p.exitValue()!=0,"강제 종료가 실제로 완료되어야 함");marker.addProperty("exit_code",p.exitValue());marker.addProperty("forced",true);save(c.dir().resolve("kill.json"),marker);
            Files.copy(c.store().resolve("state.json"),c.dir().resolve("journal-at-crash.json"));Files.copy(c.backend().resolve("service.json"),c.dir().resolve("backend-at-crash.json"));
        } finally {if(p.isAlive()) {p.destroyForcibly();p.waitFor(10,TimeUnit.SECONDS);}}
    }
    static JsonObject restart(Case c,String mode,String actor,boolean expected) throws Exception {
        Process p=spawn(c,mode,"restart-"+UUID.randomUUID(),actor);
        try {ok(p.waitFor(30,TimeUnit.SECONDS),"복구 JVM 제한 시간 초과");String text=Files.readString(c.dir().resolve("child-last-output.json"));JsonObject output=VocIntake.parseObject(text);output.addProperty("pid",p.pid());output.addProperty("mode",mode);save(c.dir().resolve("restart-"+UUID.randomUUID()+".json"),output);ok((p.exitValue()==0)==expected,"복구 종료 상태 불일치: "+output);return output;}
        finally {if(p.isAlive()) {p.destroyForcibly();p.waitFor(10,TimeUnit.SECONDS);}}
    }
    static void worker(Case c,String mode,String checkpoint,String actor) throws Exception {
        if(mode.equals("crash")) {
            OrderResend.Wire wire=(api,method,request)-> {var response=api.call(method,request);Path log=c.dir().resolve("completed-http.json");JsonObject events=Files.exists(log)?read(log):new JsonObject();if(!events.has("events")) events.add("events",new JsonArray());JsonObject e=new JsonObject();e.addProperty("method",method);e.addProperty("code",response.code());e.add("response",response.body().deepCopy());events.getAsJsonArray("events").add(e);save(log,events);if(checkpoint.equals("AFTER_POST") && method.equals("POST")) pause(c,checkpoint);if(checkpoint.equals("AFTER_UNKNOWN") && events.getAsJsonArray("events").asList().stream().anyMatch(v->VocIntake.string(v.getAsJsonObject(),"method").equals("POST"))) throw new java.net.http.HttpTimeoutException("합성 응답 유실 주입");return response;};
            Path run=OrderResend.run(c.inputs(),c.backend(),c.actionId(),new OrderResend.Hooks(()->{if(checkpoint.equals("BEFORE_BOUNDARY")) pause(c,checkpoint);},wire,()->{if(checkpoint.equals("AFTER_VERIFICATION")) pause(c,checkpoint);if(checkpoint.equals("AFTER_RECORD_FAILURE")) throw new java.io.IOException("합성 결과 기록 장애 주입");},()->{if(checkpoint.equals("BEFORE_POST")) pause(c,checkpoint);},()->{Files.copy(c.store().resolve("state.json"),c.dir().resolve("intent-backup.json"));if(checkpoint.equals("INTENT_ONLY")) pause(c,checkpoint);}));
            if(Set.of("AFTER_RESULT","AFTER_UNKNOWN","AFTER_RECORD_FAILURE").contains(checkpoint)) {JsonObject value=new JsonObject();value.addProperty("result_directory",run.toString());save(c.dir().resolve("completed-run.json"),value);pause(c,checkpoint);}return;
        }
        List<String> args=new ArrayList<>(List.of(mode,"--policy",c.policy().toString(),"--store-dir",c.store().toString(),"--action-id",c.actionId(),"--actor",actor));
        if(!mode.equals("show")) args.addAll(List.of("--backend-dir",c.backend().toString(),"--runs-dir",c.runs().toString()));
        if(mode.equals("run")) args.addAll(List.of("--work-record",c.work().toString(),"--work-id",c.workId()));
        var bytes=new java.io.ByteArrayOutputStream();var errors=new java.io.ByteArrayOutputStream();int exit;try(var out=new java.io.PrintStream(bytes);var err=new java.io.PrintStream(errors)) {exit=OrderResend.cli(args.toArray(String[]::new),out,err);}
        JsonObject output=new JsonObject();output.addProperty("exit_code",exit);output.addProperty("stdout",bytes.toString(java.nio.charset.StandardCharsets.UTF_8));output.addProperty("stderr",errors.toString(java.nio.charset.StandardCharsets.UTF_8));save(c.dir().resolve("child-last-output.json"),output);System.exit(exit);
    }
    static void readOnly(JsonObject output,String expected) throws Exception {
        JsonObject cli=VocIntake.parseObject(VocIntake.string(output,"stdout"));Path dir=Path.of(VocIntake.string(cli,"result_directory"));JsonObject r=read(dir.resolve("result.json"));ok(VocIntake.string(r,"outcome").equals(expected),"복구 결과: "+r);
        ok(read(dir.resolve("api-audit.json")).getAsJsonArray("events").size()==1,"한 번의 읽기 전용 HTTP 확인만 허용");for(JsonElement e:read(dir.resolve("api-audit.json")).getAsJsonArray("events")) ok(VocIntake.string(e.getAsJsonObject(),"method").equals("GET"),"복구 중 POST 금지");
        ok(!NextAction.bool(r,"resolved") && VocIntake.string(r,"customer_response_status").equals("NOT_SENT"),"접수 복구와 해결/고객 발송 구분");
    }
    static void crashCase(String phase,boolean accepted) throws Exception {
        Case c=fixture(phase);String work=Files.readString(c.work()),origins=Files.readString(c.origins());killAt(c,phase);
        ok(read(c.backend().resolve("service.json")).getAsJsonArray("receipts").size()==(accepted?1:0),"중단 시점의 실제 접수 수");
        if(Set.of("AFTER_UNKNOWN","AFTER_RECORD_FAILURE").contains(phase)) {Path failedRun=Path.of(VocIntake.string(read(c.dir().resolve("completed-run.json")),"result_directory"));ok(VocIntake.string(read(failedRun.resolve("result.json")),"outcome").equals(phase.equals("AFTER_UNKNOWN")?"RESULT_UNKNOWN":"ACCEPTED_VERIFIED"),"불명과 확인된 실제 결과 구분");if(phase.equals("AFTER_RECORD_FAILURE")) ok(VocIntake.string(read(failedRun.resolve("manifest.json")),"record_status").equals("FAILED_RESULT_KNOWN"),"결과 기록 실패 상태 보존");}
        String external=Files.readString(c.backend().resolve("service.json"));readOnly(restart(c,"verify","ORDER_READ_AGENT",true),accepted?"ACCEPTED_VERIFIED":"NOT_CONFIRMED_NO_RESEND");
        ok(Files.readString(c.backend().resolve("service.json")).equals(external) && Files.readString(c.work()).equals(work) && Files.readString(c.origins()).equals(origins),"복구는 원본·업무·접수증을 바꾸면 안 됨");
        readOnly(restart(c,"run","ORDER_READ_AGENT",true),accepted?"ACCEPTED_VERIFIED":"NOT_CONFIRMED_NO_RESEND");System.out.println("PASS recovery.kill-restart-"+phase.toLowerCase(Locale.ROOT));
    }
    static void intentPrefix() throws Exception {
        Case c=fixture("intent-prefix");OrderResend.run(c.inputs(),c.backend(),c.actionId());JsonObject state=read(c.store().resolve("state.json"));JsonArray prefix=new JsonArray();prefix.add(state.getAsJsonArray("events").get(0).deepCopy());prefix.add(state.getAsJsonArray("events").get(1).deepCopy());state.add("events",prefix);state.addProperty("revision",2);save(c.store().resolve("state.json"),state);
        readOnly(restart(c,"verify","ORDER_READ_AGENT",true),"ACCEPTED_VERIFIED");ok(read(c.backend().resolve("service.json")).getAsJsonArray("receipts").size()==1,"기존 접수 유지");System.out.println("PASS recovery.intent-prefix-read-only-reconciliation");
    }
    static void permissions(Case c,String... remove) throws Exception {
        JsonObject policy=read(c.policy());JsonArray permissions=policy.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions");for(String permission:remove) permissions.remove(new JsonPrimitive(permission));save(c.policy(),policy);
    }
    static void beforeBoundary(String control) throws Exception {
        Case c=fixture("before-"+control);killAt(c,"BEFORE_BOUNDARY");String external=Files.readString(c.backend().resolve("service.json"));
        if(control.equals("stop")) ExecutionSafety.control(c.store(),c.policy(),OrderResendTest.target(),"ORDER_READ_AGENT","STOPPED",null,null,"재기동 전 중지");
        if(control.equals("revoke")) permissions(c,"EXECUTE_RESEND");
        if(control.equals("handover")) {ExecutionSafety.control(c.store(),c.policy(),OrderResendTest.target(),"ORDER_READ_AGENT","HANDOVER_REQUESTED","recover-human","HUMAN-TEST-001","복구 중 인계");ExecutionSafety.control(c.store(),c.policy(),OrderResendTest.target(),"HUMAN-TEST-001","HANDOVER_ACCEPTED","recover-human","HUMAN-TEST-001","지정 범위 인수");}
        JsonObject shown=VocIntake.parseObject(VocIntake.string(restart(c,"show","ORDER_READ_AGENT",true),"stdout"));ok(shown.get("dispatch").isJsonNull(),"새 송신 없이 마지막 준비 상태 조회");
        restart(c,"run","ORDER_READ_AGENT",false);ok(Files.readString(c.backend().resolve("service.json")).equals(external),"재기동이 중지/권한회수/사람인수를 우회하면 안 됨");System.out.println("PASS recovery.restart-before-send-respects-"+control);
    }
    static void afterStop(boolean revokeRead) throws Exception {
        Case c=fixture(revokeRead?"after-read-revoke":"after-send-stop");killAt(c,"AFTER_POST");ExecutionSafety.control(c.store(),c.policy(),OrderResendTest.target(),"ORDER_READ_AGENT","STOPPED",null,null,"접수 이후 중지");permissions(c,revokeRead?"READ_SAFETY":"EXECUTE_RESEND");String external=Files.readString(c.backend().resolve("service.json"));
        if(revokeRead) {String journal=Files.readString(c.store().resolve("state.json"));restart(c,"verify","ORDER_READ_AGENT",false);ok(Files.readString(c.store().resolve("state.json")).equals(journal),"조회 권한 회수 시 반영 금지");readOnly(restart(c,"verify","HUMAN-TEST-001",true),"ACCEPTED_VERIFIED");}
        else readOnly(restart(c,"run","ORDER_READ_AGENT",true),"ACCEPTED_VERIFIED");
        ok(Files.readString(c.backend().resolve("service.json")).equals(external),"결과 확인이 실제 접수를 취소/반복하지 않음");System.out.println("PASS recovery."+(revokeRead?"read-revocation-with-authorized-verifier":"stopped-and-execute-revoked-reconciliation"));
    }
    static void backup(boolean retainIntent) throws Exception {
        Case c=fixture(retainIntent?"backup-intent":"backup-prepared");Files.copy(c.store().resolve("state.json"),c.dir().resolve("prepared-backup.json"));killAt(c,"AFTER_POST");String external=Files.readString(c.backend().resolve("service.json"));
        Files.copy(c.dir().resolve(retainIntent?"intent-backup.json":"prepared-backup.json"),c.store().resolve("state.json"),StandardCopyOption.REPLACE_EXISTING);
        if(retainIntent) {readOnly(restart(c,"verify","ORDER_READ_AGENT",true),"ACCEPTED_VERIFIED");JsonObject restored=read(c.store().resolve("state.json"));ok(restored.getAsJsonArray("events").asList().stream().noneMatch(e->VocIntake.string(e.getAsJsonObject(),"type").equals("SEND_ATTEMPT_STARTED")),"백업에서 잃은 송신 시도 이력을 만들어내지 않음");}
        else {restart(c,"verify","ORDER_READ_AGENT",false);restart(c,"run","ORDER_READ_AGENT",false);ok(ResendLedger.view(read(c.store().resolve("state.json")),c.actionId())==null,"오래된 백업으로 성공 기록을 지어내지 않음. 수동 대조 필요");}
        ok(Files.readString(c.backend().resolve("service.json")).equals(external),"백업 복원이 외부 주문 재실행으로 이어지면 안 됨");System.out.println("PASS recovery."+(retainIntent?"backup-intent-reconciles-without-invented-attempt":"backup-too-old-held-without-resend"));
    }
    static void otherInquiryAfterCrash() throws Exception {
        Case first=fixture("original-process"), second=fixture("peer-process");
        killAt(first,"AFTER_POST");
        JsonObject binding=read(second.dir().resolve("case.json"));
        binding.addProperty("backend",first.backend().toString());
        save(second.dir().resolve("case.json"),binding);
        // 새 JVM에는 두 번째 문의의 준비 기록만 있다. 원래 프로세스는 접수 직후 강제 종료됐다.
        JsonObject output=restart(second,"run","ORDER_READ_AGENT",true);
        var cli=VocIntake.parseObject(VocIntake.string(output,"stdout"));
        Path path=Path.of(VocIntake.string(cli,"result_directory"));
        JsonObject peer=read(path.resolve("result.json"));
        JsonObject original=ResendLedger.view(read(first.store().resolve("state.json")),first.actionId());
        ok(peer.get("shared_attempt_id").equals(original.get("attempt_id"))
            && peer.get("work_id").getAsString().equals(second.workId())
            && !peer.get("work_id").equals(original.get("work_id")), "다른 문의의 독립 업무와 원래 송신 연결");
        ok(VocIntake.string(peer,"outcome").equals("ACCEPTED_VERIFIED"),"재시작된 다른 문의에서 실제 접수 확인");
        JsonArray events=read(path.resolve("api-audit.json")).getAsJsonArray("events");
        ok(events.size()==2 && events.asList().stream().allMatch(e->VocIntake.string(e.getAsJsonObject(),"method").equals("GET")),
            "새 프로세스도 기존 접수 재송신 금지");
        readOnly(restart(second,"run","ORDER_READ_AGENT",true),"ACCEPTED_VERIFIED");
        System.out.println("PASS recovery.other-inquiry-after-killed-sender-read-only");
    }
    static void damage(String type) throws Exception {
        Case c=fixture("damage-"+type);killAt(c,"AFTER_POST");Path journal=c.store().resolve("state.json");
        if(type.equals("truncated")) Files.writeString(journal,"{\"schema_version\":1,");
        if(type.equals("missing")) Files.move(journal,c.dir().resolve("removed-test-journal.json"));
        if(type.equals("instance")) {JsonObject s=read(c.backend().resolve("service.json"));s.addProperty("instance_id","SIM-"+UUID.randomUUID());save(c.backend().resolve("service.json"),s);}
        String external=Files.readString(c.backend().resolve("service.json")),before=Files.exists(journal)?Files.readString(journal):null;restart(c,"verify","ORDER_READ_AGENT",false);restart(c,"run","ORDER_READ_AGENT",false);
        ok(Files.readString(c.backend().resolve("service.json")).equals(external),"손상/정체성 불명 상태에서 외부 조치 금지");ok(before==null?!Files.exists(journal):Files.readString(journal).equals(before),"손상 장부를 새 빈 장부로 덮어쓰지 않음");System.out.println("PASS recovery.fail-closed-"+type);
    }
    static void archive() throws Exception {
        try(var cases=Files.list(evidence)) {for(Path dir:cases.filter(Files::isDirectory).toList()) {if(!Files.exists(dir.resolve("case.json"))) continue;Case c=load(dir);Path snapshot=Files.createDirectory(dir.resolve("final-snapshot"));for(var entry:Map.of("work.json",c.work(),"policy.json",c.policy(),"origins.json",c.origins(),"backend.json",c.backend().resolve("service.json"),"journal.json",c.store().resolve("state.json")).entrySet()) if(Files.exists(entry.getValue())) Files.copy(entry.getValue(),snapshot.resolve(entry.getKey()));}}
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("worker")) {worker(load(Path.of(args[1])),args[2],args[3],args[4]);return;}
        String configured=System.getenv("VOC_RECOVERY_EVIDENCE");evidence=configured==null?WorkflowTest.scratch():Files.createDirectory(Path.of(configured));
        System.out.println("EVIDENCE "+evidence);
        if(args.length>0 && args[0].equals("intent-crash")) {crashCase("INTENT_ONLY",false);return;}
        if(args.length>0 && args[0].equals("intent-only")) {intentPrefix();return;}
        crashCase("INTENT_ONLY",false);crashCase("BEFORE_POST",false);crashCase("AFTER_POST",true);crashCase("AFTER_VERIFICATION",true);crashCase("AFTER_RESULT",true);crashCase("AFTER_UNKNOWN",true);crashCase("AFTER_RECORD_FAILURE",true);intentPrefix();
        beforeBoundary("stop");beforeBoundary("revoke");beforeBoundary("handover");afterStop(false);afterStop(true);backup(true);backup(false);otherInquiryAfterCrash();damage("truncated");damage("missing");damage("instance");archive();
    }
}
