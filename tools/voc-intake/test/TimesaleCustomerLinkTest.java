import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Scoped fictional Cases and actual local HTTP; no live AI, CRM or Slack calls. */
public final class TimesaleCustomerLinkTest {
    private TimesaleCustomerLinkTest(){ }
    private static final class Time extends Clock {
        Instant now=Instant.now();public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return this;}public Instant instant(){return now;}
    }
    private static void check(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    private static TimesaleReplayHost.Round round(Path root,Path tool,String operations,String customer,Clock clock,AtomicInteger writes)throws Exception {
        var model=ResolutionPortalTest.fixed();var flow=new ResolutionWorkflow(root,model);var portal=InquiryPortal.forResolution(root,"customer-verified",tool,model);
        var service=new TimesaleDemoService(root,flow,operations,customer,clock,new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false);
        var products=new LinkedHashMap<String,String>();for(int i=0;i<100;i++)products.put(TimesaleCorpus.reports().get(i),i%2==0?"TS-KNIT":"TS-DENIM");
        service.configureSalesforce("FASHION-TRIAL-CUSTOMER100",products,(caseId,requestId,body,proof)->{
            writes.incrementAndGet();var receipt=ResolutionWorkflow.json("case_id",caseId,"request_id",requestId,"body",body,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB");for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);return receipt;
        });
        var timer=new TimesalePresentation.Timer(){public void schedule(Runnable next,long millis){ }public void close(){ }};
        var presentation=new TimesalePresentation(root,service,clock,timer);var app=new TimesaleDemoApp(service,tool.resolve("ui"),presentation);
        return new TimesaleReplayHost.Round(root,model,flow,portal,service,presentation,app,null);
    }
    private static HttpResponse<String> get(HttpClient client,String url)throws Exception{return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofString());}
    private static JsonObject json(HttpResponse<String> response){check(response.statusCode()==200,"authorized public JSON is readable: "+response.statusCode());return JsonParser.parseString(response.body()).getAsJsonObject();}
    private static void whitelist(JsonObject view){
        check(view.keySet().equals(Set.of("case_number","subject","description","product_name","original_price","confirmed_amount","status","public_replies")),"customer JSON is a fresh exact public-field whitelist");
        for(var raw:view.getAsJsonArray("public_replies"))check(raw.getAsJsonObject().keySet().equals(Set.of("body","registered_at")),"public replies contain no internal account, draft, receipt or evidence");
    }
    public static void main(String[] args)throws Exception {
        Path source=StaffManagementTest.fixture(),container=WorkflowTest.scratch(),base=container.resolve("base"),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var paths=Files.walk(source)){for(var path:paths.toList()){Path target=base.resolve(source.relativize(path));if(Files.isDirectory(path))Files.createDirectories(target);else Files.copy(path,target);}}
        var clock=new Time();var writes=new AtomicInteger();
        try(var host=new TimesaleReplayHost(base,tool,Map.of("staff-admin","synthetic-customer-link"),(root,operations,customer)->round(root,tool,operations,customer,clock,writes),null,null,null,clock);var client=HttpClient.newHttpClient()){
            var service=host.round().service;var flow=host.round().flow;service.beginSalesforceIntake();
            for(int i=0;i<100;i++){var original=TimesaleSalesforceEngineTest.original(i,TimesaleCorpus.reports().get(i));original.addProperty("CreatedDate",clock.instant().toString());original.addProperty("Subject","[FASHION-TRIAL-CUSTOMER100] TS-"+String.format(Locale.ROOT,"%03d",i+1)+" · 타임세일 문의");original.addProperty("Product__c",i%2==0?"TS-KNIT":"TS-DENIM");flow.ingestSalesforce(flow.actor("crm-intake"),original,true);service.ingestSalesforce(original);}
            service.finishSalesforceIntake();var initial=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("ai").get("classified").getAsInt()==100&&v.getAsJsonObject("ai").get("state").getAsString().equals("READY"),20);
            var first=initial.getAsJsonArray("inquiries").get(0).getAsJsonObject();String link=first.get("customer_case_url").getAsString();
            check(link.startsWith(host.customer()+"/timesale-public/"),"Salesforce inquiry must issue a scoped customer-view link instead of an empty or unrelated private-customer URL");
            var waiting=json(get(client,link+"/view"));whitelist(waiting);check(waiting.getAsJsonArray("public_replies").isEmpty()&&waiting.get("confirmed_amount").isJsonNull(),"drafts and unapproved prices are not public answers");
            var page=get(client,link);check(page.statusCode()==200&&page.body().contains("OVREET")&&page.body().contains("담당자 답변"),"customer page reuses the existing storefront language");
            check(page.headers().firstValue("Referrer-Policy").orElse("").equals("no-referrer")&&page.headers().firstValue("Cache-Control").orElse("").contains("no-store"),"capability URLs are not cached or leaked through referrers");
            check(get(client,link+"/style.css").statusCode()==200&&get(client,link+"/viewer.js").statusCode()==200,"capability-scoped local assets load");
            service.approve(0);TimesaleAutomationTest.completed(service,100);var preview=service.bulkPreview("안녕하세요.","최종 금액을 확인해 주세요.");service.bulkPublish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString());
            var done=TimesaleAiFlowTest.await(service,v->v.getAsJsonObject("bulk_reply").get("state").getAsString().equals("COMPLETED"),30);check(writes.get()==100,"100 reviewed replies reach the injected original-Case writer");
            var before=new HashMap<Path,byte[]>();try(var files=Files.list(host.round().root.resolve("cases"))){for(var file:files.toList())before.put(file,Files.readAllBytes(file));}
            for(var raw:done.getAsJsonArray("inquiries")){var row=raw.getAsJsonObject();String url=row.get("customer_case_url").getAsString();var visible=json(get(client,url+"/view"));whitelist(visible);long amount=row.get("product_id").getAsString().equals("TS-KNIT")?28000:41300;check(visible.get("confirmed_amount").getAsLong()==amount&&visible.getAsJsonArray("public_replies").size()==1,"each original inquiry exposes its own confirmed amount and registered reply");check(visible.get("description").equals(row.get("body"))&&visible.get("case_number").equals(row.get("case_number")),"same inquiry number and original body remain linked");}
            for(var entry:before.entrySet())check(Arrays.equals(entry.getValue(),Files.readAllBytes(entry.getKey())),"customer GET does not mutate original inquiries");check(writes.get()==100,"customer GET never republishes an answer");
            Path firstFile=host.round().root.resolve("cases").resolve(first.get("case_identity").getAsString()+".json");var saved=VocInboxRunner.read(firstFile);
            for(String fault:List.of("case_id","request_id","body","registered","published","result_recorded","comment_id","result_comment_id")){
                var changed=saved.deepCopy();var receipt=changed.getAsJsonArray("salesforce_reply_receipts").get(0).getAsJsonObject();if(Set.of("registered","published","result_recorded").contains(fault))receipt.addProperty(fault,false);else receipt.addProperty(fault,"wrong");WorkLifecycle.persist(firstFile,changed);
                var withheld=json(get(client,link+"/view"));check(withheld.getAsJsonArray("public_replies").isEmpty()&&withheld.get("confirmed_amount").isJsonNull(),"unconfirmed or mismatched original Salesforce receipt never exposes a reply: "+fault);
            }WorkLifecycle.persist(firstFile,saved);
            String other=done.getAsJsonArray("inquiries").get(1).getAsJsonObject().get("customer_case_url").getAsString();String otherId=done.getAsJsonArray("inquiries").get(1).getAsJsonObject().get("case_identity").getAsString();String id=first.get("case_identity").getAsString();
            for(String invalid:List.of(link.substring(0,link.length()-1)+(link.endsWith("A")?"B":"A"),link.replace(id,otherId),link.replace(initial.get("run_id").getAsString(),UUID.randomUUID().toString()),link+"?next="+other))check(get(client,invalid).statusCode()!=200,"tampered, cross-inquiry, cross-run or query-expanded link is denied");
            var denied=client.send(HttpRequest.newBuilder(URI.create(link+"/view")).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());check(denied.statusCode()==405&&writes.get()==100,"customer capability cannot authorize a write");
            String capability=URI.create(link).getPath().substring(URI.create(link).getPath().lastIndexOf('/')+1);var generalWrite=client.send(HttpRequest.newBuilder(URI.create(host.customer()+"/api/resolution-public-reply")).header("Origin",host.customer()).header("Content-Type","application/json").header("X-VOC-Token",capability).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.ofString());check(generalWrite.statusCode()!=200&&writes.get()==100,"a viewer capability is not a general API or publication credential");
            var originalView=json(get(client,host.customer()+"/api/view"));var newIds=new HashSet<String>();for(var raw:initial.getAsJsonArray("inquiries"))newIds.add(raw.getAsJsonObject().get("case_identity").getAsString());check(originalView.getAsJsonArray("cases").size()==6&&originalView.getAsJsonArray("cases").asList().stream().noneMatch(raw->newIds.contains(raw.getAsJsonObject().get("case_identity").getAsString())),"original customer-verified portal keeps its six existing inquiries without inheriting imported guest ownership");
            var savedTime=clock.now;clock.now=clock.now.plusSeconds(49*3600);check(get(client,link).statusCode()!=200,"expired capability is denied");clock.now=savedTime;
            host.open(ResolutionWorkflow.json("document_id",UUID.randomUUID().toString(),"expected_run",initial.get("run_id").getAsString(),"mode","replay"));check(get(client,link).statusCode()!=200,"a previous-round link is denied by the stable current-round dispatcher");
            System.out.println("PASS 100 original-Case customer replies, strict public whitelist, read-only GET, exact inquiry/run/expiry capabilities and unchanged customer ownership");
        }
    }
}
