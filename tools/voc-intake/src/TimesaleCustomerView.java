import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** In-memory read capability for one fictional inquiry; never a customer identity or a write credential. */
final class TimesaleCustomerView {
    private static final String UUID="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern PATH=Pattern.compile("^/timesale-public/("+UUID+")/("+UUID+")/([0-9]{10,12}\\.[A-Za-z0-9_-]{43})(?:/(view|style\\.css|viewer\\.js))?$");
    private final byte[] key=new byte[32];
    private final Clock clock;
    private final long maximumExpiry;
    TimesaleCustomerView(Clock clock){this.clock=clock;maximumExpiry=clock.instant().plusSeconds(48*3600).getEpochSecond();new SecureRandom().nextBytes(key);}
    private byte[] sign(String run,String identity,String binding,long expiry){
        try{var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(key,"HmacSHA256"));return mac.doFinal((run+"\n"+identity+"\n"+binding+"\n"+expiry).getBytes(StandardCharsets.UTF_8));}
        catch(GeneralSecurityException unavailable){throw new IllegalStateException("고객 문의 링크를 확인하지 못했습니다.",unavailable);}
    }
    String path(String run,String identity,String binding,Instant campaignEnd){
        long expiry=Math.min(maximumExpiry,campaignEnd.getEpochSecond());VocIntake.require(expiry>clock.instant().getEpochSecond(),"고객 문의 링크의 유효기간이 끝났습니다.");
        return "/timesale-public/"+run+"/"+identity+"/"+expiry+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(sign(run,identity,binding,expiry));
    }
    void verify(String run,String identity,String binding,String token,Instant campaignEnd){
        try{
            String[] parts=token.split("\\.",-1);VocIntake.require(parts.length==2&&parts[0].matches("[0-9]{10,12}")&&parts[1].matches("[A-Za-z0-9_-]{43}"),"고객 문의 링크를 확인해 주세요.");
            long expiry=Long.parseLong(parts[0]);byte[] supplied=Base64.getUrlDecoder().decode(parts[1]);
            VocIntake.require(parts[0].equals(Long.toString(expiry))&&Base64.getUrlEncoder().withoutPadding().encodeToString(supplied).equals(parts[1])&&expiry>clock.instant().getEpochSecond()&&expiry<=maximumExpiry&&expiry<=campaignEnd.getEpochSecond()&&MessageDigest.isEqual(sign(run,identity,binding,expiry),supplied),"고객 문의 링크의 범위 또는 유효기간을 확인해 주세요.");
        }catch(IllegalArgumentException invalid){throw new IllegalArgumentException("고객 문의 링크의 범위 또는 유효기간을 확인해 주세요.");}
    }
    static boolean route(String path){return path.startsWith("/timesale-public/");}
    static void handle(HttpExchange exchange,TimesaleDemoService service,Path tool,String customerOrigin)throws java.io.IOException {
        try{
            if(!exchange.getRequestMethod().equals("GET")){exchange.getResponseHeaders().set("Allow","GET");send(exchange,405,"text/plain","이 문의 화면은 읽기만 가능합니다.");return;}
            var uri=exchange.getRequestURI();var match=PATH.matcher(uri.getRawPath());String origin=exchange.getRequestHeaders().getFirst("Origin");
            boolean navigation="navigate".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Mode"))&&"document".equals(exchange.getRequestHeaders().getFirst("Sec-Fetch-Dest"));String site=exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
            VocIntake.require(uri.getRawQuery()==null&&match.matches()&&java.net.URI.create(customerOrigin).getRawAuthority().equals(exchange.getRequestHeaders().getFirst("Host"))&&(origin==null||origin.equals(customerOrigin))&&(!"cross-site".equals(site)||navigation),"현재 고객 문의 링크를 확인해 주세요.");
            var view=service.publicCustomerCaseView(match.group(1),match.group(2),match.group(3));String asset=match.group(4);
            if("view".equals(asset)){send(exchange,200,"application/json",view.toString());return;}
            if("style.css".equals(asset)){send(exchange,200,"text/css",Files.readString(tool.resolve("ui/customer-storefront.css"))+"\n.shop-original{white-space:pre-wrap;overflow-wrap:anywhere}body.shop main{margin:auto}.shop-case-order{padding:18px}.shop-case-order p{margin:4px 0}[hidden]{display:none!important}");return;}
            if("viewer.js".equals(asset)){send(exchange,200,"text/javascript",Files.readString(tool.resolve("ui/timesale-customer.js")));return;}
            send(exchange,200,"text/html",Files.readString(tool.resolve("ui/timesale-customer.html")).replace("@@CASE_PATH@@",uri.getRawPath()));
        }catch(Exception denied){send(exchange,403,"text/plain","이 문의 링크를 확인할 수 없습니다. 현재 회차의 고객 문의 링크를 다시 열어 주세요.");}
        finally{exchange.close();}
    }
    private static void send(HttpExchange exchange,int status,String type,String content)throws java.io.IOException {
        var headers=exchange.getResponseHeaders();headers.set("Content-Type",type+"; charset=utf-8");headers.set("Cache-Control","no-store");headers.set("Referrer-Policy","no-referrer");headers.set("X-Content-Type-Options","nosniff");headers.set("X-Robots-Tag","noindex, nofollow");
        headers.set("Content-Security-Policy","default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'");
        byte[] bytes=content.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
    }
}
