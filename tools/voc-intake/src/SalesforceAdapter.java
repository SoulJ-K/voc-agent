import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** 고정 voc 수신. 외부 실행은 단일 Scope의 명시 유한 정책에서만 허용한다. */
public final class SalesforceAdapter {
    /** Explicit private host configuration, pinned once per Class; absent means fictitious tests only.
     * Empty/invalid values fail closed without echoing identifiers. No discovery or org selection.
     */
    static final String APPROVED_ORG=approvedOrg();
    private static String approvedOrg() {
        String configured=System.getenv("VOC_APPROVED_ORG_ID");
        if(configured==null) return "00D000000000001EAA"; // Explicit fictitious org, not an external default.
        try {identity(configured,"00D");}
        catch(IllegalArgumentException error) {throw new IllegalArgumentException("VOC_APPROVED_ORG_ID 형식/체크섬 오류");}
        return configured;
    }
    private final Path registry;
    private final Scope scope;
    private final Reader reader;
    public SalesforceAdapter(Path trustedRegistry,Scope trustedScope,Reader trustedReader) {
        registry=trustedRegistry.toAbsolutePath().normalize();SalesforceConnection.safe(registry);
        String home=System.getenv("HERMES_HOME");VocIntake.require(home!=null,"현재 프로필 필요");
        Path scratch=Path.of(home,"cache","scratch").toAbsolutePath().normalize();SalesforceConnection.safe(scratch);
        VocIntake.require(registry.startsWith(scratch) && !registry.equals(scratch),"새 장부는 현재 프로필 scratch 하위만 허용");
        scope=Objects.requireNonNull(trustedScope);reader=Objects.requireNonNull(trustedReader);
    }
    /** 원문 ID는 보존한다. 검증을 통과한 canonical identity만 장부 키에 사용한다. */
    public record Scope(String orgId,String caseId,boolean approvedSynthetic,String subject,String description,String orderId) {
        public Scope {
            identity(orgId,"00D");identity(caseId,"500");
            VocIntake.require(sameId(orgId,APPROVED_ORG,"00D"),"승인된 voc org만 허용");
            for(String s:List.of(subject,description,orderId)) VocIntake.text(new JsonPrimitive(s));
        }
        String key() {return "salesforce-readonly-"+identity(orgId,"00D")+"-"+identity(caseId,"500");}
        JsonObject json() {
            JsonObject o=new JsonObject();o.addProperty("org_id",orgId);o.addProperty("case_id",caseId);
            o.addProperty("org_identity",identity(orgId,"00D"));o.addProperty("case_identity",identity(caseId,"500"));
            o.addProperty("approved_synthetic",approvedSynthetic);o.addProperty("subject",subject);
            o.addProperty("description",description);o.addProperty("order_id",orderId);return o;
        }
    }
    public static String identity(String literal,String prefix) {
        VocIntake.require(literal!=null && literal.matches(prefix+"[A-Za-z0-9]{12}([A-Z0-5]{3})?"),"ID 원문 형식 오류");
        String base=literal.substring(0,15);
        if(literal.length()==18) {
            String alphabet="ABCDEFGHIJKLMNOPQRSTUVWXYZ012345";StringBuilder suffix=new StringBuilder();
            for(int group=0;group<3;group++) {int mask=0;for(int bit=0;bit<5;bit++) {char c=base.charAt(group*5+bit);if(c>='A' && c<='Z') mask|=1<<bit;}suffix.append(alphabet.charAt(mask));}
            VocIntake.require(literal.substring(15).equals(suffix.toString()),"18자리 ID 체크섬 불일치: 원문 자동 정정 금지");
        }
        return base;
    }
    static boolean sameId(String a,String b,String prefix) {return identity(a,prefix).equals(identity(b,prefix));}
    /** 신뢰된 호스트의 로컬 승인. OS 사용자/Java 호출자를 격리하는 보안 샌드박스는 아니다. */
    public static final class ExecutionPolicy {
        private final Path file,registry,stop;
        private final Scope scope;
        private final JsonObject original;
        private final Instant expires;
        private ExecutionPolicy(Path file,Scope scope,Path registry) throws Exception {
            this.file=VocInboxRunner.scratchPath(file);this.registry=VocInboxRunner.scratchPath(registry);this.scope=scope;
            original=read(this.file);VocIntake.fields(original,"schema_version","scope","registry","expires_at","allow_live_model","allow_internal_comment","automation_safety_reviewed","stop_file");
            VocIntake.require(WorkLedger.integer(original,"schema_version")==1 && scope.approvedSynthetic(),"단일 합성 Scope 승인 필요");
            JsonObject expected=scope.json();expected.remove("org_identity");expected.remove("case_identity");
            VocIntake.require(expected.equals(original.get("scope")) && VocIntake.string(original,"registry").equals(this.registry.toString()),"정책 Scope/장부 불일치");
            for(String key:List.of("allow_live_model","allow_internal_comment","automation_safety_reviewed")) NextAction.bool(original,key);
            expires=Instant.parse(VocIntake.string(original,"expires_at"));stop=VocInboxRunner.scratchPath(Path.of(VocIntake.string(original,"stop_file")));check(false,false);
        }
        public static ExecutionPolicy load(Path file,Scope scope,Path registry) throws Exception {return new ExecutionPolicy(file,scope,registry);}
        Instant expires() {return expires;}
        JsonObject json() {return original.deepCopy();}
        void check(boolean model,boolean write) throws Exception {
            VocIntake.require(read(file).equals(original),"실행 중 승인정책 변경/회수");SalesforceConnection.safe(stop);
            Instant now=Instant.now();VocIntake.require(now.isBefore(expires) && !expires.isAfter(now.plus(Duration.ofHours(3))) && !Files.exists(stop,LinkOption.NOFOLLOW_LINKS),"정책 만료/중지/최대3시간 초과");
            if(model) VocIntake.require(NextAction.bool(original,"allow_live_model"),"새 모델 호출 미승인");
            if(write) VocIntake.require(NextAction.bool(original,"allow_internal_comment") && NextAction.bool(original,"automation_safety_reviewed"),"내부 댓글 쓰기/자동화·알림 안전 미승인");
        }
        void requireBinding(Scope expected,Path target) {VocIntake.require(scope.equals(expected) && registry.equals(target.toAbsolutePath().normalize()),"정책 대상 불일치");}
        void pin() throws Exception {
            check(false,false);SalesforceConnection.safe(registry);Files.createDirectories(registry);Path p=registry.resolve("execution-policy.json");SalesforceConnection.safe(p);
            if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(p).equals(original),"기존 장부 실행정책 변경 금지");else VocInboxRunner.create(p,original);
        }
        VocIntake.Transport model(VocIntake.Transport trustedTestModel) throws Exception {
            check(true,false);
            return (command,directory,timeout)->{
                check(true,false);Path run=VocInboxRunner.scratchPath(directory);VocIntake.require(run.startsWith(registry.resolve(scope.key()).resolve("workflow")),"모델 실행 폴더 범위 불일치");
                if(trustedTestModel!=null) return trustedTestModel.call(command,directory,timeout);
                return VocIntake.callHermes(modelCommand(command,run,System.getenv()),run,timeout.compareTo(Duration.between(Instant.now(),expires))<0?timeout:Duration.between(Instant.now(),expires));
            };
        }
    }
    /** core가 만든 query/session만 사용하고 provider/model/tools/환경은 고정해 callHermes로 전달한다. */
    static List<String> modelCommand(List<String> command,Path run,Map<String,String> environment) {
        VocIntake.require(command.size()>=2 && command.get(0).equals("hermes") && command.get(1).equals("chat"),"기존 Hermes 호출만 허용");
        int query=command.indexOf("--query-file");VocIntake.require(query>=0 && query+1<command.size() && Path.of(command.get(query+1)).equals(run.resolve("request.txt")),"고정 request 파일 필요");
        List<String> clean=new ArrayList<>(List.of("/usr/bin/env","-i"));childEnvironment(environment).entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e->clean.add(e.getKey()+"="+e.getValue()));
        clean.addAll(List.of("hermes","chat","--safe-mode","--provider","openai-codex","--model","gpt-6.1-sol-900k","--toolsets","","--query-file",run.resolve("request.txt").toString(),"--format","stream-json","--source","tool","--max-turns","2"));
        int resume=command.indexOf("--resume");if(resume>=0) {VocIntake.require(resume+1<command.size() && command.get(resume+1).matches("[A-Za-z0-9_-]{1,150}"),"정확한 세션 ID 필요");clean.add("--resume");clean.add(command.get(resume+1));}return List.copyOf(clean);
    }
    public JsonObject reflect(ExecutionPolicy policy) throws Exception {return reflectWithPolicy(policy,null);}
    /** 명시 fake-sf만 사용하는 로컬 시험. 제품 CLI에는 노출하지 않는다. */
    JsonObject reflectWithPolicy(ExecutionPolicy policy,Path fakeSf) throws Exception {
        policy.requireBinding(scope,registry);policy.check(false,true);
        return locked(entry->{
            JsonObject b=binding(entry);JsonObject current=checkedSource(scope,reader),comparison=current.deepCopy();comparison.add("Id",b.getAsJsonObject("source_original").get("Id").deepCopy());
            VocIntake.require(SalesforceConnection.sourceHash(comparison).equals(VocIntake.string(b,"source_digest")),"반영 전 원문 변경");
            JsonObject preview=policyReflection(policyOutcome(entry,b));policy.pin();return new SalesforceWriteTransport(scope,registry).reflectWithPolicy(preview,policy,fakeSf);
        });
    }
    /** 과거 시도의 독립 조회만 한다. 새 송신/엔진 실행과 분리된 제품 진입점. */
    public JsonObject recoverReadback(ExecutionPolicy policy,String digest) throws Exception {
        policy.requireBinding(scope,registry);policy.check(false,false);
        VocIntake.require(digest.matches("[a-f0-9]{64}"),"과거 결과 지문 형식 오류");
        return locked(entry->{
            JsonObject b=binding(entry);policyOutcome(entry,b); // 현재 조회 권한 및 원래 업무 결속
            VocIntake.require(read(registry.resolve("execution-policy.json")).equals(policy.json()),"원래 고정 정책 필요: 복구에서 정책 갱신 금지");
            Path fake=reader instanceof SfReader sf?sf.testExecutable:null;
            return new SalesforceWriteTransport(scope,registry).recoverReadback(digest,policy,fake);
        });
    }
    public interface Reader {
        JsonObject organization() throws Exception;
        JsonObject caseRecord(String exactCaseId) throws Exception;
    }
    /** sf 인증 출력을 요구하지 않고 고정 read-only 명령만 실행한다. 원시 출력은 메모리 한도 내 파싱 후 폐기. */
    public static final class SfReader implements Reader {
        private final Scope scope;
        private final Path testExecutable;
        private final VisibilityFollowup.Step readGuard;
        public SfReader(Scope scope) {this.scope=Objects.requireNonNull(scope);testExecutable=null;readGuard=()->{};}
        private SfReader(Scope scope,Path fakeSf) throws Exception {this.scope=Objects.requireNonNull(scope);testExecutable=checkedTestExecutable(fakeSf);readGuard=()->{};}
        private SfReader(Scope scope,Path fakeSf,VisibilityFollowup.Step guard) throws Exception {this.scope=Objects.requireNonNull(scope);testExecutable=fakeSf==null?null:checkedTestExecutable(fakeSf);readGuard=Objects.requireNonNull(guard);}
        static SfReader forDiscovery(Scope scope,Path fakeSf,VisibilityFollowup.Step guard) throws Exception {return new SfReader(scope,fakeSf,guard);}
        /** 명시 fake 실행파일 고정. production Reader에 테스트 활성화 옵션을 넣지 않는다. */
        public static SfReader forTest(Scope scope,Path absoluteFakeSf) throws Exception {return new SfReader(scope,absoluteFakeSf);}
        static Path checkedTestExecutable(Path fakeSf) throws Exception {
            VocIntake.require(fakeSf!=null && fakeSf.isAbsolute(),"시험 sf 절대경로 필요");Path p=fakeSf.normalize();SalesforceConnection.safe(p);
            String home=System.getenv("HERMES_HOME");VocIntake.require(home!=null,"현재 프로필 필요");Path scratch=Path.of(home,"cache/scratch").toAbsolutePath().normalize();SalesforceConnection.safe(scratch);
            VocIntake.require(p.startsWith(scratch) && !p.equals(scratch) && Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(p),"프로필 scratch의 실행 가능한 정규 fake-sf 필요");
            VocIntake.require(VocIntake.readSmall(p,32768).contains("# SYNTHETIC_SF_TEST_ONLY_NO_NETWORK"),"fake-sf 시험 표식 필요");return p;
        }
        public JsonObject organization() throws Exception {
            return one(query("SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1"));
        }
        static JsonObject organizationMetadata() throws Exception {return one(runSf(List.of("data","query","--query","SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1","--target-org","voc","--json"),null));}
        /** Discovery has its own finite batch approval; a past single-Case policy grants no access here. */
        static JsonObject discoveryPage(SalesforceDiscoveryRunner.Settings settings,Instant since) throws Exception {
            return discoveryPage(settings,since,null);
        }
        static JsonObject discoveryPage(SalesforceDiscoveryRunner.Settings settings,Instant since,Path explicitFakeSf) throws Exception {
            return discoveryPage(settings,since,explicitFakeSf,settings::check);
        }
        static JsonObject discoveryPage(SalesforceDiscoveryRunner.Settings settings,Instant since,Path explicitFakeSf,VisibilityFollowup.Step guard) throws Exception {
            VisibilityFollowup.Step batch=()->{guard.run();VocIntake.require(NextAction.bool(settings.original,"allow_salesforce_read"),"batch read approval required");};batch.run();
            if(explicitFakeSf!=null) checkedTestExecutable(explicitFakeSf);
            JsonObject org=one(runSf(List.of("data","query","--query","SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1","--target-org","voc","--json"),explicitFakeSf,batch));
            VocIntake.require(sameId(VocIntake.string(org,"Id"),settings.org,"00D") && VocIntake.string(org,"OrganizationType").equals("Developer Edition") && !NextAction.bool(org,"IsSandbox"),"discovery org mismatch");
            JsonObject page=runSf(List.of("data","query","--query",settings.soql(since),"--target-org","voc","--json"),explicitFakeSf,batch);
            page.add("organization",org);return page;
        }
        public JsonObject caseRecord(String exactCaseId) throws Exception {
            VocIntake.require(scope.approvedSynthetic() && scope.caseId().equals(exactCaseId),"지정 합성 Case 읽기 승인 필요");
            // 이 Reader를 단독 호출해도 org 검증 이전 고객 자료를 읽지 않는다.
            checkOrg(scope,organization());
            return one(query("SELECT Id, Subject, Description, Order_Number__c, LastModifiedDate, IsClosed FROM Case WHERE Id = '"+exactCaseId+"' LIMIT 1"));
        }
        JsonObject commentPage(Scope expected,Instant since) throws Exception {
            VocIntake.require(scope.equals(expected) && scope.approvedSynthetic(),"지정 합성 Case/reader 범위 승인 필요");
            SalesforceCommentSource.querySince(since);JsonObject source=checkedSource(scope,this),page=new JsonObject();
            page.add("source_case",source);page.add("query_result",query(SalesforceCommentSource.soql(scope,since)));return page;
        }
        void requireScope(Scope expected) {VocIntake.require(scope.equals(expected),"Source와 SfReader 고정 scope 불일치");}
        static JsonObject one(JsonObject result) {
            VocIntake.require(NextAction.bool(result,"done") && !result.has("nextRecordsUrl") && WorkLedger.integer(result,"totalSize")==1
                && result.getAsJsonArray("records").size()==1,"단일 지정 조회 결과 필요");return VocIntake.object(result.getAsJsonArray("records").get(0));
        }
        private JsonObject query(String soql) throws Exception {return runSf(List.of("data","query","--query",soql,"--target-org","voc","--json"),testExecutable,readGuard);}
        private static JsonObject runSf(List<String> arguments,Path testExecutable) throws Exception {
            return runSf(arguments,testExecutable,()->{});
        }
        private static JsonObject runSf(List<String> arguments,Path testExecutable,VisibilityFollowup.Step guard) throws Exception {
            List<String> command=new ArrayList<>();command.add(testExecutable==null?"sf":checkedTestExecutable(testExecutable).toString());command.addAll(arguments);
            ProcessBuilder builder=new ProcessBuilder(command);builder.environment().clear();builder.environment().putAll(childEnvironment(System.getenv()));
            builder.environment().put("SF_AUTOUPDATE_DISABLE","true");builder.environment().put("SF_DISABLE_TELEMETRY","true");
            guard.run();Process process=builder.start();
            try(var pool=Executors.newFixedThreadPool(2)) {
                Future<byte[]> stdout=pool.submit(()->boundedBytes(process.getInputStream()));
                Future<byte[]> stderr=pool.submit(()->boundedBytes(process.getErrorStream()));
                try {
                    VocIntake.require(process.waitFor(30,TimeUnit.SECONDS),"sf 읽기 시간 초과");
                    byte[] bytes=stdout.get(2,TimeUnit.SECONDS);stderr.get(2,TimeUnit.SECONDS);
                    VocIntake.require(process.exitValue()==0,"sf 읽기 실패 (원시 오류 비공개)");
                    JsonObject envelope=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
                    VocIntake.require(WorkLedger.integer(envelope,"status")==0,"sf 읽기 상태 오류");guard.run();return VocIntake.object(envelope.get("result"));
                } catch(Exception failure) {throw new IOException("SF_READ_FAILED_OR_UNCONFIRMED");}
                finally {process.destroyForcibly();stdout.cancel(true);stderr.cancel(true);}
            }
        }
        static byte[] boundedBytes(InputStream input) throws IOException {
            try(input) {byte[] b=input.readNBytes(131073);if(b.length>131072) throw new IOException("SF_OUTPUT_LIMIT");return b;}
        }
    }
    static void checkOrg(Scope s,JsonObject org) {
        VocIntake.require(sameId(VocIntake.string(org,"Id"),s.orgId(),"00D")
            && VocIntake.string(org,"OrganizationType").equals("Developer Edition") && !NextAction.bool(org,"IsSandbox"),"승인 org/종류 불일치");
    }
    static JsonObject checkedSource(Scope s,Reader r) throws Exception {
        VocIntake.require(s.approvedSynthetic(),"BLOCKED: 지정 합성 Case 승인 전 고객 자료 읽기/엔진 전달 금지");
        checkOrg(s,r.organization());JsonObject raw=r.caseRecord(s.caseId());
        VocIntake.require(sameId(VocIntake.string(raw,"Id"),s.caseId(),"500"),"Case 식별 불일치");
        VocIntake.require(VocIntake.string(raw,"Subject").equals(s.subject()) && VocIntake.string(raw,"Description").equals(s.description())
            && VocIntake.string(raw,"Order_Number__c").equals(s.orderId()),"지정 합성 원문/주문과 다름: 엔진 전달 차단");
        VocIntake.string(raw,"LastModifiedDate");VocIntake.require(!NextAction.bool(raw,"IsClosed"),"종료 Case 보류");
        // 필요한 필드만 보존한다. sf attributes/추가 필드/인증 출력은 저장하지 않는다.
        JsonObject minimal=new JsonObject();for(String k:List.of("Id","Subject","Description","Order_Number__c","LastModifiedDate","IsClosed")) minimal.add(k,raw.get(k).deepCopy());return minimal;
    }
    @FunctionalInterface interface Locked<T> {T run(Path entry) throws Exception;}
    private <T> T locked(Locked<T> work) throws Exception {
        SalesforceConnection.safe(registry);Files.createDirectories(registry);Path entry=registry.resolve(scope.key());SalesforceConnection.safe(entry);Files.createDirectories(entry);
        Path lockPath=entry.resolve(".adapter.lock");SalesforceConnection.safe(lockPath);
        try(FileChannel channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"수신 잠금 필요");return work.run(entry);
        }
    }
    static void save(Path e,String name,JsonObject value) throws Exception {SalesforceConnection.save(e,name,value);}
    static JsonObject read(Path p) throws Exception {return SalesforceConnection.read(p);}
    JsonObject binding(Path entry) throws Exception {
        JsonObject b=read(entry.resolve("binding.json"));
        VocIntake.require(WorkLedger.integer(b,"schema_version")==1 && b.get("scope").equals(scope.json())
            && VocIntake.string(b,"source_digest").equals(SalesforceConnection.sourceHash(b.getAsJsonObject("source_original"))),"연결 장부 범위/원문 지문 손상");
        JsonObject input=VocIntake.validateInput(b.getAsJsonObject("engine_input").toString()),raw=b.getAsJsonObject("source_original");
        VocIntake.require(sameId(VocIntake.string(raw,"Id"),scope.caseId(),"500") && input.get("source_record_id").getAsString().equals(scope.caseId())
            && input.get("source_system").getAsString().equals("salesforce-readonly:"+identity(scope.orgId(),"00D"))
            && input.get("subject").equals(raw.get("Subject")) && input.get("description").equals(raw.get("Description"))
            && input.get("reported_order_id").equals(raw.get("Order_Number__c")),"원문/엔진 연결 손상");
        SalesforceConnection.checkedFlow(entry,b);return b;
    }
    /**
     * 신뢰된 Java 운전자/B의 합성 통합용 주입 경계. model은 임의 코드를 실행할 수 있다.
     * 이 API는 callHermes나 사용자 주입 transport를 샌드박스/환경격리하지 않는다.
     * 운전자는 합성 transport만 주입할 책임이 있다. 사용자 CLI는 replay만 선택한다.
     */
    public Path receive(Path template,Path config,Path tool,VocIntake.Transport model) throws Exception {
        return receive(template,config,tool,model,()->{});
    }
    /** Reuse the workflow's existing pre-send hook for a batch's current stop/deadline checks. */
    Path receive(Path template,Path config,Path tool,VocIntake.Transport model,VisibilityFollowup.Step beforeSend) throws Exception {
        return receive(template,config,tool,model,beforeSend,beforeSend);
    }
    /** Batch source revalidation belongs at actual send, separately from the pre-start guard. */
    Path receive(Path template,Path config,Path tool,VocIntake.Transport model,VisibilityFollowup.Step beforeStart,VisibilityFollowup.Step beforeSend) throws Exception {
        return receive(template, config, tool, model, beforeStart, beforeSend, "salesforce-readonly");
    }
    Path receive(Path template,Path config,Path tool,VocIntake.Transport model,VisibilityFollowup.Step beforeStart,
            VisibilityFollowup.Step beforeSend,String orderScope) throws Exception {
        // 미지정 상태에서는 장부를 생성하기 전 차단한다.
        VocIntake.require(scope.approvedSynthetic(),"BLOCKED: 지정 합성 Case 승인 필요");Objects.requireNonNull(model);
        return locked(entry->{
            JsonObject configuration=checkedInitialFiles(template,config,tool);
            String sourceConfigDigest=VocWorkflow.digest(config);
            // core는 JSON을 pretty + 끝개행으로 저장한다. 원본 바이트 지문과 구분한다.
            String storedConfigDigest=ReviewLedger.hash(VocIntake.JSON.toJson(configuration)+"\n");
            JsonObject input=VocIntake.validateInput(VocIntake.readSmall(template,131072)),raw=checkedSource(scope,reader);
            VocIntake.require(VocIntake.string(input,"reported_order_id").equals(scope.orderId()),"합성 template 주문 범위 불일치");
            input.addProperty("source_system","salesforce-readonly:"+identity(scope.orgId(),"00D"));input.addProperty("source_record_id",scope.caseId());
            input.addProperty("subject",scope.subject());input.addProperty("description",scope.description());
            input.addProperty("purpose","명시 지정 합성 Case의 read-only 수신. 실제 고객자료/쓰기/고객발송 아님.");VocIntake.validateInput(input.toString());
            Path flow=entry.resolve("workflow");
            if(Files.exists(entry.resolve("binding.json"),LinkOption.NOFOLLOW_LINKS)) {
                JsonObject b=binding(entry);JsonObject old=b.getAsJsonObject("source_original");
                // 반환된 15/18자리 표기 차이는 identity 검사 뒤에만 비교 제외. 원문은 따로 보존한다.
                JsonObject comparison=raw.deepCopy();comparison.add("Id",old.get("Id").deepCopy());
                VocIntake.require(VocIntake.string(b,"source_digest").equals(SalesforceConnection.sourceHash(comparison)) && b.get("engine_input").equals(input)
                    && VocIntake.string(b,b.has("source_config_digest")?"source_config_digest":"config_digest").equals(sourceConfigDigest),"기존 원문/입력/설정 변경: 자동 재실행 금지");return flow;
            }
            VocIntake.require(!Files.exists(flow,LinkOption.NOFOLLOW_LINKS),"장부 없는 기존 실행 보존 필요");
            JsonObject b=new JsonObject();b.addProperty("schema_version",1);b.add("scope",scope.json());b.add("source_original",raw);
            b.addProperty("source_digest",SalesforceConnection.sourceHash(raw));b.add("engine_input",input);
            b.addProperty("source_config_digest",sourceConfigDigest);b.addProperty("config_digest",storedConfigDigest);
            b.addProperty("workflow_directory","workflow");b.addProperty("start_status","START_INTENT_NO_AUTOMATIC_RETRY");b.addProperty("received_at",Instant.now().toString());
            save(entry,"engine-input.json",input);save(entry,"binding.json",b);
            checkedInitialFiles(template,config,tool);
            VocIntake.require(sourceConfigDigest.equals(VocWorkflow.digest(config)),"엔진 진입 전 config 변경: 시작 보류");
            beforeStart.run();VocWorkflow.start(entry.resolve("engine-input.json"),config,flow,tool,new VocWorkflow.Hooks(model,SyntheticOrderService::call,beforeSend),orderScope+"-"+identity(scope.orgId(),"00D"));
            b.addProperty("start_status","START_RETURNED");save(entry,"binding.json",b);return flow;
        });
    }
    /** core가 실제 사용하는 초기 파일을 읽기/외부 조회/엔진보다 먼저 검사한다. */
    private static JsonObject checkedInitialFiles(Path template,Path config,Path tool) throws Exception {
        SalesforceConnection.safe(template);SalesforceConnection.safe(config);SalesforceConnection.safe(tool);
        JsonObject c=read(config);
        for(String key:List.of("origins","read_policy","safety_policy","review_policy")) SalesforceConnection.safe(VocWorkflow.resolve(config,VocIntake.string(c,key)));
        if(c.has("display_policy_registry")) VocInboxRunner.scratchPath(VocWorkflow.resolve(config,VocIntake.string(c,"display_policy_registry")));
        if(c.has("screen_review_policy")) SalesforceConnection.safe(VocWorkflow.resolve(config,VocIntake.string(c,"screen_review_policy")));
        for(String name:List.of("prompt.txt","inspect-prompt.txt","decision-prompt.txt")) SalesforceConnection.safe(tool.resolve(name));
        return c;
    }
    private JsonObject outcome(Path entry,JsonObject b) throws Exception {return SalesforceConnection.result(entry,b);}
    /** 기존 원요청의 필요한 식별/이유만 투영한다. 권한정책·전체 증거 JSON은 댓글로 보내지 않는다. */
    static JsonObject policyOutcome(Path entry,JsonObject binding) throws Exception {
        JsonObject result=SalesforceConnection.result(entry,binding);Path flow=SalesforceConnection.checkedFlow(entry,binding);
        if(VocIntake.string(result,"status").equals("WAITING_HUMAN") && ScreenReview.connected(flow)) {
            JsonObject request=ScreenReview.request(flow,VocWorkflow.load(flow)),minimal=new JsonObject();
            for(String key:List.of("request_id","version","needed_action","explanation","requested_role","items")) if(request.has(key)) minimal.add(key,request.get(key).deepCopy());
            result.add("human_request",minimal);
        }return result;
    }
    private JsonObject reflection(JsonObject result) {
        JsonObject r=new JsonObject();r.addProperty("scope","READ_ONLY_ACTUAL_ORG_WRITE_BLOCKED");r.addProperty("actual_salesforce_write_status","BLOCKED");
        r.addProperty("source_verification_status","STORED_SOURCE_NOT_CURRENT_VERIFICATION");
        r.addProperty("crm_status","PREVIEW_ONLY");r.add("business_result",result.deepCopy());String digest=ReviewLedger.hash(result.toString());
        r.addProperty("result_digest",digest);String marker="VOC-RESULT:"+ReviewLedger.hash(scope.key()+":"+digest);r.addProperty("marker",marker);
        r.add("payload",resultPayload(scope,result));return r;
    }
    /** 미리보기와 Writer가 공유하는 고정 payload. marker 외 본문도 business 전체에서 재생성한다. */
    static JsonObject resultPayload(Scope scope,JsonObject result) {
        Objects.requireNonNull(scope);Objects.requireNonNull(result);
        VocIntake.require(!NextAction.bool(result,"resolved") && VocIntake.string(result,"customer_response_status").equals("NOT_SENT"),"전체 미종결/고객 미발송 결과만 지원");
        String marker="VOC-RESULT:"+ReviewLedger.hash(scope.key()+":"+ReviewLedger.hash(result.toString()));
        JsonObject payload=new JsonObject();payload.addProperty("ParentId",scope.caseId());payload.addProperty("IsPublished",false);
        String text=marker+"\n지정 합성 Case 내부 기록안 — 실제 Salesforce 반영 아님\n"+result+"\n전체 해결·고객 발송·Case 종료 아님. 다음 행동·남은 책임을 확인하세요.";
        VocIntake.require(text.getBytes(StandardCharsets.UTF_8).length<=4000,"댓글 4000바이트 초과: 절삭 금지");payload.addProperty("CommentBody",text);return payload;
    }
    static JsonObject policyPayload(Scope scope,JsonObject result) {
        JsonObject payload=resultPayload(scope,result);payload.addProperty("CommentBody",VocIntake.string(payload,"CommentBody").replace("지정 합성 Case 내부 기록안 — 실제 Salesforce 반영 아님","지정 합성 Case 내부 업무 결과"));return payload;
    }
    private JsonObject policyReflection(JsonObject result) {
        JsonObject p=reflection(result);p.addProperty("transport_mode","APPROVED_SINGLE_CASE_INTERNAL_COMMENT");p.add("payload",policyPayload(scope,result));return p;
    }
    private void validatePreview(JsonObject stored) {
        VocIntake.require(stored.equals(reflection(VocIntake.object(stored.get("business_result")))),"미리보기 장부 변조/범위 오류");
    }
    public JsonObject preview() throws Exception {
        return locked(entry->{JsonObject b=binding(entry),r=reflection(outcome(entry,b));
            Path history=entry.resolve("reflection-results");SalesforceConnection.safe(history);Files.createDirectories(history);
            String name=VocIntake.string(r,"result_digest")+".json";Path p=history.resolve(name);
            if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)) {validatePreview(read(p));VocIntake.require(read(p).equals(r),"결과 지문 충돌");}
            else save(history,name,r);
            save(entry,"reflection-preview.json",r);return r.deepCopy();});
    }
    public JsonObject show() throws Exception {
        return locked(this::storedView);
    }
    /** Shared stored projection. Caller chooses the original write-lock or strict no-write read boundary. */
    private JsonObject storedView(Path entry) throws Exception {
        JsonObject b=binding(entry),result=outcome(entry,b),view=new JsonObject();
            Path policyFile=registry.resolve("execution-policy.json");SalesforceConnection.safe(policyFile);if(Files.exists(policyFile,LinkOption.NOFOLLOW_LINKS)) result=policyOutcome(entry,b);
            view.addProperty("workflow_directory",entry.resolve("workflow").toString());
            view.add("business_result",result);view.addProperty("actual_salesforce_write_status","BLOCKED");view.addProperty("actual_salesforce_read_status","STORED_SOURCE_NOT_CURRENT_VERIFICATION");
            Path file=entry.resolve("reflection-preview.json");boolean matches=false;String status="NOT_PREVIEWED";
            if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {JsonObject r=read(file);validatePreview(r);matches=r.get("business_result").equals(result);status=matches?"PREVIEW_ONLY":"STALE_PREVIEW";}
            Path versions=entry.resolve("policy-reflections");SalesforceConnection.safe(versions);
            if(Files.exists(versions,LinkOption.NOFOLLOW_LINKS)) {
                Path current=versions.resolve(ReviewLedger.hash(result.toString())).resolve("reflection.json");SalesforceConnection.safe(current);
                if(Files.exists(current,LinkOption.NOFOLLOW_LINKS)) {
                    JsonObject reflected=read(current),bound=reflected.getAsJsonObject("binding");JsonObject preview=policyReflection(result);
                    VocIntake.require(bound.get("scope").equals(scope.json()) && bound.get("preview").equals(preview),"반영 결과의 Scope/현재 결과 불일치");
                    status=VocIntake.string(reflected,"status");VocIntake.require(Set.of("HELD","RESULT_UNKNOWN","VERIFIED").contains(status),"반영 상태 오류");
                    VocIntake.require(NextAction.bool(reflected,"attempted")==Files.exists(current.resolveSibling("send-attempt.json"),LinkOption.NOFOLLOW_LINKS),"반영 장벽 유실/모순");
                    if(NextAction.bool(reflected,"attempted")) VocIntake.require(read(current.resolveSibling("send-attempt.json")).equals(bound),"반영 장벽 손상");
                    matches=true;view.add("actual_salesforce_write_status",reflected.get("actual_salesforce_write_status").deepCopy());view.add("reflection_transport_scope",reflected.get("transport_scope").deepCopy());
                    view.addProperty("reflection_verification","STORED_READBACK_NOT_CURRENT_EXTERNAL_CHECK");
                } else {status="STALE_REFLECTION";matches=false;}
            }
            view.addProperty("reflection_status",status);view.addProperty("reflection_matches_current_result",matches);return view;
    }
    /** No mkdir/lock/pin/write/source query. Exact host-selected registry, Scope, policy and workflow only. */
    public JsonObject readStored(Path expectedWorkflow,ExecutionPolicy policy) throws Exception {
        return readStored(expectedWorkflow,policy,()->{});
    }
    /** Deterministic read-boundary test seam; not an external transport or CLI option. */
    JsonObject readStored(Path expectedWorkflow,ExecutionPolicy policy,VisibilityFollowup.Step beforeReturn) throws Exception {
        Path entry=registry.resolve(scope.key()),flow=expectedWorkflow.toAbsolutePath().normalize();
        SalesforceConnection.safe(entry);SalesforceConnection.safe(flow);policy.requireBinding(scope,registry);policy.check(false,false);
        VocIntake.require(Files.isDirectory(entry,LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(flow,LinkOption.NOFOLLOW_LINKS),"기존 저장 연결 필요; 읽기에서 생성하지 않음");
        Map<String,String> before=storedFingerprint(entry);JsonObject b=binding(entry);
        VocIntake.require(SalesforceConnection.checkedFlow(entry,b).equals(flow),"CRM 읽기의 고정 workflow 불일치");
        VocIntake.require(read(registry.resolve("execution-policy.json")).equals(policy.json()),"현재 읽기 정책과 원래 고정 정책 불일치");
        JsonObject view=storedView(entry),current=view.getAsJsonObject("business_result");
        JsonArray validatedPastReflections=new JsonArray();
        Path versions=entry.resolve("policy-reflections");
        if(Files.exists(versions,LinkOption.NOFOLLOW_LINKS)) try(var children=Files.list(versions)) {
            var all=children.limit(65).toList();VocIntake.require(all.size()<=64,"단일 문의 반영 버전 읽기 한도");
            for(Path version:all) {validateStoredReflection(version,current,policy);validatedPastReflections.add(version.resolve("reflection.json").toString());}
        }
        beforeReturn.run();policy.check(false,false);
        VocIntake.require(read(registry.resolve("execution-policy.json")).equals(policy.json()) && binding(entry).equals(b),"읽는 중 CRM 정책·원문 결속 변경");
        VocIntake.require(policyOutcome(entry,b).equals(current) && before.equals(storedFingerprint(entry)),"읽는 중 업무결과·저장반영·현재권한 변경");
        if(VocIntake.string(view,"reflection_status").equals("STALE_REFLECTION")) view.add("validated_past_reflection_files",validatedPastReflections);
        return view;
    }
    private void validateStoredReflection(Path version,JsonObject current,ExecutionPolicy policy) throws Exception {
        SalesforceConnection.safe(version);VocIntake.require(Files.isDirectory(version,LinkOption.NOFOLLOW_LINKS) && version.getFileName().toString().matches("[a-f0-9]{64}"),"반영 버전 경로 불일치");
        JsonObject saved=read(version.resolve("reflection.json")),bound=saved.getAsJsonObject("binding"),preview=bound.getAsJsonObject("preview"),business=preview.getAsJsonObject("business_result");
        VocIntake.require(bound.get("scope").equals(scope.json()) && bound.get("execution_policy").equals(policy.json()),"저장 반영의 원래 Scope·정책 불일치");
        VocIntake.require(preview.equals(policyReflection(business)) && preview.get("result_digest").equals(new JsonPrimitive(version.getFileName().toString())),"저장 반영의 결과·본문 결속 불일치");
        for(String key:List.of("workflow_id","inquiry_id","work_id")) VocIntake.require(Objects.equals(business.get(key),current.get(key)),"다른 문의·업무의 저장 반영 금지");
        boolean attempted=NextAction.bool(saved,"attempted");String status=VocIntake.string(saved,"status");
        VocIntake.require(attempted?Set.of("RESULT_UNKNOWN","VERIFIED").contains(status):status.equals("HELD"),"저장 반영의 시도·상태 모순");
        Path barrier=version.resolve("send-attempt.json");SalesforceConnection.safe(barrier);
        VocIntake.require(attempted==Files.exists(barrier,LinkOption.NOFOLLOW_LINKS),"저장 송신 장벽 유실·모순");
        if(attempted) {
            VocIntake.require(read(barrier).equals(bound),"저장 송신 장벽 변경");
            Path body=version.resolve("request-body.json");SalesforceConnection.safe(body);
            VocIntake.require(VocIntake.readSmall(body,32768).equals(VocIntake.JSON.toJson(preview.getAsJsonObject("payload"))+"\n"),"저장 송신 본문 변경");
        }
        if(status.equals("VERIFIED")) {
            identity(VocIntake.string(saved,"comment_id"),"00a");
            if(saved.has("response_comment_id")) VocIntake.require(sameId(VocIntake.string(saved,"comment_id"),VocIntake.string(saved,"response_comment_id"),"00a"),"저장 생성응답·readback 댓글 불일치");
        }
        String transport=VocIntake.string(saved,"transport_scope");
        VocIntake.require(transport.equals("SYNTHETIC_SF_SUBPROCESS_ONLY")?VocIntake.string(saved,"actual_salesforce_write_status").equals("BLOCKED"):transport.equals("APPROVED_SINGLE_CASE_INTERNAL_COMMENT") && VocIntake.string(saved,"actual_salesforce_write_status").equals(status),"저장 합성·실제 반영 범위 불일치");
    }
    private static Map<String,String> storedFingerprint(Path root) throws Exception {
        SalesforceConnection.safe(root);Map<String,String> out=new TreeMap<>();long bytes=0;
        {
            for(Path file:SalesforceConnection.businessEvidencePaths(root,root.resolve("workflow"),8192)) {
                SalesforceConnection.safe(file);var a=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(a.isDirectory()) {out.put(root.relativize(file)+"/",a.fileKey()+":"+a.lastModifiedTime());continue;}
                VocIntake.require(a.isRegularFile() && a.size()<=VocWorkflow.evidenceFileLimit(root.resolve("workflow"),file) && (bytes+=a.size())<=134217728,"저장 반영 파일 범위·크기 오류");
                String digest=VocWorkflow.digest(file);var after=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                VocIntake.require(Objects.equals(a.fileKey(),after.fileKey()) && a.size()==after.size() && a.lastModifiedTime().equals(after.lastModifiedTime()),"읽는 중 저장 반영 변경");
                out.put(root.relativize(file).toString(),a.fileKey()+":"+a.lastModifiedTime()+":"+digest);
            }
        }return out;
    }
    /** sf 프로세스의 실제 허용목록. Java 주입 model 자체에는 자동 적용되지 않는다. */
    static Map<String,String> childEnvironment(Map<String,String> parent) {
        return VocIntake.childEnvironment(parent);
    }
    static ProcessBuilder isolatedModelProcess(List<String> command,Path directory,Map<String,String> parent) {
        return VocIntake.isolatedModelProcess(command,directory,parent);
    }
    static VocIntake.Transport noLiveModel() {return (command,directory,timeout)->{throw new IllegalArgumentException("BLOCKED: 새 라이브 AI 미승인. 합성 replay 또는 시험 transport 필요");};}
    /** 신뢰된 합성 답변 fixture. 현재 실행의 correlation/실제 tool 결과만 다시 연결한다. */
    public static VocIntake.Transport replay(Path directory) {
        Path root=directory.toAbsolutePath().normalize();SalesforceConnection.safe(root);int[] sequence={0};
        return (command,run,timeout)->{Path p=root.resolve((++sequence[0])+".json");JsonObject answer=read(p);
            if(Files.exists(run.resolve("input.json"))) {
                answer.add("voc_id",read(run.resolve("input.json")).get("source_record_id").deepCopy());
            } else if(run.getFileName().toString().equals("decision")) {
                String text=Files.readString(run.resolve("request.txt"));String[] pieces=text.split("\\nINPUT_JSON\\n",2);
                VocIntake.require(pieces.length==2,"합성 decision 요청 형식 오류");JsonObject input=VocIntake.parseObject(pieces[1]);
                answer.add("work_id",input.get("work_id").deepCopy());JsonArray ids=new JsonArray();
                for(JsonElement row:input.getAsJsonObject("observations").getAsJsonArray("observations")) ids.add(row.getAsJsonObject().getAsJsonObject("response").get("result_id").deepCopy());
                answer.add("evidence_ids",ids);
            } else if(answer.has("kind") && VocIntake.string(answer,"kind").equals("OBSERVATIONS")) {
                JsonObject feedback=read(run.resolve("request.txt"));answer.add("observations",feedback.get("tool_results").deepCopy());
            }
            JsonObject event=new JsonObject();event.addProperty("type","result");event.addProperty("exit_code",0);event.add("error",JsonNull.INSTANCE);
            event.addProperty("session_id",sequence[0]==1?"adapter-replay-classifier":"adapter-replay-investigation");event.addProperty("text",answer.toString());
            VocIntake.writeNew(run.resolve("stdout.jsonl"),event.toString());VocIntake.writeNew(run.resolve("stderr.txt"),"");return new VocIntake.CallResult(0,false);};
    }

    /** 실제 쓰기용 생성자/flag 없음. 계약 반영 transport는 정확한 loopback만 제공한다. */
    public static final class LoopbackReflection {
        private final SalesforceConnection.Scope transportScope;
        public LoopbackReflection(String endpoint) {transportScope=new SalesforceConnection.Scope(endpoint,"00D000000000001","500000000000001",true);}
        String endpoint() {return transportScope.endpoint();}
        JsonObject call(String method,String resource,JsonObject payload) throws Exception {return SalesforceConnection.http(transportScope,method,resource,payload);}
    }
    /** 테스트 전용: 기존 업무 결과 -> 댓글 -> 독립 HTTP GET. 실 org transport로 전환 불가. */
    public JsonObject reflectForTest(LoopbackReflection transport) throws Exception {
        Objects.requireNonNull(transport);
        return locked(entry->{JsonObject b=binding(entry);JsonObject current=checkedSource(scope,reader);
            JsonObject original=b.getAsJsonObject("source_original"),comparison=current.deepCopy();comparison.add("Id",original.get("Id").deepCopy());
            VocIntake.require(SalesforceConnection.sourceHash(comparison).equals(VocIntake.string(b,"source_digest")),"원문 변경: 반영 보류");
            JsonObject preview=reflection(outcome(entry,b));Path record=entry.resolve("mock-reflection.json"),attempt=entry.resolve("mock-send-attempt.json");
            JsonObject state;
            if(Files.exists(record,LinkOption.NOFOLLOW_LINKS)) state=read(record);
            else {state=new JsonObject();state.add("preview",preview);state.addProperty("attempted",false);state.addProperty("mock_status","DRY_RUN");state.addProperty("mock_endpoint",transport.endpoint());}
            VocIntake.require(state.get("preview").equals(preview) && VocIntake.string(state,"mock_endpoint").equals(transport.endpoint()),"결과 버전/고정 endpoint 변경: 이전 모의 송신 보존");
            JsonObject barrier=new JsonObject();barrier.add("preview",preview.deepCopy());barrier.addProperty("mock_endpoint",transport.endpoint());
            boolean attempted=NextAction.bool(state,"attempted");SalesforceConnection.safe(attempt);
            VocIntake.require(attempted==Files.exists(attempt,LinkOption.NOFOLLOW_LINKS),"모의 시도 장벽 불일치");
            VocIntake.require((!attempted && Set.of("DRY_RUN","HELD").contains(VocIntake.string(state,"mock_status")))
                || (attempted && Set.of("RESULT_UNKNOWN","VERIFIED").contains(VocIntake.string(state,"mock_status"))),"모의 시도/상태 모순");
            if(attempted) VocIntake.require(read(attempt).equals(barrier),"모의 시도 장벽 손상");
            try {
                boolean found=mockReadback(transport,state,preview);
                if(found) {VocIntake.require(attempted,"로컬 시도 없는 marker는 성공 근거 아님");state.addProperty("mock_status","VERIFIED");}
                else if(!attempted) {
                    try(FileChannel c=FileChannel.open(attempt,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {var bytes=StandardCharsets.UTF_8.encode(barrier.toString());while(bytes.hasRemaining()) c.write(bytes);c.force(true);}
                    state.addProperty("attempted",true);state.addProperty("mock_status","RESULT_UNKNOWN");save(entry,"mock-reflection.json",state);
                    transport.call("POST",SalesforceConnection.API+"sobjects/CaseComment",preview.getAsJsonObject("payload"));
                    state.addProperty("mock_status",mockReadback(transport,state,preview)?"VERIFIED":"RESULT_UNKNOWN");
                } else state.addProperty("mock_status","RESULT_UNKNOWN");
            } catch(Exception failure) {state.addProperty("mock_status",NextAction.bool(state,"attempted")?"RESULT_UNKNOWN":"HELD");state.addProperty("error_code","MOCK_IO_OR_READBACK_UNCONFIRMED");}
            state.addProperty("actual_salesforce_write_status","BLOCKED");state.addProperty("transport_scope","SYNTHETIC_LOOPBACK_ONLY");save(entry,"mock-reflection.json",state);return state.deepCopy();});
    }
    private boolean mockReadback(LoopbackReflection transport,JsonObject state,JsonObject preview) throws Exception {
        String q="SELECT Id, ParentId, CommentBody, IsPublished FROM CaseComment WHERE ParentId = '"+scope.caseId()+"'";
        JsonObject response=transport.call("GET",SalesforceConnection.API+"query/?q="+URLEncoder.encode(q,StandardCharsets.UTF_8),null);
        VocIntake.require(NextAction.bool(response,"done") && !response.has("nextRecordsUrl") && response.getAsJsonArray("records").size()<=100
            && WorkLedger.integer(response,"totalSize")==response.getAsJsonArray("records").size(),"독립 조회 미완료/한도 초과");int count=0;
        JsonObject payload=preview.getAsJsonObject("payload");String marker=VocIntake.string(preview,"marker");
        for(JsonElement item:response.getAsJsonArray("records")) {JsonObject row=VocIntake.object(item);if(!VocIntake.string(row,"CommentBody").startsWith(marker+"\n")) continue;
            VocIntake.require(sameId(VocIntake.string(row,"ParentId"),scope.caseId(),"500") && row.get("CommentBody").equals(payload.get("CommentBody")) && !NextAction.bool(row,"IsPublished"),"readback 부모/본문/공개 불일치");
            identity(VocIntake.string(row,"Id"),"00a");state.add("comment_id",row.get("Id").deepCopy());count++;
        }
        VocIntake.require(count<=1,"동일 marker 중복");return count==1;
    }
}
