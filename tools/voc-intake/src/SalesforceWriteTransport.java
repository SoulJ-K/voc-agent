import com.google.gson.*;
import java.io.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** 단일 Case 내부 댓글. 기본 차단, 명시 정책에서만 production 전송 가능. */
public final class SalesforceWriteTransport {
    private final SalesforceAdapter.Scope scope;
    private final Path registry;
    public SalesforceWriteTransport(SalesforceAdapter.Scope trustedScope,Path trustedRegistry) {
        scope=Objects.requireNonNull(trustedScope);registry=trustedRegistry.toAbsolutePath().normalize();SalesforceConnection.safe(registry);
        String home=System.getenv("HERMES_HOME");VocIntake.require(home!=null,"현재 프로필 필요");Path scratch=Path.of(home,"cache/scratch").toAbsolutePath().normalize();
        VocIntake.require(registry.startsWith(scratch) && !registry.equals(scratch),"쓰기 장부는 프로필 scratch 하위만 허용");
    }
    /** 옵션/환경/승인 boolean으로 풀 수 없다. 파일 생성·source 조회·sf 실행 이전에 차단한다. */
    public JsonObject reflect(JsonObject preview) {
        throw new IllegalArgumentException("BLOCKED: 사용자 실제 org 쓰기 금지. production sf POST/readback 실행 불가");
    }
    /** 임의 preview가 아닌 원래 Scope의 현재 엔진 결과만 허용한다. */
    JsonObject reflectWithPolicy(JsonObject preview,SalesforceAdapter.ExecutionPolicy policy,Path fakeSf) throws Exception {
        policy.requireBinding(scope,registry);policy.check(false,true);validatePreview(preview);
        requireCurrentPreview(preview);
        if(fakeSf!=null) checkedFake(fakeSf);
        return execute(preview,fakeSf,policy);
    }
    private void requireCurrentPreview(JsonObject preview) throws Exception {
        Path entry=registry.resolve(scope.key());JsonObject binding=SalesforceConnection.read(entry.resolve("binding.json"));
        VocIntake.require(binding.get("scope").equals(scope.json()) && SalesforceAdapter.policyOutcome(entry,binding).equals(preview.get("business_result")),"현재 엔진 결과/원래 Scope 불일치");
    }
    /** POST를 호출할 분기 자체가 없는 과거 시도 조회. 현재 결과와의 동일성은 요구하지 않는다. */
    JsonObject recoverReadback(String digest,SalesforceAdapter.ExecutionPolicy policy,Path fakeSf) throws Exception {
        policy.requireBinding(scope,registry);policy.check(false,false);VocIntake.require(digest.matches("[a-f0-9]{64}"),"결과 지문 형식 오류");
        if(fakeSf!=null) checkedFake(fakeSf);
        Path root=registry.resolve(scope.key()),entry=root.resolve("policy-reflections").resolve(digest),lockFile=root.resolve(".write.lock");SalesforceConnection.safe(entry);SalesforceConnection.safe(lockFile);
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"과거 반영 조회 잠금 필요");
            JsonObject state=SalesforceConnection.read(entry.resolve("reflection.json")),barrier=SalesforceConnection.read(entry.resolve("send-attempt.json"));
            VocIntake.fields(barrier,"scope","preview","test_executable","execution_policy");JsonObject preview=VocIntake.object(barrier.get("preview"));validatePreview(preview);
            VocIntake.require(barrier.get("scope").equals(scope.json()) && barrier.get("execution_policy").equals(policy.json())
                && VocIntake.string(barrier,"test_executable").equals(fakeSf==null?"PRODUCTION_SF":fakeSf.toString())
                && preview.has("transport_mode") && VocIntake.string(preview,"result_digest").equals(digest),"과거 시도 Scope/정책/실행파일/버전 불일치");
            VocIntake.require(state.get("binding").equals(barrier) && NextAction.bool(state,"attempted") && Set.of("RESULT_UNKNOWN","VERIFIED").contains(VocIntake.string(state,"status")),"과거 시도 장부/장벽 불명 또는 손상");
            SalesforceConnection.safe(entry.resolve("request-body.json"));VocIntake.require(VocIntake.readSmall(entry.resolve("request-body.json"),32768).equals(VocIntake.JSON.toJson(preview.getAsJsonObject("payload"))+"\n"),"원래 송신 payload 손상");
            Path flow=SalesforceConnection.checkedFlow(root,SalesforceConnection.read(root.resolve("binding.json")));
            // 현재 조회 권한은 조회 전과 늦은 결과 저장 전에 모두 검사한다.
            SalesforceAdapter.policyOutcome(root,SalesforceConnection.read(root.resolve("binding.json")));policy.check(false,false);
            var source=new SalesforceCommentSource(scope,fakeSf==null?new SalesforceAdapter.SfReader(scope):SalesforceAdapter.SfReader.forTest(scope,fakeSf));
            try {state.addProperty("status",readback(source.fetch(Instant.EPOCH),state,preview)?"VERIFIED":"RESULT_UNKNOWN");}
            catch(Exception failure) {state.addProperty("status","RESULT_UNKNOWN");state.addProperty("error_code","SF_READBACK_UNCONFIRMED");}
            SalesforceConnection.safe(flow);SalesforceAdapter.policyOutcome(root,SalesforceConnection.read(root.resolve("binding.json")));policy.check(false,false);
            state.addProperty("actual_salesforce_write_status",fakeSf==null?VocIntake.string(state,"status"):"BLOCKED");state.addProperty("transport_scope",fakeSf==null?"APPROVED_SINGLE_CASE_INTERNAL_COMMENT":"SYNTHETIC_SF_SUBPROCESS_ONLY");
            SalesforceConnection.save(entry,"reflection.json",state);return state.deepCopy();
        }
    }
    @FunctionalInterface private interface Send {JsonObject call() throws Exception;}
    /** sf 조회는 끝난 뒤 같은 workflow 잠금으로 사람 응답과 장벽/POST 구간만 직렬화한다. */
    private JsonObject sendCurrent(JsonObject preview,SalesforceAdapter.ExecutionPolicy policy,Send send) throws Exception {
        Path entry=registry.resolve(scope.key()),flow=SalesforceConnection.checkedFlow(entry,SalesforceConnection.read(entry.resolve("binding.json"))),lockFile=flow.resolve(".workflow.lock");SalesforceConnection.safe(lockFile);
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"반영 직전 현재 문의 잠금 필요");
            // policyOutcome이 현재 READ_SAFETY/READ_SCREEN_REVIEW와 결과를 다시 검사한다.
            requireCurrentPreview(preview);VocWorkflow.active(flow,VocWorkflow.load(flow));policy.check(false,true);
            return send.call();
        }
    }
    static List<String> postCommand(Path bodyFile) {
        SalesforceConnection.safe(bodyFile);
        return List.of("sf","api","request","rest",SalesforceConnection.API+"sobjects/CaseComment","--target-org","voc","--method","POST","--body","@"+bodyFile.toAbsolutePath(),"--json");
    }
    private void validatePreview(JsonObject preview) {
        VocIntake.require(scope.approvedSynthetic(),"지정 합성 scope 승인 필요");JsonObject business=VocIntake.object(preview.get("business_result")),payload=VocIntake.object(preview.get("payload"));
        String digest=ReviewLedger.hash(business.toString()),marker="VOC-RESULT:"+ReviewLedger.hash(scope.key()+":"+digest);
        VocIntake.require(VocIntake.string(preview,"result_digest").equals(digest) && VocIntake.string(preview,"marker").equals(marker),"결과 지문/marker 불일치");
        VocIntake.require(!NextAction.bool(business,"resolved") && VocIntake.string(business,"customer_response_status").equals("NOT_SENT"),"고객 미발송/전체 미종결 결과만 지원");
        boolean policy=preview.has("transport_mode");if(policy) VocIntake.require(VocIntake.string(preview,"transport_mode").equals("APPROVED_SINGLE_CASE_INTERNAL_COMMENT"),"지원하지 않는 반영 모드");
        VocIntake.require(payload.equals(policy?SalesforceAdapter.policyPayload(scope,business):SalesforceAdapter.resultPayload(scope,business)),"business에서 재생성한 전체 payload 불일치: 본문 변조/임의 주장 거부");
    }
    /** 신뢰된 시험 코드 전용. production 인스턴스를 활성화하지 않고 scratch의 명시 fake sf만 실행한다. */
    static JsonObject exerciseForTest(SalesforceAdapter.Scope scope,Path registry,JsonObject preview,Path fakeSf) throws Exception {
        SalesforceWriteTransport writer=new SalesforceWriteTransport(scope,registry);Path executable=checkedFake(fakeSf);
        return writer.executeForTest(preview,executable);
    }
    private static Path checkedFake(Path value) throws Exception {
        Path p=SalesforceAdapter.SfReader.checkedTestExecutable(value),scratch=Path.of(System.getenv("TMPDIR")).toAbsolutePath().normalize();SalesforceConnection.safe(scratch);
        Path profileScratch=Path.of(System.getenv("HERMES_HOME"),"cache/scratch").toAbsolutePath().normalize();
        VocIntake.require(scratch.startsWith(profileScratch) && !scratch.equals(profileScratch) && p.startsWith(scratch) && p.getFileName().toString().equals("sf")
            && Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(p),"명시된 새 scratch fake-sf만 시험 가능");
        return p;
    }
    private JsonObject executeForTest(JsonObject preview,Path executable) throws Exception {
        return execute(preview,executable,null);
    }
    private JsonObject execute(JsonObject preview,Path executable,SalesforceAdapter.ExecutionPolicy policy) throws Exception {
        validatePreview(preview);SalesforceConnection.safe(registry);Files.createDirectories(registry);
        Path entry=registry.resolve(scope.key());SalesforceConnection.safe(entry);Files.createDirectories(entry);Path lockFile=entry.resolve(".write.lock");SalesforceConnection.safe(lockFile);
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            if(policy!=null) {
                policy.check(false,true);Path versions=entry.resolve("policy-reflections");SalesforceConnection.safe(versions);Files.createDirectories(versions);
                String version=VocIntake.string(preview,"result_digest");
                try(var children=Files.list(versions)) {for(Path child:children.toList()) {
                    SalesforceConnection.safe(child);VocIntake.require(Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS) && child.getFileName().toString().matches("[a-f0-9]{64}"),"반영 버전 장부 형식 오류");
                    if(child.getFileName().toString().equals(version)) continue;
                    JsonObject prior=SalesforceConnection.read(child.resolve("reflection.json"));
                    VocIntake.require(VocIntake.string(prior,"status").equals("VERIFIED") && NextAction.bool(prior,"attempted")
                        && SalesforceConnection.read(child.resolve("send-attempt.json")).equals(prior.get("binding")),"이전 결과 반영 미확정: 새 버전 송신 보류");
                }}
                entry=versions.resolve(version);SalesforceConnection.safe(entry);Files.createDirectories(entry);
            }
            VocIntake.require(lock.isValid(),"반영 잠금 필요");Path record=entry.resolve("reflection.json"),barrierFile=entry.resolve("send-attempt.json"),bodyFile=entry.resolve("request-body.json");
            JsonObject barrier=new JsonObject();barrier.add("scope",scope.json());barrier.add("preview",preview.deepCopy());barrier.addProperty("test_executable",executable==null?"PRODUCTION_SF":executable.toString());
            if(policy!=null) barrier.add("execution_policy",policy.json());
            JsonObject state;
            if(Files.exists(record,LinkOption.NOFOLLOW_LINKS)) state=SalesforceConnection.read(record);
            else {state=new JsonObject();state.add("binding",barrier.deepCopy());state.addProperty("attempted",false);state.addProperty("status","DRY_RUN");}
            VocIntake.require(state.get("binding").equals(barrier),"이전 결과/대상/시험 실행파일 변경: 이전 반영 보존");
            boolean attempted=NextAction.bool(state,"attempted");String status=VocIntake.string(state,"status");SalesforceConnection.safe(barrierFile);
            VocIntake.require(attempted==Files.exists(barrierFile,LinkOption.NOFOLLOW_LINKS)
                && ((!attempted && Set.of("DRY_RUN","HELD").contains(status)) || (attempted && Set.of("RESULT_UNKNOWN","VERIFIED").contains(status))),"반영 장부/시도 장벽 모순");
            if(attempted) VocIntake.require(SalesforceConnection.read(barrierFile).equals(barrier),"전송시도 장벽 손상");
            var source=new SalesforceCommentSource(scope,executable==null?new SalesforceAdapter.SfReader(scope):SalesforceAdapter.SfReader.forTest(scope,executable));
            try {
                if(policy!=null) policy.check(false,true);
                JsonObject page=source.fetch(Instant.EPOCH);boolean found=readback(page,state,preview);
                if(found) {VocIntake.require(attempted,"로컬 시도 없는 marker는 기존 성공 근거 아님");state.addProperty("status","VERIFIED");}
                else if(attempted) state.addProperty("status","RESULT_UNKNOWN");
                else {
                    // 송신 직전 같은 org/Case 원문·종료 상태와 완전한 댓글 페이지를 다시 확인한다.
                    page=source.fetch(Instant.EPOCH);VocIntake.require(!readback(page,state,preview),"전송 전 marker 출현: 새 POST 보류");
                    String serialized=VocIntake.JSON.toJson(preview.getAsJsonObject("payload"))+"\n";SalesforceConnection.safe(bodyFile);
                    if(Files.exists(bodyFile,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(VocIntake.readSmall(bodyFile,32768).equals(serialized),"저장된 POST 본문 변경 금지");
                    else createForced(bodyFile,serialized);
                    Path sendEntry=entry;Send send=()->{
                        createForced(barrierFile,barrier.toString()+"\n");state.addProperty("attempted",true);state.addProperty("status","RESULT_UNKNOWN");SalesforceConnection.save(sendEntry,"reflection.json",state);
                        if(policy!=null) policy.check(false,true);
                        return runSf(postCommand(bodyFile),executable);
                    };
                    JsonObject response=policy==null?send.call():sendCurrent(preview,policy,send);VocIntake.require(WorkLedger.integer(response,"statusCode")==201,"sf REST HTTP status 불일치");
                    JsonObject body=VocIntake.object(response.get("body"));VocIntake.require(NextAction.bool(body,"success") && body.getAsJsonArray("errors").isEmpty(),"CaseComment 생성 응답 실패");
                    String id=VocIntake.string(body,"id");SalesforceAdapter.identity(id,"00a");state.addProperty("response_comment_id",id);
                    state.addProperty("status",readback(source.fetch(Instant.EPOCH),state,preview)?"VERIFIED":"RESULT_UNKNOWN");
                }
            } catch(Exception failure) {
                state.addProperty("status",NextAction.bool(state,"attempted")?"RESULT_UNKNOWN":"HELD");state.addProperty("error_code","SF_TEST_EXECUTION_OR_READBACK_UNCONFIRMED");
            }
            state.addProperty("actual_salesforce_write_status",executable!=null?"BLOCKED":VocIntake.string(state,"status"));state.addProperty("transport_scope",executable!=null?"SYNTHETIC_SF_SUBPROCESS_ONLY":"APPROVED_SINGLE_CASE_INTERNAL_COMMENT");
            SalesforceConnection.save(entry,"reflection.json",state);return state.deepCopy();
        }
    }
    private boolean readback(JsonObject page,JsonObject state,JsonObject preview) {
        int found=0;String marker=VocIntake.string(preview,"marker");JsonObject payload=preview.getAsJsonObject("payload");
        for(JsonElement item:page.getAsJsonArray("records")) {
            JsonObject row=VocIntake.object(item);if(!VocIntake.string(row,"CommentBody").startsWith(marker+"\n")) continue;
            VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(row,"ParentId"),scope.caseId(),"500") && row.get("CommentBody").equals(payload.get("CommentBody")) && !NextAction.bool(row,"IsPublished"),"댓글 readback 부모/본문/공개 불일치");
            if(state.has("response_comment_id")) VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(row,"Id"),VocIntake.string(state,"response_comment_id"),"00a"),"생성 응답 ID와 독립 readback ID 불일치");
            state.add("comment_id",row.get("Id").deepCopy());found++;
        }
        VocIntake.require(found<=1,"marker 댓글 중복: 자동 반복 금지");return found==1;
    }
    private static void createForced(Path p,String text) throws Exception {
        SalesforceConnection.safe(p);try(FileChannel channel=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
            var bytes=StandardCharsets.UTF_8.encode(text);while(bytes.hasRemaining()) channel.write(bytes);channel.force(true);
        }
    }
    /** 명령/serializer는 실제 sf 계약. 실행파일만 명시 fake로 고정하며 실제 sf로 fallback하지 않는다. */
    private static JsonObject runSf(List<String> command,Path executable) throws Exception {
        List<String> args=new ArrayList<>(command);if(executable!=null) args.set(0,checkedFake(executable).toString());
        ProcessBuilder builder=new ProcessBuilder(args);builder.environment().clear();builder.environment().putAll(SalesforceAdapter.childEnvironment(System.getenv()));
        builder.environment().put("SF_AUTOUPDATE_DISABLE","true");builder.environment().put("SF_DISABLE_TELEMETRY","true");Process process=builder.start();
        try(var pool=Executors.newFixedThreadPool(2)) {
            Future<byte[]> stdout=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getInputStream())),stderr=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getErrorStream()));
            try {VocIntake.require(process.waitFor(30,TimeUnit.SECONDS),"합성 sf REST 시간 초과");byte[] raw=stdout.get(2,TimeUnit.SECONDS);stderr.get(2,TimeUnit.SECONDS);
                VocIntake.require(process.exitValue()==0,"합성 sf REST 응답 불명");JsonObject envelope=VocIntake.parseObject(new String(raw,StandardCharsets.UTF_8));VocIntake.require(WorkLedger.integer(envelope,"status")==0,"합성 sf REST 상태 오류");return VocIntake.object(envelope.get("result"));
            } catch(Exception failure) {throw new IOException("SF_TEST_POST_UNCONFIRMED");}
            finally {process.destroyForcibly();stdout.cancel(true);stderr.cancel(true);}
        }
    }
}
