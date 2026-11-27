import java.nio.file.*;

/** C3의 단일 읽기 흐름과 기존 안전한 화면 계약. 업무 상태는 InquirySummaryTest가 검사한다. */
public final class InquiryLayoutTest {
    static void check(boolean value,String label) {
        if(!value) throw new AssertionError(label);
        System.out.println("PASS inquiry-layout."+label);
    }
    public static void main(String[] args) throws Exception {
        if(args.length==2 && args[0].equals("browser-serve")) {
            Path root=ScreenReviewTest.fixture();
            try(var server=new InquiryServer(root,"HUMAN-TEST-001",VocWorkflowTest.TOOL)) {
                var meta=new com.google.gson.JsonObject();meta.addProperty("origin",server.origin());meta.addProperty("workflow",root.toString());meta.addProperty("model","SYNTHETIC_NOT_LIVE_AI");
                WorkLifecycle.persist(Path.of(args[1]),meta);System.out.println(meta);
                new java.util.concurrent.CountDownLatch(1).await();
            }
            return;
        }
        if(args.length==2 && args[0].equals("browser-human-fix")) {ScreenReviewTest.humanFix(Path.of(args[1]));System.out.println("SYNTHETIC_HUMAN_ACTION_NOT_AGENT_ACTION");return;}
        Path ui=VocWorkflowTest.TOOL.resolve("ui");
        String html=Files.readString(ui.resolve("inquiry.html")),js=Files.readString(ui.resolve("inquiry.js")),css=Files.readString(ui.resolve("inquiry.css"));
        check(html.contains("id=\"progress-rail\""),"one-progress-rail");
        check(html.contains("<h1 id=\"subject\""),"inquiry-subject-is-page-title");
        String[] readingOrder={"subject","progress-rail","description","status-panel","narrative","action-heading","history-panel","timeline"};
        int last=-1;
        for(String id:readingOrder) {
            int position=html.indexOf("id=\""+id+"\"");
            check(position>last,"reading-order-"+id);last=position;
        }
        check(html.contains("id=\"receipt-link\"") && html.contains("id=\"settings-link\""),"sentence-evidence-controls");
        check(html.contains("<details id=\"history-panel\"") && !html.contains("id=\"history-panel\" open"),"history-collapsed-by-default");
        check(html.contains("nonce=\"@@TOKEN@@\"") && html.contains("@@DATA@@") && html.contains("@@LIVE@@") && !html.contains("onclick="),"nonce-template-no-inline-handlers");
        for(String id:new String[]{"accept-button","question-button","report-button","reply-form","answer-question","message","submit-reply","cancel-reply","receipt-evidence","settings-evidence","timeline","results","evidence-json","explanation-panel"}) check(html.contains("id=\""+id+"\""),"existing-id-"+id);
        check(!js.contains("innerHTML") && js.contains("textContent"),"untrusted-text-only");
        check(js.contains("busy=true") && js.contains("if(!LIVE || busy || !pending) return") && js.contains("crypto.randomUUID()") && js.contains("X-VOC-Token"),"existing-post-safety");
        check(css.contains("#receipt-panel:not([open])") && css.contains("#settings-panel:not([open])"),"closed-evidence-no-duplicate-summary");
        check(css.contains("keep-all") && css.contains("focus-visible") && css.contains("375") && !css.contains("grid-template-columns:repeat(5"),"responsive-accessible-single-flow");
        check(!html.contains("00001057") && !html.contains("RECEIPT-32a29c41") && !js.contains("FULFILLED") && !js.contains("HUMAN-TEST-001"),"no-mockup-business-values");
    }
}
