import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 기존 문의 기록을 읽는 표시용 투영. 조회·AI·외부 조치를 실행하지 않는다. */
public final class InquirySummary {
    static String displaySubject(String subject,String description) {
        String title=subject.replaceFirst("^VOC-SYNTHETIC-[0-9a-f]{32}:\\s*","");
        if(title.equals(subject)) return subject;
        if(title.isBlank() || Set.of("first","second","수신 대기","결과불명").contains(title)) {
            if(description.equals("합성 주문 미표시 문의")) return "점포 주문 목록에 주문이 보이지 않아요";
            return "주문 관련 문의";
        }
        return title;
    }
    static final Map<String,String> LABELS=Map.ofEntries(
        Map.entry("CLASSIFIED","문의 분류 완료"),Map.entry("ASSIGNED","담당 업무 연결"),
        Map.entry("DECIDED","원본 조사와 다음 행동 확인"),Map.entry("SEND_OBSERVED","같은 원본 주문의 접수 확인"),
        Map.entry("DISPLAY_RECORDED","접수 후 화면 근거 조사"),Map.entry("HUMAN_WAIT_RECORDED","필요한 사람 검토 요청 기록"),
        Map.entry("SCREEN_REVIEW_ACCEPTED","담당자가 화면 검토 범위 인수"),Map.entry("SCREEN_REPLY_RECORDED_NO_RESUME","질문·판단 수신 — 새 조회·재개 없음"),
        Map.entry("SCREEN_CORRECTION_VERIFIED_CONTINUED","완료보고 뒤 실제 조회로 표시 확인"),Map.entry("SCREEN_REPORT_NOT_CONFIRMED_WAITING","완료보고를 확인했지만 표시 미확인"),
        Map.entry("SCREEN_REPLY_VERIFICATION_HELD","보고 수신·검증 보류"),Map.entry("SYMPTOM_CLEAR_NOT_CLOSED","조회에서 최초 증상 해소 확인"));
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static String text(JsonObject o,String key,String fallback) {return o.has(key) && !o.get(key).isJsonNull()?VocIntake.string(o,key):fallback;}
    static String headline(JsonObject s) {
        if(NextAction.bool(s,"stop_requested")) return "자동 진행이 중지됐습니다";
        return switch(VocIntake.string(s,"status")) {
            case "READY_FOR_CLOSEOUT" -> s.has("last_verified_facts") && new JsonPrimitive(true).equals(s.getAsJsonObject("last_verified_facts").get("accepted")) && new JsonPrimitive(true).equals(s.getAsJsonObject("last_verified_facts").get("visible"))?"표시 확인됨 · 문의 마무리는 남아 있습니다":"접수·표시 근거를 확인하지 못했습니다";
            case "RESULT_UNKNOWN" -> "송신 결과를 확인하지 못했습니다";
            case "STOPPED" -> "자동 진행이 중지됐습니다";
            case "HELD" -> "처리가 보류됐습니다 · 근거 확인이 필요합니다";
            case "WAITING_EXTERNAL" -> "외부 처리 결과를 기다리고 있습니다";
            case "RUNNING" -> "자동 처리 진행 중입니다";
            default -> s.has("human_request") && text(s.getAsJsonObject("human_request"),"needed_action","").equals("REQUEST_SCREEN_FILTER_REVIEW")?"화면 필터 검토가 필요합니다":"사람 확인이 필요합니다";
        };
    }
    static boolean permitted(Path root,JsonObject s,JsonObject r,String actor,String permission) {
        if(actor==null || r==null) return false;
        try {VocWorkflow.validateReviewActor(root,s,r,actor,permission,null);return true;}catch(Exception denied) {return false;}
    }
    static String html(JsonObject view,boolean live,String nonce,Path tool) throws Exception {
        VocIntake.require(nonce.matches("[A-Za-z0-9_-]+"),"화면 nonce 형식 오류");Path ui=tool.resolve("ui");
        String data=view.toString().replace("<","\\u003c").replace(">","\\u003e").replace("&","\\u0026").replace("\u2028","\\u2028").replace("\u2029","\\u2029");
        return Files.readString(ui.resolve("inquiry.html")).replace("@@TOKEN@@",nonce).replace("@@CSS@@",Files.readString(ui.resolve("inquiry.css"))).replace("@@JS@@",Files.readString(ui.resolve("inquiry.js"))).replace("@@LIVE@@",Boolean.toString(live)).replace("@@DATA@@",data);
    }
    static Path savedFile(Path root,JsonObject state,String key) {
        Path file=Path.of(VocIntake.string(state,key)).toAbsolutePath().normalize();
        VocIntake.require(file.startsWith(root) && !file.equals(root),"근거 파일은 같은 문의 내부만 허용");
        for(Path p=file;p!=null;p=p.getParent()) VocIntake.require(!Files.isSymbolicLink(p),"근거 경로 링크 금지");
        return file;
    }
    static JsonObject originalDispatch(Path root,JsonObject state) throws Exception {
        JsonObject reference=new JsonObject();reference.addProperty("ledger",root.resolve("actions/state.json").toString());
        JsonObject ledger=read(savedFile(root,reference,"ledger"));SafetyLedger.validate(ledger);
        JsonObject entry=ResendLedger.view(ledger,VocIntake.string(state,"action_id"));VocIntake.require(entry!=null,"원래 조치의 송신 결속 없음");
        for(String key:List.of("action_id","work_id","target","backend_instance")) VocIntake.require(entry.get(key).equals(state.get(key)),"문의와 원래 조치 결속 불일치");
        String original=VocIntake.string(entry,"original_order_digest");VocIntake.require(original.matches("[0-9a-f]{64}"),"원래 조치의 주문 지문 없음");
        boolean linked=false;for(JsonElement raw:ledger.getAsJsonArray("events")) {
            JsonObject event=raw.getAsJsonObject(),data=event.getAsJsonObject("data");
            if(VocIntake.string(event,"type").equals("PREPARED") && data.get("action_id").equals(state.get("action_id"))) {VocIntake.require(data.get("inquiry_id").equals(state.get("inquiry_id")) && data.get("work_id").equals(state.get("work_id")) && data.get("target").equals(state.get("target")),"원래 문의·업무의 준비 장부 불일치");linked=true;}
        }
        VocIntake.require(linked,"원래 문의의 준비 장부 없음");return entry;
    }
    static JsonObject evidence(Path root,JsonObject state) {
        JsonObject result=new JsonObject(),receipt=new JsonObject(),settings=new JsonObject();
        for(String key:List.of("receipt_id","order_id","store_id","accepted_at","observed_at","accepted","visible","payment_status","record_location")) receipt.add(key,JsonNull.INSTANCE);
        for(String key:List.of("order_status","allowed_statuses","excluded","observed_at","record_location")) settings.add(key,JsonNull.INSTANCE);
        settings.addProperty("configuration_location","미확인");settings.addProperty("misconfiguration","미확인");
        receipt.addProperty("notice","과거 독립 GET 기록입니다. 현재 재조회가 아닙니다.");
        settings.addProperty("notice","저장된 화면 조사 당시의 조건입니다. 제외 확인은 오설정 확정이나 수정 승인이 아닙니다. 운영 설정·코드 위치는 기록에 없습니다.");
        if(state.has("latest_snapshot")) try {
            Path file=savedFile(root,state,"latest_snapshot");JsonObject snapshot=read(file),target=state.getAsJsonObject("target");
            JsonObject dispatch=originalDispatch(root,state);String original=VocIntake.string(dispatch,"original_order_digest");
            String outcome=OrderResend.outcome(snapshot,target,VocIntake.string(state,"backend_instance"),original);
            VocIntake.require(ReviewLedger.hash(snapshot.getAsJsonObject("origins").get("order").toString()).equals(original),"저장 관측과 원래 조치의 주문 지문 불일치");
            JsonObject merchant=snapshot.getAsJsonObject("origins").getAsJsonObject("merchant");boolean listed=merchant.getAsJsonArray("accepted_orders").contains(target.get("order_id"));
            boolean accepted=outcome.equals("ACCEPTED_VERIFIED");
            VocIntake.require(accepted || (snapshot.get("receipt").isJsonNull() && !listed && !merchant.getAsJsonArray("visible_orders").contains(target.get("order_id"))),"접수 목록·접수증 불일치는 미확인");
            receipt.addProperty("accepted",accepted);receipt.addProperty("visible",merchant.getAsJsonArray("visible_orders").contains(target.get("order_id")));receipt.add("payment_status",snapshot.getAsJsonObject("origins").getAsJsonObject("payment").get("status").deepCopy());receipt.add("observed_at",snapshot.get("observed_at").deepCopy());
            receipt.addProperty("record_location",root.relativize(file)+"#/receipt");
            if(!snapshot.get("receipt").isJsonNull()) for(String key:List.of("receipt_id","order_id","store_id","accepted_at")) receipt.add(key,snapshot.getAsJsonObject("receipt").get(key).deepCopy());
        } catch(Exception invalid) {receipt.addProperty("notice","접수 근거 미확인: 저장 자료의 범위·접수증 연결을 확인하지 못했습니다. 현재 재조회가 아닙니다.");}
        if((state.has("payment_work_id") || state.has("payment_followup")) && state.get("action_id").isJsonNull() && state.has("latest_snapshot")) {
            Path snapshot=savedFile(root,state,"latest_snapshot");
            Path audit=snapshot.resolveSibling("api-audit.json");
            SalesforceConnection.safe(audit);
            receipt=InquiryCloseoutAssessment.verifiedReceipt(root,state,receipt,Set.of(root.relativize(audit).toString()));
            if(!receipt.get("accepted").isJsonNull()) receipt.addProperty("notice","같은 문의의 독립 조회 기록에서 확인한 점포 접수·표시 상태입니다.");
        }
        if(state.has("screen_report")) try {
            Path file=savedFile(root,state,"screen_report");JsonObject report=read(file);DisplayInvestigation.validateRecord(report);
            JsonObject context=report.getAsJsonObject("context");for(String key:List.of("work_id","inquiry_id")) VocIntake.require(context.get(key).equals(state.get(key)),"다른 문의의 설정 근거 금지");
            JsonObject dispatch=originalDispatch(root,state);for(String key:ResendLedger.IDENTITY) VocIntake.require(context.getAsJsonObject("dispatch").get(key).equals(dispatch.get(key)),"설정 근거와 원래 조치 결속 불일치");
            JsonObject response=report.getAsJsonObject("display_response"),data=response.getAsJsonObject("data");
            String code=VocIntake.string(report.getAsJsonObject("analysis"),"diagnostic_code");
            if(Set.of("FILTER_EXCLUSION_CONFIRMED","DISPLAY_QUERY_VISIBLE").contains(code)) {
                settings.add("order_status",data.getAsJsonObject("model").get("status").deepCopy());settings.add("allowed_statuses",data.getAsJsonObject("query").get("statuses").deepCopy());
                settings.addProperty("excluded",code.equals("FILTER_EXCLUSION_CONFIRMED"));settings.add("observed_at",response.get("observed_at").deepCopy());
                settings.addProperty("record_location",root.relativize(file)+"#/display_response/data/query/statuses");
                if(response.has("configuration_origin")) {
                    ConfigurationProvenance.validate(response,root.resolve("display/display.json"));
                    JsonObject origin=response.getAsJsonObject("configuration_origin");
                    settings.addProperty("configuration_location",VocIntake.string(origin,"source_file")+"#"+VocIntake.string(origin,"pointer"));
                    settings.addProperty("configuration_name","가상 플랫폼의 점포 주문 목록 · 상태 조회 조건");
                    settings.addProperty("configuration_version",VocIntake.string(origin,"state_version"));
                    settings.addProperty("query_id",VocIntake.string(origin,"query_id"));
                    settings.add("used_conditions",origin.get("usage").deepCopy());
                    settings.addProperty("code_location","미확인");
                    if(origin.has("implementation_observation") && !origin.get("implementation_observation").isJsonNull()) settings.add("implementation_observation",origin.get("implementation_observation").deepCopy());
                    settings.addProperty("notice","가상 플랫폼의 저장된 화면 조사 당시 서비스가 읽은 설정 원본입니다. 현재 재조회·외부 기업 운영 설정이 아닙니다. 구현 관측은 조사 당시 조건 재평가만 확인하며, 최초 조회 결과 생성 당시 코드가 아닙니다. 실행 클래스 디버그 메타정보는 절대 소스 경로·소스 버전의 확인이 아닙니다. 제외 확인은 오설정 확정이나 수정 승인이 아닙니다.");
                }
            }
        } catch(Exception invalid) {settings.addProperty("notice","설정 근거 미확인: 같은 문의의 검증된 화면 조사 기록을 확인하지 못했습니다. 수정 승인·현재 재조회가 아닙니다.");}
        result.add("receipt",receipt);result.add("settings",settings);return result;
    }
    static JsonObject displayPolicy(Path root,JsonObject state,String reviewer) throws Exception {
        JsonObject stored=state.getAsJsonObject("display_policy"),policy=new JsonObject();
        String status=switch(VocIntake.string(stored,"status")) {
            case "VERIFIED" -> "APPLIED";
            case "DECLINED" -> stored.has("existing_rule") ? "RETAINED" : "FILTER_RETAINED";
            case "POLICY_CONFIRMED" -> "RETAINED";
            case "EXCLUSION_SAVED" -> "EXCLUSION_SAVED";
            case "WAITING_APPROVAL" -> "WAITING_APPROVAL";
            default -> "HELD";
        };
        policy.addProperty("status",status);
        for(String key:List.of("reason","source","evidence","observed_at","request_id","version")) if(stored.has(key)) policy.add(key,stored.get(key).deepCopy());
        policy.addProperty("owner",text(stored,"assignee_label",""));
        String outcome=VocIntake.string(stored,"status");
        String title=switch(outcome) {
            case "VERIFIED" -> "점포 목록에서 주문을 확인했습니다";
            case "POLICY_CONFIRMED" -> "기존 기준에 따라 목록에서 제외됩니다";
            case "DECLINED" -> "승인 담당자가 표시 요청을 반려했습니다";
            case "WAITING_APPROVAL" -> "결제 완료 주문을 어떻게 표시할까요?";
            case "EXCLUSION_SAVED" -> "결제 완료 주문을 목록에서 제외하도록 저장했습니다";
            default -> "표시 기준 처리 상태 확인";
        };
        policy.addProperty("decision",title);
        if(outcome.equals("WAITING_APPROVAL")) policy.addProperty("can_save_exclusion",!stored.has("existing_rule"));
        if(outcome.equals("EXCLUSION_SAVED")) policy.addProperty("reason","이 점포의 다음 결제 완료 주문에도 적용됩니다.");
        if(outcome.equals("VERIFIED")) policy.addProperty("reason",stored.has("decided_by")
            ? "승인된 기준을 적용한 뒤 이 주문의 접수와 표시를 다시 확인했습니다."
            : "이미 승인된 기준을 적용한 뒤 이 주문의 접수와 표시를 다시 확인했습니다.");
        if(outcome.equals("VERIFIED")) policy.addProperty("evidence","적용 전에는 결제 완료 주문이 목록에서 빠져 있었습니다. 적용 후 같은 주문의 접수 기록과 목록 표시를 모두 확인했습니다.");
        if(outcome.equals("DECLINED")) policy.addProperty("reason",status.equals("FILTER_RETAINED")
            ? "승인된 표시 기준이 없어 새 기준을 요청했지만 반려됐습니다. 점포 목록의 필터는 바뀌지 않았습니다."
            : "표시 기준 변경 요청이 반려됐습니다. 결제 완료 주문을 목록에서 제외하는 기존 기준이 계속 적용됩니다.");
        policy.addProperty("can_decide",reviewer!=null && status.equals("WAITING_APPROVAL") && !Files.exists(root.resolve("stop.json")) && DisplayPolicyRouting.canDecide(root,state,reviewer));
        return policy;
    }
    static JsonObject view(Path directory,String reviewer) throws Exception {
        Path root=directory.toAbsolutePath().normalize();JsonObject state=VocWorkflow.load(root);String before=VocWorkflow.digest(root.resolve("state.json"));
        JsonObject input=VocIntake.validateInput(VocIntake.readSmall(root.resolve("input.json"),131072));VocIntake.require(VocWorkflow.digest(root.resolve("input.json")).equals(VocIntake.string(state,"input_digest")),"접수 원문 변경: 화면 표시 보류");
        JsonObject summary=VocWorkflow.show(root),view=new JsonObject(),inquiry=new JsonObject();
        for(String key:List.of("subject","description","source_system","source_record_id")) inquiry.add(key,input.get(key).deepCopy());
        inquiry.addProperty("subject",displaySubject(VocIntake.string(input,"subject"),VocIntake.string(input,"description")));
        for(String key:List.of("workflow_id","inquiry_id","work_id","action_id")) inquiry.add(key,state.get(key).deepCopy());inquiry.add("target",state.get("target").deepCopy());
        JsonObject evidence=evidence(root,state),receipt=evidence.getAsJsonObject("receipt");
        if(summary.has("last_verified_facts")) {JsonObject facts=summary.getAsJsonObject("last_verified_facts");for(String key:List.of("accepted","visible","payment_status","observed_at")) facts.add(key,receipt.get(key).deepCopy());}
        if(state.has("display_policy")) view.add("display_policy",displayPolicy(root,state,reviewer));
        view.add("inquiry",inquiry);view.add("summary",summary);view.add("evidence",evidence);view.addProperty("headline",headline(summary));view.addProperty("observation_notice","마지막 조회 당시의 저장된 기록입니다. 이 화면을 열어 외부 상태를 새로 조회한 것은 아닙니다.");
        JsonArray timeline=new JsonArray();for(JsonElement raw:state.getAsJsonArray("events")) {JsonObject e=raw.getAsJsonObject();String stage=VocIntake.string(e,"stage");if(LABELS.containsKey(stage)) {JsonObject row=new JsonObject();row.addProperty("label",LABELS.get(stage));row.add("at",e.get("at").deepCopy());row.addProperty("stage",stage);timeline.add(row);}}view.add("timeline",timeline);
        JsonObject request=ScreenReview.connected(root) || state.has("review_request")?VocWorkflow.reviewRequest(root,state):null,actions=new JsonObject();boolean waiting=!state.has("display_policy") && VocIntake.string(summary,"status").equals("WAITING_HUMAN") && !NextAction.bool(summary,"stop_requested");
        if(request!=null) {VocWorkflow.reviewPolicy(root,state);if(Set.of("WITHDRAWN","RESUMED").contains(text(request,"status","")))waiting=false;}
        boolean accepted=request!=null && text(request,"acceptance_status","").equals("ACCEPTED"),mine=accepted && reviewer!=null && text(request,"accepted_by","").equals(reviewer);
        actions.addProperty("accept",waiting && !accepted && permitted(root,state,request,reviewer,"ACCEPT_REVIEW"));actions.addProperty("question",waiting && permitted(root,state,request,reviewer,"RESPOND_REVIEW"));actions.addProperty("report",waiting && mine && permitted(root,state,request,reviewer,"RESPOND_REVIEW"));view.add("actions",actions);
        boolean heldNotes=request!=null && !ScreenReview.connected(root) && text(summary,"status","").equals("HELD") && text(summary,"next_action","").equals("CHECK_HELD_HUMAN_REVIEW_EVIDENCE_NO_RETRY") && !NextAction.bool(summary,"stop_requested") && !Set.of("WITHDRAWN","RESUMED").contains(text(request,"status",""));
        boolean respond=(waiting || heldNotes) && permitted(root,state,request,reviewer,"RESPOND_REVIEW");actions.addProperty("question",respond);actions.addProperty("judgement",respond && mine);actions.addProperty("investigate",respond && mine);
        view.addProperty("reviewer",reviewer==null?"읽기 전용":reviewer);view.addProperty("view_revision",ReviewLedger.hash(state.toString()+summary.toString()));
        if(ScreenReview.connected(root)) for(JsonElement raw:read(ScreenReview.journal(root)).getAsJsonArray("events")) {JsonObject e=raw.getAsJsonObject();if(VocIntake.string(e,"type").equals("REPLY_RECEIVED")) {JsonObject data=e.getAsJsonObject("data");if(VocIntake.string(data.getAsJsonObject("reply").getAsJsonArray("items").get(0).getAsJsonObject(),"kind").equals("QUESTION")) {Path p=ScreenReview.evidence(root,VocIntake.string(data,"evidence_directory")).resolve("explanation.json");if(Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)) {JsonObject answer=read(p);answer.add("reply_id",data.getAsJsonObject("reply").get("reply_id").deepCopy());view.add("explanation",answer);}}}}
        if(!ScreenReview.connected(root) && summary.has("review_request"))for(JsonElement raw:summary.getAsJsonObject("review_request").getAsJsonArray("replies")){JsonArray answers=raw.getAsJsonObject().getAsJsonArray("explanations");if(answers!=null && !answers.isEmpty()){JsonObject answer=new JsonObject();Set<String> texts=new LinkedHashSet<>();answer.add("reply_id",raw.getAsJsonObject().get("reply_id").deepCopy());answer.add("question",raw.getAsJsonObject().getAsJsonArray("items").get(0).getAsJsonObject().get("message").deepCopy());answer.addProperty("source","이 문의의 주문·결제 검토 기록");for(JsonElement item:answers)texts.add(VocIntake.string(item.getAsJsonObject(),"explanation"));answer.addProperty("explanation",String.join("\n",texts));view.add("explanation",answer);}}
        VocIntake.require(before.equals(VocWorkflow.digest(root.resolve("state.json"))),"읽는 중 문의 진행 변경: 저장된 기록을 다시 읽어 주세요.");return view;
    }
}
