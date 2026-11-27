import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.*;
import java.util.*;

/** Normal browser lifecycle, including requests from a detail tab that retains its original cookie. */
public final class StaffSessionTest {
    static final HttpClient client=HttpClient.newHttpClient();
    static HttpResponse<String> request(String url,String path,String cookie,String json,String token) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(url+path));
        if(cookie!=null)builder.header("Cookie",cookie);
        if(json!=null)builder.header("Origin",url).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(json));
        if(token!=null)builder.header("X-VOC-Token",token);
        return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
    }
    public static void main(String[] args) throws Exception {
        var fixture=InquiryCatalogTest.waiting();
        String pin=UUID.randomUUID().toString();
        var workspaces=new ArrayList<InquiryPortal>();
        try(var login=new StaffLogin(new StaffLogin.Credentials(Map.of("order",pin)),VocWorkflowTest.TOOL.resolve("ui"),account->{
            var portal=new InquiryPortal(InquiryCatalogTest.registry(fixture),"HUMAN-TEST-001",VocWorkflowTest.TOOL);
            workspaces.add(portal);return portal;
        })){
            JsonObject credentials=InquiryServer.object("account","order");credentials.addProperty("password",pin);
            var signed=request(login.origin(),"/staff/login",null,credentials.toString(),null);
            WorkflowTest.require(signed.statusCode()==200,"직원 로그인");
            String cookie=signed.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
            var portal=workspaces.getFirst();String detail=portal.open("500000000000001");
            WorkflowTest.require(request(detail,"/api/view",cookie,null,null).statusCode()==200,"열린 상세에서 로그인 확인");
            WorkflowTest.require(request(portal.origin(),"/staff/logout",cookie,"",portal.token).statusCode()==200,"로그아웃");
            for(String endpoint:List.of(portal.origin(),detail))
                WorkflowTest.require(request(endpoint,"/api/view",cookie,null,null).statusCode()==401,"기존 세션 서버 만료");
            System.out.println("PASS 로그인·기존 상세 열기·로그아웃·서버의 기존 작업함과 상세 세션 만료");
        }
    }
}
