import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** New synthetic source events and order records only; never starts sf or a live model. */
public final class CaseRevisionTest {
    static JsonObject obj(String... fields){return ResolutionWorkflow.json(fields);}
    static void check(boolean value,String reason){WorkflowTest.require(value,reason);}
    static JsonObject crm(String id,String body,String modified,String order){
        var row=obj("Id",id,"CaseNumber","VIRTUAL-UPDATE-1","Subject","[FASHION-AUTO-UPDATE] 가상 변경 문의",
            "Description",body,"CreatedDate","2026-12-01T00:00:00Z","SystemModstamp",modified,"ContactId","003AAAAAAAAAAAAAAA","AccountId","001AAAAAAAAAAAAAAA");
        if(order!=null)row.addProperty("Order_Number__c",order);return row;
    }
    static Path fixture()throws Exception {
        Path root=ResolutionPortalTest.fixture();var links=new JsonObject();var rows=new JsonArray();rows.add(obj("contact_id","003AAAAAAAAAAAAAAA","account_id","001AAAAAAAAAAAAAAA","customer","customer-verified"));links.add("records",rows);WorkLifecycle.persist(root.resolve("systems/salesforce-customer-links.json"),links);return root;
    }
    static JsonObject saved(Path root,String id)throws Exception{return VocInboxRunner.read(root.resolve("cases/"+id+".json"));}
    static JsonObject await(Path root,String id,String status)throws Exception {
        for(int n=0;n<500;n++){var row=saved(root,id);if(VocIntake.string(row,"status").equals(status))return row;Thread.sleep(20);}throw new AssertionError("status never reached "+status+": "+saved(root,id).get("status"));
    }
    static void changes()throws Exception {
        Path root=fixture();var feed=new ArrayList<JsonObject>();var queries=new ArrayList<String>();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            var intake=flow.actor("crm-intake");SalesforceAutoIntake.Reader reader=q->{queries.add(q);return VocIntake.JSON.toJsonTree(feed).getAsJsonArray();};
            var watcher=new SalesforceAutoIntake(root,flow,intake,reader);watcher.poll();
            var original=crm("500MMMMMMMMMMMMMMM","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");feed.add(original);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(original,"Id"));await(root,id,"READY");
            var changed=original.deepCopy();changed.addProperty("Description","반품 신청 기간이 며칠인지 다시 확인해 주세요.");changed.addProperty("SystemModstamp","2026-12-03T00:00:00Z");feed.set(0,changed);
            new SalesforceAutoIntake(root,flow,intake,reader).poll();var row=await(root,id,"READY");
            check(row.get("body").equals(changed.get("Description")),"existing Case change is received and re-investigated");
            check(row.getAsJsonObject("initial_request").get("body").equals(original.get("Description")),"first original is immutable");
            check(row.get("model_phase").getAsInt()==2,"same inquiry has a second bounded phase");
            check(ResolutionRevisions.asOf(row).equals(ResolutionRevisions.modified(changed)) && row.get("received_at").equals(row.getAsJsonObject("initial_request").get("received_at")),"new body uses its observed version time while original receipt time is preserved");
            watcher.poll();feed.set(0,original);watcher.poll();
            check(saved(root,id).get("body").equals(changed.get("Description")) && saved(root,id).get("model_phase").getAsInt()==2,"duplicate and older events do not roll back or repeat");
            var preserved=saved(root,id);var collision=obj("case_identity",id,"id",preserved.getAsJsonArray("request_revisions").get(0).getAsJsonObject().get("id").getAsString(),
                "basis",ResolutionOperations.basis(preserved),"order_id","F-SHIP-12","reason","다른 종류의 요청 번호 재사용은 거부해야 합니다.");
            HumanReviewTest.rejected(()->flow.correctOrder(flow.actor("order"),collision));
            check(queries.stream().anyMatch(q->q.contains("SystemModstamp")&&q.contains("Id IN")),"tracked Cases are reconciled independently of created-date overlap");
        }
        System.out.println("PASS source change: same inquiry, preserved original, bounded re-investigation, duplicate/out-of-order/restart");
    }
    static void correction()throws Exception {
        Path root=fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());var denied=InquiryPortal.forResolution(root,"shipping",tool,ResolutionPortalTest.fixed())) {
            String id=ResolutionOperationsTest.submit(customer,root);var before=saved(root,id);
            var payload=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString(),"order_id","F-SHIP-12","reason","같은 고객의 주문 원본으로 잘못 연결된 대상을 바로잡습니다.");
            ResolutionOperationsTest.call(denied,"/api/resolution-correct-order",payload,403);
            var wrong=payload.deepCopy();wrong.addProperty("order_id","F-OTHER");ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",wrong,403);
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,200);ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,200);
            var after=await(root,id,"READY");check(after.get("order_id").getAsString().equals("F-SHIP-12"),"same inquiry resumes on verified corrected order");
            check(after.get("body").equals(before.get("body")) && after.get("model_phase").getAsInt()==2,"correction preserves original and is scheduled only once");
            check(after.getAsJsonArray("request_revisions").size()==1,"prior result snapshot is retained");
        }
        System.out.println("PASS correction: owner-only, current own-order proof, same inquiry, archived result, idempotent resume");
    }
    static void orderEvent()throws Exception {
        Path root=fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");var feed=new ArrayList<JsonObject>();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())){
            var intake=flow.actor("crm-intake");var watcher=new SalesforceAutoIntake(root,flow,intake,q->VocIntake.JSON.toJsonTree(feed).getAsJsonArray());watcher.poll();
            var first=crm("500NNNNNNNNNNNNNNN","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");feed.add(first);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));await(root,id,"READY");
            var next=first.deepCopy();next.addProperty("Order_Number__c","F-SHIP-12");next.addProperty("SystemModstamp","2026-12-03T00:00:00Z");feed.set(0,next);watcher.poll();
            var pending=saved(root,id);check(pending.has("source_hold")&&pending.get("model_phase").getAsInt()==1,"changed order is observed without blind action or re-investigation");
            var stale=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis","old-basis","order_id","F-SHIP-12","reason","새 원본 검토");ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",stale,403);
            var command=stale.deepCopy();command.addProperty("id",UUID.randomUUID().toString());command.addProperty("basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString());
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",command,200);await(root,id,"READY");
            check(saved(root,id).getAsJsonObject("crm_source").get("Order_Number__c").getAsString().equals("F-SHIP-12"),"latest source and corrected target are linked");
            var conflict=next.deepCopy();conflict.addProperty("Description","반품 신청 기간이 며칠인지 다른 원문입니다.");feed.set(0,conflict);watcher.poll();int generation=saved(root,id).get("processing_generation").getAsInt();watcher.poll();
            check(saved(root,id).getAsJsonObject("source_pending").get("reason").getAsString().equals("SOURCE_CONFLICT") && saved(root,id).get("processing_generation").getAsInt()==generation,"same-timestamp conflict is held and duplicate conflict is not replayed");
            var changedCustomer=next.deepCopy();changedCustomer.addProperty("ContactId","003BBBBBBBBBBBBBBB");changedCustomer.addProperty("SystemModstamp","2026-12-04T00:00:00Z");feed.set(0,changedCustomer);watcher.poll();
            check(ConsoleConnectedTest.request(customer,"GET","/api/view",null,200).getAsJsonArray("cases").isEmpty(),"old customer cannot read Case whose observed customer link changed");
        }
        System.out.println("PASS changed target: held until owner confirmation, stale basis denied, conflicting versions and changed customer denied");
    }
    static void concurrentChange()throws Exception {
        Path root=fixture();var feed=new ArrayList<JsonObject>();var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var count=new java.util.concurrent.atomic.AtomicInteger();
        var fixed=ResolutionPortalTest.fixed();var adapter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{if(count.getAndIncrement()==0){entered.countDown();release.await();}return fixed.model().decide(input);});
        try(var flow=new ResolutionWorkflow(root,adapter)){
            var actor=flow.actor("crm-intake");var watcher=new SalesforceAutoIntake(root,flow,actor,q->VocIntake.JSON.toJsonTree(feed).getAsJsonArray());watcher.poll();
            var first=crm("500OOOOOOOOOOOOOOO","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");feed.add(first);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));check(entered.await(5,java.util.concurrent.TimeUnit.SECONDS),"old investigation started");
            var next=first.deepCopy();next.addProperty("Description","반품 신청 기간이 며칠인지 최신 원문을 확인해 주세요.");next.addProperty("SystemModstamp","2026-12-03T00:00:00Z");feed.set(0,next);watcher.poll();
            check(saved(root,id).has("source_pending"),"update preserved while old investigation owns lease");release.countDown();
            for(int n=0;n<100;n++){watcher.poll();var row=saved(root,id);if(row.get("status").getAsString().equals("READY")&&row.get("body").equals(next.get("Description")))break;Thread.sleep(30);}
            var result=await(root,id,"READY");check(result.get("body").equals(next.get("Description"))&&result.get("model_phase").getAsInt()==2&&!result.has("operation"),"late old result cannot overwrite new source or send an action");
        }finally{release.countDown();}
        System.out.println("PASS source update during investigation: old-generation write and action blocked, new generation resumes once");
    }
    static Path engineFixture()throws Exception {
        Path root=ResolutionEngineBridgeTest.fixture(true);var orders=VocInboxRunner.read(root.resolve("systems/orders.json"));var original=orders.getAsJsonArray("records").asList().stream().map(JsonElement::getAsJsonObject).filter(o->o.get("id").getAsString().equals("ORDER-TEST-001")).findFirst().orElseThrow();var second=original.deepCopy();second.addProperty("id","ORDER-TEST-002");orders.getAsJsonArray("records").add(second);WorkLifecycle.persist(root.resolve("systems/orders.json"),orders);
        var config=VocInboxRunner.read(root.resolve("engine-config.json"));
        for(String key:List.of("origins","read_policy","safety_policy","review_policy","screen_review_policy")){
            Path source=Path.of(config.get(key).getAsString());Path target=root.resolve("second-"+key+".json");Files.writeString(target,Files.readString(source).replace("ORDER-TEST-001","ORDER-TEST-002"));config.addProperty(key,target.toString());
        }
        Path secondConfig=root.resolve("second-config.json");WorkLifecycle.persist(secondConfig,config);
        var routes=VocInboxRunner.read(root.resolve("engine-routes.json"));var target=routes.getAsJsonArray("targets").get(0).getAsJsonObject().deepCopy();Path input=root.resolve("second-input.json");Files.writeString(input,Files.readString(Path.of(target.get("input_template").getAsString())).replace("ORDER-TEST-001","ORDER-TEST-002"));target.addProperty("order_id","ORDER-TEST-002");target.addProperty("workflow_config",secondConfig.toString());target.addProperty("input_template",input.toString());routes.getAsJsonArray("targets").add(target);WorkLifecycle.persist(root.resolve("engine-routes.json"),routes);return root;
    }
    static void engineCorrection()throws Exception {
        Path root=engineFixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())){
            var row=ResolutionEngineBridgeTest.submit(customer,root);String id=row.get("id").getAsString();Path previous=ResolutionEngineBridge.checked(root,row);String inputHash=VocWorkflow.digest(previous.resolve("input.json"));
            var opened=ResolutionOperationsTest.call(owner,"/api/resolution-engine-open",obj("case_identity",id),200);var oldUrl=java.net.URI.create(opened.get("url").getAsString());var http=java.net.http.HttpClient.newHttpClient();
            var payload=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString(),"order_id","ORDER-TEST-002","reason","현재 본인 주문 2의 원본을 확인해 연결 정정");
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,200);var after=await(root,id,"READY");Path current=ResolutionEngineBridge.checked(root,after);
            check(!current.equals(previous)&&inputHash.equals(VocWorkflow.digest(previous.resolve("input.json"))),"fresh engine revision preserves previous input and engine");
            check(VocWorkflow.load(current).getAsJsonObject("target").get("order_id").getAsString().equals("ORDER-TEST-002"),"fresh engine binds corrected order only");
            check(http.send(java.net.http.HttpRequest.newBuilder(oldUrl.resolve("/api/view")).GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString()).statusCode()==403,"old opened detail denied after correction");
            for(Path engine:List.of(previous,current))check(VocInboxRunner.read(VocWorkflow.backend(engine,VocWorkflow.load(engine)).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"already accepted orders are not resent during correction");
            check(saved(root,id).getAsJsonArray("request_revisions").size()==1,"same inquiry has preserved engine/result revision");
        }
        System.out.println("PASS engine target correction: old input preserved, new target and engine revision, old detail denied, zero resends");
    }
    static void unknownCorrection()throws Exception {
        Path root=fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed());var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())){
            String id=ResolutionOperationsTest.submit(customer,root);var current=ResolutionOperationsTest.view(owner,id);var draft=current.getAsJsonObject("draft_edit");
            var finish=obj("case_identity",id,"task_id",id,"basis",current.get("basis").getAsString());finish.add("draft_version",draft.get("version"));finish.add("pickup_at",JsonNull.INSTANCE);ResolutionOperationsTest.call(owner,"/api/resolution-finish",finish,200);
            Path file=root.resolve("cases/"+id+".json");var sent=saved(root,id);sent.getAsJsonObject("operation").remove("verified_receipt");sent.addProperty("status","RESULT_UNKNOWN");WorkLifecycle.persist(file,sent);
            Path receipt=root.resolve("systems/customer-inbox/"+id+".json");String before=VocWorkflow.digest(receipt);
            var payload=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString(),"order_id","F-SHIP-12","reason","이전 수신 결과를 대조하고 주문 정정");
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,403);
            ResolutionOperationsTest.call(owner,"/api/resolution-recheck",obj("case_identity",id),200);
            payload.addProperty("basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString());
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,200);await(root,id,"READY");
            check(VocWorkflow.digest(receipt).equals(before)&&!saved(root,id).has("operation"),"existing delivered guidance preserved and never re-sent on correction");
        }
        System.out.println("PASS result-unknown correction: blocked until independent receipt readback, prior guidance preserved, no new send");
    }
    static void pagination()throws Exception {
        Path root=fixture();var records=new ArrayList<JsonObject>();var queries=new ArrayList<String>();
        SalesforceAutoIntake.Reader reader=q->{queries.add(q);var result=new JsonArray();if(q.startsWith("SELECT Id,CreatedDate FROM"))return result;
            var selected=new ArrayList<JsonObject>();if(q.contains("Id IN")){for(var row:records)if(q.contains("'"+row.get("Id").getAsString()+"'"))selected.add(row);}
            else {var matcher=java.util.regex.Pattern.compile("Id > '([^']+)'").matcher(q);String after=matcher.find()?matcher.group(1):"";for(var row:records)if(row.get("Id").getAsString().compareTo(after)>0)selected.add(row);}
            for(var row:selected.subList(0,Math.min(200,selected.size())))result.add(row);return result;};
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())){
            var watcher=new SalesforceAutoIntake(root,flow,flow.actor("crm-intake"),reader);watcher.poll();
            for(int n=0;n<201;n++)records.add(crm("500"+String.format("%015d",n),"","2026-12-03T00:00:00Z",null));
            watcher.poll();check(flow.list(flow.actor("crm-intake")).getAsJsonArray("cases").size()==201,"same-stamp boundary pages do not lose Cases");
            check(queries.stream().anyMatch(q->q.contains("Id >")),"same SystemModstamp uses ID tie-break pagination");
        }
        System.out.println("PASS changed-source pagination: 201 same-stamp Cases, keyset boundary and tracked reconciliation");
    }
    static void missingSource()throws Exception {
        Path root=fixture();var feed=new ArrayList<JsonObject>();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())){
            var actor=flow.actor("crm-intake");var watcher=new SalesforceAutoIntake(root,flow,actor,q->VocIntake.JSON.toJsonTree(feed).getAsJsonArray());watcher.poll();
            var first=crm("500PPPPPPPPPPPPPPP","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");feed.add(first);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));await(root,id,"READY");
            feed.clear();watcher.poll();check(saved(root,id).has("source_missing")&&saved(root,id).has("source_hold"),"missing tracked source holds further actions");
            feed.add(first);watcher.poll();check(!saved(root,id).has("source_hold")&&saved(root,id).get("status").getAsString().equals("READY")&&saved(root,id).get("model_phase").getAsInt()==1,"same source reappearance restores recorded result without new model or send");
        }
        System.out.println("PASS missing/reappearing source: current-scope hold, same-version restoration without replay");
    }
    static void oldUntrackedChange()throws Exception {
        Path root=fixture();var first=crm("500RRRRRRRRRRRRRRR","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");var feed=new ArrayList<JsonObject>();feed.add(first);
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())){
            var actor=flow.actor("crm-intake");var watcher=new SalesforceAutoIntake(root,flow,actor,q->VocIntake.JSON.toJsonTree(feed).getAsJsonArray());watcher.poll();watcher.poll();
            check(flow.list(actor).getAsJsonArray("cases").isEmpty(),"untouched historical Case is not backfilled");
            var changed=first.deepCopy();changed.addProperty("Description","반품 신청 기간이 며칠인지 변경된 문의입니다.");changed.addProperty("SystemModstamp","2026-12-03T00:00:00Z");feed.set(0,changed);watcher.poll();
            String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));check(Files.exists(root.resolve("cases/"+id+".json")),"historical Case modified after observer boundary is received");await(root,id,"READY");watcher.poll();check(saved(root,id).get("model_phase").getAsInt()==1,"one current version, no invented pre-observation history or duplicate model run");
        }
        System.out.println("PASS old untracked Case: historical baseline excluded, newer change received once");
    }
    static void lostEngineCorrection()throws Exception {
        Path root=engineFixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");var origins=VocInboxRunner.read(root.resolve("engine-origins.json"));
        origins.getAsJsonObject("merchant").add("accepted_orders",new JsonArray());origins.getAsJsonObject("merchant").add("visible_orders",new JsonArray());WorkLifecycle.persist(root.resolve("engine-origins.json"),origins);
        String id=UUID.randomUUID().toString();var row=obj("id",id,"customer","customer-verified","owner","주문팀","body","점포 주문 목록에 주문이 보이지 않고 결제 금액도 맞는지 확인해 주세요.","status","RESULT_UNKNOWN","headline","가상 송신 결과 확인 필요","received_at",Instant.now().toString());row.addProperty("model_phase",1);row.add("history",new JsonArray());row.add("origin_context",obj("entry","ORDER_DETAIL","order_id","ORDER-TEST-001"));
        var route=ResolutionEngineBridge.route(root,row,new ResolutionSources(root.resolve("systems")));Path engine=ResolutionEngineBridge.directory(root,row);var binding=obj("directory",engine.toString(),"routes_digest",route.get("routes_digest").getAsString(),"configuration_digest",route.get("configuration_digest").getAsString(),"policy_digest",route.get("policy_digest").getAsString(),"decision_provider","CODE_RULES");row.add("engine_binding",binding);
        Path input=root.resolve("lost-engine-input.json");WorkLifecycle.persist(input,ResolutionEngineBridge.input(row,route));boolean[] sent={false};OrderResend.Wire loss=(api,method,request)->{var response=api.call(method,request);if(method.equals("POST"))sent[0]=true;if(sent[0])throw new java.net.http.HttpTimeoutException("synthetic response loss");return response;};
        VocWorkflow.start(input,Path.of(route.get("workflow_config").getAsString()),engine,tool,new VocWorkflow.Hooks(new CodeWorkflowTransport(()->{}),loss,()->{}));
        check(VocWorkflow.load(engine).get("status").getAsString().equals("RESULT_UNKNOWN"),"real synthetic POST succeeded but acknowledgement and follow-up read were lost");Files.createDirectories(root.resolve("cases"));WorkLifecycle.persist(root.resolve("cases/"+id+".json"),row);
        try(var owner=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed())){
            var payload=obj("case_identity",id,"id",UUID.randomUUID().toString(),"basis",ResolutionOperationsTest.view(owner,id).getAsJsonObject("completion").get("basis").getAsString(),"order_id","ORDER-TEST-002","reason","원래 요청의 실제 수신부터 조회하고 잘못 연결된 주문 대상을 정정");
            ResolutionOperationsTest.call(owner,"/api/resolution-correct-order",payload,200);var current=await(root,id,"READY");
            check(VocInboxRunner.read(VocWorkflow.backend(engine,VocWorkflow.load(engine)).resolve("service.json")).getAsJsonArray("receipts").size()==1,"old action is checked with GET and never resent");
            Path next=ResolutionEngineBridge.checked(root,current);check(VocInboxRunner.read(VocWorkflow.backend(next,VocWorkflow.load(next)).resolve("service.json")).getAsJsonArray("receipts").isEmpty(),"new target was already accepted and is not sent again");
            check(current.getAsJsonArray("request_revisions").get(0).getAsJsonObject().get("prior_effect").getAsString().equals("ACCEPTED_VERIFIED"),"prior confirmed effect remains explicit in correction history");
        }
        System.out.println("PASS lost engine acknowledgement: original scoped GET verifies one actual synthetic receipt, correction resumes without old/new duplicate POST");
    }
    static void metadata()throws Exception {
        Path root=fixture();var feed=new ArrayList<JsonObject>();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())){
            var actor=flow.actor("crm-intake");var watcher=new SalesforceAutoIntake(root,flow,actor,q->VocIntake.JSON.toJsonTree(feed).getAsJsonArray());watcher.poll();
            var first=crm("500SSSSSSSSSSSSSSS","반품 신청 기간이 며칠인지 규정이 궁금합니다.","2026-12-02T00:00:00Z","F-ONE");first.addProperty("OwnerId","005AAAAAAAAAAAAAAA");feed.add(first);watcher.poll();String id=ResolutionWorkflow.crmIdentity(VocIntake.string(first,"Id"));await(root,id,"READY");
            var changed=first.deepCopy();changed.addProperty("Status","Closed");changed.addProperty("SystemModstamp","2026-12-03T00:00:00Z");feed.set(0,changed);watcher.poll();
            var row=saved(root,id);check(row.get("model_phase").getAsInt()==1&&ResolutionOperations.state(row).equals("OPEN")&&!row.has("source_pending"),"upstream status is recorded without another model call or local automatic closeout");
            changed=changed.deepCopy();changed.addProperty("OwnerId","005BBBBBBBBBBBBBBB");changed.addProperty("SystemModstamp","2026-12-04T00:00:00Z");feed.set(0,changed);watcher.poll();
            check(saved(root,id).getAsJsonObject("source_pending").get("reason").getAsString().equals("OWNER_CHANGED"),"unmapped upstream owner change holds actions instead of inheriting authority");
        }
        System.out.println("PASS metadata change: no duplicate model/automatic closeout, unmapped owner change holds actions");
    }
    public static void main(String[] args)throws Exception{if(args.length==0||args[0].equals("changes"))changes();if(args.length==0||args[0].equals("correction"))correction();if(args.length==0||args[0].equals("order-event"))orderEvent();if(args.length==0||args[0].equals("concurrent"))concurrentChange();if(args.length==0||args[0].equals("engine"))engineCorrection();if(args.length==0||args[0].equals("unknown"))unknownCorrection();if(args.length==0||args[0].equals("pagination"))pagination();if(args.length==0||args[0].equals("missing"))missingSource();if(args.length==0||args[0].equals("older"))oldUntrackedChange();if(args.length==0||args[0].equals("lost-engine"))lostEngineCorrection();if(args.length==0||args[0].equals("metadata"))metadata();}
}
