import com.google.gson.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.concurrent.*;

/** Browser QA only: fictional responses from loopback HTTP, never a real AI or CRM. */
public final class PublicRuntimeBrowserFixture {
    private PublicRuntimeBrowserFixture() {}
    public static void main(String[] args) throws Exception {
        VocIntake.require(args.length==1,"fresh scratch root required");Path root=Path.of(args[0]);
        var api=HttpServer.create(new InetSocketAddress("127.0.0.1",0),4);
        api.createContext("/v1/responses",x->{try{
            var request=VocIntake.parseObject(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            var input=VocIntake.parseObject(VocIntake.string(request,"input"));String prompt=VocIntake.string(request,"instructions");
            var result=(prompt.equals(CustomerIntake.PROMPT)?CustomerIntakeTest.synthetic():ResolutionPortalTest.fixed()).model().decide(input);
            var content=new JsonArray();content.add(ResolutionWorkflow.json("type","output_text","text",result.toString()));
            var message=ResolutionWorkflow.json("type","message");message.add("content",content);var output=new JsonArray();output.add(message);
            var response=ResolutionWorkflow.json("status","completed");response.add("output",output);byte[] bytes=response.toString().getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(200,bytes.length);x.getResponseBody().write(bytes);
        }catch(Exception failure){x.sendResponseHeaders(500,-1);}finally{x.close();}});api.start();
        Path tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        try(var model=ServerAiModel.forTest(URI.create("http://127.0.0.1:"+api.getAddress().getPort()+"/v1/responses"),"fixture-model",()->"fixture-private-key",root,1200,Duration.ofSeconds(4));
            var server=new PublicVocServer(PublicVocServerTest.settings(4,40),root,tool,WorkflowTest.ROOT.resolve("public/voc"),PublicRuntime.seed(tool.resolve("public-seed/seed.json")),(prompt,tenant)->model.adapter(prompt))){
            System.out.println(server.origin());System.out.flush();new CountDownLatch(1).await();
        }finally{api.stop(0);}
    }
}
