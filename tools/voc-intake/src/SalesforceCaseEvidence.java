import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Host-selected, read-only evidence. Case/order foreign keys never establish customer ownership. */
final class SalesforceCaseEvidence {
    @FunctionalInterface interface Query {JsonObject read(String soql) throws Exception;}
    private final Path directory;
    private final Query query;
    private final Clock clock;
    private final String org;
    SalesforceCaseEvidence(Path root,Query reader,Clock time,String approvedOrg){directory=root.resolve("case-evidence");query=reader;clock=time;org=approvedOrg;}
    static SalesforceCaseEvidence fromHost(Path root){
        if(!Boolean.getBoolean("voc.investigation.case-sources"))return null;
        String org=Objects.requireNonNull(System.getenv("VOC_APPROVED_ORG_ID"),"원본 조회의 승인 조직 필요");
        return new SalesforceCaseEvidence(root,q->cli(root,q),Clock.systemUTC(),org);
    }
    private static JsonObject cli(Path root,String soql) throws Exception {
        VocInboxRunner.scratchPath(root);Path output=Files.createTempFile(root,".case-evidence-read-",".json");
        try{
            var p=new ProcessBuilder("/usr/local/bin/sf","data","query","-o","voc","--json","-q",soql)
                .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if(!p.waitFor(45,TimeUnit.SECONDS)){p.destroyForcibly();throw new java.io.IOException("원본 조회 시간 초과");}
            VocIntake.require(p.exitValue()==0,"승인 Salesforce 원본 조회 실패");return JsonParser.parseString(Files.readString(output)).getAsJsonObject().getAsJsonObject("result");
        }finally{Files.deleteIfExists(output);}
    }
    private JsonArray complete(String soql) throws Exception {
        var result=query.read(soql);VocIntake.require(result.has("done")&&result.get("done").getAsBoolean()&&
            result.has("records")&&result.get("records").isJsonArray()&&result.get("totalSize").getAsInt()==result.getAsJsonArray("records").size(),"원본 전체 조회 미완료");
        return result.getAsJsonArray("records");
    }
    private void organization() throws Exception {
        var rows=complete("SELECT Id,OrganizationType FROM Organization");
        VocIntake.require(rows.size()==1&&SalesforceAdapter.sameId(text(rows.get(0).getAsJsonObject(),"Id"),org,"00D")&&
            text(rows.get(0).getAsJsonObject(),"OrganizationType").equals("Developer Edition"),"원본 조회의 승인 조직 불일치");
    }
    private JsonArray all(String fields,String object,String where) throws Exception {
        var out=new JsonArray();var seen=new HashSet<String>();String after="";
        for(int page=0;page<20;page++){
            var rows=complete("SELECT "+fields+" FROM "+object+" WHERE ("+where+")"+
                (after.isEmpty()?"":" AND Id > '"+after+"'")+" ORDER BY Id LIMIT 200");
            for(var raw:rows){var row=raw.getAsJsonObject();String id=text(row,"Id");
                VocIntake.require(id.matches("[A-Za-z0-9]{18}")&&seen.add(id)&&id.compareTo(after)>0,"원본 페이지 중복 또는 순서 오류");
                var clean=new JsonObject();for(String field:fields.split(","))clean.add(field,row.has(field)?row.get(field).deepCopy():JsonNull.INSTANCE);
                out.add(clean);after=id;
            }
            if(rows.size()<200)return out;
        }
        throw new IllegalArgumentException("원본 조회 페이지 한도 초과");
    }
    private static String text(JsonObject row,String key){return row.has(key)&&!row.get(key).isJsonNull()?row.get(key).getAsString():"";}
    private static String literal(String value){return "'"+value.replace("\\","\\\\").replace("'","\\'")+"'";}
    private static String in(Collection<String> values){return String.join(",",values.stream().map(SalesforceCaseEvidence::literal).toList());}
    private static String code(JsonObject row){return text(row,"Error_Code__c").strip().toUpperCase(Locale.ROOT);}
    static String caseId(JsonObject row){
        JsonObject source=row.has("crm_source")?row.getAsJsonObject("crm_source"):row.getAsJsonObject("salesforce_case");
        String id=text(source,"Id");ResolutionWorkflow.crmIdentity(id);return id;
    }
    static boolean available(JsonObject bundle){return List.of("logs","procedures","orders","products").stream().anyMatch(k->!bundle.getAsJsonArray(k).isEmpty());}
    static String fingerprint(JsonObject bundle){var stable=bundle.deepCopy();stable.remove("queried_at");return VocInboxRunner.digest(stable);}
    synchronized void refresh(Map<String,JsonObject> selected) throws Exception {
        VocIntake.require(!selected.isEmpty()&&selected.size()<=132,"명시된 대기 문의 원본 조회 범위 필요");
        VocInboxRunner.scratchPath(directory);Files.createDirectories(directory);VocInboxRunner.noLinks(directory);
        JsonObject previous=Files.exists(directory.resolve("state.json"))?VocInboxRunner.read(directory.resolve("state.json")):new JsonObject();
        try{
            organization();
            var cases=all("Id,CaseNumber,Subject,Description,Status,CreatedDate,ClosedDate,Order_Number__c,Error_Code__c,Product__c","Case","Id IN ("+in(selected.keySet())+")");
            VocIntake.require(cases.size()==selected.size(),"일부 문의 원본 조회 누락");
            var orderKeys=new TreeSet<String>();var productKeys=new TreeSet<String>();var codes=new TreeSet<String>();
            for(var raw:cases){var source=raw.getAsJsonObject();var local=selected.get(text(source,"Id"));VocIntake.require(local!=null,"범위 밖 문의 원본");
                VocIntake.require(text(source,"Description").equals(text(local,"body"))&&text(source,"Subject").equals(text(local,"crm_subject"))&&
                    text(source,"CaseNumber").equals(text(local.getAsJsonObject("crm_source"),"CaseNumber")),"조회 원문과 기존 문의 불일치");
                if(text(source,"Order_Number__c").matches("[A-Za-z0-9_-]{1,80}"))orderKeys.add(text(source,"Order_Number__c"));
                if(text(source,"Product__c").matches("01t[A-Za-z0-9]{15}"))productKeys.add(text(source,"Product__c"));
                if(!code(source).isEmpty())codes.add(code(source));
            }
            var logs=all("Id,Case__c,Error_Code__c,Log_Level__c,Message__c,Occurred_At__c,Order_Number__c","Incident_Log__c",
                "Case__c IN ("+in(selected.keySet())+")"+(orderKeys.isEmpty()?"":" OR Order_Number__c IN ("+in(orderKeys)+")"));
            for(var raw:logs){var log=raw.getAsJsonObject();VocIntake.require(selected.containsKey(text(log,"Case__c"))||orderKeys.contains(text(log,"Order_Number__c")),"범위 밖 장애 로그");if(!code(log).isEmpty())codes.add(code(log));}
            var procedures=codes.isEmpty()?new JsonArray():all("Id,Name,Category__c,Error_Code__c,Steps__c","SOP__c","Error_Code__c IN ("+in(codes)+")");
            var orders=orderKeys.isEmpty()?new JsonArray():all("Id,OrderNumber,Status,EffectiveDate,TotalAmount","Order","OrderNumber IN ("+in(orderKeys)+")");
            var products=productKeys.isEmpty()?new JsonArray():all("Id,Name,ProductCode,Description,IsActive","Product2","Id IN ("+in(productKeys)+")");
            organization();String generation=UUID.randomUUID().toString(),now=clock.instant().toString();
            Path next=Files.createDirectories(directory.resolve("generations").resolve(generation));int withRecords=0;
            for(var raw:cases){var c=raw.getAsJsonObject();String id=text(c,"Id"),order=text(c,"Order_Number__c");var bundle=new JsonObject();bundle.add("case",c);
                var ownLogs=new JsonArray();var ownCodes=new HashSet<String>();if(!code(c).isEmpty())ownCodes.add(code(c));
                for(var item:logs){var log=item.getAsJsonObject();if(id.equals(text(log,"Case__c"))||!order.isEmpty()&&order.equals(text(log,"Order_Number__c"))){ownLogs.add(log);if(!code(log).isEmpty())ownCodes.add(code(log));}}
                bundle.add("logs",ownLogs);var ownProcedures=new JsonArray();for(var item:procedures)if(ownCodes.contains(code(item.getAsJsonObject())))ownProcedures.add(item);bundle.add("procedures",ownProcedures);
                var ownOrders=new JsonArray();for(var item:orders)if(order.equals(text(item.getAsJsonObject(),"OrderNumber")))ownOrders.add(item);bundle.add("orders",ownOrders);
                var ownProducts=new JsonArray();for(var item:products)if(text(c,"Product__c").equals(text(item.getAsJsonObject(),"Id")))ownProducts.add(item);bundle.add("products",ownProducts);
                bundle.addProperty("queried_at",now);bundle.addProperty("ownership_verified",false);
                bundle.addProperty("limitations","주문번호 연결은 고객 본인 확인을 대신하지 않습니다. 결제사·배송사·매장 원본 연결은 별도이며, 절차 문서는 실행 승인이나 이미 발생한 거래 결과가 아닙니다.");
                if(available(bundle))withRecords++;WorkLifecycle.persist(next.resolve(id+".json"),bundle);
            }
            var state=ResolutionWorkflow.json("state","CURRENT","org",org,"active_generation",generation,"last_success_at",now,"last_attempt_at",now);
            state.addProperty("cases",cases.size());state.addProperty("with_records",withRecords);WorkLifecycle.persist(directory.resolve("state.json"),state);
        }catch(Exception failure){
            previous.addProperty("state",previous.has("last_success_at")?"STALE":"FAILED");previous.addProperty("last_attempt_at",clock.instant().toString());previous.addProperty("error","원본 조회 실패 · 이전 성공과 구분");WorkLifecycle.persist(directory.resolve("state.json"),previous);throw failure;
        }
    }
    JsonObject read(JsonObject row) throws Exception {
        VocInboxRunner.scratchPath(directory);var state=VocInboxRunner.read(directory.resolve("state.json"));
        VocIntake.require(text(state,"state").equals("CURRENT")&&SalesforceAdapter.sameId(text(state,"org"),org,"00D")&&
            !clock.instant().isBefore(Instant.parse(text(state,"last_success_at")))&&clock.instant().isBefore(Instant.parse(text(state,"last_success_at")).plusSeconds(600)),"최신 원본 조회 성공 기록 필요");
        String generation=text(state,"active_generation");VocIntake.require(generation.matches("[a-f0-9-]{36}"),"원본 조회 세대 오류");
        String id=caseId(row);Path file=directory.resolve("generations").resolve(generation).resolve(id+".json");
        VocIntake.require(Files.exists(file),"승인 범위 밖 원본 문의");var bundle=VocInboxRunner.read(file);var c=bundle.getAsJsonObject("case");
        VocIntake.require(text(c,"Id").equals(id)&&text(c,"Description").equals(text(row,"body"))&&text(c,"Subject").equals(text(row,"crm_subject")),"원본 연결의 현재 문의 불일치");return bundle;
    }
}
