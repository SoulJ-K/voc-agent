import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Host-only live semantic controls, separate from the 100 positive presentation inquiries. */
public final class TimesaleFastNegativeLiveProbe {
    private TimesaleFastNegativeLiveProbe() { }
    private static JsonObject report(String id,String body,String product,JsonObject campaign,JsonObject pricing) {
        var row=ResolutionWorkflow.json("id",id,"body",body,"product_id",product,"campaign_id",campaign.get("id").getAsString(),"received_at",Instant.now().toString());
        var quote=TimesaleRules.quote(campaign,pricing,product,Instant.now());var observation=new JsonObject();
        for(String key:List.of("campaign_id","product_id","expected_price","checkout_price","quoted_at","source_verified"))observation.add(key,quote.get(key).deepCopy());
        row.add("checkout_observation",observation);return row;
    }
    public static void main(String[] args)throws Exception {
        VocIntake.require(args.length==1,"실제 AI가 발견한 이슈와 승인 후 원본 자료 경로가 필요합니다.");
        var prior=TimesaleStateStore.read(Path.of(args[0]));var known=prior.getAsJsonArray("groups").deepCopy();
        String primary=prior.getAsJsonObject("issue").get("group_key").getAsString();
        Path run=WorkflowTest.scratch();var initial=TimesaleDemoService.initial(Instant.now());var campaign=initial.getAsJsonObject("campaign");
        var bodies=List.of("행사 상품 배송은 언제 시작하나요?","할인은 잘 적용됐는데 사이즈를 바꿀 수 있나요?","오늘 행사 할인율이 얼마인지 궁금합니다.","결제 금액은 맞는데 은행 인증 화면에서 멈췄어요.","할인은 정상이고 배송이 늦어서 문의해요.","할인 문구 글씨가 작아서 읽기가 어려워요.","최종 상품 금액은 맞아요. 배송비만 설명해 주세요.","다른 행사 쿠폰이 언제 끝나는지 알려주세요.","타임세일 적용은 됐고 색상을 변경하고 싶습니다.","할인된 금액으로 잘 샀는데 주문 주소를 바꿔야 해요.","니트 세탁 방법이 궁금해요.","바지 실측 사이즈를 알려주세요.","행사 방송이 자꾸 끊겨서 소리가 안 들려요.","장바구니에는 담기는데 제가 고른 사이즈 재고가 없네요.","행사 가격은 맞는데 수령 날짜가 언제인가요?","쿠폰을 받는 메뉴 위치를 알려주세요.","라이브 알림을 끄고 싶습니다.","결제 금액은 맞고 카드 혜택 문의입니다.","타임세일 상품 소재가 궁금합니다.","할인 반영은 정상인데 상품 사진이 보이지 않아요.");
        long incorrect=0;var results=new JsonArray();
        try(var connection=new CustomerIntakeConnection(run.resolve("actual-ai"),TimesaleAi.PROMPT,90)) {
            var ai=new TimesaleAi(connection,true);
            for(int offset=0;offset<bodies.size();offset+=8) {
                var inputs=new JsonArray();for(int i=offset;i<Math.min(offset+8,bodies.size());i++)inputs.add(report("negative-"+i,bodies.get(i),i%2==0?"TS-KNIT":"TS-DENIM",campaign,initial.getAsJsonObject("pricing")));
                var result=ai.classify(inputs,campaign,known);results.add(result);
                incorrect+=result.getAsJsonArray("assignments").asList().stream().filter(x->primary.equals(x.getAsJsonObject().get("group_key").getAsString())).count();
            }
            var followups=new JsonArray();var resolvedCampaign=prior.getAsJsonObject("campaign");var resolvedPricing=prior.getAsJsonObject("pricing");
            var followupBodies=List.of("아까 결제창에서 타임세일 할인이 빠져 정가로 보여서 문의 남깁니다.","행사 가격보다 마지막 상품 금액이 높게 나왔어요. 할인 적용이 안 된 건입니다.","할인 금액은 정상이에요. 배송이 언제 오는지만 알고 싶어요.","상품 금액은 맞고 니트 사이즈만 바꾸고 싶어요.");
            for(int i=0;i<followupBodies.size();i++)followups.add(report("after-fix-"+i,followupBodies.get(i),i%2==0?"TS-KNIT":"TS-DENIM",resolvedCampaign,resolvedPricing));
            var after=ai.classify(followups,resolvedCampaign,known);results.add(after);
            int linked=0;for(var raw:after.getAsJsonArray("assignments")) {
                var assignment=raw.getAsJsonObject();int index=Integer.parseInt(assignment.get("id").getAsString().substring("after-fix-".length()));boolean same=primary.equals(assignment.get("group_key").getAsString());
                if(index<2&&same)linked++;if(index>=2&&same)incorrect++;
            }
            var controls=new JsonObject();controls.add("results",results);WorkLifecycle.persist(run.resolve("classification-controls.json"),controls);
            var summary=ResolutionWorkflow.json("evidence",run.toString());summary.addProperty("unrelated_controls",20);summary.addProperty("after_fix_related",2);summary.addProperty("after_fix_unrelated",2);summary.addProperty("incorrect_primary_links",incorrect);summary.addProperty("correct_after_fix_links",linked);
            WorkLifecycle.persist(run.resolve("summary.json"),summary);System.out.println(summary);
            if(incorrect!=0||linked!=2)throw new AssertionError("Fast actual-AI semantic controls failed; inspect original responses.");
            System.out.println("PASS fast actual-AI separates unrelated questions and preserves issue identity after a verified price correction");
        }
    }
}
