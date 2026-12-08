const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const source=fs.readFileSync(path.join(__dirname,'../../../docs/design/voc-console-baseline/timesale-workspace.js'),'utf8');
const run='11111111-1111-4111-8111-111111111111';
const meta=(overrides={})=>({enabled:true,run_id:run,received_count:0,confirmed_count:0,auto_start_enabled:true,phase:'READY',...overrides});
function page(search='',failure=false){
 const nodes=new Map(),calls=[];
 for(const id of ['login-ready-view','login-preparation-status','open-operations','timesale-tab','timesale-tab-count','timesale-intake-banner','timesale-status','timesale-view','timesale-frame','list-view','detail-view','all-nav','current-view','sort','add-open']){
  const attrs={},classes=new Set();nodes.set(id,{hidden:!['list-view','all-nav'].includes(id),textContent:'',value:id==='sort'?'original':'',srcWrites:0,
   addEventListener(type,handler){this[type]=handler;},setAttribute(key,value){attrs[key]=value;if(key==='src')this.srcWrites++;},getAttribute:key=>attrs[key]??null,removeAttribute:key=>delete attrs[key],classList:{toggle(key,on){if(on)classes.add(key);else classes.delete(key);},contains:key=>classes.has(key)}});
 }
 const context={window:{VOC_TOKEN:'portal-token',tell:message=>calls.push({notice:message})},document:{getElementById:id=>nodes.get(id),title:'VOC 운영실'},location:{hash:'#list',search},URLSearchParams,Number,Math,Error,
  fetch:async(url,options)=>{calls.push({url,options});return{ok:!failure,json:async()=>({run_id:run,request_token:'scenario-token'})};}};
 vm.runInNewContext(source,context);return{controller:context.window.VocTimesaleWorkspace,nodes,calls,context};
}
test('기능이 없는 기존 운영실은 문의 유입 요청이나 관제 탭을 만들지 않는다',()=>{
 const p=page();p.controller.sync(undefined);assert.equal(p.calls.length,0);assert.equal(p.nodes.get('timesale-tab').hidden,true);assert.equal(p.nodes.get('list-view').hidden,false);
});
test('운영실 첫 조회가 자동 유입을 한 번 예약하며 관제 화면부터 열지 않는다',async()=>{
 const p=page();p.controller.sync(meta());p.controller.sync(meta());await new Promise(setImmediate);
 assert.equal(p.calls.length,2);assert.equal(p.calls[0].url,'/api/timesale');assert.equal(p.calls[1].url,'/api/timesale/presentation/open');assert.equal(p.calls[1].options.headers['X-VOC-Token'],'scenario-token');
 assert.equal(p.nodes.get('list-view').hidden,false);assert.equal(p.nodes.get('timesale-tab').hidden,true);assert.equal(p.nodes.get('timesale-intake-banner').hidden,true);assert.equal(p.nodes.get('timesale-status').textContent,'');assert.equal(p.nodes.get('timesale-frame').getAttribute('src'),null);
});
test('44건이 접수돼도 AI가 4건만 확인했다면 이슈 안내와 관제 탭을 예고하지 않는다',()=>{
 const p=page();
 for(const [received,confirmed,urgent] of [[44,4,false],[100,19,false],[100,4,true],[100,20,false]]){
  p.controller.sync(meta({phase:'STARTED',received_count:received,confirmed_count:confirmed,urgent}));
  assert.equal(p.nodes.get('timesale-tab').hidden,true);assert.equal(p.nodes.get('timesale-intake-banner').hidden,true);assert.equal(p.nodes.get('timesale-status').textContent,'');assert.equal(p.nodes.get('timesale-frame').getAttribute('src'),null);
 }
 assert.equal(p.calls.length,0);assert.equal(p.nodes.get('sort').value,'newest');assert.equal(p.nodes.get('list-view').hidden,false);
 p.context.location.hash='#timesale';assert.equal(p.controller.route(),false);assert.equal(p.nodes.get('timesale-view').hidden,true);
});
test('AI의 같은 이슈 20건 확인과 긴급 등록 이후에만 관제를 표시한다',()=>{
 const p=page();p.controller.sync(meta({phase:'STARTED',received_count:44,confirmed_count:20,urgent:true}));
 assert.equal(p.nodes.get('timesale-tab').hidden,false);assert.equal(p.nodes.get('timesale-intake-banner').hidden,false);assert.equal(p.nodes.get('timesale-tab-count').textContent,'긴급 · 20건');
 p.controller.sync(meta({phase:'STARTED',received_count:45,confirmed_count:37,urgent:true}));assert.equal(p.nodes.get('timesale-tab-count').textContent,'긴급 · 37건');assert.match(p.nodes.get('timesale-status').textContent,/같은 문제 37건/);
});
test('일반 직원은 유입 수와 긴급 요약을 보고 관리자 관제 프레임은 열지 않는다',()=>{
 const p=page();p.context.location.hash='#timesale';p.controller.sync(meta({replay_enabled:true,can_manage:false,phase:'STARTED',received_count:60,confirmed_count:20,urgent:true}));
 assert.equal(p.controller.receivedCount(),60);assert.equal(p.nodes.get('timesale-intake-banner').hidden,false);assert.equal(p.nodes.get('timesale-tab').hidden,true);
 assert.match(p.nodes.get('timesale-status').textContent,/운영 관리자/);assert.equal(p.controller.route(),false);assert.equal(p.nodes.get('timesale-frame').getAttribute('src'),null);
});
test('관제는 같은 운영실 안에 열리고 조회 갱신이 작성 중인 프레임을 다시 만들지 않는다',()=>{
 const p=page();p.context.location.hash='#timesale';p.controller.sync(meta({phase:'STARTED',received_count:45,confirmed_count:37,urgent:true}));assert.equal(p.controller.route(),true);
 const frame=p.nodes.get('timesale-frame');assert.equal(frame.getAttribute('src'),'/timesale?embedded=1&run_id='+run);assert.equal(frame.srcWrites,1);assert.equal(p.nodes.get('list-view').hidden,true);
 frame.editing='직원이 검토 중인 답변';p.controller.sync(meta({phase:'STARTED',received_count:100,confirmed_count:100,urgent:true}));assert.equal(frame.srcWrites,1);assert.equal(frame.editing,'직원이 검토 중인 답변');
 p.context.location.hash='#case/existing';assert.equal(p.controller.route(),false);assert.equal(p.nodes.get('timesale-view').hidden,true);
});
test('다른 실행의 Slack 주소는 문의 유입이나 관제 변경을 시작하지 않는다',()=>{
 const p=page('?run_id=22222222-2222-4222-8222-222222222222');p.controller.sync(meta());assert.equal(p.calls.length,0);assert.match(p.nodes.get('timesale-status').textContent,/다른 실행/);
});

test('로그인만 준비하는 화면은 새로고침과 폴링에도 문의 유입이나 관제 조회를 시작하지 않는다',async()=>{
 const p=page();p.context.location.hash='#login-ready';p.context.window.performance={getEntriesByType:()=>[{type:'reload'}]};
 assert.equal(p.controller.loginOnly(),true);assert.equal(p.controller.route(),true);
 for(let i=0;i<3;i++){assert.equal(await p.controller.prepare(meta({replay_enabled:true})),false);p.controller.sync(meta());}
 assert.equal(p.calls.length,0);assert.equal(p.nodes.get('login-ready-view').hidden,false);assert.equal(p.nodes.get('list-view').hidden,true);assert.equal(p.nodes.get('timesale-frame').getAttribute('src'),null);
});

test('로그인 대기의 본문 건너뛰기와 메뉴 해시 변경도 문의 유입을 시작하지 않는다',async()=>{
 const p=page();p.context.location.hash='#login-ready';p.controller.route();let canonical='';p.context.location.pathname='/';p.context.window.history={replaceState:(_a,_b,url)=>{canonical=url;}};
 p.context.location.hash='#main';assert.equal(p.controller.route(),true);assert.equal(p.controller.loginOnly(),true);assert.equal(canonical,'/#login-ready');assert.equal(await p.controller.prepare(meta({replay_enabled:true})),false);assert.equal(p.calls.length,0);
});

test('Slack 로그인 직후의 페이지 로드는 기존 회차를 유지하고 다음 F5부터 기존 새 회차 동작을 따른다',async()=>{
 const p=page('?run_id='+run);p.context.location.hash='#timesale';let historyState={vocLoginRun:run},cleared=false;
 p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};p.context.window.performance={getEntriesByType:()=>[{type:'reload'}]};
 p.context.window.history={get state(){return historyState;},replaceState(value){historyState=value;cleared=true;}};
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>options?.method==='POST'?{workspace:meta({replay_enabled:true}),presentation:{state:'STARTED'}}:{run_id:run,request_token:'scenario-token'}};};
 await p.controller.prepare(meta({replay_enabled:true}));assert.equal(JSON.parse(p.calls[1].options.body).mode,'inspect');assert.equal(cleared,true);assert.equal(historyState?.vocLoginRun,undefined);
 const next=page('?run_id='+run);next.context.window.performance=p.context.window.performance;next.context.window.history={state:historyState,replaceState(){}};next.context.window.crypto=p.context.window.crypto;
 next.context.fetch=async(url,options)=>({ok:true,json:async()=>{if(options?.method==='POST'){assert.equal(JSON.parse(options.body).mode,'replay');return{workspace:meta({replay_enabled:true}),presentation:{state:'STARTED'}};}return{run_id:run,request_token:'scenario-token'};}});
 await next.controller.prepare(meta({replay_enabled:true}));
});
test('직원이 선택한 정렬을 바꾸지 않고 시작 실패를 자동 재시도하지 않는다',async()=>{
 const p=page('',true);p.nodes.get('sort').change();p.controller.sync(meta());await new Promise(setImmediate);p.controller.sync(meta());assert.equal(p.calls.filter(x=>x.url).length,1);
 p.controller.sync(meta({phase:'STARTED',received_count:2,confirmed_count:1}));assert.equal(p.nodes.get('sort').value,'original');assert.equal(p.nodes.get('timesale-intake-banner').hidden,true);assert.match(p.calls.find(x=>x.notice).notice,/신규 문의 수신/);assert.equal(p.controller.metricLabel(),'신규 접수');
});

test('발표용 새 문서 준비는 한 번만 새 회차를 요청하고 10초 예약 상태를 받아 목록을 다시 읽게 한다',async()=>{
 const p=page();const nextRun='22222222-2222-4222-8222-222222222222';const visits=[];
 p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
 p.context.window.performance={getEntriesByType:()=>[{type:'navigate'}]};
 p.context.window.history={replaceState:(_a,_b,url)=>visits.push(url)};
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>options?.method==='POST'?{run_id:nextRun,workspace:meta({run_id:nextRun,replay_enabled:true,phase:'SCHEDULED'}),presentation:{state:'SCHEDULED',delay_seconds:10}}:{run_id:run,request_token:'scenario-token'}};};
 const active=meta({replay_enabled:true,phase:'STARTED',received_count:100,confirmed_count:100,urgent:true});
 const results=await Promise.all([p.controller.prepare(active),p.controller.prepare(active)]);
 assert.deepEqual(results,[true,true]);assert.equal(p.calls.length,2);assert.equal(p.calls[0].url,'/api/timesale/presentation/state');
 const sent=JSON.parse(p.calls[1].options.body);assert.equal(sent.expected_run,run);assert.equal(sent.mode,'replay');assert.equal(sent.document_id,'33333333-3333-4333-8333-333333333333');
 assert.deepEqual(visits,['/#list']);await p.controller.prepare(meta({run_id:nextRun,replay_enabled:true}));assert.equal(p.calls.length,2,'polling and same-document navigation never start another round');
});
test('일반 직원의 새 문서도 제한된 발표 준비 경로만 사용해 10초 유입을 예약한다',async()=>{
 const p=page();p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>options?.method==='POST'?{workspace:meta({replay_enabled:true,can_manage:false}),presentation:{state:'SCHEDULED',delay_seconds:10}}:{run_id:run,request_token:'presentation-only-token'}};};
 assert.equal(await p.controller.prepare(meta({replay_enabled:true,can_manage:false})),true);assert.deepEqual(p.calls.map(x=>x.url),['/api/timesale/presentation/state','/api/timesale/presentation/open']);assert.equal(p.calls[1].options.headers['X-VOC-Token'],'presentation-only-token');
});
test('Slack 링크 진입은 현재 회차를 살피고 F5만 새 회차를 요청한다',async()=>{
 for(const [type,mode] of [['navigate','inspect'],['reload','replay']]){
  const p=page('?run_id='+run);p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};p.context.window.performance={getEntriesByType:()=>[{type}]};p.context.window.history={replaceState(){}};
  p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>options?.method==='POST'?{run_id:run,workspace:meta({replay_enabled:true}),presentation:{state:'STARTED'}}:{run_id:run,request_token:'scenario-token'}};};
  await p.controller.prepare(meta({replay_enabled:true}));assert.equal(JSON.parse(p.calls[1].options.body).mode,mode);
 }
});

test('기존 문의 미리보기는 새 회차를 만드는 진입에만 적용하고 Slack 열람에는 적용하지 않는다',()=>{
 const ordinary=page();assert.equal(ordinary.controller.needsReplay(meta({replay_enabled:true})),true);
 const slack=page('?run_id='+run);slack.context.window.performance={getEntriesByType:()=>[{type:'navigate'}]};assert.equal(slack.controller.needsReplay(meta({replay_enabled:true})),false);
 slack.context.window.performance={getEntriesByType:()=>[{type:'reload'}]};assert.equal(slack.controller.needsReplay(meta({replay_enabled:true})),true);
 slack.context.window.history={state:{vocLoginRun:run}};assert.equal(slack.controller.needsReplay(meta({replay_enabled:true})),false);
 const stale=page('?run_id=22222222-2222-4222-8222-222222222222');assert.equal(stale.controller.needsReplay(meta({replay_enabled:true})),false);
 ordinary.context.location.hash='#login-ready';assert.equal(ordinary.controller.needsReplay(meta({replay_enabled:true})),false);
});

test('관리자는 현재 회차의 정확한 문의 번호를 읽고 일반 직원의 조회 권한은 넓히지 않는다',async()=>{
 const p=page();p.context.fetch=async(url)=>{p.calls.push(url);return{ok:true,json:async()=>({run_id:run,inquiries:[{case_identity:'old-case',salesforce_case_id:'500000000000001AAA'}]})};};
 const ids=await p.controller.replayCaseIds(meta({replay_enabled:true,can_manage:true}));assert.ok(ids.has('old-case')&&ids.has('sf:500000000000001AAA'));assert.deepEqual(p.calls,['/api/timesale']);
 p.calls.length=0;assert.equal(await p.controller.replayCaseIds(meta({replay_enabled:true,can_manage:false})),null);assert.equal(p.calls.length,0);
 p.context.fetch=async()=>({ok:true,json:async()=>({run_id:'different-run',inquiries:[]})});await assert.rejects(p.controller.replayCaseIds(meta({replay_enabled:true})),/같은 회차/);
});

test('새 회차를 준비하는 동안 선택한 기존 문의 상세를 목록으로 돌려보내지 않는다',async()=>{
 const p=page(),visits=[];p.context.location.pathname='/';p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};p.context.window.history={replaceState:(_a,_b,url)=>visits.push(url)};
 p.context.fetch=async(_url,options)=>({ok:true,json:async()=>{
  if(options?.method==='POST'){p.context.location.hash='#case/kept';return{replayed:true,workspace:meta({source_mode:'SALESFORCE',replay_enabled:true}),presentation:{state:'SCHEDULED'}};}
  return{run_id:run,request_token:'prepare-token'};
 }});
 await p.controller.prepare(meta({replay_enabled:true}));assert.deepEqual(visits,['/#case/kept']);
});

test('사전 로그인은 준비만 한 번 수행하고 완료 전에는 시작 버튼을 잠근다',async()=>{
 const p=page(),next='22222222-2222-4222-8222-222222222222';p.context.location.hash='#login-ready';p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
 let finish;const pending=new Promise(resolve=>{finish=resolve;});
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>{if(options?.method==='POST'){await pending;return{workspace:meta({run_id:next,staged_preparation_enabled:true,preparation_ready:true,preparation_run_id:next}),presentation:{state:'READY'}};}return{run_id:run,request_token:'preparation-only',workspace:meta({staged_preparation_enabled:true})};}};};
 const one=p.controller.prepareLogin(),two=p.controller.prepareLogin();await new Promise(setImmediate);assert.equal(p.nodes.get('open-operations').disabled,true);assert.equal(p.calls.length,2);assert.equal(JSON.parse(p.calls[1].options.body).mode,'prepare');
 finish();await Promise.all([one,two]);assert.equal(p.nodes.get('open-operations').disabled,false);assert.match(p.nodes.get('login-preparation-status').textContent,/준비 완료/);assert.match(p.nodes.get('login-preparation-status').textContent,/10초/);await p.controller.prepareLogin();assert.equal(p.calls.length,2);
 let state=null,reloaded=0;p.context.location.pathname='/';p.context.window.history={replaceState:value=>{state=value;}};p.context.location.reload=()=>{reloaded++;};p.nodes.get('open-operations').click();assert.equal(state?.vocPreparedStart,next);assert.equal(reloaded,1);
});

test('준비에 실패하면 시작 버튼을 잠근 채 유지하고 자동으로 다시 요청하지 않는다',async()=>{
 const p=page();p.context.location.hash='#login-ready';p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:!options?.method,json:async()=>({run_id:run,request_token:'prepare-only',workspace:meta({staged_preparation_enabled:true})})};};
 await assert.rejects(p.controller.prepareLogin(),/준비/);await assert.rejects(p.controller.prepareLogin(),/준비/);assert.equal(p.calls.length,2);assert.equal(p.nodes.get('open-operations').disabled,true);
});

test('사전 준비된 새 탭과 시작 버튼은 start, F5는 기존 replay, Slack은 inspect를 사용한다',async()=>{
 for(const [type,state,search,expected] of [['navigate',null,'','start'],['reload',{vocPreparedStart:run},'','start'],['reload',null,'','replay'],['navigate',null,'?run_id='+run,'inspect']]){
  const p=page(search);p.context.window.performance={getEntriesByType:()=>[{type}]};p.context.window.history={state,replaceState(value){this.state=value;}};p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
  p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>options?.method==='POST'?{workspace:meta({replay_enabled:true,staged_preparation_enabled:true,preparation_ready:true,preparation_run_id:run}),presentation:{state:'SCHEDULED'}}:{run_id:run,request_token:'prepare-token'}};};
  const prepared=meta({replay_enabled:true,staged_preparation_enabled:true,preparation_ready:true,preparation_run_id:run});assert.equal(p.controller.needsReplay(prepared),expected==='replay');await p.controller.prepare(prepared);assert.equal(JSON.parse(p.calls[1].options.body).mode,expected);if(expected==='start')assert.equal(p.context.window.history.state?.vocPreparedStart,undefined);
 }
});
test('재연 준비 응답 유실은 자동 재전송하지 않고 같은 문서의 폴링도 유입을 예약하지 않는다',async()=>{
 const p=page();p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};
 p.context.fetch=async(url,options)=>{p.calls.push({url,options});if(options?.method==='POST')throw Error('lost replay response');return{ok:true,json:async()=>({run_id:run,request_token:'scenario-token'})};};
 const active=meta({replay_enabled:true});await assert.rejects(p.controller.prepare(active),/lost replay response/);await assert.rejects(p.controller.prepare(active),/lost replay response/);
 p.controller.sync(active);await new Promise(setImmediate);assert.equal(p.calls.length,2);
});
test('Salesforce 새로고침은 같은 회차를 복구하며 현재 이슈 화면을 처음 목록으로 돌리지 않는다',async()=>{
 const p=page();p.context.location.hash='#timesale';const visits=[];p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};p.context.window.performance={getEntriesByType:()=>[{type:'reload'}]};p.context.window.history={replaceState:(_a,_b,url)=>visits.push(url)};
 p.context.fetch=async(_url,options)=>({ok:true,json:async()=>options?.method==='POST'?{workspace:meta({source_mode:'SALESFORCE',replay_enabled:true}),presentation:{state:'STARTED'}}:{run_id:run,request_token:'prepare-token'}});
 assert.equal(await p.controller.prepare(meta({source_mode:'SALESFORCE',replay_enabled:true})),true);assert.deepEqual(visits,[]);
});

test('새 Salesforce 회차를 만든 새로고침은 이전 알림 주소를 지우고 전체 문의부터 보여준다',async()=>{
 const p=page('?run_id='+run),visits=[];p.context.location.hash='#timesale';p.context.window.crypto={randomUUID:()=> '33333333-3333-4333-8333-333333333333'};p.context.window.performance={getEntriesByType:()=>[{type:'reload'}]};p.context.window.history={replaceState:(_a,_b,url)=>visits.push(url)};
 p.context.fetch=async(_url,options)=>({ok:true,json:async()=>options?.method==='POST'?{replayed:true,workspace:meta({source_mode:'SALESFORCE',replay_enabled:true}),presentation:{state:'SCHEDULED'}}:{run_id:run,request_token:'prepare-token'}});
 assert.equal(await p.controller.prepare(meta({source_mode:'SALESFORCE',replay_enabled:true})),true);assert.deepEqual(visits,['/#list']);
});

test('도메인 시연 대기에서는 준비 쓰기를 보내지 않고 기존 문의만 열 수 있다',async()=>{
 const p=page();p.context.location.hash='#login-ready';p.context.fetch=async(url,options)=>{p.calls.push({url,options});return{ok:true,json:async()=>({run_id:run,workspace:meta({presentation_held:true,can_prepare:false,staged_preparation_enabled:true})})};};
 assert.equal(await p.controller.prepareLogin(),false);assert.equal(p.calls.length,1);assert.equal(p.nodes.get('open-operations').disabled,false);assert.match(p.nodes.get('login-preparation-status').textContent,/대기/);assert.equal(p.nodes.get('open-operations').textContent,'기존 문의 열기');
});
