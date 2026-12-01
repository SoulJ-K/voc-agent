import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** A local observer of newly created synthetic Cases in voc. Never sends Salesforce mutations. */
final class SalesforceAutoIntake {
    interface Reader { JsonArray query(String soql) throws Exception; }
    private static final String FILTER = "(Subject LIKE '[FASHION-AUTO-%' OR Subject LIKE '[FASHION-VOC-%' OR Subject LIKE '[FASHION-DEMO-%')";
    private static final String FIELDS = "Id,CreatedDate,Subject,CaseNumber,Description,Origin,Product__c,Order_Number__c,ContactId,AccountId,AssetId";
    private final String filter;
    private final String subjectPattern;
    private final Path root;
    private final ResolutionWorkflow workflow;
    private final ResolutionWorkflow.Actor actor;
    private final Reader reader;
    private volatile String health="시작 경계 확인 중";

    SalesforceAutoIntake(Path root,ResolutionWorkflow workflow,ResolutionWorkflow.Actor actor,Reader reader) {
        this(root,workflow,actor,reader,null);
    }

    SalesforceAutoIntake(Path root,ResolutionWorkflow workflow,ResolutionWorkflow.Actor actor,Reader reader,String trialTag) {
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

    private Path checkpoint() { return root.resolve("salesforce-auto-state.json"); }

    private JsonObject baseline() throws Exception {
        var newest=reader.query("SELECT Id,CreatedDate FROM Case WHERE "+filter+" ORDER BY CreatedDate DESC LIMIT 1");
        var cutoff=newest.isEmpty()?Instant.EPOCH:created(newest.get(0).getAsJsonObject());
        var excluded=new JsonArray();
        if(!newest.isEmpty()){
            var ties=reader.query("SELECT Id FROM Case WHERE "+filter+" AND CreatedDate = "+cutoff);
            for(var record:ties) excluded.add(id(record.getAsJsonObject()));
        }
        var state=ResolutionWorkflow.json("start",cutoff.toString(),"watermark",cutoff.toString(),"enabled_at",Instant.now().toString());
        state.add("excluded",excluded);
        state.addProperty("duplicates",0);
        return state;
    }

    void poll() throws Exception {
        Path lockPath = root.resolve(".salesforce-poll.lock");
        VocInboxRunner.noLinks(lockPath);
        VocInboxRunner.noLinks(checkpoint());
        try(var channel=FileChannel.open(lockPath,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            var lock=channel.tryLock()){
            if(lock==null)return;
            if(Files.exists(root.resolve("stop"))){health="접수 중지";return;}
            workflow.dispatchSalesforceBacklog(actor);
            if(!Files.exists(checkpoint())){
                WorkLifecycle.persist(checkpoint(),baseline());
                health="새 문의 대기";
                return;
            }
            var state=VocInboxRunner.read(checkpoint());
            Instant start=Instant.parse(text(state,"start")), high=Instant.parse(text(state,"watermark"));
            Instant from=high.minusSeconds(60);
            if(from.isBefore(start))from=start;
            String page="CreatedDate >= "+from;
            while(true) {
                var batch=reader.query("SELECT "+FIELDS+" FROM Case WHERE "+filter+" AND ("+page+") ORDER BY CreatedDate,Id LIMIT 200");
                for(var element:batch){
                    var row=element.getAsJsonObject();
                    String key=id(row);
                    Instant at=created(row);
                    if(at.isBefore(start)||state.getAsJsonArray("excluded").contains(new JsonPrimitive(key)))continue;
                    if(!text(row,"Subject").matches(subjectPattern))continue;
                    Path existing=root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(key)+".json");
                    if(Files.isRegularFile(existing)){
                        state.addProperty("duplicates",state.get("duplicates").getAsLong()+1);
                        state.addProperty("last_duplicate",text(row,"CaseNumber"));
                    }else workflow.ingestSalesforce(actor,row,true);
                    if(at.isAfter(high))high=at;
                }
                if(batch.size()<200)break;
                var last=batch.get(batch.size()-1).getAsJsonObject();
                page="CreatedDate > "+created(last)+" OR (CreatedDate = "+created(last)+" AND Id > '"+id(last)+"')";
            }
            state.addProperty("last_poll",Instant.now().toString());
            state.addProperty("watermark",high.toString());
            WorkLifecycle.persist(checkpoint(),state);
            health="새 문의 감지 중";
        }
    }

    void tick() {
        try {poll();} catch(Exception failed){health="조회 실패 · 다음 주기에 재시도";}
    }

    JsonObject view() throws Exception {
        var state=Files.exists(checkpoint())?VocInboxRunner.read(checkpoint()):new JsonObject();
        state.remove("excluded");
        state.addProperty("health",health);
        return state;
    }
}
