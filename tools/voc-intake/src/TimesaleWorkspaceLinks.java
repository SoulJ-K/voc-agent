import java.net.URI;
import java.util.*;

/** A host-only public base pins every generated Slack issue link to one exact canonical URI. */
final class TimesaleWorkspaceLinks {
    static final String PUBLIC_BASE_PROPERTY="voc.timesale.public-workspace-base";
    private TimesaleWorkspaceLinks() { }
    private static String publicBase(){
        String configured=System.getProperty(PUBLIC_BASE_PROPERTY);if(configured==null)return null;
        var uri=URI.create(configured);String host=uri.getHost(),path=uri.getRawPath();
        VocIntake.require("https".equals(uri.getScheme())&&!uri.isOpaque()&&uri.getRawUserInfo()==null&&uri.getPort()==-1&&uri.getRawQuery()==null&&uri.getRawFragment()==null&&
            host!=null&&host.length()<=253&&host.equals(host.toLowerCase(Locale.ROOT))&&host.matches("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?")&&
            path!=null&&path.matches("/(?:[A-Za-z0-9_-]+/)*")&&configured.equals("https://"+host+path),"공개 운영실 주소는 HTTPS 도메인과 끝에 /가 있는 고정 경로로 설정해 주세요.");
        return configured;
    }
    static String issue(String localOrigin,String run){
        VocIntake.require(StaffNotifications.uuid(run),"현재 실행 식별자가 필요합니다.");String configured=publicBase();
        String link=(configured==null?localOrigin+"/":configured)+"?run_id="+run+"#timesale";
        VocIntake.require(pinned(link,run),"현재 실행과 승인된 운영실 링크를 확인해 주세요.");return link;
    }
    static boolean pinned(String link,String run){
        try{
            if(!StaffNotifications.uuid(run))return false;String configured=publicBase();
            if(configured!=null)return (configured+"?run_id="+run+"#timesale").equals(link);
            var uri=URI.create(link);int port=uri.getPort();if(!"http".equals(uri.getScheme())||!"127.0.0.1".equals(uri.getHost())||uri.getUserInfo()!=null||port<=0||port>65535)return false;
            String origin="http://127.0.0.1:"+port,query="?run_id="+run;
            return link.equals(origin+"/"+query+"#timesale")||link.equals(origin+"/timesale"+query+"#issue-panel")||link.equals(origin+"/presentation"+query+"#issue-panel");
        }catch(IllegalArgumentException invalid){return false;}
    }
}
