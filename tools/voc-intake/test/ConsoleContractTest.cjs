const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path');
const ui=path.resolve(__dirname,'../../../docs/design/voc-console-baseline');
test('기준 화면이 동일 출처의 실제 처리 연결을 허용한다',()=>{
 const html=fs.readFileSync(path.join(ui,'index.html'),'utf8');
 assert.match(html,/connect-src 'self'/);
 assert.match(html,/src="connected.js"/);
});
test('기존 데이터와 기본 화면의 전체 목록을 보존한다',()=>{
 const data=require(path.join(ui,'data.js'));
 assert.equal(data.length,15);
 assert.equal(data.filter(x=>x.id.startsWith('VOC-')).length,6);
 assert.equal(data.filter(x=>x.id.startsWith('FASHION-')).length,9);
 assert.ok(data.every(x=>Array.isArray(x.legacy)));
});

test('접수 관계·요청·미확인을 근거와 구분하고 HTML을 이스케이프한다',()=>{
 const vm=require('node:vm');const ctx={window:{},esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')};
 vm.createContext(ctx);vm.runInContext(fs.readFileSync(path.join(ui,'connected.js'),'utf8'),ctx);
 const html=ctx.intakeClaimsHtml({relationships:[{label:'주문 L',quote:'<script>교환'}],requests:[{issue_quote:'주문 S 미수령',desired_quote:'배송 위치 확인'}],unconfirmed:['발생 원인 미확인']});
 assert.ok(html.includes('주문 L')&&html.includes('배송 위치 확인')&&html.includes('발생 원인 미확인'));
 assert.ok(html.includes('&lt;script&gt;')&&!html.includes('<script>'));
 assert.ok(html.includes('원인이나 거래 상태를 확인한 근거와 구분'));
 assert.equal(ctx.intakeClaimsHtml(null),'');
});

async function paymentConsole(overrides={},respond,productReferences=[],consoleData={},workspace){
 const vm=require('node:vm');
 const record={case_identity:'payment-case',accessible:true,subject:'가상 결제 문의',description:'같은 금액이 두 번 결제됐어요.',
   owner:'결제팀',status:'WAITING_APPROVAL',history:[],can_payment_decide:true,can_public_reply:false,
   staff_task:{id:'current-payment-task',kind:'PAYMENT_APPROVAL',evidence_fingerprint:'current-evidence',body:'매입 기록 확인'},...overrides};
 const nodes=new Map(),requests=[],reads=[];
 function node(id){
  if(!nodes.has(id))nodes.set(id,{innerHTML:'',value:'',textContent:'',options:[],hidden:false,disabled:false,
   setAttribute(){},closest(){return{firstChild:{textContent:''}};},querySelectorAll(){return[];},querySelector(){return null;}});
  return nodes.get(id);
 }
 const select=node('payment-decision'),button=node('payment-submit'),status=node('payment-decision-progress');
 node('list-view').hidden=true;
 const form=node('payment-decision-form');form.elements={decision:select};
 form.querySelector=selector=>selector==='button'?button:status;
 for(const id of ['draft-edit-form','guidance-finish-form','receipt-recheck-form','crm-import-form','lifecycle-form','order-correction-form']){
  const f=node(id);f.elements={text:node('draft-edit-text'),pickup_at:node('finish-pickup-at'),source:node('crm-choice')};
   f.querySelector=selector=>selector==='button'?node(id+'-button'):node(id+'-status');
   if(id==='order-correction-form')f.elements={order_id:node('corrected-order'),reason:node('order-correction-reason')};
   if(id==='lifecycle-form')f.elements={action:node('lifecycle-action'),reason:node('lifecycle-reason')};
 }
 const productForms=productReferences.map((ref,index)=>{
  const button={disabled:false},status={textContent:''};
  return{dataset:{referenceIndex:String(index)},button,status,
   querySelector:selector=>selector==='button'?button:status};
 });
 const managementForms=['ASSIGN','TRANSFER'].map(action=>{
  const prefix='management-'+action.toLowerCase();
  const form={dataset:{management:action},elements:{account:node(prefix+'-target'),reason:node(prefix+'-reason')},
   querySelector:selector=>node(prefix+(selector==='button'?'-button':'-status'))};
  if(action==='TRANSFER')form.elements.due=node(prefix+'-due');
  return form;
 });
 node('detail-view').querySelectorAll=selector=>selector==='[data-product-reference]'&&
  node('detail-view').innerHTML.includes('data-product-reference')?productForms:
  selector==='[data-management]'?managementForms.filter(form=>node('detail-view').innerHTML.includes('data-management="'+form.dataset.management+'"')):[];
 function lookup(id){
  if(['payment-decision-form','public-reply-form','internal-report-form','request-order-reference','use-reply-draft','draft-edit-form','guidance-finish-form','receipt-recheck-form','lifecycle-form','related-read','recover-investigation','engine-open','engine-sync','order-correction-form'].includes(id) &&
     !node('detail-view').innerHTML.includes('id="'+id+'"'))return null;
  return node(id);
 }
 const storage=new Map();let sequence=0;
 const ctx={window:{VOC_TOKEN:'test-csrf',VOC_STAFF_SESSION:true},document:{querySelector:node},$:lookup,crypto:{randomUUID:()=>`request-${++sequence}`},
  esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;'),
  renderDetail(){},loadRows(){ctx.rows=[];},rows:[],lastList:'#list',options:()=>'',renderRows(){},tell(){},read:(key,fallback)=>storage.has(key)?storage.get(key):fallback,write:(key,value)=>{storage.set(key,value);return true;},
  location:{hash:'#case/payment-case'},setInterval(fn){ctx.poll=fn;},URLSearchParams,updateFilters(){},
  fetch:async(route,options)=>{
   if(options.method==='POST'){
    const payload=JSON.parse(options.body);requests.push({route,payload,headers:options.headers});
    if(respond)return respond(payload,record,route);
    Object.assign(record,{status:'HELD',can_payment_decide:false,
      staff_task:{...record.staff_task,decision:payload.decision,decided_at:'2026-12-04T04:00:00Z'}});
    return {ok:true,json:async()=>record};
   }
   reads.push(route);return {ok:true,json:async()=>({cases:[JSON.parse(JSON.stringify(record))],team:'결제팀',author:'가상 검토자',...(typeof consoleData==='function'?consoleData():consoleData)})};
  }};
 if(workspace)ctx.window.VocTimesaleWorkspace=workspace;
 ctx.route=()=>ctx.renderDetail(record.case_identity);
 vm.createContext(ctx);vm.runInContext(fs.readFileSync(path.join(ui,'connected.js'),'utf8'),ctx);
 await new Promise(resolve=>setImmediate(resolve));
 return{ctx,record,node,form,select,button,status,requests,reads,productForms,managementForms,html:()=>node('detail-view').innerHTML};
}

const managementFixture=()=>({role:'TEAM_LEAD',role_label:'팀장',basis:'current-management-basis',can_assign:true,can_transfer:false,
 assign_targets:[{account:'staff-product',team:'상품팀',display_name:'<가상 담당>',role_label:'담당자'}],transfer_targets:[],history:[]});

test('타임세일은 원문 제목과 업무 READY를 보존하며 서버가 확인한 표시 제목·답변 단계를 사용한다',async()=>{
 const original='[FASHION-TRIAL-ENGINE100] TS-001 · 타임세일 문의';
 for(const [state,label] of [['WAITING_RULE','규칙 승인 대기'],['REPLY_REVIEW','답변 검토 대기'],['REPLY_REGISTERED','답변 등록 완료'],['REPLY_UNCONFIRMED','답변 등록 확인 필요']]){
  const screen=await paymentConsole({subject:original,display_subject:'니트 할인 금액이 달라요. <원문>',status:'READY',can_payment_decide:false,
   timesale_display:{state,label,reply_registered:state==='REPLY_REGISTERED'},staff_task:{body:state==='REPLY_REGISTERED'?'원래 Salesforce 문의의 답변과 결과 등록을 확인했습니다.':'현재 단계의 확인이 필요합니다.'}});
  assert.match(screen.html(),new RegExp(label));assert.match(screen.html(),/니트 할인 금액이 달라요\. &lt;원문&gt;/);assert.doesNotMatch(screen.html(),/FASHION-TRIAL-ENGINE100/);
  assert.equal(screen.record.subject,original);assert.equal(screen.record.status,'READY');
 }
 const ordinary=await paymentConsole({status:'READY',can_payment_decide:false});assert.match(ordinary.html(),/답변 준비/);assert.match(ordinary.html(),/가상 결제 문의/);
});

test('서버가 관리 권한을 준 경우에만 배정 폼을 표시하고 이름과 이력을 안전하게 표시한다',async()=>{
 const ordinary=await paymentConsole();assert.doesNotMatch(ordinary.html(),/data-management=/);
 const m=managementFixture();m.history.push({author:'<관리자>',action:'ASSIGN',from_team:'상품팀',to_team:'상품팀',to_account:'staff-product',reason:'<script>배정',at:new Date().toISOString()});
 const lead=await paymentConsole({management:m});
 assert.match(lead.html(),/data-management="ASSIGN"/);assert.doesNotMatch(lead.html(),/data-management="TRANSFER"/);
 assert.match(lead.html(),/label for="management-assign-target"/);assert.match(lead.html(),/&lt;가상 담당&gt;/);assert.match(lead.html(),/&lt;script&gt;배정/);
});

test('팀장 배정은 현재 근거와 이유를 보내고 중복 클릭은 한 번만 등록한다',async()=>{
 let complete;const waiting=new Promise(resolve=>{complete=resolve;});
 const screen=await paymentConsole({management:managementFixture()},async(payload,record,route)=>{
  assert.equal(route,'/api/resolution-management');await waiting;
  record.management.history.push({id:payload.id,author:'가상 팀장',action:'ASSIGN',from_team:'상품팀',to_team:'상품팀',to_account:payload.to_account,reason:payload.reason,at:new Date().toISOString()});
  return{ok:true,json:async()=>record};
 });
 const form=screen.managementForms[0];form.elements.account.value='staff-product';form.elements.reason.value='업무량 조정';
 const first=form.onsubmit({preventDefault(){}});await form.onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);complete();await first;
 assert.deepEqual(screen.requests[0].payload,{case_identity:'payment-case',id:'request-1',basis:'current-management-basis',action:'ASSIGN',to_account:'staff-product',reason:'업무량 조정'});
 assert.match(screen.html(),/관리 변경 이력/);
});

test('관리 응답 유실은 이력을 먼저 확인하고 권한 거절은 입력을 보존한다',async()=>{
 const recovered=await paymentConsole({management:managementFixture()},async(payload,record)=>{
  record.management.history.push({id:payload.id,author:'가상 팀장',action:'ASSIGN',from_team:'상품팀',to_team:'상품팀',to_account:payload.to_account,reason:payload.reason,at:new Date().toISOString()});
  throw Error('synthetic response loss');
 });
 let form=recovered.managementForms[0];form.elements.account.value='staff-product';form.elements.reason.value='확인된 배정';await form.onsubmit({preventDefault(){}});
 assert.equal(recovered.requests.length,1);assert.match(recovered.html(),/확인된 배정/);assert.ok(recovered.reads.length>=2);
 const denied=await paymentConsole({management:managementFixture()},async()=>({ok:false,status:403,json:async()=>({error:'관리 권한 변경'})}));
 form=denied.managementForms[0];form.elements.account.value='staff-product';form.elements.reason.value='보존할 입력';await form.onsubmit({preventDefault(){}});
 assert.equal(form.elements.reason.value,'보존할 입력');assert.equal(form.elements.account.disabled,false);
 assert.match(denied.node('management-assign-status').textContent,/권한 변경/);
});

test('현재 결제 권한자에게만 보류·재조사 입력을 표시한다',async()=>{
 const allowed=await paymentConsole();
 assert.match(allowed.html(),/id="payment-decision-form"/);
 assert.match(allowed.html(),/value="KEEP_ON_HOLD"/);
 assert.match(allowed.html(),/value="REINVESTIGATE"/);
 assert.match(allowed.html(),/value="">결정을 선택하세요/);
 const denied=await paymentConsole({can_payment_decide:false});
 assert.doesNotMatch(denied.html(),/id="payment-decision-form"/);
});

for(const decision of ['KEEP_ON_HOLD','REINVESTIGATE'])test('결제 판단 화면에서 현재 업무·근거로 등록: '+decision,async()=>{
 const screen=await paymentConsole();screen.select.value=decision;
 assert.equal(typeof screen.form.onsubmit,'function');
 await screen.form.onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);
 assert.deepEqual(JSON.parse(JSON.stringify(screen.requests[0])),{route:'/api/resolution-team-report',payload:{case_identity:'payment-case',
  task_id:'current-payment-task',evidence_fingerprint:'current-evidence',decision},
  headers:{'Content-Type':'application/json','X-VOC-Token':'test-csrf'}});
 assert.doesNotMatch(screen.html(),/id="payment-decision-form"/);
 assert.match(screen.html(),/등록한 결제 판단/);
 assert.equal(screen.ctx.rows.find(row=>row.id==='payment-case').state,'확인 필요','전체 목록도 같은 등록 결과로 갱신');
});

test('판단 미선택은 전송하지 않고 같은 폼의 중복 등록을 막는다',async()=>{
 let release;
 const screen=await paymentConsole({},()=>new Promise(resolve=>{release=resolve;}));
 await screen.form.onsubmit({preventDefault(){}});assert.equal(screen.requests.length,0);
 screen.select.value='KEEP_ON_HOLD';
 const first=screen.form.onsubmit({preventDefault(){}});
 await screen.form.onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);assert.equal(screen.button.disabled,true);assert.equal(screen.select.disabled,true);
 release({ok:true,json:async()=>({...screen.record,status:'HELD',can_payment_decide:false,
  staff_task:{...screen.record.staff_task,decision:'KEEP_ON_HOLD'}})});await first;
});

test('권한·근거 거부를 성공으로 표시하지 않고 선택을 보존한다',async()=>{
 const screen=await paymentConsole({},()=>({ok:false,status:403,json:async()=>({error:'현재 근거 확인 필요'})}));
 screen.select.value='REINVESTIGATE';await screen.form.onsubmit({preventDefault(){}});
 assert.match(screen.status.textContent,/현재 근거 확인 필요/);
 assert.equal(screen.select.value,'REINVESTIGATE');assert.equal(screen.button.disabled,false);
 assert.doesNotMatch(screen.html(),/등록한 결제 판단/);
});

test('응답 유실 뒤에는 재전송 전에 저장된 진행을 다시 읽는다',async()=>{
 const screen=await paymentConsole({},()=>{throw new Error('lost response');});
 screen.select.value='KEEP_ON_HOLD';await screen.form.onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);
 assert.deepEqual(screen.reads,['/api/console','/api/console']);
 assert.match(screen.html(),/id="payment-decision-form"/);
});

const productReference={attribute_id:'WEIGHT',attribute:'무게',answer:'280 mm 한 짝, 깔창 포함 334 g',basis:'한 짝, 깔창 포함',
 document:'상품팀 승인 제조 측정표',version:'TF-MFG-5',reference:'TF-QA-280-W',fingerprint:'current-product-proof'};
function productRecord(references=[productReference]){
 return{owner:'상품팀',status:'WAITING_TEAM',can_payment_decide:false,
  staff_task:{id:'product-task',state:'WAITING',target:'상품팀',product_attributes:['WEIGHT']},product_references:references};
}
test('상품팀이 받은 독립 원본과 기준·버전을 표시하고 현재 업무에서만 재개한다',async()=>{
 const screen=await paymentConsole(productRecord(),null,[productReference]);
 assert.match(screen.html(),/이 원본 확인 및 문의 재개/);
 for(const value of ['334 g','한 짝, 깔창 포함','TF-MFG-5','TF-QA-280-W'])assert.ok(screen.html().includes(value));
 const absent=await paymentConsole(productRecord([]));assert.match(absent.html(),/일치하는 독립 원본이 없습니다/);
 assert.doesNotMatch(absent.html(),/data-product-reference/);
 const other=await paymentConsole({owner:'주문팀',can_payment_decide:false});assert.doesNotMatch(other.html(),/data-product-reference/);
 const resumed=await paymentConsole({...productRecord(),status:'INVESTIGATING'},null,[productReference]);
 assert.doesNotMatch(resumed.html(),/data-product-reference/);
});
test('화면의 원본 확인이 현재 업무·속성·근거를 전달하고 목록을 갱신한다',async()=>{
 const screen=await paymentConsole(productRecord(),(payload,record)=>{
  Object.assign(record,{status:'INVESTIGATING',product_references:undefined});
  return{ok:true,json:async()=>record};
 },[productReference]);
 await screen.productForms[0].onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);
 assert.deepEqual(screen.requests[0].payload,{case_identity:'payment-case',task_id:'product-task',attribute:'WEIGHT',
  reference:'TF-QA-280-W',fingerprint:'current-product-proof'});
 assert.equal(screen.requests[0].route,'/api/resolution-product-report');
 assert.equal(screen.ctx.rows.find(r=>r.id==='payment-case').state,'조사 중');
 assert.doesNotMatch(screen.html(),/data-product-reference/);
});
test('원본 확인 중에는 다른 원본의 중복 제출도 막는다',async()=>{
 let release;const second={...productReference,attribute_id:'MATERIAL'};
 const screen=await paymentConsole(productRecord([productReference,second]),()=>new Promise(resolve=>{release=resolve;}),[productReference,second]);
 const first=screen.productForms[0].onsubmit({preventDefault(){}});
 await screen.productForms[1].onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);assert.ok(screen.productForms.every(f=>f.button.disabled));
 release({ok:true,json:async()=>({...screen.record,status:'INVESTIGATING'})});await first;
});
test('상품 근거 거부와 응답 유실은 성공으로 표시하지 않고 재조회한다',async()=>{
 const rejected=await paymentConsole(productRecord(),()=>({ok:false,status:403,json:async()=>({error:'원본 변경'})}),[productReference]);
 await rejected.productForms[0].onsubmit({preventDefault(){}});
 assert.match(rejected.productForms[0].status.textContent,/원본 변경/);assert.equal(rejected.productForms[0].button.disabled,false);
 const lost=await paymentConsole(productRecord(),()=>{throw Error('response lost');},[productReference]);
 await lost.productForms[0].onsubmit({preventDefault(){}});
 assert.equal(lost.requests.length,1);assert.deepEqual(lost.reads,['/api/console','/api/console']);
});

const draftRecord=()=>({status:'READY',can_payment_decide:false,draft:'원래 초안',basis:'current-basis',
 draft_edit:{editable:true,workflow_id:'payment-case',version:0,basis:'current-basis',text:'원래 초안'}});
test('초안 수정·저장은 현재 버전과 근거를 보내고 저장본을 다시 표시한다',async()=>{
 const screen=await paymentConsole(draftRecord(),(payload,record)=>{
  record.draft_edit={...record.draft_edit,text:payload.text,version:1};return{ok:true,json:async()=>({saved_version:1})};
 });
 assert.match(screen.html(),/id="draft-edit-form"/);screen.node('draft-edit-text').value='수정한 가상 안내';
 await screen.node('draft-edit-form').onsubmit({preventDefault(){}});
 const sent=screen.requests[0];assert.equal(sent.route,'/api/resolution-draft');
 assert.deepEqual(sent.payload,{workflow_id:'payment-case',version:0,basis:'current-basis',text:'수정한 가상 안내',save_id:'request-1'});
 assert.match(screen.html(),/수정한 가상 안내/);assert.match(screen.html(),/버전 1/);
 assert.match(screen.html(),/<details><summary>내부 검증 초안 원문<\/summary>[\s\S]*?<p class="quote">원래 초안/,'내부 검증 원문은 접힌 기록으로 보존');
 assert.equal(screen.record.draft,'원래 초안');
 const denied=await paymentConsole({...draftRecord(),draft_edit:{...draftRecord().draft_edit,editable:false}});
 assert.doesNotMatch(denied.html(),/id="draft-edit-form"/);
});
test('초안 버전 충돌은 입력을 보존하고 성공으로 표시하지 않는다',async()=>{
 const screen=await paymentConsole(draftRecord(),()=>({ok:false,status:409,json:async()=>({error:'초안 버전 변경'})}));
 screen.node('draft-edit-text').value='보존할 수정본';await screen.node('draft-edit-form').onsubmit({preventDefault(){}});
 assert.equal(screen.node('draft-edit-text').value,'보존할 수정본');assert.match(screen.node('draft-edit-form-status').textContent,/버전 변경/);
});
test('결과 재확인은 권한이 있을 때 같은 문의만 보내고 현재 결과를 표시한다',async()=>{
 const screen=await paymentConsole({status:'RESULT_UNKNOWN',can_payment_decide:false,can_recheck:true},(_payload,record)=>{
  record.status='WAITING_EXTERNAL';record.can_recheck=false;return{ok:true,json:async()=>record};
 });
 assert.match(screen.html(),/id="receipt-recheck-form"/);
 await screen.node('receipt-recheck-form').onsubmit({preventDefault(){}});
 assert.deepEqual(screen.requests[0].payload,{case_identity:'payment-case'});assert.equal(screen.requests[0].route,'/api/resolution-recheck');
 assert.doesNotMatch(screen.html(),/id="receipt-recheck-form"/);
 assert.match(screen.html(),/외부 확인 대기/);
 const denied=await paymentConsole({can_payment_decide:false,can_recheck:false});assert.doesNotMatch(denied.html(),/id="receipt-recheck-form"/);
});
test('가상 안내 마감은 저장 버전과 근거를 전송하고 Salesforce 문의에는 표시하지 않는다',async()=>{
 const screen=await paymentConsole({...draftRecord(),can_finish:true},(_payload,record)=>{
  record.status='GUIDANCE_SENT';record.can_finish=false;return{ok:true,json:async()=>record};
 });
 screen.node('draft-edit-text').value='원래 초안';assert.match(screen.html(),/id="guidance-finish-form"/);
 await screen.node('guidance-finish-form').onsubmit({preventDefault(){}});
 assert.equal(screen.requests[0].route,'/api/resolution-finish');assert.deepEqual(screen.requests[0].payload,
  {case_identity:'payment-case',task_id:'payment-case',basis:'current-basis',draft_version:0,pickup_at:null});
 assert.match(screen.html(),/가상 안내 수신 확인/);
 const sf=await paymentConsole({...draftRecord(),can_finish:true,origin_context:{entry:'SALESFORCE_CASE'}});
 assert.doesNotMatch(sf.html(),/id="guidance-finish-form"/);
});
test('저장하지 않은 초안을 마감에 사용하지 않고 안내 저장을 요구한다',async()=>{
 const screen=await paymentConsole({...draftRecord(),can_finish:true});screen.node('draft-edit-text').value='아직 저장 안 함';
 await screen.node('guidance-finish-form').onsubmit({preventDefault(){}});assert.equal(screen.requests.length,0);
 assert.match(screen.node('guidance-finish-form-status').textContent,/저장/);
});
test('수동 Salesforce 목록은 권한자만 명시적으로 조회하고 선택한 한 건을 가져온다',async()=>{
 const sfCase={Id:'500AAAAAAAAAAAAAAA',Subject:'가상 정책 문의',CaseNumber:'TEST-001'};
 const screen=await paymentConsole({can_payment_decide:false},(payload,record,route)=>{
  if(route.endsWith('sf-list'))return{ok:true,json:async()=>({records:[sfCase]})};
  record.case_identity='imported-case';return{ok:true,json:async()=>record};
 },[],{crm_intake:true});
 assert.equal(screen.requests.length,0);assert.match(screen.node('crm-intake-panel').innerHTML,/Salesforce 문의 가져오기/);
 await screen.node('crm-read').onclick();assert.match(screen.node('crm-choice').innerHTML,/TEST-001/);
 screen.node('crm-choice').value=sfCase.Id;await screen.node('crm-import-form').onsubmit({preventDefault(){}});
 assert.equal(screen.requests[0].route,'/api/resolution-sf-list');assert.deepEqual(screen.requests[0].payload,{});
 assert.equal(screen.requests[1].route,'/api/resolution-sf-import');assert.deepEqual(screen.requests[1].payload,{id:sfCase.Id});
 assert.equal(screen.ctx.location.hash,'#case/imported-case');
 const denied=await paymentConsole({},null,[],{crm_intake:false});assert.equal(denied.node('crm-intake-panel').hidden,true);assert.equal(denied.requests.length,0);
});

test('초안 저장 중복 클릭은 한 번만 보내고 유실된 응답은 저장 이력으로 확인한다',async()=>{
 let release;const screen=await paymentConsole(draftRecord(),(payload,record)=>new Promise(resolve=>{
  release=()=>{record.draft_edit={...record.draft_edit,version:1,text:payload.text,history:[{save_id:payload.save_id}]};resolve({ok:true,json:async()=>({saved_version:1})});};
 }));
 screen.node('draft-edit-text').value='중복 없이 저장';const first=screen.node('draft-edit-form').onsubmit({preventDefault(){}});
 await screen.node('draft-edit-form').onsubmit({preventDefault(){}});assert.equal(screen.requests.length,1);release();await first;
 const lost=await paymentConsole(draftRecord(),(payload,record)=>{
  record.draft_edit={...record.draft_edit,version:1,text:payload.text,history:[{save_id:payload.save_id}]};throw Error('lost');
 });
 lost.node('draft-edit-text').value='저장은 성공한 수정본';await lost.node('draft-edit-form').onsubmit({preventDefault(){}});
 assert.equal(lost.requests.length,1);assert.deepEqual(lost.reads,['/api/console','/api/console']);assert.match(lost.html(),/버전 1/);
});
test('결과불명 유지와 응답 유실을 안내 성공으로 바꾸거나 자동 재전송하지 않는다',async()=>{
 const screen=await paymentConsole({status:'RESULT_UNKNOWN',can_payment_decide:false,can_recheck:true},()=>{throw Error('lost');});
 await screen.node('receipt-recheck-form').onsubmit({preventDefault(){}});assert.equal(screen.requests.length,1);
 assert.deepEqual(screen.reads,['/api/console','/api/console']);assert.match(screen.html(),/결과 확인 필요/);
});

test('문제·안내·기록·남은 작업을 나눠 표시하고 담당자만 명시적으로 마감한다',async()=>{
 const completion={basis:'current-completion',problem:'VERIFIED_RECORDED',customer_delivery:'RECORDED',result_record:'VERIFIED',record_system:'LOCAL_INQUIRY',external_work:'NO_PENDING_RECORDED',can_close_resolved:true};
 const screen=await paymentConsole({can_payment_decide:false,can_lifecycle:true,case_state:'OPEN',completion},(payload,record)=>{
  record.case_state='CLOSED_RESOLVED';record.lifecycle_history=[{id:payload.id}];return {ok:true,json:async()=>record};
 });
 assert.match(screen.html(),/문제 확인/);assert.match(screen.html(),/안내 기록/);assert.match(screen.html(),/결과 기록/);assert.match(screen.html(),/남은 작업/);
 screen.node('lifecycle-action').value='CLOSE_RESOLVED';screen.node('lifecycle-reason').value='네 항목을 확인했습니다.';
 await screen.node('lifecycle-form').onsubmit({preventDefault(){}});
 assert.equal(screen.requests[0].route,'/api/resolution-lifecycle');assert.equal(screen.requests[0].payload.basis,'current-completion');assert.equal(screen.requests[0].payload.action,'CLOSE_RESOLVED');
 assert.match(screen.html(),/해결 마감/);
 const denied=await paymentConsole({can_lifecycle:false,completion});assert.doesNotMatch(denied.html(),/id="lifecycle-form"/);
});
test('같은 주문의 문의 조회는 서버가 허용한 최소 목록만 표시한다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,order_id:'F-ONE'},()=>({ok:true,json:async()=>({inquiries:[{case_identity:'related-1',subject:'<script>다른 문의',status:'CLOSED_RESOLVED'}]})}));
 await screen.node('related-read').onclick();assert.equal(screen.requests[0].route,'/api/resolution-related');assert.deepEqual(screen.requests[0].payload,{order_id:'F-ONE'});
 assert.match(screen.node('related-results').innerHTML,/#case\/related-1/);assert.match(screen.node('related-results').innerHTML,/&lt;script&gt;/);assert.doesNotMatch(screen.node('related-results').innerHTML,/<script>/);
});
test('조사 복구 요청은 같은 문의·현재 근거·고유 요청 번호로 보내고 자동 재전송하지 않는다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,can_recover:true,completion:{basis:'saved-investigation'}},()=>{throw Error('lost');});
 await screen.node('recover-investigation').onclick();assert.equal(screen.requests.length,1);assert.equal(screen.requests[0].route,'/api/resolution-recover');
 assert.equal(screen.requests[0].payload.case_identity,'payment-case');assert.equal(screen.requests[0].payload.basis,'saved-investigation');assert.ok(screen.requests[0].payload.id);
 assert.deepEqual(screen.reads,['/api/console','/api/console']);
});

test('같은 문의의 기존 처리 상세는 서버가 확인한 로컬 주소로 연결한다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,engine:{workflow_id:'WF-1',headline:'주문·결제 결과 확인',can_open:true,works:[]}},()=>({ok:true,json:async()=>({url:'http://127.0.0.1:49123'})}));
 assert.match(screen.html(),/기존 처리 상세/);
 await screen.node('engine-open').onclick();assert.equal(screen.requests[0].route,'/api/resolution-engine-open');
 assert.deepEqual(screen.requests[0].payload,{case_identity:'payment-case'});assert.equal(screen.ctx.location.href,'http://127.0.0.1:49123');
 const denied=await paymentConsole({engine:{can_open:false,works:[]}});assert.doesNotMatch(denied.html(),/id="engine-open"/);
});

test('복구 완료는 폼이 있어도 최신 상태로 갱신하고 입력 중인 값은 보존한다',async()=>{
 const screen=await paymentConsole({status:'INVESTIGATING',can_payment_decide:false,can_lifecycle:true,completion:{basis:'old'}});
 screen.node('detail-view').querySelector=selector=>selector==='form'?screen.node('lifecycle-form'):null;
 screen.node('detail-view').querySelectorAll=()=>[{tagName:'SELECT',selectedIndex:0,options:[{selected:true,defaultSelected:false}]}];
 screen.record.status='READY';await screen.ctx.poll();assert.match(screen.html(),/답변 준비/);
 const before=screen.html();screen.node('detail-view').querySelectorAll=()=>[{tagName:'TEXTAREA',value:'작성 중인 사유',defaultValue:''}];
 screen.record.status='HELD';await screen.ctx.poll();assert.equal(screen.html(),before);assert.match(screen.node('live-refresh').textContent,/새 진행/);
});

test('주문 정정은 서버의 본인 주문 후보와 현재 근거로 같은 문의를 재개한다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,can_correct_order:true,completion:{basis:'current-revision'},order_targets:[{id:'F-ONE',item:'<script>상품',size:'M'}],original_description:'처음 접수한 원문',description:'변경한 현재 문의'},(payload,record)=>{record.correction_receipts=[{id:payload.id}];return {ok:true,json:async()=>record};});
 assert.match(screen.html(),/처음 접수한 원문/);assert.match(screen.html(),/변경한 현재 문의/);assert.match(screen.html(),/&lt;script&gt;상품/);
 screen.node('corrected-order').value='F-ONE';screen.node('order-correction-reason').value='현재 본인 주문 원본 대조';
 await screen.node('order-correction-form').onsubmit({preventDefault(){}});
 assert.equal(screen.requests[0].route,'/api/resolution-correct-order');assert.equal(screen.requests[0].payload.basis,'current-revision');assert.equal(screen.requests[0].payload.order_id,'F-ONE');
 const denied=await paymentConsole({can_correct_order:false,order_targets:[]});assert.doesNotMatch(denied.html(),/id="order-correction-form"/);
});
test('정정 응답 유실은 저장된 요청 번호부터 읽고 재전송하지 않는다',async()=>{
 const screen=await paymentConsole({can_correct_order:true,completion:{basis:'saved'},order_targets:[{id:'F-ONE'}]},(payload,record)=>{record.correction_receipts=[{id:payload.id}];throw Error('lost');});
 screen.node('corrected-order').value='F-ONE';screen.node('order-correction-reason').value='정정 근거';await screen.node('order-correction-form').onsubmit({preventDefault(){}});
 assert.equal(screen.requests.length,1);assert.deepEqual(screen.reads,['/api/console','/api/console']);
});

test('문의 변경 보류 중에는 이전 답변을 권하지 않고 이전 엔진 근거를 구분한다',async()=>{
 const screen=await paymentConsole({status:'HELD',source_change:{reason:'ORDER_CHANGED',description:'변경 원문',order_id:'F-ONE'},draft:'변경 전 초안',engine:{headline:'표시 확인됨',decision_provider:'CODE_RULES',works:[],can_open:false},can_public_reply:false});
 assert.doesNotMatch(screen.html(),/고객 문의에 답변을 남길 수 있습니다/);assert.match(screen.html(),/변경 전 주문·결제 처리 근거/);
});

test('Salesforce 1042는 시안 VOC-1042와 출처·번호·상세를 구분한다',async()=>{
 const record={case_identity:'sf:500aj00003v4JmiAAE',case_number:'00001042',salesforce_id:'500aj00003v4JmiAAE',source:'salesforce',
  catalog_only:true,subject:'배송조회 오류 shp-404',description:' 배송 조회하면 shp-404 라고만 떠요.\n언제 받을 수 있나요?  ',
  owner:'미배정',status:'CATALOG_ONLY',salesforce_status:'Closed',salesforce_priority:'Low'};
 const screen=await paymentConsole(record,null,[],{salesforce_catalog:{count:147,state:'CURRENT',last_success_at:'2026-12-07T00:00:00Z'}});
 assert.match(screen.html(),/00001042/);assert.match(screen.html(),/배송조회 오류 shp-404/);assert.match(screen.html(),/Salesforce Closed/);
 assert.match(screen.html(),/내부 업무 · 미연결/);assert.doesNotMatch(screen.html(),/<form|AI가 확인한 내용/);
 const row=screen.ctx.rows[0];assert.equal(row.displayId,'00001042');assert.equal(row.id,'sf:500aj00003v4JmiAAE');
 assert.equal(row.original,record.description);assert.equal(row.catalogSource,'salesforce');assert.equal(screen.requests.length,0);
 const M=require(path.join(ui,'model.js')),seed=require(path.join(ui,'data.js'));
 const mixed=[...seed.map(x=>({...x,catalogSource:'demo'})),row];
 assert.equal(M.filter(mixed,{source:'salesforce',q:'1042'}).length,1);
 assert.equal(M.filter(mixed,{source:'demo',q:'1042'})[0].id,'VOC-1042');
 assert.equal(M.filter(mixed,{source:'salesforce',q:'언제 받을'}).length,1);
});

test('전체 목록 실패·오래된 보관 자료·마지막 성공 시각을 표시한다',async()=>{
 const screen=await paymentConsole({},null,[],{salesforce_catalog:{count:147,state:'STALE',last_success_at:'2026-12-07T00:00:00Z',error:'전체 조회 실패'}});
 assert.match(screen.node('catalog-status').textContent,/오래된 보관 목록/);
 assert.match(screen.node('catalog-status').textContent,/마지막 성공/);assert.match(screen.node('catalog-status').textContent,/전체 조회 실패/);
});

test('다른 팀 원문을 읽어도 답변·배정 폼은 제공하지 않는다',async()=>{
 const screen=await paymentConsole({original_only:true,owner:'배송팀',status:'WAITING_EXTERNAL',subject:'배송 확인',description:'다른 팀 원문',
  can_payment_decide:false,can_public_reply:false},null,[],{default_source:'work',default_team:'결제팀'});
 assert.match(screen.html(),/다른 팀 원문/);assert.match(screen.html(),/내부 업무 · 외부 확인 대기/);
 assert.doesNotMatch(screen.html(),/<form|data-management|id="public-reply-form"/);
 assert.deepEqual(JSON.parse(JSON.stringify(screen.ctx.window.VOC_LIST_DEFAULTS)),{source:'work',team:'결제팀'});
 assert.equal(screen.requests.length,0);
});
test('서버의 개인 배정 표시를 내 배정 정렬 정보로 전달한다',async()=>{
 const screen=await paymentConsole({assigned_to_me:true,can_payment_decide:false},null,[],{default_source:'work',default_team:'결제팀'});
 assert.equal(screen.ctx.rows[0].assignedToMe,true);
 const colleague=await paymentConsole({assigned_to_me:false,my_work:true,can_payment_decide:false});
 assert.equal(colleague.ctx.rows[0].assignedToMe,false,'팀 업무와 개인 배정을 혼동하지 않음');
});

test('Salesforce 전체 목록과 신규 유입 건수를 같은 운영실에서 구분해 표시한다',async()=>{
 const cases=[...Array.from({length:149},(_,i)=>({case_identity:'sf:display-'+i,case_number:String(1000+i).padStart(8,'0'),source:'salesforce',subject:'보존한 문의 '+i,owner:'결제팀',status:'READY',accessible:true})),...Array.from({length:100},(_,i)=>({case_identity:'timesale-'+i,source:'local',subject:'새로 접수한 문의 '+i,owner:'전시운영팀',status:'WAITING_TEAM',accessible:true}))];
 const screen=await paymentConsole({},null,[],{cases,salesforce_catalog:{count:149,state:'CURRENT',last_success_at:'2026-12-08T00:00:00Z'},default_source:'work'});
 screen.ctx.filters=()=>({source:'work',team:'',state:'',priority:'',q:''});
 screen.ctx.window.VocTimesaleWorkspace={receivedCount:()=>100};
 screen.ctx.renderRows();
 assert.equal(screen.ctx.rows.length,249);assert.match(screen.node('data-count').textContent,/Salesforce 전체 149건/);
 assert.match(screen.node('metrics').innerHTML,/전체 문의<\/span><strong>249/);
 assert.match(screen.node('metrics').innerHTML,/신규 접수<\/span><strong>100/);
 assert.doesNotMatch(screen.node('metrics').innerHTML,/시험 문의/);
});

test('업무에 연결된 Salesforce 문의도 원래 번호와 출처를 상세 제목에 유지한다',async()=>{
 const screen=await paymentConsole({case_number:'00001138',source:'salesforce',salesforce_status:'New',can_payment_decide:false,description:'현재 원문',original_description:'처음 접수한 원문'});
 assert.match(screen.html(),/00001138 · Salesforce/);assert.match(screen.html(),/처음 접수한 원문/);assert.match(screen.html(),/현재 원문/);
});

test('느린 새 회차 준비 중에도 기존 158건을 먼저 보여주고 이전 할인 문의는 표시하지 않는다',async()=>{
 let finish,reads=0;const ready=new Promise(resolve=>{finish=resolve;});
 const baseline=Array.from({length:158},(_,i)=>({case_identity:'existing-'+i,source:i<149?'salesforce':'local',subject:'보존한 문의',owner:'결제팀',status:'READY',accessible:true}));
 const old=[...baseline,...Array.from({length:100},(_,i)=>({case_identity:'old-timesale-'+i,source:'local',subject:'이전 회차 문의',display_subject:'이전 할인 문의',owner:'전시운영팀',status:'READY',accessible:true}))];
 const screen=await paymentConsole({},null,[],()=>({cases:++reads===1?old:baseline,salesforce_catalog:{count:149,state:'CURRENT',last_success_at:'2026-12-08T00:00:00Z'},request_token:'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa',timesale_demo:{replay_enabled:true}}),{needsReplay:()=>true,prepare:async()=>{await ready;return true;},sync(){}});
 assert.equal(screen.ctx.rows.length,158,'existing inquiries appear before preparation finishes');assert.ok(screen.ctx.rows.every(r=>!r.id.startsWith('old-timesale')));
 assert.match(screen.node('presentation-preparation-status').textContent,/기존 문의/);assert.equal(screen.node('presentation-preparation-status').hidden,false);
 finish();await new Promise(setImmediate);
 assert.equal(screen.ctx.rows.length,158);assert.ok(screen.ctx.rows.every(r=>!r.id.startsWith('old-timesale')));
 assert.equal(screen.ctx.window.VOC_TOKEN,'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa');assert.equal(reads,2);
});

test('기본 조사 결과는 현재 판단만 요약하고 원본 검증 기록은 닫힌 이력에 보존한다',async()=>{
 const fingerprint='f'.repeat(64),raw='[가상 원본 v001] Q1 · 배경입니다. · 근거 [{"record_id":"SIM-ORIGINAL-01","field":"allowed","value":true}]';
 const history=[{kind:'SYNTHETIC_SOURCE_CONNECTED',at:'2026-12-07T11:16:53Z',text:'가상 자료 연결 · 원본 지문 '+fingerprint},
  {kind:'SYNTHETIC_SOURCE_FINDINGS',at:'2026-12-07T11:17:12Z',text:raw},
  {kind:'HELD',at:'2026-12-07T10:00:00Z',text:'과거 연결은 확인하지 못했습니다.'}];
 const checks=[{id:'Q2',status:'CONFIRMED',role:'REQUEST',finding:'해당 상품은 부대 사서함으로 배송할 수 있습니다. 배송은 3~5일 걸립니다.',origin:'NEWLY_GENERATED_SYNTHETIC_OPERATIONS',evidence:[{record_id:'SIM-ORIGINAL-01',field:'allowed',value:true}]},
  {id:'Q3',status:'CONFIRMED',role:'BACKGROUND',finding:'결제 전 가능 여부만 문의했습니다.'}];
 const before=JSON.stringify({history,checks});
 const screen=await paymentConsole({status:'READY',can_payment_decide:false,headline:'조사 결과를 확인했습니다.',history,completion_check:checks});
 const html=screen.html(),summary=html.match(/<section class="investigation-summary"[\s\S]*?<\/section>/)?.[0];
 assert.ok(summary,'기본 결과 영역이 있어야 한다');assert.match(summary,/부대 사서함으로 배송/);assert.match(summary,/가상 자료/);
 for(const hidden of [fingerprint,'record_id','SIM-ORIGINAL-01','Q1 ·','과거 연결은 확인하지 못했습니다.'])assert.ok(!summary.includes(hidden),hidden+'는 기본 결과가 아니다');
 const evidence=html.match(/<details class="investigation-evidence"[\s\S]*?<\/details>/)?.[0];assert.ok(evidence);assert.match(evidence,/<summary>근거·처리 이력<\/summary>/);assert.doesNotMatch(evidence,/<details[^>]*\bopen\b/);
 assert.ok(evidence.includes(fingerprint)&&evidence.includes('SIM-ORIGINAL-01')&&evidence.includes('과거 연결은 확인하지 못했습니다.'));
 assert.ok(evidence.includes(raw.replaceAll('"','&quot;')));assert.equal(JSON.stringify({history,checks}),before);
});

test('현재 미확인 결과와 변경 전 결과를 확인 완료로 표시하지 않는다',async()=>{
 const checks=[{id:'Q1',status:'UNCONFIRMED',role:'REQUEST',finding:'현재 결제 상태를 추가로 확인해야 합니다.'}];
 const screen=await paymentConsole({headline:'확인이 필요합니다.',completion_check:checks,can_payment_decide:false});
 const summary=screen.html().match(/<section class="investigation-summary"[\s\S]*?<\/section>/)?.[0]||'';
 assert.match(summary,/추가 확인 필요/);assert.doesNotMatch(summary,/확인 완료/);
 const changed=await paymentConsole({source_change:{},completion_check:[{...checks[0],status:'CONFIRMED'}],can_payment_decide:false});
 assert.match(changed.html(),/이전 문의 기준/);
});

test('여러 현재 요청을 누락하지 않고 요약·접힌 기록 모두 HTML을 안전하게 표시한다',async()=>{
 const checks=Array.from({length:5},(_,i)=>({id:'Q'+i,status:i===4?'UNCONFIRMED':'CONFIRMED',role:'REQUEST',finding:i===4?'다섯 번째 요청은 아직 확인하지 못했습니다.':'현재 요청 '+i+' <img src=x onerror=alert(1)>',evidence:[{record_id:'raw-'+i,field:'<source>',value:true}]}));
 const screen=await paymentConsole({can_payment_decide:false,completion_check:checks,history:[{at:'2026-12-08T00:00:00Z',kind:'SYNTHETIC_SOURCE_FINDINGS',text:'원본 <script>alert(1)</script>'}]});
 const html=screen.html(),summary=html.match(/<section class="investigation-summary"[\s\S]*?<\/section>/)[0];
 assert.match(summary,/다섯 번째 요청은 아직/);assert.match(summary,/추가 확인 필요/);assert.ok(summary.includes('&lt;img'));assert.ok(!html.includes('<img src=x')&&!html.includes('<script>alert(1)'));
 const evidence=html.match(/<details class="investigation-evidence"[\s\S]*?<\/details>/)[0];assert.ok(evidence.includes('원본 &lt;script&gt;alert(1)&lt;/script&gt;'));
});

test('상품 답변은 읽기 쉽게 보이고 긴 출처 식별값은 접힌 영역에만 둔다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,headline:'공식 상품 사양을 확인했습니다.',product_answers:[{answer:'상품 무게는 250g입니다.',document:'원본-문서-식별값',version:'v001-raw-version',reference:'SPEC-REFERENCE-01'}]});
 const html=screen.html(),summary=html.match(/<section class="investigation-summary"[\s\S]*?<\/section>/)[0];assert.match(summary,/상품 무게는 250g/);
 for(const value of ['원본-문서-식별값','v001-raw-version','SPEC-REFERENCE-01']){assert.ok(!summary.includes(value));assert.ok(html.match(/<details class="investigation-evidence"[\s\S]*?<\/details>/)[0].includes(value));}
});

test('로그인 완료 대기 화면은 최초 로드와 폴링에서 업무 목록조차 조회하지 않는다',async()=>{
 let routes=0,loginPreparations=0;const workspace={loginOnly:()=>true,route:()=>{routes++;return true;},prepareLogin:async()=>{loginPreparations++;},prepare:()=>{throw Error('문의 유입 준비 금지');}};
 const screen=await paymentConsole({},undefined,[],{},workspace);await screen.ctx.poll();
 assert.deepEqual(screen.reads,[]);assert.deepEqual(screen.requests,[]);assert.equal(routes,2);assert.equal(loginPreparations,2);
});

test('준비 중에는 원문과 조사 결과를 읽되 변경 폼은 제공하지 않고 준비 후 권한을 복원한다',async()=>{
 let finish;const pending=new Promise(resolve=>{finish=resolve;});
 const screen=await paymentConsole({description:'기존 주문 누락 원문',headline:'결제 기록은 저장되어 있습니다.',can_payment_decide:true,can_public_reply:true,
  completion_check:[{role:'REQUEST',status:'CONFIRMED',finding:'주문 접수 기록은 추가 확인이 필요합니다.'}],
  management:{can_assign:true,can_transfer:false,role:'ADMIN',role_label:'전체 관리자',basis:'saved',targets:[]}},null,[],{timesale_demo:{replay_enabled:true}},
  {needsReplay:()=>true,prepare:()=>pending,sync(){}});
 assert.match(screen.html(),/기존 주문 누락 원문/);assert.match(screen.html(),/결제 기록은 저장되어 있습니다/);assert.doesNotMatch(screen.html(),/<form|data-management="ASSIGN"/);
 assert.equal(screen.record.can_payment_decide,true,'saved permission is not mutated');assert.equal(screen.record.management.can_assign,true);assert.equal(screen.requests.length,0);
 finish(true);await new Promise(setImmediate);assert.match(screen.html(),/id="payment-decision-form"/);assert.match(screen.html(),/id="public-reply-form"/);assert.equal(screen.node('presentation-preparation-status').hidden,true);
});

test('새 회차 준비가 실패해도 기존 문의를 지우지 않고 읽기 상태를 유지한다',async()=>{
 let fail;const pending=new Promise((_resolve,reject)=>{fail=reject;});
 const screen=await paymentConsole({description:'실패해도 보존할 기존 원문',can_payment_decide:true},null,[],{timesale_demo:{replay_enabled:true}},
  {needsReplay:()=>true,prepare:()=>pending,sync(){}});
 fail(Error('가상 준비 오류'));await new Promise(setImmediate);assert.equal(screen.ctx.rows.length,1);assert.match(screen.html(),/실패해도 보존할 기존 원문/);assert.doesNotMatch(screen.html(),/id="payment-decision-form"/);assert.match(screen.node('presentation-preparation-status').textContent,/자동으로 다시 시작하지 않습니다/);assert.equal(screen.requests.length,0);
});

test('회차의 문의 번호로 이전 시험을 제외하므로 AI가 별도 분류한 문의도 섞이지 않는다',async()=>{
 let finish;const pending=new Promise(resolve=>{finish=resolve;});const cases=[{case_identity:'kept',subject:'보존한 원문',display_subject:'보존할 과거 표시 제목',accessible:true,owner:'결제팀',status:'READY'},
  {case_identity:'previous-unmatched',subject:'AI가 다른 유형으로 분류한 이전 시험',accessible:true,owner:'주문팀',status:'READY'}];
 const screen=await paymentConsole({},null,[],{cases,timesale_demo:{replay_enabled:true}},
  {needsReplay:()=>true,replayCaseIds:async()=>new Set(['previous-unmatched']),prepare:()=>pending,sync(){}});
 assert.deepEqual(Array.from(screen.ctx.rows,r=>r.id),['kept']);finish(false);await new Promise(setImmediate);
});
