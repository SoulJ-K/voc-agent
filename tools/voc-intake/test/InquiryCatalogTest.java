import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Fresh synthetic receipts only. No sf, live AI or historical workflow driving. */
public final class InquiryCatalogTest {
    static void ok(boolean value,String why) {WorkflowTest.require(value,why);}
    static Object catalog(Path registry,String reviewer) throws Exception {
        try {return Class.forName("InquiryCatalog").getDeclaredConstructor(Path.class,String.class).newInstance(registry,reviewer);}
        catch(ClassNotFoundException missing) {throw new AssertionError("작업함: 신뢰된 수신 장부의 저장 문의 목록 기능이 없습니다",missing);}
    }
    static JsonObject view(Object catalog) throws Exception {return (JsonObject)catalog.getClass().getDeclaredMethod("view").invoke(catalog);}
    static SalesforceDiscoveryTest.Fixture received() throws Exception {
        var f=SalesforceDiscoveryTest.fixture();var settings=new SalesforceDiscoveryRunner.Settings(f.settings(),true);
        Path root=Path.of(VocIntake.string(f.config(),"registry"));Files.createDirectories(root.resolve("jobs"));
        VocInboxRunner.create(root.resolve("scope.json"),settings.descriptor());
        var runner=new SalesforceDiscoveryRunner(settings,(s,t)->SalesforceDiscoveryTest.page(),scope->{throw new AssertionError("목록 생성에서 엔진 금지");});runner.store(f.first());return f;
    }
    static Path registry(SalesforceDiscoveryTest.Fixture f) {return f.dir().resolve("discovery");}
    static JsonObject row(JsonObject view,int index) {return view.getAsJsonArray("inquiries").get(index).getAsJsonObject();}
    static Map<String,String> hashes(Path root) throws Exception {Map<String,String> out=new TreeMap<>();try(var paths=Files.walk(root)) {for(Path p:paths.filter(x->Files.isRegularFile(x,LinkOption.NOFOLLOW_LINKS)).toList()) out.put(root.relativize(p).toString(),VocWorkflow.digest(p));}return out;}
    static void receivedReadOnly() throws Exception {
        var f=received();Path root=registry(f);Map<String,String> before=hashes(f.dir());Object c=catalog(root,null);JsonObject result=view(c);
        ok(result.getAsJsonArray("inquiries").size()==1 && row(result,0).get("status").getAsString().equals("RECEIVED"),"지정 Case 입력 없이 수신 문의 목록");
        ok(!row(result,0).get("detail_available").getAsBoolean() && !result.get("current_external_verified").getAsBoolean(),"수신만 된 문의는 상세 없음/현재 외부 확인 아님");
        ok(row(result,0).keySet().equals(Set.of("case_identity","inquiry_id","order_id","subject","status","reported_at","detail_available")),"공유 계약의 최소 행만 공개");
        view(c);ok(before.equals(hashes(f.dir())),"목록 GET 투영은 모든 장부 파일 무변경");System.out.println("PASS portal.catalog-received-minimal-readonly");
    }
    static SalesforceDiscoveryTest.Fixture waiting() throws Exception {
        var f=SalesforceDiscoveryTest.fixture();SalesforceDiscoveryTest.run(f,(s,t)->SalesforceDiscoveryTest.page(f.first(),SalesforceDiscoveryTest.second(f)),scope->SalesforceConnectionTest.model());return f;
    }
    static void statesAndIsolation() throws Exception {
        var f=waiting();Path root=registry(f),first=root.resolve("jobs/500000000000001");Object c=catalog(root,"HUMAN-TEST-001");
        JsonObject current=view(c);ok(row(current,0).get("status").getAsString().equals("WAITING_HUMAN") && row(current,0).get("detail_available").getAsBoolean(),"사람대기 문의에서 기존 상세 열기 가능");
        ok(current.getAsJsonObject("reflection_status").get("500000000000001").getAsString().equals("CURRENT_RESULT_NOT_REFLECTED"),"사람대기와 현재 결과 미반영을 별개로 표시");
        Files.move(first.resolve("outcome.json"),f.dir().resolve("preserved-outcome.json"));current=view(c);ok(row(current,0).get("status").getAsString().equals("RESULT_UNKNOWN") && row(current,0).get("detail_available").getAsBoolean(),"기존 상세가 있어도 시도 결과 유실을 사람대기 확정으로 숨기지 않음");Files.move(f.dir().resolve("preserved-outcome.json"),first.resolve("outcome.json"));
        Path unknown=root.resolve("jobs/500000000000003");Files.createDirectory(unknown);JsonObject record=VocInboxRunner.read(first.resolve("record.json"));record.getAsJsonObject("source").addProperty("Id","500000000000003");VocInboxRunner.create(unknown.resolve("record.json"),record);JsonObject marker=new JsonObject();marker.addProperty("record_digest",VocInboxRunner.digest(record));VocInboxRunner.create(unknown.resolve("ready.json"),marker);VocInboxRunner.create(unknown.resolve("attempt.json"),record);
        current=view(c);ok(current.getAsJsonArray("inquiries").size()==3 && row(current,2).get("status").getAsString().equals("RESULT_UNKNOWN"),"불명 문의와 독립 사람대기를 함께 표시");
        Files.writeString(root.resolve("jobs/500000000000002/ready.json"),"{}");current=view(c);ok(current.getAsJsonArray("inquiries").size()==2 && current.get("unavailable_count").getAsInt()==1 && !current.toString().contains("workflow_directory"),"한 문의 손상은 확인불가 건수만 남기고 독립 문의 보존/경로 비노출");
        Path reviewed=SalesforceDiscoveryTest.flow(f,"500000000000001");JsonObject policy=VocInboxRunner.read(reviewed.resolve("screen-review-policy.json"));policy.getAsJsonArray("service_permissions").remove(new JsonPrimitive("READ_SCREEN_REVIEW"));WorkLifecycle.persist(reviewed.resolve("screen-review-policy.json"),policy);
        current=view(c);ok(current.getAsJsonArray("inquiries").size()==1 && current.get("unavailable_count").getAsInt()==2,"현재 기존 읽기 권한 거부 시 제목/주문도 비노출");
        Files.createSymbolicLink(root.resolve("jobs/500000000000004"),unknown);current=view(c);ok(current.get("unavailable_count").getAsInt()==3 && current.getAsJsonArray("inquiries").size()==1,"링크 문의 거부/독립 문의 유지");
        Path partial=root.resolve("jobs/500000000000005");Files.createDirectory(partial);Files.writeString(partial.resolve("record.json"),"{}");current=view(c);ok(current.get("unavailable_count").getAsInt()==4,"ready 없는 부분 저장은 조회 불가");
        System.out.println("PASS portal.catalog-human-wait-unknown-unreflected-corrupt-permission-symlink-partial");
    }
    static void pendingReadPolicy() throws Exception {
        var f=received();Object c=catalog(registry(f),null);JsonObject target=f.config().getAsJsonArray("targets").get(0).getAsJsonObject();Path config=Path.of(VocIntake.string(target,"workflow_config"));JsonObject engine=VocInboxRunner.read(config);Path policy=VocWorkflow.resolve(config,VocIntake.string(engine,"safety_policy"));JsonObject denied=VocInboxRunner.read(policy);Path local=f.dir().resolve("denied-safety.json");denied.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(local,denied);engine.addProperty("safety_policy",local.toString());WorkLifecycle.persist(config,engine);
        JsonObject current=view(c);ok(current.getAsJsonArray("inquiries").isEmpty() && current.get("unavailable_count").getAsInt()==1,"처리 전 문의도 고정한 입력/기존 읽기 정책이 바뀌면 최소 행 비노출");System.out.println("PASS portal.pending-current-policy-and-pinned-config");
    }
    static void processing() throws Exception {
        var f=SalesforceDiscoveryTest.fixture();java.util.concurrent.atomic.AtomicBoolean observed=new java.util.concurrent.atomic.AtomicBoolean();
        SalesforceDiscoveryTest.direct(f,(s,t)->SalesforceDiscoveryTest.page(f.first()),scope->{var base=SalesforceConnectionTest.model();return (command,dir,timeout)->{if(!observed.getAndSet(true)) {JsonObject current=view(catalog(registry(f),null));ok(current.getAsJsonArray("inquiries").size()==1 && row(current,0).get("status").getAsString().equals("PROCESSING_UNCONFIRMED") && row(current,0).get("inquiry_id").isJsonPrimitive(),"실제 처리 중 저장기록은 실행 생존 확정 없이 표시/식별 계약 유지");}return base.call(command,dir,timeout);};});
        ok(observed.get(),"처리 중 관측 실행");System.out.println("PASS portal.catalog-processing-stored-not-liveness");
    }
    public static void main(String[] args) throws Exception {receivedReadOnly();statesAndIsolation();pendingReadPolicy();processing();}
}
