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
function investigationSummaryHtml(record){
  const previous=!!(record.source_change||record.source_unavailable||record.revision_pending);
  const checks=(Array.isArray(record.completion_check)?record.completion_check:[])
    .filter(check=>check&&check.role!=='BACKGROUND'&&check.assessment!=='BACKGROUND'&&typeof check.finding==='string'&&check.finding.trim());
  const products=Array.isArray(record.product_answers)?record.product_answers:[];
  const results=checks.length?checks.map(check=>({text:check.finding,status:check.status})):
    products.filter(answer=>typeof answer.answer==='string'&&answer.answer.trim()).map(answer=>({text:answer.answer,status:'CONFIRMED'}));
  const seen=new Set(),items=results.filter(result=>{const key=result.status+'\n'+result.text;if(seen.has(key))return false;seen.add(key);return true;});
  const labels={CONFIRMED:'확인한 내용',UNCONFIRMED:'추가 확인 필요',WAITING_TEAM:'담당자 확인 필요',RESULT_UNKNOWN:'결과 확인 필요'};
  const source=checks.some(check=>check.origin==='NEWLY_GENERATED_SYNTHETIC_OPERATIONS')?'가상 자료를 기준으로 확인한 결과입니다.':
    ['CODEX_EXEC_CHATGPT','CODEX_APP_SERVER_INVESTIGATION'].includes(record.model_mode)?'실제 AI 호출 · 조회 대상은 가상 자료입니다.':
    record.model_mode==='OPENAI_RESPONSES_API'?'서버용 AI 연결 · 조회 대상은 가상 자료입니다.':'저장된 조사 결과입니다.';
  const headline=record.status==='PRODUCT_ANSWERED'?'공식 상품 사양을 확인했습니다.':record.headline||'아직 확인된 조사 결과가 없습니다.';
  return '<section class="investigation-summary" aria-label="조사 결과 요약"><h2>조사로 확인한 내용</h2>'+
    '<p class="ai-text">'+esc(headline)+'</p>'+
    (previous?'<p class="hint">이전 문의 기준으로 저장된 결과입니다. 변경된 원문과 다시 확인해야 합니다.</p>':'')+
    (items.length?'<ul class="evidence-list">'+items.map(result=>'<li><strong class="result-label">'+esc(previous?'이전 조사 기록':labels[result.status]||'저장된 조사 내용')+'</strong><p>'+esc(result.text)+'</p></li>').join('')+'</ul>':'')+
    '<p class="source-line">'+esc(source)+'</p></section>';
}
function investigationEvidenceHtml(record){
  const history=Array.isArray(record.history)?record.history:[],lifecycle=Array.isArray(record.lifecycle_history)?record.lifecycle_history:[];
  const checks=(Array.isArray(record.completion_check)?record.completion_check:[]).filter(check=>Array.isArray(check.evidence)&&check.evidence.length);
  const products=Array.isArray(record.product_answers)?record.product_answers:[];
  const actions={RECORD_RESULT:'결과 기록 대조',CLOSE_RESOLVED:'해결 마감',CLOSE_UNRESOLVED:'미해결 마감',WITHDRAW:'철회 마감',REOPEN:'같은 문의 다시 열기',STOP:'처리 중지',RESUME:'처리 재개'};
  return '<details class="investigation-evidence"><summary>근거·처리 이력</summary>'+
    '<p class="hint">조사 당시의 출처·식별값·검증 원문과 처리 시점을 그대로 보존한 기록입니다.</p>'+
    (checks.length?'<h3>현재 판단에 연결된 근거</h3>'+checks.map(check=>'<p>'+esc(check.id||'확인 항목')+' · '+esc(check.finding)+'</p><pre class="audit-raw">'+esc(JSON.stringify(check.evidence,null,2))+'</pre>').join(''):'')+
    (products.length?'<h3>상품 답변의 출처</h3>'+products.map(answer=>'<p>'+esc(answer.answer)+'</p><p class="source-line">'+esc(answer.document)+' · '+esc(answer.version)+' · '+esc(answer.reference)+'</p>').join(''):'')+
    '<h3>처리 이력과 확인 시점</h3>'+(history.length||lifecycle.length?'<ul>'+history.map(entry=>'<li><small>'+esc(entry.at)+'</small><pre class="audit-raw">'+esc(entry.text)+'</pre></li>').join('')+lifecycle.map(entry=>'<li><small>'+esc(entry.at)+'</small><p>'+esc((actions[entry.action]||entry.action)+' · '+entry.reason)+'</p></li>').join('')+'</ul>':'<p class="quiet">저장된 처리 이력이 없습니다.</p>')+'</details>';
}
function customerReplyDraft(record){
  if(record.draft_edit&&!record.draft_edit.stale&&Number(record.draft_edit.version)>0&&typeof record.draft_edit.text==='string')return record.draft_edit.text;
  if(typeof record.customer_reply_draft==='string'&&record.customer_reply_draft.trim())return record.customer_reply_draft;
  return typeof record.draft_edit?.text==='string'?record.draft_edit.text:'';
}
function publicReplyBlockReason(record){
  if(record.order_evidence_changed)return '재고 또는 배송 정보가 바뀌었습니다. 최신 주문 정보를 확인한 뒤 답변을 검토해 주세요.';
  return record.public_reply_block_reason||'현재 담당 권한 또는 진행 상태에서는 고객 답변을 등록할 수 없습니다.';
}
function isSalesforceReply(record){return record.source==='salesforce';}
function salesforceReplyConfirmed(record,request){
  const delivery=record.public_reply_delivery,receipt=record.salesforce_receipt;
  const caseId=record.salesforce_case_id||record.salesforce_id||record.crm_source?.Id;
  return !!(isSalesforceReply(record)&&delivery?.state==='CONFIRMED'&&delivery.salesforce_verified===true&&caseId&&
    receipt?.registered===true&&receipt.published===true&&receipt.result_recorded===true&&receipt.case_id===caseId&&
    typeof receipt.request_id==='string'&&receipt.request_id&&typeof receipt.body==='string'&&receipt.body&&
    (!request||(receipt.request_id===request.id&&receipt.body===request.body))&&
    (record.public_replies||[]).some(reply=>reply.id===receipt.request_id&&reply.body===receipt.body));
}
function customerInquiryLinkHtml(record){
  if(typeof record.customer_case_url!=='string'||!record.customer_case_url)return '';
  try{
    const url=new URL(record.customer_case_url);
    if(!['http:','https:'].includes(url.protocol)||url.username||url.password)return '';
    return '<p><a href="'+esc(url.href)+'" target="_blank" rel="noopener noreferrer">같은 고객 문의 보기</a></p>';
  }catch(_error){return '';}
}
function publicReplyStatusHtml(record,request){
  if(!isSalesforceReply(record))return '';
  return '<p class="hint" role="status">'+(salesforceReplyConfirmed(record,request)
    ?'Salesforce 원래 문의에 답변 등록을 확인했습니다.'
    :'Salesforce 원래 문의의 답변 등록은 아직 확인되지 않았습니다.')+'</p>';
}
function localDraft(record,key){
  const stored=read(key,null);
  const text=typeof stored==='string'?stored:stored?.text;
  const stale=!!(text&&record.reply_basis&&(record.order_evidence_changed||stored?.basis!==record.reply_basis));
  return {text:stale?null:text,previous:stale?text:''};
}
function rememberDraft(record,key,text){
  // Keep the previous input when the current draft is cleared or edited.
  const stored=read(key,null);
  if(record.reply_basis){
    const previous=localDraft(record,key).previous||stored?.previous||'';
    return write(key,{text,basis:record.reply_basis,previous});
  }
  return write(key,text);
}
function previousDraftHtml(label,text){
  return text?'<details><summary>'+esc(label)+'</summary><p class="hint">이전 확인 결과를 참고한 문장입니다.</p>'+
    '<p class="quote" style="white-space:pre-wrap">'+esc(text)+'</p></details>':'';
}
function customerReplyFormHtml(record,draftKey){
  const local=localDraft(record,draftKey);
  const previous=previousDraftHtml('이전 답변 입력 보기',local.previous||read(draftKey,null)?.previous);
  const status=record.can_recheck_order_evidence?'<button type="button" id="recheck-order-evidence">최신 재고·배송 다시 확인</button><p id="order-evidence-progress" role="status"></p>':'';
  if(!record.can_public_reply)return '<p class="hint" role="status">'+esc(publicReplyBlockReason(record))+'</p>'+status+previous;
  const suggested=customerReplyDraft(record),text=local.text??(suggested.length<=2000?suggested:'');
  return '<form id="public-reply-form"><label for="public-reply">고객용 안내 초안 · 검토·수정</label>'+
    '<textarea id="public-reply" required maxlength="2000" rows="7" aria-describedby="public-reply-help reply-progress">'+esc(text)+'</textarea>'+
    (suggested&&suggested.length<=2000?'<button type="button" id="use-reply-draft">고객용 초안 불러오기</button>':'')+
    '<p class="hint" id="public-reply-help">'+(suggested?'고객에게 보여도 되는 내용인지 검토·수정한 뒤 등록해 주세요.':'고객용 초안이 없습니다. 확인된 내용으로 직접 입력해 주세요.')+
    (suggested.length>2000?' 초안이 2,000자를 넘으므로 고객에게 안내할 내용을 직접 작성해 주세요.':'')+
    ' 같은 문의에 공개됩니다. 답변 등록은 전체 문의 종결과 별개입니다.</p>'+
    '<button class="primary" type="submit">고객 문의에 답변 등록</button><p id="reply-progress" role="status"></p></form>'+previous;
}
function staffTaskHtml(record){
  if(record.source_unavailable&&!record.completion?.case_stopped)return '<p class="staff-task-text">현재 승인 범위에서 원래 문의를 확인하지 못했습니다. 원본 연결을 확인할 때까지 조치를 진행하지 않습니다.</p>';
  if(record.source_change&&!record.completion?.case_stopped)return '<p class="staff-task-text">'+esc(record.can_correct_order?'새로 수신한 변경과 현재 주문 원본을 대조한 뒤 정정 사유를 남겨 재개해 주세요.':'변경된 고객·담당 또는 원본 연결을 먼저 확인해 주세요. 이전 결과를 현재 문의의 답변으로 사용하지 않습니다.')+'</p>';
  if((record.case_state||'').startsWith('CLOSED_'))return '<p class="staff-task-text">문의 마감 기록을 보존하고 있습니다. 추가 확인이 필요하면 같은 문의를 다시 열어 주세요.</p>';
  if(record.completion?.case_stopped)return '<p class="staff-task-text">문의 처리가 중지됐습니다. 현재 기록과 권한을 확인한 뒤 재개해 주세요.</p>';
  const task=record.staff_task;
  const review=task?.review;
  if(!review?.check){
    const instruction=task?.body||(record.status==='INVESTIGATING'
      ?'원문과 근거를 확인하고 있습니다.'
      :record.can_public_reply?'고객용 안내 초안을 검토·수정한 뒤 같은 문의에 답변을 등록해 주세요.'
        :publicReplyBlockReason(record));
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
  if((record.case_state||'').startsWith('CLOSED_')||record.completion?.case_stopped||record.status!=='WAITING_TEAM'||record.staff_task?.state!=='WAITING'||!Array.isArray(record.product_references))return '';
  const references=record.product_references;
  return '<section class="product-source"><h3>독립 상품팀 원본</h3>'+(references.length?references.map((source,index)=>
    '<form data-product-reference data-reference-index="'+index+'"><h3>'+esc(source.attribute)+'</h3><p>'+esc(source.answer)+'</p>'+
    '<dl class="staff-task-facts"><div><dt>적용 기준</dt><dd>'+esc(source.basis)+'</dd></div>'+
    '<div><dt>원본 문서</dt><dd>'+esc(source.document)+'</dd></div><div><dt>버전·참조</dt><dd>'+esc(source.version)+' · '+esc(source.reference)+'</dd></div></dl>'+
    '<button class="primary" type="submit">이 원본 확인 및 문의 재개</button><p role="status"></p></form>').join(''):
    '<p class="hint">현재 일치하는 독립 원본이 없습니다. 상품팀의 원본 확인을 기다립니다.</p>')+'</section>';
}
function draftEditorHtml(record,key){
  const draft=record.draft_edit,storageKey='draft-edit:'+key;
  const local=localDraft(record,storageKey);
  const previous=previousDraftHtml('작성 중이던 초안 보기',local.previous||read(storageKey,null)?.previous)+
    previousDraftHtml('이전에 저장한 초안 보기',record.reply_basis&&draft?.stale?draft.history?.at(-1)?.text:'');
  if(!draft?.editable)return previous;
  const text=local.text??draft.text;
  return '<form id="draft-edit-form"><label for="draft-edit-text">안내 초안 · 버전 '+esc(draft.version)+'</label>'+
    '<textarea id="draft-edit-text" name="text" required maxlength="2000" rows="6">'+esc(text)+'</textarea>'+
    '<p class="hint">수정본을 버전으로 저장합니다. 고객에게 공개하거나 발송하지 않습니다.</p>'+
    '<button class="primary" type="submit">초안 저장</button><p role="status"></p></form>'+previous;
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
function revisionHtml(record){
  const changed=record.original_description&&record.original_description!==record.description;
  const source=record.source_change;
  const labels={ORDER_CHANGED:'주문 대상 확인 필요',BODY_CHANGED:'최신 문의로 조사 재개 대기',CUSTOMER_LINK_CHANGED:'고객 연결 확인 필요',OWNER_CHANGED:'담당 연결 확인 필요',SOURCE_CONFLICT:'같은 시각의 서로 다른 원본 확인 필요'};
  return (changed?'<section><h2>변경 후 현재 문의</h2><blockquote class="quote">'+esc(record.description)+'</blockquote><p class="hint">처음 접수한 원문과 변경 전 결과는 보존합니다.</p></section>':'')+
    (source?'<section><h2>새로 수신한 문의 변경</h2><p>'+esc(labels[source.reason]||'현재 원본 확인 필요')+'</p><p class="quote">'+esc(source.description)+'</p><p class="source-line">'+esc(source.at)+' · 변경된 주문 '+esc(source.order_id||'미연결')+'</p></section>':'')+
    ((record.request_revisions||[]).length?'<details><summary>원문 변경·주문 정정 이력</summary><ul>'+record.request_revisions.map(r=>'<li>'+esc(r.at)+' · '+esc(r.kind==='ORDER_CORRECTED'?'주문 대상 정정':'문의 변경 반영')+' · '+esc(r.from_order||'미연결')+' → '+esc(r.to_order||'미연결')+'<p>'+esc(r.reason)+'</p><small>이전 담당 · '+esc(r.prior_owner||'기록 확인')+' · '+esc(({READY:'답변 준비',WAITING_TEAM:'담당자 검토 대기',RESULT_UNKNOWN:'당시 결과 확인 필요',HELD:'확인 대기'})[r.prior_status]||'보존된 이전 진행')+(r.prior_effect==='ACCEPTED_VERIFIED'?' · 이전 주문 수신은 독립 조회로 확인':'')+'</small></li>').join('')+'</ul></details>':'');
}
function correctionFormHtml(record,key){
  if(!record.can_correct_order)return '';
  const draft=read('order-correction-draft:'+key,{order_id:'',reason:''})||{};
  return '<form id="order-correction-form"><h3>주문 대상 정정 후 재개</h3><label for="corrected-order">현재 고객의 주문 원본</label><select id="corrected-order" name="order_id" required><option value="">주문을 선택하세요</option>'+
    (record.order_targets||[]).map(o=>'<option value="'+esc(o.id)+'"'+(draft.order_id===o.id?' selected':'')+'>'+esc([o.id,o.item,o.size,o.store].filter(Boolean).join(' · '))+'</option>').join('')+
    '</select><label for="order-correction-reason">정정 사유와 확인한 근거</label><textarea id="order-correction-reason" name="reason" maxlength="600" rows="3" required>'+esc(draft.reason||'')+'</textarea>'+
    '<p class="hint">현재 소유권과 이전 조치 결과를 확인합니다. 원문·이전 결과·공개 답변을 보존하고 같은 문의를 재조사합니다.</p><button type="submit">이 주문으로 정정하고 재개</button><p role="status"></p></form>';
}
function engineProgressHtml(record){
  const e=record.engine;if(!e)return '';
  return '<section><h2>주문·결제 처리 연결</h2><p>'+esc(record.source_change||record.source_unavailable?'변경 전 주문·결제 처리 근거입니다.':(record.case_state||'').startsWith('CLOSED_')?'마감 전에 확인한 주문·결제 처리 근거입니다.':e.headline||'저장된 처리 결과를 확인해 주세요.')+'</p>'+
    '<p class="source-line">'+esc(e.workflow_id||'')+' · '+(e.decision_provider==='CODE_RULES'?'코드 규칙 처리 · 실제 AI 호출 없음':'저장된 처리 기록')+'</p>'+
    '<ul>'+(e.works||[]).map(w=>'<li>'+esc(({ORDER_OPERATIONS:'주문팀',PAYMENT_OPERATIONS:'결제팀'})[w.assigned_team]||w.team||'담당 업무')+' · '+esc(({NEXT_ACTION_RECORDED:'현재 처리 결과 기록',PAYMENT_COMPARISON_VERIFIED:'결제 원본 대조 확인',WAITING_HUMAN_REVIEW:'담당자 확인 대기'})[w.status]||'처리 상세에서 확인')+'</li>').join('')+'</ul>'+
    (e.can_open?'<button id="engine-open" type="button">기존 처리 상세 열기</button> <button id="engine-sync" type="button">처리 결과 다시 연결</button><p id="engine-progress" role="status"></p>':'')+'</section>';
}
function inquiryCompletionHtml(record){
  const c=record.completion;if(!c)return '';
  const labels={VERIFIED_RECORDED:'저장된 근거에서 확인',UNCONFIRMED:'확인 필요',RECORDED:'등록 기록 있음',NOT_RECORDED:'기록 확인 필요',
    VERIFIED:'같은 결과 기록 확인',SALESFORCE_VERIFIED:'원래 Salesforce 문의의 답변·결과 등록 확인',LOCAL_ONLY:'로컬 기록만 확인',PENDING:'남은 확인 있음',NO_PENDING_RECORDED:'기록된 대기 작업 없음'};
  return '<section><h2>문의 마무리 확인</h2><dl class="staff-task-facts">'+[
    ['문제 확인',c.problem],['안내 기록',c.customer_delivery],['결과 기록',c.result_record],['남은 작업',c.external_work]
  ].map(([label,state])=>'<div><dt>'+label+'</dt><dd>'+esc(labels[state]||state)+'</dd></div>').join('')+
    '</dl><p class="hint">각 확인 결과는 별개입니다. 안내 기록만으로 문의가 해결되거나 마감되지는 않습니다.</p>'+
    (c.record_system==='SYNTHETIC_CRM'?'<p class="hint">가상 문의시스템의 기록입니다. 실제 Salesforce 반영은 수행하지 않았습니다.</p>':'')+
    (record.can_recover?'<button id="recover-investigation" type="button">중단 조사 재개</button><p id="recovery-progress" role="status"></p>':'')+'</section>';
}
function lifecycleFormHtml(record){
  if(!record.can_lifecycle||!record.completion)return '';
  const closed=(record.case_state||'').startsWith('CLOSED_');
  const actions=closed?[['REOPEN','같은 문의 다시 열기']]:[
    ['RECORD_RESULT','확인한 결과 기록 및 대조'],['CLOSE_RESOLVED','해결 마감'],['CLOSE_UNRESOLVED','미해결 사유와 담당을 남기고 마감'],
    ['WITHDRAW','철회 기록'],[record.completion.case_stopped?'RESUME':'STOP',record.completion.case_stopped?'문의 처리 재개 허용':'문의 처리 중지']];
  return '<form id="lifecycle-form"><label for="lifecycle-action">문의 상태 처리</label><select id="lifecycle-action" name="action" required><option value="">처리를 선택하세요</option>'+
    actions.map(([value,label])=>'<option value="'+value+'"'+(value==='CLOSE_RESOLVED'&&!record.completion.can_close_resolved?' disabled':'')+'>'+label+'</option>').join('')+
    '</select><label for="lifecycle-reason">처리 사유와 남은 확인 담당</label><textarea id="lifecycle-reason" name="reason" rows="3" maxlength="600" required></textarea>'+
    '<p class="hint">문의 마감은 외부 작업의 취소가 아닙니다. 남은 확인 책임과 기존 기록을 유지합니다.</p><button type="submit">문의 상태 등록</button><p role="status"></p></form>';
}
function relatedInquiriesHtml(record){
  return record.order_id?'<section><h2>같은 주문의 문의</h2><button id="related-read" type="button">관련 문의 확인</button><div id="related-results" role="status"></div></section>':'';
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
function presentationPreview(data,previousIds){
  const preview=JSON.parse(JSON.stringify(data));
  function readOnly(value){if(!value||typeof value!=='object')return;for(const [key,item] of Object.entries(value)){if(key.startsWith('can_'))value[key]=false;else readOnly(item);}}
  // display_subject is the server's timesale-only display projection, including pending AI rows.
  preview.cases=(preview.cases||[]).filter(row=>previousIds?!previousIds.has(row.case_identity):!Object.hasOwn(row,'display_subject')&&!row.timesale_display);
  for(const row of preview.cases){readOnly(row);row.presentation_read_only=true;}
  preview.crm_intake=false;preview.presentation_preview=true;
  if(preview.salesforce_catalog)preview.salesforce_catalog.presentation_preview=true;
  preview.timesale_demo={...preview.timesale_demo,phase:'PREPARING',urgent:false,received_count:0,confirmed_count:0,auto_start_enabled:false};
  return preview;
}
if(window.VOC_TOKEN) {
  const baselineDetail=renderDetail,baselineLoad=loadRows,baselineRenderRows=renderRows;
  let catalogInfo=null;
  let connectedRows=[],teamUrls={},viewerAccount='',viewerTeam='',busy=false;
  const publicRepliesInFlight=new Set();
  const statuses={RECEIVED:'접수',INVESTIGATING:'조사 중',READY:'답변 준비',WAITING_TEAM:'담당자 응답 대기',WAITING_STORE:'담당자 응답 대기',WAITING_APPROVAL:'담당자 응답 대기',WAITING_CUSTOMER:'고객 정보 대기',WAITING_EXTERNAL:'외부 확인 대기',HELD:'확인 필요',RESULT_UNKNOWN:'결과 확인 필요',COMPLETED:'처리 완료',GUIDED:'안내 기록',CATALOG_ONLY:'업무 미연결',GUIDANCE_SENT:'가상 안내 수신 확인',PRODUCT_ANSWERED:'상품 근거 확인'};
  const stateOf=r=>(r.revision_pending?(r.completion?.case_stopped?'처리 중지 · 변경 확인 대기':'변경 확인 필요'):{CLOSED_RESOLVED:'해결 마감',CLOSED_UNRESOLVED:'미해결 마감',CLOSED_WITHDRAWN:'철회 마감'}[r.case_state]||(r.completion?.case_stopped?'처리 중지':r.timesale_display?.label||statuses[r.status]||r.status));
  const originalLoad=()=>{window.VOC_CATALOG_READY=true;window.VOC_CATALOG_ERROR=false;baselineLoad();rows.forEach(r=>r.catalogSource='demo');rows.push(...connectedRows.map(r=>({id:r.case_identity,displayId:r.case_number||r.case_identity,assignedToMe:r.assigned_to_me===true,title:r.display_subject||r.subject,original:r.description,team:r.owner,state:stateOf(r),priority:r.priority||'보통',source:r.source==='salesforce'?'Salesforce':'로컬 문의',catalogSource:r.source||'local',createdAt:r.received_at,origin:'connected',next:(r.salesforce_status?'Salesforce '+r.salesforce_status+' · ':'')+(r.headline||'담당 권한 확인 필요'),server:r})));};
  renderRows=function(){baselineRenderRows();
    const source=$('catalog-source');if(!source||source.closest('label').hidden)return;
    const counts={salesforce:0,local:0,demo:0};rows.forEach(r=>counts[r.catalogSource]++);
    $('data-count').textContent=(catalogInfo?.presentation_preview?'기존 Salesforce '+counts.salesforce+'건':(catalogInfo?'Salesforce 전체 ':'Salesforce 연결 ')+(catalogInfo&&!catalogInfo.last_success_at?'미확인 (기존 연결 '+counts.salesforce+'건)':(catalogInfo?catalogInfo.count:counts.salesforce)+'건'))+' · 로컬 '+counts.local+'건 · 보존한 시안 '+counts.demo+'건 · 표시 합계 '+rows.length+'건';
    const work=rows.filter(r=>r.catalogSource!=='demo');
    const metrics=[['전체 문의',work.length],['내 배정',work.filter(r=>r.assignedToMe).length],['팀 미배정',work.filter(r=>r.team==='미배정').length],['업무 미연결',work.filter(r=>r.server?.catalog_only).length]];
    const received=window.VocTimesaleWorkspace?.receivedCount?.();if(typeof received==='number')metrics.push(['신규 접수',received]);
    $('metrics').innerHTML=metrics.map(([label,n])=>'<div class="metric"><span>'+esc(label)+'</span><strong>'+n+'<small>건</small></strong></div>').join('');
    $('filter-description').textContent=({work:'업무 문의',salesforce:'Salesforce 원문 목록',local:'기존 로컬 문의',demo:'보존한 가상 시안'}[source.value]||'모든 출처')+' · '+[filters().team,filters().state,filters().priority,filters().q].filter(Boolean).join(' · ');
    const heading=$('queue-heading');if(heading)heading.textContent=source.value==='demo'?'보존한 시안':(filters().team?filters().team+' 문의':'전체 VOC 목록');
    updateQueueViews();
  };
  function catalogControls(data){
    catalogInfo=data.salesforce_catalog||null;
    const runtime=$('runtime-status');if(runtime){runtime.hidden=!data.runtime;if(data.runtime)runtime.textContent='실제 AI · 자동 접수·분류·담당 팀 배정·조사 연결 · '+(data.runtime.automatic_intake?.health||'실행 상태 확인 중')+' · 고객 발송·거래 조치 미실행';}
    if(data.default_source){window.VOC_LIST_DEFAULTS={source:data.default_source,team:data.default_team||''};viewerTeam=data.default_team||'';}
    const source=$('catalog-source'),label=$('catalog-source-label'),status=$('catalog-status');
    if(!source||!label||!status)return;
    label.hidden=false;if(!source.dataset)source.dataset={};
    const sfOption=[...source.options].find(option=>option.value==='salesforce');if(sfOption)sfOption.textContent=catalogInfo?'Salesforce 전체':'Salesforce 연결 문의';
    if(!source.dataset.default){source.dataset.default=data.default_source||(catalogInfo?'salesforce':'local');source.value=new URLSearchParams(location.hash.split('?')[1]||'').get('source')||source.dataset.default;source.onchange=updateFilters;}
    status.hidden=!catalogInfo;if(!catalogInfo)return;
    if(catalogInfo.presentation_preview){status.textContent='기존 문의의 저장된 조회 결과 · 새 시연 준비 중에도 원문과 조사 결과를 확인할 수 있습니다.';return;}
    const states={CURRENT:'전체 조회 성공',STALE:'오래된 보관 목록',LOADING:'전체 목록 조회 중',FAILED:'전체 목록 조회 실패'};
    status.textContent='Salesforce · '+states[catalogInfo.state]+' · 마지막 성공 '+(catalogInfo.last_success_at?new Date(catalogInfo.last_success_at).toLocaleString('ko-KR',{timeZone:'Asia/Seoul'}):'없음')+(catalogInfo.refreshing?' · 갱신 중':'')+(catalogInfo.error?' · '+catalogInfo.error:'')+' · 표시 전용, 자동 조사 없음';
  }

  function updateQueueViews(){
    const panel=$('queue-views');if(!panel||!window.VOC_LIST_DEFAULTS)return;
    panel.hidden=false;
    const views=[...(viewerTeam?[['mine','내 팀 문의',viewerTeam,'']]:[]),['all','전체 문의','',''],['unassigned','팀 미배정','미배정',''],['unlinked','업무 미연결','','업무 미연결']];
    const f=filters();panel.innerHTML=views.map(([id,label,team,state])=>'<button type="button" data-queue-view="'+id+'" aria-pressed="'+(f.source==='work'&&f.team===team&&f.state===state)+'">'+label+'</button>').join('');
    for(const button of panel.querySelectorAll('[data-queue-view]'))button.onclick=()=>{
      const view=views.find(v=>v[0]===button.dataset.queueView);restoreFilters('#list?source=work&team='+encodeURIComponent(view[2])+'&state='+encodeURIComponent(view[3]));updateFilters();
    };
  }

  loadRows=originalLoad;
  async function api(route,body){const response=await fetch(route,{method:body?'POST':'GET',headers:body?{'Content-Type':'application/json','X-VOC-Token':window.VOC_TOKEN}:{},body:body?JSON.stringify(body):undefined});const result=await response.json().catch(()=>null);if(!response.ok)throw Object.assign(Error(result?.error||'로그인 또는 문의 상태를 확인해 주세요.'),{status:response.status,code:result?.code});return result;}
  function fillFilters(){for(const [id,values,label] of [['team',[...rows.map(r=>r.team),...(viewerTeam?[viewerTeam]:[])],'모든 팀'],['state',rows.map(r=>r.state),'모든 상태']]){const selected=$(id).value;$(id).innerHTML=options([...new Set(values)],label);if([...$(id).options].some(o=>o.value===selected))$(id).value=selected;}}
  function applyConsole(data,id){
    catalogControls(data);window.VocTimesaleWorkspace?.sync(data.timesale_demo);connectedRows=data.cases;originalLoad();fillFilters();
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
  function showSnapshot(data,initial){
    if(typeof data.request_token==='string'&&/^[a-f0-9]{32}$/.test(data.request_token))window.VOC_TOKEN=data.request_token;teamUrls=data.preview_team_urls||{};viewerAccount=data.viewer_account||'';importControls(data);catalogControls(data);window.VocTimesaleWorkspace?.sync(data.timesale_demo);const changed=JSON.stringify(data.cases)!==JSON.stringify(connectedRows);if(!initial&&!changed)return;connectedRows=data.cases;originalLoad();fillFilters();
      document.querySelector('.notice').textContent=window.VOC_STAFF_SESSION
        ?'로그인 · '+data.author+' · '+data.team+(data.viewer_role&&data.viewer_role!=='STAFF'?' · '+data.role_label:'')
        :data.timesale_demo?'로컬 가상 업무 시연 · '+data.team:'가상 문의 시험 · '+data.author+' / 서버가 담당 권한을 확인합니다. 기존 시안 기록과 새 접수 기록을 함께 표시합니다.';
      $('role').setAttribute('aria-label',window.VOC_STAFF_SESSION?'내 소속 팀':'연결된 담당 팀');$('role').disabled=true;$('role').innerHTML=options([data.team]);$('role').closest('label').firstChild.textContent=window.VOC_STAFF_SESSION?'내 소속 팀 ':'연결된 담당 팀 ';
      if(initial)route();else if(!$('list-view').hidden)renderRows();else if(changed&&location.hash.startsWith('#case/')){
        const id=decodeURIComponent(location.hash.slice(6));
        const detail=$('detail-view'),latest=connectedRows.find(r=>r.case_identity===id);
        const evidenceChanged=detail.replyBasis && (!latest||
          String(!!latest.order_evidence_changed)!==detail.orderEvidenceChanged||
          latest.reply_basis!==detail.replyBasis);
        const fields=[...detail.querySelectorAll('input,textarea,select')];
        const edited=field=>field.tagName==='SELECT'?
          field.selectedIndex!==Math.max(0,[...field.options].findIndex(option=>option.defaultSelected)):
          ['checkbox','radio'].includes(field.type)?field.checked!==field.defaultChecked:field.value!==field.defaultValue;
        if(evidenceChanged&&!fields.some(field=>!field.closest('#public-reply-form,#draft-edit-form')&&edited(field))){
          renderDetail(id);
          return;
        }
        if(evidenceChanged){
          for(const form of detail.querySelectorAll('#public-reply-form,#draft-edit-form')){
            form.querySelector('button[type="submit"]').disabled=true;
            form.querySelector('[role="status"]').textContent=publicReplyBlockReason({order_evidence_changed:true});
          }
        }
        if(!fields.some(edited))renderDetail(id);
        else $('live-refresh').textContent='새 진행 확인 · 작성 중인 입력 보존';
      }
  }
  function preparationStatus(message){const node=$('presentation-preparation-status');if(node){node.hidden=!message;node.textContent=message;}}
  async function visibleBeforePreparation(){
    if(typeof window.requestAnimationFrame!=='function')return;
    await new Promise(resolve=>window.requestAnimationFrame(resolve));
    const root=document.documentElement;if(!root?.hidden)return;
    await new Promise((resolve,reject)=>{
      const observer=new MutationObserver(()=>{if(!root.hidden){observer.disconnect();clearTimeout(timeout);resolve();}});
      const timeout=setTimeout(()=>{observer.disconnect();reject(Error('로그인 상태를 확인하지 못했습니다. 새 시연을 시작하지 않았습니다.'));},5000);
      observer.observe(root,{attributes:true,attributeFilter:['hidden']});
    });
  }
  async function refresh(initial=false){
    if(window.VocTimesaleWorkspace?.loginOnly?.()){
      window.VocTimesaleWorkspace.route();
      try{await visibleBeforePreparation();await window.VocTimesaleWorkspace.prepareLogin?.();}catch(error){tell(error.message);}
      return;
    }
    if(busy)return;busy=true;
    let preview=false;
    try{
      let data=await api('/api/console');
      if(window.VocTimesaleWorkspace?.needsReplay?.(data.timesale_demo)){
        preview=true;preparationStatus('기존 문의를 먼저 표시했습니다. 새 시연을 준비하는 동안 원문과 조사 결과를 확인하실 수 있습니다.');
        const previousIds=await window.VocTimesaleWorkspace.replayCaseIds?.(data.timesale_demo);
        showSnapshot(presentationPreview(data,previousIds),initial);await visibleBeforePreparation();
      }
      if(await window.VocTimesaleWorkspace?.prepare?.(data.timesale_demo))data=await api('/api/console');
      if(preview&&location.hash.startsWith('#case/')){
        const selected=decodeURIComponent(location.hash.slice(6));
        if(!data.cases.some(row=>row.case_identity===selected))window.history?.replaceState(null,'',location.pathname+'#list');
      }
      showSnapshot(data,initial);preparationStatus('');
    }catch(error){
      if(preview)preparationStatus('새 시연 준비 결과를 확인하지 못했습니다. 기존 문의는 유지했으며 자동으로 다시 시작하지 않습니다.');
      if(!window.VOC_CATALOG_READY){window.VOC_CATALOG_ERROR=true;renderRows();}tell('연결 갱신 실패: '+error.message);
    }finally{busy=false;}
  }
  renderDetail=function(id){
    const r=connectedRows.find(r=>r.case_identity===id);if(!r){baselineDetail(id);return;}
    const container=$('detail-view'),back='<a class="back" href="'+esc(lastList)+'">‹ 전체 목록으로</a>';
    container.replyBasis=r.reply_basis||'';
    container.orderEvidenceChanged=String(!!r.order_evidence_changed);
    if(!r.accessible){
      const teamUrl=teamUrls[r.owner],teamLink=typeof teamUrl==='string'&&/^http:\/\/127\.0\.0\.1:\d+\/$/.test(teamUrl)
        ?'<p><a href="'+esc(teamUrl+'#case/'+encodeURIComponent(id))+'">'+esc(r.owner)+' 가상 운영실에서 열기</a></p>':'';
      container.innerHTML=back+'<div class="denied"><h1>담당 팀의 상세 접근 권한이 필요합니다.</h1><p>'+esc(r.owner)+' · 원문과 답변은 서버에서 보호됩니다.</p>'+teamLink+'</div>';
      return;
    }
    if(r.catalog_only||r.original_only){
      const source=r.source==='salesforce'?'Salesforce · '+r.case_number:'로컬 문의 · '+id;
      const status=r.catalog_only?'미연결':stateOf(r);
      container.innerHTML=back+'<div class="detail-head"><div><p class="detail-id">'+esc(source)+'</p><h1 id="detail-title" tabindex="-1">'+esc(r.display_subject||r.subject)+'</h1><div class="detail-meta">'+(r.salesforce_status?'<span class="badge">Salesforce '+esc(r.salesforce_status)+'</span>':'')+'<span>내부 업무 · '+esc(status)+'</span><span>담당 팀 · '+esc(r.owner)+'</span>'+(r.assigned_staff?'<span>담당자 · '+esc(r.assigned_staff)+'</span>':'')+'</div></div><button id="live-refresh">최신 목록 확인</button></div><div class="detail-grid"><div class="reading"><section><h2>문의 원문</h2><blockquote class="quote">'+esc(r.description)+'</blockquote><p class="source-line">'+esc(source)+(r.salesforce_id?' · Case.Id · '+esc(r.salesforce_id):'')+'</p></section><section><h2>현재 연결 상태</h2><p>'+esc(r.catalog_only?r.headline:'원문은 모든 직원이 열람할 수 있습니다. 내부 협업 기록과 업무 처리는 기존 담당 권한을 따릅니다.')+'</p>'+(r.salesforce_status?'<p class="hint">Salesforce 상태는 원본 시스템의 값입니다. 우리 내부 업무의 처리 완료를 뜻하지 않습니다.</p>':'')+'</section></div><div class="detail-side"><section class="action-card"><h2>'+ (r.catalog_only?'표시를 위한 읽기 연결':'문의 원문 열람')+'</h2><p>'+ (r.catalog_only?'이 목록 조회는 문의 접수·AI 조사·댓글·메일·종결을 실행하지 않습니다.':'이 문의의 답변·배정·업무 처리는 담당 권한이 있는 직원이 진행합니다.')+'</p>'+(r.salesforce_priority?'<p>Salesforce 우선순위 · '+esc(r.salesforce_priority)+'</p>':'')+'</section></div></div>';
      $('live-refresh').onclick=async()=>{await refresh();renderDetail(id);};return;
    }
    const ownStorageKey=(viewerAccount?viewerAccount+':':'')+id;
    const draftKey='public-draft:'+ownStorageKey,requestKey='public-request:'+ownStorageKey;
    const suggestedReply=customerReplyDraft(r);
    const replies=(r.public_replies||[]).map(reply=>'<article class="recorded"><strong>'+esc(reply.team)+' · '+esc(reply.author)+'</strong><p class="quote">'+esc(reply.body)+'</p><small>'+esc(new Date(reply.at).toLocaleString('ko-KR'))+'</small></article>').join('');
    const reports=r.staff_reports?.length?r.staff_reports:(r.staff_report?[r.staff_report]:[]);
    const internalReport=reports.length?'<section><h2>내부 협업 · 확인 결과</h2>'+reports.map(report=>'<article class="recorded"><strong>'+esc(report.team)+'</strong><p class="quote">'+esc(report.report)+'</p></article>').join('')+'<p class="hint">담당 팀이 재조사에 참고하는 내부 보고입니다.</p></section>':'';
    const internalForm=paymentDecisionHtml(r)+productReferenceHtml(r)+correctionFormHtml(r,ownStorageKey)+draftEditorHtml(r,ownStorageKey)+completionActionsHtml(r)+lifecycleFormHtml(r)+(r.can_team_report?'<form id="internal-report-form"><label for="internal-report">내부 확인 결과</label><textarea id="internal-report" required maxlength="600" rows="4"></textarea><p class="hint">같은 문의에 보고를 저장하고 재조사 가능 여부를 확인합니다.</p><button type="submit">내부 확인 결과 등록</button><p id="internal-report-progress" role="status"></p></form>':'');

    container.innerHTML=back+'<div class="detail-head"><div><p class="detail-id">'+esc(r.case_number||id)+(r.source==='salesforce'?' · Salesforce':' · 연결된 가상 문의')+'</p><h1 id="detail-title" tabindex="-1">'+esc(r.display_subject||r.subject)+'</h1><div class="detail-meta"><span class="badge">'+esc(stateOf(r))+'</span><span>'+esc(r.owner)+'</span><span>'+esc(r.salesforce_status?'Salesforce '+r.salesforce_status+' · 내부 업무 '+stateOf(r):'내부 업무 '+stateOf(r))+'</span><span>우선순위 '+esc(r.priority||'보통')+'</span></div></div><button id="live-refresh">최신 진행 확인</button></div><div class="detail-grid"><div class="reading"><section><h2>문의 원문</h2><blockquote class="quote">'+esc(r.original_description||r.description)+'</blockquote><p class="source-line">'+esc(r.source==='salesforce'?'Salesforce '+r.case_number+' · 처음 접수한 원문 보존':'고객 문의함과 같은 문의 번호 · 처음 접수한 원문 보존')+'</p></section>'+revisionHtml(r)+intakeClaimsHtml(r.intake_claims)+investigationSummaryHtml(r)+inquiryCompletionHtml(r)+engineProgressHtml(r)+relatedInquiriesHtml(r)+internalReport+collaborationPanel(r)+managementPanel(r)+'<section><h2>고객 답변 기록</h2>'+publicReplyStatusHtml(r,read(requestKey,null))+(replies||'<p class="quiet">저장된 답변이 없습니다.</p>')+customerInquiryLinkHtml(r)+'</section>'+investigationEvidenceHtml(r)+'</div><div class="detail-side"><section class="action-card"><p class="owner">담당 · '+esc(r.owner+(r.assigned_staff?' · '+r.assigned_staff:''))+'</p><h2>담당자가 해야 할 일</h2>'+staffTaskHtml(r)+internalForm+(r.can_request_order_reference?'<div><button type="button" id="request-order-reference">고객에게 주문번호 요청</button></div>':'')+(r.draft?'<details><summary>내부 검증 초안 원문</summary><p class="hint">내부 검증 기록입니다. 고객용 초안과 구분해 보존합니다.</p><p class="quote">'+esc(r.draft)+'</p></details>':'')+customerReplyFormHtml(r,draftKey)+'</section><p class="permission-note">이 화면은 가상 직원용 운영실입니다.</p></div></div>';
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
    if($('order-correction-form')){
      const form=$('order-correction-form'),button=form.querySelector('button'),progress=form.querySelector('[role=status]');
      const key='order-correction-request:'+ownStorageKey,draftKey='order-correction-draft:'+ownStorageKey;let busy=false;
      const preserve=()=>write(draftKey,{order_id:form.elements.order_id.value,reason:form.elements.reason.value});
      form.elements.order_id.onchange=preserve;form.elements.reason.oninput=preserve;
      form.onsubmit=async event=>{
        event.preventDefault();if(busy)return;const order_id=form.elements.order_id.value,reason=form.elements.reason.value.trim();if(!order_id||!reason)return;
        preserve();let request=read(key,null);
        if(request&&(request.order_id!==order_id||request.reason!==reason)){progress.textContent='이전 정정의 저장 결과를 먼저 확인해 주세요. 입력은 보존했습니다.';return;}
        request=request||{case_identity:id,id:crypto.randomUUID(),basis:r.completion.basis,order_id,reason};if(!write(key,request))return;
        busy=true;button.disabled=true;progress.textContent='현재 주문 원본과 이전 조치 결과를 확인하고 있습니다…';
        try{await api('/api/resolution-correct-order',request);write(key,null);write(draftKey,null);await reread(id);tell('이전 기록을 보존하고 정정한 주문으로 조사를 재개했습니다.');}
        catch(error){
          if(error.status){write(key,null);progress.textContent=error.message+' 입력은 보존했습니다.';}
          else try{const data=await api('/api/console');const current=data.cases.find(row=>row.case_identity===id);
            if(current?.correction_receipts?.some(row=>row.id===request.id)){write(key,null);write(draftKey,null);applyConsole(data,id);tell('저장된 정정 요청을 확인했습니다. 현재 조사 결과를 확인해 주세요.');}
            else progress.textContent='정정 결과를 확인하지 못했습니다. 저장된 진행부터 다시 확인해 주세요. 입력은 보존했습니다.';
          }catch{progress.textContent='현재 기록을 읽지 못했습니다. 자동으로 다시 제출하지 않습니다. 입력은 보존했습니다.';}
        }finally{busy=false;button.disabled=false;}
      };
    }
    if($('engine-open'))$('engine-open').onclick=async()=>{
      const button=$('engine-open');if(button.disabled)return;button.disabled=true;
      try{const result=await api('/api/resolution-engine-open',{case_identity:id});
        if(!/^http:\/\/127\.0\.0\.1:[0-9]+\/?$/.test(result.url))throw Error('확인된 로컬 처리 상세 주소가 아닙니다.');
        location.href=result.url;
      }catch(error){$('engine-progress').textContent=error.message;button.disabled=false;}
    };
    if($('engine-sync'))$('engine-sync').onclick=async()=>{
      const button=$('engine-sync');if(button.disabled)return;button.disabled=true;
      try{await api('/api/resolution-engine-sync',{case_identity:id});await reread(id);}
      catch(error){$('engine-progress').textContent=error.message;button.disabled=false;}
    };
    if($('recheck-order-evidence'))$('recheck-order-evidence').onclick=async()=>{
      const button=$('recheck-order-evidence'),progress=$('order-evidence-progress');
      if(button.disabled)return;
      button.disabled=true;
      try{
        const current=await api('/api/resolution-recheck-orders',{case_identity:id});
        await reread(id);
        tell(current.status==='READY'?'최신 재고·배송 정보를 확인했습니다. 새 초안을 검토해 주세요.':'주문 정보 확인을 담당 팀에 요청했습니다.');
      }catch(error){
        progress.textContent=error.message;
        button.disabled=false;
      }
    };
    if($('recover-investigation'))$('recover-investigation').onclick=async()=>{
      const button=$('recover-investigation'),progress=$('recovery-progress'),key='recovery-request:'+ownStorageKey;
      if(button.disabled)return;
      const request=read(key,null)||{case_identity:id,id:crypto.randomUUID(),basis:r.completion.basis};
      if(!write(key,request))return;button.disabled=true;progress.textContent='저장된 기록과 실행 상태를 확인하고 있습니다…';
      try{await api('/api/resolution-recover',request);write(key,null);await reread(id);tell('같은 문의의 조사를 재개했습니다.');}
      catch(error){
        if(error.status){write(key,null);progress.textContent=error.message;}
        else{try{await reread(id);tell('응답을 받지 못해 저장된 진행을 확인했습니다.');}catch{progress.textContent='복구 결과를 확인하지 못했습니다. 최신 진행부터 확인해 주세요.';}}
        button.disabled=false;
      }
    };
    if($('related-read'))$('related-read').onclick=async()=>{
      const button=$('related-read'),output=$('related-results');if(button.disabled)return;button.disabled=true;
      try{const result=await api('/api/resolution-related',{order_id:r.order_id});
        output.innerHTML='<ul>'+result.inquiries.map(row=>'<li><a href="#case/'+encodeURIComponent(row.case_identity)+'">'+esc(row.subject)+'</a> · '+esc(row.status)+'</li>').join('')+'</ul>';
      }catch(error){output.textContent=error.message;}finally{button.disabled=false;}
    };
    if($('lifecycle-form')){
      const form=$('lifecycle-form'),button=form.querySelector('button'),progress=form.querySelector('[role=status]');
      const key='lifecycle-request:'+ownStorageKey;let busy=false;
      form.onsubmit=async event=>{
        event.preventDefault();if(busy)return;
        const action=form.elements.action.value,reason=form.elements.reason.value.trim();if(!action||!reason)return;
        let request=read(key,null);
        if(request&&(request.action!==action||request.reason!==reason)){progress.textContent='이전 등록 결과를 먼저 확인해 주세요. 같은 내용으로 다시 확인할 수 있습니다.';return;}
        request=request||{case_identity:id,id:crypto.randomUUID(),action,basis:r.completion.basis,reason};
        if(!write(key,request))return;busy=true;button.disabled=true;progress.textContent='문의 상태를 기록하고 있습니다…';
        try{await api('/api/resolution-lifecycle',request);write(key,null);await reread(id);tell('문의 상태와 남은 확인을 기록했습니다.');}
        catch(error){
          if(error.status){write(key,null);progress.textContent=error.message;}
          else{try{const latest=await api('/api/console'),saved=latest.cases.find(row=>row.case_identity===id);
            if(saved?.lifecycle_history?.some(row=>row.id===request.id)){write(key,null);applyConsole(latest,id);tell('저장된 문의 처리 이력을 확인했습니다.');}
            else progress.textContent='저장된 진행을 조회했습니다. 같은 요청으로 다시 확인할 수 있습니다.';
          }catch{progress.textContent='등록 결과를 확인하지 못했습니다. 최신 진행부터 확인해 주세요.';}}
          busy=false;button.disabled=false;
        }
      };
    }
    if($('draft-edit-form')){
      const form=$('draft-edit-form'),field=$('draft-edit-text'),button=form.querySelector('button'),progress=form.querySelector('[role=status]');
      const draft=r.draft_edit,key='draft-edit:'+ownStorageKey,requestKey='draft-save-request:'+ownStorageKey;let busy=false;
      field.oninput=()=>rememberDraft(r,key,field.value);
      form.onsubmit=async event=>{
        event.preventDefault();if(busy)return;const text=field.value.trim();if(!text)return;
        let request=read(requestKey,null);
        if(request&&(request.text!==text||request.version!==draft.version||request.basis!==draft.basis)){progress.textContent='이전 저장 결과를 먼저 확인해 주세요. 수정 내용은 보존했습니다.';return;}
        request=request||{workflow_id:draft.workflow_id,version:draft.version,basis:draft.basis,text,save_id:crypto.randomUUID()};
        if(!rememberDraft(r,key,field.value)||!write(requestKey,request))return;
        busy=true;field.readOnly=true;button.disabled=true;progress.textContent='초안을 저장하고 있습니다…';
        try{await api('/api/resolution-draft',request);
          const previous=read(key,null)?.previous;
          write(key,previous?{previous}:null);write(requestKey,null);await reread(id);tell('초안 수정본을 새 버전으로 저장했습니다.');}
        catch(error){
          if(error.status){write(requestKey,null);progress.textContent=error.message+' 수정 내용은 보존했습니다. 최신 진행을 확인해 주세요.';
            if(error.code==='ORDER_EVIDENCE_CHANGED')await reread(id);}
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
          tell('내부 확인 결과를 기록했습니다. 현재 조사 상태를 확인해 주세요.');
        }catch(error){
          $('internal-report-progress').textContent=error.message;
          button.disabled=false;field.readOnly=false;
        }
      };
    }
    if($('public-reply-form')){
      const replyField=$('public-reply'),useDraft=$('use-reply-draft');
      if(publicRepliesInFlight.has(requestKey)){replyField.readOnly=true;$('public-reply-form').querySelector('button[type="submit"]').disabled=true;}
      const saveDraft=()=>{
        rememberDraft(r,draftKey,replyField.value);
        if(useDraft)useDraft.disabled=!!replyField.value;
      };
      replyField.oninput=saveDraft;
      if(useDraft){
        useDraft.disabled=!!replyField.value;
        useDraft.onclick=()=>{replyField.value=suggestedReply;saveDraft();replyField.focus();};
      }
      $('public-reply-form').onsubmit=async e=>{e.preventDefault();if(publicRepliesInFlight.has(requestKey))return;const body=$('public-reply').value.trim();if(!body)return;
        const form=e.target,button=form.querySelector('button[type="submit"]');let request=read(requestKey,null);
        const checkPrevious=!!(request&&r.reply_basis&&request.reply_basis&&request.reply_basis!==r.reply_basis);
        if(request&&request.body!==body&&!checkPrevious){$('reply-progress').textContent='이전 전송 결과를 먼저 확인해 주세요. 같은 내용으로 다시 확인할 수 있습니다.';return;}
        const retrying=!!request;
        request=request||{case_identity:id,id:crypto.randomUUID(),body,...(r.reply_basis?{reply_basis:r.reply_basis}:{})};
        if(!checkPrevious&&!write(requestKey,request))return;
        publicRepliesInFlight.add(requestKey);
        button.disabled=true;replyField.readOnly=true;if(useDraft)useDraft.disabled=true;
        if(!checkPrevious)rememberDraft(r,draftKey,replyField.value);
        $('reply-progress').textContent='원래 문의의 답변 등록 여부를 확인하고 있습니다…';
        try{
          if(checkPrevious){
            const result=await api('/api/resolution-public-reply-check',request);
            const confirmed=result.state==='CONFIRMED',notSent=result.state==='NOT_SENT';
            if(confirmed||notSent){
              if(read(requestKey,null)?.id===request.id)write(requestKey,null);
              await reread(id);
            }
            const progress=$('reply-progress');
            if(progress)progress.textContent=confirmed?'이전 답변의 등록을 확인했습니다. 새 안내가 필요하면 새 초안을 검토한 뒤 등록해 주세요.':
              notSent?'이전 답변이 전송되지 않았음을 확인했습니다. 새 초안을 검토한 뒤 등록해 주세요.':
              '이전 답변의 등록 여부를 확인하지 못했습니다. 결과를 확인하기 전까지 새 답변 등록을 보류합니다.';
            return;
          }
          await api('/api/resolution-public-reply',request);await refresh();
          const latest=connectedRows.find(record=>record.case_identity===id);
          const confirmed=latest&&salesforceReplyConfirmed(latest,request);
          if(!isSalesforceReply(r)||confirmed){rememberDraft(latest||r,draftKey,'');write(requestKey,null);}
          renderDetail(id);
          const next=customerInquiryLinkHtml(latest||r)?' 같은 고객 문의 보기에서 확인해 주세요.':' 답변 기록에서 확인해 주세요.';
          tell(confirmed?'Salesforce 원래 문의에 답변 등록을 확인했습니다.'+next:
            isSalesforceReply(r)?'Salesforce 등록 여부를 확인해야 합니다. 입력과 요청 번호를 보존했으며 자동으로 다시 전송하지 않습니다.':'고객 문의에 답변을 저장했습니다.'+next);
        }
        catch(error){
          const progress=$('reply-progress');
          if(progress)progress.textContent=error.message+' 입력은 보존했습니다.';
          if(error.code==='ORDER_EVIDENCE_CHANGED'){
            if(!retrying)write(requestKey,null);
            await reread(id);
          }else{button.disabled=false;replyField.readOnly=false;}
        }
        finally{
          publicRepliesInFlight.delete(requestKey);
          if(location.hash==='#case/'+encodeURIComponent(id)){
            const currentForm=$('public-reply-form');
            if(currentForm){
              const latest=connectedRows.find(row=>row.case_identity===id);
              const unavailable=!latest||latest.order_evidence_changed||!latest.can_public_reply||
                ($('detail-view').replyBasis||'')!==(latest.reply_basis||'');
              currentForm.querySelector('button[type="submit"]').disabled=unavailable;
              $('public-reply').readOnly=unavailable;
              const currentDraft=$('use-reply-draft');if(currentDraft)currentDraft.disabled=!!$('public-reply').value;
            }
          }
        }
      };
    }
  };
  document.querySelector('main > footer span').textContent='기존 시안 보존 · 고객 접수와 댓글은 서버에 저장';
  $('add-open').hidden=window.VOC_STAFF_SESSION;
  $('add-open').textContent='화면용 가상 문의 추가';
  document.querySelector('#add-dialog .form-hint').textContent='이 추가 기능은 기존 화면 시험용으로 유지됩니다. AI 접수와 고객 답변 시험은 고객 페이지에서 새 문의를 접수해 주세요.';
  refresh(true);setInterval(()=>refresh(),4000);
}
