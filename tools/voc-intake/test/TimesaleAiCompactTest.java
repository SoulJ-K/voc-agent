import com.google.gson.*;
import java.lang.reflect.*;
import java.util.*;

/** Synthetic transport contract checks, never calls an actual model. */
public final class TimesaleAiCompactTest {
    private static int passed;
    private static JsonObject obj(String json){return JsonParser.parseString(json).getAsJsonObject();}
    private static JsonArray arr(String json){return JsonParser.parseString(json).getAsJsonArray();}
    private static void check(boolean ok,String reason){if(!ok)throw new AssertionError(reason);}
    private static JsonObject campaign(){return obj("{\"id\":\"C-8\",\"title\":\"가상 라이브 행사\",\"starts_at\":\"2026-12-08T00:00:00Z\",\"ends_at\":\"2026-12-09T00:00:00Z\",\"discount_percent\":30,\"products\":[{\"id\":\"P-A\",\"name\":\"가상 니트\",\"price\":40000,\"advertised_price\":28000}]}");}
    private static JsonArray reports(int count){var all=new JsonArray();for(int i=0;i<count;i++){
        var r=obj("{\"id\":\"00000000-0000-0000-0000-000000000000\",\"body\":\"장바구니에서는 할인인데 마지막에 정가예요.\",\"product_id\":\"P-A\",\"campaign_id\":\"C-8\",\"received_at\":\"2026-12-08T00:01:00Z\"}");
        r.addProperty("id",new UUID(0,i+1).toString());all.add(r);}return all;}
    private static TimesaleAi engine(ResolutionAgent.Model model,boolean compact)throws Exception {
        return (TimesaleAi)Class.forName("TimesaleAi").getDeclaredConstructor(ResolutionAgent.Model.class,boolean.class).newInstance(model,compact);
    }
    private static JsonObject canonical(JsonObject input){
        var r=obj("{\"groups\":[{\"group_key\":\"checkout-topic\",\"title\":\"결제 단계 가격 문제\",\"summary\":\"장바구니와 결제 화면의 가격 차이 신고\"}],\"assignments\":[]}");
        for(var raw:input.getAsJsonArray("reports")){var a=new JsonObject();a.add("id",raw.getAsJsonObject().get("id").deepCopy());a.addProperty("group_key","checkout-topic");a.addProperty("category","행사 가격");a.addProperty("reason","마지막 결제 단계에서 행사 혜택이 보이지 않는 신고입니다.");a.addProperty("quote","마지막에 정가예요");r.getAsJsonArray("assignments").add(a);}return r;
    }
    private static JsonObject tuples(JsonObject input){
        var r=obj("{\"groups\":[[\"checkout-topic\",\"결제 단계 가격 문제\",\"장바구니와 결제 화면의 가격 차이 신고\"]],\"assignments\":[]}");
        for(var raw:input.getAsJsonArray("reports")){var a=new JsonArray();a.add(raw.getAsJsonObject().get("id").deepCopy());a.add("checkout-topic");a.add("행사 가격");a.add("마지막 결제 단계에서 행사 혜택이 보이지 않는 신고입니다.");a.add("마지막에 정가예요");r.getAsJsonArray("assignments").add(a);}return r;
    }
    private static void mappingAndWireProof()throws Exception {
        var originals=reports(8);var before=originals.deepCopy();JsonObject[] sent={null},received={null};
        var result=engine(input->{sent[0]=input.deepCopy();check(input.get("wire_format").getAsString().equals("COMPACT_TUPLE_V1"),"explicit compact wire contract");
            check(!input.toString().contains(originals.get(0).getAsJsonObject().get("id").getAsString()),"long original UUID stays outside model input");
            var r=tuples(input);Collections.reverse(r.getAsJsonArray("assignments").asList());received[0]=r.deepCopy();return r;
        },true).classify(originals,campaign(),new JsonArray());
        check(originals.equals(before),"original reports unchanged");
        var ids=new HashSet<String>();for(var raw:result.getAsJsonArray("assignments"))ids.add(raw.getAsJsonObject().get("id").getAsString());
        for(var raw:originals)check(ids.contains(raw.getAsJsonObject().get("id").getAsString()),"every source UUID restored after reordered tuple response");
        var trace=result.getAsJsonObject("wire_trace");check(trace.get("input_fingerprint").getAsString().equals(VocInboxRunner.digest(sent[0])),"wire input proof matches actual model input");
        check(trace.get("output_fingerprint").getAsString().equals(VocInboxRunner.digest(received[0])),"wire output proof matches actual model output");
        check(result.get("request_fingerprint").equals(trace.get("input_fingerprint")),"provider receipt input identity remains directly linkable");
        var map=new JsonObject();map.add("ids",trace.getAsJsonArray("id_map").deepCopy());check(trace.get("id_map_fingerprint").getAsString().equals(VocInboxRunner.digest(map)),"mapping hash independently reproducible");
        for(int i=0;i<8;i++){var item=trace.getAsJsonArray("id_map").get(i).getAsJsonObject();check(item.get("id").equals(originals.get(i).getAsJsonObject().get("id")),"short wire id links to exact original");check(item.get("wire_id").equals(sent[0].getAsJsonArray("reports").get(i).getAsJsonObject().get("id")),"mapping is actual wire id");}
        passed++;System.out.println("PASS compact semantic decisions preserve original ids, quotes and independently reproducible wire proofs");
    }
    private static void malformedTuplesNeverBecomeAssignments()throws Exception {
        for(int mode=0;mode<5;mode++){final int selected=mode;boolean failed=false;try{
            engine(input->{var r=tuples(input);var rows=r.getAsJsonArray("assignments");var first=rows.get(0).getAsJsonArray();
                if(selected==0)first.set(0,new JsonPrimitive("r999"));if(selected==1)rows.set(1,first.deepCopy());
                if(selected==2)first.set(4,new JsonPrimitive("없는 원문 인용"));if(selected==3)first.remove(4);if(selected==4)first.set(1,new JsonPrimitive("undeclared-topic"));return r;
            },true).classify(reports(2),campaign(),new JsonArray());
        }catch(IllegalArgumentException expected){failed=true;}check(failed,"compact ids, tuple shape, exact quote and group identity are validated: "+mode);}
        passed++;System.out.println("PASS malformed compact identities, rows, citations and undeclared groups are rejected without fallback");
    }
    private static void smallerWireAndCanonicalCompatibility()throws Exception {
        JsonObject[] compactInput={null},compactOutput={null},legacyInput={null},legacyOutput={null};
        var compact=engine(input->{compactInput[0]=input.deepCopy();compactOutput[0]=tuples(input);return compactOutput[0];},true).classify(reports(8),campaign(),new JsonArray());
        var legacy=engine(input->{legacyInput[0]=input.deepCopy();legacyOutput[0]=canonical(input);return legacyOutput[0];},false).classify(reports(8),campaign(),new JsonArray());
        check(compactOutput[0].toString().length()*100<legacyOutput[0].toString().length()*80,"actual compact model output is at least 20 percent smaller for same explanations");
        check(compactInput[0].toString().length()<legacyInput[0].toString().length(),"actual short-id request is smaller");
        check(compact.getAsJsonArray("assignments").size()==legacy.getAsJsonArray("assignments").size(),"same validated output schema");
        check(legacy.getAsJsonObject("wire_trace").get("format").getAsString().equals("CANONICAL_JSON"),"explicit old transport format");
        var compatible=engine(TimesaleAiCompactTest::canonical,true).classify(reports(2),campaign(),new JsonArray());check(compatible.getAsJsonArray("assignments").size()==2,"well-formed canonical model response remains compatible with short ids");
        passed++;System.out.println("PASS smaller real wire payloads and canonical response compatibility without changing the model or evidence schema");
    }
    public static void main(String[] args)throws Exception {mappingAndWireProof();malformedTuplesNeverBecomeAssignments();smallerWireAndCanonicalCompatibility();System.out.println("RESULT passed="+passed+" failed=0");}
}
