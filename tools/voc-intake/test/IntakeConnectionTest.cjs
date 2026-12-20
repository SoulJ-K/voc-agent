const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const html=fs.readFileSync(path.join(__dirname,'../ui/team-workspace.html'),'utf8');

function customerCasePolling(initial) {
 const start=html.indexOf('async function load(reuseList=false){'),end=html.indexOf('/*@@CUSTOMER_SCRIPT@@*/',start);
 const nodes=new Map(),timers=[],calls=[];let snapshot=structuredClone(initial),activeForm=null;
 const node=id=>{if(!nodes.has(id))nodes.set(id,{textContent:'',innerHTML:'',replaceChildren(){this.innerHTML='';},addEventListener(){},focus(){}});return nodes.get(id);};
 const context={console,Error,Object,JSON,Date,String,Number,Set,Map,URLSearchParams,crypto:{randomUUID:()=> 'synthetic-request'},
  location:{hash:'#case/customer-case'},serial:0,pollTimer:null,renderedRoute:undefined,data:undefined,loadError:undefined,
  $:node,document:{get activeElement(){return activeForm?{closest:()=>activeForm}:null;},querySelectorAll:()=>[]},
  clearTimeout(){},setTimeout(callback,delay){timers.push({callback,delay});return timers.length;},
  fetch:async(route,options)=>{calls.push({route,options});return{ok:true,json:async()=>structuredClone(snapshot)};},
  esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;'),
  updateLists(){},locationFor:r=>'#case/'+r.case_identity,entryDetail(){return '';},list(){return '';}};
 vm.createContext(context);vm.runInContext(fs.readFileSync(path.join(__dirname,'../ui/customer-storefront.js'),'utf8'),context);
 context.resolutionDetail=r=>context.shopDetail(r);context.detail=r=>context.shopDetail(r);
 vm.runInContext(html.slice(start,end),context);
 return{context,node,timers,calls,update:value=>{snapshot=structuredClone(value);},focus:form=>{activeForm=form;}};
}
const customerReadyView=()=>({customer_mode:true,author:'가상 고객',team:'고객',cases:[{case_identity:'customer-case',status:'READY',resolution:true,subject:'행사 문의',description:'광고 금액과 결제 금액이 달라요.',public_replies:[]} ]});
test('해결된 고객 문의도 읽기 조회를 반복해 새 공개 답변을 자동 표시한다',async()=>{
 const initial=customerReadyView(),page=customerCasePolling(initial);await page.context.load();
 assert.equal(page.timers.length,1);assert.equal(page.timers[0].delay,1800);
 const updated=structuredClone(initial);updated.cases[0].public_replies=[{author:'가상 담당자',team:'전시운영팀',body:'직원이 수정해 등록한 답변입니다.',at:'2026-12-08T00:00:00Z'}];page.update(updated);
 await page.timers[0].callback();
 assert.match(page.node('content').innerHTML,/직원이 수정해 등록한 답변입니다/);
 assert.equal(page.calls.length,2);assert.ok(page.calls.every(call=>call.route==='/api/view'&&!call.options.method));
});
test('고객이 추가 정보를 작성하는 동안 폴링이 폼을 지우지 않는다',async()=>{
 const initial=customerReadyView(),page=customerCasePolling(initial);initial.cases[0].question='추가 확인 내용을 알려 주세요.';page.update(initial);await page.context.load();
 const original=page.node('content').innerHTML,form={value:'작성 중인 추가 정보'};page.focus(form);
 const updated=structuredClone(initial);updated.cases[0].public_replies=[{author:'가상 담당자',team:'전시운영팀',body:'입력 중 도착한 공개 답변',at:'2026-12-08T00:00:00Z'}];page.update(updated);
 assert.equal(page.timers.length,1);await page.timers[0].callback();assert.equal(page.node('content').innerHTML,original);assert.equal(form.value,'작성 중인 추가 정보');
 page.focus(null);await page.timers[1].callback();assert.match(page.node('content').innerHTML,/입력 중 도착한 공개 답변/);
 assert.ok(page.calls.every(call=>call.route==='/api/view'&&!call.options.method));
});
test('고객 문의가 현재 조회에서 사라지면 과거 공개 답변을 화면에 남기지 않는다',async()=>{
 const initial=customerReadyView();initial.cases[0].public_replies=[{author:'가상 담당자',team:'전시운영팀',body:'과거에 보인 답변',at:'2026-12-08T00:00:00Z'}];
 const page=customerCasePolling(initial);await page.context.load();assert.match(page.node('content').innerHTML,/과거에 보인 답변/);
 page.update({...initial,cases:[]});assert.equal(page.timers.length,1);await page.timers[0].callback();
 assert.doesNotMatch(page.node('content').innerHTML,/과거에 보인 답변/);assert.match(page.node('content').innerHTML,/문의 접근 제한/);
});

function intakeClient(fetch) {
 const start=html.indexOf('let requestToken=');
 const end=html.indexOf('\nfunction group(',start);
 assert.ok(start>=0&&end>start,'고객 접수 요청 코드를 찾을 수 없습니다.');
 const context=vm.createContext({fetch});
 vm.runInContext(html.slice(start,end).replaceAll('@@TOKEN@@','old-screen'),context);
 return context;
}

test('열려 있던 고객 화면도 현재 서버 확인값으로 한 번만 접수한다',async()=>{
 const calls=[],body={submission_id:'same-request',body:'보존한 원문'};
 const client=intakeClient(async(url,options)=>{
  calls.push({url,options});
  return {ok:true,json:async()=>calls.length===1?{request_token:'new-server'}:{case_identity:'saved'}};
 });
 const result=await client.post('/support/api/resolution-submit',body);
 assert.equal(result.case_identity,'saved');
 assert.equal(calls.length,2);
 assert.equal(calls[0].url,'/api/view');
 assert.equal(calls[0].options.method??'GET','GET');
 assert.equal(calls[0].options.cache,'no-store');
 assert.equal(calls[1].url,'/support/api/resolution-submit');
 assert.equal(calls[1].options.method,'POST');
 assert.equal(calls[1].options.headers['X-VOC-Token'],'new-server');
 assert.deepEqual(JSON.parse(calls[1].options.body),body);
});

test('서버 재시작으로 사라진 접수 확인 단계는 재확인을 요구하고 POST하지 않는다',async()=>{
 const calls=[];
 const client=intakeClient(async(url,options)=>{
  calls.push([url,options.method??'GET']);
  return {ok:true,json:async()=>({request_token:'new-server'})};
 });
 await assert.rejects(
  ()=>client.post('/support/api/resolution-intake-confirm',{submission_id:'same-request',revision:'2'}),
  {code:'INTAKE_REVIEW_EXPIRED'}
 );
 assert.deepEqual(calls,[['/api/view','GET']]);
});

test('연결 확인 실패는 접수를 보내거나 자동 재전송하지 않는다',async()=>{
 const calls=[];
 const client=intakeClient(async(url,options)=>{
  calls.push([url,options.method??'GET']);
  return {ok:false};
 });
 await assert.rejects(()=>client.post('/support/api/resolution-submit',{body:'남긴 원문'}),/연결을 확인하지 못했습니다/);
 assert.deepEqual(calls,[['/api/view','GET']]);
});
