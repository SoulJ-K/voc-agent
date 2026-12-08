import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Real local staff/customer HTTP and production collection transport; the CRM and model are synthetic. */
public final class TimesaleEditedProposalFlowTest {
    private TimesaleEditedProposalFlowTest(){ }
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    private static JsonObject json(Object... values){return SalesforceTimesaleTransport.json(values);}
    private static String text(JsonObject value,String key){return value.get(key).getAsString();}
    static class Wire implements SalesforceTimesaleTransport.Transport {
        final Map<String,JsonObject> cases=new LinkedHashMap<>();final List<JsonObject> comments=new ArrayList<>();
        final AtomicInteger collectionPosts=new AtomicInteger();
        @Override public JsonObject organization(VisibilityFollowup.Step guard)throws Exception {guard.run();return json("Id","00D000000000001","OrganizationType","Developer Edition","IsSandbox",false);}
        @Override public JsonArray query(String query,VisibilityFollowup.Step guard)throws Exception {
            guard.run();var quoted=new HashSet<String>();var matcher=Pattern.compile("'([^']*)'").matcher(query);while(matcher.find())quoted.add(matcher.group(1));var out=new JsonArray();
            if(query.contains(" FROM CaseComment ")){for(var row:comments)if(quoted.contains(text(row,"ParentId")))out.add(row.deepCopy());return out;}
            for(var row:cases.values()){
                if(query.contains("Subject IN (")&&!quoted.contains(text(row,"Subject")))continue;
                if(query.contains("Id IN (")&&!quoted.contains(text(row,"Id")))continue;
                out.add(row.deepCopy());
            }return out;
        }
        @Override public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception {
            guard.run();for(var raw:records){var row=raw.getAsJsonObject().deepCopy();row.remove("attributes");String id=String.format(Locale.ROOT,"500ZZZ%09dAAA",cases.size()+1);row.addProperty("Id",id);row.addProperty("CaseNumber",String.format(Locale.ROOT,"TEST-%04d",cases.size()+1));row.addProperty("IsClosed",false);for(String field:List.of("CreatedDate","SystemModstamp","LastModifiedDate"))row.addProperty(field,Instant.now().toString());for(String field:List.of("Order_Number__c","ContactId","SuppliedEmail"))row.add(field,JsonNull.INSTANCE);cases.put(id,row);}
        }
        @Override public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception {throw new AssertionError("reviewed bulk answers must use the collection transport");}
        @Override public void createComments(JsonArray records,VisibilityFollowup.Step guard)throws Exception {
            guard.run();collectionPosts.incrementAndGet();check(records.size()==200,"100 public plus100 internal original-Case records in one collection");
            for(var raw:records){var row=raw.getAsJsonObject().deepCopy();check(text(row.getAsJsonObject("attributes"),"type").equals("CaseComment"),"explicit original comment type");row.remove("attributes");row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",comments.size()+1));comments.add(row);}
        }
    }
    static SalesforceTimesaleTransport transport(Path root,Wire wire)throws Exception {
        var policy=json("schema_version",1,"approval_id",UUID.randomUUID().toString(),"run_id",UUID.randomUUID().toString(),"trial_tag","FASHION-TRIAL-EDITFLOW100","org_id","00D000000000001","owner_id","005000000000001AAA","status","New","origin","Web","valid_from",Instant.now().minusSeconds(20).toString(),"expires_at",Instant.now().plusSeconds(3600).toString(),"approved_synthetic",true,"notifications_checked",true,"allow_case_create",true,"allow_case_read",true,"allow_public_comment",true,"allow_result_comment",true,"max_cases",100,"campaign_id","TS-WINTER","corpus_sha256",SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports()));
        policy.add("product_values",json("TS-KNIT","TS-KNIT","TS-DENIM","TS-DENIM"));Path file=root.resolve("synthetic-edit-approval.json");Files.writeString(file,policy.toString());Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));return new SalesforceTimesaleTransport(root,file,wire);
    }
    static TimesaleReplayHost.Round round(Path root,Path tool,String operations,String customer,Wire wire)throws Exception {
        var model=ResolutionPortalTest.fixed();var flow=new ResolutionWorkflow(root,model);var portal=InquiryPortal.forResolution(root,"customer-verified",tool,model);
        var service=new TimesaleDemoService(root,flow,operations,customer,Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
        var transport=transport(root,wire);var source=new SalesforceTimesalePipeline.Source(){
            public JsonArray seedBatch(int from,int count,List<String> reports)throws Exception{return transport.seedBatch(from,count,reports);}
            public JsonArray query(String query)throws Exception{return transport.query(query);}
            public JsonObject view()throws Exception{return transport.view();}
            public JsonObject publicReceipt(String id,String request,String body,JsonObject result)throws Exception{return transport.publicReceipt(id,request,body,result);}
            public boolean supportsBulkReplies(){return true;}
            public JsonArray publicReceipts(JsonArray requests)throws Exception{return transport.publicReceipts(requests);}
            public void close(){transport.close();}
        };
        var pipeline=new SalesforceTimesalePipeline(root,flow,service,source,SalesforceTimesalePipeline.products(),1,1);
        var timer=new TimesalePresentation.Timer(){public void schedule(Runnable task,long millis){throw new AssertionError("this focused test never starts the presentation timer");}public void close(){ }};
        var presentation=new TimesalePresentation(root,service,Clock.systemUTC(),timer,pipeline::start);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
        return new TimesaleReplayHost.Round(root,model,flow,portal,service,presentation,app,null,pipeline);
    }
    private static JsonObject post(TimesaleReplayHost host,ConsoleConnectedTest.StaffBrowser actor,String path,JsonObject request,int expected)throws Exception {
        var response=StaffSessionTest.request(host.operations(),path,actor.cookie(),request.toString(),host.round().app.token);
        check(response.statusCode()==expected,"HTTP "+path+" expected "+expected+" got "+response.statusCode()+" "+response.body());return JsonParser.parseString(response.body()).getAsJsonObject();
    }
    static Path baseline()throws Exception {
        Path source=StaffManagementTest.fixture(),base=Files.createTempDirectory(source.getParent(),"edited-proposal-host-").resolve("data");
        try(var files=Files.walk(source)){for(var file:files.toList()){Path target=base.resolve(source.relativize(file));if(Files.isDirectory(file))Files.createDirectories(target);else Files.copy(file,target);}}
        return base;
    }
    public static void main(String[] args)throws Exception {
        Path base=baseline(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");var wire=new Wire();
        var originals=new HashMap<String,byte[]>();try(var files=Files.list(base.resolve("cases"))){for(var file:files.toList())originals.put(file.getFileName().toString(),Files.readAllBytes(file));}
        byte[] originalStaff=Files.readAllBytes(base.resolve("collaboration-staff.json"));
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","synthetic-edit-flow-admin","staff-agent-1","synthetic-edit-flow-staff"),(root,operations,customer)->round(root,tool,operations,customer,wire),null,null,null,Clock.systemUTC());var client=HttpClient.newHttpClient()){
            var admin=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-admin","synthetic-edit-flow-admin");var staff=ConsoleConnectedTest.StaffBrowser.signIn(host.staffForTest(),"staff-agent-1","synthetic-edit-flow-staff");
            ((SalesforceTimesalePipeline)host.round().source).start(100);var service=host.round().service;var before=TimesaleAiFlowTest.await(service,state->state.getAsJsonArray("inquiries").size()==100&&state.getAsJsonObject("ai").get("classified").getAsInt()==100&&text(state.getAsJsonObject("ai"),"state").equals("READY"),30);
            var originalProposal=before.getAsJsonObject("issue").getAsJsonObject("analysis").get("proposed_rule").deepCopy();byte[] checkoutBefore=Files.readAllBytes(host.round().root.resolve("timesale-checkout.json"));
            var rule=json("discount_percent",25,"ends_at",Instant.now().plusSeconds(1200).toString());var products=new JsonArray();products.add("TS-KNIT");products.add("TS-DENIM");rule.add("product_ids",products);
            var review=json("expected_version",0,"mode","EDITED","reason","프로모션 담당자가 두 상품을25%로 조정했습니다.");review.add("rule",rule);
            var denied=StaffSessionTest.request(host.operations(),"/api/timesale/rule-preview",staff.cookie(),review.toString(),host.round().app.token);check(denied.statusCode()==403,"ordinary staff cannot prepare a rule approval");
            var preview=post(host,admin,"/api/timesale/rule-preview",review,200);var frozen=preview.getAsJsonObject("rule_review");check(frozen!=null&&!text(frozen,"fingerprint").isEmpty(),"server freezes the reviewed proposal");
            check(Arrays.equals(checkoutBefore,Files.readAllBytes(host.round().root.resolve("timesale-checkout.json")))&&wire.comments.isEmpty(),"preview does not apply prices or post customer/internal comments");
            check(preview.getAsJsonObject("issue").getAsJsonObject("analysis").get("proposed_rule").equals(originalProposal),"preview preserves the original model proposal");
            post(host,admin,"/api/timesale/approve",json("expected_version",0,"review_fingerprint",text(frozen,"fingerprint")),200);var completed=TimesaleAiFlowTest.await(service,state->text(state.getAsJsonObject("automation"),"state").equals("COMPLETED"),30);
            check(completed.getAsJsonObject("campaign").get("discount_percent").getAsInt()==30,"original advertised campaign is not rewritten as25%");check(completed.getAsJsonObject("pricing").get("discount_percent").getAsInt()==25,"human-reviewed discount is the final rule");
            var bulk=post(host,admin,"/api/timesale/bulk-preview",json("opening","안녕하세요.","closing","확인된 금액을 안내드립니다."),200).getAsJsonObject("bulk_reply");
            post(host,admin,"/api/timesale/bulk-publish",json("batch_id",text(bulk,"batch_id"),"preview_fingerprint",text(bulk,"preview_fingerprint")),200);var done=TimesaleAiFlowTest.await(service,state->text(state.getAsJsonObject("bulk_reply"),"state").equals("COMPLETED"),60);
            check(wire.collectionPosts.get()==1&&wire.comments.size()==200,"one fixed100-case collection, independent public and internal receipts");
            int checked=0;for(var raw:done.getAsJsonArray("inquiries")){var row=raw.getAsJsonObject();long amount=text(row,"product_id").equals("TS-KNIT")?30000:44250;var response=client.send(HttpRequest.newBuilder(URI.create(text(row,"customer_case_url")+"/view")).GET().build(),HttpResponse.BodyHandlers.ofString());check(response.statusCode()==200,"same inquiry customer view is readable");var visible=JsonParser.parseString(response.body()).getAsJsonObject();check(visible.get("confirmed_amount").getAsLong()==amount&&visible.get("case_number").equals(row.get("case_number"))&&visible.get("description").equals(row.get("body")),"same inquiry, original body and individually revised amount");check(visible.getAsJsonArray("public_replies").size()==1&&text(visible.getAsJsonArray("public_replies").get(0).getAsJsonObject(),"body").contains(String.format(Locale.KOREA,"%,d원",amount)),"exact registered human-reviewed amount is visible");checked++;}
            check(checked==100,"all100 original inquiries were checked");for(var original:originals.entrySet())check(Arrays.equals(original.getValue(),Files.readAllBytes(host.round().root.resolve("cases").resolve(original.getKey()))),"unrelated original inquiries are byte-preserved");check(Arrays.equals(originalStaff,Files.readAllBytes(host.round().root.resolve("collaboration-staff.json"))),"existing staff accounts are byte-preserved");
            System.out.println("PASS authenticated edited proposal preview -> approval ->100 resolutions ->one200-comment collection ->100 exact customer HTTP replies; original AI, advertisements, unrelated inquiries and staff preserved; live external calls0");
        }
    }
}
