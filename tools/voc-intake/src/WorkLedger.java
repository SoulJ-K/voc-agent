import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 로컬 가상검증의 원접수·담당 업무 기록. 실제 담당 인수를 대신하지 않는다. */
public final class WorkLedger {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        try {
            if(args.length==1 && args[0].equals("--help")) {
                out.println("사용법: bash tools/voc-intake/assign.sh --run-dir 실행폴더 [--store-dir 업무기록폴더]");
                out.println("조회: bash tools/voc-intake/assign.sh --show 업무기록.json");
                out.println("로컬 업무 배정 기록만 생성합니다. 담당 인수·조사·외부 조치·발송은 하지 않습니다."); return 0;
            }
            Map<String,String> options=new HashMap<>();
            for(int i=0;i<args.length;i+=2) {
                VocIntake.require(Set.of("--run-dir","--store-dir","--show").contains(args[i]),"허용되지 않은 옵션: "+args[i]);
                VocIntake.require(i+1<args.length && !options.containsKey(args[i]),"옵션 값 누락 또는 중복"); options.put(args[i],args[i+1]);
            }
            if(options.containsKey("--show")) {
                VocIntake.require(options.size()==1,"조회와 기록 생성을 함께 실행할 수 없습니다.");
                Path file=Path.of(options.get("--show")); VocIntake.require(!Files.isSymbolicLink(file),"외부 링크 조회 금지");
                JsonObject record=VocIntake.parseObject(VocIntake.readSmall(file,131072)); validateRecord(record);
                out.println(VocIntake.JSON.toJson(record)); return 0;
            }
            VocIntake.require(options.containsKey("--run-dir"),"--run-dir에 검사 완료된 실행 폴더를 지정해 주세요.");
            String store=options.get("--store-dir");
            if(store==null) {
                String tool=System.getProperty("voc.tool.home"); VocIntake.require(tool!=null,"assign.sh로 실행하거나 --store-dir을 지정해 주세요.");
                store=Path.of(tool).resolve("work-records").toString();
            }
            Path file=assign(Path.of(options.get("--run-dir")),Path.of(store));
            JsonObject record=VocIntake.parseObject(VocIntake.readSmall(file,131072)); validateRecord(record);
            out.println("업무 기록 확인: 새 배정은 인수 대기이며, 기존 업무의 인수·진행 상태는 보존합니다.");
            out.println("INQUIRY_ID="+VocIntake.string(record,"inquiry_id"));
            for(JsonElement w:record.getAsJsonArray("works")) {
                out.println("WORK_ID="+VocIntake.string(w.getAsJsonObject(),"work_id"));
                out.println("WORK_STATE="+VocIntake.string(w.getAsJsonObject(),"execution_status"));
            }
            out.println("WORK_RECORD="+file.toAbsolutePath()); return 0;
        } catch(Exception e) {err.println("업무 기록 실패: "+e.getMessage()); return 1;}
    }
    static Path assign(Path runDirectory,Path store) throws Exception {
        JsonObject manifest=VocIntake.parseObject(VocIntake.readSmall(runDirectory.resolve("manifest.json"),65536));
        JsonObject input=VocIntake.validateInput(VocIntake.readSmall(runDirectory.resolve("input.json"),131072));
        validateManifest(manifest,input);
        JsonObject response=VocIntake.validateResponse(input,VocIntake.readSmall(runDirectory.resolve("response.json"),131072));
        Files.createDirectories(store); Path root=store.toRealPath();
        Path lockFile=root.resolve(".store.lock");
        VocIntake.require(!Files.isSymbolicLink(lockFile),"잠금 파일의 외부 링크는 허용하지 않습니다.");
        try(FileChannel channel=FileChannel.open(lockFile,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            FileLock lock=acquire(channel)) {
            VocIntake.require(lock.isValid(),"기록 잠금 확보 실패");
            return update(runDirectory,root,input,response,manifest);
        }
    }
    static FileLock acquire(FileChannel channel) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<deadline) {
            try {FileLock lock=channel.tryLock(); if(lock!=null) return lock;}
            catch(OverlappingFileLockException busy) { /* 같은 JVM의 다른 실행도 제한 시간 안에서 대기 */ }
            Thread.sleep(10);
        }
        throw new IOException("업무 기록이 사용 중입니다. 자동 재호출 없이 종료합니다.");
    }
    static Path update(Path runDirectory,Path store,JsonObject input,JsonObject response,JsonObject manifest) throws Exception {
        JsonArray identity=new JsonArray(); identity.add(input.get("source_system").getAsString()); identity.add(input.get("source_record_id").getAsString());
        String key=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(identity.toString().getBytes(StandardCharsets.UTF_8)));
        Path file=store.resolve("voc-"+key+".json");
        VocIntake.require(!Files.isSymbolicLink(file),"업무 기록의 외부 링크는 허용하지 않습니다.");
        JsonObject next=evidence(response,manifest,runDirectory),record;
        if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
            record=VocIntake.parseObject(VocIntake.readSmall(file,131072)); validateRecord(record);
            VocIntake.require(input.equals(record.get("source_input")),"같은 원접수 내용이 변경됐습니다. 기존 기록을 보존하고 판단이 필요합니다.");
            Set<String> oldCodes=new HashSet<>();
            for(JsonElement e:record.getAsJsonArray("works")) oldCodes.add(e.getAsJsonObject().get("classification_code").getAsString());
            VocIntake.require(oldCodes.equals(codes(response)),"담당 분류가 기존 기록과 다릅니다. 자동 재배정하지 않습니다.");
            VocIntake.require(DepartmentWork.amountOnly(record)==DepartmentWork.amountComparisonScope(response),
                "결제 신고의 확인 범위가 변경됐습니다. 기존 배정 근거를 보존합니다.");
            for(JsonElement e:record.getAsJsonArray("proposal_evidence")) {
                JsonObject old=e.getAsJsonObject();
                if(old.get("run_id").equals(next.get("run_id"))) {
                    VocIntake.require(old.get("session_id").equals(next.get("session_id")) && old.get("proposal").equals(next.get("proposal"))
                        && old.get("run_manifest").equals(next.get("run_manifest")),"같은 실행의 근거 변경을 감지했습니다.");
                    return file;
                }
                VocIntake.require(!old.get("session_id").equals(next.get("session_id")),"하나의 세션을 다른 실행으로 재등록할 수 없습니다.");
            }
            record.getAsJsonArray("proposal_evidence").add(next); String now=Instant.now().toString();
            record.addProperty("updated_at",now); record.addProperty("revision",integer(record,"revision")+1);
            record.getAsJsonArray("history").add(event("PROPOSAL_EVIDENCE_LINKED",manifest,now));
        } else record=createRecord(input,response,manifest,runDirectory);
        validateRecord(record);
        String json=VocIntake.JSON.toJson(record); VocIntake.require(json.getBytes(StandardCharsets.UTF_8).length<=131072,"로컬 기록 크기 한도입니다. 기존 기록을 보존합니다.");
        Path pending=store.resolve(".pending-"+UUID.randomUUID()+".json");
        try(FileChannel writer=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)) {
            ByteBuffer buffer=StandardCharsets.UTF_8.encode(json+"\n"); while(buffer.hasRemaining()) writer.write(buffer); writer.force(true);
        }
        Files.move(pending,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        return file;
    }
    static void validateManifest(JsonObject m,JsonObject input) {
        VocIntake.require(VocIntake.string(m,"state").equals("VALIDATED_PROPOSAL"),"검사·저장이 완료된 제안만 사용 가능");
        VocIntake.require(VocIntake.string(m,"scope").equals("CLASSIFICATION_PROPOSAL_ONLY"),"허용되지 않은 실행 범위");
        VocIntake.string(m,"run_id"); VocIntake.string(m,"session_id");
        VocIntake.require(integer(m,"client_exit_code")==0,"실패한 CLI 실행은 사용 불가");
        VocIntake.require(VocIntake.string(m,"voc_id").equals(VocIntake.string(input,"source_record_id")),"실행과 원접수 연결 불일치");
    }
    static int integer(JsonObject object,String key) {
        JsonElement e=object.get(key);
        VocIntake.require(e!=null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber(),"정수 필드 필요: "+key);
        try {return e.getAsBigDecimal().intValueExact();}
        catch(ArithmeticException invalid) {throw new IllegalArgumentException("정수 범위 오류: "+key,invalid);}
    }
    static Set<String> codes(JsonObject response) {
        Set<String> result=new HashSet<>();
        for(JsonElement e:response.getAsJsonArray("classifications")) result.add(e.getAsJsonObject().get("code").getAsString());
        return result;
    }
    static void validateRecord(JsonObject r) {
        if(integer(r,"schema_version")==2) {WorkLifecycle.validateRecord(r);return;}
        VocIntake.fields(r,"schema_version","revision","inquiry_id","source","source_input","state","responsible_role",
            "customer_response_status","resolution","created_at","updated_at","works","proposal_evidence","history");
        VocIntake.require(integer(r,"schema_version")==1,"지원하지 않는 업무 기록 버전");
        JsonObject input=VocIntake.validateInput(VocIntake.object(r.get("source_input")).toString());
        JsonObject source=VocIntake.object(r.get("source")); VocIntake.fields(source,"system","record_id");
        VocIntake.require(source.get("system").equals(input.get("source_system")) && source.get("record_id").equals(input.get("source_record_id")),"기록의 출처 연결 불일치");
        VocIntake.require(VocIntake.string(r,"state").equals("AWAITING_WORK_ACCEPTANCE"),"이 단계에서 변경할 수 없는 업무 상태입니다.");
        String owner=VocIntake.string(input,"intake_responsible_role"),inquiry=VocIntake.string(r,"inquiry_id");
        VocIntake.require(inquiry.matches("VOC-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),"잘못된 내부 VOC 번호");
        VocIntake.require(VocIntake.string(r,"responsible_role").equals(owner),"인수 전 접수 책임 보존 필요");
        VocIntake.require(VocIntake.string(r,"customer_response_status").equals("NOT_SENT") && r.get("resolution").isJsonNull(),"미해결·미발송 기록이어야 함");
        VocIntake.string(r,"created_at"); VocIntake.string(r,"updated_at");
        Set<String> workIds=new HashSet<>(),workCodes=new HashSet<>();
        for(JsonElement item:VocIntake.array(r,"works")) {
            JsonObject w=VocIntake.object(item);
            VocIntake.fields(w,"work_id","inquiry_id","classification_code","assigned_team","assignment_status","acceptance_status",
                "assigned_user","accepted_by","accepted_at","responsible_role","execution_status","action_permission","resolution","created_at");
            String code=VocIntake.string(w,"classification_code"),id=VocIntake.string(w,"work_id");
            VocIntake.require(id.startsWith("WORK-") && workIds.add(id) && workCodes.add(code),"담당 업무 식별·분류 중복");
            VocIntake.require(inquiry.equals(VocIntake.string(w,"inquiry_id")),"담당 업무의 원접수 연결 불일치");
            VocIntake.require(VocIntake.ROUTES.containsKey(code) && VocIntake.ROUTES.get(code).equals(VocIntake.string(w,"assigned_team")),"분류와 배정 팀 불일치");
            VocIntake.require(VocIntake.string(w,"assignment_status").equals("ASSIGNED_PENDING_ACCEPTANCE")
                && VocIntake.string(w,"acceptance_status").equals("PENDING"),"인수·진행 상태를 초기화하지 않습니다.");
            for(String key:List.of("assigned_user","accepted_by","accepted_at","resolution")) VocIntake.require(w.get(key).isJsonNull(),"인수·완료 주장 불가: "+key);
            VocIntake.require(VocIntake.string(w,"responsible_role").equals(owner),"인수 전 책임 변경 금지");
            VocIntake.require(VocIntake.string(w,"execution_status").equals("NOT_STARTED") && VocIntake.string(w,"action_permission").equals("NONE"),"조사·조치 실행을 주장할 수 없음");
            VocIntake.string(w,"created_at");
        }
        JsonArray evidence=VocIntake.array(r,"proposal_evidence"),history=VocIntake.array(r,"history");
        VocIntake.require(integer(r,"revision")==evidence.size() && history.size()==evidence.size(),"기록 버전과 근거·이력 수 불일치");
        Set<String> runIds=new HashSet<>(),sessions=new HashSet<>(),events=new HashSet<>();
        for(int i=0;i<evidence.size();i++) {
            JsonObject e=VocIntake.object(evidence.get(i)); VocIntake.fields(e,"run_id","session_id","run_directory","proposal","run_manifest");
            VocIntake.require(runIds.add(VocIntake.string(e,"run_id")) && sessions.add(VocIntake.string(e,"session_id")),"실행·세션 근거 중복");
            VocIntake.string(e,"run_directory"); JsonObject m=VocIntake.object(e.get("run_manifest")); validateManifest(m,input);
            VocIntake.require(e.get("run_id").equals(m.get("run_id")) && e.get("session_id").equals(m.get("session_id")),"실행 근거 연결 불일치");
            JsonObject p=VocIntake.validateResponse(input,VocIntake.object(e.get("proposal")).toString());
            VocIntake.require(workCodes.equals(codes(p)),"기록의 담당 업무와 판단 근거 불일치");
            JsonObject h=VocIntake.object(history.get(i)); VocIntake.fields(h,"event_id","type","at","run_id");
            VocIntake.require(events.add(VocIntake.string(h,"event_id")) && h.get("run_id").equals(e.get("run_id")),"이력 연결 불일치");
            VocIntake.require(VocIntake.string(h,"type").equals(i==0?"WORKS_CREATED":"PROPOSAL_EVIDENCE_LINKED"),"지원하지 않는 이력 유형");
            VocIntake.string(h,"at");
        }
    }
    static JsonObject createRecord(JsonObject input,JsonObject response,JsonObject manifest,Path runDirectory) {
        String now=Instant.now().toString(); JsonObject r=new JsonObject(); r.addProperty("schema_version",1); r.addProperty("revision",1);
        String inquiry="VOC-"+UUID.randomUUID(); r.addProperty("inquiry_id",inquiry);
        JsonObject source=new JsonObject(); source.add("system",input.get("source_system").deepCopy()); source.add("record_id",input.get("source_record_id").deepCopy());
        r.add("source",source); r.add("source_input",input.deepCopy()); r.addProperty("state","AWAITING_WORK_ACCEPTANCE");
        r.add("responsible_role",input.get("intake_responsible_role").deepCopy()); r.addProperty("customer_response_status","NOT_SENT"); r.add("resolution",JsonNull.INSTANCE);
        r.addProperty("created_at",now); r.addProperty("updated_at",now); JsonArray works=new JsonArray();
        for(JsonElement element:response.getAsJsonArray("classifications")) {
            String code=element.getAsJsonObject().get("code").getAsString(); JsonObject w=new JsonObject();
            w.addProperty("work_id","WORK-"+UUID.randomUUID()); w.addProperty("inquiry_id",inquiry); w.addProperty("classification_code",code);
            w.addProperty("assigned_team",VocIntake.ROUTES.get(code)); w.addProperty("assignment_status","ASSIGNED_PENDING_ACCEPTANCE"); w.addProperty("acceptance_status","PENDING");
            for(String key:List.of("assigned_user","accepted_by","accepted_at","resolution")) w.add(key,JsonNull.INSTANCE);
            w.add("responsible_role",input.get("intake_responsible_role").deepCopy()); w.addProperty("execution_status","NOT_STARTED"); w.addProperty("action_permission","NONE");
            w.addProperty("created_at",now); works.add(w);
        }
        r.add("works",works); JsonArray evidence=new JsonArray(); evidence.add(evidence(response,manifest,runDirectory)); r.add("proposal_evidence",evidence);
        JsonArray history=new JsonArray(); history.add(event("WORKS_CREATED",manifest,now)); r.add("history",history); return r;
    }
    static JsonObject evidence(JsonObject response,JsonObject manifest,Path directory) {
        JsonObject e=new JsonObject(); e.add("run_id",manifest.get("run_id").deepCopy()); e.add("session_id",manifest.get("session_id").deepCopy());
        e.addProperty("run_directory",directory.toAbsolutePath().normalize().toString()); e.add("proposal",response.deepCopy()); e.add("run_manifest",manifest.deepCopy()); return e;
    }
    static JsonObject event(String type,JsonObject manifest,String now) {
        JsonObject e=new JsonObject(); e.addProperty("event_id","EVENT-"+UUID.randomUUID()); e.addProperty("type",type);
        e.addProperty("at",now); e.add("run_id",manifest.get("run_id").deepCopy()); return e;
    }
}
