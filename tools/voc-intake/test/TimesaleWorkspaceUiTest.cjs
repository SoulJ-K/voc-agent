const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const source=fs.readFileSync(path.join(__dirname,'../../../docs/design/voc-console-baseline/timesale-workspace.js'),'utf8');
const run='11111111-1111-4111-8111-111111111111';
const meta=(overrides={})=>({enabled:true,run_id:run,received_count:0,confirmed_count:0,auto_start_enabled:true,phase:'READY',...overrides});
function page(search='',failure=false){
 const nodes=new Map(),calls=[];
 for(const id of ['timesale-tab','timesale-tab-count','timesale-intake-banner','timesale-status','timesale-view','timesale-frame','list-view','detail-view','all-nav','current-view','sort']){
  const attrs={},classes=new Set();nodes.set(id,{hidden:!['list-view','all-nav'].includes(id),textContent:'',value:id==='sort'?'original':'',srcWrites:0,
   addEventListener(type,handler){this[type]=handler;},setAttribute(key,value){attrs[key]=value;if(key==='src')this.srcWrites++;},getAttribute:key=>attrs[key]??null,removeAttribute:key=>delete attrs[key],classList:{toggle(key,on){if(on)classes.add(key);else classes.delete(key);},contains:key=>classes.has(key)}});
 }
 const context={window:{VOC_TOKEN:'portal-token'},document:{getElementById:id=>nodes.get(id),title:'VOC 운영실'},location:{hash:'#list',search},URLSearchParams,Number,Math,Error,
  fetch:async(url,options)=>{calls.push({url,options});return{ok:!failure,json:async()=>({run_id:run,request_token:'scenario-token'})};}};
 vm.runInNewContext(source,context);return{controller:context.window.VocTimesaleWorkspace,nodes,calls,context};
}
test('기능이 없는 기존 운영실은 문의 유입 요청이나 관제 탭을 만들지 않는다',()=>{
 const p=page();p.controller.sync(undefined);assert.equal(p.calls.length,0);assert.equal(p.nodes.get('timesale-tab').hidden,true);assert.equal(p.nodes.get('list-view').hidden,false);
});
test('운영실 첫 조회가 자동 유입을 한 번 예약하며 관제 화면부터 열지 않는다',async()=>{
 const p=page();p.controller.sync(meta());p.controller.sync(meta());await new Promise(setImmediate);
 assert.equal(p.calls.length,2);assert.equal(p.calls[0].url,'/api/timesale');assert.equal(p.calls[1].url,'/api/timesale/presentation/open');assert.equal(p.calls[1].options.headers['X-VOC-Token'],'scenario-token');
 assert.equal(p.nodes.get('list-view').hidden,false);assert.equal(p.nodes.get('timesale-tab').hidden,true);assert.equal(p.nodes.get('timesale-frame').getAttribute('src'),null);
});
test('문의가 접수되면 기존 목록을 유지한 채 실제 건수의 관제 탭이 나타난다',()=>{
 const p=page();p.controller.sync(meta({phase:'STARTED',received_count:8,confirmed_count:3}));
 assert.equal(p.calls.length,0);assert.equal(p.nodes.get('timesale-tab').hidden,false);assert.equal(p.nodes.get('timesale-tab-count').textContent,'8건');assert.equal(p.nodes.get('sort').value,'newest');assert.equal(p.nodes.get('list-view').hidden,false);
 p.controller.sync(meta({phase:'STARTED',received_count:45,confirmed_count:37,urgent:true}));assert.equal(p.nodes.get('timesale-tab-count').textContent,'긴급 · 37건');assert.match(p.nodes.get('timesale-status').textContent,/AI 확인 37건/);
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
test('직원이 선택한 정렬을 바꾸지 않고 시작 실패를 자동 재시도하지 않는다',async()=>{
 const p=page('',true);p.nodes.get('sort').change();p.controller.sync(meta());await new Promise(setImmediate);p.controller.sync(meta());assert.equal(p.calls.length,1);
 p.controller.sync(meta({phase:'STARTED',received_count:2,confirmed_count:1}));assert.equal(p.nodes.get('sort').value,'original');assert.match(p.nodes.get('timesale-status').textContent,/준비를 확인하지 못했습니다/);
});
