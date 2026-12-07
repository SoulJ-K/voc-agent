/* Read-only navigation over curated fictional examples. No business connection. */
(() => {
  'use strict';
  const cases = globalThis.VOC_PUBLIC_CASES;
  const screen = document.getElementById('screen');
  const esc = text => String(text ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  let returnHash = '#list';
  let listScroll = 0;
  let lastOpened = '';
  const phaseNames = ['문의 접수', '기록 대조', '사람의 확인', '결과 안내'];
  const phaseNotes = ['고객·직원·브랜드의 원문', '서로 다른 원본을 대조', '필요한 경우에만 요청', '근거와 남은 일을 함께'];
  function badge(row) {
    return '<span class="badge '+(row.state === '담당자 확인 필요' ? 'wait' : row.state === '안내 예시' ? 'ready' : 'active')+'">'+esc(row.state)+'</span>';
  }
  function flow(stage, generic = false, skipHuman = false) {
    return '<ol class="mini-flow" aria-label="'+(generic ? '업무 처리 흐름' : '가상 사례의 진행 단계')+'">'+phaseNames.map((x,i) => {
      const skipped = skipHuman && i===2;
      return '<li class="'+(skipped ? 'skipped' : !generic && i === stage ? 'current' : !generic && i < stage ? 'done' : '')+'"'+(!generic && i===stage ? ' aria-current="step"' : '')+'><small>0'+(i+1)+(skipped ? ' · 이 사례는 불필요' : generic ? '' : i === stage ? ' · 현재 예시' : i < stage ? ' · 앞선 단계' : '')+'</small><strong>'+x+'</strong><p>'+phaseNotes[i]+'</p></li>';
    }).join('')+'</ol>';
  }
  function filterOptions(values, label, selected) {
    return '<option value="">'+label+'</option>'+values.map(x=>'<option'+(x===selected?' selected':'')+'>'+esc(x)+'</option>').join('');
  }
  function parseRoute() {
    const [path, query = ''] = (location.hash.slice(1) || 'list').split('?');
    return {path, query: new URLSearchParams(query)};
  }
  function listHash(filters) {
    const params = new URLSearchParams();
    for (const key of ['q','team','state']) if(filters[key]) params.set(key, filters[key]);
    return '#list'+(params.size ? '?'+params.toString() : '');
  }
  function matching(filters) {
    const q = (filters.q || '').trim().toLocaleLowerCase('ko');
    return cases.filter(x => (!filters.team || x.team === filters.team) && (!filters.state || x.state === filters.state) && (!q || [x.id,x.title,x.original,x.category].join(' ').toLocaleLowerCase('ko').includes(q)));
  }
  function rows(filters) {
    const selected = matching(filters);
    document.getElementById('rows').innerHTML = selected.map(x => '<tr><td><a class="row-link" data-case="'+esc(x.id)+'" href="#case/'+encodeURIComponent(x.id)+'"><span class="row-id">'+esc(x.id)+' <span>· '+esc(x.category)+'</span></span><span class="row-title">'+esc(x.title)+'</span></a></td><td>'+esc(x.team)+'</td><td>'+badge(x)+'</td><td class="row-next">'+esc(x.next)+'</td></tr>').join('');
    document.getElementById('empty').hidden = selected.length > 0;
    document.getElementById('count').textContent = selected.length+'건 표시 / 전체 '+cases.length+'건';
    document.getElementById('filter-description').textContent = [filters.team || '모든 팀',filters.state || '모든 상태',filters.q ? '검색: '+filters.q : ''].filter(Boolean).join(' · ');
  }
  function list(query) {
    const filters = Object.fromEntries(['q','team','state'].map(k=>[k,query.get(k)||'']));
    if(!cases.some(x=>x.team===filters.team)) filters.team='';
    if(!cases.some(x=>x.state===filters.state)) filters.state='';
    returnHash = listHash(filters);
    document.title = 'VOC 운영실 · 공개 미리보기';
    screen.innerHTML = '<section aria-labelledby="page-title"><div class="pagehead"><div><p class="eyebrow">VOC WORKSPACE</p><h1 id="page-title" tabindex="-1">확인된 일과,<br>사람이 할 일을 한곳에.</h1><p class="subtitle">문의의 원문부터 조사 근거, 다음 행동까지.<br>가상 패션 플랫폼의 업무 흐름을 살펴보세요.</p></div><div class="intro-aside"><strong>문의가 끝까지 이어지도록.</strong>가능한 일은 처리하고,<br>사람이 필요한 일에는 이유와 근거를 남깁니다.</div></div><p class="preview-caption">아래 숫자와 상태는 이 미리보기의 가상 사례 구성입니다.</p><section class="metrics" aria-label="가상 사례 구성"><div class="metric"><span>전체 사례</span><strong>'+cases.length+'<small>건</small></strong></div><div class="metric"><span>담당자 확인 필요</span><strong>'+cases.filter(x=>x.state==='담당자 확인 필요').length+'<small>건</small></strong></div><div class="metric"><span>기록 대조 중</span><strong>'+cases.filter(x=>x.state==='기록 대조 중').length+'<small>건</small></strong></div><div class="metric"><span>안내 예시</span><strong>'+cases.filter(x=>x.state==='안내 예시').length+'<small>건</small></strong></div></section><section aria-labelledby="queue-heading"><div class="sectionhead"><div class="sectiontitle"><h2 id="queue-heading">문의 작업함</h2></div><span class="quiet">제목을 눌러 근거와 다음 행동을 확인하세요.</span></div><div class="filterbar" role="search" aria-label="가상 문의 검색"><label class="searchfield" for="search">검색<input type="search" id="search" maxlength="200" value="'+esc(filters.q)+'" placeholder="제목, 문의 번호, 원문" autocomplete="off"></label><label for="team">담당 팀<select id="team">'+filterOptions([...new Set(cases.map(x=>x.team))],'모든 팀',filters.team)+'</select></label><label for="state">처리 상태<select id="state">'+filterOptions([...new Set(cases.map(x=>x.state))],'모든 상태',filters.state)+'</select></label><button id="reset" type="button" class="textbutton">필터 초기화</button></div><div class="list-meta"><p id="filter-description"></p><p id="count" role="status" aria-live="polite" aria-atomic="true"></p></div><div class="table-wrap"><table><caption class="sr-only">선택한 조건에 맞는 가상 문의 목록</caption><thead><tr><th scope="col">문의 내용</th><th scope="col">담당 팀</th><th scope="col">처리 상태</th><th scope="col">현재 할 일</th></tr></thead><tbody id="rows"></tbody></table></div><div id="empty" class="empty" hidden><h3>조건에 맞는 문의가 없습니다.</h3><p>검색어나 필터를 바꿔 보세요.</p><button id="empty-reset" type="button">전체 문의 보기</button></div><div class="list-foot"><span>모든 사례는 가상 자료를 재구성한 읽기 전용 예시입니다.</span></div></section></section>';
    const update = () => {
      filters.q = document.getElementById('search').value;
      filters.team = document.getElementById('team').value;
      filters.state = document.getElementById('state').value;
      returnHash = listHash(filters);
      history.replaceState({returnHash},'',returnHash);
      rows(filters);
    };
    document.getElementById('search').addEventListener('input', update);
    for(const id of ['team','state']) document.getElementById(id).addEventListener('change', update);
    const reset = () => {
      document.getElementById('search').value = '';
      document.getElementById('team').value = '';
      document.getElementById('state').value = '';
      update();
      document.getElementById('search').focus();
    };
    document.getElementById('reset').onclick = reset;
    document.getElementById('empty-reset').onclick = reset;
    document.getElementById('rows').onclick = event => {
      const a = event.target.closest('a[data-case]');
      if(!a) return;
      listScroll = window.scrollY;
      lastOpened = a.dataset.case;
      history.replaceState({returnHash},'',location.href);
    };
    rows(filters);
  }
  function perspectives(row, customer) {
    return '<nav class="perspective" aria-label="같은 문의의 화면 선택"><a href="#case/'+encodeURIComponent(row.id)+'"'+(!customer?' aria-current="page"':'')+'>업무 화면</a><a href="#case/'+encodeURIComponent(row.id)+'?view=customer"'+(customer?' aria-current="page"':'')+'>고객 화면</a><span>같은 가상 문의의 두 가지 보기</span></nav>';
  }
  function detail(row, customer) {
    document.title = row.title+' · VOC 공개 미리보기';
    const saved = history.state?.returnHash;
    if(typeof saved === 'string' && /^#list(?:\?|$)/.test(saved)) returnHash = saved;
    history.replaceState({returnHash},'',location.href);
    const header = '<a class="back" href="'+esc(returnHash)+'">← 작업함으로 돌아가기</a><div class="detail-head"><div><p class="detail-id">'+esc(row.id)+' · '+esc(row.category)+'</p><h1 id="page-title" tabindex="-1">'+esc(row.title)+'</h1><div class="detail-meta"><span>'+esc(row.source)+'</span><span>가상 사례 · 실제 처리 결과 아님</span></div></div>'+badge(row)+'</div>'+perspectives(row,customer);
    if(customer) {
      screen.innerHTML = '<section class="customer-layout">'+header+'<div class="reading"><section><h2>남긴 문의</h2><blockquote class="quote">'+esc(row.original)+'</blockquote></section><section><p class="evidence-tag">고객에게 보이는 답변 예시</p><h2>'+(row.customer?'환불액 차이를 항목별로 안내합니다.':'아직 답변 예시가 없는 문의입니다.')+'</h2><div class="customer-answer"><p>'+esc(row.customer||'업무 화면에서 확인 중인 내용이 고객 답변으로 자동 공개되지는 않습니다. 이 사례는 후속 확인이 남아 있습니다.')+'</p><p class="hint">고정된 가상 예시입니다. 실제 발송·접수·고객 로그인은 수행하지 않습니다.</p></div></section></div></section>';
      return;
    }
    screen.innerHTML = '<section>'+header+flow(row.stage,false,row.state==='안내 예시')+'<div class="detail-grid"><div class="reading"><section><h2>문의 원문</h2><blockquote class="quote">'+esc(row.original)+'</blockquote><p class="source-line">'+esc(row.source)+' · 기존 가상 문의의 원문을 그대로 사용했습니다.</p></section><section><p class="evidence-tag">가상 기록으로 살펴보는 진행 상황</p><h2>확인된 범위와 남은 일</h2><p class="summary-lead">'+esc(row.summary)+'</p><p>'+esc(row.detail)+'</p><div class="inline-evidence">'+row.evidence.map(x=>'<p><strong>'+esc(x.label)+' — </strong>'+esc(x.text)+'<small class="evidence-source">'+esc(x.source)+'</small></p>').join('')+'</div></section><details><summary>이 사례를 구성한 흐름 보기</summary><p class="hint">아래는 가상 자료를 설명하기 위한 순서이며 실제 실행 이력이 아닙니다.</p><ol class="history-list">'+row.history.map((x,i)=>'<li><strong>0'+(i+1)+'</strong>'+esc(x)+'</li>').join('')+'</ol></details><details><summary>자료와 확인 범위</summary><p>기존 패션 플랫폼 가상 문의를 바탕으로 공개용 예시를 구성했습니다. 회사·브랜드·매장·상품·주문·기록은 모두 가상입니다.</p><p>실시간 조회와 AI 조사를 실행하지 않으며, 화면을 열어도 처리 상태가 바뀌지 않습니다. 금액과 상태는 가상 자료의 고정 예시입니다.</p></details></div><aside class="detail-side" aria-label="다음 행동"><section class="action-card"><p class="owner">담당 · '+esc(row.team)+'</p><h2>'+(row.state==='담당자 확인 필요'?'사람이 확인할 부분':row.state==='안내 예시'?'근거를 갖춘 안내 예시':'아직 대조할 부분이 있습니다')+'</h2><p class="next-lead">'+esc(row.next)+'</p><p class="action-note">'+esc(row.reason)+'</p><a class="action-link" href="#case/'+encodeURIComponent(row.id)+'?view=customer">고객에게 보이는 화면 보기 →</a></section><div class="result-strip"><div><span>고객 안내</span>'+(row.customer?'답변 예시 준비 · 실제 미발송':'후속 확인 필요 · 미발송')+'</div><div><span>문의 전체 종결</span>이 화면에서 종결하지 않음</div></div><p class="permission-note"><strong>읽기 전용 미리보기</strong><br>담당자 확인과 안내 내용을 살펴보는 화면입니다. 실제 업무 등록·재전송·환불·메시지 발송은 실행하지 않습니다.</p></aside></div></section>';
  }
  function about() {
    document.title = '프로젝트 소개 · VOC 공개 미리보기';
    screen.innerHTML = '<article class="about"><p class="eyebrow">ABOUT THE PROJECT</p><h1 id="page-title" tabindex="-1">문의를 맡기면,<br>다음 일까지 이어지도록.</h1><p class="about-intro">결제 기록은 있는데 주문이 보이지 않고, 화면 재고와 매장 실물이 다릅니다. VOC 업무 처리 자동화는 흩어진 기록을 대조하고, 가능한 조치와 사람에게 필요한 확인을 이어주는 프로젝트입니다.</p>'+flow(0,true)+'<section class="about-section"><h2>대답보다 먼저, 근거를 확인합니다.</h2><p>문의자의 설명을 원문으로 남기고 주문·결제·상품 기록과 구분합니다. 조치 뒤에는 결과를 다시 확인하며, 모르는 부분과 남은 일을 함께 기록하는 흐름을 지향합니다.</p><div class="about-grid"><div><h3>코드로 확인할 수 있는 일</h3><p>주문 접수, 금액 대조, 중복 처리 여부처럼 기록과 규칙으로 확인할 수 있는 부분을 먼저 살펴봅니다.</p></div><div><h3>사람이 판단해야 하는 일</h3><p>매장 실물 확인이나 정책 판단처럼 사람이 필요한 부분에는 요청 이유와 구체적인 확인 대상을 남깁니다.</p></div></div></section><section class="about-section"><h2>이곳에서 볼 수 있는 것</h2><p>기존 운영실 디자인과 가상 문의 5건을 사용한 공개용 화면입니다. 문의 검색·필터, 원문과 조사 근거, 다음 행동, 같은 문의의 고객 화면 예시를 볼 수 있습니다.</p><a class="about-cta" href="#list">가상 문의 작업함 둘러보기 <span aria-hidden="true">→</span></a></section><section class="about-section"><h2>실제 제품과 미리보기의 범위</h2><p>실제 개발본은 로컬 처리 엔진과 사람 응답·재개 경로를 포함합니다. 이 작업함은 그 흐름을 설명하는 고정 가상 자료이며 실제 엔진 실행 결과를 재생하는 화면은 아닙니다. 문의 입력과 진행 확인은 연결된 고객 화면의 별도 시험 범위를 따릅니다. 정적 작업함 자체는 AI 실행·직원 인증·실제 고객 발송을 제공하지 않습니다.</p></section></article>';
  }
  function route() {
    const {path,query} = parseRoute();
    document.getElementById('list-nav').removeAttribute('aria-current');
    document.getElementById('about-nav').removeAttribute('aria-current');
    if(path==='list') {
      document.getElementById('list-nav').setAttribute('aria-current','page');
      list(query);
      window.scrollTo(0,listScroll);
      const prior = [...screen.querySelectorAll('a[data-case]')].find(a=>a.dataset.case===lastOpened);
      (prior||document.getElementById('page-title'))?.focus({preventScroll:true});
      return;
    }
    if(path==='about') {
      document.getElementById('about-nav').setAttribute('aria-current','page');
      about();
    } else {
      let id='';
      try {if(path.startsWith('case/')) id=decodeURIComponent(path.slice(5));} catch { /* Invalid URL renders the unavailable page. */ }
      const row = cases.find(x=>x.id===id);
      if(row) detail(row,query.get('view')==='customer');
      else {
        document.title='문의 없음 · VOC 공개 미리보기';
        screen.innerHTML='<section class="not-found"><p class="eyebrow">PUBLIC PREVIEW</p><h1 id="page-title" tabindex="-1">이 문의를 찾을 수 없습니다.</h1><p class="subtitle">주소를 확인하거나 가상 문의 목록으로 돌아가세요.</p><a href="#list">작업함으로 돌아가기 →</a></section>';
      }
    }
    window.scrollTo(0,0);
    document.getElementById('page-title')?.focus({preventScroll:true});
  }
  document.querySelector('.brand').onclick = document.getElementById('list-nav').onclick = () => {listScroll=0;lastOpened='';};
  document.querySelector('.skip').onclick = event => {event.preventDefault();document.getElementById('main').focus();window.scrollTo(0,0);};
  window.addEventListener('hashchange',route);
  route();
})();
