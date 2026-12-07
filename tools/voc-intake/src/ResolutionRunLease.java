import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.UUID;

/** An OS lock spans queued and active work; a crashed process releases it without a timer. */
final class ResolutionRunLease implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;
    private int state;
    private ResolutionRunLease(FileChannel channel,FileLock lock) {this.channel=channel;this.lock=lock;}
    static ResolutionRunLease acquire(Path root,String id) throws IOException {
        VocIntake.require(UUID.fromString(id).toString().equals(id),"문의 번호 확인 필요");
        Path file=root.resolve("workers").resolve(id+".lock");VocInboxRunner.noLinks(file);Files.createDirectories(file.getParent());
        var channel=FileChannel.open(file,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        try {
            var lock=channel.tryLock();
            if(lock!=null)return new ResolutionRunLease(channel,lock);
        }catch(OverlappingFileLockException busy) { /* Another view in this JVM owns the same inquiry. */ }
        catch(IOException failed) {channel.close();throw failed;}
        channel.close();return null;
    }
    synchronized boolean begin() {if(state!=0)return false;state=1;return true;}
    synchronized void cancelQueued() throws IOException {if(state==0)close();}
    @Override public synchronized void close() throws IOException {
        if(state==2)return;state=2;
        try{lock.release();}finally{channel.close();}
    }
}
