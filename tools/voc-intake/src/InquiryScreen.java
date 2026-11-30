import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 기존 Java 문의 처리부의 작은 화면 진입점. 새 플랫폼·상주 수신기를 도입하지 않는다. */
public final class InquiryScreen {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err));}
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err) {
        if(args.length==1 && args[0].equals("--help")) {out.println("사용법:\n  bash tools/voc-intake/inquiry.sh export --workflow-dir 기존폴더 --out 새화면.html\n  bash tools/voc-intake/inquiry.sh serve --workflow-dir 기존폴더 [--reviewer 합성검토자] [--review-ai-policy 호스트승인.json]\n  AI 재개는 승인된 새 가상 문의만 최대 3회, 현재 원본 검증 뒤 읽기 전용으로 실행하며 조회/인수/질문/초안/중복은 호출하지 않습니다. 추가조사에는 같은 정책의 allow_requested_investigation=true가 필요합니다. 담당자가 입력한 내용으로 같은 문의의 조회 항목을 선택하며 결제 검토와 호출 한도를 공유합니다. 미설정 기본값은 AI 없음입니다.\n  CRM 연결: --reviewer 검토자 --scope 설정.json --registry 장부 --execution-policy 승인정책.json 전체를 명시\n기본 serve/export는 외부 CRM을 호출하지 않습니다. 명시 CRM 연결은 고정한 같은 문의의 새 사람 응답 뒤 현재 결과만 내부 댓글로 반영합니다. 조회/중복 응답은 송신·자동 복구하지 않습니다.\nexport는 읽기 전용 스냅샷이며 기존 파일을 덮어쓰지 않습니다. serve는 127.0.0.1의 임의 포트에 한 문의만 엽니다. --reviewer가 없으면 읽기 전용입니다.\n검토 신원은 신뢰된 합성 운전자가 선택하며 실제 직원 인증이 아닙니다. 새 시험 폴더에서만 검토 동작을 사용하세요. 고객 발송·문의 종결·화면 자동 수정은 제공하지 않습니다. 종료는 Ctrl+C입니다.");return 0;}
        try {
            VocIntake.require(args.length>0 && Set.of("export","serve").contains(args[0]),"export 또는 serve 필요");boolean export=args[0].equals("export");Set<String> allowed=export?Set.of("--workflow-dir","--out"):Set.of("--workflow-dir","--reviewer","--scope","--registry","--execution-policy","--review-ai-policy");Map<String,String> options=new HashMap<>();
            for(int i=1;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !options.containsKey(args[i]),"화면 옵션 오류·중복");options.put(args[i],args[i+1]);}
            VocIntake.require(options.containsKey("--workflow-dir") && (!export || options.containsKey("--out")),"필수 화면 옵션 필요");Path root=Path.of(options.get("--workflow-dir")).toAbsolutePath().normalize(),tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake")).toAbsolutePath();
            if(export) {
                Path destination=Path.of(options.get("--out")).toAbsolutePath().normalize();VocIntake.require(!destination.startsWith(root) && destination.getFileName().toString().endsWith(".html") && !Files.exists(destination,LinkOption.NOFOLLOW_LINKS),"원래 문의 내부 저장·기존 화면 덮어쓰기 금지");
                for(Path p=destination.getParent();p!=null;p=p.getParent()) VocIntake.require(!Files.isSymbolicLink(p),"화면 출력 부모 경로 링크 금지");
                JsonObject view=InquirySummary.view(root,null);String html=InquirySummary.html(view,false,UUID.randomUUID().toString().replace("-",""),tool);Files.createDirectories(destination.getParent());Files.writeString(destination,html,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);JsonObject result=new JsonObject();result.addProperty("file",destination.toString());result.addProperty("mode","READ_ONLY_SNAPSHOT");result.add("inquiry_id",view.getAsJsonObject("inquiry").get("inquiry_id"));out.println(result);return 0;
            }
            boolean connected=options.containsKey("--scope") || options.containsKey("--registry") || options.containsKey("--execution-policy");InquiryReflection bridge=null;
            if(connected) {
                VocIntake.require(options.containsKey("--scope") && options.containsKey("--registry") && options.containsKey("--execution-policy") && options.containsKey("--reviewer"),"CRM 연결에는 scope·registry·execution-policy·reviewer 전체가 필요합니다.");
                var scope=SalesforceCli.scope(Path.of(options.get("--scope")));Path registry=Path.of(options.get("--registry"));var policy=SalesforceAdapter.ExecutionPolicy.load(Path.of(options.get("--execution-policy")),scope,registry);
                bridge=new InquiryReflection(root,scope,registry,policy);
            }
            try(var server=new InquiryServer(root,options.get("--reviewer"),tool,bridge,null,InquiryReviewAi.selected(options))) {
                JsonObject result=new JsonObject();result.addProperty("url",server.origin());result.addProperty("review_ai_enabled",options.containsKey("--review-ai-policy"));result.addProperty("mode",connected?"SCOPED_CRM_SCREEN_REVIEW":options.containsKey("--reviewer")?"SCOPED_SYNTHETIC_SCREEN_REVIEW":"READ_ONLY");result.addProperty("workflow_dir",root.toString());out.println(result);out.flush();Runtime.getRuntime().addShutdownHook(new Thread(server::close));new java.util.concurrent.CountDownLatch(1).await();
            }
            return 0;
        } catch(Exception failure) {err.println("문의 화면 실패: "+failure.getMessage());return 1;}
    }
}
