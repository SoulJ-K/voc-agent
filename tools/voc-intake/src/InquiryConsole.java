import java.nio.file.*;

/** Renders the preserved baseline using the portal's existing CSP and request token. */
final class InquiryConsole {
    private InquiryConsole() {}
    static String html(Path tool,String token,boolean signedIn) throws java.io.IOException {
        Path ui=tool.resolve("../../docs/design/voc-console-baseline").normalize();
        String html=Files.readString(ui.resolve("index.html"));
        html=html.replaceAll("(?m)^.*http-equiv=\"Content-Security-Policy\".*\\R","");
        html=html.replace("<link rel=\"stylesheet\" href=\"styles.css\">","<style nonce=\""+token+"\">"+Files.readString(ui.resolve("styles.css"))+"</style>");
        html=html.replace("<script defer src=\"data.js\"></script><script defer src=\"model.js\"></script><script defer src=\"app.js\"></script><script defer src=\"connected.js\"></script>","");
        StringBuilder scripts=new StringBuilder("<script nonce=\""+token+"\">window.VOC_TOKEN='"+token+"';window.VOC_STAFF_SESSION="+signedIn+";</script>");
        for(String name:new String[]{"data.js","model.js","timesale-workspace.js","app.js","connected.js"}) scripts.append("<script nonce=\"").append(token).append("\">").append(Files.readString(ui.resolve(name))).append("</script>");
        return html.replace("</body>",scripts+"</body>");
    }
}
