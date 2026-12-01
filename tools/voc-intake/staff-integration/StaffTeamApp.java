import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

/** Compiled with the team-questions source set. The team directory owns the reviewer mapping. */
public final class StaffTeamApp {
    static StaffLogin start(Path registry,Path tool) throws Exception {
        var pins=new HashMap<String,String>();
        for(String account:TeamQuestions.ACCOUNTS.keySet())
            pins.put(account,System.getenv("VOC_DEMO_"+account.toUpperCase(Locale.ROOT)+"_PASSWORD"));
        return new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
            account->InquiryPortal.forTeam(registry,account,tool));
    }
    private static void await(StaffLogin app) throws InterruptedException {
        System.out.println(app.origin());System.out.flush();new CountDownLatch(1).await();
    }

    private static void runNotifications(Path root,Path tool) throws Exception {
        root=VocInboxRunner.scratchPath(root);
        Path directory=root;
        var grant=StaffNotifications.Grant.load(directory);
        VocIntake.require(grant!=null && grant.active(),"만료되지 않은 단일 가상 문의 발송 범위가 필요합니다");
        String pin=System.getenv("VOC_STAFF_REVIEWER_PASSWORD");
        VocIntake.require(pin!=null && pin.length()>=12,"가상 개인 검토 계정 비밀번호가 필요합니다");
        int port=Integer.parseInt(Objects.requireNonNullElse(System.getenv("VOC_STAFF_PORT"),"0"));
        var slack=StaffNotifications.slack(System.getenv("VOC_STAFF_SLACK_BOT_TOKEN"));
        var credentials=new StaffLogin.Credentials(Map.of(grant.account(),pin));
        try(var workflow=new ResolutionWorkflow(directory);
            var login=new StaffLogin(credentials,tool.resolve("ui"),account->InquiryPortal.forResolution(directory,account,tool),port);
            var worker=Executors.newSingleThreadScheduledExecutor()) {
            worker.scheduleWithFixedDelay(()->{
                try {workflow.notifyStaff(grant,login.origin(),slack);}
                catch(Exception unavailable){System.err.println("담당자 알림 상태를 확인해 주세요.");}
            },0,10,TimeUnit.SECONDS);
            await(login);
        }
    }

    private static void runCollaboration(Path root, Path tool) throws Exception {
        Path directory = VocInboxRunner.scratchPath(root);
        var roster = CaseStaffAccess.load(directory);
        VocIntake.require(!roster.isEmpty(), "가상 직원 목록이 필요합니다");
        String configured = System.getenv("VOC_COLLABORATION_PASSWORDS");
        VocIntake.require(configured != null, "가상 직원별 로그인 비밀번호 설정이 필요합니다");
        var values = VocIntake.parseObject(configured);
        VocIntake.require(values.keySet().equals(roster.keySet()), "가상 직원마다 로그인 비밀번호 하나가 필요합니다");
        Map<String, String> pins = new HashMap<>();
        for (String account : roster.keySet()) pins.put(account, VocIntake.string(values, account));
        VocIntake.require(new HashSet<>(pins.values()).size() == pins.size(), "가상 직원별 비밀번호는 서로 달라야 합니다");
        int port = Integer.parseInt(Objects.requireNonNullElse(System.getenv("VOC_STAFF_PORT"), "0"));
        try (var login = new StaffLogin(new StaffLogin.Credentials(pins), tool.resolve("ui"),
            account -> InquiryPortal.forResolution(directory, account, tool), port)) {
            await(login);
        }
    }

    public static void main(String[] args) throws Exception {
        Path tool=Path.of(System.getProperty("voc.tool.home"));
        if (args.length == 2 && args[0].equals("--resolution-collaboration")) {
            runCollaboration(Path.of(args[1]), tool);
            return;
        }
        if(args.length==2 && args[0].equals("--resolution-notifications")) {
            runNotifications(Path.of(args[1]),tool);
            return;
        }
        if(args.length!=1) throw new IllegalArgumentException("합성 수신 장부 경로가 필요합니다.");
        try(var app=start(Path.of(args[0]),tool)){
            await(app);
        }
    }
}
