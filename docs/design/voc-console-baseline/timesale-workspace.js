'use strict';
// Host-enabled local demo only. The original VOC list remains the landing page.
(function () {
  const node=id=>document.getElementById(id);
  let current=null,armed='',userSorted=false,receivedSeen=false,preparation=null,prepared=false;
  const runPattern=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
  let loginPreparation=false;
  let loginTask=null,preparedLaunchRun='';
  function loginOnly(){if(window.VOC_TOKEN&&location.hash==='#login-ready')loginPreparation=true;return loginPreparation;}
  function matches(meta){
    if(!meta||meta.enabled!==true||!runPattern.test(meta.run_id||''))return false;
    const pins=new URLSearchParams(location.search).getAll('run_id');
    return pins.length===0||pins.length===1&&pins[0]===meta.run_id;
  }
  function route(){
    const ready=node('login-ready-view');if(ready)ready.hidden=!loginOnly();
    document.body?.classList.toggle('login-ready',loginOnly());
    if(loginOnly()){
      if(location.hash!=='#login-ready')window.history?.replaceState(null,'',location.pathname+(location.search||'')+'#login-ready');
      for(const id of ['list-view','detail-view','timesale-view','timesale-tab','timesale-intake-banner','all-nav','current-view'])if(node(id))node(id).hidden=true;
      const notice=document.querySelector?.('.notice');if(notice)notice.textContent='로그인 완료 · 가상 문의 유입 대기';
      document.title='로그인 완료 · VOC 운영실';return true;
    }
    const view=node('timesale-view'),tab=node('timesale-tab');
    if(!view||!tab)return false;
    const active=location.hash==='#timesale'&&confirmedIssue(current)&&current.can_manage!==false;
    view.hidden=!active;tab.removeAttribute('aria-current');
    if(!active)return false;
    node('list-view').hidden=true;node('detail-view').hidden=true;node('all-nav').hidden=false;node('current-view').hidden=true;tab.setAttribute('aria-current','page');
    const frame=node('timesale-frame'),src='/timesale?embedded=1&run_id='+current.run_id;
    if(frame.getAttribute('src')!==src){frame.setAttribute('src',src);window.scrollTo?.(0,0);}
    document.title='타임세일 관제 · VOC 운영실';return true;
  }
  function confirmedIssue(meta){return matches(meta)&&meta.urgent===true&&(Number(meta.confirmed_count)||0)>=20;}
  function entryMode(meta){
    const navigation=window.performance?.getEntriesByType?.('navigation')?.[0]?.type;
    const pinned=new URLSearchParams(location.search).has('run_id');
    if(pinned&&(navigation!=='reload'||window.history?.state?.vocLoginRun===meta.run_id))return 'inspect';
    if(meta.staged_preparation_enabled===true&&meta.preparation_ready===true&&meta.preparation_run_id===meta.run_id&&
      (navigation!=='reload'||window.history?.state?.vocPreparedStart===meta.run_id))return 'start';
    return 'replay';
  }
  async function prepareLogin(){
    if(!loginOnly())return false;if(loginTask)return loginTask;
    const button=node('open-operations'),status=node('login-preparation-status');
    button.disabled=true;if(status)status.textContent='발표 전에 필요한 준비를 확인하고 있습니다. 문의 유입은 시작하지 않습니다.';
    loginTask=(async()=>{
      const read=await fetch('/api/timesale/presentation/state',{cache:'no-store'});
      if(!read.ok)throw Error('사전 준비 상태를 확인하지 못했습니다. 문의 유입은 시작하지 않았습니다.');
      const state=await read.json();
      if(state.workspace?.presentation_held===true){button.disabled=false;button.textContent='기존 문의 열기';if(status)status.textContent='현재 도메인 시연은 대기 중입니다. 기존 문의를 열 수 있으며 새 문의 유입과 긴급 처리는 시작하지 않습니다.';return false;}
      if(state.workspace?.staged_preparation_enabled!==true){button.disabled=false;if(status)status.textContent='로그인 완료. 이 실행 환경은 사전 준비 분리 기능 적용 전입니다.';return false;}
      if(!runPattern.test(state.run_id||'')||!state.request_token)throw Error('사전 준비할 회차를 확인하지 못했습니다.');
      if(status)status.textContent='이전 시험 정리와 새 회차 준비 중입니다. 완료될 때까지 이 화면을 유지해 주세요. 문의 유입은 시작하지 않습니다.';
      const response=await fetch('/api/timesale/presentation/open',{method:'POST',headers:{'Content-Type':'application/json','X-VOC-Token':state.request_token},
        body:JSON.stringify({document_id:window.crypto.randomUUID(),expected_run:state.run_id,mode:'prepare'})});
      if(!response.ok)throw Error('사전 준비 결과를 확인하지 못했습니다. 자동으로 다시 요청하지 않습니다.');
      const opened=await response.json(),meta=opened.workspace;
      if(!meta?.preparation_ready||!runPattern.test(meta.run_id||'')||meta.preparation_run_id!==meta.run_id||opened.presentation?.state!=='READY')throw Error('사전 준비 완료를 확인하지 못했습니다. 문의 유입은 시작하지 않았습니다.');
      preparedLaunchRun=meta.run_id;button.disabled=false;if(status)status.textContent='준비 완료. 운영실 열기를 누르면 그때부터 10초 뒤 가상 문의 유입이 시작됩니다. AI 분석과 긴급 알림은 문의가 들어온 뒤 진행됩니다. 지금은 유입 대기 상태입니다.';return true;
    })().catch(error=>{button.disabled=true;if(status)status.textContent=error.message;throw error;});
    return loginTask;
  }
  function needsReplay(meta){return !loginOnly()&&meta?.replay_enabled===true&&!prepared&&matches(meta)&&entryMode(meta)==='replay';}
  async function replayCaseIds(meta){
    if(!needsReplay(meta)||meta.can_manage===false)return null;
    const response=await fetch('/api/timesale',{cache:'no-store'});
    if(!response.ok)throw Error('이전 시연 문의의 범위를 확인하지 못했습니다. 새 회차를 시작하지 않았습니다.');
    const source=await response.json();
    if(source.run_id!==meta.run_id||!Array.isArray(source.inquiries))throw Error('같은 회차의 문의 목록인지 확인하지 못했습니다. 새 회차를 시작하지 않았습니다.');
    const ids=new Set();for(const row of source.inquiries){
      if(typeof row.case_identity!=='string'||!row.case_identity)throw Error('이전 시연 문의 번호를 확인하지 못했습니다. 새 회차를 시작하지 않았습니다.');
      ids.add(row.case_identity);for(const field of ['salesforce_case_id','source_case_id'])if(typeof row[field]==='string')ids.add('sf:'+row[field]);
    }
    return ids;
  }
  async function prepare(meta){
    if(loginOnly())return false;
    if(!meta||meta.replay_enabled!==true||prepared)return false;
    if(preparation)return preparation;
    preparation=(async()=>{
      if(!matches(meta))throw Error('다른 실행의 알림 주소입니다. 현재 발표 회차는 다시 시작하지 않았습니다.');
      const read=await fetch('/api/timesale/presentation/state',{cache:'no-store'});
      if(!read.ok)throw Error('발표 회차를 확인하지 못했습니다. 새로고침으로 다시 확인해 주세요.');
      const state=await read.json();
      if(state.run_id!==meta.run_id||!state.request_token)throw Error('현재 발표 회차가 바뀌었습니다. 새로고침으로 확인해 주세요.');
      const pinned=new URLSearchParams(location.search).has('run_id');
      const loginRun=window.history?.state?.vocLoginRun;
      const returningFromLogin=pinned&&loginRun===meta.run_id;
      const mode=entryMode(meta);
      const response=await fetch('/api/timesale/presentation/open',{method:'POST',headers:{'Content-Type':'application/json','X-VOC-Token':state.request_token},
        body:JSON.stringify({document_id:window.crypto.randomUUID(),expected_run:meta.run_id,mode})});
      if(!response.ok)throw Error('발표 회차의 준비 결과를 확인하지 못했습니다. 자동 재시도하지 않습니다. 새로고침으로 확인해 주세요.');
      const opened=await response.json();
      if(!opened.workspace?.enabled||!runPattern.test(opened.workspace.run_id||'')||['FAILED','INTERRUPTED'].includes(opened.presentation?.state))
        throw Error('새 발표 회차의 준비 상태를 확인하지 못했습니다.');
      if(mode==='replay'&&(opened.replayed===true||opened.workspace.source_mode!=='SALESFORCE'))window.history?.replaceState(null,'',location.hash.startsWith('#case/')?location.pathname+location.hash:'/#list');
      if(returningFromLogin){const {vocLoginRun,...rest}=window.history.state;window.history.replaceState(rest,'');}
      if(mode==='start'&&window.history?.state?.vocPreparedStart===meta.run_id){const {vocPreparedStart,...rest}=window.history.state;window.history.replaceState(rest,'');}
      prepared=true;return true;
    })();
    return preparation;
  }
  async function arm(meta){
    if(loginOnly())return;
    if(meta.replay_enabled===true||!window.VOC_TOKEN||armed===meta.run_id||meta.auto_start_enabled!==true||meta.phase!=='READY')return;
    armed=meta.run_id;
    try{
      const read=await fetch('/api/timesale',{cache:'no-store'});if(!read.ok)throw Error('신규 문의 수신 상태를 확인하지 못했습니다.');
      const state=await read.json();if(state.run_id!==meta.run_id||!state.request_token)throw Error('같은 시연 자료인지 확인하지 못했습니다.');
      const response=await fetch('/api/timesale/presentation/open',{method:'POST',headers:{'Content-Type':'application/json','X-VOC-Token':state.request_token},body:'{}'});
      if(!response.ok)throw Error('신규 문의 수신을 시작하지 못했습니다.');
      const scheduled=await response.json();if(['FAILED','INTERRUPTED'].includes(scheduled.presentation?.state))throw Error('신규 문의 수신 연결을 확인해 주세요.');
    }catch(error){window.tell?.(error.message+' 기존 문의는 계속 확인할 수 있습니다.');}
  }
  function sync(meta){
    if(loginOnly()){route();return;}
    const tab=node('timesale-tab'),banner=node('timesale-intake-banner'),status=node('timesale-status');if(!tab||!banner||!status)return;
    if(!meta||meta.enabled!==true){tab.hidden=true;banner.hidden=true;return;}
    if(current&&current.run_id!==meta.run_id){node('timesale-frame')?.removeAttribute('src');receivedSeen=false;}
    current=meta;document.body?.classList.add('has-timesale-workspace');
    if(node('add-open')&&meta.auto_start_enabled===true)node('add-open').hidden=true;
    if(!matches(meta)){tab.hidden=true;banner.hidden=false;status.textContent='다른 실행의 알림 주소입니다. 현재 문의를 새로 발생시키지 않았습니다.';return;}
    const received=Math.max(0,Number(meta.received_count)||0),confirmed=Math.max(0,Number(meta.confirmed_count)||0),first=!receivedSeen&&received>0,detected=confirmedIssue(meta);
    if(received>0)receivedSeen=true;
    tab.hidden=!detected||meta.can_manage===false;banner.hidden=!detected;node('timesale-tab-count').textContent=detected?'긴급 · '+confirmed+'건':'';tab.classList.toggle('urgent',detected);
    status.textContent=detected?'긴급 이슈 감지 · AI가 같은 문제 '+confirmed+'건을 확인했습니다. '+(meta.can_manage===false?'운영 관리자에게 규칙 승인과 고객 답변 확인을 요청해 주세요.':'타임세일 관제 탭에서 대응할 수 있습니다.') :'';
    if(first&&!userSorted&&node('sort')?.value==='original')node('sort').value='newest';
    void arm(meta);if(location.hash==='#timesale')route();
  }
  node('sort')?.addEventListener('change',()=>{userSorted=true;});
  node('open-operations')?.addEventListener('click',()=>{
    const button=node('open-operations');if(button.disabled)return;button.disabled=true;
    window.history.replaceState(preparedLaunchRun?{vocPreparedStart:preparedLaunchRun}:null,'',location.pathname+'#list');location.reload();
  });
  if(loginOnly()&&node('open-operations'))node('open-operations').disabled=true;
  window.VocTimesaleWorkspace={loginOnly,prepareLogin,needsReplay,replayCaseIds,prepare,sync,route,receivedCount:()=>current?.enabled===true?Math.max(0,Number(current.received_count)||0):null,metricLabel:()=>current?.enabled===true?'신규 접수':'추가한 시험 문의'};
})();
