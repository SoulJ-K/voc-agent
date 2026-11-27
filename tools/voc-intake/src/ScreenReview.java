import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** 화면 검토 인수·수신·현재 자료 검증. 외부 수정·AI·고객 발송은 실행하지 않는다. */
public final class ScreenReview {
    record Hooks(DisplayInvestigation.Reader reader,VisibilityFollowup.Step beforeCommit) {}
    static final Hooks DEFAULT=new Hooks(SyntheticDisplayService::lookup,()->{});
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static Path journal(Path root) {return root.resolve("screen-review.json");}
    /** Required connection is independent of journal availability; never downgrade lost history to legacy. */
    static boolean connected(Path root) {
        Path other=root.resolve("display-handoff.json");
        if(Files.exists(root.resolve("state.json"),LinkOption.NOFOLLOW_LINKS)) try {
            JsonObject state=read(root.resolve("state.json"));
            if(new JsonPrimitive(other.toString()).equals(state.get("human_request"))) {
                JsonObject active=read(other);
                for(String k:List.of("workflow_id","inquiry_id","work_id","action_id"))
                    VocIntake.require(active.get(k).equals(state.get(k)),"다른 문의의 담당 요청 연결 금지");
                VocIntake.require(!new JsonPrimitive("REQUEST_SCREEN_FILTER_REVIEW").equals(active.get("needed_action"))
                    && new JsonPrimitive("NOT_CONNECTED").equals(active.get("response_handler_status")),"별도 담당 요청 형식 오류");
                return false;
            }
        } catch(Exception invalid) {throw new IllegalArgumentException("담당 업무 변경 기록을 확인할 수 없습니다",invalid);}
        if(Files.exists(journal(root),LinkOption.NOFOLLOW_LINKS)) return true;
        Path original=root.resolve("human-request.json");if(!Files.exists(original,LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            VocIntake.require(Files.isRegularFile(original,LinkOption.NOFOLLOW_LINKS),"화면 검토 원래 요청의 정규 파일 필요");JsonObject request=read(original);
            if(new JsonPrimitive("SCREEN_REPLY_HANDLE_CONNECTED").equals(request.get("response_handler_status"))) return true;
            // Optional policy alone does not connect unrelated human requests or pre-request initialization.
            return new JsonPrimitive("REQUEST_SCREEN_FILTER_REVIEW").equals(request.get("needed_action")) && read(root.resolve("config.json")).has("screen_review_policy");
        } catch(Exception unavailable) {throw new IllegalArgumentException("화면 검토 연결 필요 여부 확인 불가",unavailable);}
    }
    static void validatePolicy(JsonObject p) {
        String[] fields=p.has("scope")?new String[]{"schema_version","synthetic","version","service_actor","service_permissions","external_action_permission","reviewers","scope"}:new String[]{"schema_version","synthetic","version","service_actor","service_permissions","external_action_permission","reviewers"};
        VocIntake.fields(p,fields);VocIntake.require(WorkLedger.integer(p,"schema_version")==1 && NextAction.bool(p,"synthetic") && VocIntake.string(p,"external_action_permission").equals("NONE"),"합성 읽기 전용 화면 검토 정책 필요");VocIntake.string(p,"version");VocIntake.string(p,"service_actor");Set<String> permissions=NextAction.strings(p,"service_permissions");VocIntake.require(Set.of("READ_SCREEN_REVIEW","VERIFY_SCREEN_REVIEW").containsAll(permissions),"화면 검토 서비스 동작 범위 오류");Set<String> actors=new HashSet<>();
        for(JsonElement raw:VocIntake.array(p,"reviewers")) {JsonObject a=raw.getAsJsonObject();VocIntake.fields(a,"actor","role","active","order_ids","store_ids","permissions");VocIntake.require(actors.add(VocIntake.string(a,"actor")),"화면 검토자 중복");VocIntake.string(a,"role");NextAction.bool(a,"active");NextAction.strings(a,"order_ids");NextAction.strings(a,"store_ids");VocIntake.require(Set.of("ACCEPT_REVIEW","RESPOND_REVIEW").containsAll(NextAction.strings(a,"permissions")),"검토 인수·응답 권한만 허용");}
    }
    static JsonObject scope(JsonObject s) {JsonObject r=new JsonObject();for(String k:List.of("workflow_id","inquiry_id","work_id","action_id","target")) r.add(k,s.get(k).deepCopy());return r;}
    static void bind(Path root,JsonObject s,JsonObject request) throws Exception {
        VocIntake.require(!Files.exists(journal(root),LinkOption.NOFOLLOW_LINKS),"기존 화면 검토 초기화 금지");JsonObject p=read(root.resolve("screen-review-policy-template.json"));validatePolicy(p);VocIntake.require(p.get("service_actor").equals(s.get("actor")),"검토 서비스 계정 불일치");p.add("scope",scope(s));WorkLifecycle.persist(root.resolve("screen-review-policy.json"),p);
        request.addProperty("scope","SCREEN_FILTER_REVIEW_ONLY");request.addProperty("requested_role","DISPLAY_REVIEWER");request.addProperty("response_handler_status","SCREEN_REPLY_HANDLE_CONNECTED");request.addProperty("verification_status","OPEN");request.add("review_policy",p.deepCopy());JsonArray items=new JsonArray();JsonObject item=ReviewLedger.item("FILTER_REVIEW","같은 주문·점포의 상태 필터를 검토해 주세요. 수정 완료보고는 실제 조회 결과로 다시 확인합니다.");item.addProperty("state","OPEN");items.add(item);request.add("items",items);
    }
    static void initialize(Path root,JsonObject request) throws Exception {JsonObject log=new JsonObject();log.addProperty("schema_version",1);log.addProperty("synthetic",true);log.add("request_id",request.get("request_id").deepCopy());log.addProperty("base_digest",ReviewLedger.hash(request.toString()));log.addProperty("revision",0);log.add("events",new JsonArray());VocIntake.require(!Files.exists(journal(root),LinkOption.NOFOLLOW_LINKS),"화면 검토 이력 재초기화 금지");WorkLifecycle.persist(journal(root),log);}
    static JsonObject policy(Path root,JsonObject s,String permission) throws Exception {
        JsonObject p=read(root.resolve("screen-review-policy.json"));validatePolicy(p);VocIntake.require(p.get("scope").equals(scope(s)) && p.get("service_actor").equals(s.get("actor")) && NextAction.strings(p,"service_permissions").contains(permission),"현재 화면 검토 서비스 권한·문의 범위 불일치");return p;
    }
    static void reviewer(JsonObject p,JsonObject request,String actor,String permission) {
        validatePolicy(p);JsonObject target=p.getAsJsonObject("scope").getAsJsonObject("target");for(JsonElement raw:p.getAsJsonArray("reviewers")) {JsonObject a=raw.getAsJsonObject();if(VocIntake.string(a,"actor").equals(actor)) {VocIntake.require(NextAction.bool(a,"active") && a.get("role").equals(request.get("requested_role")) && NextAction.strings(a,"order_ids").contains(VocIntake.string(target,"order_id")) && NextAction.strings(a,"store_ids").contains(VocIntake.string(target,"store_id")) && NextAction.strings(a,"permissions").contains(permission),"현재 화면 검토자 역할·주문·점포·권한 불일치");return;}}throw new IllegalArgumentException("허용되지 않은 화면 검토자");
    }
    static void validateReply(JsonObject request,String actor,JsonObject r) {
        VocIntake.fields(r,"request_id","request_version","work_id","reply_id","items");VocIntake.require(r.get("request_id").equals(request.get("request_id")) && r.get("work_id").equals(request.get("work_id")) && WorkLedger.integer(r,"request_version")==WorkLedger.integer(request,"version"),"화면 응답의 요청·업무·버전 불일치");VocIntake.require(VocIntake.string(r,"reply_id").matches("[A-Za-z0-9_-]{1,100}"),"응답 번호 형식 오류");JsonArray items=VocIntake.array(r,"items");VocIntake.require(items.size()==1,"현재 화면 검토는 필터 항목 하나만 받습니다.");JsonObject item=items.get(0).getAsJsonObject();String kind=VocIntake.string(item,"kind");VocIntake.require(Set.of("QUESTION","JUDGEMENT","INVESTIGATE","CORRECTION_REPORTED").contains(kind),"지원하지 않는 화면 응답 종류");if(kind.equals("QUESTION")) {VocIntake.fields(item,"item_id","kind","message","question_code");VocIntake.require(Set.of("WHY_BLOCKED","WHY_ME","WHY_POLICY","OTHER").contains(VocIntake.string(item,"question_code")),"지원하지 않는 근거 질문");}else {VocIntake.fields(item,"item_id","kind","message");VocIntake.require(VocIntake.string(request,"acceptance_status").equals("ACCEPTED") && request.get("accepted_by").equals(new JsonPrimitive(actor)),"검토를 인수한 담당자만 판단·추가조사·처리 결과 보고");}VocIntake.require(VocIntake.string(item,"item_id").equals("FILTER_REVIEW") && VocIntake.string(item,"message").length()<=2000,"미요청 항목/응답 설명 한도 오류");
    }
    static JsonObject base(Path root,JsonObject s) throws Exception {
        JsonObject r=read(root.resolve("human-request.json"));VocIntake.require(VocIntake.string(r,"response_handler_status").equals("SCREEN_REPLY_HANDLE_CONNECTED") && VocIntake.string(r,"scope").equals("SCREEN_FILTER_REVIEW_ONLY"),"현재 문의에 연결된 화면 검토 요청 필요");for(String k:List.of("workflow_id","inquiry_id","work_id","action_id")) VocIntake.require(r.get(k).equals(s.get(k)),"다른 문의의 화면 검토 사용 금지");return r;
    }
    static Path evidence(Path root,String text) {Path p=Path.of(text);VocIntake.require(p.isAbsolute() && p.normalize().startsWith(root.resolve("runs").toAbsolutePath()) && !Files.isSymbolicLink(p),"검토 증거 경로 범위 오류");return p;}
    static boolean cleared(JsonObject report) {DisplayInvestigation.validateRecord(report);return VocIntake.string(report.getAsJsonObject("analysis"),"diagnostic_code").equals("DISPLAY_QUERY_VISIBLE") && NextAction.bool(report.getAsJsonObject("visibility").getAsJsonObject("facts"),"visible") && VocIntake.string(report.getAsJsonObject("visibility"),"acceptance_outcome").equals("ACCEPTED_VERIFIED");}
    static JsonObject project(Path root,JsonObject s,JsonObject log) throws Exception {
        JsonObject request=base(root,s);VocIntake.fields(log,"schema_version","synthetic","request_id","base_digest","revision","events");VocIntake.require(WorkLedger.integer(log,"schema_version")==1 && NextAction.bool(log,"synthetic") && log.get("request_id").equals(request.get("request_id")) && VocIntake.string(log,"base_digest").equals(ReviewLedger.hash(request.toString())) && WorkLedger.integer(log,"revision")==log.getAsJsonArray("events").size() && log.getAsJsonArray("events").size()<=64,"화면 검토 이력과 원래 요청 불일치");request=request.deepCopy();Map<String,JsonObject> replies=new HashMap<>();
        for(JsonElement raw:log.getAsJsonArray("events")) {JsonObject e=raw.getAsJsonObject();VocIntake.fields(e,"type","at","data");Instant.parse(VocIntake.string(e,"at"));JsonObject d=e.getAsJsonObject("data");String type=VocIntake.string(e,"type");
            if(type.equals("ACCEPTED")) {VocIntake.fields(d,"actor","policy");VocIntake.require(VocIntake.string(request,"acceptance_status").equals("PENDING") && d.getAsJsonObject("policy").get("scope").equals(scope(s)),"검토 인수 중복·범위 오류");reviewer(d.getAsJsonObject("policy"),request,VocIntake.string(d,"actor"),"ACCEPT_REVIEW");request.addProperty("acceptance_status","ACCEPTED");request.add("accepted_by",d.get("actor").deepCopy());request.addProperty("recipient_role_status","SCOPED_SYNTHETIC_ROLE_VERIFIED");}
            else if(type.equals("REPLY_RECEIVED")) {VocIntake.fields(d,"actor","policy","reply","evidence_directory");reviewer(d.getAsJsonObject("policy"),request,VocIntake.string(d,"actor"),"RESPOND_REVIEW");VocIntake.require(d.getAsJsonObject("policy").get("scope").equals(scope(s)),"응답 정책의 문의 범위 변경");JsonObject reply=d.getAsJsonObject("reply");validateReply(request,VocIntake.string(d,"actor"),reply);String id=VocIntake.string(reply,"reply_id");VocIntake.require(!replies.containsKey(id),"응답 이력 번호 중복");evidence(root,VocIntake.string(d,"evidence_directory"));replies.put(id,d);request.addProperty("last_reply_id",id);String kind=VocIntake.string(reply.getAsJsonArray("items").get(0).getAsJsonObject(),"kind");if(kind.equals("CORRECTION_REPORTED")) request.addProperty("verification_status","PENDING");else if(kind.equals("INVESTIGATE")) request.addProperty("verification_status","NEEDS_MORE_INVESTIGATION");}
            else if(type.equals("INVESTIGATION_VERIFIED") || type.equals("VERIFIED") || type.equals("VERIFICATION_HELD")) {String id=VocIntake.string(d,"reply_id");VocIntake.require(replies.containsKey(id) && VocIntake.string(replies.get(id).getAsJsonObject("reply").getAsJsonArray("items").get(0).getAsJsonObject(),"kind").equals(type.equals("INVESTIGATION_VERIFIED")?"INVESTIGATE":"CORRECTION_REPORTED"),"원래 보고 또는 추가조사 요청과 검증 종류 불일치");if(!type.equals("VERIFICATION_HELD")) {VocIntake.fields(d,"reply_id","report_file","confirmed");JsonObject report=read(evidence(root,VocIntake.string(d,"report_file")));VocIntake.require(cleared(report)==NextAction.bool(d,"confirmed") && report.getAsJsonObject("context").get("work_id").equals(s.get("work_id")),"검토 결과와 실제 화면 근거 불일치");request.addProperty("verification_status",NextAction.bool(d,"confirmed")?"VERIFIED":"UNVERIFIED");request.add("last_verification_report",d.get("report_file").deepCopy());}else {VocIntake.fields(d,"reply_id","reason","evidence_directory");evidence(root,VocIntake.string(d,"evidence_directory"));request.addProperty("verification_status","PENDING");request.add("hold_reason",d.get("reason").deepCopy());}}
            else if(type.equals("FILTER_RECONFIRMED")) {
                VocIntake.fields(d,"report_file");
                JsonObject report=read(evidence(root,VocIntake.string(d,"report_file")));
                DisplayInvestigation.validateRecord(report);
                JsonObject context=report.getAsJsonObject("context");
                for(String key:List.of("inquiry_id","work_id")) VocIntake.require(context.get(key).equals(s.get(key)),"필터 재확인 업무 불일치");
                VocIntake.require(context.getAsJsonObject("dispatch").get("action_id").equals(s.get("action_id")) &&
                    new JsonPrimitive("FILTER_EXCLUSION_CONFIRMED").equals(report.getAsJsonObject("analysis").get("diagnostic_code")),"재확인한 필터 제외 근거 필요");
                request.addProperty("verification_status","OPEN");request.remove("hold_reason");
                request.add("evidence_record",d.get("report_file").deepCopy());
                request.add("last_verification_report",d.get("report_file").deepCopy());
            }
            else throw new IllegalArgumentException("알 수 없는 화면 검토 이벤트");
        }
        request.addProperty("revision",WorkLedger.integer(log,"revision"));request.getAsJsonArray("items").get(0).getAsJsonObject().add("state",request.get("verification_status").deepCopy());return request;
    }
    static JsonObject request(Path root,JsonObject s) throws Exception {policy(root,s,"READ_SCREEN_REVIEW");VocIntake.require(Files.isRegularFile(journal(root),LinkOption.NOFOLLOW_LINKS),"필수 화면 검토 이력 부재·비정규 파일: 현재 상태 확인 불가");return project(root,s,read(journal(root)));}
    static void append(Path root,JsonObject s,String type,JsonObject data) throws Exception {JsonObject log=read(journal(root)),e=new JsonObject();e.addProperty("type",type);e.addProperty("at",Instant.now().toString());e.add("data",data.deepCopy());log.getAsJsonArray("events").add(e);log.addProperty("revision",log.getAsJsonArray("events").size());project(root,s,log);WorkLifecycle.persist(journal(root),log);}
    @FunctionalInterface interface Operation {JsonObject apply(Path root,JsonObject s) throws Exception;}
    static JsonObject locked(Path directory,Operation operation) throws Exception {Path root=directory.toAbsolutePath().normalize();VocWorkflow.load(root);VocIntake.require(!Files.isSymbolicLink(root.resolve(".workflow.lock")),"문의 잠금 링크 금지");try(FileChannel c=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {VocIntake.require(lock.isValid(),"화면 검토 진행 잠금 필요");JsonObject s=VocWorkflow.load(root);VocIntake.require(!s.has("display_policy") && connected(root),"현재 담당 업무에 화면 검토 응답을 사용할 수 없습니다");request(root,s);return operation.apply(root,s);}}
    static JsonObject accept(Path directory,String actor) throws Exception {
        Path root=directory.toAbsolutePath().normalize();
        return accept(root,actor,request(root,VocWorkflow.load(root)).get("request_id"));
    }
    static JsonObject accept(Path directory,String actor,JsonElement expectedRequest) throws Exception {
        return locked(directory,(root,s)-> {JsonObject r=request(root,s),p=policy(root,s,"READ_SCREEN_REVIEW");VocIntake.require(r.get("request_id").equals(expectedRequest),"인수 중 화면 검토 요청 변경");reviewer(p,r,actor,"ACCEPT_REVIEW");VocIntake.require(VocIntake.string(s,"status").equals("WAITING_HUMAN"),"검토 대기 중인 문의만 인수");if(VocIntake.string(r,"acceptance_status").equals("ACCEPTED")) {VocIntake.require(r.get("accepted_by").equals(new JsonPrimitive(actor)),"다른 검토자가 이미 인수");return r;}JsonObject d=new JsonObject();d.addProperty("actor",actor);d.add("policy",p);append(root,s,"ACCEPTED",d);VocWorkflow.event(root,s,"SCREEN_REVIEW_ACCEPTED");return request(root,s);});
    }
    static void guard(Path root,JsonObject s,String actor) throws Exception {
        VocWorkflow.active(root,s);JsonObject r=request(root,s),p=policy(root,s,"VERIFY_SCREEN_REVIEW");reviewer(p,r,actor,"RESPOND_REVIEW");VocIntake.require(r.get("accepted_by").equals(new JsonPrimitive(actor)),"현재 검토 인수자 불일치");JsonObject current=VisibilityFollowup.context(VocWorkflow.followupInputs(root,s));OrderResend.active(current.getAsJsonObject("control"));JsonObject original=read(Path.of(VocIntake.string(base(root,s),"evidence_record")));DisplayInvestigation.validateRecord(original);VocIntake.require(current.get("work_fingerprint").equals(original.getAsJsonObject("context").get("work_fingerprint")),"검토 대기 중 업무 진행/인수 변경. 자동 재개 보류");
    }
    static JsonObject explanation(Path root,JsonObject s,JsonObject item) throws Exception {
        JsonObject b=request(root,s),out=new JsonObject();out.addProperty("basis","HISTORICAL_REQUEST_SNAPSHOT");out.add("question_code",item.get("question_code").deepCopy());out.add("request_id",b.get("request_id").deepCopy());out.add("evidence_record",b.get("evidence_record").deepCopy());out.add("policy",b.get("review_policy").deepCopy());JsonObject report=read(Path.of(VocIntake.string(b,"evidence_record")));DisplayInvestigation.validateRecord(report);out.add("then_analysis",report.get("analysis").deepCopy());out.addProperty("explanation",InquiryQuestion.screen(report,item));out.add("question",item.get("message").deepCopy());out.addProperty("source",InquiryQuestion.screenSource(report,item));out.addProperty("new_query_performed",false);return out;
    }
    static JsonObject handle(Path root,String actor,JsonObject reply) throws Exception {return handle(root,actor,reply,DEFAULT);}
    static JsonObject handle(Path directory,String actor,JsonObject reply,Hooks hooks) throws Exception {
        return handle(directory,actor,reply,hooks,InquiryServer.NO_MODEL);
    }
    static JsonObject handle(Path directory,String actor,JsonObject reply,Hooks hooks,VocIntake.Transport model) throws Exception {
        return locked(directory,(root,s)-> {
            JsonObject r=request(root,s),p=policy(root,s,"READ_SCREEN_REVIEW");reviewer(p,r,actor,"RESPOND_REVIEW");validateReply(r,actor,reply);String replyId=VocIntake.string(reply,"reply_id");for(JsonElement raw:read(journal(root)).getAsJsonArray("events")) {JsonObject e=raw.getAsJsonObject();if(VocIntake.string(e,"type").equals("REPLY_RECEIVED") && VocIntake.string(e.getAsJsonObject("data").getAsJsonObject("reply"),"reply_id").equals(replyId)) {VocIntake.require(e.getAsJsonObject("data").get("reply").equals(reply) && e.getAsJsonObject("data").get("actor").equals(new JsonPrimitive(actor)),"응답 번호 재사용의 본문/응답자 불일치");JsonObject ack=new JsonObject();ack.addProperty("receipt_state","EXISTING_REPLY_REFERENCE_NO_NEW_QUERY");ack.add("request",r);return ack;}}
            VocIntake.require(VocIntake.string(s,"status").equals("WAITING_HUMAN"),"대기 중인 화면 검토만 새 응답 수신");Path dir=Files.createDirectory(root.resolve("runs").resolve("screen-reply-"+UUID.randomUUID()));WorkLifecycle.persist(dir.resolve("reply.json"),reply);WorkLifecycle.persist(dir.resolve("policy-before.json"),p);JsonObject received=new JsonObject();received.addProperty("actor",actor);received.add("policy",p);received.add("reply",reply.deepCopy());received.addProperty("evidence_directory",dir.toString());append(root,s,"REPLY_RECEIVED",received);JsonObject item=reply.getAsJsonArray("items").get(0).getAsJsonObject();String kind=VocIntake.string(item,"kind");
            if(kind.equals("INVESTIGATE"))
                return RequestedInvestigation.handle(root,s,actor,reply,model,true);
            if(!kind.equals("CORRECTION_REPORTED")) {if(kind.equals("QUESTION")) WorkLifecycle.persist(dir.resolve("explanation.json"),explanation(root,s,item));VocWorkflow.event(root,s,"SCREEN_REPLY_RECORDED_NO_RESUME");JsonObject ack=new JsonObject();ack.addProperty("receipt_state","RECORDED_NO_NEW_QUERY");ack.addProperty("evidence_directory",dir.toString());ack.add("request",request(root,s));return ack;}
            try {
                guard(root,s,actor);VocWorkflow.event(root,s,"SCREEN_REPLY_VERIFICATION_STARTED");var base=VocWorkflow.followupInputs(root,s);var in=new VisibilityFollowup.Inputs(base.work(),base.workId(),base.policy(),base.safety(),base.backend(),base.followups(),dir,base.actor(),base.actionId());Path investigated=DisplayInvestigation.run(in,root.resolve("display"),root.resolve("display-policy.json"),new DisplayInvestigation.Hooks(hooks.reader(),()->guard(root,s,actor)));JsonObject report=read(investigated.resolve("report.json"));hooks.beforeCommit().run();guard(root,s,actor);
                SyntheticOrderService.locked(VocWorkflow.backend(root,s),(source,file)-> {VocIntake.require(SyntheticOrderService.version(source).equals(VocIntake.string(report.getAsJsonObject("visibility").getAsJsonObject("verification"),"version")),"결과 반영 전 거래 상태 변경");return SyntheticDisplayService.locked(root.resolve("display"),(screen,screenFile)-> {VocIntake.require(SyntheticDisplayService.version(screen).equals(VocIntake.string(report.getAsJsonObject("display_response"),"version")),"결과 반영 전 화면 상태 변경");return null;});});
                boolean confirmed=cleared(report);JsonObject verified=new JsonObject();verified.addProperty("reply_id",replyId);verified.addProperty("report_file",investigated.resolve("report.json").toString());verified.addProperty("confirmed",confirmed);append(root,s,"VERIFIED",verified);WorkLifecycle.persist(dir.resolve("snapshot.json"),report.getAsJsonObject("visibility").getAsJsonObject("verification"));s.addProperty("latest_snapshot",dir.resolve("snapshot.json").toString());s.addProperty("screen_run",investigated.toString());s.add("screen_analysis",report.get("analysis").deepCopy());s.add("screen_report",read(investigated.resolve("manifest.json")).get("record_file").deepCopy());s.addProperty("status",confirmed?"READY_FOR_CLOSEOUT":"WAITING_HUMAN");s.addProperty("next_action",confirmed?"HUMAN_CLOSEOUT_AND_CRM_REFLECTION":"REQUEST_SCREEN_FILTER_REVIEW");s.addProperty("initial_symptom_status",confirmed?"CLEARED_VERIFIED_IN_SYNTHETIC_QUERY":"STILL_PRESENT_OR_UNCONFIRMED");s.remove("error");VocWorkflow.event(root,s,confirmed?"SCREEN_CORRECTION_VERIFIED_CONTINUED":"SCREEN_REPORT_NOT_CONFIRMED_WAITING",verified);
            } catch(Exception failure) {JsonObject held=new JsonObject();held.addProperty("reply_id",replyId);held.addProperty("reason",failure.getClass().getSimpleName()+": "+failure.getMessage());held.addProperty("evidence_directory",dir.toString());append(root,s,"VERIFICATION_HELD",held);s.addProperty("status","WAITING_HUMAN");s.addProperty("next_action","CHECK_HELD_SCREEN_REVIEW_EVIDENCE");s.addProperty("error",VocIntake.string(held,"reason"));VocWorkflow.event(root,s,"SCREEN_REPLY_VERIFICATION_HELD",held);}
            JsonObject ack=new JsonObject();ack.addProperty("receipt_state","RECORDED_AND_VERIFICATION_ATTEMPTED");ack.addProperty("evidence_directory",dir.toString());ack.add("request",request(root,s));return ack;
        });
    }
}
