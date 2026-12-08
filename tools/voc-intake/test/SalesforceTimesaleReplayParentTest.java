import com.google.gson.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;

/** Approval issuance only: no CRM, authentication, model or notification client is constructed. */
public final class SalesforceTimesaleReplayParentTest {
    private SalesforceTimesaleReplayParentTest(){ }
    @FunctionalInterface interface Work {void run()throws Exception;}
    private static void denied(Work work,String why)throws Exception {try{work.run();throw new AssertionError(why);}catch(IllegalArgumentException expected){ /* Scope is held. */ }}
    private static void check(boolean ok,String why){WorkflowTest.require(ok,why);}
    private record Fixture(Path root,Path policy){ }
    private static Fixture fixture()throws Exception {
        Path root=WorkflowTest.scratch(),policy=root.resolve("replay-approval.json");var p=SalesforceTimesaleTransport.json("schema_version",1,"approval_id",UUID.randomUUID().toString(),"org_id","00D000000000001","owner_id","005000000000001AAA","status","New","origin","Web","valid_from",Instant.now().minusSeconds(10).toString(),"expires_at",Instant.now().plusSeconds(47*3600).toString(),"approved_synthetic",true,"notifications_checked",true,"allow_case_create",true,"allow_case_read",true,"allow_public_comment",true,"allow_result_comment",true,"max_runs",20,"max_cases",100,"campaign_id","TS-WINTER","corpus_sha256",SalesforceTimesaleTransport.corpusDigest(TimesaleCorpus.reports()));p.add("product_values",SalesforceTimesaleTransport.json("TS-KNIT","TS-KNIT","TS-DENIM","TS-DENIM"));Files.writeString(policy,p.toString());Files.setPosixFilePermissions(policy,PosixFilePermissions.fromString("rw-------"));return new Fixture(root,policy);
    }
    private static void scopes()throws Exception {
        var f=fixture();var parent=new SalesforceTimesaleReplayParent(f.root,f.policy);var tags=new HashSet<String>();var runs=new HashSet<String>();
        for(int i=0;i<20;i++){Path round=f.root.resolve("round-"+i),child=parent.bind(round);check(child.equals(round.resolve("salesforce-timesale-round-approval.json")),"stable child path");var p=SalesforceConnection.read(child);check(WorkLedger.integer(p,"max_cases")==100&&!p.has("max_runs")&&p.get("campaign_id").getAsString().equals("TS-WINTER"),"each child is exactly one original 100-Case scope");check(tags.add(p.get("trial_tag").getAsString())&&runs.add(p.get("run_id").getAsString()),"every round has a fresh run UUID and source tag");check(Files.getPosixFilePermissions(child).equals(PosixFilePermissions.fromString("rw-------")),"child permissions are owner-only");check(parent.bind(round).equals(child)&&SalesforceConnection.read(child).equals(p),"same round cannot obtain a second child");}
        denied(()->parent.bind(f.root.resolve("round-21")),"run 21 is never approved");denied(()->new SalesforceTimesaleReplayParent(f.root,f.policy),"an approval cannot authorize a second host process");denied(()->parent.bind(WorkflowTest.scratch()),"outside-host round cannot be approved");check(tags.size()==20&&runs.size()==20,"20 independent fictional scopes, with no live client or Case creation");
    }
    private static void boundaries()throws Exception {
        var f=fixture();var parent=new SalesforceTimesaleReplayParent(f.root,f.policy);Path child=parent.bind(f.root.resolve("round"));Files.writeString(child,"{}");denied(()->parent.bind(f.root.resolve("round")),"modified child cannot be silently overwritten");
        var revoked=fixture();var held=new SalesforceTimesaleReplayParent(revoked.root,revoked.policy);Path round=revoked.root.resolve("round"),stop=revoked.policy.resolveSibling(revoked.policy.getFileName()+".stop");Files.writeString(stop,"stop");denied(held::check,"parent revocation applies to all existing children");denied(()->held.bind(round),"revoked parent issues no new child");
        var modified=fixture();var changed=new SalesforceTimesaleReplayParent(modified.root,modified.policy);Files.writeString(modified.policy,Files.readString(modified.policy)+"\n");denied(changed::check,"even a byte-level parent change is held");
        var expired=fixture();var p=SalesforceConnection.read(expired.policy);p.addProperty("valid_from",Instant.now().minusSeconds(100).toString());p.addProperty("expires_at",Instant.now().minusSeconds(1).toString());Files.writeString(expired.policy,p.toString());denied(()->new SalesforceTimesaleReplayParent(expired.root,expired.policy),"expired approval cannot consume a host");check(!Files.exists(expired.policy.resolveSibling(expired.policy.getFileName()+".used")),"expiry is checked before single-use allocation");
        var excessive=fixture();p=SalesforceConnection.read(excessive.policy);p.addProperty("max_runs",21);Files.writeString(excessive.policy,p.toString());denied(()->new SalesforceTimesaleReplayParent(excessive.root,excessive.policy),"a wider unapproved run cap is denied");
        var tooLong=fixture();p=SalesforceConnection.read(tooLong.policy);p.addProperty("expires_at",Instant.parse(p.get("valid_from").getAsString()).plusSeconds(49*3600).toString());Files.writeString(tooLong.policy,p.toString());denied(()->new SalesforceTimesaleReplayParent(tooLong.root,tooLong.policy),"a period wider than 48 hours is denied");
    }
    private static void inheritedGuard()throws Exception {
        var f=fixture();var parent=new SalesforceTimesaleReplayParent(f.root,f.policy);Path round=f.root.resolve("round"),child=parent.bind(round);int[] calls={0};
        var fake=new SalesforceTimesaleTransport.Transport(){public JsonObject organization(VisibilityFollowup.Step guard)throws Exception{calls[0]++;guard.run();return new JsonObject();}public JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception{calls[0]++;guard.run();return new JsonArray();}public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception{calls[0]++;guard.run();}public void createComment(JsonObject body,VisibilityFollowup.Step guard)throws Exception{calls[0]++;guard.run();}};
        try(var transport=new SalesforceTimesaleTransport(round,child,fake,parent::check)){check(transport.view().get("delivered").getAsInt()==0&&calls[0]==0,"preparing the child does not authenticate, query or create Cases");Files.writeString(f.policy.resolveSibling(f.policy.getFileName()+".stop"),"stop");denied(transport::view,"parent revocation reaches existing child reads");denied(()->transport.seedBatch(0,10,TimesaleCorpus.reports()),"parent revocation reaches existing child creation");check(calls[0]==0,"revoked parent is checked before every external operation");}
    }
    public static void main(String[] args)throws Exception {scopes();boundaries();inheritedGuard();System.out.println("PASS 20 child approvals, unique rounds, same-round dedupe, 21st/second-host/outside-root rejection, private permissions, revoke/change/expiry, inherited transport guard; live calls 0");}
}
