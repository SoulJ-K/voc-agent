import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Salesforce-first customer intake. No local success before independent Case readback. */
final class SalesforcePortalIntake {
    interface Transport {
        JsonObject organization(VisibilityFollowup.Step guard) throws Exception;
        JsonArray find(String subject,VisibilityFollowup.Step guard) throws Exception;
        void create(Path body, VisibilityFollowup.Step guard) throws Exception;
    }
    record Receipt(JsonObject original, JsonObject binding) {}
    private final Path root, policyFile;
    private final JsonObject policy;
    private final Transport transport;
    private final boolean continuous;

    static SalesforcePortalIntake fromHost(Path root) throws Exception {
        return Boolean.getBoolean("voc.portal.salesforce") ? new SalesforcePortalIntake(root,new SfTransport()) : null;
    }
    static SalesforcePortalIntake forTest(Path root,Path absoluteFakeSf) throws Exception {
        return new SalesforcePortalIntake(root,new SfTransport(SalesforceAdapter.SfReader.checkedTestExecutable(absoluteFakeSf)));
    }
    /** Transport injection is a host-only Java test seam; never accepted from HTTP or settings. */
    SalesforcePortalIntake(Path directory,Transport selected) throws Exception {
        root=VocInboxRunner.scratchPath(directory);
        policyFile=root.resolve("salesforce-portal-policy.json");
        policy=VocInboxRunner.read(policyFile);
        continuous=WorkLedger.integer(policy,"schema_version")==2;
        if(continuous) VocIntake.fields(policy,"schema_version","mode","approval_id","approved_synthetic","org_id","customers",
            "owner_id","status","origin","authorized_at","allow_case_create","allow_case_read","notifications_checked",
            "trial_approval_id","trial_case_id","trial_receipt_sha256");
        else VocIntake.fields(policy,"schema_version","approval_id","approved_synthetic","org_id","customer",
            "body_sha256","owner_id","status","origin","valid_from","expires_at",
            "allow_case_create","allow_case_read","notifications_checked","max_cases");
        VocIntake.require((continuous || WorkLedger.integer(policy,"schema_version")==1 && WorkLedger.integer(policy,"max_cases")==1) &&
            NextAction.bool(policy,"approved_synthetic") &&
            NextAction.bool(policy,"allow_case_create") && NextAction.bool(policy,"allow_case_read") &&
            NextAction.bool(policy,"notifications_checked"),"가상 문의의 저장·조회·알림 안전 확인 승인이 필요합니다");
        VocIntake.require(UUID.fromString(text(policy,"approval_id")).toString().equals(text(policy,"approval_id")),"승인 식별자 형식 오류");
        VocIntake.require(SalesforceAdapter.sameId(text(policy,"org_id"),SalesforceAdapter.APPROVED_ORG,"00D") &&
            text(policy,"owner_id").matches("005[A-Za-z0-9]{15}") &&
            !text(policy,"status").isBlank() && !text(policy,"origin").isBlank(),"승인 대상·원문·저장 값 확인 필요");
        if(continuous) {
            VocIntake.require(text(policy,"mode").equals("CONTINUOUS_SYNTHETIC") &&
                !Instant.parse(text(policy,"authorized_at")).isAfter(Instant.now()),"지속 가상 접수 승인 확인 필요");
            var scope=VocInboxRunner.read(root.resolve("resolution-scope.json"));
            var customers=VocIntake.array(policy,"customers");
            VocIntake.require(NextAction.bool(scope,"synthetic") && !customers.isEmpty(),"기존 가상 고객 범위 필요");
            for(var customer:customers) VocIntake.require(customer.getAsString().matches("customer-[a-z0-9-]{1,36}") &&
                VocIntake.array(scope,"customers").contains(customer),"승인한 기존 가상 고객만 지속 접수할 수 있습니다");
            checkTrial();
        } else {
            VocIntake.require(text(policy,"customer").matches("customer-[a-z0-9-]{1,36}") &&
                text(policy,"body_sha256").matches("[a-f0-9]{64}"),"단일 가상 고객과 원문 지문 필요");
            Instant start=Instant.parse(text(policy,"valid_from")),end=Instant.parse(text(policy,"expires_at"));
            VocIntake.require(end.isAfter(start) && !end.isAfter(start.plus(Duration.ofHours(3))),"단일 시험 승인 기간은 최대 3시간입니다");
        }
        transport=Objects.requireNonNull(selected);
    }
    private static String text(JsonObject row,String field) { return VocIntake.string(row,field); }
    /** Recover only journaled attempts. submit() will read back an attempt and never repeat its POST. */
    List<JsonObject> pendingReceipts() throws Exception {
        check();var result=new ArrayList<JsonObject>();
        Path base=root.resolve("salesforce-portal").resolve(text(policy,"approval_id"));
        if(continuous)base=base.resolve("submissions");
        if(!Files.isDirectory(base,LinkOption.NOFOLLOW_LINKS))return result;
        var entries=new ArrayList<Path>();
        if(continuous){try(var paths=Files.list(base)){entries.addAll(paths.filter(p->Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)).sorted().toList());}}
        else entries.add(base);
        for(Path entry:entries){
            VocInboxRunner.noLinks(entry);
            if(!Files.isRegularFile(entry.resolve("binding.json"),LinkOption.NOFOLLOW_LINKS)||!Files.isRegularFile(entry.resolve("attempt.json"),LinkOption.NOFOLLOW_LINKS))continue;
            if(Files.isRegularFile(entry.resolve("verified.json"),LinkOption.NOFOLLOW_LINKS)){
                var verified=VocInboxRunner.read(entry.resolve("verified.json"));
                if(Files.isRegularFile(root.resolve("cases").resolve(ResolutionWorkflow.crmIdentity(text(verified,"Id"))+".json"),LinkOption.NOFOLLOW_LINKS))continue;
            }
            result.add(VocInboxRunner.read(entry.resolve("binding.json")));
        }
        return result;
    }
    static String bodyDigest(String body) { return ReviewLedger.hash(body); }
    private void check() throws Exception {
        VocIntake.require(Files.notExists(root.resolve("stop"),LinkOption.NOFOLLOW_LINKS) &&
            policy.equals(VocInboxRunner.read(policyFile)),"Salesforce 접수 승인이 중지되거나 변경되었습니다");
        if(continuous) checkTrial();
        else {
            Instant now=Instant.now();
            VocIntake.require(!now.isBefore(Instant.parse(text(policy,"valid_from"))) &&
                now.isBefore(Instant.parse(text(policy,"expires_at"))),"Salesforce 접수 승인 기간이 아닙니다");
        }
    }
    private void checkTrial() throws Exception {
        String approval=text(policy,"trial_approval_id");
        VocIntake.require(UUID.fromString(approval).toString().equals(approval) && !approval.equals(text(policy,"approval_id")),"최초 한 건의 시험 승인 식별자 필요");
        Path entry=root.resolve("salesforce-portal").resolve(approval);
        var verified=VocInboxRunner.read(entry.resolve("verified.json"));
        var binding=VocInboxRunner.read(entry.resolve("binding.json"));
        var originalPolicy=VocIntake.object(binding.get("policy"));
        VocIntake.require(text(policy,"trial_case_id").matches("500[A-Za-z0-9]{15}") &&
            text(verified,"Id").equals(text(policy,"trial_case_id")) &&
            ReviewLedger.hash(VocIntake.JSON.toJson(verified)).equals(text(policy,"trial_receipt_sha256")) &&
            WorkLedger.integer(originalPolicy,"schema_version")==1 && NextAction.bool(originalPolicy,"notifications_checked") &&
            text(originalPolicy,"org_id").equals(text(policy,"org_id")) &&
            text(verified,"Description").equals(text(VocIntake.object(binding.get("payload")),"body").strip()),
            "지속 접수 전에 같은 조직의 한 건 저장·재조회 검증 기록이 필요합니다");
    }
    private void checkOrg() throws Exception {
        check();
        var org=transport.organization(this::check);
        check();
        VocIntake.require(SalesforceAdapter.sameId(text(org,"Id"),text(policy,"org_id"),"00D") &&
            text(org,"OrganizationType").equals("Developer Edition") && !NextAction.bool(org,"IsSandbox"),
            "Salesforce 시험 조직이 승인 대상과 다릅니다");
    }
    Receipt submit(ResolutionWorkflow.Actor actor,JsonObject payload,JsonObject context,JsonObject review) throws Exception {
        check();
        VocIntake.require(actor.isCustomer() && (continuous
            ? VocIntake.array(policy,"customers").contains(new JsonPrimitive(actor.customer()))
            : actor.customer().equals(text(policy,"customer")) && bodyDigest(text(payload,"body").strip()).equals(text(policy,"body_sha256"))),
            "이번 Salesforce 시험에서 승인한 가상 고객과 원문만 등록할 수 있습니다");
        String submission=text(payload,"submission_id");
        VocIntake.require(UUID.fromString(submission).toString().equals(submission),"문의 등록 식별자 필요");
        Path entry=root.resolve("salesforce-portal").resolve(text(policy,"approval_id"));
        String key=continuous ? UUID.nameUUIDFromBytes((actor.customer()+":"+submission).getBytes(StandardCharsets.UTF_8)).toString() : submission;
        if(continuous)entry=entry.resolve("submissions").resolve(key);
        VocInboxRunner.noLinks(entry);Files.createDirectories(entry);
        // The external marker stays stable when single-trial permission becomes continuous permission.
        var binding=ResolutionWorkflow.json("customer",actor.customer(),"subject","[VOC-PORTAL-"+submission+"] 가상 고객 문의");
        binding.add("payload",payload.deepCopy());binding.add("origin_context",context.deepCopy());
        if(review!=null)binding.add("intake_review",review.deepCopy());
        binding.add("policy",policy.deepCopy());
        Path claim=entry.resolve("binding.json"),attempt=entry.resolve("attempt.json");
        if(Files.exists(claim,LinkOption.NOFOLLOW_LINKS)) {
            VocIntake.require(VocInboxRunner.read(claim).equals(binding),"승인한 문의 한 건의 기존 등록 내용과 다릅니다");
        } else writeOnce(claim,binding);
        String subject=text(binding,"subject");
        checkOrg();check();
        JsonArray found=transport.find(subject,this::check);check();
        VocIntake.require(found.size()<=1,"동일 등록 표식의 Salesforce 문의가 여러 건입니다");
        if(!Files.exists(attempt,LinkOption.NOFOLLOW_LINKS)) {
            VocIntake.require(found.isEmpty(),"동일 표식의 기존 문의가 있어 새 저장을 보류했습니다");
            var body=ResolutionWorkflow.json("Subject",subject,"Description",text(payload,"body").strip(),
                "Origin",text(policy,"origin"),"Status",text(policy,"status"),"OwnerId",text(policy,"owner_id"));
            Path request=entry.resolve("request-body.json");
            if(Files.exists(request,LinkOption.NOFOLLOW_LINKS))
                VocIntake.require(VocInboxRunner.read(request).equals(body),"원래 Salesforce 저장 요청이 다릅니다");
            else writeOnce(request,body);
            checkOrg();
            // Durable one-shot barrier: lost responses and restarts only read; never repeat POST.
            writeOnce(attempt,binding);
            try { check();transport.create(request,this::check); }
            catch(Exception unknown) { /* Verify the external record instead of retrying creation. */ }
            checkOrg();check();found=transport.find(subject,this::check);check();
        } else {
            VocIntake.require(VocInboxRunner.read(attempt).equals(binding),"원래 저장 시도 기록이 다릅니다");
        }
        VocIntake.require(found.size()==1,"Salesforce 저장 결과 미확인입니다. 같은 문의로 다시 확인해 주세요. 새 저장은 반복하지 않습니다");
        var original=found.get(0).getAsJsonObject();
        VocIntake.require(text(original,"Id").matches("500[A-Za-z0-9]{15}") &&
            !text(original,"CaseNumber").isBlank() && subject.equals(text(original,"Subject")) &&
            text(payload,"body").strip().equals(text(original,"Description")) &&
            text(policy,"origin").equals(text(original,"Origin")) &&
            text(policy,"status").equals(text(original,"Status")) &&
            text(policy,"owner_id").equals(text(original,"OwnerId")) && !NextAction.bool(original,"IsClosed"),
            "Salesforce의 원문·소유자·상태가 저장 요청과 다릅니다");
        SalesforceAutoIntake.created(original);
        check();
        Path verified=entry.resolve("verified.json");
        if(Files.exists(verified,LinkOption.NOFOLLOW_LINKS)) {
            var previous=VocInboxRunner.read(verified);
            VocIntake.require(text(previous,"Id").equals(text(original,"Id")) &&
                text(previous,"CaseNumber").equals(text(original,"CaseNumber")),"이미 확인한 Salesforce 문의의 식별자가 달라졌습니다");
        }
        WorkLifecycle.persist(verified,original);
        return new Receipt(original.deepCopy(),binding);
    }

    private static void writeOnce(Path file,JsonObject value) throws Exception {
        VocInboxRunner.noLinks(file);
        try(var channel=FileChannel.open(file,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
            var bytes=ByteBuffer.wrap((VocIntake.JSON.toJson(value)+"\n").getBytes(StandardCharsets.UTF_8));
            while(bytes.hasRemaining())channel.write(bytes);
            channel.force(true);
        }
    }

    /** Fixed voc alias and Case create only; no browser-supplied URL, org, headers or executable. */
    private static final class SfTransport implements Transport {
        private final Path testExecutable;
        SfTransport() { testExecutable=null; }
        SfTransport(Path fake) { testExecutable=fake; }
        public JsonObject organization(VisibilityFollowup.Step guard) throws Exception {
            return SalesforceAdapter.SfReader.one(run(List.of("data","query","--target-org","voc","--query",
                "SELECT Id, OrganizationType, IsSandbox FROM Organization LIMIT 1","--json"),guard));
        }
        public JsonArray find(String subject,VisibilityFollowup.Step guard) throws Exception {
            VocIntake.require(subject.matches("\\[VOC-PORTAL-[0-9a-f-]{36}\\] 가상 고객 문의"),"고정 문의 표식 필요");
            var result=run(List.of("data","query","--target-org","voc","--query",
                "SELECT Id,CaseNumber,Subject,Description,CreatedDate,Origin,Status,OwnerId,IsClosed FROM Case WHERE Subject = '"+
                    subject+"' LIMIT 2","--json"),guard);
            VocIntake.require(NextAction.bool(result,"done") && !result.has("nextRecordsUrl") &&
                WorkLedger.integer(result,"totalSize")==result.getAsJsonArray("records").size(),"완전한 지정 문의 조회 필요");
            return result.getAsJsonArray("records");
        }
        public void create(Path body,VisibilityFollowup.Step guard) throws Exception {
            run(List.of("api","request","rest",SalesforceConnection.API+"sobjects/Case","--target-org","voc",
                "--method","POST","--header","Sforce-Auto-Assign:FALSE","--body","@"+body.toAbsolutePath(),"--json"),guard);
        }
        private JsonObject run(List<String> args,VisibilityFollowup.Step guard) throws Exception {
            var command=new ArrayList<String>();command.add(testExecutable==null?"sf":SalesforceAdapter.SfReader.checkedTestExecutable(testExecutable).toString());command.addAll(args);
            var builder=new ProcessBuilder(command);builder.environment().clear();
            builder.environment().putAll(SalesforceAdapter.childEnvironment(System.getenv()));
            builder.environment().put("SF_AUTOUPDATE_DISABLE","true");builder.environment().put("SF_DISABLE_TELEMETRY","true");
            guard.run();var process=builder.start();
            try(var pool=Executors.newFixedThreadPool(2)) {
                var stdout=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getInputStream()));
                var stderr=pool.submit(()->SalesforceAdapter.SfReader.boundedBytes(process.getErrorStream()));
                try {
                    VocIntake.require(process.waitFor(30,TimeUnit.SECONDS),"Salesforce 요청 시간 초과");
                    byte[] bytes=stdout.get(2,TimeUnit.SECONDS);stderr.get(2,TimeUnit.SECONDS);
                    VocIntake.require(process.exitValue()==0,"Salesforce 요청 실패");
                    var envelope=VocIntake.parseObject(new String(bytes,StandardCharsets.UTF_8));
                    VocIntake.require(WorkLedger.integer(envelope,"status")==0,"Salesforce 응답 상태 오류");
                    guard.run();return VocIntake.object(envelope.get("result"));
                } catch(Exception failure) { throw new IOException("Salesforce 결과를 확인하지 못했습니다. 원시 응답은 표시하지 않습니다"); }
                finally { process.destroyForcibly();stdout.cancel(true);stderr.cancel(true); }
            }
        }
    }
}
