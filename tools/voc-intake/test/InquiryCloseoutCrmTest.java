import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** New synthetic transport/inquiries only. No real sf, live AI, filters or UI tests. */
public final class InquiryCloseoutCrmTest {
    static void ok(boolean yes,String why) {WorkflowTest.require(yes,why);}
    record Fixture(Path dir,Path flow,Path registry,Path scopeFile,Path policyFile,SalesforceAdapter.Scope scope,SalesforceAdapter adapter,SalesforceAdapter.ExecutionPolicy policy,SalesforceAdapterTest.TransportFixture transport) {}
    static Fixture fixture(String mode) throws Exception {
        return fixture(mode,SalesforceConnectionTest.model());
    }
    static Fixture fixture(String mode,VocIntake.Transport model) throws Exception {
        var sf=SalesforceAdapterTest.transportFixture();var wf=VocWorkflowTest.fixture();
        JsonObject config=Investigator.read(wf.config());config.addProperty("screen_review_policy",VocWorkflowTest.DATA.resolve("trial-screen-review-policy.json").toString());WorkLifecycle.persist(wf.config(),config);
        var reader=new SalesforceAdapterTest.Reader();reader.raw.addProperty("Id",sf.scope().caseId());
        Path registry=sf.dir().resolve("registry"),policyFile=sf.dir().resolve("policy.json");
        var adapter=new SalesforceAdapter(registry,sf.scope(),reader);
        Path flow=adapter.receive(wf.input(),wf.config(),VocWorkflowTest.TOOL,model);
        JsonObject rawPolicy=SalesforceAdapterTest.executionPolicy(sf.scope(),registry,sf.dir().resolve("STOP"));rawPolicy.addProperty("allow_live_model",false);WorkLifecycle.persist(policyFile,rawPolicy);
        var policy=SalesforceAdapter.ExecutionPolicy.load(policyFile,sf.scope(),registry);
        if(!mode.equals("unreflected")) {
            JsonObject source=Investigator.read(sf.state());if(mode.equals("unknown")) source.addProperty("mode","lost");if(mode.equals("held")) source.addProperty("query_error",true);WorkLifecycle.persist(sf.state(),source);
            JsonObject reflected=adapter.reflectWithPolicy(policy,sf.sf());
            ok(VocIntake.string(reflected,"status").equals(mode.equals("unknown")?"RESULT_UNKNOWN":mode.equals("held")?"HELD":"VERIFIED"),"합성 fixture 반영 상태 확인");
        } else policy.pin();
        return new Fixture(sf.dir(),flow,registry,sf.scopeFile(),policyFile,sf.scope(),adapter,policy,sf);
    }
    static String[] args(Fixture f) throws Exception {
        return new String[]{"show","--workflow-dir",f.flow().toString(),"--workflow-id",VocIntake.string(VocWorkflow.load(f.flow()),"workflow_id"),"--crm-scope",f.scopeFile().toString(),"--crm-registry",f.registry().toString(),"--crm-policy",f.policyFile().toString()};
    }
    static JsonObject cli(Fixture f) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();var errors=new java.io.ByteArrayOutputStream();int exit;
        try(var out=new java.io.PrintStream(bytes);var err=new java.io.PrintStream(errors)) {exit=InquiryCloseoutAssessment.cli(args(f),out,err);}
        ok(exit==0,"G1: 명시 Scope·정책·workflow에 연결된 저장 CRM 판단을 실제 읽기 CLI가 제공해야 함; actual_exit="+exit+", error="+errors.toString(java.nio.charset.StandardCharsets.UTF_8));
        return VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8));
    }
    static void verifiedCli() throws Exception {
        Fixture f=fixture("verified");JsonObject oldView=f.adapter().show();Path entry=f.registry().resolve(f.scope().key());
        Files.delete(entry.resolve(".adapter.lock"));Files.delete(entry.resolve(".write.lock"));
        var before=InquirySummaryTest.fingerprint(f.dir());
        ok(f.adapter().readStored(f.flow(),f.policy()).equals(oldView),"G1: 기존 저장 투영을 그대로 재사용");
        JsonObject result=cli(f),crm=result.getAsJsonObject("crm_reflection");
        ok(new JsonPrimitive("VERIFIED").equals(crm.get("status")),"G1: 같은 현재 결과의 저장 readback VERIFIED를 NOT_CONNECTED로 숨기지 않음");
        ok(!NextAction.bool(result,"overall_success") && before.equals(InquirySummaryTest.fingerprint(f.dir())),"G1: CRM 확인은 전체 성공도 새 파일/외부호출도 아님");
        System.out.println("PASS closeout-crm.verified-explicit-cli-is-readonly");
    }
    static void stale(Fixture f) throws Exception {
        ScreenReview.accept(f.flow(),"HUMAN-TEST-001");ScreenReview.handle(f.flow(),"HUMAN-TEST-001",ScreenReviewTest.reply(f.flow(),"crm-stale-uncorrected-report","CORRECTION_REPORTED"));
    }
    static void statuses() throws Exception {
        for(String mode:List.of("unknown","held","unreflected","stale")) {
            Fixture f=fixture(mode.equals("stale")?"verified":mode);Path past=mode.equals("stale")?record(f):null;if(past!=null) stale(f);
            var before=InquirySummaryTest.fingerprint(f.dir());JsonObject result=cli(f),crm=result.getAsJsonObject("crm_reflection");
            String expected=switch(mode){case "unknown"->"RESULT_UNKNOWN";case "held"->"HELD";case "stale"->"STALE_REFLECTION";default->"NOT_REFLECTED";};
            ok(new JsonPrimitive(expected).equals(crm.get("status")),"G1: 저장 반영 상태를 정확히 구분: "+mode);
            if(past!=null) {
                JsonArray evidence=new JsonArray();evidence.add(past.toString());ok(evidence.equals(crm.get("evidence")),"E1: STALE 근거는 binding.json이 아니라 이미 검증된 실제 과거 reflection.json이어야 함");
                JsonObject strict=f.adapter().readStored(f.flow(),f.policy());JsonElement references=strict.remove("validated_past_reflection_files");
                ok(evidence.equals(references) && strict.equals(f.adapter().show()),"E1: 검증된 근거 메타데이터는 strict read에만 추가하고 기존 show 투영은 그대로 보존");
            }
            ok(crm.get("observed_at").isJsonNull() && !NextAction.bool(result,"overall_success"),"G1: 저장 파일 mtime/CRM 확인을 현재 외부 관측·전체 성공으로 올리지 않음");
            ok(before.equals(InquirySummaryTest.fingerprint(f.dir())),"G1: 불명·보류·stale 읽기도 sf/장부/원본 무변경");
            System.out.println("PASS closeout-crm.status-"+mode);
        }
        Path flow=ScreenReviewTest.fixture();var bytes=new java.io.ByteArrayOutputStream();try(var out=new java.io.PrintStream(bytes)) {
            ok(InquiryCloseoutAssessment.cli(new String[]{"show","--workflow-dir",flow.toString(),"--workflow-id",VocIntake.string(VocWorkflow.load(flow),"workflow_id")},out,out)==0,"G1: CRM 설정 없는 기본 읽기 유지");
        }
        ok(new JsonPrimitive("NOT_CONNECTED").equals(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject("crm_reflection").get("status")),"G1: 실제 읽기 미연결과 연결됐지만 미반영을 구분");
        System.out.println("PASS closeout-crm.explicit-disconnected-is-not-unreflected");
    }
    static Path record(Fixture f) throws Exception {
        JsonObject shown=f.adapter().show();return f.registry().resolve(f.scope().key()).resolve("policy-reflections").resolve(ReviewLedger.hash(shown.getAsJsonObject("business_result").toString())).resolve("reflection.json");
    }
    static void denied(String[] args) throws Exception {
        var bytes=new java.io.ByteArrayOutputStream();var errors=new java.io.ByteArrayOutputStream();int exit;
        try(var out=new java.io.PrintStream(bytes);var err=new java.io.PrintStream(errors)) {exit=InquiryCloseoutAssessment.cli(args,out,err);}
        ok(exit==1 && bytes.size()==0,"G1: 현재 권한·Scope·무결성 거부에는 과거 CRM/문의 내용 stdout 노출 없음");
    }
    static void boundaries() throws Exception {
        for(String mode:List.of("read-revoked","screen-read-revoked","policy-changed","expired","stopped","wrong-case","wrong-workflow","missing-registry","missing-pin","missing-barrier","body-tamper","barrier-tamper","malformed","parent-link","stale-body-tamper","stale-preview-tamper")) {
            Fixture f=fixture("verified");String[] options=args(f);Path saved=record(f),entry=f.registry().resolve(f.scope().key());
            switch(mode) {
                case "read-revoked" -> {JsonObject p=Investigator.read(f.flow().resolve("safety-policy.json"));for(JsonElement rule:p.getAsJsonArray("rules")) for(JsonElement grant:rule.getAsJsonObject().getAsJsonArray("grants")) grant.getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(f.flow().resolve("safety-policy.json"),p);}
                case "screen-read-revoked" -> {JsonObject p=Investigator.read(f.flow().resolve("screen-review-policy.json"));p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(f.flow().resolve("screen-review-policy.json"),p);}
                case "policy-changed" -> {JsonObject p=Investigator.read(f.policyFile());p.addProperty("allow_live_model",true);WorkLifecycle.persist(f.policyFile(),p);}
                case "expired" -> {JsonObject p=Investigator.read(f.policyFile());p.addProperty("expires_at","2020-01-01T00:00:00Z");WorkLifecycle.persist(f.policyFile(),p);}
                case "stopped" -> Files.writeString(f.dir().resolve("STOP"),"synthetic-stop");
                case "wrong-case" -> {JsonObject s=Investigator.read(f.scopeFile());s.addProperty("case_id","500000000000002AAA");WorkLifecycle.persist(f.scopeFile(),s);}
                case "wrong-workflow" -> {Path other=ScreenReviewTest.fixture();options[2]=other.toString();options[4]=VocIntake.string(VocWorkflow.load(other),"workflow_id");}
                case "missing-registry" -> options[8]=f.dir().resolve("never-created-registry").toString();
                case "missing-pin" -> Files.move(f.registry().resolve("execution-policy.json"),f.registry().resolve("preserved-pin.json"));
                case "missing-barrier" -> Files.move(saved.resolveSibling("send-attempt.json"),saved.resolveSibling("preserved-attempt.json"));
                case "body-tamper" -> Files.writeString(saved.resolveSibling("request-body.json"),"{}\n");
                case "barrier-tamper" -> {JsonObject b=Investigator.read(saved.resolveSibling("send-attempt.json"));b.addProperty("test_executable","changed");WorkLifecycle.persist(saved.resolveSibling("send-attempt.json"),b);}
                case "malformed" -> Files.writeString(saved,"{broken");
                case "stale-body-tamper" -> {stale(f);Files.writeString(saved.resolveSibling("request-body.json"),"{}\n");}
                case "stale-preview-tamper" -> {stale(f);JsonObject r=Investigator.read(saved);r.getAsJsonObject("binding").getAsJsonObject("preview").getAsJsonObject("payload").addProperty("CommentBody","invented-result-with-original-marker");WorkLifecycle.persist(saved,r);WorkLifecycle.persist(saved.resolveSibling("send-attempt.json"),r.getAsJsonObject("binding"));}
                case "parent-link" -> {Path versions=entry.resolve("policy-reflections"),moved=f.dir().resolve("moved-versions");Files.move(versions,moved);Files.createSymbolicLink(versions,moved);}
                default -> throw new AssertionError(mode);
            }
            var before=InquirySummaryTest.fingerprint(f.dir());denied(options);
            ok(before.equals(InquirySummaryTest.fingerprint(f.dir())),"G1: 거부 시 파일 생성·sf 호출·장벽복구 없음: "+mode);
            System.out.println("PASS closeout-crm.boundary-"+mode);
        }
    }
    static void concurrentChanges() throws Exception {
        for(String mode:List.of("policy","read-permission","result","reflection")) {
            Fixture f=fixture("verified");Path saved=record(f);List<Map<String,String>> expected=new ArrayList<>();boolean denied=false;
            try {f.adapter().readStored(f.flow(),f.policy(),()->{
                if(mode.equals("policy")) {JsonObject p=Investigator.read(f.policyFile());p.addProperty("allow_live_model",true);WorkLifecycle.persist(f.policyFile(),p);}
                else if(mode.equals("read-permission")) {JsonObject p=Investigator.read(f.flow().resolve("screen-review-policy.json"));p.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(f.flow().resolve("screen-review-policy.json"),p);}
                else if(mode.equals("result")) {JsonObject s=VocWorkflow.load(f.flow());s.addProperty("next_action","CHANGED_DURING_STORED_READ");WorkLifecycle.persist(f.flow().resolve("state.json"),s);}
                else {JsonObject r=Investigator.read(saved);r.addProperty("status","RESULT_UNKNOWN");WorkLifecycle.persist(saved,r);}
                expected.add(InquirySummaryTest.fingerprint(f.dir()));
            });}catch(IllegalArgumentException expectedFailure){denied=true;}
            ok(denied && expected.size()==1 && expected.get(0).equals(InquirySummaryTest.fingerprint(f.dir())),"G1: 읽는 중 변경 뒤 과거 반영 내용 반환·추가 실행 금지: "+mode);
            System.out.println("PASS closeout-crm.concurrent-"+mode);
        }
        Fixture f=fixture("verified");var configured=new InquiryCloseoutAssessment.CrmRead(f.scopeFile(),f.registry(),f.policyFile());boolean denied=false;
        try {InquiryCloseoutAssessment.assess(f.flow(),VocIntake.string(VocWorkflow.load(f.flow()),"workflow_id"),()->{JsonObject s=Investigator.read(f.scopeFile());s.addProperty("description","changed-after-fixed-read-config");WorkLifecycle.persist(f.scopeFile(),s);},configured);}catch(IllegalArgumentException expected){denied=true;}
        ok(denied,"G1: 고정 Scope 파일이 바뀌면 과거 반영 내용을 반환하지 않음");System.out.println("PASS closeout-crm.concurrent-scope-file");
    }
    static void realWrapper() throws Exception {
        Fixture f=fixture("verified");List<String> command=new ArrayList<>(List.of("bash",VocWorkflowTest.TOOL.resolve("closeout-assessment.sh").toString()));command.addAll(List.of(args(f)));
        var before=InquirySummaryTest.fingerprint(f.dir());Process child=new ProcessBuilder(command).start();
        boolean done=child.waitFor(60,java.util.concurrent.TimeUnit.SECONDS);if(!done) child.destroyForcibly();ok(done,"G1: 실제 읽기 wrapper 유한 종료");
        String stdout=new String(child.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8),stderr=new String(child.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        ok(child.exitValue()==0 && stderr.isBlank() && new JsonPrimitive("VERIFIED").equals(VocIntake.parseObject(stdout).getAsJsonObject("crm_reflection").get("status")),"G1: 실제 shell CLI가 저장 CRM 판단 JSON 반환");
        ok(before.equals(InquirySummaryTest.fingerprint(f.dir())),"G1: 실제 shell 읽기도 입력·감사·파일 무변경");System.out.println("PASS closeout-crm.real-shell-cli");
    }
    static void examples(Path destination) throws Exception {
        Files.createDirectory(destination);
        for(String mode:List.of("verified","unknown","held","stale","unreflected")) {
            Fixture f=fixture(mode.equals("stale")?"verified":mode);if(mode.equals("stale")) stale(f);
            JsonObject meta=new JsonObject();meta.addProperty("fixture_directory",f.dir().toString());meta.addProperty("workflow_directory",f.flow().toString());meta.addProperty("workflow_id",VocIntake.string(VocWorkflow.load(f.flow()),"workflow_id"));meta.addProperty("scope_file",f.scopeFile().toString());meta.addProperty("registry",f.registry().toString());meta.addProperty("policy_file",f.policyFile().toString());
            WorkLifecycle.persist(destination.resolve(mode+"-meta.json"),meta);WorkLifecycle.persist(destination.resolve(mode+"-assessment.json"),cli(f));
        }
        System.out.println("PASS closeout-crm.examples "+destination);
    }
    public static void main(String[] arguments) throws Exception {
        if(arguments.length==2 && arguments[0].equals("examples")) {examples(Path.of(arguments[1]));return;}
        verifiedCli();statuses();boundaries();concurrentChanges();realWrapper();
    }
}
