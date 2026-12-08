(function (root, factory) {
  'use strict';
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else { root.TimesaleUI = api; if (root.document) api.mount(root.document, root.fetch.bind(root)); }
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';
  const actions = new Set(['start', 'pause', 'approve', 'apply', 'followup', 'revise', 'submit', 'retry-ai', 'public-reply', 'bulk-preview', 'bulk-publish', 'bulk-retry', 'presentation/open', 'rule-preview']);
  const states = {URGENT:'긴급 · 판단 필요', DETECTED:'공통 이슈 감지', MONITORING:'관찰 중', PENDING:'승인 대기', WAITING_APPROVAL:'승인 대기', APPROVED:'규칙 승인됨', APPLYING:'적용 확인 중', RESOLVED:'해결 확인', VERIFIED:'해결 확인', RECEIVED:'접수', INVESTIGATING:'조사 중', READY:'초안 준비', HELD:'확인 대기', WAITING_TEAM:'담당 팀 확인', WAITING_RULE:'규칙 확인 대기', LEGACY_WORKFLOW:'기존 문의 처리 중', ANSWER_READY:'초안 준비', READY_FOR_CLOSEOUT:'처리 결과 준비', COMPLETED:'처리 완료', AI_PENDING:'AI 의미 확인 중', AI_CLASSIFYING:'AI 의미 확인 중', WAITING_RULE:'대응 규칙 대기', OTHER_ISSUE:'다른 이슈', AI_HELD:'AI 확인 보류', LEGACY_WORKFLOW:'기존 문의 처리 중'};
  const text = value => value === null || value === undefined ? '' : String(value);
  const numeric = value => Number.isFinite(Number(value)) ? Number(value) : 0;
  const hasAmount = value => value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value)) && Number(value) >= 0;
  const money = value => hasAmount(value) ? Number(value).toLocaleString('ko-KR') + '원' : '—';
  function time(value) { if (!value) return '—'; const date = new Date(value); return Number.isNaN(date.getTime()) ? text(value) : date.toLocaleTimeString('ko-KR', {hour:'2-digit', minute:'2-digit', second:'2-digit', hour12:false}); }
  function message(value) {
    if (typeof value === 'string') return value;
    if (value && typeof value === 'object') return text(value.text || value.description || value.statement || value.finding || value.reason || value.summary || JSON.stringify(value));
    return text(value);
  }
  function validateSnapshot(value) {
    if (!value || typeof value !== 'object' || !value.scenario || !value.campaign || !Array.isArray(value.inquiries) || !Array.isArray(value.quotes) || typeof value.request_token !== 'string' || !value.request_token) throw new Error('서버 응답 형식을 확인하지 못했습니다. 저장 상태를 다시 확인해 주세요.');
    return value;
  }
  function quotePresentation(quote) {
    const excluded=quote.included===false||quote.comparison_basis==='OUTSIDE_APPROVED_SCOPE',expired=quote.comparison_basis==='EXPIRED_RULE',basis=quote.comparison_basis==='APPROVED_RULE'||hasAmount(quote.advertised_price)&&numeric(quote.advertised_price)!==numeric(quote.expected_price)?'승인 기준':'원래 광고 가격';
    const known=hasAmount(quote.checkout_price)&&hasAmount(quote.expected_price)&&!quote.quote_error,different=known&&numeric(quote.checkout_price)!==numeric(quote.expected_price),verified=known&&quote.verified===true&&!different&&!excluded&&!expired;
    return {known,different,verified,checkout:hasAmount(quote.checkout_price)&&!quote.quote_error?money(quote.checkout_price):'—',caption:excluded?'승인 대상 제외 · 별도 대응이 필요합니다.':expired?'승인 규칙 만료 · 새 규칙 확인이 필요합니다.':!known?'가격 확인 보류 · 결제 금액을 확인하지 못했습니다.':different?basis+'과 결제 금액이 다릅니다.':verified?'적용 결과 재확인 완료 · '+basis+'과 일치합니다.':'금액 일치 · 최종 검증 전입니다.'};
  }
  function isResolved(state) {
    return !!(state && state.issue && ['RESOLVED','VERIFIED'].includes(state.issue.status) && state.quotes.length && state.quotes.every(q => quotePresentation(q).verified));
  }
  function urgentDrafts(state) {
    const rule=state&&state.issue&&state.issue.rule||{},selected=rule.eligible_products||rule.product_ids,approved=['APPROVED','ACTIVE','APPLIED'].includes(rule.status);
    return (state&&state.inquiries||[]).filter(row=>row.matched===true&&(!row.status||row.status==='RESOLVED')&&(!approved||!Array.isArray(selected)||selected.includes(row.product_id))).map(row=>({...row,draft:row.draft&&typeof row.draft==='object'?message(row.draft):text(row.draft)})).filter(row=>row.draft.trim());
  }
  function automationPresentation(state) {
    const auto=state&&state.automation,scenario=state&&state.scenario||{};
    if(!auto) return {present:false,active:false,complete:false,failed:false,title:'',detail:'',drafts:0};
    const pending=Math.max(numeric(auto.pending_ai_count),numeric(state.ai&&state.ai.pending)),intakeRemaining=numeric(scenario.total)>0&&numeric(scenario.delivered)<numeric(scenario.total),generatorStarted=scenario.started===true||!!scenario.started_at||numeric(scenario.delivered)>0||!!scenario.running,receiving=!!scenario.running||generatorStarted&&intakeRemaining;
    const excluded=numeric(auto.excluded_count),eligible=auto.eligible_count===undefined?numeric(auto.confirmed_count):numeric(auto.eligible_count),partial=auto.state==='PARTIAL'||excluded>0;
    const confirmed=numeric(auto.confirmed_count),resolved=numeric(auto.resolved_count),drafts=numeric(auto.draft_count),failed=['FAILED','INTERRUPTED'].includes(auto.state);
    const complete=!partial&&auto.state==='COMPLETED'&&confirmed>0&&resolved>=confirmed&&drafts>=confirmed&&pending===0&&!receiving&&!!auto.completed_at&&isResolved(state);
    let title='',detail='';
    if(failed){title=auto.state==='INTERRUPTED'?'자동 처리가 중단됐습니다.':'자동 처리 확인이 필요합니다.';detail=text(auto.last_error)||'아래 “중단된 자동 처리 다시 확인”을 눌러 저장된 처리 결과부터 확인해 주세요.';}
    else if(partial&&resolved>=eligible&&drafts>=eligible&&!pending&&!receiving){title='선택한 문의 처리 완료 · 제외 문의 미해결';detail='선택한 '+eligible+'건 처리 · 제외 '+excluded+'건 미해결. 선택한 상품의 답변 초안만 검토할 수 있으며 전체 이슈가 해결된 것은 아닙니다.';}
    else if(complete){title='자동 처리 완료 · 답변 검토 대기';detail='관련 문의 '+resolved+'건의 할인 적용 결과를 확인하고 답변 초안 '+drafts+'건을 준비했습니다. 고객 문의 답변 등록은 직원이 검토 후 진행합니다. 이메일·문자는 발송하지 않습니다.';}
    else if(auto.state==='WAITING_AI'||auto.state==='COMPLETED'&&(pending>0||receiving)){title='확인된 문의는 처리했고, 남은 문의를 확인 중입니다.';detail=(pending?'AI 의미 확인 대기 '+pending+'건. ':'')+(receiving?'아직 들어오지 않은 시험 문의가 남아 있습니다. ':'')+'새로 확인되는 관련 문의도 승인된 규칙으로 자동 처리합니다.';}
    else {const labels={IDLE:'승인 후 자동 처리를 준비합니다.',APPLYING:'승인한 규칙을 자동 적용하고 있습니다.',VERIFYING:'할인 적용 결과를 다시 확인하고 있습니다.',PREPARING_DRAFTS:'고객별 답변 초안을 준비하고 있습니다.',COMPLETED:'자동 처리 기록을 확인하고 있습니다.'};title=labels[auto.state]||'자동 처리 상태를 확인하고 있습니다.';detail='추가 적용 버튼을 누르지 않아도 됩니다. 적용·확인·답변 초안 준비를 차례로 진행합니다.';}
    return {present:true,active:!complete&&!failed&&auto.state!=='PARTIAL'&&auto.state!=='IDLE',complete,failed,title,detail,pending,confirmed,resolved,drafts,completedAt:auto.completed_at||'',state:auto.state,partial,eligible,excluded,ruleVersion:numeric(auto.rule_version)};
  }
  function aiPresentation(state) {
    const meta=state && state.ai, rows=state && state.inquiries || [];
    if(!meta) return {live:false,called:false,stateLabel:'저장된 처리 기록',pending:rows.filter(r=>r.matched===null).length,classified:rows.filter(r=>typeof r.matched==='boolean').length,caption:'실제 AI 호출 여부 미확인 · 서버의 저장 기록을 표시합니다.',error:'',parallel:''};
    const calls=numeric(meta.classification_calls)+numeric(meta.analysis_calls),live=meta.mode==='LIVE_LLM',labels={WAITING:'AI 확인 대기',CLASSIFYING:'AI 의미 분류 중',ANALYZING:'AI 원인·대응 분석 중',READY:'AI 처리 결과 준비',FAILED:'AI 확인 보류'};
    const caption=live?(calls>0?'실제 AI 호출 기록 · '+text(meta.model||'모델 확인 중')+' · 의미 분류 '+numeric(meta.classification_calls)+'회 · 원인·대응 분석 '+numeric(meta.analysis_calls)+'회':'실제 AI 연결 대기 · 호출 전'):'합성 응답으로 연결 검증 중 · 실제 AI 미호출';
    const parallel=live&&numeric(meta.active_classifiers)>0?'AI 동시 확인 중 '+numeric(meta.active_classifiers)+'개 묶음':'';
    return {parallel,live,called:live&&calls>0,stateLabel:meta.state==='READY'&&calls===0&&rows.length===0?'AI 확인 대기':labels[meta.state]||'AI 처리 상태 확인 중',pending:numeric(meta.pending),classified:numeric(meta.classified),caption,error:meta.state==='FAILED'?text(meta.last_error||'AI 결과를 확인하지 못했습니다. 코드 판정으로 대체하지 않고 보류합니다.'):''};
  }
  function inquiryClassification(row, live) {
    if(row.status==='AI_HELD') return {label:'AI 확인 보류',kind:'urgent'};
    if(row.matched===null || ['AI_PENDING','AI_CLASSIFYING'].includes(row.status)) return {label:live?'AI 의미 확인 중':'분류 확인 중',kind:'wait'};
    if(row.matched===true) return {label:live?'AI가 공통 이슈로 연결':'공통 이슈 연결',kind:''};
    if(row.matched===false) return {label:live?'AI가 다른 이슈로 분류':'개별 문의 유지',kind:'subtle'};
    return {label:'분류 확인 중',kind:'wait'};
  }
  function analysisReady(state) {
    const analysis=state&&state.issue&&state.issue.analysis;
    if(analysis&&analysis.state) return analysis.state==='READY';
    return !(state&&state.ai&&state.ai.mode==='LIVE_LLM');
  }
  function notificationSummary(state) {
    const issue=state&&state.issue||{},notice=issue.notification||{},current=numeric(issue.count);
    const hasCount=notice.confirmed_count!==undefined&&notice.confirmed_count!==null&&Number.isFinite(Number(notice.confirmed_count));
    let label=(notice.channel||'운영실 알림')+' · '+time(notice.at)+' · ';
    if(hasCount) label+='같은 문제 '+numeric(notice.confirmed_count)+'건 확인으로 긴급 알림 · 현재 관련 문의 '+current+'건';
    else label+='관련 문의 '+current+'건';
    if(hasCount&&notice.received_count!==undefined&&notice.received_count!==null&&Number.isFinite(Number(notice.received_count)))label+=' · 알림 당시 전체 수신 '+numeric(notice.received_count)+'건';
    return label;
  }
  function proposalSummary(state) {
    const campaign=state&&state.campaign||{}, proposal=state&&state.issue&&state.issue.analysis&&state.issue.analysis.proposed_rule;
    if(!proposal) return null;
    const products=(proposal.product_ids||[]).map(id=>(campaign.products||[]).find(product=>product.id===id)).filter(Boolean).map(product=>text(product.name)).filter(Boolean);
    const period=value=>{const date=new Date(value);return Number.isNaN(date.getTime())?'시각 확인 필요':date.toLocaleString('ko-KR',{timeZone:'Asia/Seoul',month:'numeric',day:'numeric',hour:'2-digit',minute:'2-digit',hour12:false});};
    return {products:products.join(' · ')||'대상 상품 확인 필요',discount:Number.isFinite(Number(proposal.discount_percent))?numeric(proposal.discount_percent)+'%':'할인율 확인 필요',period:period(proposal.starts_at||campaign.starts_at)+' ~ '+period(proposal.ends_at||campaign.ends_at)};
  }
  function nextAction(state,presentationMode=false) {
    if(!state) return {title:'화면 상태를 확인하고 있습니다.',detail:'서버에서 저장된 기록을 불러옵니다.'};
    if(presentationMode&&state.presentation&&state.presentation.enabled&&!(state.inquiries||[]).length){const view=presentationView(state);return {title:view.title,detail:view.detail};}
    const batch=state.bulk_reply,registration=bulkProgress(batch);
    if(batch){if(registration.complete&&automationPresentation(state).partial){const part=automationPresentation(state);return {title:'선택한 '+registration.registered+'건 답변 등록 완료 · 제외 '+part.excluded+'건 미해결',detail:'검토한 대상의 등록 결과만 확인했습니다. 제외한 문의에는 별도 대응이 필요하며 전체 이슈가 해결된 것은 아닙니다.'};}if(registration.complete)return {title:'검토한 '+registration.registered+'건의 답변 등록을 완료했습니다.',detail:state.source_mode==='SALESFORCE'?'원래 Salesforce 문의에 공개 답변과 비공개 처리 결과를 기록했습니다. 이메일·문자는 발송하지 않았습니다.':'일괄 등록 영역에서 같은 고객 문의를 열어 등록된 답변을 확인할 수 있습니다. 이메일·문자는 발송하지 않았습니다.'};if(registration.running)return {title:'고객 문의별 답변을 한 번에 등록하고 있습니다.',detail:'등록 확인 '+registration.registered+'건 / 검토한 '+registration.total+'건. 추가 등록 버튼을 누르지 않아도 됩니다.'};if(['PARTIAL','INTERRUPTED'].includes(batch.state))return {title:'등록된 답변은 보존했습니다. 보류된 문의를 확인해 주세요.',detail:'실패한 문의와 이유를 확인한 뒤 원래 묶음의 보류된 답변만 다시 등록할 수 있습니다.'};if(batch.state==='PREVIEW')return {title:'문의별 답변을 검토한 뒤 '+registration.total+'건을 한 번에 등록해 주세요.',detail:'일괄 등록 영역에서 상품별 금액과 고객별 전체 본문을 확인하세요. 이미 답변한 문의는 제외됩니다.'};}
    const issue=state.issue,rule=issue&&issue.rule||{},approved=['APPROVED','ACTIVE','APPLIED'].includes(rule.status),notified=issue&&issue.notification&&issue.notification.sent;
    const automatic=automationPresentation(state);if(approved&&automatic.present){if(automatic.complete&&state.bulk_reply_defaults)return {title:'공통 안내를 검토하고 문의별 답변 미리보기를 확인해 주세요.',detail:'긴급 답변 영역에서 상품별 금액과 전체 본문을 확인한 뒤 한 번에 등록할 수 있습니다. 개별 수정·등록도 유지합니다.'};if(automatic.complete)return {title:'개별 문의의 답변 초안을 검토해 주세요.',detail:'고객별 원문과 답변을 검토·수정한 뒤 선택한 고객 문의에 등록해 주세요. 이메일·문자는 발송하지 않습니다.'};return {title:automatic.title,detail:automatic.detail};}
    if(state.ai&&state.ai.state==='FAILED') return {title:'보류된 AI 확인을 다시 시도해 주세요.',detail:'오류 내용을 확인한 뒤 “보류된 AI 확인 다시 시도”를 누르세요. 확인되지 않은 결과로 승인하지 않습니다.'};
    if(isResolved(state)) return {title:'개별 문의의 답변 초안을 검토해 주세요.',detail:'왼쪽 문의에서 “답변 초안과 적용 규칙 보기”를 펼치세요. 고객 문의에 답변을 등록하려면 직원 검토가 필요합니다.'};
    if(approved) return {title:'승인한 규칙을 적용하고 결과를 확인해 주세요.',detail:'아래 “승인 규칙 적용·결과 확인”을 누르면 할인 금액을 확인하고 관련 문의의 답변 초안을 준비합니다.'};
    if(notified&&!analysisReady(state)) return {title:'긴급 알림은 보냈고, 대응안을 조사 중입니다.',detail:'AI가 행사 조건과 할인 적용 기록을 확인하고 있습니다. 분석 결과가 준비되면 담당자가 승인할 수 있습니다.'};
    if(issue&&analysisReady(state)&&(notified||numeric(issue.count)>=numeric(issue.threshold)&&numeric(issue.threshold)>0)) return {title:'제안을 읽고 규칙을 승인해 주세요.',detail:'아래 “담당자가 할 일”에서 적용 상품·할인율·기간을 확인한 뒤 원안 또는 수정값의 예상 결과를 확인한 뒤 최종 승인해 주세요.'};
    if((state.inquiries||[]).length) return {title:'AI가 같은 문제를 묶는 중입니다.',detail:'문의는 계속 들어옵니다. AI가 같은 문제로 확인한 문의만 집계하며 긴급 기준에 도달하면 알립니다.'};
    return {title:'“테스트 문의 유입 시작”을 한 번 눌러 주세요.',detail:'100건의 가상 문의가 자동으로 들어옵니다. 이후 감지와 긴급 알림은 에이전트가 진행합니다.'};
  }
  function controls(state) {
    const issue = state && state.issue, rule = issue && issue.rule || {}, scenario = state && state.scenario || {};
    const local=!!state&&state.source_mode!=='SALESFORCE';
    const approved = ['APPROVED','ACTIVE','APPLIED'].includes(rule.status), urgent = !!issue && (['URGENT','WAITING_APPROVAL','PENDING'].includes(issue.status) || numeric(issue.count) >= numeric(issue.threshold) && numeric(issue.threshold) > 0);
    return {start:local && !scenario.running && (numeric(scenario.total) === 0 || numeric(scenario.delivered) < numeric(scenario.total)), pause:local && scenario.running === true, approve:urgent && !approved && !isResolved(state) && analysisReady(state) && !(state.ai&&state.ai.state==='FAILED'), apply:approved && (state.automation?automationPresentation(state).failed:!isResolved(state)), followup:local&&(state.automation?automationPresentation(state).complete:isResolved(state)), revise:approved && !(state.automation&&automationPresentation(state).active), submit:local, retry:!!(state&&state.ai&&state.ai.state==='FAILED')};
  }
  function inquiryReference(row) {return text(row&&(row.case_number||row.salesforce_case_number||row.display_id||row.id||row.case_identity));}
  function salesforceSourceView(data) {
    if(!data||data.source_mode!=='SALESFORCE')return {enabled:false};
    const source=data.salesforce_intake||{},count=value=>Number.isSafeInteger(value)&&value>=0?value:null;
    const recorded=(data.inquiries||[]).filter(row=>{const receipt=row.salesforce_receipt;return receipt&&receipt.registered===true&&receipt.published===true&&receipt.result_recorded===true&&receipt.case_id===row.salesforce_case_id;}).length;
    const created=count(source.created_count),collected=count(source.received_count),total=count(source.total_count)||100;
    return {enabled:true,created,collected,recorded,total,complete:created===total&&collected===total&&recorded===total,error:text(source.last_error),state:text(source.state)};
  }
  const validUuid = value => typeof value==='string'&&/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
  function publicWorkspaceBase(value) {
    try {
      if(value===undefined){if(typeof location==='undefined'||!location.pathname.startsWith('/voc/'))return null;value=location.origin+'/voc/';}
      const url=new URL(value);return url.protocol==='https:'&&!url.username&&!url.password&&!url.port&&url.pathname==='/voc/'&&!url.search&&!url.hash&&!/[\\%]/.test(value)?url:null;
    }catch(_){return null;}
  }
  function customerCaseLink(row,publicBase) {
    if(!row||!validUuid(row.case_identity)||!row.customer_case_url)return '';
    try{
      if(/[\\%]/.test(row.customer_case_url))return '';
      const url=new URL(row.customer_case_url),base=publicWorkspaceBase(publicBase);
      if(url.username||url.password||url.search)return '';
      if(base?url.origin!==base.origin||!url.pathname.startsWith('/support/'):url.protocol!=='http:'||url.hostname!=='127.0.0.1'||!url.port)return '';
      const path=base?url.pathname.slice('/support'.length):url.pathname;
      if(path==='/'&&url.hash==='#case/'+row.case_identity)return url.href;
      const parts=path.split('/');return row.salesforce_case_id&&parts.length===5&&parts[1]==='timesale-public'&&validUuid(parts[2])&&parts[3]===row.case_identity&&/^[0-9]{10,12}\.[A-Za-z0-9_-]{43}$/.test(parts[4])&&!url.hash?url.href:'';
    }catch(_){return '';}
  }
  function replyAvailability(row,previousReceipt) {
    const unavailable=row.public_reply_unavailable===true,history=Array.isArray(row.public_replies)?row.public_replies:[];
    return {unavailable,visibility:unavailable?'직원 검토용 · 답변 등록 상태 확인 보류':history.length?'직원 검토용 · 고객 문의에 답변 '+history.length+'건 등록':'직원 검토용 · 고객 미발송',notice:unavailable?'현재 답변 등록 여부를 확인하지 못했습니다. '+(previousReceipt?'아래 답변은 이전에 확인한 내용이며 현재 상태는 확인 보류입니다. ':'')+'등록 기록을 다시 확인한 뒤 진행해 주세요.':''};
  }
  class ReplyEditor {
    constructor(uuidFactory) { this.entries=new Map();this.uuidFactory=uuidFactory||(()=>globalThis.crypto.randomUUID()); }
    key(row) {return text(row&&(row.case_identity||row.id));}
    entry(row) {
      const key=this.key(row);if(!this.entries.has(key)){const history=Array.isArray(row.public_replies)?row.public_replies:[],latest=history[history.length-1];this.entries.set(key,{body:latest?text(latest.body):row.draft&&typeof row.draft==='object'?message(row.draft):text(row.draft),dirty:false,pending:null,phase:'DRAFT',receipt:latest||null,error:''});}return this.entries.get(key);
    }
    allowed(row) { return !!row&&validUuid(row.case_identity)&&row.matched===true&&row.status==='RESOLVED'&&row.can_public_reply===true&&row.public_reply_unavailable!==true; }
    edit(row,body) {const entry=this.entry(row);if(entry.pending)return false;entry.body=text(body);entry.dirty=true;entry.error='';return true;}
    canPublish(row) {if(!this.allowed(row))return false;const e=this.entry(row),body=e.pending?e.pending.body:e.body.trim();return body.length>0&&body.length<=2000&&e.phase!=='IN_FLIGHT'&&(!e.receipt||e.dirty||!!e.pending);}
    begin(row) {
      const entry=this.entry(row);if(entry.phase==='IN_FLIGHT')throw new Error('답변 등록 결과를 확인 중입니다.');if(!this.canPublish(row))throw new Error('현재 문의의 답변 등록 권한과 본문을 확인해 주세요.');
      if(!entry.pending){const id=this.uuidFactory();if(!validUuid(id))throw new Error('답변 요청 식별자를 확인하지 못했습니다.');entry.pending={case_identity:row.case_identity,id,body:entry.body.trim()};entry.body=entry.pending.body;}
      entry.phase='IN_FLIGHT';entry.error='';return {...entry.pending};
    }
    unknown(caseId,error) {const entry=this.entries.get(caseId);if(entry&&entry.pending){entry.phase='UNKNOWN';entry.error=text(error)||'등록 결과를 확인하지 못했습니다.';}}
    reconcile(snapshot) {
      for(const row of snapshot.inquiries||[]){if(row.public_reply_unavailable===true)continue;const entry=this.entries.get(this.key(row));if(!entry)continue;const history=Array.isArray(row.public_replies)?row.public_replies:[];if(!entry.pending){const latest=history[history.length-1];if(latest){entry.receipt={...latest};if(!entry.dirty){entry.body=text(latest.body);entry.phase='REGISTERED';entry.error='';}}continue;}const pending=entry.pending,receipt=history.find(reply=>reply.id===pending.id&&reply.body===pending.body);
        if(receipt){entry.receipt={...receipt};entry.pending=null;entry.phase='REGISTERED';entry.dirty=false;entry.error='';}
      }
    }
  }
  function bulkProductSummary(batch) {
    const groups=new Map();for(const entry of batch&&batch.entries||[]){const key=text(entry.product_id)+'|'+text(entry.amount);if(!groups.has(key))groups.set(key,{product_name:text(entry.product_name)||'상품명 확인 필요',amount:entry.amount,count:0});groups.get(key).count++;}return [...groups.values()];
  }
  function bulkProgress(batch) {
    if(!batch)return {complete:false,running:false,total:0,registered:0,pending:0,held:0,excluded:0,alreadyRegistered:0,title:'문의별 답변을 먼저 미리 확인해 주세요.'};
    const total=numeric(batch.total_count),registered=numeric(batch.registered_count),pending=numeric(batch.pending_count),held=numeric(batch.held_count),entries=batch.entries||[];
    const complete=batch.state==='COMPLETED'&&total>0&&registered>=total&&pending===0&&held===0&&entries.length>=total&&entries.every(entry=>entry.status==='REGISTERED');
    return {complete,running:batch.state==='RUNNING',total,registered,pending,held,excluded:numeric(batch.excluded_count),alreadyRegistered:numeric(batch.already_registered_count),title:complete?'검토한 묶음의 답변 등록 완료':batch.state==='RUNNING'?'고객 문의별 답변을 등록하고 있습니다.':['PARTIAL','INTERRUPTED'].includes(batch.state)?'등록된 답변은 보존했고, 일부 문의는 확인이 필요합니다.':batch.state==='PREVIEW'?'문의별 답변 미리보기 · 아직 등록하지 않았습니다.':'일괄 답변 등록 기록을 확인하고 있습니다.'};
  }
  class BulkReplies {
    constructor(){this.opening='';this.closing='';this.initialized=false;this.snapshot=null;this.busy=false;this.unknown=false;this.operation='';this.previewExpected=null;this.captured=null;this.error='';this.invalidated=false;}
    get locked(){return this.busy||this.unknown||!!(this.snapshot&&this.snapshot.state==='RUNNING');}
    get changed(){return !!this.snapshot&&(this.opening.trim()!==text(this.snapshot.opening).trim()||this.closing.trim()!==text(this.snapshot.closing).trim());}
    sync(data){
      const source=data.bulk_reply,defaults=data.bulk_reply_defaults;if(!this.initialized&&(defaults||source)){this.opening=text((source||defaults).opening);this.closing=text((source||defaults).closing);this.initialized=true;}
      if(!source)return;
      const same=this.snapshot&&source.batch_id===this.snapshot.batch_id&&source.preview_fingerprint===this.snapshot.preview_fingerprint;
      const expectedPreview=this.operation==='preview'&&this.previewExpected&&text(source.opening).trim()===this.previewExpected.opening.trim()&&text(source.closing).trim()===this.previewExpected.closing.trim();
      if(this.snapshot&&!same&&(this.unknown||this.busy)&&!expectedPreview)return;
      this.snapshot=JSON.parse(JSON.stringify(source));
      if(this.unknown&&(expectedPreview||same&&source.state!=='PREVIEW')){this.unknown=false;this.error='';}
    }
    edit(field,value){if(this.locked||!['opening','closing'].includes(field))return false;this[field]=text(value);return true;}
    canPreview(){return this.initialized&&!this.locked&&this.opening.trim().length>0&&this.closing.trim().length>0&&this.opening.length<=1000&&this.closing.length<=1000;}
    canPublish(){return !this.locked&&!this.invalidated&&!this.changed&&!!this.snapshot&&this.snapshot.state==='PREVIEW'&&numeric(this.snapshot.total_count)>0&&!!this.snapshot.batch_id&&!!this.snapshot.preview_fingerprint;}
    canRetry(){return !this.locked&&!this.invalidated&&!this.changed&&!!this.snapshot&&['PARTIAL','INTERRUPTED'].includes(this.snapshot.state)&&(numeric(this.snapshot.pending_count)>0||numeric(this.snapshot.held_count)>0);}
    begin(action){
      if(this.busy)throw new Error('일괄 등록 결과를 확인 중입니다.');if(action==='preview'?!this.canPreview():action==='publish'?!this.canPublish():action==='retry'?!this.canRetry():true)throw new Error('현재 미리보기와 편집 내용, 등록 상태를 다시 확인해 주세요.');
      let payload;if(action==='preview'){payload={opening:this.opening.trim(),closing:this.closing.trim()};this.previewExpected={...payload};}else payload={batch_id:this.snapshot.batch_id,preview_fingerprint:this.snapshot.preview_fingerprint};
      this.captured={...payload};this.operation=action;this.busy=true;this.error='';return {...payload};
    }
    finish(data){const source=data.bulk_reply;if(!source||this.operation!=='preview'&&(!this.captured||source.batch_id!==this.captured.batch_id||source.preview_fingerprint!==this.captured.preview_fingerprint||source.state==='PREVIEW')){this.fail('원래 묶음의 등록 상태를 확인하지 못했습니다.');return;}this.sync(data);this.busy=false;this.unknown=false;this.error='';this.operation='';this.invalidated=false;}
    reject(error){this.busy=false;this.unknown=false;this.invalidated=true;this.error=text(error)+' 현재 조건으로 문의별 답변 미리보기를 다시 확인해 주세요.';}
    fail(error){this.busy=false;this.unknown=true;this.error=text(error)||'일괄 등록 결과를 확인하지 못했습니다.';}
  }
  function slackIssueLink(value,publicBase) {
    const base=publicWorkspaceBase(publicBase);
    if(base){try{const url=new URL(value);return url.protocol==='https:'&&!url.username&&!url.password&&url.origin===base.origin&&url.pathname===base.pathname&&url.hash==='#timesale'&&url.searchParams.getAll('run_id').length===1&&validUuid(url.searchParams.get('run_id'))&&[...url.searchParams.keys()].every(key=>key==='run_id')?url.href:'';}catch(_){return '';}}

    try{const url=new URL(value);if(url.protocol!=='http:'||url.hostname!=='127.0.0.1'||url.username||url.password)return '';if(url.pathname==='/'&&url.hash==='#timesale'&&url.searchParams.getAll('run_id').length===1&&/^[a-f0-9-]{36}$/.test(url.searchParams.get('run_id'))&&[...url.searchParams.keys()].every(key=>key==='run_id'))return url.href;if(!['/timesale','/presentation'].includes(url.pathname))return '';for(const key of url.searchParams.keys())if(!['run_id','issue_id','run','issue'].includes(key))return '';url.hash='issue-panel';return url.href;}catch(_){return '';}
  }
  function slackPermalink(value) {
    try{const url=new URL(value);return url.protocol==='https:'&&/^[a-z0-9-]+\.slack\.com$/i.test(url.hostname)&&!url.username&&!url.password&&/^\/archives\/[CDG][A-Z0-9]+\/p[0-9]+$/.test(url.pathname)&&!url.search&&!url.hash?url.href:'';}catch(_){return '';}
  }
  function slackNotificationView(state) {
    const meta=state&&state.slack_notification||{};if(meta.enabled!==true||meta.state==='DISABLED')return {enabled:false,accepted:false,warning:false,title:'Slack 알림은 사용하지 않습니다.',detail:'현재 긴급 알림은 운영실 화면에만 표시합니다.',update:'같은 메시지 반영 없음',verification:'Slack 원문 대조 대상 없음',link:'',permalink:''};
    const accepted=['SENT','UPDATED'].includes(meta.state),failed=['NOT_SENT','UNKNOWN','INTERRUPTED'].includes(meta.state),updateFailed=['NOT_SENT','UNKNOWN','INTERRUPTED'].includes(meta.update_state);
    const labels={READY:'Slack 알림 준비 · 긴급 기준 도달 대기',QUEUED:'Slack 알림 발송 대기',SENDING:'Slack 알림 발송 중',SENT:'Slack 접수 확인',UPDATED:'Slack 접수 확인 · 대응안 수정 접수',NOT_SENT:'Slack 알림 발송 실패',UNKNOWN:'Slack 발송 결과 불명',INTERRUPTED:'Slack 발송 확인 중단'};
    const updates={WAITING:'AI 대응안이 준비되면 같은 메시지에 반영합니다.',QUEUED:'AI 대응안의 같은 메시지 반영 대기',UPDATING:'AI 대응안을 같은 메시지에 반영 중',UPDATED:'AI 대응안의 같은 메시지 수정 접수 확인',NOT_SENT:'대응안 수정 접수 실패 · 긴급 알림 접수와 별개입니다.',UNKNOWN:'대응안 수정 결과 불명 · 긴급 알림 접수와 별개입니다.',INTERRUPTED:'대응안 수정 확인 중단'};
    const verification={VERIFIED:'Slack 원문 대조 확인',UNAVAILABLE:'Slack 원문 독립 확인 불가 · 접수 확인과 구분합니다.',MISMATCH:'Slack 원문 대조 불일치'};
    const warning=failed||updateFailed||meta.verification_state==='MISMATCH';
    return {enabled:true,accepted,warning,title:labels[meta.state]||'Slack 알림 상태 확인 중',detail:warning?(text(meta.last_error)||'해당 요청과 외부 결과를 확인해야 합니다.')+' 자동으로 발송을 반복하지 않습니다.':accepted?'Slack이 알림을 접수했습니다. 담당자의 열람·승인 여부는 별도로 확인합니다.':'운영실 긴급 이슈 등록과 Slack 접수 확인은 서로 다른 상태입니다.',update:meta.update_state==='WAITING'&&state.issue&&state.issue.analysis&&state.issue.analysis.state==='READY'?'AI 대응안 준비됨 · Slack 같은 메시지 반영 대기':updates[meta.update_state]||'AI 대응안의 같은 메시지 반영 상태를 기다립니다.',verification:verification[meta.verification_state]||'Slack 원문 대조 전',link:slackIssueLink(meta.link),permalink:slackPermalink(meta.permalink),postedAt:meta.posted_at,updatedAt:meta.updated_at,verifiedAt:meta.verified_at};
  }
  function presentationView(state,now) {
    const meta=state&&state.presentation||{},stamp=Date.parse(meta.server_now||''),current=Number.isFinite(now)?now:Number.isFinite(stamp)?stamp:Date.now(),scheduled=Date.parse(meta.scheduled_at||'');
    const planned=Number.isFinite(scheduled)?new Date(scheduled).toLocaleTimeString('ko-KR',{timeZone:'Asia/Seoul',hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false}):'',remaining=Number.isFinite(scheduled)?Math.max(0,Math.ceil((scheduled-current)/1000)):null;
    if(!meta.enabled)return {visible:true,failed:true,title:'발표 자동 유입을 확인하지 못했습니다.',detail:'현재 실행 설정과 저장 기록을 확인해 주세요. 자동으로 다시 시작하지 않습니다.',remaining:null};
    if(['FAILED','INTERRUPTED'].includes(meta.state)||meta.last_error)return {visible:true,failed:true,title:'가상 문의 자동 유입 확인 보류',detail:text(meta.last_error)||'예약 또는 실행이 중단됐습니다. 저장 기록을 확인해 주세요. 자동 재시작하지 않습니다.',remaining};
    if(meta.state==='SCHEDULED')return {visible:true,failed:false,title:remaining>0?'가상 문의 자동 유입 시작까지 '+remaining+'초':'예정된 가상 문의 자동 유입 시작을 확인하고 있습니다.',detail:(planned?'가상 문의 자동 유입 시작 예정 '+planned+' · ':'')+'서버가 예약한 시각에 가상 고객 문의가 자동으로 들어옵니다.',remaining};
    if(meta.state==='STARTED'){
      const scenario=state.scenario||{},delivered=numeric(scenario.delivered),total=numeric(scenario.total);
      if(total>0&&delivered>=total)return {visible:true,failed:false,phase:'INTAKE_COMPLETED',title:'가상 문의 '+delivered+'건 유입 완료',detail:'준비된 가상 문의의 수신이 끝났습니다. AI 분류·대응 제안과 직원 승인·답변 등록 상태는 아래에서 확인합니다.',remaining:0};
      if(delivered>0&&scenario.running===false)return {visible:true,failed:false,phase:'INTAKE_PAUSED',title:'가상 문의 자동 유입 일시정지',detail:delivered+' / '+total+'건을 수신한 뒤 멈춰 있습니다. 저장된 상태를 확인해 주세요. 자동 재시작하지 않습니다.',remaining:0};
      return {visible:true,failed:false,phase:delivered>0?'INTAKE_RUNNING':'WAITING_FIRST_INQUIRY',title:'가상 고객 문의 자동 유입',detail:delivered>0?'다양한 표현의 문의를 자동으로 받고 있습니다. AI가 같은 문제를 묶어 긴급 이슈를 확인합니다.':'가상 문의 자동 유입 시작 기록이 있습니다. 첫 문의 수신은 아직 확인하지 못했습니다. 자동 재시작하지 않습니다.',remaining:0};
    }
    return {visible:true,failed:false,title:'가상 문의 자동 유입 시작을 준비하고 있습니다.',detail:'시연 시작 후 10초가 지나면 가상 문의 유입이 시작됩니다. AI 분석과 긴급 알림은 문의가 들어온 뒤 진행됩니다.',remaining:null};
  }
  class PresentationOpener {
    constructor(api,path){this.api=api;this.active=/^\/presentation\/?$/.test(path||'');this.attempted=false;this.error='';}
    observe(state){const meta=state&&state.presentation;if(meta&&['SCHEDULED','STARTED'].includes(meta.state))this.error='';}
    async prepare(state){
      this.observe(state);const meta=state&&state.presentation;if(!this.active||this.attempted||!meta||meta.enabled!==true||this.api.scope&&!this.api.scope.allowed)return state;
      this.attempted=true;if(meta.state!=='READY')return state;
      try{await this.api.post('presentation/open',{});const fresh=await this.api.read();this.observe(fresh);return fresh;}
      catch(error){this.error='자동 유입 준비 결과를 확인하지 못했습니다. 자동으로 다시 요청하지 않습니다. 저장된 예약 상태를 확인해 주세요. '+message(error.message||error);return state;}
    }
  }
  class RunScope {
    constructor(search){const params=new URLSearchParams(search||''),values=params.getAll('run_id');this.pinned=values.length>0;this.expected=values.length===1?values[0]:'';this.valid=!this.pinned||values.length===1&&validUuid(this.expected);this.allowed=!this.pinned;this.message='이 Slack 알림의 실행 자료와 현재 화면이 다릅니다. 현재 화면에서는 작업을 실행하지 않습니다. 원래 알림의 실행 자료를 확인해 주세요.';}
    observe(state){this.allowed=this.valid&&(!this.pinned||state.run_id===this.expected);return this.allowed;}
  }
  const localDateTime=value=>{const date=new Date(value);return Number.isNaN(date.getTime())?'':new Date(date.getTime()-date.getTimezoneOffset()*60000).toISOString().slice(0,16);};
  class RuleReviewEditor {
    constructor(){this.scope='';this.mode='AI';this.discount='';this.product_ids=[];this.ends_at='';this.reason='';this.review=null;this.revision=0;this.errors={};this.proposal='';}
    sync(state){
      const issue=state&&state.issue||{},campaign=state&&state.campaign||{},proposal=issue.analysis&&issue.analysis.proposed_rule||{},scope=JSON.stringify([state&&state.run_id,campaign.id,issue.id,numeric(issue.rule&&issue.rule.version)]),source=JSON.stringify(proposal);
      if(scope!==this.scope){this.scope=scope;this.mode='AI';this.discount=text(proposal.discount_percent??campaign.discount_percent);this.product_ids=[...(proposal.product_ids||campaign.products&&campaign.products.map(p=>p.id)||[])];this.ends_at=localDateTime(proposal.ends_at||campaign.ends_at);this.reason='';this.review=null;this.errors={};this.revision++;}
      else if(source!==this.proposal){this.review=null;this.revision++;if(this.mode==='AI'){this.discount=text(proposal.discount_percent??campaign.discount_percent);this.product_ids=[...(proposal.product_ids||campaign.products&&campaign.products.map(p=>p.id)||[])];this.ends_at=localDateTime(proposal.ends_at||campaign.ends_at);}}
      this.proposal=source;if(this.review&&state.rule_review&&state.rule_review.fingerprint!==this.review.fingerprint)this.review=null;
    }
    edit(field,value){if(!['mode','discount','product_ids','ends_at','reason'].includes(field))return false;const next=field==='product_ids'?[...value]:text(value);if(JSON.stringify(this[field])===JSON.stringify(next))return false;this[field]=next;this.review=null;this.revision++;delete this.errors[field];return true;}
    validate(state,now=Date.now()){
      const errors={};if(this.mode!=='EDITED')return errors;const allowed=(state.campaign.products||[]).map(p=>p.id),end=new Date(this.ends_at).getTime(),limit=new Date(state.campaign.ends_at).getTime();
      if(!this.product_ids.length||new Set(this.product_ids).size!==this.product_ids.length||this.product_ids.some(id=>!allowed.includes(id)))errors.product_ids='행사 상품을 한 개 이상 선택해 주세요.';
      if(this.discount.trim()===''||!Number.isInteger(Number(this.discount))||Number(this.discount)<1||Number(this.discount)>80)errors.discount='할인율은 1~80 사이의 정수로 입력해 주세요.';
      if(!Number.isFinite(end)||!Number.isFinite(limit)||end<=now||end>limit)errors.ends_at='현재 이후부터 원래 행사 종료 시각 이내로 선택해 주세요.';
      if(!this.reason.trim()||this.reason.trim().length>500)errors.reason='변경 이유를 1~500자로 입력해 주세요.';return errors;
    }
    payload(state,now=Date.now()){
      this.errors=this.validate(state,now);if(Object.keys(this.errors).length){const error=new Error('입력한 규칙을 확인해 주세요.');error.fields=this.errors;throw error;}
      const payload={expected_version:numeric(state.issue&&state.issue.rule&&state.issue.rule.version),mode:this.mode};if(this.mode==='EDITED'){payload.rule={discount_percent:Number(this.discount),product_ids:[...this.product_ids],ends_at:new Date(this.ends_at).toISOString()};payload.reason=this.reason.trim();}return payload;
    }
    ticket(){return {scope:this.scope,revision:this.revision};}
    accept(review,ticket,state){const issue=state&&state.issue||{},campaign=state&&state.campaign||{},scope=JSON.stringify([state&&state.run_id,campaign.id,issue.id,numeric(issue.rule&&issue.rule.version)]);if(scope!==this.scope||!review||review.issue_id!==issue.id||review.campaign_id!==campaign.id||!review.fingerprint||ticket.scope!==this.scope||ticket.revision!==this.revision||review.mode!==this.mode||numeric(review.expected_version)!==numeric(state.issue&&state.issue.rule&&state.issue.rule.version))return false;this.review=JSON.parse(JSON.stringify(review));return true;}
    canApprove(state){const issue=state&&state.issue||{},campaign=state&&state.campaign||{},scope=JSON.stringify([state&&state.run_id,campaign.id,issue.id,numeric(issue.rule&&issue.rule.version)]);return !!(scope===this.scope&&this.review&&this.review.fingerprint&&numeric(this.review.expected_version)===numeric(state&&state.issue&&state.issue.rule&&state.issue.rule.version));}
    approval(state){if(!this.canApprove(state))throw new Error('현재 입력의 예상 결과를 먼저 확인해 주세요.');return {expected_version:numeric(this.review.expected_version),review_fingerprint:this.review.fingerprint};}
  }
  class ApiClient {
    constructor(fetcher,scope) { this.fetcher = fetcher; this.scope=scope;this.token = ''; }
    async request(url, options) {
      const response = await this.fetcher(url, options);
      let data;
      try { data = await response.json(); } catch (_) { throw new Error('서버 응답을 읽지 못했습니다. 저장 상태를 다시 확인해 주세요.'); }
      if (!response.ok) {const error=new Error(text(data && (data.error || data.message)) || '요청을 처리하지 못했습니다 (' + response.status + ').');error.status=response.status;throw error;}
      return data;
    }
    async read() {
      const state = validateSnapshot(await this.request('/api/timesale', {method:'GET', cache:'no-store', credentials:'same-origin'}));
      this.token = state.request_token;if(this.scope)this.scope.observe(state);return state;
    }
    async post(action, payload) {
      if(this.scope&&!this.scope.allowed)throw new Error(this.scope.message);
      if (!actions.has(action)) throw new Error('허용되지 않은 작업입니다.');
      if (!this.token) throw new Error('먼저 현재 서버 상태를 확인해 주세요.');
      return this.request('/api/timesale/' + action, {method:'POST', cache:'no-store', credentials:'same-origin', headers:{'Content-Type':'application/json','X-VOC-Token':this.token}, body:JSON.stringify(payload || {})});
    }
  }
  function mount(doc, fetcher) {
    const currentLocation=doc.defaultView&&doc.defaultView.location?doc.defaultView.location:typeof location!=='undefined'?location:{pathname:'/timesale',search:''},runScope=new RunScope(currentLocation.search),api = new ApiClient(fetcher,runScope), presentation=new PresentationOpener(api,doc.defaultView&&doc.defaultView.location?doc.defaultView.location.pathname:typeof location!=='undefined'?location.pathname:'/timesale'), editor=new ReplyEditor(), bulk=new BulkReplies(), ruleEditor=new RuleReviewEditor(), node = id => doc.getElementById(id), feed = new Map(), quoteCards = new Map();
    let state = null, busy = false, readSequence = 0, appliedSequence = 0, timer = null, stopped = false, lastCount = -1, productKey = '', urgentKey = '', selectedDraftId = '', draftListKey = '', previousAutoComplete = null, lastAutoFocusKey = '', replyBusy=false, selectedBulkCase='', bulkEntriesKey='', presentationAnnouncementKey='', ruleProductKey='';
    if(presentation.active){doc.body.classList.add('presentation-mode');node('developer-controls').hidden=false;node('developer-controls').appendChild(node('scenario-controls'));}
    const set = (id, value) => { const element = node(id); if (element && element.textContent !== text(value)) element.textContent = text(value); };
    const create = (tag, className, value) => { const element = doc.createElement(tag); if (className) element.className = className; if (value !== undefined) element.textContent = text(value); return element; };
    const append = (parent, ...children) => { children.forEach(child => parent.appendChild(child)); return parent; };
    function buttonState() { const available = controls(state); Object.keys(available).forEach(key => { const element=node(key === 'submit' ? 'submit-inquiry' : key === 'retry' ? 'retry-ai' : key); if(element) element.disabled = busy || !available[key]; });node('approve').disabled=busy||!available.approve||!ruleEditor.canApprove(state);node('rule-preview').disabled=busy||!available.approve;const row=selectedReplyRow();node('urgent-draft-select').disabled=replyBusy;node('publish-reply').disabled=busy||!row||bulk.locked||!editor.canPublish(row);if(row){const entry=editor.entry(row);node('public-reply-body').readOnly=replyBusy||bulk.locked||!!entry.pending||!editor.allowed(row);}node('slack-run-warning').hidden=runScope.allowed;if(!runScope.allowed){set('slack-run-warning',runScope.message);set('next-action-title','Slack 알림의 실행 자료 확인이 필요합니다.');set('next-action-detail',runScope.message);doc.querySelectorAll('button,select').forEach(element=>element.disabled=true);doc.querySelectorAll('textarea,input').forEach(element=>element.readOnly=true);} }
    function showError(error, uncertain) { set('action-message', message(error.message || error) + (uncertain ? '\n결과가 불명확하면 아래 저장 상태를 먼저 확인해 주세요. 자동 재전송하지 않습니다.' : '')); node('action-message').classList.add('error'); }
    function showMessage(value) { set('action-message',value); node('action-message').classList.remove('error'); }
    function list(id, values, emptyText) {
      const target=node(id), entries=Array.isArray(values) ? values : values ? [values] : [], signature=JSON.stringify(entries);
      if(target.dataset.signature === signature) return;
      target.dataset.signature=signature; target.replaceChildren();
      if(!entries.length) target.appendChild(create('li','muted',emptyText));
      else entries.forEach(value=>target.appendChild(create('li','',message(value))));
    }
    function localLink(id, value) {
      const target=node(id),base=publicWorkspaceBase();let mounted=false;try{const url=new URL(value);mounted=!!base&&url.origin===base.origin&&!url.username&&!url.password&&(url.pathname.startsWith('/voc/')||url.pathname.startsWith('/support/'));}catch(_){}
      if(mounted||!base&&typeof value === 'string' && /^http:\/\/127\.0\.0\.1(?::\d{1,5})?(?:\/|$)/.test(value)) { target.href=value;target.target='_blank';target.rel='noopener';target.hidden=false; }
      else {target.hidden=true;target.removeAttribute('href');}
    }
    function attendAutomation(key) {
      const panel=node('automation-panel');if(lastAutoFocusKey===key||panel.hidden)return;lastAutoFocusKey=key;
      const active=doc.activeElement;if(active&&['INPUT','SELECT','TEXTAREA'].includes(active.tagName))return;
      panel.scrollIntoView({behavior:'auto',block:'start'});panel.focus({preventScroll:true});
    }
    function renderBulkEntry() {
      const batch=bulk.snapshot,entries=batch&&batch.entries||[];if(!entries.length){set('bulk-entry-body','검토할 등록 대상이 없습니다.');node('bulk-customer-link').hidden=true;return;}
      if(!entries.some(e=>e.case_identity===selectedBulkCase))selectedBulkCase=entries[0].case_identity;node('bulk-entry-select').value=selectedBulkCase;const entry=entries.find(e=>e.case_identity===selectedBulkCase);
      set('bulk-entry-meta',text(entry.product_name)+' · 확인된 금액 '+money(entry.amount)+' · '+({PENDING:'등록 전',REGISTERED:'등록 확인',HELD:'확인 보류'}[entry.status]||'상태 확인 중'));set('bulk-entry-body',entry.body);const currentInquiry=state&&(state.inquiries||[]).find(row=>row.case_identity===entry.case_identity),link=customerCaseLink(currentInquiry||entry);node('bulk-customer-link').hidden=!link;if(link)node('bulk-customer-link').href=link;else node('bulk-customer-link').removeAttribute('href');
    }
    function renderBulk(data,refreshState=true) {
      if(refreshState)bulk.sync(data);const panel=node('bulk-panel');panel.hidden=!bulk.initialized&&!bulk.snapshot;if(panel.hidden)return;
      for(const field of ['opening','closing']){const area=node('bulk-'+field);if(area.value!==bulk[field])area.value=bulk[field];area.readOnly=bulk.locked||busy;}
      const batch=bulk.snapshot,progress=bulkProgress(batch),hasRows=(data.inquiries||[]).some(row=>row.matched===true&&row.status==='RESOLVED');
      node('bulk-preview').disabled=busy||!hasRows||!bulk.canPreview();node('bulk-publish').disabled=busy||!bulk.canPublish();node('bulk-retry').disabled=busy||!bulk.canRetry();node('bulk-retry').hidden=!batch||!['PARTIAL','INTERRUPTED'].includes(batch.state);node('bulk-publish').hidden=!!batch&&batch.state!=='PREVIEW';node('bulk-result').hidden=!batch;node('bulk-snapshot').hidden=!batch;node('bulk-error').hidden=!bulk.error&&!bulk.unknown;set('bulk-error',bulk.error+(bulk.unknown?'\n원래 미리보기와 요청을 보존했습니다. 자동 재등록하지 않습니다. 저장된 상태를 먼저 확인해 주세요.':''));node('bulk-check').hidden=!bulk.unknown;node('bulk-check').disabled=busy;
      set('bulk-edit-note',bulk.invalidated?'등록 전 확인에서 변경된 조건이 발견됐습니다. 현재 조건으로 미리보기를 다시 확인해 주세요.':bulk.changed?'공통 안내를 수정했습니다. “문의별 답변 미리보기”를 다시 확인해야 등록할 수 있습니다.':bulk.locked?'현재 검토한 묶음의 등록 결과를 확인하고 있습니다.':'상품별 금액과 고객별 본문을 미리보기에서 확인해 주세요.');
      if(!batch)return;if(bulk.changed||bulk.invalidated){set('next-action-title','공통 안내와 현재 조건을 미리보기에서 다시 확인해 주세요.');set('next-action-detail','수정 전 미리보기는 등록하지 않습니다. 문의별 본문을 다시 검토한 뒤 등록할 수 있습니다.');}node('bulk-result').className='bulk-result '+(progress.complete?'complete':'');set('bulk-result-title',progress.title);set('bulk-result-detail',progress.complete?(data.source_mode==='SALESFORCE'?'검토한 '+progress.registered+'건의 공개 답변과 비공개 처리 결과를 원래 Salesforce 문의에서 확인했습니다. 이메일·문자는 발송하지 않았습니다.':'검토한 '+progress.registered+'건이 각 고객 문의에 등록된 것을 확인했습니다. 이메일·문자는 발송하지 않았습니다.'):progress.running?'진행 중인 묶음은 그대로 유지합니다. 추가 등록 버튼을 누르지 않아도 됩니다.':['PARTIAL','INTERRUPTED'].includes(batch.state)?'성공한 답변을 다시 등록하지 않습니다. 아래 보류된 문의를 확인하고 원래 묶음만 재시도할 수 있습니다.':'아래 전체 본문을 문의별로 확인한 뒤 등록해 주세요.');set('bulk-total',progress.total+'건');set('bulk-registered',progress.registered+'건');set('bulk-remaining',(progress.pending+progress.held)+'건');set('bulk-exclusion-summary','이미 답변한 문의 '+progress.alreadyRegistered+'건 · 등록 대상 제외 '+progress.excluded+'건');set('bulk-publish','검토한 '+progress.total+'건 한 번에 등록');
      const productLines=bulkProductSummary(batch).map(group=>group.product_name+' · '+money(group.amount)+' · '+group.count+'건');list('bulk-products',productLines,'검토할 등록 대상이 없습니다.');
      const entries=batch.entries||[],key=text(batch.batch_id)+'|'+entries.map(e=>e.case_identity).join('|');if(key!==bulkEntriesKey){node('bulk-entry-select').replaceChildren();entries.forEach((entry,index)=>{const option=create('option','',(index+1)+'. '+text(entry.product_name)+' · '+money(entry.amount)+' · '+inquiryReference((data.inquiries||[]).find(row=>row.case_identity===entry.case_identity)||entry).slice(0,32));option.value=entry.case_identity;node('bulk-entry-select').appendChild(option);});bulkEntriesKey=key;}renderBulkEntry();
      const excluded=(batch.excluded||[]).map(entry=>text(entry.case_identity)+' · '+text(entry.reason)),held=entries.filter(entry=>entry.status==='HELD').map(entry=>text(entry.product_name)+' · '+text(entry.case_identity)+' · '+text(entry.error||'등록 상태 확인 필요'));node('bulk-excluded-details').hidden=!excluded.length;list('bulk-excluded-list',excluded,'제외한 문의가 없습니다.');node('bulk-held-details').hidden=!held.length;list('bulk-held-list',held,'보류된 문의가 없습니다.');
    }
    async function bulkAction(action) {
      if(busy||bulk.busy||!runScope.allowed)return;let payload;try{payload=bulk.begin(action);}catch(error){showError(error,false);return;}
      busy=true;appliedSequence=++readSequence;buttonState();renderBulk(state,false);
      let posted=false;try{await api.post('bulk-'+(action==='publish'?'publish':action==='retry'?'retry':'preview'),payload);posted=true;const data=await api.read();bulk.finish(data);appliedSequence=++readSequence;render(data);}
      catch(error){if(!posted&&error.status>=400&&error.status<500)bulk.reject(message(error.message||error));else bulk.fail(message(error.message||error));}
      finally{busy=false;renderBulk(state,false);buttonState();}
    }
    async function checkBulk() {
      if(busy)return;busy=true;try{const data=await api.read();bulk.sync(data);appliedSequence=++readSequence;render(data);}catch(error){bulk.error=message(error.message||error);}finally{busy=false;renderBulk(state,false);buttonState();}
    }
    function selectedReplyRow() {return state&&(state.inquiries||[]).find(row=>text(row.case_identity||row.id)===selectedDraftId);}
    function renderPublicReply(row) {
      const entry=editor.entry(row),history=Array.isArray(row.public_replies)?row.public_replies:[],latest=entry.receipt||history[history.length-1],availability=replyAvailability(row,entry.receipt),area=node('public-reply-body');
      if(area.value!==entry.body)area.value=entry.body;area.readOnly=replyBusy||bulk.locked||!!entry.pending||!editor.allowed(row);node('publish-reply').disabled=busy||bulk.locked||!editor.canPublish(row);node('publish-reply').textContent=entry.phase==='IN_FLIGHT'?'답변 등록 확인 중…':entry.pending?'동일 요청으로 답변 등록 다시 확인':entry.receipt&&!entry.dirty?'답변 등록 완료':'고객 문의에 답변 등록';
      set('public-reply-length',entry.body.length.toLocaleString('ko-KR')+' / 2,000자');set('reply-visibility',availability.visibility);if(availability.unavailable)node('publish-reply').textContent='답변 등록 상태 확인 보류';
      let status=entry.phase==='IN_FLIGHT'?'선택한 문의의 답변 등록 결과를 확인하고 있습니다.':entry.pending?(entry.error+'\n같은 요청과 본문을 보존했습니다. 자동 재등록하지 않습니다. 저장 결과를 확인하거나 동일 요청으로 다시 확인해 주세요.'):entry.receipt&&!entry.dirty?'같은 고객 문의에 답변이 등록된 것을 확인했습니다.':entry.dirty?'수정 중인 답변입니다. 아직 고객 문의에 등록하지 않았습니다.':editor.allowed(row)?'내용을 검토한 뒤 “고객 문의에 답변 등록”을 누르세요.':'현재 문의에는 답변을 등록할 수 없습니다.';
      set('public-reply-status',availability.unavailable?availability.notice:status);node('public-reply-status').classList.toggle('error',availability.unavailable||!!entry.pending&&entry.phase!=='IN_FLIGHT');node('public-reply-result').querySelector('h3').textContent=availability.unavailable?'이전에 확인한 등록 답변 · 현재 상태 확인 보류':'고객 문의에 등록된 답변';node('public-reply-result').hidden=!latest;
      if(latest){set('public-reply-at',(availability.unavailable?'이전에 확인한 등록 시각 ':'등록 시각 ')+time(latest.at)+(latest.author?' · '+latest.author:''));set('public-reply-confirmed-body',latest.body);}
      const link=customerCaseLink(row);node('customer-case-link').hidden=!latest||!link;if(latest&&link)node('customer-case-link').href=link;else node('customer-case-link').removeAttribute('href');
    }
    async function publishReply() {
      if(busy||replyBusy||bulk.locked||!runScope.allowed)return;const row=selectedReplyRow();if(!row||!editor.canPublish(row))return;
      let payload;try{payload=editor.begin(row);}catch(error){showError(error,false);return;}
      const capturedCase=payload.case_identity;busy=true;replyBusy=true;appliedSequence=++readSequence;buttonState();renderPublicReply(row);
      try{await api.post('public-reply',payload);const data=await api.read();editor.reconcile(data);const entry=editor.entries.get(capturedCase);if(entry.pending)editor.unknown(capturedCase,'서버에 등록된 동일 요청과 본문을 아직 확인하지 못했습니다.');appliedSequence=++readSequence;render(data);}
      catch(error){editor.unknown(capturedCase,message(error.message||error));}
      finally{busy=false;replyBusy=false;const selected=selectedReplyRow();if(selected)renderPublicReply(selected);buttonState();}
    }
    function renderUrgentDrafts(data) {
      const rows=urgentDrafts(data),panel=node('urgent-drafts'),approved=data.issue&&data.issue.rule&&['APPROVED','ACTIVE','APPLIED'].includes(data.issue.rule.status);panel.hidden=!rows.length&&!approved;node('urgent-draft-content').hidden=!rows.length;node('urgent-draft-empty').hidden=!!rows.length;set('urgent-draft-total',rows.length);if(!rows.length)return;
      if(!rows.some(row=>text(row.case_identity||row.id)===selectedDraftId))selectedDraftId=text(rows[0].case_identity||rows[0].id);
      const key=rows.map(row=>text(row.case_identity||row.id)).join('|');
      if(key!==draftListKey){node('urgent-draft-select').replaceChildren();rows.forEach((row,index)=>{const option=create('option','',(index+1)+'. '+inquiryReference(row).slice(0,32)+' · '+text(row.body).slice(0,34));option.value=text(row.case_identity||row.id);node('urgent-draft-select').appendChild(option);});draftListKey=key;}
      node('urgent-draft-select').value=selectedDraftId;const row=rows.find(row=>text(row.case_identity||row.id)===selectedDraftId),product=(data.campaign.products||[]).find(p=>p.id===row.product_id),proof=row.resolution||row.after_quote||{};
      const amount=proof.checkout_price!==undefined&&proof.checkout_price!==null&&Number.isFinite(Number(proof.checkout_price))?' · 확인된 결제 금액 '+money(proof.checkout_price):'';
      set('urgent-draft-meta',(product?product.name:'상품 연결 확인 필요')+amount+' · '+time(row.received_at)+' 접수');set('urgent-draft-body',row.body);set('urgent-draft-text',row.draft);set('urgent-draft-rule',(row.rule_version?'이 문의에 적용한 규칙 v'+row.rule_version+' · ':'')+'저장된 고객별 자동 생성 원초안 · '+(row.public_reply_unavailable?'고객 답변 등록 상태 확인 보류':(row.public_replies||[]).length?'고객 문의에 공개 답변 등록됨':'고객 미발송'));renderPublicReply(row);
    }
    function renderAutomation(data) {
      const view=automationPresentation(data),panel=node('automation-panel'),approved=data.issue&&data.issue.rule&&['APPROVED','ACTIVE','APPLIED'].includes(data.issue.rule.status);
      panel.hidden=!view.present||!approved;panel.className='automation-panel '+(view.complete?'complete':view.failed?'failed':'');set('automation-title',view.title);set('automation-detail',view.detail);set('automation-confirmed',view.excluded?'선택 '+view.eligible+'건 / 제외 '+view.excluded+'건':numeric(view.confirmed)+'건');set('automation-resolved',numeric(view.resolved)+'건');set('automation-drafts',numeric(view.drafts)+'건');set('automation-at',view.completedAt?'확인 시각 '+time(view.completedAt):'진행 상태와 처리 기록을 자동으로 확인합니다.');node('view-drafts').hidden=!urgentDrafts(data).length;
      node('apply').hidden=view.present?!view.failed:false;set('apply',view.present?'중단된 자동 처리 다시 확인':'승인 규칙 적용·결과 확인');
      if(previousAutoComplete!==null&&!previousAutoComplete&&view.complete)attendAutomation('complete:'+view.ruleVersion);previousAutoComplete=view.complete;
    }
    function renderSlack(data) {
      const info=slackNotificationView(data);set('slack-notification-status',info.title);set('slack-notification-detail',info.detail);set('slack-update-status',info.update);set('slack-verification-status',info.verification);node('slack-notification-panel').classList.toggle('warning',info.warning);set('slack-posted-at',info.postedAt?'접수 시각 '+time(info.postedAt):'');set('slack-updated-at',info.updatedAt?'수정 접수 시각 '+time(info.updatedAt):'');
      for(const [id,url] of [['slack-issue-link',info.link],['slack-message-link',info.permalink]]){node(id).hidden=!url;if(url){node(id).href=url;if(id==='slack-issue-link')node(id).target='_top';}else node(id).removeAttribute('href');}
    }
    function renderSalesforce(data) {
      const view=salesforceSourceView(data),panel=node('salesforce-source-panel');if(panel)panel.hidden=!view.enabled;if(!view.enabled)return;
      set('salesforce-created',view.created===null?'확인 중':view.created+'건');set('salesforce-collected',view.collected===null?'확인 중':view.collected+'건');set('salesforce-recorded',view.recorded+'건');
      set('salesforce-source-status',view.complete?'Salesforce 원래 문의의 답변·처리 결과 기록을 모두 확인했습니다.':'Salesforce 등록 → 기존 수집 → 원래 문의 결과 기록을 각각 확인합니다.');set('salesforce-source-error',view.error);if(node('salesforce-source-error'))node('salesforce-source-error').hidden=!view.error;
      set('source-scope-note','가상 문의를 Salesforce에 등록하고 기존 수집기로 가져옵니다. 할인 적용은 가상 결제 계산이며 답변·처리 결과는 원래 Salesforce 문의에 기록합니다.');
      set('presentation-source-note','Salesforce 원문을 수집합니다. 새로고침은 같은 회차를 복구하며 문의를 삭제하거나 추가 생성하지 않습니다.');
      set('public-reply-scope','등록하면 Salesforce의 원래 문의에 공개 답변과 처리 결과가 기록됩니다. 이메일·문자는 발송하지 않습니다.');
      set('bulk-public-scope','검토한 본문과 처리 결과를 Salesforce의 같은 문의에 기록하고 다시 확인합니다. 이메일·문자는 발송하지 않습니다.');
      set('public-reply-scope','선택한 Salesforce 문의에 공개 답변과 비공개 처리 결과를 기록합니다. 이메일·문자는 발송하지 않습니다.');
      if(node('scenario-controls'))node('scenario-controls').hidden=true;if(node('inquiry-form')){const form=node('inquiry-form');const details=typeof form.closest==='function'?form.closest('details'):null;(details||form).hidden=true;}if(node('followup'))node('followup').hidden=true;
    }
    function renderPresentation(data) {
      const panel=node('presentation-panel');panel.hidden=!presentation.active;if(!presentation.active)return;
      presentation.observe(data);const view=presentationView(data),meta=data.presentation||{},announcementKey=text(view.phase||meta.state)+'|'+text(meta.scheduled_at)+'|'+text(meta.last_error)+'|'+presentation.error;if(announcementKey!==presentationAnnouncementKey){presentationAnnouncementKey=announcementKey;set('presentation-announcement',presentation.error?'가상 문의 자동 유입 준비 결과 확인 보류':view.failed?view.title:meta.state==='SCHEDULED'?'가상 문의 자동 유입 시작이 예약됐습니다. 예정 시각 '+time(meta.scheduled_at):view.phase==='INTAKE_COMPLETED'?view.title:view.phase==='INTAKE_PAUSED'?view.title:meta.state==='STARTED'?'가상 문의 자동 유입 시작 기록을 확인했습니다. 고객 문의를 확인합니다.':'가상 문의 자동 유입 시작을 준비하고 있습니다.');}panel.classList.toggle('failed',view.failed||!!presentation.error);set('presentation-state',presentation.error?'가상 문의 자동 유입 준비 결과 확인 보류':view.title);set('presentation-detail',presentation.error||view.detail);set('page-title','타임세일 실시간 이슈 관제');
      if(!(data.inquiries||[]).length){set('next-action-title',presentation.error?'가상 문의 자동 유입 준비 결과 확인 보류':view.title);set('next-action-detail',presentation.error||view.detail);}
    }
    function renderRuleReview(data){
      const available=controls(data).approve,approved=data.issue&&data.issue.rule&&['APPROVED','ACTIVE','APPLIED'].includes(data.issue.rule.status),panel=node('rule-review-editor');panel.hidden=!analysisReady(data);node('rule-review-inputs').hidden=!!approved;const selected=data.issue&&data.issue.rule&&(data.issue.rule.eligible_products||data.issue.rule.product_ids),limited=!!(approved&&(data.legacy_revision_allowed===false||data.rule_review&&data.rule_review.mode==='EDITED'||Array.isArray(selected)&&selected.length<(data.campaign.products||[]).length));node('revision-section').hidden=limited;node('rule-revision-note').hidden=!limited;
      const value=(id,next)=>{if(node(id).value!==text(next))node(id).value=text(next);};node('rule-mode-ai').checked=ruleEditor.mode==='AI';node('rule-mode-edited').checked=ruleEditor.mode==='EDITED';node('rule-edit-fields').hidden=ruleEditor.mode!=='EDITED';
      value('rule-discount',ruleEditor.discount);value('rule-ends-at',ruleEditor.ends_at);value('rule-reason',ruleEditor.reason);node('rule-ends-at').max=localDateTime(data.campaign.ends_at);set('rule-end-hint','원래 행사 종료: '+new Date(data.campaign.ends_at).toLocaleString('ko-KR')+' · 현재 기기 시각 기준으로 입력합니다.');
      const products=data.campaign.products||[],key=JSON.stringify(products);if(key!==ruleProductKey){ruleProductKey=key;const target=node('rule-product-options');target.replaceChildren();products.forEach((product,index)=>{const label=create('label','rule-review-choice'),input=create('input','');input.type='checkbox';input.id='rule-product-'+index;input.value=product.id;input.setAttribute('aria-describedby','rule-products-error');label.setAttribute('for',input.id);input.addEventListener('change',()=>{const ids=[...ruleEditor.product_ids].filter(id=>id!==product.id);if(input.checked)ids.push(product.id);ruleChanged('product_ids',ids);});append(label,input,create('span','',product.name));target.appendChild(label);});}
      products.forEach((product,index)=>{const input=node('rule-product-'+index);if(input){input.checked=ruleEditor.product_ids.includes(product.id);input.disabled=!available;input.setAttribute('aria-invalid',ruleEditor.errors.product_ids?'true':'false');}});
      for(const id of ['rule-mode-ai','rule-mode-edited','rule-discount','rule-ends-at','rule-reason'])node(id).disabled=!available;
      for(const [field,id] of [['product_ids','rule-products-error'],['discount','rule-discount-error'],['ends_at','rule-ends-error'],['reason','rule-reason-error']]){set(id,ruleEditor.errors[field]||'');const control={discount:'rule-discount',ends_at:'rule-ends-at',reason:'rule-reason'}[field];if(control)node(control).setAttribute('aria-invalid',ruleEditor.errors[field]?'true':'false');}
      const review=ruleEditor.review||(approved?data.rule_review:null);node('rule-review-result').hidden=!review;if(review){const source=review.source_proposal||data.issue&&data.issue.analysis&&data.issue.analysis.proposed_rule||{};set('rule-review-result-title',approved?'승인 시 검토한 예상 결과 · 기록 보존':'승인 전 예상 결과 · 아직 적용하지 않았습니다.');set('rule-review-comparison','AI 원안 '+numeric(source.discount_percent)+'% → '+(review.mode==='EDITED'?'수정한 규칙 ':'AI 원안 그대로 ')+numeric(review.rule.discount_percent)+'%');const names=ids=>(ids||[]).map(id=>(data.campaign.products||[]).find(p=>p.id===id)).filter(Boolean).map(p=>p.name).join(' · ');set('rule-review-products','AI 원안 대상: '+names(source.product_ids)+' → 최종 적용: '+names(review.rule.product_ids));set('rule-review-period','시작: 승인 즉시 · 원래 행사 종료 '+new Date(data.campaign.ends_at).toLocaleString('ko-KR')+' → 승인 규칙 종료 '+new Date(review.rule.ends_at).toLocaleString('ko-KR'));set('rule-review-reason',review.reason?'변경 이유: '+review.reason:'AI 제안의 적용 상품과 할인율을 그대로 사용합니다.');const list=node('rule-review-prices');list.replaceChildren();(review.prices||[]).forEach(row=>list.appendChild(create('li','',row.product_name+' · 원래 광고 '+money(row.advertised_price)+' → '+(row.included?'승인 후 예상 '+money(row.preview_price):'승인 대상 제외 · 미해결 유지'))));}
      set('approve',!available?'규칙 승인 상태 확인':!review?'예상 결과 확인 후 승인':ruleEditor.mode==='EDITED'?'수정한 규칙 승인':'제안 그대로 승인');
    }
    function ruleChanged(field,value){if(ruleEditor.edit(field,value)){node('rule-review-error').hidden=true;set('rule-review-status','입력이 변경되어 이전 예상 결과를 승인할 수 없습니다. 예상 결과를 다시 확인해 주세요.');if(state)renderRuleReview(state);buttonState();}}
    async function previewRule(){
      if(busy||!state||!runScope.allowed)return;let payload;try{payload=ruleEditor.payload(state);}catch(error){node('rule-review-error').hidden=false;const target=node('rule-review-error');target.replaceChildren();for(const [field,detail] of Object.entries(ruleEditor.errors)){const link=create('a','',detail);link.href='#'+({product_ids:'rule-product-0',discount:'rule-discount',ends_at:'rule-ends-at',reason:'rule-reason'}[field]);target.appendChild(link);}renderRuleReview(state);node('rule-review-error').focus();return;}
      const ticket=ruleEditor.ticket();busy=true;node('rule-review-editor').setAttribute('aria-busy','true');ruleEditor.review=null;appliedSequence=++readSequence;buttonState();set('rule-preview','예상 결과 확인 중…');set('rule-review-status','입력한 범위의 예상 금액을 확인하고 있습니다. 아직 적용하지 않습니다.');node('rule-review-error').hidden=true;
      try{const data=validateSnapshot(await api.post('rule-preview',payload));const accepted=ruleEditor.accept(data.rule_review,ticket,data);render(data);set('rule-review-status',accepted?'상품별 예상 금액과 적용 범위를 확인한 뒤 최종 승인해 주세요.':'확인 도중 입력이 바뀌었습니다. 현재 값으로 예상 결과를 다시 확인해 주세요.');}
      catch(error){node('rule-review-error').hidden=false;set('rule-review-error',message(error.message)+' 입력값은 보존했습니다. 자동으로 다시 요청하지 않습니다.');}
      finally{busy=false;node('rule-review-editor').setAttribute('aria-busy','false');set('rule-preview','예상 결과 확인');buttonState();}
    }
    function renderQuotes(data) {
      const target=node('quote-list'), products=data.campaign.products || [], keys=new Set();
      data.quotes.forEach(quote=>{
        const key=text(quote.product_id); keys.add(key); let card=quoteCards.get(key);
        if(!card) {
          const root=create('article','quote-card'),name=create('p','quote-product'),pair=create('div','price-pair rule-review-price-grid'),advertised=create('div',''),actual=create('div','checkout');
          const expectedValue=create('strong',''),ruleValue=create('strong',''),approved=create('div',''),actualValue=create('strong',''),result=create('p','quote-result');
          append(advertised,create('span','','원래 광고 가격'),expectedValue);append(approved,create('span','','승인 기준 가격'),ruleValue);append(actual,create('span','','가상 결제 화면'));actual.appendChild(actualValue);append(pair,advertised,approved,actual);append(root,name,pair,result);target.appendChild(root);
          card={root,name,expectedValue,ruleValue,actualValue,actual,result};quoteCards.set(key,card);
        }
        const product=products.find(p=>text(p.id)===key)||{},presentation=quotePresentation(quote),different=presentation.different,verified=presentation.verified;
        card.name.textContent=text(product.name||key);card.expectedValue.textContent=hasAmount(quote.advertised_price)?money(quote.advertised_price):quote.comparison_basis==='APPROVED_RULE'||data.rule_review&&data.rule_review.mode==='EDITED'?'원광고 확인 필요':money(quote.expected_price);card.ruleValue.textContent=quote.included===false?'승인 대상 제외':data.issue&&data.issue.rule&&['APPROVED','ACTIVE','APPLIED'].includes(data.issue.rule.status)?money(quote.expected_price):'아직 승인 전';card.actualValue.textContent=presentation.checkout;card.actual.className='checkout '+(different?'bad':verified?'good':'');card.result.className='quote-result '+(different?'bad':verified?'good':'');
        card.result.textContent=presentation.caption;
      });
      quoteCards.forEach((card,key)=>{if(!keys.has(key)){card.root.remove();quoteCards.delete(key);}});
      if(!data.quotes.length && !target.childNodes.length) target.appendChild(create('p','empty','가상 할인 계산 결과를 기다리고 있습니다.'));
    }
    function renderFeed(data) {
      const target=node('inquiry-list'), rows=data.inquiries, ids=new Set();
      if(rows.length && !feed.size) target.replaceChildren();
      rows.forEach(row=>{
        const key=text(row.case_identity||row.id);ids.add(key);let card=feed.get(key);
        if(!card) {
          const root=create('article','inquiry-card'),meta=create('div','inquiry-meta'),id=create('span',''),at=create('time',''),body=create('p','inquiry-body'),tags=create('div','inquiry-tags');
          const category=create('span','badge subtle'),match=create('span','badge'),status=create('span','badge subtle'),details=create('details',''),draft=create('p','draft-text'),note=create('p','draft-note'),aiDetails=create('details','ai-evidence'),aiReason=create('p','ai-reason-text'),aiQuote=create('blockquote','ai-quote-text');
          append(meta,id,at);append(tags,category,match,status);append(details,create('summary','','답변 초안과 적용 규칙 보기'),draft,note);append(aiDetails,create('summary','','AI가 연결한 이유와 원문 근거'),aiReason,aiQuote);append(root,meta,body,tags,aiDetails,details);target.prepend(root);card={root,id,at,body,category,match,status,details,draft,note,aiDetails,aiReason,aiQuote};feed.set(key,card);
        }
        card.id.textContent=inquiryReference(row);card.at.textContent=time(row.received_at);card.at.dateTime=text(row.received_at);card.body.textContent=text(row.body);card.category.textContent=text(row.category||'분류 확인 중');const classification=inquiryClassification(row,!!(data.ai&&data.ai.mode==='LIVE_LLM'));card.match.textContent=classification.label;card.match.className='badge '+classification.kind;card.aiDetails.hidden=!row.ai_reason&&!row.ai_quote;card.aiReason.textContent=text(row.ai_reason);card.aiQuote.textContent=text(row.ai_quote);card.aiQuote.hidden=!row.ai_quote;card.status.textContent=states[row.status]||text(row.status||'접수');
        const draft=row.draft&&typeof row.draft==='object'?message(row.draft):text(row.draft);
        card.details.hidden=!draft;card.draft.textContent=draft;card.note.textContent=(row.rule_version?'적용 규칙 v'+text(row.rule_version)+' · ':'')+'저장된 초안 · '+(row.public_reply_unavailable?'답변 등록 상태 확인 보류':(row.public_replies||[]).length?'고객 문의 답변 등록 '+row.public_replies.length+'건':'고객 미발송');
      });
      feed.forEach((card,key)=>{if(!ids.has(key)){card.root.remove();feed.delete(key);}});
      if(lastCount!==rows.length) {set('feed-announcement','문의 '+rows.length+'건 접수됨. 공통 이슈 연결 '+rows.filter(row=>row.matched).length+'건.');lastCount=rows.length;}
    }
    function render(data) {
      state=data;ruleEditor.sync(data);editor.reconcile(data);doc.body.classList.add('connected');doc.body.classList.remove('disconnected');
      set('connection-status',data.scenario.running?'문의 수신 중 · 서버 연결됨':'서버 연결됨');set('last-updated','마지막 조회 '+time(new Date().toISOString()));
      const ai=aiPresentation(data),complete=numeric(data.scenario.total)>0&&numeric(data.scenario.delivered)>=numeric(data.scenario.total);set('scenario-summary',(data.scenario.running?'타임세일 관련 문의를 계속 수신하고 있습니다. ':complete?'준비한 문의를 모두 수신했습니다. ':numeric(data.scenario.delivered)>0?'문의 유입을 멈춘 상태입니다. ':'시작하면 다양한 표현의 타임세일 문의를 접수합니다. ')+numeric(data.scenario.delivered)+' / '+numeric(data.scenario.total)+'건'+(ai.live?' · AI 의미 분류는 수신과 별도로 진행합니다.':''));set('ai-state',ai.stateLabel);node('ai-state').className='badge '+(ai.error?'urgent':ai.pending?'wait':'');set('ai-received',data.inquiries.length+'건');set('ai-classified',ai.classified+'건');set('ai-pending',ai.pending+'건');set('ai-call-record',ai.caption);set('ai-parallel',ai.parallel);node('ai-parallel').hidden=!ai.parallel;const next=nextAction(data,presentation.active);set('next-action-title',next.title);set('next-action-detail',next.detail);node('ai-error').hidden=!ai.error;node('retry-ai').hidden=!(data.ai&&data.ai.state==='FAILED');set('ai-error',ai.error?ai.error+'\nAI 결과를 코드 판정으로 대체하지 않습니다.':'');
      set('start',numeric(data.scenario.delivered)>0?'테스트 문의 유입 이어서 시작':'테스트 문의 유입 시작');set('feed-state',data.scenario.running?'수신 중':ai.pending?'수신 기록 · AI 확인 중':'현재 저장 기록');set('inquiry-total',data.inquiries.length);set('campaign-name',data.campaign.title||'가상 타임세일');set('campaign-badge','가상 행사 · '+numeric(data.campaign.discount_percent)+'%');
      localLink('legacy-operations',data.legacy_operations_url);localLink('legacy-customer',data.legacy_customer_url);renderQuotes(data);renderFeed(data);
      const products=data.campaign.products||[], nextProductKey=products.map(p=>p.id+':'+p.name).join('|');
      if(productKey!==nextProductKey) {const selected=node('product').value;node('product').replaceChildren();products.forEach(product=>{const option=create('option','',product.name||product.id);option.value=product.id;node('product').appendChild(option);});if(products.some(p=>p.id===selected))node('product').value=selected;productKey=nextProductKey;}
      const issue=data.issue, rule=issue&&issue.rule||{}, count=issue?numeric(issue.count):0,threshold=issue?numeric(issue.threshold):20,urgent=!!issue&&(count>=threshold&&threshold>0||['URGENT','WAITING_APPROVAL'].includes(issue.status)),resolved=isResolved(data)&&(!data.automation||automationPresentation(data).complete),analysis=issue&&issue.analysis||{};
      set('issue-description',ai.live?'AI가 원문과 연결된 행사·상품·발생 시점을 보고 묶은 문의만 집계합니다.':'원문과 연결된 행사·상품·발생 시점을 함께 확인합니다.');set('issue-title',issue?issue.title||'타임세일 할인 미적용':'아직 감지된 이슈가 없습니다');set('issue-status',issue?states[issue.status]||issue.status:'감시 대기');node('issue-status').className='badge '+(resolved?'':urgent?'urgent':'wait');node('issue-panel').classList.toggle('urgent',urgent&&!resolved);set('issue-count',count);set('threshold',threshold||'—');set('window-label',issue?'최근 '+(numeric(issue.window_seconds)/60)+'분 기준':'집계 기준 확인 중');
      const progress=node('issue-progress');progress.setAttribute('aria-valuemax',text(threshold||20));progress.setAttribute('aria-valuenow',text(Math.min(count,threshold||20)));progress.setAttribute('aria-valuetext',count+'건 / 긴급 기준 '+threshold+'건');node('progress-fill').style.width=Math.min(100,threshold?count/threshold*100:0)+'%';
      set('threshold-note',resolved?'긴급 기준 도달 이력을 유지합니다. 해결 여부는 할인 적용을 다시 확인해 판단합니다.':count===threshold-1?'긴급 기준까지 1건 남았습니다. 다음 관련 문의에서 기준 도달 여부를 확인합니다.':'같은 문의의 재수신은 추가 집계하지 않습니다.');
      const notification=issue&&issue.notification||{},notified=notification.sent===true;node('urgent-alert').hidden=!notified;node('urgent-alert').querySelector('strong').textContent=resolved?'긴급 알림 이력 · 해결 확인':'긴급 이슈 · 담당자 확인이 필요합니다';set('alert-detail',notificationSummary(data)+'. '+(resolved?'할인 적용 결과를 확인했습니다.':analysisReady(data)?'대응 제안이 준비됐습니다. 적용 범위를 확인하고 규칙을 결정해 주세요.':'긴급 알림은 보냈고 대응안을 조사 중입니다.'));
      const newUrgentKey=notified?text(issue.id)+':'+text(notification.at):'';if(newUrgentKey&&newUrgentKey!==urgentKey){urgentKey=newUrgentKey;set('feed-announcement','긴급 이슈가 등록되었습니다. 담당자 확인이 필요합니다.');}
      set('analysis-mode',ai.live?(ai.called?'AI가 연결한 공통 이슈 '+count+'건 · '+ai.caption:ai.caption):(data.analysis_mode?'분석 방식: '+text(data.analysis_mode):ai.caption));const ready=analysisReady(data),analysisFailed=analysis.state==='FAILED'||!!ai.error;set('analysis-state',ready?'분석 결과 준비됨 · 담당자가 근거를 검토해 주세요.':analysisFailed?'AI 분석 확인 보류 · 규칙 승인을 진행할 수 없습니다.':notified?'긴급 알림은 등록됐습니다. AI가 원인과 대응을 분석 중이며, 결과가 준비된 뒤 승인할 수 있습니다.':'문의 의미 분류와 분석을 기다리고 있습니다.');node('analysis-state').className='analysis-state '+(analysisFailed?'failed':ready?'':'pending');list('facts',analysis.facts,ai.live?'AI가 조사 원본을 확인한 결과를 기다리고 있습니다.':'분석할 문의와 원본을 기다리고 있습니다.');list('hypotheses',analysis.hypotheses,'원인이 확인되기 전에는 확정하지 않습니다.');set('recommendation',ready?message(analysis.recommendation)||'확인된 대응 제안이 없습니다.':analysisFailed?'AI 대응 제안 확인을 보류했습니다. 코드가 만든 제안으로 대체하지 않습니다.':'AI의 원인·대응 분석 결과가 준비되면 제안을 표시합니다.');const proposal=ready?proposalSummary(data):null;node('proposal-scope').hidden=!proposal;if(proposal){set('proposal-products',proposal.products);set('proposal-discount',proposal.discount);set('proposal-period',proposal.period);}
      const approved=['APPROVED','ACTIVE','APPLIED'].includes(rule.status);set('analysis-title',approved?'승인한 대응 제안':'담당자가 할 일');set('analysis-state',approved?'승인 당시 AI 제안 원문입니다. 현재 처리 상태는 아래 자동 처리 기록에서 확인합니다.':node('analysis-state').textContent);set('rule-badge',approved?'승인 규칙 v'+numeric(rule.version):'미승인');set('rule-scope',rule.description||rule.scope_description||((data.campaign.title||'해당 행사')+'의 대상 상품·행사 기간에 적용합니다. '+(approved?'승인 기록을 보존하며 실행 결과를 별도로 확인합니다.':'담당자가 제안과 근거를 확인한 뒤 승인합니다.')));node('rule-details').hidden=!approved;set('approved-by',rule.approved_by||'—');set('effective-at',time(rule.effective_at));
      node('resolution-panel').classList.toggle('verified',resolved);set('resolution-summary',resolved?'가상 결제 금액을 다시 조회해 승인 기준과 일치함을 확인했습니다. 관련 문의별 답변 초안과 적용 규칙을 확인할 수 있습니다.':approved?'규칙은 승인됐습니다. 적용 후 가상 결제 금액을 다시 확인해야 해결로 표시됩니다.':'승인된 규칙과 실제 할인 적용 결과를 기다리고 있습니다.');set('quote-summary',data.quotes.some(q=>!quotePresentation(q).known)?'일부 결제 금액을 확인하지 못했습니다. 확인 전에는 가격 차이나 해결 여부를 확정하지 않습니다.':resolved?'가상 할인 적용과 결과 재확인을 완료했습니다. 실제 결제는 실행하지 않았습니다.':'행사 안내와 가상 결제 화면을 비교한 결과입니다. 승인만으로 해결로 표시하지 않습니다.');
      renderRuleReview(data);renderUrgentDrafts(data);renderAutomation(data);renderBulk(data);renderPresentation(data);renderSlack(data);renderSalesforce(data);node('step-reply').classList.toggle('active',bulkProgress(data.bulk_reply).complete);const automatic=automationPresentation(data);if(approved&&automatic.present)set('resolution-summary',automatic.complete?'승인한 범위의 할인 적용·결과 확인·고객별 답변 초안 준비를 완료했습니다.':automatic.detail);const steps=[data.inquiries.length>0,!!issue,notified,approved,automatic.present?automatic.complete:resolved];['intake','detect','alert','approve','resolve'].forEach((key,index)=>{const el=node('step-'+key);el.classList.toggle('active',steps[index]);el.classList.toggle('urgent',key==='alert'&&notified&&!resolved);});buttonState();
    }
    async function refresh() {
      if(stopped||busy) return;const seq=++readSequence;
      try {let data=await api.read();data=await presentation.prepare(data);if(!busy&&seq>appliedSequence){appliedSequence=seq;render(data);}}
      catch(error){if(seq<appliedSequence)return;doc.body.classList.remove('connected');doc.body.classList.add('disconnected');set('connection-status','서버 연결 확인 필요');set('last-updated','최근 저장 화면을 유지하고 있습니다. '+message(error.message));}
    }
    async function mutate(action,payload) {
      if(busy||!state||!runScope.allowed)return;busy=true;appliedSequence=++readSequence;buttonState();if(action==='approve')set('approve','승인 기록 중…');showMessage('처리 결과를 확인하고 있습니다…');
      try {await api.post(action,payload);const data=await api.read();appliedSequence=++readSequence;render(data);showMessage({start:'시험용 문의 발생기를 시작했습니다. 가상 문의 100건이 자동으로 들어옵니다.',pause:'문의 유입을 멈췄습니다. 저장된 기록은 유지합니다.',approve:data.automation?'승인을 기록했습니다. 할인 적용·결과 확인·답변 초안 준비를 자동으로 진행합니다.':'담당자 규칙 승인을 기록했습니다. 적용 결과는 별도로 확인합니다.',apply:isResolved(data)?'할인 적용 결과를 확인했습니다. 개별 문의의 초안을 확인해 주세요.':'규칙 적용 요청을 기록했습니다. 현재 결과를 확인해 주세요.',followup:'후속 문의를 접수했습니다. 현재 규칙의 적용 결과를 확인해 주세요.',revise:'새 규칙 승인을 기록했습니다. 이전 이력은 유지합니다.',submit:'가상 문의를 접수했습니다.','retry-ai':'보류된 AI 확인 재시도를 요청했습니다. 분류와 분석 상태를 확인해 주세요.'}[action]);if(action==='submit')node('body').value='';if(action==='approve'&&data.automation)attendAutomation((automationPresentation(data).complete?'complete:':'approved:')+numeric(data.automation.rule_version));}
      catch(error){if(action==='approve'){ruleEditor.review=null;renderRuleReview(state);set('rule-review-status','승인 결과를 확인하지 못했습니다. 입력값을 보존했으며 자동 재승인하지 않습니다. 저장된 상태를 확인해 주세요.');}showError(error,true);}
      finally{busy=false;buttonState();}
    }
    node('rule-preview').addEventListener('click',previewRule);for(const [id,mode] of [['rule-mode-ai','AI'],['rule-mode-edited','EDITED']])node(id).addEventListener('change',()=>{if(node(id).checked)ruleChanged('mode',mode);});for(const [id,field] of [['rule-discount','discount'],['rule-ends-at','ends_at'],['rule-reason','reason']])node(id).addEventListener('input',()=>ruleChanged(field,node(id).value));
    node('bulk-preview').addEventListener('click',()=>bulkAction('preview'));node('bulk-publish').addEventListener('click',()=>bulkAction('publish'));node('bulk-retry').addEventListener('click',()=>bulkAction('retry'));node('bulk-check').addEventListener('click',checkBulk);node('bulk-entry-select').addEventListener('change',()=>{selectedBulkCase=node('bulk-entry-select').value;renderBulkEntry();});for(const field of ['opening','closing'])node('bulk-'+field).addEventListener('input',()=>{if(bulk.edit(field,node('bulk-'+field).value)&&state)renderBulk(state,false);});node('publish-reply').addEventListener('click',publishReply);node('public-reply-body').addEventListener('input',()=>{const row=selectedReplyRow();if(row&&editor.edit(row,node('public-reply-body').value)){set('public-reply-length',node('public-reply-body').value.length.toLocaleString('ko-KR')+' / 2,000자');set('public-reply-status','수정 중인 답변입니다. 아직 고객 문의에 등록하지 않았습니다.');set('publish-reply','고객 문의에 답변 등록');buttonState();}});node('urgent-draft-select').addEventListener('change',()=>{if(replyBusy){node('urgent-draft-select').value=selectedDraftId;return;}selectedDraftId=node('urgent-draft-select').value;if(state)renderUrgentDrafts(state);});node('view-drafts').addEventListener('click',()=>{node('urgent-drafts').focus({preventScroll:true});});node('retry-ai').addEventListener('click',()=>mutate('retry-ai',{}));node('start').addEventListener('click',()=>mutate('start',{interval_ms:numeric(node('interval').value)}));node('pause').addEventListener('click',()=>mutate('pause',{}));node('approve').addEventListener('click',()=>{try{mutate('approve',ruleEditor.approval(state));}catch(error){showError(error,false);}});node('apply').addEventListener('click',()=>mutate('apply',{}));node('followup').addEventListener('click',()=>mutate('followup',{}));node('revise').addEventListener('click',()=>mutate('revise',{expected_version:numeric(state&&state.issue&&state.issue.rule&&state.issue.rule.version),discount_percent:numeric(node('revision-discount').value)}));node('inquiry-form').addEventListener('submit',event=>{event.preventDefault();const body=node('body').value.trim();if(!body){node('body').focus();return;}mutate('submit',{body,product_id:node('product').value});});
    function schedule() {if(stopped)return;timer=setTimeout(async()=>{if(!doc.hidden)await refresh();schedule();},1000);}
    doc.addEventListener('visibilitychange',()=>{if(!doc.hidden)refresh();});refresh().then(schedule);
    return {refresh,stop(){stopped=true;clearTimeout(timer);},getState(){return state;}};
  }
  return {inquiryReference,salesforceSourceView,ApiClient,RuleReviewEditor,validateSnapshot,controls,isResolved,aiPresentation,inquiryClassification,nextAction,proposalSummary,notificationSummary,automationPresentation,urgentDrafts,quotePresentation,ReplyEditor,customerCaseLink,replyAvailability,BulkReplies,bulkProductSummary,bulkProgress,PresentationOpener,presentationView,slackNotificationView,slackIssueLink,slackPermalink,RunScope,mount};
});
