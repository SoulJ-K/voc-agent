import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** An I/O worker that ignores interruption must not release its source before termination is verified. */
public final class SalesforceSourceFreezeTest {
    private SalesforceSourceFreezeTest() { }
    private static final class SlowSource implements SalesforceTimesalePipeline.Source {
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),finished=new CountDownLatch(1);volatile boolean closed;int interruptions;
        @Override public JsonArray seedBatch(int from,int count,List<String> reports){
            entered.countDown();boolean interrupted=false;
            while(true){try{release.await();break;}catch(InterruptedException held){interrupted=true;interruptions++;}}
            finished.countDown();if(interrupted)Thread.currentThread().interrupt();return new JsonArray();
        }
        @Override public JsonArray query(String soql){return new JsonArray();}
        @Override public JsonObject view(){var result=ResolutionWorkflow.json("trial_tag","FASHION-TRIAL-FREEZE0001");result.addProperty("delivered",0);return result;}
        @Override public JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution){throw new AssertionError("no reply in freeze test");}
        @Override public void close(){closed=true;}
    }
    public static void main(String[] args)throws Exception {
        Path root=ResolutionPortalTest.fixture();var remote=new SlowSource();
        try(var flow=new ResolutionWorkflow(root,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(root,flow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false)) {
            var pipeline=new SalesforceTimesalePipeline(root,flow,service,remote,SalesforceTimesalePipeline.products(),5,5);
            try{
                pipeline.start(300);WorkflowTest.require(remote.entered.await(5,TimeUnit.SECONDS),"source worker is actually in flight");boolean held=false;
                try{pipeline.close(100);}catch(IllegalArgumentException expected){held=expected.getMessage().contains("종료를 확인하지 못해");}
                WorkflowTest.require(held&&!remote.closed&&remote.interruptions==0,"an unconfirmed worker termination keeps its source lease and blocks reset");
            }finally{remote.release.countDown();WorkflowTest.require(remote.finished.await(5,TimeUnit.SECONDS),"synthetic worker finishes after explicit release");pipeline.close();}
            WorkflowTest.require(remote.closed,"source is released only after its worker stops");
        }
        Path gracefulRoot=ResolutionPortalTest.fixture();var finishing=new SlowSource();
        try(var flow=new ResolutionWorkflow(gracefulRoot,ResolutionPortalTest.fixed());var service=new TimesaleDemoService(gracefulRoot,flow,"","",Clock.systemUTC(),new TimesaleAi(TimesaleAiFlowTest::response),TimesaleCorpus.reports(),false)) {
            var pipeline=new SalesforceTimesalePipeline(gracefulRoot,flow,service,finishing,SalesforceTimesalePipeline.products(),5,5);
            try{
                pipeline.start(300);WorkflowTest.require(finishing.entered.await(5,TimeUnit.SECONDS),"graceful source request is in flight");
                var release=new Thread(()->{try{Thread.sleep(50);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{finishing.release.countDown();}});release.start();pipeline.close(5000);release.join();
                WorkflowTest.require(finishing.closed&&finishing.interruptions==0&&finishing.finished.getCount()==0,"normal refresh lets the current external call finish without interrupting it");
            }finally{finishing.release.countDown();pipeline.close();}
        }
        System.out.println("PASS graceful in-flight completion without interruption; blocked source termination holds its lease and reset until verified safe");
    }
}
