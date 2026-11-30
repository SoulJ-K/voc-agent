import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** One host-selected discovery registry. Pure stored-record projection; never drives an engine. */
public final class InquiryCatalog {
    final Path registry;
    final String reviewer;
    private final JsonObject descriptor,settings;
    InquiryCatalog(Path directory,String actor) throws Exception {
        registry=VocInboxRunner.scratchPath(directory);reviewer=actor;
        descriptor=VocInboxRunner.read(registry.resolve("scope.json"));settings=VocIntake.object(descriptor.get("settings"));
        VocIntake.require(WorkLedger.integer(settings,"schema_version")==1 && NextAction.bool(settings,"approved_synthetic"),"신뢰된 합성 수신 장부 필요");
        VocIntake.require(Path.of(VocIntake.string(settings,"registry")).toAbsolutePath().normalize().equals(registry),"수신 장부 위치 불일치");
        SalesforceAdapter.identity(VocIntake.string(settings,"org_id"),"00D");
        VocIntake.require(VocIntake.string(settings,"namespace").matches("VOC-SYNTHETIC-[0-9a-f]{32}"),"합성 수신 범위 필요");
    }
    void check() throws Exception {VocIntake.require(VocInboxRunner.read(registry.resolve("scope.json")).equals(descriptor),"수신 장부 범위 변경");}
    JsonObject receipt(Path job) throws Exception {
        VocInboxRunner.noLinks(job);String id=job.getFileName().toString();
        VocIntake.require(SalesforceAdapter.identity(id,"500").equals(id) && Files.isDirectory(job,LinkOption.NOFOLLOW_LINKS),"canonical Case 폴더 필요");
        JsonObject record=VocInboxRunner.read(job.resolve("record.json")),ready=VocInboxRunner.read(job.resolve("ready.json"));
        VocIntake.fields(record,"scope_digest","source");VocIntake.fields(ready,"record_digest");
        VocIntake.require(VocIntake.string(record,"scope_digest").equals(VocInboxRunner.digest(descriptor)) && VocIntake.string(ready,"record_digest").equals(VocInboxRunner.digest(record)),"수신 원문 지문 불일치");
        JsonObject source=VocIntake.object(record.get("source"));VocIntake.require(SalesforceAdapter.identity(VocIntake.string(source,"Id"),"500").equals(id),"수신 문의 불일치");
        VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(source,"CreatedById"),VocIntake.string(settings,"creator_id"),"005") && VocIntake.string(source,"Subject").startsWith(VocIntake.string(settings,"namespace")+":"),"승인 수신 범위 밖");
        Instant at=SalesforceCommentSource.createdAt(VocIntake.string(source,"CreatedDate"));
        VocIntake.require(!at.isBefore(Instant.parse(VocIntake.string(settings,"created_from"))) && !at.isAfter(Instant.parse(VocIntake.string(settings,"created_until"))),"수신 시각 범위 불일치");
        String order=VocIntake.string(source,"Order_Number__c");boolean found=false;
        for(JsonElement raw:VocIntake.array(settings,"targets")) if(order.equals(VocIntake.string(raw.getAsJsonObject(),"order_id"))) found=true;
        VocIntake.require(found,"승인 주문 범위 밖");return record;
    }
    record Entry(JsonObject row,Path flow,String reflectionStatus) {}
    Entry entry(Path job) throws Exception {
        JsonObject record=receipt(job),source=record.getAsJsonObject("source"),row=new JsonObject();
        String id=job.getFileName().toString(),status="RECEIVED",reflection="NO_PROCESSING_RESULT";Path flow=null;
        row.addProperty("case_identity",id);row.addProperty("inquiry_id",VocIntake.string(source,"Id"));
        row.add("order_id",source.get("Order_Number__c").deepCopy());row.addProperty("subject",InquirySummary.displaySubject(VocIntake.string(source,"Subject"),VocIntake.string(source,"Description")));
        row.add("reported_at",source.get("CreatedDate").deepCopy());
        Path attempt=job.resolve("attempt.json"),outcome=job.resolve("outcome.json");VocInboxRunner.noLinks(attempt);VocInboxRunner.noLinks(outcome);
        boolean attempted=Files.exists(attempt,LinkOption.NOFOLLOW_LINKS),finished=Files.exists(outcome,LinkOption.NOFOLLOW_LINKS);
        VocIntake.require(!finished || attempted,"시도 없는 결과 기록");
        if(attempted) {
            VocIntake.require(VocInboxRunner.read(attempt).equals(record),"시도 원문 지문 불일치");status="RESULT_UNKNOWN";
            var scope=new SalesforceAdapter.Scope(VocIntake.string(settings,"org_id"),VocIntake.string(source,"Id"),true,VocIntake.string(source,"Subject"),VocIntake.string(source,"Description"),VocIntake.string(source,"Order_Number__c"));
            Path adapter=job.resolve("adapter").resolve(scope.key()),expected=adapter.resolve("workflow");VocInboxRunner.noLinks(expected);
            JsonObject saved=null;
            if(finished) {
                saved=VocInboxRunner.read(outcome);String result=VocIntake.string(saved,"status");
                VocIntake.require(Set.of("APPLIED","HELD_ENGINE","UNKNOWN_NO_RETRY").contains(result) && VocIntake.string(saved,"record_digest").equals(VocInboxRunner.digest(record)),"저장 결과 지문 불일치");
                if(saved.has("workflow_directory")) VocIntake.require(Path.of(VocIntake.string(saved,"workflow_directory")).equals(expected),"상세 경로 범위 불일치");
                if(!result.equals("UNKNOWN_NO_RETRY")) VocIntake.require(saved.has("workflow_directory") && Files.isRegularFile(expected.resolve("state.json"),LinkOption.NOFOLLOW_LINKS),"완료 결과의 상세 유실");
            }
            if(Files.exists(expected,LinkOption.NOFOLLOW_LINKS)) {
                JsonObject binding=VocInboxRunner.read(adapter.resolve("binding.json"));
                VocIntake.require(binding.get("scope").equals(scope.json()) && VocIntake.string(binding,"source_digest").equals(SalesforceConnection.sourceHash(binding.getAsJsonObject("source_original"))),"원래 문의 연결 손상");
                JsonObject original=binding.getAsJsonObject("source_original");
                for(String key:List.of("Id","Subject","Description","Order_Number__c")) VocIntake.require(original.get(key).equals(source.get(key)),"원래 문의의 상세가 아님");
                SalesforceConnection.checkedFlow(adapter,binding);JsonObject shown=InquirySummary.view(expected,reviewer);
                JsonObject inquiry=shown.getAsJsonObject("inquiry");
                VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(inquiry,"source_record_id"),id,"500") && VocIntake.string(inquiry,"source_system").equals("salesforce-readonly:"+SalesforceAdapter.identity(scope.orgId(),"00D")),"상세 원문 출처 불일치");
                flow=expected;if(!inquiry.get("inquiry_id").isJsonNull()) row.add("inquiry_id",inquiry.get("inquiry_id").deepCopy());
                if(shown.has("display_policy")) row.add("display_policy",shown.getAsJsonObject("display_policy").deepCopy());
                String current=VocIntake.string(shown.getAsJsonObject("summary"),"status");
                status=current.equals("RUNNING")?"PROCESSING_UNCONFIRMED":current;
                if((saved==null && !current.equals("RUNNING")) || (saved!=null && VocIntake.string(saved,"status").equals("UNKNOWN_NO_RETRY"))) status="RESULT_UNKNOWN";
                reflection="CURRENT_RESULT_NOT_REFLECTED";
                Path reflected=adapter.resolve("policy-reflections");VocInboxRunner.noLinks(reflected);
                if(Files.exists(reflected,LinkOption.NOFOLLOW_LINKS)) reflection="CURRENT_RESULT_REFLECTION_UNCONFIRMED";
            }
        }
        if(flow==null) pendingRights(source);
        row.addProperty("status",status);row.addProperty("detail_available",flow!=null);return new Entry(row,flow,reflection);
    }
    private JsonObject pinned(Path file) throws Exception {
        Path p=VocInboxRunner.scratchPath(file);JsonObject pins=VocIntake.object(descriptor.get("dependencies"));
        VocIntake.require(pins.has(p.toString()) && VocIntake.string(pins,p.toString()).equals(VocWorkflow.digest(p)),"수신 시 고정한 읽기 설정 변경");return VocInboxRunner.read(p);
    }
    private void pendingRights(JsonObject source) throws Exception {
        String order=VocIntake.string(source,"Order_Number__c");JsonObject target=null;
        for(JsonElement raw:VocIntake.array(settings,"targets")) if(order.equals(VocIntake.string(raw.getAsJsonObject(),"order_id"))) {VocIntake.require(target==null,"중복 주문 설정");target=raw.getAsJsonObject();}
        VocIntake.require(target!=null,"고정 주문 설정 필요");Path config=Path.of(VocIntake.string(target,"workflow_config"));JsonObject c=pinned(config);
        Path wp=VocWorkflow.resolve(config,VocIntake.string(c,"read_policy")),sp=VocWorkflow.resolve(config,VocIntake.string(c,"safety_policy"));JsonObject read=pinned(wp);pinned(sp);
        String actor=VocIntake.string(c,"actor");VocIntake.require(VocIntake.string(read,"order_id").equals(order) && VocIntake.string(read,"actor").equals(actor),"문의 읽기 범위 불일치");
        ExecutionSafety.rights(sp,ExecutionSafety.target(order,VocIntake.string(read,"store_id")),actor,"READ_SAFETY");
    }
    Entry select(String identity) throws Exception {
        VocIntake.require(SalesforceAdapter.identity(identity,"500").equals(identity),"canonical Case 식별자 필요");check();Entry selected=entry(registry.resolve("jobs").resolve(identity));check();
        VocIntake.require(selected.flow()!=null,"기존 상세를 확인하지 못했습니다");return selected;
    }
    void verifyRecheckWindow() throws Exception {
        check();
        Path stop=VocInboxRunner.scratchPath(Path.of(VocIntake.string(settings,"stop_file")));
        VocIntake.require(!Files.exists(stop,LinkOption.NOFOLLOW_LINKS) &&
            Instant.now().isBefore(Instant.parse(VocIntake.string(settings,"expires_at"))),"수신 장부가 중지되었거나 실행 기한이 지났습니다");
    }
    record Snapshot(List<Entry> entries,int unavailable) {}
    Snapshot snapshot() throws Exception {
        check();Path jobs=registry.resolve("jobs");VocInboxRunner.noLinks(jobs);List<Entry> rows=new ArrayList<>();int unavailable=0;
        try(var paths=Files.list(jobs)) {
            List<Path> entries=paths.sorted().limit(1001).toList();VocIntake.require(entries.size()<=1000,"수신 장부 최대 1000건");
            for(Path path:entries) try {rows.add(entry(path));}catch(Exception inaccessible) {unavailable++;}
        }
        check();return new Snapshot(List.copyOf(rows),unavailable);
    }
    static JsonObject projection(List<Entry> entries,int unavailable) {
        JsonArray rows=new JsonArray();JsonObject reflections=new JsonObject();
        for(Entry e:entries) {rows.add(e.row());reflections.addProperty(VocIntake.string(e.row(),"case_identity"),e.reflectionStatus());}
        JsonObject out=new JsonObject();out.add("inquiries",rows);out.add("reflection_status",reflections);out.addProperty("unavailable_count",unavailable);out.addProperty("current_external_verified",false);
        out.addProperty("observation_notice","저장된 수신·처리 기록입니다. 현재 외부 재조회가 아닙니다.");return out;
    }
    JsonObject view() throws Exception {Snapshot s=snapshot();return projection(s.entries(),s.unavailable());}
}
