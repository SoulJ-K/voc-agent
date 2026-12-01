import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.*;

public final class StaffNotificationsTest {
    private static void check(boolean value, String meaning) { WorkflowTest.require(value, meaning); }

    static JsonObject waitingCase(Path root) throws Exception {
        String id = UUID.randomUUID().toString();
        var row = ResolutionWorkflow.json("id",id,"customer","guest:"+id.replace("-",""),"owner","결제팀",
            "body","가상 고객 문의 원문", "status","WAITING_TEAM","headline","담당자 확인 필요","crm_subject","가상 문의 제목");
        row.addProperty("auto_intake",true);
        row.add("history",new JsonArray());
        row.add("origin_context",ResolutionWorkflow.json("entry","SALESFORCE_CASE","case_number","00001234"));
        row.add("staff_task",ResolutionWorkflow.json("id",UUID.randomUUID().toString(),"target","결제팀","body","가상 결제 원본과 초안 내부 내용",
            "state","WAITING","permission","READ_ONLY_REVIEW"));
        persist(root,row);
        return row;
    }

    static void persist(Path root, JsonObject row) throws Exception {
        var directory = Files.createDirectories(root.resolve("cases"));
        WorkLifecycle.persist(directory.resolve(row.get("id").getAsString()+".json"),row);
    }

    private static final String ACCOUNT = "staff-payment-reviewer";
    private static final String MEMBER = "U000000001";
    private static final String CHANNEL = "D000000001";
    private static final String TIMESTAMP = "1780000000.000100";

    static String value(JsonObject object, String field) { return VocIntake.string(object,field); }
    static JsonObject grant(Path root, String id, Instant expiry) throws Exception {
        var configuration = ResolutionWorkflow.json("case_identity",id,"staff_account",ACCOUNT,"slack_user",MEMBER,
            "expires_at",expiry.toString());
        WorkLifecycle.persist(root.resolve(StaffNotifications.POLICY),configuration);
        return configuration;
    }

    static JsonObject attempt(Path root, JsonObject row) throws Exception {
        return WorkflowTest.read(root.resolve("staff-notification-attempts")
            .resolve(value(row,"id")+"-"+value(row.getAsJsonObject("staff_task"),"id")+".json"));
    }

    static void uncertain() throws Exception {
        var root = ResolutionPortalTest.fixture();
        var row = waitingCase(root);
        grant(root,value(row,"id"),Instant.now().plusSeconds(600));
        var approved = StaffNotifications.Grant.load(root);
        var posts = new ArrayList<String>();
        StaffNotifications.Transport lost = (user,text,permitted) -> {
            check(permitted.active(),"전송 직전 권한이 있습니다");
            posts.add(text);
            throw new IOException("가상 Slack 응답 유실");
        };
        for(int restart=0;restart<2;restart++) try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            workflow.notifyStaff(approved,"http://127.0.0.1:8000",lost);
        }
        check(posts.size()==1 && value(attempt(root,row),"state").equals("RESULT_UNKNOWN"),"응답 유실 및 재시작 시 자동 재전송 방지");
    }

    static void slackPostResponse(String body, String state, String reason) throws Exception {
        var root = ResolutionPortalTest.fixture();
        var row = waitingCase(root);
        grant(root, value(row, "id"), Instant.now().plusSeconds(600));
        var approved = StaffNotifications.Grant.load(root);
        var transport = StaffNotifications.slack((method, payload) -> {
            if (method.equals("conversations.open")) {
                var response = new JsonObject();
                response.add("channel", ResolutionWorkflow.json("id", CHANNEL));
                return response;
            }
            return StaffNotifications.response(200, body);
        });
        try (var workflow = new ResolutionWorkflow(root, ResolutionPortalTest.fixed())) {
            workflow.notifyStaff(approved, "http://127.0.0.1:8000", transport);
        }
        var receipt = attempt(root, row);
        check(value(receipt, "state").equals(state) && value(receipt, "reason").equals(reason),
            "Slack 응답의 명시적 거부와 확인 불가를 구분: " + reason);
    }

    static void revokedBeforePost() throws Exception {
        var root = ResolutionPortalTest.fixture();
        var row = waitingCase(root);
        grant(root,value(row,"id"),Instant.now().plusSeconds(600));
        var approved = StaffNotifications.Grant.load(root);
        StaffNotifications.Transport revoke = StaffNotifications.slack((method,payload)->{
            check(method.equals("conversations.open"),"개인 채널 확인 뒤 권한이 회수되면 메시지는 발송되지 않아야 합니다");
            Files.delete(root.resolve(StaffNotifications.POLICY));
            var dm = new JsonObject();
            dm.add("channel",ResolutionWorkflow.json("id",CHANNEL));
            return dm;
        });
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            workflow.notifyStaff(approved,"http://127.0.0.1:8000",revoke);
        }
        check(value(attempt(root,row),"state").equals("NOT_SENT"),"권한 회수로 메시지를 보내지 않은 기록");
    }

    public static void main(String[] args) throws Exception {
        var root = ResolutionPortalTest.fixture();
        var row = waitingCase(root);
        var other = waitingCase(root);
        String id = value(row,"id"), path = StaffNotifications.CASE_PATH+id;
        String pin = UUID.randomUUID().toString();
        var tool = VocWorkflowTest.TOOL;
        var workspaces = new ArrayList<InquiryPortal>();
        var model = ResolutionPortalTest.fixed();
        try (var workflow = new ResolutionWorkflow(root,model);
             var login = new StaffLogin(new StaffLogin.Credentials(Map.of(ACCOUNT,pin,"payment",pin)),tool.resolve("ui"),
                account->{
                    var portal=InquiryPortal.forResolution(root,account,tool,model);
                    workspaces.add(portal);
                    return portal;
                })) {
            var sameTeam = workflow.list(workflow.actor("payment")).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(!sameTeam.get("can_team_report").getAsBoolean(),"결제팀 소속만으로 판단을 제출할 수 없어야 합니다");
            var report = ResolutionWorkflow.json("case_identity", id, "task_id", value(row.getAsJsonObject("staff_task"),"id"),
                "report", "가상 원본을 확인했습니다");
            WorkflowTest.rejected(()->workflow.teamReport(workflow.actor("payment"),report));
            var headers = StaffSessionTest.request(login.origin(),path,null,null,null);
            check(headers.statusCode()==200 && headers.body().contains("직원 로그인") &&
                !headers.body().contains(value(row,"body")),"미로그인 링크에는 로그인 화면만 표시");

            var denied = StaffSessionTest.request(login.origin(),path,null,
                ResolutionWorkflow.json("account","payment","password",pin).toString(),null);
            check(denied.statusCode()==403 && denied.headers().firstValue("Set-Cookie").isEmpty(),"같은 팀이라도 권한 없는 직원 링크 차단");
            String credentials = ResolutionWorkflow.json("account",ACCOUNT,"password",pin).toString();
            grant(root,id,Instant.now().minusSeconds(1));
            check(StaffSessionTest.request(login.origin(),path,null,credentials,null).statusCode()==403,"만료된 개인 권한 차단");
            var configuration = grant(root,id,Instant.now().plusSeconds(600));
            WorkflowTest.rejected(()->InquiryPortal.forResolution(root,ACCOUNT,tool,model));
            var approved = StaffNotifications.Grant.load(root);
            var calls = new ArrayList<String>();
            StaffNotifications.Transport fake = StaffNotifications.slack((method,payload)->{
                calls.add(method);
                if(method.equals("conversations.open")) {
                    VocIntake.fields(payload,"users");
                    check(MEMBER.equals(value(payload,"users")),"권한자의 Slack 개인 사용자 ID만 조회");
                    var dm = new JsonObject();
                    dm.add("channel",ResolutionWorkflow.json("id",CHANNEL));
                    return dm;
                }
                VocIntake.fields(payload,"channel","text","unfurl_links","unfurl_media");
                check(method.equals("chat.postMessage") && CHANNEL.equals(value(payload,"channel")) &&
                    (StaffNotifications.MESSAGE+login.origin()+path).equals(value(payload,"text")) &&
                    !NextAction.bool(payload,"unfurl_links") && !NextAction.bool(payload,"unfurl_media"),"개인 메시지 최소 본문과 미리보기 비활성화");
                return ResolutionWorkflow.json("channel",CHANNEL,"ts",TIMESTAMP);
            });

            row.addProperty("status","READY");
            persist(root,row);
            workflow.notifyStaff(approved,login.origin(),fake);
            row.addProperty("status","WAITING_TEAM");
            persist(root,row);
            Files.createFile(root.resolve("stop"));
            workflow.notifyStaff(approved,login.origin(),fake);
            Files.delete(root.resolve("stop"));
            configuration.addProperty("expires_at",Instant.now().minusSeconds(1).toString());
            WorkLifecycle.persist(root.resolve(StaffNotifications.POLICY),configuration);
            workflow.notifyStaff(approved,login.origin(),fake);
            check(calls.isEmpty(),"준비 완료·중지·권한 만료 시 발송 없음");
            grant(root,id,Instant.now().plusSeconds(600));
            var resumed = StaffNotifications.Grant.load(root);

            try(var second=new ResolutionWorkflow(root,model);var threads=Executors.newFixedThreadPool(2)) {
                var first=threads.submit(()->{workflow.notifyStaff(resumed,login.origin(),fake);return null;});
                var concurrent=threads.submit(()->{second.notifyStaff(resumed,login.origin(),fake);return null;});
                first.get(10,TimeUnit.SECONDS);
                concurrent.get(10,TimeUnit.SECONDS);
            }
            check(calls.equals(List.of("conversations.open","chat.postMessage")),"동시 확인에서도 건당 1회 발송");
            var posted = attempt(root,row);
            check(value(posted,"state").equals("SLACK_ACCEPTED") && value(posted,"channel").equals(CHANNEL)
                && value(posted,"message_ts").equals(TIMESTAMP),"Slack 접수 응답과 수신 확인용 정보 보존");

            var signed = StaffSessionTest.request(login.origin(),path,null,credentials,null);
            check(signed.statusCode()==200 && value(VocIntake.parseObject(signed.body()),"url").endsWith("/#case/"+id),"인증 뒤 기존 문의 상세로 이동");
            String cookie=signed.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
            var portal = workspaces.getLast();
            var detail=StaffSessionTest.request(portal.origin(),"/api/view",cookie,null,null);
            var cases=VocIntake.parseObject(detail.body()).getAsJsonArray("cases");
            check(cases.size()==1,"개인 계정은 승인된 문의 한 건만 열람");
            var visible=cases.get(0).getAsJsonObject();
            check(value(visible,"case_identity").equals(id) && value(visible.getAsJsonObject("origin_context"),"case_number").equals("00001234") &&
                NextAction.bool(visible,"can_team_report"),"내부 문의 식별자·Salesforce 원문 번호·판단 권한 연결");
            check(StaffSessionTest.request(login.origin(),path,cookie,null,null).headers().firstValue("Location").orElseThrow()
                .endsWith("/#case/"+id),"이미 로그인한 권한자의 직접 링크도 같은 상세로 이동");
            check(StaffSessionTest.request(login.origin(),StaffNotifications.CASE_PATH+value(other,"id"),cookie,null,null).statusCode()==403,
                "다른 결제 문의 링크 차단");
            var allowed = StaffSessionTest.request(portal.origin(),"/api/resolution-team-report",cookie,report.toString(),portal.token);
            check(allowed.statusCode()==200 &&
                value(WorkflowTest.read(root.resolve("cases").resolve(id+".json")).getAsJsonObject("staff_report"),"reviewer").equals(ACCOUNT),
                "개인 권한자의 판단 결과를 기존 재개 경로와 기록에 연결");
            Path caseFile = root.resolve("cases").resolve(id+".json");
            Instant deadline = Instant.now().plusSeconds(5);
            while (value(WorkflowTest.read(caseFile),"status").equals("INVESTIGATING") && Instant.now().isBefore(deadline))
                Thread.sleep(20);
            check(!value(WorkflowTest.read(caseFile),"status").equals("INVESTIGATING"),"가상 조사 작업이 종료됨");

            grant(root,id,Instant.now().minusSeconds(1));
            check(StaffSessionTest.request(login.origin(),path,cookie,null,null).statusCode()==403 &&
                StaffSessionTest.request(portal.origin(),"/api/view",cookie,null,null).statusCode()==403,
                "만료 전 세션의 링크와 데이터 접근 재검사");
        }
        uncertain();
        revokedBeforePost();
        slackPostResponse("{\"ok\":false,\"error\":\"messages_tab_disabled\"}", "NOT_SENT", "post_messages_tab_disabled");
        slackPostResponse("{}", "RESULT_UNKNOWN", "post_response_unverified");
        System.out.println("PASS 개인 목적지·최소 본문·동시 중복 차단·결과 불명·권한 검증·상세와 판단 제출");
    }
}
