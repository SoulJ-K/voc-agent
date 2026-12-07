import com.google.gson.*;
import java.time.*;
import java.util.concurrent.atomic.*;

public final class LocalApiRunnerTest {
    private LocalApiRunnerTest() {}
    public static void main(String[] args) throws Exception {
        var calls=new AtomicInteger();
        var model=new ResolutionAgent.Adapter(ResolutionAgent.API,input->{calls.incrementAndGet();return new JsonObject();});
        LocalApiRunner.until(Instant.now().plusSeconds(10),model).model().decide(new JsonObject());
        boolean blocked=false;
        try{LocalApiRunner.until(Instant.now().minusSeconds(1),model).model().decide(new JsonObject());}catch(IllegalArgumentException expected){blocked=true;}
        if(!blocked||calls.get()!=1)throw new AssertionError("expiry must block before the provider");
        System.out.println("PASS portable API expiry; actual API/Salesforce calls=0");
    }
}
