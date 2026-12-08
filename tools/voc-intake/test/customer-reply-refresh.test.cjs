// Runs the actual view loader; browser QA separately checks real DOM and form state.
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm'),assert=require('node:assert/strict'),test=require('node:test');
const html=fs.readFileSync(path.join(__dirname,'../ui/team-workspace.html'),'utf8');
const script=html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1];
new vm.Script(script);
const loader=script.slice(script.indexOf('async function load('),script.indexOf('/*@@CUSTOMER_SCRIPT@@*/'));
const row=(replies=[])=>({case_identity:'one',intake_context_ref:'product:one',status:'PRODUCT_ANSWERED',resolution:true,public_replies:replies});
const view=(record=row())=>({customer_mode:true,author:'가상 고객',cases:[record],entry_contexts:[{ref:'product:one'}]});
function app(hash='#case/one',initial=view()){
 const timers=new Map(),requests=[],elements={content:{innerHTML:'',replaceChildren(){this.innerHTML='';}},notice:{textContent:''},identity:{textContent:''},crumb:{textContent:''}};
 const document={activeElement:null,querySelectorAll:()=>[]};let next=initial,partial=0;
 const ctx={console,document,location:{hash},crypto:require('node:crypto').webcrypto,
  setTimeout:fn=>{const id=Symbol();timers.set(id,fn);return id;},clearTimeout:id=>timers.delete(id),
  $:id=>elements[id],data:undefined,serial:0,pollTimer:undefined,renderedRoute:undefined,loadError:undefined,
  fetch:async(url,options)=>{requests.push({url,options});if(next instanceof Error)throw next;if(next===403)return {ok:false,status:403};return {ok:true,status:200,json:async()=>structuredClone(next)};},
  resolutionDetail:r=>'DETAIL:'+r.public_replies.map(x=>x.body).join('|'),detail:r=>'OTHER:'+r.public_replies.map(x=>x.body).join('|'),
  entryDetail:()=> 'ENTRY',list:()=> 'LIST:'+ctx.data.cases.map(r=>r.public_replies.map(x=>x.body).join('|')).join('|'),
  updateLists(){},bindProductInquiry(){},updateCustomerEntry:()=>{partial++;elements.content.innerHTML='ENTRY:'+ctx.data.cases[0].public_replies.map(x=>x.body).join('|');return true;}};
 vm.createContext(ctx);vm.runInContext(loader+';globalThis.loader=load',ctx);
 return {ctx,document,elements,requests,timers,next:x=>next=x,partial:()=>partial,load:()=>ctx.loader(),async tick(){const first=timers.entries().next().value;assert.ok(first,'customer view must keep its read-only refresh scheduled after investigation');timers.delete(first[0]);await first[1]();}};
}
test('finished customer inquiry gets a later public reply through scheduled GET only',async()=>{
 const a=app();await a.load();a.next(view(row([{body:'새 답변'}])));await a.tick();
 assert.match(a.elements.content.innerHTML,/새 답변/);assert.ok(a.timers.size);assert.equal(a.ctx.location.hash,'#case/one');
 assert.ok(a.requests.every(r=>r.url==='/api/view'&&r.options.cache==='no-store'&&!r.options.method));
});
test('unchanged detail keeps DOM and pending customer input is preserved until editing finishes',async()=>{
 const a=app();await a.load();const marker=a.elements.content.innerHTML;await a.tick();assert.equal(a.elements.content.innerHTML,marker);
 const form={value:'작성 중',closest:()=>form};a.document.activeElement=form;a.next(view(row([{body:'답변'}])));await a.tick();
 assert.equal(form.value,'작성 중');assert.equal(a.elements.content.innerHTML,marker);
 a.document.activeElement=null;await a.tick();assert.match(a.elements.content.innerHTML,/답변/);
});
test('product entry updates inquiry region while leaving composer alone',async()=>{
 const a=app('#entry/product%3Aone/one');await a.load();a.next(view(row([{body:'상품 답변'}])));await a.tick();
 assert.equal(a.partial(),1);assert.match(a.elements.content.innerHTML,/상품 답변/);assert.ok(a.timers.size);
});
test('personal inquiry list observes reply changes',async()=>{
 const a=app('#personal');await a.load();a.next(view(row([{body:'목록 답변'}])));await a.tick();assert.match(a.elements.content.innerHTML,/목록 답변/);
});
test('permission denial clears private content and stops refreshing',async()=>{
 const a=app();await a.load();a.next(403);await a.tick();assert.equal(a.elements.content.innerHTML,'');assert.equal(a.ctx.data,undefined);assert.equal(a.timers.size,0);
});
test('temporary read failure keeps input and can recover through the next GET',async()=>{
 const a=app();await a.load();a.next(Error('temporary offline'));await a.tick();assert.ok(a.timers.size);assert.match(a.elements.notice.textContent,/temporary offline/);
 a.next(view(row([{body:'복구한 답변'}])));await a.tick();assert.match(a.elements.content.innerHTML,/복구한 답변/);assert.equal(a.elements.notice.textContent,'');
});
test('new inquiry composer is not periodically replaced',async()=>{
 const a=app('#new');await a.load();assert.equal(a.timers.size,0);
});

// Render the real staff detail, including the audit markup; no server or model call.
function staffAudit(history, mode='CODEX_EXEC_CHATGPT') {
 const start=script.indexOf('function resolutionDetail('),end=script.indexOf('function intakeForm(',start);
 const context={data:{customer_mode:false},sfCase:()=>'',collaborationPanel:()=>'',label:()=> '확인 중',
  esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;'),
  time:value=>value,fromSalesforce:()=>false};
 vm.createContext(context);vm.runInContext(script.slice(start,end),context);
 return context.resolutionDetail({subject:'가상 문의',owner:'주문팀',description:'상태 확인',headline:'조회 중',
  status:'HELD',history:[],model_mode:mode,model_history:history});
}
const auditEvent=(type,mode,data={status:'HELD'})=>({type,mode,data,at:'2026-12-09T00:00:00Z'});
test('code-only staff investigation does not claim an actual model response',()=>{
 const detail=staffAudit([auditEvent('RULE_ROUTED','CODE_RULES')]);
 assert.match(detail,/모델 호출 요청 0회/);assert.doesNotMatch(detail,/실제 모델 응답|실제 모델 호출 요청/);
});
test('failed live invocation is labelled as a request, not a successful response',()=>{
 const detail=staffAudit([auditEvent('MODEL_REQUEST','CODEX_APP_SERVER_INVESTIGATION'),auditEvent('NOT_CONFIRMED','CODEX_APP_SERVER_INVESTIGATION')]);
 assert.match(detail,/실제 모델 호출 요청 1회/);assert.doesNotMatch(detail,/실제 모델 응답/);
});
test('fixed and live requests keep their own recorded modes across investigations',()=>{
 const detail=staffAudit([auditEvent('MODEL_REQUEST','FIXED_TEST_RESPONSE'),auditEvent('MODEL_REQUEST','CODEX_EXEC_CHATGPT'),auditEvent('MODEL_REQUEST','OPENAI_RESPONSES_API')],'CODE_RULES');
 assert.match(detail,/실제 모델 호출 요청 2회/);assert.match(detail,/고정 대역 모델 호출 요청 1회/);
});
test('unknown historical request mode does not inherit the current live configuration',()=>{
 const detail=staffAudit([auditEvent('MODEL_REQUEST',undefined)]);
 assert.match(detail,/연결 종류 미확인 호출 요청 1회/);assert.doesNotMatch(detail,/실제 모델 응답|실제 모델 호출 요청/);
});
