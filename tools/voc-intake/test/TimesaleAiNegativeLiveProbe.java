import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Separate actual-AI negative controls; never mixed into the user's 100-case demonstration. */
public final class TimesaleAiNegativeLiveProbe {
    public static void main(String[] args)throws Exception {
        Path run=WorkflowTest.scratch();var initial=TimesaleDemoService.initial(Instant.now());var campaign=initial.getAsJsonObject("campaign");
        Path prior=Path.of(args[0]);var known=VocInboxRunner.read(prior).getAsJsonArray("groups");String primary=known.get(0).getAsJsonObject().get("group_key").getAsString();
        var controls=List.of("행사 상품 배송은 언제 시작하나요?","할인은 잘 적용됐는데 사이즈를 바꿀 수 있나요?","오늘 행사 할인율이 얼마인지 궁금합니다.","결제 금액은 맞는데 은행 인증 화면에서 멈췄어요.","할인은 정상이고 배송이 늦어서 문의해요.","할인 문구 글씨가 작아서 읽기가 어려워요.","최종 상품 금액은 맞아요. 배송비만 설명해 주세요.","다른 행사 쿠폰이 언제 끝나는지 알려주세요.","타임세일 적용은 됐고 색상을 변경하고 싶습니다.","할인된 금액으로 잘 샀는데 주문 주소를 바꿔야 해요.","니트 세탁 방법이 궁금해요.","바지 실측 사이즈를 알려주세요.","행사 방송이 자꾸 끊겨서 소리가 안 들려요.","장바구니에는 담기는데 제가 고른 사이즈 재고가 없네요.","행사 가격은 맞는데 수령 날짜가 언제인가요?","쿠폰을 받는 메뉴 위치를 알려주세요.","라이브 알림을 끄고 싶습니다.","결제 금액은 맞고 카드 혜택 문의입니다.","타임세일 상품 소재가 궁금합니다.","할인 반영은 정상인데 상품 사진이 보이지 않아요.");
        var reports=new JsonArray();int i=0;
        for(String body:controls) {
            String product=(++i)%2==0?"TS-KNIT":"TS-DENIM";
            var report=ResolutionWorkflow.json("id","negative-"+i,"body",body,"product_id",product,"campaign_id","TS-WINTER","received_at",Instant.now().toString());
            var quote=TimesaleRules.quote(campaign,initial.getAsJsonObject("pricing"),product,Instant.now());var observation=new JsonObject();
            for(String field:List.of("campaign_id","product_id","expected_price","checkout_price","quoted_at","source_verified"))observation.add(field,quote.get(field).deepCopy());
            report.add("checkout_observation",observation);reports.add(report);
        }
        try(var connection=new CustomerIntakeConnection(run.resolve("actual-ai"),TimesaleAi.PROMPT,90)) {
            var result=new TimesaleAi(connection).classify(reports,campaign,known);WorkLifecycle.persist(run.resolve("negative-classification.json"),result);
            long wrong=result.getAsJsonArray("assignments").asList().stream().filter(e->e.getAsJsonObject().get("group_key").getAsString().equals(primary)).count();
            System.out.println(ResolutionWorkflow.json("evidence",run.toString(),"controls",String.valueOf(controls.size()),"incorrect_primary_links",String.valueOf(wrong)));
            if(wrong!=0)throw new AssertionError("actual AI grouped an unrelated control into the existing price issue");
            System.out.println("PASS actual AI separate negative controls");
        }
    }
}
