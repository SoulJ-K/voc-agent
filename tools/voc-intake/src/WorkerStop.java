import java.util.concurrent.*;

/** Strict, bounded shutdown confirmation; never waits while holding a workflow monitor. */
final class WorkerStop {
    static final long TIMEOUT_MILLIS=5000;
    private WorkerStop(){ }
    static void unlocked(Object monitor){
        if(Thread.holdsLock(monitor)||Thread.holdsLock(ResolutionWorkflow.class))throw new IllegalStateException("작업 잠금 밖에서 종료 결과를 확인해 주세요.");
    }
    static void await(String component,Object monitor,long millis,ExecutorService... workers)throws InterruptedException {
        unlocked(monitor);if(millis<1)throw new IllegalArgumentException("종료 확인 대기 시간이 필요합니다.");
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);
        for(var worker:workers){
            if(!worker.isShutdown())throw new IllegalStateException(component+" 종료 요청을 먼저 수행해 주세요.");
            if(!worker.isTerminated()&&!worker.awaitTermination(Math.max(0,end-System.nanoTime()),TimeUnit.NANOSECONDS))throw new IllegalStateException(component+"의 작업 종료를 확인하지 못했습니다. 새 회차를 시작하지 않습니다.");
        }
    }
}
