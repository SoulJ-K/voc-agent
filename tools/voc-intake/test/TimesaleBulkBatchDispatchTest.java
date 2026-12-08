import com.google.gson.*;
import java.util.*;

/** The bulk engine chooses the real batch capability and still confirms each original reply independently. */
public final class TimesaleBulkBatchDispatchTest {
    private TimesaleBulkBatchDispatchTest(){ }
    private static final class Host implements TimesaleBulkReplies.Host {
        final Object lock=new Object();final Map<String,JsonArray> replies=new LinkedHashMap<>();boolean capable=true,ackOnly,loseAck;int singles,batches;
        Host(){for(int i=0;i<99;i++)replies.put(UUID.randomUUID().toString(),new JsonArray());}
        public Object monitor(){return lock;}
        public JsonObject context(){var value=ResolutionWorkflow.json("issue_id","batch-dispatch");value.addProperty("rule_version",1);var rows=new JsonArray();for(String id:replies.keySet()){var row=ResolutionWorkflow.json("case_identity",id,"status","RESOLVED","draft","confirmed draft");row.addProperty("matched",true);rows.add(row);}value.add("inquiries",rows);return value;}
        public JsonObject candidate(String id){var row=ResolutionWorkflow.json("case_identity",id,"product_id","TS-KNIT","product_name","니트","basis_fingerprint","verified-"+id);row.addProperty("amount",28000);row.add("public_replies",replies.get(id).deepCopy());return row;}
        public JsonArray replies(String id){return replies.get(id).deepCopy();}
        private void record(JsonObject entry){replies.get(entry.get("case_identity").getAsString()).add(ResolutionWorkflow.json("id",entry.get("request_id").getAsString(),"body",entry.get("body").getAsString()));}
        public JsonObject register(JsonObject entry){singles++;record(entry);return new JsonObject();}
        public boolean batchRegistration(){return capable;}
        public void registerBatch(JsonArray entries)throws Exception {batches++;if(!ackOnly)for(var raw:entries)record(raw.getAsJsonObject());if(loseAck)throw new java.io.IOException("synthetic lost batch response");}
    }
    private static JsonObject done(TimesaleBulkReplies bulk)throws Exception {long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);while(System.nanoTime()<end){var view=bulk.view().getAsJsonObject();if(Set.of("COMPLETED","PARTIAL").contains(view.get("state").getAsString()))return view;Thread.sleep(10);}throw new AssertionError("batch did not complete");}
    public static void main(String[] args)throws Exception {
        var host=new Host();try(var bulk=new TimesaleBulkReplies(WorkflowTest.scratch(),host)){var preview=bulk.preview("안녕하세요.","금액을 확인해 주세요.");bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);var result=done(bulk);WorkflowTest.require(host.batches==1&&host.singles==0&&result.get("registered_count").getAsInt()==99,"capable host must use one99-target batch, not99 sequential registrations");}
        var uncertain=new Host();uncertain.ackOnly=true;try(var bulk=new TimesaleBulkReplies(WorkflowTest.scratch(),uncertain)){var preview=bulk.preview("안녕하세요.","금액을 확인해 주세요.");bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);var result=done(bulk);WorkflowTest.require(result.get("state").getAsString().equals("PARTIAL")&&result.get("registered_count").getAsInt()==0&&result.get("held_count").getAsInt()==99,"batch ACK without original receipts never counts as success");}
        var lost=new Host();lost.loseAck=true;try(var bulk=new TimesaleBulkReplies(WorkflowTest.scratch(),lost)){var preview=bulk.preview("안녕하세요.","금액을 확인해 주세요.");bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);WorkflowTest.require(done(bulk).get("state").getAsString().equals("COMPLETED")&&lost.batches==1,"lost ACK is reconciled against original replies without resend");}
        var legacy=new Host();legacy.capable=false;try(var bulk=new TimesaleBulkReplies(WorkflowTest.scratch(),legacy)){var preview=bulk.preview("안녕하세요.","금액을 확인해 주세요.");bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);WorkflowTest.require(done(bulk).get("state").getAsString().equals("COMPLETED")&&legacy.batches==0&&legacy.singles==99,"legacy per-Case writers retain their original behavior");}
        System.out.println("PASS one99-target batch dispatch, original receipts required, lost ACK reconciliation and legacy writer compatibility");
    }
}
