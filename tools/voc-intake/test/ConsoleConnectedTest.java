import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class ConsoleConnectedTest {
    static JsonObject obj(String... v) { return ResolutionWorkflow.json(v); }
    static void check(boolean ok,String why) { WorkflowTest.require(ok,why); }
    static JsonObject request(InquiryPortal p,String method,String route,JsonObject body,int status) throws Exception {
        var r=InquiryPortalTest.request(p.origin(),method,route,body,p.token,p.origin());
        check(r.statusCode()==status,route+" expected "+status+" actual "+r.statusCode());
        return VocIntake.parseObject(r.body());
    }
    private static Map<String,String> configuredStaff(Path root) throws Exception {
        var roster=CaseStaffAccess.load(root);
        if(roster.isEmpty()) return Map.of();
        String configured=System.getenv("VOC_COLLABORATION_PASSWORDS");
        VocIntake.require(configured!=null,"가상 직원별 로그인 비밀번호 설정이 필요합니다");
        var values=VocIntake.parseObject(configured);
        VocIntake.require(values.keySet().equals(roster.keySet()),"등록된 직원마다 비밀번호를 설정해 주세요");
        Map<String,String> pins=new HashMap<>();
        for(String account:roster.keySet())pins.put(account,VocIntake.string(values,account));
        VocIntake.require(new HashSet<>(pins.values()).size()==pins.size(),"가상 직원별 비밀번호는 서로 달라야 합니다");
        return pins;
    }

    private static void fixedStaffPreview(Path root,Path tool,String output,Map<String,String> pins) throws Exception {
        int operations=Integer.getInteger("voc.console.port",48765);
        var model=ConsoleIntakeIntegrationTest.storeConsultationModel();
        boolean notifications="1".equals(System.getenv("VOC_CONSOLE_SLACK_NOTIFICATIONS"));
        var slack=notifications?StaffNotifications.slack(System.getenv("VOC_STAFF_SLACK_BOT_TOKEN")):null;
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,CustomerIntakeTest.synthetic());
            var staff=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
                account->InquiryPortal.forResolution(root,account,tool,model),operations,true);
            var workflow=new ResolutionWorkflow(root,model);
            var worker=Executors.newSingleThreadScheduledExecutor()) {
            for(String role:List.of("product","payment","shipping","store-operations","quality"))
                staff.addSharedAlias(Integer.getInteger("voc.console."+role+".port",0));
            System.setProperty("voc.console.staff-collaboration","true");
            if (notifications) worker.scheduleWithFixedDelay(()->{
                try {
                    var grant=StaffNotifications.Grant.load(root);
                    if (grant!=null && pins.containsKey(grant.account())) workflow.notifyStaff(grant,staff.origin(),slack);
                } catch (Exception unavailable) {
                    System.err.println("담당자 알림 상태를 확인해 주세요.");
                }
            },0,10,TimeUnit.SECONDS);
            var urls=obj("customer",customer.origin(),"operations",staff.origin(),"mode","SYNTHETIC_MODELS");
            Files.writeString(Path.of(output),urls.toString());System.out.println(urls);
            new CountDownLatch(1).await();
        }
    }

    record StaffBrowser(String origin,String cookie,String token) {
        static StaffBrowser signIn(StaffLogin login,String account,String pin) throws Exception {
            return signIn(login, account, pin, "/staff/login", "/");
        }

        static StaffBrowser signIn(StaffLogin login,String account,String pin,String path,String destination) throws Exception {
            var signed=StaffSessionTest.request(login.origin(),path,null,obj("account",account,"password",pin).toString(),null);
            check(signed.statusCode()==200,"가상 직원 인증");
            check(VocIntake.string(VocIntake.parseObject(signed.body()),"url").equals(login.origin()+destination),"같은 운영실에서 지정한 화면 열기");
            String cookie=signed.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
            var html=StaffSessionTest.request(login.origin(),"/",cookie,null,null);
            var token=java.util.regex.Pattern.compile("window.VOC_TOKEN='([a-f0-9]+)'").matcher(html.body());
            check(html.statusCode()==200 && html.body().contains("직원 댓글") && token.find(),"고정 운영실에서 협업 화면 제공");
            return new StaffBrowser(login.origin(),cookie,token.group(1));
        }

        JsonObject send(String path,JsonObject payload,int expected) throws Exception {
            var result=StaffSessionTest.request(origin,path,cookie,payload==null?null:payload.toString(),token);
            check(result.statusCode()==expected,path+" 상태 "+result.statusCode());
            return expected==200?VocIntake.parseObject(result.body()):new JsonObject();
        }

        JsonObject row(String id) throws Exception {
            return send("/api/console",null,200).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(row->VocIntake.string(row,"case_identity").equals(id)).findFirst().orElseThrow();
        }
    }

    private static void authenticatedCollaboration(Path tool,ResolutionAgent.Adapter fixed) throws Exception {
        Path root=ResolutionPortalTest.fixture();
        String order="staff-order-test",store="staff-store-test",payment="staff-payment-test",outsider="staff-shipping-test";
        var roster=new JsonArray();
        for(var entry:List.of(List.of(order,"주문팀","가상 주문 담당"),List.of(store,"매장운영팀","가상 매장 담당"),
            List.of(payment,"결제팀","가상 결제 검토자"),List.of(outsider,"배송팀","가상 배송 담당"))){
            var member=obj("account",entry.get(0),"team",entry.get(1),"display_name",entry.get(2));
            var permissions=new JsonArray();if(entry.get(0).equals(payment))permissions.add("PAYMENT_REVIEW");
            member.add("permissions",permissions);roster.add(member);
        }
        var directory=new JsonObject();directory.addProperty("synthetic",true);directory.add("staff",roster);
        Files.writeString(root.resolve("collaboration-staff.json"),directory.toString());
        var pins=new HashMap<String,String>();
        for(String account:List.of(order,store,payment,outsider))pins.put(account,UUID.randomUUID().toString());
        System.setProperty("voc.console.staff-collaboration","true");
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed,CustomerIntakeTest.synthetic());
            var login=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
                account->InquiryPortal.forResolution(root,account,tool,fixed),0,true)){
            var created=request(customer,"POST","/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),
                "body","가상 문의: 점포에서 주문이 보이지 않습니다."),200);
            String id=VocIntake.string(created,"case_identity");
            var a=StaffBrowser.signIn(login,order,pins.get(order));
            var b=StaffBrowser.signIn(login,store,pins.get(store));
            var c=StaffBrowser.signIn(login,payment,pins.get(payment));
            var outside=StaffBrowser.signIn(login,outsider,pins.get(outsider));
            for(int i=0;i<100 && a.row(id).get("status").getAsString().equals("INVESTIGATING");i++)Thread.sleep(25);
            check(outside.row(id).get("original_only").getAsBoolean(),"무관한 직원은 원문만 열람");
            check(b.row(id).get("original_only").getAsBoolean(),"태그 전 상대 팀도 원문만 열람");
            var comment=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","매장 주문 확인을 부탁드립니다.",
                "target_team","매장운영팀","target_account","");
            b.send("/api/resolution-comment",comment,403);
            a.send("/api/resolution-comment",comment,200);
            a.send("/api/resolution-comment",comment,200);
            check(b.row(id).getAsJsonObject("collaboration").get("mentioned").getAsBoolean(),"태그된 팀 상세 열람");
            var reply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","매장 화면에서 주문이 보이지 않습니다.",
                "target_team","","target_account",order);
            b.send("/api/resolution-comment",reply,200);
            a.send("/api/resolution-comment",obj("case_identity",id,"id",UUID.randomUUID().toString(),
                "body","결제 검토를 부탁드립니다.","target_team","","target_account",payment),200);
            var comments=c.row(id).getAsJsonObject("collaboration").getAsJsonArray("comments");
            check(comments.size()==3 && comments.get(0).getAsJsonObject().get("author").getAsString().equals("가상 주문 담당")
                && comments.get(1).getAsJsonObject().get("author").getAsString().equals("가상 매장 담당"),"각 직원 명의로 댓글 저장");
            String transfer=UUID.randomUUID().toString();
            var transferRequest=obj("case_identity",id,"id",transfer,"to_account",payment,
                "due_at",java.time.Instant.now().plusSeconds(600).toString());
            a.send("/api/resolution-transfer-request",transferRequest,200);
            check(a.row(id).get("owner").getAsString().equals("주문팀"),"수락 전 담당 유지");
            var accept=obj("case_identity",id,"id",transfer,"decision","ACCEPT");
            b.send("/api/resolution-transfer-decision",accept,403);
            c.send("/api/resolution-transfer-decision",accept,200);
            var updated=c.row(id);
            check(updated.get("owner").getAsString().equals("결제팀") && updated.get("assigned_staff").getAsString().equals("가상 결제 검토자"),
                "권한자 수락 후 동일 문의 담당 변경");
            check(updated.getAsJsonObject("collaboration").getAsJsonArray("comments").size()==3,"이관 후 기존 내부 대화 보존");
            var visible=request(customer,"GET","/api/view",null,200).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(!visible.has("collaboration") && !visible.has("assigned_staff") && !visible.has("owner") && visible.getAsJsonArray("public_replies").isEmpty(),
                "내부 댓글·이관 정보를 고객에게 공개하지 않음");
            var publicReply=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","주문 내역을 확인 중입니다.");
            a.send("/api/resolution-public-reply",publicReply,403);
            c.send("/api/resolution-public-reply",publicReply,200);
            visible=request(customer,"GET","/api/view",null,200).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(visible.getAsJsonArray("public_replies").size()==1&&!visible.has("collaboration"),"고객에게 공개 답변만 표시");
            check(StaffSessionTest.request(login.origin(),"/api/console",null,null,null).statusCode()==401,"로그인 없이 상세 접근 차단");
            System.out.println("PASS fixed staff console: login, named comments, team/person mentions, transfer and customer separation");
        }finally{System.clearProperty("voc.console.staff-collaboration");}
    }

    public static void main(String[] args) throws Exception {
        Path root=args.length>1 && !args[1].startsWith("--")?VocInboxRunner.scratchPath(Path.of(args[1])):ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        boolean preview=args.length>0;
        if(preview && Boolean.getBoolean("voc.console.fixed-preview")){
            var pins=configuredStaff(root);
            if(!pins.isEmpty()){fixedStaffPreview(root,tool,args[0],pins);return;}
        }
        boolean live=preview && !Arrays.asList(args).contains("--synthetic-preview");
        var previewModel=live?null:ConsoleIntakeIntegrationTest.storeConsultationModel();
        var fixed=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new IllegalStateException("test unavailable");});
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,preview?previewModel:fixed,live?ResolutionAgent.live(root.resolve("intake-ai"),CustomerIntake.PROMPT):CustomerIntakeTest.synthetic());
            var order=InquiryPortal.forResolution(root,"order",tool,preview?previewModel:fixed);
            var product=InquiryPortal.forResolution(root,"product",tool,preview?previewModel:fixed);
            var payment=preview?InquiryPortal.forResolution(root,"payment",tool,previewModel):null;
            var shipping=preview?InquiryPortal.forResolution(root,"shipping",tool,previewModel):null;
            var store=preview?InquiryPortal.forResolution(root,"store-operations",tool,previewModel):null;
            var quality=preview?InquiryPortal.forResolution(root,"quality",tool,previewModel):null;
            var other=InquiryPortal.forResolution(root,"customer-other",tool,fixed)) {
            if(preview) {
                var urls=obj("customer",customer.origin(),"operations",order.origin(),"product",product.origin(),"payment",payment.origin(),"shipping",shipping.origin(),"store",store.origin(),"quality",quality.origin(),"root",root.toString(),"mode",live?"LIVE_AI":"SYNTHETIC_MODELS");
                Files.writeString(Path.of(args[0]),urls.toString());System.out.println(urls);
                new CountDownLatch(1).await();return;
            }
            var created=request(customer,"POST","/api/resolution-submit",obj("submission_id",UUID.randomUUID().toString(),"body","가상 문의: 상품 무게의 측정 기준을 확인하고 싶습니다."),200);
            String id=VocIntake.string(created,"case_identity");
            for(int i=0;i<100;i++){var row=VocInboxRunner.read(root.resolve("cases/"+id+".json"));if(!VocIntake.string(row,"status").equals("INVESTIGATING"))break;Thread.sleep(30);}
            var payload=obj("case_identity",id,"id",UUID.randomUUID().toString(),"body","문의 확인했습니다. 측정 기준을 확인해서 안내드리겠습니다.");
            request(customer,"POST","/api/resolution-public-reply",payload,403);
            request(product,"POST","/api/resolution-public-reply",payload,403);
            request(order,"POST","/api/resolution-public-reply",payload,200);
            request(order,"POST","/api/resolution-public-reply",payload,200);
            var visible=request(customer,"GET","/api/view",null,200).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(visible.getAsJsonArray("public_replies").size()==1,"동일 댓글 재전송 중복 방지");
            check(!visible.has("history")&&!visible.has("model_history"),"내부 기록 고객 비공개");
            check(request(other,"GET","/api/view",null,200).getAsJsonArray("cases").isEmpty(),"다른 고객 문의 비공개");
            payload.addProperty("body","다른 내용");request(order,"POST","/api/resolution-public-reply",payload,403);
            var restricted=request(product,"GET","/api/console",null,200).getAsJsonArray("cases").get(0).getAsJsonObject();
            check(!restricted.has("description")&&!restricted.has("public_replies"),"전체 목록에서 권한 없는 원문·댓글 숨김");
            check(VocInboxRunner.read(root.resolve("cases/"+id+".json")).get("body").equals(created.get("description")),"문의 원문 보존");
            System.out.println("PASS console public reply: ownership, customer visibility, idempotency, redaction, original preservation");
            authenticatedCollaboration(tool,fixed);
        }
    }
}
