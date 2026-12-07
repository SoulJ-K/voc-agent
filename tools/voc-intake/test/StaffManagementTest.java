import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Staff role boundaries and management actions use real local HTTP sessions and synthetic records. */
public final class StaffManagementTest {
    static JsonObject obj(String... fields){return ResolutionWorkflow.json(fields);}
    static void check(boolean value,String why){WorkflowTest.require(value,why);}
    static final List<String> TEAMS=List.of("주문팀","상품팀","결제팀","배송팀","매장운영팀","품질팀");
    static JsonObject member(String account,String team,String role){
        var member=obj("account",account,"team",team,"display_name","가상 "+account);
        member.add("permissions",new JsonArray());if(role!=null)member.addProperty("role",role);return member;
    }
    static Path fixture() throws Exception {
        Path root=ResolutionPortalTest.fixture();var staff=new JsonArray();
        staff.add(member("staff-admin","운영 관리자","ADMIN"));
        for(int i=0;i<TEAMS.size();i++) {
            staff.add(member("staff-lead-"+i,TEAMS.get(i),"TEAM_LEAD"));
            var agent=member("staff-agent-"+i,TEAMS.get(i),null);
            if(i==2)agent.getAsJsonArray("permissions").add("PAYMENT_REVIEW");
            staff.add(agent);
        }
        staff.add(member("staff-product-extra","상품팀",null));
        var roster=new JsonObject();roster.addProperty("synthetic",true);roster.add("staff",staff);
        WorkLifecycle.persist(root.resolve("collaboration-staff.json"),roster);
        Files.createDirectory(root.resolve("cases"));
        for(int i=0;i<TEAMS.size();i++) {
            String id=UUID.nameUUIDFromBytes(("role-test:"+i).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            var row=obj("id",id,"customer","customer-verified","body","가상 "+TEAMS.get(i)+" 문의 원문",
                "owner",TEAMS.get(i),"owner_account","staff-agent-"+i,"status","HELD","headline","담당자 확인 대기","received_at",Instant.now().toString());
            row.add("history",new JsonArray());WorkLifecycle.persist(root.resolve("cases").resolve(id+".json"),row);
        }
        return root;
    }
    static JsonObject row(ResolutionWorkflow flow,ResolutionWorkflow.Actor actor,int index) throws Exception {
        String id=UUID.nameUUIDFromBytes(("role-test:"+index).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return flow.consoleList(actor).getAsJsonArray("cases").asList().stream().map(JsonElement::getAsJsonObject)
            .filter(value->value.get("case_identity").getAsString().equals(id)).findFirst().orElseThrow();
    }
    static void roles() throws Exception {
        Path root=fixture();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            ResolutionWorkflow.Actor admin=flow.actor("staff-admin"),lead=flow.actor("staff-lead-1"),agent=flow.actor("staff-agent-1");
            for(int i=0;i<TEAMS.size();i++) {
                check(row(flow,admin,i).get("accessible").getAsBoolean(),"administrator reads every team's full inquiry");
                check(row(flow,lead,i).get("accessible").getAsBoolean()==(i==1),"team lead reads own team's complete inquiry only");
                check(row(flow,agent,i).get("accessible").getAsBoolean()==(i==1),"existing staff visibility is preserved");
            }
            check(row(flow,lead,1).has("management"),"team lead has management controls for an inquiry assigned to a colleague");
            check(!row(flow,agent,1).has("management"),"ordinary staff cannot gain manager controls");
            check(!row(flow,admin,1).get("can_public_reply").getAsBoolean(),"global visibility does not grant another team's customer reply authority");
        }
        System.out.println("PASS management roles: global read, team scope, legacy staff and separate action authority");
    }
    static JsonObject assignment(JsonObject row,String target,String reason){
        return obj("case_identity",row.get("case_identity").getAsString(),"id",UUID.randomUUID().toString(),
            "basis",row.getAsJsonObject("management").get("basis").getAsString(),"action","ASSIGN","to_account",target,"reason",reason);
    }
    static void httpManagement() throws Exception {
        Path root=fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var pins=new HashMap<String,String>();CaseStaffAccess.load(root).keySet().forEach(account->pins.put(account,UUID.randomUUID().toString()));
        var modelCalls=new java.util.concurrent.atomic.AtomicInteger();
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{modelCalls.incrementAndGet();throw new IllegalStateException("management must not run business AI");});
        try(var login=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
            account->InquiryPortal.forResolution(root,account,tool,model),0,true)) {
            var admin=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-admin",pins.get("staff-admin"));
            var lead=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-lead-1",pins.get("staff-lead-1"));
            var otherLead=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-lead-3",pins.get("staff-lead-3"));
            var agent=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-agent-1",pins.get("staff-agent-1"));
            String productId=UUID.nameUUIDFromBytes("role-test:1".getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            String orderId=UUID.nameUUIDFromBytes("role-test:0".getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            Path productFile=root.resolve("cases").resolve(productId+".json");
            var before=Files.readString(productFile);
            var request=assignment(lead.row(productId),"staff-product-extra","팀 내 업무량을 나누기 위한 가상 배정");
            agent.send("/api/resolution-management",request,403);
            otherLead.send("/api/resolution-management",request,403);
            var forged=request.deepCopy();forged.addProperty("role","ADMIN");admin.send("/api/resolution-management",forged,403);
            check(before.equals(Files.readString(productFile)),"unauthorized and forged management leaves the original unchanged");
            var assigned=lead.send("/api/resolution-management",request,200);
            check(assigned.get("assigned_staff").getAsString().equals("가상 staff-product-extra"),"team lead reassigns a colleague's inquiry within the team");
            lead.send("/api/resolution-management",request,200);
            check(VocInboxRunner.read(productFile).getAsJsonArray("management_history").size()==1,"lost-response replay preserves one assignment audit entry");
            var stale=assignment(assigned,"staff-agent-1","오래된 화면의 배정");stale.addProperty("basis",request.get("basis").getAsString());
            lead.send("/api/resolution-management",stale,403);
            var changed=request.deepCopy();changed.addProperty("reason","다른 요청");lead.send("/api/resolution-management",changed,403);
            var cross=assignment(lead.row(productId),"staff-agent-3","다른 팀으로 이관 요청");cross.addProperty("action","TRANSFER");
            cross.addProperty("due_at",Instant.now().plusSeconds(3600).toString());lead.send("/api/resolution-management",cross,403);
            var transfer=assignment(admin.row(orderId),"staff-agent-3","전체 관리자의 가상 부서 조정");transfer.addProperty("action","TRANSFER");
            transfer.addProperty("due_at",Instant.now().plusSeconds(3600).toString());
            var pending=admin.send("/api/resolution-management",transfer,200);admin.send("/api/resolution-management",transfer,200);
            check(pending.get("owner").getAsString().equals("주문팀") && pending.getAsJsonObject("collaboration").getAsJsonObject("transfer").get("status").getAsString().equals("PENDING"),"manager transfer preserves the current owner until recipient accepts");
            var blocked=assignment(admin.row(orderId),"staff-agent-0","이관 대기 중 강제 배정");admin.send("/api/resolution-management",blocked,403);
            var decision=obj("case_identity",orderId,"id",transfer.get("id").getAsString(),"decision","ACCEPT");
            admin.send("/api/resolution-transfer-decision",decision,403);
            var shipping=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-agent-3",pins.get("staff-agent-3"));
            var accepted=shipping.send("/api/resolution-transfer-decision",decision,200);
            check(accepted.get("owner").getAsString().equals("배송팀"),"existing recipient acceptance applies the team handoff");
            String paymentId=UUID.nameUUIDFromBytes("role-test:2".getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            Path paymentFile=root.resolve("cases").resolve(paymentId+".json");var payment=VocInboxRunner.read(paymentFile);
            payment.addProperty("status","WAITING_APPROVAL");payment.add("staff_task",obj("id",UUID.randomUUID().toString(),"kind","PAYMENT_APPROVAL","state","WAITING","target","결제팀","body","가상 매입 검토","evidence_fingerprint","synthetic-proof"));
            WorkLifecycle.persist(paymentFile,payment);
            var paymentLead=ConsoleConnectedTest.StaffBrowser.signIn(login,"staff-lead-2",pins.get("staff-lead-2"));
            check(!NextAction.bool(admin.row(paymentId),"can_payment_decide") && !NextAction.bool(paymentLead.row(paymentId),"can_payment_decide"),"manager and team lead do not inherit payment approval authority");
            var unqualified=assignment(admin.row(paymentId),"staff-lead-2","결제 권한 없는 팀장에게 배정");admin.send("/api/resolution-management",unqualified,403);
            var qualified=assignment(paymentLead.row(paymentId),"staff-agent-2","별도 결제 권한자에게 배정");paymentLead.send("/api/resolution-management",qualified,200);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model);
            try(customer) {
                var visible=ConsoleConnectedTest.request(customer,"GET","/api/view",null,200).getAsJsonArray("cases");
                check(visible.size()==6 && visible.asList().stream().map(JsonElement::getAsJsonObject).noneMatch(row->row.has("management")||row.has("management_history")),"management notes and staff assignment controls remain private from customers");
                ConsoleConnectedTest.request(customer,"POST","/api/resolution-management",request,403);
            }
            var roster=VocInboxRunner.read(root.resolve("collaboration-staff.json"));
            var revised=new JsonArray();for(var raw:roster.getAsJsonArray("staff"))if(!raw.getAsJsonObject().get("account").getAsString().equals("staff-admin"))revised.add(raw);
            roster.add("staff",revised);WorkLifecycle.persist(root.resolve("collaboration-staff.json"),roster);
            admin.send("/api/console",null,403);
            check(modelCalls.get()==0,"management never re-runs the investigation or sends external actions");
        }
        System.out.println("PASS management HTTP: scoped assignment, replay, stale state, forged role, recipient handoff, payment separation, customer privacy and revocation");
    }
    public static void main(String[] args) throws Exception {
        System.setProperty("voc.console.staff-collaboration","true");
        try{roles();httpManagement();}finally{System.clearProperty("voc.console.staff-collaboration");}
    }
}
