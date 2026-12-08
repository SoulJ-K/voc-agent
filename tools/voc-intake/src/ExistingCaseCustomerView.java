import com.sun.net.httpserver.HttpExchange;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;

/** Read-only link to one original fictional inquiry and independently verified public replies. */
final class ExistingCaseCustomerView {
    private ExistingCaseCustomerView(){}
    static boolean route(String path){return path.startsWith("/case-public/");}
    static void handle(HttpExchange x,ExistingCaseReplies service,Path tool,String origin)throws java.io.IOException{
        try{if(!x.getRequestMethod().equals("GET")){x.getResponseHeaders().set("Allow","GET");send(x,405,"text/plain","읽기 전용 문의 화면입니다.");return;}var uri=x.getRequestURI();String supplied=x.getRequestHeaders().getFirst("Origin"),site=x.getRequestHeaders().getFirst("Sec-Fetch-Site");boolean navigation="navigate".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Mode"))&&"document".equals(x.getRequestHeaders().getFirst("Sec-Fetch-Dest"));VocIntake.require(service!=null&&uri.getRawQuery()==null&&java.net.URI.create(origin).getRawAuthority().equals(x.getRequestHeaders().getFirst("Host"))&&(supplied==null||supplied.equals(origin))&&(!"cross-site".equals(site)||navigation),"현재 고객 문의 링크 필요");var view=service.customerView(uri.getRawPath());String path=uri.getRawPath();if(path.endsWith("/view")){send(x,200,"application/json",view.toString());return;}if(path.endsWith("/viewer.js")){send(x,200,"text/javascript",Files.readString(tool.resolve("ui/existing-case-customer.js")));return;}if(path.endsWith("/style.css")){send(x,200,"text/css",Files.readString(tool.resolve("ui/customer-storefront.css"))+"\n.shop-original{white-space:pre-wrap;overflow-wrap:anywhere}body.shop main{margin:auto}[hidden]{display:none!important}");return;}send(x,200,"text/html",Files.readString(tool.resolve("ui/existing-case-customer.html")).replace("@@CASE_PATH@@",path));}
        catch(Exception denied){send(x,403,"text/plain","이 문의 링크를 확인할 수 없습니다. 담당자가 안내한 현재 링크를 다시 열어 주세요.");}finally{x.close();}
    }
    private static void send(HttpExchange x,int status,String type,String body)throws java.io.IOException{var h=x.getResponseHeaders();h.set("Content-Type",type+"; charset=utf-8");h.set("Cache-Control","no-store");h.set("Referrer-Policy","no-referrer");h.set("X-Content-Type-Options","nosniff");h.set("X-Robots-Tag","noindex, nofollow");h.set("Content-Security-Policy","default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");byte[] bytes=body.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);}
}
