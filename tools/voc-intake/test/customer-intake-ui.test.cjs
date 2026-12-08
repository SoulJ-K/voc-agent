// Runs the actual intake UI functions with a small DOM seam; this is not a browser render test.
const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const html=fs.readFileSync(require('node:path').join(__dirname,'../ui/team-workspace.html'),'utf8');
const script=html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1];
new vm.Script(script); // Syntax check the entire page, not just the seam.
const code=script.slice(script.indexOf('function intakeForm('),script.indexOf('\nfunction ',script.indexOf('async function resolutionSubmit(')+10));
const sent=[],button={disabled:true},area={innerHTML:'',textContent:'',querySelectorAll:()=>[],focus(){}},notice={};
const fields={body:{value:'주문이 안 보여요'},conversational:{checked:true},intake_answer:{value:'L 사이즈예요'}};
const form={dataset:{resolution:'submit'},elements:fields,querySelector:s=>(s==='button'||s==='[data-intake-next]')?button:s==='[data-intake-review]'?area:null};
const sandbox={console,crypto:require('node:crypto').webcrypto,sessionStorage:{getItem:()=>null,setItem(){}},
 esc:s=>String(s),$:()=>notice,location:{},locationFor:()=> '#case/synthetic',load:async()=>{},
 post:async(route,payload)=>{sent.push({route,payload:JSON.parse(JSON.stringify(payload))});if(route.endsWith('intake-preview'))throw Error('synthetic model connection timeout');return {case_identity:'synthetic'};}};
vm.createContext(sandbox);vm.runInContext(code+'\nglobalThis.submit=resolutionSubmit;globalThis.render=renderIntake;',sandbox);
(async()=>{
 await sandbox.submit(form,null);
 assert.equal(fields.body.value,'주문이 안 보여요');assert.equal(fields.intake_answer.value,'L 사이즈예요');
 assert.equal(fields.conversational.checked,false);assert.equal(sent.length,1);
 await sandbox.submit(form,null); // Local explicit confirmation, no request.
 assert.equal(sent.length,1);assert.match(area.innerHTML,/L 사이즈예요/);
 delete fields.intake_answer; // Confirmation screen replaces answer input.
 await sandbox.submit(form,null);
 assert.equal(sent.length,2);assert.equal(sent[1].route,'/api/resolution-submit');
 assert.equal(sent[1].payload.body,'주문이 안 보여요\n\n[고객 추가 답변·미검증 주장]\nL 사이즈예요');
 await sandbox.submit(form,null);
 assert.equal(sent[1].payload.submission_id,sent[2].payload.submission_id);
 const renderForm={querySelector:s=>s==='[data-intake-review]'?area:s==='[data-intake-next]'?button:{},elements:{}};
 const review={stage:'QUESTION',question:'어느 주문인가요?',candidates:[{ref:'order:A',label:'상품 S'}],original:'원문',customer_answer:'',ready:false};
 sandbox.render(renderForm,review);
 assert.match(area.innerHTML,/data-intake-choice/);assert.ok(!area.innerHTML.includes('name="intake_answer"'));
 sandbox.render(renderForm,{...review,stage:'RELATION',relationships:[{label:'플리스 L',quote:'소매가 뜯어져'}]});
 assert.match(area.innerHTML,/맞아요/);assert.match(area.innerHTML,/아니에요/);
 assert.ok(!area.innerHTML.includes('name="intake_answer"'),'추론은 재입력 대신 확인');
 sandbox.render(renderForm,{...review,stage:'EXTRA',candidates:[]});
 assert.match(area.innerHTML,/name="intake_answer"/);assert.ok(!area.innerHTML.includes('data-intake-choice'));
 sandbox.render(renderForm,{...review,stage:'REVIEW',ready:true,candidates:[],confirmed:[],summary:'주문이 보이지 않아 확인을 요청하셨습니다.'});
 assert.match(area.innerHTML,/주문이 보이지 않아 확인을 요청/);assert.equal(button.textContent,'문의 등록하기');
 let release;
 sandbox.post=()=>new Promise(resolve=>{release=resolve;});
 const waitingArea={innerHTML:'writing',querySelectorAll:()=>[],focus(){}};
 const waitingButton={disabled:false};
 const typing={value:'소매가 벌어졌어요',readOnly:false};
 const waitingForm={isConnected:true,dataset:{resolution:'submit'},elements:{body:{value:'테스트 원문',readOnly:false},intake_answer:typing,conversational:{checked:true}},
   querySelector:s=>s==='[data-intake-next]'?waitingButton:s==='[data-intake-review]'?waitingArea:{}};
 const pending=sandbox.submit(waitingForm,null);
 assert.equal(typing.readOnly,true,'전송 후 응답 대기 중인 입력은 편집 상태처럼 보이면 안 됨');
 assert.equal(waitingArea.innerHTML,'writing');
 waitingForm.isConnected=false;
 release({...review,stage:'EXTRA',revision:1,context_ref:'',confirmed:[]});
 await pending;
 assert.equal(waitingArea.innerHTML,'writing','떠난 폼에 늦은 응답 적용 금지');
 assert.equal(typing.readOnly,false,'대기 종료 시 편집 잠금 해제');
 console.log('customer-intake-ui PASS: failure preserves original/reply, explicit confirmation, same submission id');
})().catch(e=>{console.error(e);process.exitCode=1;});

const storefront=fs.readFileSync(require('node:path').join(__dirname,'../ui/customer-storefront.js'),'utf8');
const shop={esc:s=>String(s).replaceAll('<','&lt;'),location:{hash:'#personal'},data:{cases:[],entry_contexts:[]},locationFor:r=>'#case/'+r.case_identity,intakeForm:ref=>'<form data-context="'+ref+'"></form>'};
vm.createContext(shop);vm.runInContext(storefront,shop);
const sample={case_identity:'same-inquiry',subject:'<script>unsafe',description:'고객 원문',status:'HELD',headline:'내부 조사 오류',draft:'PRIVATE-DRAFT',guidance:'SYNTHETIC-GUIDANCE',product_answers:[{answer:'SYNTHETIC-PRODUCT-ANSWER'}],origin_context:{product:'플리스 재킷',option:'L',entry:'ORDER_DETAIL'}};
const detail=shop.shopDetail(sample);
const paymentWaiting=shop.shopDetail({...sample,status:'WAITING_TEAM',headline:'배송팀에서 원본을 확인해야 합니다.'});
assert.doesNotMatch(paymentWaiting,/배송팀에서 원본/);
assert.match(paymentWaiting,/문의하신 내용을 확인하고 있습니다/);
const needsInfo=shop.shopDetail({...sample,status:'WAITING_CUSTOMER',
  customer_progress:'정확한 확인을 위해 아래 정보가 필요합니다.',question:'주문번호를 알려 주세요.'});
assert.match(needsInfo,/정확한 확인을 위해 아래 정보가 필요합니다/);
assert.match(needsInfo,/주문번호를 알려 주세요/);
assert.ok(detail.includes('same-inquiry')&&detail.includes('고객 원문')&&detail.includes('아직 등록된 담당자 답변이 없습니다'));
for(const secret of ['PRIVATE-DRAFT','SYNTHETIC-GUIDANCE','SYNTHETIC-PRODUCT-ANSWER','내부 조사 오류','<script>unsafe'])assert.ok(!detail.includes(secret));
assert.ok(shop.shopEntry({entry:'ORDER_DETAIL',product:'플리스',option:'L',ref:'order:F-OWN',order_id:'F-OWN'}).includes('data-context="order:F-OWN"'));
console.log('storefront-ui PASS: scoped order context, unchanged inquiry identity, escaped original, no simulated public reply');
shop.data.cases=[{...sample,intake_context_ref:'order:F-OWN'}, {...sample,case_identity:'OTHER-OPTION',intake_context_ref:'order:F-OTHER'}];
const productPanel=shop.shopEntry({entry:'ORDER_DETAIL',product:'플리스',option:'L',ref:'order:F-OWN',order_id:'F-OWN'});
assert.ok(productPanel.includes('role="tablist"')&&productPanel.includes('문의 작성')&&productPanel.includes('same-inquiry'));
assert.ok(!productPanel.includes('OTHER-OPTION'));
console.log('product-inquiry PASS: detail tabs, scoped same-context inquiry list and inline composer');

const replied=shop.shopDetail({...sample,public_replies:[{body:'<script>공개 댓글',team:'상품팀',author:'가상 담당자',at:'2026-12-02T00:00:00Z'}]});
assert.ok(replied.includes('&lt;script>공개 댓글')&&!replied.includes('<script>공개 댓글'));

shop.data.cases=[{...sample,intake_context_ref:'order:F-OWN',public_replies:[{body:'검증된 공개 댓글',team:'상품팀',author:'가상 담당자',at:'2026-12-02T00:00:00Z'}]}];
assert.ok(shop.shopEntry({entry:'ORDER_DETAIL',product:'플리스',option:'L',ref:'order:F-OWN',order_id:'F-OWN'}).includes('검증된 공개 댓글'));

const test=require('node:test');
test('수신 확인된 가상 안내는 같은 고객 상세와 주문 문의에 다시 표시한다',()=>{
 const received={...sample,status:'GUIDANCE_SENT',guidance:'<script>검토 후 보낸 가상 안내',public_replies:[],intake_context_ref:'order:F-OWN'};
 const detail=shop.shopDetail(received);
 assert.match(detail,/받은 가상 안내/);assert.match(detail,/&lt;script>검토 후 보낸 가상 안내/);
 assert.doesNotMatch(detail,/<script>검토 후 보낸 가상 안내|SYNTHETIC-PRODUCT-ANSWER|PRIVATE-DRAFT/);
 assert.equal(shop.shopStatus(received),'가상 안내 수신');
 shop.data.cases=[received,{...received,case_identity:'OTHER-ORDER',intake_context_ref:'order:F-OTHER',guidance:'다른 주문의 안내'}];
 const panel=shop.shopEntry({entry:'ORDER_DETAIL',product:'플리스',option:'L',ref:'order:F-OWN',order_id:'F-OWN'});
 assert.match(panel,/&lt;script>검토 후 보낸 가상 안내/);assert.match(panel,/data-inquiry-status="answered"/);
 assert.doesNotMatch(panel,/다른 주문의 안내/);
 assert.ok(shop.shopCases().includes('가상 안내 수신'));
});
test('상품 조사 결과와 수신 미확인 안내를 공개 답변으로 바꾸지 않는다',()=>{
 for(const status of ['PRODUCT_ANSWERED','READY','RESULT_UNKNOWN','HELD']){
  const record={...sample,status};
  assert.doesNotMatch(shop.shopDetail(record),/SYNTHETIC-GUIDANCE|SYNTHETIC-PRODUCT-ANSWER|PRIVATE-DRAFT/);
  assert.notEqual(shop.shopStatus(record),'가상 안내 수신');
 }
 assert.notEqual(shop.shopStatus({...sample,status:'GUIDANCE_SENT',guidance:''}),'가상 안내 수신');
 const record={...sample,status:'GUIDANCE_SENT',guidance:'수신한 안내',public_replies:[{body:'별도 공개 댓글',team:'주문팀',author:'가상 담당자',at:'2026-12-07T00:00:00Z'}]};
 assert.match(shop.shopDetail(record),/수신한 안내/);assert.match(shop.shopDetail(record),/별도 공개 댓글/);
});

test('공개 댓글이 있어도 추가 정보 요청이 있으면 해당 필터에 남는다',()=>{
 const record={...sample,status:'WAITING_CUSTOMER',intake_context_ref:'order:F-OWN',public_replies:[{body:'주문번호를 알려 주세요.',team:'주문팀',author:'가상 담당자',at:'2026-12-07T00:00:00Z'}]};
 shop.data.cases=[record];const panel=shop.shopEntry({entry:'ORDER_DETAIL',product:'플리스',option:'L',ref:'order:F-OWN',order_id:'F-OWN'});
 assert.match(panel,/data-inquiry-status="question"/);assert.doesNotMatch(panel,/data-inquiry-status="answered"/);
});

require('node:test').test('고객 문의 목록은 답변 등록과 해결·미해결·철회 마감을 구분한다',()=>{
 const source=fs.readFileSync(require('node:path').join(__dirname,'../ui/customer-storefront.js'),'utf8');
 const context={};vm.createContext(context);vm.runInContext(source,context);
 for(const [case_state,label] of Object.entries({CLOSED_RESOLVED:'해결 마감',CLOSED_UNRESOLVED:'미해결 마감',CLOSED_WITHDRAWN:'철회 마감'}))
   assert.equal(context.shopStatus({case_state,status:'READY',public_replies:[{}]}),label);
 assert.equal(context.shopStatus({case_state:'OPEN',status:'READY',public_replies:[{}]}),'답변 등록');
});

test('공개 답변이 등록되면 진행 안내도 답변 확인으로 표시하며 문의 상태를 바꾸지 않는다',()=>{
 const record={...sample,status:'WAITING_TEAM',customer_progress:'문의하신 내용을 확인하고 있습니다.',public_replies:[{id:'reply-1',body:'등록된 실제 답변',team:'주문팀',author:'담당자',at:'2026-12-08T01:02:03Z'}]};
 const before=JSON.stringify(record);assert.equal(shop.shopProgress(record),'담당자의 답변이 등록되었습니다. 답변 내용을 확인해 주세요.');assert.match(shop.shopDetail(record),/담당자의 답변이 등록되었습니다/);assert.equal(JSON.stringify(record),before);
 assert.equal(shop.shopProgress({...record,public_replies:[]}),record.customer_progress);assert.equal(shop.shopProgress({public_replies:[]}),'문의하신 내용을 확인하고 있습니다.');
});
