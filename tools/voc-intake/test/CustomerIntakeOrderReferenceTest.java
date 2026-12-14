import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Captured-output replay and boundary tests; no external AI or CRM calls. */
public final class CustomerIntakeOrderReferenceTest {
    private static final String ORIGINAL="지난번에 같은 플리스 재킷을 사이즈 다르게 두 벌 샀어요. 먼저 온 건 소매 박음질이 풀려 있어서 같은 사이즈로 교환하고 싶고, 나머지 하나는 아직 안 왔어요. 주문번호는 모르겠고 둘 다 같은 날 샀어요.";
    private static final String CLARIFICATION="결제 시각은 기억나지 않아요. 주문은 두 건 다 주문내역에 있어요. 먼저 받은 건 L 사이즈이고 아직 못 받은 건 S 사이즈예요.";
    private static final ResolutionWorkflow.Actor CUSTOMER=new ResolutionWorkflow.Actor("customer-verified","고객","가상 고객","customer-verified",null);

    private static JsonObject obj(String... values) {return ResolutionWorkflow.json(values);}
    private static void check(boolean ok,String name) {WorkflowTest.require(ok,name);}
    private static String text(JsonObject value,String key) {return value.get(key).getAsString();}
    private static JsonObject fixtureResponse(int turn) throws Exception {
        Path file=Path.of(System.getProperty("voc.root",".")).resolve("tools/voc-intake/test/fixtures/intake-recording/response-"+turn+".json");
        return VocIntake.parseObject(Files.readString(file));
    }
    private static CustomerIntake intake(ResolutionAgent.Model model) throws Exception {
        Path root=ResolutionPortalTest.fixture();
        JsonObject original=VocInboxRunner.read(root.resolve("systems/orders.json"));
        JsonObject example=original.getAsJsonArray("records").get(0).getAsJsonObject();
        JsonArray orders=new JsonArray();
        for(String size:List.of("L","S")) {
            var row=example.deepCopy();row.addProperty("id","REC-FLEECE-"+size);
            row.addProperty("customer",CUSTOMER.customer());row.addProperty("size",size);orders.add(row);
        }
        original.add("records",orders);Files.writeString(root.resolve("systems/orders.json"),original.toString());
        var sources=new ResolutionSources(root.resolve("systems"));
        return new CustomerIntake(sources,new ResolutionProduct(sources),new ResolutionAgent.Adapter(ResolutionAgent.FIXED,model));
    }
    private static JsonObject start(CustomerIntake intake,String id,String original) throws Exception {
        return intake.preview(CUSTOMER,obj("submission_id",id,"body",original));
    }
    private static JsonObject next(CustomerIntake intake,String id,String original,JsonObject previous,String action,String answer) throws Exception {
        return intake.preview(CUSTOMER,obj("submission_id",id,"body",original,"revision",text(previous,"revision"),"action",action,"answer",answer));
    }
    private static void safeReady(JsonObject review,String name) {
        check(!review.get("ready").getAsBoolean() || review.get("fallback").getAsBoolean() || !text(review,"summary").isBlank(),name);
    }
    private static void recordedConversation() throws Exception {
        var first=fixtureResponse(1);var second=fixtureResponse(2);var calls=new AtomicInteger();
        var intake=intake(input->{int turn=calls.incrementAndGet();check(turn<=2,"relation confirmation must reuse captured continuation");return (turn==1?first:second).deepCopy();});
        String id=UUID.randomUUID().toString();var review=start(intake,id,ORIGINAL);
        check(text(review,"stage").equals("QUESTION") && review.getAsJsonArray("candidates").size()==2,"unknown number preserves owned order choices");
        check(!text(review,"question").contains("결제 시각")&&!review.get("fallback").getAsBoolean(),"unknown number is not unknown order creation");
        review=next(intake,id,ORIGINAL,review,"answer",CLARIFICATION);
        check(text(review,"stage").equals("RELATION")&&review.getAsJsonArray("relationships").size()==2&&!review.get("ready").getAsBoolean(),"actual RELATION output is shown, not empty ready");
        review=next(intake,id,ORIGINAL,review,"accept_relation","");
        check(text(review,"stage").equals("QUESTION")&&text(review,"question").contains("S 사이즈")&&calls.get()==2,"missing request follows confirmed relations without extra model call");
        safeReady(review,"captured response readiness");
    }
    private static void unresolvedCreation() throws Exception {
        String original="주문번호가 안 왔고 카드에 같은 거래가 잡혔어요. 배송도 확인해 주세요.";
        var intake=intake(input->CustomerIntakeTest.decision("ORDER","기존 주문을 선택해 주세요",original));
        String id=UUID.randomUUID().toString();var review=start(intake,id,original);
        check(text(review,"question").contains("결제 시각")&&review.getAsJsonArray("candidates").isEmpty(),"unconfirmed creation must not select an unrelated order");
        review=next(intake,id,original,review,"answer","오늘 오후 3시 10분이요.");
        check(review.get("ready").getAsBoolean()&&review.get("fallback").getAsBoolean()&&review.getAsJsonArray("candidates").isEmpty(),"invalid order decision becomes explicit raw review");
        safeReady(review,"uncertain creation cannot silently return empty summary");
        String skipped=UUID.randomUUID().toString();var skip=start(intake,skipped,original);
        skip=next(intake,skipped,original,skip,"skip","");
        check(skip.get("fallback").getAsBoolean()&&skip.getAsJsonArray("candidates").isEmpty(),"unknown/skip never invents an existing order");
    }
    private static void clarifiedCreation() throws Exception {
        String original="플리스 재킷 주문이 됐는지 모르겠어요. 배송도 확인해 주세요.";
        var intake=intake(input->CustomerIntakeTest.decision("ORDER","플리스 주문을 선택해 주세요",original));
        String id=UUID.randomUUID().toString();var review=start(intake,id,original);
        review=next(intake,id,original,review,"answer","확인해 보니 주문내역에 있어요. 번호는 기억나지 않아요.");
        check(text(review,"stage").equals("QUESTION")&&review.getAsJsonArray("candidates").size()==2,"later order-existence clarification restores owned choices");
        String uncertainAgain=UUID.randomUUID().toString();String body="플리스 주문내역에 있어요. 그런데 주문이 생성된 건지 모르겠어요.";
        var checkAgain=start(intake,uncertainAgain,body);
        check(checkAgain.getAsJsonArray("candidates").isEmpty(),"later uncertainty must not be hidden by an earlier existence phrase");
    }
    private static void summaryBoundaries() throws Exception {
        String original="플리스 배송 상태를 확인해 주세요.";
        var repeat=intake(input->CustomerIntakeTest.decision("ASK","어느 화면인가요?",original));
        String id=UUID.randomUUID().toString();var review=start(repeat,id,original);
        review=next(repeat,id,original,review,"answer","주문 화면이에요.");
        check(review.get("fallback").getAsBoolean(),"repeated question cannot become a blank normal summary");
        var calls=new AtomicInteger();var limit=intake(input->CustomerIntakeTest.decision("ASK","확인 항목 "+calls.incrementAndGet()+"를 알려 주세요.",original));
        id=UUID.randomUUID().toString();review=start(limit,id,original);
        for(int i=0;i<4;i++)review=next(limit,id,original,review,"answer","확인했습니다 "+i);
        check(review.get("fallback").getAsBoolean(),"ignored forced-review request must not produce a blank normal summary");
        safeReady(review,"question budget readiness");
        var ready=intake(input->CustomerIntakeTest.decision("READY","",original));
        id=UUID.randomUUID().toString();review=start(ready,id,original);
        check(text(review,"stage").equals("EXTRA")&&!text(review,"summary").isBlank(),"valid grounded summary keeps optional extra step");
        review=next(ready,id,original,review,"skip","");
        check(review.get("ready").getAsBoolean()&&!review.get("fallback").getAsBoolean()&&!text(review,"summary").isBlank(),"valid normal final summary preserved");
        var direct=next(ready,id,original,review,"direct","");
        check(direct.get("ready").getAsBoolean()&&direct.get("fallback").getAsBoolean()&&text(direct,"mode").equals("DIRECT"),"explicit original-text registration preserved");
    }
    static void run() throws Exception {
        recordedConversation();unresolvedCreation();clarifiedCreation();summaryBoundaries();
        System.out.println("CustomerIntakeOrderReferenceTest PASS (captured replay/synthetic only)");
    }
    public static void main(String[] args) throws Exception {run();}
}
