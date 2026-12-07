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

async function paymentConsole(overrides={},respond,productReferences=[],consoleData={}){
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
 for(const id of ['draft-edit-form','guidance-finish-form','receipt-recheck-form','crm-import-form']){
  const f=node(id);f.elements={text:node('draft-edit-text'),pickup_at:node('finish-pickup-at'),source:node('crm-choice')};
  f.querySelector=selector=>selector==='button'?node(id+'-button'):node(id+'-status');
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
  if(['payment-decision-form','public-reply-form','internal-report-form','request-order-reference','use-reply-draft','draft-edit-form','guidance-finish-form','receipt-recheck-form'].includes(id) &&
     !node('detail-view').innerHTML.includes('id="'+id+'"'))return null;
  return node(id);
 }
 const storage=new Map();let sequence=0;
 const ctx={window:{VOC_TOKEN:'test-csrf',VOC_STAFF_SESSION:true},document:{querySelector:node},$:lookup,crypto:{randomUUID:()=>`request-${++sequence}`},
  esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;'),
  renderDetail(){},loadRows(){ctx.rows=[];},rows:[],lastList:'#list',options:()=>'',renderRows(){},tell(){},read:(key,fallback)=>storage.has(key)?storage.get(key):fallback,write:(key,value)=>{storage.set(key,value);return true;},
  location:{hash:'#case/payment-case'},setInterval(){},
  fetch:async(route,options)=>{
   if(options.method==='POST'){
    const payload=JSON.parse(options.body);requests.push({route,payload,headers:options.headers});
    if(respond)return respond(payload,record,route);
    Object.assign(record,{status:'HELD',can_payment_decide:false,
      staff_task:{...record.staff_task,decision:payload.decision,decided_at:'2026-12-04T04:00:00Z'}});
    return {ok:true,json:async()=>record};
   }
   reads.push(route);return {ok:true,json:async()=>({cases:[record],team:'결제팀',author:'가상 검토자',...consoleData})};
  }};
 ctx.route=()=>ctx.renderDetail(record.case_identity);
 vm.createContext(ctx);vm.runInContext(fs.readFileSync(path.join(ui,'connected.js'),'utf8'),ctx);
 await new Promise(resolve=>setImmediate(resolve));
 return{ctx,record,node,form,select,button,status,requests,reads,productForms,managementForms,html:()=>node('detail-view').innerHTML};
}

const managementFixture=()=>({role:'TEAM_LEAD',role_label:'팀장',basis:'current-management-basis',can_assign:true,can_transfer:false,
 assign_targets:[{account:'staff-product',team:'상품팀',display_name:'<가상 담당>',role_label:'담당자'}],transfer_targets:[],history:[]});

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
 assert.doesNotMatch(screen.html(),/<p class="quote">원래 초안/,'저장된 초안 구역도 새 버전을 표시');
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
