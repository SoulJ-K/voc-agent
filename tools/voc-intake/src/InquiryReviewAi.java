import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Host-only opt-in for a bounded read-only payment review continuation.
 * Policy is never supplied by the browser; no transport/model/actor is selected by JSON.
 * Initial workflow budget is unchanged. These at most three calls are a separately
 * approved continuation budget, consumed durably BEFORE invoking the transport. */
public final class InquiryReviewAi {
    private InquiryReviewAi() {}
    record Binding(Path flow,String inputHash) {}
    static VocIntake.Transport connect(Path file,VocIntake.Transport underlying) throws Exception {
        Path policy=VocInboxRunner.scratchPath(file);String hash=VocWorkflow.digest(policy);JsonObject p=Investigator.read(policy);
        boolean requested=p.has("allow_requested_investigation") && NextAction.bool(p,"allow_requested_investigation");
        JsonObject fields=p.deepCopy();fields.remove("allow_requested_investigation");
        VocIntake.fields(fields,"schema_version","approved_synthetic","profile_home","expires_at","stop_file","max_model_calls","bindings");
        VocIntake.require(WorkLedger.integer(p,"schema_version")==1 && NextAction.bool(p,"approved_synthetic"),"가상 문의 AI 재개 승인 필요");
        Path home=Path.of(VocIntake.string(p,"profile_home"));
        VocIntake.require(home.isAbsolute() && home.equals(Path.of(Objects.requireNonNull(System.getenv("HERMES_HOME"))).toRealPath()),"현재 프로필과 AI 재개 승인 불일치");
        Instant expires=Instant.parse(VocIntake.string(p,"expires_at"));Path stop=VocInboxRunner.scratchPath(Path.of(VocIntake.string(p,"stop_file")));
        int cap=WorkLedger.integer(p,"max_model_calls");VocIntake.require(cap>=1 && cap<=3,"읽기 전용 재개 AI 한도는 1~3회");
        List<Binding> bindings=new ArrayList<>();Set<Path> unique=new HashSet<>();
        for(JsonElement raw:VocIntake.array(p,"bindings")) {
            JsonObject b=VocIntake.object(raw);VocIntake.fields(b,"workflow_dir","input_sha256");Path flow=VocInboxRunner.scratchPath(Path.of(VocIntake.string(b,"workflow_dir")));
            String input=VocIntake.string(b,"input_sha256");VocIntake.require(unique.add(flow) && input.matches("[0-9a-f]{64}") && input.equals(VocWorkflow.digest(flow.resolve("input.json"))),"AI 재개 문의/입력 지문 불일치");
            VocIntake.validateInput(Files.readString(flow.resolve("input.json")));bindings.add(new Binding(flow,input));
        }
        VocIntake.require(Instant.now().isBefore(expires) && !Files.exists(stop,LinkOption.NOFOLLOW_LINKS),"AI 재개 승인 만료/중지");
        VocIntake.Transport checked=(command,directory,timeout)-> {
            Path dir=VocInboxRunner.scratchPath(directory);Binding binding=null;
            for(Binding b:bindings) if(dir.startsWith(b.flow().resolve("runs"))) {VocIntake.require(binding==null,"AI 재개 문의 범위 중복");binding=b;}
            VocIntake.require(binding!=null,"승인 범위 밖의 문의");
            String purpose=binding.flow().resolve("runs").relativize(dir).getName(0).toString();
            VocIntake.require(purpose.startsWith("payment-reply-") || requested && purpose.startsWith("requested-investigation-"),"승인된 읽기 전용 조사만 허용");
            Path flow=binding.flow();VocInboxRunner.noLinks(policy);VocInboxRunner.noLinks(stop);
            VocIntake.require(hash.equals(VocWorkflow.digest(policy)) && Instant.now().isBefore(expires) && !Files.exists(stop,LinkOption.NOFOLLOW_LINKS),"현재 AI 재개 승인 변경/만료/중지");
            VocIntake.require(binding.inputHash().equals(VocWorkflow.digest(flow.resolve("input.json"))),"AI 재개 입력 변경");
            JsonObject state=VocWorkflow.load(flow);VocWorkflow.active(flow,state);
            int configured=WorkLedger.integer(Investigator.read(flow.resolve("config.json")),"timeout_seconds");
            Duration wait=Duration.ofMillis(Math.min(timeout.toMillis(),Math.min(Duration.ofSeconds(configured).toMillis(),Duration.between(Instant.now(),expires).toMillis())));
            VocIntake.require(wait.toMillis()>0,"AI 재개 대기 한도 만료");
            // CREATE_NEW slots survive process restart, disconnection and unknown results.
            JsonObject attempt=new JsonObject();attempt.addProperty("policy_sha256",hash);attempt.addProperty("directory",dir.toString());attempt.addProperty("started_at",Instant.now().toString());attempt.addProperty("timeout_ms",wait.toMillis());attempt.addProperty("automatic_retry",false);
            boolean reserved=false;
            for(int i=1;i<=cap;i++) {
                Path slot=flow.resolve("runs/review-ai-call-"+i+".json");
                try {VocIntake.writeNew(slot,VocIntake.JSON.toJson(attempt));reserved=true;break;}
                catch(FileAlreadyExistsException consumed) {VocInboxRunner.noLinks(slot);}
            }
            VocIntake.require(reserved,"AI 재개 호출 한도 도달. 자동 재시도 금지");
            VocIntake.writeNew(dir.resolve("review-ai-authorization.json"),VocIntake.JSON.toJson(attempt));
            VocIntake.CallResult result=underlying.call(command,dir,wait);
            VocInboxRunner.noLinks(policy);VocInboxRunner.noLinks(stop);
            VocIntake.require(hash.equals(VocWorkflow.digest(policy)) && Instant.now().isBefore(expires) && !Files.exists(stop,LinkOption.NOFOLLOW_LINKS),"늦은 AI 결과의 현재 승인 변경/만료/중지");
            VocWorkflow.active(flow,VocWorkflow.load(flow));
            return result;
        };
        return requested?(RequestedInvestigation.Model)checked::call:checked;
    }
    static VocIntake.Transport selected(Map<String,String> options) throws Exception {
        if(!options.containsKey("--review-ai-policy")) return InquiryServer.NO_MODEL;
        VocIntake.require(options.containsKey("--reviewer"),"AI 재개에는 호스트 고정 검토자 필요");
        return connect(Path.of(options.get("--review-ai-policy")),VocIntake::callHermes);
    }
}
