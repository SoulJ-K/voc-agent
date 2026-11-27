import com.google.gson.*;
import java.nio.file.*;
import java.nio.channels.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

/** 합성 업무의 조회 담당 인수·시작·다음 행동 기록. 외부 변경 권한은 부여하지 않는다. */
public final class WorkLifecycle {
    static JsonObject start(Path file,String workId,String runId,JsonObject policy) throws Exception {
        return change(file,workId,runId,"ACCEPT_AND_START",policy);
    }
    static JsonObject change(Path file,String workId,String runId,String type,JsonObject data) throws Exception {
        Path target=file.toAbsolutePath().normalize(),root=target.getParent().toRealPath(),lockFile=root.resolve(".store.lock");
        VocIntake.require(!Files.isSymbolicLink(target) && !Files.isSymbolicLink(lockFile),"업무/잠금 외부 링크 금지");
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"업무 잠금 확보 필요");JsonObject record=VocIntake.parseObject(VocIntake.readSmall(target,131072));WorkLedger.validateRecord(record);
            if(type.equals("ACCEPT_AND_START")) validatePolicy(record,workId,data);
            if(record.has("progress_events")) for(JsonElement prior:record.getAsJsonArray("progress_events")) {
                JsonObject old=prior.getAsJsonObject();
                if(VocIntake.string(old,"work_id").equals(workId) && VocIntake.string(old,"run_id").equals(runId) && VocIntake.string(old,"type").equals(type) && ReviewLedger.operationKey(type,old.getAsJsonObject("data")).equals(ReviewLedger.operationKey(type,data))) {
                    VocIntake.require(old.get("data").equals(data),"동일 진행 이벤트의 근거 변경");return record;
                }
            }
            JsonObject event=new JsonObject();event.addProperty("event_id","EVENT-"+UUID.randomUUID());event.addProperty("type",type);
            event.addProperty("at",Instant.now().toString());event.addProperty("work_id",workId);event.addProperty("run_id",runId);event.add("data",data.deepCopy());
            if(type.equals("HUMAN_REPLY_RECEIVED")) {
                JsonObject answers=new JsonObject();
                boolean investigation=false;
                JsonObject request=ReviewLedger.active(record,workId,data);
                for(JsonElement raw:data.getAsJsonObject("reply").getAsJsonArray("items")) {
                    JsonObject item=raw.getAsJsonObject();
                    investigation |= "INVESTIGATE".equals(VocIntake.string(item,"kind"));
                    if("QUESTION".equals(VocIntake.string(item,"kind")))
                        answers.addProperty(VocIntake.string(item,"item_id"),InquiryQuestion.payment(request,item));
                }
                event.addProperty("review_projection_version",investigation ? 4 : (answers.isEmpty()?2:3));
                if(!answers.isEmpty()) event.add("question_answers",answers);
            }
            if(WorkLedger.integer(record,"schema_version")==1) {record.addProperty("schema_version",2);record.add("progress_events",new JsonArray());}
            apply(record,event);record.getAsJsonArray("progress_events").add(event);
            record.addProperty("revision",WorkLedger.integer(record,"revision")+1);record.add("updated_at",event.get("at").deepCopy());
            validateRecord(record);persist(target,record);return record;
        }
    }
    static void persist(Path target,JsonObject record) throws Exception {
        Path pending=target.getParent().resolve(".pending-"+UUID.randomUUID()+".json");
        writeNewRecord(pending,record);
        Files.move(pending,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    }
    static void writeNewRecord(Path target,JsonObject record) throws Exception {
        byte[] bytes=(VocIntake.JSON.toJson(record)+"\n").getBytes(StandardCharsets.UTF_8);
        VocIntake.require(bytes.length<=131072,"업무 기록 한도 초과");
        try(FileChannel writer=FileChannel.open(target,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            ByteBuffer buffer=ByteBuffer.wrap(bytes);
            while(buffer.hasRemaining()) writer.write(buffer);
            writer.force(true);
        }
    }
    static JsonObject selected(JsonObject record,String workId) {
        for(JsonElement w:VocIntake.array(record,"works")) if(VocIntake.string(w.getAsJsonObject(),"work_id").equals(workId)) return w.getAsJsonObject();
        throw new IllegalArgumentException("연결된 담당 업무가 아님");
    }
    static void apply(JsonObject record,JsonObject event) {
        VocIntake.fields(event,event.has("question_answers")?new String[]{"event_id","type","at","work_id","run_id","data","review_projection_version","question_answers"}:event.has("review_projection_version")?new String[]{"event_id","type","at","work_id","run_id","data","review_projection_version"}:new String[]{"event_id","type","at","work_id","run_id","data"});if(event.has("question_answers")) VocIntake.require(event.has("review_projection_version"),"답변 투영 버전 누락");if(event.has("review_projection_version")) ReviewLedger.replyProjection(event);VocIntake.string(event,"event_id");VocIntake.string(event,"run_id");Instant.parse(VocIntake.string(event,"at"));
        JsonObject work=selected(record,VocIntake.string(event,"work_id")),data=VocIntake.object(event.get("data"));
        String type=VocIntake.string(event,"type");
        if(type.equals("RESUME_AFTER_REVIEW")) {ReviewLedger.apply(record,event);return;}
        if(!type.equals("ACCEPT_AND_START")) {
            JsonObject start=startEvent(record,VocIntake.string(event,"work_id"));
            VocIntake.require(start.get("run_id").equals(event.get("run_id")),"해당 업무를 인수한 실행이 아님");
            if(DepartmentTransfer.TYPES.containsValue(type)) {DepartmentTransfer.apply(record,work,type,data);return;}
            if(ReviewLedger.EVENTS.contains(type)) {ReviewLedger.apply(record,event);return;}
            if(type.equals("OBSERVATIONS_RECORDED")) {
                VocIntake.require(VocIntake.string(work,"execution_status").equals("INVESTIGATING"),"조사 중인 업무만 조회 근거를 기록");
                VocIntake.fields(data,"query_run_id","query_session_id","observations");VocIntake.string(data,"query_run_id");VocIntake.string(data,"query_session_id");
                JsonObject observations=VocIntake.object(data.get("observations"));
                VocIntake.require(VocIntake.string(observations,"kind").equals("OBSERVATIONS") && observations.get("cause").isJsonNull() && !NextAction.bool(observations,"resolved") && VocIntake.string(observations,"action_permission").equals("NONE"),"조회 관측값에 원인·해결·실행 허용을 섞지 않음");
                NextAction.route(startPolicy(start),observations);work.addProperty("execution_status","OBSERVATIONS_READY");return;
            }
            if(type.equals("NEXT_ACTION_RECORDED")) {
                VocIntake.require(VocIntake.string(work,"execution_status").equals("OBSERVATIONS_READY"),"현재 조회 근거를 기록한 뒤 판단 필요");
                VocIntake.fields(data,"session_id","proposal");VocIntake.string(data,"session_id");
                JsonObject observed=null;for(JsonElement old:record.getAsJsonArray("progress_events")) {
                    JsonObject e=old.getAsJsonObject();if(e.get("work_id").equals(event.get("work_id")) && VocIntake.string(e,"type").equals("OBSERVATIONS_RECORDED")) observed=e.getAsJsonObject("data").getAsJsonObject("observations");
                }
                NextAction.validate(VocIntake.string(event,"work_id"),startPolicy(start),observed,VocIntake.object(data.get("proposal")).toString());work.addProperty("execution_status","NEXT_ACTION_RECORDED");
                JsonObject peer=DepartmentWork.find(record,"PAYMENT_ISSUE");
                if(peer!=null && DepartmentWork.amountOnly(record) && DepartmentWork.consistent(data.getAsJsonObject("proposal")))
                    peer.addProperty("execution_status","PAYMENT_COMPARISON_VERIFIED");
                return;
            }
            if(type.equals("INTERRUPTED")) {
                VocIntake.fields(data,"code");VocIntake.string(data,"code");
                VocIntake.require(Set.of("INVESTIGATING","OBSERVATIONS_READY").contains(VocIntake.string(work,"execution_status")),"이미 끝난 판단을 중단 상태로 덮어쓰지 않음");
                work.addProperty("execution_status","INVESTIGATION_BLOCKED");return;
            }
            throw new IllegalArgumentException("지원하지 않는 업무 진행 이벤트");
        }
        VocIntake.require(VocIntake.string(event,"type").equals("ACCEPT_AND_START"),"지원하지 않는 업무 진행 이벤트");
        validatePolicy(record,VocIntake.string(event,"work_id"),data);
        VocIntake.require(VocIntake.string(work,"acceptance_status").equals("PENDING"),"이미 인수된 업무를 다시 시작하지 않음");
        work.addProperty("assignment_status","ASSIGNED");work.addProperty("acceptance_status","ACCEPTED");work.add("accepted_by",data.get("actor").deepCopy());
        work.add("accepted_at",event.get("at").deepCopy());work.add("responsible_role",work.get("assigned_team").deepCopy());work.addProperty("execution_status","INVESTIGATING");
        record.addProperty("state","WORK_IN_PROGRESS");
    }
    static JsonObject startEvent(JsonObject record,String workId) {
        JsonObject found=null;for(JsonElement old:VocIntake.array(record,"progress_events")) {JsonObject e=old.getAsJsonObject();if(VocIntake.string(e,"work_id").equals(workId) && Set.of("ACCEPT_AND_START","RESUME_AFTER_REVIEW").contains(VocIntake.string(e,"type"))) found=e;}
        VocIntake.require(found!=null,"업무 인수·시작 근거 없음");return found;
    }
    static JsonObject startPolicy(JsonObject event) {return VocIntake.string(event,"type").equals("RESUME_AFTER_REVIEW")?event.getAsJsonObject("data").getAsJsonObject("workflow_policy"):event.getAsJsonObject("data");}
    static void validatePolicy(JsonObject record,String workId,JsonObject policy) {
        VocIntake.fields(policy,"version","synthetic","actor","team","classification","order_id","store_id","automatic_acceptance","permissions","external_action_permission");
        VocIntake.string(policy,"version");
        VocIntake.require(policy.get("synthetic").isJsonPrimitive() && policy.getAsJsonPrimitive("synthetic").isBoolean() && policy.get("synthetic").getAsBoolean(),"합성 시험 정책만 허용");
        VocIntake.require(policy.get("automatic_acceptance").isJsonPrimitive() && policy.getAsJsonPrimitive("automatic_acceptance").isBoolean() && policy.get("automatic_acceptance").getAsBoolean(),"시험 조회 담당의 인수 허용 필요");
        JsonObject work=selected(record,workId);
        VocIntake.require(VocIntake.string(policy,"actor").equals("ORDER_READ_AGENT") && VocIntake.string(policy,"team").equals("ORDER_OPERATIONS") && (work.has("transfer") ? policy.get("team").equals(startPolicy(startEvent(record,workId)).get("team")) : policy.get("team").equals(work.get("assigned_team"))),"시험 인수 계정·담당 영역 불일치");
        VocIntake.require(VocIntake.string(policy,"classification").equals("ORDER_VISIBILITY") && policy.get("classification").equals(work.get("classification_code")),"담당 업무 적합성 불일치");
        VocIntake.require(policy.get("order_id").equals(record.getAsJsonObject("source_input").get("reported_order_id")),"정책 대상 주문 불일치");
        for(String key:List.of("order_id","store_id")) VocIntake.require(VocIntake.string(policy,key).matches("[A-Za-z0-9_-]{1,100}"),"시험 대상 식별자 형식 오류");
        JsonArray permissions=VocIntake.array(policy,"permissions");Set<String> values=new HashSet<>();for(JsonElement p:permissions) VocIntake.require(values.add(VocIntake.text(p)),"권한 중복");
        VocIntake.require(values.equals(Set.of("READ_ORIGINS","PROPOSE_NEXT_ACTION")) && VocIntake.string(policy,"external_action_permission").equals("NONE"),"조회·판단 제안 권한만 허용");
    }
    static void resetWork(JsonObject work,String owner) {
        if(work.remove("transfer")!=null) work.addProperty("assigned_team",VocIntake.ROUTES.get(VocIntake.string(work,"classification_code")));
        work.addProperty("assignment_status","ASSIGNED_PENDING_ACCEPTANCE");work.addProperty("acceptance_status","PENDING");
        for(String key:List.of("accepted_by","accepted_at")) work.add(key,JsonNull.INSTANCE);
        work.addProperty("responsible_role",owner);work.addProperty("execution_status","NOT_STARTED");
    }
    static void validateRecord(JsonObject record) {
        JsonObject base=record.deepCopy();JsonArray events=VocIntake.array(base,"progress_events");base.remove("progress_events");
        base.addProperty("schema_version",1);base.addProperty("revision",base.getAsJsonArray("proposal_evidence").size());base.addProperty("state","AWAITING_WORK_ACCEPTANCE");
        for(JsonElement w:VocIntake.array(base,"works")) resetWork(w.getAsJsonObject(),VocIntake.string(base,"responsible_role"));
        WorkLedger.validateRecord(base);Set<String> ids=new HashSet<>();base.add("progress_events",new JsonArray());
        for(JsonElement element:events) {JsonObject event=VocIntake.object(element);VocIntake.require(ids.add(VocIntake.string(event,"event_id")),"진행 이벤트 중복");apply(base,event);base.getAsJsonArray("progress_events").add(event);}
        VocIntake.require(base.get("works").equals(record.get("works")) && base.get("state").equals(record.get("state")),"인수·진행 상태와 근거 이벤트 불일치");
        VocIntake.require(WorkLedger.integer(record,"revision")==record.getAsJsonArray("proposal_evidence").size()+events.size(),"기록 버전과 진행 이력 수 불일치");
    }
}
