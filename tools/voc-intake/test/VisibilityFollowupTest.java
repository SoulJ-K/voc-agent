import com.google.gson.*;
import java.nio.file.*;

public final class VisibilityFollowupTest {
    static void ok(boolean v,String why) {WorkflowTest.require(v,why);}
    static JsonObject read(Path p) throws Exception {return Investigator.read(p);}
    static VisibilityFollowup.Inputs fixture() throws Exception {
        var c=OrderResendTest.fixture();var f=c.base();OrderResend.run(f.inputs(),c.backend(),c.actionId());return new VisibilityFollowup.Inputs(f.work(),f.id(),f.policy(),f.store(),c.backend(),f.dir().resolve("followups"),f.dir().resolve("visibility-runs"),"ORDER_READ_AGENT",c.actionId());
    }
    static void connected() throws Exception {
        var in=fixture();String work=Files.readString(in.work()),safety=Files.readString(in.safety().resolve("state.json")),backend=Files.readString(in.backend().resolve("service.json"));
        Path run=VisibilityFollowup.run(in);JsonObject report=read(run.resolve("report.json"));ok(VocIntake.string(report,"next_action").equals("REQUEST_DISPLAY_EVIDENCE"),"접수되었으나 미표시인 현재 원본에서 화면 근거 요청으로 이어짐");
        ok(report.get("cause").isJsonNull() && !NextAction.bool(report,"resolved") && VocIntake.string(report,"customer_response_status").equals("NOT_SENT"),"화면 원인이나 해결/발송을 지어내지 않음");
        JsonObject view=VisibilityFollowup.show(in);ok(view.getAsJsonArray("followups").size()==1 && view.getAsJsonObject("work").get("work_id").equals(report.get("work_id")),"기존 업무 번호로 후속 결과를 함께 조회");
        ok(Files.readString(in.work()).equals(work) && Files.readString(in.safety().resolve("state.json")).equals(safety) && Files.readString(in.backend().resolve("service.json")).equals(backend),"기존 업무/송신 장부/원본을 보존");
        JsonArray events=read(run.resolve("api-audit.json")).getAsJsonArray("events");ok(events.size()==1 && VocIntake.string(events.get(0).getAsJsonObject(),"method").equals("GET"),"현재 상태 실제 HTTP GET 1회, POST 없음");System.out.println("PASS visibility.current-source-linked-to-existing-work-without-resend");
    }
    static void unchangedCase(String name,java.util.function.Consumer<JsonObject> mutation,String next) throws Exception {
        var in=fixture();SyntheticOrderService.locked(in.backend(),(s,p)->{mutation.accept(s);WorkLifecycle.persist(p,s);return null;});String backend=Files.readString(in.backend().resolve("service.json"));Path run=VisibilityFollowup.run(in);JsonObject report=read(run.resolve("report.json"));ok(VocIntake.string(report,"next_action").equals(next) && !NextAction.bool(report,"resolved"),"현재 상태에 맞는 후속 처리와 미해결 유지");ok(Files.readString(in.backend().resolve("service.json")).equals(backend),"조사는 외부 상태 변경 금지");System.out.println("PASS visibility."+name);
    }
    static void duplicate() throws Exception {
        var in=fixture();VisibilityFollowup.run(in);String stored=Files.readString(VisibilityFollowup.attachment(in));Path second=VisibilityFollowup.run(in);ok(VocIntake.string(read(second.resolve("manifest.json")),"state").equals("EXISTING_FOLLOWUP_REFERENCE") && Files.readString(VisibilityFollowup.attachment(in)).equals(stored),"같은 상태 재조사는 이전 연결을 덮거나 중복 생성하지 않음");System.out.println("PASS visibility.same-source-version-deduplicated");
    }
    static void boundary(String name) throws Exception {
        var in=fixture();VisibilityFollowup.Step mutation=()-> {
            if(name.equals("source")) SyntheticOrderService.locked(in.backend(),(s,p)->{s.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001");WorkLifecycle.persist(p,s);return null;});
            if(name.equals("policy")) {JsonObject p=read(in.policy());p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions").remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(in.policy(),p);}
            if(name.equals("work")) {JsonObject w=read(in.work());w.addProperty("updated_at","2000-01-01T00:00:00Z");WorkLifecycle.persist(in.work(),w);}
            if(name.equals("handover")) {ExecutionSafety.control(in.safety(),in.policy(),OrderResendTest.target(),"ORDER_READ_AGENT","HANDOVER_REQUESTED","display-boundary","HUMAN-TEST-001","조회 중 인계 요청");ExecutionSafety.control(in.safety(),in.policy(),OrderResendTest.target(),"HUMAN-TEST-001","HANDOVER_ACCEPTED","display-boundary","HUMAN-TEST-001","해당 범위 인수");}
        };
        WorkflowTest.rejected(()->VisibilityFollowup.run(in,new VisibilityFollowup.Hooks(SyntheticOrderService::call,mutation)));ok(!Files.exists(VisibilityFollowup.attachment(in)),"변경 전 근거로 현재 업무 연결 금지");System.out.println("PASS visibility.late-"+name+"-change-held");
    }
    static void rights() throws Exception {
        var in=fixture();JsonObject p=read(in.policy());JsonArray rights=p.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonArray("grants").get(0).getAsJsonObject().getAsJsonArray("permissions");rights.remove(new JsonPrimitive("EXECUTE_RESEND"));WorkLifecycle.persist(in.policy(),p);ExecutionSafety.control(in.safety(),in.policy(),OrderResendTest.target(),"ORDER_READ_AGENT","STOPPED",null,null,"송신 보류 후 조사");VisibilityFollowup.run(in);ok(VisibilityFollowup.show(in).getAsJsonArray("followups").size()==1,"송신 중지 후 허용된 조회·기록은 유지");System.out.println("PASS visibility.stopped-execution-does-not-block-authorized-investigation");rights.remove(new JsonPrimitive("READ_SAFETY"));WorkLifecycle.persist(in.policy(),p);String before=Files.readString(VisibilityFollowup.attachment(in));WorkflowTest.rejected(()->VisibilityFollowup.run(in));WorkflowTest.rejected(()->VisibilityFollowup.show(in));ok(Files.readString(VisibilityFollowup.attachment(in)).equals(before),"현재 조회 회수 우회 금지");System.out.println("PASS visibility.current-read-revocation-denied");
    }
    static void failures(String name) throws Exception {
        var in=fixture();
        if(name.equals("instance")) SyntheticOrderService.locked(in.backend(),(s,p)->{s.addProperty("instance_id","SIM-"+java.util.UUID.randomUUID());WorkLifecycle.persist(p,s);return null;});
        if(name.equals("record")) Files.writeString(in.followups(),"합성 기록 경로 장애");
        OrderResend.Wire wire=(api,method,request)->{var reply=api.call(method,request);if(name.equals("timeout")) throw new java.net.http.HttpTimeoutException("합성 응답 유실");if(name.equals("receipt")) reply.body().getAsJsonObject("receipt").addProperty("original_order_digest","0".repeat(64));return reply;};
        String backend=Files.readString(in.backend().resolve("service.json"));WorkflowTest.rejected(()->VisibilityFollowup.run(in,new VisibilityFollowup.Hooks(wire,()->{})));ok(Files.readString(in.backend().resolve("service.json")).equals(backend) && !Files.exists(VisibilityFollowup.attachment(in)),"불명/충돌/저장 오류를 완료 기록으로 바꾸지 않음");System.out.println("PASS visibility."+name+"-held-no-write");
    }
    static void tamper() throws Exception {
        var in=fixture();VisibilityFollowup.run(in);JsonObject store=read(VisibilityFollowup.attachment(in));store.getAsJsonArray("reports").get(0).getAsJsonObject().addProperty("cause","필터 오류로 확정");WorkLifecycle.persist(VisibilityFollowup.attachment(in),store);WorkflowTest.rejected(()->VisibilityFollowup.show(in));System.out.println("PASS visibility.invented-cause-rejected-on-readback");
    }
    static void concurrency() throws Exception {
        var in=fixture();try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {var a=pool.submit(()->VisibilityFollowup.run(in));var b=pool.submit(()->VisibilityFollowup.run(in));a.get();b.get();}ok(VisibilityFollowup.show(in).getAsJsonArray("followups").size()==1,"동시 조회는 한 개의 동일 상태 후속 기록으로 연결");System.out.println("PASS visibility.concurrent-followup-single-attachment");
    }
    static void wrongLink() throws Exception {
        var in=fixture();VisibilityFollowup.run(in);JsonObject store=read(VisibilityFollowup.attachment(in)),old=store.getAsJsonArray("reports").get(0).getAsJsonObject(),context=new JsonObject();for(String key:java.util.List.of("work_record","work_id","inquiry_id","work_fingerprint","work_revision","dispatch","control","policy","actor")) context.add(key,old.get(key).deepCopy());context.addProperty("work_record",in.work().resolveSibling("other-work.json").toString());store.getAsJsonArray("reports").set(0,VisibilityFollowup.report(context,old.getAsJsonObject("verification")));WorkLifecycle.persist(VisibilityFollowup.attachment(in),store);WorkflowTest.rejected(()->VisibilityFollowup.show(in));System.out.println("PASS visibility.foreign-record-attachment-denied");
    }
    static void cli() throws Exception {
        var in=fixture();String[] args={"run","--work-record",in.work().toString(),"--work-id",in.workId(),"--policy",in.policy().toString(),"--store-dir",in.safety().toString(),"--backend-dir",in.backend().toString(),"--followup-dir",in.followups().toString(),"--runs-dir",in.runs().toString(),"--action-id",in.actionId(),"--actor",in.actor()};
        var bytes=new java.io.ByteArrayOutputStream();try(var output=new java.io.PrintStream(bytes)) {ok(VisibilityFollowup.cli(args,output,output)==0,"제품 CLI의 후속 조사 연결");}
        JsonObject response=VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8));ok(VocIntake.string(response,"next_action").equals("REQUEST_DISPLAY_EVIDENCE"),"CLI 후속 결과 출력");args[0]="show";bytes.reset();try(var output=new java.io.PrintStream(bytes)) {ok(VisibilityFollowup.cli(args,output,output)==0,"AI/HTTP 없는 연결 조회");}ok(VocIntake.parseObject(bytes.toString(java.nio.charset.StandardCharsets.UTF_8)).getAsJsonArray("followups").size()==1,"CLI 기존 업무와 결과 조회");System.out.println("PASS visibility.cli-run-show");
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("wrong-link")) {wrongLink();return;}
        if(args.length>0 && args[0].equals("cli-only")) {cli();return;}
        connected();duplicate();unchangedCase("now-visible-still-not-closed",s->s.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("visible_orders").add("ORDER-TEST-001"),"VERIFY_RESOLUTION");unchangedCase("refund-change-reassessed-no-resend",s->s.getAsJsonObject("origins").getAsJsonObject("payment").addProperty("refunded",true),"REASSESS_CURRENT_ORIGINS_NO_RESEND");unchangedCase("acceptance-proof-missing-held",s->{s.getAsJsonObject("origins").getAsJsonObject("merchant").getAsJsonArray("accepted_orders").remove(new JsonPrimitive("ORDER-TEST-001"));s.add("receipts",new JsonArray());s.addProperty("revision",0);},"REASSESS_CURRENT_ORIGINS_NO_RESEND");
        rights();for(String name:java.util.List.of("source","policy","work","handover")) boundary(name);for(String name:java.util.List.of("instance","record","timeout","receipt")) failures(name);tamper();concurrency();wrongLink();cli();
    }
}
