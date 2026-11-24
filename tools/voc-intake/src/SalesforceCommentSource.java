import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/** 지정 합성 Case의 현재 원문 확인 -> 비공개 댓글 한 페이지. polling/이벤트/승인은 B 책임. */
public final class SalesforceCommentSource {
    private final SalesforceAdapter.Scope scope;
    private final SalesforceAdapter.SfReader reader;
    public SalesforceCommentSource(SalesforceAdapter.Scope trustedScope) {this(trustedScope,new SalesforceAdapter.SfReader(trustedScope));}
    public SalesforceCommentSource(SalesforceAdapter.Scope trustedScope,SalesforceAdapter.SfReader trustedReader) {
        scope=Objects.requireNonNull(trustedScope);reader=Objects.requireNonNull(trustedReader);reader.requireScope(scope);
    }
    /** 미승인 scope는 Organization 조회를 포함해 sf subprocess를 시작하지 않는다. */
    public JsonObject fetch(Instant since) throws Exception {
        VocIntake.require(scope.approvedSynthetic(),"BLOCKED: 지정 합성 Case 승인 전 댓글 읽기 금지");querySince(since);
        JsonObject raw=reader.commentPage(scope,since);
        return normalize(scope,since,VocIntake.object(raw.get("source_case")),VocIntake.object(raw.get("query_result")));
    }
    static Instant querySince(Instant since) {
        VocIntake.require(since!=null && !since.isBefore(Instant.EPOCH) && since.isBefore(Instant.parse("9999-01-01T00:00:00Z")),"댓글 since 범위 오류");
        return since.truncatedTo(ChronoUnit.MILLIS);
    }
    static String soql(SalesforceAdapter.Scope scope,Instant since) {
        VocIntake.require(scope.approvedSynthetic(),"댓글 조회 scope 승인 필요");SalesforceAdapter.identity(scope.caseId(),"500");
        return "SELECT Id, ParentId, CreatedById, CreatedDate, CommentBody, IsPublished FROM CaseComment WHERE ParentId = '"+scope.caseId()
            +"' AND IsPublished = false AND CreatedDate >= "+querySince(since)+" ORDER BY CreatedDate ASC, Id ASC LIMIT 101";
    }
    static Instant createdAt(String literal) {
        try {return Instant.parse(literal);}catch(DateTimeParseException notIsoInstant) {
            try {return OffsetDateTime.parse(literal,DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSxx",Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)).toInstant();}
            catch(DateTimeParseException invalid) {throw new IllegalArgumentException("댓글 CreatedDate 형식 오류");}
        }
    }
    /** 본문을 해석하거나 actor 권한을 부여하지 않는다. 완전한 페이지에 한해 원문+identity를 반환한다. */
    static JsonObject normalize(SalesforceAdapter.Scope scope,Instant since,JsonObject source,JsonObject query) {
        Instant lower=querySince(since);VocIntake.require(scope.approvedSynthetic(),"댓글 scope 승인 필요");
        VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(source,"Id"),scope.caseId(),"500")
            && VocIntake.string(source,"Subject").equals(scope.subject()) && VocIntake.string(source,"Description").equals(scope.description())
            && VocIntake.string(source,"Order_Number__c").equals(scope.orderId()) && !NextAction.bool(source,"IsClosed"),"댓글 원래 Case 확인 불일치");
        VocIntake.require(NextAction.bool(query,"done") && !query.has("nextRecordsUrl") && query.has("records") && query.get("records").isJsonArray(),"댓글 query 미완료/형식 오류");
        JsonArray records=query.getAsJsonArray("records");int total=WorkLedger.integer(query,"totalSize");
        VocIntake.require(total==records.size() && total<=100,"댓글 query 건수 불일치/100건 초과");
        JsonArray normalized=new JsonArray();Set<String> ids=new HashSet<>();Instant previous=null;String previousId=null;
        for(JsonElement item:records) {
            JsonObject row=VocIntake.object(item),copy=new JsonObject();
            String id=VocIntake.string(row,"Id"),parent=VocIntake.string(row,"ParentId"),creator=VocIntake.string(row,"CreatedById");
            String identity=SalesforceAdapter.identity(id,"00a"),parentIdentity=SalesforceAdapter.identity(parent,"500"),creatorIdentity=SalesforceAdapter.identity(creator,"005");
            VocIntake.require(parentIdentity.equals(SalesforceAdapter.identity(scope.caseId(),"500")) && ids.add(identity),"댓글 부모/중복 identity 불일치");
            VocIntake.require(!NextAction.bool(row,"IsPublished"),"공개 댓글은 내부 응답 source에서 거부");
            String body=VocIntake.string(row,"CommentBody");VocIntake.require(body.getBytes(StandardCharsets.UTF_8).length<=4000,"댓글 본문 UTF-8 4000바이트 초과");
            Instant created=createdAt(VocIntake.string(row,"CreatedDate"));VocIntake.require(!created.isBefore(lower),"조회 경계 이전 댓글");
            VocIntake.require(previous==null || created.isAfter(previous) || (created.equals(previous) && identity.compareTo(previousId)>0),"댓글 query 정렬 불일치");
            previous=created;previousId=identity;
            for(String key:List.of("Id","ParentId","CreatedById","CreatedDate","CommentBody","IsPublished")) copy.add(key,row.get(key).deepCopy());
            copy.addProperty("id_identity",identity);copy.addProperty("parent_identity",parentIdentity);copy.addProperty("creator_identity",creatorIdentity);normalized.add(copy);
        }
        JsonObject page=new JsonObject();page.addProperty("schema_version",1);page.addProperty("source","salesforce-casecomment");
        page.addProperty("org_id",scope.orgId());page.addProperty("org_identity",SalesforceAdapter.identity(scope.orgId(),"00D"));
        page.addProperty("case_id",scope.caseId());page.addProperty("case_identity",SalesforceAdapter.identity(scope.caseId(),"500"));
        page.addProperty("since",since.toString());page.addProperty("query_since",lower.toString());page.addProperty("done",true);page.addProperty("totalSize",total);
        page.add("records",normalized);page.add("source_case",source.deepCopy());return page;
    }
}
