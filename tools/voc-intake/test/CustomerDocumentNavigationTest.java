import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Presentation-file navigation may open a customer document, never its APIs or staff screens. */
public final class CustomerDocumentNavigationTest {
    private CustomerDocumentNavigationTest() {}
    private static void check(boolean value,String message) {WorkflowTest.require(value,message);}
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var calls=new AtomicInteger();
        var model=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{calls.incrementAndGet();throw new AssertionError("Navigation must not call AI");});
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,model,null,selected->{throw new AssertionError("Navigation must not read Salesforce");},null);
            var staff=InquiryPortal.forResolution(root,"order",tool,model,null,selected->{throw new AssertionError("Navigation must not read Salesforce");},null)) {
            var before=InquiryCatalogTest.hashes(root);
            var home=InquiryPortalTest.metadata(customer.origin(),"GET","/","cross-site","navigate","document",null,null,null);
            check(home.statusCode()==200 && home.body().contains("OVREET"),"A presentation-file link must open the customer HTML");
            check(home.headers().firstValue("Content-Security-Policy").orElse("").contains("frame-ancestors 'none'"),"The page remains protected from embedding");
            check(InquiryPortalTest.metadata(staff.origin(),"GET","/","cross-site","navigate","document",null,null,null).statusCode()==403,"No cross-site staff screen exception");
            for(String path:List.of("/api/view","/?case_identity=another-case"))
                check(InquiryPortalTest.metadata(customer.origin(),"GET",path,"cross-site","navigate","document",null,null,null).statusCode()==403,"No cross-site API or query exception: "+path);
            for(String mode:List.of("cors","no-cors","same-origin"))
                check(InquiryPortalTest.metadata(customer.origin(),"GET","/","cross-site",mode,"document",null,null,null).statusCode()==403,"No background request exception: "+mode);
            for(String dest:List.of("empty","iframe","script"))
                check(InquiryPortalTest.metadata(customer.origin(),"GET","/","cross-site","navigate",dest,null,null,null).statusCode()==403,"Only a top-level document may open: "+dest);
            for(String origin:List.of(customer.origin(),"http://attacker.invalid"))
                check(InquiryPortalTest.metadata(customer.origin(),"GET","/","cross-site","navigate","document",origin,null,null).statusCode()==403,"Origin-bearing requests are not document-navigation exceptions");
            check(InquiryPortalTest.metadata(customer.origin(),"POST","/api/resolution-submit","cross-site","navigate","document",customer.origin(),customer.token,null).statusCode()==403,"Even correct tokens cannot turn a cross-site document navigation into a write");
            URI uri=URI.create(customer.origin());
            try(var socket=new Socket("127.0.0.1",uri.getPort())) {
                socket.setSoTimeout(5000);
                String request="GET / HTTP/1.1\r\nHost: attacker.invalid:"+uri.getPort()+"\r\nSec-Fetch-Site: cross-site\r\nSec-Fetch-Mode: navigate\r\nSec-Fetch-Dest: document\r\nConnection: close\r\n\r\n";
                socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().flush();
                check(new String(socket.getInputStream().readAllBytes(),StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"),"The customer exception still validates Host");
            }
            check(before.equals(InquiryCatalogTest.hashes(root)) && calls.get()==0,"Opening and rejecting navigation must preserve all business records without AI or Salesforce");
        }
        System.out.println("PASS customer presentation navigation: HTML only; staff/API/query/Origin/Host/embedding/write guards and business records preserved");
    }
}
