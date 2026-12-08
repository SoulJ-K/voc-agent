import com.google.gson.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Pure synthetic pricing and policy functions; no network, payment or customer delivery. */
final class TimesaleRules {
    static final String MANAGER = "staff-timesale-manager";
    private static final long MAX_PRICE = 1_000_000_000_000L;
    private TimesaleRules() { }

    private record Product(String id, String name, long price) { }
    private record Campaign(String id, int rate, Instant starts, Instant ends, List<Product> products) {
        boolean active(Instant at) { return !at.isBefore(starts) && at.isBefore(ends); }
        Product product(String id) {
            return products.stream().filter(p -> p.id().equals(id)).findFirst()
                .orElseThrow(() -> invalid("행사 대상 상품이 아닙니다."));
        }
    }
    private record Pricing(int version, int rate, Set<String> eligible, boolean approved, Instant effective,Instant ends) {
        boolean effective(Instant at) { return approved && !at.isBefore(effective)&&at.isBefore(ends); }
    }

    /** verified checks the local quote outcome; it never asserts a real payment or external lookup. */
    static JsonObject quote(JsonObject campaign, JsonObject pricing, String productId, Instant at) {
        require(at != null, "조회 시각이 필요합니다.");
        Campaign c=campaign(campaign);
        Product p=c.product(productId);
        Pricing r=pricing(pricing,c);
        boolean during=c.active(at), approved=r.effective(at);
        boolean selected=r.eligible().contains(productId);
        int expectedRate=during ? (approved ? (selected?r.rate():0) : r.approved()&& !at.isBefore(r.ends())?0:c.rate()) : 0;
        // An approved rule is not applied before its effective time; draft settings reproduce the fault.
        int actualRate=during && r.eligible().contains(productId) && (!r.approved() || approved) ? r.rate() : 0;
        long expected=discounted(p.price(),expectedRate), actual=discounted(p.price(),actualRate);
        JsonObject result=new JsonObject();
        result.addProperty("product_id",p.id());result.addProperty("product_name",p.name());
        result.addProperty("campaign_id",c.id());result.addProperty("original_price",p.price());
        result.addProperty("advertised_price",discounted(p.price(),c.rate()));result.addProperty("expected_price",expected);result.addProperty("checkout_price",actual);
        result.addProperty("included",!r.approved()||selected);result.addProperty("comparison_basis",approved?(selected?"APPROVED_RULE":"OUTSIDE_APPROVED_SCOPE"):r.approved()&&!at.isBefore(r.ends())?"EXPIRED_RULE":"ADVERTISED");
        result.addProperty("discount_applied",actual < p.price());result.addProperty("verified",expected==actual&&(!r.approved()||during&&approved&&selected));
        result.addProperty("source_verified",true);result.addProperty("external_verified",false);
        result.addProperty("rule_version",r.version());result.addProperty("quoted_at",at.toString());
        result.addProperty("rule_active",during && approved&&selected);
        result.addProperty("reason",!during ? "행사 기간 밖이므로 원래 가격을 적용합니다." :
            r.approved() && !approved ? "승인 규칙의 유효기간 밖이므로 할인 적용을 확인할 수 없습니다." :
            approved&&!selected?"담당자가 승인한 상품 범위에서 제외되어 할인 적용·해결 확인을 진행하지 않습니다.":
            expected!=actual ? "행사 안내와 가상 결제 계산의 할인 금액이 일치하지 않습니다." :
            approved ? "현재 승인 규칙과 가상 결제 계산의 금액이 일치합니다." :
            "가상 결제 계산이 행사 안내 금액과 일치합니다. 회사 대응 규칙은 아직 승인되지 않았습니다.");
        return result;
    }

    static JsonObject reviewRule(JsonObject campaign,JsonObject pricing,int expectedVersion,JsonObject requested,Instant now){
        Campaign c=campaign(campaign);Pricing old=pricing(pricing,c);authorize(MANAGER,expectedVersion,old,now,c);
        require(requested.keySet().equals(Set.of("discount_percent","product_ids","ends_at")),"할인율·대상 상품·종료 시각만 수정할 수 있습니다.");
        int rate=integer(requested,"discount_percent",1,80);var selected=strings(requested,"product_ids");require(!selected.isEmpty()&&new HashSet<>(selected).size()==selected.size(),"대상 상품은 비어 있거나 중복될 수 없습니다.");for(String id:selected)c.product(id);
        Instant ends=instant(requested,"ends_at");require(ends.isAfter(now)&&!ends.isAfter(c.ends()),"종료 시각은 현재 이후이며 원래 행사 종료 이내여야 합니다.");
        var rule=new JsonObject();rule.addProperty("discount_percent",rate);rule.add("product_ids",VocIntake.JSON.toJsonTree(selected));rule.addProperty("starts_at","ON_APPROVAL");rule.addProperty("ends_at",ends.toString());return rule;
    }
    static JsonArray reviewPrices(JsonObject campaign,JsonObject rule){
        Campaign c=campaign(campaign);int rate=integer(rule,"discount_percent",1,80);var included=new HashSet<>(strings(rule,"product_ids"));var prices=new JsonArray();
        for(var p:c.products()){var row=ResolutionWorkflow.json("product_id",p.id(),"product_name",p.name());row.addProperty("original_price",p.price());row.addProperty("advertised_price",discounted(p.price(),c.rate()));row.addProperty("preview_price",included.contains(p.id())?discounted(p.price(),rate):p.price());row.addProperty("included",included.contains(p.id()));prices.add(row);}return prices;
    }
    static JsonObject approveReviewed(JsonObject campaign,JsonObject pricing,String actor,int expectedVersion,JsonObject reviewed,Instant now){
        require(MANAGER.equals(actor)&&"ON_APPROVAL".equals(string(reviewed,"starts_at")),"담당자 승인 즉시 적용하는 검토 규칙이 필요합니다.");var requested=reviewed.deepCopy();requested.remove("starts_at");var validated=reviewRule(campaign,pricing,expectedVersion,requested,now);
        Campaign c=campaign(campaign);Pricing old=pricing(pricing,c);var result=approved(c,pricing,old,integer(validated,"discount_percent",1,80),actor,now,"REVIEWED_APPROVAL");result.add("eligible_products",validated.get("product_ids").deepCopy());result.add("ends_at",validated.get("ends_at").deepCopy());return result;
    }

    /** Actor is provided by the trusted host, never read from a request payload. */
    static JsonObject approve(JsonObject campaign, JsonObject pricing, String actor, int expectedVersion, Instant now) {
        Campaign c=campaign(campaign);Pricing old=pricing(pricing,c);
        authorize(actor,expectedVersion,old,now,c);
        return approved(c,pricing,old,c.rate(),actor,now,"APPROVE");
    }

    /** A revision is a new human decision. Prior quote/result objects are not changed retroactively. */
    static JsonObject revise(JsonObject campaign, JsonObject pricing, String actor, int expectedVersion,
                             int discountPercent, Instant now) {
        Campaign c=campaign(campaign);Pricing old=pricing(pricing,c);
        authorize(actor,expectedVersion,old,now,c);
        require(old.effective(now),"현재 유효한 승인 규칙이 있어야 변경할 수 있습니다.");
        require(discountPercent>=1 && discountPercent<=80,"새 할인율은 1~80 사이의 정수여야 합니다.");
        var result=approved(c,pricing,old,discountPercent,actor,now,"REVISE");result.add("eligible_products",pricing.get("eligible_products").deepCopy());result.addProperty("ends_at",old.ends().toString());return result;
    }

    private static void authorize(String actor,int expectedVersion,Pricing old,Instant now,Campaign campaign) {
        require(MANAGER.equals(actor),"현재 행사 규칙 승인 권한이 필요합니다.");
        require(expectedVersion==old.version(),"규칙 버전이 바뀌었습니다. 최신 규칙을 확인해 주세요.");
        require(now!=null && campaign.active(now),"현재 행사 기간 안에서만 규칙을 승인하거나 변경할 수 있습니다.");
        require(old.version()<Integer.MAX_VALUE,"규칙 버전 한도에 도달했습니다.");
    }
    private static JsonObject approved(Campaign c,JsonObject original,Pricing old,int rate,String actor,Instant now,String decision) {
        JsonObject next=original.deepCopy();
        next.addProperty("campaign_id",c.id());next.addProperty("version",old.version()+1);
        JsonArray eligible=new JsonArray();c.products().forEach(p->eligible.add(p.id()));
        next.add("eligible_products",eligible);next.addProperty("discount_percent",rate);
        next.addProperty("status","ACTIVE");next.addProperty("approved_by",actor);
        next.addProperty("effective_at",now.toString());next.addProperty("decision",decision);
        next.addProperty("starts_at",now.toString());next.addProperty("ends_at",c.ends().toString());
        next.addProperty("previous_version",old.version());next.addProperty("synthetic",true);
        return next;
    }

    /** Only a verified same-campaign/product outcome under the current approved rule yields a draft. */
    static JsonObject resolution(JsonObject inquiry,JsonObject before,JsonObject after,JsonObject pricing) {
        String product=string(inquiry,"product_id"), campaign=string(inquiry,"campaign_id");
        string(inquiry,"id");
        require(campaign.equals(string(before,"campaign_id")) && campaign.equals(string(after,"campaign_id")) &&
            product.equals(string(before,"product_id")) && product.equals(string(after,"product_id")),
            "문의·전후 조회의 행사 또는 상품이 다릅니다.");
        require("ACTIVE".equals(string(pricing,"status")) && MANAGER.equals(string(pricing,"approved_by")),
            "현재 승인된 대응 규칙이 필요합니다.");
        int version=integer(pricing,"version",1,Integer.MAX_VALUE);
        require(version==integer(after,"rule_version",0,Integer.MAX_VALUE),"검증한 규칙과 현재 규칙 버전이 다릅니다.");
        if(pricing.has("campaign_id"))require(campaign.equals(string(pricing,"campaign_id")),"다른 행사의 규칙입니다.");
        require(contains(strings(pricing,"eligible_products"),product),"승인 규칙의 대상 상품이 아닙니다.");
        Instant quoted=instant(after,"quoted_at"), effective=instant(pricing,"effective_at");
        require(!quoted.isBefore(effective) && bool(after,"rule_active"),"현재 유효한 규칙으로 확인한 결과가 필요합니다.");
        if(pricing.has("ends_at"))require(quoted.isBefore(instant(pricing,"ends_at")),"승인 규칙 종료 이후에는 새 해결·답변을 준비하지 않습니다.");
        require(bool(after,"verified") && bool(after,"source_verified"),"할인 적용 결과가 아직 확인되지 않았습니다.");
        long expected=amount(after,"expected_price"), actual=amount(after,"checkout_price"), original=amount(after,"original_price");
        require(expected==actual && actual==discounted(original,integer(pricing,"discount_percent",1,80)),
            "현재 승인 규칙과 결제 계산 결과가 일치하지 않습니다.");
        require(original==amount(before,"original_price"),"확인 중 상품 원래 가격이 바뀌었습니다.");
        long previous=amount(before,"checkout_price");
        JsonObject result=new JsonObject();
        result.addProperty("inquiry_id",string(inquiry,"id"));
        result.addProperty("campaign_id",campaign);result.addProperty("product_id",product);
        result.addProperty("original_price",original);result.addProperty("checkout_price",actual);
        result.addProperty("expected_price",expected);
        if(after.has("advertised_price"))result.add("advertised_price",after.get("advertised_price").deepCopy());
        result.addProperty("comparison_basis","APPROVED_RULE");if(pricing.has("ends_at"))result.add("rule_ends_at",pricing.get("ends_at").deepCopy());
        result.addProperty("status","RESOLVED");result.addProperty("rule_version",version);
        result.addProperty("action",previous==actual ? "ALREADY_CORRECT" : "DISCOUNT_REAPPLIED");
        result.addProperty("customer_sent",false);result.addProperty("case_closed",false);
        result.addProperty("external_verified",false);result.addProperty("verified_at",quoted.toString());
        String productName=after.has("product_name")?string(after,"product_name"):"상품";
        result.addProperty("draft",String.format(Locale.KOREA,
            "문의하신 %s의 타임세일 할인 적용을 확인했습니다. 현재 할인 후 상품 금액은 %,d원입니다. " +
            "결제 전 최종 금액을 다시 확인해 주세요. 계속 다른 금액이 표시되면 해당 화면과 함께 알려 주세요.",productName,actual));
        JsonArray evidence=new JsonArray();
        evidence.add("행사 "+campaign+" · 상품 "+product+"의 전후 계산을 대조했습니다.");
        evidence.add(String.format(Locale.KOREA,"변경 전 %,d원 → 현재 %,d원 · 기대 금액 %,d원",previous,actual,expected));
        evidence.add("현재 승인 규칙 "+version+"번 · 승인자 "+MANAGER+" · 적용 시각 "+effective);
        evidence.add("가상 할인 계산의 결과이며 실제 결제·환불·고객 발송 확인이 아닙니다.");
        result.add("evidence",evidence);
        return result;
    }

    private static Campaign campaign(JsonObject source) {
        String id=string(source,"id");string(source,"title");
        int rate=integer(source,"discount_percent",1,80);
        Instant starts=instant(source,"starts_at"), ends=instant(source,"ends_at");
        require(starts.isBefore(ends),"행사 시작과 종료 시각이 올바르지 않습니다.");
        JsonArray rows=array(source,"products");
        require(!rows.isEmpty() && rows.size()<=1000,"행사 상품 목록 범위를 확인해 주세요.");
        List<Product> products=new ArrayList<>();Set<String> ids=new HashSet<>();
        for(JsonElement row:rows) {
            require(row.isJsonObject(),"행사 상품 형식을 확인해 주세요.");JsonObject p=row.getAsJsonObject();
            String product=string(p,"id"), name=string(p,"name");long price=amount(p,"price");
            require(price>0 && ids.add(product),"행사 상품 가격 또는 중복 식별자를 확인해 주세요.");
            if(p.has("advertised_price"))require(amount(p,"advertised_price")==discounted(price,rate),"행사 안내 가격과 할인율이 일치하지 않습니다.");
            products.add(new Product(product,name,price));
        }
        return new Campaign(id,rate,starts,ends,List.copyOf(products));
    }
    private static Pricing pricing(JsonObject source,Campaign c) {
        int version=integer(source,"version",0,Integer.MAX_VALUE), rate=integer(source,"discount_percent",0,80);
        List<String> raw=strings(source,"eligible_products");Set<String> eligible=new HashSet<>();
        require(raw.size()<=1000,"가상 할인 대상 한도를 확인해 주세요.");
        for(String id:raw) {c.product(id);require(eligible.add(id),"할인 대상 상품이 중복됐습니다.");}
        if(source.has("campaign_id"))require(c.id().equals(string(source,"campaign_id")),"다른 행사의 할인 설정입니다.");
        boolean approved="ACTIVE".equals(string(source,"status"));
        Instant effective=Instant.MIN;
        if(approved) {
            require(version>0 && rate>0 && MANAGER.equals(string(source,"approved_by")),"승인된 행사 규칙의 권한과 버전을 확인해 주세요.");
            effective=instant(source,"effective_at");
        }
        Instant ends=source.has("ends_at")?instant(source,"ends_at"):c.ends();require(!ends.isAfter(c.ends())&&(!approved||ends.isAfter(effective)),"승인 규칙의 종료 시각이 행사 범위를 벗어났습니다.");
        return new Pricing(version,rate,Set.copyOf(eligible),approved,effective,ends);
    }
    private static long discounted(long amount,int percent) {
        require(amount>=0 && amount<=MAX_PRICE && percent>=0 && percent<=80,"가상 할인 계산 범위를 확인해 주세요.");
        return Math.multiplyExact(amount,100L-percent)/100L;
    }
    private static JsonElement field(JsonObject source,String key) {
        require(source!=null && source.has(key) && !source.get(key).isJsonNull(),"필수 할인 자료 항목이 없습니다.");return source.get(key);
    }
    private static String string(JsonObject source,String key) {
        JsonElement value=field(source,key);
        require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && !value.getAsString().isBlank(),"할인 자료의 문자열 형식을 확인해 주세요.");
        return value.getAsString();
    }
    private static long number(JsonObject source,String key) {
        JsonElement value=field(source,key);
        require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber(),"할인 자료의 정수 형식을 확인해 주세요.");
        try {return new BigDecimal(value.getAsString()).longValueExact();}
        catch(ArithmeticException|NumberFormatException malformed){throw invalid("할인 자료에는 정수만 사용할 수 있습니다.");}
    }
    private static int integer(JsonObject source,String key,int min,int max) {
        long value=number(source,key);require(value>=min && value<=max,"할인 자료의 정수 범위를 확인해 주세요.");return (int)value;
    }
    private static long amount(JsonObject source,String key) {
        long value=number(source,key);require(value>=0 && value<=MAX_PRICE,"가격은 허용 범위의 정수 원 단위여야 합니다.");return value;
    }
    private static JsonArray array(JsonObject source,String key) {
        JsonElement value=field(source,key);require(value.isJsonArray(),"할인 자료의 목록 형식을 확인해 주세요.");return value.getAsJsonArray();
    }
    private static List<String> strings(JsonObject source,String key) {
        List<String> result=new ArrayList<>();
        for(JsonElement value:array(source,key)) {
            require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && !value.getAsString().isBlank(),"할인 대상 식별자 형식을 확인해 주세요.");
            result.add(value.getAsString());
        }
        return result;
    }
    private static boolean bool(JsonObject source,String key) {
        JsonElement value=field(source,key);require(value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean(),"확인 결과의 참·거짓 형식을 확인해 주세요.");return value.getAsBoolean();
    }
    private static Instant instant(JsonObject source,String key) {
        try {return Instant.parse(string(source,key));}
        catch(java.time.format.DateTimeParseException malformed){throw invalid("할인 자료의 시각 형식을 확인해 주세요.");}
    }
    private static boolean contains(List<String> values,String value) {return values.contains(value);}
    private static void require(boolean okay,String reason) {if(!okay)throw invalid(reason);}
    private static IllegalArgumentException invalid(String reason) {return new IllegalArgumentException(reason);}
}
