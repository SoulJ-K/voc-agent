import com.google.gson.*;
import java.lang.reflect.*;
import java.util.*;

/** Synthetic model adapter tests. Never invokes the external AI transport. */
public final class TimesaleAiTest {
    private static int passed;
    private static JsonObject obj(String text){return JsonParser.parseString(text).getAsJsonObject();}
    private static JsonArray arr(String text){return JsonParser.parseString(text).getAsJsonArray();}
    private static JsonObject campaign(){return obj("""
        {"id":"C-7","title":"가상 라이브 행사","discount_percent":30,"starts_at":"2026-12-07T11:00:00Z","ends_at":"2026-12-08T14:00:00Z",
         "products":[{"id":"P-A","name":"가상 니트","price":40000,"advertised_price":28000},{"id":"P-B","name":"가상 바지","price":59000,"advertised_price":41300}]}
        """);}
    private static JsonArray reports(){return arr("""
        [{"id":"R1","body":"장바구니에서는 싸다가 마지막에 값이 달라요","product_id":"P-A","campaign_id":"C-7","received_at":"2026-12-07T12:00:00Z"},
         {"id":"R2","body":"라방 보고 왔는데 혜택 어디 갔나요","product_id":"P-B","campaign_id":"C-7","received_at":"2026-12-07T12:00:01Z"}]
        """);}
    private static JsonObject classified(){return obj("""
        {"groups":[{"group_key":"checkout-benefit","title":"결제 단계 혜택 미반영","summary":"표현은 다르지만 행사 구매 단계에서 가격 혜택이 보이지 않는 신고"}],
         "assignments":[{"id":"R1","group_key":"checkout-benefit","category":"프로모션/가격","reason":"결제 마지막 단계 금액 변화 신고","quote":"마지막에 값이 달라요"},
                        {"id":"R2","group_key":"checkout-benefit","category":"프로모션/가격","reason":"라이브 행사 혜택 누락 신고","quote":"혜택 어디 갔나요"}]}
        """);}
    private static JsonObject pricing(){return obj("{\"version\":0,\"discount_percent\":30,\"eligible_products\":[]}");}
    private static JsonArray quotes(){return arr("[{\"product_id\":\"P-A\",\"original_price\":40000,\"expected_price\":28000,\"checkout_price\":40000,\"source_verified\":true}]");}
    private static JsonObject analyzed(){return obj("""
        {"facts":[{"text":"행사 대상 P-A의 원가는 40000원이며 현재 결제 금액도 40000원이다.","evidence_refs":["campaign#/products/0/price","quotes#/0/checkout_price"]}],
         "hypotheses":[{"text":"현재 할인 대상 목록의 누락이 혜택 미반영 원인일 수 있다.","evidence_refs":["pricing#/eligible_products"]}],
         "recommendation":"담당자가 행사 조건과 설정을 확인하고 대상 상품의 30% 할인 규칙을 승인하도록 제안합니다.",
         "proposed_rule":{"campaign_id":"C-7","product_ids":["P-A","P-B"],"discount_percent":30}}
        """);}
    private static Object engine(ResolutionAgent.Model model)throws Exception{return Class.forName("TimesaleAi").getDeclaredConstructor(ResolutionAgent.Model.class).newInstance(model);}
    private static JsonObject classify(ResolutionAgent.Model model,JsonArray reports,JsonArray known)throws Exception {
        return invoke(engine(model),"classify",new Class<?>[]{JsonArray.class,JsonObject.class,JsonArray.class},reports,campaign(),known);
    }
    private static JsonObject analyze(ResolutionAgent.Model model)throws Exception {
        return invoke(engine(model),"analyze",new Class<?>[]{JsonArray.class,JsonObject.class,JsonObject.class,JsonArray.class},reports(),campaign(),pricing(),quotes());
    }
    private static JsonObject invoke(Object target,String name,Class<?>[] types,Object...args)throws Exception {
        try{return (JsonObject)target.getClass().getDeclaredMethod(name,types).invoke(target,args);}
        catch(InvocationTargetException failure){if(failure.getCause() instanceof Exception cause)throw cause;throw failure;}
    }
    private static void check(boolean v,String why){if(!v)throw new AssertionError(why);}
    private static void pass(String name){passed++;System.out.println("PASS "+name);}
    private static void rejected(ResolutionAgent.Model model,boolean analysis,String why)throws Exception {
        try{if(analysis)analyze(model);else classify(model,reports(),new JsonArray());throw new AssertionError("not rejected: "+why);}
        catch(IllegalArgumentException expected){check(expected.getMessage()!=null,"sanitized reason");}
    }
    private static void modelChoosesSharedMeaningWithoutAnswers()throws Exception {
        JsonArray input=reports();input.get(0).getAsJsonObject().addProperty("matched",true);input.get(0).getAsJsonObject().addProperty("expected_group","FORBIDDEN_ANSWER");
        var result=classify(request->{
            check(request.get("task").getAsString().equals("CLASSIFY_REPORTS"),"distinct task");
            String raw=request.toString();check(!raw.contains("FORBIDDEN_ANSWER")&&!raw.contains("expected_group")&&!raw.contains("matched"),"input strips answer labels");
            check(!raw.contains("eligible_products")&&!raw.contains("DISCOUNT_NOT_APPLIED"),"classification has no cause or fixed issue key");
            return classified();
        },input,new JsonArray());
        check(result.get("engine").getAsString().equals("LIVE_LLM"),"adapter mode explicit");
        check(result.getAsJsonArray("assignments").get(0).getAsJsonObject().get("group_key").equals(result.getAsJsonArray("assignments").get(1).getAsJsonObject().get("group_key")),"model grouping retained");
        pass("modelChoosesSharedMeaningWithoutAnswers");
    }
    private static void knownIssuesAndUnmatchedAccepted()throws Exception {
        JsonArray known=arr("[{\"group_key\":\"prior-semantic-key\",\"title\":\"기존 행사 가격 문제\",\"summary\":\"이전 AI가 묶은 문제\"}]");
        var response=classified();response.add("groups",new JsonArray());
        response.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("group_key","prior-semantic-key");
        response.getAsJsonArray("assignments").get(1).getAsJsonObject().addProperty("group_key","");
        var result=classify(request->response,reports(),known);
        check(result.getAsJsonArray("assignments").size()==2,"known and ungrouped retained");pass("knownIssuesAndUnmatchedAccepted");
    }
    private static void classificationContractRejectsFabrication()throws Exception {
        var bad=classified();bad.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("id","outside");final var outside=bad;
        rejected(request->outside,false,"outside id");
        bad=classified();bad.getAsJsonArray("assignments").remove(1);final var missing=bad;rejected(request->missing,false,"missing id");
        bad=classified();bad.getAsJsonArray("assignments").add(bad.getAsJsonArray("assignments").get(0).deepCopy());final var duplicate=bad;rejected(request->duplicate,false,"duplicate id");
        bad=classified();bad.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("quote","모델이 만든 고객 문구");final var quote=bad;rejected(request->quote,false,"fabricated quote");
        bad=classified();bad.getAsJsonArray("assignments").get(0).getAsJsonObject().remove("quote");final var noquote=bad;rejected(request->noquote,false,"missing quote");
        bad=classified();bad.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("group_key","not-declared");final var unknown=bad;rejected(request->unknown,false,"unknown issue");
        bad=classified();bad.getAsJsonArray("groups").get(0).getAsJsonObject().addProperty("group_key","../unsafe");final var unsafe=bad;rejected(request->unsafe,false,"unsafe key");
        bad=classified();bad.getAsJsonArray("groups").add(bad.getAsJsonArray("groups").get(0).deepCopy());final var groups=bad;rejected(request->groups,false,"duplicate issue keys");
        pass("classificationContractRejectsFabrication");
    }
    private static void analysisPreservesReferencesAndProposal()throws Exception {
        var result=analyze(request->{
            check(request.get("task").getAsString().equals("ANALYZE_ISSUE"),"analysis task");
            var catalog=request.getAsJsonArray("evidence_catalog");check(catalog!=null&&!catalog.isEmpty(),"raw source catalog");
            check(request.getAsJsonObject("pricing").get("version").getAsInt()==0,"draft source kept raw");
            check(!request.has("expected_cause")&&!request.has("recommended_rule"),"no expected answer injected");return analyzed();
        });
        check(result.getAsJsonArray("facts").get(0).isJsonPrimitive(),"UI facts strings");
        check(result.getAsJsonObject("structured_evidence").getAsJsonArray("facts").get(0).getAsJsonObject().getAsJsonArray("evidence_refs").size()==2,"source references preserved");
        check(result.getAsJsonObject("proposed_rule").get("discount_percent").getAsInt()==30,"actual proposal retained");pass("analysisPreservesReferencesAndProposal");
    }
    private static void analysisRejectsUnknownEvidenceAndScope()throws Exception {
        var bad=analyzed();bad.getAsJsonArray("facts").get(0).getAsJsonObject().getAsJsonArray("evidence_refs").add("quotes#/99/checkout_price");final var refs=bad;rejected(request->refs,true,"fabricated source");
        bad=analyzed();bad.getAsJsonArray("facts").get(0).getAsJsonObject().add("evidence_refs",new JsonArray());final var empty=bad;rejected(request->empty,true,"fact without source");
        bad=analyzed();bad.getAsJsonObject("proposed_rule").addProperty("campaign_id","OTHER");final var other=bad;rejected(request->other,true,"other campaign");
        bad=analyzed();bad.getAsJsonObject("proposed_rule").getAsJsonArray("product_ids").add("OTHER");final var product=bad;rejected(request->product,true,"other product");
        bad=analyzed();bad.getAsJsonObject("proposed_rule").addProperty("discount_percent",100);final var rate=bad;rejected(request->rate,true,"arbitrary discount");
        bad=analyzed();bad.getAsJsonObject("proposed_rule").addProperty("ends_at","2030-01-01T00:00:00Z");final var time=bad;rejected(request->time,true,"arbitrary duration");
        bad=analyzed();bad.getAsJsonObject("proposed_rule").addProperty("allow_refund",true);final var authority=bad;rejected(request->authority,true,"new authority");pass("analysisRejectsUnknownEvidenceAndScope");
    }
    private static void inputAndOutputNeverMutate()throws Exception {
        var in=reports();var before=in.deepCopy();var response=classified();var original=response.deepCopy();
        var out=classify(request->response,in,new JsonArray());out.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("reason","外部変更");
        check(in.equals(before),"input unchanged");check(response.equals(original),"output copied without mutating original model data");
        var invalid=reports();invalid.get(1).getAsJsonObject().addProperty("id","R1");int[] calls={0};
        try{classify(request->{calls[0]++;return classified();},invalid,new JsonArray());throw new AssertionError("duplicate input accepted");}
        catch(IllegalArgumentException expected){check(calls[0]==0,"invalid input fails before model call");}
        pass("inputAndOutputNeverMutate");
    }
    private static void modelFailureNeverFallsBack()throws Exception {
        int[] calls={0};try{classify(request->{calls[0]++;throw new java.io.IOException("synthetic transport failure");},reports(),new JsonArray());throw new AssertionError("model failure swallowed");}
        catch(java.io.IOException expected){check(calls[0]==1,"no retry or heuristic fallback");}pass("modelFailureNeverFallsBack");
    }
    private static void compactPromptsKeepModelDecisions()throws Exception {
        Class<?> type=Class.forName("TimesaleAi");
        String classifyPrompt=(String)type.getDeclaredField("CLASSIFY_PROMPT").get(null);
        String analyzePrompt=(String)type.getDeclaredField("ANALYZE_PROMPT").get(null);
        check(classifyPrompt.contains("30~50자")&&classifyPrompt.contains("10~40자"),"short reason and exact quote guidance");
        check(classifyPrompt.contains("신규 그룹만"),"known groups are not echoed into output");
        check(analyzePrompt.contains("2문장")&&analyzePrompt.contains("승인할 조치"),"actionable recommendation guidance");
        check(!analyzePrompt.contains("30%")&&!classifyPrompt.contains("DISCOUNT_NOT_APPLIED"),"no predetermined rule or group answer");
        pass("compactPromptsKeepModelDecisions");
    }
    private static void technicalAndVerboseOutputIsHeld()throws Exception {
        var bad=analyzed();bad.addProperty("recommendation","DRAFT 상태의 eligible_products를 수정한 뒤 source_verified 값을 확인하세요.");final var technical=bad;
        rejected(request->technical,true,"technical recommendation");
        bad=analyzed();bad.getAsJsonArray("facts").get(0).getAsJsonObject().addProperty("text","할인 설정은 버전 0이며 아직 DRAFT다.");final var fact=bad;
        rejected(request->fact,true,"technical facts");
        bad=analyzed();bad.getAsJsonArray("facts").get(0).getAsJsonObject().addProperty("text","현재 설정은 버전 0입니다.");final var version=bad;
        rejected(request->version,true,"implementation version without status token");
        bad=analyzed();bad.addProperty("recommendation","대상 상품과 할인 설정의 적정성 검토를 권고합니다.");final var abstractAdvice=bad;
        rejected(request->abstractAdvice,true,"abstract advice with spaces");
        bad=analyzed();bad.getAsJsonArray("hypotheses").get(0).getAsJsonObject().addProperty("text","discount_percent 설정이 원인일 수 있다.");final var hypothesis=bad;
        rejected(request->hypothesis,true,"technical hypothesis");
        bad=analyzed();bad.addProperty("recommendation","확인".repeat(251));final var lengthy=bad;
        rejected(request->lengthy,true,"verbose recommendation");
        bad=classified();bad.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("reason","eligible_products 관련 증상입니다.");final var reason=bad;
        rejected(request->reason,false,"technical grouping reason");
        int[] calls={0};try{analyze(request->{calls[0]++;return technical;});throw new AssertionError("technical output replaced");}
        catch(IllegalArgumentException expected){check(calls[0]==1,"invalid response held without extra model or code summary");}
        pass("technicalAndVerboseOutputIsHeld");
    }
    private static JsonObject checkoutObservation(){return obj("{\"campaign_id\":\"C-7\",\"product_id\":\"P-A\",\"expected_price\":28000,\"checkout_price\":40000,\"quoted_at\":\"2026-12-07T12:00:00Z\",\"source_verified\":true}");}
    private static void verifiedCheckoutObservationReachesModel()throws Exception {
        var input=reports();var observation=checkoutObservation();input.get(0).getAsJsonObject().add("checkout_observation",observation);
        input.get(0).getAsJsonObject().addProperty("expected_group","DO_NOT_SEND");
        var result=classify(request->{
            var sent=request.getAsJsonArray("reports").get(0).getAsJsonObject();
            check(sent.has("checkout_observation")&&sent.getAsJsonObject("checkout_observation").equals(observation),"verified raw quote reaches model without generated diagnosis");
            check(!request.toString().contains("DO_NOT_SEND"),"answer labels still excluded");
            var response=classified();response.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("group_key","");return response;
        },input,new JsonArray());
        check(result.getAsJsonArray("assignments").get(0).getAsJsonObject().get("group_key").getAsString().isEmpty(),"price difference does not force an AI grouping decision");
        String prompt=(String)Class.forName("TimesaleAi").getDeclaredField("CLASSIFY_PROMPT").get(null);
        check(prompt.contains("checkout_observation")&&prompt.contains("가격 차이만으로"),"prompt uses observation without forcing unrelated reports into a price issue");
        pass("verifiedCheckoutObservationReachesModel");
    }
    private static void checkoutObservationScopeAndShapeRejectedBeforeModel()throws Exception {
        var mutations=new ArrayList<JsonObject>();
        var bad=checkoutObservation();bad.addProperty("campaign_id","OTHER");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("product_id","OTHER");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("source_verified",false);mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("source_verified","true");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("expected_price",-1);mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("checkout_price",1.5);mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("expected_price","28000");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("quoted_at","not-an-instant");mutations.add(bad);
        bad=checkoutObservation();bad.remove("source_verified");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("expected_cause","ANSWER");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("labels","ANSWER");mutations.add(bad);
        bad=checkoutObservation();bad.addProperty("extra",true);mutations.add(bad);
        for(var observation:mutations){
            var input=reports();input.get(0).getAsJsonObject().add("checkout_observation",observation);int[] calls={0};
            try{classify(request->{calls[0]++;return classified();},input,new JsonArray());throw new AssertionError("invalid checkout observation accepted");}
            catch(IllegalArgumentException expected){check(calls[0]==0,"invalid observation held before model call");}
        }
        pass("checkoutObservationScopeAndShapeRejectedBeforeModel");
    }
    private static void resolvedObservationAndInquiryTopicStaySeparate()throws Exception {
        var input=reports();var current=checkoutObservation();current.addProperty("checkout_price",28000);
        input.get(0).getAsJsonObject().add("checkout_observation",current);
        var known=arr("[{\"group_key\":\"previous-topic\",\"title\":\"행사 구매 단계 혜택 누락\",\"summary\":\"결제 마지막 단계에서 행사 혜택이 보이지 않는다는 문의\"}]");
        var response=classified();response.add("groups",new JsonArray());
        for(var raw:response.getAsJsonArray("assignments"))raw.getAsJsonObject().addProperty("group_key","previous-topic");
        var result=classify(request->{
            String instructions=request.get("instructions").getAsString();
            check(instructions.contains("주제와 현재 해결 상태")&&instructions.contains("새 그룹을 만들거나 연결을 끊는 이유"),"classification separates topic from resolution status");
            check(instructions.contains("배송 문의"),"normal discount plus unrelated shipping still separated");
            check(request.getAsJsonArray("reports").get(0).getAsJsonObject().getAsJsonObject("checkout_observation").equals(current),"normal current quote is not changed to force issue matching");
            return response;
        },input,known);
        check(result.getAsJsonArray("groups").isEmpty(),"no code-generated group");
        check(result.getAsJsonArray("assignments").get(0).getAsJsonObject().get("group_key").getAsString().equals("previous-topic"),"model's prior semantic topic retained after quote recovery");
        pass("resolvedObservationAndInquiryTopicStaySeparate");
    }
    public static void main(String[]args)throws Exception {
        resolvedObservationAndInquiryTopicStaySeparate();verifiedCheckoutObservationReachesModel();checkoutObservationScopeAndShapeRejectedBeforeModel();compactPromptsKeepModelDecisions();modelChoosesSharedMeaningWithoutAnswers();knownIssuesAndUnmatchedAccepted();classificationContractRejectsFabrication();
        analysisPreservesReferencesAndProposal();analysisRejectsUnknownEvidenceAndScope();inputAndOutputNeverMutate();modelFailureNeverFallsBack();technicalAndVerboseOutputIsHeld();System.out.println("RESULT passed="+passed+" failed=0");
    }
}
