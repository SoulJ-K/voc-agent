import com.google.gson.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Stored, currently authorized projections only. Does not drive engines, queries or ownership. */
public final class InquiryDashboard {
    static JsonObject emptyFacet() {
        JsonObject f=new JsonObject();f.add("teams",new JsonArray());f.add("types",new JsonArray());f.addProperty("work_count",0);f.addProperty("resolution","UNCONFIRMED");
        for(String k:List.of("human_wait","result_unknown","my_review_accepted","my_response_required","claimable_review")) f.addProperty(k,false);
        f.addProperty("waiting_for","UNCONFIRMED");f.add("last_recorded_event_at",JsonNull.INSTANCE);return f;
    }
    record Projection(JsonObject facet,JsonArray works) {}
    static Projection facet(InquiryCatalog.Entry entry,String reviewer) throws Exception {
        JsonObject f=emptyFacet();JsonArray works=new JsonArray();String status=VocIntake.string(entry.row(),"status");
        f.addProperty("human_wait",status.equals("WAITING_HUMAN"));f.addProperty("result_unknown",status.equals("RESULT_UNKNOWN"));
        f.addProperty("waiting_for",status.equals("WAITING_HUMAN")?"HUMAN":status.equals("WAITING_EXTERNAL")?"EXTERNAL":Set.of("RECEIVED","RESULT_UNKNOWN","PROCESSING_UNCONFIRMED").contains(status)?"UNCONFIRMED":"NONE");
        if(entry.flow()==null) return new Projection(f,works);
        Path root=entry.flow();String before=VocWorkflow.digest(root.resolve("state.json"));JsonObject state=VocWorkflow.load(root),shown=InquirySummary.view(root,reviewer),s=shown.getAsJsonObject("summary");
        if(new JsonPrimitive(false).equals(s.get("resolved"))) f.addProperty("resolution","UNRESOLVED");
        if(!s.has("work_record") || s.get("work_record").isJsonNull()) {
            Path records=root.resolve("work-records");VocInboxRunner.noLinks(records);
            if(Files.exists(records,LinkOption.NOFOLLOW_LINKS)) try(var files=Files.walk(records)) {
                VocIntake.require(files.noneMatch(file->file.toString().endsWith(".json")),"저장된 업무의 현재 문의 연결 미확인");
            }
        }
        if(s.has("work_record") && !s.get("work_record").isJsonNull()) {
            Path file=InquirySummary.savedFile(root,s,"work_record");VocInboxRunner.noLinks(file);String workBefore=VocWorkflow.digest(file);JsonObject record=Investigator.read(file);WorkLedger.validateRecord(record);
            VocIntake.require(record.get("source_input").equals(Investigator.read(root.resolve("input.json"))) && record.get("inquiry_id").equals(s.get("inquiry_id")),"업무 장부의 원래 문의 연결 불일치");
            WorkLifecycle.selected(record,VocIntake.string(s,"work_id"));Set<String> teams=new TreeSet<>(),types=new TreeSet<>();
            for(JsonElement raw:record.getAsJsonArray("works")) {JsonObject w=raw.getAsJsonObject();teams.add(VocIntake.string(w,"assigned_team"));types.add(VocIntake.string(w,"classification_code"));works.add(w.deepCopy());}
            f.add("teams",VocIntake.JSON.toJsonTree(teams));f.add("types",VocIntake.JSON.toJsonTree(types));f.addProperty("work_count",record.getAsJsonArray("works").size());
            VocIntake.require(workBefore.equals(VocWorkflow.digest(file)),"집계 중 업무 변경");
        }
        JsonObject r=s.has("human_request")?s.getAsJsonObject("human_request"):null,a=shown.getAsJsonObject("actions");
        boolean mine=r!=null && reviewer!=null && InquirySummary.text(r,"acceptance_status","").equals("ACCEPTED") && InquirySummary.text(r,"accepted_by","").equals(reviewer)
            && InquirySummary.permitted(root,state,r,reviewer,"ACCEPT_REVIEW");
        f.addProperty("my_review_accepted",mine);f.addProperty("claimable_review",NextAction.bool(a,"accept"));
        f.addProperty("my_response_required",(shown.has("display_policy") && NextAction.bool(shown.getAsJsonObject("display_policy"),"can_decide")) || mine && NextAction.bool(a,"report") && Set.of("OPEN","UNVERIFIED").contains(r==null?"":InquirySummary.text(r,"verification_status","")));
        String at=null;for(JsonElement raw:state.getAsJsonArray("events")) try {String candidate=VocIntake.string(raw.getAsJsonObject(),"at");Instant.parse(candidate);at=candidate;}catch(Exception invalid) {at=null;}
        f.add("last_recorded_event_at",at==null?JsonNull.INSTANCE:new JsonPrimitive(at));
        VocIntake.require(before.equals(VocWorkflow.digest(root.resolve("state.json"))),"집계 중 문의 변경");return new Projection(f,works);
    }
    static void increment(JsonObject object,String key,int by) {object.addProperty(key,object.get(key).getAsInt()+by);}
    static JsonArray groups(List<InquiryCatalog.Entry> rows,JsonObject facets,Map<String,JsonArray> works,String kind) {
        Map<String,JsonObject> groups=new TreeMap<>();
        for(var entry:rows) {
            JsonObject f=facets.getAsJsonObject(VocIntake.string(entry.row(),"case_identity"));Map<String,Integer> counts=new TreeMap<>();
            for(JsonElement raw:works.get(VocIntake.string(entry.row(),"case_identity"))) {String key=VocIntake.string(raw.getAsJsonObject(),kind.equals("teams")?"assigned_team":"classification_code");counts.merge(key,1,Integer::sum);}
            for(var count:counts.entrySet()) {
                JsonObject g=groups.computeIfAbsent(count.getKey(),key->{JsonObject n=new JsonObject();n.addProperty("key",key);for(String k:List.of("voc_count","work_count","unresolved_count")) n.addProperty(k,0);return n;});
                increment(g,"voc_count",1);increment(g,"work_count",count.getValue());if(VocIntake.string(f,"resolution").equals("UNRESOLVED")) increment(g,"unresolved_count",1);
            }
        }
        List<JsonObject> sorted=new ArrayList<>(groups.values());sorted.sort(Comparator.<JsonObject>comparingInt(g->g.get("unresolved_count").getAsInt()).reversed().thenComparing(g->g.get("key").getAsString()));
        JsonArray result=new JsonArray();for(JsonObject g:sorted) {g.addProperty("share_percent",rows.isEmpty()?0.0:g.get("voc_count").getAsInt()*100.0/rows.size());result.add(g);}return result;
    }
    public static JsonObject view(InquiryCatalog catalog) throws Exception {
        var snapshot=catalog.snapshot();List<InquiryCatalog.Entry> rows=new ArrayList<>();Map<String,JsonArray> works=new HashMap<>();JsonObject facets=new JsonObject(),d=new JsonObject(),p=new JsonObject();int unavailable=snapshot.unavailable();
        for(var e:snapshot.entries()) try {Projection f=facet(e,catalog.reviewer);String id=VocIntake.string(e.row(),"case_identity");rows.add(e);facets.add(id,f.facet());works.put(id,f.works());}catch(Exception invalid) {unavailable++;}
        for(String k:List.of("total_works","unresolved","resolution_unconfirmed","resolved","human_wait","result_unknown","reflection_attention","unclassified","unassigned")) d.addProperty(k,0);
        d.addProperty("total_voc",rows.size());p.addProperty("identity_mode",catalog.reviewer==null?"READ_ONLY":"HOST_SELECTED_SYNTHETIC_REVIEWER");p.addProperty("ownership_status","NOT_CONNECTED");p.add("assigned_voc_count",JsonNull.INSTANCE);
        for(String k:List.of("accepted_review_count","response_required_count","claimable_review_count")) p.addProperty(k,0);
        for(var e:rows) {JsonObject f=facets.getAsJsonObject(VocIntake.string(e.row(),"case_identity"));increment(d,"total_works",f.get("work_count").getAsInt());increment(d,VocIntake.string(f,"resolution").equals("UNRESOLVED")?"unresolved":"resolution_unconfirmed",1);
            for(String k:List.of("human_wait","result_unknown")) if(NextAction.bool(f,k)) increment(d,k,1);
            if(Set.of("CURRENT_RESULT_NOT_REFLECTED","CURRENT_RESULT_REFLECTION_UNCONFIRMED").contains(e.reflectionStatus())) increment(d,"reflection_attention",1);
            if(f.getAsJsonArray("types").isEmpty()) increment(d,"unclassified",1);if(f.getAsJsonArray("teams").isEmpty()) increment(d,"unassigned",1);
            if(NextAction.bool(f,"my_review_accepted")) increment(p,"accepted_review_count",1);if(NextAction.bool(f,"my_response_required")) increment(p,"response_required_count",1);if(NextAction.bool(f,"claimable_review")) increment(p,"claimable_review_count",1);
        }
        d.add("teams",groups(rows,facets,works,"teams"));d.add("types",groups(rows,facets,works,"types"));
        d.addProperty("share_notice","비율 분모는 허용된 전체 문의입니다. 복합문의는 각 부서·유형에 중복 포함되므로 비율 합이 100%를 넘을 수 있습니다.");
        catalog.check();JsonObject out=InquiryCatalog.projection(rows,unavailable);out.add("facets",facets);out.add("dashboard",d);out.add("personal",p);return out;
    }
}
