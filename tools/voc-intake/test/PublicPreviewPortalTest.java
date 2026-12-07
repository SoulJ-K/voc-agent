import java.nio.file.*;
import java.net.*;
import java.net.http.*;
import java.lang.reflect.*;
import java.util.concurrent.atomic.*;

public final class PublicPreviewPortalTest {
    private PublicPreviewPortalTest() {}
    private static void enable(InquiryPortal portal) throws Exception {
        InquiryPortal.class.getDeclaredMethod("enablePublicPreview",Path.class).invoke(portal,WorkflowTest.ROOT.resolve("public/voc"));
    }
    private static HttpResponse<String> send(InquiryPortal portal,String path,String method,String origin) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(portal.origin()+path)).method(method,HttpRequest.BodyPublishers.noBody());
        if(origin!=null)builder.header("Origin",origin);
        return HttpClient.newHttpClient().send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    public static void main(String[] args) throws Exception {
        Path root=ResolutionPortalTest.fixture(),tool=WorkflowTest.ROOT.resolve("tools/voc-intake");
        var calls=new AtomicInteger();var fixed=new ResolutionAgent.Adapter(ResolutionAgent.FIXED,input->{calls.incrementAndGet();throw new IllegalStateException("no AI expected");});
        try(var customer=InquiryPortal.forResolution(root,"customer-verified",tool,fixed,CustomerIntakeTest.synthetic(),selected->{throw new IllegalArgumentException("Salesforce blocked");},null);
            var staff=InquiryPortal.forResolution(root,"order",tool,fixed,null,selected->{throw new IllegalArgumentException("Salesforce blocked");},null)) {
            WorkflowTest.require(send(customer,"/showcase/","GET",null).statusCode()==404,"기본 포털은 공개 묶음을 노출하지 않음");
            enable(customer);
            var page=send(customer,"/showcase/","GET",null);
            WorkflowTest.require(page.statusCode()==200 && page.body().contains("href=\"/#new\"") && page.body().contains("공개 미리보기"),"같은 고객 포털에서 공개 화면과 문의 진입 연결");
            WorkflowTest.require(page.headers().firstValue("Content-Security-Policy").orElse("").contains("connect-src 'none'"),"공개 열람 화면은 업무 통신 차단 유지");
            for(String file:new String[]{"base.css","preview.css","cases.js","preview.js"})WorkflowTest.require(send(customer,"/showcase/"+file,"GET",null).statusCode()==200,"선별 정적 자산 제공");
            for(String file:new String[]{"_headers",".git/config","%2e%2e/AGENTS.md","cases/secret.json"})WorkflowTest.require(send(customer,"/showcase/"+file,"GET",null).statusCode()==404,"허용 목록 밖 파일 차단");
            WorkflowTest.require(send(customer,"/showcase/","POST",customer.origin()).statusCode()==405,"공개 경로 변경 요청 거부");
            WorkflowTest.require(send(customer,"/showcase/","GET","https://untrusted.invalid").statusCode()==403,"기존 출처 검사 유지");
            WorkflowTest.require(send(customer,"/","GET",null).body().contains("OVREET"),"실제 고객 화면 진입 유지");
            boolean denied=false;
            try{enable(staff);}catch(InvocationTargetException expected){denied=expected.getCause() instanceof IllegalArgumentException;}
            WorkflowTest.require(denied && calls.get()==0 && Files.notExists(root.resolve("cases")),"직원 포털 등록 거부·화면 열람은 문의/AI 실행 없음");
        }
        System.out.println("PASS public customer entrance: allowlist, same-origin navigation, no writes, no AI/Salesforce, existing guards");
    }
}
