import com.google.gson.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Host-selected synthetic identities. Collaboration never writes workflow state. */
final class TeamQuestions {
    record Account(String reviewer,String team,String author) {}
    static final Map<String,Account> ACCOUNTS=Map.of(
        "order",new Account("HUMAN-TEST-001","주문팀","주문 담당자"),
        "shipping",new Account("SHIPPING-TEST-001","배송팀","배송 담당자"),
        "payment",new Account("PAYMENT-TEST-001","결제팀","결제 담당자"));
    static final Map<String,String> TEAMS=Map.of("ORDER_OPERATIONS","주문팀","PAYMENT_OPERATIONS","결제팀","SHIPPING_OPERATIONS","배송팀");
    final Account account;
    final InquiryCatalog catalog;
    TeamQuestions(InquiryCatalog catalog,String accountId) {
        this.catalog=catalog;this.account=Objects.requireNonNull(ACCOUNTS.get(accountId));
        VocIntake.require(account.reviewer().equals(catalog.reviewer),"호스트 계정 불일치");
    }
    record Context(InquiryCatalog.Entry entry,JsonObject view,String owner) {}
    Context context(InquiryCatalog.Entry entry) throws Exception {
        JsonObject view=InquirySummary.view(entry.flow(),account.reviewer());
        var summary=view.getAsJsonObject("summary");
        JsonObject record=Investigator.read(InquirySummary.savedFile(entry.flow(),summary,"work_record"));
        WorkLedger.validateRecord(record);
        VocIntake.require(record.get("inquiry_id").equals(summary.get("inquiry_id")) &&
            record.get("source_input").equals(Investigator.read(entry.flow().resolve("input.json"))),"문의·업무 연결 불일치");
        var work=WorkLifecycle.selected(record,VocIntake.string(summary,"work_id"));
        return new Context(entry,view,TEAMS.getOrDefault(VocIntake.string(work,"assigned_team"),"기타 부서"));
    }
    static JsonObject journal(Context c) throws Exception {
        Path file=c.entry.flow().resolve("team-questions.json");VocInboxRunner.noLinks(file);
        String identity=VocIntake.string(c.entry.row(),"case_identity");
        if(!Files.exists(file)) {
            JsonObject j=new JsonObject();j.addProperty("case_identity",identity);j.add("threads",new JsonArray());return j;
        }
        JsonObject j=Investigator.read(file);VocIntake.require(identity.equals(VocIntake.string(j,"case_identity")),"질문 원장 문의 불일치");return j;
    }
    boolean related(JsonObject q) {
        return List.of(VocIntake.string(q,"from"),VocIntake.string(q,"target")).contains(account.team());
    }
    boolean transferAllowed(Context c,boolean accept) throws Exception {
        JsonObject summary=c.view.getAsJsonObject("summary");
        if(!"WAITING_HUMAN".equals(VocIntake.string(summary,"status")) || NextAction.bool(summary,"stop_requested")
            || !summary.has("review_request") || summary.has("payment_work_id") || !"주문팀".equals(c.owner)) return false;
        JsonObject request=summary.getAsJsonObject("review_request");
        if(request.has("payment_work_id") || !"PENDING".equals(VocIntake.string(request,"acceptance_status"))) return false;
        JsonObject transfer=summary.getAsJsonObject("department_transfer");
        if(accept ? transfer==null || !"PENDING".equals(VocIntake.string(transfer,"status"))
            || !Instant.now().isBefore(Instant.parse(VocIntake.string(transfer,"due_at"))) : transfer!=null) return false;
        if(!account.team().equals(accept?"결제팀":"주문팀")) return false;
        JsonObject policy=VocWorkflow.paymentPolicy(c.entry.flow(),VocWorkflow.load(c.entry.flow()));
        try {
            if(accept) ReviewLedger.reviewer(policy,request,account.reviewer(),"ACCEPT_REVIEW");
            else ReviewLedger.scopedGrant(policy,request,account.reviewer(),"REQUEST_TRANSFER","ORDER_TRANSFER_REQUESTER");
            return true;
        } catch(IllegalArgumentException denied) {return false;}
    }
    JsonObject transfer(JsonObject p,boolean accept) throws Exception {
        if(accept) VocIntake.fields(p,"case_identity","request_id");
        else VocIntake.fields(p,"case_identity","request_id","due_at");
        String identity=VocIntake.string(p,"case_identity");
        Context c=context(catalog.select(identity));
        VocIntake.require(transferAllowed(c,accept),"현재 이관 권한이 필요합니다");
        catalog.verifyRecheckWindow();
        DepartmentTransfer.change(c.entry.flow(),accept?"accept":"request",account.reviewer(),VocIntake.string(p,"request_id"),
            accept?"":VocIntake.string(p,"due_at"),java.time.Clock.systemUTC());
        return detail(identity);
    }
    JsonObject projection(Context c,JsonObject journal) throws Exception {
        boolean owner=c.owner.equals(account.team());JsonArray threads=new JsonArray();
        for(var item:journal.getAsJsonArray("threads")) if(owner || related(item.getAsJsonObject())) threads.add(item.deepCopy());
        boolean request=transferAllowed(c,false),accept=transferAllowed(c,true);
        if(!owner && !accept && threads.isEmpty()) return null;
        var row=c.entry.row();JsonObject out=new JsonObject();
        for(String key:List.of("case_identity","subject","order_id","status","reported_at")) out.add(key,row.get(key));
        out.addProperty("owner",c.owner);out.addProperty("my_work",owner);out.add("threads",threads);
        out.add("description",c.view.getAsJsonObject("inquiry").get("description"));
        out.add("headline",c.view.get("headline"));
        out.addProperty("can_request_transfer",request);out.addProperty("can_accept_transfer",accept);
        var summary=c.view.getAsJsonObject("summary");
        if(summary.has("department_transfer")) out.add("department_transfer",summary.get("department_transfer"));
        if(request || accept) out.add("transfer_request_id",summary.getAsJsonObject("review_request").get("request_id"));
        var actions=c.view.getAsJsonObject("actions");
        out.addProperty("can_prepare_report",owner && (NextAction.bool(actions,"accept") || NextAction.bool(actions,"report")));
        return out;
    }
    JsonObject list() throws Exception {
        JsonObject out=new JsonObject();out.addProperty("team",account.team());out.addProperty("author",account.author());out.add("teams",VocIntake.JSON.toJsonTree(new TreeSet<>(TEAMS.values())));
        JsonArray cases=new JsonArray();var snapshot=catalog.snapshot();
        for(var entry:snapshot.entries()) {
            if(entry.flow()==null) continue;
            try {
                var summary=InquirySummary.view(entry.flow(),account.reviewer()).getAsJsonObject("summary");
                if(!summary.has("work_record") || summary.get("work_record").isJsonNull()) continue;
                Context c=context(entry);
                JsonObject row=projection(c,journal(c));
                if(row!=null) cases.add(row);
            } catch(Exception inaccessible) { /* Omit this case when its scope cannot be established. */ }
        }
        catalog.check();out.add("cases",cases);return out;
    }
    JsonObject detail(String id) throws Exception {
        Context c=context(catalog.select(id));JsonObject row=projection(c,journal(c));
        VocIntake.require(row!=null,"이 문의에 대한 팀 권한이 없습니다");return row;
    }
    JsonObject message(String body) {
        JsonObject m=new JsonObject();m.addProperty("body",body);m.addProperty("author",account.author());
        m.addProperty("account",account.reviewer());m.addProperty("from",account.team());m.addProperty("at",Instant.now().toString());return m;
    }
    // Portals can share the same registry in one JVM or separate JVMs.
    JsonObject write(JsonObject p,boolean answer) throws Exception {
        if(answer) VocIntake.fields(p,"case_identity","id","body");else VocIntake.fields(p,"case_identity","id","body","target");
        String identity=VocIntake.string(p,"case_identity"),id=VocIntake.string(p,"id"),body=VocIntake.string(p,"body").strip();
        VocIntake.require(UUID.fromString(id).toString().equals(id) && !body.isEmpty() && body.length()<=2000,"질문 식별자·본문 확인 필요");
        synchronized(TeamQuestions.class) {
            detail(identity);
            var entry=catalog.select(identity);Path lock=entry.flow().resolve(".team-questions.lock");VocInboxRunner.noLinks(lock);
            try(var channel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var held=channel.lock()) {
                catalog.verifyRecheckWindow();Context c=context(catalog.select(identity));
                VocIntake.require(held.isValid() && !NextAction.bool(c.view.getAsJsonObject("summary"),"stop_requested"),"현재 문의가 중지됐습니다");
                JsonObject j=journal(c);VocIntake.require(projection(c,j)!=null,"문의 접근 권한 필요");
                JsonArray threads=j.getAsJsonArray("threads");JsonObject match=null;
                for(var e:threads) if(id.equals(VocIntake.string(e.getAsJsonObject(),"id"))) match=e.getAsJsonObject();
                if(answer) {
                    VocIntake.require(match!=null && account.team().equals(VocIntake.string(match,"target")),"대상 팀만 답변할 수 있습니다");
                    if(match.has("answer")) {
                        JsonObject old=match.getAsJsonObject("answer");VocIntake.require(account.reviewer().equals(VocIntake.string(old,"account")) && body.equals(VocIntake.string(old,"body")),"이미 답변한 질문입니다");return match;
                    }
                    match.add("answer",message(body));match.addProperty("status","답변 도착");
                } else {
                    String target=VocIntake.string(p,"target");
                    VocIntake.require(c.owner.equals(account.team()) || threads.asList().stream().anyMatch(q->related(q.getAsJsonObject())),"현재 담당 또는 질문 참여 팀만 질문할 수 있습니다");
                    VocIntake.require(TEAMS.containsValue(target) && !target.equals(account.team()) && (c.owner.equals(account.team()) || c.owner.equals(target)),"문의 담당과 협업 중인 팀 범위 필요");
                    if(match!=null) {
                        VocIntake.require(account.reviewer().equals(VocIntake.string(match,"account")) && target.equals(VocIntake.string(match,"target")) && body.equals(VocIntake.string(match,"body")),"다른 질문과 식별자 중복");return match;
                    }
                    match=message(body);match.addProperty("id",id);match.addProperty("target",target);match.addProperty("status","답변 대기");threads.add(match);
                }
                WorkLifecycle.persist(entry.flow().resolve("team-questions.json"),j);return match;
            }
        }
    }
}
