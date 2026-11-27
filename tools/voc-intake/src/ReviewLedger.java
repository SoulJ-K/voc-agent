import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** 사람 검토 이벤트의 상태 전이. 검토 인수와 업무 전체 인수·실행 허가를 구분한다. */
public final class ReviewLedger {
    static final Set<String> EVENTS=Set.of("HUMAN_REVIEW_CREATED","HUMAN_REVIEW_ACCEPTED","HUMAN_REPLY_RECEIVED","HUMAN_REPLY_VERIFIED","HUMAN_REVIEW_WITHDRAWN");
    /** Unmarked stored receipts retain legacy semantics, including historical request digests. */
    static int replyProjection(JsonObject event) {
        if(!event.has("review_projection_version")) return 1;
        int version=WorkLedger.integer(event,"review_projection_version");
        VocIntake.require(VocIntake.string(event,"type").equals("HUMAN_REPLY_RECEIVED"),"사람 응답에만 투영 버전을 사용할 수 있습니다");
        if(version==4) {
            boolean investigation=false;
            Set<String> questions=new HashSet<>();
            for(JsonElement row:event.getAsJsonObject("data").getAsJsonObject("reply").getAsJsonArray("items")) {
                JsonObject item=row.getAsJsonObject();
                String kind=VocIntake.string(item,"kind");
                investigation |= kind.equals("INVESTIGATE");
                if(kind.equals("QUESTION")) questions.add(VocIntake.string(item,"item_id"));
            }
            VocIntake.require(investigation && (questions.isEmpty()? !event.has("question_answers")
                : event.has("question_answers") && questions.equals(event.getAsJsonObject("question_answers").keySet())),"추가조사 수신 항목과 보관한 답변 불일치");
        } else VocIntake.require(version==2 && !event.has("question_answers") || version==3 && event.has("question_answers"),"지원하지 않는 사람 응답 투영 버전");
        return version;
    }
    static String operationKey(String type,JsonObject data) {return switch(type) {case "HUMAN_REPLY_RECEIVED" -> VocIntake.string(data,"request_id")+":"+VocIntake.string(data.getAsJsonObject("reply"),"reply_id");case "HUMAN_REPLY_VERIFIED" -> VocIntake.string(data,"verification_id");default -> "";};}
    static String hash(String text) {try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));} catch(NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}}
    static JsonObject last(JsonObject record,String workId,String type) {
        JsonObject found=null;for(JsonElement row:VocIntake.array(record,"progress_events")) {JsonObject e=row.getAsJsonObject();if(VocIntake.string(e,"work_id").equals(workId) && VocIntake.string(e,"type").equals(type)) found=e;}
        VocIntake.require(found!=null,"필요한 선행 기록 없음: "+type);return found;
    }
    static void validatePolicy(JsonObject policy) {
        VocIntake.fields(policy,"schema_version","synthetic","version","service_actor","service_permissions","required_role","external_action_permission","reviewers");
        VocIntake.require(WorkLedger.integer(policy,"schema_version")==1 && NextAction.bool(policy,"synthetic"),"합성 사람 검토 정책만 허용");VocIntake.string(policy,"version");
        VocIntake.require(VocIntake.string(policy,"service_actor").equals("ORDER_READ_AGENT") && VocIntake.string(policy,"required_role").equals("PAYMENT_REVIEWER") && VocIntake.string(policy,"external_action_permission").equals("NONE"),"사람 검토 정책의 역할·조치 범위 오류");
        VocIntake.require(Set.of("CREATE_REVIEW","VERIFY_REVIEW","RESUME_READ_ONLY","WITHDRAW_REVIEW").containsAll(NextAction.strings(policy,"service_permissions")),"읽기 전용 검토 연결 권한만 허용");
        Set<String> actors=new HashSet<>();for(JsonElement raw:VocIntake.array(policy,"reviewers")) {
            JsonObject actor=VocIntake.object(raw);VocIntake.fields(actor,"actor","role","active","work_ids","order_ids","store_ids","permissions");
            VocIntake.require(actors.add(VocIntake.string(actor,"actor")),"검토자 중복");VocIntake.string(actor,"role");NextAction.bool(actor,"active");
            for(String key:List.of("work_ids","order_ids","store_ids")) NextAction.strings(actor,key);
            VocIntake.require(("ORDER_TRANSFER_REQUESTER".equals(VocIntake.string(actor,"role")) ? Set.of("REQUEST_TRANSFER") : Set.of("ACCEPT_REVIEW","RESPOND_REVIEW")).containsAll(NextAction.strings(actor,"permissions")),"검토 인수·응답만 허용");
        }
    }
    static void service(JsonObject policy,String actor) {service(policy,actor,"CREATE_REVIEW");}
    static void service(JsonObject policy,String actor,String permission) {validatePolicy(policy);VocIntake.require(VocIntake.string(policy,"service_actor").equals(actor) && NextAction.strings(policy,"service_permissions").contains(permission),"검토 연결 실행 계정·현재 작업 권한 불일치");}
    static void reviewer(JsonObject policy,JsonObject request,String actor,String permission) {
        scopedGrant(policy,request,actor,permission,VocIntake.string(request,"requested_role"));
    }
    static void scopedGrant(JsonObject policy,JsonObject request,String actor,String permission,String role) {
        validatePolicy(policy);JsonObject scope=request.getAsJsonObject("workflow_policy");
        for(JsonElement row:policy.getAsJsonArray("reviewers")) {JsonObject grant=row.getAsJsonObject();if(VocIntake.string(grant,"actor").equals(actor)) {
            VocIntake.require(NextAction.bool(grant,"active") && role.equals(VocIntake.string(grant,"role")) && NextAction.strings(grant,"work_ids").contains(VocIntake.string(request,"work_id")) && (!request.has("payment_work_id") || NextAction.strings(grant,"work_ids").contains(VocIntake.string(request,"payment_work_id"))) && NextAction.strings(grant,"order_ids").contains(VocIntake.string(scope,"order_id")) && NextAction.strings(grant,"store_ids").contains(VocIntake.string(scope,"store_id")) && NextAction.strings(grant,"permissions").contains(permission),"응답자의 현재 역할·업무·주문·점포·권한 불일치");return;
        }}throw new IllegalArgumentException("허용된 검토자 아님");
    }
    static JsonObject active(JsonObject record,String workId,JsonObject data) {
        JsonObject request=request(record,workId,VocIntake.string(data,"request_id"));
        VocIntake.require(WorkLedger.integer(data,"version")==WorkLedger.integer(request,"version"),"사람 요청 버전 불일치");
        VocIntake.require(!Set.of("WITHDRAWN","RESUMED").contains(VocIntake.string(request,"status")),"종료·철회·재개된 사람 요청");
        VocIntake.require(Set.of("WAITING_FOR_HUMAN_REVIEW","HUMAN_REVIEW_VERIFIED").contains(VocIntake.string(WorkLifecycle.selected(record,workId),"execution_status")),"현재 사람 검토를 받는 업무가 아님");return request;
    }
    static JsonObject build(JsonObject record,String workId,JsonObject reviewPolicy) {
        return build(record,workId,reviewPolicy,false);
    }
    static JsonObject build(JsonObject record,String workId,JsonObject reviewPolicy,boolean mixed) {
        service(reviewPolicy,VocIntake.string(reviewPolicy,"service_actor"));JsonObject decision=last(record,workId,"NEXT_ACTION_RECORDED"),observations=last(record,workId,"OBSERVATIONS_RECORDED").getAsJsonObject("data").getAsJsonObject("observations"),policy=WorkLifecycle.startPolicy(WorkLifecycle.startEvent(record,workId));
        JsonObject proposal=decision.getAsJsonObject("data").getAsJsonObject("proposal");NextAction.validate(workId,policy,observations,proposal.toString());
        boolean mismatch=NextAction.strings(proposal,"reason_codes").equals(Set.of("PAYMENT_ORDER_MISMATCH"));
        VocIntake.require(mixed || mismatch,"현재 연결은 주문·결제 금액/통화 충돌 검토에 한정됩니다. 다른 사유를 임의 승인 요청으로 바꾸지 않습니다.");
        JsonObject request=new JsonObject();
        request.addProperty("request_id","HR-"+hash(workId+"\u0000"+VocIntake.string(decision,"event_id")));request.addProperty("version",1);request.addProperty("work_id",workId);request.add("inquiry_id",record.get("inquiry_id").deepCopy());request.add("decision_event_id",decision.get("event_id").deepCopy());
        request.addProperty("scope","PAYMENT_CONSISTENCY_REVIEW_ONLY");request.addProperty("requested_role","PAYMENT_REVIEWER");request.addProperty("held_action","NO_EXTERNAL_ACTION; REASSESS_READ_ONLY_AFTER_VERIFICATION");
        request.addProperty("needed_action","주문·결제 원본 충돌의 판단·추가조사를 요청합니다. 정정 결과 보고는 원본 재조회 후 확인합니다. 환불·추가결제·결제취소 실행 요청이나 허가가 아닙니다.");
        request.addProperty("response_draft","원본 사이에 다른 값이 있어 추가 확인 중입니다. 원인이나 해결 완료는 아직 확인되지 않았습니다.");
        request.add("deadline",JsonNull.INSTANCE);request.addProperty("followup_owner","ORDER_OPERATIONS");request.addProperty("followup_schedule","NOT_CONFIGURED");request.addProperty("fallback_role","VOC_INTAKE");
        request.add("workflow_policy",policy.deepCopy());request.add("review_policy",reviewPolicy.deepCopy());request.add("observations",observations.deepCopy());request.add("unknowns",proposal.get("unknowns").deepCopy());request.add("inferences",new JsonArray());
        JsonArray items=new JsonArray();
        if(mismatch) {
            JsonObject order=response(observations,"get_order").getAsJsonObject("data"),payment=response(observations,"get_payment").getAsJsonObject("data");
            if(order.get("amount").getAsBigDecimal().compareTo(payment.get("amount").getAsBigDecimal())!=0)
                items.add(item("AMOUNT_REVIEW","금액이 다른 이유와 필요한 처리를 판단해주세요. 정정 완료보고만으로 금액 일치를 확정하지 않습니다."));
            if(!order.get("currency").equals(payment.get("currency")))
                items.add(item("CURRENCY_REVIEW","통화가 다른 이유와 필요한 처리를 판단해주세요. 정정 완료보고만으로 통화 일치를 확정하지 않습니다."));
        }
        if(mixed) {
            JsonObject peer=DepartmentWork.find(record,"PAYMENT_ISSUE");
            VocIntake.require(peer!=null && "ORDER_VISIBILITY".equals(VocIntake.string(WorkLifecycle.selected(record,workId),"classification_code")),"같은 문의의 주문·결제 업무 필요");
            request.add("payment_work_id",peer.get("work_id").deepCopy());
            request.addProperty("followup_owner","PAYMENT_OPERATIONS");
            if(!DepartmentWork.amountOnly(record) || !mismatch) {
                items.add(item("PAYMENT_CLAIM_REVIEW","신고된 결제 이상을 확인할 자료와 남은 판단을 기록해 주세요. 단건 결제 원본만으로 중복 청구 등은 확인할 수 없습니다."));
                request.addProperty("needed_action","결제 담당자가 접수 원문과 결제 근거를 대조하고, 확인할 수 없는 부분은 추가 자료와 함께 남겨 주세요.");
            }
        }
        VocIntake.require(!items.isEmpty(),"요청할 원본 충돌이 없음");request.add("items",items);return request;
    }
    static JsonObject item(String id,String question) {JsonObject item=new JsonObject();item.addProperty("item_id",id);item.addProperty("question",question);item.addProperty("required",true);return item;}
    static JsonObject response(JsonObject observations,String tool) {for(JsonElement row:VocIntake.array(observations,"observations")) {JsonObject r=row.getAsJsonObject();if(VocIntake.string(r,"tool").equals(tool)) return r.getAsJsonObject("response");}throw new IllegalArgumentException("원본 근거 누락");}
    static JsonObject explanation(JsonObject request,JsonObject question) {
        String code=VocIntake.string(question,"question_code");VocIntake.require(Set.of("WHY_TARGET","WHY_ME","WHY_POLICY","WHY_BLOCKED","OTHER").contains(code),"모르는 근거 질문 종류");
        String text=switch(code) {
            case "WHY_TARGET" -> "접수의 주문 단서와 시험 조회 정책이 지정한 주문을 조사했습니다. 기록된 주문·결제·점포 원본의 연결을 대조했습니다. 접수자의 주장은 원본 사실이나 권한 자체가 아닙니다.";
            case "WHY_ME" -> "이 요청은 시험 정책의 PAYMENT_REVIEWER 역할에게 필요한 충돌 검토만 부탁합니다. 전체 주문 업무의 인계나 금전 조치 권한 부여가 아닙니다.";
            case "WHY_POLICY" -> "당시 조회·판단 정책과 사람 검토 정책을 함께 표시합니다. 외부 조치 권한은 NONE이며 고객 발송·환불·추가결제·결제취소를 허용하지 않습니다.";
            case "WHY_BLOCKED" -> request.has("payment_work_id") ? VocIntake.string(request,"needed_action") : "당시 주문·결제 원본의 금액 또는 통화가 달라 검토를 요청했습니다. 원인·해결은 미확인입니다. 질문에 답한 것만으로 조건을 해소하거나 작업을 재개하지 않습니다.";
            default -> "기록만으로 이 질문의 답을 확정할 수 없습니다. 아래는 당시 근거이며 새 조사를 실행한 결과가 아닙니다. 추가조사가 필요하면 별도 항목으로 요청해주세요.";
        };
        JsonObject answer=new JsonObject();answer.add("item_id",question.get("item_id").deepCopy());answer.addProperty("question_code",code);answer.addProperty("basis","HISTORICAL_REQUEST_SNAPSHOT");answer.addProperty("explanation",text);
        for(String key:List.of("workflow_policy","review_policy","observations","unknowns","inferences")) answer.add(key,request.get(key).deepCopy());return answer;
    }
    static void validateReply(JsonObject request,JsonObject data) {
        VocIntake.fields(data,"request_id","version","actor","review_policy","reply");JsonObject reply=VocIntake.object(data.get("reply"));VocIntake.fields(reply,"request_id","request_version","reply_id","work_id","items");
        VocIntake.require(reply.get("request_id").equals(request.get("request_id")) && reply.get("work_id").equals(request.get("work_id")) && WorkLedger.integer(reply,"request_version")==WorkLedger.integer(request,"version"),"응답 요청·버전·업무 불일치");
        VocIntake.require(VocIntake.string(reply,"reply_id").matches("[A-Za-z0-9_-]{1,100}"),"응답 번호 형식 오류");reviewer(data.getAsJsonObject("review_policy"),request,VocIntake.string(data,"actor"),"RESPOND_REVIEW");
        Set<String> expected=new HashSet<>();for(JsonElement item:request.getAsJsonArray("items")) expected.add(VocIntake.string(item.getAsJsonObject(),"item_id"));Set<String> seen=new HashSet<>();JsonArray items=VocIntake.array(reply,"items");VocIntake.require(!items.isEmpty(),"빈 항목 응답");
        for(JsonElement raw:items) {JsonObject item=VocIntake.object(raw);VocIntake.require(seen.add(VocIntake.string(item,"item_id")) && expected.contains(VocIntake.string(item,"item_id")),"중복·미요청 응답 항목");
            String kind=VocIntake.string(item,"kind");VocIntake.require(Set.of("QUESTION","CORRECTION_REPORTED","INVESTIGATE","JUDGEMENT").contains(kind),"지원하지 않는 응답 종류");
            if(kind.equals("QUESTION")) {VocIntake.fields(item,"item_id","kind","message","question_code");explanation(request,item);}
            else {VocIntake.fields(item,"item_id","kind","message");VocIntake.require(VocIntake.string(request,"acceptance_status").equals("ACCEPTED") && request.get("accepted_by").equals(data.get("actor")),"검토를 인수한 응답자만 판단·추가조사·처리결과 보고");}
            VocIntake.require(VocIntake.string(item,"message").length()<=2000,"응답 설명 한도 초과");
        }
    }
    static JsonArray outcomes(JsonObject request,JsonObject observations,String sourceVersion) {
        JsonObject policy=request.getAsJsonObject("workflow_policy");NextAction.route(policy,observations);boolean confirmed=true;
        for(JsonElement raw:observations.getAsJsonArray("observations")) {JsonObject response=raw.getAsJsonObject().getAsJsonObject("response");confirmed &= VocIntake.string(response,"status").equals("FOUND") && response.get("source_version").equals(new JsonPrimitive(sourceVersion));}
        JsonObject order=response(observations,"get_order"),payment=response(observations,"get_payment");
        if(confirmed) {JsonObject o=order.getAsJsonObject("data"),p=payment.getAsJsonObject("data"),m=response(observations,"get_merchant_status").getAsJsonObject("data");confirmed=o.get("id").equals(policy.get("order_id")) && o.get("store_id").equals(policy.get("store_id")) && o.get("payment_id").equals(p.get("id")) && p.get("order_id").equals(o.get("id")) && m.get("order_id").equals(o.get("id")) && m.get("store_id").equals(o.get("store_id"));}
        JsonArray result=new JsonArray();for(JsonElement raw:request.getAsJsonArray("items")) {JsonObject item=raw.getAsJsonObject(),out=new JsonObject();String id=VocIntake.string(item,"item_id");out.addProperty("item_id",id);String state="OPEN",reason="NO_CORRECTION_REPORT";
            if(VocIntake.string(item,"state").equals("NEEDS_MORE_INVESTIGATION")) {state="NEEDS_MORE_INVESTIGATION";reason="HUMAN_REQUESTED_INVESTIGATION";}
            if(VocIntake.string(item,"state").equals("JUDGEMENT_RECORDED_NOT_VERIFIED")) {state="JUDGEMENT_RECORDED_NOT_VERIFIED";reason="JUDGEMENT_NOT_EXECUTION_RESULT";}
            if(item.has("reported_reply_id")) {if(id.equals("PAYMENT_CLAIM_REVIEW")) {state="VERIFICATION_PENDING";reason="PAYMENT_CLAIM_REQUIRES_ADDITIONAL_EVIDENCE";} else if(!confirmed) {state="VERIFICATION_PENDING";reason="CURRENT_SOURCE_UNCONFIRMED";} else {
                boolean match=id.equals("AMOUNT_REVIEW")?order.getAsJsonObject("data").get("amount").getAsBigDecimal().compareTo(payment.getAsJsonObject("data").get("amount").getAsBigDecimal())==0:order.getAsJsonObject("data").get("currency").equals(payment.getAsJsonObject("data").get("currency"));state=match?"VERIFIED":"UNVERIFIED";reason=match?"CURRENT_SOURCE_CONSISTENT":"SOURCE_STILL_CONFLICT";
            }}out.addProperty("state",state);out.addProperty("reason",reason);result.add(out);
        }return result;
    }
    static String status(JsonArray outcomes) {
        boolean all=true,any=false,pending=false;for(JsonElement raw:outcomes) {String state=VocIntake.string(raw.getAsJsonObject(),"state");all &= state.equals("VERIFIED");any |= state.equals("VERIFIED");pending |= Set.of("VERIFICATION_PENDING","REPORTED_PENDING_VERIFICATION").contains(state);}
        return all?"READY_TO_RESUME":any?"PARTIALLY_VERIFIED":pending?"VERIFICATION_PENDING":"OPEN";
    }
    static JsonArray requests(JsonObject record,String workId) {
        JsonArray requests=new JsonArray();for(JsonElement row:VocIntake.array(record,"progress_events")) {JsonObject e=row.getAsJsonObject();if(!VocIntake.string(e,"work_id").equals(workId)) continue;if(VocIntake.string(e,"type").equals("HUMAN_REVIEW_CREATED")) {
            JsonObject request=e.getAsJsonObject("data").getAsJsonObject("request").deepCopy();request.add("created_at",e.get("at").deepCopy());request.addProperty("status","OPEN");request.addProperty("delivery_status","LOCAL_QUEUE_VISIBLE");request.addProperty("external_notification_status","NOT_SENT");request.addProperty("acceptance_status","PENDING");request.add("accepted_by",JsonNull.INSTANCE);request.add("replies",new JsonArray());
            for(JsonElement item:request.getAsJsonArray("items")) item.getAsJsonObject().addProperty("state","OPEN");requests.add(request);
        } else if(Set.of("HUMAN_REVIEW_ACCEPTED","TRANSFER_ACCEPTED").contains(VocIntake.string(e,"type"))) {
            JsonObject data=e.getAsJsonObject("data"),request=find(requests,VocIntake.string(data,"request_id"));request.addProperty("acceptance_status","ACCEPTED");request.add("accepted_by",data.get("actor").deepCopy());request.add("accepted_at",e.get("at").deepCopy());
            if("TRANSFER_ACCEPTED".equals(VocIntake.string(e,"type"))) request.addProperty("followup_owner","PAYMENT_OPERATIONS");
        } else if(VocIntake.string(e,"type").equals("HUMAN_REPLY_RECEIVED")) {
            JsonObject data=e.getAsJsonObject("data"),request=find(requests,VocIntake.string(data,"request_id")),reply=data.getAsJsonObject("reply").deepCopy();reply.add("actor",data.get("actor").deepCopy());reply.add("received_at",e.get("at").deepCopy());reply.add("review_policy_version",data.getAsJsonObject("review_policy").get("version").deepCopy());JsonArray answers=new JsonArray();
            for(JsonElement raw:reply.getAsJsonArray("items")) {JsonObject item=raw.getAsJsonObject();if(VocIntake.string(item,"kind").equals("QUESTION")) {
                    JsonObject answer=explanation(request,item);
                    if(replyProjection(e)>=3) {
                        JsonObject saved=e.getAsJsonObject("question_answers");
                        answer.addProperty("explanation",VocIntake.string(saved,VocIntake.string(item,"item_id")));
                        answer.add("question",item.get("message").deepCopy());
                    }
                    answers.add(answer);
                } else {
                JsonObject target=findItem(request,VocIntake.string(item,"item_id"));
                String kind=VocIntake.string(item,"kind");
                if(kind.equals("CORRECTION_REPORTED")) {
                    target.addProperty("state","REPORTED_PENDING_VERIFICATION");
                    target.add("reported_reply_id",reply.get("reply_id").deepCopy());
                } else if(!preservesReport(replyProjection(e),kind,target)) {
                    target.addProperty("state",kind.equals("JUDGEMENT")?"JUDGEMENT_RECORDED_NOT_VERIFIED":"NEEDS_MORE_INVESTIGATION");
                    target.remove("reported_reply_id");
                }
            }}request.addProperty("status",status(request.getAsJsonArray("items")));reply.add("explanations",answers);request.getAsJsonArray("replies").add(reply);
        } else if(VocIntake.string(e,"type").equals("HUMAN_REPLY_VERIFIED")) {
            JsonObject data=e.getAsJsonObject("data"),request=find(requests,VocIntake.string(data,"request_id"));for(JsonElement raw:data.getAsJsonArray("outcomes")) {JsonObject outcome=raw.getAsJsonObject(),item=findItem(request,VocIntake.string(outcome,"item_id"));item.add("state",outcome.get("state").deepCopy());item.add("reason",outcome.get("reason").deepCopy());}
            request.addProperty("status",status(data.getAsJsonArray("outcomes")));request.add("latest_verification",data.deepCopy());request.add("verified_at",e.get("at").deepCopy());
        } else if(VocIntake.string(e,"type").equals("RESUME_AFTER_REVIEW")) {
            JsonObject request=find(requests,VocIntake.string(e.getAsJsonObject("data"),"request_id"));request.addProperty("status","RESUMED");request.add("resumed_run_id",e.get("run_id").deepCopy());request.add("resumed_at",e.get("at").deepCopy());
        } else if(VocIntake.string(e,"type").equals("HUMAN_REVIEW_WITHDRAWN")) {
            JsonObject data=e.getAsJsonObject("data"),request=find(requests,VocIntake.string(data,"request_id"));request.addProperty("version",WorkLedger.integer(request,"version")+1);request.addProperty("status","WITHDRAWN");request.addProperty("delivery_status","LOCAL_QUEUE_WITHDRAWN");request.add("withdrawal_reason",data.get("reason").deepCopy());request.add("withdrawn_at",e.get("at").deepCopy());
        }}return requests;
    }
    static JsonObject find(JsonArray requests,String requestId) {for(JsonElement r:requests) if(VocIntake.string(r.getAsJsonObject(),"request_id").equals(requestId)) return r.getAsJsonObject();throw new IllegalArgumentException("연결된 사람 요청 없음");}
    static JsonObject findItem(JsonObject request,String itemId) {for(JsonElement i:request.getAsJsonArray("items")) if(VocIntake.string(i.getAsJsonObject(),"item_id").equals(itemId)) return i.getAsJsonObject();throw new IllegalArgumentException("연결된 사람 요청 항목 없음");}
    static boolean preservesReport(int version,String kind,JsonObject target) {
        return target.has("reported_reply_id") && (version>=2 && kind.equals("JUDGEMENT") || version>=4 && kind.equals("INVESTIGATE"));
    }
    static JsonObject request(JsonObject record,String workId,String requestId) {for(JsonElement r:requests(record,workId)) if(VocIntake.string(r.getAsJsonObject(),"request_id").equals(requestId)) return r.getAsJsonObject();throw new IllegalArgumentException("선택 업무에 연결된 사람 요청이 아님");}
    static void apply(JsonObject record,JsonObject event) {
        JsonObject data=event.getAsJsonObject("data");String workId=VocIntake.string(event,"work_id");
        if(VocIntake.string(event,"type").equals("HUMAN_REVIEW_WITHDRAWN")) {
            VocIntake.fields(data,"request_id","version","actor","review_policy","reason");active(record,workId,data);service(data.getAsJsonObject("review_policy"),VocIntake.string(data,"actor"),"WITHDRAW_REVIEW");VocIntake.require(VocIntake.string(data,"reason").length()<=2000,"철회 사유 한도 초과");WorkLifecycle.selected(record,workId).addProperty("execution_status","HUMAN_REVIEW_WITHDRAWN");return;
        }
        if(VocIntake.string(event,"type").equals("RESUME_AFTER_REVIEW")) {
            VocIntake.fields(data,"request_id","version","actor","review_policy","workflow_policy","verification_id","source_fingerprint","request_digest");JsonObject request=active(record,workId,data);service(data.getAsJsonObject("review_policy"),VocIntake.string(data,"actor"),"RESUME_READ_ONLY");reviewer(data.getAsJsonObject("review_policy"),request,VocIntake.string(request,"accepted_by"),"RESPOND_REVIEW");WorkLifecycle.validatePolicy(record,workId,data.getAsJsonObject("workflow_policy"));
            VocIntake.require(VocIntake.string(request,"status").equals("READY_TO_RESUME") && VocIntake.string(WorkLifecycle.selected(record,workId),"execution_status").equals("HUMAN_REVIEW_VERIFIED"),"모든 필수조건 검증 전 재개 금지");
            JsonObject proof=request.getAsJsonObject("latest_verification");VocIntake.require(data.get("verification_id").equals(proof.get("verification_id")) && data.get("source_fingerprint").equals(proof.get("source_fingerprint")) && data.get("workflow_policy").equals(proof.get("workflow_policy")) && VocIntake.string(data,"request_digest").equals(hash(request.toString())),"재개 근거·대상·정책·요청 상태 불일치");
            WorkLifecycle.selected(record,workId).addProperty("execution_status","INVESTIGATING");return;
        }
        if(VocIntake.string(event,"type").equals("HUMAN_REPLY_VERIFIED")) {
            VocIntake.fields(data,"request_id","version","actor","review_policy","workflow_policy","verification_id","verification_directory","request_digest","source_fingerprint","observations","outcomes");JsonObject request=active(record,workId,data);service(data.getAsJsonObject("review_policy"),VocIntake.string(data,"actor"),"VERIFY_REVIEW");
            reviewer(data.getAsJsonObject("review_policy"),request,VocIntake.string(request,"accepted_by"),"RESPOND_REVIEW");WorkLifecycle.validatePolicy(record,workId,data.getAsJsonObject("workflow_policy"));
            VocIntake.require(VocIntake.string(data,"request_digest").equals(hash(request.toString())),"검증 중 사람 요청·응답 변경");VocIntake.string(data,"verification_id");VocIntake.string(data,"verification_directory");
            JsonArray expected=outcomes(request,data.getAsJsonObject("observations"),VocIntake.string(data,"source_fingerprint"));VocIntake.require(expected.equals(data.get("outcomes")),"원본과 검증 결과 불일치");
            if(request.has("payment_work_id")) {
                JsonObject peer=WorkLifecycle.selected(record,VocIntake.string(request,"payment_work_id"));
                peer.addProperty("execution_status",status(expected).equals("READY_TO_RESUME")?"PAYMENT_ITEMS_VERIFIED":"ADDITIONAL_EVIDENCE_NEEDED");
            }
            WorkLifecycle.selected(record,workId).addProperty("execution_status",status(expected).equals("READY_TO_RESUME")?"HUMAN_REVIEW_VERIFIED":"WAITING_FOR_HUMAN_REVIEW");return;
        }
        if(VocIntake.string(event,"type").equals("HUMAN_REPLY_RECEIVED")) {
            JsonObject request=active(record,workId,data);
            validateReply(request,data);
            int version=replyProjection(event);
            for(JsonElement raw:data.getAsJsonObject("reply").getAsJsonArray("items")) {
                JsonObject item=raw.getAsJsonObject();
                String kind=VocIntake.string(item,"kind");
                if(kind.equals("QUESTION") || version>=2 && kind.equals("JUDGEMENT")) continue;
                if(!preservesReport(version,kind,findItem(request,VocIntake.string(item,"item_id"))))
                    WorkLifecycle.selected(record,workId).addProperty("execution_status","WAITING_FOR_HUMAN_REVIEW");
            }
            return;
        }
        if(VocIntake.string(event,"type").equals("HUMAN_REVIEW_ACCEPTED")) {
            VocIntake.fields(data,"request_id","version","actor","review_policy");JsonObject request=active(record,workId,data);reviewer(data.getAsJsonObject("review_policy"),request,VocIntake.string(data,"actor"),"ACCEPT_REVIEW");
            VocIntake.require(VocIntake.string(request,"acceptance_status").equals("PENDING"),"이미 인수된 검토 범위를 다른 응답자가 인수하지 않음");
            JsonObject transfer=WorkLifecycle.selected(record,workId).getAsJsonObject("transfer");
            VocIntake.require(transfer==null || !"PENDING".equals(VocIntake.string(transfer,"status")),"별도의 업무 이관 수락 필요");
            if(request.has("payment_work_id")) {
                JsonObject peer=WorkLifecycle.selected(record,VocIntake.string(request,"payment_work_id"));
                peer.addProperty("assignment_status","ASSIGNED");peer.addProperty("acceptance_status","ACCEPTED");
                peer.add("accepted_by",data.get("actor").deepCopy());peer.add("accepted_at",event.get("at").deepCopy());
                peer.add("responsible_role",peer.get("assigned_team").deepCopy());peer.addProperty("execution_status","PAYMENT_REVIEW_IN_PROGRESS");
            }
            return;
        }
        VocIntake.require(VocIntake.string(event,"type").equals("HUMAN_REVIEW_CREATED"),"지원하지 않는 사람 검토 이벤트");VocIntake.fields(data,"request");JsonObject request=VocIntake.object(data.get("request"));
        VocIntake.require(VocIntake.string(WorkLifecycle.selected(record,workId),"execution_status").equals("NEXT_ACTION_RECORDED"),"판단 완료 업무에서만 필요한 사람 요청 생성");
        VocIntake.require(build(record,workId,request.getAsJsonObject("review_policy"),request.has("payment_work_id")).equals(request),"요청 내용·근거·항목 변조");
        if(request.has("payment_work_id")) WorkLifecycle.selected(record,VocIntake.string(request,"payment_work_id")).addProperty("execution_status","AWAITING_PAYMENT_REVIEW");
        WorkLifecycle.selected(record,workId).addProperty("execution_status","WAITING_FOR_HUMAN_REVIEW");
    }
}
