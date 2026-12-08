'use strict';
// Host-enabled local demo only. The original VOC list remains the landing page.
(function () {
  const node=id=>document.getElementById(id);
  let current=null,armed='',armError='',userSorted=false;
  const runPattern=/^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
  function matches(meta){
    if(!meta||meta.enabled!==true||!runPattern.test(meta.run_id||''))return false;
    const pins=new URLSearchParams(location.search).getAll('run_id');
    return pins.length===0||pins.length===1&&pins[0]===meta.run_id;
  }
  function route(){
    const view=node('timesale-view'),tab=node('timesale-tab');
    if(!view||!tab)return false;
    const active=location.hash==='#timesale'&&matches(current)&&current.received_count>0;
    view.hidden=!active;tab.removeAttribute('aria-current');
    if(!active)return false;
    node('list-view').hidden=true;node('detail-view').hidden=true;node('all-nav').hidden=false;node('current-view').hidden=true;tab.setAttribute('aria-current','page');
    const frame=node('timesale-frame'),src='/timesale?embedded=1&run_id='+current.run_id;
    if(frame.getAttribute('src')!==src){frame.setAttribute('src',src);window.scrollTo?.(0,0);}
    document.title='타임세일 관제 · VOC 운영실';return true;
  }
  async function arm(meta){
    if(!window.VOC_TOKEN||armed===meta.run_id||meta.auto_start_enabled!==true||meta.phase!=='READY')return;
    armed=meta.run_id;
    try{
      const read=await fetch('/api/timesale',{cache:'no-store'});if(!read.ok)throw Error('자동 유입 준비를 확인하지 못했습니다.');
      const state=await read.json();if(state.run_id!==meta.run_id||!state.request_token)throw Error('같은 시연 자료인지 확인하지 못했습니다.');
      const response=await fetch('/api/timesale/presentation/open',{method:'POST',headers:{'Content-Type':'application/json','X-VOC-Token':state.request_token},body:'{}'});
      if(!response.ok)throw Error('자동 문의 유입을 예약하지 못했습니다.');
    }catch(error){armError=error.message;const status=node('timesale-status');if(status)status.textContent=armError+' 기존 문의는 계속 확인할 수 있습니다.';}
  }
  function sync(meta){
    const tab=node('timesale-tab'),banner=node('timesale-intake-banner'),status=node('timesale-status');if(!tab||!banner||!status)return;
    if(!meta||meta.enabled!==true){tab.hidden=true;banner.hidden=true;return;}
    current=meta;banner.hidden=false;document.body?.classList.add('has-timesale-workspace');
    if(!matches(meta)){tab.hidden=true;status.textContent='다른 실행의 알림 주소입니다. 현재 문의를 새로 발생시키지 않았습니다.';return;}
    const received=Math.max(0,Number(meta.received_count)||0),confirmed=Math.max(0,Number(meta.confirmed_count)||0),first=tab.hidden&&received>0;
    tab.hidden=received===0;node('timesale-tab-count').textContent=meta.urgent?'긴급 · '+confirmed+'건':received+'건';tab.classList.toggle('urgent',!!meta.urgent);
    status.textContent=armError||(received?(meta.urgent?'긴급 이슈 감지 · ':'')+'타임세일 문의 '+received+'건 접수 · AI 확인 '+confirmed+'건. 타임세일 관제 탭에서 대응할 수 있습니다.':meta.phase==='FAILED'||meta.phase==='INTERRUPTED'?'문의 자동 유입을 보류했습니다. 기존 문의는 계속 확인할 수 있습니다.':meta.auto_start_enabled?'운영실에서 타임세일 문의를 기다리고 있습니다. 잠시 후 가상 문의가 자동으로 들어옵니다.':'타임세일 문의를 기다리고 있습니다.');
    if(first&&!userSorted&&node('sort')?.value==='original')node('sort').value='newest';
    void arm(meta);if(location.hash==='#timesale')route();
  }
  node('sort')?.addEventListener('change',()=>{userSorted=true;});
  window.VocTimesaleWorkspace={sync,route};
})();
