import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Public runtime: real intake/investigation AI, original credentials and existing workflow. */
public final class VocConsoleApp {
    private static volatile InquiryPortal observer;
    private static volatile boolean running;
    private static volatile String recovery="저장 기록 확인 중";
    static JsonObject status() throws Exception {
        if(!running)return null;
        var out=ResolutionWorkflow.json("investigation_model",ResolutionAgent.INVESTIGATION_LIVE,"intake_model",ResolutionAgent.INTAKE_LIVE,
            "model",ResolutionAgent.MODEL,"actions","INQUIRY_ONLY");
        if(observer!=null)out.add("automatic_intake",observer.automationView());
        out.addProperty("portal_recovery",recovery);
        return out;
    }
    static Map<String,String> credentials(Path root) throws Exception {
        var members=CaseStaffAccess.load(root);var configured=VocIntake.parseObject(Objects.requireNonNull(System.getenv("VOC_COLLABORATION_PASSWORDS"),"기존 직원 로그인 설정 필요"));
        VocIntake.require(!members.isEmpty()&&configured.keySet().equals(members.keySet()),"기존 직원 명부와 비밀번호 설정 불일치");
        var pins=new HashMap<String,String>();for(String account:members.keySet())pins.put(account,VocIntake.string(configured,account));
        VocIntake.require(new HashSet<>(pins.values()).size()==pins.size(),"직원별 기존 비밀번호 확인 필요");return pins;
    }
    public static void main(String[] args) throws Exception {
        VocIntake.require(args.length==2,"현재 공유 자료 경로와 실행 주소 기록 파일 필요");
        Path root=VocInboxRunner.scratchPath(Path.of(args[0]));Path tool=Path.of(System.getProperty("voc.tool.home"));
        VocIntake.require(Boolean.getBoolean("voc.portal.salesforce"),"고객 접수의 기존 Salesforce 연결 설정 필요");
        System.setProperty("voc.console.staff-collaboration","true");
        System.setProperty("voc.console.salesforce-catalog","true");
        System.setProperty("voc.investigation.read-only","true");
        System.setProperty("voc.model.transport","app-server");
        var pins=credentials(root);
        var intake=ResolutionAgent.live(root.resolve("intake-ai"),CustomerIntake.PROMPT);
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,null,intake);
            var staff=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
                account->InquiryPortal.forResolution(root,account,tool),Integer.getInteger("voc.console.port",48765),true);
            var automatic=InquiryPortal.forResolution(root,"crm-auto-intake",tool);
            var recoveryWorker=Executors.newSingleThreadScheduledExecutor()) {
            observer=automatic;running=true;
            recoveryWorker.scheduleWithFixedDelay(()->{
                try{int count=customer.recoverPortalSubmissions();recovery=count==0?"고객 접수 연결 확인됨":"기존 저장 문의 "+count+"건 연결 복구";}
                catch(Exception unavailable){recovery="기존 저장 문의 연결 재확인 대기 · 새 저장은 반복하지 않음";}
            },0,20,TimeUnit.SECONDS);
            for(String role:List.of("product","payment","shipping","store-operations","quality"))
                staff.addSharedAlias(Integer.getInteger("voc.console."+role+".port",0));
            var urls=ResolutionWorkflow.json("operations",staff.origin(),"customer",customer.origin(),"mode","LIVE_AI_INQUIRY_ONLY");
            Files.writeString(Path.of(args[1]),urls.toString());System.out.println(urls);
            new CountDownLatch(1).await();
        }finally{running=false;observer=null;}
    }
}
