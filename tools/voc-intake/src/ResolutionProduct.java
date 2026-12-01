import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Validates the storefront entry and reads scoped simulated product sources. */
final class ResolutionProduct {
    enum Attribute {
        WEIGHT("무게","PRODUCT_WEIGHT"), MATERIAL("소재","PRODUCT_MATERIAL"),
        DIMENSIONS("치수","PRODUCT_DIMENSIONS"), CAPACITY("용량","PRODUCT_CAPACITY"), CARE("관리 방법","PRODUCT_CARE");
        final String label, need;
        Attribute(String label, String need) { this.label=label; this.need=need; }
        static Attribute fromNeed(String need) {
            return Arrays.stream(values()).filter(a -> a.need.equals(need)).findFirst().orElse(null);
        }
    }

    private final ResolutionSources sources;
    ResolutionProduct(ResolutionSources sources) { this.sources=sources; }
    private static String text(JsonObject row,String key) { return VocIntake.string(row,key); }

    private JsonArray products() throws Exception {
        Path file=sources.directory.resolve("product-catalog.json");
        VocInboxRunner.noLinks(file);
        return Files.exists(file,LinkOption.NOFOLLOW_LINKS)?sources.records("product-catalog.json"):new JsonArray();
    }

    private JsonObject select(String product,String option) throws Exception {
        JsonObject result=null;
        for (JsonElement raw:products()) {
            JsonObject record=VocIntake.object(raw);
            if (!text(record,"product_id").equals(product) || !text(record,"option_id").equals(option)) continue;
            VocIntake.require(result==null,"공개 상품 선택 옵션 중복");
            result=record;
        }
        VocIntake.require(result!=null,"현재 공개된 상품과 선택 옵션 범위 필요");
        return result;
    }

    private static JsonObject context(String type,JsonObject option) {
        return ResolutionWorkflow.json("entry",type,"product_id",text(option,"product_id"),"option_id",text(option,"option_id"),
            "product",text(option,"product"),"option",text(option,"option"),"catalog_version",text(option,"version"));
    }

    JsonArray entries(ResolutionWorkflow.Actor actor) throws Exception {
        JsonArray publicEntries=new JsonArray(), visibleSpecs=new JsonArray();
        try {
            Path file=sources.directory.resolve("product-official-spec.json");
            VocInboxRunner.noLinks(file);
            if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) visibleSpecs=sources.records("product-official-spec.json");
        } catch(java.io.IOException | IllegalArgumentException unavailable) {
            // Storefront choices stay available if the separate specification source is down.
        }
        for (JsonElement raw:products()) {
            JsonObject row=VocIntake.object(raw);
            var entry=context("PRODUCT_DETAIL",row);
            entry.addProperty("ref","product:"+text(row,"product_id")+":"+text(row,"option_id"));
            JsonArray displayed=new JsonArray();
            for (JsonElement rawSpec:visibleSpecs) {
                JsonObject spec=VocIntake.object(rawSpec);
                if (!row.get("product_id").equals(spec.get("product_id")) || !row.get("option_id").equals(spec.get("option_id")) ||
                    !spec.has("value") || spec.get("value").isJsonNull() || !spec.has("unit") || spec.get("unit").isJsonNull()) continue;
                Attribute attribute=Attribute.valueOf(text(spec,"attribute"));
                String unit=text(spec,"unit");
                displayed.add(attribute.label+" "+text(spec,"value")+(unit.equals("표기")?"":" "+unit));
            }
            entry.add("displayed_specs",displayed);
            publicEntries.add(entry);
        }
        if (!actor.isGuest()) for (JsonObject order:sources.ownedOrders(actor.customer())) {
            var entry=ResolutionWorkflow.json("entry","ORDER_DETAIL","ref","order:"+text(order,"id"),
                "order_id",text(order,"id"),"product",text(order,"item"),"option",text(order,"size"));
            publicEntries.add(entry);
        }
        return publicEntries;
    }

    JsonObject bind(ResolutionWorkflow.Actor actor,String ref) throws Exception {
        if (ref.isEmpty()) return ResolutionWorkflow.json("entry",actor.isGuest()?"GUEST":"ACCOUNT");
        String[] tokens=ref.split(":",-1);
        if (tokens.length==3 && tokens[0].equals("product") &&
            tokens[1].matches("[a-z0-9-]{1,45}") && tokens[2].matches("[a-z0-9-]{1,45}"))
            return context("PRODUCT_DETAIL",select(tokens[1],tokens[2]));
        VocIntake.require(tokens.length==2 && tokens[0].equals("order") && !actor.isGuest(),"이 화면에서는 해당 주문 맥락을 사용할 수 없습니다");
        JsonObject order=sources.ownOrder(actor.customer(),tokens[1]);
        VocIntake.require(order!=null,"현재 계정의 주문 상세가 필요합니다");
        JsonObject result=order.has("product_id")&&order.has("option_id")
            ?context("ORDER_DETAIL",select(text(order,"product_id"),text(order,"option_id")))
            :ResolutionWorkflow.json("entry","ORDER_DETAIL","product",text(order,"item"),"option",text(order,"size"));
        result.addProperty("order_id",text(order,"id"));
        return result;
    }

    static JsonObject origin(JsonObject row) {
        return row.has("origin_context")?row.getAsJsonObject("origin_context"):new JsonObject();
    }

    static JsonObject safeOrigin(JsonObject row) {
        JsonObject original=origin(row), view=new JsonObject();
        if ("SALESFORCE_CASE".equals(original.has("entry")?original.get("entry").getAsString():"")) return original.deepCopy();
        for (String key:List.of("entry","product","option","catalog_version"))
            if(original.has(key)) view.add(key,original.get(key));
        return view;
    }

    static boolean hasSelection(JsonObject row) {return origin(row).has("product_id");}

    JsonObject readSpec(JsonObject row,Attribute attr,boolean approved) throws Exception {
        JsonObject context=origin(row);
        if (!context.has("product_id")) return null;
        String product=text(context,"product_id"), option=text(context,"option_id");
        select(product,option); // Reconfirm the option is still part of the authorised catalogue.
        String file=approved?"product-team-reference.json":"product-official-spec.json";
        Path path=sources.directory.resolve(file);
        VocInboxRunner.noLinks(path);
        if (Files.notExists(path,LinkOption.NOFOLLOW_LINKS)) return null;
        JsonObject found=null;
        for (JsonElement raw:sources.records(file)) {
            JsonObject record=VocIntake.object(raw);
            if (!text(record,"product_id").equals(product) || !text(record,"option_id").equals(option)
                || !text(record,"attribute").equals(attr.name())) continue;
            VocIntake.require(found==null,"동일 상품·옵션·항목 원본이 중복되었습니다");
            found=record;
        }
        return found;
    }

    static boolean complete(JsonObject spec) {
        if (spec==null) return false;
        for (String key:List.of("value","unit","basis","version","reference","document"))
            if (!spec.has(key) || spec.get(key).isJsonNull() || spec.get(key).getAsString().isBlank()) return false;
        return true;
    }

    JsonObject independent(JsonObject row,Attribute attribute) throws Exception {
        var spec=readSpec(row,attribute,true);
        if (!complete(spec)) return null;
        var published=readSpec(row,attribute,false);
        if (published!=null) for (String key:List.of("value","unit","basis")) {
            if (published.has(key)&&!published.get(key).isJsonNull()&&!published.get(key).getAsString().isBlank() &&
                !published.get(key).equals(spec.get(key))) return null;
        }
        return spec;
    }

    JsonObject confirmed(JsonObject row,Attribute attribute) throws Exception {
        var publicSpec=readSpec(row,attribute,false);
        if (!row.has("product_reports") || !row.getAsJsonObject("product_reports").has(attribute.name()))
            return complete(publicSpec)?publicSpec:null;
        JsonObject report=row.getAsJsonObject("product_reports").getAsJsonObject(attribute.name());
        JsonObject independent=independent(row,attribute);
        return independent!=null && text(report,"fingerprint").equals(VocInboxRunner.digest(independent)) ?independent:null;
    }

    static JsonObject answer(JsonObject row,Attribute attribute,JsonObject spec) {
        var ctx=origin(row);
        String description=text(ctx,"product")+" "+text(ctx,"option")+" 옵션의 공식 사양은 "+attribute.label+" "+
            text(spec,"value")+(text(spec,"unit").equals("표기")?"":" "+text(spec,"unit"))+"입니다. 적용 기준은 "+text(spec,"basis")+"입니다.";
        return ResolutionWorkflow.json("answer",description,"attribute",attribute.label,"basis",text(spec,"basis"),
            "document",text(spec,"document"),"version",text(spec,"version"),"reference",text(spec,"reference"));
    }
}
