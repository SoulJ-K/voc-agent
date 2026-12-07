import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.atomic.*;

public final class ServerAiModelTest {
    private ServerAiModelTest() {}
    public static void main(String[] args) throws Exception {
        Path root=WorkflowTest.scratch();var count=new AtomicInteger();var mode=new AtomicInteger();var redirects=new AtomicInteger();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),8);
        server.createContext("/redirect-target",x->{redirects.incrementAndGet();x.sendResponseHeaders(200,-1);x.close();});
        server.createContext("/v1/responses",x->{
            count.incrementAndGet();var body=VocIntake.parseObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            WorkflowTest.require(x.getRequestHeaders().getFirst("Authorization").equals("Bearer fixture-private-key"),"server-only authentication");
            WorkflowTest.require(body.get("model").getAsString().equals("fixture-model")&&!body.get("store").getAsBoolean()&&body.get("max_output_tokens").getAsInt()==1200,"explicit model, finite output, no remote storage");
            String text=switch(mode.get()){
                case 1 -> "{\"error\":\"fixture-private-key should never be echoed\"}";
                case 2 -> "{\"status\":\"incomplete\",\"output\":[]}";
                case 3 -> "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"refusal\",\"refusal\":\"no\"}]}]}";
                case 5 -> "x".repeat(262145);
                case 6 -> "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"{}\"},{\"type\":\"output_text\",\"text\":\"{}\"}]}]}";
                default -> "{\"id\":\"fixture-response\",\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"{\\\"kind\\\":\\\"READY\\\"}\"}]}],\"usage\":{\"input_tokens\":10,\"output_tokens\":5}}";
            };
            if(mode.get()==7)try{Thread.sleep(180);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            byte[] bytes=text.getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type","application/json");x.getResponseHeaders().set("x-request-id","fixture-request");if(mode.get()==4)x.getResponseHeaders().set("Location","/redirect-target");x.sendResponseHeaders(mode.get()==1?429:mode.get()==4?302:200,bytes.length);try{if(mode.get()==8){x.getResponseBody().write(bytes,0,1);x.getResponseBody().flush();try{Thread.sleep(600);}catch(InterruptedException e){Thread.currentThread().interrupt();}x.getResponseBody().write(bytes,1,bytes.length-1);}else x.getResponseBody().write(bytes);}finally{x.close();}
        });server.start();
        try {
            URI endpoint=URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/v1/responses");
            var model=ServerAiModel.forTest(endpoint,"fixture-model",()->"fixture-private-key",root,1200,Duration.ofSeconds(2));
            var adapter=model.adapter("Return JSON only.");
            WorkflowTest.require(adapter.mode().equals(ResolutionAgent.API)&&adapter.model().decide(new JsonObject()).get("kind").getAsString().equals("READY"),"typed API adapter result");
            for(int value:new int[]{1,2,3,4,5,6}) {
                mode.set(value);int before=count.get();boolean failed=false;
                try{adapter.model().decide(new JsonObject());}catch(Exception expected){failed=!expected.toString().contains("fixture-private-key");}
                WorkflowTest.require(failed&&count.get()==before+1,"error, incomplete and refusal fail closed with no retry");
            }
            WorkflowTest.require(redirects.get()==0,"API credentials never follow redirects");
            mode.set(7);boolean timedOut=false;try{ServerAiModel.forTest(endpoint,"fixture-model",()->"fixture-private-key",root,1200,Duration.ofMillis(30)).adapter("JSON").model().decide(new JsonObject());}catch(Exception expected){timedOut=true;}WorkflowTest.require(timedOut,"network timeout fails closed without retry");
            Thread.sleep(200);mode.set(8);timedOut=false;try{ServerAiModel.forTest(endpoint,"fixture-model",()->"fixture-private-key",root,1200,Duration.ofMillis(250)).adapter("JSON").model().decide(new JsonObject());}catch(Exception expected){timedOut=true;}WorkflowTest.require(timedOut,"deadline includes a stalled response body after headers");
            int before=count.get();boolean failed=false;
            try{ServerAiModel.forTest(endpoint,"fixture-model",()->"",root,1200,Duration.ofSeconds(2)).adapter("JSON").model().decide(new JsonObject());}catch(Exception expected){failed=true;}
            WorkflowTest.require(failed&&count.get()==before,"missing key prevents network request");
            try(var stream=Files.walk(root.resolve("api-calls"))){
                for(Path p:stream.filter(Files::isRegularFile).toList())WorkflowTest.require(!Files.readString(p).contains("fixture-private-key"),"secret absent from audit files");
            }
            System.out.println("PASS server API: local HTTP contract, success, 429/no retry, refusal, incomplete, redirect, response size, duplicate output, timeout, missing key, sanitized receipts");
        }finally{server.stop(0);}
    }
}
