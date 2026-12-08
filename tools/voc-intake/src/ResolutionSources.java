import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Local synthetic order, store, carrier and guidance records. The case journal is a separate reader. */
final class ResolutionSources {
    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\d,])(?:(\\d[\\d,]*)만)?(?:\\s*(\\d+)천)?(?:\\s*(\\d[\\d,]*))?\\s*원");
    private static final String DAY = "(그저께|그제|어제|오늘)";
    private static final String PERIOD = "(오전|오후|저녁|밤|아침)";
    private static final List<Pattern> PAID_WHEN = List.of(
        Pattern.compile(DAY + "\\s*" + PERIOD + "?(?=[^.!?]{0,16}(?:결제|카드|문자|빠져))"),
        Pattern.compile("(?:결제|카드 문자|승인 문자)[가은는이]?\\s*" + DAY + "\\s*" + PERIOD + "?"));
    static final Map<String,String> CLUES = Map.of("store", "매장명", "item", "상품명", "size", "사이즈",
        "id", "원문 주문번호", "amount", "결제액", "payment_day", "결제일", "payment_period", "결제 시간대");
    final Path directory;
    final SalesforceCaseEvidence caseEvidence;

    ResolutionSources(Path directory) { this(directory,SalesforceCaseEvidence.fromHost(directory.getParent())); }
    ResolutionSources(Path directory,SalesforceCaseEvidence evidence) { this.directory = directory;caseEvidence=evidence; }

    record Search(List<JsonObject> orders, List<String> clues) {}

    static String normal(String value) {
        return value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    static String value(JsonObject row, String key) { return VocIntake.string(row, key); }

    JsonArray records(String file) throws Exception {
        JsonElement rows = VocInboxRunner.read(directory.resolve(file)).get("records");
        VocIntake.require(rows != null && rows.isJsonArray() && rows.getAsJsonArray().size() <= 1000, "가상 원본 records 형식 또는 한도 오류");
        return rows.getAsJsonArray();
    }

    private JsonObject unique(String file, String key, String id) throws Exception {
        JsonObject found = null;
        for (JsonElement entry : records(file)) {
            JsonObject row = VocIntake.object(entry);
            if (!value(row, key).equals(id)) continue;
            VocIntake.require(found == null, "원본 식별자 중복");
            found = row;
        }
        return found;
    }

    List<JsonObject> ownedOrders(String customer) throws Exception {
        return records("orders.json").asList().stream().map(VocIntake::object)
            .filter(row -> customer.equals(value(row, "customer"))).toList();
    }

    Search search(String customer, String body, Instant received) throws Exception {
        List<JsonObject> owned = ownedOrders(customer);
        var publicFile = directory.resolve("public-catalog.json");
        VocInboxRunner.noLinks(publicFile);
        var publicCatalog = Files.exists(publicFile, LinkOption.NOFOLLOW_LINKS) ? records("public-catalog.json") : new JsonArray();
        String text = normal(body);
        Map<String, String> filters = new LinkedHashMap<>();
        for (String key : List.of("store", "item", "size", "id")) {
            Set<String> matched = new HashSet<>();
            Set<String> terms = new HashSet<>();
            for (JsonObject row : owned) terms.add(value(row, key));
            if (key.equals("store") || key.equals("item")) for (JsonElement entry : publicCatalog) {
                JsonObject published = VocIntake.object(entry);
                if (published.has(key)) terms.add(value(published, key));
            }
            for (String raw : terms) {
                boolean present = switch (key) {
                    case "size", "id" -> {
                        String allowed = key.equals("id") ? "A-Z0-9-" : "A-Z0-9";
                        yield Pattern.compile("(?i)(?<![" + allowed + "])" + Pattern.quote(raw) +
                            "(?![" + allowed + "])").matcher(body).find();
                    }
                    default -> text.contains(normal(raw));
                };
                if (present) matched.add(raw);
            }
            if (matched.size() > 1) return new Search(List.of(), List.of("서로 다른 주문 단서"));
            if (!matched.isEmpty()) filters.put(key, matched.iterator().next());
        }
        Set<Long> amounts;
        try { amounts = amounts(body); }
        catch (ArithmeticException | NumberFormatException invalid) { return new Search(List.of(), List.of("금액을 해석할 수 없음")); }
        if (amounts.size() > 1) return new Search(List.of(), List.of("서로 다른 금액 단서"));
        if (!amounts.isEmpty()) filters.put("amount", Long.toString(amounts.iterator().next()));
        Set<LocalDate> days = new HashSet<>();
        Set<String> periods = new HashSet<>();
        for (Pattern pattern : PAID_WHEN) {
            var paymentTime = pattern.matcher(body);
            while (paymentTime.find()) {
                days.add(received.atZone(SEOUL).toLocalDate().minusDays(switch (paymentTime.group(1)) {
                    case "오늘" -> 0;
                    case "어제" -> 1;
                    default -> 2;
                }));
                if (paymentTime.group(2) != null) periods.add(paymentTime.group(2));
            }
        }
        if (days.size() > 1 || periods.size() > 1) return new Search(List.of(), List.of("서로 다른 결제 시각 단서"));
        if (!days.isEmpty()) filters.put("payment_day", days.iterator().next().toString());
        if (!periods.isEmpty()) filters.put("payment_period", periods.iterator().next());
        List<String> clues = filters.keySet().stream().map(CLUES::get).toList();
        if (!filters.containsKey("id") && (!filters.containsKey("item") && !filters.containsKey("amount") ||
                filters.keySet().stream().filter(key -> !key.equals("payment_period") && !key.equals("size")).count() < 2))
            return new Search(List.of(), clues);
        return new Search(owned.stream().filter(row -> filters.entrySet().stream()
            .allMatch(f -> matches(row, f.getKey(), f.getValue()))).toList(), clues);
    }

    private static Set<Long> amounts(String body) {
        var amount = AMOUNT.matcher(body);
        Set<Long> values = new HashSet<>();
        while (amount.find()) {
            if (amount.group(1) == null && amount.group(2) == null && amount.group(3) == null) continue;
            long total = Math.addExact(Math.multiplyExact(number(amount.group(1)), 10000),
                Math.addExact(Math.multiplyExact(number(amount.group(2)), 1000), number(amount.group(3))));
            if (total > 0) values.add(total);
        }
        return values;
    }

    private static long number(String text) {
        return text == null ? 0 : Long.parseLong(text.replace(",", ""));
    }

    private static boolean matches(JsonObject row, String key, String expected) {
        if (key.equals("amount")) return expected.equals(Long.toString(row.get(key).getAsLong()));
        if (!key.startsWith("payment_")) return expected.equals(value(row, key));
        var paid = Instant.parse(value(row, "paid_at")).atZone(SEOUL);
        if (key.equals("payment_day")) return paid.toLocalDate().toString().equals(expected);
        int hour = paid.getHour();
        return switch (expected) {
            case "오전" -> hour < 12;
            case "오후" -> hour >= 12;
            case "아침" -> hour >= 5 && hour < 11;
            case "저녁" -> hour >= 17;
            case "밤" -> hour >= 20;
            default -> false;
        };
    }

    JsonObject policy(String kind) throws Exception { return unique("policies.json", "kind", kind); }
    JsonObject pickup(String order) throws Exception { return unique("pickup.json", "order_id", order); }
    JsonObject shipment(String order) throws Exception { return unique("shipment.json", "order_id", order); }

    List<JsonObject> refunds(String customer, String body, Instant received) throws Exception {
        String text = normal(body);
        if (!text.matches("(?s).*오늘[^.!?]{0,18}(카드|환불|입금|결제내역).*")) return List.of();
        LocalDate date = received.atZone(SEOUL).toLocalDate();
        return records("returns.json").asList().stream().map(VocIntake::object)
            .filter(row -> customer.equals(value(row, "customer")) && text.contains(normal(value(row, "item")))
                && LocalDate.parse(value(row, "refund_day")).equals(date)).toList();
    }

    JsonObject refundPayment(String id) throws Exception { return unique("refund-payment.json", "refund_id", id); }

    JsonObject ownOrder(String customer, String order) throws Exception {
        if (!order.matches("[A-Za-z0-9-]{3,64}")) return null;
        JsonObject found = unique("orders.json", "id", order.toUpperCase(Locale.ROOT));
        return found != null && customer.equals(value(found, "customer")) ? found : null;
    }

    String salesforceCustomer(JsonObject source) throws Exception {
        var file = directory.resolve("salesforce-customer-links.json");
        VocInboxRunner.noLinks(file);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS) || !source.has("ContactId") || !source.has("AccountId"))
            return null;
        String contact = value(source, "ContactId"), account = value(source, "AccountId");
        if (!contact.matches("003[A-Za-z0-9]{15}") || !account.matches("001[A-Za-z0-9]{15}")) return null;
        var link = unique("salesforce-customer-links.json", "contact_id", contact);
        return link != null && account.equals(value(link, "account_id")) ? value(link, "customer") : null;
    }

    List<JsonObject> orderPayments(String order) throws Exception {
        return records("order-payments.json").asList().stream().map(VocIntake::object)
            .filter(row -> order.equals(value(row, "order_id"))).toList();
    }

    private static final Pattern CHECKOUT_DATE = Pattern.compile(DAY + "(?:\\s*" + PERIOD + ")?(?=[^.!?]{0,12}(?:결제|카드|인증|시도))");

    static boolean hasCheckoutClues(String body) {
        return hasCheckoutDate(body) && hasSingleAmount(body);
    }

    static boolean hasCheckoutDate(String body) { return CHECKOUT_DATE.matcher(body).find(); }
    static boolean hasSingleAmount(String body) { return amounts(body).size() == 1; }

    List<JsonObject> checkouts(String customer, String body, Instant reference, String period) throws Exception {
        var statedAmounts = amounts(body);
        Set<LocalDate> dates = new HashSet<>();
        var clue = CHECKOUT_DATE.matcher(body);
        while (clue.find()) dates.add(reference.atZone(SEOUL).toLocalDate().minusDays(switch (clue.group(1)) {
            case "오늘" -> 0;
            case "어제" -> 1;
            default -> 2;
        }));
        if (statedAmounts.size() > 1 || dates.size() > 1) return List.of();
        return records("checkout-attempts.json").asList().stream().map(VocIntake::object)
            .filter(row -> customer.equals(value(row, "customer")))
            .filter(row -> {
                Instant at = Instant.parse(value(row, "attempted_at"));
                if (at.isBefore(reference.minus(Duration.ofHours(48))) || at.isAfter(reference)) return false;
                if (!dates.isEmpty() && !dates.contains(at.atZone(SEOUL).toLocalDate())) return false;
                if (!statedAmounts.isEmpty() && !statedAmounts.contains((long) WorkLedger.integer(row, "amount"))) return false;
                if (period == null) return true;
                // The answer supplies only the public time shown by the customer's checkout screen.
                String visible = at.atZone(SEOUL).format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"));
                return visible.equals(period.strip());
            }).toList();
    }

    List<JsonObject> ordersByCheckout(String customer, String attempt) throws Exception {
        return records("orders.json").asList().stream().map(VocIntake::object)
            .filter(row -> customer.equals(value(row, "customer")) && new JsonPrimitive(attempt).equals(row.get("checkout_attempt_id")))
            .toList();
    }

    JsonObject gateway(String checkout) throws Exception { return unique("checkout-gateway.json", "attempt_id", checkout); }

    record Readback(JsonObject record, boolean verified) {}

    Readback trace(String order, String tracking, boolean dispatch) throws Exception {
        String id = ReviewLedger.hash("synthetic-carrier-trace:" + order + ":" + tracking);
        return record("carrier-inbox", id, ResolutionWorkflow.json("channel", "SYNTHETIC_CARRIER",
            "order_id", order, "tracking", tracking, "status", "RECEIVED"), dispatch);
    }

    Readback guide(String inquiry, String customer, String text, boolean dispatch) throws Exception {
        return record("customer-inbox", inquiry, ResolutionWorkflow.json("channel", "SYNTHETIC_CUSTOMER",
            "case_identity", inquiry, "customer", customer, "text", text), dispatch);
    }

    JsonObject guidance(String inquiry, String customer) throws Exception {
        Path file = directory.resolve("customer-inbox").resolve(inquiry + ".json");
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        JsonObject record = VocInboxRunner.read(file);
        VocIntake.require(customer.equals(value(record, "customer")) && inquiry.equals(value(record, "case_identity")),
            "고객 안내 수신자 불일치");
        return record;
    }

    private Readback record(String inbox, String id, JsonObject request, boolean dispatch) throws Exception {
        Path box = directory.resolve(inbox), file = box.resolve(id + ".json");
        VocInboxRunner.noLinks(file);
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!dispatch) return new Readback(null, false);
            Files.createDirectories(box);
            JsonObject saved = request.deepCopy();
            saved.addProperty("receipt_id", id);
            saved.addProperty("received_at", Instant.now().toString());
            WorkLifecycle.persist(file, saved);
        }
        JsonObject actual = VocInboxRunner.read(file);
        boolean verified = id.equals(value(actual, "receipt_id")) &&
            request.entrySet().stream().allMatch(field -> field.getValue().equals(actual.get(field.getKey())));
        return new Readback(actual, verified);
    }
}
