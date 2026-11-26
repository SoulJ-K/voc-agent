"use strict";
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict');
const root=process.argv[2];
class Element {constructor(id=''){this.id=id;this._text='';this.hidden=false;this.disabled=false;this.value='';this.children=[];this.handlers={};this.style={};}get textContent(){return this._text+this.children.map(x=>x.textContent).join('')}set textContent(value){this._text=String(value);this.children=[]}append(...xs){this.children.push(...xs)}replaceChildren(...xs){this._text='';this.children=xs}addEventListener(k,f){this.handlers[k]=f}setAttribute(k,v){this[k]=String(v)}focus(){}}
const nodes=new Map();const el=id=>{if(!nodes.has(id))nodes.set(id,new Element(id));return nodes.get(id)};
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
const calls=[],window=new Element();
const buttons=['accept-button','report-button','question-button','submit-reply','cancel-reply','receipt-link','settings-link','refresh'];
const ctx=vm.createContext({document:{getElementById:el,createElement:()=>new Element(),querySelector:()=>({content:'test-token'}),querySelectorAll:()=>buttons.map(el)},window,LIVE:true,crypto:require('node:crypto'),console,fetch:async(url,options={})=>{
  const method=options.method||'GET';calls.push({url,method,body:options.body});
  if(method==='GET') {assert.equal(url,'/api/view');assert.equal(options.cache,'no-store');return {ok:true,json:async()=>initial};}
  assert.equal(method,'POST');assert.equal(url,'/api/reply');
  return {ok:true,json:async()=>({receipt:{receipt_state:'RECORDED_NO_NEW_QUERY'},view:null,view_refresh_required:true,message:'응답은 수신됐지만 최신 화면을 확인하지 못했습니다. 다시 제출하지 말고 기록을 확인하세요.'})};
}});
vm.runInContext(fs.readFileSync(path.join(root,'tools/voc-intake/ui/inquiry.js'),'utf8'),ctx);
(async()=>{
  // LIVE first checks current permission; do not replace or disable that GET.
  await new Promise(resolve=>setImmediate(resolve));
  assert.equal(calls.length,1);assert.equal(calls[0].method,'GET');
  assert.equal(typeof window.handlers.pagehide,'function');assert.equal(typeof window.handlers.pageshow,'function');
  assert.equal(el('description').textContent,input.description);assert.equal(el('question-button').hidden,false);
  ctx.openForm('QUESTION');assert.equal(vm.runInContext('pending !== null',ctx),true);
  el('message').value='조건 설명 요청';
  const submit=()=>el('reply-form').handlers.submit({preventDefault(){}});
  const first=submit();await submit();await first;
  assert.equal(calls.filter(x=>x.method==='GET').length,1,'최초 권한 GET은 한 번');
  assert.equal(calls.filter(x=>x.method==='POST').length,1,'수신 완료 POST는 한 번이며 중복 클릭은 재전송하지 않음');
  assert.equal(calls.length,2,'최초 GET과 응답 POST 외 자동 재요청 없음');
  const payload=JSON.parse(calls.find(x=>x.method==='POST').body);
  assert.equal(payload.items[0].kind,'QUESTION');assert.equal(payload.items[0].message,'조건 설명 요청');
  assert.match(el('feedback').textContent,/응답은 수신/,'수신 성공 뒤 표시 실패를 수신 실패로 안내하면 안 됨');
  assert.match(el('feedback').textContent,/다시 제출하지/);
  assert.equal(vm.runInContext('pending === null',ctx),true,'이미 수신된 응답을 재제출 대기로 남기면 안 됨');
  assert.equal(el('reply-form').hidden,true);
  assert.equal(el('question-button').hidden,true,'기록 재조회 전 추가 응답은 숨김');
  assert.equal(vm.runInContext('view === null',ctx),true,'이전 화면 객체는 재사용하지 않음');
  for(const id of ['subject','description','target','reviewer','identifiers','receipt-evidence','settings-evidence','evidence-json','explanation-text','view-data']) assert.equal(el(id).textContent,'',id+' 내용 숨김');
  assert.equal(el('message').value,'');
  for(const id of buttons.filter(id=>id!=='refresh')) assert.equal(el(id).disabled,true,id+' 재활성화 금지');
  assert.equal(el('refresh').disabled,false,'현재 기록을 다시 읽는 동작만 허용');
  ctx.openForm('QUESTION');await submit();await new Promise(resolve=>setImmediate(resolve));
  assert.equal(calls.length,2,'수신 후 최신 view가 없으면 재제출하지 않음');
  assert.equal(vm.runInContext('pending === null',ctx),true);
  console.log('PASS inquiry-reflection.ui-committed-response-view-unavailable-no-resubmit');
})().catch(e=>{console.error(e);process.exitCode=1});
