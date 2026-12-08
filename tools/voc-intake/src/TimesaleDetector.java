import com.google.gson.*;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;

/** Evidence-bound, deterministic symptom grouping. This class never calls an AI or changes source data. */
final class TimesaleDetector {
    private TimesaleDetector() { }
    private static final String ENGINE="RULE_BASED_EVIDENCE";
    private static String text(JsonObject object,String key) {
        if(object==null||!object.has(key))return "";
        var raw=object.get(key);
        return raw.isJsonPrimitive()&&raw.getAsJsonPrimitive().isString()?raw.getAsString():"";
    }
    private static boolean bool(JsonObject object,String key) {
        if(object==null||!object.has(key))return false;
        var value=object.get(key);
        return value.isJsonPrimitive()&&value.getAsJsonPrimitive().isBoolean()&&value.getAsBoolean();
    }
    private static long number(JsonObject object,String key) {
        if(object==null||!object.has(key))throw new IllegalArgumentException("가격 근거 필드가 없습니다.");
        var raw=object.get(key);
        if(!raw.isJsonPrimitive()||!raw.getAsJsonPrimitive().isNumber())throw new IllegalArgumentException("가격 근거 자료형을 확인해 주세요.");
        return new BigDecimal(raw.getAsString()).longValueExact();
    }
    private static String normal(String body) {
        return Normalizer.normalize(body,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[\\s\\p{Punct}ㆍ·]+","");
    }
    private static boolean contains(String text,String... terms) {
        return Arrays.stream(terms).anyMatch(text::contains);
    }
    private static JsonArray strings(String... values) {
        var array=new JsonArray();for(String value:values)array.add(value);return array;
    }
    private static JsonObject product(JsonObject campaign,String id) {
        if(campaign==null||!campaign.has("products")||!campaign.get("products").isJsonArray())return null;
        JsonObject selected=null;
        for(var raw:campaign.getAsJsonArray("products")) {
            if(!raw.isJsonObject())return null;
            var item=raw.getAsJsonObject();
            if(id.equals(text(item,"id"))) {
                if(selected!=null)return null;
                selected=item;
            }
        }
        return selected;
    }
    private static String category(String body) {
        if(contains(body,"배송","택배","송장","출고"))return "배송";
        if(contains(body,"교환","반품","사이즈"))return "반품/교환";
        if(contains(body,"할인","쿠폰","가격","금액","혜택","정가","특가","세일","라이브","라방"))return "프로모션/가격";
        if(contains(body,"결제","카드","인증"))return "결제";
        return "일반 문의";
    }
    private static JsonObject empty(String category,String reason) {
        var out=new JsonObject();out.addProperty("matched",false);out.addProperty("cluster_key","");
        out.addProperty("category",category);out.addProperty("confidence",0.0);out.addProperty("engine",ENGINE);
        out.addProperty("current_anomaly",false);out.add("reasons",strings(reason));return out;
    }
    /** Links symptom reports to their campaign, not separate customers into one customer case. */
    static JsonObject assess(JsonObject inquiry,JsonObject campaign,JsonObject quote) {
        String body=normal(text(inquiry,"body"));String category=category(body);
        if(body.isBlank()||body.length()>4000)return empty(category,"문의 원문을 확인할 수 없습니다.");
        String campaignId=text(campaign,"id"),productId=text(inquiry,"product_id");
        if(campaignId.isBlank()||!campaignId.equals(text(inquiry,"campaign_id"))||productId.isBlank())
            return empty(category,"현재 문의와 같은 행사·상품의 연결 근거가 없습니다.");
        JsonObject selected=product(campaign,productId);
        if(selected==null)return empty(category,"문의 상품이 해당 행사 대상 목록에 없습니다.");
        try {
            Instant start=Instant.parse(text(campaign,"starts_at")),end=Instant.parse(text(campaign,"ends_at"));
            Instant received=Instant.parse(text(inquiry,"received_at"));
            if(!start.isBefore(end)||received.isBefore(start)||!received.isBefore(end))
                return empty(category,"문의 접수 시점이 해당 행사의 적용 기간 밖입니다.");
        } catch(RuntimeException invalid) { return empty(category,"문의 또는 행사 시각을 확인할 수 없습니다."); }
        if(!productId.equals(text(quote,"product_id"))||!(quote!=null&&quote.has("source_verified")?bool(quote,"source_verified"):bool(quote,"verified")))
            return empty(category,"같은 상품의 확인된 결제 금액 근거가 없습니다.");
        final long expected,checkout,original;
        try {
            expected=number(quote,"expected_price");checkout=number(quote,"checkout_price");original=number(quote,"original_price");
            if(expected<0||checkout<0||original<=0||expected>original||original!=number(selected,"price")
                ||expected!=number(selected,"advertised_price"))
                return empty(category,"행사 표시 가격과 결제 견적 근거가 일치하지 않습니다.");
        } catch(RuntimeException invalid) { return empty(category,"가격 원본의 필드·금액을 확인할 수 없습니다."); }

        boolean positiveDiscount=contains(body,"할인은잘","할인잘됐","할인잘되","할인적용됐","할인은되는데","할인정상","할인받았");
        boolean shippingOnly=contains(body,"배송비","배송료","택배비")
            &&!contains(body,"상품가격","상품금액","할인안","쿠폰안","혜택안","할인적용안");
        if(positiveDiscount||shippingOnly)return empty(category,"할인 미적용 신고와 다른 문제로 구분했습니다.");
        boolean benefit=contains(body,"할인","혜택","쿠폰","세일","행사","이벤트","특가","프로모션");
        boolean trouble=contains(body,"안돼","안되","안됩","안내려","안들어","안먹","안붙","안나","않","못","없","빠졌","빠져","누락","사라","정가","정상가","원래금액","원래값","그대로","다르","달라","바뀌","높","비싸","오르","올라","올랐","차이");
        boolean benefitProblem=benefit&&trouble;
        boolean stagedPrice=contains(body,"장바구니","결제창","결제화면","마지막","최종","계산할","계산대")
            &&contains(body,"가격","금액","원","값","싸게")
            &&contains(body,"다르","달라","바뀌","높","비싸","오르","올라","올랐","차이","정가","사라");
        boolean advertisedPrice=contains(body,"광고","라이브","라방","방송")
            &&contains(body,"가격","금액","값","혜택","할인")
            &&(trouble||contains(body,"어디서받","어떻게받"));
        boolean directBenefitProblem=body.matches(".*(?:할인|혜택|쿠폰|세일가|행사)(?:이|가|은|는|도|을|를|적용|사용|적용이|사용이){0,3}(?:안|않|못|없|빠|사라|누락).*");
        if((category.equals("배송")||category.equals("반품/교환"))&&!directBenefitProblem&&!stagedPrice&&!advertisedPrice)
            return empty(category,"할인 상품을 언급했지만 실제 신고는 배송·반품·교환 문제입니다.");
        if(!benefitProblem&&!stagedPrice&&!advertisedPrice)
            return empty(category,"할인 누락·가격 변화 신고 단서가 부족해 공통 이슈로 확정하지 않았습니다.");
        boolean anomaly=checkout!=expected;
        var out=new JsonObject();out.addProperty("matched",true);
        out.addProperty("cluster_key",campaignId+":DISCOUNT_NOT_APPLIED");out.addProperty("category","프로모션/가격");
        out.addProperty("confidence",anomaly?0.92:0.76);out.addProperty("engine",ENGINE);out.addProperty("current_anomaly",anomaly);
        var reasons=strings("문의에 할인 누락·혜택 미확인 또는 결제 단계의 가격 변화 단서가 있습니다.",
            "접수 화면의 행사 "+campaignId+"와 대상 상품 "+productId+"가 일치합니다.",
            "문의 접수 시점이 확인된 행사 기간 안에 있습니다.");
        reasons.add(anomaly?"확인된 행사 가격 "+expected+"원과 결제 견적 "+checkout+"원이 다릅니다.":
            "현재 결제 견적은 행사 가격 "+expected+"원과 같습니다. 같은 증상 신고를 연결하되 현재 장애로 단정하지 않습니다.");
        out.add("reasons",reasons);return out;
    }

    /** Reads actual eligibility/rate differences. A shared symptom alone never proves its cause. */
    static JsonObject analyze(JsonObject campaign,JsonObject pricing) {
        var out=new JsonObject();var facts=new JsonArray();var hypotheses=new JsonArray();var evidence=new JsonArray();
        out.add("facts",facts);out.add("hypotheses",hypotheses);out.add("evidence",evidence);
        out.addProperty("engine",ENGINE);out.addProperty("current_anomaly",false);
        out.addProperty("recommendation","행사 조건과 현재 할인 설정의 원본을 추가 확인한 뒤 담당자가 대응을 결정해 주세요.");
        if(campaign==null||pricing==null||text(campaign,"id").isBlank()||!campaign.has("products")
            ||!campaign.get("products").isJsonArray()||!pricing.has("eligible_products")||!pricing.get("eligible_products").isJsonArray()) {
            facts.add("분석에 필요한 행사 대상 목록 또는 현재 할인 설정이 없습니다.");return out;
        }
        final long version,advertisedRate,actualRate;
        try {
            version=number(pricing,"version");advertisedRate=number(campaign,"discount_percent");actualRate=number(pricing,"discount_percent");
            if(version<0||advertisedRate<0||advertisedRate>100||actualRate<0||actualRate>100)throw new IllegalArgumentException("할인 설정 범위 오류");
        } catch(RuntimeException invalid) { facts.add("현재 할인 설정의 버전 또는 할인율을 확인할 수 없습니다.");return out; }
        var eligible=new LinkedHashSet<String>();
        for(var id:pricing.getAsJsonArray("eligible_products")) {
            if(!id.isJsonPrimitive()||!id.getAsJsonPrimitive().isString()||id.getAsString().isBlank()) {
                facts.add("현재 할인 대상 상품 식별자를 확인할 수 없습니다.");return out;
            }
            eligible.add(id.getAsString());
        }
        String campaignId=text(campaign,"id");facts.add("행사 "+campaignId+"의 광고 할인율은 "+advertisedRate+"%, 현재 적용 설정 버전은 "+version+"입니다.");
        int missing=0;
        for(var raw:campaign.getAsJsonArray("products")) {
            if(!raw.isJsonObject()||text(raw.getAsJsonObject(),"id").isBlank()) {
                facts.add("행사 대상 상품의 식별자를 확인할 수 없습니다.");return out;
            }
            var item=raw.getAsJsonObject();String id=text(item,"id");
            if(!eligible.contains(id)) {
                missing++;facts.add("행사 대상 상품 "+id+"가 현재 할인 적용 대상 목록에 없습니다.");
                var proof=new JsonObject();proof.addProperty("source","pricing.eligible_products");proof.addProperty("pricing_version",version);
                proof.addProperty("campaign_id",campaignId);proof.addProperty("product_id",id);proof.addProperty("expected",true);proof.addProperty("observed",false);evidence.add(proof);
            }
        }
        boolean rateMismatch=actualRate!=advertisedRate;
        if(rateMismatch) {
            facts.add("행사 광고 할인율 "+advertisedRate+"%와 실제 설정 할인율 "+actualRate+"%가 다릅니다.");
            var proof=new JsonObject();proof.addProperty("source","pricing.discount_percent");proof.addProperty("pricing_version",version);
            proof.addProperty("expected",advertisedRate);proof.addProperty("observed",actualRate);evidence.add(proof);
        }
        boolean anomaly=missing>0||rateMismatch;out.addProperty("current_anomaly",anomaly);
        if(missing>0)hypotheses.add("행사 상품 중 "+missing+"개가 적용 목록에서 누락된 설정 차이가 할인 미적용의 원인일 수 있습니다.");
        if(rateMismatch)hypotheses.add("광고와 다른 할인율 설정이 결제 금액 차이의 원인일 수 있습니다.");
        if(!anomaly)facts.add("확인한 행사 상품 목록과 할인율에서 현재 설정 차이를 발견하지 못했습니다. 다른 원인은 추가 조사가 필요합니다.");
        out.addProperty("recommendation",anomaly?
            "담당자가 행사 대상·기간·할인율과 위 설정 차이를 확인하고, 일치하는 결제 전 상품에 행사 조건을 적용하는 규칙을 승인해 주세요. 승인 후 실제 견적을 다시 확인합니다.":
            "현재 확인된 설정은 행사 조건과 같습니다. 관련 문의에는 현재 견적을 다시 확인하고, 문제가 지속되면 새로운 근거로 재조사해 주세요.");
        return out;
    }
}
