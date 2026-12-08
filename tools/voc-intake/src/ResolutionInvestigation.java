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
                case READ_PAYMENT_RECONCILIATION -> Set.of(ResolutionCompletion.Need.PAYMENT_RECONCILIATION);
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
            ResolutionAgent.Step.READ_SHIPMENT,ResolutionAgent.Step.READ_REFUND,ResolutionAgent.Step.SEARCH_OWN_CHECKOUT,
            ResolutionAgent.Step.READ_PAYMENT_RECONCILIATION).contains(step);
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
            if (row.has("crm_subject") && accountRequired(step))
                VocIntake.require(salesforceOwner(sources, row), "Salesforce 연결의 현재 소유권을 확인해야 합니다");
            return switch (step) {
                case SEARCH_OWN_ORDER -> order(id, step, argument);
                case READ_PICKUP -> pickup(id, step, argument, boundOrder());
                case READ_SHIPMENT -> shipment(id, step, argument, boundOrder());
                case READ_REFUND -> refund(id, step, argument);
                case READ_PRODUCT_SPEC -> product(id,step,argument);
                case READ_POLICY -> policy(id, step, argument);
                case READ_CASE_RECORDS -> caseRecords(id,step,argument);
                case SEARCH_OWN_CHECKOUT -> checkout(id, step, argument);
                case READ_PAYMENT_RECONCILIATION -> reconcile(sources, row, id, step, argument);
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
            case READ_PAYMENT_RECONCILIATION -> "주문 금액·별도 결제 원본";
            case READ_PRODUCT_SPEC -> "선택 옵션 공식 상품 원본";
            case READ_POLICY -> argument.equals("RETURN_POLICY") ? "반품 정책 원본" : "결제 정책 원본";
            case READ_CASE_RECORDS -> "Salesforce 문의 연결 원본 · 장애 로그·처리 절차·주문·상품";
            case SEARCH_OWN_CHECKOUT -> "결제 시도·별도 결제사 인증·연결 주문 원본";
            default -> throw new IllegalArgumentException("조회 도구 필요");
        };
    }

    private static ResolutionAgent.Team team(ResolutionAgent.Step step, String argument) {
        return switch (step) {
            case READ_PICKUP -> ResolutionAgent.Team.STORE_OPERATIONS;
            case READ_SHIPMENT -> ResolutionAgent.Team.SHIPPING;
            case READ_PRODUCT_SPEC -> ResolutionAgent.Team.PRODUCT;
            case READ_REFUND, SEARCH_OWN_CHECKOUT, READ_PAYMENT_RECONCILIATION -> ResolutionAgent.Team.PAYMENT;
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

    private Lookup caseRecords(String id,ResolutionAgent.Step step,String arg) throws Exception {
        VocIntake.require(row.has("crm_source")&&sources.caseEvidence!=null,"승인된 내부 문의 원본 연결 필요");
        var bundle=sources.caseEvidence.read(row);
        var options=Arrays.stream(ResolutionAgent.Team.values()).map(t->"HANDOFF:"+t.name()).toList();
        if(!SalesforceCaseEvidence.available(bundle))return new Lookup(id,step,arg,"NO_MATCH",source(step,arg),
            "현재 문의의 식별자·주문번호로 연결되는 로그·절차·주문·상품 원본이 없습니다.","",options,bundle);
        var facts=bundle.deepCopy();var c=facts.getAsJsonObject("case");
        // The original is already present separately; the model receives only the server's exact link keys.
        c.remove("Description");c.remove("Subject");
        String finding="서버의 현재 문의 연결로 직접 조회했습니다. 발생 시각과 조회 시각은 구분합니다. 고객 본인 확인은 미확인입니다. 원본 자료: "+ResolutionAgent.withoutCardLikeData(facts.toString());
        return new Lookup(id,step,arg,"VERIFIED",source(step,arg),finding,SalesforceCaseEvidence.fingerprint(bundle),options,bundle);
    }

    static List<JsonObject> matchingOrders(ResolutionSources sources, JsonObject row, ResolutionSources.Search search) throws Exception {
        if (!row.has("answer")) return search.orders();
        var reply = row.getAsJsonObject("answer");
        String field = value(reply, "field"), given = value(reply, "value");
        if (!Set.of("order_reference", "size", "item", "store").contains(field)) return search.orders();
        if (field.equals("order_reference") && search.orders().isEmpty() && !row.has("crm_source")
                && search.clues().stream().noneMatch(c -> c.startsWith("서로 다른"))) {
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
        if(row.has("order_correction")){
            if(row.has("crm_subject"))VocIntake.require(salesforceOwner(sources,row),"정정한 주문의 현재 고객 연결 확인 필요");
            var correction=row.getAsJsonObject("order_correction");var order=sources.ownOrder(value(row,"customer"),value(correction,"order_id"));
            VocIntake.require(order!=null&&VocInboxRunner.digest(order).equals(value(correction,"basis")),"정정한 주문의 원본·소유권이 변경되었습니다");
            return new ResolutionSources.Search(List.of(order),List.of("담당자가 사유를 남기고 현재 본인 주문 원본으로 정정"));
        }
        if (row.has("crm_subject")) {
            VocIntake.require(salesforceOwner(sources, row), "Salesforce 연결의 현재 소유권을 확인해야 합니다");
            var crm = row.getAsJsonObject("crm_source");
            if (crm.has("Order_Number__c")) {
                var order = sources.ownOrder(value(row, "customer"), value(crm, "Order_Number__c"));
                VocIntake.require(order != null, "Salesforce 연결 주문의 현재 소유권을 확인해야 합니다");
                var original = sources.search(value(row,"customer"), value(row,"body"), ResolutionRevisions.asOf(row));
                VocIntake.require(!original.clues().contains("서로 다른 주문 단서") &&
                    (!original.clues().contains(ResolutionSources.CLUES.get("id")) || original.orders().contains(order)),
                    "Salesforce 주문 연결과 원문의 주문 단서가 일치해야 합니다");
                return new ResolutionSources.Search(List.of(order), List.of("Salesforce 연결과 본인 주문 원본을 대조"));
            }
            if (row.has("answer") && value(row.getAsJsonObject("answer"), "field").equals("order_reference")) {
                String reference = value(row.getAsJsonObject("answer"), "value");
                return sources.search(value(row,"customer"), value(row,"body") + "\n" + reference,
                    ResolutionRevisions.asOf(row));
            }
        }
        if (context.has("order_id")) {
            var order=sources.ownOrder(value(row,"customer"),value(context,"order_id"));
            VocIntake.require(order!=null,"접수 당시 소유한 주문의 현재 읽기 권한이 필요합니다");
            return new ResolutionSources.Search(List.of(order),List.of("서버가 확인한 본인 주문 상세"));
        }
        return sources.search(value(row,"customer"),value(row,"body"),ResolutionRevisions.asOf(row));
    }

    static boolean salesforceOwner(ResolutionSources sources, JsonObject row) throws Exception {
        return row.has("crm_source") && !value(row,"customer").startsWith("guest:") &&
            value(row,"customer").equals(sources.salesforceCustomer(row.getAsJsonObject("crm_source")));
    }

    private Lookup reconcile(ResolutionSources sources, JsonObject row, String id, ResolutionAgent.Step step, String arg) throws Exception {
        var search = orderSearch(sources, row);
        var orders = matchingOrders(sources, row, search);
        if (orders.size() != 1) return orderCandidates(id, step, arg, search, orders);
        var order = orders.getFirst();
        var payments = sources.orderPayments(value(order, "id"));
        var currency = value(order, "currency");
        if (payments.isEmpty() || !"KRW".equals(currency) || payments.stream().anyMatch(payment ->
            !value(row, "customer").equals(value(payment, "customer")) || !currency.equals(value(payment, "currency"))))
            return missing(id, step, arg, "UNAVAILABLE", source(step, arg),
                "동일 소유자의 같은 주문에 대한 결제 매입 원본을 확인하지 못했습니다.", team(step, arg));
        var captures = payments.stream().filter(payment -> "CAPTURED".equals(value(payment, "status")))
            .sorted(Comparator.comparing(ResolutionInvestigation::captureId)).toList();
        var captureIds = captures.stream().map(ResolutionInvestigation::captureId).toList();
        if (captures.isEmpty() || captures.size() > 1 &&
            (captureIds.stream().anyMatch(String::isBlank) || new HashSet<>(captureIds).size() != captures.size()))
            return missing(id, step, arg, "UNAVAILABLE", source(step, arg),
                "서로 다른 매입 기록인지 확인할 수 없습니다.", team(step, arg));
        long ordered = WorkLedger.integer(order, "amount");
        long captured = 0;
        for (var payment : captures) {
            long amount = WorkLedger.integer(payment, "amount");
            VocIntake.require(amount > 0, "매입 원본의 양수 금액이 필요합니다");
            captured = Math.addExact(captured, amount);
        }
        VocIntake.require(ordered > 0, "주문 원본의 양수 금액이 필요합니다");
        boolean review = ordered != captured || captures.size() > 1;
        var binding = ResolutionWorkflow.json("order_amount", Long.toString(ordered), "payment_amount", Long.toString(captured));
        binding.addProperty("amount_conflict", ordered != captured);
        binding.addProperty("requires_payment_review", review);
        binding.add("order", order);
        binding.add("payments", VocIntake.JSON.toJsonTree(captures));
        binding.add("crm_source", row.get("crm_source"));
        String finding = "동일 주문의 주문 원본 금액 " + ordered + "원, 결제사 매입 원본 금액 " + captured + "원.";
        if (captures.size() > 1) finding += " 서로 다른 매입 기록 " + captures.size() + "건을 확인했습니다.";
        return verified(id, step, arg, finding, binding, review ? new String[0] : new String[]{"DRAFT:NONE"});
    }

    private static String captureId(JsonObject payment) {
        var id = payment.get("capture_id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : "";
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
        return orderCandidates(id, step, arg, search, candidates);
    }

    private Lookup orderCandidates(String id, ResolutionAgent.Step step, String arg, ResolutionSources.Search search,
                                   List<JsonObject> candidates) {
        String note = "본인 주문 검색 단서 " + search.clues() + ", 확인 후보 " + candidates.size() + "건.";
        if (candidates.isEmpty()) {
            // Multiple contradictory clues do not justify discarding them in favor of an identifier alone.
            boolean contradictory = search.clues().stream().anyMatch(c -> c.startsWith("서로 다른") || c.startsWith("금액을"));
            return missing(id, step, arg, "NO_MATCH", source(step, arg), note,
                team(step,arg), contradictory || ResolutionAgent.reportedMissingOrderReference(value(row,"body"))
                    ? new String[0] : new String[]{"ASK:order_reference"});
        }
        List<String> fields = List.of("size", "item", "store").stream().filter(key ->
            candidates.stream().map(order -> value(order, key)).distinct().count() > 1).toList();
        return missing(id, step, arg, "AMBIGUOUS", source(step, arg), note, team(step,arg),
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
            !row.has("crm_subject") && policy != null && stock >= 0 && (reserved || stock > 0) && !earliest.atZone(ResolutionSources.SEOUL).toLocalDate()
                .isAfter(ResolutionRevisions.asOf(row).atZone(ResolutionSources.SEOUL).toLocalDate())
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
            case "OVERDUE" -> !row.has("crm_subject") && NextAction.bool(policy, "allow_trace") ? "REQUEST_CARRIER_TRACE:NONE" : "";
            default -> "";
        };
        return verified(id, step, arg, "배송사 상태 " + status + ".", binding, option.isEmpty() ? new String[0] : new String[]{option});
    }

    private Lookup policy(String id, ResolutionAgent.Step step, String arg) throws Exception {
        var policy = sources.policy(arg);
        return policy == null ? missing(id, step, arg, "NO_MATCH", source(step, arg), "일반 정책 원본을 찾지 못했습니다.", team(step, arg)) :
            verified(id, step, arg, "일반 정책 " + value(policy, "version") + " · " + value(policy, "guidance"), policy, "DRAFT:NONE");
    }

    static List<JsonObject> matchingRefunds(ResolutionSources sources, JsonObject row) throws Exception {
        var matches = sources.refunds(value(row, "customer"), value(row, "body"), ResolutionRevisions.asOf(row));
        if (row.has("crm_source") && row.getAsJsonObject("crm_source").has("Order_Number__c")) {
            String order = value(orderSearch(sources,row).orders().getFirst(),"id");
            matches = matches.stream().filter(refund -> order.equals(value(refund,"order_id"))).toList();
        }
        if (row.has("portal_order_issue") && "REFUND".equals(value(row,"portal_order_issue"))) {
            var orders = matchingOrders(sources, row, orderSearch(sources, row));
            VocIntake.require(orders.size() == 1, "본인 주문을 한 건으로 확인해야 합니다");
            String order = value(orders.getFirst(), "id");
            matches = sources.records("returns.json").asList().stream().map(VocIntake::object)
                .filter(refund -> order.equals(value(refund,"order_id")) &&
                    value(row,"customer").equals(value(refund,"customer"))).toList();
        }
        return matches;
    }

    private Lookup refund(String id, ResolutionAgent.Step step, String arg) throws Exception {
        if (row.has("portal_order_issue") && "REFUND".equals(value(row,"portal_order_issue"))) boundOrder();
        var matches = matchingRefunds(sources, row);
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
        if (row.has("crm_source") && row.getAsJsonObject("crm_source").has("Order_Number__c"))
            return missing(id,step,arg,"UNAVAILABLE",source(step,arg),
                "주문이 연결된 문의의 결제 금액은 해당 주문의 결제 원본에서 대조해야 합니다.",team(step,arg));
        String period = row.has("answer") && value(row.getAsJsonObject("answer"), "field").equals("attempt_period")
            ? value(row.getAsJsonObject("answer"), "value") : null;
        var candidates = sources.checkouts(value(row, "customer"), value(row, "body"), ResolutionRevisions.asOf(row), period);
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
