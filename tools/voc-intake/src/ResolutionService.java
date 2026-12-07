import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** UI-independent recovery worker. Default is code-only and cannot read Salesforce or launch an AI. */
public final class ResolutionService {
    private ResolutionService() {}
    static ResolutionAgent.Adapter codeOnly() {
        return new ResolutionAgent.Adapter(ResolutionAgent.CODE,input->{throw new IllegalArgumentException("코드 규칙 범위 밖의 조사는 담당자 또는 승인된 AI 실행이 필요합니다");});
    }
    static int tick(ResolutionWorkflow flow,List<ResolutionWorkflow.Actor> actors) throws Exception {
        int count=0;for(var actor:actors)count+=flow.recoverPending(actor);return count;
    }
    public static void main(String[] args) throws Exception {
        VocIntake.require((args.length==2 || args.length==4 && args[2].equals("--mode") && Set.of("code-only","configured-ai").contains(args[3])) && args[0].equals("--root"),"사용법: ResolutionService --root 승인된_가상_자료_경로 [--mode code-only|configured-ai]");
        boolean configuredAi=args.length==4 && args[3].equals("configured-ai");
        if(configuredAi)VocIntake.require(Files.isRegularFile(Path.of(args[1]).resolve("automation-budget.json")),"실제 AI 복구 실행에는 한도·만료가 정해진 호스트 예산 정책이 필요합니다");
        try(var flow=new ResolutionWorkflow(Path.of(args[1]),configuredAi?null:codeOnly(),null,selected->{throw new IllegalArgumentException("이 복구 실행기는 Salesforce를 호출하지 않습니다");})) {
            var actors=new ArrayList<ResolutionWorkflow.Actor>();for(String account:List.of("order","payment","shipping","store-operations","quality","product","catalog"))actors.add(flow.actor(account));
            Runtime.getRuntime().addShutdownHook(new Thread(flow::close));
            while(!Thread.currentThread().isInterrupted()) {
                try{tick(flow,actors);}catch(Exception failure){System.err.println("복구 확인을 완료하지 못했습니다: "+failure.getClass().getSimpleName()+". 기존 업무는 반복 실행하지 않습니다.");}
                Thread.sleep(Duration.ofSeconds(2).toMillis());
            }
        }
    }
}
