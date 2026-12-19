import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.time.*;
import java.io.IOException;

/** Customer entry must never silently bypass an explicitly enabled Salesforce connection. */
public final class SalesforcePortalIntakeTest {
    static final String BODY="상품 사양 무게는 한 짝 기준인가요?";
    static final String CASE="500AAAAAAAAAAAAAAA",OWNER="005AAAAAAAAAAAAAAA";
    static JsonObject obj(String... fields) {return ResolutionWorkflow.json(fields);}
    static void check(boolean ok,String why) { WorkflowTest.require(ok,why); }
    static JsonObject policy(Path root) throws Exception {
        var value=obj("approval_id",UUID.randomUUID().toString(),"org_id",SalesforceAdapter.APPROVED_ORG,
            "customer","customer-verified","body_sha256",SalesforcePortalIntake.bodyDigest(BODY),"owner_id",OWNER,
            "status","New","origin","Web","valid_from",Instant.now().minusSeconds(10).toString(),
            "expires_at",Instant.now().plusSeconds(600).toString());
        value.addProperty("schema_version",1);value.addProperty("max_cases",1);
        for(String key:List.of("approved_synthetic","allow_case_create","allow_case_read","notifications_checked"))value.addProperty(key,true);
        WorkLifecycle.persist(root.resolve("salesforce-portal-policy.json"),value);return value;
    }
    static final class Fake implements SalesforcePortalIntake.Transport {
        final Path root;final List<JsonObject> cases=new ArrayList<>();int creates,reads;
        String fault="",org=SalesforceAdapter.APPROVED_ORG;
        final ExistingCaseRepliesTest.Wire replies=new ExistingCaseRepliesTest.Wire(new JsonObject());
        Fake(Path directory){root=directory;}
        ExistingCaseReplies replyService() throws Exception {
            return new ExistingCaseReplies(root,replies,"00D000000000001",Set.of(CASE),()->{},Clock.systemUTC());
        }
        public JsonObject organization(VisibilityFollowup.Step guard) throws Exception {guard.run();var value=obj("Id",org,"OrganizationType","Developer Edition");value.addProperty("IsSandbox",false);return value;}
        public JsonArray find(String subject,VisibilityFollowup.Step guard) throws Exception {
            guard.run();
            reads++;var found=new JsonArray();for(var row:cases)if(row.get("Subject").getAsString().equals(subject))found.add(row.deepCopy());return found;
        }
        public void create(Path body,VisibilityFollowup.Step guard) throws Exception {
            guard.run();creates++;
            if(fault.equals("no-commit"))throw new IOException("synthetic lost response");
            var row=VocInboxRunner.read(body);row.addProperty("Id",creates==1?CASE:"500"+String.format("%015d",creates));row.addProperty("CaseNumber","SYNTHETIC-"+String.format("%03d",creates));
            row.addProperty("CreatedDate",Instant.now().toString());row.addProperty("IsClosed",false);
            if(fault.equals("body"))row.addProperty("Description","다른 원문");
            if(fault.equals("owner"))row.addProperty("OwnerId","005BBBBBBBBBBBBBBB");
            if(fault.equals("closed"))row.addProperty("IsClosed",true);
            cases.add(row);
            replies.source=row.deepCopy();
            if(fault.equals("duplicate"))cases.add(row.deepCopy());
            if(fault.equals("stop"))Files.writeString(root.resolve("stop"),"synthetic stop");
            if(fault.equals("revoke"))Files.delete(root.resolve("salesforce-portal-policy.json"));
            if(fault.equals("lost-response"))throw new IOException("synthetic committed but response lost");
        }
    }
    static ResolutionWorkflow flow(Path root,Fake sf) throws Exception {
        return new ResolutionWorkflow(root,ResolutionPortalTest.fixed(),CustomerIntakeTest.synthetic(),
            selected->{throw new AssertionError("unrelated CRM cohort must not be read");},new SalesforcePortalIntake(root,sf));
    }
    static JsonObject payload(String submission) {return obj("submission_id",submission,"body",BODY,"context_ref","product:trail-flex:fog-270");}
    static long count(Path root) throws Exception {
        if(Files.notExists(root.resolve("cases")))return 0;
        try(var files=Files.list(root.resolve("cases"))){return files.filter(p->p.toString().endsWith(".json")).count();}
    }
    static void rejects(WorkflowTest.Check action,String why) throws Exception {
        boolean rejected=false;try{action.run();}catch(Exception expected){rejected=true;}check(rejected,why);
    }
    static void missingPolicy() throws Exception {
        Path root=ResolutionPortalTest.fixture();
        System.setProperty("voc.portal.salesforce","true");
        boolean blocked=false;
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            flow.submit(flow.actor("customer-verified"),ResolutionWorkflow.json(
                "submission_id",UUID.randomUUID().toString(),"body","가상 상품 문의입니다."));
        } catch(Exception expected) { blocked=true; }
        finally { System.clearProperty("voc.portal.salesforce"); }
        check(blocked && Files.notExists(root.resolve("cases")),
            "Salesforce mode requires a host policy; must not report a local-only submission as success");
        System.out.println("PASS Salesforce portal: missing policy blocks before submission");
    }
    static void successAndRecovery(String fault) throws Exception {
        Path root=ResolutionPortalTest.fixture();policy(root);var sf=new Fake(root);sf.fault=fault;
        String submission=UUID.randomUUID().toString(),oldId=UUID.randomUUID().toString();
        var old=obj("id",oldId,"customer","customer-verified","body","기존 문의 원문","owner","주문팀",
            "status","HELD","headline","기존 보류","received_at",Instant.now().toString());old.add("history",new JsonArray());
        Files.createDirectory(root.resolve("cases"));WorkLifecycle.persist(root.resolve("cases").resolve(oldId+".json"),old);
        byte[] before=Files.readAllBytes(root.resolve("cases").resolve(oldId+".json"));
        String id;
        try(var writer=sf.replyService();var workflow=flow(root,sf)) {
            workflow.enableSalesforceReplies(writer);
            var customer=workflow.actor("customer-verified");
            var result=workflow.submit(customer,payload(submission));id=result.get("case_identity").getAsString();
            check(id.equals(ResolutionWorkflow.crmIdentity(CASE)),"Salesforce Case identity determines the imported inquiry");
            check(result.get("case_number").getAsString().equals("SYNTHETIC-001"),"same Salesforce number returned");
            check(workflow.submit(customer,payload(submission)).get("case_identity").getAsString().equals(id),"duplicate submit returns same case");
            for(int i=0;i<200;i++) {
                var saved=VocInboxRunner.read(root.resolve("cases").resolve(id+".json"));
                if(!saved.get("status").getAsString().equals("INVESTIGATING"))break;Thread.sleep(25);
            }
            var saved=VocInboxRunner.read(root.resolve("cases").resolve(id+".json"));
            check(saved.get("status").getAsString().equals("PRODUCT_ANSWERED"),"existing product investigation retains portal context");
            check(saved.get("body").getAsString().equals(BODY),"Salesforce readback preserves the original body");
            var reply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","확인한 상품 사양을 안내드립니다.");
            workflow.publicReply(workflow.actor("product"),reply);
            workflow.publicReply(workflow.actor("product"),reply);
            check(sf.replies.posts==2,"one public reply and one internal result across retries");
            var customerRows=workflow.list(customer).getAsJsonArray("cases");
            var visible=customerRows.asList().stream().map(JsonElement::getAsJsonObject)
                .filter(row->row.get("case_identity").getAsString().equals(id)).findFirst().orElseThrow();
            check(visible.getAsJsonArray("public_replies").size()==1 && !visible.has("history"),"same customer inquiry shows one reply and hides internal history");
            check(workflow.list(workflow.actor("customer-other")).getAsJsonArray("cases").isEmpty(),"other customer sees no inquiry");
            check(workflow.consoleList(workflow.actor("product")).getAsJsonArray("cases").size()==2,"console retains old inquiry alongside new Salesforce case");
            rejects(()->workflow.submit(customer,payload(UUID.randomUUID().toString())),"single-case grant cannot create another case");
            var changed=payload(submission);changed.addProperty("context_ref","product:trail-flex:stone-280");
            rejects(()->workflow.submit(customer,changed),"same request cannot change its authenticated context");
            check(count(root)==2 && Arrays.equals(before,Files.readAllBytes(root.resolve("cases").resolve(oldId+".json"))),"existing records are byte-for-byte preserved");
        }
        try(var restarted=flow(root,sf)) {
            check(restarted.submit(restarted.actor("customer-verified"),payload(submission)).get("case_identity").getAsString().equals(id),"restart recovers the same external case");
        }
        check(sf.creates==1 && sf.cases.size()==1 && count(root)==2,"one POST across retries, restart and lost response");
        sf.cases.get(0).addProperty("Id","500BBBBBBBBBBBBBBB");
        try(var restarted=flow(root,sf)) {
            rejects(()->restarted.submit(restarted.actor("customer-verified"),payload(submission)),"a different external case cannot replace the verified identity");
        }
        check(count(root)==2 && sf.creates==1,"replaced external identity creates no new local or external case");
        System.out.println("PASS Salesforce portal "+fault+": readback, receive, investigation, reply, privacy, preservation, restart, one POST");
    }
    static void failures() throws Exception {
        for(String fault:List.of("no-commit","body","owner","closed","duplicate","stop","revoke","wrong-org","expired","wrong-body","wrong-customer")) {
            Path root=ResolutionPortalTest.fixture();var approved=policy(root);var sf=new Fake(root);sf.fault=fault;
            if(fault.equals("wrong-org"))sf.org="00DBBBBBBBBBBBBBBB";
            if(fault.equals("expired")) {
                approved.addProperty("valid_from",Instant.now().minusSeconds(120).toString());
                approved.addProperty("expires_at",Instant.now().minusSeconds(1).toString());
                WorkLifecycle.persist(root.resolve("salesforce-portal-policy.json"),approved);
            }
            var request=payload(UUID.randomUUID().toString());
            if(fault.equals("wrong-body"))request.addProperty("body","승인하지 않은 원문");
            try(var workflow=flow(root,sf)) {
                var customer=workflow.actor(fault.equals("wrong-customer")?"customer-other":"customer-verified");
                rejects(()->workflow.submit(customer,request),"must block "+fault);
                rejects(()->workflow.submit(customer,request),"repeated request must block "+fault);
            }
            check(count(root)==0 && sf.creates<=1,"failed or unverified external save never creates a local case or repeats POST: "+fault);
            if(List.of("wrong-org","expired","wrong-body","wrong-customer").contains(fault))check(sf.creates==0 && sf.reads==0,"blocked before any case access: "+fault);
            System.out.println("PASS Salesforce portal blocked "+fault);
        }
    }
    static void httpJourney() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");policy(root);var sf=new Fake(root);
        var model=ResolutionPortalTest.fixed();String submission=UUID.randomUUID().toString();
        var writer=sf.replyService();
        ExistingCaseReplies.registerForTest(root,writer);
        try(writer;var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,CustomerIntakeTest.synthetic(),
                selected->{throw new AssertionError("unexpected cohort read");},new SalesforcePortalIntake(root,sf));
            var staff=InquiryPortal.forResolution(root,"product",tool,model);
            var other=InquiryPortal.forResolution(root,"customer-other",tool,model)) {
            var html=InquiryPortalTest.request(customer.origin(),"GET","/",null,customer.token,customer.origin());
            check(html.statusCode()==200 && html.body().contains("문의"),"existing customer page is served");
            var preview=ConsoleConnectedTest.request(customer,"POST","/api/resolution-intake-preview",payload(submission),200);
            preview=ConsoleConnectedTest.request(customer,"POST","/api/resolution-intake-preview",obj("submission_id",submission,"body",BODY,
                "revision",preview.get("revision").getAsString(),"action","skip"),200);
            check(sf.creates==0,"intake discussion does not create a Salesforce case");
            var confirm=obj("submission_id",submission,"revision",preview.get("revision").getAsString());
            var result=ConsoleConnectedTest.request(customer,"POST","/api/resolution-intake-confirm",confirm,200);
            String id=result.get("case_identity").getAsString();
            check(ConsoleConnectedTest.request(customer,"POST","/api/resolution-intake-confirm",confirm,200).get("case_identity").getAsString().equals(id),"confirmation retry deduplicates");
            for(int i=0;i<200;i++) {
                var saved=VocInboxRunner.read(root.resolve("cases").resolve(id+".json"));
                if(!saved.get("status").getAsString().equals("INVESTIGATING"))break;Thread.sleep(25);
            }
            var list=ConsoleConnectedTest.request(staff,"GET","/api/console",null,200).getAsJsonArray("cases");
            check(list.size()==1 && list.get(0).getAsJsonObject().get("case_identity").getAsString().equals(id),"existing console endpoint receives the Salesforce case");
            ConsoleConnectedTest.request(staff,"POST","/api/resolution-public-reply",obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","가상 상품 답변입니다."),200);
            var view=ConsoleConnectedTest.request(customer,"GET","/api/view",null,200).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(view.getAsJsonArray("public_replies").size()==1 && !view.has("intake_review") && !view.has("history"),"same customer page retains its public reply and privacy");
            check(ConsoleConnectedTest.request(other,"GET","/api/view",null,200).getAsJsonArray("cases").isEmpty(),"other customer remains isolated");
            check(sf.creates==1,"one Salesforce save across HTTP confirmation retries");
            check(sf.replies.posts==2,"portal reply and internal result reached the simulated CRM");
            System.out.println("PASS Salesforce portal HTTP: existing page, preview, confirmation, external save/readback, console and customer reply");
        }
    }
    static void cliTransport() throws Exception {
        Path root=ResolutionPortalTest.fixture();policy(root);
        Path fake=root.resolve("fake-sf.py");
        Files.writeString(fake,"""
            #!/usr/bin/env python3
            # SYNTHETIC_SF_TEST_ONLY_NO_NETWORK
            import json,sys,pathlib,datetime,os
            args=sys.argv[1:]; folder=pathlib.Path(__file__).parent
            assert args[args.index('--target-org')+1]=='voc'
            assert os.environ['SF_AUTOUPDATE_DISABLE']=='true'
            def emit(result): print(json.dumps({'status':0,'result':result}))
            if args[:2]==['data','query']:
                query=args[args.index('--query')+1]
                if 'FROM Organization' in query:
                    records=[{'Id':'%s','OrganizationType':'Developer Edition','IsSandbox':False}]
                else:
                    assert "FROM Case WHERE Subject = '[VOC-PORTAL-" in query
                    file=folder/'fake-record.json'
                    records=[json.loads(file.read_text())] if file.exists() else []
                emit({'done':True,'totalSize':len(records),'records':records})
            else:
                assert args[:3]==['api','request','rest']
                assert args[3].endswith('/sobjects/Case')
                assert args[args.index('--method')+1]=='POST'
                assert args[args.index('--header')+1]=='Sforce-Auto-Assign:FALSE'
                file=folder/'fake-record.json'; assert not file.exists()
                body=json.loads(pathlib.Path(args[args.index('--body')+1][1:]).read_text())
                assert set(body)=={'Subject','Description','Origin','Status','OwnerId'}
                body.update(Id='%s',CaseNumber='SYNTHETIC-CLI-001',IsClosed=False,
                    CreatedDate=datetime.datetime.now(datetime.timezone.utc).isoformat())
                file.write_text(json.dumps(body));emit({'success':True,'id':body['Id']})
            """.formatted(SalesforceAdapter.APPROVED_ORG,CASE));
        check(fake.toFile().setExecutable(true),"synthetic CLI executable setup");
        var connection=SalesforcePortalIntake.forTest(root,fake);
        String submission=UUID.randomUUID().toString();
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed(),CustomerIntakeTest.synthetic(),
            selected->{throw new AssertionError("unexpected cohort read");},connection)) {
            var customer=workflow.actor("customer-verified");
            var result=workflow.submit(customer,payload(submission));
            check(result.get("case_number").getAsString().equals("SYNTHETIC-CLI-001"),"actual subprocess path independently reads the created record");
            check(workflow.submit(customer,payload(submission)).get("case_identity").equals(result.get("case_identity")),"CLI path repeats reads without a second create");
            for(int i=0;i<100;i++) {
                var saved=VocInboxRunner.read(root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(CASE)+".json"));
                if(!saved.get("status").getAsString().equals("INVESTIGATING"))break;Thread.sleep(25);
            }
        }
        System.out.println("PASS Salesforce portal CLI: fixed org, guarded process, Case-only POST, explicit owner, no auto-assignment, independent readback");
    }
    private static void awaitLocalCase(Path root,JsonObject receipt)throws Exception {
        Path file=root.resolve("cases").resolve(receipt.get("case_identity").getAsString()+".json");
        long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
        do {
            if(Files.isRegularFile(file)){
                String status=VocInboxRunner.read(file).get("status").getAsString();
                if(!Set.of("RECEIVED","INVESTIGATING").contains(status))return;
            }
            Thread.sleep(25);
        }while(System.nanoTime()<deadline);
        throw new AssertionError("모의 Salesforce 문의가 로컬 조사 기록에 반영되지 않았습니다");
    }

    static void continuous() throws Exception {
        Path root=ResolutionPortalTest.fixture();var trial=policy(root);var sf=new Fake(root);
        String trialSubmission=UUID.randomUUID().toString();
        try(var workflow=flow(root,sf)) {
            awaitLocalCase(root,workflow.submit(workflow.actor("customer-verified"),payload(trialSubmission)));
        }
        Path proof=root.resolve("salesforce-portal").resolve(trial.get("approval_id").getAsString()).resolve("verified.json");
        var ongoing=trial.deepCopy();
        for(String key:List.of("body_sha256","customer","max_cases","valid_from","expires_at"))ongoing.remove(key);
        ongoing.addProperty("schema_version",2);ongoing.addProperty("mode","CONTINUOUS_SYNTHETIC");
        ongoing.addProperty("approval_id",UUID.randomUUID().toString());
        ongoing.addProperty("authorized_at",Instant.now().minus(Duration.ofDays(1)).toString());
        ongoing.add("customers",VocIntake.JSON.toJsonTree(List.of("customer-verified")));
        ongoing.addProperty("trial_approval_id",trial.get("approval_id").getAsString());
        ongoing.addProperty("trial_case_id",CASE);
        ongoing.addProperty("trial_receipt_sha256",ReviewLedger.hash(VocIntake.JSON.toJson(VocInboxRunner.read(proof))));
        WorkLifecycle.persist(root.resolve("salesforce-portal-policy.json"),ongoing);
        var second=payload(UUID.randomUUID().toString());second.addProperty("body","가상 상품 소재도 확인해 주세요.");
        String id;
        try(var workflow=flow(root,sf)) {
            var customer=workflow.actor("customer-verified");
            rejects(()->workflow.submit(customer,payload(trialSubmission)),"an original trial request must not create another Case after permission changes");
            check(sf.creates==1,"switching mode cannot duplicate the trial submission");
            var result=workflow.submit(customer,second);id=result.get("case_identity").getAsString();
            check(!id.equals(ResolutionWorkflow.crmIdentity(CASE)),"continued intake creates an independent Salesforce case after the trial");
            check(workflow.submit(customer,second).get("case_identity").getAsString().equals(id),"ongoing intake deduplicates per submission");
            rejects(()->workflow.submit(workflow.actor("customer-other"),payload(UUID.randomUUID().toString())),"ongoing scope excludes unapproved customer");
            awaitLocalCase(root,result);
        }
        try(var restarted=flow(root,sf)) {
            check(restarted.submit(restarted.actor("customer-verified"),second).get("case_identity").getAsString().equals(id),"ongoing policy survives restarts without time expiry");
            var third=payload(UUID.randomUUID().toString());third.addProperty("body","다음 가상 상품 문의입니다.");
            awaitLocalCase(root,restarted.submit(restarted.actor("customer-verified"),third));
            Files.writeString(root.resolve("stop"),"stop");
            rejects(()->restarted.submit(restarted.actor("customer-verified"),payload(UUID.randomUUID().toString())),"ongoing writes remain revocable");
        }
        check(sf.creates==3 && count(root)==3,"one trial plus separate subsequent inquiries, no duplicated POST");
        Files.delete(root.resolve("stop"));Files.writeString(proof,"{}");
        rejects(()->new SalesforcePortalIntake(root,sf),"ongoing mode requires intact verified trial evidence");
        System.out.println("PASS continuous Salesforce intake: verified trial, independent submissions, no timer expiry, restart dedupe, customer scope and stop");
    }
    static void journalRecovery() throws Exception {
        Path root=ResolutionPortalTest.fixture();policy(root);var sf=new Fake(root);
        try(var workflow=flow(root,sf)) {
            var actor=workflow.actor("customer-verified");var request=payload(UUID.randomUUID().toString());
            var context=new ResolutionProduct(new ResolutionSources(root.resolve("systems"))).bind(actor,"product:trail-flex:fog-270");
            new SalesforcePortalIntake(root,sf).submit(actor,request,context,null);
            check(sf.creates==1&&count(root)==0,"simulate committed CRM receipt before local workflow connection");
            check(workflow.recoverPortalSubmissions()==1&&count(root)==1&&sf.creates==1,"journal recovery connects same Case without another POST");
            check(workflow.recoverPortalSubmissions()==0&&sf.creates==1,"connected receipt is not ingested or investigated twice");
            for(int i=0;i<200;i++){
                var stored=VocInboxRunner.read(root.resolve("cases/"+ResolutionWorkflow.crmIdentity(CASE)+".json"));
                if(!stored.get("status").getAsString().equals("INVESTIGATING"))break;
                Thread.sleep(10);
            }
        }
        System.out.println("PASS committed receipt recovery: original journal, same Case, no repeated create or duplicate workflow");
    }
    public static void main(String[] args) throws Exception {
        if(args.length>0 && args[0].equals("continuous")){continuous();return;}
        missingPolicy();successAndRecovery("normal");successAndRecovery("lost-response");failures();httpJourney();cliTransport();continuous();journalRecovery();
    }
}
