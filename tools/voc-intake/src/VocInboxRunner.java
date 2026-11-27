import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 고정 합성 feed → 기존 요청별 검토 연결. 실제 org 수집/쓰기는 제공하지 않는다. */
public final class VocInboxRunner {
    private final Path root;
    private final JsonObject config;
    private final String configDigest;
    private final VocIntake.Transport reviewTransport;

    /** 입력 거부만 cursor로 소비한다. 일반 예외·정책/장부 손상은 시스템 장애다. */
    static final class EventRejected extends IllegalArgumentException {
        private static final long serialVersionUID=1L;
        EventRejected(String message) {super(message);}
    }
    static void eventRequire(boolean condition,String message) {if(!condition) throw new EventRejected(message);}
    static void noLinks(Path path) {
        for(Path p=path.toAbsolutePath().normalize();p!=null;p=p.getParent()) VocIntake.require(!Files.isSymbolicLink(p),"경로의 심볼릭 링크 금지");
    }
    static Path scratchPath(Path path) throws Exception {
        Path p=path.toAbsolutePath().normalize(),scratch=Path.of(System.getenv("HERMES_HOME"),"cache","scratch").toRealPath();
        noLinks(p);VocIntake.require(p.startsWith(scratch) && !p.equals(scratch),"현재 프로필 scratch 하위만 실행 가능. 완료 증거 변경 금지");return p;
    }
    static JsonObject read(Path path) throws Exception {noLinks(path);return Investigator.read(path);}
    static String digest(JsonObject object) {return ReviewLedger.hash(object.toString());}
    static void create(Path file,JsonObject value) throws Exception {
        noLinks(file);byte[] bytes=(VocIntake.JSON.toJson(value)+"\n").getBytes(StandardCharsets.UTF_8);VocIntake.require(bytes.length<=131072,"수신 장부 한도");
        try(FileChannel c=FileChannel.open(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {ByteBuffer b=ByteBuffer.wrap(bytes);while(b.hasRemaining()) c.write(b);c.force(true);}
    }
    static void id(String value,String prefix) {VocIntake.require(value.matches(prefix+"[A-Za-z0-9]{12}"),"합성 계약은 검증된 15자리 식별자만 지원");}
    VocInboxRunner(Path registry,JsonObject trustedConfig) throws Exception {
        this(registry,trustedConfig,VocIntake::callHermes);
    }
    VocInboxRunner(Path registry,JsonObject trustedConfig,VocIntake.Transport trustedReviewTransport) throws Exception {
        reviewTransport=Objects.requireNonNull(trustedReviewTransport);
        config=trustedConfig.deepCopy();VocIntake.fields(config,"schema_version","synthetic","bindings");VocIntake.require(WorkLedger.integer(config,"schema_version")==1 && NextAction.bool(config,"synthetic"),"명시적 합성 수신 설정 필요");
        VocIntake.require(config.get("bindings").isJsonArray(),"고정 binding 배열 필요");JsonArray bindings=config.getAsJsonArray("bindings");VocIntake.require(bindings.size()<=20,"고정 합성 응답 시험범위 최대 20건. 빈 배열은 신규 Case source 전용");Set<String> scopes=new HashSet<>(),flows=new HashSet<>();
        for(JsonElement raw:bindings) {
            JsonObject b=raw.getAsJsonObject();VocIntake.fields(b,"org_id","case_id","workflow_directory","workflow_id","inquiry_id","work_id","request_id","request_version","item_id","creator_reviewers");
            id(VocIntake.string(b,"org_id"),"00D");id(VocIntake.string(b,"case_id"),"500");VocIntake.require(scopes.add(b.get("org_id")+":"+b.get("case_id")),"외부 문의 중복 설정");
            Path flow=scratchPath(Path.of(VocIntake.string(b,"workflow_directory")));VocIntake.require(flows.add(flow.toString()),"한 workflow를 여러 외부 Case로 연결 금지");
            for(String k:List.of("workflow_id","inquiry_id","work_id","request_id")) VocIntake.string(b,k);
            VocIntake.require(WorkLedger.integer(b,"request_version")>0 && Set.of("FILTER_REVIEW","AMOUNT_REVIEW","CURRENCY_REVIEW").contains(VocIntake.string(b,"item_id")),"지원되는 원래 검토 항목·버전 필요");
            JsonObject creators=VocIntake.object(b.get("creator_reviewers"));VocIntake.require(!creators.isEmpty() && creators.size()<=20,"고정 공급자 CreatedBy 매핑 필요");for(String key:creators.keySet()) {id(key,"005");VocIntake.string(creators,key);}
        }
        configDigest=digest(config);root=scratchPath(registry);for(JsonElement raw:bindings) {Path flow=Path.of(VocIntake.string(raw.getAsJsonObject(),"workflow_directory")).toAbsolutePath().normalize();VocIntake.require(!root.startsWith(flow) && !flow.startsWith(root),"수신 장부와 기존 workflow 소유 경계 분리 필요");}
        Files.createDirectories(root);Path meta=root.resolve("scope.json");if(!Files.exists(meta,LinkOption.NOFOLLOW_LINKS)) {JsonObject m=new JsonObject();m.addProperty("config_digest",configDigest);try {create(meta,m);}catch(FileAlreadyExistsException concurrent) { /* 아래에서 같은 범위인지 검사 */ }}
        JsonObject m=read(meta);VocIntake.fields(m,"config_digest");VocIntake.require(VocIntake.string(m,"config_digest").equals(configDigest),"기존 장부의 신뢰 범위/매핑 변경. 자동 이관 금지");
    }
    record Bound(Path flow,JsonObject binding,JsonObject state,JsonObject request,String actor) {}
    /** core가 부모 링크를 따라 읽기 전에 B의 bounded 로컬 업무 트리를 검사한다. */
    static void guardWorkflow(Path flow) throws Exception {
        noLinks(flow);try(var paths=Files.walk(flow)) {
            var entries=paths.iterator();int count=0;while(entries.hasNext()) {VocIntake.require(++count<=10000,"B workflow 경로 검사 한도");noLinks(entries.next());}
        }
        JsonObject s=VocWorkflow.load(flow);if(ScreenReview.connected(flow)) {JsonObject original=read(flow.resolve("human-request.json"));noLinks(Path.of(VocIntake.string(original,"evidence_record")));}else VocWorkflow.reviewRequest(flow,s);
    }
    JsonArray bindings() throws Exception {
        JsonArray values=config.getAsJsonArray("bindings").deepCopy();Path file=root.resolve("received-case-binding.json");
        if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS) && Files.exists(root.resolve("case-source.json"),LinkOption.NOFOLLOW_LINKS)) {
            JsonObject source=read(root.resolve("case-source.json")),scope=source.getAsJsonObject("scope");var originalScope=new SalesforceAdapter.Scope(VocIntake.string(scope,"org_id"),VocIntake.string(scope,"case_id"),NextAction.bool(scope,"approved_synthetic"),VocIntake.string(scope,"subject"),VocIntake.string(scope,"description"),VocIntake.string(scope,"order_id"));
            Path expected=scratchPath(Path.of(VocIntake.string(source,"adapter_registry"))).resolve(originalScope.key()).resolve("workflow");VocIntake.require(source.getAsJsonObject("creator_reviewers").isEmpty() || !ScreenReview.connected(expected),"기존 화면 요청의 수신 binding 유실. 범위 밖 이벤트로 소비하지 않습니다");
        }
        if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
            JsonObject saved=read(file),source=read(root.resolve("case-source.json"));VocIntake.fields(saved,"source_digest","binding");VocIntake.require(VocIntake.string(saved,"source_digest").equals(digest(source)),"수신된 요청 binding의 source 지문 손상");JsonObject b=VocIntake.object(saved.get("binding")),scope=source.getAsJsonObject("scope");
            VocIntake.fields(b,"org_id","case_id","workflow_directory","workflow_id","inquiry_id","work_id","request_id","request_version","item_id","creator_reviewers");
            var originalScope=new SalesforceAdapter.Scope(VocIntake.string(scope,"org_id"),VocIntake.string(scope,"case_id"),NextAction.bool(scope,"approved_synthetic"),VocIntake.string(scope,"subject"),VocIntake.string(scope,"description"),VocIntake.string(scope,"order_id"));
            Path expected=scratchPath(Path.of(VocIntake.string(source,"adapter_registry"))).resolve(originalScope.key()).resolve("workflow");
            VocIntake.require(VocIntake.string(b,"workflow_directory").equals(expected.toString()) && VocIntake.string(b,"org_id").equals(SalesforceAdapter.identity(originalScope.orgId(),"00D")) && VocIntake.string(b,"case_id").equals(SalesforceAdapter.identity(originalScope.caseId(),"500")) && b.get("creator_reviewers").equals(source.get("creator_reviewers")) && VocIntake.string(b,"item_id").equals("FILTER_REVIEW"),"수신된 binding의 원래 A source/담당자/항목 불일치");
            for(JsonElement raw:values) {JsonObject existing=raw.getAsJsonObject();VocIntake.require(!existing.get("org_id").equals(b.get("org_id")) || !existing.get("case_id").equals(b.get("case_id")),"고정 binding과 자동 수신 binding 중복. 자동 대체 금지");}VocIntake.require(values.size()<20,"자동 연결 포함 응답 binding 최대 20건");values.add(b.deepCopy());
        }return values;
    }
    Bound validate(JsonObject event) throws Exception {
        JsonArray trustedBindings=bindings();JsonObject b=null;String type;
        try {
            type=VocIntake.string(event,"type");VocIntake.fields(event,type.equals("REPLY")?new String[]{"type","synthetic","org_id","case_id","comment_id","created_by_id","workflow_id","inquiry_id","work_id","request_id","request_version","item_id","reply"}:new String[]{"type","synthetic","org_id","case_id","comment_id","created_by_id","workflow_id","inquiry_id","work_id","request_id","request_version","item_id"});
            eventRequire(Set.of("REPLY","ACCEPT_REVIEW","INQUIRY_REFERENCE").contains(type) && NextAction.bool(event,"synthetic"),"명시적 합성 이벤트만 허용");id(VocIntake.string(event,"comment_id"),"00a");id(VocIntake.string(event,"created_by_id"),"005");
            for(JsonElement raw:trustedBindings) {JsonObject candidate=raw.getAsJsonObject();if(candidate.get("org_id").equals(event.get("org_id")) && candidate.get("case_id").equals(event.get("case_id"))) b=candidate;}
            eventRequire(b!=null,"고정 시험 범위 밖 org/Case");for(String key:List.of("workflow_id","inquiry_id","work_id","request_id","request_version","item_id")) eventRequire(b.get(key).equals(event.get(key)),"외부 이벤트의 원래 문의/요청/버전/항목 불일치: "+key);
            eventRequire(b.getAsJsonObject("creator_reviewers").has(VocIntake.string(event,"created_by_id")),"신뢰 설정에 없는 공급자 CreatedById");
        } catch(EventRejected rejected) {throw rejected;}catch(IllegalArgumentException malformed) {throw new EventRejected("이벤트 형식 오류: "+malformed.getMessage());}
        Path flow=scratchPath(Path.of(VocIntake.string(b,"workflow_directory")));guardWorkflow(flow);JsonObject state=VocWorkflow.load(flow);
        // 로컬 저장소/정책 검사 장애는 bad event로 바꾸지 않는다.
        VocIntake.require(VocWorkflow.digest(flow.resolve("input.json")).equals(VocIntake.string(state,"input_digest")) && VocWorkflow.digest(flow.resolve("config.json")).equals(VocIntake.string(state,"config_digest")),"현재 workflow 입력/설정 지문 불일치");
        JsonObject request=VocWorkflow.requestById(flow,state,b.get("request_id"));VocIntake.require(state.get("workflow_id").equals(b.get("workflow_id")),"신뢰 연결과 현재 workflow 불일치");for(String key:List.of("inquiry_id","work_id","request_id")) VocIntake.require(request.get(key).equals(b.get(key)),"신뢰 연결과 현재 요청 불일치: "+key);ReviewLedger.findItem(request,VocIntake.string(b,"item_id"));
        VocIntake.require(WorkLedger.integer(request,"version")==WorkLedger.integer(b,"request_version"),"신뢰 연결의 요청 버전 변경. 자동 이관 금지");
        String actor=VocIntake.string(b.getAsJsonObject("creator_reviewers"),VocIntake.string(event,"created_by_id"));VocWorkflow.reviewPolicy(flow,state);
        // 정책의 구조·scope는 위에서 검증 완료. 현재 검토자 권한 거부와 검사 자체 장애를 구분한다.
        try {VocWorkflow.validateReviewActor(flow,state,request,actor,type.equals("ACCEPT_REVIEW")?"ACCEPT_REVIEW":"RESPOND_REVIEW",type.equals("REPLY")?VocIntake.object(event.get("reply")):null);}
        catch(IllegalArgumentException refused) {throw new EventRejected("현재 검토 권한/응답 거부: "+refused.getMessage());}
        return new Bound(flow,b,state,request,actor);
    }
    static JsonObject result(String status) {JsonObject r=new JsonObject();r.addProperty("status",status);r.addProperty("actual_salesforce_response_status","NOT_CONNECTED_SYNTHETIC_FEED_ONLY");r.addProperty("actual_employee_authentication","NOT_VERIFIED");return r;}
    /** A의 실제 수신 API를 호출하되 Reader는 로컬 명시적 합성 원문으로 고정한다. SfReader를 받지 않는다. */
    static final class SyntheticCaseSource {
        final SalesforceAdapter.Scope scope;
        private final Path registry,template,workflowConfig,tool;
        private final JsonObject original,creatorReviewers;
        private final VocIntake.Transport replay;
        SyntheticCaseSource(Path registry,SalesforceAdapter.Scope scope,JsonObject syntheticRecord,Path template,Path workflowConfig,Path tool,VocIntake.Transport syntheticReplay) throws Exception {
            this(registry,scope,syntheticRecord,template,workflowConfig,tool,syntheticReplay,new JsonObject());
        }
        SyntheticCaseSource(Path registry,SalesforceAdapter.Scope scope,JsonObject syntheticRecord,Path template,Path workflowConfig,Path tool,VocIntake.Transport syntheticReplay,JsonObject trustedCreatorReviewers) throws Exception {
            this.registry=scratchPath(registry);this.scope=Objects.requireNonNull(scope);this.original=syntheticRecord.deepCopy();this.template=scratchPath(template);this.workflowConfig=scratchPath(workflowConfig);this.tool=tool.toAbsolutePath().normalize();noLinks(this.tool);this.replay=Objects.requireNonNull(syntheticReplay);
            creatorReviewers=trustedCreatorReviewers.deepCopy();VocIntake.require(creatorReviewers.size()<=20,"고정 공급자 reviewer 매핑 한도");for(String creator:creatorReviewers.keySet()) {id(creator,"005");VocIntake.string(creatorReviewers,creator);}
            VocIntake.require(scope.approvedSynthetic(),"고정 합성 Case 선언 필요. 실제 조회 승인 아님");SalesforceAdapter.checkedSource(scope,reader());
        }
        private SalesforceAdapter.Reader reader() {
            return new SalesforceAdapter.Reader() {
                public JsonObject organization() {JsonObject org=new JsonObject();org.addProperty("Id",scope.orgId());org.addProperty("OrganizationType","Developer Edition");org.addProperty("IsSandbox",false);return org;}
                public JsonObject caseRecord(String id) {VocIntake.require(scope.caseId().equals(id),"고정 합성 Case 이외 조회 금지");return original.deepCopy();}
            };
        }
        JsonObject descriptor() throws Exception {JsonObject d=new JsonObject();d.add("scope",scope.json());d.add("synthetic_record",original.deepCopy());d.add("creator_reviewers",creatorReviewers.deepCopy());d.addProperty("adapter_registry",registry.toString());d.addProperty("template",template.toString());d.addProperty("template_digest",VocWorkflow.digest(template));d.addProperty("workflow_config",workflowConfig.toString());d.addProperty("config_digest",VocWorkflow.digest(workflowConfig));d.addProperty("tool",tool.toString());return d;}
        Path receive() throws Exception {return new SalesforceAdapter(registry,scope,reader()).receive(template,workflowConfig,tool,replay);}
    }
    void bindReceivedCase(Path flow,SyntheticCaseSource source,JsonObject descriptor) throws Exception {
        bindReceivedCase(flow,source.scope,source.creatorReviewers,descriptor);
    }
    void bindReceivedCase(Path flow,SalesforceAdapter.Scope scope,JsonObject creators,JsonObject descriptor) throws Exception {
        VocIntake.require(!root.startsWith(flow) && !flow.startsWith(root),"A workflow와 B 수신 장부 소유 경계 충돌");if(creators.isEmpty() || !ScreenReview.connected(flow)) return;
        JsonObject state=VocWorkflow.load(flow),request=ScreenReview.request(flow,state),b=new JsonObject();b.addProperty("org_id",SalesforceAdapter.identity(scope.orgId(),"00D"));b.addProperty("case_id",SalesforceAdapter.identity(scope.caseId(),"500"));b.addProperty("workflow_directory",flow.toString());for(String k:List.of("workflow_id","inquiry_id","work_id")) b.add(k,state.get(k).deepCopy());b.add("request_id",request.get("request_id").deepCopy());b.add("request_version",request.get("version").deepCopy());b.addProperty("item_id","FILTER_REVIEW");b.add("creator_reviewers",creators.deepCopy());
        JsonObject saved=new JsonObject();saved.addProperty("source_digest",digest(descriptor));saved.add("binding",b);Path file=root.resolve("received-case-binding.json");if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(file).equals(saved),"이미 수신한 요청의 원래 binding 변경. 자동 이관 금지");else create(file,saved);bindings();
    }
    JsonObject receiveCase(JsonObject event,SyntheticCaseSource source) throws Exception {
        VocIntake.require(source!=null,"CASE_RECEIVE에는 신뢰된 고정 합성 source가 필요. 실제 Salesforce 자동수신 미연결");
        try {VocIntake.fields(event,"type","synthetic","org_id","case_id","event_id");eventRequire(VocIntake.string(event,"type").equals("CASE_RECEIVE") && NextAction.bool(event,"synthetic"),"명시적 합성 문의 이벤트 필요");eventRequire(VocIntake.string(event,"org_id").equals(source.scope.orgId()) && VocIntake.string(event,"case_id").equals(source.scope.caseId()),"사전 지정 합성 Case scope 불일치");eventRequire(VocIntake.string(event,"event_id").matches("[A-Za-z0-9_-]{1,100}"),"합성 배달 이벤트 번호 형식 오류");}catch(EventRejected rejected) {throw rejected;}catch(IllegalArgumentException malformed) {throw new EventRejected("문의 이벤트 형식 오류: "+malformed.getMessage());}
        noLinks(root.resolve(".receive.lock"));try(FileChannel c=FileChannel.open(root.resolve(".receive.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"문의 이벤트 수신 잠금 필요");JsonObject descriptor=source.descriptor();Path sourceFile=root.resolve("case-source.json");if(!Files.exists(sourceFile,LinkOption.NOFOLLOW_LINKS)) create(sourceFile,descriptor);else VocIntake.require(read(sourceFile).equals(descriptor),"고정 합성 Case source 변경. 자동 재시작 금지");
            String key="case-"+ReviewLedger.hash(source.scope.key()+":"+VocIntake.string(event,"event_id"));Path intent=root.resolve(key+".intent.json"),file=root.resolve(key+".result.json");noLinks(intent);noLinks(file);
            if(Files.exists(intent,LinkOption.NOFOLLOW_LINKS)) {JsonObject prior=read(intent);VocIntake.fields(prior,"event","source_digest");VocIntake.require(VocIntake.string(prior,"source_digest").equals(digest(descriptor)),"문의 이벤트 source 지문 변경");eventRequire(prior.get("event").equals(event),"동일 문의 이벤트 ID 내용 변경");if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS)) return result("UNKNOWN_NO_RETRY");JsonObject saved=read(file);VocIntake.fields(saved,"status","actual_salesforce_response_status","actual_employee_authentication","source_digest","receipt");VocIntake.require(VocIntake.string(saved,"source_digest").equals(digest(descriptor)) && Set.of("APPLIED","UNKNOWN_NO_RETRY").contains(VocIntake.string(saved,"status")),"문의 이벤트 결과 장부 손상");JsonObject ack=result(VocIntake.string(saved,"status").equals("APPLIED")?"DUPLICATE":"UNKNOWN_NO_RETRY");ack.add("receipt",saved.get("receipt").deepCopy());return ack;}
            VocIntake.require(!Files.exists(file,LinkOption.NOFOLLOW_LINKS),"의도 없는 문의 이벤트 결과");JsonObject started=new JsonObject();started.add("event",event.deepCopy());started.addProperty("source_digest",digest(descriptor));create(intent,started);JsonObject complete;
            try {Path flow=source.receive();bindReceivedCase(flow,source,descriptor);JsonObject receipt=new JsonObject();receipt.addProperty("workflow_directory",flow.toString());receipt.addProperty("start_ledger_owner","SalesforceAdapter");receipt.addProperty("scope","SYNTHETIC_READER_EXISTING_ENGINE_NOT_ACTUAL_SALESFORCE");complete=result("APPLIED");complete.add("receipt",receipt);}catch(Exception uncertain) {complete=result("UNKNOWN_NO_RETRY");JsonObject receipt=new JsonObject();receipt.addProperty("reason",uncertain.getClass().getSimpleName()+": "+uncertain.getMessage());complete.add("receipt",receipt);}
            complete.addProperty("source_digest",digest(descriptor));create(file,complete);return complete;
        }
    }
    String key(JsonObject event) {JsonArray key=new JsonArray();for(String k:List.of("org_id","case_id","comment_id")) key.add(event.get(k).deepCopy());return ReviewLedger.hash(key.toString());}
    JsonObject receive(JsonObject event) throws Exception {
        noLinks(root);noLinks(root.resolve(".receive.lock"));try(FileChannel c=FileChannel.open(root.resolve(".receive.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"수신 잠금 필요");String key;
            // 신원/본문의 전체 검증 전에 최소 외부 식별자로 불명 장부부터 확인한다.
            try {id(VocIntake.string(event,"org_id"),"00D");id(VocIntake.string(event,"case_id"),"500");id(VocIntake.string(event,"comment_id"),"00a");key=key(event);}catch(IllegalArgumentException | IllegalStateException malformed) {throw new EventRejected("수신 외부 식별자 형식 오류");}
            Path intent=root.resolve(key+".intent.json"),result=root.resolve(key+".result.json");noLinks(intent);noLinks(result);JsonObject old=null,saved=null;
            if(Files.exists(intent,LinkOption.NOFOLLOW_LINKS)) {
                old=read(intent);VocIntake.fields(old,"config_digest","event_digest","event");JsonObject original=VocIntake.object(old.get("event"));VocIntake.require(VocIntake.string(old,"config_digest").equals(configDigest) && VocIntake.string(old,"event_digest").equals(digest(original)) && key(original).equals(key),"수신 의도 장부 손상");
                if(!Files.exists(result,LinkOption.NOFOLLOW_LINKS)) return result("UNKNOWN_NO_RETRY");saved=read(result);VocIntake.fields(saved,"status","actual_salesforce_response_status","actual_employee_authentication","config_digest","event_digest","receipt");VocIntake.require(VocIntake.string(saved,"config_digest").equals(configDigest) && VocIntake.string(saved,"event_digest").equals(VocIntake.string(old,"event_digest")) && Set.of("APPLIED","UNKNOWN_NO_RETRY").contains(VocIntake.string(saved,"status")),"수신 결과 장부 손상");VocIntake.object(saved.get("receipt"));
                if(VocIntake.string(saved,"status").equals("UNKNOWN_NO_RETRY")) return result("UNKNOWN_NO_RETRY");
            }else VocIntake.require(!Files.exists(result,LinkOption.NOFOLLOW_LINKS),"의도 없는 결과 기록. 재실행 보류");
            // 확정 결과 또는 새 이벤트만 현재 권한/본문 검사로 진행한다.
            Bound bound=validate(event);String eventDigest=digest(event);
            if(old!=null) {
                eventRequire(old.getAsJsonObject("event").equals(event),"같은 외부 댓글 ID의 본문/신원 변경 금지");JsonObject ack=result("DUPLICATE");ack.add("receipt",saved.get("receipt").deepCopy());return ack;
            }
            VocIntake.require(!Files.exists(result,LinkOption.NOFOLLOW_LINKS),"의도 없는 결과 기록. 재실행 보류");JsonObject started=new JsonObject();started.addProperty("config_digest",configDigest);started.addProperty("event_digest",eventDigest);started.add("event",event.deepCopy());create(intent,started);
            JsonObject completed;
            try {
                JsonObject receipt=switch(VocIntake.string(event,"type")) {
                    case "REPLY" -> VocWorkflow.handleReview(bound.flow(),bound.actor(),event.getAsJsonObject("reply"),Path.of(System.getProperty("voc.tool.home","tools/voc-intake")).toAbsolutePath(),reviewTransport);
                    case "ACCEPT_REVIEW" -> VocWorkflow.acceptReview(bound.flow(),bound.actor(),event.get("request_id"));
                    case "INQUIRY_REFERENCE" -> VocWorkflow.show(bound.flow());
                    default -> throw new IllegalStateException("검사된 이벤트 종류 변경");
                };completed=result("APPLIED");completed.add("receipt",receipt);
            } catch(Exception uncertain) {completed=result("UNKNOWN_NO_RETRY");JsonObject receipt=new JsonObject();receipt.addProperty("reason",uncertain.getClass().getSimpleName()+": "+uncertain.getMessage());completed.add("receipt",receipt);}
            completed.addProperty("config_digest",configDigest);completed.addProperty("event_digest",eventDigest);create(result,completed);return completed;
        }
    }
    JsonObject run(Path source,int maxEvents,long runtimeMs,long intervalMs,Instant deadline,Path stopFile) throws Exception {
        return run(source,maxEvents,runtimeMs,intervalMs,deadline,stopFile,null);
    }
    JsonObject run(Path source,int maxEvents,long runtimeMs,long intervalMs,Instant deadline,Path stopFile,SyntheticCaseSource caseSource) throws Exception {
        VocIntake.require(maxEvents>=1 && maxEvents<=1000 && runtimeMs>=1 && runtimeMs<=Duration.ofHours(3).toMillis() && intervalMs>=1 && intervalMs<=60000,"유한 max-events/runtime/interval 범위 오류");
        VocIntake.require(!deadline.isAfter(Instant.now().plus(Duration.ofHours(3))),"유한 deadline 최대3시간 초과");Path inbox=scratchPath(source),stop=scratchPath(stopFile);VocIntake.require(!inbox.startsWith(root) && !stop.startsWith(root),"feed/stop과 수신 장부 분리 필요");
        noLinks(root.resolve(".cursor.lock"));try(FileChannel c=FileChannel.open(root.resolve(".cursor.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"cursor 잠금 필요");Path cursorFile=root.resolve("cursor.json");JsonObject cursor;
            if(Files.exists(cursorFile,LinkOption.NOFOLLOW_LINKS)) {cursor=read(cursorFile);VocIntake.fields(cursor,"source","config_digest","cursor","prefix_digest");VocIntake.require(VocIntake.string(cursor,"source").equals(inbox.toString()) && VocIntake.string(cursor,"config_digest").equals(configDigest),"기존 cursor의 feed/설정 변경 금지");}else {cursor=new JsonObject();cursor.addProperty("source",inbox.toString());cursor.addProperty("config_digest",configDigest);cursor.addProperty("cursor",0);cursor.addProperty("prefix_digest",ReviewLedger.hash(""));}
            int position=WorkLedger.integer(cursor,"cursor"),consumed=0,rejected=0;VocIntake.require(position>=0 && position<=10000,"cursor 범위 손상");long started=System.nanoTime();String exit="MAX_EVENTS",reason=null;
            while(consumed<maxEvents) {
                if(!Instant.now().isBefore(deadline)) {exit="DEADLINE";break;}if(Duration.ofNanos(System.nanoTime()-started).toMillis()>=runtimeMs) {exit="MAX_RUNTIME";break;}noLinks(stop);if(Files.exists(stop,LinkOption.NOFOLLOW_LINKS)) {exit="STOP";break;}
                noLinks(inbox);String text=VocIntake.readSmall(inbox,2097152);int complete=text.lastIndexOf('\n')+1;String prefix=text.substring(0,complete);String[] lines=prefix.isEmpty()?new String[0]:prefix.split("\n",-1);int total=lines.length==0?0:lines.length-1;VocIntake.require(total<=10000 && position<=total,"feed 축소/cursor 범위 변경");StringBuilder used=new StringBuilder();for(int i=0;i<position;i++) used.append(lines[i]).append('\n');VocIntake.require(ReviewLedger.hash(used.toString()).equals(VocIntake.string(cursor,"prefix_digest")),"이미 소비한 feed prefix 변경. 자동 건너뛰기 금지");
                if(position==total) {long remain=runtimeMs-Duration.ofNanos(System.nanoTime()-started).toMillis();long until=Duration.between(Instant.now(),deadline).toMillis();if(remain>0 && until>0) Thread.sleep(Math.min(intervalMs,Math.min(remain,until)));continue;}
                String line=lines[position];try {
                    JsonObject event;try {VocIntake.require(line.getBytes(StandardCharsets.UTF_8).length<=32768,"합성 이벤트 32KiB 한도");event=VocIntake.parseObject(line);}catch(IllegalArgumentException malformed) {throw new EventRejected("합성 feed JSON 오류: "+malformed.getMessage());}
                    JsonObject ack=event.has("type") && event.get("type").equals(new JsonPrimitive("CASE_RECEIVE"))?receiveCase(event,caseSource):receive(event);if(VocIntake.string(ack,"status").equals("UNKNOWN_NO_RETRY")) {exit="HELD_SYSTEM_OR_UNKNOWN";reason="수신 의도 이후 결과 불명. 자동 재호출/영구 스킵 금지";break;}
                }catch(EventRejected refused) {
                    JsonObject rejection=new JsonObject();rejection.addProperty("line",position);rejection.addProperty("line_digest",ReviewLedger.hash(line));rejection.addProperty("reason",refused.getMessage());Path record=root.resolve("rejected-"+position+"-"+ReviewLedger.hash(line)+".json");if(!Files.exists(record,LinkOption.NOFOLLOW_LINKS)) create(record,rejection);else VocIntake.require(read(record).equals(rejection),"거부 기록 불일치");rejected++;
                }catch(Exception system) {exit="HELD_SYSTEM_OR_UNKNOWN";reason=system.getClass().getSimpleName()+": "+system.getMessage();break;}
                used.append(line).append('\n');position++;consumed++;cursor.addProperty("cursor",position);cursor.addProperty("prefix_digest",ReviewLedger.hash(used.toString()));noLinks(cursorFile);WorkLifecycle.persist(cursorFile,cursor);
            }
            JsonObject report=result(exit);report.addProperty("consumed",consumed);report.addProperty("rejected",rejected);report.addProperty("cursor",position);report.addProperty("source",inbox.toString());report.addProperty("workflow_start_status",caseSource==null?"NOT_CALLED_EXISTING_WORKFLOW_REFERENCE_ONLY":"SYNTHETIC_CASE_SOURCE_DELEGATES_START_TO_SALESFORCE_ADAPTER");if(reason!=null) report.addProperty("reason",reason);return report;
        }
    }
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {out.println("합성 파일 수신만 지원. 실제 Salesforce 수신·인증 아님.\nrun --config 설정.json --registry 새장부 --inbox 합성.jsonl --max-events 20 --max-runtime-ms 60000 --interval-ms 1000 --deadline <승인된-유한-시각> --stop-file STOP\n모든 실행 경로는 현재 HERMES_HOME/cache/scratch 하위. 기존 요청 종류에 따라 ScreenReview 또는 HumanReview를 재사용합니다. 금액/통화 완료보고의 필수조건 검증 통과 후에는 기존 읽기전용 조사 AI가 호출될 수 있습니다. 기본 transport는 실제 Hermes이며 시험은 명시 합성 transport를 주입합니다. 새 문의 start/주문 POST/고객발송/종결은 응답 처리에서 실행하지 않습니다.");return 0;}
        try {VocIntake.require(args.length>0 && args[0].equals("run"),"run 명령 필요");Set<String> allowed=Set.of("--config","--registry","--inbox","--max-events","--max-runtime-ms","--interval-ms","--deadline","--stop-file");Map<String,String> options=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !options.containsKey(args[i]),"옵션 누락/중복/미지원");options.put(args[i],args[i+1]);}VocIntake.require(options.keySet().equals(allowed),"유한 운전의 모든 옵션 필요");VocInboxRunner runner=new VocInboxRunner(Path.of(options.get("--registry")),read(scratchPath(Path.of(options.get("--config")))));JsonObject report=runner.run(Path.of(options.get("--inbox")),Integer.parseInt(options.get("--max-events")),Long.parseLong(options.get("--max-runtime-ms")),Long.parseLong(options.get("--interval-ms")),Instant.parse(options.get("--deadline")),Path.of(options.get("--stop-file")));out.println(VocIntake.JSON.toJson(report));return VocIntake.string(report,"status").startsWith("HELD")?2:0;
        }catch(Exception failure) {err.println("합성 inbox 중단: "+failure.getClass().getSimpleName()+": "+failure.getMessage());return 1;}
    }
}
