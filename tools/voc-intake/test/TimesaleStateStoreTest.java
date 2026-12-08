import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Fresh synthetic files only; no model calls or changes to global ledger limits. */
public final class TimesaleStateStoreTest {
    private static int passed;
    private TimesaleStateStoreTest() { }
    public static void main(String[] args)throws Exception {
        Path scratch=WorkflowTest.scratch();
        largeCampaignRoundTrip(scratch.resolve("large"));
        oversizedWritePreservesOriginal(scratch.resolve("oversized"));
        rejectsLinkedPaths(scratch.resolve("links"));
        rejectsOversizedOrNonObjectRead(scratch.resolve("read"));
        System.out.println("RESULT passed="+passed+" failed=0 scratch="+scratch);
    }
    private static JsonObject state(int count) {
        JsonObject result=new JsonObject();result.addProperty("synthetic",true);result.addProperty("schema_version",1);
        JsonArray rows=new JsonArray();
        for(int i=0;i<count;i++) {
            JsonObject row=new JsonObject();row.addProperty("id","FICTIONAL-"+i);
            row.addProperty("body","행사 가격을 보고 결제 전 화면을 확인했는데 금액이 다르게 나옵니다. ".repeat(30));
            row.addProperty("reason","고객 원문과 같은 행사에 연결된 가상 관측을 보존합니다. ".repeat(8));rows.add(row);
        }
        result.add("inquiries",rows);return result;
    }
    private static void largeCampaignRoundTrip(Path root)throws Exception {
        Files.createDirectories(root);Path target=root.resolve("timesale-state.json");
        for(int count:new int[]{100,200}) {
            JsonObject expected=state(count);TimesaleStateStore.write(target,expected);
            require(Files.size(target)>131072,"test data exceeds the existing 128KiB global cap");
            require(expected.equals(TimesaleStateStore.read(target)),"all original large-ledger records survive reload");
            require(TimesaleStateStore.read(target).getAsJsonArray("inquiries").size()==count,"all report identities retained");
        }
        try(var files=Files.list(root)){require(files.count()==1,"atomic replacement leaves no pending files");}
        pass("100And200ReportLedgerRoundTripAbove128KiB");
    }
    private static void oversizedWritePreservesOriginal(Path root)throws Exception {
        Files.createDirectories(root);Path target=root.resolve("timesale-state.json");JsonObject first=state(1);
        TimesaleStateStore.write(target,first);byte[] original=Files.readAllBytes(target);
        JsonObject huge=new JsonObject();huge.addProperty("body","X".repeat(4*1024*1024));
        rejected(()->TimesaleStateStore.write(target,huge));
        require(Arrays.equals(original,Files.readAllBytes(target)),"oversized write never overwrites prior ledger");
        try(var files=Files.list(root)){require(files.count()==1,"oversized rejection does not leave pending files");}
        pass("oversizedWriteRejectedBeforeOriginalMutation");
    }
    private static void rejectsLinkedPaths(Path root)throws Exception {
        Files.createDirectories(root);Path original=root.resolve("real.json");TimesaleStateStore.write(original,state(1));
        byte[] before=Files.readAllBytes(original);Path linked=root.resolve("linked.json");Files.createSymbolicLink(linked,original);
        rejected(()->TimesaleStateStore.write(linked,state(2)));rejected(()->TimesaleStateStore.read(linked));
        Path realDir=Files.createDirectory(root.resolve("real-dir"));TimesaleStateStore.write(realDir.resolve("state.json"),state(1));
        Path linkDir=root.resolve("linked-dir");Files.createSymbolicLink(linkDir,realDir);
        rejected(()->TimesaleStateStore.write(linkDir.resolve("state.json"),state(2)));
        rejected(()->TimesaleStateStore.read(linkDir.resolve("state.json")));
        require(Arrays.equals(before,Files.readAllBytes(original)),"symbolic link rejection preserves original");
        pass("targetAndParentSymbolicLinksRejected");
    }
    private static void rejectsOversizedOrNonObjectRead(Path root)throws Exception {
        Files.createDirectories(root);Path big=root.resolve("too-big.json");
        Files.writeString(big," ".repeat(4*1024*1024+1),StandardCharsets.UTF_8);
        rejected(()->TimesaleStateStore.read(big));Path array=root.resolve("array.json");Files.writeString(array,"[]");
        rejected(()->TimesaleStateStore.read(array));Path corrupt=root.resolve("corrupt.json");Files.writeString(corrupt,"{not json");
        rejected(()->TimesaleStateStore.read(corrupt));
        pass("oversizedAndMalformedReadsRejected");
    }
    @FunctionalInterface private interface Work {void run()throws Exception;}
    private static void rejected(Work work)throws Exception {
        try{work.run();}catch(IllegalArgumentException|java.io.IOException expected){return;}
        throw new AssertionError("operation should have been rejected");
    }
    private static void require(boolean okay,String reason){if(!okay)throw new AssertionError(reason);}
    private static void pass(String name){passed++;System.out.println("PASS "+name);}
}
