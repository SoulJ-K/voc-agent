import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Finite, explicitly approved synthetic batch. Receipt and engine execution have separate loops. */
public final class SalesforceDiscoveryRunner {
    @FunctionalInterface interface Source {
        JsonObject fetch(Settings settings,Instant since) throws Exception;
        default JsonObject fetch(Settings settings,Instant since,VisibilityFollowup.Step guard) throws Exception {guard.run();JsonObject page=fetch(settings,since);guard.run();return page;}
        default SalesforceAdapter.Reader reader(Settings settings,SalesforceAdapter.Scope scope,JsonObject row,VisibilityFollowup.Step guard) throws Exception {guard.run();return reader(settings,scope,row);}
        /** Trusted synthetic Source injection only; production overrides this with a current sf Reader. */
        default SalesforceAdapter.Reader reader(Settings settings,SalesforceAdapter.Scope scope,JsonObject row) throws Exception {
            return new SalesforceAdapter.Reader() {public JsonObject organization() {JsonObject o=new JsonObject();o.addProperty("Id",settings.org);o.addProperty("OrganizationType","Developer Edition");o.addProperty("IsSandbox",false);return o;}public JsonObject caseRecord(String id) {VocIntake.require(id.equals(scope.caseId()),"unexpected source Case");return row.deepCopy();}};
        }
    }
    static Source productionSource() {
        return productionSource(null);
    }
    /** Internal marked fake-sf seam; no CLI option or PATH-based test activation. */
    static Source productionSource(Path explicitFakeSf) {
        return new Source() {
            public JsonObject fetch(Settings settings,Instant since) throws Exception {return SalesforceAdapter.SfReader.discoveryPage(settings,since,explicitFakeSf);}
            public SalesforceAdapter.Reader reader(Settings settings,SalesforceAdapter.Scope scope,JsonObject row) throws Exception {settings.check();VocIntake.require(NextAction.bool(settings.original,"allow_salesforce_read"),"batch read approval required");return explicitFakeSf==null?new SalesforceAdapter.SfReader(scope):SalesforceAdapter.SfReader.forTest(scope,explicitFakeSf);}
            public JsonObject fetch(Settings settings,Instant since,VisibilityFollowup.Step guard) throws Exception {return SalesforceAdapter.SfReader.discoveryPage(settings,since,explicitFakeSf,guard);}
            public SalesforceAdapter.Reader reader(Settings settings,SalesforceAdapter.Scope scope,JsonObject row,VisibilityFollowup.Step guard) throws Exception {
                VisibilityFollowup.Step batch=()->{guard.run();VocIntake.require(NextAction.bool(settings.original,"allow_salesforce_read"),"batch read approval required");};batch.run();return SalesforceAdapter.SfReader.forDiscovery(scope,explicitFakeSf,batch);
            }
        };
    }
    @FunctionalInterface interface Models {VocIntake.Transport create(SalesforceAdapter.Scope scope) throws Exception;}
    record Target(Path template,Path config) {}
    static final class Settings {
        final Path file,root,stop,tool;
        final JsonObject original,dependencies=new JsonObject(),replayManifest=new JsonObject(),reviewers;
        final String org,namespace,creator;
        final Instant from,until,expires,initial;
        final int maxPolls,maxCases,interval,runtime;
        final Map<String,Target> targets=new TreeMap<>();
        final Path replay;
        Settings(Path file,boolean testModels) throws Exception {
            this.file=VocInboxRunner.scratchPath(file);original=VocInboxRunner.read(this.file);
            VocIntake.fields(original,"schema_version","approved_synthetic","org_id","namespace","creator_id","created_from","created_until","expires_at","registry","stop_file","since","max_polls","max_cases","max_runtime_ms","interval_ms","allow_salesforce_read","allow_live_model","model_replay","targets","creator_reviewers");
            VocIntake.require(WorkLedger.integer(original,"schema_version")==1 && NextAction.bool(original,"approved_synthetic"),"synthetic batch approval required");
            org=VocIntake.string(original,"org_id");VocIntake.require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D"),"approved org required");
            namespace=VocIntake.string(original,"namespace");VocIntake.require(namespace.matches("VOC-SYNTHETIC-[0-9a-f]{32}"),"unique synthetic batch namespace required");
            creator=VocIntake.string(original,"creator_id");SalesforceAdapter.identity(creator,"005");
            from=Instant.parse(VocIntake.string(original,"created_from"));until=Instant.parse(VocIntake.string(original,"created_until"));expires=Instant.parse(VocIntake.string(original,"expires_at"));initial=Instant.parse(VocIntake.string(original,"since"));
            VocIntake.require(!from.isBefore(Instant.EPOCH) && from.isBefore(until) && !until.isAfter(expires) && !initial.isBefore(from) && !initial.isAfter(until),"batch time range invalid");
            root=VocInboxRunner.scratchPath(Path.of(VocIntake.string(original,"registry")));stop=VocInboxRunner.scratchPath(Path.of(VocIntake.string(original,"stop_file")));
            VocIntake.require(!stop.startsWith(root) && !this.file.startsWith(root),"policy/stop must be outside journal");
            tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake")).toAbsolutePath().normalize();VocInboxRunner.noLinks(tool);
            maxPolls=WorkLedger.integer(original,"max_polls");maxCases=WorkLedger.integer(original,"max_cases");runtime=WorkLedger.integer(original,"max_runtime_ms");interval=WorkLedger.integer(original,"interval_ms");
            VocIntake.require(maxPolls>=1 && maxPolls<=1000 && maxCases>=1 && maxCases<=1000 && runtime>=1 && runtime<=10800000 && interval>=1 && interval<=60000,"finite discovery limits required");
            NextAction.bool(original,"allow_salesforce_read");boolean live=NextAction.bool(original,"allow_live_model");
            replay=original.get("model_replay").isJsonNull()?null:VocInboxRunner.scratchPath(Path.of(VocIntake.string(original,"model_replay")));
            VocIntake.require(!(live && replay!=null) && (testModels || live || replay!=null),"explicit replay or approved live model required");
            if(replay!=null) {int count=0;for(int i=1;i<=6;i++) {Path p=replay.resolve(i+".json");VocInboxRunner.noLinks(p);if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)) {pin(p);replayManifest.add(p.toString(),dependencies.get(p.toString()).deepCopy());count++;}else replayManifest.add(p.toString(),JsonNull.INSTANCE);}VocIntake.require(count>0,"replay fixtures required");}
            JsonArray ts=VocIntake.array(original,"targets");VocIntake.require(!ts.isEmpty() && ts.size()<=20,"1..20 synthetic order targets required");
            for(JsonElement e:ts) {JsonObject t=VocIntake.object(e);VocIntake.fields(t,"order_id","template","workflow_config");String id=VocIntake.string(t,"order_id");VocIntake.require(id.matches("[A-Za-z0-9_-]{1,100}") && !targets.containsKey(id),"unique safe order ID required");Path template=VocInboxRunner.scratchPath(Path.of(VocIntake.string(t,"template"))),config=VocInboxRunner.scratchPath(Path.of(VocIntake.string(t,"workflow_config")));VocIntake.require(!template.startsWith(root) && !config.startsWith(root),"input templates outside journal required");pin(template);pin(config);VocIntake.require(VocIntake.string(VocIntake.validateInput(VocIntake.readSmall(template,131072)),"reported_order_id").equals(id),"template order mismatch");JsonObject c=VocInboxRunner.read(config);for(String key:List.of("origins","read_policy","safety_policy","review_policy","screen_review_policy")) if(c.has(key)) pin(VocWorkflow.resolve(config,VocIntake.string(c,key)));targets.put(id,new Target(template,config));}
            for(String p:List.of("prompt.txt","inspect-prompt.txt","decision-prompt.txt")) pin(tool.resolve(p));
            reviewers=new JsonObject();JsonObject trusted=VocIntake.object(original.get("creator_reviewers"));VocIntake.require(trusted.size()<=20,"reviewer bound exceeded");for(String id:trusted.keySet()) {String key=SalesforceAdapter.identity(id,"005");VocIntake.require(!reviewers.has(key),"duplicate reviewer identity");reviewers.addProperty(key,VocIntake.string(trusted,id));}
            check();
        }
        void pin(Path p) throws Exception {VocInboxRunner.noLinks(p);dependencies.addProperty(p.toAbsolutePath().normalize().toString(),VocWorkflow.digest(p));}
        void check() throws Exception {
            VocIntake.require(VocInboxRunner.read(file).equals(original),"discovery approval changed/revoked");VocInboxRunner.noLinks(stop);Instant now=Instant.now();
            VocIntake.require(now.isBefore(expires) && !expires.isAfter(now.plus(Duration.ofHours(3))) && !Files.exists(stop,LinkOption.NOFOLLOW_LINKS),"discovery expired/stopped");
            for(String p:replayManifest.keySet()) {Path path=Path.of(p);VocInboxRunner.noLinks(path);JsonElement expected=replayManifest.get(p);boolean exists=Files.exists(path,LinkOption.NOFOLLOW_LINKS);VocIntake.require(exists!=expected.isJsonNull(),"discovery replay set changed");if(exists) VocIntake.require(VocWorkflow.digest(path).equals(expected.getAsString()),"discovery replay changed");}
            for(String p:dependencies.keySet()) {Path path=Path.of(p);VocInboxRunner.noLinks(path);VocIntake.require(VocWorkflow.digest(path).equals(VocIntake.string(dependencies,p)),"discovery dependency changed");}
        }
        JsonObject descriptor() {JsonObject d=new JsonObject();d.add("settings",original.deepCopy());d.add("dependencies",dependencies.deepCopy());if(replay!=null) d.add("replay_manifest",replayManifest.deepCopy());d.addProperty("tool",tool.toString());return d;}
        String soql(Instant since) {
            Instant lower=SalesforceCommentSource.querySince(since.isAfter(from)?since:from);
            String orders=String.join(",",targets.keySet().stream().map(id->"'"+id+"'").toList());
            return "SELECT Id, Subject, Description, Order_Number__c, CreatedById, CreatedDate, LastModifiedDate, IsClosed FROM Case WHERE CreatedById = '"+creator+"' AND Subject LIKE '"+namespace+":%' AND Order_Number__c IN ("+orders+") AND IsClosed = false AND CreatedDate >= "+lower+" AND CreatedDate <= "+until+" ORDER BY CreatedDate ASC, Id ASC LIMIT 101";
        }
    }
    static int cli(String file,java.io.PrintStream out,java.io.PrintStream err) {return cli(file,out,err,null,null);}
    static int cli(String file,java.io.PrintStream out,java.io.PrintStream err,Source source,Models models) {
        try {
            JsonObject raw=VocInboxRunner.read(VocInboxRunner.scratchPath(Path.of(file)));
            if(!NextAction.bool(raw,"approved_synthetic")) {out.println("{\"status\":\"BLOCKED_DISCOVERY_APPROVAL_REQUIRED\"}");return 2;}
            Settings settings=new Settings(Path.of(file),models!=null);
            if(source==null && !NextAction.bool(raw,"allow_salesforce_read")) {out.println("{\"status\":\"BLOCKED_DISCOVERY_READ_APPROVAL_REQUIRED\"}");return 2;}
            JsonObject result=new SalesforceDiscoveryRunner(settings,source==null?productionSource():source,models).run();out.println(VocIntake.JSON.toJson(result));return VocIntake.string(result,"status").startsWith("HELD")?2:0;
        } catch(Exception failure) {err.println("DISCOVERY_BLOCKED_OR_FAILED: "+failure.getClass().getSimpleName()+" (provider output private)");return 1;}
    }
    private final Settings settings;
    private final Source source;
    private final Models models;
    private final AtomicBoolean collecting=new AtomicBoolean(true);
    private final Set<String> attemptedThisRun=ConcurrentHashMap.newKeySet();
    private volatile boolean workerFailed;
    private long started;
    /** Package-private scheduling barrier for deterministic synthetic concurrency tests only. */
    interface WorkerObserver {
        default void snapshot(List<Path> jobs) throws Exception {}
        default void collected() {}
    }
    private final WorkerObserver workerObserver;
    SalesforceDiscoveryRunner(Settings settings,Source source,Models models) {this(settings,source,models,new WorkerObserver() {});}
    SalesforceDiscoveryRunner(Settings settings,Source source,Models models,WorkerObserver observer) {this.settings=settings;this.source=source;this.models=models;this.workerObserver=Objects.requireNonNull(observer);}
    boolean active() throws Exception {settings.check();return Duration.ofNanos(System.nanoTime()-started).toMillis()<settings.runtime;}
    void guard() throws Exception {VocIntake.require(active(),"discovery runtime exhausted");}
    static JsonObject read(Path p) throws Exception {return VocInboxRunner.read(p);}
    static void create(Path p,JsonObject o) throws Exception {VocInboxRunner.create(p,o);}
    List<JsonObject> rows(JsonObject page,Instant since) {
        JsonObject org=VocIntake.object(page.get("organization"));VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(org,"Id"),settings.org,"00D") && VocIntake.string(org,"OrganizationType").equals("Developer Edition") && !NextAction.bool(org,"IsSandbox"),"discovery org mismatch");
        JsonArray records=VocIntake.array(page,"records");VocIntake.require(NextAction.bool(page,"done") && !page.has("nextRecordsUrl") && WorkLedger.integer(page,"totalSize")==records.size() && records.size()<=100,"incomplete discovery page");
        List<JsonObject> result=new ArrayList<>();Set<String> ids=new HashSet<>();Instant previous=null;String last=null;
        for(JsonElement e:records) {
            JsonObject r=VocIntake.object(e),minimal=new JsonObject();String id=SalesforceAdapter.identity(VocIntake.string(r,"Id"),"500");Instant at=SalesforceCommentSource.createdAt(VocIntake.string(r,"CreatedDate"));
            VocIntake.require(ids.add(id) && !at.isBefore(SalesforceCommentSource.querySince(since)) && !at.isBefore(settings.from) && !at.isAfter(settings.until),"discovery identity/time mismatch");
            VocIntake.require(previous==null || at.isAfter(previous) || (at.equals(previous) && id.compareTo(last)>0),"discovery ordering mismatch");previous=at;last=id;
            VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(r,"CreatedById"),settings.creator,"005") && VocIntake.string(r,"Subject").startsWith(settings.namespace+":") && settings.targets.containsKey(VocIntake.string(r,"Order_Number__c")) && !NextAction.bool(r,"IsClosed"),"Case outside approved synthetic batch");
            for(String k:List.of("Id","Subject","Description","Order_Number__c","CreatedById","CreatedDate","LastModifiedDate","IsClosed")) {VocIntake.require(r.has(k),"missing Case field");minimal.add(k,r.get(k).deepCopy());}
            VocIntake.string(minimal,"Description");SalesforceCommentSource.createdAt(VocIntake.string(minimal,"LastModifiedDate"));result.add(minimal);
        }return result;
    }
    Path job(JsonObject row) {return settings.root.resolve("jobs").resolve(SalesforceAdapter.identity(VocIntake.string(row,"Id"),"500"));}
    JsonObject receipt(JsonObject row) {JsonObject r=new JsonObject();r.addProperty("scope_digest",VocInboxRunner.digest(settings.descriptor()));r.add("source",row.deepCopy());return r;}
    List<Path> jobs() throws Exception {
        Path jobs=settings.root.resolve("jobs");VocInboxRunner.noLinks(jobs);try(var paths=Files.list(jobs)) {List<Path> list=paths.sorted().limit(1001).toList();VocIntake.require(list.size()<=1000,"discovery journal bound exceeded");for(Path p:list) {VocInboxRunner.noLinks(p);SalesforceAdapter.identity(p.getFileName().toString(),"500");VocIntake.require(Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS),"invalid discovery entry");}return list;}
    }
    boolean store(JsonObject row) throws Exception {
        Path job=job(row);VocInboxRunner.noLinks(job);if(!Files.exists(job,LinkOption.NOFOLLOW_LINKS)) {VocIntake.require(jobs().size()<1000,"discovery journal full");Files.createDirectory(job);}
        JsonObject expected=receipt(row);Path record=job.resolve("record.json"),ready=job.resolve("ready.json");
        if(Files.exists(record,LinkOption.NOFOLLOW_LINKS)) {
            JsonObject stored=read(record),old=VocIntake.object(stored.get("source"));
            JsonObject comparison=row.deepCopy();comparison.add("Id",old.get("Id").deepCopy());
            VocIntake.require(VocIntake.string(stored,"scope_digest").equals(VocIntake.string(expected,"scope_digest")) && SalesforceConnection.sourceHash(old).equals(SalesforceConnection.sourceHash(comparison)) && SalesforceAdapter.sameId(VocIntake.string(old,"CreatedById"),VocIntake.string(row,"CreatedById"),"005") && SalesforceCommentSource.createdAt(VocIntake.string(old,"CreatedDate")).equals(SalesforceCommentSource.createdAt(VocIntake.string(row,"CreatedDate"))),"discovered Case changed; preserve receipt");expected=stored;
        } else create(record,expected);
        JsonObject marker=new JsonObject();marker.addProperty("record_digest",VocInboxRunner.digest(expected));
        if(Files.exists(ready,LinkOption.NOFOLLOW_LINKS)) {VocIntake.require(read(ready).equals(marker),"receipt commit marker corrupt");return false;}
        // Publish only a fully forced marker; the worker must never read a partial CREATE_NEW file.
        VocInboxRunner.noLinks(ready);WorkLifecycle.persist(ready,marker);return true;
    }
    JsonObject checkedReceipt(Path job) throws Exception {
        JsonObject record=read(job.resolve("record.json")),marker=read(job.resolve("ready.json"));VocIntake.fields(record,"scope_digest","source");VocIntake.fields(marker,"record_digest");
        VocIntake.require(VocIntake.string(record,"scope_digest").equals(VocInboxRunner.digest(settings.descriptor())) && VocIntake.string(marker,"record_digest").equals(VocInboxRunner.digest(record)),"stored discovery receipt corrupt");
        JsonObject row=VocIntake.object(record.get("source"));VocIntake.require(job.equals(job(row)),"receipt identity mismatch");JsonObject page=new JsonObject(),org=new JsonObject();org.addProperty("Id",settings.org);org.addProperty("OrganizationType","Developer Edition");org.addProperty("IsSandbox",false);page.add("organization",org);page.addProperty("done",true);page.addProperty("totalSize",1);JsonArray one=new JsonArray();one.add(row);page.add("records",one);rows(page,settings.initial);return record;
    }
    void dispatch(Path job) throws Exception {
        JsonObject record=checkedReceipt(job);Path attempt=job.resolve("attempt.json"),outcome=job.resolve("outcome.json");VocInboxRunner.noLinks(attempt);VocInboxRunner.noLinks(outcome);
        if(Files.exists(outcome,LinkOption.NOFOLLOW_LINKS)) {JsonObject saved=read(outcome);VocIntake.require(Files.exists(attempt,LinkOption.NOFOLLOW_LINKS) && read(attempt).equals(record) && VocIntake.string(saved,"record_digest").equals(VocInboxRunner.digest(record)) && Set.of("APPLIED","HELD_ENGINE","UNKNOWN_NO_RETRY").contains(VocIntake.string(saved,"status")),"discovery outcome corrupt");return;}
        if(Files.exists(attempt,LinkOption.NOFOLLOW_LINKS) || !attemptedThisRun.add(job.toString())) return; // Unknown start: never re-enter engine.
        guard();JsonObject row=record.getAsJsonObject("source");var scope=new SalesforceAdapter.Scope(settings.org,VocIntake.string(row,"Id"),true,VocIntake.string(row,"Subject"),VocIntake.string(row,"Description"),VocIntake.string(row,"Order_Number__c"));Path registry=job.resolve("adapter");Target target=settings.targets.get(scope.orderId());
        create(attempt,record);JsonObject saved=new JsonObject();saved.addProperty("record_digest",VocInboxRunner.digest(record));
        try {
            VocIntake.Transport model;
            if(models!=null) model=models.create(scope);
            else if(settings.replay!=null) model=SalesforceAdapter.replay(settings.replay);
            else {
                guard();VocIntake.require(NextAction.bool(settings.original,"allow_live_model"),"live model not approved");
                JsonObject policy=new JsonObject();policy.addProperty("schema_version",1);JsonObject s=scope.json();s.remove("org_identity");s.remove("case_identity");policy.add("scope",s);policy.addProperty("registry",registry.toString());policy.addProperty("expires_at",settings.expires.toString());policy.addProperty("allow_live_model",true);policy.addProperty("allow_internal_comment",false);policy.addProperty("automation_safety_reviewed",false);policy.addProperty("stop_file",settings.stop.toString());Path file=job.resolve("engine-policy.json");create(file,policy);var execution=SalesforceAdapter.ExecutionPolicy.load(file,scope,registry);execution.pin();model=execution.model(null);
            }
            VocIntake.Transport underlying=model;VocIntake.Transport bounded=(command,dir,timeout)->{guard();Duration remaining=Duration.ofMillis(Math.max(1,settings.runtime-Duration.ofNanos(System.nanoTime()-started).toMillis()));var result=underlying.call(command,dir,timeout.compareTo(remaining)<0?timeout:remaining);guard();return result;};
            SalesforceAdapter.Reader current=source.reader(settings,scope,row,this::guard);
            VisibilityFollowup.Step beforeSend=()->{guard();SalesforceAdapter.checkedSource(scope,current);guard();};
            guard();Path flow=new SalesforceAdapter(registry,scope,current).receive(target.template(),target.config(),settings.tool,bounded,this::guard,beforeSend,"discovery");
            guard();JsonObject cfg=new JsonObject();cfg.addProperty("schema_version",1);cfg.addProperty("synthetic",true);cfg.add("bindings",new JsonArray());VocInboxRunner inbox=new VocInboxRunner(job.resolve("inbox"),cfg);JsonObject descriptor=new JsonObject();descriptor.add("scope",scope.json());descriptor.addProperty("adapter_registry",registry.toString());descriptor.add("creator_reviewers",settings.reviewers.deepCopy());create(job.resolve("inbox/case-source.json"),descriptor);inbox.bindReceivedCase(flow,scope,settings.reviewers,descriptor);
            String status=VocIntake.string(VocWorkflow.load(flow),"status");saved.addProperty("status",Set.of("HELD","RESULT_UNKNOWN","RUNNING","STOPPED").contains(status)?"HELD_ENGINE":"APPLIED");saved.addProperty("workflow_directory",flow.toString());
        } catch(Exception uncertain) {saved.addProperty("status","UNKNOWN_NO_RETRY");saved.addProperty("reason",uncertain.getClass().getSimpleName());}
        create(outcome,saved);
    }
    void work() {
        try {
            while(true) {if(!active()) return;boolean finalPass=!collecting.get();List<Path> snapshot=jobs();workerObserver.snapshot(snapshot);for(Path job:snapshot) if(Files.exists(job.resolve("ready.json"),LinkOption.NOFOLLOW_LINKS)) {try {dispatch(job);}catch(Exception held) {workerFailed=true;attemptedThisRun.add(job.toString());}}if(finalPass) return;Thread.sleep(Math.min(settings.interval,20));}
        } catch(Exception held) {workerFailed=true;}
    }
    JsonObject run() throws Exception {
        started=System.nanoTime();guard();Files.createDirectories(settings.root);VocInboxRunner.noLinks(settings.root.resolve(".discovery.lock"));
        try(FileChannel channel=FileChannel.open(settings.root.resolve(".discovery.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);FileLock lock=WorkLedger.acquire(channel)) {
            VocIntake.require(lock.isValid(),"discovery lock required");JsonObject descriptor=settings.descriptor();Path pin=settings.root.resolve("scope.json");if(Files.exists(pin,LinkOption.NOFOLLOW_LINKS)) VocIntake.require(read(pin).equals(descriptor),"discovery scope cannot be replaced");else create(pin,descriptor);
            Path entries=settings.root.resolve("jobs");VocInboxRunner.noLinks(entries);Files.createDirectories(entries);Path cursor=settings.root.resolve("cursor.json");Instant since=settings.initial;JsonObject receipts=new JsonObject();
            if(Files.exists(cursor,LinkOption.NOFOLLOW_LINKS)) {
                JsonObject c=read(cursor);VocIntake.fields(c,"scope_digest","since","receipts");since=Instant.parse(VocIntake.string(c,"since"));VocIntake.require(VocIntake.string(c,"scope_digest").equals(VocInboxRunner.digest(descriptor)) && !since.isBefore(settings.initial) && !since.isAfter(settings.until),"discovery cursor corrupt");receipts=VocIntake.object(c.get("receipts")).deepCopy();VocIntake.require(receipts.size()<=1000,"checkpoint bound exceeded");
                for(String id:receipts.keySet()) {SalesforceAdapter.identity(id,"500");JsonObject record=checkedReceipt(entries.resolve(id));VocIntake.require(VocIntake.string(receipts,id).equals(VocInboxRunner.digest(record)),"cursor receipt missing/changed");}
            }
            int received=0,polls=0;String status="MAX_POLLS";ExecutorService executor=Executors.newSingleThreadExecutor();Future<?> worker=executor.submit(this::work);
            try {
                while(polls<settings.maxPolls && received<settings.maxCases) {
                    try {
                        if(!active()) {status="MAX_RUNTIME";break;}polls++;List<JsonObject> rows=rows(source.fetch(settings,since,this::guard),since);guard();
                        for(JsonObject row:rows) {guard();boolean fresh=store(row);if(fresh) received++;receipts.addProperty(job(row).getFileName().toString(),VocInboxRunner.digest(read(job(row).resolve("record.json"))));Instant at=SalesforceCommentSource.createdAt(VocIntake.string(row,"CreatedDate"));Instant next=at.isAfter(since)?at:since;JsonObject c=new JsonObject();c.addProperty("scope_digest",VocInboxRunner.digest(descriptor));c.addProperty("since",next.toString());c.add("receipts",receipts.deepCopy());VocInboxRunner.noLinks(cursor);WorkLifecycle.persist(cursor,c);since=next;if(received>=settings.maxCases) {status="MAX_CASES";break;}}
                    } catch(Exception held) {status="HELD_SOURCE_OR_STORAGE";break;}
                    if(polls<settings.maxPolls && received<settings.maxCases) Thread.sleep(settings.interval);
                }
            } finally {collecting.set(false);workerObserver.collected();try {worker.get();}finally {executor.shutdown();}}
            int completed=0,unknown=0,pending=0;for(Path job:jobs()) {
                try {if(!Files.exists(job.resolve("ready.json"),LinkOption.NOFOLLOW_LINKS)) {pending++;continue;}checkedReceipt(job);if(Files.exists(job.resolve("outcome.json"),LinkOption.NOFOLLOW_LINKS)) {JsonObject outcome=read(job.resolve("outcome.json"));VocIntake.require(read(job.resolve("attempt.json")).equals(read(job.resolve("record.json"))) && VocIntake.string(outcome,"record_digest").equals(VocInboxRunner.digest(read(job.resolve("record.json")))),"outcome receipt mismatch");String state=VocIntake.string(outcome,"status");if(state.equals("APPLIED")) completed++;else {VocIntake.require(Set.of("HELD_ENGINE","UNKNOWN_NO_RETRY").contains(state),"outcome status invalid");unknown++;}}else if(Files.exists(job.resolve("attempt.json"),LinkOption.NOFOLLOW_LINKS)) unknown++;else pending++;}catch(Exception corrupt) {unknown++;workerFailed=true;}
            }
            JsonObject result=new JsonObject();result.addProperty("status",workerFailed && !status.startsWith("HELD")?"HELD_WORKER_JOURNAL":status);result.addProperty("polls",polls);result.addProperty("received",received);result.addProperty("completed",completed);result.addProperty("held_or_unknown",unknown);result.addProperty("pending",pending);result.addProperty("since",since.toString());result.addProperty("registry",settings.root.toString());result.addProperty("actual_salesforce_discovery_verification","NOT_VERIFIED");result.addProperty("actual_salesforce_write_status","NOT_ATTEMPTED");result.addProperty("customer_response_status","NOT_SENT");return result;
        }
    }
}
