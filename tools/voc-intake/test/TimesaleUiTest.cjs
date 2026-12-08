const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const ui = require(path.join(__dirname, '../ui/timesale.js'));

const snapshot = () => ({ request_token: 'local-token', scenario: {running:false, delivered:0,total:24}, campaign: {id:'SALE-1',products:[]}, quotes:[],inquiries:[],issue:null });
test('approval needs an urgent issue; apply needs an approved rule', () => {
  const state=snapshot(); assert.equal(ui.controls(state).approve,false); assert.equal(ui.controls(state).apply,false);
  state.issue={status:'URGENT',count:20,threshold:20,rule:{version:0,status:'PENDING'}};
  assert.equal(ui.controls(state).approve,true); assert.equal(ui.controls(state).apply,false);
  state.issue.rule={version:1,status:'APPROVED'};
  assert.equal(ui.controls(state).approve,false); assert.equal(ui.controls(state).apply,true);
});
test('stored rule approval alone is never presented as verified resolution',()=>{
  const state=snapshot(); state.issue={status:'URGENT',rule:{version:1,status:'APPROVED'}};
  state.quotes=[{checkout_price:30000,expected_price:30000,verified:false}];
  assert.equal(ui.isResolved(state),false);
  state.issue.status='RESOLVED'; state.quotes[0].verified=true;
  assert.equal(ui.isResolved(state),true);
  state.quotes[0].checkout_price=40000;assert.equal(ui.isResolved(state),false);
});
test('POST carries latest request token and expected version to same-origin API',async()=>{
  const calls=[]; const state=snapshot();
  const api=new ui.ApiClient(async(url,options)=>{calls.push([url,options]);return {ok:true,status:200,json:async()=>state};});
  await api.read(); await api.post('approve',{expected_version:3});
  assert.equal(calls[1][0],'/api/timesale/approve');
  assert.equal(calls[1][1].headers['X-VOC-Token'],'local-token');
  assert.equal(calls[1][1].credentials,'same-origin');
  assert.deepEqual(JSON.parse(calls[1][1].body),{expected_version:3});
  await assert.rejects(()=>api.post('https://elsewhere.test',{}),/허용/);
});
test('unknown request result is not automatically retried',async()=>{
  let count=0;const api=new ui.ApiClient(async()=>{count++;throw new Error('network lost');});
  api.token='token';await assert.rejects(()=>api.post('apply',{}),/network lost/);assert.equal(count,1);
});
test('failed or malformed snapshots do not silently become empty success',async()=>{
  const denied=new ui.ApiClient(async()=>({ok:false,status:403,json:async()=>({error:'현재 권한 없음'})}));
  await assert.rejects(()=>denied.read(),/현재 권한 없음/);
  const malformed=new ui.ApiClient(async()=>({ok:true,status:200,json:async()=>({})}));
  await assert.rejects(()=>malformed.read(),/응답/);
});
test('19 to 20 is explicitly the threshold boundary and markup uses accessible progress',()=>{
  const fs=require('node:fs');const html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8');
  assert.match(html,/id="issue-progress"/);assert.match(html,/role="progressbar"/);
  assert.match(html,/id="connection-status"[^>]*role="status"/);
  assert.match(html,/id="action-message"[^>]*role="status"/);
  assert.match(html,/id="inquiry-form"/);assert.match(html,/가상/);
});

test('presentation revision preserves the advertised 30 percent benefit',()=>{
  const fs=require('node:fs');const html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8');
  const select=html.match(/<select id="revision-discount">([\s\S]*?)<\/select>/)[1];
  assert.equal((select.match(/<option/g)||[]).length,1);assert.match(select,/value="30"/);
  assert.match(html,/같은 혜택으로 새 규칙 버전 승인/);assert.match(html,/이전 처리 결과와 적용 버전은 보존/);
});

test('live AI analysis must be READY before rule approval',()=>{
  const state=snapshot();state.ai={mode:'LIVE_LLM',state:'ANALYZING',pending:75,classified:25,classification_calls:3,analysis_calls:1};
  state.issue={status:'URGENT',count:25,threshold:20,analysis:{state:'PENDING'},rule:{version:0,status:'PENDING'}};
  assert.equal(ui.controls(state).approve,false);
  state.issue.analysis.state='READY';state.ai.state='READY';assert.equal(ui.controls(state).approve,true);
  state.ai.state='FAILED';assert.equal(ui.controls(state).approve,false);
});
test('pending and held AI inquiries are not labelled unrelated',()=>{
  assert.equal(ui.inquiryClassification({matched:null,status:'AI_PENDING'},true).label,'AI 의미 확인 중');
  assert.equal(ui.inquiryClassification({matched:null,status:'AI_HELD'},true).label,'AI 확인 보류');
  assert.equal(ui.inquiryClassification({matched:true,status:'WAITING_RULE'},true).label,'AI가 공통 이슈로 연결');
  assert.equal(ui.inquiryClassification({matched:false,status:'OTHER_ISSUE'},true).label,'AI가 다른 이슈로 분류');
  assert.equal(ui.inquiryClassification({matched:null,status:'RECEIVED'},false).label,'분류 확인 중');
});
test('live AI claim needs actual call records and failed state stays explicit',()=>{
  const state=snapshot();state.ai={mode:'LIVE_LLM',state:'WAITING',pending:100,classified:0,model:'gpt-6.1-sol',classification_calls:0,analysis_calls:0};
  let view=ui.aiPresentation(state);assert.equal(view.called,false);assert.match(view.caption,/호출 전/);assert.equal(view.pending,100);
  state.ai.classification_calls=1;state.ai.state='FAILED';state.ai.last_error='모델 응답 확인 실패';
  view=ui.aiPresentation(state);assert.equal(view.called,true);assert.match(view.stateLabel,/보류/);assert.equal(view.error,'모델 응답 확인 실패');
});
test('old synthetic snapshots without AI metadata remain compatible and do not claim live AI',()=>{
  const view=ui.aiPresentation(snapshot());assert.equal(view.live,false);assert.equal(view.called,false);assert.match(view.caption,/실제 AI 호출 여부 미확인/);
});

test('AI retry is available only for explicitly failed AI state',()=>{
  const state=snapshot();state.ai={mode:'LIVE_LLM',state:'CLASSIFYING'};assert.equal(ui.controls(state).retry,false);
  state.ai.state='FAILED';assert.equal(ui.controls(state).retry,true);
  state.ai.state='READY';assert.equal(ui.controls(state).retry,false);
  assert.equal(ui.inquiryClassification({matched:null,status:'AI_CLASSIFYING'},true).label,'AI 의미 확인 중');
});
test('explicit retry uses one same-origin request and is not automatically repeated',async()=>{
  let count=0;const api=new ui.ApiClient(async(url,options)=>{count++;assert.equal(url,'/api/timesale/retry-ai');assert.equal(options.headers['X-VOC-Token'],'retry-token');throw new Error('retry response lost');});
  api.token='retry-token';await assert.rejects(()=>api.post('retry-ai',{}),/retry response lost/);assert.equal(count,1);
});

test('test intake button explains one click generates 100 synthetic inquiries',()=>{
  const fs=require('node:fs'),html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8');
  assert.match(html,/시험용 문의 발생기/);assert.match(html,/id="start"[^>]*>테스트 문의 유입 시작</);assert.match(html,/한 번[^<]*100[^<]*자동/);assert.match(html,/실제 접수 시스템 자동 연결은 별도/);
});
test('next action separates urgent notification, analysis, approval, apply and draft review',()=>{
  const state=snapshot();assert.match(ui.nextAction(state).title,/테스트 문의 유입 시작/);
  state.issue={status:'URGENT',count:20,threshold:20,analysis:{state:'PENDING'},notification:{sent:true},rule:{version:0,status:'PENDING'}};
  state.ai={mode:'LIVE_LLM',state:'ANALYZING'};assert.match(ui.nextAction(state).title,/긴급 알림은 보냈고/);
  state.issue.analysis.state='READY';assert.match(ui.nextAction(state).title,/제안을 읽고.*승인/);
  state.issue.rule={version:1,status:'ACTIVE'};assert.match(ui.nextAction(state).title,/적용.*확인/);
  state.issue.status='RESOLVED';state.quotes=[{expected_price:30000,checkout_price:30000,verified:true}];assert.match(ui.nextAction(state).title,/초안을 검토/);
});
test('proposed rule scope maps product ids to names and preserves AI recommendation separately',()=>{
  const state=snapshot();state.campaign={products:[{id:'P1',name:'코튼 니트'},{id:'P2',name:'스트레이트 데님'}],starts_at:'2026-12-07T11:00:00Z',ends_at:'2026-12-08T11:00:00Z'};
  state.issue={analysis:{proposed_rule:{product_ids:['P1','P2'],discount_percent:30},recommendation:'AI가 작성한 제안 원문'}};
  const summary=ui.proposalSummary(state);assert.equal(summary.products,'코튼 니트 · 스트레이트 데님');assert.equal(summary.discount,'30%');assert.doesNotMatch(summary.products,/P1|P2/);
});
test('optional parallel metadata is a display of actual active batches, not artificial speed',()=>{
  const state=snapshot();state.ai={mode:'LIVE_LLM',state:'CLASSIFYING',active_classifiers:3,classification_workers:4,classification_calls:4,analysis_calls:0};
  assert.match(ui.aiPresentation(state).parallel,/동시 확인 중 3개 묶음/);
});

test('empty READY metadata without calls is displayed as AI waiting',()=>{
  const state=snapshot();state.ai={mode:'LIVE_LLM',state:'READY',classification_calls:0,analysis_calls:0,classified:0,pending:0};
  assert.equal(ui.aiPresentation(state).stateLabel,'AI 확인 대기');
  state.ai.classification_calls=1;state.inquiries=[{id:'one',matched:true}];state.ai.classified=1;
  assert.equal(ui.aiPresentation(state).stateLabel,'AI 처리 결과 준비');
});

test('urgent notification distinguishes confirmed-at-alert count from current issue count',()=>{
  const state=snapshot();state.inquiries=Array.from({length:66},()=>({}));state.issue={count:43,notification:{sent:true,confirmed_count:20,received_count:66,at:'2026-12-07T11:01:02Z',channel:'운영실 알림'}};
  const label=ui.notificationSummary(state);assert.match(label,/같은 문제 20건 확인으로 긴급 알림/);assert.match(label,/현재 관련 문의 43건/);assert.match(label,/알림 당시 전체 수신 66건/);
  state.issue.notification={sent:true,at:'2026-12-07T11:01:02Z',channel:'운영실 알림'};assert.match(ui.notificationSummary(state),/관련 문의 43건/);assert.doesNotMatch(ui.notificationSummary(state),/알림 당시 전체 수신/);
});

test('one approval starts automatic steps and hides the ordinary apply action',()=>{
  const state=snapshot();state.issue={status:'URGENT',count:20,threshold:20,analysis:{state:'READY'},rule:{version:1,status:'ACTIVE'}};state.automation={state:'APPLYING',confirmed_count:20,resolved_count:0,draft_count:0,pending_ai_count:0};
  assert.equal(ui.controls(state).apply,false);assert.match(ui.nextAction(state).title,/자동 적용/);
  state.automation.state='FAILED';assert.equal(ui.controls(state).apply,true);
  state.automation.state='INTERRUPTED';assert.equal(ui.controls(state).apply,true);
});
test('full completion requires finished intake, no AI backlog and all confirmed cases verified with drafts',()=>{
  const state=snapshot();state.scenario={running:false,delivered:100,total:100};state.issue={status:'RESOLVED',rule:{status:'ACTIVE'}};state.quotes=[{expected_price:30000,checkout_price:30000,verified:true}];
  state.automation={state:'COMPLETED',confirmed_count:100,resolved_count:100,draft_count:100,pending_ai_count:0,completed_at:'2026-12-08T01:02:03Z'};
  assert.equal(ui.automationPresentation(state).complete,true);assert.match(ui.automationPresentation(state).title,/자동 처리 완료.*답변 검토 대기/);
  state.automation.pending_ai_count=1;assert.equal(ui.automationPresentation(state).complete,false);
  state.automation.pending_ai_count=0;state.scenario.delivered=90;assert.equal(ui.automationPresentation(state).complete,false);
  state.scenario.delivered=100;state.automation.draft_count=99;assert.equal(ui.automationPresentation(state).complete,false);
});
test('urgent drafts are actual stored per-case content, without unrelated or empty placeholders',()=>{
  const state=snapshot();state.inquiries=[{id:'urgent',matched:true,body:'실제 고객 원문',draft:'저장된 답변 초안',product_id:'P1',rule_version:1},{id:'other',matched:false,draft:'다른 문의 초안'},{id:'pending',matched:true,draft:''}];
  const rows=ui.urgentDrafts(state);assert.equal(rows.length,1);assert.equal(rows[0].id,'urgent');assert.equal(rows[0].draft,'저장된 답변 초안');
});
test('automation completion has a visible draft destination and approved proposal title',()=>{
  const fs=require('node:fs'),html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8');
  assert.match(html,/id="automation-panel"[^>]*role="status"/);assert.match(html,/id="urgent-drafts"/);assert.match(html,/href="#urgent-drafts"/);assert.match(html,/고객 미발송/);
});

test('manual-only inquiries can complete when the test generator was never started',()=>{
  const state=snapshot();state.scenario={running:false,delivered:0,total:100};state.issue={status:'RESOLVED',rule:{status:'ACTIVE'}};state.quotes=[{expected_price:30000,checkout_price:30000,verified:true}];state.inquiries=Array.from({length:23},(_,i)=>({id:String(i),matched:i<20}));
  state.automation={state:'COMPLETED',confirmed_count:20,resolved_count:20,draft_count:20,pending_ai_count:0,completed_at:'2026-12-08T01:02:03Z'};
  assert.equal(ui.automationPresentation(state).complete,true);
  state.scenario.started=true;assert.equal(ui.automationPresentation(state).complete,false);
  state.scenario.started=false;state.scenario.started_at='2026-12-08T01:00:00Z';assert.equal(ui.automationPresentation(state).complete,false);
  delete state.scenario.started_at;state.scenario.delivered=1;assert.equal(ui.automationPresentation(state).complete,false);
});

test('unreadable checkout amount is unknown, never zero or a confirmed price difference',()=>{
  const view=ui.quotePresentation({checkout_price:null,expected_price:30000,verified:false,quote_error:'checkout source unavailable'});
  assert.equal(view.checkout,'—');assert.equal(view.known,false);assert.equal(view.different,false);assert.equal(view.verified,false);assert.match(view.caption,/가격 확인 보류/);assert.doesNotMatch(view.caption,/할인 미적용/);
  const state=snapshot();state.issue={status:'RESOLVED'};state.quotes=[{checkout_price:null,expected_price:0,verified:true}];assert.equal(ui.isResolved(state),false);
});
test('readable checkout still shows actual mismatch and verified equal amounts',()=>{
  const mismatch=ui.quotePresentation({checkout_price:40000,expected_price:30000,verified:false});assert.equal(mismatch.different,true);assert.equal(mismatch.checkout,'40,000원');
  const verified=ui.quotePresentation({checkout_price:30000,expected_price:30000,verified:true});assert.equal(verified.verified,true);assert.match(verified.caption,/재확인 완료/);
});

test('urgent draft content follows the automation result in the approval area',()=>{
  const fs=require('node:fs'),html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8');
  const approval=html.indexOf('class="panel approval-panel"'),automatic=html.indexOf('id="automation-panel"'),drafts=html.indexOf('id="urgent-drafts"'),resolution=html.indexOf('id="resolution-panel"');
  assert.ok(approval<automatic&&automatic<drafts&&drafts<resolution,'result and actual draft must share the approval area');
  assert.equal((html.match(/id="urgent-drafts"/g)||[]).length,1);
});

const caseA='11111111-1111-4111-8111-111111111111',caseB='22222222-2222-4222-8222-222222222222';
const replyRow=(caseId=caseA)=>({id:'report',case_identity:caseId,status:'RESOLVED',matched:true,draft:'실제 AI 원초안',can_public_reply:true,public_replies:[],customer_case_url:'http://127.0.0.1:51234/#case/'+caseId});
test('reply editor preserves edits across polling and case selection without changing source draft',()=>{
  const store=new ui.ReplyEditor(()=>caseB),a=replyRow(),b=replyRow(caseB);store.edit(a,'직원이 수정한 답변');store.entry(b);a.draft='갱신된 원초안';store.reconcile({inquiries:[a,b]});assert.equal(store.entry(a).body,'직원이 수정한 답변');assert.equal(store.entry(b).body,'실제 AI 원초안');assert.equal(a.draft,'갱신된 원초안');
});
test('reply request captures case UUID and one id/body; duplicate clicks and unknown edits are blocked',()=>{
  const store=new ui.ReplyEditor(()=>caseB),a=replyRow();store.edit(a,'선택 고객에게 등록할 답변');const first=store.begin(a);assert.deepEqual(first,{case_identity:caseA,id:caseB,body:'선택 고객에게 등록할 답변'});assert.throws(()=>store.begin(a),/확인 중/);store.unknown(caseA,'응답 유실');assert.equal(store.edit(a,'다른 답변'),false);assert.deepEqual(store.begin(a),first);
});
test('reply success requires authoritative same-case matching id and exact body',()=>{
  const store=new ui.ReplyEditor(()=>caseB),a=replyRow();store.edit(a,'수정 답변');store.begin(a);store.unknown(caseA,'응답 유실');const b=replyRow(caseB);b.public_replies=[{id:caseB,body:'수정 답변'}];store.reconcile({inquiries:[a,b]});assert.equal(store.entry(a).receipt,null);
  a.public_replies=[{id:caseB,body:'다른 내용'}];store.reconcile({inquiries:[a]});assert.equal(store.entry(a).receipt,null);
  a.public_replies=[{id:caseB,body:'수정 답변',at:'2026-12-08T01:02:03Z'}];store.reconcile({inquiries:[a]});assert.equal(store.entry(a).receipt.body,'수정 답변');assert.equal(store.entry(a).pending,null);assert.equal(store.canPublish(a),false);
});
test('public reply is disabled for unrelated, unresolved, unauthorized, empty or oversized content',()=>{
  const store=new ui.ReplyEditor(()=>caseB),row=replyRow();assert.equal(store.canPublish(row),true);row.matched=false;assert.equal(store.canPublish(row),false);row.matched=true;row.status='WAITING_RULE';assert.equal(store.canPublish(row),false);row.status='RESOLVED';row.can_public_reply=false;assert.equal(store.canPublish(row),false);row.can_public_reply=true;store.edit(row,' ');assert.equal(store.canPublish(row),false);store.edit(row,'가'.repeat(2001));assert.equal(store.canPublish(row),false);row.case_identity='not-a-uuid';assert.equal(store.canPublish(row),false);
});
test('customer link is local and belongs to the exact selected customer case',()=>{
  const row=replyRow();assert.equal(ui.customerCaseLink(row),row.customer_case_url);row.customer_case_url='http://127.0.0.1:51234/#case/'+caseB;assert.equal(ui.customerCaseLink(row),'');row.customer_case_url='https://outside.test/#case/'+caseA;assert.equal(ui.customerCaseLink(row),'');
});
test('reply form is inline, publicly scoped, and never uses untrusted HTML',()=>{
  const fs=require('node:fs'),html=fs.readFileSync(path.join(__dirname,'../ui/timesale.html'),'utf8'),js=fs.readFileSync(path.join(__dirname,'../ui/timesale.js'),'utf8');assert.match(html,/id="public-reply-body"/);assert.match(html,/고객 문의에 답변 등록/);assert.match(html,/같은 문의에 공개/);assert.match(html,/id="customer-case-link"/);assert.doesNotMatch(js,/innerHTML/);
});

test('public reply POST has only captured case identity, UUID and body',async()=>{
  const calls=[],api=new ui.ApiClient(async(url,options)=>{calls.push([url,options]);return {ok:true,status:200,json:async()=>({received:true})};});api.token='reply-local-token';const store=new ui.ReplyEditor(()=>caseB),row=replyRow();store.edit(row,'<script>문자 그대로</script>');const payload=store.begin(row);await api.post('public-reply',payload);assert.equal(calls[0][0],'/api/timesale/public-reply');assert.deepEqual(Object.keys(JSON.parse(calls[0][1].body)).sort(),['body','case_identity','id']);assert.equal(JSON.parse(calls[0][1].body).body,'<script>문자 그대로</script>');
});

test('unavailable reply lookup is not presented as no registered answer',()=>{
  const row=replyRow();row.public_reply_unavailable=true;row.can_public_reply=false;row.customer_case_url='';
  let view=ui.replyAvailability(row,null);assert.equal(view.unavailable,true);assert.match(view.visibility,/답변 등록 상태 확인 보류/);assert.doesNotMatch(view.visibility,/미발송|0건/);assert.match(view.notice,/등록 여부를 확인하지 못/);
  view=ui.replyAvailability(row,{id:caseB,body:'이전에 확인한 답변'});assert.match(view.notice,/이전에 확인한 내용/);const store=new ui.ReplyEditor(()=>caseB);assert.equal(store.canPublish(row),false);row.can_public_reply=true;assert.equal(store.canPublish(row),false);
});
