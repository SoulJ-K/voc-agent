import com.google.gson.*;

public final class HistoricalFeedbackTest {
    public static void main(String[] args) {
        var row=ResolutionWorkflow.json("body","계정이 잠겼어요.","customer","guest:"+"0".repeat(32));
        row.addProperty("historical_backfill",true);row.addProperty("model_phase",2);
        var history=new JsonArray();var rejected=ResolutionWorkflow.json("type","NOT_CONFIRMED");
        rejected.addProperty("phase",1);rejected.add("data",ResolutionWorkflow.json("validation_error","문의 요청·주장과 단순 맥락을 구분해야 합니다"));
        history.add(rejected);row.add("model_history",history);
        var input=ResolutionAgent.input(row,new JsonArray(),1);
        WorkflowTest.require(input.get("previous_validation_error").getAsString().equals("문의 요청·주장과 단순 맥락을 구분해야 합니다"),"the real rejection is available to the next actual model call");
        WorkflowTest.require(input.get("original").getAsString().equals("계정이 잠겼어요.")&&!row.has("customer_scope")&&!row.has("classification"),"feedback cannot create an accepted scope, assignment or rewrite the original");
        System.out.println("PASS historical feedback: original preserved and actual validation failure supplied without fabricated classification");
    }
}
