import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Read-only display projections use synthetic stored evidence, never a live CRM or model. */
public final class TimesaleInquiryDisplayTest {
    private TimesaleInquiryDisplayTest(){ }
    private static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    private static JsonObject find(JsonObject view,String id){return view.getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject).filter(r->r.get("case_identity").getAsString().equals(id)).findFirst().orElseThrow();}
    private static JsonObject display(ResolutionWorkflow flow,ResolutionWorkflow.Actor actor,Path file,String id)throws Exception {
        byte[] before=Files.readAllBytes(file);var result=find(flow.consoleList(actor),id);check(Arrays.equals(before,Files.readAllBytes(file)),"display never mutates the original Case file");return result;
    }
    private static String state(JsonObject row){return row.has("timesale_display")?row.getAsJsonObject("timesale_display").get("state").getAsString():"MISSING";}
    public static void main(String[] args)throws Exception {
        Path root=StaffManagementTest.fixture();var preserved=new HashMap<Path,byte[]>();try(var paths=Files.list(root.resolve("cases"))){for(var p:paths.toList())preserved.put(p,Files.readAllBytes(p));}
        String body="라이브에서 본 니트가 마지막 결제 화면에서는 정가로 바뀌어요.";var original=TimesaleSalesforceEngineTest.original(0,body);original.addProperty("Id","500000000000001AAA");original.addProperty("CaseNumber","00001000");original.addProperty("Subject","[FASHION-TRIAL-ENGINE100] TS-001 · 타임세일 문의");original.addProperty("Product__c","TS-KNIT");original.addProperty("Priority","Medium");
        String id=ResolutionWorkflow.crmIdentity(original.get("Id").getAsString());Path file=root.resolve("cases").resolve(id+".json");
        var noModel=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new AssertionError("read-only display never calls AI");});
        try(var flow=new ResolutionWorkflow(root,noModel)){
            var admin=flow.actor("staff-admin");flow.bindSalesforceTimesale("FASHION-TRIAL-ENGINE100",Map.of(body,"TS-KNIT"));flow.ingestSalesforce(flow.actor("crm-intake"),original,true);
            var row=VocInboxRunner.read(file);row.getAsJsonObject("timesale_finding").addProperty("matched",true);row.addProperty("status","WAITING_TEAM");WorkLifecycle.persist(file,row);
            String expectedTitle=body.substring(0,body.length()-1);var waiting=display(flow,admin,file,id);check(waiting.has("display_subject")&&waiting.get("display_subject").getAsString().equals(expectedTitle),"UI title comes from the inquiry body, hiding the technical Salesforce tag");
            check(waiting.get("subject").equals(original.get("Subject"))&&waiting.get("description").getAsString().equals(body),"original subject and body remain preserved in the projection");check(state(waiting).equals("WAITING_RULE"),"matched unresolved Timesale inquiry displays rule approval waiting");
            var proof=ResolutionWorkflow.json("inquiry_id",id,"campaign_id","TS-WINTER","product_id","TS-KNIT","status","RESOLVED","draft","니트의 확인된 할인 금액은 28,000원입니다.");proof.addProperty("rule_version",1);proof.add("evidence",new JsonArray());flow.recordTimesaleResolution(flow.actor("catalog"),id,proof);
            var ready=display(flow,admin,file,id);check(state(ready).equals("REPLY_REVIEW")&&ready.get("status").getAsString().equals("READY"),"verified draft is review waiting without changing business READY");
            String request=UUID.randomUUID().toString(),answer="검토한 니트 답변입니다. 28,000원을 확인해 주세요.";var receipt=ResolutionWorkflow.json("case_id",original.get("Id").getAsString(),"request_id",request,"body",answer,"comment_id","00aAAAAAAAAAAAAAAA","result_comment_id","00aBBBBBBBBBBBBBBB");for(String flag:List.of("registered","published","result_recorded"))receipt.addProperty(flag,true);
            flow.publicReplyFromSalesforceTimesale(flow.actor("catalog"),ResolutionWorkflow.json("case_identity",id,"id",request,"body",answer),receipt);var acknowledged=VocInboxRunner.read(file);
            var done=display(flow,admin,file,id);check(state(done).equals("REPLY_REGISTERED")&&done.get("status").getAsString().equals("READY"),"exact Salesforce receipt shows reply registered while READY and open inquiry remain unchanged");
            check(!done.getAsJsonObject("staff_task").get("body").getAsString().contains("아직 등록하지"),"registered answer does not keep a stale unregistered instruction");
            check(done.getAsJsonObject("completion").get("customer_delivery").getAsString().equals("RECORDED"),"confirmed public answer is projected as recorded");
            for(String fault:List.of("case_id","request_id","body","registered","published","result_recorded","comment_id","result_comment_id","missing-receipt","missing-reply")){
                var changed=acknowledged.deepCopy();var external=changed.getAsJsonArray("salesforce_reply_receipts").get(0).getAsJsonObject();
                if(fault.equals("missing-receipt"))changed.remove("salesforce_reply_receipts");else if(fault.equals("missing-reply"))changed.remove("public_replies");else if(Set.of("registered","published","result_recorded").contains(fault))external.addProperty(fault,false);else external.addProperty(fault,"different");
                WorkLifecycle.persist(file,changed);var held=display(flow,admin,file,id);check(!state(held).equals("REPLY_REGISTERED"),"mismatched or incomplete receipt never claims publication: "+fault);
                check(!held.getAsJsonObject("completion").get("customer_delivery").getAsString().equals("RECORDED"),"a local reply alone does not claim Salesforce delivery: "+fault);
            }
            WorkLifecycle.persist(file,acknowledged);var records=new ArrayList<JsonObject>();records.add(original);var only=original.deepCopy();only.addProperty("Id","500000000000099AAA");only.addProperty("CaseNumber","00009999");records.add(only);
            var catalog=new SalesforceCaseCatalog(root,SalesforceCaseCatalogTest.fixture(records,new AtomicInteger()),Clock.systemUTC(),Runnable::run,SalesforceAdapter.APPROVED_ORG);
            var merged=find(flow.consoleList(admin,catalog),id);check(merged.get("display_subject").getAsString().equals(expectedTitle)&&state(merged).equals("REPLY_REGISTERED"),"catalog refresh keeps the body title and verified reply status");
            var unconnected=find(flow.consoleList(admin,catalog),"sf:"+only.get("Id").getAsString());check(unconnected.get("display_subject").getAsString().equals(expectedTitle)&&!state(unconnected).equals("REPLY_REGISTERED"),"unconnected catalog row hides technical title without inventing completion");
            for(var saved:preserved.entrySet()){check(Arrays.equals(saved.getValue(),Files.readAllBytes(saved.getKey())),"existing inquiry bytes remain unchanged");var ordinary=find(flow.consoleList(admin),saved.getKey().getFileName().toString().replace(".json",""));check(!ordinary.has("timesale_display")&&!ordinary.has("display_subject"),"ordinary inquiry display remains unchanged");}
        }
        System.out.println("PASS Timesale body titles, three accurate stages, exact Salesforce receipt matching, catalog merge and read-only ordinary-case preservation");
    }
}
