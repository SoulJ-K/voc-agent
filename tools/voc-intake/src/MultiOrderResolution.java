import com.google.gson.*;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Read-only investigation. A model can reference intake positions, never supply a data key. */
final class MultiOrderResolution {
    private MultiOrderResolution() {}
    static final String KIND="MULTI_ORDER_READ";
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("yyyy년 M월 d일 HH:mm").withZone(ResolutionSources.SEOUL);
    private static String text(JsonObject row,String key){return VocIntake.string(row,key);}
    private static void require(boolean ok){VocIntake.require(ok,"주문별 요청과 원본 연결을 다시 확인해 주세요");}
    private static JsonArray links(JsonObject row){return row.getAsJsonObject("intake_review").getAsJsonArray("confirmed_relationships");}

    static boolean applies(JsonObject row){
        if(!row.has("intake_review")||row.has("crm_source")||row.has("order_correction")||row.has("operation")||
            text(row,"customer").startsWith("guest:"))return false;
        var review=row.getAsJsonObject("intake_review");
        return review.has("confirmed_relationships")&&links(row).size()>1&&review.has("request_check")
            && new JsonPrimitive(false).equals(review.get("fallback")) && text(row,"body").contains("재고") && text(row,"body").contains("배송");
    }

    static JsonObject input(JsonObject row){
        var input=ResolutionWorkflow.json("original",ResolutionAgent.withoutCardLikeData(text(row,"body")));
        input.add("multi_order_review",ResolutionAgent.intakeClaims(row));
        return input;
    }

    // Do not allow an unsupported or omitted issue to disappear from the completion check.
    static JsonArray plan(JsonObject row,JsonObject response){
        VocIntake.fields(response,"requests","other_requests");
        require(new JsonPrimitive(false).equals(response.get("other_requests")));
        var requests=row.getAsJsonObject("intake_review").getAsJsonArray("request_check");
        var proposed=VocIntake.array(response,"requests");
        var refs=new HashSet<String>();var used=new HashSet<Integer>();var plan=new JsonArray();
        require(proposed.size()==links(row).size()&&proposed.size()==requests.size()&&proposed.size()<=8);
        for(var entry:proposed){
            var choice=VocIntake.object(entry);
            VocIntake.fields(choice,"link","request","lookup");
            int index=WorkLedger.integer(choice,"link")-1,request=WorkLedger.integer(choice,"request")-1;
            require(index>=0&&index<links(row).size()&&request>=0&&request<requests.size()&&used.add(request));
            var link=links(row).get(index).getAsJsonObject();var check=requests.get(request).getAsJsonObject();
            String ref=text(link,"ref"),issue=text(check,"issue_quote"),desired=text(check,"desired_quote"),lookup=text(choice,"lookup");
            require(ref.startsWith("order:")&&refs.add(ref)&&!issue.isBlank()&&!desired.isBlank()
                &&text(row,"body").contains(issue)&&text(row,"body").contains(desired));
            String a=ResolutionSources.normal(text(link,"quote")),b=ResolutionSources.normal(issue);
            require(!a.isBlank()&&(a.contains(b)||b.contains(a)));
            require(switch(lookup){
                case "STOCK" -> desired.contains("재고");
                case "DELIVERY" -> desired.contains("배송")||desired.contains("도착")||desired.contains("위치");
                default -> false;
            });
            plan.add(ResolutionWorkflow.json("order_id",ref.substring(6),"label",text(link,"label"),
                "lookup",lookup,"issue",issue,"quote",desired));
        }
        var lookups=new HashSet<String>();
        for(var part:plan)lookups.add(text(part.getAsJsonObject(),"lookup"));
        require(lookups.equals(Set.of("STOCK","DELIVERY")));
        return plan;
    }

    record Result(JsonArray checks,String draft,String basis,String team,String missing) {
        boolean complete(){return missing.isBlank();}
        boolean matches(JsonObject row){
            return complete() && new JsonPrimitive(basis).equals(row.get("facts_basis"))
                && checks.equals(row.get("completion_check"));
        }
    }
    private record Finding(String message,String proof,String reference) {}
    static Result inspect(ResolutionSources sources,JsonObject row,JsonArray plan){
        var checks=new JsonArray();var draft=new StringJoiner("\n\n");
        String team="",missing="";
        for(var item:plan){
            var part=item.getAsJsonObject();boolean stock=text(part,"lookup").equals("STOCK");
            String id=text(part,"order_id"),label=text(part,"label");
            var check=ResolutionWorkflow.json("id","Q"+(checks.size()+1),"order_id",id,"role","REQUEST",
                "need",stock?"EXCHANGE_STOCK":"SHIPMENT_LOCATION","quote",text(part,"quote"));
            var evidence=new JsonArray();
            try{
                var order=sources.ownOrder(text(row,"customer"),id);
                require(order!=null && label.equals(text(order,"item")+" · "+text(order,"size")));
                var finding=stock?stock(sources,order):delivery(sources,order);
                String message=label+"\n"+finding.message();
                draft.add(message);
                check.addProperty("status","CONFIRMED");
                check.addProperty("finding",id+" · "+message);
                evidence.add(ResolutionWorkflow.json("order_id",id,"reference",finding.reference(),"fingerprint",finding.proof()));
            }catch(Exception unavailable){
                String problem=label+" ("+id+")의 "+(stock?"같은 옵션 재고 장부":"배송 상태·운송장·위치·도착 예정 시간")+"와 본인 주문을 대조해 주세요.";
                check.addProperty("finding",problem);check.addProperty("status","UNCONFIRMED");
                if(missing.isEmpty()){team=stock?"주문팀":"배송팀";missing=problem;}
            }
            check.add("evidence",evidence);checks.add(check);
        }
        return new Result(checks,missing.isEmpty()?draft.toString():"",ReviewLedger.hash(plan.toString()+"\n"+checks),team,missing);
    }

    // Only the customer-facing text reconstructed from current order evidence can be suggested.
    static String verifiedDraft(ResolutionSources sources,JsonObject row){
        if(!applies(row) || !new JsonPrimitive("READY").equals(row.get("status"))
            || !row.has("order_plan") || !ResolutionCompletion.complete(row))return "";
        var current=inspect(sources,row,row.getAsJsonArray("order_plan"));
        return current.matches(row) && new JsonPrimitive(current.draft()).equals(row.get("draft"))
            ? current.draft() : "";
    }

    static void revalidate(ResolutionSources sources,JsonObject row){
        var result=inspect(sources,row,row.getAsJsonArray("order_plan"));
        if(!result.matches(row))throw new SourcesChanged();
    }

    static final class SourcesChanged extends IllegalArgumentException {
        private static final long serialVersionUID=1L;
    }
    private record Snapshot(JsonObject record,Instant asOf) {}
    private static Snapshot snapshot(ResolutionSources sources,String file,String key,String id)throws Exception{
        Path path=sources.directory.resolve(file);VocInboxRunner.noLinks(path);
        var data=VocInboxRunner.read(path);
        require(NextAction.bool(data,"synthetic"));
        var rows=VocIntake.array(data,"records");require(rows.size()<=1000);
        JsonObject found=null;
        for(var raw:rows){
            var r=VocIntake.object(raw);
            if(id.equals(text(r,key))){require(found==null);found=r;}
        }
        require(found!=null&&!text(found,"reference").isBlank());
        return new Snapshot(found,Instant.parse(text(data,"as_of")));
    }

    private static Finding stock(ResolutionSources s,JsonObject order)throws Exception{
        var snapshot=snapshot(s,"inventory.json","related_order_id",text(order,"id"));
        var r=snapshot.record();var at=Instant.parse(text(r,"observed_at"));
        int total=WorkLedger.integer(r,"on_hand_units"),allocated=WorkLedger.integer(r,"allocated_units"),available=WorkLedger.integer(r,"available_units");
        require(text(order,"item").equals(text(r,"item"))&&text(order,"size").equals(text(r,"size"))
            &&total>=0&&allocated>=0&&allocated<=total&&total-allocated==available
            &&!at.isAfter(snapshot.asOf())&&WorkLedger.integer(r,"reserved_for_this_exchange_units")==0
            &&new JsonPrimitive(false).equals(r.get("exchange_approved")));
        String message=TIME.format(at)+" 기준으로 같은 사이즈의 가용 재고는 "+available+"개입니다. 재고는 변동될 수 있습니다. 교환 신청이나 재고 예약은 진행하지 않았습니다.";
        return new Finding(message,ReviewLedger.hash(order.toString()+"\n"+snapshot),text(r,"reference"));
    }
    private static Finding delivery(ResolutionSources s,JsonObject order)throws Exception{
        String id=text(order,"id");var shipment=s.shipment(id);
        var snapshot=snapshot(s,"carrier-events.json","order_id",id);
        var r=snapshot.record();
        require(shipment!=null&&text(shipment,"tracking").equals(text(r,"tracking"))&&!text(r,"tracking").isBlank());
        var events=VocIntake.array(r,"events");
        Instant latest=null;JsonObject last=null;
        for(var raw:events){
            var event=VocIntake.object(raw);var at=Instant.parse(text(event,"at"));
            require(!at.isAfter(snapshot.asOf())&&(latest==null||at.isAfter(latest)));
            last=event;latest=at;
        }
        require(last!=null&&"IN_TRANSIT".equals(text(last,"status"))&&text(last,"status").equals(text(shipment,"status"))
            &&!text(last,"location").isBlank());
        var estimate=VocIntake.object(r.get("delivery_estimate"));
        require(new JsonPrimitive(false).equals(estimate.get("guaranteed")));
        var start=Instant.parse(text(estimate,"start"));var end=Instant.parse(text(estimate,"end"));
        var published=Instant.parse(text(estimate,"published_at"));
        require(!published.isAfter(snapshot.asOf())&&published.isBefore(end)&&latest.isBefore(end)
            &&start.isBefore(end)&&snapshot.asOf().isBefore(end));
        String until=start.atZone(ResolutionSources.SEOUL).toLocalDate().equals(end.atZone(ResolutionSources.SEOUL).toLocalDate())
            ?DateTimeFormatter.ofPattern("HH:mm").withZone(ResolutionSources.SEOUL).format(end):TIME.format(end);
        String message=TIME.format(latest)+"에 "+text(last,"location")+"에서 이동 중으로 마지막 확인됐습니다. 배송사가 안내한 도착 예정 시간은 "+
            TIME.format(start)+"~"+until+"이며, 실제 도착 시간은 달라질 수 있습니다. 주문은 취소하지 않았습니다.";
        return new Finding(message,ReviewLedger.hash(order.toString()+"\n"+shipment+"\n"+snapshot),text(r,"reference"));
    }
}
