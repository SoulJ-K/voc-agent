'use strict';
function intakeClaimsHtml(claims){
  if(!claims)return '';
  const relations=(claims.relationships||[]).map(r=>'<li>'+esc(r.label||r.ref)+' — '+esc(r.quote)+'</li>').join('');
  const requests=(claims.requests||[]).map(r=>'<li>'+esc(r.issue_quote)+' — '+esc(r.desired_quote||'원하는 처리 미확인')+'</li>').join('');
  const unknown=(claims.unconfirmed||[]).map(x=>'<li>'+esc(x)+'</li>').join('');
  if(!relations&&!requests&&!unknown)return '';
  return '<section><h2>접수 중 고객이 확인한 내용</h2><p class="source-line">고객이 설명한 내용입니다. 원인이나 거래 상태를 확인한 근거와 구분합니다.</p>'+
    (relations?'<h3>문의 대상과 고객 설명</h3><ul>'+relations+'</ul>':'')+
    (requests?'<h3>원하는 처리·확인</h3><ul>'+requests+'</ul>':'')+
    (unknown?'<h3>아직 확인하지 못한 내용</h3><ul>'+unknown+'</ul>':'')+'</section>';
}
function staffTaskHtml(record){
  const task=record.staff_task;
  const review=task?.review;
  if(!review?.check){
    const instruction=task?.body||(record.status==='INVESTIGATING'
      ?'AI가 원문과 근거를 확인하고 있습니다.'
      :record.draft?'확인된 근거와 안내 초안을 검토하고 고객 문의에 답변을 남길 수 있습니다.'
        :'확인된 내용만 고객에게 안내해 주세요.');
    return '<p class="staff-task-text">'+esc(instruction)+'</p>';
  }
  const fields=[
    ['확인 대상',review.target],
    ['주문번호',record.order_id],
    ['추가로 확인할 자료',review.missing_source],
    ['확인 이유',review.reason],
  ].filter(([,value])=>value);
  const facts=fields.map(([label,value])=>'<div><dt>'+esc(label)+'</dt><dd>'+esc(value)+'</dd></div>').join('');
  return '<p class="staff-task-instruction">'+esc(review.check)+'</p>'+
    (facts?'<dl class="staff-task-facts">'+facts+'</dl>':'')+
    (task.body?'<details class="staff-task-evidence"><summary>고객 원문 및 조사 근거</summary>'+
      '<p class="staff-task-text">'+esc(task.body)+'</p></details>':'');
}
function paymentDecisionHtml(record){
  if(record.can_payment_decide)return '<form id="payment-decision-form"><label for="payment-decision">결제 판단</label>'+
    '<select id="payment-decision" name="decision" required><option value="">결정을 선택하세요</option>'+
    '<option value="KEEP_ON_HOLD">결제 조치 보류</option><option value="REINVESTIGATE">매입 기록 재조사</option></select>'+
    '<p class="hint">보류는 현재 결제 조치를 멈추고, 재조사는 현재 매입 기록을 다시 확인합니다.</p>'+
    '<button class="primary" type="submit">결정 등록</button><p id="payment-decision-progress" role="status"></p></form>';
  const decision=record.staff_task?.decision;
  const label={KEEP_ON_HOLD:'결제 조치 보류',REINVESTIGATE:'매입 기록 재조사'}[decision];
  return label?'<p class="recorded">등록한 결제 판단 · '+esc(label)+'</p>':'';
}
function productReferenceHtml(record){
  if(record.status!=='WAITING_TEAM'||record.staff_task?.state!=='WAITING'||!Array.isArray(record.product_references))return '';
  const references=record.product_references;
  return '<section class="product-source"><h3>독립 상품팀 원본</h3>'+(references.length?references.map((source,index)=>
    '<form data-product-reference data-reference-index="'+index+'"><h3>'+esc(source.attribute)+'</h3><p>'+esc(source.answer)+'</p>'+
    '<dl class="staff-task-facts"><div><dt>적용 기준</dt><dd>'+esc(source.basis)+'</dd></div>'+
    '<div><dt>원본 문서</dt><dd>'+esc(source.document)+'</dd></div><div><dt>버전·참조</dt><dd>'+esc(source.version)+' · '+esc(source.reference)+'</dd></div></dl>'+
    '<button class="primary" type="submit">이 원본 확인 및 문의 재개</button><p role="status"></p></form>').join(''):
    '<p class="hint">현재 일치하는 독립 원본이 없습니다. 상품팀의 원본 확인을 기다립니다.</p>')+'</section>';
}
function draftEditorHtml(record,key){
  const draft=record.draft_edit;if(!draft?.editable)return '';
  const text=read('draft-edit:'+key,null)??draft.text;
  return '<form id="draft-edit-form"><label for="draft-edit-text">안내 초안 · 버전 '+esc(draft.version)+'</label>'+
    '<textarea id="draft-edit-text" name="text" required maxlength="2000" rows="6">'+esc(text)+'</textarea>'+
    '<p class="hint">수정본을 버전으로 저장합니다. 고객에게 공개하거나 발송하지 않습니다.</p>'+
    '<button class="primary" type="submit">초안 저장</button><p role="status"></p></form>';
}
function completionActionsHtml(record){
  const finish=record.can_finish&&record.origin_context?.entry!=='SALESFORCE_CASE';
  return (finish?'<form id="guidance-finish-form">'+(record.task?
    '<label for="finish-pickup-at">확보한 주문의 최종 픽업 시각 (한국 시간)</label><input id="finish-pickup-at" name="pickup_at" type="datetime-local" required>':'')+
    '<p class="hint">저장된 초안으로 가상 고객함의 수신을 확인합니다. 실제 메시지는 발송하지 않습니다.</p>'+
    '<button class="primary" type="submit">'+(record.task?'확보 확인 및 가상 안내 발송':'현재 초안으로 가상 안내 발송')+'</button><p role="status"></p></form>':'')+
    (record.can_recheck?'<form id="receipt-recheck-form"><button type="submit">같은 조치의 수신 결과 다시 확인</button>'+
    '<p class="hint">기존 조치의 수신 기록을 읽습니다. 조치를 새로 보내지 않습니다.</p><p role="status"></p></form>':'');
}
function managementPanel(r){
  const m=r.management;if(!m)return '';
  const choices=targets=>(targets||[]).map(p=>'<option value="'+esc(p.account)+'">'+esc(p.display_name+' · '+p.team+' · '+p.role_label)+'</option>').join('');
  const reason=(prefix)=>'<label for="'+prefix+'-reason">배정·이관 이유</label><textarea id="'+prefix+'-reason" name="reason" required maxlength="500" rows="3"></textarea>';
  const due=new Date(Date.now()+(24+9)*60*60*1000).toISOString().slice(0,16);
  const assign=m.can_assign?'<form data-management="ASSIGN"><label for="management-assign-target">같은 팀의 담당 직원</label>'+
    '<select id="management-assign-target" name="account" required><option value="">담당자를 선택하세요</option>'+choices(m.assign_targets)+'</select>'+
    reason('management-assign')+'<button type="submit">담당자 배정</button><p role="status"></p></form>':'';
  const transfer=m.can_transfer?'<form data-management="TRANSFER"><label for="management-transfer-target">이관을 요청할 다른 팀 직원</label>'+
    '<select id="management-transfer-target" name="account" required><option value="">이관할 직원을 선택하세요</option>'+choices(m.transfer_targets)+'</select>'+
    '<label for="management-transfer-due">수락 기한 (한국 시간)</label><input id="management-transfer-due" name="due" type="datetime-local" value="'+esc(due)+'" required>'+
    reason('management-transfer')+'<p class="hint">받는 직원이 수락할 때까지 현재 담당 팀과 담당자는 유지됩니다.</p><button type="submit">다른 팀에 이관 요청</button><p role="status"></p></form>':'';
  const history=(m.history||[]).map(h=>'<li><strong>'+esc(h.author)+'</strong> · '+esc(h.action==='ASSIGN'?'담당자 배정':'다른 팀 이관 요청')+
    '<p>'+esc(h.from_team+' → '+h.to_team+' · '+(h.to_name||h.to_account))+'</p><p>'+esc(h.reason)+'</p><small>'+esc(new Date(h.at).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'}))+'</small></li>').join('');
  return '<section class="staff-management"><h2>문의 관리</h2><p class="source-line">'+esc(m.role_label)+' · '+
    esc(m.role==='ADMIN'?'모든 팀의 진행과 배정을 관리합니다.':'내 팀의 문의와 담당자 배정을 관리합니다.')+'</p>'+assign+transfer+
    (!assign&&!transfer?'<p class="hint">조사 중이거나 이관 응답 대기 중이면 배정을 변경할 수 없습니다.</p>':'')+
    (history?'<details><summary>관리 변경 이력</summary><ol>'+history+'</ol></details>':'')+'</section>';
}
function collaborationPanel(r){
  const c=r.collaboration;
  if(!c)return '';
  const people=(c.person_targets||[]).map(p=>
    '<option value="'+esc(p.account)+'">'+esc(p.display_name+' · '+p.team+(p.payment_review?' · 결제 판단 권한':''))+'</option>').join('');
  const targets=(c.team_targets||[]).map(t=>'<option value="team:'+esc(t)+'">@'+esc(t)+'</option>').join('')+
    (c.person_targets||[]).map(p=>'<option value="person:'+esc(p.account)+'">@'+esc(p.display_name+' · '+p.team+(p.payment_review?' · 결제 판단 권한':''))+'</option>').join('');
  const comments=(c.comments||[]).map(m=>'<li><strong>'+esc(m.author+' · '+m.team)+'</strong> <small>'+esc(new Date(m.at).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'}))+'</small>'+
    (m.target_team||m.target_account?'<p class="meta">@'+esc(m.target_team||
      (c.person_targets||[]).find(p=>p.account===m.target_account)?.display_name||m.target_account)+'</p>':'')+
    '<p class="quote">'+esc(m.body)+'</p></li>').join('');
  const attention=c.mentioned?'<p class="blocker">나 또는 우리 팀이 태그된 문의입니다.</p>':'';
  const transfer=c.transfer;
  const transferLabels={PENDING:'수락 대기',ACCEPTED:'수락됨',DECLINED:'거절됨',OVERDUE:'기한 경과',EXPIRED:'기한 경과'};
  const defaultDue=new Date(Date.now()+(24+9)*60*60*1000).toISOString().slice(0,16);
  return '<section class="staff-collaboration"><h2>직원 댓글</h2><p class="source-line">문의에 참여하는 직원에게만 보입니다.</p>'+attention+(comments?'<ol>'+comments+'</ol>':'<p class="meta">아직 등록된 댓글이 없습니다.</p>')+
    (c.can_comment?'<form data-resolution="comment"><label for="comment-target">태그할 팀 또는 권한자</label>'+
      '<select id="comment-target" name="target"><option value="">태그 없이 댓글</option>'+targets+'</select>'+
      '<label for="comment-body">댓글 내용</label><textarea id="comment-body" name="body" required maxlength="2000"></textarea>'+
      '<button>직원 댓글 등록</button><p role="status" class="hint"></p></form>':'')+
    (transfer?'<h3>담당 이관</h3><p>'+esc((c.transfer_recipient||transfer.to_team)+' · '+(transferLabels[transfer.status]||transfer.status))+'</p>'+
      (transfer.status==='PENDING'?'<p class="hint">수락 기한 '+esc(new Date(transfer.due_at).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'}))+' (한국 시간)</p>':''):'')+
    (c.can_request_transfer?'<form data-resolution="transfer-request"><label for="case-transfer-target">이관할 직원</label>'+
      '<select id="case-transfer-target" name="account" required><option value="">직원을 선택하세요</option>'+people+'</select>'+
      '<label for="case-transfer-due">수락 기한 (한국 시간)</label><input id="case-transfer-due" name="due" type="datetime-local" value="'+esc(defaultDue)+'" required>'+
      '<button>이관 요청</button><p role="status" class="hint"></p></form>':'')+
    (c.can_accept_transfer?'<form data-resolution="transfer-decision"><label for="case-transfer-decision">이관 응답</label>'+
      '<select id="case-transfer-decision" name="decision" required><option value="">응답을 선택하세요</option>'+
      '<option value="ACCEPT">수락</option><option value="DECLINE">거절</option></select><button>이관 응답 등록</button><p role="status" class="hint"></p></form>':'')+'</section>';
}
// Static preview remains usable. A host-rendered portal provides the token and server authority.
if(window.VOC_TOKEN) {
  const baselineDetail=renderDetail,baselineLoad=loadRows;
  let connectedRows=[],teamUrls={},viewerAccount='',busy=false;
  const statuses={RECEIVED:'접수',INVESTIGATING:'조사 중',READY:'답변 준비',WAITING_TEAM:'담당자 응답 대기',WAITING_STORE:'담당자 응답 대기',WAITING_APPROVAL:'담당자 응답 대기',WAITING_CUSTOMER:'고객 정보 대기',WAITING_EXTERNAL:'외부 확인 대기',HELD:'확인 필요',RESULT_UNKNOWN:'결과 확인 필요',COMPLETED:'처리 완료',GUIDED:'안내 기록',GUIDANCE_SENT:'가상 안내 수신 확인',PRODUCT_ANSWERED:'상품 근거 확인'};
  const stateOf=r=>statuses[r.status]||r.status;
  const originalLoad=()=>{baselineLoad();rows.push(...connectedRows.map(r=>({id:r.case_identity,title:r.subject,team:r.owner,state:stateOf(r),priority:r.priority||'보통',source:'고객 문의함',createdAt:r.received_at,origin:'connected',next:r.headline||'담당 권한 확인 필요',server:r})));};
  loadRows=originalLoad;
  async function api(route,body){const response=await fetch(route,{method:body?'POST':'GET',headers:body?{'Content-Type':'application/json','X-VOC-Token':window.VOC_TOKEN}:{},body:body?JSON.stringify(body):undefined});const result=await response.json().catch(()=>null);if(!response.ok)throw Object.assign(Error(result?.error||'로그인 또는 문의 상태를 확인해 주세요.'),{status:response.status});return result;}
  function fillFilters(){for(const [id,values,label] of [['team',rows.map(r=>r.team),'모든 팀'],['state',rows.map(r=>r.state),'모든 상태']]){const selected=$(id).value;$(id).innerHTML=options([...new Set(values)],label);if([...$(id).options].some(o=>o.value===selected))$(id).value=selected;}}
  function applyConsole(data,id){
    connectedRows=data.cases;originalLoad();fillFilters();
    if(!$('list-view').hidden)renderRows();
    else if(id&&location.hash==='#case/'+encodeURIComponent(id))renderDetail(id);
  }
  async function reread(id){const data=await api('/api/console');applyConsole(data,id);return data;}
  function importControls(data){
    const panel=$('crm-intake-panel');if(!panel)return;
    panel.hidden=!data.crm_intake;
    if(!data.crm_intake){panel.innerHTML='';return;}
    if(panel.innerHTML)return;
    panel.innerHTML='<div class="sectionhead"><h2>Salesforce 문의 가져오기</h2></div><p class="hint">목록 조회 후 선택한 문의 한 건을 불러와 조사합니다.</p>'+
      '<button type="button" id="crm-read">문의 목록 조회</button><p id="crm-read-status" role="status"></p>'+
      '<form id="crm-import-form" hidden><label for="crm-choice">Salesforce 문의</label><select id="crm-choice" name="source" required></select>'+
      '<button type="submit">선택한 문의 불러와 조사</button><p role="status"></p></form>';
    let records=[],busy=false;
    $('crm-read').onclick=async()=>{
      if(busy)return;busy=true;$('crm-read').disabled=true;
      try{const result=await api('/api/resolution-sf-list',{});records=result.records;
        $('crm-choice').innerHTML='<option value="">불러올 문의를 선택하세요</option>'+records.map(r=>'<option value="'+esc(r.Id)+'">'+esc(r.Subject+' · '+r.CaseNumber)+'</option>').join('');
        $('crm-import-form').hidden=!records.length;$('crm-read-status').textContent=records.length+'건을 조회했습니다.';
      }catch(error){$('crm-read-status').textContent=error.message;}
      finally{busy=false;$('crm-read').disabled=false;}
    };
    $('crm-import-form').onsubmit=async event=>{
      event.preventDefault();if(busy)return;
      const form=event.currentTarget||$('crm-import-form'),progress=form.querySelector('[role=status]'),selected=$('crm-choice').value;
      if(!records.some(row=>row.Id===selected)){progress.textContent='조회한 문의를 선택해 주세요.';return;}
      busy=true;form.querySelector('button').disabled=true;$('crm-read').disabled=true;$('crm-choice').disabled=true;
      try{const imported=await api('/api/resolution-sf-import',{id:selected});
        await reread();location.hash='#case/'+encodeURIComponent(imported.case_identity);tell('선택한 문의를 불러왔습니다. 같은 문의에서 조사를 확인할 수 있습니다.');
      }catch(error){
        progress.textContent=error.message;
        if(!error.status){try{await reread();progress.textContent='응답을 받지 못해 저장된 목록을 확인했습니다. 기존 문의를 확인한 뒤 같은 선택으로 다시 확인할 수 있습니다.';}catch{progress.textContent='등록 결과를 확인하지 못했습니다. 목록의 최신 진행을 먼저 확인해 주세요.';}}
      }finally{busy=false;form.querySelector('button').disabled=false;$('crm-read').disabled=false;$('crm-choice').disabled=false;}
    };
  }
  async function refresh(initial=false){
    if(busy)return;busy=true;
    try{const data=await api('/api/console');teamUrls=data.preview_team_urls||{};viewerAccount=data.viewer_account||'';importControls(data);const changed=JSON.stringify(data.cases)!==JSON.stringify(connectedRows);if(!initial&&!changed)return;connectedRows=data.cases;originalLoad();fillFilters();
      document.querySelector('.notice').textContent=window.VOC_STAFF_SESSION
        ?'로그인 · '+data.author+' · '+data.team+(data.viewer_role&&data.viewer_role!=='STAFF'?' · '+data.role_label:'')
        :'가상 문의 시험 · '+data.author+' / 서버가 담당 권한을 확인합니다. 기존 시안 기록과 새 접수 기록을 함께 표시합니다.';
      $('role').setAttribute('aria-label',window.VOC_STAFF_SESSION?'내 소속 팀':'연결된 담당 팀');$('role').disabled=true;$('role').innerHTML=options([data.team]);$('role').closest('label').firstChild.textContent=window.VOC_STAFF_SESSION?'내 소속 팀 ':'연결된 담당 팀 ';
      if(initial)route();else if(!$('list-view').hidden)renderRows();else if(changed&&!$('detail-view').querySelector('form'))renderDetail(decodeURIComponent(location.hash.slice(6)));
    }catch(error){tell('연결 갱신 실패: '+error.message);}finally{busy=false;}
  }
  renderDetail=function(id){
    const r=connectedRows.find(r=>r.case_identity===id);if(!r){baselineDetail(id);return;}
    const container=$('detail-view'),back='<a class="back" href="'+esc(lastList)+'">‹ 전체 목록으로</a>';
    if(!r.accessible){
      const teamUrl=teamUrls[r.owner],teamLink=typeof teamUrl==='string'&&/^http:\/\/127\.0\.0\.1:\d+\/$/.test(teamUrl)
        ?'<p><a href="'+esc(teamUrl+'#case/'+encodeURIComponent(id))+'">'+esc(r.owner)+' 가상 운영실에서 열기</a></p>':'';
      container.innerHTML=back+'<div class="denied"><h1>담당 팀의 상세 접근 권한이 필요합니다.</h1><p>'+esc(r.owner)+' · 원문과 답변은 서버에서 보호됩니다.</p>'+teamLink+'</div>';
      return;
    }
    const ownStorageKey=(viewerAccount?viewerAccount+':':'')+id;
    const draftKey='public-draft:'+ownStorageKey,requestKey='public-request:'+ownStorageKey;
    const suggestedReply=r.draft_edit?.text||r.draft||'';
    const replies=(r.public_replies||[]).map(reply=>'<article class="recorded"><strong>'+esc(reply.team)+' · '+esc(reply.author)+'</strong><p class="quote">'+esc(reply.body)+'</p><small>'+esc(new Date(reply.at).toLocaleString('ko-KR'))+'</small></article>').join('');
    const findings=(r.history||[]).filter(h=>!['RECEIVED','INVESTIGATING','PRODUCT_ANSWERED'].includes(h.kind));
    const proof=(r.product_answers||[]);
    const headline=r.status==='PRODUCT_ANSWERED'?'공식 상품 사양을 확인했습니다.':r.headline;
    const internalReport=r.staff_report?'<section><h2>내부 협업 · 확인 결과</h2><article class="recorded"><strong>'+esc(r.staff_report.team)+'</strong><p class="quote">'+esc(r.staff_report.report)+'</p></article><p class="hint">담당 팀이 재조사에 참고하는 내부 보고입니다.</p></section>':'';
    const internalForm=paymentDecisionHtml(r)+productReferenceHtml(r)+draftEditorHtml(r,ownStorageKey)+completionActionsHtml(r)+(r.can_team_report?'<form id="internal-report-form"><label for="internal-report">내부 확인 결과</label><textarea id="internal-report" required maxlength="600" rows="4"></textarea><p class="hint">같은 문의의 내부 이력에 저장하고 조사를 재개합니다.</p><button type="submit">내부 확인 결과 등록</button><p id="internal-report-progress" role="status"></p></form>':'');

    container.innerHTML=back+'<div class="detail-head"><div><p class="detail-id">'+esc(id)+' · 연결된 가상 문의</p><h1 id="detail-title" tabindex="-1">'+esc(r.subject)+'</h1><div class="detail-meta"><span class="badge">'+esc(stateOf(r))+'</span><span>'+esc(r.owner)+'</span><span>우선순위 '+esc(r.priority||'보통')+'</span></div></div><button id="live-refresh">최신 진행 확인</button></div><div class="detail-grid"><div class="reading"><section><h2>문의 원문</h2><blockquote class="quote">'+esc(r.description)+'</blockquote><p class="source-line">고객 문의함과 같은 문의 번호 · 원문 보존</p></section>'+intakeClaimsHtml(r.intake_claims)+'<section><h2>AI가 확인한 내용</h2><p class="ai-text">'+esc(headline)+'</p><ul class="evidence-list">'+findings.map(h=>'<li>'+esc(h.text)+'<small>'+esc(new Date(h.at).toLocaleString('ko-KR'))+'</small></li>').join('')+'</ul>'+(proof.length?proof.map(p=>'<p class="ai-text">'+esc(p.answer)+'</p><p class="source-line">근거 · '+esc(p.document)+' · '+esc(p.version)+' · '+esc(p.reference)+'</p>').join(''):'')+'<p class="source-line">'+esc(r.model_mode==='CODEX_EXEC_CHATGPT'?'실제 AI 호출 · 조회 대상은 가상 자료입니다.':'저장된 조사 기록입니다.')+'</p></section>'+internalReport+collaborationPanel(r)+managementPanel(r)+'<section><h2>고객에게 보이는 답변</h2>'+(replies||'<p class="quiet">등록된 답변이 없습니다.</p>')+'</section><details><summary>처리 이력과 확인 시점</summary><ul>'+((r.history||[]).map(h=>'<li>'+esc(h.at)+' · '+esc(h.text)+'</li>').join(''))+'</ul></details></div><div class="detail-side"><section class="action-card"><p class="owner">담당 · '+esc(r.owner+(r.assigned_staff?' · '+r.assigned_staff:''))+'</p><h2>담당자가 해야 할 일</h2>'+staffTaskHtml(r)+internalForm+(r.can_request_order_reference?'<div><button type="button" id="request-order-reference">고객에게 주문번호 요청</button></div>':'')+(r.draft?'<details><summary>저장된 안내 초안</summary><p class="quote">'+esc(suggestedReply)+'</p></details>':'')+(r.can_public_reply?'<form id="public-reply-form"><label for="public-reply">고객에게 보이는 댓글</label><textarea id="public-reply" required maxlength="2000" rows="7">'+esc(read(draftKey,''))+'</textarea>'+(suggestedReply&&suggestedReply.length<=2000?'<button type="button" id="use-reply-draft">안내 초안 불러오기</button>':'')+'<p class="hint">같은 문의의 고객 화면에 공개됩니다. 댓글 등록은 전체 문의 종결과 별개입니다.</p><button class="primary" type="submit">고객 문의에 답변 등록</button><p id="reply-progress" role="status"></p></form>':'<p class="hint">현재 담당 권한 또는 진행 상태에서는 고객 답변을 등록할 수 없습니다.</p>')+'</section><p class="permission-note">이 화면은 가상 직원용 운영실입니다.</p></div></div>';
    $('live-refresh').onclick=async()=>{await refresh();renderDetail(id);};
    for(const form of container.querySelectorAll('[data-management]')){
      const action=form.dataset.management,fields=form.elements,button=form.querySelector('button'),progress=form.querySelector('[role=status]');
      const key='management-request:'+ownStorageKey+':'+action;let submitting=false;
      const saved=read(key,null);
      if(saved){fields.account.value=saved.to_account;fields.reason.value=saved.reason;if(fields.due&&saved.due_at)fields.due.value=new Date(Date.parse(saved.due_at)+9*60*60*1000).toISOString().slice(0,16);}
      form.onsubmit=async event=>{
        event.preventDefault();if(submitting)return;
        const reason=fields.reason.value.trim(),account=fields.account.value;
        if(!reason||!account){progress.textContent='담당 직원과 배정·이관 이유를 입력해 주세요.';return;}
        const pending=read(key,null),request={case_identity:id,id:pending?.id||crypto.randomUUID(),basis:pending?.basis||r.management.basis,action,to_account:account,reason};
        if(action==='TRANSFER'){
          const due=new Date(fields.due.value+'+09:00');
          if(!Number.isFinite(due.getTime())||due.getTime()<=Date.now()){progress.textContent='수락 기한을 현재보다 늦게 선택해 주세요.';return;}
          request.due_at=due.toISOString();
        }
        if(pending&&JSON.stringify(pending)!==JSON.stringify(request)){progress.textContent='이전 요청의 저장 결과를 먼저 확인해 주세요. 입력 내용은 보존했습니다.';return;}
        if(!write(key,request))return;
        submitting=true;button.disabled=true;fields.account.disabled=true;fields.reason.readOnly=true;progress.textContent='관리 요청을 등록하고 있습니다…';
        try{await api('/api/resolution-management',request);write(key,null);await reread(id);tell(action==='ASSIGN'?'담당자를 배정했습니다.':'이관 요청을 등록했습니다. 받는 직원의 수락을 기다립니다.');}
        catch(error){
          if(error.status){write(key,null);progress.textContent=error.message+' 최신 진행 확인 후 다시 시도해 주세요. 입력은 보존했습니다.';}
          else try{
            const latest=await api('/api/console'),record=latest.cases.find(row=>row.case_identity===id);
            if(record?.management?.history?.some(entry=>entry.id===request.id)){write(key,null);applyConsole(latest,id);tell('저장된 관리 변경 이력을 확인했습니다.');}
            else progress.textContent='저장 결과를 조회했습니다. 같은 요청으로 다시 확인할 수 있습니다.';
          }catch{progress.textContent='등록 결과를 확인하지 못했습니다. 같은 요청을 보존했습니다. 최신 진행을 확인해 주세요.';}
        }finally{submitting=false;button.disabled=false;fields.account.disabled=false;fields.reason.readOnly=false;}
      };
    }
    if($('draft-edit-form')){
      const form=$('draft-edit-form'),field=$('draft-edit-text'),button=form.querySelector('button'),progress=form.querySelector('[role=status]');
      const draft=r.draft_edit,key='draft-edit:'+ownStorageKey,requestKey='draft-save-request:'+ownStorageKey;let busy=false;
      field.oninput=()=>write(key,field.value);
      form.onsubmit=async event=>{
        event.preventDefault();if(busy)return;const text=field.value.trim();if(!text)return;
        let request=read(requestKey,null);
        if(request&&(request.text!==text||request.version!==draft.version||request.basis!==draft.basis)){progress.textContent='이전 저장 결과를 먼저 확인해 주세요. 수정 내용은 보존했습니다.';return;}
        request=request||{workflow_id:draft.workflow_id,version:draft.version,basis:draft.basis,text,save_id:crypto.randomUUID()};
        if(!write(key,field.value)||!write(requestKey,request))return;
        busy=true;field.readOnly=true;button.disabled=true;progress.textContent='초안을 저장하고 있습니다…';
        try{await api('/api/resolution-draft',request);write(key,null);write(requestKey,null);await reread(id);tell('초안 수정본을 새 버전으로 저장했습니다.');}
        catch(error){
          if(error.status){write(requestKey,null);progress.textContent=error.message+' 수정 내용은 보존했습니다. 최신 진행을 확인해 주세요.';}
          else{try{const latest=await api('/api/console'),saved=latest.cases.find(row=>row.case_identity===id)?.draft_edit;
            if(saved?.history?.some(row=>row.save_id===request.save_id)){write(key,null);write(requestKey,null);applyConsole(latest,id);tell('저장된 초안 버전을 확인했습니다.');}
            else progress.textContent='저장된 결과를 조회했습니다. 같은 수정본으로 다시 확인할 수 있습니다.';
          }catch{progress.textContent='저장 결과를 확인하지 못했습니다. 최신 진행을 먼저 확인해 주세요.';}}
          busy=false;field.readOnly=false;button.disabled=false;
        }
      };
    }
    for(const [formId,route] of [['receipt-recheck-form','recheck'],['guidance-finish-form','finish']]){
      const form=$(formId);if(!form)continue;let busy=false;
      form.onsubmit=async event=>{
        event.preventDefault();if(busy)return;const button=form.querySelector('button'),progress=form.querySelector('[role=status]');
        const payload={case_identity:id};
        if(route==='finish'){
          const editor=$('draft-edit-form');
          if(editor&&$('draft-edit-text').value.trim()!==r.draft_edit.text.trim()){progress.textContent='초안 수정본을 먼저 저장해 주세요.';return;}
          const pickup=form.elements.pickup_at?.value;
          if(r.task&&(!pickup||!Number.isFinite(new Date(pickup+'+09:00').getTime()))){progress.textContent='최종 픽업 시각을 입력해 주세요.';return;}
          Object.assign(payload,{task_id:r.task?.id||id,basis:r.basis,draft_version:r.draft_edit?.version??0,pickup_at:pickup?new Date(pickup+'+09:00').toISOString():null});
        }
        busy=true;button.disabled=true;progress.textContent=route==='finish'?'가상 고객함의 수신을 확인하고 있습니다…':'기존 조치의 수신 기록을 다시 확인하고 있습니다…';
        try{await api('/api/resolution-'+route,payload);await reread(id);tell(route==='finish'?'가상 안내의 현재 수신 결과를 확인했습니다.':'기존 조치의 현재 수신 결과를 확인했습니다.');}
        catch(error){progress.textContent=error.message;
          if(!error.status){try{await reread(id);tell('응답을 받지 못해 저장된 최신 진행을 확인했습니다.');}catch{progress.textContent='결과를 확인하지 못했습니다. 최신 진행을 먼저 확인해 주세요.';}}
          busy=false;button.disabled=false;
        }
      };
    }
    const productForms=[...container.querySelectorAll('[data-product-reference]')];
    let productSubmitting=false;
    for(const form of productForms){
      form.onsubmit=async event=>{
        event.preventDefault();if(productSubmitting)return;
        const source=r.product_references[Number(form.dataset.referenceIndex)];
        const progress=form.querySelector('[role=status]');
        const payload={case_identity:id,task_id:r.staff_task.id,attribute:source.attribute_id,
          reference:source.reference,fingerprint:source.fingerprint};
        productSubmitting=true;for(const item of productForms)item.querySelector('button').disabled=true;
        progress.textContent='원본 확인을 등록하고 있습니다…';
        try{
          const updated=await api('/api/resolution-product-report',payload);
          connectedRows=connectedRows.map(row=>row.case_identity===id?{...row,...updated}:row);
          originalLoad();fillFilters();if(!$('list-view').hidden)renderRows();
          if(location.hash==='#case/'+encodeURIComponent(id))renderDetail(id);
          tell('상품팀 원본 확인을 기록하고 같은 문의의 조사를 재개했습니다.');
          await refresh();
        }catch(error){
          if(error.status>=400&&error.status<500){
            progress.textContent=error.message+' 최신 진행과 원본을 확인한 뒤 다시 제출해 주세요.';
            productSubmitting=false;for(const item of productForms)item.querySelector('button').disabled=false;
          }else{
            try{
              const data=await api('/api/console');connectedRows=data.cases;
              originalLoad();fillFilters();if(!$('list-view').hidden)renderRows();
              if(location.hash==='#case/'+encodeURIComponent(id))renderDetail(id);
              tell('전송 응답을 받지 못해 저장된 최신 진행을 다시 확인했습니다.');
            }catch{
              progress.textContent='등록 결과를 확인하지 못했습니다. 최신 진행 확인으로 결과를 확인해 주세요.';
            }
          }
        }
      };
    }
    if($('payment-decision-form')){
      const form=$('payment-decision-form'),selection=form.elements.decision,button=form.querySelector('button');
      const progress=$('payment-decision-progress');
      let submitting=false;
      form.onsubmit=async event=>{
        event.preventDefault();if(submitting)return;
        const decision=selection.value;
        if(!['KEEP_ON_HOLD','REINVESTIGATE'].includes(decision)){
          progress.textContent='결정을 선택해 주세요.';return;
        }
        const payload={case_identity:id,task_id:r.staff_task.id,
          evidence_fingerprint:r.staff_task.evidence_fingerprint,decision};
        submitting=true;selection.disabled=true;button.disabled=true;progress.textContent='결제 판단을 등록하고 있습니다…';
        try{
          const updated=await api('/api/resolution-team-report',payload);
          connectedRows=connectedRows.map(row=>row.case_identity===id?{...row,...updated}:row);
          originalLoad();fillFilters();if(!$('list-view').hidden)renderRows();
          if(location.hash==='#case/'+encodeURIComponent(id))renderDetail(id);
          tell(decision==='KEEP_ON_HOLD'?'결제 조치 보류를 등록했습니다.':'매입 기록 재조사를 요청했습니다.');
          await refresh();
        }catch(error){
          if(error.status>=400&&error.status<500){
            progress.textContent=error.message+' 최신 진행을 확인한 뒤 다시 판단해 주세요.';
            selection.disabled=false;button.disabled=false;submitting=false;
          }else{
            // Read the original outcome before offering another mutation after a lost response.
            try{
              const data=await api('/api/console');connectedRows=data.cases;
              originalLoad();fillFilters();if(!$('list-view').hidden)renderRows();
              if(location.hash==='#case/'+encodeURIComponent(id))renderDetail(id);
              tell('전송 응답을 받지 못해 저장된 최신 진행을 다시 확인했습니다.');
            }catch{
              progress.textContent='등록 결과를 확인하지 못했습니다. 최신 진행 확인으로 결과를 확인해 주세요.';
            }
          }
        }
      };
    }
    for(const form of container.querySelectorAll('.staff-collaboration form')){
      let request;
      if(form.dataset.resolution==='transfer-request'){
        form.addEventListener('invalid',()=>{
          form.querySelector('[role=status]').textContent=form.elements.account.validity.valueMissing
            ?'이관할 직원을 선택해 주세요.':'수락 기한을 입력해 주세요.';
        },true);
      }
      form.onsubmit=async event=>{
        event.preventDefault();
        const kind=form.dataset.resolution,fields=form.elements,status=form.querySelector('[role=status]');
        const payload={case_identity:id};
        if(kind==='comment'){
          const target=fields.target.value;
          Object.assign(payload,{body:fields.body.value.trim(),
            target_team:target.startsWith('team:')?target.slice(5):'',
            target_account:target.startsWith('person:')?target.slice(7):''});
          if(!payload.body){status.textContent='댓글 내용을 입력해 주세요.';return;}
        }else if(kind==='transfer-request'){
          const due=new Date(fields.due.value+'+09:00');
          if(!Number.isFinite(due.getTime())||due.getTime()<=Date.now()){
            status.textContent='수락 기한을 현재보다 늦은 시간으로 선택해 주세요.';
            fields.due.focus();
            return;
          }
          Object.assign(payload,{to_account:fields.account.value,due_at:due.toISOString()});
        }else{
          Object.assign(payload,{decision:fields.decision.value});
        }
        payload.id=request?.id||(kind==='transfer-decision'?r.collaboration.transfer.id:crypto.randomUUID());
        if(request&&JSON.stringify(request)!==JSON.stringify(payload)){
          status.textContent='전송 결과를 확인할 수 없습니다. 이전 내용으로 다시 시도하거나 최신 진행을 확인해 주세요.';
          return;
        }
        request=payload;
        const button=form.querySelector('button');button.disabled=true;
        try{
          const updated=await api('/api/resolution-'+kind,request);
          if(location.hash==='#case/'+encodeURIComponent(id)){
            connectedRows=connectedRows.map(row=>row.case_identity===id?{...row,...updated}:row);
            renderDetail(id);
            tell(kind==='transfer-request'?'이관 요청을 등록했습니다. 대상 직원의 수락을 기다립니다.'
              :kind==='transfer-decision'?'이관 응답을 등록했습니다.':'직원 댓글을 등록했습니다.');
          }
          await refresh();
        }catch(error){
          if(error.status>=400&&error.status<500)request=null;
          status.textContent=error.message;button.disabled=false;
        }
      };
    }
    if($('request-order-reference')){
      $('request-order-reference').onclick=async event=>{
        const button=event.currentTarget;button.disabled=true;
        try{
          await api('/api/resolution-request-order-reference',{case_identity:id});
          await refresh();renderDetail(id);
          tell('고객 문의에 주문번호 입력 칸을 열었습니다.');
        }catch(error){button.disabled=false;tell(error.message);}
      };
    }
    if($('internal-report-form')){
      $('internal-report-form').onsubmit=async event=>{
        event.preventDefault();
        const field=$('internal-report'),report=field.value.trim();
        if(!report)return;
        const button=event.currentTarget.querySelector('button');
        button.disabled=true;field.readOnly=true;
        try{
          await api('/api/resolution-team-report',{case_identity:id,task_id:r.staff_task.id,report});
          await refresh();renderDetail(id);
          tell('내부 확인 결과를 기록하고 조사를 재개했습니다.');
        }catch(error){
          $('internal-report-progress').textContent=error.message;
          button.disabled=false;field.readOnly=false;
        }
      };
    }
    if($('public-reply-form')){
      const replyField=$('public-reply'),useDraft=$('use-reply-draft');
      const saveDraft=()=>{
        write(draftKey,replyField.value);
        if(useDraft)useDraft.disabled=!!replyField.value;
      };
      replyField.oninput=saveDraft;
      if(useDraft){
        useDraft.disabled=!!replyField.value;
        useDraft.onclick=()=>{replyField.value=suggestedReply;saveDraft();replyField.focus();};
      }
      $('public-reply-form').onsubmit=async e=>{e.preventDefault();const body=$('public-reply').value.trim();if(!body)return;
        const form=e.target,button=form.querySelector('button');let request=read(requestKey,null);
        if(request&&request.body!==body){$('reply-progress').textContent='이전 전송 결과를 먼저 확인해 주세요. 같은 내용으로 다시 확인할 수 있습니다.';return;}
        request=request||{case_identity:id,id:crypto.randomUUID(),body};if(!write(requestKey,request))return;
        button.disabled=true;replyField.readOnly=true;if(useDraft)useDraft.disabled=true;$('reply-progress').textContent='댓글을 저장하고 있습니다…';
        try{await api('/api/resolution-public-reply',request);write(draftKey,'');write(requestKey,null);await refresh();renderDetail(id);tell('고객 문의에 답변을 등록했습니다. 고객 화면의 같은 문의에서 확인할 수 있습니다.');}
        catch(error){$('reply-progress').textContent=error.message+' 입력은 보존했습니다. 같은 내용으로 재확인할 수 있습니다.';button.disabled=false;replyField.readOnly=false;}
      };
    }
  };
  document.querySelector('main > footer span').textContent='기존 시안 보존 · 고객 접수와 댓글은 서버에 저장';
  $('add-open').hidden=window.VOC_STAFF_SESSION;
  $('add-open').textContent='화면용 가상 문의 추가';
  document.querySelector('#add-dialog .form-hint').textContent='이 추가 기능은 기존 화면 시험용으로 유지됩니다. AI 접수와 고객 답변 시험은 고객 페이지에서 새 문의를 접수해 주세요.';
  refresh(true);setInterval(()=>refresh(),4000);
}
