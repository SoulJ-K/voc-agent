const {test}=require('node:test');
const assert=require('node:assert/strict');
const ui=require('../ui/timesale.js');
test('Salesforce 모드는 등록·기존 수집·원래 문의 결과 확인을 따로 집계한다',()=>{
 const data={source_mode:'SALESFORCE',salesforce_intake:{created_count:100,received_count:100,total_count:100,state:'COLLECTED'},inquiries:[
  {salesforce_case_id:'500000000000000AAA',salesforce_receipt:{registered:true,published:true,result_recorded:true,case_id:'500000000000000AAA'}},
  {salesforce_case_id:'500000000000001AAA',salesforce_receipt:{registered:true,published:true,result_recorded:false,case_id:'500000000000001AAA'}},
  {salesforce_case_id:'500000000000002AAA',salesforce_receipt:{registered:true,published:true,result_recorded:true,case_id:'500000000000099AAA'}}]};
 const v=ui.salesforceSourceView(data);assert.equal(v.enabled,true);assert.equal(v.created,100);assert.equal(v.collected,100);assert.equal(v.recorded,1);assert.equal(v.complete,false);
});
test('Salesforce 기록이 전부 독립 확인된 경우에만 기록 완료를 표시한다',()=>{
 const inquiries=Array.from({length:100},(_,i)=>({salesforce_case_id:'case-'+i,salesforce_receipt:{registered:true,published:true,result_recorded:true,case_id:'case-'+i}}));
 const v=ui.salesforceSourceView({source_mode:'SALESFORCE',salesforce_intake:{created_count:100,received_count:100,total_count:100},inquiries});assert.equal(v.recorded,100);assert.equal(v.complete,true);
});
test('등록 수 미확인과 Salesforce 연결 오류를 성공 0건으로 대신하지 않는다',()=>{
 const v=ui.salesforceSourceView({source_mode:'SALESFORCE',salesforce_intake:{state:'FAILED',last_error:'원문 재조회 필요'},inquiries:[]});assert.equal(v.created,null);assert.equal(v.collected,null);assert.equal(v.complete,false);assert.equal(v.error,'원문 재조회 필요');
 assert.equal(ui.salesforceSourceView({inquiries:[]}).enabled,false);
});
test('Salesforce 모드에서 로컬 직접 문의 발생과 후속 문의 버튼을 허용하지 않는다',()=>{
 const v=ui.controls({source_mode:'SALESFORCE',scenario:{running:false,delivered:0,total:100},inquiries:[],quotes:[],campaign:{products:[]},issue:null});assert.equal(v.start,false);assert.equal(v.followup,false);assert.equal(v.submit,false);
});

test('Salesforce 완료 안내는 원래 문의의 공개 답변과 비공개 결과 기록을 명시한다',()=>{
 const data={source_mode:'SALESFORCE',bulk_reply:{state:'COMPLETED',total_count:1,registered_count:1,pending_count:0,held_count:0,entries:[{status:'REGISTERED'}]}};
 const view=ui.nextAction(data);assert.match(view.detail,/Salesforce/);assert.match(view.detail,/비공개/);
});

test('Salesforce 문의는 내부 식별자 대신 실제 문의 번호를 우선 표시한다',()=>{
 assert.equal(ui.inquiryReference({id:'internal-uuid',case_number:'00001176'}),'00001176');
 assert.equal(ui.inquiryReference({id:'local-inquiry'}),'local-inquiry');
});
