import com.google.gson.*;
import java.nio.file.*;

/** 신규 namespace: 저장된 문의의 설정 원본 위치, 무조회 투영. */
public final class ConfigurationProvenanceTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static void aliasPath() throws Exception {
        var c=DisplayEvidenceTest.fixture("FILTER");Path alias=c.display().getParent().resolve("configuration-parent-link");Files.createSymbolicLink(alias,c.display().getParent());
        WorkflowTest.rejected(()->{try(var api=new SyntheticDisplayService(alias.resolve(c.display().getFileName()))) {api.lookup();}});
        System.out.println("PASS configuration-provenance.source-parent-link-denied");
    }
    static void bytesTamper() throws Exception {
        var c=DisplayEvidenceTest.fixture("FILTER");Path policy=DisplayEvidenceTest.policy(c);
        WorkflowTest.rejected(()->DisplayInvestigation.run(c.inputs(),c.display(),policy,new DisplayInvestigation.Hooks(api->{JsonObject r=api.lookup();r.getAsJsonObject("configuration_origin").addProperty("source_bytes_sha256","0".repeat(64));return r;},()->{})));
        System.out.println("PASS configuration-provenance.tampered-source-bytes-denied-before-link");
    }
    static void legacyService() throws Exception {
        var c=DisplayEvidenceTest.fixture("FILTER");SyntheticDisplayService.locked(c.display(),(s,f)->{s.addProperty("schema_version",1);WorkLifecycle.persist(f,s);return null;});
        try(var api=new SyntheticDisplayService(c.display())) {JsonObject response=api.lookup();ok(!response.has("configuration_origin"),"기존 v1 서비스에는 현재 위치를 새로 붙이지 않음");}
        SyntheticDisplayService.locked(c.display(),(s,f)->{s.addProperty("schema_version",999);WorkLifecycle.persist(f,s);return null;});
        WorkflowTest.rejected(()->{try(var api=new SyntheticDisplayService(c.display())) {api.lookup();}});
        System.out.println("PASS configuration-provenance.legacy-service-and-unsupported-version");
    }
    static void ui() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject v=InquirySummary.view(root,null);String html=InquirySummary.html(v,false,"configuration-proof",VocWorkflowTest.TOOL);
        ok(html.contains("가상 플랫폼 설정 원본") && html.contains("실사용 조건") && html.contains("구현 코드 위치"),"기존 조회 조건 펼침에 원본·실사용 조건·미확인 코드 경계를 표시해야 함");
        WorkLifecycle.persist(root.getParent().resolve("configuration-provenance-ui-view.json"),v);Files.writeString(root.getParent().resolve("configuration-provenance-ui.html"),html);
        System.out.println("PASS configuration-provenance.settings-details-scope-and-conditions");System.out.println("NEW_UI_HTML="+root.getParent().resolve("configuration-provenance-ui.html"));
    }
    static JsonObject response(Path root) throws Exception {JsonObject s=Investigator.read(root.resolve("state.json"));return Investigator.read(Path.of(VocIntake.string(s,"screen_report")));}
    static void boundaries() throws Exception {
        Path root=ScreenReviewTest.fixture();JsonObject s=Investigator.read(root.resolve("state.json")),report=response(root);Path file=Path.of(VocIntake.string(s,"screen_report"));
        for(String kind:java.util.List.of("instance_id","query_digest","state_version","source_file","usage","code_location")) {
            JsonObject changed=report.deepCopy(),p=changed.getAsJsonObject("display_response").getAsJsonObject("configuration_origin");
            if(kind.equals("usage")) p.getAsJsonObject("usage").addProperty("status_included",true);
            else p.addProperty(kind,kind.equals("source_file")?"/untrusted/../display.json":kind.equals("code_location")?"Invented.java:123":"0".repeat(64));
            WorkLifecycle.persist(file,changed);
            ok(VocIntake.string(InquirySummary.evidence(root,s).getAsJsonObject("settings"),"configuration_location").equals("미확인"),"변조된 위치 표시 금지: "+kind);
            System.out.println("PASS configuration-provenance.tampered-"+kind+"-unknown");
        }
        JsonObject different=report.deepCopy(),r=different.getAsJsonObject("display_response");r.getAsJsonObject("configuration_origin").addProperty("source_file",root.resolve("other/display.json").toString());
        JsonObject replay=DisplayInvestigation.record(different.getAsJsonObject("context"),different.getAsJsonObject("visibility"),r,different.getAsJsonObject("display_policy"));
        WorkLifecycle.persist(file,replay);ok(VocIntake.string(InquirySummary.evidence(root,s).getAsJsonObject("settings"),"configuration_location").equals("미확인"),"자체 일관적인 다른 설정 경로도 신뢰된 문의 경로와 대조");System.out.println("PASS configuration-provenance.foreign-consistent-path-unknown");
        WorkLifecycle.persist(file,report);
        Path donor=ScreenReviewTest.fixture();WorkLifecycle.persist(file,response(donor));
        ok(VocIntake.string(InquirySummary.evidence(root,s).getAsJsonObject("settings"),"configuration_location").equals("미확인"),"동일 주문·점포의 다른 실행 보고서는 원래 접수 결속에서 거부");System.out.println("PASS configuration-provenance.foreign-inquiry-report-unknown");
        WorkLifecycle.persist(file,report);
        Path actual=root.resolve("display/display.json"),backup=root.resolve("display/original-setting.json");Files.move(actual,backup);Files.createSymbolicLink(actual,backup);
        ok(VocIntake.string(InquirySummary.evidence(root,s).getAsJsonObject("settings"),"configuration_location").equals("미확인"),"현재 설정 경로 링크는 열람해도 따라가지 않음");Files.delete(actual);Files.move(backup,actual);System.out.println("PASS configuration-provenance.view-source-link-unknown");
        JsonObject old=report.deepCopy(),oldResponse=old.getAsJsonObject("display_response"),data=oldResponse.getAsJsonObject("data");oldResponse.remove("configuration_origin");data.addProperty("schema_version",1);oldResponse.addProperty("version",SyntheticDisplayService.version(data));
        JsonObject v1=DisplayInvestigation.record(old.getAsJsonObject("context"),old.getAsJsonObject("visibility"),oldResponse,old.getAsJsonObject("display_policy"));DisplayInvestigation.validateRecord(v1);WorkLifecycle.persist(file,v1);
        JsonObject legacy=InquirySummary.evidence(root,s).getAsJsonObject("settings");ok(VocIntake.string(legacy,"configuration_location").equals("미확인") && NextAction.bool(legacy,"excluded"),"옛 v1 판단·제외조건 보존, 현재 위치를 소급하지 않음");System.out.println("PASS configuration-provenance.legacy-v1-unknown-with-valid-exclusion");
        WorkLifecycle.persist(file,report);
        Files.writeString(actual,"현재 설정 파일을 읽으면 실패해야 하는 합성 변경");JsonObject historical=InquirySummary.evidence(root,s).getAsJsonObject("settings");ok(!VocIntake.string(historical,"configuration_location").equals("미확인") && NextAction.bool(historical,"excluded"),"현재 설정 내용을 읽어 과거 조사에 덧붙이지 않음");System.out.println("PASS configuration-provenance.saved-location-not-current-source-read");
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("legacy")) {legacyService();return;}
        if(args.length>0 && args[0].equals("boundaries")) {boundaries();return;}
        if(args.length>0 && args[0].equals("ui")) {ui();return;}
        if(args.length>0 && args[0].equals("bytes")) {bytesTamper();return;}
        if(args.length>0 && args[0].equals("alias")) {aliasPath();return;}
        Path root=ScreenReviewTest.fixture();
        JsonObject state=Investigator.read(root.resolve("state.json"));
        var before=InquirySummaryTest.fingerprint(root);long gets=ScreenReviewTest.http(root,"GET");
        JsonObject settings=InquirySummary.view(root,null).getAsJsonObject("evidence").getAsJsonObject("settings");
        ok(VocIntake.string(settings,"configuration_location").equals(root.resolve("display/display.json").toRealPath()+"#/query"),"신규 문의에는 실제 서비스가 읽은 설정 원본 위치가 필요 (보고 보관 위치 아님): "+settings);
        ok(before.equals(InquirySummaryTest.fingerprint(root)) && gets==ScreenReviewTest.http(root,"GET"),"화면 열람은 원본 조회·변경 없음");
        WorkLifecycle.persist(root.getParent().resolve("configuration-provenance-view.json"),InquirySummary.view(root,null));
        System.out.println("PASS configuration-provenance.verified-setting-origin-and-readonly-view");
        System.out.println("NEW_SYNTHETIC_WORKFLOW="+root);
    }
}
