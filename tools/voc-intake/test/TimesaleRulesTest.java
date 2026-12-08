import com.google.gson.*;
import java.time.Instant;

/** Memory-only synthetic policy tests. No network, account or real transaction. */
public final class TimesaleRulesTest {
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static int passed;
    private TimesaleRulesTest() { }

    public static void main(String[] args) {
        approvalRepairsMissingEligibilityWithoutMutatingInputs();
        authorizationAndVersionAreChecked();
        campaignTimeAndProductScopeAreEnforced();
        approvedRuleIsAppliedToLaterInquiries();
        revisionChangesFutureRuleAndPreservesOldObjects();
        resolutionRequiresIndependentMatchingQuote();
        distinctReportsKeepDistinctProofBindings();
        integerAmountsAndMalformedSourcesAreChecked();
        System.out.println("RESULT passed=" + passed + " failed=0");
    }

    private static JsonObject campaign() {
        return JsonParser.parseString("""
            {"id":"TS-20261207","title":"가상 타임세일","discount_percent":30,
             "starts_at":"2026-12-07T11:00:00Z","ends_at":"2026-12-07T15:00:00Z",
             "products":[{"id":"P-ONE","name":"가상 니트","price":50000,"advertised_price":35000},
                         {"id":"P-TWO","name":"가상 재킷","price":80000,"advertised_price":56000}]}
            """).getAsJsonObject();
    }
    private static JsonObject pricing() {
        return JsonParser.parseString("""
            {"version":0,"eligible_products":["P-TWO"],"discount_percent":30,"status":"DRAFT"}
            """).getAsJsonObject();
    }
    private static JsonObject inquiry() {
        return JsonParser.parseString("""
            {"id":"INQ-1","body":"마지막 결제창에서 금액이 달라졌어요.",
             "campaign_id":"TS-20261207","product_id":"P-ONE"}
            """).getAsJsonObject();
    }
    private static void approvalRepairsMissingEligibilityWithoutMutatingInputs() {
        JsonObject campaign=campaign(), old=pricing();
        String c=campaign.toString(), p=old.toString();
        JsonObject before=TimesaleRules.quote(campaign,old,"P-ONE",NOW);
        check(before.get("expected_price").getAsInt()==35000,"advertised price expectation");
        check(before.get("checkout_price").getAsInt()==50000,"missing eligibility reproduces failure");
        JsonObject approved=TimesaleRules.approve(campaign,old,"staff-timesale-manager",0,NOW);
        JsonObject after=TimesaleRules.quote(campaign,approved,"P-ONE",NOW);
        check(after.get("checkout_price").getAsInt()==35000,"approval repairs quote");
        check(after.get("verified").getAsBoolean(),"synthetic calculation verified");
        check(!after.get("external_verified").getAsBoolean(),"no external verification claim");
        check(approved.get("version").getAsInt()==1,"new rule version");
        check(c.equals(campaign.toString())&&p.equals(old.toString()),"pure inputs preserved");
        JsonObject result=TimesaleRules.resolution(inquiry(),before,after,approved);
        check(result.get("status").getAsString().equals("RESOLVED"),"work outcome resolved");
        check(result.get("inquiry_id").getAsString().equals("INQ-1") &&
            result.get("campaign_id").getAsString().equals("TS-20261207") &&
            result.get("product_id").getAsString().equals("P-ONE"),"proof binds the original inquiry and source identity");
        check(result.get("checkout_price").getAsInt()==35000 && result.get("expected_price").getAsInt()==35000,
            "proof carries typed outcome values for independent ledger checks");
        check(result.get("action").getAsString().equals("DISCOUNT_REAPPLIED"),"correction action recorded");
        check(!result.get("customer_sent").getAsBoolean()&&!result.get("case_closed").getAsBoolean(),"draft is neither sent nor case closed");
        check(result.get("draft").getAsString().contains("35,000"),"draft cites confirmed amount");
        String draft=result.get("draft").getAsString();
        check(draft.contains("가상 니트")&&!draft.contains("대응 규칙")&&!draft.contains("가상 결제"),"customer draft names the product and keeps internal execution details in staff metadata");
        pass("approvalRepairsMissingEligibilityWithoutMutatingInputs");
    }
    private static void authorizationAndVersionAreChecked() {
        rejected(()->TimesaleRules.approve(campaign(),pricing(),"staff-order",0,NOW));
        rejected(()->TimesaleRules.approve(campaign(),pricing(),null,0,NOW));
        rejected(()->TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",1,NOW));
        JsonObject approved=TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,NOW);
        rejected(()->TimesaleRules.approve(campaign(),approved,"staff-timesale-manager",0,NOW));
        rejected(()->TimesaleRules.revise(campaign(),approved,"staff-other",1,20,NOW));
        rejected(()->TimesaleRules.revise(campaign(),approved,"staff-timesale-manager",0,20,NOW));
        pass("authorizationAndVersionAreChecked");
    }
    private static void campaignTimeAndProductScopeAreEnforced() {
        rejected(()->TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,NOW.minusSeconds(7200)));
        rejected(()->TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,Instant.parse("2026-12-07T15:00:00Z")));
        rejected(()->TimesaleRules.quote(campaign(),pricing(),"UNRELATED",NOW));
        JsonObject expired=TimesaleRules.quote(campaign(),pricing(),"P-TWO",NOW.plusSeconds(20000));
        check(expired.get("checkout_price").getAsInt()==80000&&!expired.get("discount_applied").getAsBoolean(),"expired means no discount");
        JsonObject approved=TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,NOW.plusSeconds(10));
        JsonObject notYet=TimesaleRules.quote(campaign(),approved,"P-ONE",NOW);
        check(notYet.get("checkout_price").getAsInt()==50000,"future effective rule not applied early");
        pass("campaignTimeAndProductScopeAreEnforced");
    }
    private static void approvedRuleIsAppliedToLaterInquiries() {
        JsonObject approved=TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,NOW);
        JsonObject quote=TimesaleRules.quote(campaign(),approved,"P-ONE",NOW.plusSeconds(60));
        JsonObject result=TimesaleRules.resolution(inquiry(),quote,quote.deepCopy(),approved);
        check(result.get("action").getAsString().equals("ALREADY_CORRECT"),"later inquiry does not repeat correction");
        check(result.get("rule_version").getAsInt()==1,"same approved policy applies");
        pass("approvedRuleIsAppliedToLaterInquiries");
    }
    private static void revisionChangesFutureRuleAndPreservesOldObjects() {
        JsonObject campaign=campaign();
        JsonObject first=TimesaleRules.approve(campaign,pricing(),"staff-timesale-manager",0,NOW);
        String old=first.toString();
        JsonObject second=TimesaleRules.revise(campaign,first,"staff-timesale-manager",1,20,NOW.plusSeconds(10));
        check(second.get("version").getAsInt()==2&&first.toString().equals(old),"new version preserves old policy");
        JsonObject quote=TimesaleRules.quote(campaign,second,"P-ONE",NOW.plusSeconds(11));
        check(quote.get("expected_price").getAsInt()==40000&&quote.get("checkout_price").getAsInt()==40000,"new authorized rate applies");
        rejected(()->TimesaleRules.revise(campaign,second,"staff-timesale-manager",2,0,NOW.plusSeconds(12)));
        rejected(()->TimesaleRules.revise(campaign,second,"staff-timesale-manager",2,81,NOW.plusSeconds(12)));
        pass("revisionChangesFutureRuleAndPreservesOldObjects");
    }
    private static void resolutionRequiresIndependentMatchingQuote() {
        JsonObject c=campaign(),p=pricing(),before=TimesaleRules.quote(c,p,"P-ONE",NOW);
        JsonObject approved=TimesaleRules.approve(c,p,"staff-timesale-manager",0,NOW);
        JsonObject after=TimesaleRules.quote(c,approved,"P-ONE",NOW);
        JsonObject wrong=after.deepCopy();wrong.addProperty("checkout_price",50000);
        rejected(()->TimesaleRules.resolution(inquiry(),before,wrong,approved));
        JsonObject cross=after.deepCopy();cross.addProperty("campaign_id","OTHER");
        rejected(()->TimesaleRules.resolution(inquiry(),before,cross,approved));
        JsonObject product=after.deepCopy();product.addProperty("product_id","P-TWO");
        rejected(()->TimesaleRules.resolution(inquiry(),before,product,approved));
        JsonObject stale=after.deepCopy();stale.addProperty("rule_version",99);
        rejected(()->TimesaleRules.resolution(inquiry(),before,stale,approved));
        JsonObject unverified=after.deepCopy();unverified.addProperty("verified",false);
        rejected(()->TimesaleRules.resolution(inquiry(),before,unverified,approved));
        rejected(()->TimesaleRules.resolution(inquiry(),before,after,p));
        pass("resolutionRequiresIndependentMatchingQuote");
    }
    private static void integerAmountsAndMalformedSourcesAreChecked() {
        JsonObject c=campaign();c.getAsJsonArray("products").get(0).getAsJsonObject().addProperty("price",49999);
        c.getAsJsonArray("products").get(0).getAsJsonObject().addProperty("advertised_price",34999);
        check(TimesaleRules.quote(c,pricing(),"P-ONE",NOW).get("expected_price").getAsInt()==34999,"integer won calculation");
        JsonObject malformed=campaign();malformed.getAsJsonArray("products").get(0).getAsJsonObject().addProperty("price",1.5);
        rejected(()->TimesaleRules.quote(malformed,pricing(),"P-ONE",NOW));
        JsonObject duplicate=campaign();duplicate.getAsJsonArray("products").add(duplicate.getAsJsonArray("products").get(0).deepCopy());
        rejected(()->TimesaleRules.quote(duplicate,pricing(),"P-ONE",NOW));
        JsonObject forged=TimesaleRules.approve(campaign(),pricing(),"staff-timesale-manager",0,NOW);
        forged.addProperty("approved_by","staff-other");
        rejected(()->TimesaleRules.quote(campaign(),forged,"P-ONE",NOW));
        pass("integerAmountsAndMalformedSourcesAreChecked");
    }
    private static void distinctReportsKeepDistinctProofBindings() {
        JsonObject c=campaign(),old=pricing();
        JsonObject approved=TimesaleRules.approve(c,old,"staff-timesale-manager",0,NOW);
        JsonObject before=TimesaleRules.quote(c,old,"P-ONE",NOW),after=TimesaleRules.quote(c,approved,"P-ONE",NOW);
        JsonObject first=TimesaleRules.resolution(inquiry(),before,after,approved);
        JsonObject nextInquiry=inquiry();nextInquiry.addProperty("id","INQ-2");
        JsonObject second=TimesaleRules.resolution(nextInquiry,before,after,approved);
        check(first.get("inquiry_id").getAsString().equals("INQ-1")&&second.get("inquiry_id").getAsString().equals("INQ-2"),
            "report identity is retained even when same product, amount and policy apply");
        check(!first.equals(second),"ledger can reject reuse of another report's proof");
        JsonObject wrongProduct=inquiry();wrongProduct.addProperty("product_id","P-TWO");
        rejected(()->TimesaleRules.resolution(wrongProduct,before,after,approved));
        JsonObject wrongCampaign=inquiry();wrongCampaign.addProperty("campaign_id","OTHER");
        rejected(()->TimesaleRules.resolution(wrongCampaign,before,after,approved));
        pass("distinctReportsKeepDistinctProofBindings");
    }
    private static void check(boolean okay,String meaning) { if(!okay)throw new AssertionError(meaning); }
    private static void rejected(Runnable work) {
        try {work.run();} catch(IllegalArgumentException expected) {return;}
        throw new AssertionError("operation should have been rejected");
    }
    private static void pass(String name) {passed++;System.out.println("PASS "+name);}
}
