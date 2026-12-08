import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Exercises the actual loopback HTTP routes and the server-owned intake timer. */
public final class TimesaleHttpTest {
    private static final HttpClient CLIENT=HttpClient.newHttpClient();
    static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    static HttpResponse<String> call(TimesaleDemoApp app,String route,JsonObject payload,boolean authorized) throws Exception {
        var b=HttpRequest.newBuilder(URI.create(app.origin()+route)).timeout(Duration.ofSeconds(10));
        if(payload==null)b.GET();else {
            b.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(payload.toString()));
            if(authorized)b.header("Origin",app.origin()).header("X-VOC-Token",app.token);
        }
        return CLIENT.send(b.build(),HttpResponse.BodyHandlers.ofString());
    }
    static JsonObject state(TimesaleDemoApp app)throws Exception {var r=call(app,"/api/timesale",null,false);check(r.statusCode()==200,"GET state");return JsonParser.parseString(r.body()).getAsJsonObject();}
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();Path ui=WorkflowTest.ROOT.resolve("tools/voc-intake/ui");
        try(var workflow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());
            var service=new TimesaleDemoService(root,workflow,"","");var app=new TimesaleDemoApp(service,ui)) {
            check(call(app,"/timesale",null,false).body().contains("타임세일 이슈 관제"),"real page served");
            check(call(app,"/timesale.js",null,false).statusCode()==200,"script served");
            check(call(app,"/api/timesale/start",new JsonObject(),false).statusCode()==403,"unauthorized mutation denied");
            var approve=new JsonObject();approve.addProperty("expected_version",0);
            check(call(app,"/api/timesale/approve",approve,true).statusCode()==409,"approval before emergency denied");
            var start=new JsonObject();start.addProperty("interval_ms",100);
            check(call(app,"/api/timesale/start",start,true).statusCode()==200,"intake starts");
            check(call(app,"/api/timesale/start",start,true).statusCode()==200,"duplicate start not a second generator");
            long deadline=System.nanoTime()+Duration.ofSeconds(15).toNanos();JsonObject received;
            do{received=state(app);if(!received.getAsJsonObject("scenario").get("running").getAsBoolean())break;Thread.sleep(50);}while(System.nanoTime()<deadline);
            check(received.getAsJsonArray("inquiries").size()==23,"twenty-three independent original inquiries");
            check(received.getAsJsonObject("issue").get("count").getAsInt()==20,"twenty related, three noise excluded");
            check(received.getAsJsonObject("issue").getAsJsonObject("notification").get("sent").getAsBoolean(),"actual urgent alert");
            check(state(app).getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==40000,"unapproved checkout unchanged");
            check(call(app,"/api/timesale/approve",approve,true).statusCode()==200,"authorized rule approved");
            check(call(app,"/api/timesale/approve",approve,true).statusCode()==409,"stale approval rejected");
            TimesaleAutomationTest.completed(service,20);
            check(state(app).getAsJsonArray("quotes").get(0).getAsJsonObject().get("checkout_price").getAsInt()==28000,"independent expected amount");
            var raw=VocInboxRunner.read(root.resolve("timesale-checkout.json"));check(raw.get("version").getAsInt()==1,"source independently persisted");
            check(call(app,"/api/timesale/followup",new JsonObject(),true).statusCode()==200,"followup through actual API");
            TimesaleAutomationTest.completed(service,21);var last=state(app).getAsJsonArray("inquiries");check(last.get(last.size()-1).getAsJsonObject().get("status").getAsString().equals("RESOLVED"),"followup automatically verified and drafted");
            System.out.println("PASS HTTP full journey: timer, diverse intake, 20/23 grouping, alert, approval, isolated execution, verified price, followup");
        }
        System.out.println("PASS HTTP request protection and stale decisions");
    }
}
