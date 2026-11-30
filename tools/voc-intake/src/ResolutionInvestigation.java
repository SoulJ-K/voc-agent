import com.google.gson.*;
import java.time.*;
import java.util.*;

/** Tool implementations behind a case-scoped server lookup. Model output never supplies a source key. */
final class ResolutionInvestigation {
    private final ResolutionSources sources;
    private final JsonObject row;
    private final Map<String, Lookup> observations = new LinkedHashMap<>();
    private final Set<String> queries = new HashSet<>();

    record Lookup(String id, ResolutionAgent.Step step, String argument, String status, String source,
                  String finding, String proof, List<String> options, JsonObject binding) {
        boolean verified() { return status.equals("VERIFIED"); }

        Set<ResolutionCompletion.Need> confirms() {
            if (!verified()) return Set.of();
            return switch (step) {
                case SEARCH_OWN_ORDER -> Set.of(ResolutionCompletion.Need.ORDER_RECORD);
                case READ_PICKUP -> Set.of(ResolutionCompletion.Need.ORDER_RECORD, ResolutionCompletion.Need.PICKUP_STOCK);
                case READ_SHIPMENT -> Set.of(ResolutionCompletion.Need.ORDER_RECORD, ResolutionCompletion.Need.SHIPMENT_STATUS);
                case READ_REFUND -> Set.of(ResolutionCompletion.Need.REFUND_BREAKDOWN);
                case READ_PRODUCT_SPEC -> Set.of(ResolutionCompletion.Need.valueOf(ResolutionProduct.Attribute.valueOf(argument).need));
                case READ_POLICY -> Set.of(ResolutionCompletion.Need.valueOf(argument));
                case SEARCH_OWN_CHECKOUT -> {
                    if (!NextAction.bool(binding,"episode_linked")) yield Set.of();
                    var result = EnumSet.of(ResolutionCompletion.Need.CHECKOUT_AUTHENTICATION,
                        ResolutionCompletion.Need.PAYMENT_CAPTURE, ResolutionCompletion.Need.CHECKOUT_ORDER_LINK);
                    var gateway = binding.getAsJsonObject("gateway");
                    if (Set.of(new JsonPrimitive("AUTHORIZED"),new JsonPrimitive("NOT_AUTHORIZED"),new JsonPrimitive("DECLINED"))
                        .contains(gateway.has("authorization") ? gateway.get("authorization") : JsonNull.INSTANCE))
                        result.add(ResolutionCompletion.Need.CARD_AUTHORIZATION);
                    yield result;
                }
                default -> Set.of();
            };
        }

        JsonObject publicObservation() {
            var result = ResolutionWorkflow.json("id", id, "tool", step.name(), "status", status,
                "source", source, "finding", finding);
            result.add("options", VocIntake.JSON.toJsonTree(options));
            result.add("confirms", VocIntake.JSON.toJsonTree(confirms().stream().map(Enum::name).sorted().toList()));
            return result;
        }
    }

    ResolutionInvestigation(ResolutionSources sources, JsonObject row) { this.sources = sources; this.row = row; }

    private static String value(JsonObject object, String key) { return VocIntake.string(object, key); }

    JsonArray context() {
        var result = new JsonArray();
        for (var lookup : observations.values()) result.add(lookup.publicObservation());
        return result;
    }

    Lookup observe(ResolutionAgent.Decision decision) throws Exception {
        VocIntake.require(!row.has("crm_subject"), "Salesforce 문의에는 별도 가상 업무 원본을 사용할 수 없습니다");
        VocIntake.require(queries.add(decision.step().name() + ":" + decision.argument()), "같은 조회를 반복했습니다");
        String id = "O" + (observations.size() + 1);
        Lookup result = read(id, decision.step(), decision.argument());
        observations.put(id, result);
        return result;
    }

    JsonArray assess(Collection<Lookup> observed) {
        Map<ResolutionCompletion.Need,List<String>> evidence = new EnumMap<>(ResolutionCompletion.Need.class);
        for (Lookup item : observed)
            for (var need : item.confirms()) evidence.computeIfAbsent(need,key -> new ArrayList<>()).add(item.id());
        return ResolutionCompletion.compare(row,evidence);
    }

    JsonArray assess() { return assess(observations.values()); }

    boolean tried(ResolutionAgent.Decision decision) {
        return queries.contains(decision.step().name() + ":" + decision.argument());
    }

    List<Lookup> references(ResolutionAgent.Decision decision) {
        List<Lookup> cited = decision.evidence().stream().map(observations::get).toList();
        VocIntake.require(cited.stream().allMatch(Objects::nonNull), "조회하지 않은 관측을 인용했습니다");
        return cited;
    }

    List<Lookup> select(ResolutionAgent.Decision decision, List<Lookup> cited) {
        String option = decision.step().name() + ":" + decision.argument();
        if (cited.stream().noneMatch(o -> o.options().contains(option))) {
            boolean noSource = cited.isEmpty() && observations.isEmpty() && decision.details() != null;
            VocIntake.require(noSource && (decision.step() == ResolutionAgent.Step.HANDOFF ||
                decision.step() == ResolutionAgent.Step.ASK && ResolutionAgent.reportedQuestion(decision.argument())),
                "해당 근거로 선택할 수 있는 행동이 아닙니다");
        }
        if (decision.step() != ResolutionAgent.Step.HANDOFF && decision.step() != ResolutionAgent.Step.ASK)
            VocIntake.require(cited.stream().allMatch(Lookup::verified), "미확인 결과를 확정 근거로 사용할 수 없습니다");
        return cited;
    }

    Lookup basis(ResolutionAgent.Decision decision, List<Lookup> cited) {
        String option = decision.step().name() + ":" + decision.argument();
        return cited.stream().filter(o -> o.options().contains(option)).findFirst().orElseThrow();
    }

    void revalidate(Lookup original) throws Exception {
        var current = read(original.id(), original.step(), original.argument());
        VocIntake.require(current.verified() && original.proof().equals(current.proof())
            && original.options().equals(current.options()), "최신 원본이 조회 당시 근거와 다릅니다");
    }

    static boolean accountRequired(ResolutionAgent.Step step) {
        return Set.of(ResolutionAgent.Step.SEARCH_OWN_ORDER,ResolutionAgent.Step.READ_PICKUP,
            ResolutionAgent.Step.READ_SHIPMENT,ResolutionAgent.Step.READ_REFUND,ResolutionAgent.Step.SEARCH_OWN_CHECKOUT).contains(step);
    }

    private Lookup product(String id,ResolutionAgent.Step step,String arg) throws Exception {
        var catalog=new ResolutionProduct(sources);
        var attribute=ResolutionProduct.Attribute.valueOf(arg);
        var context=ResolutionProduct.origin(row);
        if(!ResolutionProduct.hasSelection(row))
            return missing(id,step,arg,"NO_MATCH",source(step,arg),"서버가 확인한 상품과 옵션 선택이 없습니다.",team(step,arg));
        var spec=catalog.confirmed(row,attribute);
        if(spec!=null) {
            var answer=ResolutionProduct.answer(row,attribute,spec);
            return verified(id,step,arg,value(answer,"answer")+" 원본 "+value(answer,"document")+" · "
                +value(answer,"version")+" · "+value(answer,"reference"),spec,"DRAFT:NONE");
        }
        var partial=catalog.readSpec(row,attribute,false);
        String detail=partial==null?"공식 사양 항목이 없습니다." :
            "공식 자료 "+value(partial,"document")+" · "+value(partial,"version")+" · "+value(partial,"reference")+
            (partial.has("value")&&!partial.get("value").isJsonNull()?"의 표기 값 "+partial.get("value").getAsString()+
                (partial.has("unit")&&!partial.get("unit").isJsonNull()?" "+partial.get("unit").getAsString():""):"")+
            ". 단위·측정 대상 기준을 확인하지 못했습니다.";
        return missing(id,step,arg,"INCOMPLETE",source(step,arg),value(context,"product")+" · "+value(context,"option")
            +" · "+attribute.label+" — "+detail,team(step,arg));
    }

    private Lookup read(String id, ResolutionAgent.Step step, String argument) throws Exception {
        try {
            VocIntake.require(!value(row,"customer").startsWith("guest:") || !accountRequired(step),
                "비로그인에는 계정 조회 권한이 없습니다");
            return switch (step) {
                case SEARCH_OWN_ORDER -> order(id, step, argument);
                case READ_PICKUP -> pickup(id, step, argument, boundOrder());
                case READ_SHIPMENT -> shipment(id, step, argument, boundOrder());
                case READ_REFUND -> refund(id, step, argument);
                case READ_PRODUCT_SPEC -> product(id,step,argument);
                case READ_POLICY -> policy(id, step, argument);
                case SEARCH_OWN_CHECKOUT -> checkout(id, step, argument);
                default -> throw new IllegalArgumentException("읽기 작업만 실행 가능");
            };
        } catch (java.io.IOException | IllegalArgumentException | IllegalStateException | DateTimeException failure) {
            return missing(id, step, argument, "UNAVAILABLE", source(step, argument),
                "현재 원본을 읽거나 기존 문의와 연결하지 못했습니다.", team(step, argument));
        }
    }

    private static String source(ResolutionAgent.Step step, String argument) {
        return switch (step) {
            case SEARCH_OWN_ORDER -> "주문 원본";
            case READ_PICKUP -> "주문·매장 접수·재고 원본";
            case READ_SHIPMENT -> "배송사 원본·위치 조회 정책";
            case READ_REFUND -> "반품 정산·결제 환불 원본";
            case READ_PRODUCT_SPEC -> "선택 옵션 공식 상품 원본";
            case READ_POLICY -> argument.equals("RETURN_POLICY") ? "반품 정책 원본" : "결제 정책 원본";
            case SEARCH_OWN_CHECKOUT -> "결제 시도·별도 결제사 인증·연결 주문 원본";
            default -> throw new IllegalArgumentException("조회 도구 필요");
        };
    }

    private static ResolutionAgent.Team team(ResolutionAgent.Step step, String argument) {
        return switch (step) {
            case READ_PICKUP -> ResolutionAgent.Team.STORE_OPERATIONS;
            case READ_SHIPMENT -> ResolutionAgent.Team.SHIPPING;
            case READ_PRODUCT_SPEC -> ResolutionAgent.Team.PRODUCT;
            case READ_REFUND, SEARCH_OWN_CHECKOUT -> ResolutionAgent.Team.PAYMENT;
            case READ_POLICY -> argument.equals("PAYMENT_GUIDANCE") ? ResolutionAgent.Team.PAYMENT : ResolutionAgent.Team.ORDER;
            default -> ResolutionAgent.Team.ORDER;
        };
    }

    private Lookup missing(String id, ResolutionAgent.Step step, String arg, String status, String source, String note,
                           ResolutionAgent.Team team, String... more) {
        var options = new ArrayList<>(List.of("HANDOFF:" + team));
        if (!row.has("answer")) options.addAll(List.of(more));
        return new Lookup(id, step, arg, status, source, note, "", List.copyOf(options), new JsonObject());
    }

    private Lookup verified(String id, ResolutionAgent.Step step, String arg, String note,
                            JsonObject binding, String... more) {
        var options = new ArrayList<>(List.of("HANDOFF:" + team(step, arg)));
        options.addAll(List.of(more));
        return new Lookup(id, step, arg, "VERIFIED", source(step, arg), note,
            VocInboxRunner.digest(binding), List.copyOf(options), binding);
    }

    static List<JsonObject> matchingOrders(ResolutionSources sources, JsonObject row, ResolutionSources.Search search) throws Exception {
        if (!row.has("answer")) return search.orders();
        var reply = row.getAsJsonObject("answer");
        String field = value(reply, "field"), given = value(reply, "value");
        if (!Set.of("order_reference", "size", "item", "store").contains(field)) return search.orders();
        if (field.equals("order_reference") && search.orders().isEmpty()) {
            var exact = sources.ownOrder(value(row, "customer"), given);
            return exact == null ? List.of() : List.of(exact);
        }
        String key = field.equals("order_reference") ? "id" : field;
        return search.orders().stream().filter(order -> ResolutionSources.normal(value(order, key))
            .equals(ResolutionSources.normal(given))).toList();
    }

    private ResolutionSources.Search search() throws Exception {
        return orderSearch(sources,row);
    }

    static ResolutionSources.Search orderSearch(ResolutionSources sources,JsonObject row) throws Exception {
        var context=ResolutionProduct.origin(row);
        if (context.has("order_id")) {
            var order=sources.ownOrder(value(row,"customer"),value(context,"order_id"));
            VocIntake.require(order!=null,"접수 당시 소유한 주문의 현재 읽기 권한이 필요합니다");
            return new ResolutionSources.Search(List.of(order),List.of("서버가 확인한 본인 주문 상세"));
        }
        return sources.search(value(row,"customer"),value(row,"body"),Instant.parse(value(row,"received_at")));
    }

    private Lookup order(String id, ResolutionAgent.Step step, String arg) throws Exception {
        var search = search();
        var candidates = matchingOrders(sources, row, search);
        String note = "본인 주문 원본 검색 단서 " + search.clues() + ", 후보 " + search.orders().size() + "건"
            + (row.has("answer") ? ", 답변 대조 후 " + candidates.size() + "건." : ".");
        if (candidates.size() == 1) {
            var order = candidates.getFirst();
            return verified(id, step, arg, note + " 관련 매장 또는 배송 원본을 이어서 조회할 수 있습니다.", order);
        }
        if (candidates.isEmpty()) {
            // Multiple contradictory clues do not justify discarding them in favor of an identifier alone.
            boolean contradictory = search.clues().stream().anyMatch(c -> c.startsWith("서로 다른") || c.startsWith("금액을"));
            return missing(id, step, arg, "NO_MATCH", source(step, arg), note,
                ResolutionAgent.Team.ORDER, contradictory ? new String[0] : new String[]{"ASK:order_reference"});
        }
        List<String> fields = List.of("size", "item", "store").stream().filter(key ->
            candidates.stream().map(order -> value(order, key)).distinct().count() > 1).toList();
        return missing(id, step, arg, "AMBIGUOUS", source(step, arg), note, ResolutionAgent.Team.ORDER,
            fields.stream().map(key -> "ASK:" + key).toArray(String[]::new));
    }

    private JsonObject boundOrder() throws Exception {
        var order = observations.values().stream()
            .filter(o -> o.step() == ResolutionAgent.Step.SEARCH_OWN_ORDER && o.verified()).findFirst().orElseThrow(
                () -> new IllegalArgumentException("본인 주문을 한 건으로 확인해야 합니다"));
        revalidate(order);
        return order.binding();
    }

    private Lookup pickup(String id, ResolutionAgent.Step step, String arg, JsonObject order) throws Exception {
        var pickup = sources.pickup(value(order, "id"));
        if (pickup == null || !value(order, "payment").equals("APPROVED") ||
            List.of("store", "item", "size").stream().anyMatch(key -> !order.get(key).equals(pickup.get(key))))
            return missing(id, step, arg, "CONFLICT", source(step, arg), "결제 승인과 해당 주문의 매장 원본을 함께 확인하지 못했습니다.", team(step, arg));
        var policy = sources.policy("PICKUP");
        int stock = WorkLedger.integer(pickup, "available_stock");
        boolean reserved = NextAction.bool(pickup, "reserved");
        Instant earliest = Instant.parse(value(pickup, "earliest_at"));
        var binding = new JsonObject();
        binding.add("order", order);
        binding.add("pickup", pickup);
        binding.add("policy", policy == null ? JsonNull.INSTANCE : policy);
        String note = "주문 결제 승인, 재고 원본 " + stock + "개, 해당 주문 확보 " + (reserved ? "확인" : "미확인")
            + ", 전산상 가능 시각 " + ResolutionWorkflow.displayTime(earliest) + ", 매장 접수증 "
            + value(pickup, "store_receipt") + ", 픽업 목록 표시 " + (NextAction.bool(pickup, "pickup_visible") ? "확인" : "미확인") + ".";
        return verified(id, step, arg, note, binding,
            policy != null && stock >= 0 && (reserved || stock > 0) && !earliest.atZone(ResolutionSources.SEOUL).toLocalDate()
                .isAfter(Instant.parse(value(row, "received_at")).atZone(ResolutionSources.SEOUL).toLocalDate())
                ? new String[]{"REQUEST_STORE:NONE"} : new String[0]);
    }

    private Lookup shipment(String id, ResolutionAgent.Step step, String arg, JsonObject order) throws Exception {
        var shipment = sources.shipment(value(order, "id"));
        if (shipment == null) return missing(id, step, arg, "NO_MATCH", source(step, arg), "본인 주문의 배송 기록을 찾지 못했습니다.", team(step, arg));
        var policy = sources.policy("SHIPPING");
        String status = value(shipment, "status");
        VocIntake.string(shipment, "tracking");
        var binding = new JsonObject();
        binding.add("order", order);
        binding.add("shipment", shipment);
        binding.add("policy", policy == null ? JsonNull.INSTANCE : policy);
        String option = policy == null ? "" : switch (status) {
            case "IN_TRANSIT" -> "DRAFT:NONE";
            case "OVERDUE" -> NextAction.bool(policy, "allow_trace") ? "REQUEST_CARRIER_TRACE:NONE" : "";
            default -> "";
        };
        return verified(id, step, arg, "배송사 상태 " + status + ".", binding, option.isEmpty() ? new String[0] : new String[]{option});
    }

    private Lookup policy(String id, ResolutionAgent.Step step, String arg) throws Exception {
        var policy = sources.policy(arg);
        return policy == null ? missing(id, step, arg, "NO_MATCH", source(step, arg), "일반 정책 원본을 찾지 못했습니다.", team(step, arg)) :
            verified(id, step, arg, "일반 정책 " + value(policy, "version") + " · " + value(policy, "guidance"), policy, "DRAFT:NONE");
    }

    private Lookup refund(String id, ResolutionAgent.Step step, String arg) throws Exception {
        var matches = sources.refunds(value(row, "customer"), value(row, "body"), Instant.parse(value(row, "received_at")));
        if (matches.size() != 1) return missing(id, step, arg, matches.isEmpty() ? "NO_MATCH" : "AMBIGUOUS",
            source(step, arg), "본인 반품 후보 " + matches.size() + "건. 상품과 환불일로 한 건을 특정하지 못했습니다.", team(step, arg));
        var invoice = matches.getFirst();
        var payment = sources.refundPayment(value(invoice, "refund_id"));
        String explanation = ResolutionWorkflow.refundExplanation(invoice, payment);
        if (explanation == null) return missing(id, step, arg, "CONFLICT", source(step, arg),
            "반품 계산과 결제 환불 원본 일치를 확인하지 못했습니다.", team(step, arg));
        var policy = sources.policy("REFUND_READ");
        var binding = new JsonObject();
        binding.add("invoice", invoice);
        binding.add("payment", payment);
        binding.add("policy", policy == null ? JsonNull.INSTANCE : policy);
        return verified(id, step, arg, explanation, binding, policy != null ? new String[]{"DRAFT:NONE"} : new String[0]);
    }

    private Lookup checkout(String id, ResolutionAgent.Step step, String arg) throws Exception {
        String period = row.has("answer") && value(row.getAsJsonObject("answer"), "field").equals("attempt_period")
            ? value(row.getAsJsonObject("answer"), "value") : null;
        var candidates = sources.checkouts(value(row, "customer"), value(row, "body"), Instant.parse(value(row, "received_at")), period);
        if (candidates.size() != 1) return missing(id, step, arg, candidates.isEmpty() ? "NO_MATCH" : "AMBIGUOUS",
            source(step, arg), "최근 48시간의 본인 결제 시도 후보 " + candidates.size() + "건.", team(step, arg),
            candidates.size() > 1 ? new String[]{"ASK:attempt_period"} : new String[0]);
        var attempt = candidates.getFirst();
        boolean episodeLinked = period != null || ResolutionSources.hasCheckoutClues(value(row,"body"));
        var gateway = sources.gateway(value(attempt, "attempt_id"));
        if (gateway == null) return missing(id, step, arg, "NO_MATCH", source(step, arg),
            "본인 결제 시도 1건과 별도 결제사 승인 결과를 함께 확인하지 못했습니다.", team(step, arg));
        if (!attempt.get("amount").equals(gateway.get("amount")) || !attempt.get("currency").equals(gateway.get("currency")))
            return missing(id, step, arg, "CONFLICT", source(step, arg), "결제 시도와 결제사 기록의 금액 또는 통화가 다릅니다.", team(step, arg));
        String auth = value(gateway, "authentication");
        String captured = value(gateway, "capture");
        var orders = sources.ordersByCheckout(value(row, "customer"), value(attempt, "attempt_id"));
        var binding = new JsonObject();
        binding.add("attempt", attempt);
        binding.add("gateway", gateway);
        binding.add("orders", VocIntake.JSON.toJsonTree(orders));
        binding.addProperty("episode_linked",episodeLinked);
        return verified(id, step, arg, "본인 결제 시도 1건. 별도 결제사의 인증 상태 " + auth
            + ", 매입 상태 " + captured + ", 해당 시도에 연결된 본인 주문 " + orders.size() + "건. "
            + (episodeLinked ? "산출된 단서로 문의 시도를 연결했습니다." : "최근 후보일 뿐 문의 사건과의 동일성은 확인되지 않았습니다."), binding,
            !episodeLinked && !row.has("answer") ? new String[]{"ASK:attempt_period"} :
            episodeLinked && auth.equals("CHALLENGE_TIMEOUT") && captured.equals("NOT_CAPTURED") && orders.isEmpty()
                ? new String[]{"DRAFT:NONE"} : new String[0]);
    }
}
