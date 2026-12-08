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
    private final Map<Path,Issued> cleanups=new HashMap<>();
    SalesforceTimesaleReplayParent(Path hostRoot,Path parentFile)throws Exception {
        host=VocInboxRunner.scratchPath(hostRoot);approval=parentFile.toAbsolutePath().normalize();privateFile(approval);String raw=VocIntake.readSmall(approval,131072);fingerprint=ReviewLedger.hash(raw);policy=VocIntake.parseObject(raw);
        var resetFields=new HashSet<>(FIELDS);resetFields.addAll(Set.of("allow_previous_case_delete","protected_case_ids"));boolean legacy=number("schema_version")==1&&policy.keySet().equals(FIELDS),reset=number("schema_version")==2&&policy.keySet().equals(resetFields)&&NextAction.bool(policy,"allow_previous_case_delete");VocIntake.require((legacy||reset)&&number("max_runs")==20&&number("max_cases")==100,"반복 시연은 최대 20회·회차별 가상 문의 100건으로 한정합니다.");
        if(reset){var protectedIds=policy.getAsJsonArray("protected_case_ids");VocIntake.require(protectedIds!=null&&!protectedIds.isEmpty()&&protectedIds.size()<=2000,"기존 문의 보존 목록이 필요합니다.");var seen=new HashSet<String>();for(var rawId:protectedIds){String id=rawId.getAsString();VocIntake.require(id.matches("500[A-Za-z0-9]{15}")&&seen.add(id),"기존 문의 보존 목록은 정확하고 중복이 없어야 합니다.");}}
        UUID.fromString(text("approval_id"));for(String key:List.of("approved_synthetic","notifications_checked","allow_case_create","allow_case_read","allow_public_comment","allow_result_comment"))VocIntake.require(NextAction.bool(policy,key),"가상 문의·공개 답변·결과 기록 및 알림 확인의 명시적 승인이 필요합니다.");
        VocIntake.require(text("org_id").matches("00D[A-Za-z0-9]{12}(?:[A-Za-z0-9]{3})?")&&text("owner_id").matches("005[A-Za-z0-9]{15}")&&text("campaign_id").equals("TS-WINTER")&&!text("status").isBlank()&&!text("origin").isBlank(),"승인한 조직·소유자·가상 행사·접수 상태가 필요합니다.");
        VocIntake.require(text("corpus_sha256").equals(SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports())),"승인한 가상 문의 원문 100건과 다릅니다.");var products=policy.getAsJsonObject("product_values");VocIntake.require(products!=null&&products.keySet().equals(Set.of("TS-KNIT","TS-DENIM")),"승인한 행사 두 상품 연결이 필요합니다.");for(String key:products.keySet()){String value=VocIntake.string(products,key);VocIntake.require(!value.isBlank()&&value.length()<=120,"상품 연결 값 범위 오류");}
        Instant start=Instant.parse(text("valid_from")),end=Instant.parse(text("expires_at"));VocIntake.require(end.isAfter(start)&&!end.isAfter(start.plus(Duration.ofHours(48))),"반복 시연 승인 기간은 최대 48시간입니다.");
        used=approval.resolveSibling(approval.getFileName()+".used");hostBinding=SalesforceTimesaleTransport.json("host_root",host.toString(),"parent_sha256",fingerprint,"approval_id",text("approval_id"));checkParent();Files.createDirectories(host);writeOnce(used,hostBinding);check();
    }
    private String text(String key){return VocIntake.string(policy,key);}
    private long number(String key){return WorkLedger.integer(policy,key);}
    Instant expiresAt(){return Instant.parse(text("expires_at"));}
    boolean allowPreviousCaseDelete(){return number("schema_version")==2&&NextAction.bool(policy,"allow_previous_case_delete");}
    private static void privateFile(Path file)throws Exception {SalesforceConnection.safe(file);VocIntake.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)&&Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------")),"승인·발급 기록은 링크 없는 소유자 전용 파일이어야 합니다.");}
    private void checkParent()throws Exception {
        SalesforceConnection.safe(host);
        privateFile(approval);VocIntake.require(ReviewLedger.hash(VocIntake.readSmall(approval,131072)).equals(fingerprint),"반복 시연 부모 승인이 변경·회수됐습니다.");VocIntake.require(!Files.exists(approval.resolveSibling(approval.getFileName()+".stop"),LinkOption.NOFOLLOW_LINKS)&&!Files.exists(host.resolve("stop"),LinkOption.NOFOLLOW_LINKS),"반복 시연 승인이 중지됐습니다.");
        Instant now=Instant.now();VocIntake.require(!now.isBefore(Instant.parse(text("valid_from")))&&now.isBefore(Instant.parse(text("expires_at"))),"반복 시연 승인 기간이 아닙니다.");
    }
    synchronized void check()throws Exception {checkParent();privateFile(used);VocIntake.require(SalesforceConnection.read(used).equals(hostBinding),"반복 시연 단일 호스트 결속이 변경됐습니다.");for(var cleanup:cleanups.values()){privateFile(cleanup.child());VocIntake.require(SalesforceTimesaleReset.readPolicy(cleanup.child()).equals(cleanup.policy()),"발급한 직전 회차 정리 승인이 변경됐습니다.");}}
    synchronized Path bind(Path roundRoot)throws Exception {
        check();Path round=VocInboxRunner.scratchPath(roundRoot);VocIntake.require(round.startsWith(host)&&!round.equals(host),"이 호스트 하위의 새 시연 회차만 승인할 수 있습니다.");Issued existing=rounds.get(round);
        if(existing!=null){privateFile(existing.child());VocIntake.require(SalesforceConnection.read(existing.child()).equals(existing.policy()),"이미 발급한 회차 승인이 변경됐습니다.");return existing.child();}
        if(allowPreviousCaseDelete()&&!rounds.isEmpty()){Path previous=new ArrayList<>(rounds.keySet()).get(rounds.size()-1);Issued reset=cleanups.get(previous);VocIntake.require(reset!=null,"직전 시험 문의 보관·정리 확인 전 다음 회차를 준비하지 않습니다.");var receipt=SalesforceConnection.read(reset.child().getParent().resolve("reset-receipt.json"));VocIntake.require(NextAction.bool(receipt,"verified")&&NextAction.bool(receipt,"archived")&&VocIntake.string(receipt,"approval_sha256").equals(ReviewLedger.hash(VocIntake.readSmall(reset.child(),2097152))),"직전 시험 문의 정리 결과가 불명입니다.");}
        VocIntake.require(rounds.size()<20,"승인한 반복 시연 20회를 모두 사용했습니다.");Path child=round.resolve("salesforce-timesale-round-approval.json");SalesforceConnection.safe(child);VocIntake.require(!Files.exists(child,LinkOption.NOFOLLOW_LINKS),"기존 회차 승인 파일은 덮어쓰거나 재사용하지 않습니다.");
        var next=policy.deepCopy();next.remove("max_runs");next.remove("allow_previous_case_delete");next.remove("protected_case_ids");next.addProperty("schema_version",1);next.addProperty("approval_id",UUID.randomUUID().toString());next.addProperty("run_id",UUID.randomUUID().toString());next.addProperty("trial_tag","FASHION-TRIAL-"+UUID.randomUUID().toString().replace("-","").substring(0,12).toUpperCase(Locale.ROOT));
        Files.createDirectories(round);var issued=new Issued(child,next);rounds.put(round,issued);Path journal=host.resolve("salesforce-timesale-replay-issued");SalesforceConnection.safe(journal);Files.createDirectories(journal);var reservation=SalesforceTimesaleTransport.json("index",rounds.size(),"round_root",round.toString(),"parent_sha256",fingerprint,"child_sha256",ReviewLedger.hash(next.toString()),"run_id",VocIntake.string(next,"run_id"),"trial_tag",VocIntake.string(next,"trial_tag"));check();writeOnce(journal.resolve(String.format(Locale.ROOT,"%02d.json",rounds.size())),reservation);check();writeOnce(child,next);check();return child;
    }
    synchronized Path resetPolicy(Path previousRound,Path resetRoot)throws Exception {
        check();VocIntake.require(allowPreviousCaseDelete(),"직전 시험 문의 삭제가 명시 승인된 반복 시연만 정리할 수 있습니다.");Path previous=VocInboxRunner.scratchPath(previousRound),destination=VocInboxRunner.scratchPath(resetRoot);Issued issued=rounds.get(previous);VocIntake.require(issued!=null&&previous.equals(new ArrayList<>(rounds.keySet()).get(rounds.size()-1))&&SalesforceConnection.read(issued.child()).equals(issued.policy()),"이 부모가 발급한 직전 회차만 정리할 수 있습니다.");VocIntake.require(destination.startsWith(host)&&!destination.equals(host)&&!destination.startsWith(previous)&&!previous.startsWith(destination),"원래 회차를 변경하지 않는 호스트 하위 별도 정리 경로가 필요합니다.");Issued old=cleanups.get(previous);if(old!=null){VocIntake.require(old.child().getParent().equals(destination),"같은 회차에 다른 정리 승인을 발급하지 않습니다.");return old.child();}
        var targets=SalesforceTimesaleReset.targets(previous);var next=SalesforceTimesaleTransport.json("schema_version",1,"approval_id",UUID.randomUUID().toString(),"org_id",text("org_id"),"valid_from",text("valid_from"),"expires_at",text("expires_at"),"approved_synthetic",true,"notifications_checked",true,"allow_case_delete",true,"max_cases",100);next.add("protected_case_ids",policy.getAsJsonArray("protected_case_ids").deepCopy());next.add("targets",targets);Files.createDirectories(destination);Path path=destination.resolve("salesforce-timesale-reset-approval.json");check();writeOnce(path,next);cleanups.put(previous,new Issued(path,next));return path;
    }
    private static void writeOnce(Path path,JsonObject value)throws Exception {
        SalesforceConnection.safe(path);try(var channel=FileChannel.open(path,Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){var bytes=ByteBuffer.wrap((value+"\n").getBytes(StandardCharsets.UTF_8));while(bytes.hasRemaining())channel.write(bytes);channel.force(true);}catch(FileAlreadyExistsException exists){throw new IllegalArgumentException("이미 사용한 승인·발급 기록은 재사용하지 않습니다.");}
    }
}
