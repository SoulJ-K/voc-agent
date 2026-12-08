import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** A single fictional issue, explicitly authorized self DM, durable uncertain attempts, no automatic retries. */
final class TimesaleSlackNotifications implements AutoCloseable {
    static final String POLICY="timesale-slack-policy.json",OUTBOX="timesale-slack-notifications.json";
    interface Transport {
        StaffNotifications.Delivery post(String user,String text,StaffNotifications.Permission permission)throws Exception;
        StaffNotifications.Delivery update(StaffNotifications.Delivery original,String text,StaffNotifications.Permission permission)throws Exception;
        boolean verify(StaffNotifications.Delivery original,String text)throws Exception;
    }
    private static final class NotSent extends Exception {
        private static final long serialVersionUID=1L;
    }
    private final Path policyFile,file;
    private final String runId,campaignId,link;
    private final Clock clock;
    private final Transport transport;
    private final JsonObject grant;
    private final boolean recovered;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private JsonObject state;
    private volatile boolean closed,storageFailed;
    private boolean scheduled;
    TimesaleSlackNotifications(Path root,String runId,String campaignId,String link,Clock clock,Transport transport)throws Exception {
        this.runId=runId;this.campaignId=campaignId;this.link=link;this.clock=Objects.requireNonNull(clock);this.transport=Objects.requireNonNull(transport);
        VocIntake.require(StaffNotifications.uuid(runId)&&campaignId.matches("[A-Z0-9-]{2,40}")&&pinnedLink(link,runId),"현재 가상 실행과 로컬 이슈 화면을 확인해 주세요.");
        policyFile=root.resolve(POLICY);file=root.resolve(OUTBOX);VocInboxRunner.noLinks(policyFile);VocInboxRunner.noLinks(file);
        grant=TimesaleStateStore.read(policyFile);validatePolicy(grant);
        boolean existed=Files.exists(file);
        if(existed){
            state=TimesaleStateStore.read(file);VocIntake.require(state.has("policy_fingerprint")&&fingerprint(grant).equals(text(state,"policy_fingerprint")),"처음 승인한 Slack 정책과 보존된 발송 기록이 다릅니다. 새 자료로 확인해 주세요.");VocIntake.require(runId.equals(text(state,"run_id"))&&campaignId.equals(text(state,"campaign_id"))&&link.equals(text(state,"link")),"다른 실행의 Slack 발송 기록을 재사용할 수 없습니다.");
            String prior=text(state,"state"),update=text(state,"update_state");
            if(Set.of("QUEUED","SENDING").contains(prior))state.addProperty("state",prior.equals("SENDING")?"UNKNOWN":"INTERRUPTED");
            if(Set.of("QUEUED","UPDATING").contains(update))state.addProperty("update_state",update.equals("UPDATING")?"UNKNOWN":"INTERRUPTED");
            // Even a cleanly accepted initial DM cannot gain a new update attempt merely through restart.
            if(text(state,"update_state").equals("WAITING")&&!prior.equals("READY"))state.addProperty("update_state","INTERRUPTED");
            save();
        }else{
            state=ResolutionWorkflow.json("run_id",runId,"campaign_id",campaignId,"state","READY","update_state","WAITING","verification_state","NOT_CHECKED","issue_id","","link",link,"last_error","","posted_at","","updated_at","","verified_at","");
            state.addProperty("policy_fingerprint",fingerprint(grant));state.addProperty("enabled",true);state.addProperty("confirmed_count",0);state.addProperty("schema_version",1);state.addProperty("synthetic",true);save();
        }
        recovered=existed&&!text(state,"state").equals("READY");
    }
    private static String fingerprint(JsonObject policy)throws Exception {
        var canonical=new JsonObject();for(String field:List.of("enabled","run_id","campaign_id","self_recipient","expires_at","max_issues","max_posts","max_updates"))canonical.add(field,policy.get(field).deepCopy());
        return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    private static String text(JsonObject object,String field){return object.get(field).getAsString();}
    private void validatePolicy(JsonObject p){
        VocIntake.fields(p,"enabled","run_id","campaign_id","self_recipient","expires_at","max_issues","max_posts","max_updates");
        VocIntake.require(new JsonPrimitive(true).equals(p.get("enabled"))&&runId.equals(text(p,"run_id"))&&campaignId.equals(text(p,"campaign_id"))&&text(p,"self_recipient").matches("[UW][A-Z0-9]{8,30}")&&
            new JsonPrimitive(1).equals(p.get("max_issues"))&&new JsonPrimitive(1).equals(p.get("max_posts"))&&(new JsonPrimitive(1).equals(p.get("max_updates"))||new JsonPrimitive(2).equals(p.get("max_updates"))),"현재 실행만 허용한 본인 Slack 알림 정책이 필요합니다.");
        Instant.parse(text(p,"expires_at"));
    }
    private boolean permission(){
        try{var current=TimesaleStateStore.read(policyFile);validatePolicy(current);return !closed&&!storageFailed&&current.equals(grant)&&clock.instant().isBefore(Instant.parse(text(current,"expires_at")));}
        catch(Exception invalid){return false;}
    }
    static JsonObject disabled(){var s=ResolutionWorkflow.json("state","DISABLED","update_state","WAITING","verification_state","NOT_CHECKED","last_error","","link","");s.addProperty("enabled",false);return s;}
    synchronized JsonObject view(){var result=state.deepCopy();if(storageFailed){result.addProperty("state","UNKNOWN");result.addProperty("last_error","Slack 발송 기록의 저장을 확인하지 못해 추가 발송을 보류합니다.");}return result;}
    private void save()throws Exception {try{TimesaleStateStore.write(file,state);}catch(Exception failure){storageFailed=true;throw failure;}}
    synchronized void observe(String run,JsonObject campaign,JsonObject issue,boolean aiConfirmed)throws Exception {
        if(closed||storageFailed||recovered||!aiConfirmed||issue==null)return;
        VocIntake.require(runId.equals(run)&&campaignId.equals(text(campaign,"id")),"Slack 알림의 실행 범위가 다릅니다.");
        var notification=issue.getAsJsonObject("notification");if(notification==null||!new JsonPrimitive(true).equals(notification.get("sent"))||!notification.has("confirmed_count")||notification.get("confirmed_count").getAsInt()<20)return;
        String id=text(issue,"id");if(!text(state,"issue_id").isEmpty()&&!id.equals(text(state,"issue_id")))return;
        int count=issue.has("total_confirmed_count")?issue.get("total_confirmed_count").getAsInt():Math.max(notification.get("confirmed_count").getAsInt(),issue.has("count")?issue.get("count").getAsInt():0);
        VocIntake.require(count>=notification.get("confirmed_count").getAsInt(),"같은 이슈로 확인된 실제 누적 문의 수가 필요합니다.");
        if(text(state,"state").equals("READY")){
            state.addProperty("issue_id",id);state.addProperty("initial_confirmed_count",count);state.addProperty("confirmed_count",count);state.addProperty("initial_text",addressedMessage(count,null));state.addProperty("state","QUEUED");save();
        }
        var analysis=issue.getAsJsonObject("analysis");
        if(analysis!=null&&"READY".equals(text(analysis,"state"))&&text(state,"update_state").equals("WAITING")&&!Set.of("UNKNOWN","NOT_SENT","INTERRUPTED").contains(text(state,"state"))){
            state.addProperty("update_text",addressedMessage(count,analysis));state.addProperty("update_confirmed_count",count);state.addProperty("update_state","QUEUED");save();
        }
        // A second, explicitly permitted edit corrects the final count; it never posts another alert.
        if(analysis!=null&&"READY".equals(text(analysis,"state"))&&new JsonPrimitive(true).equals(issue.get("classification_complete"))){state.addProperty("final_confirmed_count",count);state.addProperty("final_text",addressedMessage(count,analysis));save();queueFinalCount();}
        schedule();
    }
    private int updateAttempts(){return state.has("update_attempts")?state.get("update_attempts").getAsInt():state.has("update_attempted_at")?1:0;}
    private String addressedMessage(int count,JsonObject analysis){return message(link,count,analysis).replace("\n\n","\n<@"+text(grant,"self_recipient")+"> 담당자 확인을 부탁드립니다.\n\n");}
    private void queueFinalCount()throws Exception {
        if(!text(state,"state").equals("UPDATED")||!text(state,"update_state").equals("UPDATED")||!state.has("final_confirmed_count")||updateAttempts()>=grant.get("max_updates").getAsInt()||state.get("final_confirmed_count").getAsInt()<=state.get("confirmed_count").getAsInt())return;
        state.add("update_text",state.get("final_text").deepCopy());state.add("update_confirmed_count",state.get("final_confirmed_count").deepCopy());state.addProperty("update_state","QUEUED");save();
    }
    static String message(String link,int count,JsonObject analysis){
        var uri=java.net.URI.create(link);String query=Objects.toString(uri.getRawQuery(),"");
        VocIntake.require(count>=20&&query.startsWith("run_id=")&&StaffNotifications.uuid(query.substring(7))&&pinnedLink(link,query.substring(7)),"같은 이슈의 실제 확인 수와 고정된 로컬 링크가 필요합니다.");
        String headline="🚨 *긴급 | 타임세일 할인 미적용*\n*같은 이슈 "+count+"건 확인*";
        String body=analysis==null?"*상태:* AI 원인 분석 중\n분석 후 이 메시지에 대응안을 추가합니다.":"*원인 추정:* "+evidence(analysis,"hypotheses")+"\n*대응안:* "+recommendation(analysis)+"\n*할 일:* 근거 확인 후 규칙 승인";
        return headline+"\n\n"+body+"\n👉 <"+link+"|긴급 이슈 확인하기>\n_(해당 알람은 같은 문의가 20개 이상인 경우 보내지는 메시지입니다.)_\n_가상 시연 · 전체 근거는 링크에서 확인_";
    }
    private static boolean pinnedLink(String link,String run){
        try{var uri=java.net.URI.create(link);return "http".equals(uri.getScheme())&&"127.0.0.1".equals(uri.getHost())&&uri.getUserInfo()==null&&uri.getPort()>0&&uri.getPort()<=65535&&("run_id="+run).equals(uri.getRawQuery())&&("/".equals(uri.getPath())&&"timesale".equals(uri.getFragment())||Set.of("/timesale","/presentation").contains(uri.getPath())&&"issue-panel".equals(uri.getFragment()));}catch(IllegalArgumentException invalid){return false;}
    }
    private static String recommendation(JsonObject analysis){
        var proposal=analysis.getAsJsonObject("proposed_rule");
        if(proposal!=null&&proposal.has("discount_percent")&&proposal.has("product_ids")&&proposal.getAsJsonArray("product_ids").size()>0){try{int discount=proposal.get("discount_percent").getAsBigDecimal().intValueExact();if(discount>0&&discount<=100)return "대상 상품에 "+discount+"% 할인 적용";}catch(ArithmeticException|NumberFormatException invalid){/* Preserve the actual free-text recommendation below. */}}
        return brief(text(analysis,"recommendation"),160);
    }
    private static String evidence(JsonObject analysis,String key){var rows=analysis.getAsJsonArray(key);if(rows.isEmpty())return "추가 확인 필요";var first=rows.get(0);return brief(first.isJsonPrimitive()&&first.getAsJsonPrimitive().isString()?first.getAsString():text(first.getAsJsonObject(),"text"),80);}
    private static String brief(String s,int max){String value=s.replaceAll("\\s+"," ").strip();int count=value.codePointCount(0,value.length());if(count>max)value=value.substring(0,value.offsetByCodePoints(0,max))+"…";return safe(value,Integer.MAX_VALUE);}
    private static String safe(String s,int max){String value=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;");return value.length()>max?value.substring(0,max)+"…":value;}
    private void schedule(){if(scheduled||closed||storageFailed)return;scheduled=true;worker.execute(this::run);}
    private void run(){
        try{
            String initial=null;StaffNotifications.Delivery receipt=null;
            synchronized(this){if(closed||storageFailed)return;if(text(state,"state").equals("QUEUED")){
                if(!permission()){state.addProperty("state","NOT_SENT");state.addProperty("update_state","NOT_SENT");state.addProperty("last_error","실행 범위·본인 수신자·유효기간을 확인하지 못해 발송하지 않았습니다.");save();return;}
                state.addProperty("state","SENDING");state.addProperty("attempted_at",clock.instant().toString());save();initial=text(state,"initial_text");
            }}
            if(initial!=null){
                try{
                    var delivered=Objects.requireNonNull(transport.post(text(grant,"self_recipient"),initial,this::permission));
                    synchronized(this){state.addProperty("channel",delivered.channel());state.addProperty("message_ts",delivered.timestamp());state.addProperty("state","SENT");state.addProperty("posted_at",clock.instant().toString());save();}
                    verify(delivered,initial);
                }catch(NotSent denied){notSent(false);return;}catch(Exception uncertain){unknown(false);return;}
            }
            String update=null;
            synchronized(this){if(closed||storageFailed)return;if(Set.of("SENT","UPDATED").contains(text(state,"state"))&&text(state,"update_state").equals("QUEUED")){
                if(updateAttempts()>=grant.get("max_updates").getAsInt()){state.addProperty("update_state","NOT_SENT");save();return;}
                if(!permission()||text(state,"verification_state").equals("MISMATCH")){state.addProperty("update_state","NOT_SENT");state.addProperty("last_error","현재 권한 또는 Slack 본문 일치를 확인하지 못해 수정을 보류했습니다.");save();return;}
                receipt=new StaffNotifications.Delivery(text(state,"channel"),text(state,"message_ts"));state.addProperty("update_attempts",updateAttempts()+1);state.addProperty("update_state","UPDATING");state.addProperty("verification_state","NOT_CHECKED");state.addProperty("verified_at","");state.addProperty("update_attempted_at",clock.instant().toString());save();update=text(state,"update_text");
            }}
            if(update!=null){
                try{var delivered=Objects.requireNonNull(transport.update(receipt,update,this::permission));VocIntake.require(delivered.equals(receipt),"같은 Slack 메시지의 수정 확인이 필요합니다.");
                    synchronized(this){state.addProperty("confirmed_count",state.get("update_confirmed_count").getAsInt());state.addProperty("update_state","UPDATED");state.addProperty("state","UPDATED");state.addProperty("updated_at",clock.instant().toString());save();}verify(receipt,update);
                    synchronized(this){queueFinalCount();}
                }catch(NotSent denied){notSent(true);}catch(Exception uncertain){unknown(true);}
            }
        }catch(Exception storage){synchronized(this){storageFailed=true;}}
        finally{synchronized(this){scheduled=false;if(!closed&&!storageFailed&&(text(state,"state").equals("QUEUED")||Set.of("SENT","UPDATED").contains(text(state,"state"))&&text(state,"update_state").equals("QUEUED")))schedule();}}
    }
    private void verify(StaffNotifications.Delivery receipt,String body)throws Exception {
        String result;try{result=transport.verify(receipt,body)?"VERIFIED":"MISMATCH";}catch(Exception unavailable){result="UNAVAILABLE";}
        synchronized(this){state.addProperty("verification_state",result);if(result.equals("VERIFIED")){state.addProperty("verified_at",clock.instant().toString());state.addProperty("last_error","");}else {state.addProperty("verified_at","");state.addProperty("last_error",result.equals("MISMATCH")?"Slack 원문이 요청한 본문과 다릅니다. 추가 변경을 보류합니다.":"Slack 접수는 확인했으나 원문 독립 조회는 확인하지 못했습니다.");}save();}
    }
    private void notSent(boolean update)throws Exception {synchronized(this){state.addProperty(update?"update_state":"state","NOT_SENT");if(!update)state.addProperty("update_state","NOT_SENT");state.addProperty("last_error","발송 직전 권한이 바뀌어 Slack 요청을 보내지 않았습니다.");if(!storageFailed)save();}}
    private void unknown(boolean update)throws Exception {synchronized(this){state.addProperty(update?"update_state":"state","UNKNOWN");if(!update)state.addProperty("update_state","INTERRUPTED");state.addProperty("last_error","Slack 응답 또는 발송 기록이 불확실합니다. 자동으로 다시 발송하거나 수정하지 않습니다.");if(!storageFailed)save();}}
    void awaitStopped()throws InterruptedException{awaitStopped(WorkerStop.TIMEOUT_MILLIS);}
    void awaitStopped(long timeoutMillis)throws InterruptedException{WorkerStop.await("Slack 알림",this,timeoutMillis,worker);}
    @Override public synchronized void close(){if(closed)return;closed=true;try{
        if(text(state,"state").equals("QUEUED"))state.addProperty("state","INTERRUPTED");
        if(text(state,"update_state").equals("QUEUED"))state.addProperty("update_state","INTERRUPTED");if(!storageFailed)save();
    }catch(Exception ignored){storageFailed=true;}worker.shutdownNow();}
    static Transport transport(String token){return transport(StaffNotifications.slackApi(token));}
    static Transport transport(StaffNotifications.SlackApi api){
        return new Transport(){
            @Override public StaffNotifications.Delivery post(String user,String text,StaffNotifications.Permission permission)throws Exception {
                if(!permission.active())throw new NotSent();var opened=api.call("conversations.open",ResolutionWorkflow.json("users",user));
                String channel=VocIntake.string(VocIntake.object(opened.get("channel")),"id");VocIntake.require(channel.matches("D[A-Z0-9]{8,30}"),"본인 개인 메시지 목적지를 확인해 주세요.");
                if(!permission.active())throw new NotSent();var p=ResolutionWorkflow.json("channel",channel,"text",text,"parse","none");p.addProperty("unfurl_links",false);p.addProperty("unfurl_media",false);
                var result=api.call("chat.postMessage",p);VocIntake.require(channel.equals(VocIntake.string(result,"channel")),"Slack 접수 목적지가 다릅니다.");return new StaffNotifications.Delivery(channel,VocIntake.string(result,"ts"));
            }
            @Override public StaffNotifications.Delivery update(StaffNotifications.Delivery original,String text,StaffNotifications.Permission permission)throws Exception {
                if(!permission.active())throw new NotSent();var p=ResolutionWorkflow.json("channel",original.channel(),"ts",original.timestamp(),"text",text,"parse","none");p.addProperty("unfurl_links",false);p.addProperty("unfurl_media",false);
                var response=api.call("chat.update",p);var receipt=new StaffNotifications.Delivery(VocIntake.string(response,"channel"),VocIntake.string(response,"ts"));VocIntake.require(receipt.equals(original),"Slack 수정 대상이 다릅니다.");return receipt;
            }
            @Override public boolean verify(StaffNotifications.Delivery original,String text)throws Exception {
                var p=ResolutionWorkflow.json("channel",original.channel(),"oldest",original.timestamp(),"latest",original.timestamp());p.addProperty("inclusive",true);p.addProperty("limit",1);
                var messages=api.call("conversations.history",p).getAsJsonArray("messages");if(messages==null||messages.size()!=1)return false;var message=messages.get(0).getAsJsonObject();return original.timestamp().equals(VocIntake.string(message,"ts"))&&text.equals(VocIntake.string(message,"text"));
            }
        };
    }
}
