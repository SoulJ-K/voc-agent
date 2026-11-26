import com.google.gson.*;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** 고정 Case read-only polling. 실행/검토 장부는 A와 기존 B/core를 재사용한다. */
public final class SalesforcePollingRunner {
    @FunctionalInterface interface Source {Batch fetch(Instant since) throws Exception;}
    record Batch(JsonObject organization,JsonObject sourceCase,JsonArray comments,boolean complete,JsonObject providerAudit) {
        Batch(JsonObject org,JsonObject raw,JsonArray rows,boolean complete) {this(org,raw,rows,complete,null);}
    }
    private final Path root,adapterRegistry,template,workflowConfig,tool;
    private final SalesforceAdapter.Scope scope;
    private final Source source;
    private final VocIntake.Transport replay;
    private final JsonObject reviewers;
    private final Instant initialSince;
    private SalesforceAdapter.ExecutionPolicy executionPolicy;
    SalesforcePollingRunner(Path registry,Path adapterRegistry,SalesforceAdapter.Scope scope,Source source,Path template,Path workflowConfig,Path tool,VocIntake.Transport replay,JsonObject trustedReviewers,Instant since) throws Exception {
        this.root=VocInboxRunner.scratchPath(registry);this.adapterRegistry=VocInboxRunner.scratchPath(adapterRegistry);this.scope=scope;this.source=source;this.template=VocInboxRunner.scratchPath(template);this.workflowConfig=VocInboxRunner.scratchPath(workflowConfig);this.tool=tool.toAbsolutePath().normalize();VocInboxRunner.noLinks(this.tool);this.replay=Objects.requireNonNull(replay);this.initialSince=Objects.requireNonNull(since);
        VocIntake.require(!root.startsWith(this.adapterRegistry) && !this.adapterRegistry.startsWith(root),"poll 장부와 A registry 분리 필요");reviewers=new JsonObject();VocIntake.require(trustedReviewers.size()<=20,"고정 reviewer 매핑 최대 20개");for(String literal:trustedReviewers.keySet()) {String canonical=SalesforceAdapter.identity(literal,"005");VocIntake.require(!reviewers.has(canonical),"CreatedBy canonical 매핑 중복");reviewers.addProperty(canonical,VocIntake.string(trustedReviewers,literal));}
    }
    static JsonObject read(Path p) throws Exception {return VocInboxRunner.read(p);}
    static JsonObject report(String status,int polls,int processed,int rejected,int duplicates,Instant since) {JsonObject r=new JsonObject();r.addProperty("status",status);r.addProperty("polls",polls);r.addProperty("processed",processed);r.addProperty("rejected",rejected);r.addProperty("duplicates",duplicates);r.addProperty("duplicate_rejected",0);r.addProperty("duplicate_conflicts",0);r.addProperty("since",since.toString());r.addProperty("actual_salesforce_poll_verification","NOT_VERIFIED");r.addProperty("actual_employee_authentication","NOT_VERIFIED");r.addProperty("actual_salesforce_write_status","BLOCKED");r.addProperty("model_transport","TRUSTED_SYNTHETIC_REPLAY_ONLY");return r;}
    JsonObject descriptor() throws Exception {JsonObject d=new JsonObject();if(executionPolicy!=null) d.add("execution_policy",executionPolicy.json());d.add("scope",scope.json());d.addProperty("adapter_registry",adapterRegistry.toString());d.addProperty("template",template.toString());d.addProperty("template_digest",VocWorkflow.digest(template));d.addProperty("workflow_config",workflowConfig.toString());d.addProperty("config_digest",VocWorkflow.digest(workflowConfig));d.addProperty("tool",tool.toString());d.add("creator_reviewers",reviewers.deepCopy());d.addProperty("initial_since",initialSince.toString());d.addProperty("transport","FIXED_CASE_READ_ONLY");return d;}
    static void audit(Path path,JsonObject value) throws Exception {
        VocInboxRunner.noLinks(path);byte[] bytes=(VocIntake.JSON.toJson(value)+"\n").getBytes(StandardCharsets.UTF_8);VocIntake.require(bytes.length<=2097152,"poll 원문 audit 한도");try(FileChannel c=FileChannel.open(path,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {ByteBuffer b=ByteBuffer.wrap(bytes);while(b.hasRemaining()) c.write(b);c.force(true);}
    }
    record Row(JsonObject raw,JsonObject identity,String digest,Instant at) {}
    Row row(JsonObject raw) {
        String id=SalesforceAdapter.identity(VocIntake.string(raw,"Id"),"00a"),parent=SalesforceAdapter.identity(VocIntake.string(raw,"ParentId"),"500"),creator=SalesforceAdapter.identity(VocIntake.string(raw,"CreatedById"),"005");VocIntake.require(parent.equals(SalesforceAdapter.identity(scope.caseId(),"500")) && !NextAction.bool(raw,"IsPublished"),"공급자 댓글 부모/비공개 불일치");
        for(String[] pair:new String[][]{{"id_identity",id},{"parent_identity",parent},{"creator_identity",creator}}) if(raw.has(pair[0])) VocIntake.require(VocIntake.string(raw,pair[0]).equals(pair[1]),"공급자 canonical ID 불일치");Instant at=SalesforceCommentSource.createdAt(VocIntake.string(raw,"CreatedDate"));String body=VocIntake.string(raw,"CommentBody");VocIntake.require(body.getBytes(StandardCharsets.UTF_8).length<=4000,"공급자 댓글 본문 한도");JsonObject identity=new JsonObject();identity.addProperty("Id",id);identity.addProperty("ParentId",parent);identity.addProperty("CreatedById",creator);identity.addProperty("CreatedDate",at.toString());identity.addProperty("CommentBody",body);identity.addProperty("IsPublished",false);return new Row(raw.deepCopy(),identity,VocInboxRunner.digest(identity),at);
    }
    List<Row> check(Batch batch,Instant since) throws Exception {
        VocIntake.require(batch!=null && batch.complete() && batch.comments()!=null && batch.comments().size()<=100,"공급자 페이지 미완료/한도 오류");SalesforceAdapter.Reader snapshot=snapshot(batch);SalesforceAdapter.checkedSource(scope,snapshot);List<Row> rows=new ArrayList<>();Set<String> ids=new HashSet<>();Row previous=null;Instant lower=Instant.ofEpochMilli(since.toEpochMilli());
        for(JsonElement raw:batch.comments()) {Row row=row(VocIntake.object(raw));VocIntake.require(ids.add(VocIntake.string(row.identity(),"Id")) && !row.at().isBefore(lower),"공급자 중복/경계 이전 댓글");if(previous!=null) VocIntake.require(compare(previous,row)<=0,"공급자 댓글 정렬 모순");rows.add(row);previous=row;}return rows;
    }
    static int compare(Row a,Row b) {int time=a.at().compareTo(b.at());return time!=0?time:VocIntake.string(a.identity(),"Id").compareTo(VocIntake.string(b.identity(),"Id"));}
    static SalesforceAdapter.Reader snapshot(Batch batch) {return new SalesforceAdapter.Reader() {public JsonObject organization() {return batch.organization().deepCopy();}public JsonObject caseRecord(String id) {return batch.sourceCase().deepCopy();}};}
    JsonObject event(Row row) {
        try {
            JsonObject body=VocIntake.parseObject(VocIntake.string(row.raw(),"CommentBody"));String type=VocIntake.string(body,"type");VocIntake.fields(body,type.equals("REPLY")?new String[]{"protocol","type","workflow_id","inquiry_id","work_id","request_id","request_version","item_id","reply"}:new String[]{"protocol","type","workflow_id","inquiry_id","work_id","request_id","request_version","item_id"});VocInboxRunner.eventRequire(VocIntake.string(body,"protocol").equals("VOC_SCREEN_REPLY_V1") && Set.of("REPLY","ACCEPT_REVIEW").contains(type),"지원하지 않는 structured 댓글 protocol/type");String creator=VocIntake.string(row.identity(),"CreatedById");VocInboxRunner.eventRequire(reviewers.has(creator),"신뢰 설정에 없는 공급자 CreatedBy");JsonObject e=new JsonObject();e.addProperty("type",type);e.addProperty("synthetic",true);e.addProperty("org_id",SalesforceAdapter.identity(scope.orgId(),"00D"));e.addProperty("case_id",VocIntake.string(row.identity(),"ParentId"));e.addProperty("comment_id",VocIntake.string(row.identity(),"Id"));e.addProperty("created_by_id",creator);for(String k:List.of("workflow_id","inquiry_id","work_id","request_id","request_version","item_id")) e.add(k,body.get(k).deepCopy());if(type.equals("REPLY")) {JsonObject reply=VocIntake.object(body.get("reply")).deepCopy();VocIntake.fields(reply,"request_id","request_version","work_id","reply_id","items");for(JsonElement item:VocIntake.array(reply,"items")) VocIntake.object(item);reply.addProperty("reply_id","sf-"+VocIntake.string(row.identity(),"Id"));e.add("reply",reply);}return e;
        }catch(VocInboxRunner.EventRejected rejected) {throw rejected;}catch(IllegalArgumentException | IllegalStateException invalid) {throw new VocInboxRunner.EventRejected("structured 댓글 형식 오류");}
    }
    String process(Row row,VocInboxRunner inbox) throws Exception {
        String key=VocIntake.string(row.identity(),"Id");Path intent=root.resolve("comment-"+key+".intent.json"),result=root.resolve("comment-"+key+".result.json");VocInboxRunner.noLinks(intent);VocInboxRunner.noLinks(result);
        if(Files.exists(intent,LinkOption.NOFOLLOW_LINKS)) {
            JsonObject original=read(intent);VocIntake.fields(original,"digest","raw");Row old=row(VocIntake.object(original.get("raw")));VocIntake.require(old.digest().equals(VocIntake.string(original,"digest")),"댓글 의도 장부 손상");
            // 불명/손상 결과가 본문 충돌보다 우선한다. 확정 전에는 후속 댓글도 소비하지 않는다.
            if(!Files.exists(result,LinkOption.NOFOLLOW_LINKS)) return "UNKNOWN_NO_RETRY";
            JsonObject prior=read(result);VocIntake.fields(prior,"digest","status","receipt");String priorStatus=VocIntake.string(prior,"status");VocIntake.require(VocIntake.string(prior,"digest").equals(old.digest()) && Set.of("APPLIED","REJECTED").contains(priorStatus),"댓글 결과 장부 손상");JsonObject receipt=VocIntake.object(prior.get("receipt"));
            if(priorStatus.equals("APPLIED")) VocIntake.require(Set.of("APPLIED","DUPLICATE").contains(VocIntake.string(receipt,"status")),"댓글 접수결과 불명/손상");else VocIntake.string(receipt,"reason");
            if(!old.digest().equals(row.digest())) return "REJECTED_CONFLICT";
            if(priorStatus.equals("APPLIED")) {
                // 현재 작성자 권한만 검증한다. 저장된 handler/GET은 재실행하지 않는다.
                try {inbox.validate(event(row));}catch(VocInboxRunner.EventRejected refused) {return "REJECTED_CURRENT_AUTHORITY";}
            }
            return "DUPLICATE";
        }
        VocIntake.require(!Files.exists(result,LinkOption.NOFOLLOW_LINKS),"의도 없는 댓글 결과 기록");JsonObject started=new JsonObject();started.addProperty("digest",row.digest());started.add("raw",row.raw().deepCopy());VocInboxRunner.create(intent,started);JsonObject complete=new JsonObject();complete.addProperty("digest",row.digest());
        try {JsonObject receipt=inbox.receive(event(row));if(VocIntake.string(receipt,"status").equals("UNKNOWN_NO_RETRY")) return "UNKNOWN_NO_RETRY";complete.addProperty("status","APPLIED");complete.add("receipt",receipt);}catch(VocInboxRunner.EventRejected rejected) {complete.addProperty("status","REJECTED");JsonObject receipt=new JsonObject();receipt.addProperty("reason",rejected.getMessage());complete.add("receipt",receipt);}
        VocInboxRunner.create(result,complete);return VocIntake.string(complete,"status");
    }
    JsonObject run(int maxPolls,int maxEvents,long runtimeMs,long intervalMs,Instant deadline,Path stopFile) throws Exception {
        VocIntake.require(maxPolls>=1 && maxPolls<=1000 && maxEvents>=1 && maxEvents<=1000 && runtimeMs>=1 && runtimeMs<=Duration.ofHours(3).toMillis() && intervalMs>=1 && intervalMs<=60000 && !deadline.isAfter(Instant.now().plus(Duration.ofHours(3))),"유한 polling 한도/deadline 오류");Path stop=VocInboxRunner.scratchPath(stopFile);Instant since=initialSince;int polls=0,processed=0,rejected=0,duplicates=0,duplicateRejected=0,duplicateConflicts=0;long start=System.nanoTime();
        if(scope==null || !scope.approvedSynthetic()) return report("BLOCKED_EXACT_CASE_REQUIRED",0,0,0,0,since);
        if(executionPolicy!=null) {executionPolicy.requireBinding(scope,adapterRegistry);executionPolicy.check(false,false);VocIntake.require(!deadline.isAfter(executionPolicy.expires()),"poll deadline은 승인 만료 이내만 허용");}
        String boundary=boundary(start,runtimeMs,deadline,stop);if(boundary!=null) return report(boundary,0,0,0,0,since);
        Files.createDirectories(root);VocInboxRunner.noLinks(root.resolve(".poll.lock"));try(FileChannel c=FileChannel.open(root.resolve(".poll.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"poll 진행 잠금 필요");JsonObject descriptor=descriptor();Path meta=root.resolve("poll-scope.json");if(Files.exists(meta,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(meta).equals(descriptor),"poll 고정 scope/정책/초기 cursor 변경 금지");else VocInboxRunner.create(meta,descriptor);
            Path cursor=root.resolve("poll-cursor.json");if(Files.exists(cursor,LinkOption.NOFOLLOW_LINKS)) {JsonObject saved=read(cursor);VocIntake.fields(saved,"scope_digest","since");VocIntake.require(VocIntake.string(saved,"scope_digest").equals(VocInboxRunner.digest(descriptor)),"poll cursor 범위 변경");since=Instant.parse(VocIntake.string(saved,"since"));VocIntake.require(!since.isBefore(initialSince),"poll cursor 되감기 오류");}
            JsonObject config=new JsonObject();config.addProperty("schema_version",1);config.addProperty("synthetic",true);config.add("bindings",new JsonArray());VocInboxRunner inbox=new VocInboxRunner(root.resolve("inbox"),config);String exit="MAX_POLLS",reason=null;
            outer:while(polls<maxPolls && processed<maxEvents) {
                boundary=boundary(start,runtimeMs,deadline,stop);if(boundary!=null) {exit=boundary;break;}
                try {
                    if(executionPolicy!=null) executionPolicy.check(false,false);polls++;Batch batch=Objects.requireNonNull(source).fetch(since);List<Row> rows=check(batch,since);JsonObject raw=new JsonObject();raw.addProperty("since",since.toString());raw.add("organization",batch.organization().deepCopy());raw.add("source_case",batch.sourceCase().deepCopy());raw.add("records",batch.comments().deepCopy());if(batch.providerAudit()!=null) raw.add("provider_audit",batch.providerAudit().deepCopy());audit(root.resolve("poll-audit-"+UUID.randomUUID()+".json"),raw);
                    boundary=boundary(start,runtimeMs,deadline,stop);if(boundary!=null) {exit=boundary;break;}
                    if(executionPolicy!=null) executionPolicy.check(false,false);Path flow=new SalesforceAdapter(adapterRegistry,scope,snapshot(batch)).receive(template,workflowConfig,tool,replay);Path sourceFile=root.resolve("inbox/case-source.json");if(Files.exists(sourceFile,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(sourceFile).equals(descriptor),"poll binding source 변경");else VocInboxRunner.create(sourceFile,descriptor);inbox.bindReceivedCase(flow,scope,reviewers,descriptor);
                    String flowStatus=VocIntake.string(VocWorkflow.load(flow),"status");if(Set.of("HELD","RESULT_UNKNOWN","STOPPED","RUNNING").contains(flowStatus)) {exit="HELD_START_OR_WORKFLOW";break;}
                    for(Row row:rows) {
                        boundary=boundary(start,runtimeMs,deadline,stop);if(boundary!=null) {exit=boundary;break outer;}
                        if(executionPolicy!=null) executionPolicy.check(false,false);String outcome=process(row,inbox);if(outcome.equals("UNKNOWN_NO_RETRY")) {exit="HELD_SOURCE_OR_SYSTEM";reason="수신 의도 이후 불명 결과. 자동 재호출 금지";break outer;}
                        if(outcome.equals("DUPLICATE")) duplicates++;else if(outcome.equals("REJECTED_CURRENT_AUTHORITY")) duplicateRejected++;else if(outcome.equals("REJECTED_CONFLICT")) duplicateConflicts++;else {processed++;if(outcome.startsWith("REJECTED")) rejected++;}Instant nextSince=row.at().isAfter(since)?row.at():since;JsonObject saved=new JsonObject();saved.addProperty("scope_digest",VocInboxRunner.digest(descriptor));saved.addProperty("since",nextSince.toString());VocInboxRunner.noLinks(cursor);WorkLifecycle.persist(cursor,saved);since=nextSince;if(processed>=maxEvents) {exit="MAX_EVENTS";break outer;}
                    }
                }catch(Exception system) {exit="HELD_SOURCE_OR_SYSTEM";reason=system.getClass().getSimpleName()+": 공급자/현재권한검사/연결기록 확인 실패. cursor 영구 skip 금지";break;}
                if(polls<maxPolls) {long remaining=runtimeMs-Duration.ofNanos(System.nanoTime()-start).toMillis(),until=Duration.between(Instant.now(),deadline).toMillis();if(remaining>0 && until>0) Thread.sleep(Math.min(intervalMs,Math.min(remaining,until)));}
            }
            JsonObject result=report(exit,polls,processed,rejected,duplicates,since);if(executionPolicy!=null) result.addProperty("model_transport","SINGLE_SCOPE_POLICY_GATED_HERMES_OR_TRUSTED_TEST_TRANSPORT");result.addProperty("duplicate_rejected",duplicateRejected);result.addProperty("duplicate_conflicts",duplicateConflicts);if(reason!=null) result.addProperty("reason",reason);result.addProperty("poll_registry",root.toString());return result;
        }
    }
    static String boundary(long start,long runtime,Instant deadline,Path stop) {if(!Instant.now().isBefore(deadline)) return "DEADLINE";if(Duration.ofNanos(System.nanoTime()-start).toMillis()>=runtime) return "MAX_RUNTIME";VocInboxRunner.noLinks(stop);return Files.exists(stop,LinkOption.NOFOLLOW_LINKS)?"STOP":null;}
    @FunctionalInterface interface SourceFactory {Source create(SalesforceAdapter.Scope scope) throws Exception;}
    static Source salesforce(SalesforceAdapter.Scope scope) {
        return salesforce(scope,new SalesforceAdapter.SfReader(scope));
    }
    /** 신뢰된 Java 시험 주입 전용. 제품 CLI에는 fake 경로/활성화 옵션을 노출하지 않는다. */
    static Source salesforce(SalesforceAdapter.Scope scope,SalesforceAdapter.SfReader reader) {
        var comments=new SalesforceCommentSource(scope,reader);
        return since->{JsonObject page=comments.fetch(since);VocIntake.require(WorkLedger.integer(page,"schema_version")==1 && VocIntake.string(page,"source").equals("salesforce-casecomment") && VocIntake.string(page,"since").equals(since.toString()) && VocIntake.string(page,"org_id").equals(scope.orgId()) && VocIntake.string(page,"case_id").equals(scope.caseId()) && VocIntake.string(page,"org_identity").equals(SalesforceAdapter.identity(scope.orgId(),"00D")) && VocIntake.string(page,"case_identity").equals(SalesforceAdapter.identity(scope.caseId(),"500")),"댓글 Source 공유 scope 계약 불일치");return new Batch(reader.organization(),VocIntake.object(page.get("source_case")),page.getAsJsonArray("records").deepCopy(),NextAction.bool(page,"done") && !page.has("nextRecordsUrl") && WorkLedger.integer(page,"totalSize")==page.getAsJsonArray("records").size(),page);};
    }
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err,null,null));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,SourceFactory testSource,VocIntake.Transport testReplay) {
        if(args.length==2 && args[0].equals("--discovery-settings")) return SalesforceDiscoveryRunner.cli(args[1],out,err);
        if(args.length==1 && args[0].equals("--help")) out.println("새 문의 자동 발견: inbox.sh poll --discovery-settings <새 합성시험 묶음 승인설정.json>\n발견→선저장→별도 순차 엔진 실행. 기존 단일 Case 승인과 별개이며 org/작성자/고유 시험표식/주문/기간을 제한합니다. 실 org 조회·실AI는 새 명시 승인이 필요하고 댓글 쓰기·고객발송은 하지 않습니다.");
        if(args.length==1 && args[0].equals("--help")) {out.println("고정 Case polling: inbox.sh poll --settings <현재 프로필 scratch/설정.json>\nSource는 SalesforceCommentSource의 고정 sf 읽기. scope_file 미지정/미승인 시 fetch 0회. 기본 모델은 합성 replay. execution_policy 추가 시 model_replay:null 필수이며 단일 Scope/장부/고정모델/유한 만료 정책을 재사용. 쓰기·고객 발송은 poll에서 하지 않음. max_polls/max_events/max_runtime_ms/interval_ms/deadline/stop_file 필수, 최대3시간. 실 org polling 검증은 호스트 담당·미확인.");return 0;}
        try {
            VocIntake.require(args.length==2 && args[0].equals("--settings"),"--settings 파일 하나 필요");Path file=VocInboxRunner.scratchPath(Path.of(args[1]));JsonObject c=read(file);
            List<String> keys=new ArrayList<>(List.of("schema_version","scope_file","registry","adapter_registry","template","workflow_config","model_replay","creator_reviewers","since","max_polls","max_events","max_runtime_ms","interval_ms","deadline","stop_file"));boolean policyMode=c.has("execution_policy");if(policyMode) keys.add("execution_policy");VocIntake.fields(c,keys.toArray(String[]::new));VocIntake.require(WorkLedger.integer(c,"schema_version")==1,"poll 설정 schema 오류");
            if(c.get("scope_file").isJsonNull()) {out.println(VocIntake.JSON.toJson(report("BLOCKED_EXACT_CASE_REQUIRED",0,0,0,0,Instant.parse(VocIntake.string(c,"since")))));return 2;}
            SalesforceAdapter.Scope scope=SalesforceCli.scope(VocInboxRunner.scratchPath(Path.of(VocIntake.string(c,"scope_file"))));if(!scope.approvedSynthetic()) {out.println(VocIntake.JSON.toJson(report("BLOCKED_EXACT_CASE_REQUIRED",0,0,0,0,Instant.parse(VocIntake.string(c,"since")))));return 2;}
            Path root=VocInboxRunner.scratchPath(Path.of(VocIntake.string(c,"registry")));SalesforceAdapter.ExecutionPolicy policy=null;VocIntake.Transport model;JsonObject pin=new JsonObject();
            if(policyMode) {
                VocIntake.require(c.get("model_replay").isJsonNull(),"정책 모델과 replay 동시 선택 금지");policy=SalesforceAdapter.ExecutionPolicy.load(Path.of(VocIntake.string(c,"execution_policy")),scope,Path.of(VocIntake.string(c,"adapter_registry")));model=policy.model(testReplay);policy.pin();pin.add("execution_policy",policy.json());
            } else {
                Path replays=VocInboxRunner.scratchPath(Path.of(VocIntake.string(c,"model_replay")));JsonObject replayManifest=new JsonObject();for(int i=1;i<=6;i++) {Path p=replays.resolve(i+".json");VocInboxRunner.noLinks(p);if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)) replayManifest.addProperty(p.getFileName().toString(),VocWorkflow.digest(p));}VocIntake.require(!replayManifest.isEmpty(),"명시적 합성 replay fixture 필요. 라이브 모델 대체 금지");
                model=testReplay==null?SalesforceAdapter.replay(replays):testReplay;pin.addProperty("model_replay",replays.toString());pin.add("fixtures",replayManifest);
            }
            SourceFactory factory=testSource==null?SalesforcePollingRunner::salesforce:testSource;var runner=new SalesforcePollingRunner(root,Path.of(VocIntake.string(c,"adapter_registry")),scope,factory.create(scope),Path.of(VocIntake.string(c,"template")),Path.of(VocIntake.string(c,"workflow_config")),Path.of(System.getProperty("voc.tool.home","tools/voc-intake")),model,VocIntake.object(c.get("creator_reviewers")),Instant.parse(VocIntake.string(c,"since")));runner.executionPolicy=policy;
            Files.createDirectories(root);Path pinned=root.resolve("cli-replay.json");VocInboxRunner.noLinks(pinned);if(Files.exists(pinned,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(pinned).equals(pin),"재시작 모델/replay 정책 변경 금지");else VocInboxRunner.create(pinned,pin);
            JsonObject result=runner.run(WorkLedger.integer(c,"max_polls"),WorkLedger.integer(c,"max_events"),WorkLedger.integer(c,"max_runtime_ms"),WorkLedger.integer(c,"interval_ms"),Instant.parse(VocIntake.string(c,"deadline")),Path.of(VocIntake.string(c,"stop_file")));out.println(VocIntake.JSON.toJson(result));return VocIntake.string(result,"status").startsWith("HELD")?2:0;
        }catch(Exception failure) {err.println("POLL_BLOCKED_OR_FAILED: "+failure.getClass().getSimpleName()+" (원시 sf 오류/자격증명 비공개)");return 1;}
    }
}
