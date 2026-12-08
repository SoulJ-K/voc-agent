import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** A local observer of newly created synthetic Cases in voc. Never sends Salesforce mutations. */
final class SalesforceAutoIntake {
    interface Reader { JsonArray query(String soql) throws Exception; }
    @FunctionalInterface interface Accepted { void accept(JsonObject original) throws Exception; }
    private static final String FILTER = "(Subject LIKE '[FASHION-AUTO-%' OR Subject LIKE '[FASHION-VOC-%' OR Subject LIKE '[FASHION-DEMO-%')";
    private static final String FIELDS = "Id,CreatedDate,SystemModstamp,LastModifiedDate,OwnerId,Status,Subject,CaseNumber,Description,Origin,Product__c,Order_Number__c,ContactId,AccountId,AssetId";
    private final String filter;
    private final String subjectPattern;
    private final Path root;
    private final ResolutionWorkflow workflow;
    private final ResolutionWorkflow.Actor actor;
    private final Reader reader;
    private final Accepted accepted;
    private final String checkpointName;
    private volatile String health="시작 경계 확인 중";

    SalesforceAutoIntake(Path root,ResolutionWorkflow workflow,ResolutionWorkflow.Actor actor,Reader reader) {
        this(root,workflow,actor,reader,null);
    }

    SalesforceAutoIntake(Path root,ResolutionWorkflow workflow,ResolutionWorkflow.Actor actor,Reader reader,String trialTag) {
        this(root,workflow,actor,reader,trialTag,null);
    }

    /** A separate host-owned source scope reuses the same receive/watermark path without touching unrelated Cases. */
    SalesforceAutoIntake(Path root,ResolutionWorkflow workflow,ResolutionWorkflow.Actor actor,Reader reader,String trialTag,Accepted accepted) {
        VocIntake.require(accepted==null||trialTag!=null,"공통 이슈 수집은 고정된 가상 문의 범위가 필요합니다.");
        if (trialTag == null) {
            filter = FILTER;
            subjectPattern = "\\[FASHION-(?:AUTO|VOC|DEMO)-[A-Za-z0-9-]+\\] .+";
        } else {
            VocIntake.require(trialTag.matches("FASHION-TRIAL-[A-Z0-9]{8,32}"), "가상 시험 표식 오류");
            filter = "Subject LIKE '[" + trialTag + "] %'";
            subjectPattern = java.util.regex.Pattern.quote("[" + trialTag + "] ") + ".+";
        }
        this.root=root;
        this.workflow=workflow;
        this.actor=actor;
        this.reader=reader;
        this.accepted=accepted;
        checkpointName=accepted==null?"salesforce-auto-state":"salesforce-auto-"+trialTag.toLowerCase(Locale.ROOT);
    }

    private static String text(JsonObject row,String key) { return VocIntake.string(row,key); }
    static Instant created(JsonObject row) {
        return Instant.parse(text(row,"CreatedDate").replaceFirst("([+-]\\d{2})(\\d{2})$","$1:$2"));
    }
    private static String id(JsonObject row) {
        String id=text(row,"Id");
        VocIntake.require(id.matches("500[A-Za-z0-9]{15}"),"잘못된 Salesforce Case 식별자");
        return id;
    }

    private Path checkpoint() { return root.resolve(checkpointName+".json"); }
    private void receive(JsonObject row,JsonObject state)throws Exception {
        workflow.ingestSalesforce(actor,row,true);
        if(accepted==null)return;
        accepted.accept(row.deepCopy());
        if(!state.has("tracked_ids"))state.add("tracked_ids",new JsonArray());
        var ids=state.getAsJsonArray("tracked_ids");var key=new JsonPrimitive(id(row));if(!ids.contains(key))ids.add(key);
    }

    private void changeBoundary(JsonObject state)throws Exception {
        var newest=reader.query("SELECT Id,SystemModstamp FROM Case WHERE "+filter+" ORDER BY SystemModstamp DESC LIMIT 1");
        Instant at=newest.isEmpty()?Instant.EPOCH:ResolutionRevisions.modified(newest.get(0).getAsJsonObject());
        var excluded=new JsonArray();if(!newest.isEmpty())for(var raw:reader.query("SELECT Id FROM Case WHERE "+filter+" AND SystemModstamp = "+at))excluded.add(id(raw.getAsJsonObject()));
        state.addProperty("change_start",at.toString());state.add("change_excluded",excluded);
    }

    private JsonObject baseline() throws Exception {
        if(accepted!=null){
            // The new, explicitly approved tag may contain the host's first verified preflight Case.
            // It is received only on the next poll; the old global cohort remains outside this scope.
            reader.query("SELECT Id,SystemModstamp FROM Case WHERE "+filter+" ORDER BY SystemModstamp,Id LIMIT 101");
            var scoped=ResolutionWorkflow.json("start",Instant.EPOCH.toString(),"watermark",Instant.EPOCH.toString(),"change_start",Instant.EPOCH.toString(),"change_watermark",Instant.EPOCH.toString(),"enabled_at",Instant.now().toString());
            scoped.add("excluded",new JsonArray());scoped.add("change_excluded",new JsonArray());scoped.add("tracked_ids",new JsonArray());scoped.addProperty("duplicates",0);return scoped;
        }
        var newest=reader.query("SELECT Id,CreatedDate FROM Case WHERE "+filter+" ORDER BY CreatedDate DESC LIMIT 1");
        var cutoff=newest.isEmpty()?Instant.EPOCH:created(newest.get(0).getAsJsonObject());
        var excluded=new JsonArray();
        if(!newest.isEmpty()){
            var ties=reader.query("SELECT Id FROM Case WHERE "+filter+" AND CreatedDate = "+cutoff);
            for(var record:ties) excluded.add(id(record.getAsJsonObject()));
        }
        var state=ResolutionWorkflow.json("start",cutoff.toString(),"watermark",cutoff.toString(),"enabled_at",Instant.now().toString());
        state.add("excluded",excluded);
        state.addProperty("duplicates",0);changeBoundary(state);state.add("change_watermark",state.get("change_start").deepCopy());
        return state;
    }

    void poll() throws Exception {
        Path lockPath = root.resolve(accepted==null?".salesforce-poll.lock":"."+checkpointName+".lock");
        VocInboxRunner.noLinks(lockPath);
        VocInboxRunner.noLinks(checkpoint());
        try(var channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            var lock=channel.tryLock()){
            if(lock==null)return;
            if(Files.exists(root.resolve("stop"))){health="접수 중지";return;}
            if(!Files.exists(checkpoint())){
                WorkLifecycle.persist(checkpoint(),baseline());
                health="새 문의 대기";
                return;
            }
            var state=VocInboxRunner.read(checkpoint());if(!state.has("change_start"))changeBoundary(state);
            Instant start=Instant.parse(text(state,"start")), high=Instant.parse(text(state,state.has("change_watermark")?"change_watermark":"watermark"));
            Instant from=high.minusSeconds(60);
            if(from.isBefore(start))from=start;
            String page="SystemModstamp >= "+from;
            String lastPage=null;
            while(true) {
                var batch=reader.query("SELECT "+FIELDS+" FROM Case WHERE "+filter+" AND ("+page+") ORDER BY SystemModstamp,Id LIMIT 200");
                for(var element:batch){
                    var row=element.getAsJsonObject();
                    String key=id(row);
                    Instant at=ResolutionRevisions.modified(row);
                    Path existing=root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(key)+".json");
                    Instant changeStart=Instant.parse(text(state,"change_start"));
                    boolean newCase=!created(row).isBefore(start)&&!state.getAsJsonArray("excluded").contains(new JsonPrimitive(key));
                    boolean newChange=at.isAfter(changeStart)||at.equals(changeStart)&&!state.getAsJsonArray("change_excluded").contains(new JsonPrimitive(key));
                    if(at.isAfter(high))high=at;
                    if(!Files.isRegularFile(existing)&&!newCase&&!newChange)continue;
                    if(!text(row,"Subject").matches(subjectPattern))continue;
                    if(Files.isRegularFile(existing)){
                        state.addProperty("duplicates",state.get("duplicates").getAsLong()+1);
                        state.addProperty("last_duplicate",text(row,"CaseNumber"));
                    }
                    receive(row,state);
                    if(at.isAfter(high))high=at;
                }
                if(batch.size()<200)break;
                var last=batch.get(batch.size()-1).getAsJsonObject();
                String nextCursor=ResolutionRevisions.modified(last)+":"+id(last);VocIntake.require(!nextCursor.equals(lastPage),"문의 변경 조회 페이지가 전진하지 않습니다");lastPage=nextCursor;
                page="SystemModstamp > "+ResolutionRevisions.modified(last)+" OR (SystemModstamp = "+ResolutionRevisions.modified(last)+" AND Id > '"+id(last)+"')";
            }
            List<String> tracked;
            if(accepted==null)tracked=workflow.trackedSalesforceIds(actor);
            else {tracked=new ArrayList<>();if(state.has("tracked_ids"))for(var raw:state.getAsJsonArray("tracked_ids"))tracked.add(raw.getAsString());}
            for(int offset=0;offset<tracked.size();offset+=200){
                var ids=tracked.subList(offset,Math.min(offset+200,tracked.size()));
                String joined=ids.stream().map(value->"'"+value+"'").collect(java.util.stream.Collectors.joining(","));
                var current=reader.query("SELECT "+FIELDS+" FROM Case WHERE "+filter+" AND Id IN ("+joined+") ORDER BY SystemModstamp,Id LIMIT 200");
                var seen=new HashSet<String>();
                for(var raw:current){var row=raw.getAsJsonObject();if(ids.contains(id(row))&&text(row,"Subject").matches(subjectPattern)){receive(row,state);seen.add(id(row));}}
                for(String trackedId:ids)if(!seen.contains(trackedId))workflow.missingSalesforce(actor,trackedId);
            }
            if(accepted==null)workflow.dispatchSalesforceBacklog(actor);
            state.addProperty("last_poll",Instant.now().toString());
            state.addProperty("change_watermark",high.toString());
            state.addProperty("watermark",high.toString());
            WorkLifecycle.persist(checkpoint(),state);
            health="새 문의·변경 감지 중";
        }
    }

    void tick() {
        try {poll();} catch(Exception failed){health="조회 실패 · 다음 주기에 재시도";}
    }

    JsonObject view() throws Exception {
        var state=Files.exists(checkpoint())?VocInboxRunner.read(checkpoint()):new JsonObject();
        state.remove("excluded");state.remove("change_excluded");
        state.addProperty("health",health);
        return state;
    }
}
