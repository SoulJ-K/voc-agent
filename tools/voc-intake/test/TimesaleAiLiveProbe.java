import com.google.gson.*;
import java.nio.file.*;
import java.time.*;

/** Host-run read-only actual model probe. Never invoked by default regression scripts. */
public final class TimesaleAiLiveProbe {
    public static void main(String[] args)throws Exception {
        Path run=WorkflowTest.scratch();var initial=TimesaleDemoService.initial(Instant.now());var campaign=initial.getAsJsonObject("campaign");
        var reports=new JsonArray();int index=0;
        for(String body:TimesaleCorpus.reports().subList(0,3)) {
            var row=ResolutionWorkflow.json("id","probe-"+(++index),"body",body,"product_id",body.contains("니트")?"TS-KNIT":body.contains("바지")||body.contains("데님")?"TS-DENIM":index%2==0?"TS-KNIT":"TS-DENIM","campaign_id","TS-WINTER","received_at",Instant.now().toString());reports.add(row);
        }
        try(var connection=new CustomerIntakeConnection(run.resolve("actual-ai"),TimesaleAi.PROMPT,90)) {
            var ai=new TimesaleAi(connection);
            var grouped=ai.classify(reports,campaign,new JsonArray());WorkLifecycle.persist(run.resolve("classification.json"),grouped);
            var quotes=new JsonArray();for(var p:campaign.getAsJsonArray("products"))quotes.add(TimesaleRules.quote(campaign,initial.getAsJsonObject("pricing"),p.getAsJsonObject().get("id").getAsString(),Instant.now()));
            var analysis=ai.analyze(reports,campaign,initial.getAsJsonObject("pricing"),quotes);WorkLifecycle.persist(run.resolve("analysis.json"),analysis);
            System.out.println(ResolutionWorkflow.json("evidence",run.toString(),"groups",String.valueOf(grouped.getAsJsonArray("groups").size()),"assignments",String.valueOf(grouped.getAsJsonArray("assignments").size()),"model",ResolutionAgent.MODEL));
            System.out.println("PASS actual AI probe: grouping and cited cause/proposal returned and validated");
        }
    }
}
