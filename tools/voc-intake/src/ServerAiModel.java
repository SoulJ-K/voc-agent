import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermission;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Server-only Responses transport. No CLI, tools, redirects, retries or browser credentials. */
final class ServerAiModel implements AutoCloseable {
    private static final URI ENDPOINT=URI.create("https://api.openai.com/v1/responses");
    private final URI endpoint;
    private final String model;
    private final Supplier<String> secret;
    private final Path root;
    private final int maxOutput;
    private final Duration timeout;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Semaphore gate=new Semaphore(1,true);
    private ServerAiModel(URI endpoint,String model,Supplier<String> secret,Path root,int maxOutput,Duration timeout) {
        VocIntake.require(model.matches("[A-Za-z0-9._-]{1,100}")&&!model.startsWith("__"),"서버용 모델을 명시적으로 선택해야 합니다");
        VocIntake.require(maxOutput>=128 && maxOutput<=4096 && timeout.toMillis()>0 && timeout.toSeconds()<=60,"유한 AI 응답 한도 필요");
        this.endpoint=endpoint;this.model=model;this.secret=secret;this.root=root;this.maxOutput=maxOutput;this.timeout=timeout;
    }
    static ServerAiModel production(String model,Path secretFile,Path root,int maxOutput) throws Exception {
        VocInboxRunner.noLinks(secretFile);VocIntake.require(Files.isRegularFile(secretFile)&&Files.size(secretFile)<4096,"서버 전용 비밀값 파일 필요");
        var permissions=Files.getPosixFilePermissions(secretFile);
        VocIntake.require(permissions.stream().noneMatch(p->p.name().startsWith("GROUP_")||p.name().startsWith("OTHERS_")),"비밀값 파일은 소유자만 읽을 수 있어야 합니다");
        String initial=Files.readString(secretFile,StandardCharsets.UTF_8).strip();VocIntake.require(initial.length()>=16&&initial.chars().noneMatch(Character::isWhitespace),"유효한 서버 AI 비밀값 필요");
        return new ServerAiModel(ENDPOINT,model,()->{
            try{return Files.readString(secretFile,StandardCharsets.UTF_8).strip();}catch(IOException failure){throw new IllegalStateException("AI 비밀값을 읽지 못했습니다");}
        },root,maxOutput,Duration.ofSeconds(25));
    }
    /** Test-only seam restricted to loopback; production cannot select a different endpoint. */
    static ServerAiModel forTest(URI endpoint,String model,Supplier<String> secret,Path root,int maxOutput,Duration timeout) {
        VocIntake.require(endpoint.getScheme().equals("http") && endpoint.getHost().equals("127.0.0.1") && endpoint.getRawQuery()==null,"시험용 로컬 응답 서버만 허용");
        return new ServerAiModel(endpoint,model,secret,root,maxOutput,timeout);
    }
    ResolutionAgent.Adapter adapter(String instructions) {
        VocIntake.require(instructions.contains("JSON"),"JSON 응답 지침 필요");
        return new ResolutionAgent.Adapter(ResolutionAgent.API,input->decide(instructions,input));
    }
    @Override public void close(){client.close();}
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody(){return body;}
        @Override public void onSubscribe(Flow.Subscription value){subscription=value;value.request(1);}
        @Override public void onNext(List<ByteBuffer> buffers){
            for(ByteBuffer buffer:buffers){
                if(buffer.remaining()>262144-bytes.size()){subscription.cancel();body.completeExceptionally(new IOException("AI 응답 크기 한도"));return;}
                byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        @Override public void onError(Throwable error){body.completeExceptionally(error);}
        @Override public void onComplete(){body.complete(bytes.toByteArray());}
    }
    private JsonObject decide(String instructions,JsonObject input) throws Exception {
        VocIntake.require(input.toString().length()<=40000,"AI 입력 길이 한도");
        if(!gate.tryAcquire(100,TimeUnit.MILLISECONDS))throw new IOException("AI 처리 중입니다. 기존 입력을 보존하고 잠시 후 확인해 주세요");
        Path run=null;var receipt=ResolutionWorkflow.json("provider","openai","model",model,"transport",ResolutionAgent.API,
            "at",Instant.now().toString(),"input_fingerprint",VocInboxRunner.digest(input));receipt.addProperty("network_started",false);receipt.addProperty("success",false);
        long started=System.nanoTime();
        try {
            Path calls=root.resolve("api-calls");VocInboxRunner.noLinks(calls);Files.createDirectories(calls);run=Files.createTempDirectory(calls,"call-");
            String key=secret.get();VocIntake.require(key!=null&&key.length()>=16&&key.chars().noneMatch(Character::isWhitespace),"유효한 서버 AI 비밀값 필요");
            var request=ResolutionWorkflow.json("model",model,"instructions",instructions,"input",input.toString());
            request.addProperty("store",false);request.addProperty("max_output_tokens",maxOutput);
            var format=ResolutionWorkflow.json("type","json_object");var text=new JsonObject();text.add("format",format);request.add("text",text);
            var http=HttpRequest.newBuilder(endpoint).timeout(timeout).header("Authorization","Bearer "+key).header("Content-Type","application/json")
                .header("X-Client-Request-Id",UUID.randomUUID().toString()).POST(HttpRequest.BodyPublishers.ofString(request.toString(),StandardCharsets.UTF_8)).build();
            receipt.addProperty("network_started",true);
            var pending=client.sendAsync(http,info->new LimitedBody());HttpResponse<byte[]> response;
            try{response=pending.get(timeout.toMillis(),TimeUnit.MILLISECONDS);}finally{if(!pending.isDone())pending.cancel(true);}
            receipt.addProperty("http_status",response.statusCode());
            response.headers().firstValue("x-request-id").filter(id->id.matches("[A-Za-z0-9_-]{1,200}")).ifPresent(id->receipt.addProperty("request_id",id));
            byte[] bytes=response.body();
            VocIntake.require(response.statusCode()==200 && bytes.length<=262144,"AI 응답 상태 또는 크기 확인 실패");
            var object=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
            VocIntake.require(VocIntake.string(object,"status").equals("completed"),"AI 응답이 완료되지 않았습니다");
            String answer=null;
            for(JsonElement element:VocIntake.array(object,"output")) {
                var item=VocIntake.object(element);String type=VocIntake.string(item,"type");
                if(type.equals("reasoning"))continue;
                VocIntake.require(type.equals("message"),"허용하지 않은 AI 도구 응답");
                for(JsonElement part:VocIntake.array(item,"content")) {
                    var content=VocIntake.object(part);VocIntake.require(VocIntake.string(content,"type").equals("output_text")&&answer==null,"단일 JSON 답변 필요");
                    answer=VocIntake.string(content,"text");
                }
            }
            VocIntake.require(answer!=null && answer.length()<=65536,"AI JSON 답변 누락 또는 길이 초과");
            JsonObject result=VocIntake.parseObject(answer);
            if(object.has("usage")) {
                var usage=object.getAsJsonObject("usage");for(String name:List.of("input_tokens","output_tokens"))if(usage.has(name))receipt.addProperty(name,usage.get(name).getAsLong());
            }
            receipt.addProperty("success",true);return result;
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IOException("AI 처리가 중단되었습니다. 자동 재전송하지 않습니다");}
        catch(Exception failure){throw new IOException("AI 응답을 확인하지 못했습니다. 입력과 호출 기록을 보존했습니다. 자동 재전송하지 않습니다");}
        finally {
            receipt.addProperty("duration_ms",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started));
            try{if(run!=null)WorkLifecycle.persist(run.resolve("receipt.json"),receipt);}finally{gate.release();}
        }
    }
}
