import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** Separately approved bounded replay scope; each document gets one fresh strict child grant. */
final class TimesaleReplaySlackParent {
    private static final Set<String> FIELDS=Set.of("enabled","launch_once","launch_id","campaign_id","self_recipient","expires_at","max_runs","max_issues","max_posts","max_updates");
    private final Path root,ledger,source;
    private final String sourceFingerprint;
    private final JsonObject parent,state;
    private final Clock clock;
    private boolean failed;
    TimesaleReplaySlackParent(Path hostRoot,Path source,String recipient,Clock time)throws Exception {
        root=hostRoot;clock=time;ledger=root.resolve("replay-slack-ledger.json");this.source=source;
        VocInboxRunner.noLinks(source);VocInboxRunner.noLinks(root);VocIntake.require(Files.isRegularFile(source)&&Files.size(source)<=16384&&Files.getPosixFilePermissions(source).equals(PosixFilePermissions.fromString("rw-------")),"재연 Slack 승인 원본과 소유자 권한을 확인해 주세요.");
        sourceFingerprint=hash(source);parent=VocIntake.parseObject(Files.readString(source));VocIntake.require(parent.keySet().equals(FIELDS),"재연 부모 승인의 항목이 계약과 다릅니다.");
        for(String key:List.of("enabled","launch_once"))VocIntake.require(new JsonPrimitive(true).equals(parent.get(key)),"별도로 승인한 단일 호스트 재연 정책이 필요합니다.");
        uuid(text(parent,"launch_id"));VocIntake.require("TS-WINTER".equals(text(parent,"campaign_id"))&&recipient!=null&&recipient.matches("[UW][A-Z0-9]{8,30}")&&recipient.equals(text(parent,"self_recipient")),"승인한 행사와 본인 수신자가 다릅니다.");
        int maximum=integer(parent,"max_runs");VocIntake.require(maximum>=1&&maximum<=20&&integer(parent,"max_issues")==1&&integer(parent,"max_posts")==1&&integer(parent,"max_updates")==2,"재연은 최대 20회, 회차당 알림 1회·수정 2회로 한정합니다.");
        expiry();Path used=source.resolveSibling(source.getFileName()+".used");VocInboxRunner.noLinks(used);
        var receipt=ResolutionWorkflow.json("launch_id",text(parent,"launch_id"),"host_id",UUID.randomUUID().toString());writeNew(used,receipt);
        state=ResolutionWorkflow.json("launch_id",text(parent,"launch_id"),"expires_at",text(parent,"expires_at"));state.add("runs",new JsonArray());save();
    }
    private static String text(JsonObject o,String key){return VocIntake.string(o,key);}
    private static int integer(JsonObject o,String key){var v=o.get(key);VocIntake.require(v!=null&&v.isJsonPrimitive()&&v.getAsJsonPrimitive().isNumber(),"승인의 정수 한도 필요");try{return v.getAsBigDecimal().intValueExact();}catch(ArithmeticException invalid){throw new IllegalArgumentException("승인의 정수 한도 필요");}}
    private static void uuid(String v){VocIntake.require(UUID.fromString(v).toString().equals(v),"고유 실행 식별자 필요");}
    private void expiry(){Instant now=clock.instant(),end=Instant.parse(text(parent,"expires_at"));VocIntake.require(end.isAfter(now)&&!end.isAfter(now.plus(Duration.ofHours(24))),"재연 Slack 승인 기간이 만료됐거나 범위가 다릅니다.");}
    private static void writeNew(Path file,JsonObject value)throws Exception {
        VocInboxRunner.noLinks(file);try(var writer=Files.newBufferedWriter(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE)){writer.write(value.toString());}
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
    }
    private void save()throws Exception {try{TimesaleStateStore.write(ledger,state);}catch(Exception failure){failed=true;throw failure;}}
    private static String hash(Path file)throws Exception{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));}
    private void checkActive()throws Exception {
        VocIntake.require(!failed,"부모 승인 기록의 저장을 확인하지 못해 추가 발행을 중지했습니다.");VocInboxRunner.noLinks(source);
        VocIntake.require(Files.isRegularFile(source)&&Files.getPosixFilePermissions(source).equals(PosixFilePermissions.fromString("rw-------"))&&hash(source).equals(sourceFingerprint)&&!Files.exists(source.resolveSibling(source.getFileName()+".stop"))&&!Files.exists(root.resolve("stop")),"재연 부모 승인이 변경·회수되었거나 중지됐습니다.");expiry();
    }
    synchronized boolean active(){try{checkActive();return true;}catch(Exception revoked){return false;}}
    synchronized void checkAvailable(String document)throws Exception {
        checkActive();uuid(document);var runs=state.getAsJsonArray("runs");VocIntake.require(runs.size()<integer(parent,"max_runs"),"승인된 재연 회차 한도에 도달했습니다.");
        for(var raw:runs)VocIntake.require(!document.equals(text(raw.getAsJsonObject(),"document_id")),"같은 문서의 Slack 승인은 재발행하지 않습니다.");
    }
    TimesaleSlackNotifications.Transport guard(TimesaleSlackNotifications.Transport transport) {
        return new TimesaleSlackNotifications.Transport(){
            @Override public StaffNotifications.Delivery post(String user,String body,StaffNotifications.Permission permission)throws Exception{return transport.post(user,body,()->active()&&permission.active());}
            @Override public StaffNotifications.Delivery update(StaffNotifications.Delivery original,String body,StaffNotifications.Permission permission)throws Exception{return transport.update(original,body,()->active()&&permission.active());}
            @Override public boolean verify(StaffNotifications.Delivery original,String body)throws Exception{return active()&&transport.verify(original,body);}
        };
    }
    synchronized void bind(Path roundRoot,String run,String document)throws Exception {
        checkAvailable(document);uuid(run);
        var runs=state.getAsJsonArray("runs");VocIntake.require(runs.size()<integer(parent,"max_runs"),"승인된 재연 회차 한도에 도달했습니다.");
        for(var raw:runs)VocIntake.require(!document.equals(text(raw.getAsJsonObject(),"document_id"))&&!run.equals(text(raw.getAsJsonObject(),"run_id")),"같은 문서나 실행의 Slack 승인은 재발행하지 않습니다.");
        var reserved=ResolutionWorkflow.json("run_id",run,"document_id",document,"state","RESERVED");runs.add(reserved);save();
        try {
            var child=parent.deepCopy();child.remove("max_runs");child.addProperty("launch_id",UUID.randomUUID().toString());Path file=roundRoot.resolve("timesale-slack-child-approval.json");writeNew(file,child);
            TimesaleSlackBootstrap.bind(roundRoot,run,text(parent,"campaign_id"),file,text(parent,"self_recipient"),clock);
            reserved.addProperty("state","BOUND");save();
        }catch(Exception failure){failed=true;throw failure;}
    }
}
