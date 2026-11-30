import com.google.gson.*;
import java.nio.file.*;
import java.nio.channels.*;
import java.util.*;

/** A local, unsent customer response. Reads only the inquiry's validated projection. */
final class CustomerDraft {
    private CustomerDraft() {}
    static boolean is(JsonObject o,String key,boolean value) {return new JsonPrimitive(value).equals(o.get(key));}
    static String compose(JsonObject v) {
        JsonObject inquiry=v.getAsJsonObject("inquiry"), summary=v.getAsJsonObject("summary"), evidence=v.getAsJsonObject("evidence");
        JsonObject receipt=evidence.getAsJsonObject("receipt"),settings=evidence.getAsJsonObject("settings");
        String order=VocIntake.string(inquiry.getAsJsonObject("target"),"order_id");
        String greeting="안녕하세요. 문의하신 주문("+order+")을 확인했습니다.";
        String status=VocIntake.string(summary,"status");
        String comparison=summary.has("payment_followup")?VocIntake.string(summary.getAsJsonObject("payment_followup"),"outcome"):"";
        if(status.equals("RESULT_UNKNOWN") || Set.of("EVIDENCE_CONFLICT","EVIDENCE_UNAVAILABLE").contains(comparison))
            return greeting+"\n\n점포에서 주문을 받았는지는 아직 확인하지 못했습니다. 중복 접수를 피하기 위해 추가 전송은 보류했습니다.";
        List<String> payment=new ArrayList<>();
        if(summary.has("review_request")) {
            for(JsonElement row:summary.getAsJsonObject("review_request").getAsJsonArray("items")) {
                JsonObject item=row.getAsJsonObject();
                String label=switch(VocIntake.string(item,"item_id")) {
                    case "AMOUNT_REVIEW" -> "주문 금액과 결제 금액이";
                    case "CURRENCY_REVIEW" -> "주문 통화와 결제 통화가";
                    default -> "";
                };
                if(label.isEmpty()) {payment.add("말씀해 주신 결제 내역은 추가 확인이 필요합니다.");continue;}
                payment.add(switch(VocIntake.string(item,"state")) {
                    case "VERIFIED" -> label+" 일치하는 것을 확인했습니다.";
                    case "VERIFICATION_PENDING","REPORTED_PENDING_VERIFICATION" -> label+" 일치하는지는 아직 확인 중입니다.";
                    default -> label+" 달라 두 기록을 더 살펴봐야 합니다.";
                });
            }
        } else if(!summary.has("department_work") && new JsonPrimitive("SUCCEEDED").equals(receipt.get("payment_status"))) payment.add("결제는 정상적으로 완료됐습니다.");
        List<String> progress=new ArrayList<>();
        if(is(receipt,"accepted",true)) progress.add(is(evidence,"delivery_confirmed",true)
            ?"기존 주문을 점포에 다시 전달했고, 점포 기록에서도 접수를 확인했습니다.":"점포 기록에서 주문 접수를 확인했습니다.");
        else if(is(receipt,"accepted",false)) progress.add("확인 당시 점포에는 접수 내역이 없었습니다.");
        else progress.add("점포에서 주문을 받았는지는 아직 확인되지 않았습니다.");
        if(is(receipt,"visible",true) && is(receipt,"accepted",true)) progress.add("마지막으로 확인했을 때 주문이 점포 목록에도 표시됐습니다.");
        else if(is(receipt,"visible",false)) {
            JsonObject policy=v.getAsJsonObject("display_policy");
            String policyStatus=policy==null ? "" : VocIntake.string(policy,"status");
            if(!Set.of("FILTER_RETAINED","RETAINED","EXCLUSION_SAVED").contains(policyStatus)) progress.add("아직 점포 주문 목록에는 보이지 않습니다.");
            if(policy!=null && "WAITING_APPROVAL".equals(VocIntake.string(policy,"status"))) progress.add("결제 완료 주문의 표시 기준을 점포 운영 담당자가 확인하고 있습니다.");
            else if(policyStatus.equals("FILTER_RETAINED")) progress.add("확인했을 때는 점포 목록의 필터에서 결제 완료 상태가 빠져 있어 주문이 보이지 않았습니다.");
            else if(policyStatus.equals("RETAINED") || policyStatus.equals("EXCLUSION_SAVED")) progress.add("이 점포의 표시 기준에 따라 결제 완료 상태인 주문은 목록에 보이지 않습니다.");
            else if(is(settings,"excluded",true) && settings.has("used_conditions")) progress.add("점포 목록의 조회 조건에서 이 주문 상태가 빠져 있어, 표시 설정을 확인해야 합니다.");
        }
        List<String> paragraphs=new ArrayList<>(List.of(greeting));
        if(!payment.isEmpty()) paragraphs.add(String.join(" ",payment));
        paragraphs.add(String.join(" ",progress));
        return String.join("\n\n",paragraphs);
    }
    static boolean allowed(Path root,String actor,JsonObject view) throws Exception {
        if(actor==null)return false;
        JsonObject state=VocWorkflow.load(root),request;
        if(ScreenReview.connected(root)) {
            for(String key:List.of("screen-review-policy.json","screen-review.json","human-request.json"))VocInboxRunner.noLinks(root.resolve(key));
            request=ScreenReview.request(root,state);if(!InquirySummary.permitted(root,state,request,actor,"RESPOND_REVIEW"))return false;
        } else if(state.has("review_request")) {
            Path file=InquirySummary.savedFile(root,state,"work_record"),policyFile=root.resolve("review-policy.json");VocInboxRunner.noLinks(policyFile);
            JsonObject record=Investigator.read(file);WorkLedger.validateRecord(record);
            request=ReviewLedger.request(record,VocIntake.string(state,"work_id"),VocIntake.string(state.getAsJsonObject("review_request"),"request_id"));
            VocIntake.require(request.get("inquiry_id").equals(state.get("inquiry_id")) && record.getAsJsonObject("source_input").equals(Investigator.read(root.resolve("input.json"))),"결제 검토 원문 연결 오류");
            for(String key:List.of("order_id","store_id"))VocIntake.require(request.getAsJsonObject("workflow_policy").get(key).equals(state.getAsJsonObject("target").get(key)),"결제 검토 대상 불일치");
            if(Set.of("WITHDRAWN","RESUMED").contains(VocIntake.string(request,"status")))return false;
            JsonObject policy=Investigator.read(policyFile);ReviewLedger.validatePolicy(policy);
            try{ReviewLedger.reviewer(policy,request,actor,"RESPOND_REVIEW");}catch(IllegalArgumentException denied){return false;}
            if(!mineOrUnassigned(request,actor))return false;
            view.getAsJsonObject("summary").add("review_request",request);
        } else return false;
        if(!mineOrUnassigned(request,actor))return false;
        JsonObject evidence=view.getAsJsonObject("evidence");evidence.addProperty("delivery_confirmed",deliveryConfirmed(root,state,evidence.getAsJsonObject("receipt")));return true;
    }
    private static boolean mineOrUnassigned(JsonObject request,String actor){return request.get("accepted_by").isJsonNull() || new JsonPrimitive(actor).equals(request.get("accepted_by"));}
    private static boolean deliveryConfirmed(Path root,JsonObject state,JsonObject receipt){
        if(!is(receipt,"accepted",true) || !state.has("resend_run"))return false;
        try {
            Path dir=InquirySummary.savedFile(root,state,"resend_run");Path f=dir.resolve("send-response.json"),m=dir.resolve("manifest.json");VocInboxRunner.noLinks(f);VocInboxRunner.noLinks(m);
            JsonObject sent=Investigator.read(f),manifest=Investigator.read(m),entry=InquirySummary.originalDispatch(root,state);
            JsonObject proof=sent.getAsJsonObject("receipt"),checked=entry.getAsJsonObject("verification").getAsJsonObject("receipt");
            return manifest.get("action_id").equals(state.get("action_id")) && WorkLedger.integer(manifest,"send_http_status")==200 && new JsonPrimitive("ACCEPTED").equals(sent.get("status")) && proof.equals(checked) && proof.get("receipt_id").equals(receipt.get("receipt_id"));
        }catch(Exception unavailable){return false;}
    }
    static final class Conflict extends Exception {private static final long serialVersionUID=1L;}
    static final String DIRECTORY="customer-drafts", FILE="versions.json";
    private static JsonObject select(JsonObject from,String... keys) {
        JsonObject out=new JsonObject();for(String key:keys)if(from.has(key))out.add(key,from.get(key));return out;
    }
    static String basis(JsonObject v) {
        // Identify the facts an editor relied on, not every event appended to the inquiry.
        JsonObject s=v.getAsJsonObject("summary"),facts=select(s,"status","next_action","initial_symptom_status","stop_requested","resolved","screen_analysis","error","inquiry_responsible_role","work_responsible_role","customer_response_status","crm_reflection_status");
        if("RUNNING".equals(s.get("status").getAsString()))facts.add("stage",s.get("stage"));
        facts.add("inquiry",v.get("inquiry"));facts.add("evidence",v.get("evidence"));
        if(s.has("human_request"))facts.add("screen_review",select(s.getAsJsonObject("human_request"),"request_id","version","needed_action","acceptance_status","accepted_by","verification_status","hold_reason","last_verification_report"));
        if(s.has("review_request")) {
            JsonObject r=s.getAsJsonObject("review_request"),review=select(r,"request_id","version","status","acceptance_status","accepted_by","observations");JsonArray items=new JsonArray();
            for(JsonElement raw:r.getAsJsonArray("items")) {
                JsonObject item=select(raw.getAsJsonObject(),"item_id","state");
                // A judgement is a note, not new confirmation. A formerly verified result reverting to open still changes the basis.
                if("JUDGEMENT_RECORDED_NOT_VERIFIED".equals(item.get("state").getAsString()))item.addProperty("state","OPEN");
                items.add(item);
            }
            review.add("items",items);if(r.has("latest_verification"))review.add("verification",select(r.getAsJsonObject("latest_verification"),"source_fingerprint","outcomes"));facts.add("payment_review",review);
        }
        return ReviewLedger.hash("customer-v2:"+facts);
    }
    static final class LedgerUnavailable extends Exception {private static final long serialVersionUID=1L; LedgerUnavailable(Exception cause){super(cause);}}
    static JsonArray history(Path root,JsonObject inquiry) throws LedgerUnavailable {
        try{return readHistory(root,inquiry);}catch(Exception invalid){throw new LedgerUnavailable(invalid);}
    }
    private static JsonArray readHistory(Path root,JsonObject inquiry) throws Exception {
        Path dir=root.resolve(DIRECTORY),file=dir.resolve(FILE);VocInboxRunner.noLinks(file);
        if(Files.notExists(dir,LinkOption.NOFOLLOW_LINKS)) return new JsonArray();
        VocIntake.require(Files.isDirectory(dir,LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),"초안 장부를 확인할 수 없습니다.");
        JsonObject log=Investigator.read(file);VocIntake.fields(log,"schema_version","scope","versions","checksum");
        String checksum=VocIntake.string(log,"checksum");log.remove("checksum");
        VocIntake.require(WorkLedger.integer(log,"schema_version")==1 && scope(inquiry).equals(log.get("scope")) && ReviewLedger.hash(log.toString()).equals(checksum),"초안 장부의 문의·지문 불일치");
        JsonArray rows=VocIntake.array(log,"versions");VocIntake.require(!rows.isEmpty() && rows.size()<=100,"초안 버전 수 오류");
        Set<String> ids=new HashSet<>();int sequence=0;
        for(JsonElement raw:rows){JsonObject row=raw.getAsJsonObject();VocIntake.fields(row,"version","basis","suggestion","text","actor","at","save_id");
            VocIntake.require(WorkLedger.integer(row,"version")==++sequence && ids.add(VocIntake.string(row,"save_id")) && VocIntake.string(row,"basis").matches("[0-9a-f]{64}"),"초안 버전 연결 오류");
            java.time.Instant.parse(VocIntake.string(row,"at"));for(String key:List.of("text","suggestion","actor")) VocIntake.string(row,key);
        }return rows;
    }
    static JsonObject scope(JsonObject inquiry){JsonObject o=new JsonObject();for(String k:List.of("workflow_id","inquiry_id","work_id","source_system","source_record_id","target"))o.add(k,inquiry.get(k).deepCopy());return o;}
    static void attach(Path root,String actor,JsonObject view) throws Exception {
        if(!allowed(root,actor,view)) {
            JsonObject summary=view.getAsJsonObject("summary");
            if("READY_FOR_CLOSEOUT".equals(VocIntake.string(summary,"status")) && !is(summary,"stop_requested",true))
                view.addProperty("customer_guidance_draft",compose(view));
            return;
        }
        try {
            view.add("customer_draft",projection(root,view.getAsJsonObject("inquiry"),basis(view),compose(view),
                !is(view.getAsJsonObject("summary"),"stop_requested",true)));
        } catch(LedgerUnavailable invalid) {
            view.addProperty("customer_draft_error","LEDGER_UNAVAILABLE");
        }
    }

    static JsonObject projection(Path root,JsonObject i,String current,String suggestion,boolean editable) throws Exception {
        JsonObject d=new JsonObject();
        JsonArray rows=history(root,i);
        JsonObject last=rows.isEmpty()?null:rows.get(rows.size()-1).getAsJsonObject();boolean stale=last!=null && !VocIntake.string(last,"basis").equals(current);
        d.add("workflow_id",i.get("workflow_id"));d.addProperty("version",rows.size());d.addProperty("basis",current);d.addProperty("suggestion",suggestion);d.addProperty("stale",stale);
        d.addProperty("text",last==null || stale?suggestion:VocIntake.string(last,"text"));d.add("history",rows);d.addProperty("editable",editable);return d;
    }
    static JsonObject save(Path directory,String actor,JsonObject payload) throws Exception {
        return locked(directory,(root,state)->{
            JsonObject view=InquirySummary.view(root,actor),i=view.getAsJsonObject("inquiry");
            VocIntake.require(allowed(root,actor,view),"현재 문의·검토 권한 필요");
            VocWorkflow.active(root,state);
            return saveVersion(root,actor,payload,i,basis(view),compose(view));
        });
    }

    // Callers must hold their workflow lock and verify the current actor before saving.
    static JsonObject saveVersion(Path root,String actor,JsonObject payload,JsonObject i,String current,String suggestion) throws Exception {
        VocIntake.fields(payload,"workflow_id","version","basis","text","save_id");String text=VocIntake.string(payload,"text"),id=VocIntake.string(payload,"save_id"),expected=VocIntake.string(payload,"basis");int version=WorkLedger.integer(payload,"version");
        VocIntake.require(!text.isBlank() && text.length()<=2000 && id.matches("[A-Za-z0-9_-]{1,100}") && expected.matches("[0-9a-f]{64}") && version>=0 && i.get("workflow_id").equals(payload.get("workflow_id")),"초안 요청 형식 오류");
        JsonArray rows=history(root,i);JsonObject ack=new JsonObject();
        for(JsonElement raw:rows){JsonObject row=raw.getAsJsonObject();if(!id.equals(VocIntake.string(row,"save_id")))continue;
            if(WorkLedger.integer(row,"version")!=version+1 || !actor.equals(VocIntake.string(row,"actor")) || !text.equals(VocIntake.string(row,"text")) || !expected.equals(VocIntake.string(row,"basis")))throw new Conflict();
            ack.add("saved_version",row.get("version"));return ack;
        }
        if(rows.size()!=version || !expected.equals(current))throw new Conflict();VocIntake.require(version<100,"초안 버전 한도");
        JsonObject row=new JsonObject();row.addProperty("version",version+1);row.addProperty("basis",expected);row.addProperty("suggestion",suggestion);row.addProperty("text",text);row.addProperty("actor",actor);row.addProperty("at",java.time.Instant.now().toString());row.addProperty("save_id",id);rows.add(row);
        JsonObject log=new JsonObject();log.addProperty("schema_version",1);log.add("scope",scope(i));log.add("versions",rows);log.addProperty("checksum",ReviewLedger.hash(log.toString()));
        Path dir=root.resolve(DIRECTORY);
        if(version==0) publishFirstVersion(dir,log);
        else WorkLifecycle.persist(dir.resolve(FILE),log);
        ack.addProperty("saved_version",version+1);
        return ack;
    }
    private static void publishFirstVersion(Path directory,JsonObject log) throws Exception {
        // The published directory is evidence of prior history. Only expose it with its first complete record.
        Path staging=Files.createTempDirectory(directory.getParent(),".draft-init-");
        try {
            WorkLifecycle.writeNewRecord(staging.resolve(FILE),log);
            Files.move(staging,directory,StandardCopyOption.ATOMIC_MOVE);
        } catch(Exception failure) {
            try {Files.deleteIfExists(staging.resolve(FILE));}
            catch(java.io.IOException cleanup) {failure.addSuppressed(cleanup);}
            try {Files.deleteIfExists(staging);}
            catch(java.io.IOException cleanup) {failure.addSuppressed(cleanup);}
            throw failure;
        }
    }
    private static JsonObject locked(Path root,ScreenReview.Operation op) throws Exception {
        if(ScreenReview.connected(root))return ScreenReview.locked(root,op);
        JsonObject state=VocWorkflow.load(root);VocIntake.require(state.has("review_request"),"현재 연결된 검토 요청 필요");
        Path flowLock=root.resolve(".workflow.lock"),workLock=InquirySummary.savedFile(root,state,"work_record").resolveSibling(".store.lock");
        VocInboxRunner.noLinks(flowLock);VocInboxRunner.noLinks(workLock);
        try(FileChannel f=FileChannel.open(flowLock,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock a=WorkLedger.acquire(f);
            FileChannel w=FileChannel.open(workLock,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock b=WorkLedger.acquire(w)) {
            JsonObject current=VocWorkflow.load(root);VocIntake.require(a.isValid() && b.isValid() && state.get("work_record").equals(current.get("work_record")),"검토 잠금·업무 결속 오류");return op.apply(root,current);
        }
    }
}
