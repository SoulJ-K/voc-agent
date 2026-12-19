import com.google.gson.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Human-initiated replies to explicitly allowed fictional original Cases, with independent CRM readback. */
final class ExistingCaseReplies implements ResolutionWorkflow.SalesforceReplyWriter,AutoCloseable {
    private static final Map<Path,ExistingCaseReplies> SHARED=new ConcurrentHashMap<>();
    private final Path root,ledger;private final SalesforceTimesaleTransport.Transport wire;private final String org,run=UUID.randomUUID().toString();
    private final Set<String> allowed;private final VisibilityFollowup.Step guard;private final Clock clock;private final TimesaleCustomerView links;private final Instant linkEnd;
    private JsonObject customerDraftCache;
    private final Map<String,JsonObject> known=new ConcurrentHashMap<>();private String customerOrigin="";
    static ExistingCaseReplies fromHost(Path root)throws Exception {
        Path key=root.toAbsolutePath().normalize();var found=SHARED.get(key);if(found!=null)return found;
        String configured=System.getenv("VOC_EXISTING_CASE_REPLY_POLICY_FILE");if(configured==null||configured.isBlank())return null;
        synchronized(SHARED){found=SHARED.get(key);if(found!=null)return found;Path file=Path.of(configured);SalesforceConnection.safe(file);var policy=read(file);String hash=ReviewLedger.hash(policy.toString());
            VocIntake.fields(policy,"schema_version","org_id","case_ids","valid_from","expires_at","approved_synthetic","notifications_checked","allow_public_comment","allow_result_comment");
            VocIntake.require(WorkLedger.integer(policy,"schema_version")==1,"기존 문의 답변 승인 버전 확인 필요");for(String field:List.of("approved_synthetic","notifications_checked","allow_public_comment","allow_result_comment"))VocIntake.require(NextAction.bool(policy,field),"가상 원래 문의의 답변·결과 기록 승인 필요");
            String org=text(policy,"org_id");VocIntake.require(SalesforceAdapter.sameId(org,SalesforceAdapter.APPROVED_ORG,"00D"),"승인한 voc 조직 필요");var ids=new HashSet<String>();for(var id:policy.getAsJsonArray("case_ids")){SalesforceAdapter.identity(id.getAsString(),"500");VocIntake.require(ids.add(id.getAsString()),"승인 문의 중복");}VocIntake.require(!ids.isEmpty()&&ids.size()<=200,"명시된 가상 문의 최대200건 필요");
            Instant start=Instant.parse(text(policy,"valid_from")),end=Instant.parse(text(policy,"expires_at"));VocIntake.require(end.isAfter(start)&&!end.isAfter(start.plusSeconds(48*3600)),"승인 기간 최대48시간 필요");
            VisibilityFollowup.Step check=()->{SalesforceConnection.safe(file);VocIntake.require(Files.getPosixFilePermissions(file).equals(PosixFilePermissions.fromString("rw-------"))&&ReviewLedger.hash(read(file).toString()).equals(hash)&&!Files.exists(file.resolveSibling(file.getFileName()+".stop"))&&!Files.exists(key.resolve("stop"))&&!Instant.now().isBefore(start)&&Instant.now().isBefore(end),"기존 문의 답변 승인이 만료·변경·중지됐습니다.");};check.run();
            found=new ExistingCaseReplies(key,SalesforceTimesaleTransport.replyLive(org),org,ids,check,Clock.systemUTC());SHARED.put(key,found);return found;
        }
    }
    static ExistingCaseReplies selected(Path root){return SHARED.get(root.toAbsolutePath().normalize());}
    static void registerForTest(Path root,ExistingCaseReplies service){SHARED.put(root.toAbsolutePath().normalize(),service);}
    static void attach(Path root,ResolutionWorkflow flow)throws Exception {var service=fromHost(root);if(service!=null)flow.enableSalesforceReplies(service);}
    ExistingCaseReplies(Path root,SalesforceTimesaleTransport.Transport wire,String org,Set<String> allowed,VisibilityFollowup.Step guard,Clock clock)throws Exception {
        this.root=VocInboxRunner.scratchPath(root);this.ledger=this.root.resolve("salesforce-case-replies");this.wire=Objects.requireNonNull(wire);this.org=org;this.allowed=Set.copyOf(allowed);this.guard=Objects.requireNonNull(guard);this.clock=clock;links=new TimesaleCustomerView(clock);linkEnd=clock.instant().plusSeconds(48*3600);Files.createDirectories(ledger);
    }
    synchronized void customerOriginIfAbsent(String origin){if(customerOrigin.isBlank())customerOrigin(origin);}
    synchronized void customerOrigin(String origin){var u=java.net.URI.create(origin);VocIntake.require(u.getScheme().equals("http")&&u.getHost().equals("127.0.0.1")&&u.getPort()>0&&u.getRawUserInfo()==null&&u.getRawQuery()==null&&u.getRawFragment()==null&&(u.getPath().isBlank()||u.getPath().equals("/")),"고정 고객 화면 주소 필요");customerOrigin=origin.replaceAll("/$","");}
    private static String text(JsonObject o,String k){return VocIntake.string(o,k);}
    private static JsonObject json(Object... values){return SalesforceTimesaleTransport.json(values);}
    private static JsonObject read(Path p)throws Exception{SalesforceConnection.safe(p);return VocIntake.parseObject(VocIntake.readSmall(p,131072));}
    private static void create(Path p,JsonObject data)throws Exception{SalesforceConnection.safe(p);try(var c=FileChannel.open(p,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){var bytes=java.nio.charset.StandardCharsets.UTF_8.encode(data.toString());while(bytes.hasRemaining())c.write(bytes);c.force(true);}Files.setPosixFilePermissions(p,PosixFilePermissions.fromString("rw-------"));}
    private static JsonObject source(JsonObject row){return row.getAsJsonObject(row.has("crm_source")?"crm_source":"salesforce_case");}
    private static String sourceText(JsonObject row,String field,String stored){var source=source(row);return source.has(field)&&!source.get(field).isJsonNull()?text(source,field):text(row,stored);}
    static String binding(JsonObject row){var s=source(row);return ReviewLedger.hash(json("id",text(s,"Id"),"subject",sourceText(row,"Subject","crm_subject"),"body",sourceText(row,"Description","body")).toString());}
    private void check(JsonObject row)throws Exception{guard.run();VocIntake.require(!Files.exists(root.resolve("stop")),"문의 답변 처리가 중지됐습니다.");String id=text(source(row),"Id");VocIntake.require(allowed.contains(id),"이 가상 문의의 Salesforce 답변 등록 승인이 필요합니다.");}
    private void original(JsonObject row)throws Exception{check(row);var organization=wire.organization(guard);VocIntake.require(SalesforceAdapter.sameId(text(organization,"Id"),org,"00D")&&text(organization,"OrganizationType").equals("Developer Edition")&&!NextAction.bool(organization,"IsSandbox"),"승인 조직과 다릅니다.");String id=text(source(row),"Id");var rows=wire.query("SELECT Id,Subject,Description FROM Case WHERE Id = '"+id+"' LIMIT 2",guard);VocIntake.require(rows.size()==1,"원래 문의를 단일 조회하지 못했습니다.");var current=new JsonObject();current.add("crm_source",rows.get(0));VocIntake.require(binding(row).equals(binding(current)),"Salesforce 원래 문의가 변경되어 답변 등록을 보류합니다.");check(row);}
    private JsonArray comments(String id)throws Exception{guard.run();var rows=wire.query("SELECT Id,ParentId,CommentBody,IsPublished FROM CaseComment WHERE ParentId = '"+id+"' LIMIT 201",guard);VocIntake.require(rows.size()<=200,"문의 댓글 전체 확인 범위 초과");return rows;}
    private static JsonObject match(JsonArray rows,JsonObject request,Set<String> previous){JsonObject found=null;for(var raw:rows){var r=raw.getAsJsonObject();if(previous.contains(text(r,"Id"))||!r.get("CommentBody").equals(request.get("CommentBody")))continue;VocIntake.require(r.get("ParentId").equals(request.get("ParentId"))&&r.get("IsPublished").equals(request.get("IsPublished"))&&text(r,"Id").matches("00a[A-Za-z0-9]{15}"),"공개 답변의 원래 문의·공개 여부 불일치");VocIntake.require(found==null,"같은 본문의 신규 답변 중복으로 확인 보류");found=r.deepCopy();}return found;}
    private JsonObject comment(Path dir,String name,JsonObject request,JsonObject row,boolean maySend)throws Exception{
        Path attempt=dir.resolve(name+"-attempt.json"),verified=dir.resolve(name+"-verified.json");
        Set<String> previous=new HashSet<>();
        boolean started=!Files.notExists(attempt,LinkOption.NOFOLLOW_LINKS);
        JsonObject prior;
        if(started){
            prior=read(attempt);
            VocIntake.require(prior.get("request").equals(request),"원래 답변 등록 요청이 다릅니다.");
            for(var id:prior.getAsJsonArray("previous_ids"))previous.add(id.getAsString());
        }else{
            if(!maySend)return null;
            var ids=new JsonArray();
            for(var raw:comments(text(request,"ParentId")))ids.add(raw.getAsJsonObject().get("Id"));
            prior=new JsonObject();
            prior.add("request",request);
            prior.add("previous_ids",ids);
            for(var id:ids)previous.add(id.getAsString());
        }
        var found=match(comments(text(request,"ParentId")),request,previous);
        if(found==null&&!started){
            original(row);
            create(attempt,prior);
            try{wire.createComment(request,()->{check(row);});}
            catch(Exception uncertain){ /* Confirm against the original; never repeat an uncertain POST. */ }
            found=match(comments(text(request,"ParentId")),request,previous);
        }
        if(found!=null)WorkLifecycle.persist(verified,found);
        return found;
    }

    @Override public JsonObject publish(JsonObject row,ResolutionWorkflow.Actor actor,JsonObject payload)throws Exception{
        var result=resolveReply(row,actor,payload,false);
        VocIntake.require(result.receipt()!=null,"Salesforce 등록 결과를 확인하지 못했습니다. 같은 요청으로 결과만 재조회하며 중복 전송하지 않습니다.");
        return result.receipt();
    }

    @Override public ResolutionWorkflow.ReplyRecovery recover(JsonObject row,ResolutionWorkflow.Actor actor,JsonObject payload)throws Exception{
        return resolveReply(row,actor,payload,true);
    }

    private ResolutionWorkflow.ReplyRecovery resolveReply(JsonObject row,ResolutionWorkflow.Actor actor,JsonObject payload,
                                                            boolean recoverOnly)throws Exception{
        check(row);
        String identity=text(row,"id"),request=text(payload,"id"),body=text(payload,"body"),id=text(source(row),"Id");
        VocIntake.require(UUID.fromString(request).toString().equals(request)&&identity.equals(text(payload,"case_identity"))
            &&!body.isBlank()&&body.length()<=2000,"현재 문의와 직원이 검토한 답변이 필요합니다.");
        Path caseDir=ledger.resolve(identity);
        SalesforceConnection.safe(caseDir);
        Files.createDirectories(caseDir);
        try(var channel=FileChannel.open(caseDir.resolve("reply.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            var lock=WorkLedger.acquire(channel)){
            VocIntake.require(lock.isValid(),"같은 문의의 답변 잠금 필요");
            Path dir=caseDir.resolve(request),file=dir.resolve("claim.json"),publicAttempt=dir.resolve("public-attempt.json");
            SalesforceConnection.safe(dir);
            var claim=json("case_identity",identity,"case_id",id,"request_id",request,"body",body,
                "source_sha256",binding(row),"author",actor==null?"SYNTHETIC_TEST":actor.key());
            if(!Files.notExists(file,LinkOption.NOFOLLOW_LINKS)){
                VocIntake.require(read(file).equals(claim),"원래 직원·본문·문의와 다른 재전송은 허용하지 않습니다.");
            }else if(!recoverOnly){
                Files.createDirectories(dir);
                create(file,claim);
            }
            if(recoverOnly&&Files.notExists(publicAttempt,LinkOption.NOFOLLOW_LINKS)){
                VocIntake.require(Files.notExists(dir.resolve("receipt.json"),LinkOption.NOFOLLOW_LINKS)
                    &&Files.notExists(dir.resolve("public-verified.json"),LinkOption.NOFOLLOW_LINKS)
                    &&Files.notExists(dir.resolve("result-attempt.json"),LinkOption.NOFOLLOW_LINKS)
                    &&Files.notExists(dir.resolve("result-verified.json"),LinkOption.NOFOLLOW_LINKS),"이전 답변 시도 기록의 대조가 필요합니다.");
                return new ResolutionWorkflow.ReplyRecovery("NOT_SENT",null);
            }
            VocIntake.require(!Files.notExists(file,LinkOption.NOFOLLOW_LINKS),"원래 답변 등록 요청이 필요합니다.");
            original(row);
            var pub=comment(dir,"public",json("ParentId",id,"CommentBody",body,"IsPublished",true),row,!recoverOnly);
            if(pub==null)return new ResolutionWorkflow.ReplyRecovery("UNKNOWN",null);
            String audit="[VOC-CASE-RESULT:"+request+"]\n담당자가 검토한 공개 답변을 원래 문의에 등록했습니다.\n공개 답변 ID: "+text(pub,"Id")+
                "\n원문 지문: "+binding(row)+"\n실제 금전 거래·메일·문자·문의 종결은 수행하지 않았습니다.";
            // A proven public reply may still need its one private audit comment.
            var internal=comment(dir,"result",json("ParentId",id,"CommentBody",audit,"IsPublished",false),row,true);
            if(internal==null)return new ResolutionWorkflow.ReplyRecovery("UNKNOWN",null);
            var receipt=json("registered",true,"published",true,"result_recorded",true,"case_id",id,
                "request_id",request,"body",body,"comment_id",text(pub,"Id"),"result_comment_id",text(internal,"Id"),
                "verified_at",clock.instant().toString());
            Path saved=dir.resolve("receipt.json");
            if(!Files.notExists(saved,LinkOption.NOFOLLOW_LINKS)){
                var prior=read(saved);
                receipt.add("verified_at",prior.get("verified_at"));
                VocIntake.require(prior.equals(receipt),"원래 답변 확인 기록과 일치하지 않습니다.");
            }else WorkLifecycle.persist(saved,receipt);
            known.put(identity,row.deepCopy());
            return new ResolutionWorkflow.ReplyRecovery("CONFIRMED",receipt);
        }
    }
    @Override public synchronized String customerDraft(JsonObject row)throws Exception{
        if(row.has("customer_reply_draft")&&!row.get("customer_reply_draft").isJsonNull())return text(row,"customer_reply_draft");
        if(row.has("salesforce_case") && !row.has("crm_source")
            && new JsonPrimitive(MultiOrderResolution.KIND).equals(row.get("kind"))){
            return MultiOrderResolution.verifiedDraft(new ResolutionSources(root.resolve("systems"),null),row);
        }
        if(row.has("salesforce_case")&&!row.has("crm_source")){var parts=new ArrayList<String>();if(row.has("product_answers"))for(var raw:row.getAsJsonArray("product_answers")){var answer=raw.getAsJsonObject();if(answer.has("answer")&&!text(answer,"answer").isBlank())parts.add(text(answer,"answer"));}return parts.isEmpty()?"안녕하세요. 문의 내용을 확인하고 있습니다. 필요한 내용을 확인한 뒤 같은 문의에 안내드리겠습니다.":"안녕하세요. 문의하신 상품 정보를 확인했습니다.\n"+String.join("\n",parts);}
        Path file=root.resolve("existing-case-reply-drafts.json");SalesforceConnection.safe(file);if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return "";
        if(customerDraftCache==null){VocIntake.require(Files.size(file)<=2_000_000,"고객용 초안 보관 크기 확인 필요");customerDraftCache=JsonParser.parseString(Files.readString(file)).getAsJsonObject();VocIntake.require(WorkLedger.integer(customerDraftCache,"schema_version")==1&&NextAction.bool(customerDraftCache,"synthetic")&&text(customerDraftCache,"mode").equals("LIVE_LLM")&&customerDraftCache.getAsJsonObject("drafts").size()<=150,"검증한 가상 문의의 고객용 초안 보관 필요");}
        var entries=customerDraftCache.getAsJsonObject("drafts");String id=text(row,"id");if(!entries.has(id)||!row.has("draft")||!row.has("completion_check"))return "";var entry=entries.getAsJsonObject(id);
        if(!binding(row).equals(text(entry,"source_binding_sha256"))||!ExistingReplyDraftPreparation.basis(row).equals(text(entry,"draft_basis_sha256")))return "";
        String value=text(entry,"text");VocIntake.require(!value.isBlank()&&value.length()<=2000,"고객용 초안 길이 확인 필요");return value;
    }
    @Override public void decorate(JsonObject row,JsonObject view)throws Exception{
        String id=text(row,"id"),caseId=text(source(row),"Id");if(!allowed.contains(caseId)){view.addProperty("can_public_reply",false);view.addProperty("public_reply_block_reason","이 문의의 Salesforce 답변 등록 승인이 필요합니다.");return;}known.put(id,row.deepCopy());view.addProperty("salesforce_case_id",caseId);String suggested=customerDraft(row);if(!suggested.isBlank())view.addProperty("customer_reply_draft",suggested);if(row.has("presentation_transfer")){view.add("presentation_transfer",row.get("presentation_transfer").deepCopy());view.addProperty("headline","타 팀에서 이관받은 문의입니다. 조회 근거와 고객용 초안을 검토해 주세요.");view.addProperty("display_subject","[이관] "+text(view,"subject"));}
        var receipts=receipts(id);boolean verified=!receipts.isEmpty();var delivery=json("state",verified?"CONFIRMED":"NOT_REGISTERED","salesforce_verified",verified);view.add("public_reply_delivery",delivery);if(verified){
            JsonObject latest=receipts.get(receipts.size()-1).getAsJsonObject();
            if(row.has("salesforce_reply_receipts")){
                var stored=row.getAsJsonArray("salesforce_reply_receipts");
                if(!stored.isEmpty()){
                    var recorded=stored.get(stored.size()-1).getAsJsonObject();
                    for(var candidate:receipts)if(text(candidate.getAsJsonObject(),"request_id").equals(text(recorded,"request_id")))latest=candidate.getAsJsonObject();
                }
            }
            view.add("salesforce_receipt",latest.deepCopy());
        }if(!customerOrigin.isBlank())view.addProperty("customer_case_url",customerOrigin+links.path(run,id,binding(row),linkEnd).replace("/timesale-public/","/case-public/"));
    }
    private JsonArray receipts(String id)throws Exception{var out=new JsonArray();Path p=ledger.resolve(id);if(Files.isDirectory(p))try(var dirs=Files.list(p)){for(var d:dirs.toList()){Path f=d.resolve("receipt.json");if(Files.isDirectory(d)&&Files.isRegularFile(f)){var r=read(f);VocIntake.require(NextAction.bool(r,"registered")&&NextAction.bool(r,"published")&&NextAction.bool(r,"result_recorded"),"답변 확인 기록 불일치");out.add(r);}}}return out;}
    JsonObject customerView(String path)throws Exception{
        var m=java.util.regex.Pattern.compile("^/case-public/([a-f0-9-]{36})/([a-f0-9-]{36})/([0-9]{10,12}\\.[A-Za-z0-9_-]{43})(?:/(?:view|style\\.css|viewer\\.js))?$").matcher(path);VocIntake.require(m.matches()&&run.equals(m.group(1)),"현재 문의 한 건의 링크가 필요합니다.");JsonObject row=known.get(m.group(2));VocIntake.require(row!=null,"등록된 문의 링크 필요");links.verify(run,m.group(2),binding(row),m.group(3),linkEnd);var publicRows=new JsonArray();for(var raw:receipts(m.group(2))){var r=raw.getAsJsonObject();VocIntake.require(text(r,"case_id").equals(text(source(row),"Id")),"원래 문의의 답변 확인 기록 필요");publicRows.add(json("body",text(r,"body"),"registered_at",text(r,"verified_at")));}
        var source=source(row);var view=json("case_number",row.has("crm_case_number")?text(row,"crm_case_number"):source.has("CaseNumber")?text(source,"CaseNumber"):"가상 문의","subject",sourceText(row,"Subject","crm_subject"),"description",sourceText(row,"Description","body"),"status",publicRows.isEmpty()?"PENDING":"ANSWERED");view.add("public_replies",publicRows);return view;
    }
    @Override public void close(){SHARED.remove(root,this);if(wire instanceof AutoCloseable c)try{c.close();}catch(Exception ignored){ /* Host retains original results. */ }}
}
