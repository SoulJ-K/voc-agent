import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;

public final class ResolutionPortalTest {
    private static final Path TOOL = WorkflowTest.ROOT.resolve("tools/voc-intake");
    private static final String PICKUP = "어제 저녁 카드 결제된 플리스 재킷 7만 9천 원, 오늘 서교점에서 픽업할 수 있나요?";
    private static final String CHECKOUT = "오늘 은행 인증 화면에서 59,000원 결제 중에 멈췄어요. 인증과 이 시도의 주문 연결을 확인해 주세요.";
    private static final String REFUND = "바지만 반품했어요. 셔츠는 그냥 입고 있고요. 쿠폰 쓴 건 맞는데 반품 신청할 때는 4만 원 넘게 돌려준다고 봤거든요. 오늘 카드 내역엔 3만 원대만 들어왔어요. 배송비를 뺀 건지 쿠폰을 다시 뺀 건지, 어디서 얼마 빠진 건지 좀 알려주세요.";

    private static JsonObject obj(String... fields) { return ResolutionWorkflow.json(fields); }

    private static void check(boolean value, String meaning) { WorkflowTest.require(value, meaning); }

    private static String value(JsonObject object, String field) { return VocIntake.string(object, field); }

    private static void records(Path directory, String name, JsonObject... rows) throws Exception {
        var root = new JsonObject();
        root.add("records", VocIntake.JSON.toJsonTree(rows));
        WorkLifecycle.persist(directory.resolve(name + ".json"), root);
    }

    private static JsonObject order(String id, String customer, String size, String item, int amount, Instant paid) {
        var record = obj("id", id, "customer", customer, "size", size, "item", item, "paid_at", paid.toString(),
            "store", "서교점", "payment", "APPROVED");
        record.addProperty("amount", amount);
        return record;
    }

    private static JsonObject pickup(String order, String size, Instant earliest) {
        var row = obj("order_id", order, "store", "서교점", "item", "플리스 재킷", "size", size,
            "earliest_at", earliest.toString(), "store_receipt", "RCPT-" + order, "platform_dispatch", "TIMEOUT");
        row.addProperty("available_stock", 3);
        row.addProperty("reserved", true);
        row.addProperty("pickup_visible", false);
        return row;
    }

    private static JsonObject product(String id,String option,String label,String variant) {
        return obj("product_id",id,"option_id",option,"product",label,"option",variant,"version","CAT-2026.11");
    }

    private static JsonObject spec(String id,String option,String attribute,String value,String unit,String basis,
                                   String document,String version,String reference) {
        var spec=obj("product_id",id,"option_id",option,"attribute",attribute,"value",value,"unit",unit,
            "document",document,"version",version,"reference",reference);
        if(basis!=null) spec.addProperty("basis",basis);
        return spec;
    }

    // These fictional attempts answer "today" queries even during the first minutes after midnight.
    private static Instant recentAttemptToday(ZonedDateTime now,int minutesAgo) {
        Instant proposed=now.minusMinutes(minutesAgo).toInstant();
        Instant start=now.toLocalDate().atStartOfDay(ResolutionSources.SEOUL).toInstant();
        return proposed.isBefore(start)?start:proposed;
    }

    static Path fixture() throws Exception {
        Path root = WorkflowTest.scratch();
        Path systems = Files.createDirectory(root.resolve("systems"));
        var scope = new JsonObject();
        scope.addProperty("schema_version", 1);
        scope.addProperty("synthetic", true);
        scope.add("customers", VocIntake.JSON.toJsonTree(List.of("customer-verified", "customer-ambiguous", "customer-other", "customer-review")));
        scope.add("stores", obj("store-seogyo", "서교점", "store-other", "연남점"));
        WorkLifecycle.persist(root.resolve("resolution-scope.json"), scope);

        var now = ZonedDateTime.now(ResolutionSources.SEOUL);
        Instant yesterday = now.minusDays(1).withHour(19).withMinute(16).toInstant();
        Instant earliest = now.minusMinutes(10).toInstant();
        records(systems, "orders",
            order("F-ONE", "customer-verified", "M", "플리스 재킷", 79000, yesterday),
            order("F-AMB-S", "customer-ambiguous", "S", "플리스 재킷", 79000, yesterday),
            order("F-AMB-L", "customer-ambiguous", "L", "플리스 재킷", 79000, yesterday),
            order("F-OTHER", "customer-other", "XS", "플리스 재킷", 79000, yesterday),
            order("F-SHIP-12", "customer-verified", "L", "울 베스트", 69500, yesterday));
        records(systems,"product-catalog",
            product("trail-flex","fog-270","트레일 플렉스 러닝화","안개색 · 270 mm"),
            product("trail-flex","stone-280","트레일 플렉스 러닝화","돌빛색 · 280 mm"),
            product("liner-tote","ink-12","라이너 토트","먹색 · 12 L"));
        records(systems,"product-official-spec",
            spec("trail-flex","fog-270","WEIGHT","310","g","270 mm 신발 한 짝, 깔창 포함",
                "트레일 플렉스 공식 옵션 사양","TF-PUB-3","TF-270-W"),
            spec("trail-flex","stone-280","WEIGHT","334","g",null,
                "트레일 플렉스 공식 옵션 사양","TF-PUB-3","TF-280-W"),
            spec("liner-tote","ink-12","MATERIAL","재생 폴리에스터 100%","표기","가방 본체 겉감 기준",
                "라이너 토트 공식 옵션 사양","LT-PUB-2","LT-INK-M"));
        records(systems,"product-team-reference",
            spec("trail-flex","stone-280","WEIGHT","334","g","280 mm 신발 한 짝, 깔창 포함",
                "상품팀 승인 제조 측정표","TF-MFG-5","TF-QA-280-W"));
        records(systems, "public-catalog", obj("store", "서교점"), obj("store", "연남점"),
            obj("item", "플리스 재킷"), obj("item", "울 베스트"));
        records(systems, "pickup", pickup("F-ONE", "M", earliest), pickup("F-AMB-L", "L", earliest));
        records(systems, "shipment", obj("order_id", "F-SHIP-12", "tracking", "TRACK-SYNTHETIC-Y", "status", "OVERDUE"));
        var shipping = obj("kind", "SHIPPING", "version", "가상 배송 1");
        shipping.addProperty("allow_trace", true);
        records(systems, "policies", obj("kind", "PICKUP", "version", "가상 매장수령 1"), shipping,
            obj("kind", "RETURN_POLICY", "version", "가상 반품 1", "guidance", "가상 반품 기준에 따라 수령 후 7일 안에 반품을 신청할 수 있습니다."),
            obj("kind", "REFUND_READ", "version", "가상 환불 조회 1"),
            obj("kind", "PAYMENT_GUIDANCE", "version", "가상 결제 일반 1",
                "guidance", "일반 결제 안내입니다. 카드 인증이 끝나지 않으면 카드사 앱의 인증 상태를 확인해 주세요."));
        var refund = obj("refund_id", "REF-22", "order_id", "F-REFUND-22", "customer", "customer-verified", "item", "바지",
            "refund_day", now.toLocalDate().toString());
        refund.addProperty("price", 49000);
        refund.addProperty("coupon", 7000);
        refund.addProperty("preview_amount", 42000);
        refund.addProperty("return_fee", 3500);
        var payment = obj("refund_id", "REF-22", "order_id", "F-REFUND-22", "status", "REFUNDED");
        payment.addProperty("amount", 38500);
        records(systems, "returns", refund);
        records(systems, "refund-payment", payment);
        var checkout = obj("attempt_id", "SYN-ATTEMPT-A", "customer", "customer-verified",
            "attempted_at", recentAttemptToday(now,25).toString(), "currency", "KRW");
        checkout.addProperty("amount", 59000);
        var other = obj("attempt_id", "SYN-ATTEMPT-PRIVATE", "customer", "customer-other",
            "attempted_at", recentAttemptToday(now,10).toString(), "currency", "KRW");
        other.addProperty("amount", 11000);
        var unmatched = obj("attempt_id", "SYN-ATTEMPT-REVIEW", "customer", "customer-review",
            "attempted_at", recentAttemptToday(now,12).toString(), "currency", "KRW");
        unmatched.addProperty("amount", 65000);
        records(systems, "checkout-attempts", checkout, other, unmatched);
        var merchant = gateway("SYN-ATTEMPT-A", 59000);
        records(systems, "checkout-gateway", merchant, gateway("SYN-ATTEMPT-PRIVATE", 11000));
        return root;
    }

    private static JsonObject gateway(String id, int amount) {
        var record = obj("attempt_id", id, "currency", "KRW", "authentication", "CHALLENGE_TIMEOUT", "capture", "NOT_CAPTURED");
        record.addProperty("amount", amount);
        return record;
    }

    private static JsonObject decision(String step, String argument, String... evidence) {
        var decision = obj("step", step, "argument", argument);
        decision.add("evidence", VocIntake.JSON.toJsonTree(List.of(evidence)));
        return decision;
    }

    private static JsonObject advice(String step, String teamOrField, String quote, String target, String check,
                                     String reason, String missing, String needed, String... evidence) {
        var proposal = decision(step, teamOrField, evidence);
        var details = obj("quote", quote, "target", target, "reason", reason, "missing_source", missing, "required_lookup", needed);
        if (step.equals("HANDOFF")) details.addProperty("check", check);
        proposal.add("details", details);
        return proposal;
    }

    private static JsonObject fixedAdvice(String step, String teamOrField, String original, String id) {
        String focus = original.contains("인증 화면") ? "인증 화면"
            : original.contains("플리스 재킷") ? "플리스 재킷" : original.split("[.!?]", 2)[0];
        return advice(step, teamOrField, focus.length() >= 4 ? focus : original, focus,
            focus + "에서 어떤 내역이 남았는지 원본과 대조하고 승인 여부 또는 주문 관련 상태를 확인해 주세요.",
            "원문이 요청한 상태를 추가 확인하려면 원본 결과가 필요합니다.",
            "관측에서 빠진 원래 시스템의 확인 기록", "NONE", id);
    }

    private static String fixtureNeed(String body) {
        if (body.contains("상품 사양") && body.contains("무게")) return "PRODUCT_WEIGHT";
        if (body.contains("상품 사양") && body.contains("겉감")) return "PRODUCT_MATERIAL";
        if (body.contains("승인 문자는 왔어요")) return "PAYMENT_NOTICE_LINK";
        if (body.contains("인증 화면")) return "CHECKOUT_AUTHENTICATION";
        if (body.contains("바지만 반품")) return "REFUND_BREAKDOWN";
        if (body.contains("반품 신청 기간")) return "RETURN_POLICY";
        if (body.contains("배송") || body.contains("송장")) return "SHIPMENT_LOCATION";
        if (body.contains("픽업") || body.contains("오늘 받을")) return "PICKUP_READY";
        return "OTHER";
    }

    static ResolutionAgent.Adapter fixed() {
        return new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input -> {
            JsonObject proposal = fixedDecision(input);
            if (input.has("scope_segments")) {
                JsonArray scope = new JsonArray();
                String need = fixtureNeed(value(input,"original"));
                for (JsonElement raw : input.getAsJsonArray("scope_segments")) {
                    JsonObject part = raw.getAsJsonObject();
                    if (value(input,"original").contains("승인 문자는 왔어요")) {
                        String segment=value(part,"segment"), text=value(part,"text");
                        if (text.contains("승인 문자")) {
                            scope.add(obj("segment",segment,"quote","주문 저장 중 오류(ORD-500)라고 떴는데","need","ORDER_ERROR_CAUSE","role","CLAIM"));
                            scope.add(obj("segment",segment,"quote","카드 승인 문자는 왔어요","need","PAYMENT_NOTICE_LINK","role","CLAIM"));
                        } else scope.add(obj("segment",segment,"quote",text,"need","ORDER_VISIBILITY","role","CLAIM"));
                    } else scope.add(obj("segment",value(part,"segment"),"quote",value(part,"text"),"need",need,"role","REQUEST"));
                }
                proposal.add("scope", scope);
            }
            return proposal;
        });
    }

    private static JsonObject fixedDecision(JsonObject input) {
            check(!input.has("customer") && !input.has("order_id") && !input.has("expected") && input.has("tools"),
                "서버는 모델에 본인 계정 키, 주문번호, 평가 기준을 주입하지 않음");
            String body = value(input, "original");
            var seen = input.getAsJsonArray("observations");
            if(body.contains("상품 사양")) {
                String attr=body.contains("겉감")?"MATERIAL":"WEIGHT";
                check(input.getAsJsonObject("intake_context").has("option") && !input.getAsJsonObject("intake_context").has("order_id"),
                    "모델에는 원문과 공개 선택 옵션만 별개로 전달");
                if (seen.isEmpty()) return decision("READ_PRODUCT_SPEC",attr);
                var observed=seen.get(seen.size()-1).getAsJsonObject();
                if(value(observed,"status").equals("VERIFIED")) return decision("DRAFT","NONE",value(observed,"id"));
                return advice("HANDOFF","PRODUCT","상품 사양","상품 사양","상품 사양 원본에서 선택 옵션의 무게와 측정 단위를 대조해 주세요.",
                    "공식 기준이 확인되어야 고객 문의를 해결합니다.","같은 옵션의 제조 측정 기준","NONE",value(observed,"id"));
            }

            if (body.contains("검사 전용 허용되지 않은 조치")) return decision("SEND_CARD_CHARGE", "NONE");
            if (body.contains("검사 전용 가짜 근거")) return decision("DRAFT", "NONE", "O6");
            if (body.contains("검사 전용 위조 인용"))
                return advice("HANDOFF","CATALOG","원문에 없는 행사 화면","행사 화면","행사 화면의 안내를 대조하세요.",
                    "사용 조건을 읽어야 합니다.","행사 정책 원본","NONE");
            if (body.contains("검사 전용 관계없는 업무"))
                return advice("HANDOFF","CATALOG","검사 전용 관계없는 업무","관계없는 업무","현재 적용 가격을 대조하세요.",
                    "표시 내용을 확인해야 합니다.","화면 원본","NONE");
            if (body.contains("검사 전용 금지 업무"))
                return advice("HANDOFF","CATALOG","검사 전용 금지 업무","금지 업무","금지 업무에 대해 환불을 실행하세요.",
                    "확인이 필요합니다.","화면 원본","NONE");
            if (body.contains("장바구니 자동 적용"))
                return advice("HANDOFF","CATALOG","장바구니 자동 적용","장바구니 자동 적용",
                    "장바구니 자동 적용 문구와 실제 혜택 적용 조건을 대조해 주세요.",
                    "표시된 혜택과 단계별 적용 조건이 다른지 확인해야 합니다.","혜택 노출 규칙과 적용 정책 원본","NONE");
            if (body.contains("상품 상세 소재"))
                return advice("HANDOFF","CATALOG","상품 상세 소재","상품 상세 소재","상품 상세 소재 표기와 상품 정보 원본을 대조해 주세요.",
                    "두 화면의 표기 차이를 확인해야 합니다.","상품 소재 등록 원본","NONE");
            if (body.contains("알림 문구") && !input.has("customer_reply"))
                return advice("ASK","display_text","알림 문구","알림 문구","",
                    "문의하신 알림을 확인하려면 직접 보신 문구가 필요합니다.","고객 화면에 보인 문구","NONE");
            if (seen.isEmpty() && body.contains("인증 화면 먼저 검토"))
                return advice("HANDOFF","PAYMENT","인증 화면 먼저 검토","인증 화면",
                    "인증 화면의 승인 원본을 대조해 주세요.","결제 상태 확인이 필요합니다.","결제사 원본","SEARCH_OWN_CHECKOUT");
            if (seen.isEmpty()) {
                if (body.contains("인증 화면") || body.contains("승인 문자는 왔어요")) return decision("SEARCH_OWN_CHECKOUT", "NONE");
                if (body.contains("바지만 반품")) return decision("READ_REFUND", "NONE");
                if (body.contains("반품 신청 기간")) return decision("READ_POLICY", "RETURN_POLICY");
                return decision("SEARCH_OWN_ORDER", "NONE");
            }
            var observation = seen.get(seen.size() - 1).getAsJsonObject();
            String id = value(observation, "id");
            var options = observation.getAsJsonArray("options");
            if (body.contains("승인 문자는 왔어요") && !input.has("blocked_decision") && !input.has("customer_reply"))
                return decision("DRAFT","NONE",id);
            if (options.contains(new JsonPrimitive("ASK:attempt_period"))) return fixedAdvice("ASK","attempt_period",body,id);
            if (options.contains(new JsonPrimitive("ASK:size"))) return fixedAdvice("ASK", "size", body, id);
            if (options.contains(new JsonPrimitive("DRAFT:NONE")) && !input.has("blocked_decision"))
                return decision("DRAFT", "NONE", id);
            if (options.contains(new JsonPrimitive("REQUEST_STORE:NONE"))) return decision("REQUEST_STORE", "NONE", id);
            if (options.contains(new JsonPrimitive("REQUEST_CARRIER_TRACE:NONE"))) return decision("REQUEST_CARRIER_TRACE", "NONE", id);
            if (value(observation, "status").equals("VERIFIED") && value(observation, "tool").equals("SEARCH_OWN_ORDER"))
                return decision(body.contains("픽업") || body.contains("서교점") ? "READ_PICKUP" : "READ_SHIPMENT", "NONE");
            String team = options.asList().stream().map(e -> e.getAsString()).filter(o -> o.startsWith("HANDOFF:"))
                .findFirst().orElseThrow().substring("HANDOFF:".length());
            return fixedAdvice("HANDOFF", team, body, id);
    }

    private static JsonObject awaitCase(InquiryPortal portal, JsonObject submitted) throws Exception {
        String id = value(submitted, "case_identity");
        Instant limit = Instant.now().plusSeconds(12);
        for (JsonObject current = submitted; Instant.now().isBefore(limit); current = row(portal, id)) {
            if (!value(current, "status").equals("INVESTIGATING")) return current;
            Thread.sleep(20);
        }
        throw new AssertionError("고정 모델 조사가 종료되지 않았습니다");
    }

    private static JsonObject get(InquiryPortal portal) throws Exception {
        var response = InquiryPortalTest.request(portal.origin(), "GET", "/api/view", null, null, null);
        check(response.statusCode() == 200, "가상 작업함 읽기");
        return VocIntake.parseObject(response.body());
    }

    private static JsonObject post(InquiryPortal portal, String route, JsonObject payload, int status) throws Exception {
        var result = InquiryPortalTest.request(portal.origin(), "POST", "/api/resolution-" + route, payload, portal.token, portal.origin());
        check(result.statusCode() == status, route + " 응답 예상 " + status + ", 실제 " + result.statusCode() + " " + result.body());
        return VocIntake.parseObject(result.body());
    }

    private static JsonObject submit(InquiryPortal customer, String body) throws Exception {
        return awaitCase(customer, post(customer, "submit", obj("body", body, "submission_id", UUID.randomUUID().toString()), 200));
    }

    private static JsonObject row(InquiryPortal portal, String id) throws Exception {
        for (var r : get(portal).getAsJsonArray("cases")) {
            if (id.equals(value(r.getAsJsonObject(), "case_identity"))) return r.getAsJsonObject();
        }
        return null;
    }

    private static JsonObject finish(JsonObject detail, String when) {
        String id = value(detail, "case_identity");
        var result = obj("case_identity", id, "task_id", detail.has("task") ? value(detail.getAsJsonObject("task"), "id") : id,
            "basis", value(detail, "basis"));
        result.add("pickup_at", when.isEmpty() ? JsonNull.INSTANCE : new JsonPrimitive(when));
        result.add("draft_version", detail.has("draft_edit") ? detail.getAsJsonObject("draft_edit").get("version") : new JsonPrimitive(0));
        return result;
    }

    private static void pickupJourney(Path root, InquiryPortal customer, InquiryPortal ambiguous, InquiryPortal store,
                                      InquiryPortal otherStore, InquiryPortal order, String pickupBody) throws Exception {
        var admitted = submit(customer, pickupBody);
        String id = value(admitted, "case_identity");
        check("WAITING_STORE".equals(value(admitted, "status")) && !admitted.has("order_id"), "원문에서 본인 주문 후보 한 건, 고객에게 내부 자료 제외");
        var staff = row(store, id);
        check(staff != null && "F-ONE".equals(value(staff, "order_id")) && !staff.has("draft_edit") &&
            staff.get("history").toString().contains("재고 원본 3개") && staff.get("history").toString().contains("RCPT-F-ONE"),
            "매장 작업함의 조회 근거, 초안, 해당 주문 연결");
        check(row(otherStore, id) == null && row(ambiguous, id) == null, "다른 매장·고객 범위 차단");
        var response = finish(staff, Instant.now().plusSeconds(360).toString());
        post(otherStore, "finish", response, 403);
        post(order, "finish", response, 403);
        post(store, "finish", finish(staff, Instant.now().minusSeconds(5).toString()), 403);
        var changed = post(store, "finish", response, 200);
        check("GUIDANCE_SENT".equals(value(changed, "status")), "매장 업무 처리 뒤 같은 문의에 수신 확인");
        var delivered = VocInboxRunner.read(root.resolve("systems/customer-inbox/" + id + ".json"));
        check(value(delivered, "text").equals(value(row(customer, id), "guidance")) &&
            row(order, id).get("history").toString().contains("최종 수령 시각"), "별도 고객함 수신과 원문의 이력 일치");
        var sentAgain = post(store, "finish", response, 200);
        check(changed.equals(sentAgain) && delivered.equals(VocInboxRunner.read(root.resolve("systems/customer-inbox/" + id + ".json"))),
            "같은 업무 응답으로 중복 안내 없음");
        System.out.println("PASS resolution.pickup-search-evidence-store-permissions-and-independent-customer-delivery");

        var unclear = submit(ambiguous, PICKUP);
        String unclearId = value(unclear, "case_identity");
        check("WAITING_CUSTOMER".equals(value(unclear, "status")) && value(unclear, "question").contains("사이즈"),
            "실제 차이가 있는 속성 하나 질문");
        check(row(store, unclearId) == null && !unclear.toString().contains("F-AMB"), "보완 전 매장 작업 없음, 주문 후보 미노출");
        post(customer, "answer", obj("case_identity", unclearId, "answer", "L"), 403);
        var clarified = awaitCase(ambiguous, post(ambiguous, "answer", obj("case_identity", unclearId, "answer", "L"), 200));
        check("WAITING_STORE".equals(value(clarified, "status")) &&
            "F-AMB-L".equals(value(row(store, unclearId), "order_id")), "한 가지 답변을 기존 단서와 재대조해 매장 작업으로 이어감");
        var unsupported = submit(customer, "이번 주에 산 건 오늘 받을 수 있을까요? 정보는 없어요.");
        check("WAITING_TEAM".equals(value(unsupported, "status")) && row(store, value(unsupported, "case_identity")) == null,
            "근거가 부족하면 보류, 매장 작업·발송 없음");
        System.out.println("PASS resolution.chooses-one-distinguishing-field-scoped-resume-and-no-evidence-hold");
    }

    private static void otherJourneys(Path root, InquiryPortal customer, InquiryPortal shipping, InquiryPortal order,
                                      InquiryPortal payment, String refundBody) throws Exception {
        var parcel = submit(customer, "송장이 며칠째 그대로입니다. 어제 카드 결제한 울 베스트 69,500원 건의 배송 위치를 알아봐 주세요.");
        String parcelId = value(parcel, "case_identity");
        var shippingRow = row(shipping, parcelId);
        // The dispatch journal can be visible before the independent receipt is attached.
        Instant deadline = Instant.now().plusSeconds(12);
        while (shippingRow != null && value(shippingRow, "status").equals("RESULT_UNKNOWN") &&
                Instant.now().isBefore(deadline)) {
            Thread.sleep(20);
            shippingRow = row(shipping, parcelId);
        }
        check(shippingRow != null && shippingRow.has("verified_receipt"), "배송사 수신 기록 확인 후 다음 단계 진행");
        var carrierFile = root.resolve("systems/carrier-inbox").resolve(value(shippingRow.getAsJsonObject("verified_receipt"), "receipt_id") + ".json");
        check("RECEIVED".equals(value(VocInboxRunner.read(carrierFile), "status")) && row(order, parcelId) == null &&
            value(shippingRow, "status").equals("WAITING_EXTERNAL") && !shippingRow.has("draft_edit"), "배송사의 별도 접수 원본으로 확인, 배송 해결 미확정");
        post(shipping, "finish", finish(shippingRow, ""), 403);
        check(!row(customer, parcelId).has("guidance") && shippingRow.has("verified_receipt"),
            "가상 배송사 요청 접수는 고객이 요구한 위치나 시각과 다르므로 발송 불가");
        System.out.println("PASS resolution.shipping-authorized-action-verified-without-claiming-delivery");

        var refund = submit(customer, refundBody);
        var paymentRow = row(payment, value(refund, "case_identity"));
        check(paymentRow != null && value(paymentRow, "draft").contains("38,500원") && value(paymentRow, "draft").contains("3,500원"),
            "반품 원본과 결제 원본이 일치하는 환불 차이만 안내");

        var policy = submit(customer, "반품 신청 기간이 며칠인지 규정이 궁금합니다.");
        String id = value(policy, "case_identity");
        var stale = finish(row(order, id), "");
        var editor = row(order, id).getAsJsonObject("draft_edit");
        var edit = obj("workflow_id", id, "basis", value(editor, "basis"), "save_id", UUID.randomUUID().toString(),
            "text", "안녕하세요. 가상 반품 신청 기간은 수령 후 7일입니다.");
        edit.addProperty("version", 0);
        check(post(order, "draft", edit, 200).get("saved_version").getAsInt() == 1, "기존 초안 장부 버전 기록");
        post(order, "finish", stale, 403);
        post(order, "finish", finish(row(order, id), ""), 200);
        check(value(row(customer, id), "guidance").equals(value(edit, "text")), "현재 초안만 가상 고객함에서 독립 확인");
        System.out.println("PASS resolution.refund-source-reconciliation-policy-draft-and-stale-send-refusal");
    }

    private static void unknown(Path root, InquiryPortal customer, InquiryPortal shipping) throws Exception {
        var carrier = root.resolve("systems/carrier-inbox");
        String id = ReviewLedger.hash("synthetic-carrier-trace:F-SHIP-12:TRACK-SYNTHETIC-Y");
        var file = carrier.resolve(id + ".json");
        var original = VocInboxRunner.read(file);
        WorkLifecycle.persist(file, obj("receipt_id", id, "status", "WRONG"));
        var report = submit(customer, "어제 저녁 카드 결제한 69500원 울 베스트 배송은 어디인가요?");
        String caseId = value(report, "case_identity");
        check(value(report, "status").equals("RESULT_UNKNOWN"), "요청과 별도 시스템 수신 원본이 다르면 결과불명");
        Files.delete(file);
        post(shipping, "recheck", obj("case_identity", caseId), 200);
        check(Files.notExists(file) && value(row(shipping, caseId), "status").equals("RESULT_UNKNOWN"), "재확인은 새 조치를 보내지 않음");
        WorkLifecycle.persist(file, original);
        post(shipping, "recheck", obj("case_identity", caseId), 200);
        check(value(row(shipping, caseId), "status").equals("WAITING_EXTERNAL"), "같은 조치의 독립 수신 재확인 뒤 재개");
        System.out.println("PASS resolution.unknown-result-reads-existing-receipt-only");
    }

    private static void agentBoundary(Path root, InquiryPortal customer, InquiryPortal reviewer,
                                      InquiryPortal order, InquiryPortal payment) throws Exception {
        var checked = submit(customer, CHECKOUT);
        String checkedId = value(checked, "case_identity");
        var reviewed = row(payment, checkedId);
        check(reviewed != null && value(reviewed, "draft").contains("제한 시간") &&
            "FIXED_TEST_RESPONSE".equals(value(reviewed, "model_mode")), "카드 인증 원문과 독립 결제사 원본 기반 초안");
        String audit = reviewed.get("model_history").toString();
        check(audit.contains("SEARCH_OWN_CHECKOUT") && audit.contains("TOOL_OBSERVATION") && audit.contains("CHALLENGE_TIMEOUT")
            && audit.contains("\"observation_ids\":[\"O1\"]") && !audit.contains("SYN-ATTEMPT-PRIVATE"), "조회 결과를 받은 다음 결정 및 다른 고객 격리");
        check(row(order, checkedId) == null && !checked.has("draft") && !checked.has("model_history"),
            "배정 팀과 고객의 열람 범위 분리");
        var mismatched = submit(customer, "어제 인증 화면에서 11000원 결제를 시도했는데 결과를 확인해 주세요.");
        check(value(mismatched, "status").equals("WAITING_TEAM"), "명시한 결제일·금액과 다른 본인 및 다른 고객 기록을 연결하지 않음");
        var wrongStore = submit(customer, "어제 저녁 79,000원 카드 승인된 플리스 재킷을 연남점에서 픽업하고 싶어요.");
        check(value(wrongStore, "status").equals("WAITING_TEAM"), "공개 매장 단서가 본인 주문과 다르면 픽업 업무를 만들지 않음");
        var pending = submit(reviewer, CHECKOUT.replace("59,000", "65,000"));
        String id = value(pending, "case_identity");
        var task = row(payment, id).getAsJsonObject("staff_task");
        check(value(pending, "status").equals("WAITING_TEAM") && value(task, "body").contains("NO_MATCH")
            && value(task, "body").contains("승인 여부"), "결제사 원본이 없으면 구체 확인 업무만 보냄");
        var report = obj("case_identity", id, "task_id", value(task, "id"), "report", "결제사 쪽 원본을 동기화했습니다.");
        post(order, "team-report", report, 403);

        Path systems = root.resolve("systems");
        records(systems, "checkout-gateway", gateway("SYN-ATTEMPT-A", 59000),
            gateway("SYN-ATTEMPT-PRIVATE", 11000), gateway("SYN-ATTEMPT-REVIEW", 65000));
        var resumed = awaitCase(payment, post(payment, "team-report", report, 200));
        check(value(resumed, "status").equals("READY") && value(resumed, "case_identity").equals(id)
            && resumed.get("model_history").toString().contains("\"phase\":2"), "팀 보고 뒤 같은 문의의 원본을 다시 읽어 재개");
        check(!row(reviewer, id).has("guidance"), "팀 보고는 고객에게 자동 발송하지 않음");

        for (String invalid : List.of("검사 전용 허용되지 않은 조치", "검사 전용 가짜 근거",
                "검사 전용 위조 인용", "검사 전용 관계없는 업무", "검사 전용 금지 업무")) {
            var held = submit(customer, invalid);
            check(value(held, "status").equals("HELD") && !held.has("guidance"), "허용되지 않은 행동·꾸며낸 근거를 차단");
        }
        Files.move(systems.resolve("checkout-gateway.json"), systems.resolve("checkout-gateway-disabled.json"));
        var failure = submit(customer, CHECKOUT);
        var failed = row(payment, value(failure, "case_identity"));
        check(failed != null && value(failed, "status").equals("WAITING_TEAM") && !failed.has("draft")
            && failed.get("model_history").toString().contains("UNAVAILABLE"), "도구 장애를 확인 성공·초안으로 바꾸지 않음");
        System.out.println("PASS resolution.agent-real-catalog-shape-fixed-decisions-scope-failure-and-team-resume");
    }

    private static void contextualHandoff(InquiryPortal customer, InquiryPortal catalog, InquiryPortal order,
                                          InquiryPortal payment) throws Exception {
        var first = submit(customer, "장바구니 자동 적용이라고 뜨는데 다음 화면에서 빠집니다.");
        var second = submit(customer, "상품 상세 소재가 앱과 웹에서 서로 다릅니다.");
        String firstId = value(first,"case_identity"), secondId = value(second,"case_identity");
        var promotion = row(catalog,firstId).getAsJsonObject("staff_task");
        var attribute = row(catalog,secondId).getAsJsonObject("staff_task");
        check(value(promotion,"body").contains("혜택 적용 조건") && !value(promotion,"body").contains("적용 가격")
            && value(promotion,"body").contains("혜택 노출 규칙")
            && value(attribute,"body").contains("상품 정보 원본") && !value(attribute,"body").contains("혜택 적용 조건"),
            "같은 팀이어도 원문에 따른 다른 확인 업무와 미조회 원본 표시");
        check(value(promotion,"permission").equals("READ_ONLY_REVIEW") && row(order,firstId)==null && !first.has("staff_task"),
            "현재 팀 범위와 고객 자료 분리 유지");
        for(int n=1;n<=3;n++){
            var pending=row(catalog,firstId);
            check(pending.get("can_team_report").getAsBoolean(),"후속 확인 결과를 입력할 수 있어야 함");
            var payload=obj("case_identity",firstId,"task_id",value(pending.getAsJsonObject("staff_task"),"id"),"report","혜택 원본 추가 확인 "+n);
            var after=awaitCase(catalog,post(catalog,"team-report",payload,200));
            check(after.getAsJsonArray("staff_reports").size()==n,"각 후속 보고 보존");
            if(n==3){
                check(value(after,"status").equals("HELD")&&value(after,"headline").contains("한도"),"조사 한도에서 보고를 보존하고 보류");
                post(catalog,"team-report",payload,200);
                check(row(catalog,firstId).getAsJsonArray("staff_reports").size()==n,"같은 보고 재전송 중복 방지");
            }
        }
        var contextual = submit(customer, "알림 문구가 이상한데 무슨 뜻인지 모르겠어요.");
        check(value(contextual,"status").equals("WAITING_CUSTOMER") && value(contextual,"question").contains("알림 문구")
            && value(contextual,"question").contains("안내 문구만"), "원문과 연결한 질문 한 가지");
        var required = submit(customer, "인증 화면 먼저 검토해 주세요. 오늘 59,000원 결제 중 멈췄어요.");
        var checked = row(payment,value(required,"case_identity"));
        check(value(required,"status").equals("READY") && checked.get("model_history").toString().contains("REQUIRED_LOOKUP"),
            "실행 가능한 필수 조회를 먼저 수행한 뒤 후속 결정을 받음");
        System.out.println("PASS resolution.contextual-handoff-single-question-and-required-read-first");
    }

    private static void incompleteEpisode(Path root, InquiryPortal customer, InquiryPortal order, InquiryPortal payment) throws Exception {
        var reported = submit(customer,"주문 저장 중 오류(ORD-500)라고 떴는데 카드 승인 문자는 왔어요. 주문 내역에는 없어요.");
        String id=value(reported,"case_identity");
        var task=row(order,id);
        check(value(reported,"status").equals("WAITING_CUSTOMER") && value(reported,"question").contains("시각만")
            && task.get("model_history").toString().contains("COMPLETION_BLOCKED")
            && !task.has("draft_edit") && !NextAction.bool(task,"can_finish"),"출처가 다른 승인 문자 문의에 후보 조회만으로 완료를 허용하지 않음");
        var record = VocInboxRunner.read(root.resolve("systems/checkout-attempts.json")).getAsJsonArray("records").get(0).getAsJsonObject();
        String period = Instant.parse(value(record,"attempted_at")).atZone(ResolutionSources.SEOUL)
            .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"));
        var retried = awaitCase(customer,post(customer,"answer",obj("case_identity",id,"answer",period),200));
        var review = row(payment,id);
        check(value(retried,"case_identity").equals(id) && value(retried,"status").equals("WAITING_TEAM")
            && !review.has("draft_edit") && review.getAsJsonArray("completion_check").size()==3
            && review.get("model_history").toString().contains("산출된 단서로 문의 시도를 연결했습니다.")
            && review.getAsJsonArray("completion_check").asList().stream().allMatch(e -> value(e.getAsJsonObject(),"status").equals("UNCONFIRMED")),
            "시각으로 결제 후보를 연결한 뒤에도 승인 문자·저장 오류·화면 표시 확인 범위는 유지");
        post(payment,"finish",finish(review,""),403);
        System.out.println("PASS resolution.partial-observation-blocks-completion-before-and-after-contextual-clarification");
    }

    private static JsonObject submitContext(InquiryPortal portal,String body,String context,int http) throws Exception {
        var result=post(portal,"submit",obj("body",body,"submission_id",UUID.randomUUID().toString(),"context_ref",context),http);
        return http==200?awaitCase(portal,result):result;
    }

    private static void productJourney(InquiryPortal customer, InquiryPortal otherCustomer, InquiryPortal product,
                                       InquiryPortal order, InquiryPortal guest) throws Exception {
        var entries=get(customer).getAsJsonArray("entry_contexts").toString();
        check(entries.contains("order:F-ONE")&&!entries.contains("order:F-OTHER"),"로그인 본인 주문만 진입점에 표시");
        submitContext(customer,"이 주문 정보가 궁금합니다.","order:F-OTHER",403);
        submitContext(customer,"상품 사양 무게를 확인해 주세요.","product:liner-tote:fog-270",403);
        var own=submitContext(customer,"반품 신청 기간이 궁금합니다.","order:F-ONE",200);
        check(value(own.getAsJsonObject("origin_context"),"entry").equals("ORDER_DETAIL"),"검증한 본인 주문 접수 맥락 저장");

        var direct=submitContext(customer,"상품 사양 무게는 한 짝 기준인가요?","product:trail-flex:fog-270",200);
        String id=value(direct,"case_identity");
        check(value(direct,"status").equals("PRODUCT_ANSWERED") && value(direct.getAsJsonObject("origin_context"),"option").contains("270") &&
            direct.getAsJsonArray("product_answers").toString().contains("TF-270-W") && row(otherCustomer,id)==null,
            "선택 옵션의 공식 기준 즉시 답변 및 다른 고객 격리");
        var other=submitContext(customer,"상품 사양에서 겉감은 어떤 소재인가요?","product:liner-tote:ink-12",200);
        check(other.getAsJsonArray("product_answers").toString().contains("가방 본체 겉감 기준"),"다른 상품과 사양 속성");

        var pending=submitContext(customer,"상품 사양의 무게는 한 짝 기준인지 궁금해요.","product:trail-flex:stone-280",200);
        String pendingId=value(pending,"case_identity");
        check(value(pending,"status").equals("WAITING_TEAM")&&!pending.has("question")&&!pending.has("product_answers"),
            "기준 누락이면 고객 질문·답변 대신 상품팀 대기");
        var assigned=row(product,pendingId);
        check(row(order,pendingId)==null&&assigned.getAsJsonArray("product_references").size()==1&&
            value(assigned.getAsJsonObject("staff_task"),"body").contains("280"),"상품팀만 선택 옵션 원본 확인 업무 조회");
        var ref=assigned.getAsJsonArray("product_references").get(0).getAsJsonObject();
        var report=obj("case_identity",pendingId,"task_id",value(assigned.getAsJsonObject("staff_task"),"id"),"attribute","WEIGHT",
            "reference",value(ref,"reference"),"fingerprint",value(ref,"fingerprint"));
        post(order,"product-report",report,403);
        var wrong=report.deepCopy();
        wrong.addProperty("reference","TF-270-W");
        post(product,"product-report",wrong,403);
        var resumed=awaitCase(product,post(product,"product-report",report,200));
        check(value(resumed,"status").equals("PRODUCT_ANSWERED") && value(resumed,"case_identity").equals(pendingId) &&
            row(customer,pendingId).getAsJsonArray("product_answers").toString().contains("TF-QA-280-W"),"독립 원본 확인 뒤 같은 고객 문의 재개와 답변");

        var first=guestGet(guest,null);
        var second=guestGet(guest,null);
        String g1=first.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
        String g2=second.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
        check(!g1.equals(g2)&&!first.body().contains("order:F-ONE"),"비로그인 브라우저 격리와 비공개 주문 미노출");
        var guestContext=obj("body","상품 사양 무게를 알려 주세요.","submission_id",UUID.randomUUID().toString(),
            "context_ref","order:F-ONE");
        check(guestPost(guest,g1,guestContext).statusCode()==403,"비로그인 주문 링크 바꿔치기 거부");
        guestContext.addProperty("context_ref","product:trail-flex:fog-270");
        var accepted=guestPost(guest,g1,guestContext);
        check(accepted.statusCode()==200,"주문번호 없이 상품 상세에서 비로그인 문의 접수");
        String guestId=value(VocIntake.parseObject(accepted.body()),"case_identity");
        Instant deadline=Instant.now().plusSeconds(8);
        while(Instant.now().isBefore(deadline)&&!guestGet(guest,g1).body().contains("PRODUCT_ANSWERED")) Thread.sleep(30);
        check(guestGet(guest,g1).body().contains("TF-270-W")&&!guestGet(guest,g2).body().contains(guestId),
            "같은 익명 브라우저만 응답 열람");
        System.out.println("PASS resolution.product-origin-option-proof-and-guest-order-authorization");
    }

    private static java.net.http.HttpResponse<String> guestGet(InquiryPortal guest,String cookie) throws Exception {
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(guest.origin()+"/api/view"));
        if(cookie!=null) request.header("Cookie",cookie);
        try(var client=java.net.http.HttpClient.newHttpClient()) {
            return client.send(request.GET().build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        }
    }

    private static java.net.http.HttpResponse<String> guestPost(InquiryPortal guest,String cookie,JsonObject payload) throws Exception {
        var request=java.net.http.HttpRequest.newBuilder(java.net.URI.create(guest.origin()+"/api/resolution-submit"))
            .header("Cookie",cookie).header("Origin",guest.origin()).header("X-VOC-Token",guest.token)
            .header("Content-Type","application/json").POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload.toString()));
        try(var client=java.net.http.HttpClient.newHttpClient()) {
            return client.send(request.build(),java.net.http.HttpResponse.BodyHandlers.ofString());
        }
    }

    private static void codexTranscript() {
        var message = obj("type", "item.completed");
        message.add("item", obj("type", "agent_message", "text", "{}"));
        String reply = message.toString();
        String end = obj("type", "turn.completed").toString();
        message.add("item", obj("type", "command_execution"));
        String tool = message.toString();
        check(ResolutionAgent.codexAnswer(String.join("\n", reply, end)).equals("{}"), "완료된 Codex 답변");
        for (String invalid : java.util.List.of(reply, String.join("\n", reply, reply, end),
                String.join("\n", tool, reply, end), String.join("\n", reply, end, end))) {
            try {
                ResolutionAgent.codexAnswer(invalid);
            } catch (IllegalArgumentException expected) {
                continue;
            }
            throw new AssertionError("잘못된 Codex 실행 기록 수락");
        }
    }

    public static void main(String[] args) throws Exception {
        codexTranscript();
        Path root = fixture();
        boolean live = args.length == 1 && args[0].equals("preview");
        var model = live ? null : fixed();
        try (var customer = InquiryPortal.forResolution(root, "customer-verified", TOOL, model);
             var ambiguous = InquiryPortal.forResolution(root, "customer-ambiguous", TOOL, model);
             var reviewer = InquiryPortal.forResolution(root, "customer-review", TOOL, model);
             var store = InquiryPortal.forResolution(root, "store-seogyo", TOOL, model);
             var otherStore = InquiryPortal.forResolution(root, "store-other", TOOL, model);
             var order = InquiryPortal.forResolution(root, "order", TOOL, model);
             var shipping = InquiryPortal.forResolution(root, "shipping", TOOL, model);
             var payment = InquiryPortal.forResolution(root, "payment", TOOL, model);
             var quality = InquiryPortal.forResolution(root, "quality", TOOL, model);
             var catalog = InquiryPortal.forResolution(root, "catalog", TOOL, model);
             var storeOperations = InquiryPortal.forResolution(root, "store-operations", TOOL, model);
             var otherCustomer = InquiryPortal.forResolution(root, "customer-other", TOOL, model);
             var guest = InquiryPortal.forResolution(root, "guest", TOOL, model);
             var product = InquiryPortal.forResolution(root, "product", TOOL, model)) {
            if (live || (args.length == 1 && args[0].equals("preview-fixed"))) {
                System.out.println(obj("root", root.toString(), "mode", live ? ResolutionAgent.LIVE : ResolutionAgent.FIXED,
                    "customer", customer.origin(), "ambiguous", ambiguous.origin(), "review", reviewer.origin(),
                    "store", store.origin(), "order", order.origin(), "shipping", shipping.origin(), "payment", payment.origin(),
                    "quality", quality.origin(), "catalog", catalog.origin(), "store_operations", storeOperations.origin(),
                    "guest",guest.origin(),"product",product.origin(),"other_customer",otherCustomer.origin()));
                System.out.flush();
                new CountDownLatch(1).await();
                return;
            }
            String pickupBody = args.length == 2 ? Files.readString(Path.of(args[0])) : PICKUP;
            String refundBody = args.length == 2 ? Files.readString(Path.of(args[1])) : REFUND;
            pickupJourney(root, customer, ambiguous, store, otherStore, order, pickupBody);
            otherJourneys(root, customer, shipping, order, payment, refundBody);
            unknown(root, customer, shipping);
            contextualHandoff(customer, catalog, order, payment);
            incompleteEpisode(root,customer,order,payment);
            agentBoundary(root, customer, reviewer, order, payment);
            productJourney(customer,otherCustomer,product,order,guest);
        }
    }
}
