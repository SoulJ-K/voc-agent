import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

public final class TimesaleSlackBootstrapTest {
    private static final Clock CLOCK=Clock.fixed(Instant.parse("2026-12-08T01:00:00Z"),ZoneOffset.UTC);
    private static final String RUN="11111111-1111-4111-8111-111111111111",SELF="U0000000001";
    private static int passed;
    private static JsonObject template(){var j=new JsonObject();j.addProperty("enabled",true);j.addProperty("launch_once",true);j.addProperty("launch_id",UUID.randomUUID().toString());j.addProperty("campaign_id","TS-WINTER");j.addProperty("self_recipient",SELF);j.addProperty("expires_at","2026-12-08T02:00:00Z");for(String key:List.of("max_issues","max_posts","max_updates"))j.addProperty(key,1);return j;}
    private static Path write(Path root,JsonObject j) throws Exception {Path p=root.resolve(UUID.randomUUID()+".json");Files.writeString(p,j.toString());Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));return p;}
    private static void check(boolean condition){if(!condition)throw new AssertionError("bootstrap boundary check failed");}
    private static void reject(Path root,Path template,String self) throws Exception {try{TimesaleSlackBootstrap.bind(root,RUN,"TS-WINTER",template,self,CLOCK);throw new AssertionError("unsafe approval accepted");}catch(IllegalArgumentException|java.io.IOException expected){check(!Files.exists(Path.of(template+".used")));}}
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory(Path.of(args[0]),"bootstrap-test-");
        Path run=Files.createDirectory(root.resolve("valid")),policy=write(root,template());Path bound=TimesaleSlackBootstrap.bind(run,RUN,"TS-WINTER",policy,SELF,CLOCK);var actual=JsonParser.parseString(Files.readString(bound)).getAsJsonObject();check(actual.keySet().equals(Set.of("enabled","run_id","campaign_id","self_recipient","expires_at","max_issues","max_posts","max_updates")));check(actual.get("run_id").getAsString().equals(RUN));check(!actual.has("launch_id"));check(Files.getPosixFilePermissions(bound).equals(PosixFilePermissions.fromString("rw-------")));var used=JsonParser.parseString(Files.readString(Path.of(policy+".used"))).getAsJsonObject();check(used.keySet().equals(Set.of("run_id","launch_id")));passed++;
        try{TimesaleSlackBootstrap.bind(Files.createDirectory(root.resolve("reuse")),RUN,"TS-WINTER",policy,SELF,CLOCK);throw new AssertionError("reused launch accepted");}catch(IllegalArgumentException|java.io.IOException expected){passed++;}
        for(String expiry:List.of("2026-12-08T00:00:00Z","2026-12-11T00:00:00Z")){var t=template();t.addProperty("expires_at",expiry);reject(Files.createTempDirectory(root,"expiry-"),write(root,t),SELF);}passed++;
        var tomorrow=template();tomorrow.addProperty("expires_at","2026-12-09T12:00:00Z");TimesaleSlackBootstrap.bind(Files.createDirectory(root.resolve("next-afternoon")),RUN,"TS-WINTER",write(root,tomorrow),SELF,CLOCK);passed++;
        var mismatch=template();mismatch.addProperty("campaign_id","OTHER");reject(Files.createTempDirectory(root,"campaign-"),write(root,mismatch),SELF);reject(Files.createTempDirectory(root,"recipient-"),write(root,template()),"U0000000002");passed++;
        var extra=template();extra.addProperty("unapproved","value");reject(Files.createTempDirectory(root,"extra-"),write(root,extra),SELF);var quota=template();quota.addProperty("max_posts",2);reject(Files.createTempDirectory(root,"quota-"),write(root,quota),SELF);passed++;
        var finalCount=template();finalCount.addProperty("max_updates",2);Path two=TimesaleSlackBootstrap.bind(Files.createDirectory(root.resolve("two-updates")),RUN,"TS-WINTER",write(root,finalCount),SELF,CLOCK);check(JsonParser.parseString(Files.readString(two)).getAsJsonObject().get("max_updates").getAsInt()==2);var tooMany=template();tooMany.addProperty("max_updates",3);reject(Files.createTempDirectory(root,"unbounded-updates-"),write(root,tooMany),SELF);passed++;
        Path real=write(root,template()),link=root.resolve("linked.json");Files.createSymbolicLink(link,real);reject(Files.createTempDirectory(root,"symlink-"),link,SELF);Path exposed=write(root,template());Files.setPosixFilePermissions(exposed,PosixFilePermissions.fromString("rw-r--r--"));reject(Files.createTempDirectory(root,"permissions-"),exposed,SELF);passed++;
        System.out.println("TimesaleSlackBootstrapTest PASS groups="+passed);
    }
}
