import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** 합성 실행 의도의 단일 로컬 장부. 외부 시스템의 중복 방지를 대신하지 않는다. */
public final class SafetyLedger {
    @FunctionalInterface interface Locked<T> {T use(JsonObject state,Path target) throws Exception;}
    static <T> T locked(Path directory,Locked<T> operation) throws Exception {
        Path root=directory.toAbsolutePath().normalize();VocIntake.require(!Files.isSymbolicLink(root),"실행 장부 외부 링크 금지");Files.createDirectories(root);root=root.toRealPath();
        Path target=root.resolve("state.json"),lockFile=root.resolve(".store.lock");
        VocIntake.require(!Files.isSymbolicLink(target) && !Files.isSymbolicLink(lockFile),"실행 기록/잠금 외부 링크 금지");
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"실행 장부 잠금 필요");JsonObject state;
            if(Files.exists(target)) state=Investigator.read(target);
            else {state=new JsonObject();state.addProperty("schema_version",1);state.addProperty("synthetic",true);state.addProperty("revision",0);state.add("events",new JsonArray());}
            validate(state);return operation.use(state,target);
        }
    }
    static void validate(JsonObject state) {
        VocIntake.fields(state,"schema_version","synthetic","revision","events");VocIntake.require(WorkLedger.integer(state,"schema_version")==1 && NextAction.bool(state,"synthetic"),"합성 실행 장부만 허용");
        VocIntake.require(state.get("events").isJsonArray(),"실행 이벤트 배열 필요");JsonArray events=state.getAsJsonArray("events");VocIntake.require(events.size()<=256,"로컬 실행 이력 한도 초과");VocIntake.require(WorkLedger.integer(state,"revision")==events.size(),"실행 장부 버전·이력 불일치");Set<String> ids=new HashSet<>(),keys=new HashSet<>();Map<String,JsonObject> actions=new HashMap<>();
        Map<String,JsonObject> controls=new HashMap<>(),dispatches=new HashMap<>();for(JsonElement raw:events) {JsonObject event=VocIntake.object(raw);VocIntake.fields(event,"event_id","type","at","data");VocIntake.require(ids.add(VocIntake.string(event,"event_id")),"실행 이벤트 중복");Instant.parse(VocIntake.string(event,"at"));
            String type=VocIntake.string(event,"type");JsonObject data=VocIntake.object(event.get("data"));
            if(Set.of("STOPPED","HANDOVER_REQUESTED","HANDOVER_ACCEPTED").contains(type)) {JsonObject target=data.getAsJsonObject("target");String scopeKey=ExecutionSafety.key(target);JsonObject s=controls.computeIfAbsent(scopeKey,k->emptyScope(target));applyControl(s,type,data);continue;}
            if(ResendLedger.EVENTS.contains(type)) {ResendLedger.apply(dispatches,actions,type,data);JsonObject entry=data.getAsJsonObject("entry"),s=controls.getOrDefault(VocIntake.string(entry,"operation_key"),emptyScope(entry.getAsJsonObject("target")));if(!type.equals("SEND_RESULT_OBSERVED")) VocIntake.require(!NextAction.bool(s,"stopped") && (s.get("handover").isJsonNull() || !VocIntake.string(s.getAsJsonObject("handover"),"status").equals("ACCEPTED")),"중지·사람 인수 뒤 새 송신 금지");continue;}
            VocIntake.require(Set.of("PREPARED","RECHECKED").contains(type),"지원하지 않는 실행 이력");ExecutionSafety.validateResult(data);String action=VocIntake.string(data,"action_id");
            JsonObject scope=controls.getOrDefault(VocIntake.string(data,"operation_key"),emptyScope(data.getAsJsonObject("target")));boolean held=NextAction.bool(scope,"stopped") || (!scope.get("handover").isJsonNull() && VocIntake.string(scope.getAsJsonObject("handover"),"status").equals("ACCEPTED"));VocIntake.require(VocIntake.string(data.getAsJsonObject("checks").getAsJsonObject("STOP_AND_HANDOVER_CHECK"),"state").equals(held?"BLOCKED":"PASS"),"중지·인계 이력과 검사 결과 불일치");
            if(type.equals("PREPARED")) {VocIntake.require(!actions.containsKey(action) && keys.add(VocIntake.string(data,"operation_key")+"."+VocIntake.string(data,"work_id")+"."+VocIntake.string(data,"decision_event_id")),"동일 실행 대상의 중복 준비");actions.put(action,data);}
            else {VocIntake.require(actions.containsKey(action),"준비되지 않은 실행의 재검사");JsonObject first=actions.get(action);for(String field:List.of("operation_key","inquiry_id","work_id","work_record","decision_event_id","target","intent")) VocIntake.require(first.get(field).equals(data.get(field)),"재검사로 원래 실행 대상·업무·의도 변경 금지");}
        }
    }
    static JsonObject preparation(JsonObject state, JsonObject context) {
        JsonObject found = null;
        for (JsonElement raw : state.getAsJsonArray("events")) {
            JsonObject event = raw.getAsJsonObject(), data = event.getAsJsonObject("data");
            if (!Set.of("PREPARED","RECHECKED").contains(VocIntake.string(event,"type"))) continue;
            if (List.of("inquiry_id","work_record","work_id","decision_event_id","target").stream()
                .allMatch(key -> context.get(key).equals(data.get(key)))) found = data;
        }
        return found == null ? null : found.deepCopy();
    }
    static JsonObject existing(JsonObject state,String operationKey) {
        JsonObject found=null;
        for (JsonElement raw : state.getAsJsonArray("events")) {
            JsonObject event=raw.getAsJsonObject(), data=event.getAsJsonObject("data");
            if (!Set.of("PREPARED","RECHECKED").contains(VocIntake.string(event,"type"))
                    || !operationKey.equals(VocIntake.string(data,"operation_key"))) continue;
            VocIntake.require(found==null || found.get("inquiry_id").equals(data.get("inquiry_id")),
                "여러 문의가 같은 조치를 요청했습니다. 해당 문의의 실행 번호로 조회하세요");
            found=data;
        }
        return found==null ? null : found.deepCopy();
    }
    static JsonObject emptyScope(JsonObject target) {
        JsonObject scope=new JsonObject();scope.add("target",target.deepCopy());scope.addProperty("stopped",false);scope.addProperty("responsible_role","ORDER_OPERATIONS");scope.add("handover",JsonNull.INSTANCE);
        return scope;
    }
    static void applyControl(JsonObject scope,String type,JsonObject data) {
        boolean stop=type.equals("STOPPED");if(stop) VocIntake.fields(data,"target","actor","reason","policy");else VocIntake.fields(data,"target","actor","reason","policy","request_id","to_actor");
        JsonObject target=data.getAsJsonObject("target"),policy=VocIntake.object(data.get("policy"));ExecutionSafety.key(target);String actor=VocIntake.string(data,"actor");VocIntake.require(VocIntake.string(data,"reason").length()<=2000,"범위 제어 사유 한도");
        ExecutionSafety.validateGrant(policy,target,actor,stop?"STOP_AUTOMATION":type.equals("HANDOVER_REQUESTED")?"REQUEST_HANDOVER":"ACCEPT_HANDOVER");
        if(stop) {VocIntake.require(!NextAction.bool(scope,"stopped"),"중지 상태 중복 이력");scope.addProperty("stopped",true);return;}
        String id=VocIntake.string(data,"request_id"),to=VocIntake.string(data,"to_actor");VocIntake.require(id.matches("[A-Za-z0-9_-]{1,100}") && to.matches("[A-Za-z0-9_-]{1,100}"),"인계 요청·대상 계정 형식 오류");
        if(type.equals("HANDOVER_REQUESTED")) {VocIntake.require(scope.get("handover").isJsonNull() && !actor.equals(to),"기존 인계 덮어쓰기·자기 인계 금지");JsonObject h=new JsonObject();h.addProperty("request_id",id);h.addProperty("requested_by",actor);h.addProperty("to_actor",to);h.addProperty("reason",VocIntake.string(data,"reason"));h.addProperty("status","PENDING");h.add("accepted_by",JsonNull.INSTANCE);h.add("acceptance_reason",JsonNull.INSTANCE);scope.add("handover",h);}
        else {VocIntake.require(!scope.get("handover").isJsonNull(),"먼저 범위 인계 요청 필요");JsonObject h=scope.getAsJsonObject("handover");VocIntake.require(VocIntake.string(h,"request_id").equals(id) && VocIntake.string(h,"to_actor").equals(actor) && actor.equals(to) && VocIntake.string(h,"status").equals("PENDING"),"요청받은 사람의 현재 인계 요청 인수만 허용");h.addProperty("status","ACCEPTED");h.addProperty("accepted_by",actor);h.addProperty("acceptance_reason",VocIntake.string(data,"reason"));scope.addProperty("responsible_role",actor);}
    }
    static JsonObject scope(JsonObject state,JsonObject target) {
        JsonObject scope=emptyScope(target);for(JsonElement raw:state.getAsJsonArray("events")) {JsonObject event=raw.getAsJsonObject(),data=event.getAsJsonObject("data");String type=VocIntake.string(event,"type");if(data.has("target") && data.get("target").equals(target) && Set.of("STOPPED","HANDOVER_REQUESTED","HANDOVER_ACCEPTED").contains(type)) applyControl(scope,type,data);}return scope;
    }
    static void append(JsonObject state,Path target,String type,JsonObject data) throws Exception {
        JsonObject event=new JsonObject();event.addProperty("event_id","SAFE-EVENT-"+UUID.randomUUID());event.addProperty("type",type);event.addProperty("at",Instant.now().toString());event.add("data",data.deepCopy());
        state.getAsJsonArray("events").add(event);state.addProperty("revision",state.getAsJsonArray("events").size());validate(state);WorkLifecycle.persist(target,state);
    }
}
