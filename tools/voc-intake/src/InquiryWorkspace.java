import com.google.gson.*;
import java.nio.file.*;

/** HTML adapter shared by the read-only workspace and existing detail navigation. */
public final class InquiryWorkspace {
    static String navigation(String base) {
        VocIntake.require(base.isEmpty() || base.matches("http://127\\.0\\.0\\.1:[0-9]{1,5}/"),"호스트가 만든 정확한 loopback 주소 필요");
        return "<nav id=\"workspace-navigation\" class=\"workspace-nav\" aria-label=\"VOC 작업공간\"><a href=\""+base+"#dashboard\">대시보드</a><a href=\""+base+"#personal\">내 업무</a><a href=\""+base+"#inbox\">전체 작업함</a></nav>";
    }
    static String detail(String html,InquiryPortal portal) {return portal==null?html:html.replace("<main id=\"main\">",(portal.teams==null?navigation(portal.origin()+"/"):"<nav class=\"workspace-nav\"><a href=\""+portal.origin()+"/#personal\">팀 작업함으로</a></nav>")+"<main id=\"main\">");}
    static String html(JsonObject view,String token,Path tool) throws Exception {
        Path ui=tool.resolve("ui");for(String name:new String[]{"workspace.html","workspace.js","workspace.css","inquiry.css"}) VocInboxRunner.noLinks(ui.resolve(name));
        String data=view.toString().replace("<","\\u003c").replace(">","\\u003e").replace("&","\\u0026").replace("\u2028","\\u2028").replace("\u2029","\\u2029");
        return Files.readString(ui.resolve("workspace.html")).replace("@@NAV@@",navigation("")).replace("@@TOKEN@@",token).replace("@@CSS@@",Files.readString(ui.resolve("inquiry.css"))+Files.readString(ui.resolve("workspace.css"))).replace("@@DATA@@",data).replace("@@JS@@",Files.readString(ui.resolve("workspace.js")));
    }
}
