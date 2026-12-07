import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** 문의 하나의 기존 분류·조사·조치·화면 조사를 자동 연결하는 로컬 통합 진입점. */
public final class VocWorkflow {
    static final ThreadLocal<VisibilityFollowup.Step> HOST_GUARD=new ThreadLocal<>();
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err,VocIntake::callHermes));}
    static JsonObject load(Path root) throws Exception {
        VocIntake.require(!Files.isSymbolicLink(root) && !Files.isSymbolicLink(root.resolve("state.json")),"문의 실행 링크 금지");JsonObject s=read(root.resolve("state.json"));VocIntake.require(WorkLedger.integer(s,"schema_version")==1 && NextAction.bool(s,"synthetic") && VocIntake.string(s,"workflow_id").matches("WF-[0-9a-f-]{36}") && (VocIntake.string(s,"status").equals("RUNNING") || TERMINAL.contains(VocIntake.string(s,"status"))),"문의 실행 상태 형식 오류");int calls=0;for(JsonElement item:s.getAsJsonArray("events")) if(item.getAsJsonObject().getAsJsonObject("evidence").has("directory")) calls++;VocIntake.require(calls==WorkLedger.integer(s,"ai_calls") && calls<=6,"문의 AI 호출 이력 불일치");for(String key:List.of("work_record","classification_run","investigation_run","latest_snapshot","human_request","screen_report")) if(s.has(key) && !s.get(key).isJsonNull()) {Path p=Path.of(VocIntake.string(s,key));VocIntake.require(p.isAbsolute() && p.normalize().startsWith(root.toAbsolutePath().normalize()) && !Files.isSymbolicLink(p),"문의 증거 경로 범위 오류");}ExecutionSafety.rights(root.resolve("safety-policy.json"),s.getAsJsonObject("target"),VocIntake.string(s,"actor"),"READ_SAFETY");return s;
    }
    private static void provider(JsonObject state,VocIntake.Transport transport) {
        VocIntake.require(!new JsonPrimitive("CODE_RULES").equals(state.get("decision_provider")) || transport instanceof CodeWorkflowTransport,
            "코드 규칙으로 시작한 문의는 승인 없이 실제 AI로 전환하지 않습니다");
    }
    static Path resume(Path directory,Path tool,Hooks hooks) throws Exception {
        Path root=directory.toAbsolutePath().normalize();provider(load(root),hooks.model());VocIntake.require(!Files.isSymbolicLink(root.resolve(".workflow.lock")),"문의 잠금 링크 금지");try(FileChannel channel=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {VocIntake.require(lock.isValid(),"문의 복구 잠금 필요");JsonObject s=load(root);
            try {
                if(DisplayPolicyRouting.resume(root,s)) return root;
                if(Set.of("WAITING_HUMAN","WAITING_EXTERNAL","READY_FOR_CLOSEOUT").contains(VocIntake.string(s,"status"))) return root;
                VocIntake.require(digest(root.resolve("input.json")).equals(VocIntake.string(s,"input_digest")) && digest(root.resolve("config.json")).equals(VocIntake.string(s,"config_digest")),"복구 입력/설정 변경");
                if(!s.get("action_id").isJsonNull()) {String id=VocIntake.string(s,"action_id");JsonObject action=SafetyLedger.locked(root.resolve("actions"),(state,file)->ResendLedger.view(state,id));if(action!=null) VocIntake.require(action.get("work_id").equals(s.get("work_id")),"복구 문의와 송신 업무 불일치");if(action!=null && Set.of("INTENT","ATTEMPT_RECORDED","SHARED_ATTEMPT","OBSERVED").contains(VocIntake.string(action,"phase"))) {Path run=OrderResend.verify(root.resolve("safety-policy.json"),root.resolve("actions"),backend(root,s),root.resolve("runs/recovery"),VocIntake.string(s,"actor"),id);JsonObject result=read(run.resolve("result.json"));s.addProperty("resend_run",run.toString());s.add("send_outcome",result.get("outcome").deepCopy());if(VocIntake.string(result,"outcome").equals("ACCEPTED_VERIFIED") && !Files.exists(root.resolve("stop.json"))) {s.addProperty("status","RUNNING");snapshot(root,s,"after-recovery");event(root,s,"SEND_OBSERVED");advance(root,tool,s,hooks);return root;}s.addProperty("status",Files.exists(root.resolve("stop.json"))?"STOPPED":VocIntake.string(result,"outcome").equals("RESULT_UNKNOWN")?"RESULT_UNKNOWN":"HELD");s.addProperty("next_action","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");event(root,s,"RECOVERY_RECORDED_NO_SEND");return root;}}
                VocIntake.require(VocIntake.string(s,"status").equals("RUNNING") && Set.of("CREATED","CLASSIFIED","ASSIGNED","DECIDED","PREPARED").contains(VocIntake.string(s,"stage")),"완료 여부를 모르는 AI/외부 단계를 자동 반복하지 않습니다. 보존된 개별 실행 증거를 확인하세요.");advance(root,tool,s,hooks);
            } catch(Exception failure) {s.addProperty("status",Files.exists(root.resolve("stop.json"))?"STOPPED":"HELD");s.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());event(root,s,"RECOVERY_HELD_NO_SEND");}return root;
        }
    }
    static void stop(Path directory,String reason) throws Exception {Path root=directory.toAbsolutePath().normalize();JsonObject s=load(root);ExecutionSafety.rights(root.resolve("safety-policy.json"),s.getAsJsonObject("target"),VocIntake.string(s,"actor"),"STOP_AUTOMATION");VocIntake.require(reason!=null && !reason.isBlank() && reason.length()<=200,"중지 사유 필요/200자 한도");JsonObject control=new JsonObject();control.add("workflow_id",s.get("workflow_id").deepCopy());control.addProperty("requested_at",Instant.now().toString());control.addProperty("reason",reason);control.addProperty("external_cancel_confirmed",false);Path p=root.resolve("stop.json");if(!Files.exists(p,LinkOption.NOFOLLOW_LINKS)) {try(FileChannel channel=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {var bytes=java.nio.ByteBuffer.wrap((VocIntake.JSON.toJson(control)+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));while(bytes.hasRemaining()) channel.write(bytes);channel.force(true);}catch(FileAlreadyExistsException ignored) {VocIntake.require(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS),"중지 기록 경로 오류");}}}
    static JsonObject show(Path directory) throws Exception {Path root=directory.toAbsolutePath().normalize();JsonObject s=load(root),r=summary(root,s);r.addProperty("stop_requested",Files.exists(root.resolve("stop.json")));return r;}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,VocIntake.Transport transport) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법: bash tools/voc-intake/workflow.sh start --input 합성문의.json --config 통합설정.json --workflow-dir 새폴더\ntransfer request|accept|decline|check 문의폴더 담당자 검토요청번호 [확인시각 또는 거절사유]\nshow|resume: --workflow-dir 기존폴더\nstop: --workflow-dir 기존폴더 --reason 중지사유\naccept-review: --workflow-dir 기존폴더 --actor 합성검토자\nhandle: --workflow-dir 기존폴더 --actor 합성검토자 --reply 항목별응답.json (수신→현재 자료 검증→같은 문의 후속 처리)\n분류→조사→허용된 기존 주문 접수→화면 근거 조사→사람/외부 대기를 연결합니다. 합성 시험만 지원하며 고객 발송·CRM 반영·화면 수정·자동 문의 종결은 하지 않습니다. resume은 송신 의도 이후 GET 확인만 하며 AI/송신을 무조건 반복하지 않습니다.");return 0;}
        if(args.length>0 && args[0].equals("transfer")) {
            try {
                VocIntake.require(args.length>=5 && DepartmentTransfer.TYPES.containsKey(args[1])
                    && args.length==(Set.of("check","accept").contains(args[1])?5:6),"transfer request|accept|decline|check 문의폴더 담당자 검토요청번호 [확인시각 또는 거절사유]");
                Path root=Path.of(args[2]);
                DepartmentTransfer.change(root,args[1],args[3],args[4],args.length==6?args[5]:"",Clock.systemUTC());
                out.println(VocIntake.JSON.toJson(show(root)));return 0;
            } catch(Exception failure) {err.println("이관 실패: "+failure.getMessage());return 1;}
        }
        try {VocIntake.require(args.length>0 && Set.of("start","show","resume","stop","accept-review","handle").contains(args[0]),"문의 통합 명령 필요");String mode=args[0];Set<String> allowed=mode.equals("start")?Set.of("--input","--config","--workflow-dir"):mode.equals("stop")?Set.of("--workflow-dir","--reason"):mode.equals("accept-review")?Set.of("--workflow-dir","--actor"):mode.equals("handle")?Set.of("--workflow-dir","--actor","--reply"):Set.of("--workflow-dir");Map<String,String> options=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !options.containsKey(args[i]),"명령 옵션 오류/중복");options.put(args[i],args[i+1]);}VocIntake.require(options.keySet().equals(allowed),"필수 명령 옵션 필요");Path root=Path.of(options.get("--workflow-dir")),tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake")).toAbsolutePath();if(mode.equals("start")) start(Path.of(options.get("--input")),Path.of(options.get("--config")),root,tool,transport);if(mode.equals("resume")) resume(root,tool,new Hooks(transport,SyntheticOrderService::call,()->{}));if(mode.equals("stop")) stop(root,options.get("--reason"));JsonObject receipt=null;if(mode.equals("accept-review")) receipt=acceptReview(root,options.get("--actor"));if(mode.equals("handle")) receipt=handleReview(root,options.get("--actor"),read(Path.of(options.get("--reply"))),tool,transport);JsonObject report=show(root);if(receipt!=null) {report.add("review_receipt",receipt);if(ScreenReview.connected(root)) report.add("screen_review_receipt",receipt.deepCopy());}out.println(VocIntake.JSON.toJson(report));return Set.of("start","resume").contains(mode) && Set.of("HELD","RESULT_UNKNOWN","STOPPED").contains(VocIntake.string(report,"status"))?2:0;}catch(Exception failure) {err.println("문의 통합 실패: "+failure.getMessage());return 1;}
    }
    /** One authoritative request-kind dispatch; never fall back on a missing required journal. */
    static JsonObject reviewRequest(Path root,JsonObject s) throws Exception {
        boolean screen=ScreenReview.connected(root);
        if(screen && s.has("review_request")) {
            JsonObject payment=summary(root,s).getAsJsonObject("review_request");
            VocIntake.require(s.has("payment_followup") && "RESUMED".equals(VocIntake.string(payment,"status")),"충돌하는 사람 요청 종류");
        }
        if(screen) return ScreenReview.request(root,s);
        VocIntake.require(s.has("review_request"),"연결된 사람 검토 요청 없음");return summary(root,s).getAsJsonObject("review_request");
    }
    static JsonObject requestById(Path root, JsonObject state, JsonElement id) throws Exception {
        JsonObject active=reviewRequest(root,state);
        if(active.get("request_id").equals(id)) return active;
        JsonObject payment=state.getAsJsonObject("review_request");
        VocIntake.require(payment!=null && payment.get("request_id").equals(id),"문의와 검토 요청 번호 불일치");
        return summary(root,state).getAsJsonObject("review_request");
    }
    static JsonObject reviewPolicy(Path root,JsonObject s) throws Exception {
        if(ScreenReview.connected(root)) return ScreenReview.policy(root,s,"READ_SCREEN_REVIEW");
        return paymentPolicy(root,s);
    }
    static JsonObject paymentPolicy(Path root,JsonObject s) throws Exception {
        JsonObject p=read(root.resolve("review-policy.json"));ReviewLedger.validatePolicy(p);VocIntake.require(p.get("service_actor").equals(s.get("actor")) && !NextAction.strings(p,"service_permissions").isEmpty(),"현재 사람 검토 읽기 권한 없음");return p;
    }
    static void validateReviewActor(Path root,JsonObject s,JsonObject request,String actor,String permission,JsonObject reply) throws Exception {
        boolean payment=s.has("review_request") && s.getAsJsonObject("review_request").get("request_id").equals(request.get("request_id"));
        JsonObject p=payment?paymentPolicy(root,s):reviewPolicy(root,s);
        if(!payment) {ScreenReview.reviewer(p,request,actor,permission);if(reply!=null) ScreenReview.validateReply(request,actor,reply);}
        else {ReviewLedger.reviewer(p,request,actor,permission);if(reply!=null) {JsonObject d=new JsonObject();d.add("request_id",reply.get("request_id"));d.add("version",reply.get("request_version"));d.addProperty("actor",actor);d.add("review_policy",p);d.add("reply",reply);ReviewLedger.validateReply(request,d);}}
    }
    static JsonObject acceptReview(Path directory,String actor) throws Exception {
        Path root=directory.toAbsolutePath().normalize();
        return acceptReview(root,actor,reviewRequest(root,load(root)).get("request_id"));
    }
    static JsonObject acceptReview(Path directory,String actor,JsonElement expectedRequest) throws Exception {
        Path root=directory.toAbsolutePath().normalize();JsonObject s=load(root),r=reviewRequest(root,s);
        VocIntake.require(r.get("request_id").equals(expectedRequest),"현재 인수할 요청과 원래 요청 불일치");
        if(ScreenReview.connected(root)) return ScreenReview.accept(root,actor,expectedRequest);
        VocIntake.require(!Files.isSymbolicLink(root.resolve(".workflow.lock")),"문의 잠금 링크 금지");try(FileChannel c=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"사람 검토 인수 잠금 필요");s=load(root);r=reviewRequest(root,s);VocIntake.require(r.get("request_id").equals(expectedRequest),"인수 중 요청 변경");validateReviewActor(root,s,r,actor,"ACCEPT_REVIEW",null);active(root,s);VocIntake.require(VocIntake.string(s,"status").equals("WAITING_HUMAN") && !Set.of("WITHDRAWN","RESUMED").contains(VocIntake.string(r,"status")),"활성 사람 검토 대기에서만 인수");if(VocIntake.string(r,"acceptance_status").equals("ACCEPTED")) {VocIntake.require(r.get("accepted_by").equals(new JsonPrimitive(actor)),"다른 검토자의 인수 보존");return r;}return HumanReview.accept(Path.of(VocIntake.string(s,"work_record")),VocIntake.string(s,"work_id"),VocIntake.string(r,"request_id"),WorkLedger.integer(r,"version"),root.resolve("review-policy.json"),actor);
        }
    }
    static JsonObject handleReview(Path directory,String actor,JsonObject reply,Path tool,VocIntake.Transport transport) throws Exception {
        Path root=directory.toAbsolutePath().normalize();JsonObject initial=load(root);provider(initial,transport);JsonObject selected=requestById(root,initial,reply.get("request_id"));
        if(ScreenReview.connected(root) && selected.get("request_id").equals(ScreenReview.request(root,initial).get("request_id"))) return ScreenReview.handle(root,actor,reply,ScreenReview.DEFAULT,transport);
        VocIntake.require(!Files.isSymbolicLink(root.resolve(".workflow.lock")),"문의 잠금 링크 금지");try(FileChannel c=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(c)) {
            VocIntake.require(lock.isValid(),"사람 응답 진행 잠금 필요");JsonObject s=load(root),request=requestById(root,s,reply.get("request_id"));validateReviewActor(root,s,request,actor,"RESPOND_REVIEW",reply);boolean duplicate=false,report=false;
            for(JsonElement row:request.getAsJsonArray("replies")) if(row.getAsJsonObject().get("reply_id").equals(reply.get("reply_id"))) {JsonObject prior=row.getAsJsonObject(),body=new JsonObject();for(String key:reply.keySet()) body.add(key,prior.get(key));VocIntake.require(body.equals(reply) && prior.get("actor").equals(new JsonPrimitive(actor)),"같은 응답 번호의 본문·응답자 충돌");duplicate=true;}
            if(duplicate) {JsonObject ack=new JsonObject();ack.addProperty("handler_kind","PAYMENT_CONSISTENCY_REVIEW_ONLY");ack.addProperty("receipt_state","EXISTING_REPLY_REFERENCE_NO_NEW_QUERY");ack.add("request",request);return ack;}
            VocIntake.require(!"RESUMED".equals(VocIntake.string(request,"status")),"완료한 결제 요청에 새 응답 금지");
            boolean investigate=reply.getAsJsonArray("items").asList().stream()
                .anyMatch(row->"INVESTIGATE".equals(VocIntake.string(row.getAsJsonObject(),"kind")));
            VocIntake.require(!investigate || RequestedInvestigation.onlyInvestigate(reply),"추가조사 요청과 다른 응답은 개별 제출해야 합니다.");
            for(JsonElement row:reply.getAsJsonArray("items")) report |= VocIntake.string(row.getAsJsonObject(),"kind").equals("CORRECTION_REPORTED");VocIntake.require(VocIntake.string(s,"status").equals("WAITING_HUMAN") || (!report && VocIntake.string(s,"status").equals("HELD") && VocIntake.string(s,"next_action").equals("CHECK_HELD_HUMAN_REVIEW_EVIDENCE_NO_RETRY")),"대기 중인 사람 요청만 새 수신. 불명·보류 자동 재실행 금지");
            Path dir=Files.createDirectory(root.resolve("runs").resolve("payment-reply-"+UUID.randomUUID())),input=dir.resolve("reply.json");WorkLifecycle.persist(input,reply);Path work=Path.of(VocIntake.string(s,"work_record")),origins=dir.resolve("current-origins.json");String wid=VocIntake.string(s,"work_id");JsonObject ack=new JsonObject();ack.addProperty("handler_kind","PAYMENT_CONSISTENCY_REVIEW_ONLY");ack.addProperty("external_action_permission","NONE");ack.addProperty("evidence_directory",dir.toString());
            if(investigate) {
                HumanReview.reply(work,wid,input,root.resolve("review-policy.json"),actor);
                return RequestedInvestigation.handle(root,s,actor,reply,transport,false);
            }
            try {
                String version=null;if(report) {active(root,s);JsonObject source=snapshot(root,s,"before-payment-verification",false);version=VocIntake.string(source,"version");WorkLifecycle.persist(origins,source.getAsJsonObject("origins"));}
                String expectedVersion=version;QueryProbe.Guard guard=()->{if(expectedVersion!=null) current(root,s,expectedVersion);};
                Path followed=HumanReview.handle(work,wid,input,root.resolve("read-policy.json"),root.resolve("review-policy.json"),origins,dir,tool,transport,Duration.ofSeconds(WorkLedger.integer(read(root.resolve("config.json")),"timeout_seconds")),actor,VocIntake.string(s,"actor"),guard);JsonObject manifest=read(followed.resolve("manifest.json"));ack.addProperty("result_directory",followed.toString());ack.add("manifest",manifest);ack.addProperty("receipt_state",VocIntake.string(manifest,"state"));
                if("READ_ONLY_NEXT_ACTION_RECORDED".equals(VocIntake.string(manifest,"state"))) {
                    s.addProperty("review_followup_run",followed.toString());
                    s.add("next_action",manifest.get("next_action").deepCopy());
                    event(root,s,"PAYMENT_REPLY_HANDLED_READ_ONLY");
                    PaymentOrderFollowup.run(root,s,tool,transport,manifest);
                    ack.add("payment_followup",s.get("payment_followup").deepCopy());
                } else event(root,s,"PAYMENT_REPLY_HANDLED_READ_ONLY");
            }catch(Exception failure) {
                // If current-source acquisition failed before core receipt, preserve the report once.
                JsonObject latest=reviewRequest(root,s);boolean recorded=false;for(JsonElement row:latest.getAsJsonArray("replies")) recorded |= row.getAsJsonObject().get("reply_id").equals(reply.get("reply_id"));if(!recorded) HumanReview.reply(work,wid,input,root.resolve("review-policy.json"),actor);
                s.addProperty("status","HELD");s.addProperty("next_action","CHECK_HELD_HUMAN_REVIEW_EVIDENCE_NO_RETRY");s.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());event(root,s,"PAYMENT_REPLY_FOLLOWUP_HELD_NO_RETRY");ack.addProperty("receipt_state","RECORDED_FOLLOWUP_HELD_NO_RETRY");ack.add("error",s.get("error").deepCopy());
            }
            ack.add("request",requestById(root,s,reply.get("request_id")));return ack;
        }
    }
    static final Set<String> TERMINAL=Set.of("WAITING_HUMAN","WAITING_EXTERNAL","READY_FOR_CLOSEOUT","RESULT_UNKNOWN","HELD","STOPPED");
    record Hooks(VocIntake.Transport model,OrderResend.Wire wire,VisibilityFollowup.Step beforeSend) {}
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static long evidenceFileLimit(Path flow,Path file) {
        if(file.startsWith(flow.resolve("runs")) && file.getFileName().toString().equals("stdout.jsonl"))
            return VocIntake.MODEL_OUTPUT_LIMIT;
        return 1024 * 1024;
    }
    static String digest(Path p) throws Exception {return ReviewLedger.hash(Files.readString(p));}
    static Path resolve(Path config,String value) {Path p=Path.of(value);return (p.isAbsolute()?p:config.toAbsolutePath().getParent().resolve(p)).normalize();}
    static void active(Path root,JsonObject s) throws Exception {
        var guard=HOST_GUARD.get();if(guard!=null)guard.run();
        VocIntake.require(!Files.exists(root.resolve("stop.json")),"문의 자동 진행 중지 요청");VocIntake.require(digest(root.resolve("input.json")).equals(VocIntake.string(s,"input_digest")) && digest(root.resolve("config.json")).equals(VocIntake.string(s,"config_digest")),"실행 중 문의 입력/통합 설정 변경");
    }
    static void event(Path root,JsonObject s,String stage,JsonObject evidence) throws Exception {
        s.addProperty("stage",stage);JsonObject e=new JsonObject();e.addProperty("event_id","FLOW-EVENT-"+UUID.randomUUID());e.addProperty("stage",stage);e.addProperty("at",Instant.now().toString());e.add("evidence",evidence.deepCopy());s.getAsJsonArray("events").add(e);VocIntake.require(s.getAsJsonArray("events").size()<=96,"문의 통합 이력 한도");save(root,s);
    }
    static void event(Path root,JsonObject s,String stage) throws Exception {event(root,s,stage,new JsonObject());}
    static void save(Path root,JsonObject s) throws Exception {WorkLifecycle.persist(root.resolve("state.json"),s);WorkLifecycle.persist(root.resolve("summary.json"),summary(root,s));}
    static JsonObject summary(Path root,JsonObject s) throws Exception {
        JsonObject r=new JsonObject();for(String key:List.of("workflow_id","status","stage","inquiry_id","work_id","work_record","action_id","ai_calls","next_action","initial_symptom_status")) r.add(key,s.get(key)==null?JsonNull.INSTANCE:s.get(key).deepCopy());if(s.has("read_only_followup_status")) r.add("read_only_followup_status",s.get("read_only_followup_status").deepCopy());
        if(s.has("decision_provider") && VocIntake.string(s,"decision_provider").equals("CODE_RULES")) {
            r.add("decision_calls",s.get("ai_calls").deepCopy());r.addProperty("ai_calls",0);r.addProperty("actual_ai_calls",0);r.addProperty("decision_provider","CODE_RULES");
        }
        r.addProperty("resolved",false);r.addProperty("customer_response_status","NOT_SENT");r.addProperty("crm_reflection_status","NOT_CONNECTED");r.addProperty("history_is_not_current_verification",true);r.addProperty("scope","SYNTHETIC_SINGLE_INQUIRY_LOCAL_WORKFLOW");
        if(s.has("reinvestigation")) {
            JsonObject investigation=s.getAsJsonObject("reinvestigation").deepCopy();
            String lastAction=VocIntake.string(s,"stage");
            for(JsonElement raw:s.getAsJsonArray("events").asList().reversed()) {
                lastAction=VocIntake.string(raw.getAsJsonObject(),"stage");
                if(!lastAction.equals("SCREEN_REPLY_RECORDED_NO_RESUME")) break;
            }
            investigation.addProperty("active","REQUEST_REINVESTIGATED".equals(lastAction) && !Files.exists(root.resolve("stop.json")));
            r.add("reinvestigation",investigation);
        }
        if(s.has("display_recheck")) r.add("display_recheck",s.get("display_recheck").deepCopy());
        if(s.has("payment_followup")) r.add("payment_followup",s.get("payment_followup").deepCopy());
        if(s.has("observed_prior_resend")) r.add("observed_prior_resend",s.get("observed_prior_resend").deepCopy());
        if(s.has("latest_snapshot")) {JsonObject snapshot=read(Path.of(VocIntake.string(s,"latest_snapshot"))),target=s.getAsJsonObject("target"),origins=snapshot.getAsJsonObject("origins"),merchant=origins.getAsJsonObject("merchant");JsonObject facts=new JsonObject();facts.addProperty("accepted",merchant.getAsJsonArray("accepted_orders").contains(target.get("order_id")));facts.addProperty("visible",merchant.getAsJsonArray("visible_orders").contains(target.get("order_id")));facts.add("payment_status",origins.getAsJsonObject("payment").get("status").deepCopy());facts.add("observed_at",snapshot.get("observed_at").deepCopy());r.add("last_verified_facts",facts);}
        if(s.has("screen_analysis")) r.add("screen_analysis",s.get("screen_analysis").deepCopy());if(s.has("human_request")) {Path p=Path.of(VocIntake.string(s,"human_request"));r.add("human_request",ScreenReview.connected(root)?ScreenReview.request(root,s):read(p));}if(s.has("error")) r.add("error",s.get("error").deepCopy());if(s.has("hold_guidance")) r.add("hold_guidance",s.get("hold_guidance").deepCopy());r.addProperty("inquiry_responsible_role",VocIntake.string(read(root.resolve("input.json")),"intake_responsible_role"));r.add("work_responsible_role",JsonNull.INSTANCE);
        VocIntake.require(!s.has("review_request") || !s.get("work_record").isJsonNull(),"사람 검토의 필수 업무 장부 연결 없음");
        if(!s.get("work_record").isJsonNull()) {
            JsonObject record=read(Path.of(VocIntake.string(s,"work_record")));WorkLedger.validateRecord(record);VocIntake.require(record.get("inquiry_id").equals(s.get("inquiry_id")),"문의 응대 책임 연결 불일치");JsonObject work=WorkLifecycle.selected(record,VocIntake.string(s,"work_id"));r.add("inquiry_responsible_role",record.get("responsible_role").deepCopy());r.add("work_responsible_role",work.get("responsible_role").deepCopy());
            if(work.has("transfer")) r.add("department_transfer",DepartmentTransfer.view(work));
            if(s.has("review_request")) {
                JsonObject reference=s.getAsJsonObject("review_request");VocIntake.require(reference.get("inquiry_id").equals(record.get("inquiry_id")) && reference.get("work_id").equals(work.get("work_id")),"사람 검토의 원래 문의·업무 연결 불일치");
                JsonObject current=ReviewLedger.request(record,VocIntake.string(work,"work_id"),VocIntake.string(reference,"request_id"));VocIntake.require(current.get("inquiry_id").equals(record.get("inquiry_id")),"사람 검토의 현재 문의 연결 불일치");r.add("review_request",current);
            }
            if(s.has("payment_work_id")) {
                VocIntake.require(s.get("payment_work_id").equals(DepartmentWork.find(record,"PAYMENT_ISSUE").get("work_id")),"연결된 결제 업무 불일치");
                r.add("department_work",DepartmentWork.summary(root,record,s,r.getAsJsonObject("review_request")));
            }
        }return r;
    }
    static Path start(Path input,Path config,Path directory,Path tool,VocIntake.Transport transport) throws Exception {return start(input,config,directory,tool,new Hooks(transport,SyntheticOrderService::call,()->{}));}
    static Path backend(Path root, JsonObject state) {
        if (!state.has("order_scope")) return root.resolve("backend"); // 기존 단일 문의 기록
        String scope = VocIntake.string(state, "order_scope");
        Path parent = root.toAbsolutePath().normalize().getParent();
        if (!scope.equals("local")) {
            VocIntake.require(scope.matches("(salesforce-contract|salesforce-readonly|discovery)-00D[A-Za-z0-9]{12}")
                && root.getFileName().toString().equals("workflow"), "합성 조직 주문 범위 오류");
            String prefix = scope.replace("discovery-", "salesforce-readonly-").replace("salesforce-contract-", "salesforce-");
            String entry = parent.getFileName().toString();
            VocIntake.require(entry.matches(prefix+"-500[A-Za-z0-9]{12}"), "주문 범위와 문의 조직 불일치");
            parent = parent.getParent();
            if (scope.startsWith("discovery-")) {
                Path job = parent.getParent(), jobs = job.getParent();
                VocIntake.require(parent.getFileName().toString().equals("adapter")
                    && entry.endsWith("-"+job.getFileName()) && jobs.getFileName().toString().equals("jobs"),
                    "문의 수집 장부 범위 불일치");
                parent = jobs.getParent();
            }
        }
        Path path = parent.resolve(".order-services").resolve(scope)
            .resolve(ExecutionSafety.key(state.getAsJsonObject("target")));
        SalesforceConnection.safe(path);
        return path;
    }

    // 열려 있던 구버전 문의는 개별 원본에 계속 접근한다. 같은 대상의 새 원본 생성은 보류한다.
    static void checkLegacyOrders(Path pool, String scope, JsonObject target) throws Exception {
        Path parent = pool.getParent().getParent().getParent();
        boolean discovery = scope.startsWith("discovery-");
        String org = scope.substring(scope.lastIndexOf('-')+1);
        Path entries = discovery ? parent.resolve("jobs") : parent;
        try (DirectoryStream<Path> children = Files.newDirectoryStream(entries)) {
            for (Path child : children) {
                String id = child.getFileName().toString();
                Path flow = child;
                if (discovery) {
                    if (!id.matches("500[A-Za-z0-9]{12}")) continue;
                    flow = child.resolve("adapter/salesforce-readonly-"+org+"-"+id+"/workflow");
                } else if (!scope.equals("local")) {
                    String prefix = scope.replace("salesforce-contract-","salesforce-");
                    if (!id.matches(prefix+"-500[A-Za-z0-9]{12}")) continue;
                    flow = child.resolve("workflow");
                }
                Path oldBackend = flow.resolve("backend/service.json");
                if (!Files.isRegularFile(flow.resolve("config.json"), LinkOption.NOFOLLOW_LINKS)) continue;
                Path previous=flow.resolve("state.json");
                if (Files.isRegularFile(flow.resolve("input.json"),LinkOption.NOFOLLOW_LINKS)
                    && Files.exists(previous,LinkOption.NOFOLLOW_LINKS)) {
                    SalesforceConnection.safe(previous);
                    JsonObject old=read(previous);
                    if (old.has("workflow_id") && target.equals(old.get("target"))) {
                        VocIntake.require(old.has("order_scope") && !scope.equals(VocIntake.string(old,"order_scope")),
                            "이전 문의와 같은 주문 원본이 누락됐습니다. 기존 송신 대조 필요");
                    }
                }
                if (!Files.exists(oldBackend, LinkOption.NOFOLLOW_LINKS)) continue;
                SalesforceConnection.safe(oldBackend);
                JsonObject old = read(oldBackend);
                SyntheticOrderService.validate(old);
                VocIntake.require(!target.equals(old.get("target")), "기존 문의별 주문 원본 존재. 송신 전 이전 조치 대조 필요");
            }
        }
    }

    static Path start(Path input,Path config,Path directory,Path tool,Hooks hooks) throws Exception {
        return start(input,config,directory,tool,hooks,"local");
    }
    static Path start(Path input,Path config,Path directory,Path tool,Hooks hooks,String orderScope) throws Exception {
        JsonObject raw=VocIntake.validateInput(VocIntake.readSmall(input,131072)),c=read(config);List<String> configFields=new ArrayList<>(List.of("schema_version","synthetic","version","origins","read_policy","safety_policy","review_policy","actor","screen_fixture","max_model_calls","timeout_seconds"));
        for(String key:List.of("screen_review_policy","display_policy_registry")) if(c.has(key)) configFields.add(key);
        VocIntake.fields(c,configFields.toArray(String[]::new));
        if(c.has("display_policy_registry")) {
            Path registry=VocInboxRunner.scratchPath(resolve(config,VocIntake.string(c,"display_policy_registry")));
            c.addProperty("display_policy_registry",registry.toString());
        }
        VocIntake.require(WorkLedger.integer(c,"schema_version")==1 && NextAction.bool(c,"synthetic") && Set.of("FILTER","FAILURE","PENDING","MISSING").contains(VocIntake.string(c,"screen_fixture")),"합성 통합 설정 범위 오류");VocIntake.string(c,"version");int cap=WorkLedger.integer(c,"max_model_calls"),seconds=WorkLedger.integer(c,"timeout_seconds");VocIntake.require(cap>=1 && cap<=6 && seconds>=1 && seconds<=600,"통합 시험 호출/대기 한도 오류");
        JsonObject wp=read(resolve(config,VocIntake.string(c,"read_policy"))),sp=read(resolve(config,VocIntake.string(c,"safety_policy"))),rp=read(resolve(config,VocIntake.string(c,"review_policy")));VocIntake.require(c.get("actor").equals(wp.get("actor")) && raw.get("reported_order_id").equals(wp.get("order_id")) && raw.getAsJsonObject("reporter").get("store_id").equals(wp.get("store_id")),"문의/조회 정책/실행 계정 연결 불일치");JsonObject target=ExecutionSafety.target(VocIntake.string(wp,"order_id"),VocIntake.string(wp,"store_id"));ReviewLedger.validatePolicy(rp);JsonObject screenPolicy=null;if(c.has("screen_review_policy")) {screenPolicy=read(resolve(config,VocIntake.string(c,"screen_review_policy")));ScreenReview.validatePolicy(screenPolicy);VocIntake.require(screenPolicy.get("service_actor").equals(c.get("actor")) && NextAction.strings(screenPolicy,"service_permissions").contains("READ_SCREEN_REVIEW"),"화면 검토 기본 읽기 권한·서비스 계정 필요");}
        Path root=directory.toAbsolutePath().normalize();VocIntake.require(!Files.exists(root,LinkOption.NOFOLLOW_LINKS),"기존 문의 실행 폴더 재초기화 금지");Files.createDirectories(root.getParent());Files.createDirectory(root);WorkLifecycle.persist(root.resolve("input.json"),raw);WorkLifecycle.persist(root.resolve("config.json"),c);WorkLifecycle.persist(root.resolve("read-policy.json"),wp);WorkLifecycle.persist(root.resolve("safety-policy.json"),sp);WorkLifecycle.persist(root.resolve("review-policy-template.json"),rp);if(screenPolicy!=null) WorkLifecycle.persist(root.resolve("screen-review-policy-template.json"),screenPolicy);Files.createDirectories(root.resolve("runs"));
        JsonObject s=new JsonObject();s.addProperty("schema_version",1);s.addProperty("synthetic",true);s.addProperty("workflow_id","WF-"+UUID.randomUUID());s.addProperty("status","RUNNING");s.addProperty("stage","CREATED");s.addProperty("ai_calls",0);if(hooks.model() instanceof CodeWorkflowTransport)s.addProperty("decision_provider","CODE_RULES");s.addProperty("input_digest",digest(root.resolve("input.json")));s.addProperty("config_digest",digest(root.resolve("config.json")));s.add("target",target);s.add("actor",c.get("actor").deepCopy());s.addProperty("order_scope",orderScope);Path source=backend(root,s);ExecutionSafety.rights(root.resolve("safety-policy.json"),target,VocIntake.string(s,"actor"),"READ_SAFETY");s.add("backend_instance",SyntheticOrderService.openShared(source,target,resolve(config,VocIntake.string(c,"origins")),()->checkLegacyOrders(source,orderScope,target)));s.add("events",new JsonArray());for(String name:List.of("work_id","work_record","inquiry_id","action_id")) s.add(name,JsonNull.INSTANCE);s.addProperty("next_action","CLASSIFY");save(root,s);
        return driveLocked(root,tool,hooks);
    }
    static Path driveLocked(Path root,Path tool,Hooks hooks) throws Exception {
        VocIntake.require(!Files.isSymbolicLink(root) && !Files.isSymbolicLink(root.resolve(".workflow.lock")),"문의 실행/잠금 링크 금지");try(FileChannel channel=FileChannel.open(root.resolve(".workflow.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {VocIntake.require(lock.isValid(),"문의 진행 잠금 필요");JsonObject s=read(root.resolve("state.json"));if(TERMINAL.contains(VocIntake.string(s,"status"))) return root;
            try {advance(root,tool,s,hooks);} catch(Exception failure) {s.addProperty("status",Files.exists(root.resolve("stop.json"))?"STOPPED":"HELD");s.addProperty("error",failure.getClass().getSimpleName()+": "+failure.getMessage());heldNextAction(root,s);event(root,s,"HELD_CHECK_COMPONENT_EVIDENCE");}return root;
        }
    }
    /** Explain only a proven current pre-send permission gap; never infer authority from error text. */
    static void heldNextAction(Path root,JsonObject s) {
        s.remove("hold_guidance");s.addProperty("next_action",VocIntake.string(s,"status").equals("STOPPED")?"REVIEW_STOPPED_WORKFLOW_NO_SEND":"CHECK_HELD_COMPONENT_EVIDENCE_NO_RETRY");
        if(!VocIntake.string(s,"stage").equals("SEND_STARTED") || s.get("action_id").isJsonNull()) return;
        try {
            JsonObject ledger=read(root.resolve("actions/state.json"));SafetyLedger.validate(ledger);String id=VocIntake.string(s,"action_id");
            if(ResendLedger.view(ledger,id)!=null) {s.addProperty("next_action","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");return;}
            if(!VocIntake.string(s,"status").equals("HELD")) return;
            JsonObject prepared=SafetyLedger.existing(ledger,ExecutionSafety.key(s.getAsJsonObject("target")));VocIntake.require(prepared!=null && prepared.get("action_id").equals(s.get("action_id")) && prepared.get("inquiry_id").equals(s.get("inquiry_id")) && prepared.get("work_id").equals(s.get("work_id")),"보류된 실행 의도 연결 불일치");
            JsonObject policy=ExecutionSafety.rights(root.resolve("safety-policy.json"),s.getAsJsonObject("target"),VocIntake.string(s,"actor"),"READ_SAFETY");if(NextAction.strings(policy.getAsJsonObject("grant"),"permissions").contains("EXECUTE_RESEND")) return;
            JsonObject record=read(Path.of(VocIntake.string(s,"work_record")));WorkLedger.validateRecord(record);VocIntake.require(record.get("inquiry_id").equals(s.get("inquiry_id")),"보류된 문의 책임 연결 불일치");JsonObject guidance=new JsonObject();guidance.addProperty("reason","CURRENT_EXECUTION_PERMISSION_MISSING");guidance.addProperty("required_permission","EXECUTE_RESEND");guidance.add("subject_actor",s.get("actor").deepCopy());guidance.add("followup_owner",WorkLifecycle.selected(record,VocIntake.string(s,"work_id")).get("responsible_role").deepCopy());guidance.add("target",s.get("target").deepCopy());guidance.addProperty("needed_action","담당 업무 책임자가 정책 관리 권한이 있는 담당자에게 표시된 계정·주문·점포의 EXECUTE_RESEND 허용 여부를 확인하도록 요청하세요. 확인만으로 송신하거나 자동 재시도하지 않습니다.");guidance.addProperty("automatic_retry",false);guidance.addProperty("external_notification_status","NOT_SENT");s.add("hold_guidance",guidance);s.addProperty("next_action","REQUEST_EXECUTION_AUTHORITY_REVIEW");
        } catch(Exception unconfirmed) { /* Preserve the original component error; no guessed authority or new ledger. */ }
    }
    static VocIntake.Transport bounded(Path root,JsonObject s,VocIntake.Transport underlying) {
        return (command,dir,timeout)-> {active(root,s);int calls=WorkLedger.integer(s,"ai_calls"),cap=WorkLedger.integer(read(root.resolve("config.json")),"max_model_calls");VocIntake.require(calls<cap,"문의의 AI 호출 한도 도달. 자동 반복하지 않습니다.");s.addProperty("ai_calls",calls+1);JsonObject evidence=new JsonObject();evidence.addProperty("directory",dir.toString());String stage=VocIntake.string(s,"stage");event(root,s,stage,evidence);return underlying.call(command,dir,timeout);};
    }
    static JsonObject snapshot(Path root,JsonObject s,String name) throws Exception {
        return snapshot(root,s,name,true);
    }
    static JsonObject snapshot(Path root,JsonObject s,String name,boolean linkPrior) throws Exception {
        ExecutionSafety.rights(root.resolve("safety-policy.json"),s.getAsJsonObject("target"),VocIntake.string(s,"actor"),"READ_SAFETY");Path dir=Files.createDirectory(root.resolve("runs").resolve(name+"-"+UUID.randomUUID()));JsonObject snapshot;
        try(var api=new SyntheticOrderService(backend(root,s),s.getAsJsonObject("target"))) {try {snapshot=OrderResend.validateSnapshot(api.call("GET",null),s.getAsJsonObject("target"),VocIntake.string(s,"backend_instance"));OrderResend.save(dir,"snapshot.json",snapshot);} finally {OrderResend.save(dir,"api-audit.json",api.auditSnapshot());}}
        s.addProperty("latest_snapshot",dir.resolve("snapshot.json").toString());
        // 이미 접수된 문의는 새 실행 의도를 만들지 않고, 자기 조회와 기존 시도만 연결한다.
        if (linkPrior && s.get("action_id").isJsonNull() && !snapshot.get("receipt").isJsonNull()) {
            Path reservation=backend(root,s).resolve("dispatch.json");
            if (Files.isRegularFile(reservation,LinkOption.NOFOLLOW_LINKS)) {
                JsonObject claim=read(reservation), target=s.getAsJsonObject("target");
                VocIntake.require(claim.get("target").equals(target) && claim.get("backend_instance").equals(s.get("backend_instance"))
                    && VocIntake.string(claim,"operation_key").equals(ExecutionSafety.key(target)), "이전 조치와 문의 대상 불일치");
                String outcome=OrderResend.outcome(snapshot,target,VocIntake.string(s,"backend_instance"),VocIntake.string(claim,"original_order_digest"));
                ExecutionSafety.rights(root.resolve("safety-policy.json"),target,VocIntake.string(s,"actor"),"READ_SAFETY");
                linkPrior(s,snapshot,claim,outcome);
            }
        }
        return snapshot;
    }
    static void linkPrior(JsonObject s,JsonObject snapshot,JsonObject claim,String outcome) {
        JsonObject link=new JsonObject();
        link.add("attempt_id",claim.get("attempt_id").deepCopy());
        link.add("receipt_id",snapshot.getAsJsonObject("receipt").get("receipt_id").deepCopy());
        link.add("observation",s.get("latest_snapshot").deepCopy());
        link.addProperty("outcome",outcome);
        s.add("observed_prior_resend",link);
    }
    static void current(Path root,JsonObject s,String version) throws Exception {active(root,s);SyntheticOrderService.locked(backend(root,s),(source,file)->{VocIntake.require(SyntheticOrderService.version(source).equals(version) && source.get("instance_id").equals(s.get("backend_instance")),"현재 거래 원본이 조사 스냅샷과 달라짐");return null;});}
    static ExecutionSafety.Inputs safetyInputs(Path root,JsonObject s) {return new ExecutionSafety.Inputs(Path.of(VocIntake.string(s,"work_record")),VocIntake.string(s,"work_id"),root.resolve("safety-policy.json"),(s.has("payment_followup")?root.resolve("payment-order-origins.json"):root.resolve("investigation-origins.json")),root.resolve("actions"),root.resolve("runs/safety"),VocIntake.string(s,"actor"));}
    static VisibilityFollowup.Inputs followupInputs(Path root,JsonObject s) {return new VisibilityFollowup.Inputs(Path.of(VocIntake.string(s,"work_record")),VocIntake.string(s,"work_id"),root.resolve("safety-policy.json"),root.resolve("actions"),backend(root,s),root.resolve("followups"),root.resolve("runs/display"),VocIntake.string(s,"actor"),VocIntake.string(s,"action_id"));}
    static void waitForHuman(Path root,JsonObject s,String next,String explanation) throws Exception {
        if(next.equals("REQUEST_SCREEN_FILTER_REVIEW") && DisplayPolicyRouting.route(root,s)) return;
        Path destination=root.resolve("human-request.json");
        if(ScreenReview.connected(root) || Files.exists(ScreenReview.journal(root),LinkOption.NOFOLLOW_LINKS)) {
            if(next.equals("REQUEST_SCREEN_FILTER_REVIEW")) {
                ScreenReview.request(root,s);
                JsonObject evidence=new JsonObject();evidence.addProperty("report_file",Path.of(VocIntake.string(s,"screen_run")).resolve("report.json").toString());
                ScreenReview.append(root,s,"FILTER_RECONFIRMED",evidence);
                s.addProperty("human_request",destination.toString());s.addProperty("next_action",next);s.addProperty("status","WAITING_HUMAN");
                event(root,s,"HUMAN_WAIT_RECORDED");return;
            }
            destination=root.resolve("display-handoff.json");
        }
        JsonObject request=new JsonObject();request.addProperty("schema_version",1);request.addProperty("request_id","HREQ-"+ReviewLedger.hash(VocIntake.string(s,"workflow_id")+"\u0000"+next));request.addProperty("version",1);for(String key:List.of("workflow_id","work_id","inquiry_id","action_id")) request.add(key,s.get(key).deepCopy());request.addProperty("needed_action",next);request.addProperty("explanation",explanation);request.addProperty("delivery_status","LOCAL_WORKFLOW_QUEUE_VISIBLE");request.addProperty("external_notification_status","NOT_SENT");request.addProperty("acceptance_status","PENDING");request.add("accepted_by",JsonNull.INSTANCE);request.addProperty("recipient_role_status","NOT_VERIFIED");request.addProperty("followup_owner","ORDER_OPERATIONS");request.addProperty("response_handler_status","NOT_CONNECTED");request.addProperty("resolved",false);if(s.has("screen_report")) request.add("evidence_record",s.get("screen_report").deepCopy());if(s.has("latest_snapshot")) request.add("source_evidence",s.get("latest_snapshot").deepCopy());boolean connected=Files.exists(root.resolve("screen-review-policy-template.json")) && next.equals("REQUEST_SCREEN_FILTER_REVIEW");if(connected) ScreenReview.bind(root,s,request);WorkLifecycle.persist(destination,request);if(connected) ScreenReview.initialize(root,request);s.addProperty("human_request",destination.toString());s.addProperty("next_action",next);s.addProperty("status","WAITING_HUMAN");event(root,s,"HUMAN_WAIT_RECORDED");
    }
    static void prepareResend(Path root,JsonObject s) throws Exception {
        event(root,s,"PREPARATION_STARTED");
        Path run=ExecutionSafety.run(safetyInputs(root,s),null);
        s.addProperty("preparation_run",run.toString());
        s.add("action_id",read(run.resolve("result.json")).get("action_id").deepCopy());
        event(root,s,"PREPARED");
    }
    static void advance(Path root,Path tool,JsonObject s,Hooks hooks) throws Exception {
        provider(s,hooks.model());
        JsonObject c=read(root.resolve("config.json"));Duration timeout=Duration.ofSeconds(WorkLedger.integer(c,"timeout_seconds"));var model=bounded(root,s,hooks.model());
        for(int transitions=0;transitions<16;transitions++) {
            active(root,s);String stage=VocIntake.string(s,"stage");
            if(stage.equals("CREATED")) {event(root,s,"CLASSIFICATION_STARTED");Path run=VocIntake.run(root.resolve("input.json"),root.resolve("runs/intake"),tool.resolve("prompt.txt"),model,timeout);s.addProperty("classification_run",run.toString());event(root,s,"CLASSIFIED");continue;}
            if(stage.equals("CLASSIFIED")) {
                Path path=WorkLedger.assign(Path.of(VocIntake.string(s,"classification_run")),root.resolve("work-records"));
                JsonObject record=read(path),order=DepartmentWork.find(record,"ORDER_VISIBILITY"),payment=DepartmentWork.find(record,"PAYMENT_ISSUE");
                VocIntake.require(order!=null,"주문 표시 업무를 포함한 문의만 자동 진행합니다.");
                s.addProperty("work_record",path.toString());s.add("work_id",order.get("work_id").deepCopy());
                s.add("inquiry_id",record.get("inquiry_id").deepCopy());
                if(payment!=null) s.add("payment_work_id",payment.get("work_id").deepCopy());
                event(root,s,"ASSIGNED");continue;
            }
            if(stage.equals("ASSIGNED")) {JsonObject source=snapshot(root,s,"before-investigation");WorkLifecycle.persist(root.resolve("investigation-origins.json"),source.getAsJsonObject("origins"));s.add("investigation_version",source.get("version").deepCopy());s.addProperty("projection_digest",digest(root.resolve("investigation-origins.json")));event(root,s,"INVESTIGATION_STARTED");String version=VocIntake.string(source,"version");Path investigated=Investigator.runResumed(Path.of(VocIntake.string(s,"work_record")),VocIntake.string(s,"work_id"),root.resolve("read-policy.json"),root.resolve("investigation-origins.json"),root.resolve("runs/investigations"),tool,model,timeout,null,()->current(root,s,version));s.addProperty("investigation_run",investigated.toString());JsonObject decision=read(investigated.resolve("decision.json"));s.add("decision",decision);s.add("next_action",decision.get("next_action").deepCopy());event(root,s,"DECIDED");continue;}
            if(stage.equals("DECIDED")) {
                current(root,s,VocIntake.string(s,"investigation_version"));String next=VocIntake.string(s,"next_action");
                boolean mixed=s.has("payment_work_id");
                JsonObject record=read(Path.of(VocIntake.string(s,"work_record")));
                boolean needsReview=mixed ? DepartmentWork.needsReview(record,s.getAsJsonObject("decision"))
                    : next.equals("REQUEST_HUMAN_REVIEW") && NextAction.strings(s.getAsJsonObject("decision"),"reason_codes").equals(Set.of("PAYMENT_ORDER_MISMATCH"));
                if(needsReview) {
                    JsonObject policy=read(root.resolve("review-policy-template.json"));
                    for(JsonElement reviewer:policy.getAsJsonArray("reviewers")) {
                        JsonArray ids=new JsonArray();ids.add(s.get("work_id").deepCopy());
                        if(mixed) ids.add(s.get("payment_work_id").deepCopy());
                        reviewer.getAsJsonObject().add("work_ids",ids);
                    }
                    Path policyPath=root.resolve("review-policy.json");WorkLifecycle.persist(policyPath,policy);
                    JsonObject request=HumanReview.create(Path.of(VocIntake.string(s,"work_record")),VocIntake.string(s,"work_id"),policyPath,VocIntake.string(s,"actor"),mixed);
                    s.add("review_request",request);s.addProperty("status","WAITING_HUMAN");
                    if(mixed) s.addProperty("next_action","REQUEST_PAYMENT_REVIEW");
                    event(root,s,"PAYMENT_REVIEW_CREATED");return;
                }
                if(next.equals("CHECK_RESEND_SAFETY")) {prepareResend(root,s);continue;}
                if(next.equals("VERIFY_RESOLUTION")) {JsonObject verified=snapshot(root,s,"verify-symptom");var route=NextAction.route(s.getAsJsonObject("target"),SyntheticOrderService.observations(verified.getAsJsonObject("origins"),s.getAsJsonObject("target"),VocIntake.string(verified,"version")));VocIntake.require(route.action().equals("VERIFY_RESOLUTION"),"최초 증상 확인 직전 원본 변경");s.addProperty("status","READY_FOR_CLOSEOUT");s.addProperty("next_action","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");event(root,s,"SYMPTOM_CLEAR_NOT_CLOSED");return;}

                snapshot(root,s,"human-wait-source");waitForHuman(root,s,next.equals("INVESTIGATE_VISIBILITY")?"REQUEST_DISPLAY_EVIDENCE":next,"AI의 검사된 다음 행동에 따라 필요한 담당 확인을 요청합니다. 이미 접수된 주문은 다시 보내지 않습니다.");return;
            }
            if(stage.equals("PREPARED")) {event(root,s,"SEND_STARTED");var in=safetyInputs(root,s);Path sent=OrderResend.run(in,backend(root,s),VocIntake.string(s,"action_id"),new OrderResend.Hooks(()->active(root,s),hooks.wire(),()->{},()->{hooks.beforeSend().run();active(root,s);}));s.addProperty("resend_run",sent.toString());JsonObject result=read(sent.resolve("result.json"));s.add("send_outcome",result.get("outcome").deepCopy());if(!VocIntake.string(result,"outcome").equals("ACCEPTED_VERIFIED")) {s.addProperty("status",VocIntake.string(result,"outcome").equals("RESULT_UNKNOWN")?"RESULT_UNKNOWN":Files.exists(root.resolve("stop.json"))?"STOPPED":"HELD");s.addProperty("next_action","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");event(root,s,"SEND_RESULT_NEEDS_FOLLOWUP");return;}snapshot(root,s,"after-send");event(root,s,"SEND_OBSERVED");continue;}
            if(stage.equals("SEND_OBSERVED")) {event(root,s,"DISPLAY_STARTED");Path display=root.resolve("display");SyntheticDisplayService.initialize(display,backend(root,s),VocIntake.string(c,"screen_fixture"));JsonObject p=new JsonObject();p.addProperty("schema_version",1);p.addProperty("synthetic",true);p.addProperty("version","trial-integrated-display-read-v1");for(String key:List.of("actor","work_id")) p.add(key,s.get(key).deepCopy());for(String key:List.of("order_id","store_id")) p.add(key,s.getAsJsonObject("target").get(key).deepCopy());JsonArray permissions=new JsonArray();permissions.add("READ_DISPLAY_EVIDENCE");permissions.add("RECORD_DISPLAY_DIAGNOSIS");p.add("permissions",permissions);WorkLifecycle.persist(root.resolve("display-policy.json"),p);Path run=DisplayInvestigation.run(followupInputs(root,s),display,root.resolve("display-policy.json"));s.addProperty("screen_run",run.toString());JsonObject report=read(run.resolve("report.json"));s.add("screen_analysis",report.get("analysis").deepCopy());s.add("screen_report",read(run.resolve("manifest.json")).get("record_file").deepCopy());s.add("next_action",report.getAsJsonObject("analysis").get("next_action").deepCopy());snapshot(root,s,"after-display");event(root,s,"DISPLAY_RECORDED");continue;}
            if(stage.equals("DISPLAY_RECORDED")) {String next=VocIntake.string(s,"next_action");if(next.equals("WAIT_FOR_DISPLAY_PROCESSING")) {s.addProperty("status","WAITING_EXTERNAL");DisplayRecheck.register(s,Instant.now());event(root,s,"WAITING_EXTERNAL_PROCESSING");return;}waitForHuman(root,s,next,VocIntake.string(s.getAsJsonObject("screen_analysis"),"explanation"));return;}
            throw new IllegalArgumentException("실행 중 중단된 단계는 자동 반복하지 않습니다: "+stage);
        }
        throw new IllegalArgumentException("문의 통합 단계 한도 초과");
    }
}
