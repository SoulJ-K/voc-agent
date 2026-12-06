import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Full local inquiry journey with deterministic model adapters and fresh synthetic sources. */
public final class ConsoleIntakeIntegrationTest {
    private static JsonObject obj(String... values) { return ResolutionWorkflow.json(values); }
    private static void check(boolean value,String message) { WorkflowTest.require(value,message); }
    private static JsonObject call(InquiryPortal portal,String method,String path,JsonObject body,int status) throws Exception {
        return ConsoleConnectedTest.request(portal,method,path,body,status);
    }
    private static JsonObject row(InquiryPortal portal,String id) throws Exception {
        for(var raw:call(portal,"GET","/api/view",null,200).getAsJsonArray("cases")) {
            var value=raw.getAsJsonObject();
            if(value.get("case_identity").getAsString().equals(id))return value;
        }
        throw new AssertionError("same inquiry missing");
    }
    public static void main(String[] args) throws Exception {
        manualSalesforceImport();
        selectedRefundGuidance();
        storeConsultation();
        requestOrderReference();
        paymentOrderReference();
        interpretedScopeContinuesAfterOrderReference();
        missingOrderReferenceDoesNotGetRequested();
        verifiedPaymentCaptures();
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        String original="상품 사양 무게는 한 짝 기준인가요?",submission=UUID.randomUUID().toString();
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed(),CustomerIntakeTest.synthetic());
            var product=InquiryPortal.forResolution(root,"product",tool,ResolutionPortalTest.fixed());
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed());
            var payment=InquiryPortal.forResolution(root,"payment",tool,ResolutionPortalTest.fixed());
            var shipping=InquiryPortal.forResolution(root,"shipping",tool,ResolutionPortalTest.fixed());
            var other=InquiryPortal.forResolution(root,"customer-other",tool,ResolutionPortalTest.fixed())) {
            var preview=call(customer,"POST","/api/resolution-intake-preview",obj("submission_id",submission,"body",original,"context_ref","product:trail-flex:fog-270"),200);
            check(preview.get("stage").getAsString().equals("EXTRA"),"product context avoids an unnecessary order question");
            check(Files.notExists(root.resolve("cases")),"preview does not submit");
            preview=call(customer,"POST","/api/resolution-intake-preview",obj("submission_id",submission,"body",original,"revision",preview.get("revision").getAsString(),"action","skip"),200);
            check(preview.get("ready").getAsBoolean(),"explicit review before submission");
            var confirm=obj("submission_id",submission,"revision",preview.get("revision").getAsString());
            var created=call(customer,"POST","/api/resolution-intake-confirm",confirm,200);
            String id=created.get("case_identity").getAsString();
            check(call(customer,"POST","/api/resolution-intake-confirm",confirm,200).get("case_identity").getAsString().equals(id),"duplicate confirmation stays one inquiry");
            JsonObject staff=null;
            for(int i=0;i<200;i++) {
                var saved=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
                if(!saved.get("status").getAsString().equals("INVESTIGATING")){staff=row(product,id);break;}
                Thread.sleep(25);
            }
            check(staff!=null && staff.get("status").getAsString().equals("PRODUCT_ANSWERED"),"intake reaches verified product investigation");
            check(staff.getAsJsonArray("product_answers").toString().contains("TF-270-W"),"answer references the source");
            check(row(customer,id).getAsJsonArray("public_replies").isEmpty(),"investigation does not publish a staff reply automatically");
            var queue=call(order,"GET","/api/console",null,200).getAsJsonArray("cases");
            check(queue.size()==1 && !queue.get(0).getAsJsonObject().has("description"),"other team sees only restricted queue metadata");
            var reply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","가상 공식 사양 TF-270-W에서 270 mm 한 짝, 깔창 포함 310 g으로 확인했습니다.");
            call(order,"POST","/api/resolution-public-reply",reply,403);
            call(product,"POST","/api/resolution-public-reply",reply,200);
            call(product,"POST","/api/resolution-public-reply",reply,200);
            var viewed=row(customer,id);
            check(viewed.getAsJsonArray("public_replies").size()==1,"same reply request stored once");
            check(viewed.getAsJsonArray("public_replies").get(0).getAsJsonObject().get("body").equals(reply.get("body")),"customer sees exact staff reply");
            check(!viewed.has("model_history") && !viewed.has("history"),"internal history not exposed");
            check(call(other,"GET","/api/view",null,200).getAsJsonArray("cases").isEmpty(),"other customer cannot read inquiry");
            var saved=VocInboxRunner.read(root.resolve("cases/"+id+".json"));
            check(saved.get("body").getAsString().equals(original) && saved.getAsJsonObject("intake_review").get("original").getAsString().equals(original),"original retained through full flow");
            check(saved.get("status").getAsString().equals("PRODUCT_ANSWERED"),"reply does not silently close inquiry");
            try(var reopened=InquiryPortal.forResolution(root,"customer-verified",tool,ResolutionPortalTest.fixed())) {
                check(row(reopened,id).getAsJsonArray("public_replies").size()==1,"reply survives portal reopen");
            }
            System.out.println("PASS product: verified specification and authorized reply");
            additionalJourney(customer,order,payment,other,
                "반품 신청 기간이 며칠인지 규정이 궁금합니다.","READY","7일","수령 후 7일 안에 반품을 신청할 수 있습니다.");
            additionalJourney(customer,payment,order,other,
                "바지만 반품했어요. 셔츠는 그냥 입고 있고요. 쿠폰 쓴 건 맞는데 반품 신청할 때는 4만 원 넘게 돌려준다고 봤거든요. 오늘 카드 내역엔 3만 원대만 들어왔어요. 배송비를 뺀 건지 쿠폰을 다시 뺀 건지, 어디서 얼마 빠진 건지 좀 알려주세요.",
                "READY","38,500원","반품비 3,500원이 차감되어 38,500원이 환불된 기록을 확인했습니다.");
            additionalJourney(customer,shipping,order,other,
                "송장이 며칠째 그대로입니다. 어제 카드 결제한 울 베스트 69,500원 건의 배송 위치를 알아봐 주세요.",
                "WAITING_EXTERNAL",null,"배송사에 위치 확인을 요청했습니다. 현재 위치와 도착 시각은 아직 확인 중입니다.");
        }
    }

    private static void manualSalesforceImport() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var original=obj("Id","500AAAAAAAAAAAAAAA","Subject","[FASHION-VOC-001] 가상 반품 규정",
            "CaseNumber","LOCAL-001","Description","반품 신청 기간이 며칠인지 규정이 궁금합니다.","Origin","Web");
        var reads=new java.util.concurrent.atomic.AtomicInteger();
        ResolutionWorkflow.CaseReader reader=selected->{
            reads.incrementAndGet();var rows=new JsonArray();
            if(selected==null||selected.equals(original.get("Id").getAsString()))rows.add(original.deepCopy());
            return rows;
        };
        try(var crm=InquiryPortal.forResolution(root,"crm-intake",tool,ResolutionPortalTest.fixed(),null,reader);
            var order=InquiryPortal.forResolution(root,"order",tool,ResolutionPortalTest.fixed(),null,reader)){
            check(reads.get()==0,"opening a console does not query Salesforce");
            check(call(crm,"GET","/api/console",null,200).get("crm_intake").getAsBoolean(),"manual import authority projected");
            check(!call(order,"GET","/api/console",null,200).get("crm_intake").getAsBoolean(),"other team has no import authority");
            call(order,"POST","/api/resolution-sf-list",new JsonObject(),403);
            check(reads.get()==0,"denied request does not invoke even the synthetic reader");
            check(call(crm,"POST","/api/resolution-sf-list",new JsonObject(),200).getAsJsonArray("records").size()==1,"explicit synthetic list");
            var request=obj("id",original.get("Id").getAsString());
            var first=call(crm,"POST","/api/resolution-sf-import",request,200);
            var repeat=call(crm,"POST","/api/resolution-sf-import",request,200);
            check(first.get("case_identity").equals(repeat.get("case_identity")),"same source inquiry is imported once");
            awaitStored(root.resolve("cases/"+first.get("case_identity").getAsString()+".json"),1);
            try(var files=Files.list(root.resolve("cases"))){check(files.filter(file->file.getFileName().toString().matches("[0-9a-f-]{36}\\.json")).count()==1,"one saved inquiry after duplicate import");}
            check(reads.get()==3,"one explicit list and two detail reads, all synthetic");
            call(crm,"POST","/api/resolution-sf-import",obj("id","500BBBBBBBBBBBBBBB"),403);
        }
        System.out.println("PASS manual synthetic Salesforce import: authority, explicit reads, one case, missing source rejection");
    }

    private static void selectedRefundGuidance() throws Exception {
        for(String mutation:List.of("none","invoice","payment","ownership","ambiguous")) {
            Path root=ResolutionPortalTest.fixture();
            var orders=VocInboxRunner.read(root.resolve("systems/orders.json"));
            var selected=orders.getAsJsonArray("records").get(0).getAsJsonObject().deepCopy();
            selected.addProperty("id","F-REFUND-22");selected.addProperty("item","바지");
            orders.getAsJsonArray("records").add(selected);WorkLifecycle.persist(root.resolve("systems/orders.json"),orders);
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
                var decision=obj("step",calls.getAndIncrement()==0?"READ_REFUND":"SEARCH_OWN_ORDER","argument","NONE");
                decision.add("evidence",new JsonArray());
                if(input.has("scope_segments")) {
                    var scope=new JsonArray();
                    for(var raw:input.getAsJsonArray("scope_segments")) {
                        var segment=raw.getAsJsonObject();scope.add(obj("segment",segment.get("segment").getAsString(),
                            "quote",segment.get("text").getAsString(),"need","REFUND_BREAKDOWN","role","REQUEST"));
                    }
                    decision.add("scope",scope);
                }
                return decision;
            });
            try(var flow=new ResolutionWorkflow(root,model)) {
                var customer=flow.actor("customer-verified");var payment=flow.actor("payment");
                var created=flow.submit(customer,obj("submission_id",UUID.randomUUID().toString(),
                    "body","반품한 주문의 환불 금액과 수수료 내역을 알려주세요."));
                String id=created.get("case_identity").getAsString();Path file=root.resolve("cases/"+id+".json");
                check(awaitStored(file,1).get("status").getAsString().equals("WAITING_CUSTOMER"),"refund asks for order");
                flow.answer(customer,obj("case_identity",id,"answer","F-REFUND-22"));
                check(awaitStored(file,2).get("status").getAsString().equals("READY"),"selected refund ready");
                var view=flow.list(payment).getAsJsonArray("cases").get(0).getAsJsonObject();
                var payload=obj("case_identity",id,"task_id",id,"basis",view.get("basis").getAsString());
                payload.add("pickup_at",JsonNull.INSTANCE);payload.add("draft_version",view.getAsJsonObject("draft_edit").get("version"));
                if(!mutation.equals("none")) {
                    String name=mutation.equals("payment")?"refund-payment":mutation.equals("ownership")?"orders":"returns";
                    Path source=root.resolve("systems/"+name+".json");var data=VocInboxRunner.read(source);var records=data.getAsJsonArray("records");
                    if(mutation.equals("invoice"))records.get(0).getAsJsonObject().addProperty("return_fee",4000);
                    if(mutation.equals("payment"))records.get(0).getAsJsonObject().addProperty("amount",38000);
                    if(mutation.equals("ownership"))records.get(records.size()-1).getAsJsonObject().addProperty("customer","customer-other");
                    if(mutation.equals("ambiguous"))records.add(records.get(0).deepCopy());
                    WorkLifecycle.persist(source,data);
                    boolean rejected=false;try{flow.finish(payment,payload);}catch(IllegalArgumentException expected){rejected=true;}
                    check(rejected && Files.notExists(root.resolve("systems/customer-inbox/"+id+".json")),"changed source blocks guidance: "+mutation);
                } else {
                    var finished=flow.finish(payment,payload);check(finished.get("status").getAsString().equals("GUIDANCE_SENT"),"same selected refund can finish");
                    var receipt=VocInboxRunner.read(root.resolve("systems/customer-inbox/"+id+".json"));
                    check(receipt.get("text").getAsString().contains("38,500원"),"received selected refund explanation");
                }
            }
        }
        System.out.println("PASS selected refund guidance: unchanged source accepted, invoice/payment/ownership/ambiguity changes blocked");
    }

    private static final String STORE_CASE="결제는 완료됐는데 점포 주문 목록에 보이지 않아요. 접수된 건지 확인 부탁드립니다.";
    private static final String STORE_REPORT="주문 확인이 안 됩니다.";

    static ResolutionAgent.Adapter storeConsultationModel() {
        var baseline=ResolutionPortalTest.fixed();
        return new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            if(!input.get("original").getAsString().equals(STORE_CASE))return baseline.model().decide(input);
            var observations=input.getAsJsonArray("observations");
            boolean resumed=input.has("staff_report");
            if(resumed)check(input.getAsJsonObject("staff_report").get("report").getAsString().equals(STORE_REPORT),
                "resumed investigation receives exact store report");
            String step="HANDOFF";
            if(observations.isEmpty())step="SEARCH_OWN_ORDER";
            else if(observations.size()==1&&!resumed)step="READ_PICKUP";
            var proposal=obj("step",step,"argument",step.equals("HANDOFF")?(resumed?"ORDER":"STORE_OPERATIONS"):"NONE");
            var evidence=new JsonArray();
            if(step.equals("HANDOFF")) {
                evidence.add(resumed?"O1":"O2");
                proposal.add("details",obj("quote","점포 주문 목록에 보이지 않아요","target","점포 주문 목록",
                    "check","점포 주문 목록의 표시 기록과 원본 주문 상태를 대조해 주세요.",
                    "reason","원본 주문과 점포 화면의 표시 상태를 구분해야 합니다.",
                    "missing_source","점포 화면 표시 기록","required_lookup","NONE"));
            }
            proposal.add("evidence",evidence);
            if(input.has("scope_segments")){
                var scope=new JsonArray();
                for(var raw:input.getAsJsonArray("scope_segments")){
                    var segment=raw.getAsJsonObject();
                    scope.add(obj("segment",segment.get("segment").getAsString(),"quote",segment.get("text").getAsString(),
                        "need","ORDER_VISIBILITY","role","CLAIM"));
                }
                proposal.add("scope",scope);
            }
            return proposal;
        });
    }

    private static JsonObject awaitStored(Path file,int phase) throws Exception {
        for(int i=0;i<250;i++){
            var stored=VocInboxRunner.read(file);
            if(stored.has("model_phase")&&stored.get("model_phase").getAsInt()==phase
                && !Set.of("RECEIVED","INVESTIGATING").contains(stored.get("status").getAsString()))return stored;
            Thread.sleep(20);
        }
        throw new AssertionError("investigation did not settle");
    }

    private static void storeConsultation() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var model=storeConsultationModel();
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model);
            var order=InquiryPortal.forResolution(root,"order",tool,model);
            var store=InquiryPortal.forResolution(root,"store-operations",tool,model);
            var wrong=InquiryPortal.forResolution(root,"shipping",tool,model)){
            var created=call(customer,"POST","/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),
                "body",STORE_CASE,"context_ref","order:F-ONE"),200);
            String id=created.get("case_identity").getAsString();
            var file=root.resolve("cases/"+id+".json");
            var first=awaitStored(file,1);
            check(first.get("status").getAsString().equals("WAITING_TEAM"),"store check requested: "+first.get("status"));
            check(first.get("owner").getAsString().equals("주문팀"),"operations keeps case ownership");
            var customerPending=row(customer,id);
            check(!customerPending.has("headline") && !customerPending.has("owner") &&
                customerPending.get("customer_progress").getAsString().equals("문의하신 내용을 확인하고 있습니다."),
                "customer waiting state uses public copy");
            var assigned=row(store,id);
            check(assigned.has("headline"),"staff still sees the internal progress");
            check(assigned.get("can_team_report").getAsBoolean()&&!assigned.get("can_public_reply").getAsBoolean(),
                "store consultation grants internal report only");
            check(!row(order,id).get("can_team_report").getAsBoolean(),"owning team cannot answer on behalf of store team");
            var report=obj("case_identity",id,"task_id",assigned.getAsJsonObject("staff_task").get("id").getAsString(),"report",STORE_REPORT);
            call(wrong,"POST","/api/resolution-team-report",report,403);
            call(customer,"POST","/api/resolution-team-report",report,403);
            call(store,"POST","/api/resolution-team-report",report,200);
            var after=awaitStored(file,2);
            check(after.get("owner").getAsString().equals("주문팀")&&after.get("body").getAsString().equals(STORE_CASE),
                "same case and original retained");
            var ops=row(order,id);
            check(ops.getAsJsonObject("staff_report").get("report").getAsString().equals(STORE_REPORT),"operations sees exact follow-up");
            check(after.getAsJsonArray("model_history").asList().stream().map(JsonElement::getAsJsonObject)
                .anyMatch(e->e.get("phase").getAsInt()==2 && e.get("type").getAsString().equals("TOOL_OBSERVATION")
                    && e.getAsJsonObject("data").get("tool").getAsString().equals("SEARCH_OWN_ORDER")),"fresh source observation after report");
            var buyer=row(customer,id);
            check(!buyer.has("staff_report")&&buyer.getAsJsonArray("public_replies").isEmpty()&&!buyer.has("guidance"),
                "store report remains internal");
            System.out.println("PASS store consultation: same case, retained ownership, internal report, fresh order lookup and no public reply");
        }
    }

    private static void requestOrderReference() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var model=ResolutionPortalTest.fixed();
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model);
            var order=InquiryPortal.forResolution(root,"order",tool,model);
            var payment=InquiryPortal.forResolution(root,"payment",tool,model);
            var other=InquiryPortal.forResolution(root,"customer-other",tool,model)){
            String original="주문 내역 확인 부탁드려요.";
            var submitted=call(customer,"POST","/api/resolution-submit",
                obj("submission_id",UUID.randomUUID().toString(),"body",original),200);
            String id=submitted.get("case_identity").getAsString();
            var file=root.resolve("cases/"+id+".json");
            awaitStored(file,1);
            var caseId=obj("case_identity",id);
            call(payment,"POST","/api/resolution-request-order-reference",caseId,403);
            call(customer,"POST","/api/resolution-request-order-reference",caseId,403);
            call(order,"POST","/api/resolution-public-reply",obj("case_identity",id,
                "id",UUID.randomUUID().toString(),"body","주문번호를 알려주세요."),200);
            call(order,"POST","/api/resolution-request-order-reference",caseId,200);
            call(order,"POST","/api/resolution-request-order-reference",caseId,200);
            var asking=row(customer,id);
            check(asking.get("status").getAsString().equals("WAITING_CUSTOMER")&&asking.get("question").getAsString().contains("주문번호"),
                "order request opens existing customer answer form");
            call(customer,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-OTHER"),403);
            call(other,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-OTHER"),403);
            call(customer,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-ONE"),200);
            var saved=awaitStored(file,2);
            check(saved.get("body").getAsString().equals(original)&&saved.getAsJsonObject("answer").get("value").getAsString().equals("F-ONE"),
                "customer answer saved in original inquiry and investigation resumed");
            check(row(customer,id).getAsJsonArray("public_replies").size()==1,"request preserves public reply without duplication");
            check(saved.get("model_phase").getAsInt()==2,"manual order request schedules the same inquiry again");
            System.out.println("PASS manual order reference: ownership, same case, public reply preserved");
        }
    }

    private record OrderIssueSample(String label,String body,String team,String lookup) {}

    private static void paymentOrderReference() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var model=ResolutionPortalTest.fixed();
        var samples=List.of(
            new OrderIssueSample("같은 금액 두 번","카드 앱에 같은 금액이 두 번 표시돼요. 실제로 두 번 결제된 건지 확인해 주세요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("환불 부정","환불은 필요 없고 이중 결제만 봐주세요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("명세서 두 건","카드 명세서에 똑같은 금액이 2건 잡혀 있어요. 결제가 겹친 건지 봐주세요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("승인 알림 두 건","카드 승인 알림이 두 건 왔는데 중복 결제인지 확인해 주세요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("의문형 아닌지","중복 결제 아닌지 확인해 주세요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("배송 부정","배송 문제가 아니라 카드에 같은 금액이 두 번 찍혔어요.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("이중 청구 표현","카드에 이중 청구된 것 같아요. 확인 부탁드립니다.","결제팀","READ_PAYMENT_RECONCILIATION"),
            new OrderIssueSample("결제 부정 후 실제 환불 요청","중복 결제는 아닙니다. 주문 금액을 환불해 주세요.","결제팀","READ_REFUND"),
            new OrderIssueSample("결제 부정 후 배송","중복 결제는 아니에요. 택배가 아직 안 왔어요.","배송팀","READ_SHIPMENT"),
            new OrderIssueSample("배송 뒤 결제 부정","배송이 안 왔어요. 두 번 결제된 건 아닙니다.","배송팀","READ_SHIPMENT"),
            new OrderIssueSample("정상 결제와 단추","결제는 한 번만 됐고 옷에 단추가 빠졌어요.","품질팀","SEARCH_OWN_ORDER"),
            new OrderIssueSample("결제와 배송 모두 요청","결제가 두 번 됐고 택배도 아직 안 왔어요. 둘 다 확인해 주세요.","주문팀","SEARCH_OWN_ORDER"),
            new OrderIssueSample("결제 확인과 환불 모두 요청","두 번 결제됐어요. 환불해 주세요.","주문팀","SEARCH_OWN_ORDER"));
        var failed=new ArrayList<String>();
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model);
            var order=InquiryPortal.forResolution(root,"order",tool,model)){
            for(var sample:samples){
                var submitted=call(customer,"POST","/api/resolution-submit",
                    obj("submission_id",UUID.randomUUID().toString(),"body",sample.body()),200);
                String id=submitted.get("case_identity").getAsString();
                var file=root.resolve("cases/"+id+".json");
                var initial=awaitStored(file,1);
                var initialSteps=initial.getAsJsonArray("model_history").asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(e->e.get("type").getAsString().equals("TOOL_OBSERVATION"))
                    .map(e->e.getAsJsonObject("data").get("tool").getAsString()).toList();
                boolean initialOk=initial.get("owner").getAsString().equals(sample.team()) &&
                    initial.get("status").getAsString().equals("WAITING_CUSTOMER") &&
                    initial.get("question_field").getAsString().equals("order_reference") &&
                    initialSteps.equals(List.of("SEARCH_OWN_ORDER"));
                if(sample.label().equals("환불 부정"))
                    call(customer,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-OTHER"),403);
                if(!initial.get("status").getAsString().equals("WAITING_CUSTOMER"))
                    call(order,"POST","/api/resolution-request-order-reference",obj("case_identity",id),200);
                call(customer,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-ONE"),200);
                var saved=awaitStored(file,2);
                var steps=saved.getAsJsonArray("model_history").asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(e->e.get("phase").getAsInt()==2 && e.get("type").getAsString().equals("TOOL_OBSERVATION"))
                    .map(e->e.getAsJsonObject("data").get("tool").getAsString()).toList();
                var expectedSteps=sample.lookup().equals("SEARCH_OWN_ORDER")?List.of(sample.lookup()):
                    List.of("SEARCH_OWN_ORDER",sample.lookup());
                boolean finalOk=saved.get("owner").getAsString().equals(sample.team()) &&
                    saved.has("order_id") && saved.get("order_id").getAsString().equals("F-ONE") &&
                    saved.get("status").getAsString().equals("WAITING_TEAM") && !saved.has("draft") &&
                    saved.get("body").getAsString().equals(sample.body()) && steps.equals(expectedSteps);
                String result=sample.label()+" · "+initial.get("owner").getAsString()+"/"+initial.get("status").getAsString()+
                    " → "+saved.get("owner").getAsString()+"/"+saved.get("status").getAsString()+" "+steps;
                System.out.println((initialOk&&finalOk?"PASS ":"FAIL ")+result);
                if(!initialOk||!finalOk)failed.add(sample.label());
            }
        }
        check(failed.isEmpty(),"접수·주문번호 추가 검증 실패: "+failed);
    }

    private static void interpretedScopeContinuesAfterOrderReference() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        String original="이미 낸 돈인데 거래가 추가로 청구됐는지 대조를 부탁드립니다.";
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var interpreter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            check(calls.incrementAndGet()==1,"the workflow should not reinterpret the submitted order reference");
            var proposed=obj("step","SEARCH_OWN_ORDER","argument","NONE");
            proposed.add("evidence",new JsonArray());
            var scope=new JsonArray();scope.add(obj("segment","S1","quote",original,
                "need","PAYMENT_RECONCILIATION","role","REQUEST"));
            proposed.add("scope",scope);
            return proposed;
        });
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,interpreter)){
            var submitted=call(customer,"POST","/api/resolution-submit",
                obj("submission_id",UUID.randomUUID().toString(),"body",original),200);
            String id=submitted.get("case_identity").getAsString();
            var file=root.resolve("cases/"+id+".json");
            var initial=awaitStored(file,1);
            check(initial.get("owner").getAsString().equals("결제팀") &&
                initial.get("status").getAsString().equals("WAITING_CUSTOMER"),"retained intent asks the customer directly");
            call(customer,"POST","/api/resolution-answer",obj("case_identity",id,"answer","F-ONE"),200);
            var resumed=awaitStored(file,2);
            check(resumed.get("owner").getAsString().equals("결제팀") &&
                resumed.get("order_id").getAsString().equals("F-ONE") && calls.get()==1 &&
                resumed.get("customer_scope").equals(initial.get("customer_scope")) &&
                resumed.get("model_history").getAsJsonArray().asList().stream().map(JsonElement::getAsJsonObject)
                    .anyMatch(e->e.get("data").toString().contains("READ_PAYMENT_RECONCILIATION")),
                "original interpreted scope leads to matching evidence after validated order");
            System.out.println("PASS interpreted customer scope survives order response without reinterpretation");
        }
    }

    private static void missingOrderReferenceDoesNotGetRequested() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        String original="결제 됐는데 왜 주문번호나 주문확인 알람 안와요? 결제는 두번이나 해놓고 이게뭐람\n"+
            "주문이 된거에요 아니에요? 됐다면 두번된거 처리해주시고 배송 언제 오는지 알려주세요";
        var interpreter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            var result=obj("step","SEARCH_OWN_ORDER","argument","NONE");result.add("evidence",new JsonArray());
            var scope=new JsonArray();var spans=ResolutionCompletion.spans(original);
            var needs=List.of("ORDER_RECORD","PAYMENT_RECONCILIATION","ORDER_RECORD","SHIPMENT_LOCATION");
            check(spans.size()==needs.size(),"fixture uses exact customer clauses");
            for(int i=0;i<spans.size();i++)scope.add(obj("segment","S"+(i+1),"quote",spans.get(i),"need",needs.get(i),"role","REQUEST"));
            result.add("scope",scope);return result;
        });
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,interpreter);
            var order=InquiryPortal.forResolution(root,"order",tool,interpreter)){
            var created=call(customer,"POST","/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),"body",original),200);
            String id=created.get("case_identity").getAsString();
            var saved=awaitStored(root.resolve("cases/"+id+".json"),1);
            check(saved.get("owner").getAsString().equals("주문팀") && saved.get("status").getAsString().equals("WAITING_TEAM") &&
                !saved.has("question_field") && !saved.has("order_id"),"no order reference demand or guessed order");
            var buyer=row(customer,id);check(!buyer.has("question") && buyer.getAsJsonArray("public_replies").isEmpty(),
                "customer does not see a request for the unavailable order number");
            var actual=saved.getAsJsonArray("model_history").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(e->e.get("type").getAsString().equals("TOOL_OBSERVATION"))
                .map(e->e.getAsJsonObject("data").get("tool").getAsString()).toList();
            check(actual.equals(List.of("SEARCH_OWN_ORDER","SEARCH_OWN_CHECKOUT")),"check owned records before staff handoff");
            check(saved.getAsJsonArray("customer_scope").asList().stream().map(JsonElement::getAsJsonObject)
                .map(e->e.get("need").getAsString()).toList()
                .containsAll(List.of("PAYMENT_RECONCILIATION","SHIPMENT_LOCATION")),"original mixed requests retained");
            call(order,"POST","/api/resolution-request-order-reference",obj("case_identity",id),403);
            System.out.println("PASS reported missing order number -> scoped evidence and handoff without asking again");
        }
    }

    private static void verifiedPaymentCaptures() throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var orders=root.resolve("systems/orders.json");
        var ledger=VocInboxRunner.read(orders);
        for(var item:ledger.getAsJsonArray("records")){
            var row=item.getAsJsonObject();
            if(row.get("id").getAsString().equals("F-ONE"))row.addProperty("currency","KRW");
        }
        Files.writeString(orders,ledger.toString());
        var captures=new JsonArray();
        for(var id:List.of("CAPTURE-A","CAPTURE-B")){
            var capture=obj("capture_id",id,"order_id","F-ONE","customer","customer-verified","currency","KRW","status","CAPTURED");
            capture.addProperty("amount",79000);captures.add(capture);
        }
        var paymentLedger=new JsonObject();paymentLedger.add("records",captures);
        Files.writeString(root.resolve("systems/order-payments.json"),paymentLedger.toString());
        String account="staff-payment-test", other="staff-payment-unapproved", text="이중 결제인지 확인해 주세요.";
        var roster=new JsonObject();roster.addProperty("synthetic",true);
        var staff=new JsonArray();
        for (String key : List.of(account,other)) {
            var member=obj("account",key,"team","결제팀","display_name","가상 결제 담당");
            var permissions=new JsonArray();if (key.equals(account)) permissions.add("PAYMENT_REVIEW");
            member.add("permissions",permissions);staff.add(member);
        }
        roster.add("staff",staff);WorkLifecycle.persist(root.resolve("collaboration-staff.json"),roster);
        var fixed=ResolutionPortalTest.fixed();
        var pins=Map.of(account,UUID.randomUUID().toString(),other,UUID.randomUUID().toString());
        System.setProperty("voc.console.staff-collaboration","true");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed,CustomerIntakeTest.synthetic());
            var login=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
                key->InquiryPortal.forResolution(root,key,tool,fixed),0,true);
            var workflow=new ResolutionWorkflow(root,fixed)){
            String submission=UUID.randomUUID().toString();
            var preview=call(customer,"POST","/api/resolution-intake-preview",
                obj("submission_id",submission,"body",text,"context_ref","order:F-ONE"),200);
            if (!preview.get("ready").getAsBoolean())
                preview=call(customer,"POST","/api/resolution-intake-preview",
                    obj("submission_id",submission,"body",text,"revision",preview.get("revision").getAsString(),"action","skip"),200);
            var submitted=call(customer,"POST","/api/resolution-intake-confirm",
                obj("submission_id",submission,"revision",preview.get("revision").getAsString()),200);
            String id=submitted.get("case_identity").getAsString();
            var saved=awaitStored(root.resolve("cases/"+id+".json"),1);
            check(saved.get("owner").getAsString().equals("결제팀") &&
                saved.get("status").getAsString().equals("WAITING_APPROVAL") &&
                saved.getAsJsonObject("staff_task").get("kind").getAsString().equals("PAYMENT_APPROVAL") &&
                !saved.has("draft") && !saved.has("operation"),"two verified captures require a person; no refund or answer is initiated");
            String recipient="U000000001", channel="D000000001";
            var policy=obj("case_identity",id,"staff_account",other,"slack_user",recipient,
                "expires_at",java.time.Instant.now().plusSeconds(60).toString());
            var policyPath=root.resolve(StaffNotifications.POLICY);
            WorkLifecycle.persist(policyPath,policy);
            var messages=new ArrayList<String>();
            var transport=(StaffNotifications.Transport)(user,message,allowed)->{
                check(recipient.equals(user) && allowed.active(),"scoped Slack recipient");
                messages.add(message);
                return new StaffNotifications.Delivery(channel,"1780000000.000100");
            };
            workflow.notifyStaff(StaffNotifications.Grant.load(root),login.origin(),transport);
            check(messages.isEmpty(),"a staff member without payment permission is not notified");
            policy.addProperty("staff_account",account);WorkLifecycle.persist(policyPath,policy);
            var grant=StaffNotifications.Grant.load(root);
            workflow.notifyStaff(grant,login.origin(),transport);
            workflow.notifyStaff(grant,login.origin(),transport);
            check(messages.size()==1,"send one scoped Slack notification for a storefront inquiry");
            String link=messages.getFirst().substring(StaffNotifications.MESSAGE.length());
            var url=java.net.URI.create(link);
            check(link.equals(login.origin()+StaffNotifications.CASE_PATH+id),"generated Slack link targets same inquiry");
            check(StaffSessionTest.request(login.origin(),url.getPath(),null,null,null).statusCode()==200,"Slack link presents sign-in");
            check(StaffSessionTest.request(login.origin(),url.getPath(),null,
                obj("account",other,"password",pins.get(other)).toString(),null).statusCode()==403,
                "forwarded payment link rejects a staff member without payment permission");
            var staffBrowser=ConsoleConnectedTest.StaffBrowser.signIn(login,account,pins.get(account),url.getPath(),"/#case/"+id);
            var internal=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","결제 원본 내부 검토 기록",
                "target_team","","target_account","");
            staffBrowser.send("/api/resolution-comment",internal,200);
            var reply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","결제 기록을 확인했습니다. 추가로 확인 후 안내드리겠습니다.");
            staffBrowser.send("/api/resolution-public-reply",reply,200);
            var customerRow=row(customer,id);
            check(text.equals(customerRow.get("description").getAsString()) &&
                customerRow.getAsJsonArray("public_replies").size()==1 &&
                reply.get("body").equals(customerRow.getAsJsonArray("public_replies").get(0).getAsJsonObject().get("body")) &&
                !customerRow.toString().contains("결제 원본 내부 검토 기록"),"the same customer's inquiry exposes only the published reply");
            System.out.println("PASS storefront intake -> payment evidence -> scoped Slack link -> staff sign-in -> customer-visible reply");
        } finally {System.clearProperty("voc.console.staff-collaboration");}
    }

    private static void additionalJourney(InquiryPortal customer, InquiryPortal staff, InquiryPortal wrongTeam,
                                          InquiryPortal otherCustomer, String body, String status,
                                          String draftEvidence, String replyBody) throws Exception {
        String submission=UUID.randomUUID().toString();
        var review=call(customer,"POST","/api/resolution-intake-preview",obj("submission_id",submission,"body",body),200);
        review=call(customer,"POST","/api/resolution-intake-preview",
            obj("submission_id",submission,"body",body,"action","skip","revision",review.get("revision").getAsString()),200);
        check(review.get("ready").getAsBoolean(),"customer review ready");
        var confirm=obj("submission_id",submission,"revision",review.get("revision").getAsString());
        String id=call(customer,"POST","/api/resolution-intake-confirm",confirm,200).get("case_identity").getAsString();
        JsonObject detail=null;
        for(int i=0;i<250;i++) {
            for(var raw:call(staff,"GET","/api/console",null,200).getAsJsonArray("cases")) {
                var candidate=raw.getAsJsonObject();
                if(candidate.get("case_identity").getAsString().equals(id) &&
                    candidate.get("status").getAsString().equals(status)) detail=candidate;
            }
            if(detail!=null)break;
            Thread.sleep(20);
        }
        check(detail!=null && detail.get("description").getAsString().equals(body),"owning staff receives same original and processing state");
        if(draftEvidence!=null)check(detail.get("draft").getAsString().contains(draftEvidence),"source-based staff draft");
        var before=row(customer,id);
        check(before.getAsJsonArray("public_replies").isEmpty()&&!before.has("draft"),"staff draft stays private");
        var reply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body",replyBody);
        call(wrongTeam,"POST","/api/resolution-public-reply",reply,403);
        call(staff,"POST","/api/resolution-public-reply",reply,200);
        call(staff,"POST","/api/resolution-public-reply",reply,200);
        var after=row(customer,id);
        var replies=after.getAsJsonArray("public_replies");
        check(after.get("status").getAsString().equals(status)&&after.get("description").getAsString().equals(body),
            "publication does not change inquiry or processing state");
        check(replies.size()==1&&replies.get(0).getAsJsonObject().get("body").getAsString().equals(replyBody),"same inquiry shows one exact reply");
        check(call(otherCustomer,"GET","/api/view",null,200).getAsJsonArray("cases").isEmpty(),"other customer sees no replies or inquiries");
        System.out.println("PASS customer -> operations -> staff reply -> same customer: "+staff.origin()+" / "+status+" / "+replyBody);
    }
}
