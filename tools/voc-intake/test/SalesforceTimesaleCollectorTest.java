import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.time.*;

/** Scoped additions still enter the original Salesforce receiver and never mark unrelated Cases missing. */
public final class SalesforceTimesaleCollectorTest {
    private SalesforceTimesaleCollectorTest() { }
    private static void check(boolean ok,String message){WorkflowTest.require(ok,message);}
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();String tag="FASHION-TRIAL-ABCDEF123456";
        String oldId="500AAAAAAAAAAAAAAA",freshId="500BBBBBBBBBBBBBBB",time="2026-12-08T01:00:00.000+0000";
        var original=SalesforceAutoIntakeTest.make(oldId,time);original.addProperty("SystemModstamp",time);original.addProperty("LastModifiedDate",time);
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed())) {
            var actor=flow.actor("crm-intake");flow.ingestSalesforce(actor,original,true);
            Path oldFile=root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(oldId)+".json");
            Instant until=Instant.now().plusSeconds(12);
            while(Set.of("INVESTIGATING","RECEIVED").contains(VocIntake.string(VocInboxRunner.read(oldFile),"status"))&&Instant.now().isBefore(until))Thread.sleep(20);
            byte[] originalBytes=Files.readAllBytes(oldFile);
            Path ordinary=root.resolve("salesforce-auto-state.json");Files.writeString(ordinary,"{\"ordinary\":true}\n");byte[] ordinaryBytes=Files.readAllBytes(ordinary);
            var rows=new LinkedHashMap<String,JsonObject>();var unique=new HashSet<String>();var sawOriginalMirror=new boolean[]{false};
            SalesforceAutoIntake.Reader reader=query->{
                check(query.contains(tag)&&!query.contains(oldId),"scoped reader never asks for unrelated original Cases");
                var result=new JsonArray();for(var row:rows.values())result.add(row.deepCopy());return result;
            };
            SalesforceAutoIntake.Accepted accepted=row->{String id=VocIntake.string(row,"Id");
                Path mirror=root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(id)+".json");
                sawOriginalMirror[0]=Files.isRegularFile(mirror)&&VocIntake.string(VocInboxRunner.read(mirror),"body").equals(VocIntake.string(row,"Description"));unique.add(id);
            };
            var fresh=SalesforceAutoIntakeTest.make(freshId,time);fresh.addProperty("Subject","["+tag+"] 할인 금액 확인");fresh.addProperty("SystemModstamp",time);fresh.addProperty("LastModifiedDate",time);rows.put(freshId,fresh);
            var watcher=new SalesforceAutoIntake(root,flow,actor,reader,tag,accepted);watcher.poll();
            check(unique.isEmpty(),"initial baseline does not import the preflight Case before the scheduled start");
            watcher.poll();new SalesforceAutoIntake(root,flow,actor,reader,tag,accepted).poll();
            check(sawOriginalMirror[0]&&unique.equals(Set.of(freshId)),"callback receives the same original Case mirror and deduplicates by Salesforce ID");
            check(Arrays.equals(ordinaryBytes,Files.readAllBytes(ordinary)),"scoped collector preserves the ordinary collector checkpoint");
            check(Arrays.equals(originalBytes,Files.readAllBytes(oldFile)),"ordinary imported Case remains byte-identical");
            rows.clear();watcher.poll();
            check(VocInboxRunner.read(root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(freshId)+".json")).has("source_missing"),"missing scoped Case is held");
            check(Arrays.equals(originalBytes,Files.readAllBytes(oldFile)),"a scope-limited query never marks unrelated existing Cases missing");
        }
        System.out.println("PASS scoped Salesforce receiver, original Case identity, independent checkpoint, deduplication and unrelated Case preservation");
    }
}
