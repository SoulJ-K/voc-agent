import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;

/** One reentrant root journal lock, shared by requests and background progress writes. */
final class ResolutionStore {
    private static final ThreadLocal<Set<Path>> HELD=ThreadLocal.withInitial(HashSet::new);
    private ResolutionStore() {}
    static <T> T locked(Path root,Callable<T> action) throws Exception {
        synchronized(ResolutionWorkflow.class) {
            Path key=root.toAbsolutePath().normalize();
            if(HELD.get().contains(key))return action.call();
            Path file=key.resolve(".resolution.lock");VocInboxRunner.noLinks(file);
            try(var channel=FileChannel.open(file,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                var lock=WorkLedger.acquire(channel)) {
                VocIntake.require(lock.isValid(),"가상 처리 기록 잠금 확인 필요");HELD.get().add(key);
                try{return action.call();}finally{HELD.get().remove(key);if(HELD.get().isEmpty())HELD.remove();}
            }
        }
    }
}
