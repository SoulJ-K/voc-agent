import com.google.gson.*;
import java.nio.file.*;
import java.time.*;

/** Optional durable host budget. Reserved before a model call; uncertain attempts remain counted. */
final class ResolutionBudget {
    private ResolutionBudget() {}
    static void reserve(Path root,JsonObject row) throws Exception {
        ResolutionStore.locked(root,()->{
            Path file=root.resolve("automation-budget.json");VocInboxRunner.noLinks(file);
            if(Files.notExists(file))return null;
            var policy=VocInboxRunner.read(file);VocIntake.fields(policy,"synthetic","version","max_model_calls","not_after");
            VocIntake.require(NextAction.bool(policy,"synthetic"),"가상 자동화 예산 정책 필요");
            String version=VocIntake.string(policy,"version");int max=WorkLedger.integer(policy,"max_model_calls");
            VocIntake.require(!version.isBlank() && max>=0 && max<=10000 && Instant.now().isBefore(Instant.parse(VocIntake.string(policy,"not_after"))),"자동화 예산이 만료되었거나 잘못되었습니다");
            Path ledger=root.resolve("automation-budget-ledger.json");VocInboxRunner.noLinks(ledger);
            JsonObject state=Files.exists(ledger)?VocInboxRunner.read(ledger):new JsonObject();
            if(!state.has("counts"))state.add("counts",new JsonObject());
            String key=ReviewLedger.hash(version);var counts=state.getAsJsonObject("counts");int used=counts.has(key)?counts.get(key).getAsInt():0;
            VocIntake.require(used>=0 && used<max,"승인된 자동화 호출 예산을 소진했습니다. 자동 재시도하지 않습니다");
            counts.addProperty(key,used+1);state.addProperty("last_case",VocIntake.string(row,"id"));state.addProperty("reserved_at",Instant.now().toString());
            WorkLifecycle.persist(ledger,state);return null;
        });
    }
}
