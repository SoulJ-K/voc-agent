import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Separate display-only trust boundary. Never imports Cases into the work engine. */
final class SalesforceCaseCatalog {
    // Display snapshot grace only; this is not a guarantee that every external CLI query finishes.
    static final long FREEZE_TIMEOUT_MILLIS=30000;
    @FunctionalInterface interface Query { JsonObject read(String soql) throws Exception; }
    private static final Map<Path,SalesforceCaseCatalog> SHARED=new ConcurrentHashMap<>();
    private static final ExecutorService READS=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"salesforce-catalog-read");t.setDaemon(true);return t;});
    private final Path root,cache;
    private final Query query;
    private final Clock clock;
    private final Executor executor;
    private final String org;
    private JsonArray records=new JsonArray();
    private Instant success,attempt,next=Instant.MIN;
    private boolean refreshing,verified,frozen;
    private CompletableFuture<Void> refreshStopped=CompletableFuture.completedFuture(null);
    private String error="";

    static void invalidate(Path root) {
        var catalog=SHARED.get(root.toAbsolutePath().normalize());
        if(catalog!=null)synchronized(catalog){catalog.next=Instant.MIN;catalog.verified=false;}
    }

    /** Explicit round freeze only; ordinary portal close must not freeze other staff members' shared catalog. */
    static void freezeAndAwait(Path root,long timeoutMillis)throws InterruptedException {
        var catalog=SHARED.get(root.toAbsolutePath().normalize());if(catalog!=null)catalog.freezeAndAwait(timeoutMillis);
    }
    void freezeAndAwait(long timeoutMillis)throws InterruptedException {
        WorkerStop.unlocked(this);CompletableFuture<Void> pending;synchronized(this){frozen=true;pending=refreshStopped;}
        try{pending.get(timeoutMillis,TimeUnit.MILLISECONDS);}catch(TimeoutException|ExecutionException unfinished){throw new IllegalStateException("Salesforce 목록 조회 종료를 확인하지 못했습니다. 새 회차를 시작하지 않습니다.",unfinished);}
    }

    static SalesforceCaseCatalog fromHost(Path root) {
        if(!Boolean.getBoolean("voc.console.salesforce-catalog"))return null;
        VocIntake.require(System.getenv("VOC_APPROVED_ORG_ID")!=null,"전체 목록의 승인 조직 설정 필요");
        return SHARED.computeIfAbsent(root.toAbsolutePath().normalize(),p->new SalesforceCaseCatalog(p,
            soql->readCli(p,soql),Clock.systemUTC(),READS,SalesforceAdapter.APPROVED_ORG));
    }

    /** Trusted Java test seams; HTTP callers cannot choose a query, org or executable. */
    SalesforceCaseCatalog(Path directory,Query reader,Clock time,Executor work,String approvedOrg) {
        root=directory;cache=root.resolve("salesforce-catalog-cache.json");query=reader;clock=time;executor=work;org=approvedOrg;
        try {
            VocInboxRunner.noLinks(cache);
            if(Files.exists(cache,LinkOption.NOFOLLOW_LINKS)) {
                VocIntake.require(Files.size(cache)<=32*1024*1024,"목록 보관 크기 한도");
                var saved=JsonParser.parseString(Files.readString(cache)).getAsJsonObject();
                VocIntake.require(WorkLedger.integer(saved,"schema_version")==1&&saved.get("org_id").getAsString().equals(org),"목록 보관 조직 불일치");
                records=validate(saved.getAsJsonArray("records"));success=Instant.parse(saved.get("last_success_at").getAsString());
                VocIntake.require(!success.isAfter(clock.instant()),"목록 보관 시각 오류");
            }
        }catch(Exception invalid){records=new JsonArray();success=null;error="이전 목록 보관 자료를 확인하지 못했습니다.";}
    }

    synchronized JsonObject view() {
        Instant now=clock.instant();
        if(!frozen&&!refreshing&&!now.isBefore(next)) {
            refreshing=true;attempt=now;next=now.plusSeconds(60);
            var finished=new CompletableFuture<Void>();refreshStopped=finished;
            try{executor.execute(()->{try{refresh();}finally{finished.complete(null);}});}catch(RuntimeException rejected){refreshing=false;finished.complete(null);throw rejected;}
        }
        var out=new JsonObject();out.add("records",records.deepCopy());out.addProperty("count",records.size());
        out.addProperty("state",success==null?(refreshing?"LOADING":"FAILED"):
            verified&&error.isEmpty()&&now.isBefore(success.plusSeconds(300))?"CURRENT":"STALE");
        out.addProperty("refreshing",refreshing);out.addProperty("last_success_at",success==null?"":success.toString());
        out.addProperty("last_attempt_at",attempt==null?"":attempt.toString());out.addProperty("error",error);
        out.addProperty("refresh_seconds",300);return out;
    }
    private void guard() {
        VocInboxRunner.noLinks(root);
        VocIntake.require(Files.notExists(root.resolve("stop"),LinkOption.NOFOLLOW_LINKS),"조회 중지");
    }
    private JsonObject read(String soql) throws Exception {
        guard();var result=query.read(soql);guard();
        VocIntake.require(result.get("done").getAsBoolean(),"조회 페이지 미완료");
        return result;
    }
    private void organization() throws Exception {
        var rows=read("SELECT Id,OrganizationType,IsSandbox FROM Organization").getAsJsonArray("records");
        VocIntake.require(rows.size()==1,"조회 조직 확인 필요");var row=rows.get(0).getAsJsonObject();
        VocIntake.require(SalesforceAdapter.sameId(row.get("Id").getAsString(),org,"00D")&&
            row.get("OrganizationType").getAsString().equals("Developer Edition")&&!row.get("IsSandbox").getAsBoolean(),"승인 개발 조직 불일치");
    }
    private int count() throws Exception {return read("SELECT COUNT() FROM Case").get("totalSize").getAsInt();}
    private JsonArray snapshot() throws Exception {
        organization();int expected=count();var all=new JsonArray();String last="";
        while(true) {
            String where=last.isEmpty()?"":" WHERE Id > '"+last+"'";
            var page=read("SELECT Id,CaseNumber,Subject,Description,Status,Priority,CreatedDate FROM Case"+where+" ORDER BY Id LIMIT 200");
            var rows=page.getAsJsonArray("records");
            VocIntake.require(rows.size()<=200&&page.get("totalSize").getAsInt()==rows.size(),"조회 페이지 누락 또는 제한");
            for(var raw:rows) {
                var row=raw.getAsJsonObject();String id=row.get("Id").getAsString();SalesforceAdapter.identity(id,"500");
                VocIntake.require(id.compareTo(last)>0,"목록 순서 또는 중복 오류");last=id;all.add(row);
            }
            VocIntake.require(all.size()<=expected,"조회 도중 목록 변경");
            if(rows.size()<200)break;
        }
        organization();VocIntake.require(all.size()==expected&&count()==expected,"전체 조회 건수 불일치");
        return validate(all);
    }
    private static JsonArray validate(JsonArray input) {
        var out=new JsonArray();var ids=new HashSet<String>();var numbers=new HashSet<String>();
        for(var raw:input) {
            var row=raw.getAsJsonObject();var clean=new JsonObject();
            VocIntake.require(ids.add(SalesforceAdapter.identity(row.get("Id").getAsString(),"500"))&&
                row.get("CaseNumber").getAsString().matches("[0-9]+")&&numbers.add(row.get("CaseNumber").getAsString()),"목록 식별자 중복 또는 누락");
            for(String field:List.of("Id","CaseNumber","Subject","Description","Status","Priority","CreatedDate")) {
                var value=row.get(field);
                VocIntake.require(value!=null&&(value.isJsonNull()||value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString()),"원문 필드 누락 또는 형식 오류");
                clean.add(field,value.deepCopy());
            }
            out.add(clean);
        }
        return out;
    }
    private void refresh() {
        try {
            var fresh=snapshot();Instant at=clock.instant();var saved=new JsonObject();saved.addProperty("schema_version",1);
            saved.addProperty("org_id",org);saved.addProperty("last_success_at",at.toString());saved.add("records",fresh);
            guard();VocInboxRunner.noLinks(cache);
            Path pending=Files.createTempFile(root,".catalog-",".json");
            try {
                Files.setPosixFilePermissions(pending,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                String content=VocIntake.JSON.toJson(saved);
                VocIntake.require(content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=32*1024*1024,"목록 보관 크기 한도");
                Files.writeString(pending,content);guard();
                Files.move(pending,cache,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }finally{Files.deleteIfExists(pending);}
            synchronized(this){records=fresh;success=at;verified=true;error="";next=at.plusSeconds(300);}
        }catch(Exception unavailable){synchronized(this){error="Salesforce 전체 목록 조회 실패. 마지막 성공 목록은 보존됩니다.";next=clock.instant().plusSeconds(60);}}
        finally{synchronized(this){refreshing=false;}}
    }
    private static JsonObject readCli(Path root,String soql) throws Exception {
        Path output=Files.createTempFile(root,".catalog-read-",".json");
        try {
            var builder=new ProcessBuilder("/usr/local/bin/sf","data","query","--target-org","voc","--json","--query",soql);
            builder.environment().put("SF_ORG_MAX_QUERY_LIMIT","2000");
            var process=builder.redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if(!process.waitFor(40,TimeUnit.SECONDS)){process.destroyForcibly();throw new IllegalStateException("조회 시간 초과");}
            VocIntake.require(process.exitValue()==0&&Files.size(output)<=32*1024*1024,"조회 실패 또는 응답 한도");
            var envelope=JsonParser.parseString(Files.readString(output)).getAsJsonObject();
            VocIntake.require(envelope.get("status").getAsInt()==0,"조회 응답 오류");return envelope.getAsJsonObject("result");
        }finally{Files.deleteIfExists(output);}
    }
}
