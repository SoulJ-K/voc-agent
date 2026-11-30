import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Boundary regressions: synthetic Java models and absolute marked fake-sf only. */
public final class SalesforceDiscoveryRegressionTest {
    static void ok(boolean condition,String reason) {WorkflowTest.require(condition,reason);}
    static void pass(String name) {System.out.println("PASS discovery-regression."+name);}
    static void await(CountDownLatch latch,String reason) throws Exception {ok(latch.await(8,TimeUnit.SECONDS),reason);}
    static void finalDrain() throws Exception {
        for(String limit:List.of("max_polls","max_cases")) {
            var f=SalesforceDiscoveryTest.fixture();f.config().addProperty(limit,1);WorkLifecycle.persist(f.settings(),f.config());
            CountDownLatch snapshotTaken=new CountDownLatch(1),collected=new CountDownLatch(1);AtomicBoolean first=new AtomicBoolean(true);AtomicInteger starts=new AtomicInteger();
            var observer=new SalesforceDiscoveryRunner.WorkerObserver() {
                public void snapshot(List<Path> jobs) throws Exception {if(first.getAndSet(false)) {ok(jobs.isEmpty(),"barrier requires an old empty snapshot");snapshotTaken.countDown();await(collected,"collector must publish final receipt and stop before old iteration resumes");}}
                public void collected() {collected.countDown();}
            };
            var source=(SalesforceDiscoveryRunner.Source)(s,since)->{await(snapshotTaken,"worker must capture empty jobs before collector publishes");return SalesforceDiscoveryTest.page(f.first());};
            JsonObject result=new SalesforceDiscoveryRunner(new SalesforceDiscoveryRunner.Settings(f.settings(),true),source,scope->{starts.incrementAndGet();return SalesforceConnectionTest.model();},observer).run();
            ok(WorkLedger.integer(result,"completed")==1 && WorkLedger.integer(result,"pending")==0 && starts.get()==1,"final drain must process latest receipt after collector stops at "+limit+": "+result+" starts="+starts);
            ok(Files.exists(f.dir().resolve("discovery/jobs/500000000000001/inbox/received-case-binding.json")),"drained Case must bind existing response path");
            String state=VocWorkflow.digest(SalesforceDiscoveryTest.flow(f,"500000000000001").resolve("state.json"));AtomicInteger repeated=new AtomicInteger();
            JsonObject duplicate=SalesforceDiscoveryTest.run(f,(s,since)->SalesforceDiscoveryTest.page(f.first()),scope->{repeated.incrementAndGet();return SalesforceConnectionTest.model();});
            ok(WorkLedger.integer(duplicate,"received")==0 && WorkLedger.integer(duplicate,"completed")==1 && WorkLedger.integer(duplicate,"pending")==0 && repeated.get()==0 && state.equals(VocWorkflow.digest(SalesforceDiscoveryTest.flow(f,"500000000000001").resolve("state.json"))),"redelivery must not start drained inquiry again");
            pass("R1-barrier-final-drain-"+limit+"-binding-and-no-duplicate-start");
        }
    }
    static Path guardedFake(SalesforceDiscoveryTest.Fixture f,int pauseOrg) throws Exception {
        Path executable=f.dir().resolve("guarded-fake-sf"),state=f.dir().resolve("guarded-sf-state.json");
        JsonObject p=SalesforceDiscoveryTest.page(f.first()),data=new JsonObject(),org=new JsonObject();org.addProperty("done",true);org.addProperty("totalSize",1);JsonArray a=new JsonArray();a.add(p.remove("organization"));org.add("records",a);data.add("org",org);data.add("cases",p);data.add("calls",new JsonArray());data.addProperty("org_count",0);data.addProperty("pause_org",pauseOrg);WorkLifecycle.persist(state,data);
        String program="#!/usr/bin/python3\n# SYNTHETIC_SF_TEST_ONLY_NO_NETWORK\nimport json,pathlib,sys,time\np=pathlib.Path("+new Gson().toJson(state.toString())+")\ns=json.loads(p.read_text())\nassert len(sys.argv)==8 and sys.argv[1:4]==['data','query','--query'] and sys.argv[5:]==['--target-org','voc','--json']\nq=sys.argv[4]\nisorg=' FROM Organization ' in q\nassert q.startswith('SELECT ') and (isorg or ' FROM Case WHERE ' in q)\ns['calls'].append(q)\nif isorg: s['org_count']+=1\np.write_text(json.dumps(s))\nif isorg and s['org_count']==s['pause_org']:\n p.with_name('org-entered').write_text('synthetic barrier')\n end=time.monotonic()+10\n while not p.with_name('org-release').exists():\n  assert time.monotonic()<end\n  time.sleep(.005)\nprint(json.dumps({'status':0,'result':s['org'] if isorg else s['cases']}))\n";
        Files.writeString(executable,program);ok(executable.toFile().setExecutable(true,true),"marked fake permission");return executable;
    }
    static JsonArray fakeCalls(SalesforceDiscoveryTest.Fixture f) throws Exception {return Investigator.read(f.dir().resolve("guarded-sf-state.json")).getAsJsonArray("calls");}
    static void readGuards() throws Exception {
        List<String> failures=new ArrayList<>();
        for(int pauseOrg:List.of(1,2,3)) for(String mode:List.of("stop","revoke","expiry","runtime")) {
            var f=SalesforceDiscoveryTest.fixture();f.config().addProperty("allow_salesforce_read",true);f.config().addProperty("max_polls",1);f.config().addProperty("max_cases",1);
            if(mode.equals("runtime")) f.config().addProperty("max_runtime_ms",1500);
            if(mode.equals("expiry")) {f.config().addProperty("created_until",Instant.now().plusMillis(500).toString());f.config().addProperty("expires_at",Instant.now().plusSeconds(2).toString());}
            WorkLifecycle.persist(f.settings(),f.config());Path fake=guardedFake(f,pauseOrg);AtomicInteger modelCalls=new AtomicInteger();
            try(var pool=Executors.newSingleThreadExecutor()) {
                Future<?> change=pool.submit(()->{try {SalesforceDiscoveryTest.awaitFile(f.dir().resolve("org-entered"));
                    if(mode.equals("stop")) Files.writeString(f.dir().resolve("STOP"),"synthetic stop during Org response");
                    if(mode.equals("revoke")) {JsonObject revoked=f.config().deepCopy();revoked.addProperty("allow_salesforce_read",false);WorkLifecycle.persist(f.settings(),revoked);}
                    if(mode.equals("expiry")) {Instant expiry=Instant.parse(VocIntake.string(f.config(),"expires_at"));while(Instant.now().isBefore(expiry)) Thread.sleep(5);}
                    if(mode.equals("runtime")) Thread.sleep(1550);
                    Files.writeString(f.dir().resolve("org-release"),"synthetic release");
                } catch(Exception failure) {throw new RuntimeException(failure);}});
                JsonObject result=SalesforceDiscoveryTest.direct(f,SalesforceDiscoveryRunner.productionSource(fake),scope->(command,dir,timeout)->{modelCalls.incrementAndGet();return SalesforceConnectionTest.model().call(command,dir,timeout);});change.get();
                int expected=pauseOrg==1?1:pauseOrg+1;JsonArray calls=fakeCalls(f);
                boolean safe=calls.size()==expected && modelCalls.get()==0 && (pauseOrg==1?WorkLedger.integer(result,"received")==0:Files.exists(f.dir().resolve("discovery/jobs/500000000000001/ready.json")));
                String name="R2-org"+pauseOrg+"-"+mode+"-no-subsequent-query-or-model";
                if(safe) pass(name);else {failures.add(name+" queries="+calls+" model="+modelCalls+" result="+result);System.out.println("OBSERVED_UNSAFE "+failures.get(failures.size()-1));}
            }
        }
        ok(failures.isEmpty(),"finite read guards missing: "+failures);
        var good=SalesforceDiscoveryTest.fixture();good.config().addProperty("allow_salesforce_read",true);good.config().addProperty("max_polls",1);WorkLifecycle.persist(good.settings(),good.config());Path executable=guardedFake(good,0);
        JsonObject normal=SalesforceDiscoveryTest.run(good,SalesforceDiscoveryRunner.productionSource(executable),scope->SalesforceConnectionTest.model());ok(WorkLedger.integer(normal,"completed")==1 && fakeCalls(good).asList().stream().anyMatch(e->e.getAsString().contains("WHERE Id = '500000000000001'")),"production source seam must exercise exact Case query and normal workflow");
        Files.move(executable,good.dir().resolve("preserved-fake-sf"));int before=fakeCalls(good).size();boolean denied=false;
        try {SalesforceDiscoveryRunner.productionSource(executable).fetch(new SalesforceDiscoveryRunner.Settings(good.settings(),true),Instant.parse(VocIntake.string(good.config(),"since")));}catch(IllegalArgumentException expected) {denied=true;}
        ok(denied && fakeCalls(good).size()==before,"deleted explicit fake must not fall back to PATH sf");pass("R2-production-structure-exact-case-normal-and-no-fallback");
    }
    static int orderPosts(Path flow) throws Exception {
        int posts=0,audits=0;try(var paths=Files.walk(flow.resolve("runs"))) {for(Path p:paths.filter(p->p.getFileName().toString().equals("api-audit.json")).toList()) {JsonElement parsed=JsonParser.parseString(Files.readString(p));if(!parsed.isJsonObject()) continue;JsonObject audit=parsed.getAsJsonObject();if(!audit.has("events")) continue;for(JsonElement e:audit.getAsJsonArray("events")) {JsonObject event=e.getAsJsonObject();if(event.has("method")) {audits++;if(VocIntake.string(event,"method").equals("POST")) posts++;}}}}
        ok(audits>0,"actual loopback audit must exist");return posts;
    }
    static void currentCaseBeforePost() throws Exception {
        List<String> failures=new ArrayList<>();
        for(String mode:List.of("order","description","subject","closed","read-failure")) {
            var f=SalesforceDiscoveryTest.fixture();JsonObject changed=f.first().deepCopy();AtomicBoolean failRead=new AtomicBoolean();AtomicInteger reads=new AtomicInteger();CountDownLatch decision=new CountDownLatch(1);AtomicInteger polls=new AtomicInteger();AtomicReference<String> receiptDigest=new AtomicReference<>();
            SalesforceDiscoveryRunner.Source source=new SalesforceDiscoveryRunner.Source() {
                public JsonObject fetch(SalesforceDiscoveryRunner.Settings settings,Instant since) throws Exception {if(polls.incrementAndGet()==1) return SalesforceDiscoveryTest.page(f.first());await(decision,"first inquiry must reach delayed decision");return SalesforceDiscoveryTest.page(f.first(),SalesforceDiscoveryTest.second(f));}
                public SalesforceAdapter.Reader reader(SalesforceDiscoveryRunner.Settings s,SalesforceAdapter.Scope scope,JsonObject row) {
                    return new SalesforceAdapter.Reader() {public JsonObject organization() {return SalesforceDiscoveryTest.page().getAsJsonObject("organization");}public JsonObject caseRecord(String id) throws Exception {if(id.equals("500000000000001")) {reads.incrementAndGet();if(failRead.get()) throw new java.io.IOException("synthetic current Case unavailable");return changed.deepCopy();}return row.deepCopy();}};
                }
            };
            JsonObject result=SalesforceDiscoveryTest.run(f,source,scope->{var base=SalesforceConnectionTest.model();return (command,dir,timeout)->{
                var answer=base.call(command,dir,timeout);
                if(scope.caseId().equals("500000000000001") && dir.getFileName().toString().equals("decision")) {
                    receiptDigest.set(VocWorkflow.digest(f.dir().resolve("discovery/jobs/500000000000001/record.json")));decision.countDown();SalesforceDiscoveryTest.awaitFile(f.dir().resolve("discovery/jobs/500000000000002/ready.json"));
                    switch(mode) {case "order" -> changed.addProperty("Order_Number__c","ORDER-CHANGED");case "description" -> changed.addProperty("Description","changed during decision");case "subject" -> changed.addProperty("Subject","changed subject during decision");case "closed" -> changed.addProperty("IsClosed",true);case "read-failure" -> failRead.set(true);default -> throw new AssertionError(mode);}
                }return answer;
            };});
            Path firstFlow=SalesforceDiscoveryTest.flow(f,"500000000000001"),secondFlow=SalesforceDiscoveryTest.flow(f,"500000000000002");int posts=orderPosts(firstFlow);
            boolean safe=posts==0 && WorkflowTest.orderBackend(firstFlow).equals(WorkflowTest.orderBackend(secondFlow)) && Investigator.read(WorkflowTest.orderBackend(firstFlow).resolve("service.json")).getAsJsonArray("receipts").size()==1 && VocIntake.string(VocWorkflow.load(firstFlow),"status").equals("HELD") && reads.get()>=2 && receiptDigest.get().equals(VocWorkflow.digest(f.dir().resolve("discovery/jobs/500000000000001/record.json"))) && Files.exists(firstFlow.getParent().resolve("binding.json")) && WorkLedger.integer(result,"received")==2 && WorkLedger.integer(result,"completed")==1 && orderPosts(secondFlow)==1 && Files.exists(f.dir().resolve("discovery/jobs/500000000000002/inbox/received-case-binding.json"));
            String name="R3-current-case-"+mode+"-POST0-receipt-preserved-independent-case-continues";
            if(safe) pass(name);else {failures.add(name+" posts="+posts+" reads="+reads+" result="+result);System.out.println("OBSERVED_UNSAFE "+failures.get(failures.size()-1));}
        }
        ok(failures.isEmpty(),"current Case must be verified at send, not just receive: "+failures);
    }
    static Path recordReplay() throws Exception {
        Path root=WorkflowTest.scratch(),replays=Files.createDirectory(root.resolve("replays"));var c=VocWorkflowTest.fixture();AtomicInteger sequence=new AtomicInteger();var base=SalesforceConnectionTest.model();
        VocWorkflow.start(c.input(),c.config(),root.resolve("recording"),VocWorkflowTest.TOOL,(command,dir,timeout)->{var result=base.call(command,dir,timeout);JsonObject event=VocIntake.parseObject(Files.readString(dir.resolve("stdout.jsonl")).strip());WorkLifecycle.persist(replays.resolve(sequence.incrementAndGet()+".json"),VocIntake.parseObject(VocIntake.string(event,"text")));return result;});ok(sequence.get()==4,"record all four valid synthetic replay responses");return replays;
    }
    static void replayManifest() throws Exception {
        Path complete=recordReplay();List<String> failures=new ArrayList<>();
        for(String mode:List.of("add2","add3","add4","modify","delete")) {
            var f=SalesforceDiscoveryTest.fixture();Path replays=Files.createDirectory(f.dir().resolve("replays"));int missing=mode.startsWith("add")?Integer.parseInt(mode.substring(3)):0;
            for(int i=1;i<=4;i++) if(i!=missing) Files.copy(complete.resolve(i+".json"),replays.resolve(i+".json"));f.config().addProperty("model_replay",replays.toString());f.config().addProperty("max_polls",1);WorkLifecycle.persist(f.settings(),f.config());
            var settings=new SalesforceDiscoveryRunner.Settings(f.settings(),true);JsonObject descriptor=settings.descriptor();AtomicInteger consumed=new AtomicInteger();
            JsonObject result=new SalesforceDiscoveryRunner(settings,(s,since)->SalesforceDiscoveryTest.page(f.first()),scope->{var replay=SalesforceAdapter.replay(replays);return (command,dir,timeout)->{
                int number=consumed.incrementAndGet();var answer=replay.call(command,dir,timeout);
                if(number==(missing==0?1:missing-1)) {if(missing>0) Files.copy(complete.resolve(missing+".json"),replays.resolve(missing+".json"));else if(mode.equals("delete")) Files.delete(replays.resolve("1.json"));else {JsonObject altered=Investigator.read(replays.resolve("1.json"));altered.addProperty("voc_id","ALTERED");WorkLifecycle.persist(replays.resolve("1.json"),altered);}}
                return answer;
            };}).run();
            int expected=missing==0?1:missing-1;Path flow=SalesforceDiscoveryTest.flow(f,"500000000000001");
            boolean safe=consumed.get()==expected && WorkLedger.integer(result,"completed")==0 && WorkLedger.integer(result,"held_or_unknown")==1 && Investigator.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").isEmpty() && VocIntake.string(VocWorkflow.load(flow),"status").equals("HELD") && settings.descriptor().equals(descriptor);
            String name="R4-replay-"+mode+"-blocked-before-new-response-consumption";
            if(safe) pass(name);else {failures.add(name+" consumed="+consumed+" result="+result);System.out.println("OBSERVED_UNSAFE "+failures.get(failures.size()-1));}
            String receipt=VocWorkflow.digest(f.dir().resolve("discovery/jobs/500000000000001/record.json"));AtomicInteger fetched=new AtomicInteger();boolean held=false;
            try {new SalesforceDiscoveryRunner(new SalesforceDiscoveryRunner.Settings(f.settings(),true),(s,since)->{fetched.incrementAndGet();return SalesforceDiscoveryTest.page();},scope->SalesforceConnectionTest.model()).run();}catch(IllegalArgumentException expectedHold) {held=true;}
            ok(held && fetched.get()==0 && receipt.equals(VocWorkflow.digest(f.dir().resolve("discovery/jobs/500000000000001/record.json"))),"changed replay descriptor cannot replace old journal or restart it");
        }
        ok(failures.isEmpty(),"pin replay existence as well as bytes: "+failures);
        var legacy=SalesforceDiscoveryTest.fixture();legacy.config().addProperty("model_replay",complete.toString());WorkLifecycle.persist(legacy.settings(),legacy.config());var settings=new SalesforceDiscoveryRunner.Settings(legacy.settings(),true);JsonObject old=settings.descriptor();old.remove("replay_manifest");Files.createDirectories(settings.root);WorkLifecycle.persist(settings.root.resolve("scope.json"),old);String before=VocWorkflow.digest(settings.root.resolve("scope.json"));AtomicInteger calls=new AtomicInteger();boolean held=false;
        try {new SalesforceDiscoveryRunner(settings,(s,since)->{calls.incrementAndGet();return SalesforceDiscoveryTest.page();},scope->SalesforceConnectionTest.model()).run();}catch(IllegalArgumentException expected) {held=true;}
        ok(held && calls.get()==0 && before.equals(VocWorkflow.digest(settings.root.resolve("scope.json"))),"legacy descriptor must hold without silent migration");pass("R4-old-replay-journal-preserved-no-automatic-migration");
    }
    public static void main(String[] args) throws Exception {
        if(args.length==0 || args[0].equals("r1")) finalDrain();
        if(args.length==0 || args[0].equals("r2")) readGuards();
        if(args.length==0 || args[0].equals("r3")) currentCaseBeforePost();
        if(args.length==0 || args[0].equals("r4")) replayManifest();
    }
}
