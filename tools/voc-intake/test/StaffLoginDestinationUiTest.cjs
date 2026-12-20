const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const html=fs.readFileSync(path.join(__dirname,'../ui/staff-login.html'),'utf8');
const run='11111111-1111-4111-8111-111111111111';
async function signIn(search,hash,{pathname='/',resume=false,submit=true}={}){
 const button={},form={account:{value:'fictional-account'},password:{value:'synthetic-only'},querySelector:()=>button,reset(){}};let result='',state=null,reloads=0;const calls=[];
 const origin='http://127.0.0.1:12345';
 const ctx={URL,JSON,Error,document:{getElementById:id=>id==='login'?form:{textContent:''}},location:{origin,pathname,search,hash,reload(){reloads++;},replace:value=>{result=String(value);}},history:{replaceState:(value,_title,url)=>{state=value;result=String(url);}},fetch:async(url,options)=>{calls.push({url,method:options?.method||'GET'});return{ok:options?.method==='POST'||resume,json:async()=>({url:origin+pathname})};}};
 vm.createContext(ctx);vm.runInContext(html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1],ctx);await new Promise(setImmediate);if(submit)await form.onsubmit({preventDefault(){}});return{url:result,state,reloads,calls};
}
test('Slack 알림에서 로그인해도 실행 번호와 관제 목적지가 보존된다',async()=>{
 const query='?run_id='+run;const result=await signIn(query,'#timesale');assert.equal(result.url,'http://127.0.0.1:12345/'+query+'#timesale');assert.equal(result.state?.vocLoginRun,run);
});
test('일반 문의 상세 목적지를 보존하고 임의 query는 로그인 결과에 복사하지 않는다',async()=>{
 assert.equal((await signIn('','#case/fictional-inquiry')).url,'http://127.0.0.1:12345/#case/fictional-inquiry');
 assert.equal((await signIn('?run_id=invalid&url=https://example.invalid','#timesale')).url,'http://127.0.0.1:12345/');
});
test('미리 로그인하면 운영실 대신 로그인 완료 대기로 이동한다',async()=>{
 const result=await signIn('','#login-ready');assert.equal(result.url,'http://127.0.0.1:12345/#login-ready');assert.equal(result.state?.vocLoginRun,undefined);
});
test('도메인 하위 경로의 Slack 목적지도 같은 회차와 관제로 보존한다',async()=>{
 const result=await signIn('?run_id='+run,'#timesale',{pathname:'/voc/'});assert.equal(result.url,'http://127.0.0.1:12345/voc/?run_id='+run+'#timesale');assert.equal(result.state?.vocLoginRun,run);
});
test('Slack 외부 진입에 첫 쿠키가 빠져도 동일 브라우저의 기존 로그인을 확인해 자동 진입한다',async()=>{
 const result=await signIn('?run_id='+run,'#timesale',{resume:true,submit:false});assert.equal(result.url,'http://127.0.0.1:12345/?run_id='+run+'#timesale');assert.equal(result.state?.vocLoginRun,run);assert.equal(result.reloads,1);assert.deepEqual(result.calls,[{url:'/staff/status',method:'GET'}]);
 const absent=await signIn('?run_id='+run,'#timesale',{submit:false});assert.equal(absent.url,'');assert.equal(absent.reloads,0);
});
test('임의 query나 일반 로그인에서 기존 로그인 확인을 이용해 문의 유입을 시작하지 않는다',async()=>{
 const result=await signIn('?run_id=invalid','#timesale',{resume:true,submit:false});assert.equal(result.url,'');assert.equal(result.calls.length,0);
});

test('발표자료의 일반 운영실 링크도 같은 브라우저의 로그인 상태를 이어간다',async()=>{
 const result=await signIn('','',{resume:true,submit:false});assert.equal(result.url,'http://127.0.0.1:12345/');assert.equal(result.reloads,1);assert.equal(result.state?.vocLoginRun,undefined);assert.deepEqual(result.calls,[{url:'/staff/status',method:'GET'}]);
});
test('발표자료에서 로그인 준비 링크를 다시 열어도 대기 화면을 유지한다',async()=>{
 for(const pathname of ['/','/voc/']){
  const result=await signIn('','#login-ready',{pathname,resume:true,submit:false});assert.equal(result.url,'http://127.0.0.1:12345'+pathname+'#login-ready');assert.equal(result.reloads,1);
 }
});
test('기존 로그인이 없거나 직접 직원 문의 주소인 경우 자동으로 로그인 권한을 만들지 않는다',async()=>{
 const absent=await signIn('','',{submit:false});assert.equal(absent.url,'');assert.equal(absent.reloads,0);
 const scoped=await signIn('','',{pathname:'/staff/case/fictional-inquiry',resume:true,submit:false});assert.equal(scoped.url,'');assert.equal(scoped.calls.length,0);
});

async function expiredWorkspace(hash){
 const source=fs.readFileSync(path.join(__dirname,'../src/StaffLogin.java'),'utf8');
 const script=source.match(/<script nonce="NONCE">([\s\S]*?)<\/script>/)[1].replace('HUB','http://127.0.0.1:12345/');
 let result='';const root={hidden:false};const events={};let poll;
 const ctx={location:{hash,href:'http://127.0.0.1:12345/'+hash,reload:()=>{result='http://127.0.0.1:12345/'+hash;},replace:url=>{result=url;}},document:{documentElement:root,hidden:false,getElementById:()=>({}),addEventListener:(name,fn)=>{events[name]=fn;}},fetch:async()=>({ok:false}),addEventListener:(name,fn)=>{events[name]=fn;},setInterval:fn=>{poll=fn;}};
 vm.createContext(ctx);vm.runInContext(script,ctx);await poll();return result;
}
test('이미 열린 준비 화면의 로그인이 만료되어도 유입 시작 주소로 이동하지 않는다',async()=>{
 assert.equal(await expiredWorkspace('#login-ready'),'http://127.0.0.1:12345/#login-ready');
 assert.equal(await expiredWorkspace('#list'),'http://127.0.0.1:12345/');
});

test('동일한 준비 주소에서는 문서를 다시 읽어 만료된 화면을 로그인으로 바꾼다',async()=>{
 const source=fs.readFileSync(path.join(__dirname,'../src/StaffLogin.java'),'utf8');
 const script=source.match(/<script nonce="NONCE">([\s\S]*?)<\/script>/)[1].replace('HUB','http://127.0.0.1:12345/');let reloads=0,replaced=0,poll;
 const ctx={location:{hash:'#login-ready',href:'http://127.0.0.1:12345/#login-ready',reload:()=>reloads++,replace:()=>replaced++},document:{documentElement:{hidden:false},hidden:false,getElementById:()=>({}),addEventListener(){}},fetch:async()=>({ok:false}),addEventListener(){},setInterval:fn=>{poll=fn;}};
 vm.createContext(ctx);vm.runInContext(script,ctx);await poll();assert.equal(reloads,1);assert.equal(replaced,0);
});
