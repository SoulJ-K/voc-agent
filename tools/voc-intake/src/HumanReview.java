import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** 합성 업무의 항목별 사람 검토 요청. 외부 알림·금전 조치는 제공하지 않는다. */
public final class HumanReview {
    static Path handle(Path file,String workId,Path replyFile,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,Path tool,VocIntake.Transport transport,java.time.Duration timeout,String actor,String serviceActor) throws Exception {
        return handle(file,workId,replyFile,workflowPolicy,reviewPolicy,origins,output,tool,transport,timeout,actor,serviceActor,()->{});
    }
    static Path handle(Path file,String workId,Path replyFile,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,Path tool,VocIntake.Transport transport,java.time.Duration timeout,String actor,String serviceActor,QueryProbe.Guard currentSource) throws Exception {
        VocIntake.require(!timeout.isZero() && !timeout.isNegative() && timeout.compareTo(java.time.Duration.ofSeconds(600))<=0,"응답 후속 처리 대기 한도 오류");JsonObject before=Investigator.read(file),raw=Investigator.read(replyFile);WorkLedger.validateRecord(before);VocIntake.fields(raw,"request_id","request_version","reply_id","work_id","items");VocIntake.require(VocIntake.string(raw,"work_id").equals(workId),"응답 업무 불일치");String requestId=VocIntake.string(raw,"request_id");int version=WorkLedger.integer(raw,"request_version");JsonObject request=ReviewLedger.request(before,workId,requestId),data=new JsonObject();data.addProperty("request_id",requestId);data.addProperty("version",version);data.addProperty("actor",actor);data.add("review_policy",Investigator.read(reviewPolicy));data.add("reply",raw);ReviewLedger.validateReply(request,data);
        boolean duplicate=false;for(JsonElement old:request.getAsJsonArray("replies")) {JsonObject prior=old.getAsJsonObject();if(prior.get("reply_id").equals(raw.get("reply_id"))) {JsonObject body=new JsonObject();for(String key:raw.keySet()) body.add(key,prior.get(key).deepCopy());VocIntake.require(body.equals(raw) && VocIntake.string(prior,"actor").equals(actor),"동일 응답 번호의 다른 본문·응답자");duplicate=true;}}
        Files.createDirectories(output);Path dir=Files.createDirectory(output.toAbsolutePath().resolve("review-followup-"+UUID.randomUUID()));JsonObject manifest=new JsonObject();manifest.addProperty("state","REPLY_PROCESSING_STARTED");manifest.addProperty("work_id",workId);manifest.addProperty("request_id",requestId);manifest.addProperty("reply_id",VocIntake.string(raw,"reply_id"));manifest.addProperty("scope","RECEIVE_VERIFY_AND_READ_ONLY_REASSESS");manifest.addProperty("automatic_retry",false);manifest.addProperty("started_at",Instant.now().toString());save(dir,"manifest.json",manifest);save(dir,"reply-input.json",raw);save(dir,"work-before.json",before);
        try {
            JsonObject received=duplicate?request:reply(file,workId,replyFile,reviewPolicy,actor);save(dir,"request-after-receipt.json",received);manifest.addProperty("reply_receipt",duplicate?"ALREADY_RECORDED":"RECORDED");boolean report=false;for(JsonElement item:raw.getAsJsonArray("items")) report |= VocIntake.string(item.getAsJsonObject(),"kind").equals("CORRECTION_REPORTED");
            if(duplicate) manifest.addProperty("state","DUPLICATE_REPLY_NO_NEW_FOLLOWUP");
            else if(!report) manifest.addProperty("state","REPLY_RECORDED_NO_AUTOMATIC_FOLLOWUP");
            else {
                Path checked=verify(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,dir.resolve("verifications"),serviceActor,OriginApi::lookup,currentSource);JsonObject verified=Investigator.read(checked.resolve("request-after.json"));manifest.addProperty("verification_directory",checked.toString());manifest.add("request_status",verified.get("status").deepCopy());
                if(!VocIntake.string(verified,"status").equals("READY_TO_RESUME")) manifest.addProperty("state","WAITING_REMAINING_CONDITIONS");
                else {String home=System.getenv("HERMES_HOME");VocIntake.require(home!=null && Files.isDirectory(Path.of(home)),"현재 활성 프로필 없이 AI 자동 재개 금지");Path resumed=resume(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,dir.resolve("resumption"),tool,transport,timeout,serviceActor,currentSource);JsonObject result=Investigator.read(resumed.resolve("manifest.json"));manifest.addProperty("state","READ_ONLY_NEXT_ACTION_RECORDED");manifest.addProperty("resumed_directory",resumed.toString());manifest.add("session_id",result.get("session_id").deepCopy());manifest.add("next_action",result.get("next_action").deepCopy());}
            }
            JsonObject after=Investigator.read(file);save(dir,"work-after.json",after);manifest.add("request_status",ReviewLedger.request(after,workId,requestId).get("status").deepCopy());manifest.addProperty("finished_at",Instant.now().toString());save(dir,"manifest.json",manifest);return dir;
        } catch(Exception failure) {manifest.addProperty("state","FOLLOWUP_BLOCKED_OR_UNKNOWN_CHECK_RECORD");manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());save(dir,"manifest.json",manifest);throw new IllegalArgumentException("응답 후속 처리 보류. 이미 저장된 수신/조회 기록을 확인하며 자동 재시도하지 않음. 기록: "+dir,failure);}
    }
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err,VocIntake::callHermes));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,VocIntake.Transport transport) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법: bash tools/voc-intake/review.sh <create|show|accept|reply|verify|resume|withdraw|handle> --work-record 업무.json --work-id WORK-ID --review-policy 합성검토정책.json --actor 시험계정 [명령별 옵션]");out.println("accept/verify/resume/withdraw: --request-id HR-ID --version 1 / reply: --reply 응답.json");out.println("verify/resume/handle: --policy 조회정책.json --origins 합성원본.json [--runs-dir 폴더] / resume/handle: [--timeout-seconds 180] / withdraw: --reason 사유");out.println("handle: --reply 응답.json --service-actor 조회실행계정. 수신→항목 검증→필수조건을 충족하면 조회·판단만 자동 재개합니다. 질문·중복 수신은 새 조사/재개를 시작하지 않습니다.");out.println("resume와 handle의 검증 통과 분기만 AI를 호출합니다. 사람 계정은 신뢰된 시험 운전자가 선택하는 합성 신원이며 실제 직원 인증이 아닙니다. 외부 알림·주문 조치·고객 발송은 하지 않습니다.");return 0;}
        try {
            VocIntake.require(args.length>0,"사람 검토 명령 필요");String command=args[0];Set<String> allowed=new HashSet<>(Set.of("--work-record","--work-id","--review-policy","--actor"));
            switch(command) {case "create","show" -> {}case "reply" -> allowed.add("--reply");case "handle" -> allowed.addAll(Set.of("--reply","--service-actor","--policy","--origins","--runs-dir","--timeout-seconds"));case "accept" -> allowed.addAll(Set.of("--request-id","--version"));case "withdraw" -> allowed.addAll(Set.of("--request-id","--version","--reason"));case "verify","resume" -> {allowed.addAll(Set.of("--request-id","--version","--policy","--origins","--runs-dir"));if(command.equals("resume")) allowed.add("--timeout-seconds");}default -> throw new IllegalArgumentException("지원하지 않는 사람 검토 명령");}
            Map<String,String> options=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(allowed.contains(args[i]),"명령에 허용되지 않은 옵션: "+args[i]);VocIntake.require(i+1<args.length && !options.containsKey(args[i]),"옵션 누락·중복");options.put(args[i],args[i+1]);}
            for(String required:allowed) if(!Set.of("--runs-dir","--timeout-seconds").contains(required)) VocIntake.require(options.containsKey(required),"필수 옵션: "+required);
            Path file=Path.of(options.get("--work-record")),rp=Path.of(options.get("--review-policy"));String workId=options.get("--work-id"),actor=options.get("--actor"),requestId=options.get("--request-id");JsonObject result=new JsonObject();result.addProperty("operation",command);result.addProperty("external_action_permission","NONE");result.addProperty("customer_response_status","NOT_SENT");
            int version=0;if(options.containsKey("--version")) {VocIntake.require(options.get("--version").matches("[1-9][0-9]*"),"요청 버전은 양의 정수 그대로 입력");version=Integer.parseInt(options.get("--version"));}
            if(command.equals("show")) {
                JsonObject record=Investigator.read(file),policy=Investigator.read(rp);WorkLedger.validateRecord(record);WorkLifecycle.selected(record,workId);ReviewLedger.validatePolicy(policy);JsonArray requests=ReviewLedger.requests(record,workId);
                for(JsonElement row:requests) {JsonObject request=row.getAsJsonObject();if(VocIntake.string(policy,"service_actor").equals(actor)) VocIntake.require(!NextAction.strings(policy,"service_permissions").isEmpty(),"요청 조회 권한 없음");else ReviewLedger.reviewer(policy,request,actor,"RESPOND_REVIEW");}result.addProperty("work_id",workId);result.add("requests",requests);
            } else if(command.equals("create")) result.add("request",create(file,workId,rp,actor));
            else if(command.equals("accept")) result.add("request",accept(file,workId,requestId,version,rp,actor));
            else if(command.equals("reply")) result.add("request",reply(file,workId,Path.of(options.get("--reply")),rp,actor));
            else if(command.equals("withdraw")) result.add("request",withdraw(file,workId,requestId,version,rp,actor,options.get("--reason")));
            else {
                String toolProperty=System.getProperty("voc.tool.home");VocIntake.require(toolProperty!=null,"review.sh 실행 스크립트 필요");Path tool=Path.of(toolProperty),wp=Path.of(options.get("--policy")),origins=Path.of(options.get("--origins")),output=Path.of(options.getOrDefault("--runs-dir",tool.resolve("review-runs").toString()));Path run;
                if(command.equals("verify")) run=verify(file,workId,requestId,version,wp,rp,origins,output,actor);else if(command.equals("handle")) run=handle(file,workId,Path.of(options.get("--reply")),wp,rp,origins,output,tool,transport,java.time.Duration.ofSeconds(Long.parseLong(options.getOrDefault("--timeout-seconds","180"))),actor,options.get("--service-actor"));else {String home=System.getenv("HERMES_HOME");VocIntake.require(home!=null && Files.isDirectory(Path.of(home)),"현재 활성 프로필 경로 필요");run=resume(file,workId,requestId,version,wp,rp,origins,output,tool,transport,java.time.Duration.ofSeconds(Long.parseLong(options.getOrDefault("--timeout-seconds","180"))),actor);}
                result.addProperty("result_directory",run.toString());result.add("manifest",Investigator.read(run.resolve("manifest.json")));
            }
            out.println(VocIntake.JSON.toJson(result));return 0;
        } catch(Exception failure) {err.println("사람 검토 작업 실패: "+failure.getMessage());if(failure.getCause()!=null) err.println("원인: "+failure.getCause().getMessage());return 1;}
    }
    static JsonObject withdraw(Path file,String workId,String requestId,int version,Path policyFile,String actor,String reason) throws Exception {
        JsonObject data=new JsonObject();data.addProperty("request_id",requestId);data.addProperty("version",version);data.addProperty("actor",actor);data.add("review_policy",Investigator.read(policyFile));data.addProperty("reason",reason);return change(file,workId,"HUMAN_REVIEW_WITHDRAWN",data);
    }
    static Path resume(Path file,String workId,String requestId,int version,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,Path tool,VocIntake.Transport transport,java.time.Duration timeout,String actor) throws Exception {
        return resume(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,output,tool,transport,timeout,actor,()->{});
    }
    static Path resume(Path file,String workId,String requestId,int version,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,Path tool,VocIntake.Transport transport,java.time.Duration timeout,String actor,QueryProbe.Guard currentSource) throws Exception {
        VocIntake.require(!timeout.isZero() && !timeout.isNegative() && timeout.compareTo(java.time.Duration.ofSeconds(600))<=0,"재개 대기 한도는 0초 초과~600초");
        JsonObject before=Investigator.read(file);WorkLedger.validateRecord(before);JsonObject ref=new JsonObject();ref.addProperty("request_id",requestId);ref.addProperty("version",version);VocIntake.require(VocIntake.string(ReviewLedger.active(before,workId,ref),"status").equals("READY_TO_RESUME"),"일부·미검증 응답으로 전체 작업 재개 금지");
        ReviewLedger.service(Investigator.read(reviewPolicy),actor,"RESUME_READ_ONLY");verify(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,output.resolve("verifications"),actor,OriginApi::lookup,currentSource);
        JsonObject current=Investigator.read(file);WorkLedger.validateRecord(current);JsonObject request=ReviewLedger.active(current,workId,ref),rp=Investigator.read(reviewPolicy),wp=Investigator.read(workflowPolicy);ReviewLedger.service(rp,actor,"RESUME_READ_ONLY");
        VocIntake.require(VocIntake.string(request,"status").equals("READY_TO_RESUME"),"재개 직전 현재 원본에서 필수조건을 다시 확인하지 못함");
        JsonObject proof=request.getAsJsonObject("latest_verification"),data=ref.deepCopy();data.addProperty("actor",actor);data.add("review_policy",rp);data.add("workflow_policy",wp);data.add("verification_id",proof.get("verification_id").deepCopy());data.add("source_fingerprint",proof.get("source_fingerprint").deepCopy());data.addProperty("request_digest",ReviewLedger.hash(request.toString()));
        QueryProbe.Guard guard=()-> {currentSource.check();currentRights(reviewPolicy,request,actor,"RESUME_READ_ONLY");VocIntake.require(Investigator.read(workflowPolicy).equals(wp),"재개 중 조회 정책 변경");VocIntake.require(Investigator.fingerprint(origins).equals(VocIntake.string(proof,"source_fingerprint")),"검증 뒤 원본 변경. 이전 사람 답변만으로 재개하지 않음");};
        return Investigator.runResumed(file,workId,workflowPolicy,origins,output.resolve("investigations"),tool,transport,timeout,data,guard);
    }
    static void save(Path dir,String name,JsonElement data) throws Exception {Files.writeString(dir.resolve(name),VocIntake.JSON.toJson(data)+"\n");}
    static JsonObject currentRights(Path policyFile,JsonObject request,String actor,String permission) throws Exception {JsonObject policy=Investigator.read(policyFile);ReviewLedger.service(policy,actor,permission);ReviewLedger.reviewer(policy,request,VocIntake.string(request,"accepted_by"),"RESPOND_REVIEW");return policy;}
    @FunctionalInterface interface SourceRead {JsonObject read(OriginApi api,String tool,JsonObject arguments) throws Exception;}
    static Path verify(Path file,String workId,String requestId,int version,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,String actor) throws Exception {
        return verify(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,output,actor,OriginApi::lookup);
    }
    static Path verify(Path file,String workId,String requestId,int version,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,String actor,SourceRead reader) throws Exception {
        return verify(file,workId,requestId,version,workflowPolicy,reviewPolicy,origins,output,actor,reader,()->{});
    }
    static Path verify(Path file,String workId,String requestId,int version,Path workflowPolicy,Path reviewPolicy,Path origins,Path output,String actor,SourceRead reader,QueryProbe.Guard currentSource) throws Exception {
        JsonObject record=Investigator.read(file);WorkLedger.validateRecord(record);JsonObject rp=Investigator.read(reviewPolicy),wp=Investigator.read(workflowPolicy),reference=new JsonObject();reference.addProperty("request_id",requestId);reference.addProperty("version",version);JsonObject request=ReviewLedger.active(record,workId,reference);
        ReviewLedger.service(rp,actor,"VERIFY_REVIEW");WorkLifecycle.validatePolicy(record,workId,wp);ReviewLedger.reviewer(rp,request,VocIntake.string(request,"accepted_by"),"RESPOND_REVIEW");
        boolean reported=false;for(JsonElement item:request.getAsJsonArray("items")) reported |= item.getAsJsonObject().has("reported_reply_id");VocIntake.require(reported,"재검증할 정정 결과보고가 없음");String sourceVersion=Investigator.fingerprint(origins);
        QueryProbe.Guard guard=()-> {currentSource.check();JsonObject current=Investigator.read(file);WorkLedger.validateRecord(current);VocIntake.require(ReviewLedger.active(current,workId,reference).equals(request),"검증 중 업무·요청·응답 변경");currentRights(reviewPolicy,request,actor,"VERIFY_REVIEW");VocIntake.require(Investigator.read(workflowPolicy).equals(wp),"검증 중 조회 정책 변경");VocIntake.require(Investigator.fingerprint(origins).equals(sourceVersion),"검증 중 원본 변경");};guard.check();
        Files.createDirectories(output);Path dir=Files.createDirectory(output.toAbsolutePath().resolve("review-verification-"+UUID.randomUUID()));JsonObject manifest=new JsonObject();manifest.addProperty("state","PREPARED");manifest.addProperty("run_id",dir.getFileName().toString());manifest.addProperty("work_id",workId);manifest.addProperty("request_id",requestId);manifest.addProperty("automatic_retry",false);manifest.addProperty("ai_called",false);manifest.addProperty("started_at",Instant.now().toString());save(dir,"manifest.json",manifest);save(dir,"work-before.json",record);
        JsonArray rows=new JsonArray();try {
            try(OriginApi api=new OriginApi(origins,new OriginApi.Scope(workId,VocIntake.string(wp,"order_id"),VocIntake.string(wp,"store_id")))) {
                try {for(String tool:List.of("get_order","get_payment","get_merchant_status")) {guard.check();JsonObject arguments=new JsonObject();arguments.add("order_id",wp.get("order_id").deepCopy());if(tool.equals("get_merchant_status")) arguments.add("store_id",wp.get("store_id").deepCopy());
                    JsonObject response=reader.read(api,tool,arguments),row=new JsonObject();row.addProperty("tool",tool);row.add("arguments",arguments);row.add("response",response);rows.add(row);save(dir,"tool-results.json",rows);save(dir,"api-audit.json",api.auditSnapshot());
                }} finally {save(dir,"api-audit.json",api.auditSnapshot());}
            }
            JsonObject observations=new JsonObject();observations.addProperty("kind","OBSERVATIONS");observations.add("observations",rows);observations.add("cause",JsonNull.INSTANCE);observations.addProperty("resolved",false);observations.addProperty("action_permission","NONE");
            JsonObject data=reference.deepCopy();data.addProperty("actor",actor);data.add("review_policy",currentRights(reviewPolicy,request,actor,"VERIFY_REVIEW"));data.add("workflow_policy",wp);data.addProperty("verification_id",dir.getFileName().toString());data.addProperty("verification_directory",dir.toString());data.addProperty("request_digest",ReviewLedger.hash(request.toString()));data.addProperty("source_fingerprint",sourceVersion);data.add("observations",observations);data.add("outcomes",ReviewLedger.outcomes(request,observations,sourceVersion));save(dir,"verification.json",data);guard.check();
            JsonObject after=change(file,workId,"HUMAN_REPLY_VERIFIED",data);save(dir,"request-after.json",after);save(dir,"work-after.json",Investigator.read(file));manifest.addProperty("state","VERIFICATION_RECORDED");manifest.add("request_status",after.get("status").deepCopy());manifest.addProperty("http_results",rows.size());manifest.addProperty("finished_at",Instant.now().toString());save(dir,"manifest.json",manifest);return dir;
        } catch(Exception failure) {manifest.addProperty("state","BLOCKED_OR_VERIFICATION_UNKNOWN");manifest.addProperty("http_results",rows.size());manifest.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());save(dir,"manifest.json",manifest);throw new IllegalArgumentException("사람 보고 재검증 보류. 자동 재시도하지 않음. 기록: "+dir,failure);}
    }
    static JsonObject reply(Path file,String workId,Path replyFile,Path policyFile,String actor) throws Exception {
        JsonObject reply=Investigator.read(replyFile);VocIntake.fields(reply,"request_id","request_version","reply_id","work_id","items");VocIntake.require(VocIntake.string(reply,"work_id").equals(workId),"응답 업무 불일치");
        JsonObject data=new JsonObject();data.add("request_id",reply.get("request_id").deepCopy());data.add("version",reply.get("request_version").deepCopy());data.addProperty("actor",actor);data.add("review_policy",Investigator.read(policyFile));data.add("reply",reply);return change(file,workId,"HUMAN_REPLY_RECEIVED",data);
    }
    static JsonObject accept(Path file,String workId,String requestId,int version,Path policyFile,String actor) throws Exception {
        JsonObject data=new JsonObject();data.addProperty("request_id",requestId);data.addProperty("version",version);data.addProperty("actor",actor);data.add("review_policy",Investigator.read(policyFile));return change(file,workId,"HUMAN_REVIEW_ACCEPTED",data);
    }
    static JsonObject change(Path file,String workId,String type,JsonObject data) throws Exception {
        JsonObject before=Investigator.read(file);WorkLedger.validateRecord(before);
        JsonObject after=WorkLifecycle.change(file,workId,VocIntake.string(WorkLifecycle.startEvent(before,workId),"run_id"),type,data);return ReviewLedger.request(after,workId,VocIntake.string(data,"request_id"));
    }
    static JsonObject create(Path file,String workId,Path policyFile,String actor) throws Exception {
        return create(file,workId,policyFile,actor,false);
    }
    static JsonObject create(Path file,String workId,Path policyFile,String actor,boolean mixed) throws Exception {
        JsonObject record=Investigator.read(file),policy=Investigator.read(policyFile);WorkLedger.validateRecord(record);ReviewLedger.service(policy,actor);
        JsonObject request=ReviewLedger.build(record,workId,policy,mixed),data=new JsonObject();data.add("request",request);
        JsonObject after=WorkLifecycle.change(file,workId,VocIntake.string(WorkLifecycle.startEvent(record,workId),"run_id"),"HUMAN_REVIEW_CREATED",data);
        return ReviewLedger.request(after,workId,VocIntake.string(request,"request_id"));
    }
}
