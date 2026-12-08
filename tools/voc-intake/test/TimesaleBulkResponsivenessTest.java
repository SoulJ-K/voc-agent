import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A real HTTP reader waits during 100 slow synthetic writes; no AI or external service. */
public final class TimesaleBulkResponsivenessTest {
    private TimesaleBulkResponsivenessTest(){ }
    private static void check(boolean condition,String why){if(!condition)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception {
        Object monitor=new Object();var started=new CountDownLatch(1);var reading=new CountDownLatch(1);var writes=new AtomicInteger();
        var rows=new JsonArray();var replies=new HashMap<String,JsonArray>();
        for(int i=0;i<100;i++){String id=UUID.randomUUID().toString();var row=ResolutionWorkflow.json("case_identity",id,"status","RESOLVED","draft","검증된 상품별 초안");row.addProperty("matched",true);rows.add(row);replies.put(id,new JsonArray());}
        var host=new TimesaleBulkReplies.Host(){
            @Override public Object monitor(){return monitor;}
            @Override public JsonObject context(){var result=ResolutionWorkflow.json("issue_id","slow-bulk");result.addProperty("rule_version",1);result.add("inquiries",rows);return result;}
            @Override public JsonObject candidate(String identity){var result=ResolutionWorkflow.json("case_identity",identity,"product_id","TS-KNIT","product_name","소프트 립 니트","basis_fingerprint","fixed-"+identity,"customer_case_url","");result.addProperty("amount",28000);result.add("public_replies",replies.get(identity).deepCopy());return result;}
            @Override public JsonArray replies(String identity){return replies.get(identity).deepCopy();}
            @Override public JsonObject register(JsonObject entry)throws Exception {
                started.countDown();Thread.sleep(60);String id=entry.get("case_identity").getAsString();
                check(replies.get(id).isEmpty(),"one publication per original inquiry");replies.get(id).add(ResolutionWorkflow.json("id",entry.get("request_id").getAsString(),"body",entry.get("body").getAsString()));writes.incrementAndGet();
                var result=ResolutionWorkflow.json("case_identity",id,"id",entry.get("request_id").getAsString(),"body",entry.get("body").getAsString());result.addProperty("registered",true);return result;
            }
        };
        var root=WorkflowTest.scratch();
        try(var bulk=new TimesaleBulkReplies(root,host);var client=HttpClient.newHttpClient()){
            var server=HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(),0),0);
            server.createContext("/api/view",exchange->{try{reading.countDown();byte[] body=bulk.view().toString().getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);}finally{exchange.close();}});server.start();
            try{
                var preview=bulk.preview("안녕하세요.","최종 금액을 확인해 주세요.");bulk.publish(preview.get("batch_id").getAsString(),preview.get("preview_fingerprint").getAsString(),false);
                check(started.await(2,TimeUnit.SECONDS),"slow publication starts");
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/api/view")).timeout(Duration.ofSeconds(10)).GET().build();var pending=client.sendAsync(request,HttpResponse.BodyHandlers.ofString());
                check(reading.await(2,TimeUnit.SECONDS),"HTTP reader is waiting during the slow publication");
                HttpResponse<String> response;try{response=pending.get(1500,TimeUnit.MILLISECONDS);}catch(TimeoutException blocked){throw new AssertionError("HTTP view is starved by repeated bulk monitor acquisition",blocked);}
                var progress=JsonParser.parseString(response.body()).getAsJsonObject();int registered=progress.get("registered_count").getAsInt();
                check(response.statusCode()==200&&progress.get("state").getAsString().equals("RUNNING")&&registered>0&&registered<100,"HTTP view observes committed intermediate progress while publication continues");
                for(int i=0;i<4;i++){var next=client.sendAsync(request,HttpResponse.BodyHandlers.ofString()).get(1500,TimeUnit.MILLISECONDS);var observed=JsonParser.parseString(next.body()).getAsJsonObject();check(next.statusCode()==200&&observed.get("registered_count").getAsInt()<100,"concurrent HTTP refresh keeps observing an unfinished batch");}
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);JsonObject done;
                do{done=bulk.view().getAsJsonObject();if(done.get("state").getAsString().equals("COMPLETED"))break;Thread.sleep(20);}while(System.nanoTime()<until);
                check(done.get("state").getAsString().equals("COMPLETED")&&done.get("registered_count").getAsInt()==100&&writes.get()==100,"reader handoff preserves all 100 exact publications");
                System.out.println("PASS HTTP view received intermediate "+registered+"/100 progress during slow writes; 100 exact replies completed");
            }finally{server.stop(0);}
        }
    }
}
