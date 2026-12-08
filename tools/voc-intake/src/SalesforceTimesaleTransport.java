import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** One explicitly approved fictional 100-Case campaign. CRM originals precede local ingestion. */
final class SalesforceTimesaleTransport implements AutoCloseable {
    interface Transport {
        JsonObject organization(VisibilityFollowup.Step guard)throws Exception;
        JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception;
        void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception;
        void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception;
        default void createComments(JsonArray records,VisibilityFollowup.Step guard)throws Exception {for(var raw:records){guard.run();var payload=raw.getAsJsonObject().deepCopy();payload.remove("attributes");createComment(payload,guard);}}
        default void deleteCases(List<String> caseIds,VisibilityFollowup.Step guard)throws Exception {throw new IllegalArgumentException("시험 문의 삭제 전용 연결이 필요합니다.");}
        default JsonArray queryAll(String soql,VisibilityFollowup.Step guard)throws Exception {throw new IllegalArgumentException("삭제 결과 독립 조회 연결이 필요합니다.");}
    }
    private static final Set<String> FIELDS=Set.of("schema_version","approval_id","run_id","trial_tag","org_id","owner_id","status","origin","valid_from","expires_at","approved_synthetic","notifications_checked","allow_case_create","allow_case_read","allow_public_comment","allow_result_comment","max_cases","campaign_id","product_values","corpus_sha256");
    private static final String CASE_FIELDS="Id,CaseNumber,Subject,Description,CreatedDate,SystemModstamp,LastModifiedDate,Origin,Status,OwnerId,IsClosed,Product__c,Order_Number__c,ContactId,SuppliedEmail";
    private final Path root,policyFile,seeds,replies;
    private final JsonObject policy;
    private final String policyHash;
    private final Transport transport;
    private final VisibilityFollowup.Step parentGuard;
    private final FileChannel leaseChannel;
    private final java.nio.channels.FileLock lease;
    private volatile boolean closed;
    private String startedAt="",lastError="";
    static SalesforceTimesaleTransport openLive(Path root,Path policyFile)throws Exception {
        return openLive(root,policyFile,()->{});
    }
    static Transport replyLive(String org){VocIntake.require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D"),"승인된 voc 조직의 답변 연결만 허용합니다.");return new LiveHandle(org);}
    static Transport resetLive(String org){VocIntake.require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D"),"승인된 voc 조직만 정리할 수 있습니다.");return new LiveHandle(org);}
    static SalesforceTimesaleTransport openLive(Path root,Path policyFile,VisibilityFollowup.Step parentGuard)throws Exception {
        parentGuard.run();var policy=read(policyFile);String org=text(policy,"org_id");VocIntake.require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D"),"기존 호스트가 승인한 voc 조직과 다릅니다.");return new SalesforceTimesaleTransport(root,policyFile,new LiveHandle(org),parentGuard);
    }
    SalesforceTimesaleTransport(Path directory,Path approval,Transport injected)throws Exception {
        this(directory,approval,injected,()->{});
    }
    SalesforceTimesaleTransport(Path directory,Path approval,Transport injected,VisibilityFollowup.Step inheritedGuard)throws Exception {
        parentGuard=Objects.requireNonNull(inheritedGuard);parentGuard.run();
        root=VocInboxRunner.scratchPath(directory);policyFile=approval.toAbsolutePath().normalize();SalesforceConnection.safe(policyFile);
        VocIntake.require(Files.isRegularFile(policyFile,LinkOption.NOFOLLOW_LINKS)&&Files.getPosixFilePermissions(policyFile).equals(PosixFilePermissions.fromString("rw-------")),"Salesforce 가상 행사 승인 파일의 소유자 전용 권한이 필요합니다.");
        policy=read(policyFile);policyHash=hash(policy);VocIntake.require(policy.keySet().equals(FIELDS),"Salesforce 행사 승인 항목이 다릅니다.");
        VocIntake.require(integer(policy,"schema_version")==1&&integer(policy,"max_cases")==100,"이번 승인은 가상 문의 100건으로 한정합니다.");
        for(String key:List.of("approved_synthetic","notifications_checked","allow_case_create","allow_case_read","allow_public_comment","allow_result_comment"))VocIntake.require(NextAction.bool(policy,key),"가상 문의 등록·공개 답변·결과 기록의 명시적 승인과 알림 확인이 필요합니다.");
        uuid(text(policy,"approval_id"));uuid(text(policy,"run_id"));VocIntake.require(text(policy,"trial_tag").matches("FASHION-TRIAL-[A-Z0-9]{8,32}")&&text(policy,"campaign_id").equals("TS-WINTER"),"승인한 가상 행사 표식이 필요합니다.");
        VocIntake.require(text(policy,"org_id").matches("00D[A-Za-z0-9]{12}(?:[A-Za-z0-9]{3})?")&&text(policy,"owner_id").matches("005[A-Za-z0-9]{15}"),"승인한 조직과 문의 소유자가 필요합니다.");
        VocIntake.require(!text(policy,"status").isBlank()&&!text(policy,"origin").isBlank(),"승인한 접수 상태와 채널이 필요합니다.");
        var products=policy.getAsJsonObject("product_values");VocIntake.require(products!=null&&products.keySet().equals(Set.of("TS-KNIT","TS-DENIM")),"행사 두 상품의 Salesforce 연결이 필요합니다.");
        for(String key:products.keySet())VocIntake.require(!text(products,key).isBlank()&&text(products,key).length()<=120,"상품 연결 값 범위 오류");
        VocIntake.require(corpusDigest(TimesaleCorpus.reports()).equals(text(policy,"corpus_sha256")),"승인한 100개 가상 문의 원문과 다릅니다.");
        Instant from=Instant.parse(text(policy,"valid_from")),end=Instant.parse(text(policy,"expires_at"));VocIntake.require(end.isAfter(from)&&!end.isAfter(from.plus(Duration.ofHours(48))),"가상 행사 승인 기간은 최대 48시간입니다.");
        transport=Objects.requireNonNull(injected);seeds=root.resolve("salesforce-timesale/seeds");replies=root.resolve("salesforce-timesale/replies");Files.createDirectories(seeds);Files.createDirectories(replies);check();
        Path started=root.resolve("salesforce-timesale/started.json");if(Files.exists(started)){var saved=read(started);VocIntake.require(runId().equals(text(saved,"run_id"))&&policyHash.equals(text(saved,"policy_sha256")),"시연 시작 기록과 현재 승인이 다릅니다.");startedAt=text(saved,"started_at");Instant.parse(startedAt);}
        Path lock=policyFile.resolveSibling(policyFile.getFileName()+".lock");SalesforceConnection.safe(lock);leaseChannel=FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);java.nio.channels.FileLock acquired;
        try{acquired=leaseChannel.tryLock();}catch(Exception busy){leaseChannel.close();throw new IllegalArgumentException("같은 Salesforce 행사 승인을 다른 실행이 사용 중입니다.");}
        if(acquired==null){leaseChannel.close();throw new IllegalArgumentException("같은 Salesforce 행사 승인을 다른 실행이 사용 중입니다.");}lease=acquired;Files.setPosixFilePermissions(lock,PosixFilePermissions.fromString("rw-------"));
    }
    private static JsonObject read(Path p)throws Exception {SalesforceConnection.safe(p);return VocIntake.parseObject(VocIntake.readSmall(p,131072));}
    private static String text(JsonObject o,String key){return VocIntake.string(o,key);}
    static JsonObject json(Object... values){VocIntake.require(values.length%2==0,"JSON 항목은 이름과 값 쌍이어야 합니다.");var out=new JsonObject();for(int i=0;i<values.length;i+=2){String key=(String)values[i];Object value=values[i+1];if(value instanceof Boolean b)out.addProperty(key,b);else if(value instanceof Number n)out.addProperty(key,n);else if(value==null)out.add(key,JsonNull.INSTANCE);else out.addProperty(key,value.toString());}return out;}
    private static String hash(JsonObject o){return ReviewLedger.hash(o.toString());}
    private static int integer(JsonObject o,String key){return Math.toIntExact(WorkLedger.integer(o,key));}
    private static void uuid(String id){VocIntake.require(UUID.fromString(id).toString().equals(id),"고유 요청 식별자가 필요합니다.");}
    static String productFor(int index,String body){return body.contains("니트")?"TS-KNIT":body.contains("데님")||body.contains("바지")?"TS-DENIM":index%2==0?"TS-KNIT":"TS-DENIM";}
    static String corpusDigest(List<String> reports){var array=new JsonArray();for(int i=0;i<reports.size();i++)array.add(json("index",i,"body",reports.get(i),"product_id",productFor(i,reports.get(i))));return ReviewLedger.hash(array.toString());}
    String runId(){return text(policy,"run_id");}
    String trialTag(){return text(policy,"trial_tag");}
    private void check()throws Exception {
        parentGuard.run();
        VocIntake.require(!closed&&!Files.exists(root.resolve("stop"))&&!Files.exists(policyFile.resolveSibling(policyFile.getFileName()+".stop")),"Salesforce 행사 실행이 중지됐습니다.");
        SalesforceConnection.safe(policyFile);VocIntake.require(Files.isRegularFile(policyFile,LinkOption.NOFOLLOW_LINKS)&&Files.getPosixFilePermissions(policyFile).equals(PosixFilePermissions.fromString("rw-------"))&&hash(read(policyFile)).equals(policyHash),"Salesforce 행사 승인이 변경·회수됐습니다.");
        Instant now=Instant.now();VocIntake.require(!now.isBefore(Instant.parse(text(policy,"valid_from")))&&now.isBefore(Instant.parse(text(policy,"expires_at"))),"Salesforce 행사 승인 기간이 아닙니다.");
    }
    private void checkOrg()throws Exception {check();var org=transport.organization(this::check);check();VocIntake.require(SalesforceAdapter.sameId(text(org,"Id"),text(policy,"org_id"),"00D")&&text(org,"OrganizationType").equals("Developer Edition")&&!NextAction.bool(org,"IsSandbox"),"승인된 voc 개발 조직과 다릅니다.");}
    private static void writeOnce(Path file,JsonObject value)throws Exception {SalesforceConnection.safe(file);try(var channel=FileChannel.open(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){ByteBuffer bytes=StandardCharsets.UTF_8.encode(value+"\n");while(bytes.hasRemaining())channel.write(bytes);channel.force(true);}Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));}
    private static void sameOrCreate(Path file,JsonObject value)throws Exception {if(Files.exists(file,LinkOption.NOFOLLOW_LINKS))VocIntake.require(read(file).equals(value),"원래 Salesforce 요청 결속과 다릅니다.");else writeOnce(file,value);}
    private String subject(int index){return "["+trialTag()+"] TS-"+String.format(Locale.ROOT,"%03d",index+1)+" · 타임세일 문의";}
    private Path seedDirectory(int index)throws Exception {VocIntake.require(index>=0&&index<100,"승인한 문의 100건 범위를 벗어났습니다.");Path p=seeds.resolve(String.format(Locale.ROOT,"%03d",index));SalesforceConnection.safe(p);Files.createDirectories(p);return p;}
    private JsonObject seedBinding(int index,String body,String product){VocIntake.require(body.equals(TimesaleCorpus.reports().get(index))&&productFor(index,body).equals(product),"승인한 원문과 상품 연결이 다릅니다.");return json("run_id",runId(),"index",index,"subject",subject(index),"body",body,"product_id",product,"policy_sha256",policyHash);}
    private JsonObject payload(JsonObject binding){var p=json("Subject",text(binding,"subject"),"Description",text(binding,"body"),"OwnerId",text(policy,"owner_id"),"Status",text(policy,"status"),"Origin",text(policy,"origin"),"Product__c",text(policy.getAsJsonObject("product_values"),text(binding,"product_id")));p.add("ContactId",JsonNull.INSTANCE);p.add("SuppliedEmail",JsonNull.INSTANCE);return p;}
    private JsonArray findSubjects(List<String> subjects)throws Exception {String joined=subjects.stream().map(s->"'"+s+"'").collect(java.util.stream.Collectors.joining(","));check();var rows=transport.query("SELECT "+CASE_FIELDS+" FROM Case WHERE Subject IN ("+joined+") LIMIT 101",this::check);check();return rows;}
    private JsonObject verifyCase(JsonObject row,JsonObject binding){
        VocIntake.require(text(row,"Id").matches("500[A-Za-z0-9]{15}")&&!text(row,"CaseNumber").isBlank(),"원래 Salesforce 문의 식별자가 필요합니다.");
        for(String f:List.of("Subject","Description","OwnerId","Status","Origin","Product__c"))VocIntake.require(row.get(f)!=null&&row.get(f).equals(payload(binding).get(f)),"Salesforce 원문·상품·소유자·접수 상태가 등록 요청과 다릅니다.");
        VocIntake.require(!NextAction.bool(row,"IsClosed")&&row.has("ContactId")&&row.has("SuppliedEmail")&&row.has("Order_Number__c")&&nullOrBlank(row,"ContactId")&&nullOrBlank(row,"SuppliedEmail")&&nullOrBlank(row,"Order_Number__c"),"실제 연락처·이메일·주문에 연결되거나 종결된 문의는 처리하지 않습니다.");
        SalesforceAutoIntake.created(row);return row.deepCopy();
    }
    private static boolean nullOrBlank(JsonObject row,String key){return !row.has(key)||row.get(key).isJsonNull()||row.get(key).getAsString().isBlank();}
    synchronized JsonArray seedBatch(int from,int count,List<String> reports)throws Exception {
        check();VocIntake.require(reports.equals(TimesaleCorpus.reports())&&count>=1&&count<=10&&from>=0&&from+count<=100,"승인한 100개 원문 중 최대 10건씩만 접수합니다.");if(startedAt.isBlank()){startedAt=Instant.now().toString();writeOnce(root.resolve("salesforce-timesale/started.json"),json("run_id",runId(),"policy_sha256",policyHash,"started_at",startedAt));}checkOrg();
        var bindings=new ArrayList<JsonObject>();var dirs=new ArrayList<Path>();var names=new ArrayList<String>();
        for(int i=from;i<from+count;i++){var b=seedBinding(i,reports.get(i),productFor(i,reports.get(i)));Path d=seedDirectory(i);sameOrCreate(d.resolve("binding.json"),b);bindings.add(b);dirs.add(d);names.add(text(b,"subject"));}
        var found=findSubjects(names);var existing=new HashMap<String,JsonObject>();for(var raw:found){var row=raw.getAsJsonObject();String name=text(row,"Subject");VocIntake.require(names.contains(name)&&existing.put(name,row)==null,"같은 Salesforce 등록 표식이 중복됐습니다.");}
        var create=new JsonArray();
        for(int i=0;i<bindings.size();i++){var b=bindings.get(i);Path d=dirs.get(i),attempt=d.resolve("attempt.json");boolean tried=Files.exists(attempt,LinkOption.NOFOLLOW_LINKS);if(tried)VocIntake.require(read(attempt).equals(b),"원래 Salesforce 접수 시도와 다릅니다.");
            if(existing.containsKey(text(b,"subject"))){VocIntake.require(tried,"등록 시도 기록 없는 Salesforce 문의는 가져오지 않습니다.");continue;}
            if(!tried){sameOrCreate(d.resolve("request.json"),payload(b));check();writeOnce(attempt,b);var record=payload(b);record.add("attributes",json("type","Case"));create.add(record);}
        }
        if(!create.isEmpty()){checkOrg();try{transport.createCases(create,this::check);}catch(Exception unknown){lastError="Salesforce 접수 응답 미확인 · 원래 표식으로 재조회합니다.";}check();}
        found=findSubjects(names);existing.clear();for(var raw:found){var row=raw.getAsJsonObject();String name=text(row,"Subject");VocIntake.require(names.contains(name)&&existing.put(name,row)==null,"같은 Salesforce 등록 표식이 중복됐습니다.");}
        var verified=new JsonArray();for(int i=0;i<bindings.size();i++){var b=bindings.get(i);var row=existing.get(text(b,"subject"));VocIntake.require(row!=null,"Salesforce 등록 결과가 미확인입니다. 같은 시도를 재조회하며 다시 등록하지 않습니다.");var original=verifyCase(row,b);Path file=dirs.get(i).resolve("verified.json");if(Files.exists(file))VocIntake.require(text(read(file),"Id").equals(text(original,"Id")),"이전 Salesforce 문의 식별자가 달라졌습니다.");WorkLifecycle.persist(file,original);verified.add(original);}
        lastError="";return verified;
    }
    synchronized JsonObject seedOne(int index,String body,String product)throws Exception {seedBinding(index,body,product);return seedBatch(index,1,TimesaleCorpus.reports()).get(0).getAsJsonObject();}
    synchronized JsonArray query(String soql)throws Exception {check();VocIntake.require(soql!=null&&soql.startsWith("SELECT ")&&soql.contains(" FROM Case WHERE ")&&soql.contains(trialTag())&&!soql.contains(";")&&!soql.contains("\n"),"승인한 행사 표식의 기존 수집 조회만 허용합니다.");checkOrg();
        var allowed=new HashMap<String,JsonObject>();try(var paths=Files.list(seeds)){for(var d:paths.toList())if(Files.isRegularFile(d.resolve("verified.json"))){var b=read(d.resolve("binding.json"));VocIntake.require(Files.isRegularFile(d.resolve("attempt.json"))&&read(d.resolve("attempt.json")).equals(b),"수집 전 Salesforce 생성 시도 기록이 필요합니다.");var original=read(d.resolve("verified.json"));VocIntake.require(allowed.put(text(original,"Id"),b)==null,"같은 Salesforce 문의의 등록 기록이 중복됐습니다.");}}
        var current=transport.query("SELECT "+CASE_FIELDS+" FROM Case WHERE Subject LIKE '["+trialTag()+"] %' LIMIT 101",this::check);VocIntake.require(current.size()<=100,"승인한 100건보다 많은 행사 문의가 있습니다.");var seen=new HashSet<String>();for(var raw:current){var row=raw.getAsJsonObject();String id=text(row,"Id");var b=allowed.get(id);VocIntake.require(b!=null&&seen.add(id),"현재 실행의 생성·재조회 기록이 없는 문의는 수집하지 않습니다.");verifyCase(row,b);}
        var rows=transport.query(soql,this::check);check();for(var raw:rows)VocIntake.require(seen.contains(text(raw.getAsJsonObject(),"Id")),"승인 범위 밖의 Salesforce 문의가 조회됐습니다.");return rows;}
    synchronized JsonObject view()throws Exception {check();int delivered=0;try(var paths=Files.list(seeds)){for(var p:paths.toList())if(Files.isRegularFile(p.resolve("verified.json")))delivered++;}return json("run_id",runId(),"trial_tag",trialTag(),"started",!startedAt.isBlank(),"running",!startedAt.isBlank()&&delivered<100&&lastError.isBlank(),"delivered",delivered,"total",100,"started_at",startedAt,"last_error",lastError);}
    private JsonObject boundCase(String caseId)throws Exception {VocIntake.require(caseId.matches("500[A-Za-z0-9]{15}"),"원래 Salesforce 문의 식별자가 필요합니다.");try(var paths=Files.list(seeds)){for(var d:paths.toList()){Path verified=d.resolve("verified.json");if(Files.isRegularFile(verified)&&caseId.equals(text(read(verified),"Id"))){var binding=read(d.resolve("binding.json"));VocIntake.require(Files.isRegularFile(d.resolve("attempt.json"))&&read(d.resolve("attempt.json")).equals(binding),"원래 Salesforce 생성 시도 기록이 필요합니다.");VocIntake.require(text(binding,"run_id").equals(runId())&&text(binding,"policy_sha256").equals(policyHash),"다른 실행의 문의입니다.");var found=findSubjects(List.of(text(binding,"subject")));VocIntake.require(found.size()==1,"원래 Salesforce 문의를 확인하지 못했습니다.");var original=verifyCase(found.get(0).getAsJsonObject(),binding);VocIntake.require(caseId.equals(text(original,"Id")),"다른 Salesforce 문의로 바뀌었습니다.");return binding;}}}throw new IllegalArgumentException("이번 승인으로 등록·확인한 Salesforce 문의가 아닙니다.");}
    private JsonArray comments(String caseId)throws Exception {check();var rows=transport.query("SELECT Id,ParentId,CommentBody,IsPublished FROM CaseComment WHERE ParentId = '"+caseId+"' LIMIT 101",this::check);check();VocIntake.require(rows.size()<=100,"같은 문의의 댓글 범위를 확인해 주세요.");return rows;}
    private static Instant ruleDeadline(JsonObject proof){
        if(!proof.has("rule_ends_at"))return null; // Previously frozen receipts keep their original proof format.
        var value=proof.get("rule_ends_at");
        VocIntake.require(value!=null&&value.isJsonPrimitive()&&value.getAsJsonPrimitive().isString(),"승인 규칙의 종료 시각을 확인해 주세요.");
        return Instant.parse(value.getAsString());
    }
    private void postingAllowed(Collection<JsonObject> proofs)throws Exception {
        check();Instant now=Instant.now();for(var proof:proofs){Instant end=ruleDeadline(proof);VocIntake.require(end==null||now.isBefore(end),"승인 규칙의 적용 기간이 끝나 새 답변 등록을 보류합니다.");}
    }
    private JsonObject comment(Path directory,String name,JsonObject request,JsonObject proof)throws Exception {
        Path binding=directory.resolve(name+"-request.json"),attempt=directory.resolve(name+"-attempt.json"),receipt=directory.resolve(name+"-verified.json");sameOrCreate(binding,request);boolean tried=Files.exists(attempt,LinkOption.NOFOLLOW_LINKS);if(tried)VocIntake.require(read(attempt).equals(request),"원래 댓글 등록 시도와 다릅니다.");
        JsonObject found=matchingComment(comments(text(request,"ParentId")),request);
        if(found!=null){VocIntake.require(tried,"이 실행에서 등록한 댓글인지 확인하지 못했습니다.");WorkLifecycle.persist(receipt,found);return found;}
        if(!tried){postingAllowed(List.of(proof));writeOnce(attempt,request);try{transport.createComment(request,()->postingAllowed(List.of(proof)));}catch(Exception unknown){lastError="Salesforce 댓글 등록 응답 미확인 · 중복 송신 없이 재조회합니다.";}check();found=matchingComment(comments(text(request,"ParentId")),request);}
        VocIntake.require(found!=null,"원래 문의의 댓글 등록 결과를 확인하지 못했습니다. 같은 요청으로 재조회하며 다시 보내지 않습니다.");WorkLifecycle.persist(receipt,found);return found;
    }
    private static JsonObject matchingComment(JsonArray rows,JsonObject request){JsonObject found=null;for(var raw:rows){var row=raw.getAsJsonObject();if(!Objects.equals(row.get("CommentBody"),request.get("CommentBody")))continue;VocIntake.require(Objects.equals(row.get("ParentId"),request.get("ParentId"))&&Objects.equals(row.get("IsPublished"),request.get("IsPublished"))&&text(row,"Id").matches("00a[A-Za-z0-9]{15}"),"댓글의 원래 문의·공개 여부가 다릅니다.");VocIntake.require(found==null,"같은 본문의 Salesforce 댓글이 중복됐습니다.");found=row.deepCopy();}return found;}
    synchronized JsonObject publicReceipt(String caseId,String requestId,String body,JsonObject resolution)throws Exception {
        check();uuid(requestId);VocIntake.require(body!=null&&!body.isBlank()&&body.length()<=2000,"직원이 검토한 2000자 이내 답변이 필요합니다.");checkOrg();var binding=boundCase(caseId);
        VocIntake.require(resolution!=null&&text(resolution,"status").equals("RESOLVED")&&text(resolution,"campaign_id").equals("TS-WINTER")&&text(resolution,"product_id").equals(text(binding,"product_id"))&&integer(resolution,"rule_version")>0&&WorkLedger.integer(resolution,"checkout_price")>0,"승인 규칙과 상품별 해결 확인 근거가 필요합니다.");Instant.parse(text(resolution,"verified_at"));
        Path directory=replies.resolve(caseId);SalesforceConnection.safe(directory);Files.createDirectories(directory);var claim=json("case_id",caseId,"request_id",requestId,"body",body,"resolution_sha256",hash(materialProof(resolution)),"run_id",runId());Path claimFile=directory.resolve("claim.json"),proofFile=directory.resolve("resolution.json");
        if(Files.exists(claimFile)){
            var prior=read(claimFile);for(String field:List.of("case_id","request_id","body","run_id"))VocIntake.require(Objects.equals(prior.get(field),claim.get(field)),"원래 직원 검토 요청과 다릅니다.");
            VocIntake.require(Objects.equals(prior.get("resolution_sha256"),claim.get("resolution_sha256"))||Files.isRegularFile(directory.resolve("public-attempt.json")),"새 금액으로 바뀐 답변은 다시 검토해야 합니다.");claim=prior;
        }else writeOnce(claimFile,claim);
        if(!Files.exists(proofFile)){VocIntake.require(text(claim,"resolution_sha256").equals(hash(materialProof(resolution))),"원래 결과 근거를 확인해 주세요.");writeOnce(proofFile,resolution);}var savedResolution=read(proofFile);VocIntake.require(text(claim,"resolution_sha256").equals(hash(materialProof(savedResolution))),"보존한 결과 근거가 변경됐습니다.");
        var pub=json("ParentId",caseId,"CommentBody",body,"IsPublished",true);
        String marker="[VOC-TS-RESULT:"+runId()+":"+requestId+"]";String resultBody=marker+"\n직원이 검토한 고객 답변을 같은 문의에 등록했습니다.\n"+savedResolution+"\n가상 할인 계산 결과이며 실제 금전 거래·환불·Case 종결은 수행하지 않았습니다.";VocIntake.require(resultBody.length()<=4000,"원래 문의에 기록할 결과 근거가 너무 깁니다.");
        var result=json("ParentId",caseId,"CommentBody",resultBody,"IsPublished",false);var publicComment=comment(directory,"public",pub,savedResolution);var resultComment=comment(directory,"result",result,savedResolution);check();lastError="";
        var receipt=json("registered",true,"case_id",caseId,"comment_id",text(publicComment,"Id"),"published",true,"body",body,"request_id",requestId,"result_comment_id",text(resultComment,"Id"),"result_recorded",true,"verified_at",Instant.now().toString());WorkLifecycle.persist(directory.resolve("receipt.json"),receipt);return receipt;
    }
    private record BatchReply(String caseId,String requestId,String body,Path directory,JsonObject pub,JsonObject result,JsonObject proof){ }
    private BatchReply prepareBatchReply(String caseId,String requestId,String body,JsonObject resolution,JsonObject binding)throws Exception {
        uuid(requestId);VocIntake.require(body!=null&&!body.isBlank()&&body.length()<=2000,"직원이 검토한 2000자 이내 답변이 필요합니다.");
        VocIntake.require(resolution!=null&&text(resolution,"status").equals("RESOLVED")&&text(resolution,"campaign_id").equals("TS-WINTER")&&text(resolution,"product_id").equals(text(binding,"product_id"))&&integer(resolution,"rule_version")>0&&WorkLedger.integer(resolution,"checkout_price")>0,"승인 규칙과 상품별 해결 확인 근거가 필요합니다.");Instant.parse(text(resolution,"verified_at"));
        Path directory=replies.resolve(caseId);SalesforceConnection.safe(directory);Files.createDirectories(directory);var claim=json("case_id",caseId,"request_id",requestId,"body",body,"resolution_sha256",hash(materialProof(resolution)),"run_id",runId());Path claimFile=directory.resolve("claim.json"),proofFile=directory.resolve("resolution.json");
        if(Files.exists(claimFile)){
            var prior=read(claimFile);for(String field:List.of("case_id","request_id","body","run_id"))VocIntake.require(Objects.equals(prior.get(field),claim.get(field)),"원래 직원 검토 요청과 다릅니다.");
            VocIntake.require(Objects.equals(prior.get("resolution_sha256"),claim.get("resolution_sha256"))||Files.isRegularFile(directory.resolve("public-attempt.json")),"새 금액으로 바뀐 답변은 다시 검토해야 합니다.");claim=prior;
        }else writeOnce(claimFile,claim);
        if(!Files.exists(proofFile)){VocIntake.require(text(claim,"resolution_sha256").equals(hash(materialProof(resolution))),"원래 결과 근거를 확인해 주세요.");writeOnce(proofFile,resolution);}var savedResolution=read(proofFile);VocIntake.require(text(claim,"resolution_sha256").equals(hash(materialProof(savedResolution))),"보존한 결과 근거가 변경됐습니다.");
        var pub=json("ParentId",caseId,"CommentBody",body,"IsPublished",true);
        String marker="[VOC-TS-RESULT:"+runId()+":"+requestId+"]";String resultBody=marker+"\n직원이 검토한 고객 답변을 같은 문의에 등록했습니다.\n"+savedResolution+"\n가상 할인 계산 결과이며 실제 금전 거래·환불·Case 종결은 수행하지 않았습니다.";VocIntake.require(resultBody.length()<=4000,"원래 문의에 기록할 결과 근거가 너무 깁니다.");
        var result=json("ParentId",caseId,"CommentBody",resultBody,"IsPublished",false);return new BatchReply(caseId,requestId,body,directory,pub,result,savedResolution);
    }
    private Map<String,JsonObject> batchBindings(Set<String> ids)throws Exception {
        var bindings=new LinkedHashMap<String,JsonObject>();try(var paths=Files.list(seeds)){for(var d:paths.toList()){
            Path verified=d.resolve("verified.json");if(!Files.isRegularFile(verified))continue;var original=read(verified);String id=text(original,"Id");if(!ids.contains(id))continue;
            var binding=read(d.resolve("binding.json"));VocIntake.require(Files.isRegularFile(d.resolve("attempt.json"))&&read(d.resolve("attempt.json")).equals(binding)&&text(binding,"run_id").equals(runId())&&text(binding,"policy_sha256").equals(policyHash)&&bindings.put(id,binding)==null,"직접 등록·확인한 원래 Salesforce 문의만 묶음 게시합니다.");
        }}VocIntake.require(bindings.keySet().equals(ids),"승인한 원래 문의의 생성 영수증이 필요합니다.");
        String joined=ids.stream().map(id->"'"+id+"'").collect(java.util.stream.Collectors.joining(","));check();var rows=transport.query("SELECT "+CASE_FIELDS+" FROM Case WHERE Id IN ("+joined+") LIMIT 101",this::check);check();var seen=new HashSet<String>();
        for(var raw:rows){var row=raw.getAsJsonObject();String id=text(row,"Id");VocIntake.require(ids.contains(id)&&seen.add(id),"묶음 원래 문의 조회 범위가 다릅니다.");verifyCase(row,bindings.get(id));}VocIntake.require(seen.equals(ids),"묶음 원래 문의를 모두 독립 확인해야 합니다.");return bindings;
    }
    private Map<String,JsonArray> batchComments(Set<String> ids)throws Exception {
        String joined=ids.stream().map(id->"'"+id+"'").collect(java.util.stream.Collectors.joining(","));check();var rows=transport.query("SELECT Id,ParentId,CommentBody,IsPublished FROM CaseComment WHERE ParentId IN ("+joined+") LIMIT 201",this::check);check();VocIntake.require(rows.size()<=200,"승인한 최대 200개 댓글의 완전한 조회가 필요합니다.");
        var groups=new LinkedHashMap<String,JsonArray>();ids.forEach(id->groups.put(id,new JsonArray()));for(var raw:rows){var row=raw.getAsJsonObject();VocIntake.require(ids.contains(text(row,"ParentId")),"다른 문의의 댓글을 포함할 수 없습니다.");groups.get(text(row,"ParentId")).add(row);}return groups;
    }
    /** One reviewed fixed cohort, one collection attempt, and independent per-Case receipts only. */
    synchronized JsonArray publicReceipts(JsonArray requests)throws Exception {
        check();VocIntake.require(!requests.isEmpty()&&requests.size()<=100,"고정 검토한 원래 문의 최대 100건만 묶음 게시합니다.");var ids=new LinkedHashSet<String>();var requestIds=new HashSet<String>();
        for(var raw:requests){var request=raw.getAsJsonObject();String id=text(request,"case_id"),requestId=text(request,"request_id");uuid(requestId);VocIntake.require(id.matches("500[A-Za-z0-9]{15}")&&ids.add(id)&&requestIds.add(requestId),"고정한 문의와 요청의 중복을 허용하지 않습니다.");}
        checkOrg();var bindings=batchBindings(ids);var prepared=new ArrayList<BatchReply>();
        for(var raw:requests){var request=raw.getAsJsonObject();String id=text(request,"case_id");prepared.add(prepareBatchReply(id,text(request,"request_id"),text(request,"body"),request.getAsJsonObject("resolution"),bindings.get(id)));}
        var before=batchComments(ids);var writes=new JsonArray();var writeProofs=new ArrayList<JsonObject>();
        // Validate every existing comment before any attempt is committed or sent.
        for(var pair:prepared){var rows=before.get(pair.caseId());for(var raw:rows){var row=raw.getAsJsonObject();VocIntake.require(!NextAction.bool(row,"IsPublished")||Objects.equals(row.get("CommentBody"),pair.pub().get("CommentBody")),"이미 다른 고객 답변이 등록된 문의는 묶음 게시하지 않습니다.");}
            for(var named:List.of(Map.entry("public",pair.pub()),Map.entry("result",pair.result()))){var request=named.getValue();Path directory=pair.directory();sameOrCreate(directory.resolve(named.getKey()+"-request.json"),request);Path attempt=directory.resolve(named.getKey()+"-attempt.json");boolean tried=Files.exists(attempt,LinkOption.NOFOLLOW_LINKS);
                if(tried)VocIntake.require(read(attempt).equals(request),"원래 댓글 시도와 다릅니다.");var found=matchingComment(rows,request);VocIntake.require(found==null||tried,"이 실행의 등록 시도 없이 존재하는 댓글은 사용하지 않습니다.");
            }
        }
        for(var pair:prepared)for(var named:List.of(Map.entry("public",pair.pub()),Map.entry("result",pair.result()))){Path attempt=pair.directory().resolve(named.getKey()+"-attempt.json");if(!Files.exists(attempt,LinkOption.NOFOLLOW_LINKS)){
            postingAllowed(List.of(pair.proof()));writeOnce(attempt,named.getValue());var payload=named.getValue().deepCopy();payload.add("attributes",json("type","CaseComment"));writes.add(payload);writeProofs.add(pair.proof());
        }}
        if(!writes.isEmpty()){postingAllowed(writeProofs);try{transport.createComments(writes,()->postingAllowed(writeProofs));}catch(Exception unknown){lastError="Salesforce 묶음 댓글 응답 미확인 · 중복 송신 없이 독립 조회합니다.";}check();}
        var observed=writes.isEmpty()?before:batchComments(ids);var receipts=new JsonArray();
        for(var pair:prepared){var rows=observed.get(pair.caseId());var pub=matchingComment(rows,pair.pub());var result=matchingComment(rows,pair.result());if(pub==null||result==null)continue;
            WorkLifecycle.persist(pair.directory().resolve("public-verified.json"),pub);WorkLifecycle.persist(pair.directory().resolve("result-verified.json"),result);
            var receipt=json("registered",true,"case_id",pair.caseId(),"comment_id",text(pub,"Id"),"published",true,"body",pair.body(),"request_id",pair.requestId(),"result_comment_id",text(result,"Id"),"result_recorded",true,"verified_at",Instant.now().toString());WorkLifecycle.persist(pair.directory().resolve("receipt.json"),receipt);receipts.add(receipt);
        }if(receipts.size()==requests.size())lastError="";return receipts;
    }
    private static JsonObject materialProof(JsonObject resolution){var material=new JsonObject();for(String key:List.of("campaign_id","product_id","status","rule_version","checkout_price"))material.add(key,resolution.get(key).deepCopy());if(ruleDeadline(resolution)!=null)material.add("rule_ends_at",resolution.get("rule_ends_at").deepCopy());return material;}
    @Override public synchronized void close(){if(closed)return;closed=true;try{lease.release();leaseChannel.close();}catch(IOException ignored){ /* A closed process still cannot duplicate a journaled request. */ }if(transport instanceof AutoCloseable closeable)try{closeable.close();}catch(Exception ignored){ /* No retry or extra external action. */ }}

    /** Approval validation and the single-host lock precede even reading saved authentication. */
    private static final class LiveHandle implements Transport,AutoCloseable {
        private final String org;private Live selected;private boolean closed;
        LiveHandle(String expectedOrg){org=expectedOrg;}
        private synchronized Live selected(VisibilityFollowup.Step guard)throws Exception {guard.run();VocIntake.require(!closed,"Salesforce 연결이 종료됐습니다.");if(selected==null)selected=new Live(org);guard.run();return selected;}
        public JsonObject organization(VisibilityFollowup.Step guard)throws Exception{return selected(guard).organization(guard);}
        public JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception{return selected(guard).query(soql,guard);}
        public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception{selected(guard).createCases(records,guard);}
        public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception{selected(guard).createComment(payload,guard);}
        public void createComments(JsonArray records,VisibilityFollowup.Step guard)throws Exception{selected(guard).createComments(records,guard);}
        public void deleteCases(List<String> ids,VisibilityFollowup.Step guard)throws Exception{selected(guard).deleteCases(ids,guard);}
        public JsonArray queryAll(String soql,VisibilityFollowup.Step guard)throws Exception{return selected(guard).queryAll(soql,guard);}
        @Override public synchronized void close(){closed=true;if(selected!=null)selected.close();}
    }

    @FunctionalInterface interface AuthCommand {JsonObject run(List<String> arguments)throws Exception;}
    static JsonObject liveAuthentication(String expectedOrg,AuthCommand command)throws Exception {
        var auth=command.run(List.of("org","display","--target-org","voc","--json"));
        VocIntake.require(SalesforceAdapter.sameId(text(auth,"id"),expectedOrg,"00D"),"기존 voc 인증의 조직이 승인 대상과 다릅니다.");
        String token=text(command.run(List.of("org","auth","show-access-token","--target-org","voc","--json")),"accessToken");
        VocIntake.require(token.length()>=16&&token.chars().allMatch(c->c>32&&c<127)&&!token.toLowerCase(Locale.ROOT).contains("redact"),"공식 voc 인증 명령에서 사용할 수 있는 인증값을 받지 못했습니다.");
        var selected=new JsonObject();selected.addProperty("id",text(auth,"id"));selected.addProperty("instanceUrl",text(auth,"instanceUrl"));selected.addProperty("accessToken",token);return selected;
    }

    /** Saved voc sign-in is read into memory once using the official secret command, never printed or saved. */
    private static final class Live implements Transport,AutoCloseable {
        private final URI instance;
        private final String token;
        private final HttpClient client;
        Live(String expectedOrg)throws Exception {
            var auth=liveAuthentication(expectedOrg,Live::authCommand);
            VocIntake.require(SalesforceAdapter.sameId(text(auth,"id"),expectedOrg,"00D"),"기존 voc 인증의 조직이 승인 대상과 다릅니다.");instance=URI.create(text(auth,"instanceUrl"));String host=instance.getHost();VocIntake.require(instance.getScheme().equals("https")&&host!=null&&host.endsWith(".salesforce.com")&&instance.getRawUserInfo()==null&&instance.getRawQuery()==null&&instance.getRawFragment()==null&&(instance.getPath().isEmpty()||instance.getPath().equals("/"))&&(instance.getPort()==-1||instance.getPort()==443),"기존 voc의 고정 Salesforce HTTPS 주소만 사용합니다.");token=text(auth,"accessToken");VocIntake.require(!token.isBlank(),"기존 voc 인증 필요");client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).proxy(new ProxySelector(){public List<Proxy> select(URI uri){return List.of(Proxy.NO_PROXY);}public void connectFailed(URI uri,SocketAddress address,IOException failure){ /* Never reroute authenticated requests. */ }}).build();
        }
        private static JsonObject authCommand(List<String> arguments)throws Exception {
            var command=new ArrayList<String>();command.add("sf");command.addAll(arguments);var builder=new ProcessBuilder(command);builder.environment().clear();builder.environment().putAll(SalesforceAdapter.childEnvironment(System.getenv()));builder.environment().put("SF_AUTOUPDATE_DISABLE","true");builder.environment().put("SF_DISABLE_TELEMETRY","true");var process=builder.start();
            try(var pool=Executors.newFixedThreadPool(2)){var out=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getInputStream()));var err=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getErrorStream()));try{VocIntake.require(process.waitFor(30,TimeUnit.SECONDS)&&process.exitValue()==0,"voc 기존 인증 정보를 확인하지 못했습니다.");var envelope=VocIntake.parseObject(new String(out.get(2,TimeUnit.SECONDS),StandardCharsets.UTF_8));err.get(2,TimeUnit.SECONDS);VocIntake.require(WorkLedger.integer(envelope,"status")==0,"voc 인증 상태 확인 필요");return envelope.getAsJsonObject("result");}catch(Exception failure){throw new IOException("voc 기존 인증 결과를 확인하지 못했습니다. 비밀값과 원시 응답은 표시하지 않습니다.");}finally{process.destroyForcibly();out.cancel(true);err.cancel(true);}}
        }
        private JsonElement call(String method,String resource,JsonElement body,VisibilityFollowup.Step guard)throws Exception {
            VocIntake.require(resource.startsWith(SalesforceConnection.API)&&!resource.contains(".."),"고정 Salesforce API 경로 필요");guard.run();var builder=HttpRequest.newBuilder(instance.resolve(resource)).timeout(Duration.ofSeconds(30)).header("Authorization","Bearer "+token).header("Accept","application/json").header("Sforce-Auto-Assign","FALSE").header("Sforce-EmailHeader","triggerAutoResponseEmail=false, triggerOtherEmail=false, triggerUserEmail=false");if(body!=null)builder.header("Content-Type","application/json");builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body.toString(),StandardCharsets.UTF_8));
            var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofInputStream());try(var stream=response.body()){byte[] bytes=stream.readNBytes(2097153);VocIntake.require(bytes.length<=2097152&&response.statusCode()>=200&&response.statusCode()<300,"Salesforce 요청 결과를 확인하지 못했습니다. 원시 인증·응답은 표시하지 않습니다.");guard.run();return JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8));}
        }
        public JsonObject organization(VisibilityFollowup.Step guard)throws Exception {var rows=query("SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1",guard);VocIntake.require(rows.size()==1,"단일 voc 조직 확인 필요");return rows.get(0).getAsJsonObject();}
        public JsonArray query(String soql,VisibilityFollowup.Step guard)throws Exception {var result=call("GET",SalesforceConnection.API+"query?q="+URLEncoder.encode(soql,StandardCharsets.UTF_8),null,guard).getAsJsonObject();VocIntake.require(NextAction.bool(result,"done")&&!result.has("nextRecordsUrl")&&result.getAsJsonArray("records").size()==WorkLedger.integer(result,"totalSize"),"완전한 Salesforce 독립 조회가 필요합니다.");return result.getAsJsonArray("records");}
        public void createCases(JsonArray records,VisibilityFollowup.Step guard)throws Exception {var payload=new JsonObject();payload.addProperty("allOrNone",false);payload.add("records",records);call("POST",SalesforceConnection.API+"composite/sobjects",payload,guard);}
        public void createComment(JsonObject payload,VisibilityFollowup.Step guard)throws Exception {call("POST",SalesforceConnection.API+"sobjects/CaseComment",payload,guard);}
        public void createComments(JsonArray records,VisibilityFollowup.Step guard)throws Exception {VocIntake.require(!records.isEmpty()&&records.size()<=200,"검토한 최대 200개 댓글만 전송합니다.");var payload=new JsonObject();payload.addProperty("allOrNone",false);payload.add("records",records);call("POST",SalesforceConnection.API+"composite/sobjects",payload,guard);}
        public void deleteCases(List<String> ids,VisibilityFollowup.Step guard)throws Exception {VocIntake.require(!ids.isEmpty()&&ids.size()<=200&&ids.stream().allMatch(id->id.matches("500[A-Za-z0-9]{15}"))&&new HashSet<>(ids).size()==ids.size(),"정확한 시험 Case 최대 200건만 삭제합니다.");call("DELETE",SalesforceConnection.API+"composite/sobjects?ids="+String.join(",",ids)+"&allOrNone=true",null,guard);}
        public JsonArray queryAll(String soql,VisibilityFollowup.Step guard)throws Exception {var result=call("GET",SalesforceConnection.API+"queryAll?q="+URLEncoder.encode(soql,StandardCharsets.UTF_8),null,guard).getAsJsonObject();VocIntake.require(NextAction.bool(result,"done")&&!result.has("nextRecordsUrl")&&result.getAsJsonArray("records").size()==WorkLedger.integer(result,"totalSize"),"삭제 결과의 완전한 독립 조회가 필요합니다.");return result.getAsJsonArray("records");}
        @Override public void close(){client.close();}
    }
}
