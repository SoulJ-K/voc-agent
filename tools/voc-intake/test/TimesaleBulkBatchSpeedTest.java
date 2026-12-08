import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Synthetic wire counters measure actual request reduction, never fabricated success or live Salesforce timing. */
public final class TimesaleBulkBatchSpeedTest {
    private TimesaleBulkBatchSpeedTest(){ }
    private static final String ORG="00D000000000001",OWNER="005000000000001AAA";
    private static JsonObject json(Object... fields){return SalesforceTimesaleTransport.json(fields);}
    private static void check(boolean value,String why){WorkflowTest.require(value,why);}
    private static final class Fake implements SalesforceTimesaleTransport.Transport {
        final Path root;final Map<String,JsonObject> cases=new LinkedHashMap<>();final List<JsonObject> comments=new ArrayList<>();int calls,batchPosts,singlePosts,limit=200;boolean loseResponse;int delayMillis;
        Fake(Path root){this.root=root;}
        private void wire(VisibilityFollowup.Step guard)throws Exception {guard.run();calls++;if(delayMillis>0)Thread.sleep(delayMillis);}
        @Override public JsonObject organization(VisibilityFollowup.Step guard)throws Exception {wire(guard);return json("Id",ORG,"OrganizationType","Developer Edition","IsSandbox",false);}
        @Override public JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception {
            wire(guard);var values=new HashSet<String>();var matcher=Pattern.compile("'([^']*)'").matcher(soql);while(matcher.find())values.add(matcher.group(1));var result=new JsonArray();
            if(soql.contains(" FROM CaseComment ")){for(var row:comments)if(values.contains(row.get("ParentId").getAsString()))result.add(row.deepCopy());return result;}
            for(var row:cases.values())if(!soql.contains(" IN (")||values.contains(row.get(soql.contains("Subject IN (")?"Subject":"Id").getAsString()))result.add(row.deepCopy());return result;
        }
        @Override public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception {
            wire(guard);for(var raw:records){var row=raw.getAsJsonObject().deepCopy();row.remove("attributes");String id=String.format(Locale.ROOT,"500%012dAAA",cases.size()+1);row.addProperty("Id",id);row.addProperty("CaseNumber",Integer.toString(cases.size()+1));row.addProperty("IsClosed",false);row.addProperty("CreatedDate",Instant.now().toString());row.addProperty("SystemModstamp",Instant.now().toString());row.addProperty("LastModifiedDate",Instant.now().toString());row.add("Order_Number__c",JsonNull.INSTANCE);cases.put(id,row);}
        }
        private void append(JsonObject payload){var row=payload.deepCopy();row.remove("attributes");row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",comments.size()+1));comments.add(row);}
        @Override public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception {wire(guard);singlePosts++;append(payload);}
        @Override public void createComments(JsonArray records,VisibilityFollowup.Step guard)throws Exception {
            wire(guard);batchPosts++;check(records.size()<=200,"one collection is at most200 records");
            for(var raw:records){var row=raw.getAsJsonObject();String suffix=row.get("IsPublished").getAsBoolean()?"public":"result";Path attempt=root.resolve("salesforce-timesale/replies").resolve(row.get("ParentId").getAsString()).resolve(suffix+"-attempt.json");check(Files.isRegularFile(attempt),"every fixed per-case attempt is durable before the single collection POST");check(row.getAsJsonObject("attributes").get("type").getAsString().equals("CaseComment"),"actual collection record type is explicit");}
            for(int i=0;i<Math.min(limit,records.size());i++)append(records.get(i).getAsJsonObject());if(loseResponse)throw new java.io.IOException("synthetic lost collection response after commit");
        }
        void resetCounters(){calls=0;batchPosts=0;singlePosts=0;}
    }
    private record Fixture(Path root,Path policy,Fake fake,SalesforceTimesaleTransport transport,JsonArray originals)implements AutoCloseable {
        @Override public void close(){transport.close();}
    }
    private static Fixture fixture(boolean engine)throws Exception {
        Path root=engine?ResolutionPortalTest.fixture():WorkflowTest.scratch(),policy=root.resolve("collection-approval.json");
        var grant=json("schema_version",1,"approval_id",UUID.randomUUID().toString(),"run_id",UUID.randomUUID().toString(),"trial_tag","FASHION-TRIAL-BATCH10001","org_id",ORG,"owner_id",OWNER,"status","New","origin","Web","valid_from",Instant.now().minusSeconds(10).toString(),"expires_at",Instant.now().plusSeconds(3600).toString(),"approved_synthetic",true,"notifications_checked",true,"allow_case_create",true,"allow_case_read",true,"allow_public_comment",true,"allow_result_comment",true,"max_cases",100,"campaign_id","TS-WINTER","corpus_sha256",SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports()));grant.add("product_values",json("TS-KNIT","TS-KNIT","TS-DENIM","TS-DENIM"));Files.writeString(policy,grant.toString());Files.setPosixFilePermissions(policy,PosixFilePermissions.fromString("rw-------"));
        var fake=new Fake(root);var transport=new SalesforceTimesaleTransport(root,policy,fake);var originals=new JsonArray();for(int i=0;i<100;i+=10)originals.addAll(transport.seedBatch(i,10,TimesaleCorpus.reports()));return new Fixture(root,policy,fake,transport,originals);
    }
    private static JsonArray requests(JsonArray originals){var requests=new JsonArray();for(var raw:originals){var original=raw.getAsJsonObject();String product=original.get("Product__c").getAsString();long amount=product.equals("TS-KNIT")?28000:41300;
        var proof=json("status","RESOLVED","campaign_id","TS-WINTER","product_id",product,"rule_version",1,"checkout_price",amount,"verified_at",Instant.now().toString());var request=json("case_id",original.get("Id").getAsString(),"request_id",UUID.randomUUID().toString(),"body","직원 검토 "+product+" 금액 "+amount+"원");request.add("resolution",proof);requests.add(request);}return requests;}
    private static void benchmarkAndLoss()throws Exception {
        int sequential;long singleMillis,batchMillis;
        try(var f=fixture(false)){var requests=requests(f.originals);f.fake.resetCounters();f.fake.delayMillis=2;long start=System.nanoTime();for(var raw:requests){var request=raw.getAsJsonObject();f.transport.publicReceipt(request.get("case_id").getAsString(),request.get("request_id").getAsString(),request.get("body").getAsString(),request.getAsJsonObject("resolution"));}singleMillis=(System.nanoTime()-start)/1000000;sequential=f.fake.calls;check(sequential==800&&f.fake.singlePosts==200,"baseline100 replies require800 requests including independent reads");}
        try(var f=fixture(false)){var originals=f.fake.cases.toString();var requests=requests(f.originals);f.fake.resetCounters();f.fake.delayMillis=2;f.fake.loseResponse=true;long start=System.nanoTime();var receipts=f.transport.publicReceipts(requests);batchMillis=(System.nanoTime()-start)/1000000;
            check(receipts.size()==100&&f.fake.calls==5&&f.fake.batchPosts==1&&f.fake.singlePosts==0&&f.fake.comments.size()==200,"one collection plus four source/readback requests confirms all100 independently despite lost acknowledgement");check(originals.equals(f.fake.cases.toString()),"original Cases and statuses are unchanged");
            check(f.transport.publicReceipts(requests).size()==100&&f.fake.batchPosts==1&&f.fake.comments.size()==200,"explicit repeat uses readback only and never resends a lost collection");
            var changed=requests.deepCopy();changed.get(99).getAsJsonObject().addProperty("body","다르게 바뀐 답변");boolean denied=false;try{f.transport.publicReceipts(changed);}catch(IllegalArgumentException expected){denied=true;}check(denied&&f.fake.batchPosts==1,"changed reviewed body cannot reuse original requests");
        }
        System.out.println("MEASURE synthetic100 sequential_requests="+sequential+" batch_requests=5 sequential_ms="+singleMillis+" batch_ms="+batchMillis+" artificial_roundtrip_ms=2");
    }
    private static void partialAndSourceGuards()throws Exception {
        try(var f=fixture(false)){var requests=requests(f.originals);f.fake.limit=199;var first=f.transport.publicReceipts(requests);check(first.size()==99&&f.fake.comments.size()==199,"a missing internal result does not complete the hundredth Case");f.fake.limit=200;check(f.transport.publicReceipts(requests).size()==99&&f.fake.batchPosts==1,"partial write remains held without automatic or explicit duplicate POST");}
        try(var f=fixture(false)){var requests=requests(f.originals);f.fake.cases.get(requests.get(99).getAsJsonObject().get("case_id").getAsString()).addProperty("Description","원문 변경");boolean denied=false;try{f.transport.publicReceipts(requests);}catch(IllegalArgumentException expected){denied=true;}check(denied&&f.fake.batchPosts==0,"every original is verified before any collection write");}
        try(var f=fixture(false)){var requests=requests(f.originals);f.fake.append(json("ParentId",requests.get(0).getAsJsonObject().get("case_id").getAsString(),"CommentBody","이미 등록된 다른 고객 답변","IsPublished",true));boolean denied=false;try{f.transport.publicReceipts(requests);}catch(IllegalArgumentException expected){denied=true;}check(denied&&f.fake.batchPosts==0,"existing unrelated public replies block all writes");}
    }
    private static void actualServiceBatchAndPartial()throws Exception {
        try(var f=fixture(true);var flow=new ResolutionWorkflow(f.root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(f.root,flow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);var pipeline=new SalesforceTimesalePipeline(f.root,flow,service,f.transport)) {
            pipeline.start(300);TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),30);service.approve(0);TimesaleAutomationTest.completed(service,100);
            var first=service.view().getAsJsonArray("inquiries").get(0).getAsJsonObject();service.publicReply(ResolutionWorkflow.json("case_identity",first.get("case_identity").getAsString(),"id",UUID.randomUUID().toString(),"body",first.get("draft").getAsString()));
            var preview=service.bulkPreview("안녕하세요.","상품별 확인 금액입니다.");check(preview.get("total_count").getAsInt()==99&&preview.get("already_registered_count").getAsInt()==1,"the reviewed collection keeps the previously answered Case out of the99 targets");f.fake.resetCounters();f.fake.limit=197;service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());
            var done=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("PARTIAL"),30).getAsJsonObject("bulk_reply");check(done.get("registered_count").getAsInt()==98&&done.get("held_count").getAsInt()==1&&f.fake.batchPosts==1&&f.fake.singlePosts==0,"actual service and pipeline use one99-case collection and only the98 fully confirmed mirrors complete");
            service.bulkRetry(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("PARTIAL"),30);check(f.fake.batchPosts==1,"same fixed service retry cannot resend the unconfirmed comment");
            var held=done.getAsJsonArray("entries").asList().stream().map(JsonElement::getAsJsonObject).filter(row->row.get("status").getAsString().equals("HELD")).findFirst().orElseThrow();var source=service.view().getAsJsonArray("inquiries").asList().stream().map(JsonElement::getAsJsonObject).filter(row->row.get("case_identity").equals(held.get("case_identity"))).findFirst().orElseThrow();
            f.fake.append(TimesaleStateStore.read(f.root.resolve("salesforce-timesale/replies").resolve(source.get("salesforce_case_id").getAsString()).resolve("result-request.json")));
            service.bulkRetry(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());var recovered=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30).getAsJsonObject("bulk_reply");check(recovered.get("registered_count").getAsInt()==99&&f.fake.batchPosts==1&&f.fake.comments.size()==200,"a later independently visible result completes99 reviewed targets without another POST");
        }
    }
    public static void main(String[] args)throws Exception {benchmarkAndLoss();partialAndSourceGuards();actualServiceBatchAndPartial();System.out.println("PASS fixed100 review, durable200 attempts, one collection, per-Case independent receipts, lost-response deduplication and partial hold");}
}
