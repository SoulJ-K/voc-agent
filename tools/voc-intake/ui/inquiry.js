"use strict";
let view = LIVE ? null : JSON.parse(document.getElementById("view-data").textContent);
let pending = null;
let busy = false;
let generation = 0;
let receivedNotice = "";
let draftBlocked=false;
const $ = id => document.getElementById(id);
const set = (id, value) => { $(id).textContent = value == null ? "미확인" : value; };
const fmt = value => {
  if (!value) return "관측 기록 없음";
  const time = new Date(value);
  return Number.isNaN(time.getTime()) ? value : time.toLocaleString("ko-KR", {timeZone:"Asia/Seoul",hour12:false}) + " KST";
};
const roles = {VOC_INTAKE:"문의 접수 담당",ORDER_OPERATIONS:"주문 운영 담당",DISPLAY_REVIEWER:"화면 검토 담당",PAYMENT_REVIEWER:"결제 검토 담당"};
const reviewRequest = data => data?.summary.human_request || data?.summary.review_request;
const itemLabel = id => ({AMOUNT_REVIEW:"금액",CURRENCY_REVIEW:"통화",FILTER_REVIEW:"화면 조회 조건"}[id] || id);
const itemState = state => ({VERIFIED:"현재 검증에서 일치 확인",UNVERIFIED:"현재 검증에서 미확인·불일치",VERIFICATION_PENDING:"보고 수신·검증 대기",REPORTED_PENDING_VERIFICATION:"보고 수신·검증 대기",NEEDS_MORE_INVESTIGATION:"추가조사 필요",JUDGEMENT_RECORDED_NOT_VERIFIED:"판단 메모·검증 아님",OPEN:"검토 필요"}[state] || state || "미확인");
const confirmed = data => data.summary.status === "READY_FOR_CLOSEOUT" && !data.summary.stop_requested && data.summary.last_verified_facts?.accepted === true && data.summary.last_verified_facts?.visible === true;
// A receipt check and a later payment review inspect the shop through different sources.
function merchantEvidence(data) {
  const receipt=data.evidence?.receipt || {};
  if(typeof receipt.accepted === "boolean") {
    return {...receipt,source:"점포 접수 기록",context:"조회 당시"};
  }
  const request=data.summary.review_request, proof=request?.latest_verification;
  const target=data.inquiry.target;
  if(!proof || !request.request_id || request.work_id!==data.inquiry.work_id || request.inquiry_id!==data.inquiry.inquiry_id ||
      proof.request_id!==request.request_id || proof.version!==request.version ||
      !target?.order_id || !target.store_id || !proof.source_fingerprint) return {};
  const records=proof.observations?.observations?.filter(row=>row.tool==="get_merchant_status") || [];
  if(records.length!==1) return {};
  const {arguments:args,response}=records[0], result=response?.data;
  if(response?.status!=="FOUND" || response.source!=="MERCHANT_SOURCE" ||
      response.source_version!==proof.source_fingerprint || !Number.isFinite(Date.parse(response.observed_at)) ||
      args?.order_id!==target.order_id || args?.store_id!==target.store_id ||
      result?.order_id!==target.order_id || result?.store_id!==target.store_id ||
      typeof result.accepted!=="boolean" || typeof result.visible!=="boolean") return {};
  return {...result,observed_at:response.observed_at,source:"결제 검토 중 조회한 점포 기록",context:"결제 검토 당시"};
}
function evidenceControl(name,label,available) {
  const link=$(name+"-link"),panel=$(name+"-panel");
  link.textContent=label;
  set(name+"-panel-label",label);
  link.hidden=!available;
  panel.hidden=!available;
  if(!available) panel.open=false;
  link.setAttribute("aria-expanded",String(panel.open));
}
function nonPaymentHandoff(view, ready, filterWaiting) {
  const s = view.summary;
  const request = s.human_request;
  const intake = roles[s.inquiry_responsible_role] || s.inquiry_responsible_role || "문의 담당 미확인";
  const work = roles[s.work_responsible_role] || s.work_responsible_role || roles[request?.followup_owner] || intake;
  const screen = roles[request?.requested_role] || work;
  const handoff = (headline, title, why, task) => ({headline, title, why, task});
  const attempted = s.status === "RESULT_UNKNOWN" || s.next_action === "READ_EXTERNAL_STATUS_ONLY_NO_RESEND";
  if (s.stop_requested || s.status === "STOPPED") {
    return handoff("자동 처리 중지", work + " · 중지 전 처리 내역 확인",
      attempted ? "주문 전송을 시도한 기록이 있습니다." : "이 문의의 자동 처리가 중지됐습니다.",
      attempted ? "주문을 다시 보내지 말고, 기존 전송 기록과 점포의 접수 결과를 대조해 주세요." : "처리 이력에서 마지막으로 끝난 단계와 남은 일을 확인해 주세요.");
  }
  if (attempted) {
    return handoff("주문 전송 후 접수 결과 미확인", work + " · 점포 접수 여부 확인",
      "앞선 전송이 점포에 반영됐는지 확인이 필요합니다.",
      "주문을 다시 보내지 말고, 기존 전송 기록과 점포의 접수 결과를 대조해 주세요.");
  }
  if (ready) {
    return handoff("점포 주문 목록에서 표시 확인", intake + " · 고객 안내와 문의 마무리",
      "마지막 조회에서 점포가 주문을 접수했고 목록에도 표시된 것을 확인했습니다.",
      "기존 문의에서 고객 안내와 처리 결과를 확인한 뒤 종료 여부를 결정해 주세요.");
  }
  if (s.status === "READY_FOR_CLOSEOUT") {
    return handoff("주문 표시 확인 기록 부족", work + " · 표시 결과 확인",
      "점포 접수와 화면 표시를 모두 확인할 기록이 부족합니다.", "점포 주문 기록과 목록을 확인한 뒤 문의 담당자에게 알려 주세요.");
  }
  if (filterWaiting) {
    if (request.verification_status === "PENDING") {
      return handoff("수정 보고 후 확인 대기", screen + " · 목록 조회 결과 확인",
        "수정 보고는 받았지만 점포 목록을 다시 확인하지 못했습니다.", "같은 주문의 조회 결과와 확인 시각을 확인해 주세요.");
    }
    if (request.verification_status === "UNVERIFIED") {
      return handoff("수정 보고 후 주문 표시 재확인 필요", screen + " · 주문 표시 재확인",
        "수정 보고를 받은 뒤에도 해당 주문의 표시를 확인하지 못했습니다.", "해당 점포의 주문 목록과 조회 조건을 대조해 주세요.");
    }
    if (request.verification_status === "NEEDS_MORE_INVESTIGATION") {
      return handoff("점포 화면 추가 조사 요청", screen + " · 조회 조건 추가 조사",
        "검토자가 주문이 보이지 않는 이유를 더 살펴봐 달라고 요청했습니다.", "같은 점포와 조회 시각의 목록에서 어떤 조건이 주문을 제외하는지 확인해 주세요.");
    }
    const settings = view.evidence?.settings;
    const excluded = settings?.excluded === true && settings.order_status;
    const statusLabel = settings?.order_status === "PAID" ? "결제 완료" : settings?.order_status;
    return handoff("점포의 주문 목록 조건 검토", screen + " · 목록 조건 확인",
      excluded ? `확인 당시 목록에서 ‘${statusLabel}’ 상태의 주문을 제외하고 있었습니다.` : "이 주문에 적용된 목록 조건을 검토할 차례입니다.",
      "이 상태의 주문도 보여야 하는지 확인해 주세요.");
  }
  if (s.status === "RUNNING") {
    return handoff("자동 처리 진행 중", "자동 처리 결과 대기", "처리 중인 문의입니다.", "진행 상황은 기록을 다시 읽어 확인할 수 있습니다.");
  }
  switch (s.next_action) {
    case "WAIT_FOR_DISPLAY_PROCESSING":
      return handoff("점포 목록 반영 대기", work + " · 점포 목록 반영 결과 확인",
        "이 주문의 화면 반영 작업이 대기 중입니다.", "반영 작업이 끝나면 점포 목록에 주문이 보이는지 확인해 주세요.");
    case "REQUEST_EXECUTION_AUTHORITY_REVIEW":
      return handoff("주문 재전송 권한 확인 필요", work + " · 재전송 권한 확인",
        "자동 처리 계정에 이 주문을 다시 보낼 권한이 없습니다.", "권한 관리자에게 이 주문과 점포의 재전송 허용 여부를 확인해 주세요.");
    case "REQUEST_AUTHORIZED_DISPLAY_REPAIR":
      return handoff("점포 목록 반영 실패", work + " · 화면 복구 요청",
        "화면 반영 작업에서 오류가 확인됐습니다.", "화면 관리 담당자에게 해당 주문의 반영 오류를 전달하고 복구 뒤 표시 여부를 확인해 주세요.");
    case "REQUEST_DISPLAY_EVIDENCE":
    case "REQUEST_FRESH_DISPLAY_EVIDENCE":
      return handoff("점포 목록의 조회 기록 필요", work + " · 화면 조회 기록 확인",
        "현재 기록만으로는 주문이 목록에 보이지 않는 이유를 알 수 없습니다.", "같은 주문과 점포의 조회 시각, 조회 조건, 화면 반영 기록을 대조해 주세요.");
    case "ADDITIONAL_INVESTIGATION":
      return handoff("주문 기록 추가 확인 필요", work + " · 거래 기록 다시 확인",
        "조회한 주문·결제·점포 기록만으로는 처리 방법을 정할 수 없었습니다.", "같은 주문의 최근 기록을 다시 대조해 주세요.");
    case "REQUEST_HUMAN_REVIEW":
      return handoff("주문 처리 전 담당자 확인 필요", work + " · 처리 조건 확인",
        "현재 주문은 자동으로 처리할 수 없습니다.", "원문의 주문·점포와 실제 주문·결제 기록을 대조해 처리할 수 있는 상태인지 확인해 주세요.");
    case "REQUEST_EVIDENCE_RECONCILIATION":
      return handoff("점포 화면 기록 불일치", work + " · 목록 기록 대조",
        "화면 반영 기록과 조회 결과가 서로 일치하지 않습니다.", "같은 주문과 점포의 반영 이력, 목록 조건, 표시 당시 결과를 함께 확인해 주세요.");
    case "REASSESS_CURRENT_ORIGINS_NO_RESEND":
      return handoff("주문과 결제 상태 재확인 필요", work + " · 주문·결제 기록 확인",
        "점포 화면을 확인하기 전에 거래 상태를 다시 확인해야 합니다.", "같은 주문의 결제 상태와 점포 접수 기록을 대조해 주세요.");
    case "VERIFY_RESOLUTION":
      return handoff("주문 표시 확인 필요", work + " · 점포 목록 재확인",
        "목록에 주문이 포함된 조회 기록이 있습니다.", "해당 점포에서 원래 문의한 주문이 보이는지 확인해 주세요.");
  }
  return handoff(s.status === "HELD" ? "자동 처리 보류" : "담당자 확인 필요",
    work + " · 남은 처리 확인", "자동 처리만으로는 다음 단계를 확정하지 못했습니다.", "처리 이력에서 마지막으로 확인한 결과와 남은 항목을 확인해 주세요.");
}
function paymentHandoff(s, r) {
  const items=r.items || [];
  const verified=items.filter(item=>item.state==="VERIFIED");
  const remaining=items.filter(item=>item.state!=="VERIFIED" && item.required!==false);
  const names=rows=>rows.map(item=>itemLabel(item.item_id)).join("·");
  const owner=roles[s.work_responsible_role] || "담당 미지정";
  if (r.status==="RESUMED" || s.status==="HELD") {
    const checked=verified.length ? names(verified)+" 확인 완료" : "결제 검토 결과 확인 필요";
    const recorded=r.status==="RESUMED" && s.status==="HELD" && !remaining.length &&
      s.read_only_followup_status==="NEXT_ACTION_RECORDED_NO_EXECUTION";
    const next=recorded && ({
      CHECK_RESEND_SAFETY:["재전송 전 확인","결제 확인은 끝났고 주문은 아직 재전송하지 않았습니다.","점포의 최근 접수 내역과 전송 이력을 대조해, 같은 주문이 중복 접수될 위험이 없는지 확인해 주세요."],
      INVESTIGATE_VISIBILITY:["주문 목록 확인","점포에는 주문이 접수됐지만 목록에서 보이지 않습니다.","점포의 주문 목록에서 이 주문이 조회 조건에 걸리는지 확인해 주세요."],
      VERIFY_RESOLUTION:["표시 문제 확인","후속 조사에서 주문 접수와 목록 표시를 확인했습니다.","처음 문의한 점포와 주문이 맞는지 대조하고 고객에게 안내할 내용을 확인해 주세요."]
    })[s.next_action];
    if(next) return {headline:checked,title:owner+" · "+next[0],why:next[1],task:next[2]};
    return {headline:checked,title:owner+" · 후속 조사 기록 확인",why:"다음 조치를 확정할 근거가 더 필요합니다.",task:"처리 이력에서 마지막 조사 결과와 멈춘 이유를 확인해 주세요."};
  }
  const role=roles[r.requested_role] || "결제 검토 담당";
  const pending=names(remaining) || "검토 항목";
  return {headline:verified.length ? names(verified)+" 확인 완료 · "+pending+" 확인 대기" : "주문과 결제 정보 대조 필요",
    title:role+" · "+pending+" 확인",
    why:verified.length ? names(verified)+" 확인은 끝났습니다." : "주문 기록과 결제 기록에 차이가 있습니다.",
    task:"두 기록의 "+pending+" 값을 대조하고 확인한 항목만 보고해 주세요."};
}
function render() {
  if(!view) return;
  const s = view.summary, i = view.inquiry, r = reviewRequest(view), f = s.last_verified_facts;
  const merchant=merchantEvidence(view);
  const payment=Boolean(s.review_request);
  const ready = confirmed(view);
  set("subject",i.subject); set("target",`주문 ${i.target.order_id} · 점포 ${i.target.store_id}`);
  const filterWaiting = s.status === "WAITING_HUMAN" && r?.needed_action === "REQUEST_SCREEN_FILTER_REVIEW" && !s.stop_requested;
  const handoff=payment && !s.stop_requested && s.status!=="STOPPED" ? paymentHandoff(s,r) : nonPaymentHandoff(view,ready,filterWaiting);
  const title=handoff.headline;
  set("headline",title);set("status-tag","처리 현황");
  $("status-panel").className="status-panel"+(ready ? " verified" : " neutral");
  set("status-caption","");
  set("notice",view.observation_notice + (f ? " 마지막 거래 관측: " + fmt(f.observed_at) : ""));
  set("description",i.description);
  $("identifiers").replaceChildren();
  for (const [label,value] of [["문의",i.inquiry_id],["업무",i.work_id],["출처",i.source_system + " / " + i.source_record_id]]) {
    const p = document.createElement("p");p.textContent=label + " · " + (value || "아직 생성 전");$("identifiers").append(p);
  }
  $("timeline").replaceChildren();
  for (const step of view.timeline) {
    const li=document.createElement("li"),label=document.createElement("span"),actor=document.createElement("span"),time=document.createElement("time");
    const human=step.stage === "SCREEN_REVIEW_ACCEPTED" || step.stage === "SCREEN_REPLY_RECORDED_NO_RESUME";
    li.className=human?"human":"";label.className="step-label";label.textContent=step.label;actor.className="step-actor";actor.textContent=human?"사람 응답":"프로그램";time.dateTime=step.at;time.textContent=fmt(step.at);li.append(label,actor,time);$("timeline").append(li);
  }
  if (!view.timeline.length) {const li=document.createElement("li");li.textContent="아직 완료로 확인된 단계가 없습니다.";$("timeline").append(li);}
  set("needed-title",handoff.title);
  set("needed-why",handoff.why);
  set("needed-task",handoff.task);
  set("held",merchant.accepted===true ? "점포에 접수된 주문입니다." : merchant.accepted===false ? "마지막 점포 조회에서 주문이 접수되지 않았습니다." : "점포 접수 여부는 확인되지 않았습니다.");
  set("reviewer",`실행 신원: ${view.reviewer}` + (r && r.accepted_by ? ` · 검토 인수: ${r.accepted_by}` : ""));
  $("accept-button").hidden = !(LIVE && view.actions.accept);
  $("question-button").hidden = !(LIVE && view.actions.question);
  $("report-button").hidden = !(LIVE && view.actions.report);
  $("judgement-button").hidden = !(LIVE && view.actions.judgement);
  $("investigate-button").hidden = !(LIVE && view.actions.investigate);
  set("read-only-note",!LIVE ? "저장된 기록의 읽기 전용 화면입니다. 검토 동작은 로컬 연결 화면에서만 사용할 수 있습니다." : view.reviewer === "읽기 전용" ? "읽기 전용으로 실행했습니다. 검토 동작은 제공하지 않습니다." : "");
  $("results").replaceChildren();
  const customerDelivery=view.closeout_assessment?.customer_delivery;
  const rows=[["점포 주문 접수",merchant.accepted==null ? "미확인" : merchant.accepted ? "조회 당시 접수" : "조회 당시 미접수",merchant.accepted === true],["주문 표시",merchant.visible==null ? "미확인" : merchant.visible ? "조회 당시 표시" : "조회 당시 미표시",merchant.visible === true],["결제 상태",f?.payment_status || "미확인",false],["전체 문의 해결",s.resolved?"해결 기록 있음":"미확정 · 종결 아님",false],["고객 안내",customerDelivery ? customerDelivery.status === "UNKNOWN" ? "미확인 · 이 화면은 발송하지 않음" : customerDelivery.status : s.customer_response_status === "NOT_SENT"?"미발송":s.customer_response_status,false],["문의시스템 반영",view.crm_reflection?.status ?? (s.crm_reflection_status === "NOT_CONNECTED"?"미연결":s.crm_reflection_status),false]];
  for (const [label,value,ok] of rows) {const row=document.createElement("div"),dt=document.createElement("dt"),dd=document.createElement("dd");row.className="result-row";dt.textContent=label;dd.textContent=value;dd.className=ok?"value-ok":"";row.append(dt,dd);$("results").append(row);}
  const evidence=view.evidence || {}, settings=evidence.settings || {};
  const hasReceipt=typeof merchant.accepted==="boolean", hasDisplay=typeof merchant.visible==="boolean";
  const hasFilter=typeof settings.excluded==="boolean";
  set("receipt-story",hasReceipt ? merchant.accepted ? `${merchant.context} 점포에 주문이 접수돼 있었습니다.` : `${merchant.context} 이 주문은 점포에 접수되지 않았습니다.` : "점포가 주문을 받았는지 확인할 기록이 없습니다.");
  evidenceControl("receipt",hasReceipt ? merchant.accepted ? "접수 근거" : "미접수 근거" : "접수 기록 없음",hasReceipt);
  const displayStory=hasDisplay ? merchant.visible ? "조회 당시 점포 목록에 주문이 보였습니다." : "조회 당시 점포 목록에 주문이 보이지 않았습니다." : "점포 목록에 주문이 보이는지는 아직 확인하지 못했습니다.";
  const condition=hasFilter ? settings.excluded ? "화면 조사 때 이 주문의 상태가 목록의 표시 조건에서 빠져 있었습니다." : "화면 조사 때 이 주문의 상태는 목록의 표시 조건에 포함돼 있었습니다." : "";
  set("settings-story",[displayStory,condition].filter(Boolean).join(" "));
  const displayLabel=hasFilter ? settings.excluded ? "표시 조건에서 빠진 근거" : "표시 조건에 포함된 근거" : merchant.visible ? "표시 근거" : "미표시 근거";
  evidenceControl("settings",hasFilter || hasDisplay ? displayLabel : "표시 기록 없음",hasFilter || hasDisplay);
  $("progress-rail").replaceChildren();
  const chip=(label,kind)=>{const li=document.createElement("li");li.className=kind;li.textContent=(kind === "complete" ? "✓ " : kind === "current" ? "! " : "")+label;$("progress-rail").append(li);};
  if(view.timeline.some(step=>step.stage === "DECIDED")) chip("원본 조사 기록", "complete");
  if(merchant.accepted === true) chip("독립 접수 확인", "complete");
  if(merchant.visible === true) chip("저장 관측에서 표시 확인", "complete");
  chip(title, ready ? "neutral" : s.status === "RUNNING" && !s.stop_requested ? "neutral" : "current");
  const reflection=view.crm_reflection;
  set("crm-reflection",reflection ? `문의시스템 반영 · ${reflection.status ?? "미확인"} — ${reflection.message ?? "반영 상태 설명 없음"}${reflection.source_case_id ? " · 원문의 " + reflection.source_case_id : ""}${reflection.last_verified_at ? " · 확인 " + fmt(reflection.last_verified_at) : ""} · 업무 결과·문의 해결과 별개입니다.` : `문의시스템 반영 · ${s.crm_reflection_status === "NOT_CONNECTED" ? "미연결" : s.crm_reflection_status ?? "미확인"} · 업무 결과·문의 해결과 별개입니다.`);
  const evidenceRows=(id,rows)=>{
    $(id).replaceChildren();
    for(const [label,value] of rows) {const row=document.createElement("div"),dt=document.createElement("dt"),dd=document.createElement("dd");row.className="result-row";dt.textContent=label;dd.textContent=value==null?"미확인":String(value);row.append(dt,dd);$(id).append(row);}
  };
  const merchantRows=[
    ["조회한 곳",merchant.source],["주문번호",i.target.order_id],["점포번호",i.target.store_id],
    ["조회 시각",merchant.observed_at ? fmt(merchant.observed_at) : null]
  ];
  const receiptRows=hasReceipt ? [...merchantRows,["조회 결과",merchant.accepted ? "점포 접수" : "점포 미접수"]] : [];
  if(merchant.receipt_id) receiptRows.push(["접수번호",merchant.receipt_id]);
  if(merchant.accepted_at) receiptRows.push(["접수 시각",fmt(merchant.accepted_at)]);
  evidenceRows("receipt-evidence",receiptRows);
  set("review-story",payment ? (r.status==="RESUMED" ? "결제 검토 결과" : r.status==="PARTIALLY_VERIFIED" ? "일부 확인 · 미해결 항목 있음" : "결제 검토 항목") : "");
  $("review-link").hidden=!payment;$("review-panel").hidden=!payment;
  const reviewRows=payment ? (r.items || []).map(item=>[itemLabel(item.item_id),`${itemState(item.state)} — ${item.question || "요청된 범위 확인"}`]) : [];
  if(payment)for(const row of r.observations?.observations || []){const data=row.response?.data;if(data && ["get_order","get_payment"].includes(row.tool))reviewRows.push([row.tool === "get_order" ? "요청 당시 주문 원본" : "요청 당시 결제 원본",`${data.amount ?? "미확인"} ${data.currency ?? "미확인"} · 현재 재조회 아님`]);}
  evidenceRows("review-items",reviewRows);
  const used=settings.used_conditions;
  const usage=used ? `주문번호 일치 ${used.order_matches ? "확인" : "불일치"} · 점포번호 일치 ${used.store_matches ? "확인" : "불일치"} · 상태 포함 ${used.status_included ? "예" : "아니오"} → ${used.included ? "포함" : "제외"}` : "미확인";
  const implementation=settings.implementation_observation;
  const method=implementation ? `${implementation.class_name}#${implementation.method_name}${implementation.method_descriptor}` : "미확인";
  const debug=implementation ? `${implementation.debug_file ?? "파일명 미확인"} · 행 ${implementation.debug_line ?? "미확인"} (절대 소스 경로 미확인)` : "미확인";
  const settingsRows=hasDisplay ? [...merchantRows,["목록 조회 결과",merchant.visible ? "주문 표시" : "주문 미표시"]] : [];
  if(hasFilter) {
    settingsRows.push(["화면 조사 시각",settings.observed_at ? fmt(settings.observed_at) : null],
      ["당시 주문 상태",settings.order_status],["목록에 포함되는 상태",settings.allowed_statuses?.join(", ")],
      ["설정 이름",settings.configuration_name],["설정 원본",settings.configuration_location],
      ["적용한 조건",usage],["오설정 여부",settings.misconfiguration],["설정 버전",settings.configuration_version],
      ["조회 번호",settings.query_id],["조건을 확인한 코드",method],["코드 위치 정보",debug],
      ["소스 버전",implementation?.source_version],["코드 위치",settings.code_location]);
  }
  evidenceRows("settings-evidence",settingsRows.filter(([,value])=>value!=null && value!=="미확인"));
  set("receipt-notice","");
  set("settings-notice",hasFilter ? "표시 조건은 화면을 조사했을 때의 설정입니다." : "");
  set("owners",`문의 책임: ${roles[s.inquiry_responsible_role] || s.inquiry_responsible_role} · 업무 책임: ${roles[s.work_responsible_role] || s.work_responsible_role || "아직 미정"}`);
  set("evidence-json",JSON.stringify({identifiers:i,evidence,closeout_assessment:view.closeout_assessment,crm_reflection:view.crm_reflection,workflow_status:s.status,stage:s.stage,last_verified_facts:f,screen_analysis:s.screen_analysis,human_request:r,review_request:s.review_request,error:s.error},null,2));
  $("explanation-panel").hidden = !view.explanation;
  $("explanation-panel").open = Boolean(view.explanation) && !ready;
  if(view.explanation) set("explanation-text",view.explanation.explanation);
  renderCloseout();renderDraft();$("refresh").hidden=!LIVE;
}
function renderCloseout() {
  const a=view?.closeout_assessment;set("closeout-story","");$("closeout-evidence").replaceChildren();if(!a)return;

  const symptomText={RESOLVED:"해당 표시 문제 해소 확인",UNRESOLVED:"미해결",UNKNOWN:"미확인"}[a.symptom?.status] ?? "미확인";
  const draftText={UNSAVED:"작성 전 저장본 없음 · 제안 문장 검토 필요",SAVED:"현재 근거의 저장본 있음",REVIEW_REQUIRED:"사실 변경으로 재검토 필요",UNAVAILABLE:"현재 열람 불가"}[a.customer_draft?.status] ?? "미확인";
  const crmText={NOT_CONNECTED:"읽기 미연결",NOT_REFLECTED:"현재 결과 미반영",VERIFIED:"현재 결과 저장 확인",STALE_REFLECTION:"과거 결과만 저장 확인",RESULT_UNKNOWN:"송신 결과불명",HELD:"반영·열람 보류"}[a.crm_reflection?.status] ?? "미확인";
  set("closeout-story",`점포 화면: ${symptomText} · 고객 초안: ${draftText} · 문의 기록: ${crmText}`);
  for(const [key,label] of [["symptom","최초 증상"],["automatic_work","자동 처리"],["human_work","사람의 남은 일"],["external_work","외부 확인 책임"],["customer_draft","고객 초안"],["customer_delivery","고객 발송"],["crm_reflection","CRM 저장 반영"],["case_closeout","문의 종결"]]) {
    const item=a[key];if(!item)continue;
    const row=document.createElement("div"),dt=document.createElement("dt"),dd=document.createElement("dd");row.className="result-row";dt.textContent=label;
    dd.textContent=`${item.reason ?? "미확인"} 다음 행동: ${item.next_action ?? "현재 기록 확인"} · 기록 시점: ${fmt(item.observed_at)}`;row.append(dt,dd);$("closeout-evidence").append(row);
  }
}
function clearDraft() {
  draftBlocked=false;$("draft-section").hidden=true;$("draft-text").value="";$("draft-text").disabled=true;
  $("draft-versions").open=false;$("draft-history").replaceChildren();set("draft-status","");
}
function renderDraft() {
  const d=view?.customer_draft;clearDraft();if(!LIVE) return;
  if(view?.customer_draft_error){$("draft-section").hidden=false;set("draft-status","초안 기록을 확인할 수 없어 초안 열람과 저장을 중지했습니다. 문의 조회와 검토 응답은 계속할 수 있습니다.");return;}
  if(!d)return;
  $("draft-section").hidden=false;$("draft-text").value=d.text;
  set("draft-status",(d.stale ? `근거가 바뀌었습니다. ${d.version}판은 이전 저장본에 남겼습니다. 현재 근거로 새로 작성한 문장을 검토하세요.` : d.version ? `저장된 초안 ${d.version}판` : "확인한 기록으로 작성한 초안 · 아직 저장 전")+" · 고객에게 발송되지 않습니다. 기록을 다시 읽으면 저장 전 수정은 사라집니다.");
  for(const row of d.history){const p=document.createElement("p");p.textContent=`${row.version}판 · ${fmt(row.at)} · ${row.basis===d.basis?'현재 근거':'이전 근거'} — ${row.text}`;$("draft-history").append(p);}
}
function updateControls() {
  document.querySelectorAll("button").forEach(button=>button.disabled=button.id === "refresh" ? !LIVE : busy || !view);
  const locked=!LIVE || busy || draftBlocked || !view?.customer_draft?.editable;
  $("draft-save").disabled=locked;$("draft-text").disabled=locked;
}
function conceal() {
  view=null;pending=null;clearDraft();
  for(const id of ["review-story","review-items","reply-items"]) $(id).replaceChildren();
  for(const id of ["review-link","review-panel","judgement-button","investigate-button"]) $(id).hidden=true;
  $("review-panel").open=false;$("review-link").setAttribute("aria-expanded","false");
  for(const id of ["subject","target","headline","status-tag","status-caption","notice","description","identifiers","timeline","needed-title","needed-why","needed-task","held","reviewer","read-only-note","results","receipt-story","settings-story","closeout-story","closeout-evidence","progress-rail","crm-reflection","receipt-evidence","settings-evidence","receipt-notice","settings-notice","owners","evidence-json","explanation-text","form-title","form-help","view-data"]) $(id).textContent="";
  $("message").value="";$("question-code").value="WHY_BLOCKED";
  for(const id of ["reply-form","explanation-panel","accept-button","question-button","report-button"]) $(id).hidden=true;
  for(const id of ["receipt-panel","settings-panel","history-panel","explanation-panel"]) $(id).open=false;
  for(const name of ["receipt","settings"]) evidenceControl(name,"",false);
  $("status-panel").className="status-panel neutral";
  set("headline","현재 기록 확인 필요");
  set("status-caption","현재 권한·기록 확인 전에는 이전 내용을 표시하지 않습니다.");
  updateControls();
}
function feedback(message,error=false) {set("feedback",(receivedNotice ? receivedNotice+"\n" : "")+message);$("feedback").className="feedback"+(error?" error":"");}
function openForm(kind) {
  if(busy || !LIVE || !view || !view.actions[{ACCEPT:"accept",QUESTION:"question",CORRECTION_REPORTED:"report",JUDGEMENT:"judgement",INVESTIGATE:"investigate"}[kind]]) return;
  const r=reviewRequest(view),payment=Boolean(view.summary.review_request);
  pending={kind,request_id:r.request_id,request_version:r.version,work_id:r.work_id,reply_id:"ui-"+crypto.randomUUID()};
  $("reply-form").hidden=false;$("message").value="";$("message").required=kind!=="ACCEPT";
  $("question-options").hidden=kind!=="QUESTION";$("message-field").hidden=kind==="ACCEPT";
  set("form-title",kind==="ACCEPT"?"화면 검토만 맡습니다":kind==="QUESTION"?"질문하기":"처리 결과 보고");
  set("form-help",kind==="ACCEPT"?"주문 업무 전체를 인계받는 것이 아닙니다. 이 합성 신원으로 화면 필터 검토 범위만 인수합니다.":kind==="QUESTION"?"당시 저장된 근거로 설명합니다. 질문 때문에 새 조회나 처리를 시작하지 않습니다.":"실제 수행한 내용을 적어 주세요. 이 화면이 필터를 고치는 것은 아닙니다. 보고 후 현재 거래·화면을 GET으로 확인합니다.");
  set("submit-reply",kind==="ACCEPT"?"검토 인수 확인":kind==="QUESTION"?"질문 제출":"보고 후 실제 결과 확인");
  if(payment || ["JUDGEMENT","INVESTIGATE"].includes(kind)) {set("form-title",kind==="ACCEPT"?`${payment?"금액·통화":"화면"} 검토만 맡습니다`:kind==="QUESTION"?"항목별 질문":kind==="JUDGEMENT"?"판단 메모":kind==="INVESTIGATE"?"추가조사 요청":"처리 결과 보고");set("form-help",kind==="ACCEPT"?"현재 요청의 검토 범위만 인수합니다. 전체 업무 책임이나 외부 조치 권한을 받지 않습니다.":kind==="CORRECTION_REPORTED"?"선택한 항목의 완료보고를 기록하고 현재 원본을 검증합니다. 필수조건 충족 시 승인된 transport로 읽기전용 판단만 이어가며 주문·금전 조치는 하지 않습니다.":"질문·판단 메모·추가조사는 보고 완료나 조건 충족이 아닙니다. 새 조회·AI·CRM 반영을 시작하지 않습니다.");set("submit-reply",kind==="ACCEPT"?"검토 인수 확인":kind==="CORRECTION_REPORTED"?"보고 후 필수조건 확인":"응답 기록");}
  $("reply-selection").hidden=kind==="ACCEPT";$("reply-items").replaceChildren();
  if(kind!=="ACCEPT")for(const item of r.items || [{item_id:"FILTER_REVIEW"}]){const label=document.createElement("label"),input=document.createElement("input"),text=document.createElement("span");input.type="checkbox";input.value=item.item_id;input.checked=true;text.textContent=itemLabel(item.item_id)+" · "+itemState(item.state);label.append(input,text);$("reply-items").append(label);}
  $("form-title").focus();
}
async function refresh() {
  if(!LIVE) return;
  const ticket=++generation;
  conceal();
  try {
    const response=await fetch("/api/view",{cache:"no-store"});
    if(!response.ok) throw new Error("현재 권한이나 기록을 확인할 수 없습니다. 이전 내용은 숨겼습니다.");
    const data=await response.json();
    if(ticket!==generation) return;
    view=data;render();updateControls();
    feedback("기록을 불러왔습니다.");
  } catch(error) {
    if(ticket!==generation) return;
    conceal();feedback(error.message,true);
  }
}
$("accept-button").addEventListener("click",()=>openForm("ACCEPT"));
$("question-button").addEventListener("click",()=>openForm("QUESTION"));
$("report-button").addEventListener("click",()=>openForm("CORRECTION_REPORTED"));
$("judgement-button").addEventListener("click",()=>openForm("JUDGEMENT"));
$("investigate-button").addEventListener("click",()=>openForm("INVESTIGATE"));
$("cancel-reply").addEventListener("click",()=>{$("reply-form").hidden=true;pending=null;$("reply-items").replaceChildren();$("message").value="";});
$("refresh").addEventListener("click",refresh);
$("draft-save").addEventListener("click",async()=>{
  const d=view?.customer_draft;if(!LIVE || !d?.editable || busy || draftBlocked) return;
  const text=$("draft-text").value;if(!text.trim()){feedback("저장할 고객 안내 문장을 입력하세요.");return;}
  const payload={workflow_id:d.workflow_id,version:d.version,basis:d.basis,text,save_id:crypto.randomUUID()};
  const ticket=++generation;busy=true;updateControls();
  try {
    const res=await fetch("/api/draft",{method:"POST",headers:{"Content-Type":"application/json","X-VOC-Token":document.querySelector('meta[name="csrf-token"]').content},body:JSON.stringify(payload)});
    if(ticket!==generation)return;
    if(res.status===409){draftBlocked=true;set("draft-status","이전 상태에서 편집한 문장 · 저장되지 않았습니다.");feedback("근거나 저장 버전이 변경되어 덮어쓰지 않았습니다. 기록을 다시 읽고 이전 저장본과 비교하세요.",true);return;}
    if(res.status===503){const error=await res.json();if(ticket!==generation)return;if(error.code==="DRAFT_LEDGER_UNAVAILABLE"){await refresh();return;}}
    if(!res.ok)throw new Error();const ack=await res.json();if(ticket!==generation)return;
    if(ack.saved_version!==d.version+1)throw new Error();
    await refresh();if(generation===ticket+1)feedback(view?.customer_draft ? `초안 ${ack.saved_version}판을 저장했습니다. 고객에게 발송되지 않았습니다.` : "초안은 저장했지만 현재 기록을 표시하지 못했습니다. 다시 저장하지 말고 기록을 확인하세요.");
  }catch(error){if(ticket===generation){conceal();feedback("초안 저장 결과를 확인하지 못했습니다. 자동 재시도하지 않습니다. 기록 다시 읽기로 확인하세요.",true);}}
  finally{busy=false;updateControls();}
});
$("reply-form").addEventListener("submit",async event=>{
  event.preventDefault();if(!LIVE || busy || !pending) return;
  const selected=[...$("reply-items").children].map(label=>label.children[0]).filter(input=>input.checked).map(input=>input.value);
  if(pending.kind!=="ACCEPT" && !selected.length){feedback("응답할 항목을 하나 이상 선택하세요.",true);return;}
  const ticket=++generation;
  busy=true;updateControls();feedback("요청을 처리하고 있습니다. 결과를 받기 전에는 반복 제출하지 마세요.");
  const p=pending;
  const body=p.kind==="ACCEPT"?{request_id:p.request_id,request_version:p.request_version,work_id:p.work_id}:{request_id:p.request_id,request_version:p.request_version,work_id:p.work_id,reply_id:p.reply_id,items:selected.map(item_id=>({item_id,kind:p.kind,message:$("message").value,...(p.kind==="QUESTION"?{question_code:$("question-code").value}:{})}))};
  try {
    const response=await fetch(p.kind==="ACCEPT"?"/api/accept":"/api/reply",{method:"POST",headers:{"Content-Type":"application/json","X-VOC-Token":document.querySelector('meta[name="csrf-token"]').content},body:JSON.stringify(body)});
    const data=await response.json();if(!response.ok) throw new Error("수신 결과를 확인하지 못했습니다.");
    receivedNotice="응답은 수신됐습니다. 다시 제출하지 마세요. 업무 검증·CRM 반영은 별도이며 기록에서 확인하세요.";
    if(ticket!==generation) {
      feedback("현재 열람 권한·기록은 별도 확인이 필요합니다. 늦게 받은 이전 화면은 표시하지 않습니다.",true);return;
    }
    if(!data.view || data.view_refresh_required) {
      conceal();
      feedback("최신 화면을 확인하지 못했습니다. ‘기록 다시 읽기’로 현재 권한·기록을 확인하세요.",true);return;
    }
    const oldDraft=view?.customer_draft,edited=$("draft-text").value,wasBlocked=draftBlocked;
    view=data.view;render();$("reply-form").hidden=true;pending=null;$("message").value="";$("reply-items").replaceChildren();
    const latest=view.customer_draft;
    if(oldDraft && latest?.editable && oldDraft.workflow_id===latest.workflow_id && (edited!==oldDraft.text || wasBlocked)) {
      $("draft-text").value=edited;draftBlocked=wasBlocked || oldDraft.basis!==latest.basis || oldDraft.version!==latest.version;
      if(draftBlocked)set("draft-status","이전 상태에서 편집한 문장 · 저장되지 않았습니다. 현재 버전과 근거를 다시 읽고 비교하세요.");
    }
    feedback(p.kind==="ACCEPT"?"화면 검토 범위의 인수를 기록했습니다.":p.kind==="QUESTION"?"질문을 기록했습니다. 아래에서 당시 근거를 확인할 수 있습니다.":confirmed(view)?"실제 합성 조회에서 표시를 확인했습니다. 문의 종결은 별도입니다.":"보고를 받았지만 접수·표시 확인 조건이 부족합니다. 저장된 기록과 현재 검증 상태를 확인하세요.");
    if(view.summary.review_request || ["JUDGEMENT","INVESTIGATE"].includes(p.kind)){const state=data.receipt?.manifest?.state || data.receipt?.receipt_state;feedback(p.kind==="ACCEPT"?"현재 요청의 검토 범위 인수를 기록했습니다.":state==="READ_ONLY_NEXT_ACTION_RECORDED"?"필수조건을 검증하고 읽기전용 다음 판단을 기록했습니다. 외부 조치·문의 해결·발송·종결은 아닙니다.":state==="WAITING_REMAINING_CONDITIONS"?"보고는 수신됐지만 남은 필수조건은 미해결입니다. 항목별 현재 검증 상태를 확인하세요.":state==="RECORDED_FOLLOWUP_HELD_NO_RETRY"?"응답 수신은 보존됐지만 후속 검증·판단은 보류입니다. 다시 제출하지 말고 원래 기록을 확인하세요.":"응답을 기록했습니다. 질문·메모·추가조사·중복으로 새 조사나 외부 조치를 실행하지 않습니다.");}
  } catch(error) {
    if(ticket!==generation) return;
    conceal();
    feedback("수신 결과를 확인하지 못했습니다."+"\n자동 재시도하지 않습니다. ‘기록 다시 읽기’로 수신·검증 상태부터 확인하세요.",true);
  } finally {busy=false;updateControls();}
});
for (const name of ["receipt", "settings", "review"]) {
  const panel=$(name+"-panel"),link=$(name+"-link");
  link.addEventListener("click",()=>{if(!view || busy) return;panel.open=!panel.open;link.setAttribute("aria-expanded",String(panel.open));});
  panel.addEventListener("toggle",()=>link.setAttribute("aria-expanded",String(panel.open)));
}
if(LIVE) {
  // Scrub before the document can enter the history cache, not only after restoration.
  window.addEventListener("pagehide",()=>{++generation;conceal();feedback("현재 권한·기록 확인 전에는 이전 내용을 표시하지 않습니다.");});
  window.addEventListener("pageshow",event=>{if(event.persisted) return refresh();});
  refresh();
} else render();
