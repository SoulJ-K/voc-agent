import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.stream.Collectors;

/** Explicit host-only approval creates one fictional 25-Case batch; uncertainty never causes another POST. */
final class OperationsAdminSeeder {
    private OperationsAdminSeeder(){}
    private static final String FIELDS="Id,CaseNumber,Subject,Description,CreatedDate,SystemModstamp,LastModifiedDate,Origin,Status,OwnerId,IsClosed,Product__c,Order_Number__c,ContactId,SuppliedEmail";
    private static String text(JsonObject o,String k){return VocIntake.string(o,k);}
    private static JsonObject json(Object... values){return SalesforceTimesaleTransport.json(values);}
    private static void require(boolean ok,String why){VocIntake.require(ok,why);}
    private static JsonObject read(Path p)throws Exception{SalesforceConnection.safe(p);return VocIntake.parseObject(VocIntake.readSmall(p,4194304));}
    private static void once(Path p,JsonObject data)throws Exception{
        SalesforceConnection.safe(p);if(Files.exists(p,LinkOption.NOFOLLOW_LINKS)){require(read(p).equals(data),"원래 가상 문의 생성 범위와 다릅니다.");return;}
        try(var c=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){var bytes=java.nio.charset.StandardCharsets.UTF_8.encode(data.toString());while(bytes.hasRemaining())c.write(bytes);c.force(true);}Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));
    }
    private static JsonObject wrap(JsonArray rows){var o=new JsonObject();o.add("cases",rows);return o;}
    private static JsonArray sorted(JsonArray rows){
        var byId=new TreeMap<String,JsonObject>();for(var raw:rows){var row=raw.getAsJsonObject();String id=text(row,"Id");require(id.matches("500[A-Za-z0-9]{15}")&&!byId.containsKey(id),"전체 문의 식별자를 단일 확인해야 합니다.");var copy=new JsonObject();for(String f:FIELDS.split(","))if(row.has(f))copy.add(f,row.get(f).deepCopy());byId.put(id,copy);}var out=new JsonArray();for(var r:byId.values())out.add(r);return out;
    }
    private static JsonArray all(SalesforceTimesaleTransport.Transport wire,VisibilityFollowup.Step guard)throws Exception{
        guard.run();var rows=wire.query("SELECT "+FIELDS+" FROM Case LIMIT 2001",guard);guard.run();require(rows.size()<=2000,"전체 문의 원본 조회 범위를 초과했습니다.");return sorted(rows);
    }
    private static String quoted(String s){return "'"+s.replace("\\","\\\\").replace("'","\\'")+"'";}
    static JsonArray seed(JsonArray definitions,JsonObject validatedDrafts,Path baselineRoot,SalesforceTimesaleTransport.Transport wire,String org,String ownerId,String tag,String adminAccount,VisibilityFollowup.Step approval)throws Exception{
        Objects.requireNonNull(wire);Objects.requireNonNull(approval);approval.run();
        require(definitions!=null&&definitions.size()==25,"새로 승인한 가상 문의25건이 필요합니다.");require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D")&&ownerId.matches("005[A-Za-z0-9]{15}")&&tag.matches("[A-Za-z0-9_-]{4,48}")&&adminAccount.matches("staff-[A-Za-z0-9_-]+"),"고정 조직·소유자·발표 표식·관리자 계정 필요");
        var names=new LinkedHashMap<String,JsonObject>();var keys=new HashSet<String>();var subjects=new HashSet<String>();var bodies=new HashSet<String>();var records=new JsonArray();
        for(var raw:definitions){var d=raw.getAsJsonObject();String key=text(d,"key"),subject=text(d,"subject"),body=text(d,"body");require(new JsonPrimitive(true).equals(d.get("synthetic"))&&key.matches("[A-Za-z0-9_-]{1,40}")&&keys.add(key)&&!subject.isBlank()&&subjects.add(subject)&&!body.isBlank()&&body.length()<=4000&&bodies.add(body),"원문·제목·고유 표식이 있는 서로 다른 가상 문의25건 필요");String full="[VOC-ADMIN-"+tag+"] "+key+" · "+subject;require(full.length()<=255&&!full.contains("\n")&&!full.contains("\r"),"문의 제목은 한 줄255자 이내여야 합니다.");var r=json("Subject",full,"Description",body,"OwnerId",ownerId,"Status","New","Origin","Web");r.add("ContactId",JsonNull.INSTANCE);r.add("SuppliedEmail",JsonNull.INSTANCE);r.add("attributes",json("type","Case"));records.add(r);names.put(full,r);}
        require(validatedDrafts!=null&&validatedDrafts.has("cases")&&validatedDrafts.getAsJsonArray("cases").size()==25,"검증된 문의별 초안25건 필요");var draftKeys=new HashSet<String>();for(var raw:validatedDrafts.getAsJsonArray("cases")){var d=raw.getAsJsonObject();require(keys.contains(text(d,"key"))&&draftKeys.add(text(d,"key"))&&!text(d,"draft").isBlank(),"다른 문의 또는 누락·중복된 초안은 생성할 수 없습니다.");}
        Path root=VocInboxRunner.scratchPath(baselineRoot),ledger=root.resolve("admin-presentation-seed");SalesforceConnection.safe(ledger);Files.createDirectories(ledger);Files.setPosixFilePermissions(ledger,PosixFilePermissions.fromString("rwx------"));
        VisibilityFollowup.Step guard=()->{approval.run();require(!Files.exists(root.resolve("stop")),"가상 운영 문의 생성을 중지했습니다.");};
        try(var channel=FileChannel.open(ledger.resolve("seed.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);var lock=WorkLedger.acquire(channel)){
            require(lock.isValid(),"같은 발표 문의의 단일 생성 잠금 필요");guard.run();var organization=wire.organization(guard);require(SalesforceAdapter.sameId(text(organization,"Id"),org,"00D")&&text(organization,"OrganizationType").equals("Developer Edition")&&!NextAction.bool(organization,"IsSandbox"),"명시 승인한 voc 조직만 생성할 수 있습니다.");
            var scope=json("schema_version",1,"corpus_sha256",ReviewLedger.hash(definitions.toString()),"drafts_sha256",ReviewLedger.hash(validatedDrafts.toString()),"org_id",org,"owner_id",ownerId,"tag",tag,"admin_account",adminAccount,"count",25);once(ledger.resolve("binding.json"),scope);once(ledger.resolve("request.json"),wrap(records));
            Path before=ledger.resolve("before.json"),attempt=ledger.resolve("before-attempt.json");if(!Files.exists(before)){require(!Files.exists(attempt),"원래 문의 보관 없는 생성 시도는 재전송하지 않습니다.");once(before,wrap(all(wire,guard)));}var original=read(before).getAsJsonArray("cases");
            String query="SELECT "+FIELDS+" FROM Case WHERE Subject IN ("+names.keySet().stream().map(OperationsAdminSeeder::quoted).collect(Collectors.joining(","))+") LIMIT 26";
            if(!Files.exists(attempt)){
                require(all(wire,guard).equals(original),"기존 문의가 변경되어 생성을 보류합니다.");guard.run();require(wire.query(query,guard).isEmpty(),"새 생성 시도 기록이 없는 같은 표식의 문의가 있습니다.");guard.run();once(attempt,json("binding_sha256",ReviewLedger.hash(scope.toString()),"before_sha256",ReviewLedger.hash(wrap(original).toString()),"request_sha256",ReviewLedger.hash(wrap(records).toString())));
                try{wire.createCases(records.deepCopy(),guard);}catch(Exception uncertain){ /* Durable barrier remains: only independent readback is permitted. */ }
            }else require(read(attempt).equals(json("binding_sha256",ReviewLedger.hash(scope.toString()),"before_sha256",ReviewLedger.hash(wrap(original).toString()),"request_sha256",ReviewLedger.hash(wrap(records).toString()))),"원래 생성 시도 지문이 다릅니다.");
            guard.run();var created=wire.query(query,guard);guard.run();require(created.size()==25,"생성이 일부 성공했거나 미확인입니다. 같은 표식으로 재조회하며 추가 생성하지 않습니다.");var ids=new HashSet<String>();var seen=new HashSet<String>();var found=new HashMap<String,JsonObject>();for(var raw:created){var r=raw.getAsJsonObject();String name=text(r,"Subject"),id=text(r,"Id");var expected=names.get(name);require(expected!=null&&seen.add(name)&&id.matches("500[A-Za-z0-9]{15}")&&ids.add(id)&&!text(r,"CaseNumber").isBlank(),"새 문의25건의 원래 번호와 제목을 확인해야 합니다.");for(String f:List.of("Subject","Description","OwnerId","Status","Origin"))require(Objects.equals(r.get(f),expected.get(f)),"원문·소유자·상태·유입 채널이 요청과 다릅니다.");for(String f:List.of("ContactId","SuppliedEmail"))require(r.has(f)&&r.get(f).isJsonNull(),"실제 연락처 없는 가상 문의만 생성합니다.");found.put(name,r.deepCopy());}
            guard.run();var protectedRows=wire.query("SELECT "+FIELDS+" FROM Case WHERE Id NOT IN ("+ids.stream().sorted().map(OperationsAdminSeeder::quoted).collect(Collectors.joining(","))+") LIMIT 2001",guard);guard.run();require(protectedRows.size()<=2000&&sorted(protectedRows).equals(original),"기존 전체 문의의 식별자·원본 보존을 확인하지 못했습니다.");var result=new JsonArray();for(String name:names.keySet())result.add(found.get(name));once(ledger.resolve("verified.json"),wrap(result));guard.run();return result;
        }
    }
}
