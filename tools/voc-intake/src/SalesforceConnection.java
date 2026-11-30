import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** 한 합성 Case의 앞뒤 연결. 실제 Salesforce/인증/새 라이브 AI 경로는 제공하지 않는다. */
public final class SalesforceConnection {
    static final String API="/services/data/v65.0/";
    private final Path registry;
    private final Scope scope;
    SalesforceConnection(Path trustedRegistry,Scope trustedScope) {
        registry=trustedRegistry.toAbsolutePath().normalize();safe(registry);scope=Objects.requireNonNull(trustedScope);
    }
    record Scope(String endpoint,String orgId,String caseId,boolean syntheticContract) {
        Scope {
            VocIntake.require(syntheticContract,"실자료를 합성 입력으로 바꿀 수 없습니다. 합성 계약만 허용");
            // 15자리 합성 ID만 받는다. 18자리 별칭으로 중복 장부를 만드는 경로도 열지 않는다.
            VocIntake.require(orgId.matches("00D[A-Za-z0-9]{12}") && caseId.matches("500[A-Za-z0-9]{12}"),"합성 org/Case ID 형식 오류");
            URI u=URI.create(endpoint);
            VocIntake.require(u.getScheme().equals("http") && "127.0.0.1".equals(u.getHost()) && u.getPort()>0
                && u.getRawUserInfo()==null && u.getRawQuery()==null && u.getRawFragment()==null && u.getRawPath().isEmpty(),
                "실제 org 통신 차단: 정확한 루프백 계약 endpoint만 허용");
        }
        String key() {return "salesforce-"+orgId+"-"+caseId;}
    }
    @FunctionalInterface interface Locked<T> {T run(Path entry) throws Exception;}
    private <T> T locked(Locked<T> action) throws Exception {
        Path root=registry;safe(root);Files.createDirectories(root);Path entry=root.resolve(scope.key());safe(entry);Files.createDirectories(entry);
        Path lockPath=entry.resolve(".connection.lock");safe(lockPath);
        try(FileChannel channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"연결 잠금 필요");return action.run(entry);
        }
    }
    static void safe(Path p) {
        for(Path q=p.toAbsolutePath().normalize();q!=null;q=q.getParent()) VocIntake.require(!Files.isSymbolicLink(q),"연결 경로 링크 금지");
    }
    static JsonObject read(Path p) throws Exception {safe(p);return VocIntake.parseObject(VocIntake.readSmall(p,131072));}
    static void save(Path entry,String name,JsonObject value) throws Exception {Path p=entry.resolve(name);safe(p);WorkLifecycle.persist(p,value);}
    static JsonObject http(Scope scope,String method,String resource,JsonObject body) throws Exception {
        VocIntake.require(Set.of("GET","POST").contains(method) && resource.startsWith(API),"허용되지 않은 계약 요청");
        var builder=HttpRequest.newBuilder(URI.create(scope.endpoint()+resource)).timeout(Duration.ofSeconds(5)).header("Accept","application/json");
        if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body.toString(),StandardCharsets.UTF_8));
        // OS 프록시·리다이렉트·자격증명 공급자를 쓰지 않는다. 토큰 입력/API 자체가 없다.
        try(var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER)
            .proxy(new ProxySelector() {
                public List<Proxy> select(URI uri) {return List.of(Proxy.NO_PROXY);}
                public void connectFailed(URI uri,SocketAddress address,java.io.IOException error) { /* 재시도 없음 */ }
            }).build()) {
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());
            try(var stream=response.body()) {
                byte[] bytes=stream.readNBytes(131073);VocIntake.require(bytes.length<=131072,"계약 응답 크기 초과");
                VocIntake.require(response.statusCode()==(method.equals("POST")?201:200),"CRM 계약 HTTP 응답 실패: "+response.statusCode());
                return VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
            }
        }
    }
    static JsonObject source(Scope scope) throws Exception {
        JsonObject org=http(scope,"GET",API+"sobjects/Organization/"+scope.orgId(),null);
        VocIntake.require(VocIntake.string(org,"Id").equals(scope.orgId()),"org 식별 불일치");
        JsonObject raw=http(scope,"GET",API+"sobjects/Case/"+scope.caseId(),null);
        VocIntake.require(VocIntake.string(raw,"Id").equals(scope.caseId()),"Case 식별 불일치");
        for(String key:List.of("Subject","Description","Order_Number__c","LastModifiedDate")) VocIntake.string(raw,key);
        VocIntake.require(!NextAction.bool(raw,"IsClosed"),"종료된 합성 Case는 수신/반영 보류");
        return raw;
    }
    static String sourceHash(JsonObject raw) {
        JsonObject content=new JsonObject();for(String key:List.of("Id","Subject","Description","Order_Number__c")) content.add(key,raw.get(key).deepCopy());
        return ReviewLedger.hash(content.toString());
    }
    static void matches(JsonObject binding,Scope scope,JsonObject current) {
        VocIntake.require(WorkLedger.integer(binding,"schema_version")==1 && NextAction.bool(binding,"synthetic_contract")
            && VocIntake.string(binding,"source_digest").equals(sourceHash(binding.getAsJsonObject("source_original"))),"보존된 Case 원문 지문 불일치");
        JsonObject input=VocIntake.validateInput(binding.getAsJsonObject("engine_input").toString()),original=binding.getAsJsonObject("source_original");
        VocIntake.require(VocIntake.string(input,"source_system").equals("salesforce-contract:"+scope.orgId())
            && VocIntake.string(input,"source_record_id").equals(scope.caseId()) && input.get("subject").equals(original.get("Subject"))
            && input.get("description").equals(original.get("Description")) && input.get("reported_order_id").equals(original.get("Order_Number__c")),"Case 원문과 엔진 입력 연결 불일치");
        VocIntake.require(VocIntake.string(binding,"system").equals("salesforce-contract") && VocIntake.string(binding,"org_id").equals(scope.orgId())
            && VocIntake.string(binding,"case_id").equals(scope.caseId()) && VocIntake.string(binding,"endpoint").equals(scope.endpoint()),"고정 연결 범위 변경 금지");
        VocIntake.require(VocIntake.string(binding,"source_digest").equals(sourceHash(current)),"Case 원문/주문 변경: 원본 보존 후 판단 필요");
    }
    static JsonObject mapped(JsonObject raw,Scope scope,Path template) throws Exception {
        JsonObject input=VocIntake.validateInput(VocIntake.readSmall(template,131072));
        VocIntake.require(VocIntake.string(input,"reported_order_id").equals(VocIntake.string(raw,"Order_Number__c")),"허용한 합성 주문과 Case 주문 불일치");
        input.addProperty("source_system","salesforce-contract:"+scope.orgId());input.addProperty("source_record_id",scope.caseId());
        input.add("subject",raw.get("Subject").deepCopy());input.add("description",raw.get("Description").deepCopy());
        input.addProperty("purpose","명시적으로 지정한 합성 Salesforce HTTP 계약. 실제 org 자료가 아님.");
        return VocIntake.validateInput(input.toString());
    }
    Path receive(Path template,Path config,Path tool,VocIntake.Transport syntheticModel) throws Exception {
        return locked(entry->{
            JsonObject raw=source(scope),input=mapped(raw,scope,template);Path bindingFile=entry.resolve("binding.json"),flow=entry.resolve("workflow");
            if(Files.exists(bindingFile,LinkOption.NOFOLLOW_LINKS)) {
                JsonObject binding=read(bindingFile);matches(binding,scope,raw);
                VocIntake.require(input.equals(binding.get("engine_input")) && VocIntake.string(binding,"config_digest").equals(VocWorkflow.digest(config)),"입력/설정 변경: 기존 처리 보존");
                checkedFlow(entry,binding);return flow; // start/resume/모델 호출 금지. 불완전 시작도 원래 참조 반환.
            }
            VocIntake.require(!Files.exists(flow,LinkOption.NOFOLLOW_LINKS),"연결장부 없는 기존 workflow 보존/수동 확인 필요");
            JsonObject binding=new JsonObject();binding.addProperty("schema_version",1);binding.addProperty("system","salesforce-contract");
            binding.addProperty("org_id",scope.orgId());binding.addProperty("case_id",scope.caseId());binding.addProperty("endpoint",scope.endpoint());
            binding.addProperty("synthetic_contract",true);binding.addProperty("source_digest",sourceHash(raw));binding.add("source_original",raw.deepCopy());
            binding.add("engine_input",input.deepCopy());binding.addProperty("config_digest",VocWorkflow.digest(config));binding.addProperty("workflow_directory","workflow");
            binding.addProperty("start_status","START_INTENT_NO_AUTOMATIC_RETRY");binding.addProperty("received_at",Instant.now().toString());
            save(entry,"engine-input.json",input);save(entry,"binding.json",binding); // 엔진보다 먼저 영속 수신 의도 확보.
            VocWorkflow.start(entry.resolve("engine-input.json"),config,flow,tool,new VocWorkflow.Hooks(syntheticModel,SyntheticOrderService::call,()->{}),"salesforce-contract-"+scope.orgId());
            binding.addProperty("start_status","START_RETURNED");save(entry,"binding.json",binding);return flow;
        });
    }
    /** CRM business evidence never consumes the optional draft subtree, including its links. */
    static List<Path> businessEvidencePaths(Path root,Path flow,int maximum) throws Exception {
        safe(root);safe(flow);Path drafts=flow.resolve(CustomerDraft.DIRECTORY);List<Path> result=new ArrayList<>();
        Files.walkFileTree(root,new SimpleFileVisitor<Path>() {
            private void record(Path path) {
                VocIntake.require(path.normalize().startsWith(root) && result.size()<maximum,"연결 결과 증거 범위·경로 한도 초과");safe(path);result.add(path);
            }
            @Override public FileVisitResult preVisitDirectory(Path path,java.nio.file.attribute.BasicFileAttributes attributes) {
                if(path.equals(drafts)) return FileVisitResult.SKIP_SUBTREE;
                record(path);return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path,java.nio.file.attribute.BasicFileAttributes attributes) {
                // walkFileTree does not follow links. A draft-directory symlink arrives here.
                if(!path.equals(drafts)) record(path);return FileVisitResult.CONTINUE;
            }
        });return result;
    }
    static Path checkedFlow(Path entry,JsonObject binding) throws Exception {
        VocIntake.require(VocIntake.string(binding,"workflow_directory").equals("workflow"),"고정 workflow 경로 변경 금지");Path flow=entry.resolve("workflow");safe(flow);
        // Mandatory business paths retain parent-link checks; optional drafts are not traversed.
        if(Files.exists(flow,LinkOption.NOFOLLOW_LINKS)) businessEvidencePaths(flow,flow,4096);
        if(Files.exists(flow.resolve("input.json"))) VocIntake.require(read(flow.resolve("input.json")).equals(binding.get("engine_input")),"연결된 workflow 입력 불일치");
        if(Files.exists(flow.resolve("state.json"))) {
            JsonObject s=read(flow.resolve("state.json"));VocIntake.require(VocIntake.string(s,"input_digest").equals(VocWorkflow.digest(flow.resolve("input.json"))),"workflow 입력 지문 불일치");
            VocIntake.require(VocIntake.string(s,"config_digest").equals(VocWorkflow.digest(flow.resolve("config.json")))
                && VocIntake.string(binding,"config_digest").equals(VocWorkflow.digest(flow.resolve("config.json"))),"workflow 설정 변경");
        }
        return flow;
    }
    static JsonObject result(Path entry,JsonObject binding) throws Exception {
        Path flow=checkedFlow(entry,binding);JsonObject view=InquirySummary.view(flow,null),summary=view.getAsJsonObject("summary");
        VocIntake.require(!VocIntake.string(summary,"status").equals("RUNNING"),"진행 중 결과는 반영 보류");
        JsonObject result=new JsonObject();for(String key:List.of("workflow_id","inquiry_id","work_id","action_id","status","next_action","resolved","customer_response_status","history_is_not_current_verification","last_verified_facts","inquiry_responsible_role","work_responsible_role")) if(summary.has(key)) result.add(key,summary.get(key).deepCopy());
        // 업무 결과와 CRM 상태는 별도 파일/필드. 원래 workflow의 NOT_CONNECTED를 성공으로 덮어쓰지 않음.
        return result;
    }
    static JsonObject comment(Scope scope,JsonObject result,String marker) {
        JsonObject payload=new JsonObject();payload.addProperty("ParentId",scope.caseId());payload.addProperty("IsPublished",false);
        String text=marker+"\n합성 로컬 계약 결과 — 실제 Salesforce 검증 아님.\n"+result+"\n전체 해결·고객 안내·Case 종료 아님. 남은 책임과 다음 행동을 확인하세요.";
        VocIntake.require(text.getBytes(StandardCharsets.UTF_8).length<=4000,"내부 댓글 4000바이트 한도 초과: 자동 절삭 금지");payload.addProperty("CommentBody",text);return payload;
    }
    static JsonObject comments(Scope scope) throws Exception {
        String query="SELECT Id, ParentId, CommentBody, IsPublished FROM CaseComment WHERE ParentId = '"+scope.caseId()+"'";
        JsonObject r=http(scope,"GET",API+"query/?q="+URLEncoder.encode(query,StandardCharsets.UTF_8),null);
        VocIntake.require(NextAction.bool(r,"done") && !r.has("nextRecordsUrl") && r.has("records") && r.get("records").isJsonArray()
            && r.getAsJsonArray("records").size()<=100 && WorkLedger.integer(r,"totalSize")==r.getAsJsonArray("records").size(),"댓글 조회 미완료/한도: 자동 추가 송신 금지");return r;
    }
    static boolean verified(Scope scope,JsonObject reflection) throws Exception {
        JsonObject payload=reflection.getAsJsonObject("payload");String marker=VocIntake.string(reflection,"marker");int found=0;
        for(JsonElement item:comments(scope).getAsJsonArray("records")) {
            JsonObject row=VocIntake.object(item);String body=VocIntake.string(row,"CommentBody");
            if(!body.startsWith(marker+"\n")) continue;
            VocIntake.require(row.get("ParentId").equals(payload.get("ParentId")) && row.get("CommentBody").equals(payload.get("CommentBody"))
                && row.has("IsPublished") && !NextAction.bool(row,"IsPublished") && VocIntake.string(row,"Id").matches("00a[A-Za-z0-9]{12}"),"댓글 marker 충돌/본문/부모/비공개 readback 불일치");
            reflection.add("comment_id",row.get("Id").deepCopy());found++;
        }
        VocIntake.require(found<=1,"동일 marker 댓글 중복: 수동 확인 필요");return found==1;
    }
    static void validateReflection(Path entry,Scope scope,JsonObject r) throws Exception {
        Set<String> required=Set.of("scope","business_result","marker","payload","attempted","crm_status");
        Set<String> allowed=new HashSet<>(required);allowed.addAll(Set.of("comment_id","checked_at","error_code"));
        VocIntake.require(r.keySet().containsAll(required) && allowed.containsAll(r.keySet())
            && VocIntake.string(r,"scope").equals("SYNTHETIC_LOOPBACK_CONTRACT_ONLY"),"반영 장부 필수 필드/범위 오류");
        JsonObject business=VocIntake.object(r.get("business_result")),payload=VocIntake.object(r.get("payload"));
        String marker=VocIntake.string(r,"marker");
        VocIntake.require(marker.equals("VOC-RESULT:"+ReviewLedger.hash(scope.key()+business.toString()))
            && payload.equals(comment(scope,business,marker)),"반영 marker/본문 불일치");
        boolean attempted=NextAction.bool(r,"attempted");String status=VocIntake.string(r,"crm_status");
        VocIntake.require((!attempted && Set.of("DRY_RUN","HELD").contains(status))
            || (attempted && Set.of("RESULT_UNKNOWN","VERIFIED").contains(status)),"반영 시도/상태 모순: POST 차단");
        if(r.has("checked_at")) Instant.parse(VocIntake.string(r,"checked_at"));
        if(r.has("error_code")) VocIntake.require(VocIntake.string(r,"error_code").equals("CONTRACT_IO_OR_READBACK_UNCONFIRMED"),"반영 오류 코드 형식 오류");
        if(r.has("comment_id")) VocIntake.require(attempted && VocIntake.string(r,"comment_id").matches("00a[A-Za-z0-9]{12}"),"댓글 ID/시도 불일치");
        VocIntake.require(!status.equals("VERIFIED") || r.has("comment_id"),"검증된 댓글 ID 필요");
        Path barrier=entry.resolve("send-attempt.json");safe(barrier);
        VocIntake.require(attempted==Files.exists(barrier,LinkOption.NOFOLLOW_LINKS),"영속 전송시도 장벽과 반영장부 모순: POST 차단");
        if(attempted) {
            JsonObject b=read(barrier);VocIntake.fields(b,"scope_key","marker","payload_digest");
            VocIntake.require(VocIntake.string(b,"scope_key").equals(scope.key()) && b.get("marker").equals(r.get("marker"))
                && VocIntake.string(b,"payload_digest").equals(ReviewLedger.hash(payload.toString())),"전송시도 장벽 손상: POST 차단");
        }
    }
    static void attemptBarrier(Path entry,Scope scope,JsonObject reflection) throws Exception {
        JsonObject b=new JsonObject();b.addProperty("scope_key",scope.key());b.add("marker",reflection.get("marker").deepCopy());
        b.addProperty("payload_digest",ReviewLedger.hash(reflection.get("payload").toString()));Path p=entry.resolve("send-attempt.json");safe(p);
        try(FileChannel writer=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
            var bytes=StandardCharsets.UTF_8.encode(b+"\n");while(bytes.hasRemaining()) writer.write(bytes);writer.force(true);
        }
    }
    JsonObject show() throws Exception {
        return locked(entry->{
            JsonObject binding=read(entry.resolve("binding.json"));matches(binding,scope,binding.getAsJsonObject("source_original"));
            JsonObject combined=new JsonObject();combined.addProperty("scope","SYNTHETIC_LOOPBACK_CONTRACT_ONLY");
            combined.addProperty("actual_salesforce_status","NOT_CONNECTED");combined.add("business_result",result(entry,binding));
            Path file=entry.resolve("reflection.json");String status="NOT_ATTEMPTED";
            if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {JsonObject r=read(file);validateReflection(entry,scope,r);status=VocIntake.string(r,"crm_status");}
            combined.addProperty("contract_reflection_status",status);return combined;
        });
    }
    JsonObject reflect(boolean allowContractWrite) throws Exception {
        return locked(entry->{
            JsonObject binding=read(entry.resolve("binding.json"));matches(binding,scope,source(scope));JsonObject outcome=result(entry,binding);
            Path file=entry.resolve("reflection.json");JsonObject reflection;
            if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
                reflection=read(file);VocIntake.require(outcome.equals(reflection.get("business_result")),"업무 결과 버전 변경: 기존 반영 보존/명시적 후속 판단 필요");
            } else {
                reflection=new JsonObject();reflection.addProperty("scope","SYNTHETIC_LOOPBACK_CONTRACT_ONLY");reflection.add("business_result",outcome);
                String marker="VOC-RESULT:"+ReviewLedger.hash(scope.key()+outcome.toString());reflection.addProperty("marker",marker);
                reflection.add("payload",comment(scope,outcome,marker));reflection.addProperty("attempted",false);reflection.addProperty("crm_status","DRY_RUN");
            }
            validateReflection(entry,scope,reflection);
            VocIntake.require(reflection.get("payload").equals(comment(scope,outcome,VocIntake.string(reflection,"marker")))
                && VocIntake.string(reflection,"marker").equals("VOC-RESULT:"+ReviewLedger.hash(scope.key()+outcome.toString())),"저장된 반영 내용 변경 금지");
            if(!allowContractWrite) {save(entry,"reflection.json",reflection);return reflection.deepCopy();}
            try {
                if(verified(scope,reflection)) {reflection.addProperty("crm_status","VERIFIED");}
                else if(NextAction.bool(reflection,"attempted")) reflection.addProperty("crm_status","RESULT_UNKNOWN");
                else {
                    matches(binding,scope,source(scope));attemptBarrier(entry,scope,reflection);
                    reflection.addProperty("attempted",true);reflection.addProperty("crm_status","RESULT_UNKNOWN");
                    save(entry,"reflection.json",reflection); // 응답/프로세스 유실 전에 시도 장벽 확보. 이후 GET만.
                    http(scope,"POST",API+"sobjects/CaseComment",reflection.getAsJsonObject("payload"));
                    reflection.addProperty("crm_status",verified(scope,reflection)?"VERIFIED":"RESULT_UNKNOWN");
                }
            } catch(Exception failure) {
                reflection.addProperty("crm_status",NextAction.bool(reflection,"attempted")?"RESULT_UNKNOWN":"HELD");
                reflection.addProperty("error_code","CONTRACT_IO_OR_READBACK_UNCONFIRMED"); // 응답/예외 본문 출력·저장 안 함.
            }
            reflection.addProperty("checked_at",Instant.now().toString());save(entry,"reflection.json",reflection);return reflection.deepCopy();
        });
    }
}
