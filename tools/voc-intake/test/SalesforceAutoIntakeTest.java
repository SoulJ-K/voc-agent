import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;

public final class SalesforceAutoIntakeTest {
    public static void main(String[] args) throws Exception {
        Path root = ResolutionPortalTest.fixture();
        var rows = new LinkedHashMap<String, JsonObject>();
        String timestamp = "2026-11-30T06:00:00.000+0000";
        var old = make("500AAAAAAAAAAAAAAA",timestamp);
        var fresh = make("500BBBBBBBBBBBBBBB",timestamp);
        rows.put(old.get("Id").getAsString(),old);
        var fixed = ResolutionPortalTest.fixed();
        try (var flow = new ResolutionWorkflow(root,fixed)) {
            var actor=flow.actor("crm-intake");
            SalesforceAutoIntake.Reader reader = query -> {
                var result = new JsonArray();
                for(var record:rows.values()) result.add(record);
                return result;
            };
            var watcher = new SalesforceAutoIntake(root,flow,actor,reader);
            watcher.poll();
            check(flow.list(actor).getAsJsonArray("cases").isEmpty(),"기존 문의 제외");
            rows.put(fresh.get("Id").getAsString(),fresh);
            watcher.poll();
            new SalesforceAutoIntake(root,flow,actor,reader).poll();
            var cases = flow.list(actor).getAsJsonArray("cases");
            check(cases.size()==1,"재시작과 중복 수신 후에도 한 건");
            var file=root.resolve("cases").resolve(cases.get(0).getAsJsonObject().get("case_identity").getAsString()+".json");
            var deadline=java.time.Instant.now().plusSeconds(12);
            var stored=VocInboxRunner.read(file);
            while(stored.get("status").getAsString().equals("INVESTIGATING") && java.time.Instant.now().isBefore(deadline)){
                Thread.sleep(20);
                stored=VocInboxRunner.read(file);
            }
            check(stored.get("status").getAsString().equals("READY") && stored.has("draft"),
                "Salesforce 반품 규정은 일반 정책 원본에서 확인해 초안을 준비합니다");
            check(stored.get("model_phase").getAsInt()==1,"조사 한 번만 시작");
        }
        System.out.println("PASS 신규 문의, 시작 시각 경계, 중복 수신, 재시작");
        mixedCases();
        queueOverflow();

    }
    private static void mixedCases() throws Exception {
        Path root = ResolutionPortalTest.fixture();
        Path systems = root.resolve("systems");
        String account = "001AAAAAAAAAAAAAAA", contact = "003AAAAAAAAAAAAAAA", alternate = "003BBBBBBBBBBBBBBB";
        records(systems, "salesforce-customer-links",
            ResolutionWorkflow.json("contact_id", contact, "account_id", account, "customer", "customer-verified"),
            ResolutionWorkflow.json("contact_id", alternate, "account_id", account, "customer", "customer-ambiguous"));
        var orders = VocInboxRunner.read(systems.resolve("orders.json"));
        for (var raw : orders.getAsJsonArray("records")) raw.getAsJsonObject().addProperty("currency","KRW");
        WorkLifecycle.persist(systems.resolve("orders.json"),orders);
        records(systems, "shipment",
            ResolutionWorkflow.json("order_id","F-SHIP-12","tracking","SYN-01","status","IN_TRANSIT"),
            ResolutionWorkflow.json("order_id","F-AMB-L","tracking","SYN-02","status","IN_TRANSIT"));
        var payment = ResolutionWorkflow.json("order_id","F-ONE","customer","customer-verified","status","CAPTURED","currency","KRW");
        payment.addProperty("amount", 89000);
        var firstCapture = ResolutionWorkflow.json("order_id", "F-SHIP-12", "customer", "customer-verified",
            "status", "CAPTURED", "currency", "KRW", "capture_id", "SYN-CAPTURE-1");
        long expectedCharge = WorkLedger.integer(new ResolutionSources(systems).ownOrder("customer-verified", "F-SHIP-12"), "amount");
        firstCapture.addProperty("amount", expectedCharge);
        var secondCapture = firstCapture.deepCopy();
        secondCapture.addProperty("capture_id", "SYN-CAPTURE-2");
        records(systems, "order-payments",payment,firstCapture,secondCapture);
        String now = Instant.now().toString();
        var policy = make("500CCCCCCCCCCCCCCC",now);
        var shipping = linked("500DDDDDDDDDDDDDDD",now,"배송 상태가 궁금합니다.",contact,account,"F-SHIP-12");
        var question = linked("500EEEEEEEEEEEEEEE",now,"어제 저녁 카드 결제된 플리스 재킷 7만 9천 원의 배송 상태가 궁금합니다.",alternate,account,null);
        var risk = linked("500FFFFFFFFFFFFFFF",now,"주문 금액과 카드 청구 금액이 다릅니다.",contact,account,"F-ONE");
        var doubleCharge = linked("500KKKKKKKKKKKKKKK", now, "같은 주문의 카드 청구 금액이 두 번 나왔습니다.",
            contact, account, "F-SHIP-12");
        var wrongOrder = linked("500GGGGGGGGGGGGGGG",now,"배송 상태가 궁금합니다.",contact,account,"F-OTHER");
        var wrongAccount = linked("500HHHHHHHHHHHHHHH",now,"배송 상태가 궁금합니다.",contact,"001BBBBBBBBBBBBBBB","F-SHIP-12");
        var contradictory = linked("500IIIIIIIIIIIIIII",now,"F-ONE의 배송 상태가 궁금합니다.",contact,account,"F-SHIP-12");
        var checkout = linked("500JJJJJJJJJJJJJJJ",now,"오늘 인증 화면에서 59,000원 결제 중 멈췄어요.",contact,account,null);
        String duplicateCaseId = caseId(doubleCharge);
        String accountId = "staff-payment-reviewer";
        var notificationGrant = ResolutionWorkflow.json("case_identity", duplicateCaseId, "staff_account", accountId,
            "slack_user", "U000000001", "expires_at", Instant.now().plusSeconds(120).toString());
        WorkLifecycle.persist(root.resolve(StaffNotifications.POLICY), notificationGrant);
        var missingBody = make("500AAAAAAAAAAAAAAB",now);
        missingBody.add("Description",JsonNull.INSTANCE);
        var feed = new ArrayList<JsonObject>();
        var adapter = new ResolutionAgent.Adapter(ResolutionAgent.FIXED,SalesforceAutoIntakeTest::mixedDecision);
        try (var flow = new ResolutionWorkflow(root,adapter)) {
            var intake = flow.actor("crm-intake");
            var watcher = new SalesforceAutoIntake(root,flow,intake,q -> VocIntake.JSON.toJsonTree(feed).getAsJsonArray());
            watcher.poll();
            feed.addAll(List.of(missingBody,policy,shipping,question,risk,wrongOrder,wrongAccount,contradictory,checkout,doubleCharge));
            watcher.poll();
            check(!await(root,missingBody,"HELD").has("model_phase"),"본문 없는 문의를 기록하고 나머지 문의의 접수를 계속함");
            check(await(root,policy,"READY").has("draft"),"일반 반품 정책 초안");
            check("F-SHIP-12".equals(value(await(root,shipping,"READY"),"order_id")),"CRM 연결과 소유권을 대조한 배송 초안");
            check(await(root,checkout,"READY").has("draft"),"주문번호 없이 소유한 결제 시도의 독립 원본으로 초안");
            check(!await(root,wrongOrder,"WAITING_TEAM").has("draft"),"다른 고객 주문 연결 차단");
            check(!await(root,wrongAccount,"WAITING_TEAM").has("draft"),"연락처와 계정 불일치 차단");
            check(!await(root,contradictory,"WAITING_TEAM").has("draft"),"원문과 CRM 주문 연결 불일치 차단");

            var duplicate = await(root, doubleCharge, "WAITING_APPROVAL");
            check(value(duplicate.getAsJsonObject("staff_task"), "body").contains("서로 다른 매입 기록 2건") &&
                !duplicate.has("draft") && !duplicate.has("operation"), "이중 결제 의심의 독립 매입 기록과 금전 조치 보류");
            var held = await(root,risk,"WAITING_APPROVAL");
            var task = held.getAsJsonObject("staff_task");
            String caseId = caseId(risk);
            String taskId = value(task,"id"), proof = value(task,"evidence_fingerprint");
            check(!held.has("draft") && !held.has("operation") && value(task,"kind").equals("PAYMENT_APPROVAL") &&
                value(task,"state").equals("PENDING_APPROVAL") && value(task,"assignee").equals("PAYMENT-TEST-001") &&
                value(task,"body").contains("79000원") && value(task,"body").contains("89000원"), "결제 권한자의 현재 판단 요청");
            verifyPaymentNotificationAndDecision(root, flow, adapter, duplicate, duplicateCaseId, accountId);
            notificationGrant.addProperty("case_identity", caseId);
            WorkLifecycle.persist(root.resolve(StaffNotifications.POLICY), notificationGrant);
            var paymentReviewer = flow.actor(accountId);
            var projected = flow.list(paymentReviewer).getAsJsonArray("cases").asList().stream()
                .map(JsonElement::getAsJsonObject).filter(c -> caseId.equals(value(c,"case_identity"))).findFirst().orElseThrow();
            check(value(projected,"case_number").equals(value(risk,"CaseNumber")) && NextAction.bool(projected,"can_payment_decide"),
                "결제 담당자 화면용 문의 번호와 권한");
            var approval = ResolutionWorkflow.json("case_identity",caseId,"task_id",taskId,
                "evidence_fingerprint",proof,"decision","REINVESTIGATE");
            reject(() -> flow.teamReport(intake,approval), "접수 계정에 결제 판단 권한 없음");
            reject(() -> flow.teamReport(flow.actor("payment"),approval), "결제팀 소속만으로 개인 판단을 제출할 수 없음");
            var wrongProof = approval.deepCopy();
            wrongProof.addProperty("evidence_fingerprint","forged");
            reject(() -> flow.teamReport(paymentReviewer,wrongProof), "다른 근거 거부");
            payment.addProperty("amount",99000);
            records(systems,"order-payments",payment,firstCapture,secondCapture);
            reject(() -> flow.teamReport(paymentReviewer,approval), "변경된 최신 결제 원본의 오래된 승인 거부");
            payment.addProperty("amount",89000);
            records(systems,"order-payments",payment,firstCapture,secondCapture);

            var waiting = await(root,question,"WAITING_CUSTOMER");
            check(value(waiting,"question_field").equals("size"),"여러 본인 주문 후보에서 필요한 사이즈 하나만 질문");
            check(waiting.get("model_phase").getAsInt() == 1,"자동 접수의 첫 번째 조사");
            watcher.poll();
            var restartedWatcher = new SalesforceAutoIntake(root,flow,intake,q -> VocIntake.JSON.toJsonTree(feed).getAsJsonArray());
            restartedWatcher.poll();
            check(flow.list(intake).getAsJsonArray("cases").size() == 10,"중복 조회와 감시 재시작으로 문의가 늘지 않음");
            check(value(stored(root,risk).getAsJsonObject("staff_task"),"id").equals(taskId) &&
                stored(root,risk).get("model_phase").getAsInt() == 1,"중복 수신으로 결제 판단 요청과 조사가 복제되지 않음");

            var reply = ResolutionWorkflow.json("case_identity",caseId(question),"answer","L");
            reject(() -> flow.answer(flow.actor("customer-other"),reply), "다른 고객의 추가 답변 거부");
            var owner = flow.actor("customer-ambiguous");
            var resumed = flow.answer(owner,reply);
            check(value(resumed,"case_identity").equals(caseId(question)),"확인된 소유자의 응답은 같은 문의를 재개");
            var answered = await(root, question, "READY");
            check(value(answered,"order_id").equals("F-AMB-L") && answered.get("model_phase").getAsInt()==2 &&
                value(answered,"body").equals(value(question,"Description")),"추가 답변과 현재 원본을 대조하고 원문 보존");

            flow.teamReport(paymentReviewer,approval);
            var rechecked = await(root,risk,"HELD");
            check(rechecked.get("model_phase").getAsInt()==2 && !rechecked.has("operation") &&
                value(rechecked.getAsJsonObject("staff_task"),"id").equals(taskId),"같은 문의에서 읽기 전용으로 결제 충돌 재확인");
            flow.teamReport(paymentReviewer,approval);
            check(stored(root,risk).get("model_phase").getAsInt()==2,"같은 판단 응답은 중복 실행하지 않음");
            var collaboration = risk.deepCopy();
            collaboration.addProperty("Id", "500LLLLLLLLLLLLLLL");
            feed.add(collaboration);
            restartedWatcher.poll();
            await(root, collaboration, "WAITING_APPROVAL");
            verifyStaffCollaboration(root, adapter, caseId(collaboration));
        }
        System.out.println("PASS 혼합 신규 문의 10건, 소유권·원본 검증, 중복, 추가 응답, 결제 승인 대기와 재조사");
    }

    private static void verifyPaymentNotificationAndDecision(Path root, ResolutionWorkflow flow, ResolutionAgent.Adapter adapter,
                                                              JsonObject duplicate, String caseId, String account) throws Exception {
        var grant = StaffNotifications.Grant.load(root);
        String password = UUID.randomUUID().toString();
        var tool = VocWorkflowTest.TOOL;
        var workspaces = new ArrayList<InquiryPortal>();
        var messages = new ArrayList<String>();
        try (var login = new StaffLogin(new StaffLogin.Credentials(Map.of(account, password, "payment", password)),
            tool.resolve("ui"), actor -> {
                var portal = InquiryPortal.forResolution(root, actor, tool, adapter);
                workspaces.add(portal);
                return portal;
            })) {
            StaffNotifications.Transport slack = (user, message, permission) -> {
                check(user.equals(grant.slackUser()) && permission.active(), "지정 결제 권한자의 가상 Slack 개인 메시지");
                messages.add(message);
                return new StaffNotifications.Delivery("D000000001", "1780000000.000100");
            };
            flow.notifyStaff(grant, login.origin(), slack);
            flow.notifyStaff(grant, login.origin(), slack);
            String detail = StaffNotifications.CASE_PATH + caseId;
            check(messages.equals(List.of(StaffNotifications.MESSAGE + login.origin() + detail)),
                "같은 이중 결제 의심 문의의 상세 링크를 한 번만 알림");
            var sameTeam = ResolutionWorkflow.json("account", "payment", "password", password);
            check(StaffSessionTest.request(login.origin(), detail, null, sameTeam.toString(), null).statusCode() == 403,
                "같은 결제팀도 개인 권한이 없으면 알림에서 상세 접근 불가");
            var credentials = ResolutionWorkflow.json("account", account, "password", password);
            var signed = StaffSessionTest.request(login.origin(), detail, null, credentials.toString(), null);
            check(signed.statusCode() == 200 &&
                value(VocIntake.parseObject(signed.body()), "url").endsWith("/#case/" + caseId),
                "알림 링크 로그인 뒤 같은 이중 결제 문의 상세로 이동");
            String cookie = signed.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
            var portal = workspaces.getLast();
            var view = StaffSessionTest.request(portal.origin(), "/api/view", cookie, null, null);
            check(view.statusCode() == 200, "권한자 작업함 응답");
            var cases = VocIntake.parseObject(view.body()).getAsJsonArray("cases");
            check(cases.size() == 1 && caseId.equals(value(cases.get(0).getAsJsonObject(), "case_identity")) &&
                NextAction.bool(cases.get(0).getAsJsonObject(), "can_payment_decide"), "지정 문의에만 결제 판단 표시");
            var task = duplicate.getAsJsonObject("staff_task");
            var decision = ResolutionWorkflow.json("case_identity", caseId, "task_id", value(task, "id"),
                "evidence_fingerprint", value(task, "evidence_fingerprint"), "decision", "KEEP_ON_HOLD");
            var submitted = StaffSessionTest.request(portal.origin(), "/api/resolution-team-report", cookie,
                decision.toString(), portal.token);
            check(submitted.statusCode() == 200 && value(VocIntake.parseObject(submitted.body()), "status").equals("HELD"),
                "권한자 화면의 판단 요청이 같은 문의를 조치 보류로 전환");
            var saved = WorkflowTest.read(root.resolve("cases").resolve(caseId + ".json"));
            check(value(saved.getAsJsonObject("staff_task"), "decision").equals("KEEP_ON_HOLD") && !saved.has("operation"),
                "판단은 저장하고 실제 금전 조치를 하지 않음");
        }
    }

    private static void verifyStaffCollaboration(Path root, ResolutionAgent.Adapter adapter, String caseId) throws Exception {
        String owner = "staff-payment-coordinator", expert = "staff-payment-expert", shipping = "staff-shipping";
        var roster = new JsonObject();
        roster.addProperty("synthetic", true);
        var members = new JsonArray();
        for (var entry : Map.of(owner, "결제팀", expert, "결제팀", shipping, "배송팀").entrySet()) {
            var member = ResolutionWorkflow.json("account", entry.getKey(), "team", entry.getValue(), "display_name", entry.getKey());
            var permissions = new JsonArray();
            if (entry.getKey().equals(expert)) permissions.add("PAYMENT_REVIEW");
            member.add("permissions", permissions);
            members.add(member);
        }
        roster.add("staff", members);
        WorkLifecycle.persist(root.resolve("collaboration-staff.json"), roster);
        var passwords = new HashMap<String, String>();
        for (String employee : List.of(owner, expert, shipping)) passwords.put(employee, UUID.randomUUID().toString());
        var portals = new HashMap<String, InquiryPortal>();
        var tool = VocWorkflowTest.TOOL;
        try (var login = new StaffLogin(new StaffLogin.Credentials(passwords), tool.resolve("ui"), employee -> {
            var portal = InquiryPortal.forResolution(root, employee, tool, adapter);
            portals.put(employee, portal);
            return portal;
        })) {
            var cookies = new HashMap<String, String>();
            for (var entry : passwords.entrySet()) {
                var credentials = ResolutionWorkflow.json("account", entry.getKey(), "password", entry.getValue());
                var response = StaffSessionTest.request(login.origin(), "/staff/login", null, credentials.toString(), null);
                check(response.statusCode() == 200, "가상 직원 개인 로그인");
                cookies.put(entry.getKey(), response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0]);
            }
            check(staffCase(portals.get(shipping), cookies.get(shipping), caseId) == null, "태그 전 다른 팀의 조회 범위 밖");
            var request = ResolutionWorkflow.json("case_identity", caseId, "id", UUID.randomUUID().toString(),
                "body", "배송팀 기록을 확인해 주세요", "target_team", "배송팀", "target_account", "");
            staffPost(portals.get(owner), cookies.get(owner), "comment", request);
            check(NextAction.bool(staffCase(portals.get(shipping), cookies.get(shipping), caseId).getAsJsonObject("collaboration"),
                "mentioned"), "팀 태그 후 같은 상세와 수신 표시");
            var mention = ResolutionWorkflow.json("case_identity", caseId, "id", UUID.randomUUID().toString(),
                "body", "결제 권한자 확인이 필요합니다", "target_team", "", "target_account", expert);
            staffPost(portals.get(shipping), cookies.get(shipping), "comment", mention);
            var reply = ResolutionWorkflow.json("case_identity", caseId, "id", UUID.randomUUID().toString(),
                "body", "두 매입 건을 함께 확인하겠습니다", "target_team", "", "target_account", "");
            staffPost(portals.get(expert), cookies.get(expert), "comment", reply);
            var before = staffCase(portals.get(owner), cookies.get(owner), caseId);
            check(!NextAction.bool(before, "can_payment_decide") && !before.has("model_history") &&
                !before.getAsJsonObject("staff_task").has("evidence_fingerprint") &&
                before.getAsJsonObject("collaboration").getAsJsonArray("comments").size() == 3,
                "같은 문의 댓글 3건과 일반 담당자의 결제 근거·판단 제한");
            String id = UUID.randomUUID().toString();
            staffPost(portals.get(owner), cookies.get(owner), "transfer-request",
                ResolutionWorkflow.json("case_identity", caseId, "id", id, "to_account", expert,
                    "due_at", Instant.now().plusSeconds(90).toString()));
            var pending = staffCase(portals.get(expert), cookies.get(expert), caseId);
            check(NextAction.bool(pending.getAsJsonObject("collaboration"), "can_accept_transfer") &&
                !NextAction.bool(pending, "can_payment_decide"), "권한자 수락 전 담당과 결제 판단 권한 유지");
            var accepted = staffPost(portals.get(expert), cookies.get(expert), "transfer-decision",
                ResolutionWorkflow.json("case_identity", caseId, "id", id, "decision", "ACCEPT"));
            check(value(accepted, "assigned_staff").equals(expert) && NextAction.bool(accepted, "can_payment_decide") &&
                accepted.getAsJsonObject("collaboration").getAsJsonArray("comments").size() == 3,
                "수락 뒤 같은 문의와 대화 이력을 유지하며 권한자에게 담당 이관");
        }
        System.out.println("PASS 같은 VOC 팀 태그·개인 태그·댓글 대화·개인 이관 수락과 판단 권한");
    }

    private static JsonObject staffCase(InquiryPortal portal, String cookie, String caseId) throws Exception {
        var view = StaffSessionTest.request(portal.origin(), "/api/view", cookie, null, null);
        check(view.statusCode() == 200, "직원 작업함 응답");
        return VocIntake.parseObject(view.body()).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
            .filter(row -> caseId.equals(value(row, "case_identity"))).findFirst().orElse(null);
    }

    private static JsonObject staffPost(InquiryPortal portal, String cookie, String action, JsonObject payload) throws Exception {
        var response = StaffSessionTest.request(portal.origin(), "/api/resolution-" + action, cookie, payload.toString(), portal.token);
        check(response.statusCode() == 200, "직원 협업 동작 " + action + " 응답 " + response.statusCode());
        return VocIntake.parseObject(response.body());
    }

    private static void queueOverflow() throws Exception {
        Path root = ResolutionPortalTest.fixture();
        var release = new CountDownLatch(1);
        var fixed = ResolutionPortalTest.fixed();
        var adapter = new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input -> {
            if (!release.await(10,TimeUnit.SECONDS)) throw new AssertionError("조사 대기열 시험 시간 초과");
            return fixed.model().decide(input);
        });
        var feed = new JsonArray();
        try (var flow = new ResolutionWorkflow(root,adapter)) {
            var intake = flow.actor("crm-intake");
            var watcher = new SalesforceAutoIntake(root,flow,intake,q -> feed);
            watcher.poll();
            for (int i=0;i<16;i++) feed.add(make("500" + String.format("%015d",i),Instant.now().toString()));
            watcher.poll();
            long queued = flow.list(intake).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(row -> value(row,"status").equals("RECEIVED")).count();
            check(queued == 3,"작업 대기열이 가득 차도 3건이 접수 상태로 보존");
            var scheduler = Executors.newSingleThreadScheduledExecutor();
            try {
                scheduler.scheduleWithFixedDelay(watcher::tick,0,50,TimeUnit.MILLISECONDS);
                release.countDown();
                for (var row : feed) {
                    var done = await(root,row.getAsJsonObject(),"READY");
                    check(done.get("model_phase").getAsInt()==1,"후속 자동 주기에 한 번 조사");
                }
            } finally {
                scheduler.shutdownNow();
                scheduler.awaitTermination(2,TimeUnit.SECONDS);
            }
        } finally {
            release.countDown();
        }
        System.out.println("PASS 16건 연속 접수와 작업 대기열 초과분 자동 처리");
    }

    private static JsonObject mixedDecision(JsonObject input) throws Exception {
        String body = value(input,"original");
        if (body.contains("반품 신청 기간") || body.contains("인증 화면")) return ResolutionPortalTest.fixed().model().decide(input);
        var observed = input.getAsJsonArray("observations");
        var tools = input.getAsJsonObject("tools");
        check(!input.toString().contains("003AAAAAAAAAAAAAAA") && !input.toString().contains("001AAAAAAAAAAAAAAA"),"모델에는 연결 식별자를 전달하지 않음");
        boolean payment = body.contains("청구 금액");
        String reason = payment ? "PAYMENT_RECONCILIATION" : "SHIPMENT_STATUS";
        String step = payment ? "READ_PAYMENT_RECONCILIATION" : "SEARCH_OWN_ORDER";
        var decision = ResolutionWorkflow.json("step",step,"argument","NONE");
        JsonArray evidence = new JsonArray();
        if (observed.isEmpty() && !tools.has(step)) advice(decision,"HANDOFF","SHIPPING",body);
        if (!observed.isEmpty()) {
            var last = observed.get(observed.size()-1).getAsJsonObject();
            var options = last.getAsJsonArray("options");
            if (options.contains(new JsonPrimitive("ASK:size"))) {
                advice(decision,"ASK","size",body);
                evidence.add(last.get("id"));
            } else if (options.contains(new JsonPrimitive("DRAFT:NONE"))) {
                decision.addProperty("step","DRAFT");
                evidence.add(last.get("id"));
            } else if (value(last,"status").equals("VERIFIED") && value(last,"tool").equals("SEARCH_OWN_ORDER")) {
                decision.addProperty("step","READ_SHIPMENT");
            } else {
                advice(decision,"HANDOFF","ORDER",body);
                evidence.add(last.get("id"));
            }
        }
        decision.add("evidence",evidence);
        if (input.has("scope_segments")) {
            var scope = new JsonArray();
            scope.add(ResolutionWorkflow.json("segment","S1","quote",body,"need",reason,"role","REQUEST"));
            decision.add("scope",scope);
        }
        return decision;
    }

    private static void advice(JsonObject decision, String step, String argument, String body) {
        decision.addProperty("step",step);
        decision.addProperty("argument",argument);
        var details = ResolutionWorkflow.json("quote",body,"target","배송 상태","reason","대상 주문을 확인할 단서가 필요합니다.",
            "missing_source","해당 문의의 주문 연결 원본","required_lookup","NONE");
        if (step.equals("HANDOFF")) details.addProperty("check","배송 상태를 확인할 주문 연결 원본을 대조해 주세요.");
        decision.add("details",details);
    }

    private static void records(Path systems,String name,JsonObject... rows) throws Exception {
        var data = new JsonObject();
        data.add("records",VocIntake.JSON.toJsonTree(rows));
        WorkLifecycle.persist(systems.resolve(name+".json"),data);
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void reject(Action action,String message) throws Exception {
        try {
            action.run();
            throw new AssertionError(message);
        } catch (IllegalArgumentException rejected) {
            check(!rejected.getMessage().isBlank(),message);
        }
    }

    private static String value(JsonObject row,String field) { return VocIntake.string(row,field); }

    private static String caseId(JsonObject source) { return ResolutionWorkflow.crmIdentity(value(source,"Id")); }

    private static JsonObject stored(Path root,JsonObject source) throws Exception {
        return VocInboxRunner.read(root.resolve("cases").resolve(caseId(source)+".json"));
    }

    private static JsonObject await(Path root,JsonObject source,String expected) throws Exception {
        Instant limit = Instant.now().plusSeconds(12);
        do {
            var row = stored(root,source);
            String status = value(row,"status");
            if (!Set.of("INVESTIGATING","RECEIVED").contains(status)) {
                check(status.equals(expected),value(source,"Id") + " 예상 상태 " + expected + ", 실제 " + status +
                    (row.has("model_history") ? " · "+row.get("model_history") : ""));
                return row;
            }
            Thread.sleep(20);
        } while (Instant.now().isBefore(limit));
        throw new AssertionError("자동 조사 종료 시간 초과: "+value(source,"Id"));
    }

    private static JsonObject linked(String id,String time,String body,String contact,String account,String order) {
        var row = make(id,time);
        row.addProperty("Description",body);
        row.addProperty("ContactId",contact);
        row.addProperty("AccountId",account);
        row.addProperty("Order_Number__c",order);
        return row;
    }

    static JsonObject make(String id,String time) {
        var row=ResolutionWorkflow.json("Id",id,"Subject","[FASHION-AUTO-TEST] 가상 문의","CaseNumber",id.substring(3, 8),"Description","반품 신청 기간이 며칠인지 규정이 궁금합니다.","Origin","Web","CreatedDate",time);
        for(String key:List.of("Product__c","Order_Number__c","ContactId","AccountId","AssetId")) row.add(key,JsonNull.INSTANCE);
        return row;
    }
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
}
