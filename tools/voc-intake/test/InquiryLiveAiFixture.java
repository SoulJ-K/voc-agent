import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Host-operated synthetic journey fixture. prepare never calls live AI or real sf.
 * Only serve + an explicit policy opt-in can wire the existing product continuation.
 * No browser action or automatic startup performs acceptance/replies/source corrections. */
public final class InquiryLiveAiFixture {
    static final String ACTOR="HUMAN-TEST-001";
    static JsonObject read(Path p)throws Exception{return Investigator.read(p);}
    static JsonObject prepare(String kind)throws Exception {
        VocIntake.require(Set.of("payment","screen").contains(kind),"payment 또는 screen 필요");
        var d=SalesforceDiscoveryTest.fixture();
        if(kind.equals("payment")) {
            JsonObject target=d.config().getAsJsonArray("targets").get(0).getAsJsonObject();Path config=Path.of(VocIntake.string(target,"workflow_config"));JsonObject c=read(config);
            JsonObject origins=read(VocWorkflow.resolve(config,VocIntake.string(c,"origins")));origins.getAsJsonObject("payment").addProperty("amount",19000);origins.getAsJsonObject("payment").addProperty("currency","USD");Path source=d.dir().resolve("payment-origins.json");WorkLifecycle.persist(source,origins);c.addProperty("origins",source.toString());
            JsonObject rights=read(VocWorkflow.resolve(config,VocIntake.string(c,"review_policy")));
            // This single-reviewer fixture exercises the payment role, including after the team directory grows.
            JsonObject grant=rights.getAsJsonArray("reviewers").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(row->"PAYMENT_REVIEWER".equals(VocIntake.string(row,"role")))
                .findFirst().orElseThrow().deepCopy();
            grant.addProperty("actor",ACTOR);
            JsonArray reviewers=new JsonArray();reviewers.add(grant);rights.add("reviewers",reviewers);
            Path policy=d.dir().resolve("payment-review-template.json");WorkLifecycle.persist(policy,rights);c.addProperty("review_policy",policy.toString());WorkLifecycle.persist(config,c);
        }
        SalesforceDiscoveryTest.run(d,(s,t)->SalesforceDiscoveryTest.page(d.first(),SalesforceDiscoveryTest.second(d)),scope->SalesforceConnectionTest.model());
        Path flow=SalesforceDiscoveryTest.flow(d,"500000000000001"),independent=SalesforceDiscoveryTest.flow(d,"500000000000002"),registry=flow.getParent().getParent();
        JsonObject source=d.first();var scope=new SalesforceAdapter.Scope(SalesforceAdapter.APPROVED_ORG,VocIntake.string(source,"Id"),true,VocIntake.string(source,"Subject"),VocIntake.string(source,"Description"),VocIntake.string(source,"Order_Number__c"));
        var sf=SalesforceAdapterTest.transportFixture();Files.writeString(sf.sf(),Files.readString(sf.sf()).replace("assert path.is_relative_to(root)","assert path.is_relative_to(pathlib.Path('"+d.dir()+"'))"));
        JsonObject state=read(sf.state());state.add("case",source.deepCopy());state.addProperty("case_id",scope.caseId());WorkLifecycle.persist(sf.state(),state);Files.writeString(sf.audit(),"");
        // This is a NEW synthetic policy, never renewal of a past/expired permission.
        Path pf=d.dir().resolve("crm-policy.json"),settings=d.dir().resolve("portal-reflections.json");JsonObject p=SalesforceAdapterTest.executionPolicy(scope,registry,d.dir().resolve("CRM-STOP"));p.addProperty("allow_live_model",false);p.addProperty("expires_at",Instant.now().plusSeconds(3600).toString());WorkLifecycle.persist(pf,p);
        JsonObject bindings=new JsonObject(),b=new JsonObject();bindings.addProperty("schema_version",1);b.add("scope",p.get("scope").deepCopy());b.addProperty("registry",registry.toString());b.addProperty("execution_policy",pf.toString());JsonArray rows=new JsonArray();rows.add(b);bindings.add("bindings",rows);WorkLifecycle.persist(settings,bindings);
        Path ai=d.dir().resolve("review-ai-policy.json");WorkLifecycle.persist(ai,InquiryLiveAiTest.policy(flow));
        JsonObject meta=new JsonObject();meta.addProperty("kind",kind);meta.addProperty("fixture_dir",d.dir().toString());meta.addProperty("registry",InquiryCatalogTest.registry(d).toString());meta.addProperty("workflow",flow.toString());meta.addProperty("independent_workflow",independent.toString());meta.addProperty("reflection_settings",settings.toString());meta.addProperty("fake_sf",sf.sf().toString());meta.addProperty("fake_sf_sha256",VocWorkflow.digest(sf.sf()));meta.addProperty("sf_state",sf.state().toString());meta.addProperty("sf_audit",sf.audit().toString());meta.addProperty("ai_policy",ai.toString());meta.addProperty("input_sha256",VocWorkflow.digest(flow.resolve("input.json")));meta.addProperty("max_live_ai_calls",kind.equals("payment")?3:0);meta.addProperty("timeout_seconds",180);meta.addProperty("initial_ai_is_synthetic",true);meta.addProperty("synthetic_operator_only",true);meta.addProperty("prepared_at",Instant.now().toString());
        meta.add("independent_hashes",VocIntake.JSON.toJsonTree(InquiryCatalogTest.hashes(independent)));if(Files.exists(flow.resolve("display/display.json")))meta.addProperty("display_sha256",VocWorkflow.digest(flow.resolve("display/display.json")));
        WorkLifecycle.persist(d.dir().resolve("journey.json"),meta);return meta;
    }
    static JsonObject metadata(Path file)throws Exception {
        JsonObject m=read(VocInboxRunner.scratchPath(file));Path flow=VocInboxRunner.scratchPath(Path.of(VocIntake.string(m,"workflow"))),fake=VocInboxRunner.scratchPath(Path.of(VocIntake.string(m,"fake_sf")));
        VocIntake.require(VocWorkflow.digest(fake).equals(VocIntake.string(m,"fake_sf_sha256")) && Files.isExecutable(fake),"명시 fake-sf 변경/유실. 실제 sf fallback 금지");
        VocIntake.require(VocWorkflow.digest(flow.resolve("input.json")).equals(VocIntake.string(m,"input_sha256")),"새 가상 입력 지문 불일치");return m;
    }
    static void serve(JsonObject m,Path approvedPolicy)throws Exception {
        VocIntake.Transport transport=InquiryServer.NO_MODEL;
        if(approvedPolicy!=null) {VocIntake.require(VocIntake.string(m,"kind").equals("payment") && approvedPolicy.toString().equals(VocIntake.string(m,"ai_policy")),"호스트 승인은 새 payment 한 건의 고정 정책만 허용");transport=InquiryReviewAi.selected(Map.of("--reviewer",ACTOR,"--review-ai-policy",approvedPolicy.toString()));}
        try(var portal=new InquiryPortal(Path.of(VocIntake.string(m,"registry")),ACTOR,VocWorkflowTest.TOOL,Path.of(VocIntake.string(m,"reflection_settings")),Path.of(VocIntake.string(m,"fake_sf")),transport)) {
            JsonObject out=new JsonObject();out.addProperty("url",portal.origin());out.addProperty("pid",ProcessHandle.current().pid());out.addProperty("reviewer",ACTOR);out.addProperty("live_ai_opt_in",approvedPolicy!=null);out.addProperty("startup_ai_calls",0);System.out.println(out);System.out.flush();Runtime.getRuntime().addShutdownHook(new Thread(portal::close));new java.util.concurrent.CountDownLatch(1).await();
        }
    }
    static JsonObject observe(JsonObject m)throws Exception {
        Path flow=Path.of(VocIntake.string(m,"workflow")),other=Path.of(VocIntake.string(m,"independent_workflow"));JsonObject out=new JsonObject();out.add("view",InquirySummary.view(flow,ACTOR));out.addProperty("independent_unchanged",m.get("independent_hashes").equals(VocIntake.JSON.toJsonTree(InquiryCatalogTest.hashes(other))));
        if(m.has("display_sha256"))out.addProperty("display_unchanged",VocWorkflow.digest(flow.resolve("display/display.json")).equals(VocIntake.string(m,"display_sha256")));
        JsonArray slots=new JsonArray(),sessions=new JsonArray();try(var paths=Files.walk(flow.resolve("runs"))) {for(Path f:paths.filter(x->Files.isRegularFile(x,LinkOption.NOFOLLOW_LINKS)).toList()) {
            if(f.getFileName().toString().matches("review-ai-call-[1-3]\\.json"))slots.add(f.toString());
            if(f.getFileName().toString().equals("manifest.json")){JsonObject manifest=read(f);if(manifest.has("session_id")){JsonObject entry=new JsonObject();entry.addProperty("manifest",f.toString());entry.add("session_id",manifest.get("session_id").deepCopy());entry.add("state",manifest.get("state").deepCopy());sessions.add(entry);}}
        }}out.add("continuation_call_slots",slots);out.add("session_manifests",sessions);out.addProperty("order_posts",ScreenReviewTest.http(flow,"POST"));
        JsonObject sf=read(Path.of(VocIntake.string(m,"sf_state")));out.add("independent_fake_crm_comments",sf.get("comments").deepCopy());out.add("case_is_closed",sf.getAsJsonObject("case").get("IsClosed").deepCopy());out.addProperty("native_bfcache","NOT_OBSERVED_BY_THIS_DRIVER");return out;
    }
    public static void main(String[] args)throws Exception {
        VocIntake.require(args.length>=2,"prepare payment|screen / serve|observe|correct-amount|correct-currency|revoke <journey.json>");
        if(args[0].equals("prepare")){JsonObject m=prepare(args[1]);System.out.println(Path.of(VocIntake.string(m,"fixture_dir"),"journey.json"));return;}
        JsonObject m=metadata(Path.of(args[1]));Path flow=Path.of(VocIntake.string(m,"workflow"));
        switch(args[0]) {
            case "serve" -> {VocIntake.require(args.length==2 || (args.length==4 && args[2].equals("--review-ai-policy")),"호스트 AI 옵션 오류");serve(m,args.length==4?Path.of(args[3]):null);}
            case "correct-amount","correct-currency" -> {VocIntake.require(args.length==2 && VocIntake.string(m,"kind").equals("payment"),"새 payment 가상 원본의 항목별 모사만 허용");InquiryHumanResponseIntegrationTest.correct(flow,args[0].equals("correct-currency"));System.out.println("SYNTHETIC_SOURCE_CHANGE_ONLY "+args[0]);}
            case "revoke" -> {VocIntake.require(args.length==2,"옵션 금지");Path p=flow.resolve(VocIntake.string(m,"kind").equals("payment")?"review-policy.json":"screen-review-policy.json");JsonObject rights=read(p);rights.add("service_permissions",new JsonArray());WorkLifecycle.persist(p,rights);System.out.println("SYNTHETIC_READ_PERMISSION_REVOKED");}
            case "observe" -> {VocIntake.require(args.length==2,"옵션 금지");System.out.println(VocIntake.JSON.toJson(observe(m)));}
            default -> throw new IllegalArgumentException("지원하지 않는 fixture 명령");
        }
    }
}
