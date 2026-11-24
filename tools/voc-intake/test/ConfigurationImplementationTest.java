import com.google.gson.*;
import java.nio.file.*;

/** 새 조사 실행 관측만 검사. 필터 변경 helper는 호출하지 않는다. */
public final class ConfigurationImplementationTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static JsonObject response() throws Exception {
        var c=DisplayEvidenceTest.fixture("FILTER");
        try(var api=new SyntheticDisplayService(c.display())) {return api.lookup();}
    }
    static void observed() throws Exception {
        JsonObject r=response(),p=r.getAsJsonObject("configuration_origin");
        ok(p.has("implementation_observation"),"새 조사 재평가의 실제 실행 메서드 관측이 필요");
        JsonObject o=p.getAsJsonObject("implementation_observation");
        ok(WorkLedger.integer(p,"schema_version")==2 && WorkLedger.integer(o,"schema_version")==1,"새 출처 및 관측 지원 버전");
        ok(VocIntake.string(o,"class_name").equals("SyntheticDisplayService") && VocIntake.string(o,"method_name").equals("evaluation"),"실제 평가 프레임 클래스·메서드");
        ok(VocIntake.string(o,"method_descriptor").equals("(Lcom/google/gson/JsonElement;Lcom/google/gson/JsonObject;Lcom/google/gson/JsonObject;)Lcom/google/gson/JsonObject;"),"실제 평가 overload descriptor");
        ok(VocIntake.string(o,"usage_digest").equals(ReviewLedger.hash(p.get("usage").toString())),"같은 호출의 조건별 결과 결속");
        ConfigurationProvenance.validate(r,null);
        if(Boolean.getBoolean("voc.debugAbsent")) ok(o.get("debug_file").isJsonNull() && o.get("debug_line").isJsonNull(),"-g:none 실제 실행 클래스의 디버그 파일·행은 미확인");
        System.out.println("PASS implementation.observed-class-method-descriptor-and-same-call-usage");
    }
    static void ui() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject state=Investigator.read(root.resolve("state.json"));
        var before=InquirySummaryTest.fingerprint(root);long gets=ScreenReviewTest.http(root,"GET");
        JsonObject view=InquirySummary.view(root,null),settings=view.getAsJsonObject("evidence").getAsJsonObject("settings");
        ok(settings.has("implementation_observation"),"같은 문의 설정 펼침에 재평가 실행 관측을 연결해야 함");
        ok(settings.getAsJsonObject("implementation_observation").get("method_name").getAsString().equals("evaluation"),"저장 관측만 투영");
        String html=InquirySummary.html(view,false,"implementation-proof",VocWorkflowTest.TOOL);
        ok(html.contains("조사 당시 조건 재평가 구현") && html.contains("실행 클래스 디버그 메타정보") && html.contains("소스 버전"),"범위 제한 UI 문구 필요");
        ok(before.equals(InquirySummaryTest.fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET"),"반복 열람은 쓰기·원본 GET 0");
        Path source=VocWorkflowTest.TOOL.resolve("src/SyntheticDisplayService.java"),backup=source.resolveSibling("SyntheticDisplayService.java.saved");
        Files.move(source,backup);try {ok(InquirySummary.view(root,null).getAsJsonObject("evidence").getAsJsonObject("settings").get("implementation_observation").equals(settings.get("implementation_observation")),"현재 소스 삭제는 과거 관측을 무효화하지 않음");} finally {Files.move(backup,source);}
        Path saved=root.getParent();WorkLifecycle.persist(saved.resolve("configuration-implementation-view.json"),view);Files.writeString(saved.resolve("configuration-implementation-ui.html"),html);
        System.out.println("PASS implementation.same-inquiry-readonly-ui-and-no-current-source-dependency");
        System.out.println("NEW_BROWSER_WORKFLOW="+root);System.out.println("NEW_BROWSER_HTML="+saved.resolve("configuration-implementation-ui.html"));
    }
    static JsonObject rebuild(JsonObject report,JsonObject response) {
        return DisplayInvestigation.record(report.getAsJsonObject("context"),report.getAsJsonObject("visibility"),response,report.getAsJsonObject("display_policy"));
    }
    static void boundaries() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject state=Investigator.read(root.resolve("state.json"));Path file=Path.of(VocIntake.string(state,"screen_report"));JsonObject report=Investigator.read(file);
        for(String kind:java.util.List.of("method_name","method_descriptor","class_name","usage_digest","scope","source_version","observation_version","origin_version","missing_frame")) {
            JsonObject changed=report.deepCopy(),p=changed.getAsJsonObject("display_response").getAsJsonObject("configuration_origin"),o=p.getAsJsonObject("implementation_observation");
            if(kind.equals("origin_version")) p.addProperty("schema_version",999);
            else if(kind.equals("observation_version")) o.addProperty("schema_version",999);
            else if(kind.equals("missing_frame")) p.remove("implementation_observation");
            else o.addProperty(kind,"TAMPERED");
            WorkflowTest.rejected(()->DisplayInvestigation.validateRecord(changed));WorkLifecycle.persist(file,changed);
            ok(!InquirySummary.evidence(root,state).getAsJsonObject("settings").has("implementation_observation"),"변조된 구현 관측은 표시 금지: "+kind);
            System.out.println("PASS implementation.tampered-"+kind+"-rejected-and-unknown");
        }
        JsonObject changed=report.deepCopy();changed.getAsJsonObject("display_response").getAsJsonObject("configuration_origin").getAsJsonObject("implementation_observation").addProperty("debug_line",987654);
        WorkflowTest.rejected(()->DisplayInvestigation.validateRecord(changed));
        JsonObject saved=rebuild(changed,changed.getAsJsonObject("display_response"));DisplayInvestigation.validateRecord(saved);WorkLifecycle.persist(file,saved);
        ok(InquirySummary.evidence(root,state).getAsJsonObject("settings").getAsJsonObject("implementation_observation").get("debug_line").getAsInt()==987654,"과거 디버그 행을 현재 실행 행과 비교하지 않음 (서명·위조 방지 보장 아님)");
        System.out.println("PASS implementation.report-id-binding-and-no-current-line-comparison");
        JsonObject r=report.getAsJsonObject("display_response").deepCopy(),p=r.getAsJsonObject("configuration_origin");JsonElement original=p.get("implementation_observation").deepCopy();
        p.add("implementation_observation",JsonNull.INSTANCE);saved=rebuild(report,r);DisplayInvestigation.validateRecord(saved);WorkLifecycle.persist(file,saved);
        JsonObject unknown=InquirySummary.evidence(root,state).getAsJsonObject("settings");
        ok(!unknown.has("implementation_observation") && NextAction.bool(unknown,"excluded") && !VocIntake.string(unknown,"configuration_location").equals("미확인"),"미관측은 코드만 미확인, 기존 설정·제외 근거 보존");
        ok(ConfigurationImplementation.observe(p.getAsJsonObject("usage")).isJsonNull(),"실제 서비스 클래스 프레임이 없으면 위치 합성 금지");
        System.out.println("PASS implementation.unobserved-and-missing-class-frame-fallback");
        p.add("implementation_observation",original);p.getAsJsonObject("implementation_observation").add("debug_file",JsonNull.INSTANCE);p.getAsJsonObject("implementation_observation").add("debug_line",JsonNull.INSTANCE);
        saved=rebuild(report,r);DisplayInvestigation.validateRecord(saved);WorkLifecycle.persist(file,saved);
        ok(InquirySummary.evidence(root,state).getAsJsonObject("settings").getAsJsonObject("implementation_observation").get("debug_file").isJsonNull(),"디버그 파일·행 누락은 메서드 관측을 무효화하지 않음");
        System.out.println("PASS implementation.missing-debug-file-and-line-allowed");
        p.remove("implementation_observation");p.addProperty("schema_version",1);saved=rebuild(report,r);DisplayInvestigation.validateRecord(saved);WorkLifecycle.persist(file,saved);
        unknown=InquirySummary.evidence(root,state).getAsJsonObject("settings");ok(!unknown.has("implementation_observation") && NextAction.bool(unknown,"excluded"),"기존 v2 상태/v1 출처는 재관측·무효화하지 않음");
        System.out.println("PASS implementation.legacy-v2-state-v1-origin-pure-validation");
        Path donor=ScreenReviewTest.fixture();JsonObject donorState=Investigator.read(donor.resolve("state.json"));WorkLifecycle.persist(file,Investigator.read(Path.of(VocIntake.string(donorState,"screen_report"))));
        ok(!InquirySummary.evidence(root,state).getAsJsonObject("settings").has("implementation_observation"),"다른 문의의 실제 실행 관측도 사용 금지");
        System.out.println("PASS implementation.foreign-inquiry-observation-unknown");WorkLifecycle.persist(file,report);
        JsonObject data=r.getAsJsonObject("data"),pure=SyntheticDisplayService.evaluation(data.get("model"),data.getAsJsonObject("query"));
        ok(pure.size()==4 && !data.getAsJsonObject("result").has("implementation_observation"),"순수 재검증/최초 셋업 결과에는 관측 합성 없음");
        System.out.println("PASS implementation.pure-validation-and-initial-setup-distinct");
    }
    static void regression() throws Exception {
        DisplayEvidenceTest.service();DisplayEvidenceTest.diagnosis("FILTER","FILTER_EXCLUSION_CONFIRMED","SCREEN_FILTER_EXCLUSION");DisplayEvidenceTest.matrix();DisplayEvidenceTest.connected();DisplayEvidenceTest.authorizedVerifier();DisplayEvidenceTest.repeat();
        for(String mode:java.util.List.of("scope","read","record")) DisplayEvidenceTest.denied(mode);
        ConfigurationProvenanceTest.aliasPath();ConfigurationProvenanceTest.bytesTamper();ConfigurationProvenanceTest.legacyService();ConfigurationProvenanceTest.ui();ConfigurationProvenanceTest.boundaries();
        VocWorkflowTest.main(new String[0]);
    }
    public static void main(String[] args) throws Exception {
        String mode=args.length==0?"all":args[0];
        if(mode.equals("--regression")) {regression();return;}
        if(mode.equals("all") || mode.equals("observed")) observed();
        if(mode.equals("all") || mode.equals("boundaries")) boundaries();
        if(mode.equals("all") || mode.equals("ui")) ui();
    }
}
