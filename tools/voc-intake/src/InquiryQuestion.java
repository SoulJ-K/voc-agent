import com.google.gson.*;
import java.util.*;

/** Answers from the selected review's saved observations. No source or model calls. */
final class InquiryQuestion {
    private static boolean mentions(String question,String... words) {
        for(String word:words) if(question.contains(word)) return true;
        return false;
    }
    private static String normalize(JsonObject item) {
        return VocIntake.string(item,"message").toLowerCase(Locale.ROOT).replaceAll("\\s+","");
    }
    private static boolean next(String q) {
        return mentions(q,"뭘","뭐부터","무엇","어디서","어디를","어딜","어떤걸","어떤걸봐","봐야","어떻게","해야","할일","다음","뭐해","뭐보","뭐봐");
    }
    static boolean asksDecisionAuthority(JsonObject item) {
        String q=normalize(item);
        return mentions(q,"맘대로","마음대로","임의로","정해도","결정해도","바꿔도","바꿔도되","재량","승인권","결정권","누가승인","누가결정","누가정하","누가정해","누구승인","권한이있","권한있");
    }
    static String screenSource(JsonObject report,JsonObject item) {
        if(asksDecisionAuthority(item)) return "이 문의의 화면 검토 요청 · 담당 역할과 허용된 작업";
        return "점포 주문 목록 조회 · "+time(report.getAsJsonObject("display_response"));
    }
    private static boolean unsupported(String q) {
        return mentions(q,"날씨","배송","도착","예정","예상","내일","며칠","택배","배달","언제쯤","언제까지","전화번호","연락처","주소","영업시간","담당자이름","비밀번호");
    }
    private static final String UNKNOWN="이 문의에 저장된 기록으로는 질문하신 내용을 확인할 수 없습니다.";
    private static String result(Set<String> facts) {return facts.isEmpty()?UNKNOWN:String.join("\n",facts);}
    private static String label(String state) {
        return switch(state){case "PAID"->"결제 완료";case "FULFILLED"->"처리 완료";default->state;};
    }
    static String screen(JsonObject report,JsonObject item) {
        String q=normalize(item);
        if(unsupported(q)) return UNKNOWN;
        if(asksDecisionAuthority(item)) return "이 문의에서 맡으신 일은 목록 조건 확인과 결과 보고입니다. 표시 기준을 정하거나 바꿀 권한은 확인되지 않았습니다. 기존 기준이 없거나 변경이 필요하면 해당 기준의 승인 담당자에게 검토를 요청해 주세요.";
        JsonObject response=report.getAsJsonObject("display_response"),data=response.getAsJsonObject("data");
        JsonObject facts=report.getAsJsonObject("visibility").getAsJsonObject("facts");
        Set<String> answer=new LinkedHashSet<>();
        boolean role=mentions(q,"누가","담당","왜제가","누구");
        boolean policy=mentions(q,"정책","권한","허용","승인");
        boolean filter=mentions(q,"필터","조건","안보","안떠","안나와","보이지","빠졌","안나","목록","막혔","왜확인");
        boolean receipt=mentions(q,"접수","전송","전달","재송신","다시보내","다시보낼","다시보냈","주문받","받았");
        JsonObject payment=report.getAsJsonObject("visibility").getAsJsonObject("verification").getAsJsonObject("origins").getAsJsonObject("payment");
        if(mentions(q,"금액","얼마","통화")) answer.add("결제 기록에 남은 금액은 "+payment.get("amount").getAsBigDecimal().toPlainString()+" "+VocIntake.string(payment,"currency")+"입니다.");
        if(mentions(q,"환불")) answer.add(NextAction.bool(payment,"refunded")?"확인 당시 환불된 결제였습니다.":"확인 당시 이 결제에는 환불 표시가 없었습니다.");
        if(mentions(q,"접수번호","접수증")) answer.add("이 주문의 점포 접수번호는 "+VocIntake.string(data.getAsJsonObject("backend_anchor"),"receipt_id")+"입니다.");
        else if(receipt) answer.add(NextAction.bool(facts,"accepted")?"점포 기록에서 이 주문의 접수를 확인했습니다.":"조회 당시 점포 기록에는 접수가 없었습니다.");
        if(NextAction.bool(facts,"accepted") && mentions(q,"다시보내","다시보낼","재전송해야","다시넣"))
            answer.add("이미 접수된 주문이므로 다시 보낼 필요가 없습니다.");
        if(mentions(q,"주문번호","어떤주문")) answer.add("확인한 주문은 "+VocIntake.string(facts,"order_id")+"입니다.");
        if(mentions(q,"점포번호","어느점포","어떤점포")) answer.add("확인한 점포는 "+VocIntake.string(facts,"store_id")+"입니다.");
        if(mentions(q,"언제확인","조회시각","조회시간","몇시","확인시각","확인한시간")) answer.add("점포 화면을 확인한 시각은 "+time(response)+"입니다.");
        if(mentions(q,"결제됐","결제성공","결제완료","결제상태") && "SUCCEEDED".equals(VocIntake.string(facts,"payment_status"))) answer.add("확인 당시 결제는 완료된 상태였습니다.");
        if(!mentions(q,"얼마","금액","환불","취소","바꾼사람","누가바꿨","누가설정") && (filter || next(q) && answer.isEmpty() && !policy || role && !receipt)) {
            if("FILTER_EXCLUSION_CONFIRMED".equals(VocIntake.string(report.getAsJsonObject("analysis"),"diagnostic_code"))) {
                String status=label(VocIntake.string(data.getAsJsonObject("model"),"status"));
                answer.add("점포 주문 목록의 상태 필터에서 ‘"+status+"’ 주문이 빠져 있습니다.");
                if(next(q)||role) answer.add((role?"화면 검토 담당자가 확인할 항목입니다. ":"")+"이 점포의 승인된 표시 기준에서 ‘"+status+"’ 주문을 어떻게 다루는지 확인해 주세요. 기준이 없거나 변경이 필요하면 정책 승인 담당자에게 검토를 요청해 주세요.");
            } else answer.add(VocIntake.string(report.getAsJsonObject("analysis"),"explanation"));
        }
        if(policy) answer.add("이 화면에서 맡을 수 있는 일은 목록 조건을 검토하고 결과를 보고하는 것입니다. 주문 전송이나 필터 변경에는 별도 권한이 필요합니다.");
        return result(answer);
    }
    static String time(JsonObject response) {
        return java.time.Instant.parse(VocIntake.string(response,"observed_at")).atZone(java.time.ZoneId.of("Asia/Seoul"))
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm (한국 시간)"));
    }
    static String payment(JsonObject request,JsonObject item) {
        String q=normalize(item);
        if(unsupported(q)) return UNKNOWN;
        JsonObject proof=request.getAsJsonObject("latest_verification");
        JsonObject obs=proof==null?request.getAsJsonObject("observations"):proof.getAsJsonObject("observations");
        JsonObject order=ReviewLedger.response(obs,"get_order"),pay=ReviewLedger.response(obs,"get_payment"),shop=ReviewLedger.response(obs,"get_merchant_status");
        Set<String> answer=new LinkedHashSet<>();
        boolean money=mentions(q,"얼마","금액","가격","돈","금전");
        boolean currency=mentions(q,"통화","달러","원화","화폐");
        boolean why=mentions(q,"왜","차이","불일치","뭐가달라","막혔");
        boolean role=mentions(q,"담당","누가","누구");
        if(mentions(q,"이중","중복결제","두번")) return "이 문의에는 한 건의 결제 기록만 연결돼 있어, 다른 청구가 있었는지는 확인할 수 없습니다.";
        if(mentions(q,"환불","취소")) {
            if(!"FOUND".equals(VocIntake.string(pay,"status"))) return UNKNOWN;
            boolean refund=q.contains("환불");
            if(mentions(q,"권한","가능","해줘","할수")) return "결제 검토 담당자는 환불이나 취소를 실행할 수 없습니다.";
            return "저장된 결제 기록에는 "+(refund?"환불":"취소")+" 표시가 "+(NextAction.bool(pay.getAsJsonObject("data"),refund?"refunded":"cancelled")?"있습니다.":"없습니다.");
        }
        if(mentions(q,"접수","보이지","목록") && "FOUND".equals(VocIntake.string(shop,"status"))) {
            JsonObject d=shop.getAsJsonObject("data");
            answer.add(NextAction.bool(d,"accepted")?"점포 기록에서 이 주문의 접수를 확인했습니다.":"조회 당시 점포의 접수 내역에는 이 주문이 없었습니다.");
            if(mentions(q,"보이","목록")) answer.add(NextAction.bool(d,"visible")?"점포 목록에 표시됐습니다.":"점포 목록에는 표시되지 않았습니다.");
        }
        if(mentions(q,"주문번호","어떤주문")) answer.add("확인한 주문은 "+VocIntake.string(request.getAsJsonObject("workflow_policy"),"order_id")+"입니다.");
        if(mentions(q,"언제확인","몇시","조회시간","확인시각")) answer.add("결제 기록을 확인한 시각은 "+time(pay)+"입니다.");
        if(mentions(q,"권한","정책","허용","승인")) answer.add("결제 담당자는 차이가 난 항목을 확인하고 결과를 보고할 수 있습니다. 이 보고가 환불이나 추가 결제를 승인하지는 않습니다.");
        if(role && !mentions(q,"고객","주문자","고친","바꾼")) answer.add("결제 검토 담당자가 이 문의의 결제 기록을 확인합니다.");
        if("FOUND".equals(VocIntake.string(order,"status")) && "FOUND".equals(VocIntake.string(pay,"status"))) {
            JsonObject o=order.getAsJsonObject("data"),p=pay.getAsJsonObject("data");
            if(money || currency || (why || next(q)) && answer.isEmpty()) {
                answer.add("주문 기록은 "+o.get("amount").getAsBigDecimal().toPlainString()+" "+VocIntake.string(o,"currency")+", 결제 기록은 "+p.get("amount").getAsBigDecimal().toPlainString()+" "+VocIntake.string(p,"currency")+"입니다.");
                if(why && !next(q)) answer.add("이 값만으로 차이가 생긴 원인까지 확인할 수는 없습니다.");
                if(next(q)) answer.add(VocIntake.string(ReviewLedger.findItem(request,VocIntake.string(item,"item_id")),"question"));
            } else if(mentions(q,"결제됐","결제상태","결제성공") && "SUCCEEDED".equals(VocIntake.string(p,"status"))) answer.add("확인 당시 결제는 완료된 상태였습니다.");
        }
        return result(answer);
    }
}
