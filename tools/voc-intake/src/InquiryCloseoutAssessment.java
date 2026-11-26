import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Read-only assessment of saved observations; never authorizes or executes closeout. */
public final class InquiryCloseoutAssessment {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {
            out.println("사용법: bash tools/voc-intake/closeout-assessment.sh show --workflow-dir <저장 문의> --workflow-id <WF-id> [--crm-scope <기존 Scope.json> --crm-registry <고정 장부> --crm-policy <원래 고정 정책.json>]\nCRM 옵션은 셋 모두 명시해야 합니다. 저장된 관측만 읽으며 업무 실행·외부 재조회·고객 발송·Case 종결은 하지 않습니다.");return 0;
        }
        try {
            VocIntake.require((args.length==5 || args.length==11) && args[0].equals("show"),"전용 읽기 명령만 허용");
            Map<String,String> options=new HashMap<>();
            Set<String> allowed=args.length==5?Set.of("--workflow-dir","--workflow-id"):Set.of("--workflow-dir","--workflow-id","--crm-scope","--crm-registry","--crm-policy");
            for(int i=1;i<args.length;i+=2) VocIntake.require(allowed.contains(args[i]) && options.putIfAbsent(args[i],args[i+1])==null,"옵션 오류");
            VocIntake.require(options.keySet().equals(allowed),"필수 옵션 필요");
            CrmRead crm=args.length==5?null:new CrmRead(Path.of(options.get("--crm-scope")),Path.of(options.get("--crm-registry")),Path.of(options.get("--crm-policy")));
            JsonObject result=assess(Path.of(options.get("--workflow-dir")),options.get("--workflow-id"),()->{},crm);
            out.println(VocIntake.JSON.toJson(result));return 0;
        } catch(Exception denied) {
            // Do not echo source text, policy, arbitrary paths or earlier successful views.
            err.println("완료판단 읽기 보류: 문의 식별·현재 읽기 권한·증거 무결성·동시 변경을 확인하세요. 외부 행동은 실행하지 않았습니다.");return 1;
        }
    }
    static JsonObject section(String status,String reason,JsonElement at,String next,String... references) {
        JsonObject out=new JsonObject();out.addProperty("status",status);out.addProperty("reason",reason);
        out.add("observed_at",at==null?JsonNull.INSTANCE:at.deepCopy());out.addProperty("next_action",next);
        JsonArray evidence=new JsonArray();for(String reference:references) if(reference!=null && !reference.isBlank()) evidence.add(reference);
        out.add("evidence",evidence);return out;
    }
    /** Explicit host-selected read inputs, never inferred from workflow paths or registry discovery. */
    static final class CrmRead {
        final Path scopeFile,registry;final String scopeDigest;final SalesforceAdapter.Scope scope;
        final SalesforceAdapter.ExecutionPolicy policy;final SalesforceAdapter adapter;
        CrmRead(Path registry,SalesforceAdapter.Scope scope,SalesforceAdapter.ExecutionPolicy policy,SalesforceAdapter adapter) {
            this.scopeFile=null;this.scopeDigest=null;this.registry=registry;this.scope=scope;this.policy=policy;this.adapter=adapter;
        }
        CrmRead(Path scopeFile,Path registry,Path policyFile) throws Exception {
            this.scopeFile=scopeFile.toAbsolutePath().normalize();this.registry=registry.toAbsolutePath().normalize();
            VocIntake.require(scopeFile.toAbsolutePath().equals(this.scopeFile) && registry.toAbsolutePath().equals(this.registry) && policyFile.toAbsolutePath().equals(policyFile.toAbsolutePath().normalize()),"CRM 읽기 경로 정규형 필요");
            SalesforceConnection.safe(this.scopeFile);scopeDigest=VocWorkflow.digest(this.scopeFile);scope=SalesforceCli.scope(this.scopeFile);
            policy=SalesforceAdapter.ExecutionPolicy.load(policyFile,scope,this.registry);
            adapter=new SalesforceAdapter(this.registry,scope,new SalesforceAdapter.Reader() {
                public JsonObject organization() {throw new IllegalStateException("저장 읽기에서 외부 조회 금지");}
                public JsonObject caseRecord(String id) {throw new IllegalStateException("저장 읽기에서 외부 조회 금지");}
            });
        }
        JsonObject projection(Path root) throws Exception {
            if(scopeFile!=null) {SalesforceConnection.safe(scopeFile);VocIntake.require(scopeDigest.equals(VocWorkflow.digest(scopeFile)),"CRM 읽기 Scope 변경");}
            JsonObject view=adapter.readStored(root,policy);String raw=VocIntake.string(view,"reflection_status");
            String status=Set.of("NOT_PREVIEWED","PREVIEW_ONLY","STALE_PREVIEW").contains(raw)?"NOT_REFLECTED":raw;
            String reason=switch(status) {
                case "VERIFIED" -> "같은 문의·현재 결과의 내부 댓글 반영을 저장된 readback 판정으로 확인했습니다. 현재 외부 재조회·고객 발송·Case 종결이 아닙니다.";
                case "STALE_REFLECTION" -> "과거 결과의 반영 기록만 있습니다. 현재 업무 결과의 반영 성공은 아닙니다.";
                case "RESULT_UNKNOWN" -> "원래 CRM 송신 결과가 불명입니다. 업무·응답·댓글을 반복 실행하지 말고 원래 시도를 확인하세요.";
                case "HELD" -> "저장된 CRM 반영 시도가 보류됐습니다. 업무 결과와 별도로 원래 사유·정책·근거를 확인하세요.";
                default -> "연결은 확인했지만 현재 결과의 CRM 반영 확인 기록은 없습니다.";
            };
            Path entry=registry.resolve(scope.key());String digest=ReviewLedger.hash(view.getAsJsonObject("business_result").toString());
            Path record=entry.resolve("policy-reflections").resolve(digest).resolve("reflection.json");
            JsonObject out=section(status,reason,null,status.equals("VERIFIED")?"확인된 CRM 기록과 남은 고객 안내·종료 조건을 구분":"원래 저장 반영과 남은 확인 책임 점검; 업무·송신 자동 반복 금지",Files.isRegularFile(record,LinkOption.NOFOLLOW_LINKS)?record.toString():entry.resolve("binding.json").toString());
            if(status.equals("STALE_REFLECTION")) out.add("evidence",view.getAsJsonArray("validated_past_reflection_files").deepCopy());
            out.addProperty("source_case_id",scope.caseId());out.add("reflection_matches_current_result",view.get("reflection_matches_current_result").deepCopy());
            out.addProperty("business_result_digest",digest);out.addProperty("observation_notice","저장 readback 판정입니다. readback 자체의 조회시각 필드가 없어 observed_at은 null입니다. 파일 mtime을 외부 관측시각으로 사용하지 않습니다.");
            for(String key:List.of("reflection_transport_scope","actual_salesforce_write_status")) if(view.has(key)) out.add(key,view.get(key).deepCopy());
            if(scopeFile!=null) VocIntake.require(scopeDigest.equals(VocWorkflow.digest(scopeFile)),"CRM 읽는 중 Scope 변경");return out;
        }
    }
    static JsonElement lastEvent(JsonObject state) {
        JsonArray events=state.getAsJsonArray("events");return events.isEmpty()?JsonNull.INSTANCE:events.get(events.size()-1).getAsJsonObject().get("at");
    }
    static boolean isTrue(JsonObject object,String key) {return new JsonPrimitive(true).equals(object.get(key));}
    static boolean isFalse(JsonObject object,String key) {return new JsonPrimitive(false).equals(object.get(key));}
    /** Conservative local consistency guard, not a signed audit or OS security sandbox. */
    static Map<String,String> fingerprint(Path root) throws Exception {
        SalesforceConnection.safe(root);Map<String,String> out=new TreeMap<>();long bytes=0;int count=0;
        try(var paths=Files.walk(root)) {
            for(Path file:paths.toList()) {
                var a=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                VocIntake.require(++count<=8192,"문의 파일 수 한도");
                // Draft-only corruption is quarantined by CustomerDraft.history, not an inquiry READ failure.
                // Walk never follows links; retain metadata without opening a linked/unsupported/oversized draft.
                if(root.relativize(file).startsWith(CustomerDraft.DIRECTORY) && ((!a.isRegularFile() && !a.isDirectory()) || (a.isRegularFile() && a.size()>1048576))) {
                    out.put(root.relativize(file).toString(),a.fileKey()+":"+a.lastModifiedTime()+":"+a.size()+":QUARANTINED");continue;
                }
                SalesforceConnection.safe(file);
                if(a.isDirectory()) {out.put(root.relativize(file).toString()+"/",a.fileKey()+":"+a.lastModifiedTime());continue;}
                VocIntake.require(a.isRegularFile() && a.size()<=VocWorkflow.evidenceFileLimit(root,file) && (bytes+=a.size())<=134217728,"문의 증거 파일 범위·크기 오류");
                byte[] data=Files.readAllBytes(file);var b=Files.readAttributes(file,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                VocIntake.require(Objects.equals(a.fileKey(),b.fileKey()) && a.size()==data.length && a.lastModifiedTime().equals(b.lastModifiedTime()),"읽는 중 증거 변경");
                out.put(root.relativize(file).toString(),a.fileKey()+":"+a.lastModifiedTime()+":"+HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(data)));
            }
        }return out;
    }
    static void references(Path root,JsonObject state) throws Exception {
        for(String key:List.of("work_record","classification_run","investigation_run","latest_snapshot","human_request","screen_report"))
            if(state.has(key) && !state.get(key).isJsonNull()) InquirySummary.savedFile(root,state,key);
        if(state.has("human_request")) {
            JsonObject r=Investigator.read(InquirySummary.savedFile(root,state,"human_request"));
            for(String key:List.of("workflow_id","inquiry_id","work_id","action_id")) VocIntake.require(Objects.equals(r.get(key),state.get(key)),"사람 요청의 문의 결속 불일치");
            for(String key:List.of("evidence_record","source_evidence")) if(r.has(key)) InquirySummary.savedFile(root,r,key);
        }
        if(ScreenReview.connected(root)) {
            ScreenReview.policy(root,state,"READ_SCREEN_REVIEW");
            JsonObject log=Investigator.read(ScreenReview.journal(root));
            for(JsonElement raw:log.getAsJsonArray("events")) {
                JsonObject data=raw.getAsJsonObject().getAsJsonObject("data");
                for(String key:List.of("evidence_directory","report_file")) if(data.has(key)) InquirySummary.savedFile(root,data,key);
                if(data.has("report_file")) {
                    JsonObject report=Investigator.read(InquirySummary.savedFile(root,data,"report_file"));DisplayInvestigation.validateRecord(report);
                    for(String key:List.of("inquiry_id","work_id")) VocIntake.require(report.getAsJsonObject("context").get(key).equals(state.get(key)),"다른 문의 검증 보고서 거부");
                    JsonObject original=InquirySummary.originalDispatch(root,state);
                    for(String key:ResendLedger.IDENTITY) VocIntake.require(Objects.equals(report.getAsJsonObject("context").getAsJsonObject("dispatch").get(key),original.get(key)),"원래 조치와 검증 보고서 결속 불일치");
                }
            }
        }
    }
    static JsonObject verifiedReceipt(Path root,JsonObject state,JsonObject projected,Set<String> files) {
        JsonObject receipt=projected.deepCopy();
        try {
            Path file=InquirySummary.savedFile(root,state,"latest_snapshot");JsonObject snapshot=Investigator.read(file);
            OrderResend.validateSnapshot(new SyntheticOrderService.Reply(200,snapshot),state.getAsJsonObject("target"),VocIntake.string(state,"backend_instance"));
            boolean recorded=false;
            for(String name:files) if(name.startsWith("runs/") && name.endsWith("api-audit.json")) {
                JsonElement saved=JsonParser.parseString(VocIntake.readSmall(root.resolve(name),131072));
                if(!saved.isJsonObject()) continue; // Legacy origin-probe audit is a different array contract.
                JsonObject audit=saved.getAsJsonObject();
                for(JsonElement raw:audit.getAsJsonArray("events")) {
                    JsonObject event=raw.getAsJsonObject();
                    if(new JsonPrimitive("GET").equals(event.get("method")) && new JsonPrimitive(200).equals(event.get("http_status")) && snapshot.equals(event.get("response"))) recorded=true;
                }
            }
            VocIntake.require(recorded,"저장 snapshot과 같은 문의의 독립 GET 감사 응답 불일치");
            if(state.get("action_id").isJsonNull()) {
                // No resend: bind to the original investigation projection, not to the proof itself.
                Path original=root.resolve("investigation-origins.json");
                VocIntake.require(VocWorkflow.digest(original).equals(VocIntake.string(state,"projection_digest")),"최초 조사 원본 지문 불일치");
                JsonObject origins=Investigator.read(original);
                VocIntake.require(origins.get("order").equals(snapshot.getAsJsonObject("origins").get("order")),"최초 주문과 다른 관측 거부");
                JsonObject merchant=snapshot.getAsJsonObject("origins").getAsJsonObject("merchant"),target=state.getAsJsonObject("target");
                VocIntake.require(merchant.get("store_id").equals(target.get("store_id")),"점포 연결 불일치");
                receipt.addProperty("accepted",merchant.getAsJsonArray("accepted_orders").contains(target.get("order_id")));
                receipt.addProperty("visible",merchant.getAsJsonArray("visible_orders").contains(target.get("order_id")));
                receipt.add("observed_at",snapshot.get("observed_at").deepCopy());receipt.addProperty("record_location",root.relativize(file).toString()+"#/origins/merchant");
            }
            if(!receipt.get("accepted").isJsonNull()) receipt.addProperty("record_location",root.relativize(file).toString()+"#/origins/merchant");
        } catch(Exception invalid) {
            for(String key:List.of("accepted","visible","observed_at","receipt_id","record_location")) receipt.add(key,JsonNull.INSTANCE);
        }return receipt;
    }
    static JsonObject paymentRequest(Path root,JsonObject state,JsonObject record) throws Exception {
        WorkLedger.validateRecord(record);String workId=VocIntake.string(state,"work_id");
        JsonObject saved=state.getAsJsonObject("review_request"),request=ReviewLedger.request(record,workId,VocIntake.string(saved,"request_id"));
        VocIntake.require(record.get("inquiry_id").equals(state.get("inquiry_id")),"검토 장부의 문의 불일치");
        for(String key:List.of("request_id","work_id","inquiry_id","decision_event_id","scope","requested_role"))
            VocIntake.require(Objects.equals(request.get(key),saved.get(key)),"현재 금액 검토와 원래 요청 결속 불일치");
        VocIntake.require(request.get("work_id").equals(state.get("work_id")) && request.get("inquiry_id").equals(state.get("inquiry_id")),"현재 금액 검토의 문의·업무 불일치");
        JsonObject workflow=request.getAsJsonObject("workflow_policy"),target=state.getAsJsonObject("target");
        for(String key:List.of("order_id","store_id")) VocIntake.require(Objects.equals(workflow.get(key),target.get(key)),"금액 검토의 주문·점포 불일치");
        JsonObject currentReadPolicy=Investigator.read(root.resolve("read-policy.json"));
        for(String key:List.of("order_id","store_id")) VocIntake.require(Objects.equals(currentReadPolicy.get(key),target.get(key)) && Objects.equals(currentReadPolicy.get(key),workflow.get(key)),"현재 금액 검토 조회 정책의 주문·점포 범위 불일치");
        WorkLifecycle.validatePolicy(record,workId,currentReadPolicy);
        JsonObject policy=Investigator.read(root.resolve("review-policy.json"));ReviewLedger.validatePolicy(policy);
        // Same stored-history service-read rule as HumanReview.show; CREATE/VERIFY is not a new read grant.
        VocIntake.require(policy.get("service_actor").equals(state.get("actor")) && !NextAction.strings(policy,"service_permissions").isEmpty(),"현재 금액 검토 조회 권한 없음");
        return request;
    }
    static JsonElement paymentEventAt(JsonObject record,String workId,String requestId,String itemId) {
        JsonElement at=JsonNull.INSTANCE;
        for(JsonElement raw:record.getAsJsonArray("progress_events")) {
            JsonObject event=raw.getAsJsonObject(),data=event.getAsJsonObject("data");String type=VocIntake.string(event,"type");
            if(!event.get("work_id").equals(new JsonPrimitive(workId)) || !(ReviewLedger.EVENTS.contains(type) || type.equals("RESUME_AFTER_REVIEW"))) continue;
            JsonElement id=type.equals("HUMAN_REVIEW_CREATED")?data.getAsJsonObject("request").get("request_id"):data.get("request_id");
            if(!new JsonPrimitive(requestId).equals(id)) continue;
            boolean relevant=itemId==null || !Set.of("HUMAN_REPLY_RECEIVED","HUMAN_REPLY_VERIFIED").contains(type);
            if(itemId!=null && type.equals("HUMAN_REPLY_RECEIVED")) for(JsonElement item:data.getAsJsonObject("reply").getAsJsonArray("items")) relevant |= new JsonPrimitive(itemId).equals(item.getAsJsonObject().get("item_id"));
            if(itemId!=null && type.equals("HUMAN_REPLY_VERIFIED")) for(JsonElement item:data.getAsJsonArray("outcomes")) relevant |= new JsonPrimitive(itemId).equals(item.getAsJsonObject().get("item_id"));
            if(relevant) at=event.get("at").deepCopy();
        }return at;
    }
    static String paymentNext(JsonObject request,String itemState) {
        String status=VocIntake.string(request,"status");
        if(status.equals("WITHDRAWN")) return "REVIEW_WITHDRAWN_CHECK_REMAINING_WORK";
        if(status.equals("RESUMED")) return "REVIEW_RESUMED_CHECK_CURRENT_WORK";
        if(status.equals("READY_TO_RESUME")) return "REVIEW_VERIFIED_CHECK_READ_ONLY_RESUMPTION";
        if(itemState!=null) return switch(itemState) {
            case "VERIFIED" -> "VERIFIED_NO_REPEAT_REVIEW";
            case "REPORTED_PENDING_VERIFICATION","VERIFICATION_PENDING" -> "CHECK_REVIEW_VERIFICATION_EVIDENCE";
            case "NEEDS_MORE_INVESTIGATION" -> "CHECK_REQUESTED_INVESTIGATION";
            case "JUDGEMENT_RECORDED_NOT_VERIFIED" -> "CHECK_JUDGEMENT_AND_UNVERIFIED_CONDITIONS";
            default -> "CHECK_REMAINING_REVIEW_ITEMS";
        };
        if(status.equals("VERIFICATION_PENDING")) return "CHECK_REVIEW_VERIFICATION_EVIDENCE";
        if(status.equals("PARTIALLY_VERIFIED")) return "CHECK_REMAINING_REVIEW_ITEMS";
        return InquirySummary.text(request,"acceptance_status","").equals("ACCEPTED")?"COMPLETE_REQUESTED_REVIEW_ITEMS":"ACCEPT_REQUESTED_REVIEW";
    }
    static JsonObject paymentHuman(Path root,JsonObject state) throws Exception {
        Path work=InquirySummary.savedFile(root,state,"work_record");JsonObject record=Investigator.read(work),request=paymentRequest(root,state,record);
        String status=VocIntake.string(request,"status"),workId=VocIntake.string(state,"work_id"),id=VocIntake.string(request,"request_id");
        String reason=status.equals("WITHDRAWN")?VocIntake.string(request,"withdrawal_reason"):status.equals("VERIFICATION_PENDING")?"완료보고 수신·항목별 원본 검증 대기입니다. 저장된 항목 상태와 검증 근거를 확인하세요.":VocIntake.string(request,"needed_action");
        JsonObject out=section(status.equals("OPEN") && InquirySummary.text(request,"acceptance_status","").equals("ACCEPTED")?"ACCEPTED":status,reason,paymentEventAt(record,workId,id,null),paymentNext(request,null),root.relativize(work)+"#/progress_events");
        out.addProperty("request_status",status);
        for(String key:List.of("request_id","version","work_id","inquiry_id","requested_role","acceptance_status","accepted_by","items")) out.add(key,request.get(key).deepCopy());
        JsonArray actions=new JsonArray();for(JsonElement raw:request.getAsJsonArray("items")) {
            JsonObject item=raw.getAsJsonObject(),action=new JsonObject();action.add("item_id",item.get("item_id").deepCopy());action.add("state",item.get("state").deepCopy());
            action.add("observed_at",paymentEventAt(record,workId,id,VocIntake.string(item,"item_id")));action.addProperty("next_action",paymentNext(request,VocIntake.string(item,"state")));
            if(item.has("reason")) action.add("reason",item.get("reason").deepCopy());actions.add(action);
        }out.add("item_actions",actions);return out;
    }
    static JsonObject screenHuman(Path root,JsonObject state,JsonObject summary,JsonObject request) throws Exception {
        String status=InquirySummary.text(request,"verification_status","OPEN"),reason=InquirySummary.text(request,"explanation","요청된 범위의 검토 상태입니다."),next=InquirySummary.text(summary,"next_action",InquirySummary.text(request,"needed_action","요청된 항목만 확인"));
        if(status.equals("PENDING")) {reason=InquirySummary.text(request,"hold_reason","완료보고 수신·검증 대기입니다. 현재 검증 근거를 확인하세요.");next="CHECK_HELD_SCREEN_REVIEW_EVIDENCE";}
        if(status.equals("VERIFIED")) {reason="저장된 독립 검증에서 해당 검토 범위를 확인했습니다. 검토 재요청이나 전체 문의 종결이 아닙니다.";next="CHECK_VERIFIED_REVIEW_AND_REMAINING_CLOSEOUT";}
        JsonElement at=lastEvent(state);if(ScreenReview.connected(root)) {JsonArray events=Investigator.read(ScreenReview.journal(root)).getAsJsonArray("events");if(!events.isEmpty()) at=events.get(events.size()-1).getAsJsonObject().get("at");}
        JsonObject out=section(status,reason,at,next,root.relativize(InquirySummary.savedFile(root,state,"human_request")).toString());
        if(ScreenReview.connected(root)) out.getAsJsonArray("evidence").add("screen-review.json");
        for(String key:List.of("request_id","version","work_id","inquiry_id","acceptance_status","accepted_by","requested_role","items")) if(request.has(key)) out.add(key,request.get(key).deepCopy());
        if(status.equals("PENDING") && request.has("hold_reason")) out.add("hold_reason",request.get("hold_reason").deepCopy());
        return out;
    }
    static JsonObject assess(Path directory,String workflowId) throws Exception {return assess(directory,workflowId,()->{});}
    /** Package-local deterministic read-boundary test seam; never exposed as CLI input. */
    static JsonObject assess(Path directory,String workflowId,VisibilityFollowup.Step beforeReturn) throws Exception {
        return assess(directory,workflowId,beforeReturn,null);
    }
    static JsonObject assess(Path directory,String workflowId,VisibilityFollowup.Step beforeReturn,CrmRead crm) throws Exception {
        return assess(directory,workflowId,beforeReturn,crm,null);
    }
    static JsonObject draftSection(JsonObject view) {
        JsonObject draft=view.getAsJsonObject("customer_draft");
        if(draft==null) return section("UNAVAILABLE",view.has("customer_draft_error")?"초안 장부를 확인하지 못해 초안만 열람·저장을 중지했습니다.":"현재 신원·권한에서는 고객 초안을 열람할 수 없습니다. 초안 부재나 미작성이라는 판단이 아닙니다.",null,"현재 초안 권한·장부 확인; 문의 조회와 기존 응답은 별도");
        int version=WorkLedger.integer(draft,"version");boolean stale=NextAction.bool(draft,"stale");JsonArray history=draft.getAsJsonArray("history");
        JsonObject out=section(version==0?"UNSAVED":stale?"REVIEW_REQUIRED":"SAVED",version==0?"확인된 기록으로 작성한 문장이며 아직 저장 전입니다.":stale?"저장 이후 근거 사실이 바뀌어 이전 문장의 재검토가 필요합니다.":"현재 근거와 연결된 초안 저장본입니다. 저장은 검토 승인·고객 발송·문의 해결이 아닙니다.",history.isEmpty()?null:history.get(history.size()-1).getAsJsonObject().get("at"),"현재 근거의 안내 문장 검토·필요한 수정 저장; 고객 발송은 별도",version==0?null:CustomerDraft.DIRECTORY+"/"+CustomerDraft.FILE+"#/versions/"+(version-1));
        out.addProperty("version",version);out.addProperty("stale",stale);out.add("editable",draft.get("editable").deepCopy());out.addProperty("review_approval","NOT_RECORDED");return out;
    }
    static JsonObject assess(Path directory,String workflowId,VisibilityFollowup.Step beforeReturn,CrmRead crm,String reviewer) throws Exception {
        Path absolute=directory.toAbsolutePath();VocIntake.require(absolute.equals(absolute.normalize()),"문의 경로 정규형 필요");
        Path root=absolute.normalize();SalesforceConnection.safe(root);SalesforceConnection.safe(root.resolve("state.json"));SalesforceConnection.safe(root.resolve("safety-policy.json"));
        VocIntake.require(workflowId!=null && workflowId.matches("WF-[0-9a-f-]{36}"),"문의 식별 형식 오류");
        JsonObject state=VocWorkflow.load(root);VocIntake.require(state.get("workflow_id").equals(new JsonPrimitive(workflowId)),"문의 식별 불일치");
        Map<String,String> before=fingerprint(root);
        VocIntake.require(VocWorkflow.load(root).equals(state) && VocWorkflow.digest(root.resolve("config.json")).equals(VocIntake.string(state,"config_digest")),"문의 진행·최초 통합 설정 변경");
        references(root,state);JsonObject view=InquirySummary.view(root,reviewer);CustomerDraft.attach(root,reviewer,view);
        JsonObject summary=view.getAsJsonObject("summary"),receipt=verifiedReceipt(root,state,view.getAsJsonObject("evidence").getAsJsonObject("receipt"),before.keySet());
        String status=VocIntake.string(summary,"status");boolean stopped=NextAction.bool(summary,"stop_requested") || status.equals("STOPPED");
        JsonElement at=lastEvent(state),observed=receipt.get("observed_at");
        JsonObject result=new JsonObject();result.addProperty("schema_version",1);result.addProperty("assessment_scope","SAVED_SYNTHETIC_SINGLE_INQUIRY");
        result.add("identity",view.getAsJsonObject("inquiry").deepCopy());result.addProperty("assessed_at",Instant.now().toString());
        result.addProperty("observation_notice","저장된 관측의 판단입니다. 현재 외부 재조회·실제 직원 인증·종료 허가가 아닙니다.");
        result.addProperty("overall_success",false);result.addProperty("closeout_decision","NOT_DETERMINED");
        String symptom="UNKNOWN",reason="같은 문의의 접수·표시 근거가 부족하거나 검증되지 않았습니다.";
        if(!stopped && !Set.of("HELD","RESULT_UNKNOWN","RUNNING").contains(status)) {
            if(isTrue(receipt,"accepted") && isTrue(receipt,"visible")) {symptom="RESOLVED";reason="저장된 독립 관측에서 해당 주문의 접수와 표시를 확인했습니다. 전체 문의 종료는 아닙니다.";}
            else if(isFalse(receipt,"visible")) {symptom="UNRESOLVED";reason="저장된 독립 관측에서 최초 증상인 주문 미표시가 남아 있습니다.";}
        }
        result.add("symptom",section(symptom,reason,observed,"RESOLVED".equals(symptom)?"확인된 범위만 고객 안내·CRM·종료 판단에 연결":"권한 있는 기존 검증 경로에서 최초 증상 확인; 무조건 재송신 금지",InquirySummary.text(receipt,"record_location","")));
        result.add("automatic_work",section(stopped?"STOPPED":status,"개별 자동 처리 진행이며 전체 해결 상태가 아닙니다. 단계 이력은 저장 당시 진행이며 현재 증거 검증과 구분합니다.",at,InquirySummary.text(summary,"next_action","저장된 단계·근거 확인"),"state.json#/events"));
        result.getAsJsonObject("automatic_work").add("recorded_progress",view.get("timeline").deepCopy());
        JsonObject request=summary.has("human_request")?summary.getAsJsonObject("human_request"):null;
        result.add("human_work",request!=null?screenHuman(root,state,summary,request):state.has("review_request")?paymentHuman(root,state):section("NOT_RECORDED","사람 요청·인수의 확인 범위는 저장된 기록에 한정합니다.",at,"필요한 사람 작업 여부 확인; 새 필수 승인 추가 아님","state.json"));
        result.getAsJsonObject("human_work").add("inquiry_responsible_role",summary.get("inquiry_responsible_role").deepCopy());
        result.getAsJsonObject("human_work").add("work_responsible_role",summary.get("work_responsible_role").deepCopy());

        String external=status.equals("RESULT_UNKNOWN")?"RESULT_UNKNOWN":status.equals("WAITING_EXTERNAL")?"WAITING_EXTERNAL":"NOT_FULLY_ASSESSED";
        result.add("external_work",section(external,"이미 보낸 조치의 확인 책임과 다른 외부 작업을 별도로 유지합니다. 기록 부재는 남은 일 없음의 증거가 아닙니다.",at,external.equals("RESULT_UNKNOWN")?"원래 시도와 외부 결과의 허용된 확인; POST 반복 금지":"기존 다음 행동·외부 작업의 남은 책임 확인","state.json#/action_id","state.json#/next_action"));
        result.add("customer_draft",draftSection(view));
        result.add("customer_delivery",section("UNKNOWN","명시적인 고객 발송·미발송 기록이 연결되지 않았습니다. 기존 요약 기본값은 발송 근거가 아닙니다.",null,"권한 있는 고객 안내 기록 확인; 이 명령은 발송하지 않음"));
        result.add("crm_reflection",section("NOT_CONNECTED","명시 CRM 읽기 설정이 연결되지 않았습니다. 실제 CRM에 반영 기록이 없다는 단정이 아닙니다.",null,"필요하면 같은 문의의 기존 Scope·장부·고정 정책을 명시; 업무·응답 재실행 금지"));
        result.add("case_closeout",section("UNKNOWN","Case 종결 관측·성공/비성공 종료 정책이 연결되지 않았습니다. READY_FOR_CLOSEOUT·내부 댓글 VERIFIED·수신 completed는 종결이 아닙니다.",null,"승인된 종료 정책·Case 상태·남은 외부 책임 확인; 자동 종결 금지"));
        beforeReturn.run();VocIntake.require(VocWorkflow.load(root).equals(state),"읽는 중 문의 진행 변경");if(ScreenReview.connected(root)) ScreenReview.request(root,state);
        if(state.has("review_request")) paymentRequest(root,state,Investigator.read(InquirySummary.savedFile(root,state,"work_record")));
        if(crm!=null) result.add("crm_reflection",crm.projection(root));
        VocIntake.require(before.equals(fingerprint(root)),"읽는 중 문의·근거·권한 변경: 과거 내용 노출 보류");
        return result;
    }
}
