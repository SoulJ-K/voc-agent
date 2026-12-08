import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Entirely synthetic CRM. The live constructor is never called by this suite. */
public final class SalesforceTimesaleTransportTest {
    private SalesforceTimesaleTransportTest(){ }
    private static final String ORG="00D000000000001",OWNER="005000000000001AAA";
    private static JsonObject json(Object... values){return SalesforceTimesaleTransport.json(values);}
    private static void check(boolean value,String reason){WorkflowTest.require(value,reason);}
    @FunctionalInterface interface Work {void run()throws Exception;}
    private static void denied(Work action,String reason)throws Exception {try{action.run();throw new AssertionError(reason);}catch(IllegalArgumentException expected){ /* Expected policy or independent readback rejection. */ }}
    private static final class Fake implements SalesforceTimesaleTransport.Transport {
        final Map<String,JsonObject> cases=new LinkedHashMap<>();final List<JsonObject> comments=new ArrayList<>();int createCalls,commentCalls;boolean loseCaseResponse,loseCommentResponse,skipCommentWrite,partialCases;String org=ORG;
        public JsonObject organization(VisibilityFollowup.Step guard)throws Exception {guard.run();return json("Id",org,"OrganizationType","Developer Edition","IsSandbox",false);}
        public JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception {
            guard.run();var out=new JsonArray();
            if(soql.contains(" FROM CaseComment ")){String id=soql.split("ParentId = '",2)[1].split("'",2)[0];for(var r:comments)if(r.get("ParentId").getAsString().equals(id))out.add(r.deepCopy());return out;}
            var names=new HashSet<String>();if(soql.contains("Subject IN (")){var matcher=Pattern.compile("'([^']*)'").matcher(soql);while(matcher.find())names.add(matcher.group(1));}
            for(var r:cases.values())if(names.isEmpty()||names.contains(r.get("Subject").getAsString()))out.add(r.deepCopy());return out;
        }
        public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception {guard.run();createCalls++;int index=0;for(var raw:records){if(partialCases&&index++>=records.size()/2)continue;var r=raw.getAsJsonObject().deepCopy();r.remove("attributes");String id=String.format(Locale.ROOT,"500%012dAAA",cases.size()+1);r.addProperty("Id",id);r.addProperty("CaseNumber",String.format(Locale.ROOT,"%08d",cases.size()+1));r.addProperty("IsClosed",false);r.addProperty("CreatedDate",Instant.now().toString());r.addProperty("SystemModstamp",Instant.now().toString());r.addProperty("LastModifiedDate",Instant.now().toString());r.add("Order_Number__c",JsonNull.INSTANCE);cases.put(id,r);}if(loseCaseResponse)throw new java.io.IOException("synthetic response lost after committing the Cases");}
        public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception {guard.run();commentCalls++;if(skipCommentWrite)throw new java.io.IOException("synthetic no response before observing a write");var row=payload.deepCopy();row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",comments.size()+1));comments.add(row);if(loseCommentResponse)throw new java.io.IOException("synthetic comment response lost after committing");}
    }
    private record Fixture(Path root,Path policy,Fake fake,SalesforceTimesaleTransport transport)implements AutoCloseable {
        public void close(){transport.close();}
    }
    private static Fixture fixture()throws Exception {
        Path root=WorkflowTest.scratch(),p=root.resolve("approval.json");var policy=json("schema_version",1,"approval_id",UUID.randomUUID().toString(),"run_id",UUID.randomUUID().toString(),"trial_tag","FASHION-TRIAL-1234ABCDEF12","org_id",ORG,"owner_id",OWNER,"status","New","origin","Web","valid_from",Instant.now().minusSeconds(10).toString(),"expires_at",Instant.now().plusSeconds(3600).toString(),"approved_synthetic",true,"notifications_checked",true,"allow_case_create",true,"allow_case_read",true,"allow_public_comment",true,"allow_result_comment",true,"max_cases",100,"campaign_id","TS-WINTER","corpus_sha256",SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports()));policy.add("product_values",json("TS-KNIT","TS-KNIT","TS-DENIM","TS-DENIM"));Files.writeString(p,policy.toString());Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));var fake=new Fake();return new Fixture(root,p,fake,new SalesforceTimesaleTransport(root,p,fake));
    }
    private static JsonObject proof(String product){return json("status","RESOLVED","campaign_id","TS-WINTER","product_id",product,"rule_version",1,"checkout_price",product.equals("TS-KNIT")?28000:41300,"verified_at",Instant.now().toString());}
    private static String id(JsonObject row){return row.get("Id").getAsString();}
    private static String product(JsonObject row){return row.get("Product__c").getAsString();}
    private static JsonObject first(Fixture f)throws Exception {return f.transport.seedBatch(0,1,TimesaleCorpus.reports()).get(0).getAsJsonObject();}
    private static void hundredOriginalsAndReplies()throws Exception {
        try(var f=fixture()){
            check(f.transport.view().get("delivered").getAsInt()==0&&!f.transport.view().get("started").getAsBoolean(),"preparation and reads never create Cases");
            f.fake.loseCaseResponse=true;var originals=new JsonArray();for(int i=0;i<100;i+=10)originals.addAll(f.transport.seedBatch(i,10,TimesaleCorpus.reports()));
            check(originals.size()==100&&f.fake.createCalls==10&&f.fake.cases.size()==100,"100 distinct Salesforce originals exist before engine ingestion even when create responses are lost");
            for(int i=0;i<100;i+=10)f.transport.seedBatch(i,10,TimesaleCorpus.reports());check(f.fake.createCalls==10,"replaying seed requests reads original Cases without another POST");
            check(f.transport.query("SELECT Id,SystemModstamp FROM Case WHERE Subject LIKE '["+f.transport.trialTag()+"] %' LIMIT 200").size()==100,"the existing collector reads exactly the registered and independently verified originals");
            f.fake.loseCommentResponse=true;
            for(var raw:originals){var original=raw.getAsJsonObject();String request=UUID.randomUUID().toString(),body="직원 검토 답변 · "+product(original);var resolution=proof(product(original));var receipt=f.transport.publicReceipt(id(original),request,body,resolution);check(receipt.get("registered").getAsBoolean()&&receipt.get("result_recorded").getAsBoolean()&&receipt.get("case_id").getAsString().equals(id(original)),"customer reply and result are independently verified on the same Salesforce Case");resolution.addProperty("verified_at",Instant.now().plusSeconds(1).toString());f.transport.publicReceipt(id(original),request,body,resolution);}
            check(f.fake.commentCalls==200&&f.fake.comments.size()==200,"100 public replies and 100 internal results are never duplicated by response-loss retries");
            long publicCount=f.fake.comments.stream().filter(r->r.get("IsPublished").getAsBoolean()).count();check(publicCount==100,"public and internal visibility stay distinct");
            for(var original:f.fake.cases.values())check(!original.get("IsClosed").getAsBoolean()&&original.get("Status").getAsString().equals("New"),"publication never closes or changes the original Case status");
            denied(()->new SalesforceTimesaleTransport(WorkflowTest.scratch(),f.policy,f.fake),"the same approval may not be used by two processes or separate roots");f.transport.close();
            try(var restarted=new SalesforceTimesaleTransport(f.root,f.policy,f.fake)){check(restarted.view().get("started").getAsBoolean()&&restarted.view().get("delivered").getAsInt()==100,"restart recovers saved start and original receipts without creating Cases");}
        }
    }
    private static void unknownResponsesNeverRepeat()throws Exception {
        try(var f=fixture()){
            f.fake.partialCases=true;denied(()->f.transport.seedBatch(0,10,TimesaleCorpus.reports()),"partial composite must remain unconfirmed");int calls=f.fake.createCalls;denied(()->f.transport.seedBatch(0,10,TimesaleCorpus.reports()),"missing results must not be resent");check(f.fake.createCalls==calls&&f.fake.cases.size()==5,"unknown partial Case creation never creates the missing five automatically");
        }
        try(var f=fixture()){
            var row=first(f);String request=UUID.randomUUID().toString();f.fake.skipCommentWrite=true;denied(()->f.transport.publicReceipt(id(row),request,"직원 검토 답변",proof(product(row))),"unknown comment write is held");f.fake.skipCommentWrite=false;denied(()->f.transport.publicReceipt(id(row),request,"직원 검토 답변",proof(product(row))),"a retry may only search the original attempt");check(f.fake.commentCalls==1&&f.fake.comments.isEmpty(),"unknown comment response does not cause a second POST");
        }
    }
    private static void ownershipAndRevocation()throws Exception {
        try(var f=fixture()){
            var row=first(f);String request=UUID.randomUUID().toString();var resolution=proof(product(row));f.transport.publicReceipt(id(row),request,"그대로 검토한 답변",resolution);int count=f.fake.commentCalls;
            var changed=proof(product(row));changed.addProperty("rule_version",2);changed.addProperty("checkout_price",30000);f.transport.publicReceipt(id(row),request,"그대로 검토한 답변",changed);check(f.fake.commentCalls==count,"an exact existing reply receipt remains confirmable after a newer rule without republishing historical text");
            denied(()->f.transport.publicReceipt(id(row),UUID.randomUUID().toString(),"다른 답변",proof(product(row))),"another request may not replace the frozen reviewed answer");
            denied(()->f.transport.publicReceipt("500999999999999AAA",UUID.randomUUID().toString(),"잘못된 대상",proof(product(row))),"foreign Case is denied");
            f.fake.comments.get(0).addProperty("IsPublished",false);denied(()->f.transport.publicReceipt(id(row),request,"그대로 검토한 답변",resolution),"visibility mismatch is never treated as confirmation");check(f.fake.commentCalls==count,"readback mismatch sends no extra comment");
        }
        try(var f=fixture()){
            var row=first(f);f.fake.cases.get(id(row)).addProperty("Description","다른 고객 원문");denied(()->f.transport.query("SELECT Id FROM Case WHERE Subject LIKE '["+f.transport.trialTag()+"] %' LIMIT 200"),"changed original must not enter the collector");denied(()->f.transport.publicReceipt(id(row),UUID.randomUUID().toString(),"검토 답변",proof(product(row))),"changed original must not receive a reply");check(f.fake.commentCalls==0,"changed original never mutates CRM");
        }
        try(var f=fixture()){
            var row=first(f);var extra=row.deepCopy();extra.addProperty("Id","500999999999999AAA");f.fake.cases.put(id(extra),extra);denied(()->f.transport.query("SELECT Id FROM Case WHERE Subject LIKE '["+f.transport.trialTag()+"] %' LIMIT 200"),"unknown extra Case with the same campaign tag must be held");
        }
        try(var f=fixture()){
            first(f);var policy=VocIntake.parseObject(Files.readString(f.policy));policy.addProperty("allow_public_comment",false);Files.writeString(f.policy,policy.toString());denied(()->f.transport.seedBatch(1,1,TimesaleCorpus.reports()),"revoked parent policy blocks the next write");denied(()->f.transport.view(),"revocation is visible in reads too");denied(()->SalesforceTimesaleTransport.openLive(WorkflowTest.scratch(),f.policy),"invalid live approval is rejected before saved authentication or any network access");check(f.fake.createCalls==1,"revocation creates no extra Case");
        }
        try(var f=fixture()){
            f.fake.org="00D999999999999AAA";denied(()->f.transport.seedBatch(0,1,TimesaleCorpus.reports()),"another org is denied");check(f.fake.createCalls==0,"org mismatch is checked before creation");
        }
        try(var f=fixture()){
            var row=first(f);f.fake.cases.get(id(row)).addProperty("ContactId","003000000000001AAA");denied(()->f.transport.publicReceipt(id(row),UUID.randomUUID().toString(),"검토 답변",proof(product(row))),"contact-linked Case is not synthetic-safe");check(f.fake.commentCalls==0,"a Contact link never causes public publication");
        }
        try(var f=fixture()){
            var row=first(f);var oversized=proof(product(row));oversized.addProperty("evidence","검증 근거".repeat(1500));denied(()->f.transport.publicReceipt(id(row),UUID.randomUUID().toString(),"검토 답변",oversized),"an invalid result payload must be rejected before public publication");check(f.fake.commentCalls==0,"all comment payloads are checked before the first external write");
        }
    }
    private static void nextDayApproval()throws Exception {
        try(var f=fixture()){
            f.transport.close();var policy=VocIntake.parseObject(Files.readString(f.policy));
            policy.addProperty("expires_at",Instant.now().plusSeconds(31*3600).toString());Files.writeString(f.policy,policy.toString());
            try(var ready=new SalesforceTimesaleTransport(f.root,f.policy,f.fake)){check(ready.view().get("delivered").getAsInt()==0&&f.fake.createCalls==0,"next-afternoon preparation creates no Cases");}
            policy.addProperty("expires_at",Instant.now().plusSeconds(49*3600).toString());Files.writeString(f.policy,policy.toString());
            denied(()->new SalesforceTimesaleTransport(f.root,f.policy,f.fake),"approval beyond48hours must be rejected");
        }
    }
    private static void officialAuthentication()throws Exception {
        var calls=new ArrayList<List<String>>();String fakeToken="SYNTHETIC_TOKEN_NEVER_A_REAL_CREDENTIAL";
        var auth=SalesforceTimesaleTransport.liveAuthentication(ORG,args->{calls.add(args);return args.contains("show-access-token")?json("accessToken",fakeToken):json("id",ORG,"instanceUrl","https://synthetic.salesforce.com","accessToken","REDACTED ACCESS TOKEN");});
        check(auth.get("accessToken").getAsString().equals(fakeToken)&&calls.equals(List.of(List.of("org","display","--target-org","voc","--json"),List.of("org","auth","show-access-token","--target-org","voc","--json"))),"only the official dedicated command supplies the unmasked in-memory token");
        calls.clear();denied(()->SalesforceTimesaleTransport.liveAuthentication(ORG,args->{calls.add(args);return json("id","00D999999999999","instanceUrl","https://synthetic.salesforce.com");}),"wrong saved org is rejected before requesting a token");check(calls.size()==1,"org guard precedes token retrieval");
        denied(()->SalesforceTimesaleTransport.liveAuthentication(ORG,args->args.contains("show-access-token")?json("accessToken","REDACTED ACCESS TOKEN"):json("id",ORG,"instanceUrl","https://synthetic.salesforce.com")),"masked and whitespace-containing values are never sent as authentication headers");
    }
    public static void main(String[] args)throws Exception {nextDayApproval();officialAuthentication();hundredOriginalsAndReplies();unknownResponsesNeverRepeat();ownershipAndRevocation();System.out.println("PASS 100 Salesforce-first originals, original-Case public reply and internal result, exact receipt retries, separate visibility and frozen permissions");System.out.println("PASS official in-memory authentication, response-loss, partial-create, foreign/changed/contact-linked Case, duplicate marker, visibility mismatch, org mismatch and revoked policy boundaries");}
}
