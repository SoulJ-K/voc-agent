import com.google.gson.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 5번 전용 연결 검사. 합성 모델 출력 외에는 실제 엔진/루프백 HTTP/장부를 사용한다. */
public final class InquiryBranchCompletionTest {
    static final Path ROOT=WorkflowTest.ROOT, TOOL=ROOT.resolve("tools/voc-intake"), DATA=ROOT.resolve("data/connection-check/intake-only");
    static final Path OUT=Path.of(System.getProperty("voc.branch.artifacts")).toAbsolutePath();
    static final String ORDER="ORDER-TEST-001", ACTOR="ORDER_READ_AGENT";
    static final JsonArray RESULTS=new JsonArray();
    static int assertions;
    record Fixture(Path dir,Path input,Path config,Path flow,String name) {}
    static JsonObject read(Path file) throws Exception {return Investigator.read(file);}
    static void check(boolean value,String message) {assertions++;if(!value) throw new AssertionError(message);}
    static void eq(JsonElement a,JsonElement b,String message) {check(Objects.equals(a,b),message);}
    static void text(JsonObject o,String key,String value) {check(VocIntake.string(o,key).equals(value),key+" expected="+value+" actual="+o.get(key));}
    static void save(Path dir,String name,JsonElement value) throws Exception {Files.writeString(dir.resolve(name),VocIntake.JSON.toJson(value)+"\n");}
    static Fixture fixture(String name) throws Exception {
        Path dir=Files.createDirectory(OUT.resolve(name));
        JsonObject input=read(DATA.resolve("voc.json"));input.addProperty("source_record_id","VOC-BRANCH-"+name);
        save(dir,"input.json",input);Files.copy(DATA.resolve("origins.json"),dir.resolve("origins.json"));
        JsonObject config=new JsonObject();config.addProperty("schema_version",1);config.addProperty("synthetic",true);config.addProperty("version","number5-branch-check-v1");
        config.addProperty("origins",dir.resolve("origins.json").toString());config.addProperty("read_policy",DATA.resolve("trial-read-policy.json").toString());
        config.addProperty("safety_policy",DATA.resolve("trial-order-resend-policy.json").toString());config.addProperty("review_policy",DATA.resolve("trial-human-review-policy.json").toString());
        config.addProperty("actor",ACTOR);config.addProperty("screen_fixture","FILTER");config.addProperty("max_model_calls",6);config.addProperty("timeout_seconds",10);
        save(dir,"config.json",config);return new Fixture(dir,dir.resolve("input.json"),dir.resolve("config.json"),dir.resolve("flow"),name);
    }
    static void origins(Fixture f,java.util.function.Consumer<JsonObject> change) throws Exception {JsonObject o=read(f.dir().resolve("origins.json"));change.accept(o);save(f.dir(),"origins.json",o);}
    // 고정된 합성 모델 제안만 만든다. 실제 업무 결과/접수증/HTTP 응답을 대체하지 않는다.
    // NextAction.route를 호출해 검증 대상의 답을 생성하지 않으며, 정답 필드를 모델 입력에 넣지 않는다.
    static VocIntake.Transport replay(Fixture f,String action,String reason,List<String> gaps,boolean revoke) {
        return (command,dir,timeout)-> {
            JsonObject answer;String session="synthetic-number5-query-"+f.name();
            if(Files.exists(dir.resolve("input.json"))) {
                answer=read(TOOL.resolve("test/fixtures/intake-runner-001/live-run-1/response.json"));
                answer.add("voc_id",read(f.input()).get("source_record_id").deepCopy());session="synthetic-number5-classifier-"+f.name();
            } else if(dir.getFileName().toString().equals("decision")) {
                JsonObject input=VocIntake.parseObject(Files.readString(dir.resolve("request.txt")).split("\\nINPUT_JSON\\n",2)[1]);
                check(input.keySet().equals(Set.of("work_id","policy","observations")),"판단 입력에는 기대 결과/상황명 없음");
                answer=WorkflowTest.proposal(VocIntake.string(input,"work_id"),input.getAsJsonObject("observations"),action,reason,gaps);
                if(revoke) revokeExecute(f.flow());
            } else if(dir.getFileName().toString().equals("round-1")) answer=WorkflowTest.toolCalls();
            else {
                JsonObject feedback=VocIntake.parseObject(Files.readString(dir.resolve("request.txt")));
                answer=new JsonObject();answer.addProperty("kind","OBSERVATIONS");answer.add("observations",feedback.get("tool_results").deepCopy());
                answer.add("cause",JsonNull.INSTANCE);answer.addProperty("resolved",false);answer.addProperty("action_permission","NONE");
            }
            WorkflowTest.emit(dir,answer,session);return new VocIntake.CallResult(0,false);
        };
    }
    static void revokeExecute(Path flow) throws Exception {
        JsonObject policy=read(flow.resolve("safety-policy.json"));boolean changed=false;
        for(JsonElement r:policy.getAsJsonArray("rules")) for(JsonElement g:r.getAsJsonObject().getAsJsonArray("grants")) {
            JsonObject grant=g.getAsJsonObject();if(VocIntake.string(grant,"actor").equals(ACTOR)) changed|=grant.getAsJsonArray("permissions").remove(new JsonPrimitive("EXECUTE_RESEND"));
        }
        check(changed,"시험 운전자가 실제 현재 EXECUTE_RESEND 권한을 회수함");save(flow,"safety-policy.json",policy);
    }
    static JsonObject state(Fixture f) throws Exception {return read(f.flow().resolve("state.json"));}
    static VocIntake.Transport noModel() {return (a,b,c)->{throw new AssertionError("조회/불명 복구에서 AI 재호출 금지");};}
    static JsonObject work(Fixture f) throws Exception {return read(Path.of(VocIntake.string(state(f),"work_record")));}
    static JsonArray orderAudit(Fixture f) throws Exception {
        // 원래 거래 runs의 서버 감사만 응답번호로 중복 제거. 오류 POST도 누락하지 않는다.
        Map<String,JsonObject> unique=new LinkedHashMap<>();String instance=VocIntake.string(state(f),"backend_instance");
        try(var paths=Files.walk(f.flow().resolve("runs"))) {
            for(Path file:paths.filter(p->p.getFileName().toString().equals("api-audit.json")).sorted().toList()) {
                JsonElement raw=JsonParser.parseString(Files.readString(file));if(!raw.isJsonObject() || !raw.getAsJsonObject().has("events")) continue;
                for(JsonElement row:raw.getAsJsonObject().getAsJsonArray("events")) {
                    JsonObject e=row.getAsJsonObject();if(!e.has("response")) continue;JsonObject response=e.getAsJsonObject("response");
                    if(response.has("instance_id")) check(instance.equals(VocIntake.string(response,"instance_id")),"원래 거래 서버와 보조 복사본 HTTP를 섞지 않음");
                    String id=VocIntake.string(response,"result_id");JsonObject prior=unique.putIfAbsent(id,e);check(prior==null || prior.equals(e),"같은 HTTP 응답번호의 내용 충돌 없음");
                }
            }
        }
        JsonArray rows=new JsonArray();unique.values().forEach(rows::add);return rows;
    }
    static long posts(JsonArray rows) {return rows.asList().stream().filter(e->VocIntake.string(e.getAsJsonObject(),"method").equals("POST")).count();}
    static void snapshotInAudit(JsonObject snapshot,JsonArray rows) {
        check(rows.asList().stream().anyMatch(e->VocIntake.string(e.getAsJsonObject(),"method").equals("GET") && e.getAsJsonObject().get("response").equals(snapshot)),"관측 원본은 실제 GET 서버 응답과 동일");
    }
    static void verifySend(JsonObject result,JsonObject source,JsonArray audit,JsonObject s) {
        text(result,"outcome","ACCEPTED_VERIFIED");eq(result.get("work_id"),s.get("work_id"),"송신 업무 연결");eq(result.get("action_id"),s.get("action_id"),"같은 조치 연결");
        JsonObject proof=result.getAsJsonObject("verification");snapshotInAudit(proof,audit);
        eq(proof.get("instance_id"),source.get("instance_id"),"독립 확인의 원래 외부 인스턴스");eq(proof.get("receipt"),source.getAsJsonArray("receipts").get(0),"접수증 저장 원본과 별도 GET 일치");
        eq(proof.get("origins"),source.get("origins"),"GET의 거래 원본과 실제 서비스 저장 일치");
        check(posts(audit)==1,"한정 송신 정확히 POST 1회, 중복 POST 0");check(!NextAction.bool(result,"resolved"),"접수 완료는 전체 해결 아님");
    }
    static void verifyCommon(Fixture f,String status,long expectedPosts) throws Exception {
        JsonObject s=state(f),record=work(f),summary=VocWorkflow.show(f.flow());WorkLedger.validateRecord(record);
        text(s,"status",status);eq(record.get("inquiry_id"),s.get("inquiry_id"),"같은 문의 장부 연결");
        eq(record.get("source_input"),read(f.input()),"원래 문의 원문 보존");eq(read(f.flow().resolve("input.json")),read(f.input()),"실행 입력 보존");
        JsonObject selected=WorkLifecycle.selected(record,VocIntake.string(s,"work_id"));text(selected,"acceptance_status","ACCEPTED");text(selected,"accepted_by",ACTOR);
        text(summary,"inquiry_responsible_role","VOC_INTAKE");text(summary,"work_responsible_role","ORDER_OPERATIONS");
        check(record.get("resolution").isJsonNull() && !NextAction.bool(summary,"resolved"),"부분 완료를 문의 전체 해결로 변경 안 함");
        text(summary,"customer_response_status","NOT_SENT");text(summary,"crm_reflection_status","NOT_CONNECTED");check(NextAction.bool(summary,"history_is_not_current_verification"),"저장 사실과 현재 재조회 구별");
        check(WorkLedger.integer(s,"ai_calls")==4,"합성 transport만 4회, 실제 AI 0회");
        JsonObject observed=ReviewLedger.last(record,VocIntake.string(s,"work_id"),"OBSERVATIONS_RECORDED").getAsJsonObject("data").getAsJsonObject("observations");
        JsonObject decision=ReviewLedger.last(record,VocIntake.string(s,"work_id"),"NEXT_ACTION_RECORDED").getAsJsonObject("data").getAsJsonObject("proposal");eq(decision,s.get("decision"),"업무와 문의의 판단 동일");
        JsonObject investigation=read(Path.of(VocIntake.string(s,"investigation_run")).resolve("manifest.json"));
        Path query=Path.of(VocIntake.string(investigation,"query_directory"));eq(observed,read(query.resolve("observations.json")),"실제 조회 관측과 업무 근거 동일");
        JsonArray queryAudit=JsonParser.parseString(Files.readString(query.resolve("api-audit.json"))).getAsJsonArray();check(queryAudit.size()==3,"주문/결제/가맹점 HTTP GET 근거 3개");
        JsonObject projected=read(f.flow().resolve("investigation-origins.json"));
        for(JsonElement row:observed.getAsJsonArray("observations")) {
            JsonObject response=row.getAsJsonObject().getAsJsonObject("response");JsonObject event=queryAudit.asList().stream().map(JsonElement::getAsJsonObject).filter(e->e.get("result_id").equals(response.get("result_id"))).findFirst().orElseThrow();
            for(String key:List.of("source","status","source_version","observed_at")) eq(event.get(key),response.get(key),"원본 응답과 감사 출처/버전/시각 일치");
            eq(response.get("source_version"),new JsonPrimitive(VocWorkflow.digest(f.flow().resolve("investigation-origins.json"))),"조사 스냅샷 바이트 지문 일치");
            String tool=VocIntake.string(row.getAsJsonObject(),"tool");
            if(tool.equals("get_order")) eq(response.get("data"),projected.get("order"),"HTTP 주문 관측값과 기준 스냅샷 값·자료형 동일");
            else if(tool.equals("get_payment")) eq(response.get("data"),projected.get("payment"),"HTTP 결제 관측값과 기준 스냅샷 값·자료형 동일");
            else {
                JsonObject merchant=projected.getAsJsonObject("merchant"),data=response.getAsJsonObject("data");
                eq(data.get("store_id"),merchant.get("store_id"),"HTTP 가맹점 대상 동일");
                check(NextAction.bool(data,"accepted")==merchant.getAsJsonArray("accepted_orders").contains(new JsonPrimitive(ORDER)),"HTTP 접수 관측값과 기준 원본 동일");
                check(NextAction.bool(data,"visible")==merchant.getAsJsonArray("visible_orders").contains(new JsonPrimitive(ORDER)),"HTTP 표시 관측값과 기준 원본 동일");
            }
        }
        JsonArray audit=orderAudit(f);check(posts(audit)==expectedPosts,"서버 기록의 POST 수 (수신/접수증만으로 추정 안 함)");
        for(JsonElement row:audit) {JsonObject e=row.getAsJsonObject();check(Set.of("GET","POST").contains(VocIntake.string(e,"method")),"금전/고객발송 등 다른 외부 동작 없음");text(e,"path",VocIntake.string(e,"method").equals("POST")?"/resend":"/state");}
        JsonObject source=read(WorkflowTest.orderBackend(f.flow()).resolve("service.json"));
        eq(source.getAsJsonObject("origins").get("order"),read(f.dir().resolve("origins.json")).get("order"),"주문 내용 불변/신규 주문 생성 안 함");
        eq(source.getAsJsonObject("origins").get("payment"),read(f.dir().resolve("origins.json")).get("payment"),"결제/환불/취소 조작 없음");
        snapshotInAudit(read(Path.of(VocIntake.string(s,"latest_snapshot"))),audit);
        save(f.dir(),"server-audit-deduplicated.json",audit);save(f.dir(),"summary-readback.json",summary);
        JsonObject report=new JsonObject();report.addProperty("case",f.name());report.addProperty("status",status);report.addProperty("new_order_posts",posts(audit));
        report.add("inquiry_id",s.get("inquiry_id").deepCopy());report.add("work_id",s.get("work_id").deepCopy());report.add("action_id",s.get("action_id").deepCopy());report.add("next_action",summary.get("next_action").deepCopy());report.addProperty("resolved",false);report.addProperty("customer_sent",false);save(f.dir(),"asserted-result.json",report);
    }
    static void automaticResend() throws Exception {
        Fixture f=fixture("automatic-resend");VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,replay(f,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps(),false));
        verifyCommon(f,"WAITING_HUMAN",1);JsonObject s=state(f),source=read(WorkflowTest.orderBackend(f.flow()).resolve("service.json"));
        verifySend(read(Path.of(VocIntake.string(s,"resend_run")).resolve("result.json")),source,orderAudit(f),s);
        JsonObject ledger=read(f.flow().resolve("actions/state.json"));SafetyLedger.validate(ledger);check(ledger.getAsJsonArray("events").size()==4,"준비→송신의도→시도→독립확인 기록");
        JsonObject prepared=SafetyLedger.existing(ledger,ExecutionSafety.key(s.getAsJsonObject("target")));eq(prepared.get("inquiry_id"),s.get("inquiry_id"),"준비와 문의 동일");
        eq(prepared.get("decision_event_id"),ReviewLedger.last(work(f),VocIntake.string(s,"work_id"),"NEXT_ACTION_RECORDED").get("event_id"),"준비와 현재 업무 판단 연결");
        eq(ResendLedger.view(ledger,VocIntake.string(s,"action_id")),read(Path.of(VocIntake.string(s,"resend_run")).resolve("result.json")),"실행 결과와 안전 장부 동일");
        check(source.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").isEmpty(),"접수만 완료, 최초 미표시는 아직 해소 아님");
        JsonObject request=read(f.flow().resolve("human-request.json"));text(request,"needed_action","REQUEST_SCREEN_FILTER_REVIEW");text(request,"acceptance_status","PENDING");text(request,"external_notification_status","NOT_SENT");
        for(String key:List.of("inquiry_id","work_id","action_id")) eq(request.get(key),s.get(key),"다음 사람 행동은 같은 문의/조치 연결");
        check(Files.isRegularFile(Path.of(VocIntake.string(request,"evidence_record"))),"사람에게 필요한 구체 화면 근거 실재");
        // 검증기 감도: 실제 성공 산출물의 복사본만 오염. 실행/보존 원본은 고치지 않는다.
        JsonObject corrupt=read(Path.of(VocIntake.string(s,"resend_run")).resolve("result.json")).deepCopy();corrupt.getAsJsonObject("verification").addProperty("result_id","REMOTE-invented");
        boolean refused=false;try {verifySend(corrupt,source,orderAudit(f),s);}catch(AssertionError expected) {refused=true;}check(refused,"서버 근거 없는 성공 표시를 검증기가 거부");
    }
    static void automaticVisible() throws Exception {
        Fixture f=fixture("automatic-visible");origins(f,o->{o.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add(ORDER);o.getAsJsonObject("merchant").getAsJsonArray("visible_orders").add(ORDER);});
        VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,replay(f,"VERIFY_RESOLUTION","ACCEPTED_AND_VISIBLE",List.of("ORIGINAL_SYMPTOM_CONFIRMATION","VOC_CLOSEOUT_CHECK"),false));
        verifyCommon(f,"READY_FOR_CLOSEOUT",0);JsonObject s=state(f);check(s.get("action_id").isJsonNull() && !s.has("review_request") && !s.has("human_request"),"자동 처리 가능한 현재 표시 확인에 필수 사람 검토 추가 안 함");
        JsonObject facts=VocWorkflow.show(f.flow()).getAsJsonObject("last_verified_facts");check(NextAction.bool(facts,"accepted") && NextAction.bool(facts,"visible"),"원본 GET으로 접수·최초 증상 해소 별도 확인");text(s,"next_action","HUMAN_CLOSEOUT_AND_CRM_REFLECTION");
    }
    static void alreadyAccepted() throws Exception {
        Fixture f=fixture("already-accepted");origins(f,o->o.getAsJsonObject("merchant").getAsJsonArray("accepted_orders").add(ORDER));
        VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,replay(f,"INVESTIGATE_VISIBILITY","ACCEPTED_BUT_NOT_VISIBLE",List.of("VISIBILITY_CAUSE"),false));
        verifyCommon(f,"WAITING_HUMAN",0);check(state(f).get("action_id").isJsonNull(),"이미 접수된 주문 새 실행 의도 없음");text(state(f),"next_action","REQUEST_DISPLAY_EVIDENCE");
        check(read(WorkflowTest.orderBackend(f.flow()).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"기존 접수를 이번 새 접수 조치로 꾸미지 않음");
    }
    static void humanRequired() throws Exception {
        Fixture f=fixture("human-required");origins(f,o->{o.getAsJsonObject("payment").addProperty("amount",19000);o.getAsJsonObject("payment").addProperty("currency","USD");});
        VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,replay(f,"REQUEST_HUMAN_REVIEW","PAYMENT_ORDER_MISMATCH",List.of("PAYMENT_REVIEW"),false));
        verifyCommon(f,"WAITING_HUMAN",0);JsonObject s=state(f),record=work(f),request=s.getAsJsonObject("review_request");check(s.get("action_id").isJsonNull(),"사람 필수조건 남으면 송신 의도 없음");
        text(request,"acceptance_status","PENDING");text(request,"status","OPEN");text(request,"external_notification_status","NOT_SENT");text(request,"followup_owner","ORDER_OPERATIONS");
        eq(request.get("inquiry_id"),s.get("inquiry_id"),"사람 요청 문의 동일");eq(request.get("work_id"),s.get("work_id"),"사람 요청 업무 동일");
        Set<String> items=new HashSet<>();for(JsonElement e:request.getAsJsonArray("items")) {JsonObject item=e.getAsJsonObject();check(NextAction.bool(item,"required"),"각 필수 항목 표시");items.add(VocIntake.string(item,"item_id"));check(!VocIntake.string(item,"question").isBlank(),"구체 요청 문장 존재");}
        check(items.equals(Set.of("AMOUNT_REVIEW","CURRENCY_REVIEW")),"필수 금액·통화만 항목별 요청");eq(request.get("observations"),ReviewLedger.last(record,VocIntake.string(s,"work_id"),"OBSERVATIONS_RECORDED").getAsJsonObject("data").get("observations"),"사람에게 실제 원본 충돌 근거 제공");
        JsonObject originalAcceptance=WorkLifecycle.startEvent(record,VocIntake.string(s,"work_id")).deepCopy();String id=VocIntake.string(request,"request_id"),workId=VocIntake.string(s,"work_id");
        HumanReview.accept(Path.of(VocIntake.string(s,"work_record")),workId,id,1,f.flow().resolve("review-policy.json"),"REVIEWER-TEST-001");
        JsonObject reply=new JsonObject();reply.addProperty("request_id",id);reply.addProperty("request_version",1);reply.addProperty("work_id",workId);reply.addProperty("reply_id","partial-number5");JsonArray reports=new JsonArray();JsonObject amount=new JsonObject();amount.addProperty("item_id","AMOUNT_REVIEW");amount.addProperty("kind","CORRECTION_REPORTED");amount.addProperty("message","합성 응답: 금액 확인 완료 주장. 통화는 아직 확인하지 않았습니다.");reports.add(amount);reply.add("items",reports);save(f.dir(),"partial-reply.json",reply);
        Path followup=HumanReview.handle(Path.of(VocIntake.string(s,"work_record")),workId,f.dir().resolve("partial-reply.json"),f.flow().resolve("read-policy.json"),f.flow().resolve("review-policy.json"),f.flow().resolve("investigation-origins.json"),f.dir().resolve("partial-followup"),TOOL,noModel(),Duration.ofSeconds(10),"REVIEWER-TEST-001",ACTOR);
        text(read(followup.resolve("manifest.json")),"state","WAITING_REMAINING_CONDITIONS");JsonObject current=ReviewLedger.request(work(f),workId,id);text(current,"status","OPEN");
        text(ReviewLedger.findItem(current,"AMOUNT_REVIEW"),"state","UNVERIFIED");text(ReviewLedger.findItem(current,"CURRENCY_REVIEW"),"state","OPEN");
        eq(WorkLifecycle.startEvent(work(f),workId),originalAcceptance,"부분 응답 뒤 최초 인수·조사 책임 보존");check(posts(orderAudit(f))==0,"사람 완료 주장/부분 응답 뒤 주문 POST 0");save(f.dir(),"request-after-partial.json",current);
        Path verification=Path.of(VocIntake.string(read(followup.resolve("manifest.json")),"verification_directory"));
        JsonArray partialAudit=JsonParser.parseString(Files.readString(verification.resolve("api-audit.json"))).getAsJsonArray();check(partialAudit.size()==3,"부분 완료 주장도 실제 세 원본 재조회로 대조");
        // 4번 소유 연결의 실제 RED는 보존하고 다른 독립 분기를 계속 검사한다.
        JsonObject shown=VocWorkflow.show(f.flow()).getAsJsonObject("review_request");save(f.dir(),"workflow-request-after-partial.json",shown);
        eq(shown.get("acceptance_status"),current.get("acceptance_status"),"현재 문의 요약은 검토 장부의 실제 인수 상태와 같아야 함 (4번 소유 VocWorkflow.summary)");
        // 위 acceptance RED가 남으면 아래 assertion은 실행되지 않는다. 제품 수정 후 함께 확인한다.
        eq(shown.get("request_id"),current.get("request_id"),"현재 문의 요약과 검토 장부의 요청 ID 동일");
        eq(shown.get("work_id"),current.get("work_id"),"현재 문의 요약과 검토 장부의 업무 ID 동일");
        eq(shown.get("accepted_by"),current.get("accepted_by"),"현재 문의 요약과 검토 장부의 실제 인수자 동일");
        for(String itemId:List.of("AMOUNT_REVIEW","CURRENCY_REVIEW"))
            eq(ReviewLedger.findItem(shown,itemId).get("state"),ReviewLedger.findItem(current,itemId).get("state"),"현재 문의 요약과 검토 장부의 항목 상태 동일: "+itemId);
    }
    static void permissionHeld() throws Exception {
        Fixture f=fixture("permission-held");VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,replay(f,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps(),true));
        verifyCommon(f,"HELD",0);check(state(f).has("decision") && VocIntake.string(state(f),"error").contains("EXECUTE_RESEND"),"모델 오류가 아닌 현재 실행 권한 부족을 확인");
        check(!NextAction.strings(ExecutionSafety.rights(f.flow().resolve("safety-policy.json"),state(f).getAsJsonObject("target"),ACTOR,"READ_SAFETY").getAsJsonObject("grant"),"permissions").contains("EXECUTE_RESEND"),"권한 부족의 실제 현재 정책 보존");
        JsonObject ledger=read(f.flow().resolve("actions/state.json"));SafetyLedger.validate(ledger);check(ResendLedger.view(ledger,VocIntake.string(state(f),"action_id"))==null,"준비를 송신/시도 허가로 올리지 않음");
    }
    static void stopped() throws Exception {
        Fixture f=fixture("stopped");VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,new VocWorkflow.Hooks(replay(f,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps(),false),SyntheticOrderService::call,()->VocWorkflow.stop(f.flow(),"합성 시험 운전자: 송신 직전 중지")));
        verifyCommon(f,"STOPPED",0);check(Files.isRegularFile(f.flow().resolve("stop.json")),"현재 중지 원기록 존재");check(!NextAction.bool(read(f.flow().resolve("stop.json")),"external_cancel_confirmed"),"중지와 외부 취소 확인 구분");
    }
    static void unknown() throws Exception {
        Fixture f=fixture("result-unknown");boolean[] sent={false};OrderResend.Wire lose=(api,method,request)->{var actual=api.call(method,request);if(method.equals("POST")) sent[0]=true;if(sent[0]) throw new java.net.http.HttpTimeoutException("합성 오류 주입: 실제 HTTP 처리 후 응답 유실");return actual;};
        VocWorkflow.start(f.input(),f.config(),f.flow(),TOOL,new VocWorkflow.Hooks(replay(f,"CHECK_RESEND_SAFETY","PAID_NOT_ACCEPTED",WorkflowTest.safetyGaps(),false),lose,()->{}));
        verifyCommon(f,"RESULT_UNKNOWN",1);JsonObject before=state(f),ledger=read(f.flow().resolve("actions/state.json")),dispatch=ResendLedger.view(ledger,VocIntake.string(before,"action_id"));
        text(before,"next_action","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");text(dispatch,"phase","ATTEMPT_RECORDED");text(dispatch,"outcome","SEND_UNCERTAIN");text(dispatch,"next_action","VERIFY_EXTERNAL_RESULT");
        check(read(WorkflowTest.orderBackend(f.flow()).resolve("service.json")).getAsJsonArray("receipts").size()==1,"실제 접수됐어도 클라이언트는 성공으로 꾸미지 않음");
        save(f.dir(),"unknown-state-before-recovery.json",before);save(f.dir(),"unknown-ledger-before-recovery.json",ledger);save(f.dir(),"unknown-server-before-recovery.json",orderAudit(f));
        JsonObject accepted=WorkLifecycle.startEvent(work(f),VocIntake.string(before,"work_id")).deepCopy();
        revokeExecute(f.flow());VocWorkflow.stop(f.flow(),"합성 운전자: 불명 이후 새 송신 중지, 결과 확인 책임 유지");
        VocWorkflow.resume(f.flow(),TOOL,new VocWorkflow.Hooks(noModel(),SyntheticOrderService::call,()->{}));
        verifyCommon(f,"STOPPED",1);JsonObject after=state(f);for(String key:List.of("inquiry_id","work_id","action_id","ai_calls")) eq(after.get(key),before.get(key),"불명 복구의 기존 정체성/호출 수 보존");
        eq(WorkLifecycle.startEvent(work(f),VocIntake.string(after,"work_id")),accepted,"복구에 최초 담당 인수/책임 보존");
        JsonObject recovered=read(Path.of(VocIntake.string(after,"resend_run")).resolve("result.json"));verifySend(recovered,read(WorkflowTest.orderBackend(f.flow()).resolve("service.json")),orderAudit(f),after);
        JsonArray recoveryAudit=read(Path.of(VocIntake.string(after,"resend_run")).resolve("api-audit.json")).getAsJsonArray("events");check(recoveryAudit.size()==1 && posts(recoveryAudit)==0,"중지·송신권한 회수 뒤 기존 시도 GET 1/POST 0");
        eq(recovered.get("attempt_id"),dispatch.get("attempt_id"),"기존 시도 정체성 유지, 새 시도 생성 안 함");text(after,"next_action","READ_EXTERNAL_STATUS_ONLY_NO_RESEND");
    }
    @FunctionalInterface interface Scenario {void run() throws Exception;}
    static void run(String name,Scenario test) throws Exception {
        JsonObject result=new JsonObject();result.addProperty("case",name);int before=assertions;
        try {test.run();result.addProperty("passed",true);System.out.println("PASS inquiry-branch."+name);}
        catch(Exception|AssertionError failure) {result.addProperty("passed",false);result.addProperty("error",failure.toString());System.out.println("FAIL inquiry-branch."+name);failure.printStackTrace(System.out);}
        result.addProperty("assertions_executed",assertions-before);RESULTS.add(result);save(OUT,"test-results.json",RESULTS);
    }
    public static void main(String[] args) throws Exception {
        check(OUT.startsWith(Path.of(System.getenv("HERMES_HOME"),"cache/scratch")),"시험 산출물은 활성 프로필 scratch만 사용");Files.createDirectory(OUT);
        run("automatic-resend",InquiryBranchCompletionTest::automaticResend);run("automatic-visible",InquiryBranchCompletionTest::automaticVisible);run("already-accepted",InquiryBranchCompletionTest::alreadyAccepted);run("human-required",InquiryBranchCompletionTest::humanRequired);run("permission-held",InquiryBranchCompletionTest::permissionHeld);run("stopped",InquiryBranchCompletionTest::stopped);run("result-unknown",InquiryBranchCompletionTest::unknown);
        long failed=RESULTS.asList().stream().filter(e->!e.getAsJsonObject().get("passed").getAsBoolean()).count();System.out.println("RESULT cases="+RESULTS.size()+" failed="+failed+" assertions_executed="+assertions+" actual_ai_calls=0");if(failed>0) throw new AssertionError("연결 검사 실패 "+failed+"건; 다른 독립 분기는 계속 검사함");
    }
}
