import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 합성 reader/모델만 사용. 실 org 호출·새 AI 호출 없음. */
public final class SalesforceAdapterTest {
    // Explicit fictitious org; never a private Salesforce identifier.
    static final String ORG="00D000000000001EAA", CASE="500000000000001";
    static void ok(boolean value,String message) {WorkflowTest.require(value,message);}
    static void pass(String name) {System.out.println("PASS adapter."+name);}
    static SalesforceAdapter.Scope scope(boolean approved) {return new SalesforceAdapter.Scope(ORG,CASE,approved,"합성 제목","합성 주문 미표시 문의","ORDER-TEST-001");}
    static final class Reader implements SalesforceAdapter.Reader {
        int orgReads,caseReads;JsonObject raw;String org=ORG;
        Reader() {raw=new JsonObject();raw.addProperty("Id",CASE);raw.addProperty("Subject","합성 제목");raw.addProperty("Description","합성 주문 미표시 문의");raw.addProperty("Order_Number__c","ORDER-TEST-001");raw.addProperty("LastModifiedDate","2026-11-21T00:00:00Z");raw.addProperty("IsClosed",false);}
        public JsonObject organization() {orgReads++;JsonObject r=new JsonObject();r.addProperty("Id",org);r.addProperty("OrganizationType","Developer Edition");r.addProperty("IsSandbox",false);return r;}
        public JsonObject caseRecord(String id) {caseReads++;return raw.deepCopy();}
    }
    static void ids() throws Exception {
        ok(SalesforceAdapter.identity(ORG,"00D").equals("00D000000000001"),"valid synthetic 18 checksum");
        for(String bad:List.of(ORG+" "," "+ORG,"00D000000000001AAA","00d000000000001EAA","00D000000000001EAB",ORG+"'")) WorkflowTest.rejected(()->SalesforceAdapter.identity(bad,"00D"));
        ok(SalesforceAdapter.identity("00D00000000AbCdEAK","00D").equals("00D00000000AbCd"),"mixed-case fictitious checksum");
        WorkflowTest.rejected(()->SalesforceAdapter.identity("00D00000000abcdEAK","00D"));
        WorkflowTest.rejected(()->SalesforceAdapter.identity(CASE,"00D"));pass("literal-id-and-checksum-validation");
    }
    /** Each subprocess loads a fresh Class; no Salesforce/AI/installation is invoked. */
    static void approvedOrgConfiguration() throws Exception {
        for(String mode:List.of("unset","empty","whitespace","leading-space","bad-prefix","bad-checksum","lowercase-prefix","valid-15","valid-18")) {
            String value=switch(mode) {
                case "empty" -> "";case "whitespace" -> " ";case "leading-space" -> " "+ORG;
                case "bad-prefix" -> CASE;case "bad-checksum" -> "00D000000000002AAA";
                case "lowercase-prefix" -> "00d000000000002EAA";
                case "valid-15" -> "00D000000000002";case "valid-18" -> "00D000000000002EAA";
                default -> null;
            };
            boolean valid=mode.equals("unset") || mode.startsWith("valid-");
            String expected=value==null?ORG:value;
            ProcessBuilder pb=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-cp",System.getProperty("java.class.path"),"SalesforceAdapterTest","--approved-org-child",valid?expected:"INVALID");
            pb.environment().remove("VOC_APPROVED_ORG_ID");pb.environment().remove("JAVA_TOOL_OPTIONS");pb.environment().remove("JDK_JAVA_OPTIONS");
            if(value!=null) pb.environment().put("VOC_APPROVED_ORG_ID",value);
            pb.redirectErrorStream(true);Process child=pb.start();
            ok(child.waitFor(10,java.util.concurrent.TimeUnit.SECONDS),"configuration child timeout");String output=new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
            ok(child.exitValue()==0 && output.equals("CONFIG_OK\n"),"approved-org config "+mode+" must enforce exact single-org configuration: "+output);pass("approved-org-config-"+mode);
        }
    }
    static void approvedOrgChild(String expected) {
        try {
            String pinned=SalesforceAdapter.APPROVED_ORG;
            ok(!expected.equals("INVALID"),"invalid configured org must fail class initialization");
            ok(pinned.equals(expected),"explicit org or synthetic default must be pinned at class initialization");
            ok(java.lang.reflect.Modifier.isFinal(SalesforceAdapter.class.getDeclaredField("APPROVED_ORG").getModifiers()),"class configuration must remain final");
            String canonical=SalesforceAdapter.identity(expected,"00D");
            var selected=new SalesforceAdapter.Scope(expected,CASE,true,"합성 제목","합성 문의","ORDER-TEST-001");
            ok(selected.key().contains(canonical),"canonical ledger identity");
            new SalesforceAdapter.Scope(canonical,CASE,true,"합성 제목","합성 문의","ORDER-TEST-001");
            String other=canonical.equals("00D000000000001")?"00D000000000002EAA":ORG;
            WorkflowTest.rejected(()->new SalesforceAdapter.Scope(other,CASE,true,"합성 제목","합성 문의","ORDER-TEST-001"));
            WorkflowTest.rejected(()->new SalesforceAdapter.Scope(expected+" ",CASE,true,"합성 제목","합성 문의","ORDER-TEST-001"));
            System.setProperty("VOC_APPROVED_ORG_ID",other);
            ok(SalesforceAdapter.APPROVED_ORG.equals(pinned),"loaded Class cannot switch org");
        } catch(ExceptionInInitializerError error) {
            ok(expected.equals("INVALID"),"valid org initialization must succeed");
            ok(error.getCause() instanceof IllegalArgumentException,"invalid configuration must reject explicitly");
            ok(error.getCause().getMessage().equals("VOC_APPROVED_ORG_ID 형식/체크섬 오류"),"configuration error must not echo identifier");
        } catch(Exception error) {throw new AssertionError(error);}
        System.out.println("CONFIG_OK");
    }
    static void approvedOrgPolicyBinding() throws Exception {
        Path d=Files.createTempDirectory(Path.of(System.getenv("TMPDIR")),"org-policy-binding-"),registry=d.resolve("registry"),file=d.resolve("policy.json");
        var s=scope(true);JsonObject original=executionPolicy(s,registry,d.resolve("STOP"));WorkLifecycle.persist(file,original);
        var policy=SalesforceAdapter.ExecutionPolicy.load(file,s,registry);policy.pin();
        String pinned=VocWorkflow.digest(registry.resolve("execution-policy.json"));
        var alias=new SalesforceAdapter.Scope(ORG.substring(0,15),CASE,true,s.subject(),s.description(),s.orderId());
        WorkflowTest.rejected(()->SalesforceAdapter.ExecutionPolicy.load(file,alias,registry));
        WorkflowTest.rejected(()->policy.requireBinding(alias,registry));
        WorkflowTest.rejected(()->policy.requireBinding(s,d.resolve("other-registry")));
        WorkflowTest.rejected(()->SalesforceAdapter.ExecutionPolicy.load(file,s,d.resolve("other-registry")));
        JsonObject changed=original.deepCopy();changed.addProperty("allow_internal_comment",false);WorkLifecycle.persist(file,changed);
        WorkflowTest.rejected(()->policy.check(false,false));
        var replacement=SalesforceAdapter.ExecutionPolicy.load(file,s,registry);WorkflowTest.rejected(replacement::pin);
        ok(pinned.equals(VocWorkflow.digest(registry.resolve("execution-policy.json"))),"new configuration/policy cannot overwrite pinned ledger policy");
        pass("approved-org-exact-policy-scope-registry-and-original-pin");
    }
    static void gating() throws Exception {
        var f=VocWorkflowTest.fixture();var reader=new Reader();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(false),reader);
        final var unapproved=a;WorkflowTest.rejected(()->unapproved.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model()));
        ok(reader.caseReads==0 && reader.orgReads==0,"선택 전 고객 조회/엔진 금지");pass("unapproved-case-zero-reads");
        reader=new Reader();reader.org="00D000000000002";a=new SalesforceAdapter(f.dir().resolve("other"),scope(true),reader);final var wrong=a;
        WorkflowTest.rejected(()->wrong.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model()));ok(reader.caseReads==0,"다른 org이면 Case 읽지 않음");pass("wrong-org-before-customer-read");
        for(String key:List.of("Id","Subject","Description","Order_Number__c","IsClosed")) {
            var r=new Reader();if(key.equals("IsClosed")) r.raw.addProperty(key,true);else r.raw.addProperty(key,"unexpected");var adapter=new SalesforceAdapter(f.dir().resolve("bad-"+key),scope(true),r);
            WorkflowTest.rejected(()->adapter.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("검증 전 엔진 금지");}));pass("source-gate-"+key);
        }
    }
    static void roundtrip() throws Exception {
        var f=VocWorkflowTest.fixture();var r=new Reader();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),r);Path flow=a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
        String before=VocWorkflow.digest(flow.resolve("state.json"));JsonObject preview=a.preview();
        ok(VocIntake.string(preview,"actual_salesforce_write_status").equals("BLOCKED") && VocIntake.string(preview,"crm_status").equals("PREVIEW_ONLY"),"실 반영 성공 아님");
        JsonObject payload=preview.getAsJsonObject("payload");ok(payload.keySet().equals(Set.of("ParentId","CommentBody","IsPublished")) && payload.get("ParentId").getAsString().equals(CASE) && !NextAction.bool(payload,"IsPublished"),"같은 Case 비공개 payload만");
        a.preview();ok(before.equals(VocWorkflow.digest(flow.resolve("state.json"))),"반영은 엔진 상태 무변경");
        Path again=a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("중복 엔진 금지");});ok(flow.equals(again),"중복 수신 같은 참조");
        ok(NextAction.bool(a.show(),"reflection_matches_current_result"),"현재 버전 일치");
        ok(Investigator.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"로컬 주문 1회");
        JsonObject state=Investigator.read(flow.resolve("state.json"));state.addProperty("next_action","MANUAL_FOLLOWUP_REQUIRED");WorkLifecycle.persist(flow.resolve("state.json"),state);
        ok(!NextAction.bool(a.show(),"reflection_matches_current_result"),"과거 반영을 현재 성공으로 재사용 금지");a.preview();ok(NextAction.bool(a.show(),"reflection_matches_current_result"),"새 결과 별도 미리보기");
        JsonObject evidence=new JsonObject();evidence.addProperty("scope","SYNTHETIC_READER_LOCAL_ENGINE_NO_ACTUAL_SALESFORCE");evidence.addProperty("new_live_ai_calls",0);evidence.add("view",a.show());WorkLifecycle.persist(f.dir().resolve("adapter-evidence.json"),evidence);
        System.out.println("LOCAL_EVIDENCE="+f.dir().resolve("adapter-evidence.json"));pass("existing-engine-dedupe-preview-separate-ledger-version");
        r.raw.addProperty("Description","변경 원문");WorkflowTest.rejected(()->a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model()));pass("changed-source-preserves-original");
    }
    static void credentials() throws Exception {
        Map<String,String> dirty=new HashMap<>();dirty.put("PATH","/bin");dirty.put("HOME","/safe");dirty.put("HERMES_HOME","/profile");dirty.put("SF_ACCESS_TOKEN","SENTINEL");dirty.put("SFDX_AUTH_URL","SENTINEL");dirty.put("AWS_SECRET_ACCESS_KEY","SENTINEL");dirty.put("OPENAI_API_KEY","SENTINEL");dirty.put("NODE_OPTIONS","SENTINEL");
        var clean=SalesforceAdapter.childEnvironment(dirty);ok(clean.equals(Map.of("PATH","/bin","HOME","/safe","HERMES_HOME","/profile")),"허용목록만 상속");pass("credential-environment-allowlist");
        Process child=SalesforceAdapter.isolatedModelProcess(List.of("/bin/sh","-c","test -z \"${SF_ACCESS_TOKEN:-}\" && test -z \"${SFDX_AUTH_URL:-}\" && test -z \"${OPENAI_API_KEY:-}\" && test -z \"${AWS_SECRET_ACCESS_KEY:-}\" && test -z \"${NODE_OPTIONS:-}\""),Path.of(System.getenv("TMPDIR")),dirty).start();
        ok(child.waitFor(5,java.util.concurrent.TimeUnit.SECONDS) && child.exitValue()==0,"실제 합성 자식 프로세스에도 자격증명 변수 없음");pass("isolated-child-process-credential-noninheritance");
        WorkflowTest.rejected(()->SalesforceAdapter.noLiveModel().call(List.of("hermes"),Path.of("."),java.time.Duration.ofSeconds(1)));pass("optional-denying-model-not-global-java-enforcement");
    }
    static void mockReflection() throws Exception {
        for(String mode:List.of("normal","lost","error","published","parent","body","partial","orphan","rewind")) try(var crm=new SalesforceConnectionTest.Crm()) {
            var f=VocWorkflowTest.fixture();var r=new Reader();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),r);
            Path flow=a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());String before=VocWorkflow.digest(flow.resolve("state.json"));
            var wire=new SalesforceAdapter.LoopbackReflection(crm.endpoint());
            if(mode.equals("lost")) {crm.lose=true;crm.hide=true;}
            if(mode.equals("error")) crm.fail=true;
            if(mode.equals("orphan")) {JsonObject c=a.preview().getAsJsonObject("payload").deepCopy();c.addProperty("Id","00a000000000001");crm.comments.add(c);}
            JsonObject first=a.reflectForTest(wire);
            if(Set.of("published","parent","body","partial").contains(mode)) {
                if(mode.equals("published")) crm.published=true;
                if(mode.equals("parent")) crm.wrongParent=true;
                if(mode.equals("body")) crm.comments.get(0).addProperty("CommentBody",VocIntake.string(crm.comments.get(0),"CommentBody")+"changed");
                if(mode.equals("partial")) crm.partial=true;
            }
            if(mode.equals("rewind")) {
                Path file=flow.getParent().resolve("mock-reflection.json");JsonObject saved=SalesforceConnection.read(file);saved.addProperty("attempted",false);saved.addProperty("mock_status","DRY_RUN");WorkLifecycle.persist(file,saved);
                WorkflowTest.rejected(()->a.reflectForTest(wire));ok(crm.posts==1,"모의 장부 되감기로 재송신 금지");
            } else {
                JsonObject second=a.reflectForTest(wire);
                if(mode.equals("normal")) ok(VocIntake.string(second,"mock_status").equals("VERIFIED") && crm.posts==1,"모의 POST 1회와 독립 GET");
                else if(mode.equals("lost")) {ok(VocIntake.string(first,"mock_status").equals("RESULT_UNKNOWN") && crm.posts==1,"응답 유실 재송신 금지");crm.hide=false;ok(VocIntake.string(a.reflectForTest(wire),"mock_status").equals("VERIFIED") && crm.posts==1,"GET만 복구");}
                else if(mode.equals("orphan")) ok(VocIntake.string(second,"mock_status").equals("HELD") && crm.posts==0,"장부 없는 marker 성공 금지");
                else ok(!VocIntake.string(second,"mock_status").equals("VERIFIED") && crm.posts==1,"모의 실패/불일치/미완료는 성공 아님");
            }
            ok(before.equals(VocWorkflow.digest(flow.resolve("state.json"))),"반영/복구에 엔진 무변경");
            ok(VocIntake.string(a.show(),"actual_salesforce_write_status").equals("BLOCKED"),"모의 성공도 실 반영 금지");pass("mock-reflection-"+mode);
        }
        for(String endpoint:List.of("https://example.salesforce.com","http://localhost:1234","http://127.0.0.1:1234/","http://user@127.0.0.1:1234")) WorkflowTest.rejected(()->new SalesforceAdapter.LoopbackReflection(endpoint));pass("no-real-write-transport");
    }
    static void readonlySourceChangeBeforePreview() throws Exception {
        var f=VocWorkflowTest.fixture();var r=new Reader();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),r);a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
        // 저장된 원문으로 만드는 미리보기는 외부 현재 상태 확인이 아니라고 명시해야 한다.
        ok(VocIntake.string(a.preview(),"source_verification_status").equals("STORED_SOURCE_NOT_CURRENT_VERIFICATION"),"미리보기의 과거 자료를 현재 Case 검증으로 가장 금지");pass("preview-labels-historical-source");
    }
    static void cliReplay() throws Exception {
        var f=VocWorkflowTest.fixture();Path replay=f.dir().resolve("replay");Files.createDirectory(replay);int[] count={0};var base=SalesforceConnectionTest.model();
        VocIntake.Transport recorder=(c,d,t)->{var answer=base.call(c,d,t);JsonObject event=VocIntake.parseObject(Files.readString(d.resolve("stdout.jsonl")).strip());WorkLifecycle.persist(replay.resolve((++count[0])+".json"),VocIntake.parseObject(VocIntake.string(event,"text")));return answer;};
        new SalesforceAdapter(f.dir().resolve("recording"),scope(true),new Reader()).receive(f.input(),f.config(),VocWorkflowTest.TOOL,recorder);
        JsonObject s=new JsonObject();s.addProperty("org_id",ORG);s.addProperty("case_id",CASE);s.addProperty("approved_synthetic",true);s.addProperty("subject","합성 제목");s.addProperty("description","합성 주문 미표시 문의");s.addProperty("order_id","ORDER-TEST-001");Path config=f.dir().resolve("scope.json");WorkLifecycle.persist(config,s);
        var bytes=new java.io.ByteArrayOutputStream();String[] args={"receive","--scope",config.toString(),"--registry",f.dir().resolve("cli").toString(),"--template",f.input().toString(),"--config",f.config().toString(),"--model-replay",replay.toString()};
        try(var out=new java.io.PrintStream(bytes)) {ok(SalesforceCli.cli(args,out,out,new Reader(),null)==0,"CLI 합성 재생으로 기존 엔진 완료 지점 도달");}
        JsonObject view=VocIntake.parseObject(bytes.toString(StandardCharsets.UTF_8));ok(VocIntake.string(view.getAsJsonObject("business_result"),"status").equals("WAITING_HUMAN"),"분류/조사/조치/화면검토 대기");
        pass("cli-offline-replay-to-existing-engine");
        // 실제 production SfReader/CLI 프로세스를 실행하되 sf 실행파일만 합성 응답자로 바꾼다.
        Path bin=Files.createDirectory(f.dir().resolve("fake-bin")),sf=bin.resolve("sf"),calls=f.dir().resolve("fake-sf-calls.txt");
        JsonObject org=new Reader().organization(),raw=new Reader().caseRecord(CASE);JsonArray orgRows=new JsonArray(),caseRows=new JsonArray();orgRows.add(org);caseRows.add(raw);
        JsonObject orgResult=new JsonObject(),caseResult=new JsonObject();for(JsonObject item:List.of(orgResult,caseResult)) {item.addProperty("done",true);item.addProperty("totalSize",1);}
        orgResult.add("records",orgRows);caseResult.add("records",caseRows);JsonObject orgEnvelope=new JsonObject(),caseEnvelope=new JsonObject();orgEnvelope.addProperty("status",0);orgEnvelope.add("result",orgResult);caseEnvelope.addProperty("status",0);caseEnvelope.add("result",caseResult);
        String script="#!/bin/sh\nset -eu\n[ -z \"${SF_ACCESS_TOKEN:-}\" ] && [ -z \"${SFDX_AUTH_URL:-}\" ] && [ -z \"${NODE_OPTIONS:-}\" ]\n[ \"$1 $2 $3\" = 'data query --query' ]\n[ \"$5 $6 $7\" = '--target-org voc --json' ]\ncase \"$4\" in\n'SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1') printf '%s' '"+orgEnvelope+"'; printf 'ORG\\n' >> '"+calls+"';;\n\"SELECT Id, Subject, Description, Order_Number__c, LastModifiedDate, IsClosed FROM Case WHERE Id = '"+CASE+"' LIMIT 1\") printf '%s' '"+caseEnvelope+"'; printf 'CASE\\n' >> '"+calls+"';;\n*) exit 42;;\nesac\n";
        script=script.replace("set -eu\n","# SYNTHETIC_SF_TEST_ONLY_NO_NETWORK\nset -eu\n[ -z \"${OPENAI_API_KEY:-}\" ] && [ -z \"${AWS_SECRET_ACCESS_KEY:-}\" ] && [ -z \"${UNRELATED_CREDENTIAL_SENTINEL:-}\" ] && [ -z \"${SF_ACCESS_TOKEN:-}\" ] && [ -z \"${SFDX_AUTH_URL:-}\" ] && [ -z \"${NODE_OPTIONS:-}\" ] || exit 91\n[ -n \"${HOME:-}\" ] && [ -n \"${PATH:-}\" ] && [ -n \"${HERMES_HOME:-}\" ] || exit 92\n");
        Files.writeString(sf,script);Files.setPosixFilePermissions(sf,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        List<String> command=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Dvoc.root="+WorkflowTest.ROOT,"-Dvoc.tool.home="+VocWorkflowTest.TOOL,"-cp",System.getProperty("java.class.path"),"SalesforceAdapterTest","--cli-with-fake-sf",sf.toString()));
        String[] processArgs=args.clone();processArgs[4]=f.dir().resolve("process-cli").toString();command.addAll(List.of(processArgs));
        ProcessBuilder pb=new ProcessBuilder(command).redirectErrorStream(true);pb.environment().put("PATH",bin+":"+System.getenv("PATH"));pb.environment().put("SF_ACCESS_TOKEN","SYNTHETIC_SENTINEL_NOT_SECRET");pb.environment().put("SFDX_AUTH_URL","SYNTHETIC_SENTINEL_NOT_SECRET");
        for(String key:List.of("OPENAI_API_KEY","AWS_SECRET_ACCESS_KEY","UNRELATED_CREDENTIAL_SENTINEL")) pb.environment().put(key,"SYNTHETIC_SENTINEL_NOT_SECRET");
        Process p=pb.start();ok(p.waitFor(60,java.util.concurrent.TimeUnit.SECONDS),"로컬 CLI 유한 실행");String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8);
        ok(p.exitValue()==0 && !output.contains("SYNTHETIC_SENTINEL_NOT_SECRET"),"production CLI/sf reader local fake process 성공과 비밀 출력 금지");
        JsonObject report=VocIntake.parseObject(output);ok(VocIntake.string(report.getAsJsonObject("business_result"),"status").equals("WAITING_HUMAN") && Files.readAllLines(calls).equals(List.of("ORG","ORG","CASE")),"고정 Org/지정 Case 명령만");
        WorkLifecycle.persist(f.dir().resolve("production-cli-local-evidence.json"),report);System.out.println("LOCAL_CLI_EVIDENCE="+f.dir());pass("cli-driver-pinned-fake-sf-reader-and-replay");
    }
    static void scratchBoundary() throws Exception {
        Path outside=Path.of(System.getenv("HERMES_HOME"),"outside-scratch-forbidden");
        WorkflowTest.rejected(()->new SalesforceAdapter(outside,scope(true),new Reader()));pass("registry-current-profile-scratch-only");
    }
    static void concurrencyAndIdentity() throws Exception {
        var f=VocWorkflowTest.fixture();var r=new Reader();Path registry=f.dir().resolve("registry");var a=new SalesforceAdapter(registry,scope(true),r);
        Path flow;try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {var one=pool.submit(()->a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model()));var two=pool.submit(()->a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model()));flow=one.get();ok(flow.equals(two.get()),"동시 수신 같은 flow");}
        ok(Investigator.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"동시 수신 로컬 주문 한 건");pass("concurrent-receive-one-start");
        var alias=new SalesforceAdapter.Scope("00D000000000001",CASE+"AAA",true,"합성 제목","합성 주문 미표시 문의","ORDER-TEST-001");
        WorkflowTest.rejected(()->new SalesforceAdapter(registry,alias,r).receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("alias 중복 start 금지");}));
        try(var entries=Files.list(registry)) {ok(entries.filter(path->path.getFileName().toString().startsWith("salesforce-readonly-")).count()==1,"원문표기 변경도 canonical 장부 하나");}JsonObject b=SalesforceConnection.read(flow.getParent().resolve("binding.json"));
        ok(VocIntake.string(b.getAsJsonObject("scope"),"org_id").equals(ORG) && VocIntake.string(b.getAsJsonObject("scope"),"org_identity").equals("00D000000000001"),"원문과 canonical 분리 보존");pass("literal-and-canonical-preserved-no-alias-duplicate");
        Path broken=f.dir().resolve("interrupted");var interrupted=new SalesforceAdapter(broken,scope(true),new Reader());Path held=interrupted.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new java.io.IOException("synthetic model interrupted");});String state=VocWorkflow.digest(held.resolve("state.json"));
        ok(interrupted.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("중단된 start 반복 금지");}).equals(held) && state.equals(VocWorkflow.digest(held.resolve("state.json"))),"중단 후 같은 실행과 근거 보존");pass("interrupted-model-no-automatic-retry");
        Path outside=f.dir().resolve("outside");Files.move(flow.resolve("work-records"),outside);Files.createSymbolicLink(flow.resolve("work-records"),outside);WorkflowTest.rejected(a::preview);pass("evidence-symlink-before-reader-blocked");
    }
    static void mockEndpointBinding() throws Exception {
        try(var one=new SalesforceConnectionTest.Crm();var two=new SalesforceConnectionTest.Crm()) {
            var f=VocWorkflowTest.fixture();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),new Reader());a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
            a.reflectForTest(new SalesforceAdapter.LoopbackReflection(one.endpoint()));
            WorkflowTest.rejected(()->a.reflectForTest(new SalesforceAdapter.LoopbackReflection(two.endpoint())));
            ok(two.gets==0 && two.posts==0,"저장된 endpoint 아닌 모의 서비스에 readback도 보내지 않음");pass("mock-endpoint-bound-to-attempt-ledger");
        }
    }
    static void configFormatting(String mode) throws Exception {
        var f=VocWorkflowTest.fixture();JsonObject config=Investigator.read(f.config());
        String text=mode.equals("compact")?config.toString()+"\n":VocIntake.JSON.toJson(config);
        Files.writeString(f.config(),text);var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),new Reader());
        Path flow=a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
        ok(!VocWorkflow.digest(f.config()).equals(VocWorkflow.digest(flow.resolve("config.json"))),"재현 fixture: 원본과 core 저장 바이트가 실제로 다름");
        ok(VocIntake.string(a.show().getAsJsonObject("business_result"),"status").equals("WAITING_HUMAN"),"config 표기와 무관하게 receive 후 show 허용");
        ok(VocIntake.string(a.preview(),"crm_status").equals("PREVIEW_ONLY"),"config 표기와 무관하게 preview 허용");
        String before=VocWorkflow.digest(flow.resolve("state.json"));ok(a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("재수신 모델 호출 금지");}).equals(flow),"같은 원본 재수신");
        Files.writeString(f.config(),text+" ");WorkflowTest.rejected(()->a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{throw new AssertionError("변경 config 엔진 호출 금지");}));
        ok(before.equals(VocWorkflow.digest(flow.resolve("state.json"))),"원본 config 변경 후 기존 엔진 보존");
        Files.writeString(flow.resolve("config.json"),Files.readString(flow.resolve("config.json"))+" ");WorkflowTest.rejected(a::show);WorkflowTest.rejected(a::preview);
        pass("config-format-"+mode+"-show-preview-and-original-change-guard");
    }
    static void initialSymlink(String kind) throws Exception {
        var f=VocWorkflowTest.fixture();JsonObject c=Investigator.read(f.config());Path template=f.input(),config=f.config(),tool=VocWorkflowTest.TOOL;
        if(kind.equals("template") || kind.equals("config")) {
            Path alias=f.dir().resolve("parent-link");Files.createSymbolicLink(alias,f.dir());
            if(kind.equals("template")) template=alias.resolve("input.json");else config=alias.resolve("config.json");
        } else if(kind.equals("tool")) {
            tool=f.dir().resolve("tool-link");Files.createSymbolicLink(tool,VocWorkflowTest.TOOL);
        } else {
            Path target=kind.equals("screen_review_policy")?VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json"):VocWorkflow.resolve(f.config(),VocIntake.string(c,kind));
            Path alias=f.dir().resolve("reference-parent-link");Files.createSymbolicLink(alias,target.getParent());c.addProperty(kind,alias.resolve(target.getFileName()).toString());WorkLifecycle.persist(f.config(),c);
        }
        var r=new Reader();var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),r);int[] models={0};var base=SalesforceConnectionTest.model();boolean rejected=false;
        try {a.receive(template,config,tool,(cmd,dir,timeout)->{models[0]++;return base.call(cmd,dir,timeout);});}catch(IllegalArgumentException expected) {rejected=true;}
        ok(rejected && r.orgReads==0 && r.caseReads==0 && models[0]==0,"초기 "+kind+" 부모 링크는 외부 읽기/엔진 진입 전에 거부해야 함");pass("initial-parent-symlink-"+kind+"-before-source-and-engine");
    }
    static void trustedJavaTransport() throws Exception {
        var f=VocWorkflowTest.fixture();int[] count={0};var synthetic=SalesforceConnectionTest.model();
        var a=new SalesforceAdapter(f.dir().resolve("registry"),scope(true),new Reader());Path flow=a.receive(f.input(),f.config(),VocWorkflowTest.TOOL,(c,d,t)->{count[0]++;return synthetic.call(c,d,t);});
        ok(count[0]==4 && VocIntake.string(a.show().getAsJsonObject("business_result"),"status").equals("WAITING_HUMAN"),"신뢰 Java 호출자의 transport를 실행하며 전역 차단/환경격리로 가장하지 않음");
        ok(Files.exists(flow.resolve("state.json")),"B 합성 주입 호환 유지");pass("trusted-java-model-injection-is-caller-responsibility");
    }
    static void transportChild(String[] args) throws Exception {
        SalesforceAdapter.Scope scope=SalesforceCli.scope(Path.of(args[2]));JsonObject result;
        if(args[1].equals("source")) result=new SalesforceCommentSource(scope,SalesforceAdapter.SfReader.forTest(scope,Path.of(args[4]))).fetch(java.time.Instant.parse(args[6]));
        else if(args[1].equals("writer-test")) result=SalesforceWriteTransport.exerciseForTest(scope,Path.of(args[3]),SalesforceConnection.read(Path.of(args[5])),Path.of(args[4]));
        else result=new SalesforceWriteTransport(scope,Path.of(args[3])).reflect(SalesforceConnection.read(Path.of(args[5])));
        System.out.println(result);
    }
    static void transportApi() throws Exception {
        var scope=scope(false);WorkflowTest.rejected(()->new SalesforceCommentSource(scope).fetch(java.time.Instant.EPOCH));
        WorkflowTest.rejected(()->new SalesforceWriteTransport(scope,Path.of(System.getenv("TMPDIR"),"never-create-production-writer")).reflect(new JsonObject()));
        pass("comment-source-and-production-writer-guard-api");
    }
    record TransportFixture(Path dir,Path scopeFile,Path state,Path audit,Path sf,Path preview,SalesforceAdapter.Scope scope) {}
    static JsonObject commentRow(String body) {
        JsonObject r=new JsonObject();r.addProperty("Id","00a000000000001AAA");r.addProperty("ParentId",CASE+"AAA");r.addProperty("CreatedById","005000000000001AAA");r.addProperty("CreatedDate","2026-11-21T00:00:01.000+0000");r.addProperty("CommentBody",body);r.addProperty("IsPublished",false);return r;
    }
    static JsonObject writerPreview(SalesforceAdapter.Scope scope) {
        JsonObject business=new JsonObject();business.addProperty("workflow_id","WF-"+UUID.randomUUID());business.addProperty("status","WAITING_HUMAN");business.addProperty("resolved",false);business.addProperty("customer_response_status","NOT_SENT");business.addProperty("next_action","REQUEST_SCREEN_FILTER_REVIEW");
        JsonObject p=new JsonObject();String digest=ReviewLedger.hash(business.toString()),marker="VOC-RESULT:"+ReviewLedger.hash(scope.key()+":"+digest);p.add("business_result",business);p.addProperty("result_digest",digest);p.addProperty("marker",marker);
        p.add("payload",SalesforceAdapter.resultPayload(scope,business));return p;
    }
    static TransportFixture transportFixture() throws Exception {
        Path d=Files.createTempDirectory(Path.of(System.getenv("TMPDIR")),"fake-sf-transport-");Path bin=Files.createDirectory(d.resolve("bin"));
        var scope=new SalesforceAdapter.Scope(ORG,CASE+"AAA",true,"합성 제목","합성 주문 미표시 문의","ORDER-TEST-001");
        JsonObject config=scope.json();config.remove("org_identity");config.remove("case_identity");Path scopeFile=d.resolve("scope.json");WorkLifecycle.persist(scopeFile,config);
        JsonObject f=new JsonObject();f.add("org",new Reader().organization());JsonObject source=new Reader().caseRecord(CASE);source.addProperty("Id",scope.caseId());f.add("case",source);
        f.add("comments",new JsonArray());f.addProperty("case_id",scope.caseId());f.addProperty("query_since","1970-01-01T00:00:00Z");Path state=d.resolve("fixture.json");WorkLifecycle.persist(state,f);
        Path preview=d.resolve("preview.json");WorkLifecycle.persist(preview,writerPreview(scope));Path sf=bin.resolve("sf");
        String python="""
            #!/usr/bin/env python3
            # SYNTHETIC_SF_TEST_ONLY_NO_NETWORK
            import json, os, pathlib, sys, time
            root=pathlib.Path('@@DIR@@')
            for key in ('SF_ACCESS_TOKEN','SFDX_AUTH_URL','OPENAI_API_KEY','AWS_SECRET_ACCESS_KEY','UNRELATED_CREDENTIAL_SENTINEL'):
                if os.environ.get(key): sys.exit(91)
            f=json.loads((root/'fixture.json').read_text()); a=sys.argv[1:]
            with (root/'audit.jsonl').open('a') as out: out.write(json.dumps(a)+'\\n')
            if f.get('remove_fake_after_first'):
                pathlib.Path(sys.argv[0]).rename(root/'removed-fake-after-first-call')
            def emit(result):
                print(json.dumps({'status':0,'result':result}))
            if a[:3]==['data','query','--query']:
                assert a[4:]==['--target-org','voc','--json']; q=a[3]
                if q=='SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1':
                    emit({'done':True,'totalSize':1,'records':[f['org']]})
                elif q=="SELECT Id, Subject, Description, Order_Number__c, LastModifiedDate, IsClosed FROM Case WHERE Id = '"+f['case_id']+"' LIMIT 1":
                    emit({'done':True,'totalSize':1,'records':[f['case']]})
                else:
                    expected="SELECT Id, ParentId, CreatedById, CreatedDate, CommentBody, IsPublished FROM CaseComment WHERE ParentId = '"+f['case_id']+"' AND IsPublished = false AND CreatedDate >= "+f['query_since']+" ORDER BY CreatedDate ASC, Id ASC LIMIT 101"
                    assert q==expected
                    if f.get('pause_comments') and not (root/'sf-query-paused').exists():
                        (root/'sf-query-paused').write_text('SYNTHETIC_QUERY_DELAY_NO_NETWORK')
                        deadline=time.monotonic()+15
                        while not (root/'sf-query-release').exists() and time.monotonic()<deadline: time.sleep(0.01)
                        assert (root/'sf-query-release').exists(), 'synthetic query release timeout'
                    r={'done':f.get('done',True),'totalSize':f.get('totalSize',len(f['comments'])),'records':f['comments']}
                    if 'nextRecordsUrl' in f: r['nextRecordsUrl']=f['nextRecordsUrl']
                    if f.get('query_error'): sys.exit(9)
                    emit(r)
            elif a[:3]==['api','request','rest']:
                assert a[3:9]==['/services/data/v65.0/sobjects/CaseComment','--target-org','voc','--method','POST','--body']
                assert len(a)==11 and a[9].startswith('@') and a[10]=='--json'
                if f.get('pause_post'):
                    (root/'sf-post-paused').write_text('SYNTHETIC_POST_DELAY_NO_NETWORK')
                    deadline=time.monotonic()+15
                    while not (root/'sf-post-release').exists() and time.monotonic()<deadline: time.sleep(0.01)
                    assert (root/'sf-post-release').exists(), 'synthetic post release timeout'
                path=pathlib.Path(a[9][1:]); assert path.is_relative_to(root)
                body=json.loads(path.read_text()); assert set(body)=={'ParentId','CommentBody','IsPublished'}
                assert body['ParentId']==f['case_id'] and body['IsPublished'] is False and len(body['CommentBody'].encode())<=4000
                f['posts']=f.get('posts',0)+1
                if f.get('mode')!='error':
                    row=dict(body,Id='00a'+str(f['posts']).zfill(12)+'AAA',CreatedById='005000000000001AAA',CreatedDate='2026-11-21T00:00:01.000+0000')
                    if f.get('mode')=='published': row['IsPublished']=True
                    if f.get('mode')=='parent': row['ParentId']='500000000000002AAA'
                    if f.get('mode')=='body': row['CommentBody']+='changed'
                    f['comments'].append(row)
                    if f.get('mode')=='partial': f['done']=False
                    if f.get('mode')=='duplicate':
                        other=dict(row,Id='00a000000000002AAA'); f['comments'].append(other)
                (root/'fixture.json').write_text(json.dumps(f))
                if f.get('mode') in ('lost','error'): sys.exit(9)
                emit({'statusCode':201,'headers':{},'body':{'id':'00a'+str(f['posts']).zfill(12)+'AAA','success':True,'errors':[]}})
            else: sys.exit(92)
            """.replace("@@DIR@@",d.toString());
        Files.writeString(sf,python);Files.setPosixFilePermissions(sf,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        return new TransportFixture(d,scopeFile,state,d.resolve("audit.jsonl"),sf,preview,scope);
    }
    record Child(int exit,String output) {}
    static Child transportRun(TransportFixture f,String mode) throws Exception {
        return transportRun(f,mode,"1970-01-01T00:00:00Z");
    }
    static Child transportRun(TransportFixture f,String mode,String since) throws Exception {
        List<String> c=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin/java").toString(),"--add-modules","jdk.httpserver","-Dvoc.root="+WorkflowTest.ROOT,"-cp",System.getProperty("java.class.path"),"SalesforceAdapterTest","--transport-child",mode,f.scopeFile().toString(),f.dir().resolve("writer-ledger").toString(),f.sf().toString(),f.preview().toString(),"1970-01-01T00:00:00Z"));
        c.set(c.size()-1,since);ProcessBuilder pb=new ProcessBuilder(c).redirectErrorStream(true);Path sentinel=f.dir().resolve("fallback-bin");String fallback=Files.isDirectory(sentinel)?sentinel+":" : "";pb.environment().put("PATH",f.sf().getParent()+":"+fallback+System.getenv("PATH"));for(String key:List.of("SF_ACCESS_TOKEN","SFDX_AUTH_URL","OPENAI_API_KEY","AWS_SECRET_ACCESS_KEY","UNRELATED_CREDENTIAL_SENTINEL")) pb.environment().put(key,"SYNTHETIC_SENTINEL_NOT_SECRET");
        Process p=pb.start();if(!p.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)) {p.destroyForcibly();throw new AssertionError("합성 sf 자식 유한 종료 필요");}String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8);ok(!output.contains("SYNTHETIC_SENTINEL_NOT_SECRET"),"자격증명 sentinel 출력 금지");return new Child(p.exitValue(),output);
    }
    static void sourceTransportTests() throws Exception {
        for(String mode:List.of("normal","unapproved","closed","source","org","parent","creator","id","body","published","date","old-date","partial","next","count","overflow","duplicate","query-error")) {
            var f=transportFixture();JsonObject fixture=SalesforceConnection.read(f.state());JsonArray rows=fixture.getAsJsonArray("comments");JsonObject row=commentRow("합성 담당자 응답 원문");rows.add(row);
            if(mode.equals("unapproved")) {JsonObject scope=SalesforceConnection.read(f.scopeFile());scope.addProperty("approved_synthetic",false);WorkLifecycle.persist(f.scopeFile(),scope);}
            if(mode.equals("closed")) fixture.getAsJsonObject("case").addProperty("IsClosed",true);
            if(mode.equals("source")) fixture.getAsJsonObject("case").addProperty("Description","허용하지 않은 원문");
            if(mode.equals("org")) {
                fixture.getAsJsonObject("org").addProperty("Id","00D000000000002EAA");
                ok(!SalesforceAdapter.sameId(VocIntake.string(fixture.getAsJsonObject("org"),"Id"),f.scope().orgId(),"00D"),"잘못된 org 시험은 정상 org와 실제로 달라야 함");
            }
            if(mode.equals("parent")) row.addProperty("ParentId","500000000000002AAA");
            if(mode.equals("creator")) row.addProperty("CreatedById","005000000000001AAB");
            if(mode.equals("id")) row.addProperty("Id","00a000000000001AAB");
            if(mode.equals("body")) row.addProperty("CommentBody","한".repeat(1400));
            if(mode.equals("published")) row.addProperty("IsPublished",true);
            if(mode.equals("date")) row.addProperty("CreatedDate","not-a-date");
            if(mode.equals("old-date")) row.addProperty("CreatedDate","1969-12-31T23:59:59Z");
            if(mode.equals("partial")) fixture.addProperty("done",false);
            if(mode.equals("next")) fixture.addProperty("nextRecordsUrl","/services/data/v65.0/query/next");
            if(mode.equals("count")) fixture.addProperty("totalSize",2);
            if(mode.equals("overflow")) {rows.remove(0);for(int i=1;i<=101;i++) {JsonObject extra=commentRow("합성");extra.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",i));rows.add(extra);}}
            if(mode.equals("duplicate")) rows.add(row.deepCopy());if(mode.equals("query-error")) fixture.addProperty("query_error",true);WorkLifecycle.persist(f.state(),fixture);
            Child result=transportRun(f,"source");
            if(mode.equals("normal")) {ok(result.exit()==0,"실제 sf subprocess 모양의 fake 조회 성공: "+result.output());JsonObject page=VocIntake.parseObject(result.output());JsonObject first=page.getAsJsonArray("records").get(0).getAsJsonObject();ok(first.get("Id").equals(row.get("Id")) && VocIntake.string(first,"id_identity").equals("00a000000000001") && first.get("CreatedById").equals(row.get("CreatedById")),"원문/identity 분리와 본문/작성자 보존");}
            else {ok(result.exit()!=0,"오류/미승인 페이지 성공 금지: "+mode);if(mode.equals("unapproved")) ok(!Files.exists(f.audit()),"미승인 sf zero calls");
                if(Set.of("closed","source","org").contains(mode)) ok(!Files.readString(f.audit()).contains("FROM CaseComment"),"org/원문/종료 검증 실패 전 댓글 조회 금지");}
            pass("comment-source-fake-sf-"+mode);
        }
    }
    static void writerTransportTests() throws Exception {
        for(String mode:List.of("normal","lost","error","published","parent","body","partial","duplicate","production")) {
            var f=transportFixture();JsonObject fixture=SalesforceConnection.read(f.state());fixture.addProperty("mode",mode);WorkLifecycle.persist(f.state(),fixture);
            Child first=transportRun(f,mode.equals("production")?"writer-production":"writer-test");
            if(mode.equals("production")) {ok(first.exit()!=0 && !Files.exists(f.audit()) && !Files.exists(f.dir().resolve("writer-ledger")),"production은 sf/장부/본문 생성 전 무조건 거부");}
            else {ok(first.exit()==0,"합성 write adapter 실행 결과 장부 반환: "+first.output());Child second=transportRun(f,"writer-test");ok(second.exit()==0,"같은 시도 readback만 복구");JsonObject result=VocIntake.parseObject(second.output()),after=SalesforceConnection.read(f.state());ok(WorkLedger.integer(after,"posts")==1,"모든 모드에서 POST 최대1");
                boolean success=VocIntake.string(result,"status").equals("VERIFIED");ok(success==Set.of("normal","lost").contains(mode),"독립 readback에 따른 모의 성공/불명 구분: "+mode);ok(VocIntake.string(result,"actual_salesforce_write_status").equals("BLOCKED"),"모의 sf 성공도 실제쓰기BLOCKED");
                if(mode.equals("normal")) {WorkLifecycle.persist(f.dir().resolve("writer-evidence.json"),result);System.out.println("LOCAL_WRITER_EVIDENCE="+f.dir());}
            }
            pass("write-transport-fake-sf-"+mode);
        }
    }
    static void invalidSinceBeforeExecution() throws Exception {
        var f=transportFixture();Child result=transportRun(f,"source","1969-12-31T23:59:59Z");
        ok(result.exit()!=0 && !Files.exists(f.audit()),"잘못된 since는 Case/Org sf 조회보다 먼저 거부해야 함");pass("invalid-since-zero-sf-calls");
    }
    static void sourceBoundaryContract() throws Exception {
        for(int count:List.of(0,100)) {
            var f=transportFixture();JsonObject fixture=SalesforceConnection.read(f.state());JsonArray rows=fixture.getAsJsonArray("comments");
            for(int i=1;i<=count;i++) {JsonObject row=commentRow("합성");row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",i));rows.add(row);}WorkLifecycle.persist(f.state(),fixture);
            Child result=transportRun(f,"source");ok(result.exit()==0 && WorkLedger.integer(VocIntake.parseObject(result.output()),"totalSize")==count,"빈 페이지/허용 최대100 모두 완전 페이지 반환");pass("comment-source-boundary-"+count);
        }
        var f=transportFixture();JsonObject fixture=SalesforceConnection.read(f.state());fixture.addProperty("query_since","2026-11-21T00:00:00.123Z");JsonObject row=commentRow("합성 경계 원문");row.addProperty("CreatedDate","2026-11-21T00:00:00.123+0000");fixture.getAsJsonArray("comments").add(row);WorkLifecycle.persist(f.state(),fixture);
        Child result=transportRun(f,"source","2026-11-21T00:00:00.123999999Z");ok(result.exit()==0,"밀리초 내림으로 겹치는 댓글을 누락하지 않음");JsonObject page=VocIntake.parseObject(result.output());
        ok(VocIntake.string(page,"since").equals("2026-11-21T00:00:00.123999999Z") && VocIntake.string(page,"query_since").equals("2026-11-21T00:00:00.123Z")
            && page.getAsJsonArray("records").get(0).getAsJsonObject().get("CreatedDate").equals(row.get("CreatedDate")),"원문 날짜/요청 since와 query 경계 분리");pass("comment-source-inclusive-boundary-and-raw-date");
        WorkflowTest.rejected(()->new SalesforceCommentSource(scope(true),new SalesforceAdapter.SfReader(scope(false))));pass("comment-source-reader-scope-mismatch-zero-calls");
    }
    static void writerExistingEngineAndBarrier() throws Exception {
        var f=transportFixture();var wf=VocWorkflowTest.fixture();var r=new Reader();r.raw.addProperty("Id",f.scope().caseId());
        var adapter=new SalesforceAdapter(f.dir().resolve("engine-registry"),f.scope(),r);Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
        WorkLifecycle.persist(f.preview(),adapter.preview());String state=VocWorkflow.digest(flow.resolve("state.json"));Child first=transportRun(f,"writer-test");
        ok(first.exit()==0 && VocIntake.string(VocIntake.parseObject(first.output()),"status").equals("VERIFIED"),"기존 엔진 실제 preview를 같은 serializer/독립 readback으로 연결");
        ok(state.equals(VocWorkflow.digest(flow.resolve("state.json"))) && Investigator.read(WorkflowTest.orderBackend(flow).resolve("service.json")).getAsJsonArray("receipts").size()==1,"쓰기/복구는 엔진/주문 재실행 없음");
        Path record=f.dir().resolve("writer-ledger").resolve(f.scope().key()).resolve("reflection.json");JsonObject saved=SalesforceConnection.read(record);saved.addProperty("attempted",false);saved.addProperty("status","DRY_RUN");WorkLifecycle.persist(record,saved);
        Child blocked=transportRun(f,"writer-test");ok(blocked.exit()!=0 && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1,"reflection 되감기도 독립 시도 장벽으로 POST차단");pass("write-transport-existing-engine-preview-and-durable-barrier");
        var orphan=transportFixture();JsonObject fixture=SalesforceConnection.read(orphan.state()),preview=SalesforceConnection.read(orphan.preview());JsonObject row=commentRow(VocIntake.string(preview.getAsJsonObject("payload"),"CommentBody"));fixture.getAsJsonArray("comments").add(row);WorkLifecycle.persist(orphan.state(),fixture);
        Child result=transportRun(orphan,"writer-test");ok(result.exit()==0 && VocIntake.string(VocIntake.parseObject(result.output()),"status").equals("HELD") && !SalesforceConnection.read(orphan.state()).has("posts"),"시도 없는 기존 marker로 POST나 성공표시 금지");pass("write-transport-orphan-marker-no-post");
    }
    static void fakeFallback(String target,String failure) throws Exception {
        var f=transportFixture();Path bin=Files.createDirectory(f.dir().resolve("fallback-bin")),sentinel=bin.resolve("sf"),marker=f.dir().resolve("FALLBACK-SENTINEL-RAN");
        Files.writeString(sentinel,"#!/bin/sh\nprintf 'sentinel\\n' >> '"+marker+"'\nexit 73\n");Files.setPosixFilePermissions(sentinel,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        if(failure.equals("missing")) Files.move(f.sf(),f.dir().resolve("removed-fake-before-start"));
        else if(failure.equals("nonexec")) Files.setPosixFilePermissions(f.sf(),java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        else {JsonObject state=SalesforceConnection.read(f.state());state.addProperty("remove_fake_after_first",true);WorkLifecycle.persist(f.state(),state);}
        Child result=transportRun(f,target.equals("source")?"source":"writer-test");
        ok(!Files.exists(marker),"명시 fake "+target+"/"+failure+" 실패 시 PATH 후순위 sf sentinel을 절대 실행하면 안 됨");
        ok(result.exit()!=0 || !VocIntake.string(VocIntake.parseObject(result.output()),"status").equals("VERIFIED"),"실행 불가 fake에서 성공 금지");
        JsonObject after=SalesforceConnection.read(f.state());ok(!after.has("posts"),"fake 읽기 실패 뒤 POST 금지");pass("pinned-fake-no-fallback-"+target+"-"+failure);
    }
    static void tamperedPayload() throws Exception {
        var f=transportFixture();JsonObject preview=SalesforceConnection.read(f.preview());String marker=VocIntake.string(preview,"marker");
        preview.getAsJsonObject("payload").addProperty("CommentBody",marker+"\n전체 해결 완료. 고객 발송 완료.");WorkLifecycle.persist(f.preview(),preview);
        Child result=transportRun(f,"writer-test");ok(result.exit()!=0 && !Files.exists(f.audit()) && !Files.exists(f.dir().resolve("writer-ledger")),"marker를 보존한 본문 거짓 변경은 subprocess/장부 이전 거부해야 함");pass("writer-rejects-marker-preserving-whole-body-tamper");
    }
    static void mandatorySafetyRegressions() throws Exception {
        for(String mode:List.of("reverse-date","reverse-id")) {
            var f=transportFixture();JsonObject state=SalesforceConnection.read(f.state());JsonObject first=commentRow("합성 첫 댓글"),second=commentRow("합성 둘째 댓글");second.addProperty("Id","00a000000000002AAA");
            if(mode.equals("reverse-date")) {first.addProperty("CreatedDate","2026-11-21T00:00:02Z");second.addProperty("CreatedDate","2026-11-21T00:00:01Z");}
            else {first.addProperty("Id","00a000000000002AAA");second.addProperty("Id","00a000000000001AAA");}
            state.getAsJsonArray("comments").add(first);state.getAsJsonArray("comments").add(second);WorkLifecycle.persist(f.state(),state);
            ok(transportRun(f,"source").exit()!=0,"서로 다른 댓글 정렬 모순 거부: "+mode);pass("existing-source-safety-"+mode);
        }
        for(String mode:List.of("changed","truncated","missing","barrier-only")) {
            var f=transportFixture();Child initial=transportRun(f,"writer-test");ok(initial.exit()==0 && VocIntake.string(VocIntake.parseObject(initial.output()),"status").equals("VERIFIED"),"새 격리 정상 송신 후 장벽 변조 시험");
            Path entry=f.dir().resolve("writer-ledger").resolve(f.scope().key()),barrier=entry.resolve("send-attempt.json"),reflection=entry.resolve("reflection.json");
            if(mode.equals("changed")) {JsonObject value=SalesforceConnection.read(barrier);value.addProperty("test_executable","changed");WorkLifecycle.persist(barrier,value);}
            if(mode.equals("truncated")) Files.writeString(barrier,"{");
            if(mode.equals("missing")) Files.move(barrier,entry.resolve("removed-send-attempt.json"));
            if(mode.equals("barrier-only")) Files.move(reflection,entry.resolve("removed-reflection.json"));
            long calls=Files.readAllLines(f.audit()).size();Child retry=transportRun(f,"writer-test");
            ok(retry.exit()!=0 && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1 && Files.readAllLines(f.audit()).size()==calls,"장벽 손상/유실은 sf조회와 재POST 없이 보류: "+mode);pass("existing-writer-safety-barrier-"+mode);
        }
    }
    static JsonObject executionPolicy(SalesforceAdapter.Scope scope,Path registry,Path stop) {
        JsonObject p=new JsonObject();p.addProperty("schema_version",1);JsonObject s=scope.json();s.remove("org_identity");s.remove("case_identity");p.add("scope",s);
        p.addProperty("registry",registry.toAbsolutePath().toString());p.addProperty("expires_at",java.time.Instant.now().plusSeconds(600).toString());
        p.addProperty("allow_live_model",true);p.addProperty("allow_internal_comment",true);p.addProperty("automation_safety_reviewed",true);p.addProperty("stop_file",stop.toAbsolutePath().toString());return p;
    }
    static void policyCliContract() throws Exception {
        var f=VocWorkflowTest.fixture();Path registry=f.dir().resolve("policy-cli"),policy=f.dir().resolve("execution-policy.json"),scopeFile=f.dir().resolve("scope.json"),stop=f.dir().resolve("STOP");
        JsonObject p=executionPolicy(scope(true),registry,stop);WorkLifecycle.persist(policy,p);WorkLifecycle.persist(scopeFile,p.getAsJsonObject("scope"));
        String[] args={"receive","--scope",scopeFile.toString(),"--registry",registry.toString(),"--template",f.input().toString(),"--config",f.config().toString(),"--execution-policy",policy.toString()};
        var bytes=new java.io.ByteArrayOutputStream();int[] calls={0};var base=SalesforceConnectionTest.model();
        try(var out=new java.io.PrintStream(bytes)) {ok(SalesforceCli.cli(args,out,out,new Reader(),(c,d,t)->{calls[0]++;return base.call(c,d,t);})==0,"명시 단일 Scope 정책 CLI는 기존 엔진까지 연결돼야 함: "+bytes);}
        ok(calls[0]==4,"기존 엔진 4회 합성 transport");String state=VocWorkflow.digest(registry.resolve(scope(true).key()).resolve("workflow/state.json"));
        for(String mode:List.of("model-denied","expired","other-registry","other-case","stopped")) {
            JsonObject bad=p.deepCopy();if(mode.equals("model-denied")) bad.addProperty("allow_live_model",false);
            if(mode.equals("expired")) bad.addProperty("expires_at","2020-01-01T00:00:00Z");if(mode.equals("other-registry")) bad.addProperty("registry",f.dir().resolve("elsewhere").toString());
            if(mode.equals("other-case")) bad.getAsJsonObject("scope").addProperty("case_id","500000000000002");
            if(mode.equals("stopped")) Files.writeString(stop,"stop");WorkLifecycle.persist(policy,bad);
            try(var out=new java.io.PrintStream(bytes)) {ok(SalesforceCli.cli(args,out,out,new Reader(),(c,d,t)->{throw new AssertionError("정책 차단 뒤 모델 금지");})==1,"정책 거부: "+mode);}
            Files.deleteIfExists(stop);ok(state.equals(VocWorkflow.digest(registry.resolve(scope(true).key()).resolve("workflow/state.json"))),"정책 거부 기존 엔진 보존");pass("policy-cli-"+mode);
        }
        pass("policy-cli-existing-engine-single-scope");
    }
    static void liveModelEnvironment() throws Exception {
        Path d=Files.createTempDirectory(Path.of(System.getenv("TMPDIR")),"fake-model-"),bin=Files.createDirectory(d.resolve("bin")),fake=bin.resolve("hermes");
        Files.writeString(fake,"#!/bin/sh\n# SYNTHETIC_MODEL_ONLY_NO_NETWORK\nfor key in SF_ACCESS_TOKEN SFDX_AUTH_URL OPENAI_API_KEY AWS_SECRET_ACCESS_KEY UNRELATED_CREDENTIAL_SENTINEL NODE_OPTIONS; do eval \"value=\\${$key-}\"; [ -z \"$value\" ] || exit 91; done\nprintf '{\"type\":\"result\",\"exit_code\":0,\"error\":null,\"session_id\":\"fake-environment\",\"text\":\"synthetic\"}\\n'\n");
        Files.setPosixFilePermissions(fake,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        Map<String,String> env=new HashMap<>(System.getenv());env.put("PATH",bin+":/usr/bin:/bin");for(String k:List.of("SF_ACCESS_TOKEN","SFDX_AUTH_URL","OPENAI_API_KEY","AWS_SECRET_ACCESS_KEY","UNRELATED_CREDENTIAL_SENTINEL","NODE_OPTIONS")) env.put(k,"SYNTHETIC_SENTINEL_NOT_SECRET");
        Path registry=d.resolve("registry"),run=registry.resolve(scope(true).key()).resolve("workflow/fake-run"),pf=d.resolve("policy.json");Files.createDirectories(run);WorkLifecycle.persist(pf,executionPolicy(scope(true),registry,d.resolve("STOP")));
        Path request=run.resolve("request.txt");Files.writeString(request,"synthetic");
        List<String> core=List.of("hermes","chat","--resume","fake-session","--query-file",request.toString(),"--format","stream-json");
        List<String> command=SalesforceAdapter.modelCommand(core,run,env);
        ProcessBuilder pb=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-cp",System.getProperty("java.class.path"),"SalesforceAdapterTest","--policy-model-child",pf.toString(),registry.toString(),run.toString());pb.environment().clear();pb.environment().putAll(env);pb.redirectErrorStream(true);Process child=pb.start();ok(child.waitFor(15,java.util.concurrent.TimeUnit.SECONDS) && child.exitValue()==0,"실제 policy.model(null)→callHermes→env -i→fake child에서 부모 sentinel 비상속: "+new String(child.getInputStream().readAllBytes(),StandardCharsets.UTF_8));
        ok(command.contains("gpt-6.1-sol-900k") && command.contains("openai-codex") && command.contains("--safe-mode") && command.contains("--toolsets") && command.contains("fake-session"),"모델/provider/tools/세션 계약 유지");
        ok(!Files.readString(run.resolve("stdout.jsonl")).contains("SENTINEL"),"sentinel 저장 금지");pass("policy-live-model-real-child-environment-allowlist");
    }
    static void policyWriter() throws Exception {
        for(String mode:List.of("normal","lost","safety-denied","write-denied","stopped","source-changed","unknown-version","roundtrip")) {
            var f=transportFixture();var wf=VocWorkflowTest.fixture();Path registry=f.dir().resolve("engine-registry"),pf=f.dir().resolve("policy.json"),stop=f.dir().resolve("STOP");
            JsonObject config=SalesforceConnection.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
            var r=new Reader();r.raw.addProperty("Id",f.scope().caseId());var adapter=new SalesforceAdapter(registry,f.scope(),r);Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,SalesforceConnectionTest.model());
            JsonObject p=executionPolicy(f.scope(),registry,stop);if(mode.equals("safety-denied")) p.addProperty("automation_safety_reviewed",false);if(mode.equals("write-denied")) p.addProperty("allow_internal_comment",false);WorkLifecycle.persist(pf,p);
            var policy=SalesforceAdapter.ExecutionPolicy.load(pf,f.scope(),registry);String state=VocWorkflow.digest(flow.resolve("state.json"));
            if(mode.equals("stopped")) Files.writeString(stop,"stop");if(mode.equals("source-changed")) r.raw.addProperty("Description","변경");
            if(Set.of("safety-denied","write-denied","stopped","source-changed").contains(mode)) {
                WorkflowTest.rejected(()->adapter.reflectWithPolicy(policy,f.sf()));ok(!Files.exists(f.audit()),"정책/원문 차단 전 sf subprocess0");
            } else {
                boolean lost=Set.of("lost","unknown-version").contains(mode);JsonObject fixture=SalesforceConnection.read(f.state());if(lost) fixture.addProperty("mode","lost");WorkLifecycle.persist(f.state(),fixture);
                JsonObject first=adapter.reflectWithPolicy(policy,f.sf());ok(VocIntake.string(first,"status").equals(lost?"RESULT_UNKNOWN":"VERIFIED"),"정상/응답유실 분리");
                if(mode.equals("unknown-version")) {
                    JsonObject changed=VocWorkflow.load(flow);changed.addProperty("next_action","MANUAL_FOLLOWUP_REQUIRED");WorkLifecycle.persist(flow.resolve("state.json"),changed);long calls=Files.readAllLines(f.audit()).size();
                    WorkflowTest.rejected(()->adapter.reflectWithPolicy(policy,f.sf()));ok(Files.readAllLines(f.audit()).size()==calls && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1,"이전 불명 버전이 있으면 새 버전 POST/조회도 금지");pass("policy-writer-unknown-version");continue;
                }
                JsonObject second=adapter.reflectWithPolicy(policy,f.sf());ok(VocIntake.string(second,"status").equals("VERIFIED") && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1,"독립 GET 복구, POST1회");
                if(mode.equals("normal")) {ok(VocIntake.string(adapter.show(),"reflection_status").equals("VERIFIED"),"통합 show가 현재 결과의 실제/합성 반영상태를 읽어야 함");}
                if(mode.equals("roundtrip")) {
                    ScreenReview.accept(flow,"HUMAN-TEST-001");ScreenReviewTest.humanFix(flow);ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"POLICY-ROUNDTRIP","CORRECTION_REPORTED"));
                    ok(VocIntake.string(adapter.show(),"reflection_status").equals("STALE_REFLECTION"),"사람 응답 이후 과거 반영은 stale");
                    JsonObject reflected=adapter.reflectWithPolicy(policy,f.sf());ok(VocIntake.string(reflected,"status").equals("VERIFIED") && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==2,"같은 Case 변경 결과만 재반영");
                    ok(VocIntake.string(adapter.show().getAsJsonObject("business_result"),"status").equals("READY_FOR_CLOSEOUT") && WorkLedger.integer(VocWorkflow.load(flow),"ai_calls")==4 && ScreenReviewTest.http(flow,"POST")==1,"기존 검증/문의번호 유지, 모델/주문 무재실행");
                    WorkLifecycle.persist(f.dir().resolve("policy-roundtrip-proof.json"),adapter.show());System.out.println("POLICY_ROUNDTRIP_PROOF="+f.dir().resolve("policy-roundtrip-proof.json"));state=VocWorkflow.digest(flow.resolve("state.json"));
                }
            }
            ok(state.equals(VocWorkflow.digest(flow.resolve("state.json"))),"반영/복구에 엔진 재실행 없음");pass("policy-writer-"+mode);
        }
    }
    static void historicalReadback(String mode) throws Exception {
        var f=transportFixture();var wf=VocWorkflowTest.fixture();JsonObject config=SalesforceConnection.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
        Path registry=f.dir().resolve("engine-registry"),pf=f.dir().resolve("policy.json");var reader=new Reader();reader.raw.addProperty("Id",f.scope().caseId());var adapter=new SalesforceAdapter(registry,f.scope(),reader);int[] models={0};var base=SalesforceConnectionTest.model();
        Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,(c,d,t)->{models[0]++;return base.call(c,d,t);});WorkLifecycle.persist(pf,executionPolicy(f.scope(),registry,f.dir().resolve("STOP")));var policy=SalesforceAdapter.ExecutionPolicy.load(pf,f.scope(),registry);
        JsonObject fixture=SalesforceConnection.read(f.state());fixture.addProperty("mode","lost");WorkLifecycle.persist(f.state(),fixture);JsonObject first=adapter.reflectWithPolicy(policy,f.sf());ok(VocIntake.string(first,"status").equals("RESULT_UNKNOWN"),"과거 송신 응답유실 재현");String digest=VocIntake.string(first.getAsJsonObject("binding").getAsJsonObject("preview"),"result_digest");
        ScreenReview.accept(flow,"HUMAN-TEST-001");ScreenReviewTest.humanFix(flow);ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"HISTORY-CHANGE","CORRECTION_REPORTED"));WorkflowTest.rejected(()->adapter.reflectWithPolicy(policy,f.sf()));String state=VocWorkflow.digest(flow.resolve("state.json"));long gets=ScreenReviewTest.http(flow,"GET"),posts=ScreenReviewTest.http(flow,"POST");
        Path version=registry.resolve(f.scope().key()).resolve("policy-reflections").resolve(digest),record=version.resolve("reflection.json"),barrier=version.resolve("send-attempt.json");
        if(mode.equals("missing-barrier")) Files.move(barrier,version.resolve("preserved-barrier.json"));
        if(mode.equals("corrupt-state")) Files.writeString(record,"{broken");
        if(mode.equals("body-tamper")) Files.writeString(version.resolve("request-body.json"),"{}\n");
        if(mode.equals("payload-tamper")) {JsonObject attempt=SalesforceConnection.read(barrier);attempt.getAsJsonObject("preview").getAsJsonObject("payload").addProperty("CommentBody","invented result");WorkLifecycle.persist(barrier,attempt);JsonObject saved=SalesforceConnection.read(record);saved.add("binding",attempt);WorkLifecycle.persist(record,saved);}
        if(mode.equals("unattempted")) {JsonObject saved=SalesforceConnection.read(record);saved.addProperty("attempted",false);WorkLifecycle.persist(record,saved);}
        if(mode.equals("scope-tamper")) {JsonObject attempt=SalesforceConnection.read(barrier);attempt.getAsJsonObject("scope").addProperty("case_id","500000000000099");WorkLifecycle.persist(barrier,attempt);}
        if(mode.equals("policy-expired") || mode.equals("policy-changed")) {JsonObject changed=SalesforceConnection.read(pf);if(mode.equals("policy-expired")) changed.addProperty("expires_at","2020-01-01T00:00:00Z");else changed.addProperty("allow_live_model",false);WorkLifecycle.persist(pf,changed);}
        if(mode.equals("stopped")) Files.writeString(f.dir().resolve("STOP"),"stop");
        if(mode.equals("read-revoked")) {Path file=flow.resolve("screen-review-policy.json");JsonObject changed=SalesforceConnection.read(file);changed.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(file,changed);}
        if(Set.of("absent","readback-body","readback-duplicate","readback-partial","source-changed").contains(mode)) {fixture=SalesforceConnection.read(f.state());if(mode.equals("absent")) fixture.add("comments",new JsonArray());if(mode.equals("readback-body")) fixture.getAsJsonArray("comments").get(0).getAsJsonObject().addProperty("CommentBody",VocIntake.string(fixture.getAsJsonArray("comments").get(0).getAsJsonObject(),"CommentBody")+" changed");if(mode.equals("readback-duplicate")) {JsonObject duplicate=fixture.getAsJsonArray("comments").get(0).getAsJsonObject().deepCopy();duplicate.addProperty("Id","00a000000000002AAA");fixture.getAsJsonArray("comments").add(duplicate);}if(mode.equals("readback-partial")) fixture.addProperty("done",false);if(mode.equals("source-changed")) fixture.getAsJsonObject("case").addProperty("Description","changed");WorkLifecycle.persist(f.state(),fixture);}
        long calls=Files.readAllLines(f.audit()).size();String beforeRecord=VocWorkflow.digest(record);
        String[] args={"recover-readback","--scope",f.scopeFile().toString(),"--registry",registry.toString(),"--execution-policy",pf.toString(),"--result-digest",mode.equals("invalid-digest")?"../invalid":mode.equals("missing-version")?"0".repeat(64):digest};var bytes=new java.io.ByteArrayOutputStream();int exit;
        boolean late=Set.of("late-read-revoked","late-stop").contains(mode);
        if(late) {fixture=SalesforceConnection.read(f.state());fixture.addProperty("pause_comments",true);WorkLifecycle.persist(f.state(),fixture);}
        try(var out=new java.io.PrintStream(bytes)) {
            if(late) {
                try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
                    var recovering=pool.submit(()->SalesforceCli.cli(args,out,out,SalesforceAdapter.SfReader.forTest(f.scope(),f.sf()),(c,d,t)->{throw new AssertionError("복구 새 AI 금지");}));
                    try {waitMarker(f.dir().resolve("sf-query-paused"));if(mode.equals("late-stop")) Files.writeString(f.dir().resolve("STOP"),"stop");else {Path file=flow.resolve("screen-review-policy.json");JsonObject changed=SalesforceConnection.read(file);changed.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(file,changed);}}finally {Files.writeString(f.dir().resolve("sf-query-release"),"release");}
                    exit=recovering.get(30,java.util.concurrent.TimeUnit.SECONDS);
                }
            } else exit=SalesforceCli.cli(args,out,out,SalesforceAdapter.SfReader.forTest(f.scope(),f.sf()),(c,d,t)->{throw new AssertionError("복구 새 AI 금지");});
        }
        if(!mode.equals("normal")) {
            boolean queried=Set.of("absent","readback-body","readback-duplicate","readback-partial","source-changed").contains(mode);ok(exit==(queried?2:1),"허용 안 된 복구 정확 보류: "+mode+" exit="+exit+" "+bytes);
            ok(WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1 && models[0]==4 && state.equals(VocWorkflow.digest(flow.resolve("state.json"))) && gets==ScreenReviewTest.http(flow,"GET") && posts==ScreenReviewTest.http(flow,"POST"),"보류 복구도 송신/엔진/AI/업무 재실행0");
            if(queried) ok(VocIntake.string(VocIntake.parseObject(bytes.toString(StandardCharsets.UTF_8)),"status").equals("RESULT_UNKNOWN"),"불충분 readback 성공 금지");else ok((late || calls==Files.readAllLines(f.audit()).size()) && beforeRecord.equals(VocWorkflow.digest(record)),"손상/권한/정책 차단은 새 조회(늦은 회수 제외)/원기록 변경0");pass("historical-readback-guard-"+mode);return;
        }
        ok(exit==0,"업무 변경 뒤 과거 시도 readback 전용 CLI 복구 필요: exit="+exit+" "+bytes);JsonObject recovered=VocIntake.parseObject(bytes.toString(StandardCharsets.UTF_8));ok(VocIntake.string(recovered,"status").equals("VERIFIED") && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1,"옛 시도 확인은 POST 추가0");
        ok(!NextAction.bool(adapter.show(),"reflection_matches_current_result") && VocIntake.string(adapter.show(),"reflection_status").equals("STALE_REFLECTION"),"옛 버전 확인을 현재 결과 반영으로 표시 금지");ok(state.equals(VocWorkflow.digest(flow.resolve("state.json"))) && models[0]==4 && gets==ScreenReviewTest.http(flow,"GET") && posts==ScreenReviewTest.http(flow,"POST"),"복구는 start/resume/AI/업무 GET/POST0");
        fixture=SalesforceConnection.read(f.state());fixture.remove("mode");WorkLifecycle.persist(f.state(),fixture);ok(VocIntake.string(adapter.reflectWithPolicy(policy,f.sf()),"status").equals("VERIFIED") && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==2,"과거 확인 뒤 별도 현재 결과 송신 허용");
        WorkLifecycle.persist(f.dir().resolve("historical-readback-proof.json"),recovered);System.out.println("HISTORICAL_READBACK_PROOF="+f.dir().resolve("historical-readback-proof.json"));pass("historical-readback-cli-after-business-change-no-reexecution");
    }
    static void waitMarker(Path marker) throws Exception {
        long deadline=System.nanoTime()+java.time.Duration.ofSeconds(15).toNanos();
        while(!Files.exists(marker) && System.nanoTime()<deadline) Thread.sleep(10);
        ok(Files.exists(marker),"명시 fake-sf의 지연 경계에 도달해야 함");
    }
    static void preSendFreshness(String mode) throws Exception {
        var f=transportFixture();var wf=VocWorkflowTest.fixture();JsonObject config=SalesforceConnection.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
        Path registry=f.dir().resolve("engine-registry"),pf=f.dir().resolve("policy.json");var reader=new Reader();reader.raw.addProperty("Id",f.scope().caseId());var adapter=new SalesforceAdapter(registry,f.scope(),reader);int[] models={0};var base=SalesforceConnectionTest.model();
        Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,(c,d,t)->{models[0]++;return base.call(c,d,t);});ScreenReview.accept(flow,"HUMAN-TEST-001");
        WorkLifecycle.persist(pf,executionPolicy(f.scope(),registry,f.dir().resolve("STOP")));var policy=SalesforceAdapter.ExecutionPolicy.load(pf,f.scope(),registry);
        JsonObject fixture=SalesforceConnection.read(f.state());fixture.addProperty("pause_comments",true);WorkLifecycle.persist(f.state(),fixture);String before=VocWorkflow.digest(flow.resolve("state.json"));
        try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var reflecting=pool.submit(()->adapter.reflectWithPolicy(policy,f.sf()));
            try {
                waitMarker(f.dir().resolve("sf-query-paused"));
                if(mode.equals("reply")) {ScreenReviewTest.humanFix(flow);ScreenReview.handle(flow,"HUMAN-TEST-001",ScreenReviewTest.reply(flow,"LATE-REPLY","CORRECTION_REPORTED"));ok(VocIntake.string(VocWorkflow.load(flow),"status").equals("READY_FOR_CLOSEOUT"),"sf 조회 중 정상 응답이 실제 기존 검증으로 상태를 변경");}
                else {Path file=flow.resolve("screen-review-policy.json");JsonObject p=SalesforceConnection.read(file);p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(file,p);WorkflowTest.rejected(()->VocWorkflow.show(flow));}
            } finally {Files.writeString(f.dir().resolve("sf-query-release"),"release");}
            JsonObject reflected=reflecting.get(30,java.util.concurrent.TimeUnit.SECONDS),after=SalesforceConnection.read(f.state()),state=SalesforceConnection.read(flow.resolve("state.json"));
            int posts=after.has("posts")?WorkLedger.integer(after,"posts"):0;JsonObject proof=new JsonObject();proof.addProperty("scenario",mode);proof.addProperty("synthetic",true);proof.addProperty("fake_sf_posts",posts);proof.addProperty("initial_model_calls",4);proof.addProperty("model_calls_after",models[0]);proof.addProperty("engine_reexecution_calls",models[0]-4);proof.add("reflection",reflected);proof.addProperty("workflow_status",VocIntake.string(state,"status"));proof.addProperty("workflow_changed",!before.equals(VocWorkflow.digest(flow.resolve("state.json"))));WorkLifecycle.persist(f.dir().resolve("pre-send-"+mode+"-proof.json"),proof);System.out.println("PRE_SEND_PROOF="+f.dir().resolve("pre-send-"+mode+"-proof.json"));
            ok(models[0]==4 && WorkLedger.integer(state,"ai_calls")==4 && ScreenReviewTest.http(flow,"POST")==1,"sf 지연 뒤 엔진/모델/주문 재실행0");
            ok(posts==0,"sf 조회 중 "+mode+" 변경이면 옛 preview POST0이어야 함");
            ok(VocIntake.string(reflected,"status").equals("HELD") && !NextAction.bool(reflected,"attempted"),"송신 장벽 이전 실패는 미시도 HELD");
            try(var paths=Files.walk(registry)) {ok(paths.noneMatch(p->p.getFileName().toString().equals("send-attempt.json")),"변경/권한회수는 송신 장벽도 생성하지 않음");}
            pass("pre-send-freshness-"+mode);
        }
    }
    static void postWindowSynchronization() throws Exception {
        var f=transportFixture();var wf=VocWorkflowTest.fixture();JsonObject config=SalesforceConnection.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
        Path registry=f.dir().resolve("engine-registry"),pf=f.dir().resolve("policy.json");var reader=new Reader();reader.raw.addProperty("Id",f.scope().caseId());var adapter=new SalesforceAdapter(registry,f.scope(),reader);int[] models={0};var base=SalesforceConnectionTest.model();
        Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,(c,d,t)->{models[0]++;return base.call(c,d,t);});ScreenReview.accept(flow,"HUMAN-TEST-001");ScreenReviewTest.humanFix(flow);JsonObject reply=ScreenReviewTest.reply(flow,"DURING-POST","CORRECTION_REPORTED");
        WorkLifecycle.persist(pf,executionPolicy(f.scope(),registry,f.dir().resolve("STOP")));var policy=SalesforceAdapter.ExecutionPolicy.load(pf,f.scope(),registry);JsonObject fixture=SalesforceConnection.read(f.state());fixture.addProperty("pause_post",true);WorkLifecycle.persist(f.state(),fixture);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var reflecting=pool.submit(()->adapter.reflectWithPolicy(policy,f.sf()));java.util.concurrent.Future<JsonObject> responding=null;
            try {
                waitMarker(f.dir().resolve("sf-post-paused"));
                try(var channel=java.nio.channels.FileChannel.open(flow.resolve(".workflow.lock"),StandardOpenOption.WRITE)) {
                    boolean held=false;try(var lock=channel.tryLock()) {held=lock==null;}catch(java.nio.channels.OverlappingFileLockException expected) {held=true;}ok(held,"POST가 시작되면 기존 core와 같은 workflow 잠금이 잡혀 있어야 함");
                }
                var started=new java.util.concurrent.CountDownLatch(1);responding=pool.submit(()->{started.countDown();return ScreenReview.handle(flow,"HUMAN-TEST-001",reply);});ok(started.await(5,java.util.concurrent.TimeUnit.SECONDS),"정상 사람응답 실행 시작");
                boolean waiting=false;try {responding.get(200,java.util.concurrent.TimeUnit.MILLISECONDS);}catch(java.util.concurrent.TimeoutException expected) {waiting=true;}ok(waiting,"장벽/POST 중 사람응답은 같은 잠금에서 대기");
            } finally {Files.writeString(f.dir().resolve("sf-post-release"),"release");}
            JsonObject reflected=reflecting.get(30,java.util.concurrent.TimeUnit.SECONDS);ok(responding!=null,"응답 future 필요");responding.get(30,java.util.concurrent.TimeUnit.SECONDS);
            ok(VocIntake.string(reflected,"status").equals("VERIFIED") && WorkLedger.integer(SalesforceConnection.read(f.state()),"posts")==1,"원래 버전의 단일 송신과 독립 readback 유지");
            ok(VocIntake.string(VocWorkflow.load(flow),"status").equals("READY_FOR_CLOSEOUT") && models[0]==4 && ScreenReviewTest.http(flow,"POST")==1,"POST 뒤 정상 사람응답 진행, 엔진/주문 재실행0");
            ok(VocIntake.string(adapter.show(),"reflection_status").equals("STALE_REFLECTION"),"POST 뒤 새 업무상태와 과거 반영을 구분");pass("pre-send-shares-core-workflow-lock-only-through-post");
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length==2 && args[0].equals("--approved-org-child")) {approvedOrgChild(args[1]);return;}
        if(args.length==1 && args[0].equals("approved-org-config")) {approvedOrgConfiguration();return;}
        if(args.length==1 && args[0].equals("approved-org-regressions")) {ids();approvedOrgPolicyBinding();gating();credentials();scratchBoundary();concurrencyAndIdentity();policyCliContract();return;}
        if(args.length>=1 && args[0].equals("historical-readback")) {if(args.length==2) historicalReadback(args[1]);else for(String mode:List.of("normal","missing-barrier","corrupt-state","body-tamper","payload-tamper","unattempted","scope-tamper","policy-expired","policy-changed","stopped","read-revoked","invalid-digest","missing-version","absent","readback-body","readback-duplicate","readback-partial","source-changed","late-read-revoked","late-stop")) historicalReadback(mode);return;}
        if(args.length==1 && args[0].equals("post-window-lock")) {postWindowSynchronization();return;}
        if(args.length==2 && args[0].equals("pre-send-freshness")) {preSendFreshness(args[1]);return;}
        if(args.length==4 && args[0].equals("--policy-model-child")) {
            var policy=SalesforceAdapter.ExecutionPolicy.load(Path.of(args[1]),scope(true),Path.of(args[2]));Path run=Path.of(args[3]);
            var result=policy.model(null).call(List.of("hermes","chat","--resume","fake-session","--query-file",run.resolve("request.txt").toString(),"--format","stream-json"),run,java.time.Duration.ofSeconds(5));System.exit(result.exitCode());return;
        }
        if(args.length==1 && args[0].equals("policy-writer")) {policyWriter();return;}
        if(args.length==1 && args[0].equals("policy-env")) {liveModelEnvironment();return;}
        if(args.length==1 && args[0].equals("policy-cli")) {policyCliContract();return;}
        if(args.length>0 && args[0].equals("--cli-with-fake-sf")) {
            String[] cli=Arrays.copyOfRange(args,2,args.length);SalesforceAdapter.Scope scope=SalesforceCli.scope(Path.of(cli[2]));
            System.exit(SalesforceCli.cli(cli,System.out,System.err,SalesforceAdapter.SfReader.forTest(scope,Path.of(args[1])),null));return;
        }
        if(args.length>0 && args[0].equals("--transport-child")) {try {transportChild(args);}catch(Exception error) {System.err.println("TRANSPORT_FAILED_OR_BLOCKED");System.exit(1);}return;}
        if(args.length==1 && args[0].equals("transport-api")) {transportApi();return;}
        if(args.length==1 && args[0].equals("source-transport")) {sourceTransportTests();return;}
        if(args.length==1 && args[0].equals("writer-transport")) {writerTransportTests();return;}
        if(args.length==1 && args[0].equals("invalid-since")) {invalidSinceBeforeExecution();return;}
        if(args.length==1 && args[0].equals("transport-boundaries")) {sourceBoundaryContract();writerExistingEngineAndBarrier();return;}
        if(args.length==1 && args[0].startsWith("fallback-")) {String[] parts=args[0].split("-");fakeFallback(parts[1],parts[2]);return;}
        if(args.length==1 && args[0].equals("tampered-payload")) {tamperedPayload();return;}
        if(args.length==1 && args[0].equals("safety-regressions")) {mandatorySafetyRegressions();return;}
        if(args.length==1 && args[0].startsWith("config-")) {configFormatting(args[0].substring(7));return;}
        if(args.length==1 && args[0].startsWith("symlink-")) {initialSymlink(args[0].substring(8));return;}
        if(args.length==1 && args[0].equals("sf-environment")) {cliReplay();return;}
        approvedOrgConfiguration();approvedOrgPolicyBinding();ids();gating();roundtrip();credentials();mockReflection();readonlySourceChangeBeforePreview();cliReplay();scratchBoundary();concurrencyAndIdentity();mockEndpointBinding();configFormatting("compact");configFormatting("no-newline");
        for(String kind:List.of("template","config","origins","read_policy","safety_policy","review_policy","screen_review_policy","tool")) initialSymlink(kind);
        trustedJavaTransport();
        transportApi();sourceTransportTests();writerTransportTests();invalidSinceBeforeExecution();sourceBoundaryContract();writerExistingEngineAndBarrier();
        for(String target:List.of("source","writer")) for(String failure:List.of("missing","nonexec","deleted")) fakeFallback(target,failure);
        tamperedPayload();mandatorySafetyRegressions();policyCliContract();liveModelEnvironment();policyWriter();for(String mode:List.of("normal","missing-barrier","corrupt-state","body-tamper","payload-tamper","unattempted","scope-tamper","policy-expired","policy-changed","stopped","read-revoked","invalid-digest","missing-version","absent","readback-body","readback-duplicate","readback-partial","source-changed","late-read-revoked","late-stop")) historicalReadback(mode);preSendFreshness("reply");preSendFreshness("read-revoked");postWindowSynchronization();
    }
}
