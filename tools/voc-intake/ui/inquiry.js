"use strict";
let view = LIVE ? null : JSON.parse(document.getElementById("view-data").textContent);
let pending = null;
let busy = false;
let generation = 0;
let receivedNotice = "";
let draftBlocked=false;
let displayedPolicyKey="";
const $ = id => document.getElementById(id);
const set = (id, value) => { $(id).textContent = value == null ? "미확인" : value; };
const fmt = value => {
  if (!value) return "관측 기록 없음";
  const time = new Date(value);
  return Number.isNaN(time.getTime()) ? value : time.toLocaleString("ko-KR", {timeZone:"Asia/Seoul",hour12:false}) + " KST";
};
const filterPolicyTask = "이 점포의 승인된 표시 기준을 확인해 주세요. 기준이 없거나 변경이 필요하면 정책 승인 담당자에게 검토를 요청해 주세요.";
const roles = {PAYMENT_OPERATIONS:"결제 운영 담당",VOC_INTAKE:"문의 접수 담당",ORDER_OPERATIONS:"주문 운영 담당",DISPLAY_REVIEWER:"화면 검토 담당",PAYMENT_REVIEWER:"결제 검토 담당"};
const reviewRequest = data => data?.summary.human_request || data?.summary.review_request;
const itemLabel = id => ({PAYMENT_CLAIM_REVIEW:"신고된 결제 이상",AMOUNT_REVIEW:"금액",CURRENCY_REVIEW:"통화",FILTER_REVIEW:"화면 조회 조건"}[id] || id);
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
  if(!proof || !request.request_id || request.work_id!==(data.summary.department_work?.payment?.work_id || data.inquiry.work_id) || request.inquiry_id!==data.inquiry.inquiry_id ||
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
  if (s.next_action === "VERIFY_PAYMENT_FOLLOWUP_EVIDENCE") {
    const conflict = s.payment_followup?.outcome === "EVIDENCE_CONFLICT";
    return handoff("결제 확인 완료 · 주문 재전송 보류", (roles[s.work_responsible_role] || "주문 운영 담당") + " · 점포 접수 기록 확인",
      conflict ? "점포 접수 내역과 전송 기록이 일치하지 않아 주문을 다시 보내지 않았습니다."
        : "대조에 필요한 기록을 읽을 수 없어 주문을 다시 보내지 않았습니다.",
      conflict ? "이 주문의 접수번호를 점포에 확인해 어느 전송 건이 접수됐는지 알려 주세요."
        : "이 주문의 점포 접수 내역과 전송 기록을 조회할 수 있는지 확인해 주세요.");
  }
  if (attempted && s.payment_followup?.outcome === "PRIOR_ATTEMPT_UNCONFIRMED") {
    return handoff("기존 전송 결과 미확인", (roles[s.work_responsible_role] || "주문 운영 담당") + " · 점포 접수번호 확인",
      "시스템이 기존 전송을 찾았지만 점포 접수 결과는 확인되지 않았습니다.",
      "같은 주문이 다시 접수되지 않도록 점포에 앞선 전송의 접수번호를 확인해 주세요.");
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
      filterPolicyTask);
  }
  if (s.status === "RUNNING") {
    return handoff("자동 처리 진행 중", "시스템이 처리하고 있습니다", "", "");
  }
  switch (s.next_action) {
    case "WAIT_FOR_DISPLAY_PROCESSING":
      return handoff("점포 목록 반영 대기", "점포가 주문을 접수했습니다",
        s.display_recheck ? `다음 확인 예정 시각은 ${fmt(s.display_recheck.due_at)}입니다. 작업함이 실행 중이고 조회 권한이 유효하면 최대 ${s.display_recheck.limit}회 확인합니다. 지금까지 ${s.display_recheck.attempts}회 시도했습니다.` : "작업함이 열리면 다음 조회를 예약합니다.", "");
    case "REVIEW_DISPLAY_PROCESSING_QUEUE":
      return handoff("점포 목록 반영 확인 필요", work + " · 반영 작업 확인",
        "자동으로 확인할 수 있는 횟수에 도달했습니다.", "점포 화면 담당자에게 이 주문의 반영 작업이 멈췄는지 확인해 주세요.");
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
    if (recorded && s.next_action==="CHECK_RESEND_SAFETY") {
      return {headline:checked,title:"중복 접수 자동 확인 단계에서 멈췄습니다",
        why:"결제 확인은 끝났습니다. 다음은 시스템이 점포 접수 내역과 전송 이력을 대조할 차례입니다.",
        task:"이 문의에서는 아직 재전송하지 않았습니다. 결제 담당자가 추가로 입력할 내용은 없습니다."};
    }
    const next=recorded && ({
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
function renderInvestigation(check) {
  $("investigation-panel").hidden=!check;
  set("investigation-heading",check ? (check.status==="CHECKED"?"추가조사 결과":"추가조사 보류") : "");
  set("investigation-question",check?.question || "");
  set("investigation-result",check?.result || "");
  const separate=check?.active && check.preserve_case_task && check.human_required && check.task;
  $("investigation-next").hidden=!separate;
  set("investigation-next",separate?(roles[check.owner] || check.owner || "담당자")+" · "+check.task:"");
  const list=$("investigation-evidence");list.replaceChildren();
  for(const row of check?.evidence || []) {
    const li=document.createElement("li"),fact=document.createElement("p"),source=document.createElement("small");
    const reference=document.createElement("details"),label=document.createElement("summary");
    if(row.finding!==check.result) {fact.textContent=row.finding;li.append(fact);}
    label.textContent=[row.source,row.observed_at && fmt(row.observed_at)].filter(Boolean).join(" · ");
    source.textContent=row.result_id || "";
    reference.append(label,source);li.append(reference);list.append(li);
  }
}
const policyStatuses = {
  WAITING_APPROVAL:"표시 기준 승인 대기",
  APPLIED:"표시 기준 적용",
  RETAINED:"기존 표시 기준 유지",
  EXCLUSION_SAVED:"제외 기준 저장",
  FILTER_RETAINED:"현재 목록 필터 유지",
  HELD:"표시 기준 확인 필요"
};
function renderPolicy(policy) {
  const status=policyStatuses[policy?.status];
  const key=policy ? policy.request_id+"-"+policy.status : "";
  if(displayedPolicyKey!==key) {
    $("case-record").open=!policy;
    $("policy-proof").open=policy?.status==="WAITING_APPROVAL";
    displayedPolicyKey=key;
  }
  $("case-record-title").hidden=!status;
  $("policy-panel").hidden=!status;
  set("policy-state",status || "");
  set("policy-owner",policy?.owner ? "담당 · "+policy.owner : "");
  set("policy-title",policy?.decision || status || "");
  set("policy-reason",policy?.reason || "");
  set("policy-source",policy?.source || "");
  const reference=policy?.status==="WAITING_APPROVAL" && policy.request_id
    ? [policy.observed_at && "조회 "+fmt(policy.observed_at),"요청 번호 "+policy.request_id].filter(Boolean).join(" · ") : "";
  set("policy-request-reference",reference);
  const evidence=$("policy-evidence");
  evidence.replaceChildren();
  const observations=Array.isArray(policy?.evidence) ? policy.evidence : [policy?.evidence];
  for(const finding of observations) {
    if(typeof finding!=="string" || !finding) continue;
    const li=document.createElement("li");li.textContent=finding;evidence.append(li);
  }
  $("policy-proof").hidden=!policy?.source && !evidence.children.length;
  const allowed=LIVE && policy?.status==="WAITING_APPROVAL" && policy.can_decide===true;
  $("policy-controls").hidden=!allowed;
  $("policy-approve").hidden=!allowed;
  $("policy-decline").hidden=!allowed;
  $("policy-exclude").hidden=!allowed || !policy.can_save_exclusion;
  set("decline-scope",policy?.can_save_exclusion ? "다음 문의에서 다시 결정합니다." : "이미 승인된 표시 기준을 유지합니다.");
  set("policy-message","");
}

async function decidePolicy(decision) {
  const policy=view?.display_policy;
  if(!LIVE || busy || policy?.status!=="WAITING_APPROVAL" || policy.can_decide!==true) return;
  const ticket=++generation;
  busy=true;updateControls();
  set("policy-message","결정을 저장하는 중입니다.");
  try {
    const response=await fetch("/api/display-policy-decision",{
      method:"POST",
      headers:{"Content-Type":"application/json","X-VOC-Token":document.querySelector('meta[name="csrf-token"]').content},
      body:JSON.stringify({request_id:policy.request_id,version:policy.version,decision})
    });
    if(ticket!==generation) return;
    if(!response.ok) throw new Error();
    const data=await response.json();
    if(ticket!==generation) return;
    if(!data.view) throw new Error();
    view=data.view;render();
    if(data.receipt?.receipt_state==="EVIDENCE_REFRESHED") {
      if(view.display_policy?.status==="WAITING_APPROVAL") {
        set("policy-message","조회 결과가 바뀌었습니다. 새 근거를 확인한 뒤 다시 결정해 주세요.");
      } else if(confirmed(view)) {
        feedback("점포 목록에서 주문을 확인해 승인 요청을 닫았습니다.");
      }
    }
    $(view.display_policy ? "policy-panel" : "case-action").focus();
  } catch(error) {
    if(ticket!==generation) return;
    conceal();
    feedback("결정 결과를 확인하지 못했습니다. 새로고침해 현재 상태를 확인해 주세요.",true);
  } finally {
    busy=false;updateControls();
  }
}
function render() {
  if(!view) return;
  const s = view.summary, i = view.inquiry, r = reviewRequest(view), f = s.last_verified_facts;
  const merchant=merchantEvidence(view);
  const payment=s.review_request;
  const ready = confirmed(view);
  set("subject",i.subject); set("target",`주문 ${i.target.order_id} · 점포 ${i.target.store_id}`);
  const filterWaiting = s.status === "WAITING_HUMAN" && r?.needed_action === "REQUEST_SCREEN_FILTER_REVIEW" && !s.stop_requested;
  let handoff=payment && !s.human_request && !s.payment_followup && !s.stop_requested && s.status!=="STOPPED" ? paymentHandoff(s,payment) : nonPaymentHandoff(view,ready,filterWaiting);
  const transfer=s.department_transfer;
  if(transfer && payment?.request_id===transfer.request_id && s.status==="WAITING_HUMAN" && !s.stop_requested && !s.payment_followup) {
    const states={
      PENDING:["결제팀 이관 요청 · 수락 대기","결제팀 수락 여부를 확인해 주세요."],
      ACCEPTED:["결제팀 이관 수락 · 문의 열림","주문 금액과 결제 승인 금액을 대조하고 차이의 이유를 기록해 주세요."],
      DECLINED:["결제팀 이관 거절 · 문의 열림","거절 사유에 필요한 근거를 보완하고 담당을 다시 협의해 주세요."],
      OVERDUE:["결제팀 미응답 · 문의 열림","문의 접수 담당에게 조정을 요청하고 결제팀의 대체 담당을 확인해 주세요."]
    };
    const [headline,task]=states[transfer.status];
    const why=transfer.reason ? "거절 사유 · "+transfer.reason : "수락 확인 기한 · "+fmt(transfer.due_at);
    handoff={headline,title:roles[s.work_responsible_role]+" · "+transfer.owner,why:transfer.checked_at ? why+" · 미응답 확인 "+fmt(transfer.checked_at) : why,task};
  }
  const check=s.reinvestigation;
  renderInvestigation(check);
  if(check?.active && !s.stop_requested && s.status!=="STOPPED") {
    if(check.human_required && !check.preserve_case_task) {
      handoff={headline:check.status==="HELD"?"추가조사 보류":"추가조사 완료 · 담당자 확인 필요",
        title:roles[check.owner] || check.owner || "담당 확인 필요",why:"",
        task:check.status==="CHECKED" && check.owner==="화면 검토 담당" && s.screen_analysis?.diagnostic_code==="FILTER_EXCLUSION_CONFIRMED" ? filterPolicyTask : check.task};
    } else if(check.preserve_case_task && filterWaiting && r.verification_status==="NEEDS_MORE_INVESTIGATION") {
      // The investigation finished. Keep the independent screen review assignment.
      handoff=nonPaymentHandoff({...view,summary:{...s,human_request:{...r,verification_status:"OPEN"}}},ready,true);
    } else if(!check.preserve_case_task && !check.human_required && s.status!=="WAITING_EXTERNAL") {
      handoff={headline:"추가조사 완료",title:"요청한 항목을 확인했습니다.",why:"",task:""};
    }
  }
  const policy=view.display_policy;
  renderPolicy(policy);
  if(policy?.status==="APPLIED" && ready && !s.stop_requested) {
    handoff={headline:"점포 목록 표시 확인",title:"문의 담당 · 고객 안내",why:"",task:"고객에게 주문이 점포 목록에 표시됐다고 알려 주세요."};
  }
  if(["RETAINED","EXCLUSION_SAVED"].includes(policy?.status) && !s.stop_requested) {
    handoff={headline:"고객 안내",title:"문의 담당 · 표시 기준 안내",why:"",task:"점포가 주문을 받았고, 승인된 표시 기준에 따라 결제 완료 주문은 목록에서 제외된다고 안내해 주세요."};
  }
  if(policy?.status==="FILTER_RETAINED" && !s.stop_requested) {
    handoff={headline:"고객 안내",title:"문의 담당 · 접수 및 목록 조회 결과 안내",why:"",task:"점포가 주문을 받았고, 현재 목록 필터에서는 이 주문이 보이지 않는다고 안내해 주세요."};
  }
  const policyWaiting=policy && ["WAITING_APPROVAL","HELD"].includes(policy.status) && !s.stop_requested && s.status!=="STOPPED";
  const title=policyWaiting ? policyStatuses[policy.status] : handoff.headline;
  set("headline",title);set("status-tag","처리 현황");
  $("status-panel").className="status-panel"+(ready ? " verified" : " neutral");
  set("status-caption","");
  const outcome=s.payment_followup?.outcome;
  const receiptUncertain=["EVIDENCE_CONFLICT","PRIOR_ATTEMPT_UNCONFIRMED","EVIDENCE_UNAVAILABLE"].includes(outcome);
  const acceptedAfterSend=outcome==="CHECKED_NOT_ACCEPTED" && merchant.accepted===true &&
    s.action_id && view.timeline.some(step=>step.stage==="SEND_OBSERVED");
  const comparisonText = {
    CHECKED_NOT_ACCEPTED:acceptedAfterSend ? "결제 확인 뒤 대조 당시에는 접수 기록이 없었습니다. 이후 전송 결과를 다시 조회해 같은 주문의 점포 접수를 확인했습니다." : "결제 확인 뒤 점포 접수 내역과 전송 이력을 대조했습니다. 대조 당시 이 주문의 접수 기록은 없었습니다.",
    ALREADY_ACCEPTED:"결제 확인 뒤 전송 이력과 점포 접수 내역을 대조해 기존 접수를 확인했습니다. 주문을 다시 보내지 않았습니다.",
    PRIOR_ATTEMPT_UNCONFIRMED:"결제 확인 뒤 이전 전송 기록을 찾았습니다. 점포의 접수 결과는 확인되지 않았습니다.",
    EVIDENCE_CONFLICT:"결제 확인 뒤 점포 접수 내역과 전송 이력을 대조하던 중 기록 불일치를 발견했습니다.",
    EVIDENCE_UNAVAILABLE:"결제 확인은 끝났습니다. 주문 접수와 전송 이력의 대조 결과는 확인되지 않았습니다."
  }[outcome] || "";
  const transferEvidence=transfer && payment?.observations?.observations?.filter(row=>["get_order","get_payment"].includes(row.tool)).map(row=>{
    const value=row.response?.data;
    return value ? (row.tool==="get_order"?"주문 원본 ":"결제 승인 원본 ")+Number(value.amount).toLocaleString("ko-KR")+" "+value.currency : "";
  }).filter(Boolean).join(" · ");
  set("comparison-story",comparisonText || (transferEvidence && "이관 요청 당시 "+transferEvidence));
  $("comparison-story").hidden=!comparisonText && !transferEvidence;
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
  set("action-heading",handoff.task ? "지금 필요한 일" : "처리 상태");
  set("needed-title",handoff.title);
  set("needed-why",handoff.why);
  set("needed-task",handoff.task);
  $("guidance-draft").hidden=!view.customer_guidance_draft;
  set("guidance-draft-text",view.customer_guidance_draft || "");
  set("held",receiptUncertain ? "점포 접수 여부는 아직 미확인입니다." : merchant.accepted===true ? "점포에 접수된 주문입니다." : merchant.accepted===false ? "마지막 점포 조회에서 주문이 접수되지 않았습니다." : "점포 접수 여부는 확인되지 않았습니다.");
  set("reviewer",`실행 신원: ${view.reviewer}` + (r && r.accepted_by ? ` · 검토 인수: ${r.accepted_by}` : ""));
  $("accept-button").textContent=transfer?.status==="PENDING" ? "이관 수락 · 결제 업무 맡기" : "검토 맡기";
  $("accept-button").hidden = !(LIVE && view.actions.accept);
  $("question-button").hidden = !(LIVE && view.actions.question);
  $("report-button").hidden = !(LIVE && view.actions.report);
  $("judgement-button").hidden = !(LIVE && view.actions.judgement);
  $("investigate-button").hidden = !(LIVE && view.actions.investigate);
  const currentActions=Object.values(view.actions).some(enabled=>enabled===true);
  $("case-action").hidden=!!policyWaiting && !currentActions;
  set("read-only-note",!LIVE ? "저장된 기록의 읽기 전용 화면입니다. 검토 동작은 로컬 연결 화면에서만 사용할 수 있습니다." : view.reviewer === "읽기 전용" ? "읽기 전용으로 실행했습니다. 검토 동작은 제공하지 않습니다." : "");
  $("results").replaceChildren();
  const customerDelivery=view.closeout_assessment?.customer_delivery;
  const rows=[["점포 주문 접수",receiptUncertain || merchant.accepted==null ? "미확인" : merchant.accepted ? "조회 당시 접수" : "조회 당시 미접수",!receiptUncertain && merchant.accepted === true],["주문 표시",merchant.visible==null ? "미확인" : merchant.visible ? "조회 당시 표시" : "조회 당시 미표시",merchant.visible === true],["결제 상태",f?.payment_status || "미확인",false],["전체 문의 해결",s.resolved?"해결 기록 있음":"미확정 · 종결 아님",false],["고객 안내",customerDelivery ? customerDelivery.status === "UNKNOWN" ? "미확인 · 이 화면은 발송하지 않음" : customerDelivery.status : s.customer_response_status === "NOT_SENT"?"미발송":s.customer_response_status,false],["문의시스템 반영",view.crm_reflection?.status ?? (s.crm_reflection_status === "NOT_CONNECTED"?"미연결":s.crm_reflection_status),false]];
  const departments=s.department_work;
  if (departments) {
    const order=departments.order, paymentWork=departments.payment;
    const paid=paymentWork.status === "PAYMENT_COMPARISON_VERIFIED";
    const orderResult=/^[A-Z_]+$/.test(order.next_action) ? handoff.headline : order.next_action;
    rows.push(["주문 담당 업무",orderResult,order.status === "DISPLAY_VERIFIED"],
              ["결제 담당 업무",paymentWork.next_action,paid]);
  }
  for (const [label,value,ok] of rows) {const row=document.createElement("div"),dt=document.createElement("dt"),dd=document.createElement("dd");row.className="result-row";dt.textContent=label;dd.textContent=value;dd.className=ok?"value-ok":"";row.append(dt,dd);$("results").append(row);}
  const evidence=view.evidence || {}, settings=evidence.settings || {};
  const hasReceipt=typeof merchant.accepted==="boolean", hasDisplay=typeof merchant.visible==="boolean";
  const hasFilter=typeof settings.excluded==="boolean";
  const uncertainStory=hasReceipt
    ? (merchant.accepted ? "점포 기록에는 접수 내역이 있습니다." : "점포 기록에는 접수 내역이 없습니다.")+" 실제 접수 여부는 미확인입니다."
    : "기록 대조가 끝나지 않아 실제 접수 여부는 미확인입니다.";
  set("receipt-story",receiptUncertain ? uncertainStory : acceptedAfterSend ? "" : hasReceipt ? merchant.accepted ? `${merchant.context} 점포에 주문이 접수돼 있었습니다.` : `${merchant.context} 이 주문은 점포에 접수되지 않았습니다.` : "점포가 주문을 받았는지 확인할 기록이 없습니다.");
  evidenceControl("receipt",hasReceipt ? receiptUncertain ? "점포 조회 근거" : merchant.accepted ? "접수 근거" : "미접수 근거" : "접수 기록 없음",hasReceipt);
  const displayStory=hasDisplay ? merchant.visible ? "조회 당시 점포 목록에 주문이 보였습니다." : "조회 당시 점포 목록에 주문이 보이지 않았습니다." : "점포 목록에 주문이 보이는지는 아직 확인하지 못했습니다.";
  const condition=hasFilter ? settings.excluded ? "화면 조사 때 이 주문의 상태가 목록의 표시 조건에서 빠져 있었습니다." : "화면 조사 때 이 주문의 상태는 목록의 표시 조건에 포함돼 있었습니다." : "";
  set("settings-story",[displayStory,condition].filter(Boolean).join(" "));
  const displayLabel=hasFilter ? settings.excluded ? "표시 조건에서 빠진 근거" : "표시 조건에 포함된 근거" : merchant.visible ? "표시 근거" : "미표시 근거";
  evidenceControl("settings",hasFilter || hasDisplay ? displayLabel : "표시 기록 없음",hasFilter || hasDisplay);
  $("progress-rail").replaceChildren();
  const chip=(label,current=false)=>{
    const li=document.createElement("li");
    li.className=current?"current":"complete";
    if(current) li.setAttribute("aria-current","step");
    li.textContent=(current?"현재 · ":"✓ ")+label;
    $("progress-rail").append(li);
  };
  const stages=new Set(view.timeline.map(step=>step.stage));
  if(stages.has("CLASSIFIED")) chip("문의 분류");
  if(stages.has("DECIDED")) chip("주문·결제 조사");
  if(s.payment_followup && ["CHECKED_NOT_ACCEPTED","ALREADY_ACCEPTED"].includes(s.payment_followup.outcome)) chip("접수·전송 이력 대조");
  if(!receiptUncertain && merchant.accepted===true) chip("점포 접수 확인");
  if(!receiptUncertain && merchant.accepted===true && merchant.visible===true) chip("목록 표시 확인");
  if(policy && ["APPLIED","RETAINED","FILTER_RETAINED","EXCLUSION_SAVED"].includes(policy.status)) chip(policyStatuses[policy.status]);
  chip(ready?"고객 안내와 마무리 검토":title,true);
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
  const receiptRows=hasReceipt ? [...merchantRows,["점포 조회 결과",merchant.accepted ? "점포 접수" : "점포 미접수"]] : [];
  if(receiptUncertain && s.payment_followup.prior_attempt_id) receiptRows.push(["이전 전송 번호",s.payment_followup.prior_attempt_id]);
  if(merchant.receipt_id) receiptRows.push(["접수번호",merchant.receipt_id]);
  if(merchant.accepted_at) receiptRows.push(["접수 시각",fmt(merchant.accepted_at)]);
  evidenceRows("receipt-evidence",receiptRows);
  set("review-story",payment ? (payment.status==="RESUMED" ? "결제 검토 결과" : payment.status==="PARTIALLY_VERIFIED" ? "일부 확인 · 미해결 항목 있음" : "결제 검토 항목") : "");
  $("review-link").hidden=!payment;$("review-panel").hidden=!payment;
  const reviewRows=payment ? (payment.items || []).map(item=>[itemLabel(item.item_id),`${itemState(item.state)} — ${item.question || "요청된 범위 확인"}`]) : [];
  if(payment)for(const row of payment.observations?.observations || []){const data=row.response?.data;if(data && ["get_order","get_payment"].includes(row.tool))reviewRows.push([row.tool === "get_order" ? "요청 당시 주문 원본" : "요청 당시 결제 원본",`${data.amount ?? "미확인"} ${data.currency ?? "미확인"} · 현재 재조회 아님`]);}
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
      ["설정 이름",settings.configuration_name],["가상 플랫폼 설정 원본",settings.configuration_location],
      ["조사 응답 보관 위치",settings.record_location],["조사 당시 실사용 조건",usage],
      ["오설정 여부",settings.misconfiguration],["설정 버전",settings.configuration_version],
      ["조회 번호",settings.query_id],["조사 당시 조건 재평가 구현",method],
      ["실행 클래스 디버그 메타정보 (파일명·행)",debug],["소스 버전",implementation?.source_version],
      ["구현 코드 위치",settings.code_location]);
  }
  evidenceRows("settings-evidence",settingsRows);
  set("receipt-notice","");
  set("settings-notice",hasFilter ? settings.notice || "표시 조건은 화면을 조사했을 때의 설정입니다." : "");
  set("owners",`문의 책임: ${roles[s.inquiry_responsible_role] || s.inquiry_responsible_role} · 업무 책임: ${roles[s.work_responsible_role] || s.work_responsible_role || "아직 미정"}`);
  if(departments) {
    const owner=departments.payment.responsible_role;
    $("owners").textContent += " · 결제 업무 책임: " + (roles[owner] || owner);
  }
  set("evidence-json",JSON.stringify({identifiers:i,evidence,department_work:departments,department_transfer:transfer,payment_followup:s.payment_followup,closeout_assessment:view.closeout_assessment,crm_reflection:view.crm_reflection,workflow_status:s.status,stage:s.stage,last_verified_facts:f,screen_analysis:s.screen_analysis,human_request:r,review_request:s.review_request,error:s.error},null,2));
  $("explanation-panel").hidden = !view.explanation;
  set("answer-question",view.explanation?.question || "질문에 대한 답변");
  set("explanation-text",view.explanation?.explanation || "");
  set("answer-source",view.explanation?.source || "");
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
  set("draft-status",(d.stale ? `근거가 바뀌었습니다. ${d.version}판은 이전 저장본에 남겼습니다. 현재 근거로 새로 작성한 문장을 검토하세요.` : d.version ? `저장된 초안 ${d.version}판` : "저장 전")+" · 고객에게 보내기 전 검토용");
  for(const row of d.history){const p=document.createElement("p");p.textContent=`${row.version}판 · ${fmt(row.at)} · ${row.basis===d.basis?'현재 근거':'이전 근거'} — ${row.text}`;$("draft-history").append(p);}
}
function updateControls() {
  document.querySelectorAll("button").forEach(button=>button.disabled=button.id === "refresh" ? !LIVE : busy || !view);
  const locked=!LIVE || busy || draftBlocked || !view?.customer_draft?.editable;
  $("draft-save").disabled=locked;$("draft-text").disabled=locked;
}
function conceal() {
  $("guidance-draft").hidden=true;set("guidance-draft-text","");
  view=null;pending=null;clearDraft();renderInvestigation(null);renderPolicy(null);$("policy-proof").open=false;$("case-action").hidden=false;
  for(const id of ["review-story","review-items","reply-items"]) $(id).replaceChildren();
  for(const id of ["review-link","review-panel","judgement-button","investigate-button"]) $(id).hidden=true;
  $("review-panel").open=false;$("review-link").setAttribute("aria-expanded","false");
  for(const id of ["subject","target","headline","comparison-story","action-heading","status-tag","status-caption","notice","description","identifiers","timeline","needed-title","needed-why","needed-task","held","reviewer","read-only-note","results","receipt-story","settings-story","closeout-story","closeout-evidence","progress-rail","crm-reflection","receipt-evidence","settings-evidence","receipt-notice","settings-notice","owners","evidence-json","answer-question","answer-source","explanation-text","form-title","form-help","view-data"]) $(id).textContent="";
  $("message").value="";
  for(const id of ["reply-form","explanation-panel","accept-button","question-button","report-button"]) $(id).hidden=true;
  for(const id of ["receipt-panel","settings-panel","history-panel"]) $(id).open=false;
  for(const name of ["receipt","settings"]) evidenceControl(name,"",false);
  $("status-panel").className="status-panel neutral";
  set("headline","현재 기록 확인 필요");
  set("status-caption","현재 권한·기록 확인 전에는 이전 내용을 표시하지 않습니다.");
  updateControls();
}
function feedback(message,error=false) {set("feedback",(receivedNotice ? receivedNotice+"\n" : "")+message);$("feedback").className="feedback"+(error?" error":"");}
function openForm(kind) {
  if(busy || !LIVE || !view || !view.actions[{ACCEPT:"accept",QUESTION:"question",CORRECTION_REPORTED:"report",JUDGEMENT:"judgement",INVESTIGATE:"investigate"}[kind]]) return;
  receivedNotice="";feedback("");
  const r=reviewRequest(view),payment=r===view.summary.review_request;
  pending={kind,payment,request_id:r.request_id,request_version:r.version,work_id:r.work_id,reply_id:"ui-"+crypto.randomUUID()};
  $("reply-form").hidden=false;$("message").value="";$("message").required=kind!=="ACCEPT";
  $("message-field").hidden=kind==="ACCEPT";
  set("form-title",kind==="ACCEPT"?"화면 검토만 맡습니다":kind==="QUESTION"?"질문하기":"처리 결과 보고");
  set("form-help",kind==="ACCEPT"?"주문 업무 전체를 인계받는 것이 아닙니다. 이 합성 신원으로 화면 필터 검토 범위만 인수합니다.":kind==="QUESTION"?"당시 저장된 근거로 설명합니다. 질문 때문에 새 조회나 처리를 시작하지 않습니다.":"실제 수행한 내용을 적어 주세요. 이 화면이 필터를 고치는 것은 아닙니다. 보고 후 현재 거래·화면을 GET으로 확인합니다.");
  set("submit-reply",kind==="ACCEPT"?"검토 인수 확인":kind==="QUESTION"?"질문 제출":"보고 후 실제 결과 확인");
  if(payment || ["JUDGEMENT","INVESTIGATE"].includes(kind)) {set("form-title",kind==="ACCEPT"?`${payment?"결제":"화면"} 검토만 맡습니다`:kind==="QUESTION"?"항목별 질문":kind==="JUDGEMENT"?"판단 메모":kind==="INVESTIGATE"?"추가조사 요청":"처리 결과 보고");set("form-help",kind==="ACCEPT"?"현재 요청의 검토 범위만 인수합니다. 전체 업무 책임이나 외부 조치 권한을 받지 않습니다.":kind==="CORRECTION_REPORTED"?"선택한 항목을 원본과 대조합니다. 결제 확인이 끝나면 점포의 접수 내역과 전송 이력을 확인합니다.":"판단 근거를 적어 주세요. 이 문의의 처리 기록에 남습니다.");set("submit-reply",kind==="ACCEPT"?"검토 인수 확인":kind==="CORRECTION_REPORTED"?"보고 후 필수조건 확인":"응답 기록");}
  if(kind==="ACCEPT" && view.summary.department_transfer?.status==="PENDING") {
    pending.transfer=true;
    set("form-title","결제팀으로 업무를 이관받습니다");
    set("form-help","수락하면 주문팀이 남긴 조사 근거와 결제 대조 업무를 이어받습니다.");
    set("submit-reply","업무 이관 수락");
  }
  $("reply-selection").hidden=kind==="ACCEPT";$("reply-items").replaceChildren();
  if(kind!=="ACCEPT")for(const item of r.items || [{item_id:"FILTER_REVIEW"}]){const label=document.createElement("label"),input=document.createElement("input"),text=document.createElement("span");input.type="checkbox";input.value=item.item_id;input.checked=true;text.textContent=itemLabel(item.item_id)+" · "+itemState(item.state);label.append(input,text);$("reply-items").append(label);}
  if(kind==="INVESTIGATE") {
    set("form-title","추가조사 요청");set("form-help","다시 확인할 내용을 적어 주세요. 이 문의의 주문·결제·점포 기록에서 확인합니다.");
    set("submit-reply","추가조사 시작");
  }
  if(kind==="CORRECTION_REPORTED" && location.hash.startsWith("#team-answer/")) {
    const id=location.hash.substring("#team-answer/".length);
    const answer=view.team_threads?.find(thread=>thread.id===id)?.answer;
    if(answer) $("message").value=answer.body;
  }
  set("message-label",kind==="QUESTION"?"내 질문":kind==="INVESTIGATE"?"다시 확인할 내용":"설명");
  if(kind==="QUESTION"){
    set("form-title","문의 기록에 질문하기");set("form-help","이 문의에서 확인한 내용으로 답합니다.");
    set("submit-reply","답변 보기");$("explanation-panel").hidden=true;feedback("");$("message").focus();
  }else $("form-title").focus();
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
    feedback("");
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
$("policy-approve").addEventListener("click",()=>decidePolicy("APPROVE"));
$("policy-exclude").addEventListener("click",()=>decidePolicy("SAVE_EXCLUSION"));
$("policy-decline").addEventListener("click",()=>decidePolicy("DECLINE"));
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
  busy=true;updateControls();feedback(pending.kind==="INVESTIGATE"?"요청하신 내용을 확인하고 있습니다.":"요청을 처리하고 있습니다. 결과를 받기 전에는 반복 제출하지 마세요.");
  const p=pending;
  const body=p.kind==="ACCEPT"?{request_id:p.request_id,request_version:p.request_version,work_id:p.work_id,...(p.transfer?{scope:"DEPARTMENT_TRANSFER"}:{})}:{request_id:p.request_id,request_version:p.request_version,work_id:p.work_id,reply_id:p.reply_id,items:selected.map(item_id=>({item_id,kind:p.kind,message:$("message").value,...(p.kind==="QUESTION"?{question_code:"OTHER"}:{})}))};
  try {
    const response=await fetch(p.kind==="ACCEPT"?"/api/accept":"/api/reply",{method:"POST",headers:{"Content-Type":"application/json","X-VOC-Token":document.querySelector('meta[name="csrf-token"]').content},body:JSON.stringify(body)});
    const data=await response.json();if(!response.ok) throw new Error("수신 결과를 확인하지 못했습니다.");
    receivedNotice="응답은 수신됐습니다. 다시 제출하지 마세요.";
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
    if(p.kind==="INVESTIGATE" && view.summary.reinvestigation?.reply_id===p.reply_id) {
      receivedNotice="";feedback("");$("investigation-panel").focus();return;
    }
    if(p.kind==="QUESTION"){
      if(view.explanation && view.explanation.reply_id===body.reply_id) {
        receivedNotice="";feedback("");$("explanation-panel").focus();
      } else {
        $("explanation-panel").hidden=true;feedback("이 질문의 답변을 표시할 수 없습니다.");
      }
      return;
    }
    feedback(p.kind==="ACCEPT"?"화면 검토 범위의 인수를 기록했습니다.":p.kind==="QUESTION"?"질문을 기록했습니다. 아래에서 당시 근거를 확인할 수 있습니다.":confirmed(view)?"실제 합성 조회에서 표시를 확인했습니다. 문의 종결은 별도입니다.":"보고를 받았지만 접수·표시 확인 조건이 부족합니다. 저장된 기록과 현재 검증 상태를 확인하세요.");
    if(p.payment || ["JUDGEMENT","INVESTIGATE"].includes(p.kind)){const state=data.receipt?.manifest?.state || data.receipt?.receipt_state;feedback(p.kind==="ACCEPT"?"현재 요청의 검토 범위 인수를 기록했습니다.":p.payment && p.kind==="CORRECTION_REPORTED" && view.summary.payment_followup ? "결제 확인 결과를 반영했습니다. 현재 주문 상태는 위에서 확인할 수 있습니다." : state==="READ_ONLY_NEXT_ACTION_RECORDED"?"후속 조사 결과를 기록했습니다.":state==="WAITING_REMAINING_CONDITIONS"?"보고는 수신됐지만 남은 필수조건은 미해결입니다. 항목별 현재 검증 상태를 확인하세요.":state==="RECORDED_FOLLOWUP_HELD_NO_RETRY"?"응답 수신은 보존됐지만 후속 검증·판단은 보류입니다. 다시 제출하지 말고 원래 기록을 확인하세요.":"응답을 기록했습니다. 이 응답은 새 주문 전송이나 고객 발송을 실행하지 않습니다.");}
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
