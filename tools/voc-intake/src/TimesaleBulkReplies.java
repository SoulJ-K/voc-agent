import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Frozen review manifests and one worker; original workflow remains the only public-reply store. */
final class TimesaleBulkReplies implements AutoCloseable {
    private static final class BodyTooLong extends IllegalArgumentException {
        private static final long serialVersionUID=1L;
        BodyTooLong(){super("상품별 최종 답변이 2000자를 넘습니다. 공통 문구를 줄여 주세요.");}
    }
    static final String OPENING="안녕하세요. 문의하신 타임세일 할인 적용을 확인했습니다.";
    static final String CLOSING="결제 전 최종 금액을 다시 확인해 주세요. 계속 다른 금액이 표시되면 해당 화면과 함께 알려 주세요.";
    interface Host {
        Object monitor();
        JsonObject context() throws Exception;
        JsonObject candidate(String identity) throws Exception;
        JsonArray replies(String identity) throws Exception;
        JsonObject register(JsonObject frozenEntry) throws Exception;
        default boolean batchRegistration(){return false;}
        default void registerBatch(JsonArray entries)throws Exception{throw new IllegalArgumentException("묶음 게시 연결이 필요합니다.");}
    }
    private final Host host;
    private final Path directory,pointer;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private JsonObject batch;
    private boolean scheduled,closed,storageFailed;
    TimesaleBulkReplies(Path root,Host host)throws Exception {
        this.host=Objects.requireNonNull(host);directory=root.resolve("timesale-bulk-replies");pointer=root.resolve("timesale-bulk-current.json");
        VocInboxRunner.noLinks(directory);VocInboxRunner.noLinks(pointer);
        if(Files.exists(pointer)){
            var current=TimesaleStateStore.read(pointer);String id=uuid(text(current,"batch_id"));
            batch=TimesaleStateStore.read(manifest(id));verifyFingerprint();
            if("RUNNING".equals(text(batch,"state"))){
                batch.addProperty("state","INTERRUPTED");batch.addProperty("completed_at","");
                batch.addProperty("last_error","종료 전 등록 결과를 모두 확인하지 못했습니다. 같은 일괄 작업에서 명시적으로 재확인해 주세요.");
                recount();save();
            }
        }
    }
    static JsonObject defaults(){return ResolutionWorkflow.json("opening",OPENING,"closing",CLOSING);}
    JsonElement view(){synchronized(host.monitor()){return batch==null?JsonNull.INSTANCE:batch.deepCopy();}}
    private static String text(JsonObject o,String key){return VocIntake.string(o,key);}
    private static String optional(JsonObject o,String key){return o.has(key)&&!o.get(key).isJsonNull()?o.get(key).getAsString():"";}
    private static String uuid(String value){VocIntake.require(UUID.fromString(value).toString().equals(value),"일괄 작업 식별자를 확인해 주세요.");return value;}
    private Path manifest(String id){return directory.resolve(uuid(id)+".json");}
    private void healthy(){VocIntake.require(!closed&&!storageFailed,"일괄 작업이 종료되었거나 저장 확인이 필요합니다. 새 등록을 보류합니다.");}
    private void save()throws Exception {
        try{TimesaleStateStore.write(manifest(text(batch,"batch_id")),batch);}catch(Exception failed){storageFailed=true;throw failed;}
    }
    private static String digest(JsonObject value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.toString().getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static JsonObject frozen(JsonObject value){
        var fixed=new JsonObject();
        for(String field:List.of("batch_id","issue_id","rule_version","opening","closing","created_at"))fixed.add(field,value.get(field).deepCopy());
        var entries=new JsonArray();for(var raw:value.getAsJsonArray("entries")){
            var source=raw.getAsJsonObject();var entry=new JsonObject();
            for(String field:List.of("case_identity","request_id","product_id","product_name","amount","body","customer_case_url","basis_fingerprint"))entry.add(field,source.get(field).deepCopy());
            entries.add(entry);
        }
        fixed.add("entries",entries);fixed.add("excluded",value.getAsJsonArray("excluded").deepCopy());return fixed;
    }
    private void verifyFingerprint(){
        VocIntake.require(batch!=null&&digest(frozen(batch)).equals(text(batch,"preview_fingerprint")),"검토한 일괄 답변의 본문 또는 대상이 바뀌었습니다. 새 미리보기가 필요합니다.");
    }
    private void selected(String id,String fingerprint){healthy();uuid(id);verifyFingerprint();
        VocIntake.require(id.equals(text(batch,"batch_id"))&&fingerprint.equals(text(batch,"preview_fingerprint")),"현재 검토한 일괄 작업과 식별자가 다릅니다. 새 미리보기를 확인해 주세요.");}
    private static String fragment(String value){VocIntake.require(value!=null&&!value.isBlank()&&value.strip().length()<=1000,"공통 안내 문구는 각각 1000자 이내로 입력해 주세요.");return value.strip();}
    JsonObject preview(String opening,String closing)throws Exception {synchronized(host.monitor()){
        healthy();VocIntake.require(!scheduled&&(batch==null||!"RUNNING".equals(text(batch,"state"))),"진행 중인 등록을 마친 뒤 새 미리보기를 만들어 주세요.");
        opening=fragment(opening);closing=fragment(closing);var context=host.context();
        var next=ResolutionWorkflow.json("batch_id",UUID.randomUUID().toString(),"issue_id",text(context,"issue_id"),"state","PREVIEW","opening",opening,"closing",closing,"created_at",Instant.now().toString(),"started_at","","completed_at","","last_error","");
        next.add("rule_version",context.get("rule_version").deepCopy());var entries=new JsonArray();var excluded=new JsonArray();int answered=0;
        for(var raw:context.getAsJsonArray("inquiries")){
            var row=raw.getAsJsonObject();String id=text(row,"case_identity"),reason="";
            if(!new JsonPrimitive(true).equals(row.get("matched")))reason=row.get("matched").isJsonNull()?"AI 분류가 아직 확인되지 않았습니다.":"현재 공통 이슈에 연결되지 않은 문의입니다.";
            else if(!"RESOLVED".equals(text(row,"status"))||optional(row,"draft").isBlank())reason="해결 확인과 답변 초안 준비가 아직 끝나지 않았습니다.";
            if(!reason.isEmpty()){excluded.add(ResolutionWorkflow.json("case_identity",id,"reason",reason));continue;}
            try{
                var existing=host.replies(id);
                if(!existing.isEmpty()){answered++;excluded.add(ResolutionWorkflow.json("case_identity",id,"reason","이미 고객 답변이 등록되어 있습니다."));continue;}
                var checked=host.candidate(id);String product=text(checked,"product_name");long amount=checked.get("amount").getAsLong();
                String body=opening+"\n"+product+"의 확인된 할인 후 상품 금액은 "+String.format(Locale.KOREA,"%,d",amount)+"원입니다.\n"+closing;
                if(body.length()>2000)throw new BodyTooLong();
                var entry=ResolutionWorkflow.json("case_identity",uuid(id),"request_id",UUID.randomUUID().toString(),"product_id",text(checked,"product_id"),"product_name",product,"body",body,"customer_case_url",optional(checked,"customer_case_url"),"basis_fingerprint",text(checked,"basis_fingerprint"),"status","PENDING","error","");
                entry.add("amount",checked.get("amount").deepCopy());entries.add(entry);
            }catch(BodyTooLong invalid){throw invalid;}
            catch(IllegalArgumentException invalid){
                excluded.add(ResolutionWorkflow.json("case_identity",id,"reason","현재 원본의 담당 권한·검증 금액·초안 상태를 확인할 수 없어 제외했습니다."));
            }catch(Exception unavailable){excluded.add(ResolutionWorkflow.json("case_identity",id,"reason","현재 문의 원본 또는 상품 금액을 확인할 수 없어 제외했습니다."));}
        }
        next.add("entries",entries);next.add("excluded",excluded);next.addProperty("already_registered_count",answered);next.addProperty("excluded_count",excluded.size());
        next.addProperty("total_count",entries.size());next.addProperty("registered_count",0);next.addProperty("pending_count",entries.size());next.addProperty("held_count",0);
        next.addProperty("preview_fingerprint",digest(frozen(next)));
        VocInboxRunner.noLinks(directory);Files.createDirectories(directory);VocInboxRunner.noLinks(directory);
        TimesaleStateStore.write(manifest(text(next,"batch_id")),next);
        TimesaleStateStore.write(pointer,ResolutionWorkflow.json("batch_id",text(next,"batch_id")));
        batch=next;return batch.deepCopy();
    }}
    static boolean ownReply(JsonArray replies,JsonObject entry){
        for(var raw:replies){var reply=raw.getAsJsonObject();if(text(entry,"request_id").equals(text(reply,"id")))return text(entry,"body").equals(text(reply,"body"));}return false;
    }
    static void candidateMatches(JsonObject candidate,JsonObject entry){
        for(String field:List.of("case_identity","product_id","product_name","amount","basis_fingerprint"))
            VocIntake.require(entry.get(field).equals(candidate.get(field)),"원본 권한 또는 상품 금액이 미리보기와 달라졌습니다. 새 미리보기로 검토해 주세요.");
        VocIntake.require(candidate.getAsJsonArray("public_replies").isEmpty(),"미리보기 이후 다른 고객 답변이 등록되었습니다. 새 미리보기로 검토해 주세요.");
    }
    private void currentIssue()throws Exception {
        var context=host.context();VocIntake.require(batch.get("issue_id").equals(context.get("issue_id"))&&batch.get("rule_version").equals(context.get("rule_version")),"행사 이슈 또는 승인 규칙이 바뀌었습니다. 새 미리보기로 검토해 주세요.");
    }
    private void recount(){
        int registered=0,pending=0,held=0;for(var raw:batch.getAsJsonArray("entries")){String status=text(raw.getAsJsonObject(),"status");
            if(status.equals("REGISTERED"))registered++;else if(status.equals("HELD"))held++;else pending++;}
        batch.addProperty("registered_count",registered);batch.addProperty("pending_count",pending);batch.addProperty("held_count",held);
    }
    private void confirmed(JsonObject entry){entry.addProperty("status","REGISTERED");entry.addProperty("error","");entry.addProperty("registered_at",Instant.now().toString());}
    private void reconcilePending()throws Exception {
        boolean unavailable=false;
        for(var raw:batch.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();if("REGISTERED".equals(text(entry,"status")))continue;
            try{if(ownReply(host.replies(text(entry,"case_identity")),entry))confirmed(entry);}
            catch(Exception failed){unavailable=true;entry.addProperty("error","원본 문의의 답변 등록 결과를 확인할 수 없습니다. 새 미리보기 전에 원본을 확인해 주세요.");}
        }recount();save();
        VocIntake.require(!unavailable,"원본 문의의 기존 등록 결과를 확인할 수 없습니다. 원본 확인 후 다시 검토해 주세요.");
    }
    JsonObject publish(String id,String fingerprint,boolean retry)throws Exception {synchronized(host.monitor()){
        selected(id,fingerprint);String mode=text(batch,"state");
        if(mode.equals("COMPLETED")||mode.equals("RUNNING"))return batch.deepCopy();
        VocIntake.require(retry?Set.of("PARTIAL","INTERRUPTED").contains(mode):mode.equals("PREVIEW"),"보류된 작업은 같은 일괄 작업의 재확인으로 진행해 주세요.");
        VocIntake.require(batch.get("total_count").getAsInt()>0,"현재 미리보기에 등록할 대상이 없습니다.");
        synchronized(ResolutionWorkflow.class){
            // An identical fixed request may already have succeeded even if its response was lost before RUNNING was saved.
            reconcilePending();if(batch.get("registered_count").getAsInt()==batch.get("total_count").getAsInt()){
                batch.addProperty("state","COMPLETED");batch.addProperty("completed_at",Instant.now().toString());save();return batch.deepCopy();}
            currentIssue();
            // Entire fixed target set is checked before any new publication is scheduled.
            for(var raw:batch.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();if(!"REGISTERED".equals(text(entry,"status")))candidateMatches(host.candidate(text(entry,"case_identity")),entry);}
            for(var raw:batch.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();if(!"REGISTERED".equals(text(entry,"status"))){entry.addProperty("status","PENDING");entry.addProperty("error","");}}
            batch.addProperty("state","RUNNING");batch.addProperty("started_at",Instant.now().toString());batch.addProperty("completed_at","");batch.addProperty("last_error","");recount();save();
            scheduled=true;worker.execute(this::run);
        }
        return batch.deepCopy();
    }}
    private void run(){
        try{
            if(host.batchRegistration()){runBatch();return;}
            int index=0;
            while(true){
                synchronized(host.monitor()){
                    if(closed||storageFailed||!"RUNNING".equals(text(batch,"state")))return;
                    if(index>=batch.getAsJsonArray("entries").size())break;
                    var entry=batch.getAsJsonArray("entries").get(index++).getAsJsonObject();if("REGISTERED".equals(text(entry,"status")))continue;
                    try{
                        if(!ownReply(host.replies(text(entry,"case_identity")),entry)){
                            currentIssue();candidateMatches(host.candidate(text(entry,"case_identity")),entry);
                            entry.addProperty("attempted_at",Instant.now().toString());save();
                            host.register(entry.deepCopy());
                        }
                        VocIntake.require(ownReply(host.replies(text(entry,"case_identity")),entry),"원본 문의에서 등록 결과를 확인하지 못했습니다.");confirmed(entry);
                    }catch(Exception failed){
                        boolean found=false;try{found=ownReply(host.replies(text(entry,"case_identity")),entry);}catch(Exception ignored){ /* Unknown remains held. */ }
                        if(found)confirmed(entry);else{entry.addProperty("status","HELD");entry.addProperty("error","현재 원본과 등록 결과를 확인하지 못했습니다. 같은 일괄 작업에서 재확인해 주세요.");entry.addProperty("failure_type",failed.getClass().getSimpleName());}
                    }
                    recount();save();
                }
                // Give waiting HTTP readers a scheduling window between atomic per-case writes.
                try{Thread.sleep(10);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw interrupted;}
            }
            synchronized(host.monitor()){
                if(closed||storageFailed)return;recount();boolean complete=batch.get("registered_count").getAsInt()==batch.get("total_count").getAsInt();
                batch.addProperty("state",complete?"COMPLETED":"PARTIAL");batch.addProperty("completed_at",complete?Instant.now().toString():"");save();
            }
        }catch(Exception failure){synchronized(host.monitor()){
            if(!closed){batch.addProperty("state","INTERRUPTED");batch.addProperty("completed_at","");batch.addProperty("last_error","진행 기록의 저장을 확인하지 못해 추가 등록을 멈췄습니다.");try{if(!storageFailed)save();}catch(Exception ignored){storageFailed=true;}}
        }}finally{synchronized(host.monitor()){scheduled=false;}}
    }
    private void runBatch()throws Exception {synchronized(host.monitor()){
        if(closed||storageFailed||!"RUNNING".equals(text(batch,"state")))return;
        currentIssue();var pending=new JsonArray();
        for(var raw:batch.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();if("REGISTERED".equals(text(entry,"status")))continue;
            if(ownReply(host.replies(text(entry,"case_identity")),entry)){confirmed(entry);continue;}
            candidateMatches(host.candidate(text(entry,"case_identity")),entry);entry.addProperty("attempted_at",Instant.now().toString());pending.add(entry.deepCopy());
        }
        recount();save();
        try{if(!pending.isEmpty())host.registerBatch(pending);}catch(Exception uncertain){batch.addProperty("last_error","일부 원본 답변의 결과를 재확인합니다. 확인되지 않은 항목은 자동 재전송하지 않습니다.");}
        for(var raw:batch.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();if("REGISTERED".equals(text(entry,"status")))continue;
            boolean found=false;try{found=ownReply(host.replies(text(entry,"case_identity")),entry);}catch(Exception ignored){ /* A missing receipt never becomes success. */ }
            if(found)confirmed(entry);else{entry.addProperty("status","HELD");entry.addProperty("error","원래 문의의 공개 답변과 결과 기록을 모두 확인하지 못했습니다. 같은 요청으로 재조회해 주세요.");}
        }
        recount();boolean complete=batch.get("registered_count").getAsInt()==batch.get("total_count").getAsInt();batch.addProperty("state",complete?"COMPLETED":"PARTIAL");batch.addProperty("completed_at",complete?Instant.now().toString():"");if(complete)batch.addProperty("last_error","");save();
    }}
    void awaitStopped()throws InterruptedException{awaitStopped(WorkerStop.TIMEOUT_MILLIS);}
    void awaitStopped(long timeoutMillis)throws InterruptedException{WorkerStop.await("일괄 답변",host.monitor(),timeoutMillis,worker);}
    @Override public void close(){synchronized(host.monitor()){
        if(closed)return;closed=true;if(batch!=null&&"RUNNING".equals(text(batch,"state"))){batch.addProperty("state","INTERRUPTED");batch.addProperty("completed_at","");try{if(!storageFailed)save();}catch(Exception ignored){storageFailed=true;}}
        worker.shutdownNow();
    }}
}
