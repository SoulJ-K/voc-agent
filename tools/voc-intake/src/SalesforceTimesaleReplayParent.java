import com.google.gson.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** One explicit, single-host 48-hour approval; issuance does not contact Salesforce or any model. */
final class SalesforceTimesaleReplayParent {
    private static final Set<String> FIELDS=Set.of("schema_version","approval_id","org_id","owner_id","status","origin","valid_from","expires_at","approved_synthetic","notifications_checked","allow_case_create","allow_case_read","allow_public_comment","allow_result_comment","max_cases","max_runs","campaign_id","product_values","corpus_sha256");
    private record Issued(Path child,JsonObject policy){ }
    private final Path host,approval,used;
    private final String fingerprint;
    private final JsonObject policy,hostBinding;
    private final Map<Path,Issued> rounds=new LinkedHashMap<>();
    SalesforceTimesaleReplayParent(Path hostRoot,Path parentFile)throws Exception {
        host=VocInboxRunner.scratchPath(hostRoot);approval=parentFile.toAbsolutePath().normalize();privateFile(approval);String raw=VocIntake.readSmall(approval,131072);fingerprint=ReviewLedger.hash(raw);policy=VocIntake.parseObject(raw);
        VocIntake.require(policy.keySet().equals(FIELDS)&&number("schema_version")==1&&number("max_runs")==20&&number("max_cases")==100,"반복 시연은 최대 20회·회차별 가상 문의 100건으로 한정합니다.");
        UUID.fromString(text("approval_id"));for(String key:List.of("approved_synthetic","notifications_checked","allow_case_create","allow_case_read","allow_public_comment","allow_result_comment"))VocIntake.require(NextAction.bool(policy,key),"가상 문의·공개 답변·결과 기록 및 알림 확인의 명시적 승인이 필요합니다.");
        VocIntake.require(text("org_id").matches("00D[A-Za-z0-9]{12}(?:[A-Za-z0-9]{3})?")&&text("owner_id").matches("005[A-Za-z0-9]{15}")&&text("campaign_id").equals("TS-WINTER")&&!text("status").isBlank()&&!text("origin").isBlank(),"승인한 조직·소유자·가상 행사·접수 상태가 필요합니다.");
        VocIntake.require(text("corpus_sha256").equals(SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports())),"승인한 가상 문의 원문 100건과 다릅니다.");var products=policy.getAsJsonObject("product_values");VocIntake.require(products!=null&&products.keySet().equals(Set.of("TS-KNIT","TS-DENIM")),"승인한 행사 두 상품 연결이 필요합니다.");for(String key:products.keySet()){String value=VocIntake.string(products,key);VocIntake.require(!value.isBlank()&&value.length()<=120,"상품 연결 값 범위 오류");}
        Instant start=Instant.parse(text("valid_from")),end=Instant.parse(text("expires_at"));VocIntake.require(end.isAfter(start)&&!end.isAfter(start.plus(Duration.ofHours(48))),"반복 시연 승인 기간은 최대 48시간입니다.");
        used=approval.resolveSibling(approval.getFileName()+".used");hostBinding=SalesforceTimesaleTransport.json("host_root",host.toString(),"parent_sha256",fingerprint,"approval_id",text("approval_id"));checkParent();Files.createDirectories(host);writeOnce(used,hostBinding);check();
    }
    private String text(String key){return VocIntake.string(policy,key);}
    private long number(String key){return WorkLedger.integer(policy,key);}
    Instant expiresAt(){return Instant.parse(text("expires_at"));}
    private static void privateFile(Path file)throws Exception {SalesforceConnection.safe(file);VocIntake.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------")),"승인·발급 기록은 링크 없는 소유자 전용 파일이어야 합니다.");}
    private void checkParent()throws Exception {
        SalesforceConnection.safe(host);
        privateFile(approval);VocIntake.require(ReviewLedger.hash(VocIntake.readSmall(approval,131072)).equals(fingerprint),"반복 시연 부모 승인이 변경·회수됐습니다.");VocIntake.require(!Files.exists(approval.resolveSibling(approval.getFileName()+".stop"),LinkOption.NOFOLLOW_LINKS)&&!Files.exists(host.resolve("stop"),LinkOption.NOFOLLOW_LINKS),"반복 시연 승인이 중지됐습니다.");
        Instant now=Instant.now();VocIntake.require(!now.isBefore(Instant.parse(text("valid_from")))&&now.isBefore(Instant.parse(text("expires_at"))),"반복 시연 승인 기간이 아닙니다.");
    }
    synchronized void check()throws Exception {checkParent();privateFile(used);VocIntake.require(SalesforceConnection.read(used).equals(hostBinding),"반복 시연 단일 호스트 결속이 변경됐습니다.");}
    synchronized Path bind(Path roundRoot)throws Exception {
        check();Path round=VocInboxRunner.scratchPath(roundRoot);VocIntake.require(round.startsWith(host)&&!round.equals(host),"이 호스트 하위의 새 시연 회차만 승인할 수 있습니다.");Issued existing=rounds.get(round);
        if(existing!=null){privateFile(existing.child());VocIntake.require(SalesforceConnection.read(existing.child()).equals(existing.policy()),"이미 발급한 회차 승인이 변경됐습니다.");return existing.child();}
        VocIntake.require(rounds.size()<20,"승인한 반복 시연 20회를 모두 사용했습니다.");Path child=round.resolve("salesforce-timesale-round-approval.json");SalesforceConnection.safe(child);VocIntake.require(!Files.exists(child,LinkOption.NOFOLLOW_LINKS),"기존 회차 승인 파일은 덮어쓰거나 재사용하지 않습니다.");
        var next=policy.deepCopy();next.remove("max_runs");next.addProperty("approval_id",UUID.randomUUID().toString());next.addProperty("run_id",UUID.randomUUID().toString());next.addProperty("trial_tag","FASHION-TRIAL-"+UUID.randomUUID().toString().replace("-","").substring(0,12).toUpperCase(Locale.ROOT));
        Files.createDirectories(round);var issued=new Issued(child,next);rounds.put(round,issued);Path journal=host.resolve("salesforce-timesale-replay-issued");SalesforceConnection.safe(journal);Files.createDirectories(journal);var reservation=SalesforceTimesaleTransport.json("index",rounds.size(),"round_root",round.toString(),"parent_sha256",fingerprint,"child_sha256",ReviewLedger.hash(next.toString()),"run_id",VocIntake.string(next,"run_id"),"trial_tag",VocIntake.string(next,"trial_tag"));check();writeOnce(journal.resolve(String.format(Locale.ROOT,"%02d.json",rounds.size())),reservation);check();writeOnce(child,next);check();return child;
    }
    private static void writeOnce(Path path,JsonObject value)throws Exception {
        SalesforceConnection.safe(path);try(var channel=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){var bytes=ByteBuffer.wrap((value+"\n").getBytes(StandardCharsets.UTF_8));while(bytes.hasRemaining())channel.write(bytes);channel.force(true);}catch(FileAlreadyExistsException exists){throw new IllegalArgumentException("이미 사용한 승인·발급 기록은 재사용하지 않습니다.");}
    }
}
