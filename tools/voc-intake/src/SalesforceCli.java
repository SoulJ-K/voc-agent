import com.google.gson.*;
import java.nio.file.*;
import java.util.*;

/** 기본 replay/preview 보존. 단일 Scope 명시 정책에서만 호스트 외부 실행 허용. */
public final class SalesforceCli {
    public static void main(String[] args) {System.exit(cli(args,System.out,System.err,null,null));}
    static SalesforceAdapter.Scope scope(Path file) throws Exception {
        JsonObject s=SalesforceConnection.read(file);VocIntake.fields(s,"org_id","case_id","approved_synthetic","subject","description","order_id");
        return new SalesforceAdapter.Scope(VocIntake.string(s,"org_id"),VocIntake.string(s,"case_id"),NextAction.bool(s,"approved_synthetic"),VocIntake.string(s,"subject"),VocIntake.string(s,"description"),VocIntake.string(s,"order_id"));
    }
    /** reader/model 주입은 로컬 검증 및 B 통합용이다. 명령 옵션으로 transport/endpoint를 받지 않는다. */
    static int cli(String[] args,java.io.PrintStream out,java.io.PrintStream err,SalesforceAdapter.Reader testReader,VocIntake.Transport testModel) {
        if(args.length==1 && args[0].equals("--help")) {
            out.println("Salesforce: metadata | receive | preview | show | reflect | recover-readback\nmetadata: 고정 voc Organization 조회만; 고객 Case 목록 조회 없음\nreceive --scope 설정.json --registry 장부 --template 합성문의.json --config 통합설정.json (--model-replay 합성답폴더 또는 --execution-policy 승인정책.json)\npreview|show --scope 설정.json --registry 장부\nreflect --scope 설정.json --registry 장부 --execution-policy 승인정책.json\nrecover-readback --scope 설정.json --registry 장부 --execution-policy 원래정책.json --result-digest 과거64자리지문\n복구는 기존 시도 GET/readback만 수행하며 POST/start/resume/새AI는 하지 않음. 현재 조회권한·원래 고정정책·만료·중지를 검사하며 자동 갱신/우회 없음.\n기본은 replay/preview. 정책 경로는 호스트 전용 단일 합성 Case/유한3시간/고정모델. 실제쓰기는 별도 허용+자동화·알림 안전확인 필수. preview/show는 저장기록이며 현재 외부조회 아님.");return 0;
        }
        try {
            VocIntake.require(args.length>0,"명령 필요");String mode=args[0];
            if(mode.equals("metadata")) {
                VocIntake.require(args.length==1 && testReader==null && testModel==null,"metadata 옵션 금지");
                JsonObject org=SalesforceAdapter.SfReader.organizationMetadata();
                VocIntake.require(SalesforceAdapter.sameId(VocIntake.string(org,"Id"),SalesforceAdapter.APPROVED_ORG,"00D")
                    && VocIntake.string(org,"OrganizationType").equals("Developer Edition") && !NextAction.bool(org,"IsSandbox"),"승인 org 식별 불일치");
                JsonObject report=new JsonObject();for(String k:List.of("Id","OrganizationType","IsSandbox")) report.add(k,org.get(k).deepCopy());
                report.addProperty("scope","ORGANIZATION_METADATA_ONLY_NO_CASE_READ");report.addProperty("actual_salesforce_write_status","BLOCKED");out.println(VocIntake.JSON.toJson(report));return 0;
            }
            VocIntake.require(Set.of("receive","preview","show","reflect","recover-readback").contains(mode),"지원하지 않는 명령");
            boolean live=Arrays.asList(args).contains("--execution-policy");
            Set<String> allowed=mode.equals("receive")?Set.of("--scope","--registry","--template","--config",live?"--execution-policy":"--model-replay"):
                mode.equals("recover-readback")?Set.of("--scope","--registry","--execution-policy","--result-digest"):mode.equals("reflect")?Set.of("--scope","--registry","--execution-policy"):Set.of("--scope","--registry");
            Map<String,String> o=new HashMap<>();for(int i=1;i<args.length;i+=2) {VocIntake.require(i+1<args.length && allowed.contains(args[i]) && !o.containsKey(args[i]),"옵션 누락/중복/미지원");o.put(args[i],args[i+1]);}
            VocIntake.require(o.keySet().equals(allowed),"필수 옵션 필요");SalesforceAdapter.Scope s=scope(Path.of(o.get("--scope")));
            var adapter=new SalesforceAdapter(Path.of(o.get("--registry")),s,testReader==null?new SalesforceAdapter.SfReader(s):testReader);
            SalesforceAdapter.ExecutionPolicy policy=live?SalesforceAdapter.ExecutionPolicy.load(Path.of(o.get("--execution-policy")),s,Path.of(o.get("--registry"))):null;
            if(mode.equals("receive")) {
                VocIntake.Transport model=policy!=null?policy.model(testModel):testModel==null?SalesforceAdapter.replay(Path.of(o.get("--model-replay"))):testModel;
                if(policy!=null) policy.pin();
                Path tool=Path.of(System.getProperty("voc.tool.home","tools/voc-intake")).toAbsolutePath();adapter.receive(Path.of(o.get("--template")),Path.of(o.get("--config")),tool,model);
            }
            JsonObject view=mode.equals("recover-readback")?adapter.recoverReadback(Objects.requireNonNull(policy),o.get("--result-digest")):mode.equals("reflect")?adapter.reflect(Objects.requireNonNull(policy)):mode.equals("preview")?adapter.preview():adapter.show();out.println(VocIntake.JSON.toJson(view));
            if(Set.of("reflect","recover-readback").contains(mode)) return VocIntake.string(view,"status").equals("VERIFIED")?0:2;
            if(mode.equals("receive") && Set.of("HELD","RESULT_UNKNOWN","STOPPED").contains(VocIntake.string(view.getAsJsonObject("business_result"),"status"))) return 2;return 0;
        } catch(Exception failure) {err.println("BLOCKED_OR_FAILED: Salesforce 어댑터 실행 불가. 원시 sf 응답/오류는 공개하지 않습니다.");return 1;}
    }
}
