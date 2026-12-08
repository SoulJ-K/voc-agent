import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/** Fixed synthetic originals and real local workflow writes; no external AI or delivery. */
public final class TimesaleBulkReplyTest {
    private TimesaleBulkReplyTest() { }
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static JsonObject post(TimesaleDemoApp app,String route,JsonObject body,int expected)throws Exception {
        var response=TimesaleHttpTest.call(app,route,body,true);check(response.statusCode()==expected,route+" expected "+expected+" got "+response.statusCode()+" "+response.body());
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    static JsonObject keys(JsonObject batch){return ResolutionWorkflow.json("batch_id",batch.get("batch_id").getAsString(),"preview_fingerprint",batch.get("preview_fingerprint").getAsString());}
    static JsonObject await(TimesaleDemoService service,Predicate<JsonObject> test,int seconds)throws Exception {
        long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);JsonObject view;
        do{view=service.view();if(test.test(view))return view;Thread.sleep(20);}while(System.nanoTime()<end);
        throw new AssertionError("bulk timed out: "+view.get("bulk_reply"));
    }
    static void originals(TimesaleDemoService service,int count)throws Exception {
        for(int i=0;i<count;i++)service.submit("행사 가격보다 결제 전 금액이 높아요. 할인이 없어졌어요.",i%2==0?"TS-KNIT":"TS-DENIM","TS-WINTER","bulk-"+i);
        service.approve(0);TimesaleAutomationTest.completed(service,count);
    }
    public static void main(String[] args)throws Exception {
        hundredSpecificBodiesAndFrozenTargets();preflightRejectsChangedInputsBeforeAnyNewPost();
        partialFailureAndUnknownResultKeepOriginalIds();interruptedBatchOnlyResumesExplicitly();
        System.out.println("RESULT bulk reply passed=4 failed=0");
    }
    private static void hundredSpecificBodiesAndFrozenTargets()throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","http://127.0.0.1:54321");var app=new TimesaleDemoApp(service,tool.resolve("ui"))){
            originals(service,100);var initial=service.view();check(initial.has("bulk_reply")&&initial.get("bulk_reply").isJsonNull(),"no batch before explicit preview");
            var defaults=initial.getAsJsonObject("bulk_reply_defaults");
            var preview=post(app,"/api/timesale/bulk-preview",ResolutionWorkflow.json("opening",defaults.get("opening").getAsString(),"closing",defaults.get("closing").getAsString()),200).getAsJsonObject("bulk_reply");
            check(preview.get("total_count").getAsInt()==100&&preview.get("state").getAsString().equals("PREVIEW"),"100 frozen targets before any publication");
            var expected=new HashMap<String,String>();
            for(var raw:preview.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();String product=entry.get("product_id").getAsString();
                long amount=product.equals("TS-KNIT")?28000:41300;check(entry.get("amount").getAsLong()==amount,"each product has its independently checked amount");
                String body=entry.get("body").getAsString();check(body.contains(product.equals("TS-KNIT")?"28,000원":"41,300원"),"product-specific amount is inserted on the server");
                expected.put(entry.get("case_identity").getAsString(),body);
            }
            service.followup();TimesaleAutomationTest.completed(service,101);String later=service.view().getAsJsonArray("inquiries").get(100).getAsJsonObject().get("case_identity").getAsString();
            var tampered=keys(preview);tampered.addProperty("body","client cannot replace the frozen body");post(app,"/api/timesale/bulk-publish",tampered,409);
            var wrong=keys(preview);wrong.addProperty("preview_fingerprint","0".repeat(64));post(app,"/api/timesale/bulk-publish",wrong,409);
            post(app,"/api/timesale/bulk-publish",keys(preview),200);
            var done=await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),20).getAsJsonObject("bulk_reply");
            check(done.get("registered_count").getAsInt()==100&&done.get("pending_count").getAsInt()==0&&done.get("held_count").getAsInt()==0,"100 replies independently registered");
            for(var entry:expected.entrySet()){
                var row=VocInboxRunner.read(root.resolve("cases").resolve(entry.getKey()+".json"));
                check(row.getAsJsonArray("public_replies").size()==1,"one original public reply per frozen case");
                check(row.getAsJsonArray("public_replies").get(0).getAsJsonObject().get("body").getAsString().equals(entry.getValue()),"stored customer body exactly matches review snapshot");
                check(row.get("status").getAsString().equals("READY"),"public registration does not close original inquiry");
            }
            check(!VocInboxRunner.read(root.resolve("cases").resolve(later+".json")).has("public_replies"),"later original is never auto-added to the fixed batch");
            var before=workflow.list(workflow.actor("customer-verified")).toString();
            post(app,"/api/timesale/bulk-publish",keys(preview),200);post(app,"/api/timesale/bulk-retry",keys(preview),200);
            check(workflow.list(workflow.actor("customer-verified")).toString().equals(before),"duplicate batch publish/retry produces no new replies");
            check(TimesaleStateStore.read(root.resolve("timesale-state.json")).getAsJsonArray("inquiries").asList().stream().noneMatch(r->r.getAsJsonObject().has("public_replies")),"aggregate never duplicates public replies");
        }
        System.out.println("PASS 100 reviewed product-specific bodies, frozen targets, actual source verification, no duplicate or late publication");
    }
    private static JsonObject preview(TimesaleDemoApp app)throws Exception {
        return post(app,"/api/timesale/bulk-preview",TimesaleBulkReplies.defaults(),200).getAsJsonObject("bulk_reply");
    }
    private static int publicCount(ResolutionWorkflow workflow)throws Exception {
        int n=0;for(var raw:workflow.list(workflow.actor("customer-verified")).getAsJsonArray("cases"))n+=raw.getAsJsonObject().getAsJsonArray("public_replies").size();return n;
    }
    private static void preflightRejectsChangedInputsBeforeAnyNewPost()throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","");var app=new TimesaleDemoApp(service,tool.resolve("ui"))){
            originals(service,20);var batch=preview(app);String first=batch.getAsJsonArray("entries").get(0).getAsJsonObject().get("case_identity").getAsString();
            post(app,"/api/timesale/bulk-preview",ResolutionWorkflow.json("opening","가".repeat(1000),"closing","나".repeat(1000)),409);
            Path checkout=root.resolve("timesale-checkout.json");var originalQuote=VocInboxRunner.read(checkout);var changed=originalQuote.deepCopy();changed.addProperty("discount_percent",25);WorkLifecycle.persist(checkout,changed);
            post(app,"/api/timesale/bulk-publish",keys(batch),409);check(publicCount(workflow)==0,"changed live price blocks all targets before any post");WorkLifecycle.persist(checkout,originalQuote);
            Path file=root.resolve("cases").resolve(first+".json");var original=VocInboxRunner.read(file);var revoked=original.deepCopy();revoked.addProperty("owner","배송팀");WorkLifecycle.persist(file,revoked);
            post(app,"/api/timesale/bulk-publish",keys(batch),409);check(publicCount(workflow)==0,"revoked source permission blocks the whole preflight");WorkLifecycle.persist(file,original);
            service.publicReply(ResolutionWorkflow.json("case_identity",first,"id",UUID.randomUUID().toString(),"body","담당자가 먼저 검토해 등록한 답변입니다."));
            post(app,"/api/timesale/bulk-publish",keys(batch),409);check(publicCount(workflow)==1,"new unrelated reply is never overwritten or followed by bulk posts");
            var excluded=preview(app);check(excluded.get("total_count").getAsInt()==19&&excluded.get("already_registered_count").getAsInt()==1&&excluded.get("excluded_count").getAsInt()==1,"already registered inquiry is automatically excluded");
            service.revise(1,25);TimesaleAutomationTest.completed(service,20);
            post(app,"/api/timesale/bulk-publish",keys(excluded),409);check(publicCount(workflow)==1,"new rule version blocks stale review before any post");
            var current=preview(app);for(var raw:current.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();long expected=entry.get("product_id").getAsString().equals("TS-KNIT")?30000:44250;check(entry.get("amount").getAsLong()==expected,"new preview observes current source prices");}
            String second=current.getAsJsonArray("entries").get(0).getAsJsonObject().get("case_identity").getAsString();var entry=current.getAsJsonArray("entries").get(0).getAsJsonObject();
            // Reproduce a successful bulk write with a lost acknowledgement through its actual workflow writer.
            // Individual publication now correctly refuses the historical draft after the rule revision.
            workflow.publicReply(workflow.actor("catalog"),ResolutionWorkflow.json("case_identity",second,"id",entry.get("request_id").getAsString(),"body",entry.get("body").getAsString()));
            post(app,"/api/timesale/bulk-publish",keys(current),200);
            await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),10);check(publicCount(workflow)==20,"same frozen id/body is reconciled and never posted twice");
        }
        System.out.println("PASS stale price/rule/permission/comments block whole preflight; existing exact request is reconciled");
    }
    private static JsonObject awaitBulk(TimesaleBulkReplies bulk,String state)throws Exception {
        long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);JsonObject view;
        do{view=bulk.view().getAsJsonObject();if(view.get("state").getAsString().equals(state))return view;Thread.sleep(10);}while(System.nanoTime()<end);throw new AssertionError("bulk state "+view);
    }
    private static TimesaleBulkReplies.Host failingHost(TimesaleBulkReplies.Host delegate,AtomicBoolean before,AtomicBoolean after,AtomicInteger writes){
        return new TimesaleBulkReplies.Host(){
            public Object monitor(){return delegate.monitor();}
            public JsonObject context()throws Exception{return delegate.context();}
            public JsonObject candidate(String id)throws Exception{return delegate.candidate(id);}
            public JsonArray replies(String id)throws Exception{return delegate.replies(id);}
            public JsonObject register(JsonObject entry)throws Exception{
                if(before.compareAndSet(true,false))throw new java.io.IOException("explicit fake failure before original registration");
                writes.incrementAndGet();var result=delegate.register(entry);
                if(after.compareAndSet(true,false))throw new java.io.IOException("explicit fake lost acknowledgement after original registration");return result;
            }
        };
    }
    private static void partialFailureAndUnknownResultKeepOriginalIds()throws Exception {
        Path root=ResolutionPortalTest.fixture();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            originals(service,20);var writes=new AtomicInteger();
            try(var bulk=new TimesaleBulkReplies(root.resolve("failure-manifests"),failingHost(service.bulkHost(),new AtomicBoolean(true),new AtomicBoolean(true),writes))){
                var preview=bulk.preview(TimesaleBulkReplies.OPENING,TimesaleBulkReplies.CLOSING);var originalIds=new HashMap<String,String>();
                for(var raw:preview.getAsJsonArray("entries")){var entry=raw.getAsJsonObject();originalIds.put(entry.get("case_identity").getAsString(),entry.get("request_id").getAsString());}
                bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);
                var partial=awaitBulk(bulk,"PARTIAL");check(partial.get("registered_count").getAsInt()==19&&partial.get("held_count").getAsInt()==1,"one failed target is held while successful originals survive");
                check(publicCount(workflow)==19&&writes.get()==19,"lost acknowledgement is read back instead of posted again");
                bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),true);awaitBulk(bulk,"COMPLETED");
                check(publicCount(workflow)==20&&writes.get()==20,"explicit retry only posts the one unresolved target");
                for(var pair:originalIds.entrySet())check(VocInboxRunner.read(root.resolve("cases").resolve(pair.getKey()+".json")).getAsJsonArray("public_replies").get(0).getAsJsonObject().get("id").getAsString().equals(pair.getValue()),"per-case fixed identity survives retry");
            }
        }
        System.out.println("PASS one failure and lost acknowledgement preserve successes and original per-case ids");
    }
    private static void interruptedBatchOnlyResumesExplicitly()throws Exception {
        Path root=ResolutionPortalTest.fixture(),store=root.resolve("interrupted-manifests");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,workflow,"","")){
            originals(service,20);JsonObject preview;
            try(var initial=new TimesaleBulkReplies(store,service.bulkHost())){preview=initial.preview(TimesaleBulkReplies.OPENING,TimesaleBulkReplies.CLOSING);}
            var entry=preview.getAsJsonArray("entries").get(0).getAsJsonObject();service.publicReply(ResolutionWorkflow.json("case_identity",entry.get("case_identity").getAsString(),"id",entry.get("request_id").getAsString(),"body",entry.get("body").getAsString()));
            Path manifest=store.resolve("timesale-bulk-replies").resolve(preview.get("batch_id").getAsString()+".json");var saved=TimesaleStateStore.read(manifest);saved.addProperty("state","RUNNING");TimesaleStateStore.write(manifest,saved);
            try(var reopened=new TimesaleBulkReplies(store,service.bulkHost())){
                check(reopened.view().getAsJsonObject().get("state").getAsString().equals("INTERRUPTED"),"running manifest is held on restart");Thread.sleep(50);check(publicCount(workflow)==1,"restart does not resume publication");
                reopened.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),true);awaitBulk(reopened,"COMPLETED");check(publicCount(workflow)==20,"explicit retry reconciles first receipt and publishes only remaining cases");
            }
        }
        System.out.println("PASS restart holds unknown work until explicit reconciliation with the same frozen ids");
    }
}
