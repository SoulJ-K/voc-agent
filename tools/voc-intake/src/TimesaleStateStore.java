import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;

/** Dedicated bounded store for the multi-report timesale ledger; global single-work limits stay unchanged. */
final class TimesaleStateStore {
    static final long MAX_BYTES=4L*1024L*1024L;
    private TimesaleStateStore() { }

    static void write(Path target,JsonObject state)throws Exception {
        VocIntake.require(target!=null && state!=null,"타임세일 장부 경로와 자료가 필요합니다.");
        Path destination=target.toAbsolutePath().normalize();
        VocInboxRunner.noLinks(destination);
        Path parent=destination.getParent();
        VocIntake.require(parent!=null && Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS),"타임세일 장부의 기존 저장 폴더를 확인해 주세요.");
        VocIntake.require(!Files.exists(destination,LinkOption.NOFOLLOW_LINKS) || Files.isRegularFile(destination,LinkOption.NOFOLLOW_LINKS),
            "타임세일 장부는 일반 파일이어야 합니다.");
        byte[] bytes=(state.toString()+"\n").getBytes(StandardCharsets.UTF_8);
        VocIntake.require(bytes.length<=MAX_BYTES,"타임세일 장부는 4MiB 이내여야 합니다.");
        Path pending=parent.resolve(".timesale-pending-"+UUID.randomUUID()+".json");
        VocInboxRunner.noLinks(pending);
        boolean created=false;
        try {
            try(FileChannel writer=FileChannel.open(pending,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                created=true;ByteBuffer buffer=ByteBuffer.wrap(bytes);
                while(buffer.hasRemaining())writer.write(buffer);
                writer.force(true);
            }
            VocInboxRunner.noLinks(destination);VocInboxRunner.noLinks(pending);
            Files.move(pending,destination,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            created=false;
        } finally {
            // Only our CREATE_NEW temporary file is removed; prior ledger files are never deleted here.
            if(created)Files.deleteIfExists(pending);
        }
    }

    static JsonObject read(Path target)throws Exception {
        VocIntake.require(target!=null,"타임세일 장부 경로가 필요합니다.");
        Path source=target.toAbsolutePath().normalize();VocInboxRunner.noLinks(source);
        String text=VocIntake.readSmall(source,MAX_BYTES);
        VocIntake.require(text.getBytes(StandardCharsets.UTF_8).length<=MAX_BYTES,"타임세일 장부는 4MiB 이내여야 합니다.");
        VocInboxRunner.noLinks(source);
        // Reuse strict token/duplicate-key validation without parseObject's single-work 128KiB cap.
        try(JsonReader reader=new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonObject result=VocIntake.object(VocIntake.readValue(reader,0));
            VocIntake.require(reader.peek()==JsonToken.END_DOCUMENT,"타임세일 장부에 여러 JSON 문서를 넣을 수 없습니다.");
            return result;
        } catch(java.io.IOException|JsonParseException|IllegalStateException malformed) {
            throw new IllegalArgumentException("타임세일 장부의 JSON 객체를 확인해 주세요.",malformed);
        }
    }
}
