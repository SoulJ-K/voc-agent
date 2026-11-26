import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** 조회 담당의 인수·현재 원본 조회·다음 행동 제안을 연결한다. 주문 변경 기능은 없다. */
public final class Investigator {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err,VocIntake::callHermes));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,VocIntake.Transport transport) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법: bash tools/voc-intake/investigate.sh --work-record 업무.json --work-id WORK-ID --policy 시험정책.json --origins 합성원본.json [--runs-dir 폴더] [--timeout-seconds 180]");out.println("조회 담당 인수·조사·다음 행동 제안만 기록합니다. 주문 조치·고객 발송은 하지 않습니다.");return 0;}
        try {
            Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {VocIntake.require(Set.of("--work-record","--work-id","--policy","--origins","--runs-dir","--timeout-seconds").contains(args[i]),"알 수 없는 옵션: "+args[i]);VocIntake.require(i+1<args.length && !options.containsKey(args[i]),"옵션 누락 또는 중복");options.put(args[i],args[i+1]);}
            for(String key:List.of("--work-record","--work-id","--policy","--origins")) VocIntake.require(options.containsKey(key),"필수 옵션: "+key);
            String tool=System.getProperty("voc.tool.home"),profile=System.getenv("HERMES_HOME");VocIntake.require(tool!=null && profile!=null && Files.isDirectory(Path.of(profile)),"실행 스크립트와 활성 프로필 경로 필요");Path home=Path.of(tool);
            Path result=run(Path.of(options.get("--work-record")),options.get("--work-id"),Path.of(options.get("--policy")),Path.of(options.get("--origins")),Path.of(options.getOrDefault("--runs-dir",home.resolve("investigation-runs").toString())),home,transport,Duration.ofSeconds(Long.parseLong(options.getOrDefault("--timeout-seconds","180"))));
            JsonObject manifest=read(result.resolve("manifest.json"));out.println("조회 담당 인수·조사·다음 행동 기록 완료. 외부 주문 조치·고객 발송은 하지 않았습니다.");out.println("NEXT_ACTION="+VocIntake.string(manifest,"next_action"));out.println("RESULT_DIR="+result);return 0;
        } catch(Exception failure) {err.println("조사·판단 실패: "+failure.getMessage());if(failure.getCause()!=null) err.println("원인: "+failure.getCause().getMessage());return 1;}
    }
    static JsonObject read(Path file) throws Exception {VocIntake.require(!Files.isSymbolicLink(file),"외부 링크 파일 금지");return VocIntake.parseObject(VocIntake.readSmall(file,131072));}
    static Path run(Path workFile,String workId,Path policyFile,Path origins,Path output,Path tool,VocIntake.Transport transport,Duration timeout) throws Exception {
        return runResumed(workFile,workId,policyFile,origins,output,tool,transport,timeout,null,()->{});
    }
    static Path runResumed(Path workFile,String workId,Path policyFile,Path origins,Path output,Path tool,VocIntake.Transport transport,Duration timeout,JsonObject review,QueryProbe.Guard reviewGuard) throws Exception {
        JsonObject policy=read(policyFile),before=read(workFile);WorkLedger.validateRecord(before);WorkLifecycle.validatePolicy(before,workId,policy);
        VocIntake.require(!timeout.isZero() && !timeout.isNegative() && timeout.compareTo(Duration.ofSeconds(600))<=0,"대기 한도 오류");
        Files.createDirectories(output);Path dir=Files.createDirectory(output.toAbsolutePath().resolve("investigation-"+UUID.randomUUID()));String runId=dir.getFileName().toString();
        JsonObject manifest=new JsonObject();manifest.addProperty("run_id",runId);manifest.addProperty("work_id",workId);manifest.addProperty("scope","READ_AND_NEXT_ACTION_ONLY");manifest.addProperty("state","PREPARED");manifest.addProperty("automatic_retry",false);manifest.addProperty("started_at",Instant.now().toString());
        VocIntake.writeNew(dir.resolve("manifest.json"),VocIntake.JSON.toJson(manifest));VocIntake.writeNew(dir.resolve("work-before.json"),VocIntake.JSON.toJson(before));VocIntake.writeNew(dir.resolve("policy.json"),VocIntake.JSON.toJson(policy));
        boolean claimed=false;
        try {
        reviewGuard.check();if(review==null) WorkLifecycle.start(workFile,workId,runId,policy);else {VocIntake.require(review.get("workflow_policy").equals(policy),"재개 직전 정책 변경");WorkLifecycle.change(workFile,workId,runId,"RESUME_AFTER_REVIEW",review);}claimed=true;
        QueryProbe.Guard guard=()->{assertActive(workFile,workId,runId,policyFile,policy);reviewGuard.check();};
        OriginApi.Scope scope=new OriginApi.Scope(workId,VocIntake.string(policy,"order_id"),VocIntake.string(policy,"store_id"));
        Path query=QueryProbe.run(workFile,scope,origins,dir.resolve("queries"),tool.resolve("inspect-prompt.txt"),transport,timeout,guard,"READ_ONLY_INVESTIGATION");
        JsonObject queryManifest=read(query.resolve("manifest.json")),observations=read(query.resolve("observations.json")),data=new JsonObject();
        guard.check();String sourceVersion=fingerprint(origins);
        for(JsonElement row:observations.getAsJsonArray("observations")) {JsonElement version=row.getAsJsonObject().getAsJsonObject("response").get("source_version");if(!version.isJsonNull()) VocIntake.require(version.getAsString().equals(sourceVersion),"조회 중 원본 변경: 이전 관측으로 판단하지 않음");}
        data.add("query_run_id",queryManifest.get("run_id").deepCopy());data.add("query_session_id",queryManifest.get("session_id").deepCopy());data.add("observations",observations.deepCopy());
        WorkLifecycle.change(workFile,workId,runId,"OBSERVATIONS_RECORDED",data);
        manifest.addProperty("query_directory",query.toString());manifest.add("session_id",queryManifest.get("session_id").deepCopy());manifest.addProperty("state","DECISION_CALL_STARTED");VocIntake.saveManifest(dir,manifest);
        Path decision=Files.createDirectory(dir.resolve("decision"));JsonObject input=new JsonObject();input.addProperty("work_id",workId);input.add("policy",policy.deepCopy());input.add("observations",observations.deepCopy());
        if(review!=null) {JsonObject request=ReviewLedger.request(read(workFile),workId,VocIntake.string(review,"request_id")),context=new JsonObject();for(String key:List.of("request_id","version","scope","accepted_by","items")) context.add(key,request.get(key).deepCopy());context.add("verification_id",review.get("verification_id").deepCopy());context.addProperty("resume_scope","READ_ONLY_REASSESSMENT_NOT_EXECUTION_AUTHORIZATION");input.add("human_review",context);}
        VocIntake.writeNew(decision.resolve("request.txt"),VocIntake.readSmall(tool.resolve("decision-prompt.txt"),65536)+"\nINPUT_JSON\n"+VocIntake.JSON.toJson(input));
        List<String> command=List.of("hermes","chat","--resume",VocIntake.string(queryManifest,"session_id"),"--query-file",decision.resolve("request.txt").toString(),"--format","stream-json");VocIntake.writeNew(decision.resolve("command.json"),VocIntake.JSON.toJson(command));
        guard.check();VocIntake.CallResult call=transport.call(command,decision,timeout);
        if(call.timedOut()) {manifest.addProperty("state","UNKNOWN_TIMEOUT");throw new IllegalArgumentException("판단 대기 시간 초과. CLI 종료는 gateway 중단 증거가 아님");}
        VocIntake.require(call.exitCode()==0,"판단 응답 실패 또는 결과불명");
        JsonObject result=QueryProbe.resultEvent(VocIntake.readSmall(decision.resolve("stdout.jsonl"),VocIntake.MODEL_OUTPUT_LIMIT));VocIntake.require(result.get("session_id").equals(queryManifest.get("session_id")),"판단 세션 불일치");
        guard.check();VocIntake.require(fingerprint(origins).equals(sourceVersion),"판단 응답 중 원본 변경: 늦은 제안을 적용하지 않음");
        JsonObject proposal=NextAction.validate(workId,policy,observations,VocIntake.string(result,"text"));VocIntake.writeNew(dir.resolve("decision.json"),VocIntake.JSON.toJson(proposal));
        JsonObject decisionData=new JsonObject();decisionData.add("session_id",result.get("session_id").deepCopy());decisionData.add("proposal",proposal);
        JsonObject after=WorkLifecycle.change(workFile,workId,runId,"NEXT_ACTION_RECORDED",decisionData);VocIntake.writeNew(dir.resolve("work-after.json"),VocIntake.JSON.toJson(after));
        manifest.addProperty("state","NEXT_ACTION_RECORDED");manifest.add("next_action",proposal.get("next_action").deepCopy());manifest.addProperty("finished_at",Instant.now().toString());VocIntake.saveManifest(dir,manifest);return dir;
        } catch(Exception failure) {
            if(!VocIntake.string(manifest,"state").equals("UNKNOWN_TIMEOUT")) manifest.addProperty("state",claimed?"BLOCKED":"NOT_CLAIMED");
            manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());manifest.addProperty("finished_at",Instant.now().toString());
            if(claimed) try {
                JsonObject current=read(workFile);String state=VocIntake.string(WorkLifecycle.selected(current,workId),"execution_status");
                if(Set.of("INVESTIGATING","OBSERVATIONS_READY").contains(state)) {JsonObject reason=new JsonObject();reason.addProperty("code",failure.getMessage()==null?failure.getClass().getSimpleName():failure.getMessage());WorkLifecycle.change(workFile,workId,runId,"INTERRUPTED",reason);}
                else if(state.equals("NEXT_ACTION_RECORDED")) manifest.addProperty("state","RECORD_WRITE_FAILED_AFTER_DECISION");
            } catch(Exception recording) {failure.addSuppressed(recording);manifest.addProperty("work_record_error",recording.getMessage());}
            try {VocIntake.saveManifest(dir,manifest);} catch(Exception recording) {failure.addSuppressed(recording);}
            throw new IllegalArgumentException("조사 중단. 자동 재시도하지 않습니다. 기록: "+dir,failure);
        }
    }
    static void assertActive(Path workFile,String workId,String runId,Path policyFile,JsonObject policy) throws Exception {
        VocIntake.require(read(policyFile).equals(policy),"실행 중 조회/판단 정책 변경·권한 회수");
        JsonObject current=read(workFile);WorkLedger.validateRecord(current);WorkLifecycle.validatePolicy(current,workId,policy);
        VocIntake.require(VocIntake.string(WorkLifecycle.startEvent(current,workId),"run_id").equals(runId),"업무 인수 실행 변경");
        VocIntake.require(Set.of("INVESTIGATING","OBSERVATIONS_READY").contains(VocIntake.string(WorkLifecycle.selected(current,workId),"execution_status")),"현재 조사·판단을 계속할 수 없는 업무 상태");
    }
    static String fingerprint(Path source) throws Exception {
        if(!Files.isRegularFile(source)) return "UNAVAILABLE";VocIntake.require(!Files.isSymbolicLink(source),"원본 외부 링크 금지");
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(VocIntake.readSmall(source,131072).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
