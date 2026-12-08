import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** Bounded local policy issuance only; this test has no Slack network transport. */
public final class TimesaleReplaySlackParentTest {
    private TimesaleReplaySlackParentTest(){ }
    private static final class Time extends Clock {
        Instant now=Instant.now();
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId zone){return this;}
        @Override public Instant instant(){return now;}
    }
    private static void check(boolean v,String why){WorkflowTest.require(v,why);}
    static Path approval(Path directory,Clock clock,int maximum)throws Exception {
        var policy=ResolutionWorkflow.json("launch_id",UUID.randomUUID().toString(),"campaign_id","TS-WINTER","self_recipient","U12345678","expires_at",clock.instant().plusSeconds(3600).toString());
        policy.addProperty("enabled",true);policy.addProperty("launch_once",true);policy.addProperty("max_runs",maximum);policy.addProperty("max_issues",1);policy.addProperty("max_posts",1);policy.addProperty("max_updates",2);
        Path file=directory.resolve("replay-approval-"+UUID.randomUUID()+".json");Files.writeString(file,policy.toString(),StandardOpenOption.CREATE_NEW);Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));return file;
    }
    private static void denied(RunnableWithException action,String reason)throws Exception {try{action.run();throw new AssertionError(reason);}catch(IllegalArgumentException expected){ /* policy rejection */ }}
    @FunctionalInterface interface RunnableWithException {void run()throws Exception;}
    public static void main(String[] args)throws Exception {
        var time=new Time();Path root=WorkflowTest.scratch(),source=approval(root,time,20),host=Files.createDirectory(root.resolve("host"));
        var parent=new TimesaleReplaySlackParent(host,source,"U12345678",time);String firstDoc=UUID.randomUUID().toString();
        parent.checkAvailable(firstDoc);Path first=Files.createDirectory(root.resolve("round0"));parent.bind(first,UUID.randomUUID().toString(),firstDoc);
        var bound=JsonParser.parseString(Files.readString(first.resolve("timesale-slack-policy.json"))).getAsJsonObject();check(bound.get("max_posts").getAsInt()==1&&bound.get("max_updates").getAsInt()==2&&!bound.has("max_runs"),"each child retains the original strict one-post/two-update policy");
        denied(()->parent.checkAvailable(firstDoc),"same document must never mint twice");
        for(int i=1;i<20;i++)parent.bind(Files.createDirectory(root.resolve("round"+i)),UUID.randomUUID().toString(),UUID.randomUUID().toString());
        denied(()->parent.checkAvailable(UUID.randomUUID().toString()),"21st replay must be rejected before creating a child");
        try{new TimesaleReplaySlackParent(Files.createDirectory(root.resolve("another-host")),source,"U12345678",time);throw new AssertionError("parent launch cannot be reused");}catch(FileAlreadyExistsException expected){ /* consumed launch */ }
        Path revRoot=WorkflowTest.scratch(),revSource=approval(revRoot,time,20);var revoked=new TimesaleReplaySlackParent(Files.createDirectory(revRoot.resolve("host")),revSource,"U12345678",time);
        var changed=JsonParser.parseString(Files.readString(revSource)).getAsJsonObject();changed.addProperty("enabled",false);Files.writeString(revSource,changed.toString());
        denied(()->revoked.checkAvailable(UUID.randomUUID().toString()),"changed parent must revoke future child issuance");check(!revoked.active(),"changed parent also revokes an existing child transport permission");
        Path expRoot=WorkflowTest.scratch(),expSource=approval(expRoot,time,20);var expired=new TimesaleReplaySlackParent(Files.createDirectory(expRoot.resolve("host")),expSource,"U12345678",time);time.now=time.now.plusSeconds(3601);
        denied(()->expired.checkAvailable(UUID.randomUUID().toString()),"expiry must be checked before a new round");
        Path nextRoot=WorkflowTest.scratch(),nextSource=approval(nextRoot,time,1);var nextPolicy=VocIntake.parseObject(Files.readString(nextSource));nextPolicy.addProperty("expires_at",time.instant().plusSeconds(31*3600).toString());Files.writeString(nextSource,nextPolicy.toString());
        var nextParent=new TimesaleReplaySlackParent(Files.createDirectory(nextRoot.resolve("host")),nextSource,"U12345678",time);check(nextParent.active(),"next-afternoon Slack approval is ready without sending");
        System.out.println("PASS strict fresh children, 20-run cap, document idempotence, parent launch once, source revocation and expiry");
    }
}
