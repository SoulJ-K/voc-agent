import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CountDownLatch;

/** Isolated read-only live catalog preview. Copies must be prepared by the host; no live AI or CRM writes. */
public final class SalesforceCatalogPreview {
    public static void main(String[] args) throws Exception {
        Path root=VocInboxRunner.scratchPath(Path.of(args[0]));Path output=Path.of(args[1]);
        Path tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        VocIntake.require(!Boolean.getBoolean("voc.portal.salesforce"),"미리보기는 Salesforce 쓰기를 연결하지 않습니다");
        var fixed=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{throw new IllegalStateException("읽기 전용 미리보기는 AI를 호출하지 않습니다");});
        var pins=new LinkedHashMap<String,String>();var credentials=new JsonObject();
        for(var member:CaseStaffAccess.load(root).values()) {
            String pin=UUID.randomUUID().toString();pins.put(member.account(),pin);credentials.addProperty(member.account(),pin);
        }
        Path credentialFile=output.resolveSibling("preview-credentials.json");
        Files.writeString(credentialFile,credentials.toString(),StandardOpenOption.CREATE_NEW);
        Files.setPosixFilePermissions(credentialFile,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        System.setProperty("voc.console.salesforce-catalog","true");System.setProperty("voc.console.staff-collaboration","true");
        try(var staff=new StaffLogin(new StaffLogin.Credentials(pins),tool.resolve("ui"),
            account->InquiryPortal.forResolution(root,account,tool,fixed),0,true);
            var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed,CustomerIntakeTest.synthetic())) {
            var urls=ResolutionWorkflow.json("operations",staff.origin(),"customer",customer.origin());
            Files.writeString(output,urls.toString());System.out.println(urls);
            new CountDownLatch(1).await();
        }
    }
}
