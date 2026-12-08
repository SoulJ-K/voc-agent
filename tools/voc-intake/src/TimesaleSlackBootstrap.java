import com.google.gson.*;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** Consumes one host-issued launch approval; never creates or extends an approval. */
final class TimesaleSlackBootstrap {
    private static final Set<String> FIELDS=Set.of("enabled","launch_once","launch_id","campaign_id","self_recipient","expires_at","max_issues","max_posts","max_updates");
    private TimesaleSlackBootstrap() { }
    private static void require(boolean condition,String message){if(!condition)throw new IllegalArgumentException(message);}
    private static String string(JsonObject value,String key){require(value.has(key)&&value.get(key).isJsonPrimitive()&&value.get(key).getAsJsonPrimitive().isString(),"Slack 승인 정책의 문자열 항목을 확인해 주세요.");return value.get(key).getAsString();}
    private static boolean uuid(String value){try{return UUID.fromString(value).toString().equals(value);}catch(IllegalArgumentException invalid){return false;}}
    private static void noLinks(Path path) throws IOException {for(Path p=path.toAbsolutePath().normalize();p!=null;p=p.getParent())require(!Files.isSymbolicLink(p),"Slack 승인 경로의 심볼릭 링크는 사용할 수 없습니다.");}
    private static void privateFile(Path file) throws IOException {var permissions=Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS);require(permissions.equals(PosixFilePermissions.fromString("rw-------")),"Slack 승인 원본은 소유자만 읽고 쓸 수 있어야 합니다.");}
    private static void writeNewPrivate(Path file,JsonObject value) throws IOException {
        noLinks(file);Set<OpenOption> options=Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        try(SeekableByteChannel channel=Files.newByteChannel(file,options,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))){ByteBuffer bytes=StandardCharsets.UTF_8.encode(value.toString());while(bytes.hasRemaining())channel.write(bytes);}
    }
    static Path bind(Path runtime,String runId,String campaignId,Path approvalFile,String selfRecipient,Clock clock) throws IOException {
        require(uuid(runId)&&campaignId!=null&&!campaignId.isBlank(),"현재 실행과 행사 범위를 확인해 주세요.");
        require(selfRecipient!=null&&selfRecipient.matches("[UW][A-Z0-9]{8,30}"),"승인된 본인 Slack 수신자 설정이 필요합니다.");
        Path root=runtime.toAbsolutePath().normalize(),source=approvalFile.toAbsolutePath().normalize();noLinks(root);noLinks(source);require(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)&&Files.isRegularFile(source,LinkOption.NOFOLLOW_LINKS),"기존 실행 경로와 승인 원본 파일이 필요합니다.");privateFile(source);require(Files.size(source)<=16384,"Slack 승인 원본 크기를 확인해 주세요.");
        JsonObject approved;
        try{var parsed=JsonParser.parseString(Files.readString(source));require(parsed.isJsonObject(),"Slack 승인 원본 형식을 확인해 주세요.");approved=parsed.getAsJsonObject();}catch(JsonParseException invalid){throw new IllegalArgumentException("Slack 승인 원본을 읽을 수 없습니다.");}
        require(approved.keySet().equals(FIELDS),"Slack 승인 원본 항목이 승인 계약과 다릅니다.");
        for(String flag:List.of("enabled","launch_once"))require(approved.get(flag).isJsonPrimitive()&&approved.get(flag).getAsJsonPrimitive().isBoolean()&&approved.get(flag).getAsBoolean(),"명시적인 단일 실행 Slack 승인이 필요합니다.");
        String launchId=string(approved,"launch_id");require(uuid(launchId),"Slack 승인 실행 식별자가 필요합니다.");require(campaignId.equals(string(approved,"campaign_id"))&&selfRecipient.equals(string(approved,"self_recipient")),"승인된 행사 또는 본인 수신자가 현재 설정과 다릅니다.");
        Instant expires;
        try{expires=Instant.parse(string(approved,"expires_at"));}catch(DateTimeException invalid){throw new IllegalArgumentException("Slack 승인 만료 시각을 확인해 주세요.");}
        Instant now=clock.instant();require(expires.isAfter(now)&&!expires.isAfter(now.plus(Duration.ofHours(48))),"Slack 승인 기간은 현재부터 최대 48시간 이내여야 합니다.");
        for(String key:List.of("max_issues","max_posts"))require(approved.get(key).isJsonPrimitive()&&approved.get(key).getAsJsonPrimitive().isNumber()&&approved.get(key).getAsBigDecimal().compareTo(java.math.BigDecimal.ONE)==0,"Slack 승인은 이슈·발송을 각각 한 번으로 제한해야 합니다.");
        require(new JsonPrimitive(1).equals(approved.get("max_updates"))||new JsonPrimitive(2).equals(approved.get("max_updates")),"Slack 수정은 대응안과 최종 건수 반영을 위해 최대 두 번만 허용합니다.");
        Path destination=root.resolve("timesale-slack-policy.json"),used=source.resolveSibling(source.getFileName()+".used");noLinks(destination);noLinks(used);require(!Files.exists(destination,LinkOption.NOFOLLOW_LINKS)&&!Files.exists(used,LinkOption.NOFOLLOW_LINKS),"이미 사용한 Slack 승인 또는 실행 정책은 재사용할 수 없습니다.");
        JsonObject receipt=new JsonObject();receipt.addProperty("run_id",runId);receipt.addProperty("launch_id",launchId);writeNewPrivate(used,receipt);
        JsonObject bound=approved.deepCopy();bound.remove("launch_id");bound.remove("launch_once");bound.addProperty("run_id",runId);writeNewPrivate(destination,bound);return destination;
    }
}
