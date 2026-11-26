import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** Focused portal/dashboard/detail HTTP boundaries, never humanFix or live systems. */
public final class InquiryWorkspaceTest {
    static void ok(boolean v,String why) {WorkflowTest.require(v,why);}
    static void home() throws Exception {
        var f=InquiryCatalogTest.waiting();var before=InquiryCatalogTest.hashes(f.dir());try(var portal=(AutoCloseable)InquiryPortalTest.portal(InquiryCatalogTest.registry(f),"HUMAN-TEST-001")) {
            String base=InquiryPortalTest.origin(portal);var home=InquiryPortalTest.request(base,"GET","/",null,null,null);String html=home.body();
            ok(home.statusCode()==200 && html.contains("href=\"#dashboard\"") && html.contains("href=\"#personal\"") && html.contains("href=\"#inbox\""),"대시보드·내 업무·전체 작업함 공통 내비");
            ok(!html.contains("고객 발송·종결·CRM 자동 반영은 이 작업공간에서 실행하지 않습니다.") && html.contains("문의별 CRM 연결·반영 상태는 기존 상세"),"공통 안내는 문의별 실제 CRM 연결·정책 상태를 부정하지 않음");
            JsonObject view=InquiryPortalTest.json(InquiryPortalTest.request(base,"GET","/api/view",null,null,null));ok(view.has("dashboard") && view.has("facets") && view.has("personal"),"실제 /api/view에 현재권한 집계 연결");
            ok(html.contains("내 담당 문의 전체") && html.contains("개인배정 연결 없음") && html.contains("내 검토 인수") && html.contains("지금 내 응답 필요") && html.contains("인수 가능한 공용 검토"),"미연결 전체 배정과 세 개인 검토 진입 구분");
            ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"대시보드 GET 무변경");System.out.println("PASS workspace.home-navigation-live-projection-personal-not-connected");
        }
    }
    static void navigation() throws Exception {
        var f=InquiryCatalogTest.waiting();var before=InquiryCatalogTest.hashes(f.dir());try(var portal=(AutoCloseable)InquiryPortalTest.portal(InquiryCatalogTest.registry(f),"HUMAN-TEST-001")) {
            String base=InquiryPortalTest.origin(portal),csrf=InquiryPortalTest.token(InquiryPortalTest.request(base,"GET","/",null,null,null));
            String detail=VocIntake.string(InquiryPortalTest.json(InquiryPortalTest.request(base,"POST","/api/open",InquiryPortalTest.payload("case_identity","500000000000001"),csrf,base)),"url");
            String html=InquiryPortalTest.request(detail,"GET","/",null,null,null).body();ok(html.contains("href=\""+base+"/#personal\"") && html.contains("href=\""+base+"/#dashboard\"") && html.contains("href=\""+base+"/#inbox\""),"상세는 호스트가 만든 정확한 Portal origin으로만 복귀");
            ok(InquiryPortalTest.metadata(base,"GET","/","same-site","navigate","document",null,null,null).statusCode()==200,"상세→Portal same-site 최상위 문서 복귀");
            for(String path:List.of("/api/view","/?return=http://attacker.invalid")) ok(InquiryPortalTest.metadata(base,"GET",path,"same-site","navigate","document",null,null,null).statusCode()==403,"Portal API/query 예외 금지");
            ok(InquiryPortalTest.metadata(base,"GET","/","cross-site","navigate","document",null,null,null).statusCode()==403,"cross-site 금지");
            ok(InquiryPortalTest.metadata(base,"GET","/","same-site","cors","document",null,null,null).statusCode()==403,"navigate 필수");
            ok(InquiryPortalTest.metadata(base,"GET","/","same-site","navigate","iframe",null,null,null).statusCode()==403,"document 필수");
            ok(InquiryPortalTest.metadata(base,"GET","/","same-site","navigate","document",base,null,null).statusCode()==403,"Origin 있는 same-site는 문서 예외 아님");
            ok(InquiryPortalTest.metadata(base,"POST","/api/open","same-site","navigate","document",base,csrf,InquiryPortalTest.payload("case_identity","500000000000001")).statusCode()==403,"same-site POST는 토큰 있어도 거부");
            JsonObject injected=InquiryPortalTest.payload("case_identity","500000000000001");injected.addProperty("return_url",base);ok(InquiryPortalTest.request(base,"POST","/api/open",injected,csrf,base).statusCode()==403,"브라우저 복귀 URL 입력 금지");
            try(var standalone=new InquiryServer(SalesforceDiscoveryTest.flow(f,"500000000000001"),null,VocWorkflowTest.TOOL)) {ok(!InquiryPortalTest.request(standalone.origin(),"GET","/",null,null,null).body().contains("id=\"workspace-navigation\""),"독립 상세는 가짜 복귀 내비 없음");}
            ok(before.equals(InquiryCatalogTest.hashes(f.dir())),"내비와 거부 요청 업무 무변경");System.out.println("PASS workspace.host-only-return-and-exact-document-security");
        }
    }
    public static void main(String[] args) throws Exception {if(args.length>0 && args[0].equals("navigation")) navigation();else if(args.length>0 && args[0].equals("home")) home();else {home();navigation();}}
}
