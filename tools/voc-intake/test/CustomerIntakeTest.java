import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Synthetic HTTP acceptance checks; the unavailable adapter never invokes a model. */
public final class CustomerIntakeTest {
    static JsonObject obj(String... fields) { return ResolutionWorkflow.json(fields); }
    static void check(boolean ok,String message) { WorkflowTest.require(ok,message); }
    static JsonObject post(InquiryPortal portal,String route,JsonObject body,int expected) throws Exception {
        var response=InquiryPortalTest.request(portal.origin(),"POST","/api/resolution-"+route,body,portal.token,portal.origin());
        check(response.statusCode()==expected,route+" expected "+expected+" got "+response.statusCode());
        return VocIntake.parseObject(response.body());
    }
    static final java.util.concurrent.atomic.AtomicInteger intakeCalls=new java.util.concurrent.atomic.AtomicInteger();
    static JsonObject decision(String kind,String question,String original) {
        var out=obj("kind",kind,"question",question);
        var lines=new JsonArray();var line=obj("text","문의하신 내용을 담당자가 확인해 달라고 요청하셨습니다.");
        var quotes=new JsonArray();quotes.add(original);line.add("quotes",quotes);if(kind.equals("READY"))lines.add(line);out.add("summary",lines);
        if(kind.equals("READY")){var checks=new JsonArray();checks.add(obj("issue_quote",original,"desired_quote",original,"question",""));out.add("request_check",checks);}
        return out;
    }
    static ResolutionAgent.Adapter synthetic() {
        return new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            intakeCalls.incrementAndGet();
            String body=VocIntake.string(input,"original"),answer=input.get("answers").getAsString();
            boolean force=input.get("force_review").getAsBoolean();
            if(!force && body.contains("플리스") && !input.getAsJsonObject("context").has("order_id"))
                return decision("ORDER","어느 주문에 대한 문의인가요?",body);
            if(!force && body.equals("앱이 이상해요") && answer.isEmpty())return decision("ASK","어느 화면에서 불편을 겪으셨나요?",body);
            return decision("READY","",body);
        });
    }
    static JsonObject advance(InquiryPortal portal,String id,String original,JsonObject prior,String action,String answer,String ref) throws Exception {
        var request=obj("submission_id",id,"body",original,"action",action,"revision",prior.get("revision").getAsString());
        if(!answer.isEmpty())request.addProperty("answer",answer);
        if(!ref.isEmpty())request.addProperty("context_ref",ref);
        return post(portal,"intake-preview",request,200);
    }
    static JsonObject confirm(InquiryPortal portal,String id,JsonObject review) throws Exception {
        return post(portal,"intake-confirm",obj("submission_id",id,"revision",review.get("revision").getAsString()),200);
    }
    static void requestChecks() throws Exception {
        Path root=ResolutionPortalTest.fixture();var sources=new ResolutionSources(root.resolve("systems"));
        var actor=new ResolutionWorkflow.Actor("customer-ambiguous","고객","가상 고객","customer-ambiguous",null);
        String original="재킷은 교환해 주세요. 가방은 지퍼가 걸리고 신발은 아직 못 받았어요.";
        var adapter=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            String answer=input.get("answers").getAsString();
            var result=decision("READY","",original); // Deliberately premature: the server must not trust READY alone.
            var requests=new JsonArray();
            requests.add(obj("issue_quote","재킷은 교환해 주세요","desired_quote","교환해 주세요","question",""));
            requests.add(obj("issue_quote","가방은 지퍼가 걸리고","desired_quote",answer.contains("가방도 교환")?"가방도 교환하고 싶어요":"","question","지퍼가 걸리는 가방은 어떤 처리를 원하시나요?"));
            requests.add(obj("issue_quote","신발은 아직 못 받았어요","desired_quote",answer.contains("배송 위치")?"신발은 배송 위치만 확인해 주세요":"","question","받지 못한 신발은 어떻게 도와드리면 될까요?"));
            result.add("request_check",requests);return result;
        });
        var intake=new CustomerIntake(sources,new ResolutionProduct(sources),adapter);String id=UUID.randomUUID().toString();
        var r=intake.preview(actor,obj("submission_id",id,"body",original));
        check(r.get("stage").getAsString().equals("QUESTION")&&r.get("question").getAsString().contains("가방"),"READY라도 빠진 고객 요청을 먼저 질문");
        check(!r.get("question").getAsString().contains("재킷"),"이미 말한 교환 요청은 재질문하지 않음");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","1","action","answer","answer","가방도 교환하고 싶어요"));
        check(r.get("stage").getAsString().equals("QUESTION")&&r.get("question").getAsString().contains("신발"),"빠진 요청은 한 번에 하나씩");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","2","action","answer","answer","신발은 배송 위치만 확인해 주세요"));
        check(r.get("stage").getAsString().equals("EXTRA"),"요청이 모인 뒤 선택적 추가 설명");
        check(r.getAsJsonArray("request_check").size()==3,"문제별 요청 근거 보존");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","3","action","skip"));
        check(r.get("ready").getAsBoolean(),"고객 요청을 모은 뒤 최종 요약");
        String skip=UUID.randomUUID().toString();intake.preview(actor,obj("submission_id",skip,"body",original));
        r=intake.preview(actor,obj("submission_id",skip,"body",original,"revision","1","action","skip"));
        check(!r.get("stage").getAsString().equals("QUESTION")&&r.getAsJsonArray("unconfirmed").toString().contains("원하는 처리 미확인"),"모름/건너뛰기는 요청을 지어내지 않고 미확인 보존");
        System.out.println("PASS intake request coverage: known request reuse, missing requests one by one, review gate, unknown preservation");
    }
    static void relationshipChecks() throws Exception {
        Path root=ResolutionPortalTest.fixture();
        Path orders=root.resolve("systems/orders.json");
        JsonObject data=VocInboxRunner.read(orders);JsonArray rows=data.getAsJsonArray("records");
        JsonObject sample=rows.get(0).getAsJsonObject();
        for(int i=0;i<98;i++) {
            JsonObject row=sample.deepCopy();row.addProperty("id","F-UNRELATED-"+i);row.addProperty("customer","customer-ambiguous");row.addProperty("item","별개 상품 "+i);rows.add(row);
        }
        Files.writeString(orders,data.toString());
        var sources=new ResolutionSources(root.resolve("systems"));var products=new ResolutionProduct(sources);
        var actor=new ResolutionWorkflow.Actor("customer-ambiguous","고객","가상 고객","customer-ambiguous",null);
        String original="플리스 재킷을 사이즈별로 두 개 샀어요. 하나는 소매가 뜯어졌고 다른 하나는 못 받았어요.";
        var relationModel=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            check(input.getAsJsonArray("order_history").size()==2,"100개 주문에서 관련 상품 두 건으로 축소");
            check(!input.toString().contains("F-OTHER")&&!input.toString().contains("F-UNRELATED"),"모델 입력도 본인 관련 주문만");
            if(!input.getAsJsonArray("confirmed_relationships").isEmpty())return decision("READY","",original);
            if(!input.getAsJsonArray("rejected_relationships").isEmpty())return decision("ASK","받지 못한 주문의 구매일만 확인해 주세요.",original);
            if(input.getAsJsonArray("dialogue").isEmpty())return decision("ORDER","소매가 뜯어진 주문을 골라 주세요.",original);
            check(input.get("dialogue").toString().contains("소매가 뜯어진")&&input.get("dialogue").toString().contains("F-AMB-L"),"어떤 질문에 어떤 주문을 골랐는지 전달");
            var result=decision("RELATION","두 주문의 연결이 맞나요?",original);JsonArray links=new JsonArray();
            links.add(obj("ref","order:F-AMB-L","quote","소매가 뜯어졌고","basis","EXPLICIT"));
            links.add(obj("ref","order:F-AMB-S","quote","다른 하나는 못 받았어요","basis","REMAINDER"));
            result.add("relationships",links);return result;
        });
        var intake=new CustomerIntake(sources,products,relationModel);String id=UUID.randomUUID().toString();
        var r=intake.preview(actor,obj("submission_id",id,"body",original));
        var select=obj("submission_id",id,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L");
        r=intake.preview(actor,select);
        check(r.get("stage").getAsString().equals("RELATION")&&r.getAsJsonArray("confirmed_relationships").isEmpty(),"나머지 S 추론은 고객 확인 전 미확정");
        check(r.equals(intake.preview(actor,select)),"추론 요청 재전송 동일 결과");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","2","action","accept_relation"));
        check(r.get("stage").getAsString().equals("EXTRA")&&r.getAsJsonArray("confirmed_relationships").size()==2,"맞아요 한 번으로 두 관계 확인");
        check(r.get("customer_answer").getAsString().isEmpty(),"사이즈 다시 쓰기 불필요");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","3","action","skip"));
        check(r.get("confirmed").toString().contains("F-AMB-L")&&r.get("confirmed").toString().contains("F-AMB-S"),"접수 직전 두 주문번호 표시");
        var noBusinessAi=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new IllegalStateException("synthetic unavailable");});
        try(var workflow=new ResolutionWorkflow(root,noBusinessAi)) {
            var customer=workflow.actor("customer-ambiguous");var confirmation=obj("submission_id",id,"revision",r.get("revision").getAsString());
            var saved=intake.confirm(workflow,customer,confirmation);
            check(saved.get("case_identity").equals(intake.confirm(workflow,customer,confirmation).get("case_identity")),"관계 확인 후 중복 접수 한 건");
            var row=VocInboxRunner.read(root.resolve("cases").resolve(saved.get("case_identity").getAsString()+".json"));
            check(row.getAsJsonObject("intake_review").getAsJsonArray("confirmed_relationships").size()==2,"두 주문 관계를 같은 문의에 보존");
            check(row.get("body").getAsString().equals(original),"관계 추론으로 원문을 다시 쓰지 않음");
            var investigation=ResolutionAgent.input(row,new JsonArray(),1);
            check(investigation.has("customer_intake_claims"),"고객이 확인한 관계를 업무 조사에 전달");
            check(investigation.getAsJsonObject("customer_intake_claims").getAsJsonArray("relationships").size()==2,"선택한 한 주문으로 전체 문의 축소 금지");
            var staffView=workflow.list(workflow.actor("order")).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(staffView.has("intake_claims") && staffView.getAsJsonObject("intake_claims").getAsJsonArray("relationships").size()==2,"담당자에게 고객 관계 설명 전달");
            check(!investigation.getAsJsonObject("customer_intake_claims").has("continuation"),"접수 내부 분석 미전달");
            Thread.sleep(100);
        }
        String rejected=UUID.randomUUID().toString();
        intake.preview(actor,obj("submission_id",rejected,"body",original));
        intake.preview(actor,obj("submission_id",rejected,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L"));
        r=intake.preview(actor,obj("submission_id",rejected,"body",original,"revision","2","action","reject_relation"));
        check(r.get("stage").getAsString().equals("QUESTION")&&r.getAsJsonArray("confirmed_relationships").isEmpty(),"아니에요 뒤 정정 입력, 추론 미확정");
        r=intake.preview(actor,obj("submission_id",rejected,"body",original,"revision","3","action","answer","answer","못 받은 건 다른 날짜 주문이에요"));
        check(r.get("question").getAsString().contains("구매일"),"정정된 답변으로 필요한 구분 정보만 질문");
        // Duplicate same-product order prevents remainder elimination, even if the model proposes one.
        JsonObject extra=sample.deepCopy();extra.addProperty("id","F-AMB-S-SECOND");extra.addProperty("customer","customer-ambiguous");extra.addProperty("item","플리스 재킷");extra.addProperty("size","S");rows.add(extra);Files.writeString(orders,data.toString());
        var ambiguous=new CustomerIntake(sources,products,new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            var out=decision("RELATION","맞나요?",original);JsonArray links=new JsonArray();links.add(obj("ref","order:F-AMB-L","quote","소매가 뜯어졌고","basis","EXPLICIT"));links.add(obj("ref","order:F-AMB-S","quote","다른 하나는 못 받았어요","basis","REMAINDER"));out.add("relationships",links);return out;
        }));
        r=ambiguous.preview(actor,obj("submission_id",UUID.randomUUID().toString(),"body",original));
        check(r.get("stage").getAsString().equals("QUESTION")&&r.getAsJsonArray("candidates").size()==2,"남은 S 두 건이면 임의 확정 없이 구분 후보");
        var foreign=new CustomerIntake(sources,products,new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            var out=decision("RELATION","맞나요?",original);JsonArray links=new JsonArray();links.add(obj("ref","order:F-OTHER","quote","못 받았어요","basis","EXPLICIT"));out.add("relationships",links);return out;
        }));
        r=foreign.preview(actor,obj("submission_id",UUID.randomUUID().toString(),"body",original));
        check(r.get("fallback").getAsBoolean()&&!r.toString().contains("F-OTHER"),"모델이 제시해도 타 고객 관계 미노출");
        System.out.println("PASS intake relationships: 100-order scope, selection dialogue, confirmation, correction, ambiguity, privacy");
    }
    static void continuationChecks() throws Exception {
        Path root=ResolutionPortalTest.fixture();var sources=new ResolutionSources(root.resolve("systems"));
        var actor=new ResolutionWorkflow.Actor("customer-ambiguous","고객","가상 고객","customer-ambiguous",null);
        String original="플리스 재킷 하나는 찢어졌고 다른 하나는 못 받았어요";
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            calls.incrementAndGet();
            var order=decision("ORDER","찢어진 상품의 주문을 골라 주세요",original);
            var refs=new JsonArray();refs.add("order:F-AMB-L");refs.add("order:F-AMB-S");order.add("candidate_refs",refs);
            var branches=new JsonObject();
            for(String ref:List.of("order:F-AMB-L","order:F-AMB-S")) {
                var relation=decision("RELATION","연결이 맞나요?",original);var links=new JsonArray();
                links.add(obj("ref",ref,"quote","하나는 찢어졌고","basis","EXPLICIT"));
                links.add(obj("ref",ref.endsWith("L")?"order:F-AMB-S":"order:F-AMB-L","quote","다른 하나는 못 받았어요","basis","REMAINDER"));relation.add("relationships",links);
                relation.add("after_confirm",decision("ASK","찢어진 상품은 어떤 처리를 원하세요?",original));
                branches.add(ref,relation);
            }
            order.add("after_selection",branches);return order;
        });
        var intake=new CustomerIntake(sources,new ResolutionProduct(sources),model);String id=UUID.randomUUID().toString();
        var r=intake.preview(actor,obj("submission_id",id,"body",original));
        check(!r.toString().contains("after_selection"),"미선택 분석은 고객에게 노출하지 않음");
        r=intake.preview(actor,obj("submission_id",id,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L"));
        check(calls.get()==1 && r.get("stage").getAsString().equals("RELATION"),"주문 버튼은 AI 재호출 없이 검증된 다음 단계");
        var confirm=obj("submission_id",id,"body",original,"revision","2","action","accept_relation");
        r=intake.preview(actor,confirm);
        check(calls.get()==1 && r.get("question").getAsString().contains("어떤 처리"),"관계 확인은 즉시 빠진 요청 질문으로 이동");
        check(r.equals(intake.preview(actor,confirm)) && calls.get()==1,"중복 확인은 같은 응답");
        intake.preview(actor,obj("submission_id",id,"body",original,"revision","3","action","answer","answer","교환해 주세요"));
        check(calls.get()==2,"새 자연어는 캐시로 생략하지 않고 재분석");
        String edited=UUID.randomUUID().toString();intake.preview(actor,obj("submission_id",edited,"body",original));
        int before=calls.get();intake.preview(actor,obj("submission_id",edited,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L","answer","다른 날짜에 산 주문이에요"));
        check(calls.get()==before+1,"추가 정보가 있으면 선택 분기 재사용 안 함");
        String changed=UUID.randomUUID().toString();intake.preview(actor,obj("submission_id",changed,"body",original));
        Path orders=root.resolve("systems/orders.json");var data=VocInboxRunner.read(orders);
        for(JsonElement entry:data.getAsJsonArray("records"))if(VocIntake.string(entry.getAsJsonObject(),"id").equals("F-AMB-S"))entry.getAsJsonObject().addProperty("paid_at","2026-01-01");
        Files.writeString(orders,data.toString());before=calls.get();
        intake.preview(actor,obj("submission_id",changed,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L"));
        check(calls.get()==before+1,"주문 이력 변경 시 이전 조건부 분석 폐기");
        var malicious=new CustomerIntake(sources,new ResolutionProduct(sources),new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{
            var order=decision("ORDER","주문을 선택하세요",original);var refs=new JsonArray();refs.add("order:F-AMB-L");order.add("candidate_refs",refs);
            var bad=decision("RELATION","맞나요?",original);var links=new JsonArray();links.add(obj("ref","order:F-OTHER","quote","못 받았어요","basis","EXPLICIT"));bad.add("relationships",links);
            var branches=new JsonObject();branches.add("order:F-AMB-L",bad);order.add("after_selection",branches);return order;
        }));
        String badId=UUID.randomUUID().toString();malicious.preview(actor,obj("submission_id",badId,"body",original));
        r=malicious.preview(actor,obj("submission_id",badId,"body",original,"revision","1","action","answer","context_ref","order:F-AMB-L"));
        check(r.get("fallback").getAsBoolean()&&!r.toString().contains("F-OTHER"),"준비된 분기도 소유권 재검증 및 원문 대체 접수");
        System.out.println("PASS intake immediate continuation: choice, confirmation, missing request, duplicate, changed text");
    }
    private static void noOrderSelectionWhenCreationUnknown() throws Exception {
        Path root=ResolutionPortalTest.fixture();var sources=new ResolutionSources(root.resolve("systems"));
        var actor=new ResolutionWorkflow.Actor("customer-verified","고객","가상 고객","customer-verified",null);
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->
            decision("ORDER","기존 주문 중 하나를 선택해 주세요",input.get("original").getAsString()));
        var intake=new CustomerIntake(sources,new ResolutionProduct(sources),model);
        String original="주문번호가 안 왔고 카드에 같은 거래가 잡혔어요. 배송도 확인해 주세요.";
        String key=UUID.randomUUID().toString();
        var first=intake.preview(actor,obj("submission_id",key,"body",original));
        check(first.get("stage").getAsString().equals("QUESTION") && first.getAsJsonArray("candidates").isEmpty() &&
            first.get("question").getAsString().contains("결제 시각"),"unavailable order prompts for an observable time");
        var followup=intake.preview(actor,obj("submission_id",key,"body",original,"revision","1","action","answer",
            "answer","오늘 오후 3시 10분이요."));
        check(followup.get("ready").getAsBoolean() && followup.get("fallback").getAsBoolean() && followup.getAsJsonArray("candidates").isEmpty(),
            "unconfirmed order selection falls back to explicit original-text review, never blank AI success");
        var amount=intake.preview(actor,obj("submission_id",UUID.randomUUID().toString(),
            "body","결제는 오후 4시에 했는데 주문이 됐는지 모르겠어요. 배송도 확인해 주세요."));
        check(amount.get("question").getAsString().contains("금액") && amount.getAsJsonArray("candidates").isEmpty(),
            "a time already in the original selects a different observable clue");
        System.out.println("PASS intake substitutes payment time/amount for unconfirmed order selection");
    }

    public static void main(String[] args) throws Exception {
        CustomerIntakeOrderReferenceTest.run();
        noOrderSelectionWhenCreationUnknown();
        Path root=ResolutionPortalTest.fixture();
        var calls=new java.util.concurrent.atomic.AtomicInteger();
        var unavailable=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{calls.incrementAndGet();throw new IllegalStateException("synthetic AI unavailable");});
        boolean live=args.length==1 && args[0].startsWith("live");
        var intake=live?ResolutionAgent.live(root.resolve("customer-intake-ai"),CustomerIntake.PROMPT):synthetic();
        try(var a=InquiryPortal.forResolution(root,"customer-verified",WorkflowTest.ROOT.resolve("tools/voc-intake"),unavailable,intake);
            var many=InquiryPortal.forResolution(root,"customer-ambiguous",WorkflowTest.ROOT.resolve("tools/voc-intake"),unavailable,intake);
            var staff=InquiryPortal.forResolution(root,"order",WorkflowTest.ROOT.resolve("tools/voc-intake"),unavailable);
            var guest=InquiryPortal.forResolution(root,"guest",WorkflowTest.ROOT.resolve("tools/voc-intake"),unavailable,intake);
            var b=InquiryPortal.forResolution(root,"customer-other",WorkflowTest.ROOT.resolve("tools/voc-intake"),unavailable,unavailable)) {
            if(args.length==1 && args[0].endsWith("preview")) {
                System.out.println(obj("customer",a.origin(),"ambiguous",many.origin(),"other",b.origin(),"staff",staff.origin(),"guest",guest.origin(),"root",root.toString(),"mode",live?"LIVE_INTAKE_ONLY":"SYNTHETIC_INTAKE"));
                new java.util.concurrent.CountDownLatch(1).await();return;
            }
            for(var portal:List.of(a,guest)) {
                String shell=InquiryPortalTest.request(portal.origin(),"GET","/",null,null,null).body().split("<script",2)[0];
                check(shell.contains("<title>OVREET · 고객센터</title>"),"고객 최초 HTML 제목");
                for(String label:List.of("VOC 운영실","대시보드","내 작업함","운영지원"))check(!shell.contains(label),"직원 메뉴 미노출");
            }
            var staffPage=InquiryPortalTest.request(staff.origin(),"GET","/",null,null,null).body().split("<script",2)[0];
            check(staffPage.contains("전체 문의")&&staffPage.contains("VOC 운영실"),"직원 외곽 보존");
            String id=UUID.randomUUID().toString(),original="F-ONE 주문이 안 보여요";
            var p=post(a,"intake-preview",obj("submission_id",id,"body",original),200);
            check(p.get("stage").getAsString().equals("EXTRA"),"정보 충분하면 필수 질문 없이 선택적 설명");
            check(Files.notExists(root.resolve("cases")),"확인 전 저장 없음");
            post(a,"intake-confirm",obj("submission_id",id,"revision","1"),403);
            int beforeSkip=intakeCalls.get();
            p=advance(a,id,original,p,"skip","","");
            check(intakeCalls.get()==beforeSkip,"추가 입력 없으면 AI 재호출 없음");
            check(p.get("ready").getAsBoolean()&&!p.get("summary").getAsString().isBlank(),"자연어 최종 요약");
            var result=confirm(a,id,p);var retry=confirm(a,id,p);
            check(result.get("case_identity").equals(retry.get("case_identity")),"중복 등록 한 건");
            try(var files=Files.list(root.resolve("cases"))) {check(files.filter(f->f.getFileName().toString().matches("[0-9a-f-]{36}\\.json")).count()==1,"접수 한 건");}
            post(b,"intake-confirm",obj("submission_id",id,"revision",p.get("revision").getAsString()),403);
            String multi=UUID.randomUUID().toString(),body="플리스 재킷 주문이 안 보여요";
            var q=post(many,"intake-preview",obj("submission_id",multi,"body",body),200);
            check(q.get("stage").getAsString().equals("QUESTION")&&q.getAsJsonArray("candidates").size()==2,"선택 질문 단독");
            check(!q.toString().contains("F-OTHER"),"타 고객 후보 미노출");
            post(many,"intake-preview",obj("submission_id",multi,"body",body,"action","answer","revision","1","context_ref","order:F-OTHER"),403);
            var selection=obj("submission_id",multi,"body",body,"action","answer","revision","1","context_ref","order:F-AMB-L");
            q=post(many,"intake-preview",selection,200);
            check(q.equals(post(many,"intake-preview",selection,200)),"재전송은 같은 단계");
            check(q.get("stage").getAsString().equals("EXTRA"),"선택 후 추가 설명 별도 단계");
            q=advance(many,multi,body,q,"extra","결제 완료 문자도 받았어요","");
            check(q.get("ready").getAsBoolean(),"추가 설명 종합 뒤 확인");
            q=advance(many,multi,body,q,"edit","","");
            check(q.get("stage").getAsString().equals("EXTRA"),"요약에서 수정 가능");
            q=advance(many,multi,body,q,"extra","문자는 어제 받았어요","");
            var submitted=confirm(many,multi,q);
            var stored=VocInboxRunner.read(root.resolve("cases").resolve(submitted.get("case_identity").getAsString()+".json"));
            check(stored.getAsJsonObject("origin_context").get("order_id").getAsString().equals("F-AMB-L"),"선택 보존");
            check(stored.getAsJsonObject("intake_review").get("original").getAsString().equals(body),"원문 별도 보존");
            for(String topic:List.of("이 상품 소재가 궁금해요","반품 기간이 며칠인가요?","배송도 늦고 쿠폰도 사라졌어요","봉제선이 터져서 교환을 요청합니다")) {
                var r=post(a,"intake-preview",obj("submission_id",UUID.randomUUID().toString(),"body",topic),200);
                check(r.get("stage").getAsString().equals("EXTRA"),"다양한 문의: "+topic);
            }
            String vague=UUID.randomUUID().toString();
            var v=post(a,"intake-preview",obj("submission_id",vague,"body","앱이 이상해요"),200);
            check(v.get("stage").getAsString().equals("QUESTION")&&v.getAsJsonArray("candidates").isEmpty(),"자유 답변 질문 단독");
            v=advance(a,vague,"앱이 이상해요",v,"answer","상품 검색 결과 화면이요","");
            check(v.get("stage").getAsString().equals("EXTRA"),"답변 이후 다음 단계");
            String failed=UUID.randomUUID().toString(),raw="배송이 늦고 쿠폰도 없어졌어요";
            var f=post(b,"intake-preview",obj("submission_id",failed,"body",raw),200);
            check(f.get("fallback").getAsBoolean()&&f.get("ready").getAsBoolean(),"모델 연결 실패 직접 확인");
            var saved=confirm(b,failed,f);check(saved.get("case_identity").equals(confirm(b,failed,f).get("case_identity")),"실패 후 반복 접수 한 건");
            var savedRow=VocInboxRunner.read(root.resolve("cases").resolve(saved.get("case_identity").getAsString()+".json"));
            check(savedRow.get("body").getAsString().equals(raw),"실패 후 원문 손실/재입력 없음");
            check(post(a,"submit",obj("submission_id",UUID.randomUUID().toString(),"body","AI 없이 직접 접수합니다"),200).has("case_identity"),"직접 접수 회귀");
            Thread.sleep(300);
        }
        continuationChecks();
        requestChecks();
        relationshipChecks();
        System.out.println("CustomerIntakeTest PASS (synthetic, no external AI/CRM)");
    }
}
