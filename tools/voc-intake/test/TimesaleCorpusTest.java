import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Data-quality checks only. These do not stand in for live-model grouping validation. */
public final class TimesaleCorpusTest {
    private TimesaleCorpusTest() { }
    private static final Pattern LEAK = Pattern.compile(
        "정답|추정.?원인|근본.?원인|대응.?규칙|승인.?규칙|설정.?오류|대상.?목록|eligible|pricing|cluster|" +
        "category|expected|원인[:：]|분류[:：]|해결책[:：]|report_id|campaign_id",Pattern.CASE_INSENSITIVE);
    private static final Pattern PREFIX = Pattern.compile("^\\s*(?:\\[[^]]+\\]|\\d+[.)]|문의\\s*\\d+[:：]|VOC[-_:#])");

    public static void main(String[] args) {
        List<String> reports=TimesaleCorpus.reports();
        require(reports.size()==100,"exactly 100 original reports");
        Set<String> normalized=new HashSet<>();
        for(String body:reports) {
            require(body!=null&&body.length()>=14&&body.length()<=260,"sensible customer-report length");
            require(!body.contains("\n")&&!body.contains("\r"),"one report per body");
            require(!LEAK.matcher(body).find(),"customer observations must not leak analysis answers or labels");
            require(!PREFIX.matcher(body).find(),"no synthetic id or numbered canned prefix in report body");
            require(!body.matches(".*(?:결제됐|결제 완료|환불|반품|배송|출금|매입).*"),"all reports stay in pre-payment price-display scope");
            String plain=Normalizer.normalize(body,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{Punct}\\p{Z}\\s]","");
            require(normalized.add(plain),"100 unique bodies after spacing/case/punctuation normalization");
        }
        boolean immutable=false;
        try {reports.add("cannot append");} catch(UnsupportedOperationException expected) {immutable=true;}
        require(immutable,"source list must be immutable");
        require(reports.equals(TimesaleCorpus.reports()),"repeat calls are stable and contain no clock-generated metadata");
        long shortReports=reports.stream().filter(s->s.length()<35).count();
        long longReports=reports.stream().filter(s->s.length()>80).count();
        long english=reports.stream().filter(s->s.matches(".*[a-zA-Z]{2,}.*")).count();
        long withoutNumbers=reports.stream().filter(s->!s.matches(".*[0-9].*")).count();
        require(shortReports>=12&&longReports>=8,"meaningful short and long writing styles");
        require(english>=5&&withoutNumbers>=65,"mixed English and non-numeric symptom descriptions");
        require(reports.stream().filter(s->s.contains("안 돼요")).count()<20,"avoid one repetitive denial template");
        System.out.println("PASS 100 immutable normalized-unique original reports");
        System.out.println("PASS no analysis answer/label/identifier leakage; all pre-payment scope");
        System.out.println("PASS diverse lengths, indirect descriptions, English mix, numeric and non-numeric styles");
        System.out.println("RESULT count="+reports.size()+" unique="+normalized.size()+" short="+shortReports+" long="+longReports+
            " english="+english+" without_numbers="+withoutNumbers);
    }
    private static void require(boolean okay,String reason) {if(!okay)throw new AssertionError(reason);}
}
