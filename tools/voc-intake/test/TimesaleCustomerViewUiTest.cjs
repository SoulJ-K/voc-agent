const {test}=require('node:test');
const assert=require('node:assert/strict');
const viewer=require('../ui/timesale-customer.js');
const operations=require('../ui/timesale.js');
function documentFixture(){
 const elements=new Map();const node=()=>({textContent:'',hidden:false,children:[],append(...items){this.children.push(...items);},replaceChildren(...items){this.children=items;}});
 return{hidden:false,getElementById(id){if(!elements.has(id))elements.set(id,node());return elements.get(id);},createElement:node,addEventListener(){}};
}
const view=()=>({case_number:'00001000',subject:'할인 금액이 달라요',description:'<원문> 결제 금액이 정가예요.',product_name:'소프트 립 니트',original_price:40000,confirmed_amount:28000,status:'ANSWERED',public_replies:[{body:'<script>를 실행하지 않고 답변 원문 그대로 표시합니다. 28,000원입니다.',registered_at:'2026-12-08T00:00:00Z'}]});
test('고객 화면은 같은 문의 번호·상품·금액·등록답변을 텍스트로 표시한다',()=>{
 const doc=documentFixture();viewer.render(doc,view());assert.equal(doc.getElementById('public-case-number').textContent,'문의번호 00001000');assert.equal(doc.getElementById('public-product').textContent,'소프트 립 니트');assert.equal(doc.getElementById('public-confirmed-price').textContent,'확인된 할인 금액 28,000원');assert.equal(doc.getElementById('public-description').textContent,view().description);assert.equal(doc.getElementById('public-answers').children[0].children[1].textContent,view().public_replies[0].body);assert.equal(doc.getElementById('public-status').textContent,'답변 등록 완료');
 const waiting=view();waiting.status='WAITING';waiting.public_replies=[];waiting.confirmed_amount=null;viewer.render(doc,waiting);assert.equal(doc.getElementById('public-status').textContent,'답변 확인 중');assert.match(doc.getElementById('public-confirmed-price').textContent,/답변 등록 후/);
});
test('등록 후 갱신은 같은 상대 조회 주소의 GET만 사용하며 쿠키와 쓰기 권한을 보내지 않는다',async()=>{
 const doc=documentFixture(),requests=[],timers=[];viewer.mount(doc,async(url,options)=>{requests.push({url,options});return{ok:true,json:async()=>view()};},{pathname:'/timesale-public/run/case/capability'},(fn,delay)=>timers.push({fn,delay}));await new Promise(resolve=>setImmediate(resolve));assert.equal(requests.length,1);assert.equal(requests[0].url,'/timesale-public/run/case/capability/view');assert.equal(requests[0].options.method,'GET');assert.equal(requests[0].options.credentials,'omit');assert.equal(requests[0].options.body,undefined);assert.equal(timers[0].delay,2000);assert.equal(doc.getElementById('public-inquiry').hidden,false);
});
test('직원 화면은 정확한 한 문의의 새 고객 링크만 허용한다',()=>{
 const identity='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',run='bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';const row={case_identity:identity,salesforce_case_id:'500000000000001AAA',customer_case_url:`http://127.0.0.1:55215/timesale-public/${run}/${identity}/1800000000.${'A'.repeat(43)}`};assert.equal(operations.customerCaseLink(row),row.customer_case_url);for(const bad of [row.customer_case_url.replace(identity,run),row.customer_case_url+'?next=/api/view',row.customer_case_url.replace('127.0.0.1','outside.test'),row.customer_case_url.replace('http:','https:')])assert.equal(operations.customerCaseLink({...row,customer_case_url:bad}),'');
});
