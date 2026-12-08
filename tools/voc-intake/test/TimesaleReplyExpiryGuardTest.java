import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** A human rule may expire during CRM reads or immediately before the network send. */
public final class TimesaleReplyExpiryGuardTest {
    private TimesaleReplyExpiryGuardTest(){ }
    private static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
    private static final class Wire extends TimesaleEditedProposalFlowTest.Wire {
        int sendEntries,posts;long delayAtSend;
        private void append(JsonObject payload){var row=payload.deepCopy();row.remove("attributes");row.addProperty("Id",String.format(Locale.ROOT,"00a%012dAAA",comments.size()+1));comments.add(row);}
        @Override public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception {sendEntries++;if(delayAtSend>0)Thread.sleep(delayAtSend);guard.run();posts++;append(payload);}
        @Override public void createComments(JsonArray payload,VisibilityFollowup.Step guard)throws Exception {sendEntries++;if(delayAtSend>0)Thread.sleep(delayAtSend);guard.run();posts++;for(var raw:payload)append(raw.getAsJsonObject());}
    }
    private static JsonObject proof(Instant end){var result=SalesforceTimesaleTransport.json("status","RESOLVED","campaign_id","TS-WINTER","product_id","TS-KNIT","rule_version",1,"checkout_price",30000,"verified_at",Instant.now().toString());result.addProperty("rule_ends_at",end.toString());return result;}
    private static JsonArray request(String caseId,String requestId,JsonObject proof){var request=SalesforceTimesaleTransport.json("case_id",caseId,"request_id",requestId,"body","최종 확인한 금액은30,000원입니다.");request.add("resolution",proof);var all=new JsonArray();all.add(request);return all;}
    private static void expiryAtSend(boolean batch)throws Exception {
        Path root=WorkflowTest.scratch();var wire=new Wire();
        try(var transport=TimesaleEditedProposalFlowTest.transport(root,wire)){
            String caseId=transport.seedOne(0,TimesaleCorpus.reports().get(0),"TS-KNIT").get("Id").getAsString(),requestId=UUID.randomUUID().toString();var proof=proof(Instant.now().plusSeconds(2));wire.delayAtSend=2200;
            try{if(batch)transport.publicReceipts(request(caseId,requestId,proof));else transport.publicReceipt(caseId,requestId,"최종 확인한 금액은30,000원입니다.",proof);}catch(IllegalArgumentException expected){ /* A held reply cannot be declared posted. */ }
            check(wire.sendEntries==1&&wire.posts==0&&wire.comments.isEmpty(),"expiry immediately before "+(batch?"collection":"individual")+" send must prevent every new POST");
        }
    }
    private static void existingReceiptAfterExpiry(boolean batch)throws Exception {
        Path root=WorkflowTest.scratch();var wire=new Wire();
        try(var transport=TimesaleEditedProposalFlowTest.transport(root,wire)){
            String caseId=transport.seedOne(0,TimesaleCorpus.reports().get(0),"TS-KNIT").get("Id").getAsString(),requestId=UUID.randomUUID().toString();Instant end=Instant.now().plusSeconds(2);var proof=proof(end);
            if(batch)check(transport.publicReceipts(request(caseId,requestId,proof)).size()==1,"initial collection receipt");else check(transport.publicReceipt(caseId,requestId,"최종 확인한 금액은30,000원입니다.",proof).get("registered").getAsBoolean(),"initial individual receipt");
            int posts=wire.posts;long wait=Duration.between(Instant.now(),end.plusMillis(30)).toMillis();if(wait>0)Thread.sleep(wait);
            if(batch)check(transport.publicReceipts(request(caseId,requestId,proof)).size()==1,"expired rule may still reconcile its existing collection receipt");else check(transport.publicReceipt(caseId,requestId,"최종 확인한 금액은30,000원입니다.",proof).get("registered").getAsBoolean(),"expired rule may still reconcile its existing individual receipt");
            check(wire.posts==posts&&wire.comments.size()==2,"a historical receipt read must not make another post");
        }
    }
    public static void main(String[] args)throws Exception {
        expiryAtSend(false);expiryAtSend(true);existingReceiptAfterExpiry(false);existingReceiptAfterExpiry(true);
        System.out.println("PASS individual and collection POST expiry guards at transport send; old exact receipts remain readable with no resend");
    }
}
