import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 기존 실제 응답 자료를 재생하는 로컬 기록 시험. 새로운 AI 호출은 하지 않는다. */
public final class WorkLedgerTest {
    static final Path ROOT=Path.of(System.getProperty("voc.root", ".")).toAbsolutePath();
    @FunctionalInterface interface Check { void run() throws Exception; }
    static final Map<String,Check> CASES=new LinkedHashMap<>();
    static void test(String name,Check check) {CASES.put(name,check);}
    static Path scratch() throws Exception { return Files.createTempDirectory(Path.of(System.getenv("TMPDIR")),"voc-work-test-"); }
    static Path runFixture() throws Exception {
        return runFixture(1);
    }
    static Path runFixture(int n) throws Exception {
        Path dir=scratch(); Path source=ROOT.resolve("tools/voc-intake/test/fixtures/intake-runner-001/live-run-"+n);
        for(String name:new String[]{"manifest.json","input.json","response.json"}) Files.copy(source.resolve(name),dir.resolve(name));
        return dir;
    }
    static void require(boolean ok,String message) { if(!ok) throw new AssertionError(message); }
    static JsonObject read(Path file) throws Exception { return VocIntake.parseObject(Files.readString(file)); }
    static void rejected(Check check) throws Exception {
        try {check.run();} catch(IllegalArgumentException expected) {return;}
        throw new AssertionError("거부해야 할 자료를 저장했습니다.");
    }
    static long recordCount(Path store) throws Exception {
        try(var files=Files.list(store)) {return files.filter(p->p.getFileName().toString().startsWith("voc-") && p.toString().endsWith(".json")).count();}
    }
    static void badManifest(java.util.function.Consumer<JsonObject> mutate) throws Exception {
        Path run=runFixture(), store=scratch(); JsonObject m=read(run.resolve("manifest.json")); mutate.accept(m);
        Files.writeString(run.resolve("manifest.json"),m.toString()); rejected(()->WorkLedger.assign(run,store));
        require(recordCount(store)==0,"잘못된 실행에서 담당 업무 생성 금지");
    }
    static void badRecord(java.util.function.Consumer<JsonObject> mutate) throws Exception {
        Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store); JsonObject record=read(file); mutate.accept(record);
        Files.writeString(file,record.toString()); String before=Files.readString(file);
        rejected(()->WorkLedger.assign(run,store)); require(Files.readString(file).equals(before),"손상·지원 범위 밖 상태를 자동 덮어쓰지 않음");
    }
    static void firstCase() throws Exception {
        Path file=WorkLedger.assign(runFixture(),scratch());
        require(Files.isRegularFile(file),"업무 기록 파일 생성");
        JsonObject record=read(file);
        require(record.getAsJsonArray("works").size()==1,"주문 담당 업무 한 건 생성");
        require(record.getAsJsonObject("source").get("record_id").getAsString().equals("VOC-TEST-001"),"외부 원접수 연결");
        require(record.get("inquiry_id").getAsString().startsWith("VOC-"),"내부 VOC 식별번호 생성");
        require(!record.get("inquiry_id").getAsString().equals("VOC-TEST-001"),"외부 번호와 내부 번호 구분");
        JsonObject work=record.getAsJsonArray("works").get(0).getAsJsonObject();
        require(work.get("assigned_team").getAsString().equals("ORDER_OPERATIONS"),"담당 팀 배정 기록");
        require(work.get("acceptance_status").getAsString().equals("PENDING"),"인수를 자동 완료하지 않음");
        require(work.get("responsible_role").getAsString().equals("VOC_INTAKE"),"인수 전 기존 책임 유지");
    }
    static void register() {
        test("cli.help",()->{
            var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
            int code=WorkLedger.cli(new String[]{"--help"},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code==0 && out.toString().contains("사용법") && err.size()==0,"사용법 제공");
        });
        test("cli.writes-and-shows-without-ai",()->{
            var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();Path store=scratch();
            int code=WorkLedger.cli(new String[]{"--run-dir",runFixture().toString(),"--store-dir",store.toString()},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code==0 && err.size()==0,"실제 기록 명령 성공");
            String line=out.toString().lines().filter(s->s.startsWith("WORK_RECORD=")).findFirst().orElseThrow();Path file=Path.of(line.substring("WORK_RECORD=".length()));
            out.reset();code=WorkLedger.cli(new String[]{"--show",file.toString()},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code==0 && VocIntake.parseObject(out.toString()).equals(read(file)),"AI 없이 저장한 기록 그대로 조회");
        });
        test("cli.cannot-auto-accept-work",()->{
            var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
            int code=WorkLedger.cli(new String[]{"--accept","yes"},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code!=0 && out.size()==0 && err.size()>0,"인수·권한 자동 승인 명령 없음");
        });
        test("cli.missing-run-is-error",()->{
            var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
            require(WorkLedger.cli(new String[]{},new java.io.PrintStream(out),new java.io.PrintStream(err))!=0 && err.size()>0,"불명확한 실행 금지");
        });
        test("cli.show-and-write-cannot-mix",()->{
            var out=new java.io.ByteArrayOutputStream();var err=new java.io.ByteArrayOutputStream();
            int code=WorkLedger.cli(new String[]{"--show","record.json","--run-dir",runFixture().toString()},new java.io.PrintStream(out),new java.io.PrintStream(err));
            require(code!=0 && out.size()==0,"조회 명령이 쓰기로 확대되지 않음");
        });
        test("parallel.same-source-keeps-one-work-and-both-evidence",()->{
            for(int round=0;round<8;round++) {
                Path store=scratch(),a=runFixture(1),b=runFixture(2); var start=new java.util.concurrent.CyclicBarrier(8);
                var pool=java.util.concurrent.Executors.newFixedThreadPool(8);
                try {
                    List<java.util.concurrent.Future<Path>> futures=new ArrayList<>();
                    for(int n=0;n<8;n++) {final Path run=n%2==0?a:b; futures.add(pool.submit(()->{start.await();return WorkLedger.assign(run,store);}));}
                    Set<Path> files=new HashSet<>(); for(var future:futures) files.add(future.get(15,java.util.concurrent.TimeUnit.SECONDS));
                    require(files.size()==1 && recordCount(store)==1,"동시 반영도 원접수 하나"); JsonObject record=read(files.iterator().next());
                    require(record.getAsJsonArray("works").size()==1,"동시 담당 업무 중복 금지");
                    require(record.getAsJsonArray("proposal_evidence").size()==2 && record.getAsJsonArray("history").size()==2,"동시 반영에서 근거 유실 금지");
                } finally {pool.shutdownNow();}
            }
        });
        test("integrity.unknown-team-in-existing-record-blocked",()->badRecord(r->r.getAsJsonArray("works").get(0).getAsJsonObject().addProperty("assigned_team","ADMIN")));
        test("integrity.changed-root-responsibility-blocked",()->badRecord(r->r.addProperty("responsible_role","NONE")));
        test("integrity.advanced-work-not-reset",()->badRecord(r->r.getAsJsonArray("works").get(0).getAsJsonObject().addProperty("acceptance_status","ACCEPTED")));
        test("integrity.wrong-parent-link-blocked",()->badRecord(r->r.getAsJsonArray("works").get(0).getAsJsonObject().addProperty("inquiry_id","OTHER")));
        test("integrity.duplicate-work-id-blocked",()->badRecord(r->r.getAsJsonArray("works").add(r.getAsJsonArray("works").get(0).deepCopy())));
        test("integrity.source-reference-mismatch-blocked",()->badRecord(r->r.getAsJsonObject("source").addProperty("record_id","OTHER")));
        test("integrity.corrupt-json-not-overwritten",()->{
            Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store); Files.writeString(file,"{");
            rejected(()->WorkLedger.assign(run,store));require(Files.readString(file).equals("{"),"손상 기록을 새 기록으로 덮지 않음");
        });
        test("integrity.symlink-record-blocked",()->{
            Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store),target=scratch().resolve("outside.json");
            Files.move(file,target);Files.createSymbolicLink(file,target); String before=Files.readString(target);
            rejected(()->WorkLedger.assign(run,store));require(Files.readString(target).equals(before),"외부 연결 파일 쓰기 금지");
        });
        test("atomic.write-failure-keeps-original",()->{
            Path store=scratch(),file=WorkLedger.assign(runFixture(),store); String before=Files.readString(file);
            var perms=Files.getPosixFilePermissions(store); boolean failed=false;
            try {
                Files.setPosixFilePermissions(store,java.nio.file.attribute.PosixFilePermissions.fromString("r-x------"));
                try {WorkLedger.assign(runFixture(2),store);} catch(java.io.IOException expected) {failed=true;}
            } finally {Files.setPosixFilePermissions(store,perms);}
            require(failed && Files.readString(file).equals(before),"쓰기 실패에서 기존 장부와 근거 유지");
        });
        test("dedupe.same-run-does-not-create-or-rewrite-work",()->{
            Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store); String before=Files.readString(file);
            Path again=WorkLedger.assign(run,store);
            require(again.equals(file) && recordCount(store)==1,"같은 수신은 같은 원접수·업무로 연결");
            require(Files.readString(file).equals(before),"중복 반영으로 기록·업무 번호를 바꾸지 않음");
        });
        test("dedupe.new-run-same-source-links-evidence-not-new-work",()->{
            Path store=scratch(),file=WorkLedger.assign(runFixture(1),store); JsonObject before=read(file);
            Path again=WorkLedger.assign(runFixture(2),store); JsonObject after=read(again);
            require(file.equals(again) && recordCount(store)==1,"같은 원접수는 하나");
            require(before.get("works").equals(after.get("works")),"담당 업무를 중복 생성·초기화하지 않음");
            require(after.getAsJsonArray("proposal_evidence").size()==2,"별도 판단 실행 근거 연결");
            require(after.getAsJsonArray("history").size()==2,"기존 생성 이력 보존과 연결 이력 추가");
        });
        test("dedupe.changed-source-does-not-overwrite",()->{
            Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store); String before=Files.readString(file);
            JsonObject input=read(run.resolve("input.json")); input.addProperty("description","주문번호를 정정합니다.");
            Files.writeString(run.resolve("input.json"),input.toString()); rejected(()->WorkLedger.assign(run,store));
            require(recordCount(store)==1 && Files.readString(file).equals(before),"원문 변경은 자동 덮어쓰기 금지");
        });
        test("dedupe.changed-routing-does-not-reassign",()->{
            Path store=scratch(),file=WorkLedger.assign(runFixture(),store),run=runFixture(2); String before=Files.readString(file);
            JsonObject r=read(run.resolve("response.json")); r.getAsJsonArray("classifications").get(0).getAsJsonObject().addProperty("code","PAYMENT_ISSUE");
            r.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("team","PAYMENT_OPERATIONS"); Files.writeString(run.resolve("response.json"),r.toString());
            rejected(()->WorkLedger.assign(run,store)); require(recordCount(store)==1 && Files.readString(file).equals(before),"새 판단만으로 기존 담당 변경 금지");
        });
        test("dedupe.same-run-mutated-proposal-is-rejected",()->{
            Path run=runFixture(),store=scratch(),file=WorkLedger.assign(run,store); String before=Files.readString(file);
            JsonObject r=read(run.resolve("response.json")); r.getAsJsonArray("classifications").get(0).getAsJsonObject().addProperty("reason","기존 실행의 이유 변경");
            Files.writeString(run.resolve("response.json"),r.toString()); rejected(()->WorkLedger.assign(run,store));
            require(recordCount(store)==1 && Files.readString(file).equals(before),"동일 실행 근거를 사후 바꾸지 않음");
        });
        test("dedupe.same-order-different-inquiries-stay-separate",()->{
            Path store=scratch(),a=WorkLedger.assign(runFixture(),store),run=runFixture(2);
            for(String name:List.of("input.json","response.json","manifest.json")) {
                JsonObject o=read(run.resolve(name)); o.addProperty(name.equals("input.json")?"source_record_id":"voc_id","VOC-TEST-002"); Files.writeString(run.resolve(name),o.toString());
            }
            Path b=WorkLedger.assign(run,store); require(!a.equals(b) && recordCount(store)==2,"주문번호 일치만으로 문의 병합 금지");
        });
        test("dedupe.source-system-is-part-of-identity",()->{
            Path store=scratch(),a=WorkLedger.assign(runFixture(),store),run=runFixture(2); JsonObject input=read(run.resolve("input.json"));
            input.addProperty("source_system","another-synthetic-intake"); Files.writeString(run.resolve("input.json"),input.toString());
            Path b=WorkLedger.assign(run,store); require(!a.equals(b) && recordCount(store)==2,"외부 출처와 번호를 함께 식별");
        });
        test("work.creates-linked-assignment-pending-acceptance",WorkLedgerTest::firstCase);
        test("guard.failed-run",()->badManifest(m->m.addProperty("state","CALL_FAILED_OR_UNKNOWN")));
        test("guard.prepared-run",()->badManifest(m->m.addProperty("state","PREPARED")));
        test("guard.record-write-failed-run",()->badManifest(m->m.addProperty("state","RECORD_WRITE_FAILED")));
        test("guard.wrong-voc-id",()->badManifest(m->m.addProperty("voc_id","OTHER")));
        test("guard.missing-session",()->badManifest(m->m.remove("session_id")));
        test("guard.blank-session",()->badManifest(m->m.addProperty("session_id"," ")));
        test("guard.invalid-scope",()->badManifest(m->m.addProperty("scope","EXECUTE_ORDER")));
        test("guard.nonzero-cli-exit",()->badManifest(m->m.addProperty("client_exit_code",1)));
        test("guard.missing-response",()->{
            Path run=runFixture(),store=scratch(); Files.move(run.resolve("response.json"),run.resolve("response.saved"));
            boolean failed=false; try {WorkLedger.assign(run,store);} catch(Exception expected) {failed=true;}
            require(failed && recordCount(store)==0,"응답 없는 실행은 저장 금지");
        });
        test("guard.rechecks-response-team",()->{
            Path run=runFixture(),store=scratch(); JsonObject r=read(run.resolve("response.json"));
            r.getAsJsonArray("assignments").get(0).getAsJsonObject().addProperty("team","ADMIN");
            Files.writeString(run.resolve("response.json"),r.toString()); rejected(()->WorkLedger.assign(run,store));
            require(recordCount(store)==0,"검사 통과 표시만 믿으면 안 됨");
        });
        test("work.compound-inquiry-keeps-two-distinct-work-items",()->{
            Path run=runFixture(),store=scratch(); JsonObject r=read(run.resolve("response.json"));
            JsonObject c=new JsonObject(); c.addProperty("code","PAYMENT_ISSUE"); c.addProperty("reason","시험용 복합문의 분류");
            r.getAsJsonArray("classifications").add(c);
            JsonObject a=new JsonObject(); a.addProperty("team","PAYMENT_OPERATIONS"); a.addProperty("status","PROPOSED");
            r.getAsJsonArray("assignments").add(a); Files.writeString(run.resolve("response.json"),r.toString());
            JsonObject record=read(WorkLedger.assign(run,store)); JsonArray works=record.getAsJsonArray("works");
            require(works.size()==2,"원접수 아래 두 담당 영역 업무");
            require(!works.get(0).getAsJsonObject().get("work_id").equals(works.get(1).getAsJsonObject().get("work_id")),"별도 업무 식별번호");
            for(JsonElement e:works) require(e.getAsJsonObject().get("execution_status").getAsString().equals("NOT_STARTED"),"업무 생성은 조사 완료가 아님");
            require(record.get("resolution").isJsonNull(),"일부 배정으로 원접수 해결 금지");
        });
    }
    public static void main(String[] args) throws Exception {
        register(); int passed=0,failed=0;
        for(var item:CASES.entrySet()) {
            if(args.length>0 && !item.getKey().startsWith(args[0])) continue;
            try {item.getValue().run();passed++;System.out.println("PASS "+item.getKey());}
            catch(Throwable e) {failed++;System.out.println("FAIL "+item.getKey()+": "+e);}
        }
        System.out.println("RESULT passed="+passed+" failed="+failed);
        if(failed>0 || passed==0) throw new AssertionError("업무 기록 시험 실패 또는 미실행");
    }
}
