import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/** One discovered Case, using local synthetic order and CRM sources throughout. */
public final class SundayJourneyTest {
    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static JsonObject view(String origin) throws Exception {
        return DisplayPolicyPortalTest.get(origin);
    }

    public static void main(String[] args) throws Exception {
        // The discovery page also contains an independent Case to detect accidental cross-Case updates.
        var f = InquiryPortalReflectionTest.fixture();
        String caseId = f.scope().caseId();
        String identity = SalesforceAdapter.identity(caseId, "500");
        String order = VocIntake.string(f.discovery().first(), "Order_Number__c");
        Path other = SalesforceDiscoveryTest.flow(f.discovery(), "500000000000002");
        var otherBefore = InquiryCatalogTest.hashes(other);
        JsonObject original = VocWorkflow.load(f.flow());
        try (var portal = InquiryPortalReflectionTest.configured(f)) {
            JsonObject inbox = view(portal.origin());
            JsonObject row = inbox.getAsJsonArray("inquiries").asList().stream()
                .map(element -> element.getAsJsonObject())
                .filter(item -> identity.equals(VocIntake.string(item, "case_identity")))
                .findFirst().orElseThrow();
            check("결제는 됐는데 점포에 주문이 안 보여요".equals(VocIntake.string(row, "subject"))
                && order.equals(VocIntake.string(row, "order_id"))
                && "WAITING_HUMAN".equals(VocIntake.string(row, "status")), "discovered source must match the waiting inquiry");
            JsonObject facet = inbox.getAsJsonObject("facets").getAsJsonObject(identity);
            check(facet.getAsJsonArray("teams").asList().stream().anyMatch(team -> "ORDER_OPERATIONS".equals(team.getAsString()))
                && NextAction.bool(facet, "claimable_review"), "assigned department and available review");
            String detail = InquiryPortalReflectionTest.open(portal, identity);
            String token = InquiryPortalTest.token(InquiryPortalTest.request(detail, "GET", "/", null, null, null));
            JsonObject before = view(detail);
            JsonObject request = before.getAsJsonObject("summary").getAsJsonObject("human_request");
            check("REQUEST_SCREEN_FILTER_REVIEW".equals(VocIntake.string(request, "needed_action"))
                && Files.isRegularFile(Path.of(VocIntake.string(request, "evidence_record"))), "concrete human action with evidence");
            check(ScreenReviewTest.http(f.flow(), "POST") == 1 && InquiryPortalReflectionTest.posts(f) == 0,
                "authorized order action precedes any CRM comment");
            InquiryPortalReflectionTest.post(detail, token, "/api/accept", InquiryReflectionTest.accept(f.flow()));
            check(NextAction.bool(view(portal.origin()).getAsJsonObject("facets").getAsJsonObject(identity), "my_response_required"),
                "reviewer owns the waiting action after acceptance");

            // The synthetic staff member actually changes the store filter before reporting it.
            ScreenReviewTest.humanFix(f.flow());
            long reads = ScreenReviewTest.http(f.flow(), "GET");
            InquiryPortalReflectionTest.post(detail, token, "/api/reply", ScreenReviewTest.reply(f.flow(), "sunday-verified-fix", "CORRECTION_REPORTED"));
            JsonObject after = view(detail);
            JsonObject summary = after.getAsJsonObject("summary");
            for (String key : List.of("workflow_id", "inquiry_id", "work_id", "action_id")) {
                check(original.get(key).equals(summary.get(key)), "same inquiry through restart of processing: " + key);
            }
            JsonObject source = Investigator.read(WorkflowTest.orderBackend(f.flow()).resolve("service.json"));
            JsonObject merchant = source.getAsJsonObject("origins").getAsJsonObject("merchant");
            for (String key : List.of("accepted_orders", "visible_orders")) {
                check(merchant.getAsJsonArray(key).asList().stream().anyMatch(value -> order.equals(value.getAsString())), "order source: " + key);
            }
            JsonObject facts = summary.getAsJsonObject("last_verified_facts");
            check(ScreenReviewTest.http(f.flow(), "GET") > reads && ScreenReviewTest.http(f.flow(), "POST") == 1
                && NextAction.bool(facts, "accepted") && NextAction.bool(facts, "visible"), "independent follow-up reads without a second send");
            check("RESOLVED".equals(DraftCloseoutIntegrationTest.state(after, "symptom"))
                && "READY_FOR_CLOSEOUT".equals(VocIntake.string(summary, "status"))
                && "HUMAN_CLOSEOUT_AND_CRM_REFLECTION".equals(VocIntake.string(summary, "next_action"))
                && !NextAction.bool(summary, "resolved") && "NOT_SENT".equals(VocIntake.string(summary, "customer_response_status")),
                "symptom resolved, human closeout pending, no customer delivery");
            String draft = after.has("customer_draft") ? VocIntake.string(after.getAsJsonObject("customer_draft"), "text")
                : VocIntake.string(after, "customer_guidance_draft");
            check(draft.contains(order) && draft.contains("접수를 확인했습니다") && draft.contains("목록에도 표시됐습니다"),
                "draft states the verified acceptance and visibility of this order");
            check("VERIFIED".equals(DraftCloseoutIntegrationTest.state(after, "crm_reflection"))
                && InquiryPortalReflectionTest.posts(f) == 1, "one verified reflection");
            JsonObject sf = Investigator.read(f.sfState());
            var reader = SalesforceAdapter.SfReader.forTest(f.scope(), f.fake());
            JsonObject page = reader.commentPage(f.scope(), Instant.parse(VocIntake.string(sf, "query_since")));
            JsonArray comments = page.getAsJsonObject("query_result").getAsJsonArray("records");
            check(comments.size() == 1, "independent query reads exactly one comment");
            JsonObject comment = comments.get(0).getAsJsonObject();
            check(SalesforceAdapter.sameId(caseId, VocIntake.string(comment, "ParentId"), "500")
                && !NextAction.bool(comment, "IsPublished") && !NextAction.bool(reader.caseRecord(caseId), "IsClosed"),
                "original Case, internal comment, Case remains open");
            String body = VocIntake.string(comment, "CommentBody");
            JsonObject result = VocIntake.parseObject(body.lines().filter(line -> line.startsWith("{")).findFirst().orElseThrow());
            for (String key : List.of("workflow_id", "inquiry_id", "work_id", "action_id", "status", "next_action",
                    "resolved", "customer_response_status", "last_verified_facts", "inquiry_responsible_role", "work_responsible_role")) {
                check(result.get(key) != null && result.get(key).equals(summary.get(key)), "comment readback vs verified detail: " + key);
            }
            check(otherBefore.equals(InquiryCatalogTest.hashes(other)), "independent inquiry is unchanged");
            System.out.println("PASS sunday.same-case-discovery-assignment-human-correction-independent-verification-draft-crm");
            System.out.println("SYNTHETIC_FLOW=" + f.flow());
            System.out.println("SYNTHETIC_CRM_AUDIT=" + f.audit());
        }
    }
}
