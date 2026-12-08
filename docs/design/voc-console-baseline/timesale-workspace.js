'use strict';
// Host-enabled local demo only. The original VOC list remains the landing page.
(function () {
  const node=id=>document.getElementById(id);
  let current=null,armed='',userSorted=false,receivedSeen=false;
  const runPattern=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
  function matches(meta){
    if(!meta||meta.enabled!==true||!runPattern.test(meta.run_id||''))return false;
    const pins=new URLSearchParams(location.search).getAll('run_id');
    return pins.length===0||pins.length===1&&pins[0]===meta.run_id;
  }
  function route(){
    const view=node('timesale-view'),tab=node('timesale-tab');
    if(!view||!tab)return false;
    const active=location.hash==='#timesale'&&confirmedIssue(current);
    view.hidden=!active;tab.removeAttribute('aria-current');
    if(!active)return false;
    node('list-view').hidden=true;node('detail-view').hidden=true;node('all-nav').hidden=false;node('current-view').hidden=true;tab.setAttribute('aria-current','page');
    const frame=node('timesale-frame'),src='/timesale?embedded=1&run_id='+current.run_id;
    if(frame.getAttribute('src')!==src){frame.setAttribute('src',src);window.scrollTo?.(0,0);}
    document.title='타임세일 관제 · VOC 운영실';return true;
  }
  function confirmedIssue(meta){return matches(meta)&&meta.urgent===true&&(Number(meta.confirmed_count)||0)>=20;}
  async function arm(meta){
    if(!window.VOC_TOKEN||armed===meta.run_id||meta.auto_start_enabled!==true||meta.phase!=='READY')return;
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
    const tab=node('timesale-tab'),banner=node('timesale-intake-banner'),status=node('timesale-status');if(!tab||!banner||!status)return;
    if(!meta||meta.enabled!==true){tab.hidden=true;banner.hidden=true;return;}
    current=meta;document.body?.classList.add('has-timesale-workspace');
    if(node('add-open')&&meta.auto_start_enabled===true)node('add-open').hidden=true;
    if(!matches(meta)){tab.hidden=true;banner.hidden=false;status.textContent='다른 실행의 알림 주소입니다. 현재 문의를 새로 발생시키지 않았습니다.';return;}
    const received=Math.max(0,Number(meta.received_count)||0),confirmed=Math.max(0,Number(meta.confirmed_count)||0),first=!receivedSeen&&received>0,detected=confirmedIssue(meta);
    if(received>0)receivedSeen=true;
    tab.hidden=!detected;banner.hidden=!detected;node('timesale-tab-count').textContent=detected?'긴급 · '+confirmed+'건':'';tab.classList.toggle('urgent',detected);
    status.textContent=detected?'긴급 이슈 감지 · AI가 같은 문제 '+confirmed+'건을 확인했습니다. 타임세일 관제 탭에서 대응할 수 있습니다.':'';
    if(first&&!userSorted&&node('sort')?.value==='original')node('sort').value='newest';
    void arm(meta);if(location.hash==='#timesale')route();
  }
  node('sort')?.addEventListener('change',()=>{userSorted=true;});
  window.VocTimesaleWorkspace={sync,route,receivedCount:()=>current?.enabled===true?Math.max(0,Number(current.received_count)||0):null,metricLabel:()=>current?.enabled===true?'신규 접수':'추가한 시험 문의'};
})();
