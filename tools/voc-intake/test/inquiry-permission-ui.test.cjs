"use strict";
// Unit seam: actual inquiry.js in Node VM with a deliberately small DOM, not a browser.
const fs = require("node:fs"), vm = require("node:vm"), assert = require("node:assert/strict"), path = require("node:path");
const tool = path.resolve(__dirname,".."), source = fs.readFileSync(path.join(tool,"ui/inquiry.js"),"utf8");
const fixture = () => ({inquiry:{subject:"SYNTHETIC-PRIVATE-SUBJECT",description:"SYNTHETIC-PRIVATE-BODY",target:{order_id:"PRIVATE-ORDER",store_id:"PRIVATE-STORE"},inquiry_id:"PRIVATE-INQUIRY",work_id:"PRIVATE-WORK",source_system:"SYNTHETIC",source_record_id:"PRIVATE-CASE"},summary:{status:"WAITING_HUMAN",human_request:{request_id:"PRIVATE-REQUEST",version:1,work_id:"PRIVATE-WORK",needed_action:"REQUEST_SCREEN_FILTER_REVIEW",explanation:"PRIVATE-REASON"},last_verified_facts:{accepted:true,visible:false}},timeline:[],evidence:{receipt:{receipt_id:"PRIVATE-RECEIPT"},settings:{}},actions:{accept:true,question:true,report:false},reviewer:"PRIVATE-REVIEWER",observation_notice:"stored synthetic observation",headline:"review",explanation:{explanation:"PRIVATE-EXPLANATION"}});
class Element {
  constructor(id="",tag="div"){this.id=id;this.tagName=tag.toUpperCase();this.children=[];this.listeners={};this.hidden=false;this.disabled=false;this.value="";this._text="";this.open=false;this.content="synthetic-token";}
  get textContent(){return this._text+this.children.map(c=>c.textContent).join("");}
  set textContent(x){this._text=String(x);this.children=[];}
  append(...xs){this.children.push(...xs);}
  replaceChildren(...xs){this.children=xs;this._text="";}
  addEventListener(n,fn){(this.listeners[n]??=[]).push(fn);}
  setAttribute(n,v){this[n]=v;}
  focus(){}
  async fire(n,extra={}){for(const fn of this.listeners[n]||[])await fn({preventDefault(){},...extra});}
}
const tick = () => new Promise(resolve=>setImmediate(resolve));
const response=(value=fixture(),status=200)=>({ok:status===200,status,json:async()=>value});
async function app(live=true){
  const elements=new Map();for(const m of fs.readFileSync(path.join(tool,"ui/inquiry.html"),"utf8").matchAll(/<(\w+)[^>]*\bid="([^"]+)"/g))elements.set(m[2],new Element(m[2],m[1]));
  elements.get("view-data").textContent=JSON.stringify(fixture());
  const window=new Element(),requests=[];let initial=true;
  const context=vm.createContext({LIVE:live,location:{hash:""},document:{getElementById:id=>elements.get(id),createElement:tag=>new Element("",tag),querySelector:()=>new Element(),querySelectorAll:selector=>selector==="button"?[...elements.values()].filter(e=>e.tagName==="BUTTON"):[]},window,crypto:{randomUUID:()=>"synthetic-unique-id"},fetch:(url,options={})=>{if(initial)return Promise.resolve(response());return new Promise((resolve,reject)=>requests.push({url,options,resolve,reject}));},console,Date});
  vm.runInContext(source,context);const initialState={description:elements.get("description").textContent,viewData:elements.get("view-data").textContent};await tick();initial=false;
  return {initialState,elements,context,window,requests,read:x=>vm.runInContext(x,context),click:id=>elements.get(id).fire("click")};
}
function concealed(a){
  for(const id of ["subject","description","target","reviewer","identifiers","evidence-json","receipt-evidence","settings-evidence","closeout-story","closeout-evidence","explanation-text"])assert.equal(a.elements.get(id).textContent,"",id+" must be cleared, not only hidden");
  assert.equal(a.read("view"),null,"old view object must be discarded");assert.equal(a.read("pending"),null,"pending identifiers must be discarded");
  assert.equal(a.elements.get("message").value,"");assert.equal(a.elements.get("view-data").textContent,"");assert.equal(a.elements.get("reply-form").hidden,true);
  for(const id of ["accept-button","question-button","report-button","receipt-link","settings-link","submit-reply"])assert.equal(a.elements.get(id).disabled,true,id+" stays disabled");
}
const tests={
  async newReplyDoesNotReusePriorReceipt(){
    const a=await app();vm.runInContext('receivedNotice="응답은 수신됐습니다. 다시 제출하지 마세요.";view.actions.report=true;openForm("CORRECTION_REPORTED");',a.context);
    for(const label of a.elements.get("reply-items").children)label.children[0].checked=false;
    await a.elements.get("reply-form").fire("submit");
    assert.equal(a.requests.length,0);assert.match(a.elements.get("feedback").textContent,/항목을 하나 이상/);
    assert.doesNotMatch(a.elements.get("feedback").textContent,/수신됐습니다/);
  },

  async retainedFilterAndApprovedRule(){
    const a=await app(),v=fixture();
    for(const [status,label,action] of [
      ["FILTER_RETAINED","현재 목록 필터 유지","현재 목록 필터"],
      ["RETAINED","기존 표시 기준 유지","승인된 표시 기준"]
    ]) {
      v.display_policy={status,decision:"표시 요청 반려"};
      const load=a.click("refresh");a.requests.at(-1).resolve(response(v));await load;
      assert.equal(a.elements.get("policy-state").textContent,label);
      assert.ok(a.elements.get("needed-task").textContent.includes(action));
      assert.ok(a.elements.get("progress-rail").textContent.includes(label));
    }
  },
  async displayPolicyDecision(){
    const a=await app(), v=fixture(), el=id=>a.elements.get(id);
    const policy=v.display_policy={status:"WAITING_APPROVAL",reason:"승인된 기준 없음",decision:"결제 완료 주문을 목록에 표시",owner:"점포 운영 책임자",source:"점포별 표시 기준",evidence:["접수 내역 있음","목록에서 제외됨"],request_id:"REQ-POLICY",version:1,can_decide:false};
    const show=async()=>{const load=a.click("refresh");a.requests.at(-1).resolve(response(v));await load;};
    await show();assert.match(el("policy-title").textContent,/결제 완료/);
    assert.equal(el("policy-approve").hidden,true);assert.match(el("policy-reason").textContent,/기준 없음/);
    assert.match(el("policy-owner").textContent,/점포 운영 책임자/);
    const previous=a.requests.length;await a.click("policy-approve");assert.equal(a.requests.length,previous);
    policy.can_decide=true;await show();assert.equal(el("policy-approve").hidden,false);
    const submit=a.click("policy-approve");const sent=a.requests.at(-1);
    assert.equal(sent.url,"/api/display-policy-decision");
    assert.deepEqual(JSON.parse(sent.options.body),{request_id:"REQ-POLICY",version:1,decision:"APPROVE"});
    await a.click("policy-decline");assert.equal(a.requests.at(-1),sent);
    policy.status="APPLIED";policy.can_decide=false;sent.resolve(response({view:v}));await submit;
    assert.equal(el("policy-approve").hidden,true);assert.match(el("policy-state").textContent,/적용/);
    await a.window.fire("pagehide");assert.equal(el("policy-title").textContent,"");assert.equal(el("policy-panel").hidden,true);
  },
  async displayPolicyRefreshedEvidence(){
    const a=await app(),v=fixture(),el=id=>a.elements.get(id);
    v.display_policy={status:"WAITING_APPROVAL",request_id:"OLD",version:1,can_decide:true,evidence:"기존 조회"};
    const load=a.click("refresh");a.requests.at(-1).resolve(response(v));await load;
    const submit=a.click("policy-approve"), first=a.requests.at(-1);
    assert.equal(JSON.parse(first.options.body).request_id,"OLD");
    v.display_policy={...v.display_policy,request_id:"NEW",evidence:"최신 목록 조회",observed_at:"2026-11-27T09:00:00Z"};
    const receipt={receipt_state:"EVIDENCE_REFRESHED"};
    first.resolve(response({view:v,receipt}));await submit;
    assert.match(el("policy-request-reference").textContent,/조회 .*요청 번호 NEW/);
    assert.equal(el("policy-evidence").textContent,"최신 목록 조회");
    assert.match(el("policy-message").textContent,/새 근거/);
    assert.equal(el("policy-proof").open,true);
    const again=a.click("policy-approve"), second=a.requests.at(-1);
    assert.equal(JSON.parse(second.options.body).request_id,"NEW");
    delete v.display_policy;
    v.summary.status="READY_FOR_CLOSEOUT";v.summary.last_verified_facts.visible=true;
    second.resolve(response({view:v,receipt}));await again;
    assert.equal(el("policy-panel").hidden,true);
    assert.equal(el("case-action").hidden,false);
    assert.match(el("feedback").textContent,/승인 요청을 닫았습니다/);
  },
  async displayPolicyDeclineAndLostResult(){
    const a=await app(),v=fixture();
    v.display_policy={status:"WAITING_APPROVAL",decision:"목록의 표시 조건 변경",reason:"기존 기준과 요청이 다릅니다.",source:"가상 점포 기준",request_id:"R",version:2,can_decide:true};
    const show=async()=>{const read=a.click("refresh");a.requests.at(-1).resolve(response(v));await read;};
    await show();
    let submit=a.click("policy-decline"), req=a.requests.at(-1);
    assert.equal(JSON.parse(req.options.body).decision,"DECLINE");
    req.reject(new Error("reply lost"));await submit;
    assert.equal(a.elements.get("policy-panel").hidden,true);
    assert.match(a.elements.get("feedback").textContent,/새로고침/);
    const count=a.requests.length;await a.click("policy-decline");assert.equal(a.requests.length,count);
    await show();submit=a.click("policy-decline");req=a.requests.at(-1);
    await a.window.fire("pagehide");
    req.resolve(response({view:v}));await submit;
    assert.equal(a.elements.get("policy-panel").hidden,true);
    assert.equal(a.elements.get("policy-owner").textContent,"");
  },
  async requestedInvestigation(){
    const a=await app(), v=fixture();
    v.summary.reinvestigation={active:true,status:"CHECKED",question:"점포가 이미 주문을 받았나요?",result:"점포에서 접수한 주문입니다.",human_required:false,evidence:[{source:"점포 접수 내역",finding:"접수 확인",observed_at:"2026-11-26T07:00:00Z",result_id:"OBS-123"}]};
    const show=async()=>{const r=a.click("refresh");a.requests.at(-1).resolve(response(v));await r;};
    await show();
    assert.match(a.elements.get("investigation-result").textContent,/접수한 주문/);
    assert.match(a.elements.get("investigation-evidence").textContent,/OBS-123/);
    assert.doesNotMatch(a.elements.get("needed-task").textContent,/포함할지/);
    v.summary.reinvestigation.human_required=true;v.summary.reinvestigation.owner="DISPLAY_REVIEWER";v.summary.reinvestigation.task="결제 완료 주문을 목록에 포함할지 확인해 주세요.";
    await show();assert.match(a.elements.get("needed-title").textContent,/화면 검토 담당/);assert.match(a.elements.get("needed-task").textContent,/포함할지/);
    v.summary.reinvestigation.active=false;await show();assert.doesNotMatch(a.elements.get("needed-task").textContent,/포함할지/);
    await a.window.fire("pagehide");assert.equal(a.elements.get("investigation-evidence").textContent,"");
  },
  async receiptLabels(){
    for(const [accepted,label] of [[true,"접수 근거"],[false,"미접수 근거"],[null,"접수 기록 없음"]]){
      const a=await app(),v=fixture();v.evidence.receipt.accepted=accepted;
      const load=a.click("refresh");a.requests[0].resolve(response(v));await load;
      assert.equal(a.elements.get("receipt-link").textContent,label);
      assert.equal(a.elements.get("receipt-link").hidden,accepted===null);
    }
    const v=fixture(),target=v.inquiry.target;
    delete v.summary.human_request;
    const data={...target,accepted:false,visible:false};
    const record={tool:"get_merchant_status",arguments:{...target},response:{source:"MERCHANT_SOURCE",status:"FOUND",source_version:"synthetic-version",observed_at:"2026-11-26T05:35:54Z",data}};
    v.summary.review_request={request_id:"review",version:1,work_id:v.inquiry.work_id,inquiry_id:v.inquiry.inquiry_id,items:[],latest_verification:{request_id:"review",version:1,source_fingerprint:"synthetic-version",observations:{observations:[record]}}};
    const a=await app();
    async function show(value) {
      const refresh=a.click("refresh");a.requests.at(-1).resolve(response(value));await refresh;
    }
    await show(v);
    assert.equal(a.elements.get("receipt-link").textContent,"미접수 근거");
    assert.equal(a.elements.get("settings-link").textContent,"미표시 근거");
    assert.match(a.elements.get("receipt-evidence").textContent,/결제 검토 중 조회한 점포 기록.*조회 시각.*2026/);
    assert.match(a.elements.get("settings-evidence").textContent,/목록 조회 결과주문 미표시/);
    for(const corrupt of [
      proof=>{proof.request_id="different-request";},
      proof=>{proof.observations.observations[0].response.data.store_id="different-store";},
      proof=>{proof.observations.observations[0].response.source_version="another-version";},
      proof=>{proof.observations.observations[0].response.observed_at="";},
      proof=>{proof.observations.observations.push(record);}
    ]) {
      const invalid=structuredClone(v);corrupt(invalid.summary.review_request.latest_verification);
      await show(invalid);
      assert.equal(a.elements.get("receipt-link").hidden,true);
      assert.equal(a.elements.get("settings-link").hidden,true);
      assert.equal(a.elements.get("receipt-evidence").textContent,"");
    }
    v.evidence.receipt={accepted:true,visible:true};
    await show(v);
    assert.equal(a.elements.get("receipt-link").textContent,"접수 근거","independent receipt takes precedence");
    assert.equal(a.elements.get("settings-link").textContent,"표시 근거");
    await a.window.fire("pagehide",{persisted:true});
    assert.equal(a.elements.get("receipt-link").textContent,"");
    assert.equal(a.elements.get("settings-link").textContent,"");
  },
  async paymentHandoff(){
    const a=await app(),v=fixture();delete v.summary.human_request;
    Object.assign(v.summary,{status:"HELD",work_responsible_role:"ORDER_OPERATIONS",next_action:"CHECK_RESEND_SAFETY",read_only_followup_status:"NEXT_ACTION_RECORDED_NO_EXECUTION",
      review_request:{status:"RESUMED",items:["AMOUNT_REVIEW","CURRENCY_REVIEW"].map(item_id=>({item_id,state:"VERIFIED",required:true}))}});
    const render=async()=>{const load=a.click("refresh");a.requests.at(-1).resolve(response(v));await load;};
    await render();
    assert.equal(a.elements.get("needed-title").textContent,"중복 접수 자동 확인 단계에서 멈췄습니다");
    assert.match(a.elements.get("needed-task").textContent,/추가로 입력할 내용은 없습니다/);
    assert.match(a.elements.get("needed-why").textContent,/점포 접수 내역과 전송 이력/);
    assert.match(a.elements.get("needed-task").textContent,/재전송.*아직|아직.*재전송/);
    delete v.summary.read_only_followup_status;await render();
    assert.doesNotMatch(a.elements.get("needed-title").textContent,/재전송/);
  },
  async paymentComparison(){
    const a=await app(),v=fixture();
    const screen=v.summary.human_request;
    v.summary.review_request={status:"RESUMED",items:[{item_id:"AMOUNT_REVIEW",state:"VERIFIED"}]};
    v.summary.payment_followup={outcome:"ALREADY_ACCEPTED",observed_at:"2026-11-26T05:35:54Z"};
    const render=async()=>{const load=a.click("refresh");a.requests.at(-1).resolve(response(v));await load;};
    await render();
    assert.match(a.elements.get("comparison-story").textContent,/점포 접수.*다시 보내지/);
    assert.match(a.elements.get("review-items").textContent,/금액/);
    assert.match(a.elements.get("needed-title").textContent,/목록 조건/);
    await a.click("question-button");
    assert.equal(a.read("pending.request_id"),screen.request_id);
    assert.match(a.elements.get("reply-items").textContent,/화면 조회 조건/);
    await a.click("cancel-reply");
    delete v.summary.human_request;
    Object.assign(v.summary,{status:"WAITING_EXTERNAL",next_action:"WAIT_FOR_DISPLAY_PROCESSING"});
    await render();
    assert.equal(a.elements.get("action-heading").textContent,"처리 상태");
    assert.equal(a.elements.get("needed-task").textContent,"");
    Object.assign(v.summary,{status:"HELD",next_action:"VERIFY_PAYMENT_FOLLOWUP_EVIDENCE"});
    v.summary.payment_followup.outcome="EVIDENCE_CONFLICT";await render();
    assert.match(a.elements.get("needed-title").textContent,/주문 운영 담당/);
    assert.match(a.elements.get("needed-why").textContent,/일치하지/);
    assert.match(a.elements.get("needed-task").textContent,/접수번호/);
    v.evidence.receipt={accepted:false,visible:false};await render();
    assert.match(a.elements.get("receipt-story").textContent,/실제 접수 여부는 미확인/);
    assert.equal(a.elements.get("receipt-link").textContent,"점포 조회 근거");
    assert.match(a.elements.get("results").textContent,/점포 주문 접수미확인/);
    v.summary.payment_followup={outcome:"PRIOR_ATTEMPT_UNCONFIRMED",prior_attempt_id:"attempt-42"};await render();
    assert.match(a.elements.get("receipt-evidence").textContent,/attempt-42/);
    assert.equal(a.elements.get("receipt-link").textContent,"점포 조회 근거");
    v.summary.payment_followup={outcome:"CHECKED_NOT_ACCEPTED"};v.summary.action_id="ACT-42";
    v.evidence.receipt={accepted:true,visible:false};v.timeline=[{stage:"SEND_OBSERVED"}];await render();
    assert.match(a.elements.get("comparison-story").textContent,/대조 당시.*이후.*전송.*점포 접수/);
    assert.equal(a.elements.get("receipt-story").textContent,"");
    v.timeline=[];await render();
    assert.doesNotMatch(a.elements.get("comparison-story").textContent,/이후 전송/);
    v.summary.payment_followup.outcome="EVIDENCE_UNAVAILABLE";await render();
    assert.match(a.elements.get("needed-why").textContent,/읽을 수 없/);
    await a.window.fire("pagehide",{persisted:true});
    assert.equal(a.elements.get("comparison-story").textContent,"");
  },
  async humanPayment(){
    const a=await app(),v=fixture();delete v.summary.human_request;
    v.summary.review_request={request_id:'PAYMENT-REQUEST',version:1,work_id:'PAYMENT-WORK',scope:'PAYMENT_CONSISTENCY_REVIEW_ONLY',requested_role:'PAYMENT_REVIEWER',acceptance_status:'ACCEPTED',accepted_by:v.reviewer,status:'PARTIALLY_VERIFIED',needed_action:'금액·통화 원본 검토',items:[{item_id:'AMOUNT_REVIEW',question:'금액 차이 확인',state:'VERIFIED'},{item_id:'CURRENCY_REVIEW',question:'통화 차이 확인',state:'UNVERIFIED'}]};
    v.actions={accept:false,question:true,report:true,judgement:true,investigate:true};
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;
    assert.match(a.elements.get('needed-title').textContent,/금액|통화/,'payment title must not describe screen filter review');
    assert.match(a.elements.get('review-items').textContent,/금액.*확인/);assert.match(a.elements.get('review-items').textContent,/통화.*미확인/);
    await a.click('report-button');const options=a.elements.get('reply-items').children;assert.equal(options.length,2);
    options[0].children[0].checked=false;options[1].children[0].checked=true;a.elements.get('message').value='통화 확인보고';
    const submit=a.elements.get('reply-form').fire('submit');const payload=JSON.parse(a.requests[1].options.body);
    assert.equal(payload.request_id,'PAYMENT-REQUEST');assert.deepEqual(payload.items,[{item_id:'CURRENCY_REVIEW',kind:'CORRECTION_REPORTED',message:'통화 확인보고'}]);
    a.requests[1].resolve(response({view:v,receipt:{handler_kind:'PAYMENT_CONSISTENCY_REVIEW_ONLY',receipt_state:'WAITING_REMAINING_CONDITIONS',manifest:{state:'WAITING_REMAINING_CONDITIONS'}}}));await submit;
    assert.match(a.elements.get('feedback').textContent,/필수조건|남은 조건/);assert.doesNotMatch(a.elements.get('feedback').textContent,/표시 확인 조건/);
    await a.click('judgement-button');assert.equal(a.read('pending.kind'),'JUDGEMENT');await a.click('cancel-reply');await a.click('investigate-button');assert.equal(a.read('pending.kind'),'INVESTIGATE');
    const held=structuredClone(v);held.summary.status='HELD';held.summary.review_request.status='RESUMED';const failed=a.elements.get('reply-form').fire('submit');a.requests[2].resolve(response({view:held,receipt:{handler_kind:'PAYMENT_CONSISTENCY_REVIEW_ONLY',receipt_state:'RECORDED_FOLLOWUP_HELD_NO_RETRY'}}));await failed;
    assert.doesNotMatch(a.elements.get('needed-title').textContent,/판단을 기록했습니다/,'RESUMED alone is not a successful followup manifest');assert.match(a.elements.get('feedback').textContent,/보류/);
    await a.window.fire('pagehide',{persisted:true});concealed(a);assert.equal(a.elements.get('review-items').textContent,'');assert.equal(a.elements.get('reply-items').textContent,'');
  },
  async closeoutConnected(){
    const a=await app(),v=fixture();
    v.closeout_assessment={symptom:{status:'UNRESOLVED'},customer_draft:{status:'SAVED',reason:'저장은 검토 승인·발송·해결이 아닙니다.'},crm_reflection:{status:'STALE_REFLECTION',reason:'과거 결과의 저장 확인',observed_at:null},human_work:{status:'PENDING',reason:'완료보고 수신·검증 대기',next_action:'원래 검증 근거 확인'},external_work:{status:'RESULT_UNKNOWN',reason:'외부 결과 미확인',next_action:'원래 시도 확인'},customer_delivery:{status:'UNKNOWN',reason:'발송 관측 없음',next_action:'고객 안내 기록 확인'},case_closeout:{status:'UNKNOWN',reason:'종료 관측 없음',next_action:'종료 조건 확인'}};
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;
    assert.ok(a.elements.get('closeout-story'),'detail must render connected closeout assessment in the existing narrative');
    assert.match(a.elements.get('closeout-story').textContent,/미해결/);assert.match(a.elements.get('closeout-story').textContent,/저장/);assert.match(a.elements.get('closeout-story').textContent,/과거/);
    assert.match(a.elements.get('closeout-evidence').textContent,/검증 대기/);assert.match(a.elements.get('closeout-evidence').textContent,/원래 시도/);
    await a.click('question-button');const submit=a.elements.get('reply-form').fire('submit');a.requests[1].resolve(response({view:null,view_refresh_required:true,receipt:{}}));await submit;
    concealed(a);assert.equal(a.elements.get('closeout-story').textContent,'');assert.equal(a.elements.get('closeout-evidence').textContent,'');assert.match(a.elements.get('feedback').textContent,/수신/);
  },
  async corruptAtSave(){
    const a=await app(),v=fixture();v.customer_draft={workflow_id:'A',version:1,basis:'past',text:'PRIVATE',history:[],editable:true};const load=a.click('refresh');a.requests[0].resolve(response(v));await load;
    const save=a.click('draft-save');a.requests[1].resolve(response({code:'DRAFT_LEDGER_UNAVAILABLE'},503));await tick();assert.equal(a.requests[2]?.url,'/api/view','draft-only refusal safely rechecks detail, never repeats save');const next=fixture();next.customer_draft_error='LEDGER_UNAVAILABLE';a.requests[2].resolve(response(next));await save;assert.equal(a.elements.get('draft-text').value,'');assert.equal(a.elements.get('draft-save').disabled,true);assert.equal(a.elements.get('description').textContent,next.inquiry.description);assert.equal(a.elements.get('question-button').disabled,false);
  },
  async draftOnlyUnavailable(){
    const a=await app(),v=fixture();v.customer_draft={workflow_id:'A',version:1,basis:'past',text:'PRIVATE-EDIT',history:[{version:1,text:'PRIVATE-HISTORY'}],editable:true};
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;await a.click('question-button');const submit=a.elements.get('reply-form').fire('submit');const next=fixture();next.customer_draft_error='LEDGER_UNAVAILABLE';a.requests[1].resolve(response({view:next,receipt:{receipt_state:'RECORDED_NO_NEW_QUERY'}}));await submit;
    assert.equal(a.elements.get('description').textContent,next.inquiry.description);assert.equal(a.elements.get('question-button').disabled,false);assert.match(a.elements.get('feedback').textContent,/응답은 수신/);
    assert.equal(a.elements.get('draft-section').hidden,false,'explicit local draft failure');assert.match(a.elements.get('draft-status').textContent,/저장.*(중지|차단|없)/);assert.equal(a.elements.get('draft-history').textContent,'');assert.equal(a.elements.get('draft-text').value,'');assert.equal(a.elements.get('draft-save').disabled,true);
    await a.click('draft-save');assert.equal(a.requests.length,2);const reload=a.click('refresh');a.requests[2].resolve(response({},403));await reload;concealed(a);assert.equal(a.elements.get('draft-section').hidden,true);
  },
  async draftReadbackAndLate(){
    const a=await app(),v=fixture();const d={workflow_id:'WF-TEST',basis:'before',version:0,text:'저장 전 문장',history:[],editable:true};v.customer_draft=d;
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;a.elements.get('draft-text').value='검토한 문장';const save=a.click('draft-save');const p=JSON.parse(a.requests[1].options.body);a.requests[1].resolve(response({saved_version:1}));await tick();
    const later=structuredClone(v);later.customer_draft={...d,version:1,text:p.text,history:[{...p,version:1}]};assert.equal(a.requests[2].url,'/api/view');a.requests[2].resolve(response(later));await save;assert.equal(a.elements.get('draft-text').value,p.text);assert.match(a.elements.get('feedback').textContent,/저장/);
    const late=a.click('draft-save');await a.window.fire('pagehide',{persisted:true});const show=a.window.fire('pageshow',{persisted:true});a.requests[4].resolve(response({},403));await show;a.requests[3].resolve(response({saved_version:2}));await late;concealed(a);assert.equal(a.elements.get('draft-text').value,'');assert.equal(a.elements.get('draft-history').textContent,'');assert.equal(a.requests.length,5);
  },
  async draftWhileReceiving(){
    const a=await app(),v=fixture();v.customer_draft={workflow_id:'WF-A',basis:'before',version:1,text:'저장한 문장',history:[],editable:true};
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;a.elements.get('draft-text').value='아직 저장하지 않은 수정';
    await a.click('question-button');a.elements.get('message').value='질문';const reply=a.elements.get('reply-form').fire('submit');const changed=structuredClone(v);changed.customer_draft.basis='after';changed.customer_draft.text='새 근거 문장';
    a.requests[1].resolve(response({view:changed,receipt:{receipt_state:'RECORDED_NO_NEW_QUERY'}}));await reply;
    assert.equal(a.elements.get('draft-text').value,'아직 저장하지 않은 수정','do not overwrite editing on reply view');assert.equal(a.elements.get('draft-save').disabled,true);assert.match(a.elements.get('draft-status').textContent,/이전/);assert.match(a.elements.get('feedback').textContent,/응답은 수신/);
  },
  async customerDraft(){
    const a=await app(), v=fixture();const d={workflow_id:'WF-A',basis:'proof-A',version:1,suggestion:'확인된 주문 안내',text:'검토한 문장',history:[{version:1,text:'검토한 문장'}],stale:false,editable:true};v.customer_draft=d;
    const load=a.click('refresh');a.requests[0].resolve(response(v));await load;
    assert.equal(a.elements.get('draft-text')?.value,d.text,'saved draft shown in detail');
    a.elements.get('draft-text').value='수정한 문장';const save=a.click('draft-save');await a.click('draft-save');assert.equal(a.requests.length,2);
    const req=a.requests[1];assert.equal(req.url,'/api/draft');const p=JSON.parse(req.options.body);assert.equal(p.basis,d.basis);assert.equal(p.version,1);assert.equal(p.text,'수정한 문장');assert.equal(p.workflow_id,d.workflow_id);
    req.resolve(response({},409));await save;assert.match(a.elements.get('feedback').textContent,/변경|충돌/);assert.equal(a.elements.get('draft-save').disabled,true);
    await a.window.fire('pagehide',{persisted:true});assert.equal(a.elements.get('draft-text').value,'');assert.equal(a.elements.get('draft-history').textContent,'');
    const show=a.window.fire('pageshow',{persisted:true});a.requests[2].resolve(response({},403));await show;concealed(a);assert.equal(a.elements.get('draft-section').hidden,true);
  },
  async crmFailureReceipt(){const a=await app();await a.click("question-button");const p=a.elements.get("reply-form").fire("submit");const v=fixture();v.crm_reflection={status:"FAILED",message:"응답 기록 보존 · CRM 반영 실패"};a.requests[0].resolve(response({view:v,receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;assert.match(a.elements.get("crm-reflection").textContent,/FAILED.*CRM 반영 실패/);assert.match(a.elements.get("feedback").textContent,/응답은 수신/);const refresh=a.click("refresh");a.requests[1].resolve(response({},403));await refresh;concealed(a);assert.match(a.elements.get("feedback").textContent,/응답은 수신/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);},
  async lateFailure(){const a=await app();const old=a.click("refresh"),latest=a.click("refresh");a.requests[1].resolve(response());await latest;a.requests[0].reject(new Error("old failed request"));await old;assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);assert.doesNotMatch(a.elements.get("feedback").textContent,/old failed/);},
  async lateJson(){const a=await app();let release;const old=a.click("refresh");a.requests[0].resolve({ok:true,json:()=>new Promise(r=>release=r)});await tick();const latest=a.click("refresh");a.requests[1].resolve(response({},403));await latest;release(fixture());await old;concealed(a);},
  async networkFailure(){const a=await app();const p=a.click("refresh");a.requests[0].reject(new Error("network unavailable"));await p;concealed(a);},
  async postDedupGuard(){const a=await app();await a.click("question-button");const id=a.read("pending.reply_id");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");await a.elements.get("reply-form").fire("submit");assert.equal(a.requests.length,1);assert.equal(JSON.parse(a.requests[0].options.body).reply_id,id);assert.equal(a.requests[0].options.headers["X-VOC-Token"],"synthetic-token");a.requests[0].resolve(response({view:fixture()}));await p;assert.equal(a.read("pending"),null);assert.equal(a.read("busy"),false);},
  async history(){const a=await app();await a.click("question-button");a.elements.get("message").value="PRIVATE-DRAFT";await a.window.fire("pagehide",{persisted:true});concealed(a);const show=a.window.fire("pageshow",{persisted:true});concealed(a);assert.equal(a.requests.length,1);a.requests[0].resolve(response({},403));await show;concealed(a);},
  async initial(){const a=await app();assert.equal(a.initialState.description,"");assert.equal(a.initialState.viewData,"");assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);},
  async static(){const a=await app(false);await a.window.fire("pagehide",{persisted:true});await a.window.fire("pageshow",{persisted:true});assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);await a.click("question-button");await a.elements.get("reply-form").fire("submit");await a.click("refresh");assert.equal(a.read("pending"),null);assert.equal(a.requests.length,0);},
  async postNull(){const a=await app();await a.click("question-button");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");a.requests[0].resolve(response({view:null,view_refresh_required:true,receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;concealed(a);assert.match(a.elements.get("feedback").textContent,/수신|기록/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);assert.equal(a.requests.length,1);},
  async latePost(){const a=await app();await a.click("question-button");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");const refresh=a.click("refresh");a.requests[1].resolve(response({},403));await refresh;a.requests[0].resolve(response({view:fixture(),receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;concealed(a);assert.match(a.elements.get("feedback").textContent,/수신|기록/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);assert.equal(a.requests.length,2);},
  async postFailure(){const a=await app();await a.click("question-button");const p=a.elements.get("reply-form").fire("submit");a.requests[0].resolve(response({error:"PRIVATE-BACKEND-IDENTIFIER"},403));await p;concealed(a);assert.doesNotMatch(a.elements.get("feedback").textContent,/PRIVATE/);assert.equal(a.elements.get("refresh").disabled,false);},
  async lateGet(){const a=await app();const old=a.click("refresh"),latest=a.click("refresh");a.requests[1].resolve(response({},403));await latest;a.requests[0].resolve(response());await old;concealed(a);assert.match(a.elements.get("feedback").textContent,/권한/);const granted=a.click("refresh");a.requests[2].resolve(response());await granted;assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);},
  async denied(){const a=await app();await a.click("question-button");a.elements.get("message").value="PRIVATE-DRAFT";const p=a.click("refresh");a.requests[0].resolve(response({},403));await p;concealed(a);assert.equal(a.elements.get("refresh").disabled,false);await a.click("question-button");assert.equal(a.read("pending"),null);a.read("render()");concealed(a);},
};
if(process.argv[3])tests.closeoutHttpPayload=async()=>{
  const v=JSON.parse(fs.readFileSync(process.argv[3],'utf8')),a=await app();
  assert.equal(v.closeout_assessment.customer_draft.status,'REVIEW_REQUIRED');assert.equal(v.customer_draft.stale,true);
  const load=a.click('refresh');a.requests[0].resolve(response(v));await load;
  assert.match(a.elements.get('closeout-story').textContent,/재검토/);
  assert.match(a.elements.get('results').textContent,/고객 안내미확인/,'legacy NOT_SENT default must not override connected UNKNOWN delivery assessment');
  assert.equal(a.elements.get('draft-text').value,v.customer_draft.text);assert.match(a.elements.get('draft-status').textContent,/근거가 바뀌/);
  const old=a.click('refresh'),latest=a.click('refresh');a.requests[2].resolve(response({},403));await latest;a.requests[1].resolve(response(v));await old;concealed(a);
  const restored=a.click('refresh');a.requests[3].resolve(response(v));await restored;await a.window.fire('pagehide',{persisted:true});concealed(a);
  const show=a.window.fire('pageshow',{persisted:true});a.requests[4].resolve(response({},403));await show;concealed(a);
};
if(process.argv[3])tests.departmentDetail=async()=>{
  const v=JSON.parse(fs.readFileSync(process.argv[3],"utf8")),a=await app();
  const load=a.click("refresh");a.requests[0].resolve(response(v));await load;
  assert.match(a.elements.get("owners").textContent,/결제 업무 책임: 결제 운영 담당/);
  assert.match(a.elements.get("results").textContent,/점포 원본에서 접수와 표시를 확인/);
  assert.match(a.elements.get("needed-title").textContent,/결제.*담당.*신고된 결제 이상/);
  assert.match(a.elements.get("review-items").textContent,/신고된 결제 이상/);
};
if(process.argv[3])tests.humanHttpPayload=async()=>{
  const v=JSON.parse(fs.readFileSync(process.argv[3],'utf8')),a=await app();assert.equal(v.summary.review_request.status,'PARTIALLY_VERIFIED');assert.equal(v.closeout_assessment.customer_draft.status,'REVIEW_REQUIRED');
  const load=a.click('refresh');a.requests[0].resolve(response(v));await load;assert.match(a.elements.get('review-story').textContent,/일부 확인.*미해결/);assert.match(a.elements.get('review-items').textContent,/금액.*일치 확인/);assert.match(a.elements.get('review-items').textContent,/통화/);assert.match(a.elements.get('closeout-story').textContent,/재검토/);
  await a.click('report-button');a.elements.get('reply-items').children[0].children[0].checked=false;a.elements.get('message').value='HTTP 원본 연결 뒤 통화 보고';const submit=a.elements.get('reply-form').fire('submit');const p=JSON.parse(a.requests[1].options.body);assert.equal(p.items.length,1);assert.equal(p.items[0].item_id,'CURRENCY_REVIEW');assert.equal(p.request_id,v.summary.review_request.request_id);
  const current=a.click('refresh');a.requests[2].resolve(response({},403));await current;a.requests[1].resolve(response({view:v,receipt:{handler_kind:'PAYMENT_CONSISTENCY_REVIEW_ONLY',receipt_state:'READ_ONLY_NEXT_ACTION_RECORDED'}}));await submit;concealed(a);assert.equal(a.elements.get('review-items').textContent,'');assert.equal(a.elements.get('reply-items').textContent,'');assert.match(a.elements.get('feedback').textContent,/수신/);
  const restored=a.click('refresh');a.requests[3].resolve(response(v));await restored;await a.window.fire('pagehide',{persisted:true});concealed(a);const show=a.window.fire('pageshow',{persisted:true});a.requests[4].resolve(response({},403));await show;concealed(a);
};
tests.nonPaymentHandoff=async()=>{
  const a=await app(),sample=fixture();
  function copy(summary,ready=false,filterWaiting=false){
    const v={...sample,summary:{inquiry_responsible_role:"VOC_INTAKE",work_responsible_role:"ORDER_OPERATIONS",...summary}};
    return a.read(`nonPaymentHandoff(${JSON.stringify(v)},${ready},${filterWaiting})`);
  }
  const sent={status:"RESULT_UNKNOWN",next_action:"READ_EXTERNAL_STATUS_ONLY_NO_RESEND"};
  assert.match(copy(sent).task,/다시 보내지/);
  assert.match(copy({...sent,stop_requested:true}).headline,/중지/);
  assert.match(copy({status:"READY_FOR_CLOSEOUT"},true).title,/문의 접수 담당/);
  assert.doesNotMatch(copy({status:"READY_FOR_CLOSEOUT"}).headline,/해결됐|표시됐/);
  assert.equal(copy({status:"WAITING_EXTERNAL",next_action:"WAIT_FOR_DISPLAY_PROCESSING"}).task,"");
  const filter={needed_action:"REQUEST_SCREEN_FILTER_REVIEW",requested_role:"DISPLAY_REVIEWER"};
  const screenStatus=verification_status=>copy({status:"WAITING_HUMAN",human_request:{...filter,verification_status}},false,true);
  assert.match(screenStatus("PENDING").why,/보고/);
  assert.match(screenStatus("UNVERIFIED").headline,/재확인/);
  assert.match(screenStatus("NEEDS_MORE_INVESTIGATION").title,/추가 조사/);
  assert.match(copy({status:"HELD",next_action:"REQUEST_EXECUTION_AUTHORITY_REVIEW",hold_guidance:{reason:"CURRENT_EXECUTION_PERMISSION_MISSING"}}).task,/권한/);
};
(async()=>{let failed=0;for(const [name,test] of Object.entries(tests)){if(process.argv[2]&&process.argv[2]!==name)continue;try{await test();console.log("PASS inquiry-permission-ui."+name);}catch(e){failed++;console.error("FAIL inquiry-permission-ui."+name+"\n"+e.stack);}}process.exitCode=failed?1:0;})();
