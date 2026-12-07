import java.nio.file.*;
import java.net.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Local reproduction with the runner's own key; never a public key-entry webpage. */
public final class LocalApiRunner {
    private LocalApiRunner() {}
    /** One shared allowance for this process run, independent of the daily public quota. */
    static final class RunBudget {
        private final Instant expiry;
        private final int maximum;
        private final Clock clock;
        private int used;
        RunBudget(Instant expiry,int maximum,Clock clock) {
            this.expiry=Objects.requireNonNull(expiry);this.clock=Objects.requireNonNull(clock);
            VocIntake.require(maximum>=1&&maximum<=8,"한 번 실행의 호출 한도는 1~8회입니다");this.maximum=maximum;
        }
        private synchronized void reserve() {
            VocIntake.require(clock.instant().isBefore(expiry),"이 실행의 AI 허용 시간이 끝났습니다");
            VocIntake.require(used<maximum,"이 실행의 AI 호출 한도를 소진했습니다. 자동 재시도하지 않습니다");
            // Reserve before entering the provider; failed or uncertain attempts stay counted.
            used++;
        }
        ResolutionAgent.Adapter wrap(ResolutionAgent.Adapter delegate) {
            VocIntake.require(delegate.mode().equals(ResolutionAgent.API),"개인 실행은 API 연결만 허용합니다");
            return new ResolutionAgent.Adapter(delegate.mode(),input->{reserve();return delegate.model().decide(input);});
        }
    }
    public static void main(String[] args) {
        try {
            VocIntake.require(args.length==15&&Set.of("--check","--start").contains(args[0]),"--check 또는 --start와 명시적인 실행 옵션이 필요합니다");
            boolean check=args[0].equals("--check");var values=new HashMap<String,String>();
            for(int i=1;i<args.length;i+=2)VocIntake.require(Set.of("--root","--tool","--assets","--model","--key-file","--calls","--minutes").contains(args[i])&&values.put(args[i],args[i+1])==null,"중복·미지원 실행 옵션");
            int calls=Integer.parseInt(values.get("--calls")),minutes=Integer.parseInt(values.get("--minutes"));
            VocIntake.require(calls>=1&&calls<=8&&minutes>=1&&minutes<=20,"한 번 실행은 최대 8회·20분입니다");
            Path root=Path.of(values.get("--root")),tool=Path.of(values.get("--tool")),assets=Path.of(values.get("--assets"));
            var seed=PublicRuntime.seed(tool.resolve("public-seed/seed.json"));
            for(String file:List.of("team-workspace.html","customer-storefront.js","customer-storefront.css"))VocIntake.require(Files.isRegularFile(tool.resolve("ui").resolve(file)),"고객 화면 파일 누락");
            for(String file:List.of("index.html","base.css","preview.css","cases.js","preview.js"))VocIntake.require(Files.isRegularFile(assets.resolve(file)),"공개 예시 파일 누락");
            var settings=new PublicRuntime.Settings(URI.create("http://127.0.0.1:0"),0,1,1,calls,calls,20,32,1200,values.get("--model"),Path.of(values.get("--key-file")),true);
            try(var model=ServerAiModel.production(settings.model(),settings.secret(),root,settings.maxOutput())) {
                if(check){System.out.println("PASS 로컬 API 설정·가상자료·파일 확인. 인증·모델 접근권한·AI 호출은 확인하지 않았습니다. 실제 호출=0");return;}
                Instant expiry=Instant.now().plusSeconds(minutes*60L);
                var budget=new RunBudget(expiry,calls,Clock.systemUTC());
                Files.createDirectories(root.getParent());
                try(var server=new PublicVocServer(settings,root,tool,assets,seed,(prompt,tenant)->budget.wrap(model.adapter(prompt)))) {
                    Thread hook=new Thread(server::close);Runtime.getRuntime().addShutdownHook(hook);
                    try {
                        System.out.println("고객 화면: "+server.origin());System.out.println("가상 예시: "+server.origin()+"/showcase/");
                        System.out.println("실행자 개인 API · 합계 최대 "+calls+"회 · "+minutes+"분 뒤 종료 · 실제 Salesforce 차단 · 고객 자동 답장 비활성");
                        System.out.flush();new CountDownLatch(1).await(minutes,TimeUnit.MINUTES);
                    }finally{Runtime.getRuntime().removeShutdownHook(hook);}
                }
            }
        }catch(Exception failure){System.err.println("실행하지 못했습니다. 개인 키 파일 권한, 명시한 모델, 호출 한도와 필요한 파일을 확인하세요. 비밀값은 출력하지 않습니다.");System.exit(1);}
    }
}
