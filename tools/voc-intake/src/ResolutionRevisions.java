import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;

/** Versioned source observations and immutable pre-change snapshots. No external transport. */
final class ResolutionRevisions {
    private ResolutionRevisions() {}
    static String text(JsonObject o,String key){return VocIntake.string(o,key);}
    static String optional(JsonObject o,String key){return o.has(key)&&!o.get(key).isJsonNull()?text(o,key):"";}
    static int generation(JsonObject row){return row.has("processing_generation")?WorkLedger.integer(row,"processing_generation"):0;}
    static Instant asOf(JsonObject row){return Instant.parse(text(row,row.has("investigation_at")?"investigation_at":"received_at"));}
    static JsonObject packet(JsonObject source){
        var out=new JsonObject();
        for(String key:List.of("Id","CaseNumber","Subject","Description","CreatedDate","SystemModstamp","LastModifiedDate","Origin","Product__c","Order_Number__c","ContactId","AccountId","AssetId","OwnerId","Status"))
            if(source.has(key))out.add(key,source.get(key).deepCopy());
        VocIntake.require(optional(out,"Id").matches("500[A-Za-z0-9]{15}") && !optional(out,"Subject").isBlank(),"승인된 문의 변경 식별자 필요");
        VocIntake.require(out.toString().length()<=20000,"문의 변경 입력 한도 초과");return out;
    }
    static Instant modified(JsonObject source){
        String key=source.has("SystemModstamp")?"SystemModstamp":source.has("LastModifiedDate")?"LastModifiedDate":"CreatedDate";
        return source.has(key)?Instant.parse(text(source,key).replaceFirst("([+-]\\d{2})(\\d{2})$","$1:$2")):Instant.EPOCH;
    }
    static String material(JsonObject source){
        var result=source.deepCopy();for(String key:List.of("SystemModstamp","LastModifiedDate","CreatedDate","CaseNumber","Status"))result.remove(key);
        return VocInboxRunner.digest(result);
    }
    static JsonObject head(JsonObject packet){
        return ResolutionWorkflow.json("at",modified(packet).toString(),"digest",VocInboxRunner.digest(packet),"material",material(packet),"owner_id",optional(packet,"OwnerId"),"source_status",optional(packet,"Status"));
    }
    static void sourceRecord(Path root,JsonObject row,JsonObject packet)throws Exception {
        Path dir=root.resolve("crm-versions").resolve(text(row,"id"));VocInboxRunner.noLinks(dir);Files.createDirectories(dir);
        Path file=dir.resolve(VocInboxRunner.digest(packet)+".json");VocInboxRunner.noLinks(file);
        if(Files.notExists(file))WorkLifecycle.writeNewRecord(file,packet);
        VocIntake.require(VocInboxRunner.read(file).equals(packet),"보존된 문의 변경 원문이 일치하지 않습니다");
    }
    static JsonObject source(JsonObject packet){
        var source=ResolutionWorkflow.json("Id",text(packet,"Id"),"CaseNumber",text(packet,"CaseNumber"));
        for(String key:List.of("ContactId","AccountId","Order_Number__c"))if(packet.has(key)&&!packet.get(key).isJsonNull())source.add(key,packet.get(key).deepCopy());
        return source;
    }
    static JsonObject origin(JsonObject packet,boolean verified){
        var origin=ResolutionWorkflow.json("entry","SALESFORCE_CASE","case_number",text(packet,"CaseNumber"));
        if(packet.has("Origin")&&!packet.get("Origin").isJsonNull())origin.add("channel",packet.get("Origin").deepCopy());
        for(String field:List.of("Product__c","Order_Number__c","ContactId","AccountId","AssetId"))origin.addProperty(field+"_linked",packet.has(field)&&!packet.get(field).isJsonNull());
        origin.addProperty("customer_verified_at_intake",verified);return origin;
    }
    static JsonObject archive(Path root,JsonObject row,String request,String kind,String actor,String reason,String target)throws Exception {
        VocIntake.require(UUID.fromString(request).toString().equals(request),"정정 요청 번호 확인 필요");
        if(!row.has("initial_request")){
            var first=new JsonObject();for(String key:List.of("body","received_at","origin_context","crm_source","crm_subject"))if(row.has(key))first.add(key,row.get(key).deepCopy());
            row.add("initial_request",first);
        }
        Path dir=root.resolve("request-revisions").resolve(text(row,"id"));VocInboxRunner.noLinks(dir);Files.createDirectories(dir);
        Path file=dir.resolve(request+".json");VocInboxRunner.noLinks(file);
        var intent=ResolutionWorkflow.json("id",request,"kind",kind,"actor",actor,"reason",reason,"target",target,"basis",ResolutionOperations.basis(row));
        if(Files.notExists(file)){var snapshot=row.deepCopy();snapshot.add("revision_intent",intent);WorkLifecycle.writeNewRecord(file,snapshot);}
        var saved=VocInboxRunner.read(file);VocIntake.require(saved.get("id").equals(row.get("id")) && generation(saved)<=generation(row) && intent.equals(saved.get("revision_intent")),"정정 전 보존 기록의 문의·요청·근거 연결 오류");
        var entry=ResolutionWorkflow.json("id",request,"kind",kind,"actor",actor,"reason",reason,"at",Instant.now().toString(),
            "from_order",optional(row,"order_id"),"to_order",target,"snapshot_digest",VocInboxRunner.digest(saved));
        entry.addProperty("prior_status",row.has("source_pending")?optional(row.getAsJsonObject("source_pending"),"prior_status"):optional(row,"status"));entry.addProperty("prior_owner",optional(row,"owner"));
        if(row.has("prior_engine_result"))entry.addProperty("prior_effect",text(row.getAsJsonObject("prior_engine_result"),"outcome"));
        if(!row.has("request_revisions"))row.add("request_revisions",new JsonArray());
        VocIntake.require(row.getAsJsonArray("request_revisions").size()<200,"정정 보존 이력 한도. 운영 담당자의 분리 보존 확인 필요");
        row.getAsJsonArray("request_revisions").add(entry);return entry;
    }
    static void reset(JsonObject row){
        var keep=Set.of("id","customer","body","investigation_at","owner","owner_account","received_at","history","lifecycle","case_state","case_stopped","remaining_responsibility",
            "public_replies","staff_reports","origin_context","crm_source","crm_subject","auto_intake","model_phase","model_history","initial_request","request_revisions","crm_observation","source_pending","source_hold",
            "source_missing","processing_generation","engine_revision","order_correction","correction_history","recovery_history",
            "management_history","salesforce_case","intake_review");
        for(String key:List.copyOf(row.keySet()))if(!keep.contains(key)&&!key.startsWith("collaboration_"))row.remove(key);
        row.addProperty("case_state","OPEN");row.addProperty("reopen_pending",true);row.addProperty("reopened_at",Instant.now().toString());
        row.addProperty("engine_revision",row.has("engine_revision")?WorkLedger.integer(row,"engine_revision")+1:1);
    }
}
