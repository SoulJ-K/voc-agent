const {test}=require('node:test'),assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const html=fs.readFileSync(path.join(__dirname,'../ui/staff-login.html'),'utf8');
async function signIn(search,hash){
 const button={},form={account:{value:'fictional-account'},password:{value:'synthetic-only'},querySelector:()=>button,reset(){}};let result='';
 const ctx={URL,JSON,Error,document:{getElementById:id=>id==='login'?form:{textContent:''}},location:{origin:'http://127.0.0.1:12345',pathname:'/',search,hash,reload(){},replace:value=>{result=String(value);}},history:{replaceState:(_state,_title,value)=>{result=String(value);}},fetch:async()=>({ok:true,json:async()=>({url:'http://127.0.0.1:12345/'})})};
 vm.createContext(ctx);vm.runInContext(html.match(/<script[^>]*>([\s\S]*?)<\/script>/)[1],ctx);await form.onsubmit({preventDefault(){}});return result;
}
test('Slack 알림에서 로그인해도 실행 번호와 관제 목적지가 보존된다',async()=>{
 const query='?run_id=11111111-1111-4111-8111-111111111111';assert.equal(await signIn(query,'#timesale'),'http://127.0.0.1:12345/'+query+'#timesale');
});
test('일반 문의 상세 목적지를 보존하고 임의 query는 로그인 결과에 복사하지 않는다',async()=>{
 assert.equal(await signIn('','#case/fictional-inquiry'),'http://127.0.0.1:12345/#case/fictional-inquiry');
 assert.equal(await signIn('?run_id=invalid&url=https://example.invalid','#timesale'),'http://127.0.0.1:12345/');
});
