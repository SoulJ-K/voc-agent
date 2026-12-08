const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path');
const ui=path.resolve(__dirname,'../../../docs/design/voc-console-baseline');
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
  renderDetail(){},loadRows(){ctx.rows=[];},rows:[],lastList:'#list',options:()=>'',renderRows(){},tell(message){ctx.lastMessage=message;},read:(key,fallback)=>storage.has(key)?storage.get(key):fallback,write:(key,value)=>{storage.set(key,value);return true;},
  location:{hash:'#case/payment-case'},setInterval(fn){ctx.poll=fn;},URL,URLSearchParams,updateFilters(){},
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
 node('public-reply-form').querySelector=()=>node('public-submit');node('public-reply').focus=()=>{};
 if(workspace)ctx.window.VocTimesaleWorkspace=workspace;
 ctx.route=()=>ctx.renderDetail(record.case_identity);
 vm.createContext(ctx);vm.runInContext(fs.readFileSync(path.join(ui,'connected.js'),'utf8'),ctx);
 await new Promise(resolve=>setImmediate(resolve));
 return{ctx,record,node,form,select,button,status,requests,reads,productForms,managementForms,html:()=>node('detail-view').innerHTML};
}


const sf=()=>({source:'salesforce',salesforce_case_id:'500000000000001AAA',can_payment_decide:false,can_public_reply:true,draft:'[내부검증] INTERNAL-RAW <근거>',customer_reply_draft:'고객님, 주문 기록을 확인했습니다.',public_replies:[],public_reply_delivery:{state:'NOT_REGISTERED',salesforce_verified:false}});
const receipt=(body,id='request-1')=>({registered:true,published:true,result_recorded:true,case_id:'500000000000001AAA',body,request_id:id,comment_id:'00a000000000001AAA',result_comment_id:'00a000000000002AAA'});
test('고객용 초안만 불러오고 내부 검증 원문은 접어서 보존한다',async()=>{
 const screen=await paymentConsole(sf());const html=screen.html();
 assert.match(html,/<label for="public-reply">고객용 안내 초안/);
 assert.match(html,/<details><summary>내부 검증 초안 원문<\/summary>/);
 assert.match(html,/INTERNAL-RAW &lt;근거&gt;/);assert.doesNotMatch(html,/<details open/);
 screen.node('use-reply-draft').onclick();assert.equal(screen.node('public-reply').value,sf().customer_reply_draft);
 assert.equal(screen.record.draft,sf().draft);assert.equal(screen.requests.length,0);
});
test('고객용 초안이 없으면 내부 초안을 복사하지 않고 직접 입력한다',async()=>{
 const screen=await paymentConsole({...sf(),customer_reply_draft:'',draft_edit:null});
 assert.doesNotMatch(screen.html(),/id="use-reply-draft"/);assert.match(screen.html(),/고객용 초안이 없습니다/);
 assert.match(screen.html(),/<textarea id="public-reply"[^>]*><\/textarea>/);
 const saved=await paymentConsole({...sf(),customer_reply_draft:'',draft_edit:{editable:false,text:'직원이 검토해 저장한 안내'}});
 saved.node('use-reply-draft').onclick();assert.equal(saved.node('public-reply').value,'직원이 검토해 저장한 안내');
});
test('권한이 없으면 서버 제한 사유를 표시하고 등록 가능한 것처럼 안내하지 않는다',async()=>{
 const screen=await paymentConsole({...sf(),can_public_reply:false,staff_task:null,public_reply_block_reason:'현재 담당자가 아닙니다. <배정 필요>'});
 assert.match(screen.html(),/현재 담당자가 아닙니다. &lt;배정 필요&gt;/);
 assert.doesNotMatch(screen.html(),/id="public-reply-form"|id="use-reply-draft"|답변을 남길 수 있습니다/);
});
test('같은 고객 문의 링크는 등록 전후에 표시하며 위험한 URL은 거부한다',async()=>{
 const screen=await paymentConsole({...sf(),customer_case_url:'http://127.0.0.1:65000/customer?case=one&token=synthetic'});
 assert.match(screen.html(),/>같은 고객 문의 보기<\/a>/);assert.match(screen.html(),/rel="noopener noreferrer"/);
 for(const url of ['javascript:alert(1)','https://user:secret@example.invalid/customer','data:text/html,<script>']){
  const denied=await paymentConsole({...sf(),customer_case_url:url});assert.doesNotMatch(denied.html(),/>같은 고객 문의 보기<\/a>/);
 }
});
test('확인된 영수증과 같은 답변이 있을 때만 Salesforce 등록 확인을 표시한다',async()=>{
 const body='확인된 고객 안내',proof=receipt(body);
 const confirmed={...sf(),public_replies:[{id:'request-1',body,at:'2026-12-09T00:00:00Z'}],public_reply_delivery:{state:'CONFIRMED',salesforce_verified:true},salesforce_receipt:proof};
 assert.match((await paymentConsole(confirmed)).html(),/Salesforce 원래 문의에 답변 등록을 확인했습니다/);
 for(const change of [{public_reply_delivery:{state:'NOT_REGISTERED',salesforce_verified:false}},{salesforce_receipt:{...proof,case_id:'other'}},{salesforce_receipt:{...proof,result_recorded:false}},{public_replies:[{id:'other',body}]}])
  assert.doesNotMatch((await paymentConsole({...confirmed,...change})).html(),/Salesforce 원래 문의에 답변 등록을 확인했습니다/);
});
test('확인된 Salesforce 등록만 입력을 비우고 같은 고객 문의 링크를 유지한다',async()=>{
 const screen=await paymentConsole({...sf(),customer_case_url:'https://example.invalid/customer?case=one'},(payload,record,route)=>{
  assert.equal(route,'/api/resolution-public-reply');record.public_replies=[{id:payload.id,body:payload.body}];record.salesforce_receipt=receipt(payload.body,payload.id);record.public_reply_delivery={state:'CONFIRMED',salesforce_verified:true};return{ok:true,json:async()=>record};
 });screen.node('public-reply').value='검토하고 수정한 고객 안내';
 await screen.node('public-reply-form').onsubmit({preventDefault(){},target:screen.node('public-reply-form')});
 assert.equal(screen.requests.length,1);assert.equal(screen.requests[0].payload.body,'검토하고 수정한 고객 안내');assert.equal(screen.node('public-submit').disabled,false);assert.equal(screen.node('public-reply').readOnly,false);
 assert.match(screen.ctx.lastMessage,/Salesforce 원래 문의에 답변 등록을 확인했습니다/);assert.match(screen.html(),/>같은 고객 문의 보기<\/a>/);
});
test('결과 불명은 입력과 같은 요청 번호를 보존하며 자동 재전송하지 않는다',async()=>{
 const screen=await paymentConsole(sf(),()=>({ok:true,json:async()=>({})}));const form=screen.node('public-reply-form');
 screen.node('public-reply').value='보존할 고객 안내';await form.onsubmit({preventDefault(){},target:form});
 assert.equal(screen.requests.length,1);assert.doesNotMatch(screen.ctx.lastMessage||'',/답변을 등록했습니다|등록을 확인했습니다/);
 assert.match(screen.html(),/보존할 고객 안내/);assert.match(screen.ctx.lastMessage,/등록 여부를 확인/);
 screen.node('public-reply').value='다른 내용';await screen.node('public-reply-form').onsubmit({preventDefault(){},target:screen.node('public-reply-form')});
 assert.equal(screen.requests.length,1);assert.match(screen.node('reply-progress').textContent,/이전 전송 결과/);
});
test('공개 답변 중복 클릭은 단일 요청만 보내며 오류에도 입력을 보존한다',async()=>{
 let complete;const wait=new Promise(resolve=>{complete=resolve;});const screen=await paymentConsole(sf(),async()=>{await wait;throw Error('합성 응답 유실');});
 const form=screen.node('public-reply-form');screen.node('public-reply').value='검토한 내용';const event={preventDefault(){},target:form};
 const first=form.onsubmit(event);screen.ctx.renderDetail('payment-case');const second=screen.node('public-reply-form').onsubmit(event);const count=screen.requests.length;complete();await Promise.all([first,second]);assert.equal(count,1);
 assert.equal(screen.node('public-submit').disabled,false);assert.equal(screen.node('public-reply').readOnly,false);assert.equal(screen.node('public-reply').value,'검토한 내용');assert.match(screen.node('reply-progress').textContent,/입력은 보존/);
});

test('운영 관리자의 명시적 배정 문의도 서버 답변 권한과 고객용 초안을 사용한다',async()=>{
 const screen=await paymentConsole({...sf(),assigned_staff:'운영 관리자',assigned_to_me:true,customer_reply_draft:'<고객 안내>',draft_edit:{editable:false,text:'이전 수정본'}},undefined,[],{viewer_role:'ADMIN'});
 assert.match(screen.html(),/고객용 안내 초안/);assert.match(screen.html(),/&lt;고객 안내&gt;/);assert.doesNotMatch(screen.html(),/<textarea[^>]*>이전 수정본/);
 screen.node('use-reply-draft').onclick();assert.equal(screen.node('public-reply').value,'<고객 안내>');assert.equal(screen.requests.length,0);
});
test('로컬 답변 저장은 Salesforce 등록 완료로 표현하지 않는다',async()=>{
 const screen=await paymentConsole({can_payment_decide:false,can_public_reply:true,customer_reply_draft:'로컬 고객 안내'},()=>({ok:true,json:async()=>({})}));
 const form=screen.node('public-reply-form');screen.node('public-reply').value='검토한 로컬 답변';await form.onsubmit({preventDefault(){},target:form});
 assert.match(screen.ctx.lastMessage,/답변을 저장했습니다/);assert.doesNotMatch(screen.ctx.lastMessage,/Salesforce/);assert.equal(screen.requests.length,1);
});

test('이전 답변 영수증을 새 등록 요청의 확인으로 사용하지 않는다',async()=>{
 const oldBody='이전 안내';const screen=await paymentConsole({...sf(),public_replies:[{id:'old-request',body:oldBody}],salesforce_receipt:receipt(oldBody,'old-request'),public_reply_delivery:{state:'CONFIRMED',salesforce_verified:true}},()=>({ok:true,json:async()=>({})}));
 const form=screen.node('public-reply-form');screen.node('public-reply').value='새 검토 안내';await form.onsubmit({preventDefault(){},target:form});
 assert.equal(screen.requests.length,1);assert.match(screen.ctx.lastMessage,/등록 여부를 확인/);assert.doesNotMatch(screen.html(),/Salesforce 원래 문의에 답변 등록을 확인했습니다/);assert.match(screen.html(),/새 검토 안내/);
});

test('저장한 직원 수정본이 최초 고객용 AI 초안보다 우선한다',async()=>{const view=await paymentConsole({can_public_reply:true,status:'READY',customer_reply_draft:'최초 AI 고객 초안',draft_edit:{text:'직원이 저장한 최종 수정본',version:2,stale:false}});view.node('use-reply-draft').onclick();assert.equal(view.node('public-reply').value,'직원이 저장한 최종 수정본');});
