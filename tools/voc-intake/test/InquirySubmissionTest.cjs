"use strict";
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const root=process.argv[2];
class Element {constructor(){this.textContent='';this.hidden=false;this.disabled=false;this.value='';this.children=[];this.handlers={};this.style={};}append(...xs){this.children.push(...xs)}replaceChildren(...xs){this.children=xs}addEventListener(k,f){this.handlers[k]=f}setAttribute(k,v){this[k]=String(v)}focus(){}}
const nodes=new Map();const el=id=>{if(!nodes.has(id))nodes.set(id,new Element());return nodes.get(id)};
// Explicit synthetic view for the committed-response/null-view UI branch.
// Reuse the approved inquiry input, never a private real-org readback.
const input=JSON.parse(fs.readFileSync(path.join(root,'data/connection-check/intake-only/voc.json'),'utf8'));
assert.equal(input.synthetic,true);
const initial={
  inquiry:{...input,inquiry_id:'VOC-UI-TEST',work_id:'WORK-UI-TEST',target:{order_id:input.reported_order_id,store_id:input.reporter.store_id}},
  summary:{status:'WAITING_HUMAN',stop_requested:false,resolved:false,customer_response_status:'NOT_SENT',crm_reflection_status:'NOT_CONNECTED',inquiry_responsible_role:'VOC_INTAKE',work_responsible_role:'ORDER_OPERATIONS',human_request:{request_id:'HREQ-UI-TEST',version:1,work_id:'WORK-UI-TEST',needed_action:'REQUEST_SCREEN_FILTER_REVIEW',verification_status:'OPEN',explanation:'합성 UI 수신 시험'}},
  timeline:[],evidence:{},actions:{accept:false,question:true,report:false},reviewer:'HUMAN-TEST-001',headline:'조회 조건 검토 필요',observation_notice:'합성 UI 시험 입력이며 실제 처리 결과가 아닙니다.'
};
el('view-data').textContent=JSON.stringify(initial);el('question-code').value='WHY_BLOCKED';
let calls=0;const ctx=vm.createContext({document:{getElementById:el,createElement:()=>new Element(),querySelector:()=>({content:'test-token'}),querySelectorAll:()=>[el('accept-button'),el('report-button'),el('question-button'),el('submit-reply')]},LIVE:true,crypto:require('node:crypto'),console,fetch:async()=>{calls++;return {ok:true,json:async()=>({receipt:{receipt_state:'RECORDED_NO_NEW_QUERY'},view:null,view_refresh_required:true,message:'응답은 수신됐지만 최신 화면을 확인하지 못했습니다. 다시 제출하지 말고 기록을 확인하세요.'})}}});
vm.runInContext(fs.readFileSync(path.join(root,'tools/voc-intake/ui/inquiry.js'),'utf8'),ctx);
(async()=>{ctx.openForm('QUESTION');el('message').value='조건 설명 요청';await el('reply-form').handlers.submit({preventDefault(){}});assert.equal(calls,1);assert.match(el('feedback').textContent,/응답은 수신/,'수신 성공 뒤 표시 실패를 수신 실패로 안내하면 안 됨');assert.equal(vm.runInContext('pending === null',ctx),true,'이미 수신된 응답을 재제출 대기로 남기면 안 됨');assert.equal(el('reply-form').hidden,true);assert.equal(el('question-button').hidden,true,'기록 재조회 전 추가 응답은 숨김');console.log('PASS inquiry-reflection.ui-committed-response-view-unavailable-no-resubmit')})().catch(e=>{console.error(e);process.exitCode=1});
