import com.google.gson.*;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Memory-only selection over Catalog-validated, caller-visible minimal inquiry rows.
 * Does not grant access, query an external source, merge inquiries, or run work.
 */
public final class RelatedInquiryLookup {
    private static final List<String> FIELDS = List.of(
            "case_identity", "inquiry_id", "order_id", "subject", "status", "reported_at", "detail_available");

    private RelatedInquiryLookup() {}

    /** Catalog must already enforce path, caller permission, and record integrity. */
    static JsonObject select(JsonArray visibleInquiries, String reportedOrderId) {
        require(visibleInquiries != null, "visibleInquiries array required");
        JsonObject result = new JsonObject();
        result.addProperty("order_id", reportedOrderId);
        boolean validOrder = reportedOrderId != null && reportedOrderId.matches("[A-Za-z0-9_-]{1,100}");
        result.addProperty("query_status", validOrder ? "VALID" : "INVALID_NOT_GROUPED");
        result.addProperty("current_external_verified", false);
        JsonArray inquiries = new JsonArray();
        result.add("inquiries", inquiries);
        Map<String, JsonObject> seen = new HashMap<>();
        for (JsonElement value : visibleInquiries) {
            JsonObject row = project(value);
            JsonObject previous = seen.putIfAbsent(row.get("inquiry_id").getAsString(), row);
            if (previous != null) {
                require(previous.equals(row), "duplicate inquiry_id body conflict");
                continue;
            }
            if (validOrder && !row.get("order_id").isJsonNull()
                    && row.get("order_id").getAsString().equals(reportedOrderId)) {
                inquiries.add(row);
            }
        }
        return result;
    }

    private static JsonObject project(JsonElement value) {
        require(value != null && value.isJsonObject(), "inquiry row object required");
        JsonObject row = value.getAsJsonObject();
        for (String field : FIELDS) require(row.has(field), "missing field: " + field);
        for (String field : List.of("case_identity", "inquiry_id", "subject", "status")) string(row, field);
        if (!row.get("order_id").isJsonNull()) {
            require(string(row, "order_id").matches("[A-Za-z0-9_-]{1,100}"), "invalid order_id");
        }
        if (!row.get("reported_at").isJsonNull()) {
            String reportedAt = string(row, "reported_at");
            try {
                Instant.parse(reportedAt);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("RELATED_INQUIRY_INPUT_REJECTED: invalid reported_at");
            }
        }
        require(row.get("detail_available").isJsonPrimitive()
                && row.getAsJsonPrimitive("detail_available").isBoolean(), "detail_available boolean required");
        JsonObject projected = new JsonObject();
        for (String field : FIELDS) projected.add(field, row.get(field).deepCopy());
        return projected;
    }

    private static String string(JsonObject row, String field) {
        JsonElement value = row.get(field);
        require(value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString(),
                "string required: " + field);
        String text = value.getAsString();
        require(!text.isBlank(), "nonblank string required: " + field);
        return text;
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException("RELATED_INQUIRY_INPUT_REJECTED: " + reason);
    }
}
