(function(root){
  'use strict';
  const teams=['고객지원팀','매장운영팀','결제운영팀','상품운영팀','물류품질팀'];
  const priorities=['긴급','높음','보통','낮음'];
  const states=['접수','미배정','조사 중','담당자 응답 대기'];
  const searchValue=value=>String(value??'').normalize('NFKC').toLocaleLowerCase().replace(/\s+/gu,'');
  const matchesSearch=(row,query)=>!query||[row.id,row.displayId,row.title,row.original,row.source,row.server?.subject,row.server?.timesale_display?.label].some(value=>searchValue(value).includes(searchValue(query)));
  const filter=(rows,f={})=>rows.filter(x=>(!f.source||f.source==='all'||(f.source==='work'?x.catalogSource!=='demo':x.catalogSource===f.source))&&(!f.team||x.team===f.team)&&(!f.state||x.state===f.state)&&(!f.priority||x.priority===f.priority)&&matchesSearch(x,f.q));
  function initialView(hash,defaults={}) {
    const params=new URLSearchParams(hash.split('?')[1]||'');
    return {source:params.has('source')?params.get('source'):defaults.source||'',
      team:params.has('team')?params.get('team'):params.has('source')&&params.get('source')!=='work'?'':defaults.team||''};
  }
  function order(rows,sort='original') {
    return rows.slice().sort((a,b)=>Number(b.assignedToMe===true)-Number(a.assignedToMe===true)||
      (sort==='newest'?(b.createdAt||'').localeCompare(a.createdAt||''):sort==='priority'?priorities.indexOf(a.priority)-priorities.indexOf(b.priority):0));
  }
  function create(input,id,createdAt=new Date().toISOString()){
    const title=String(input.title||'').trim(),original=String(input.original||'').trim();
    if(!title||!original||title.length>120||original.length>3000||!teams.includes(input.team)||!priorities.includes(input.priority)||!/^TEST-[\w-]+$/.test(id))throw Error('제목·원문·담당 팀·우선순위를 확인해 주세요.');
    return {id,title,original,team:input.team,priority:input.priority,state:'접수',source:'추가 가상 문의',summary:'원문만 접수됐습니다. AI 조사는 아직 실행하지 않았습니다.',evidence:[],next:'현재는 담당자가 응답할 일이 없습니다. 기능 연결 후 조사 결과와 필요한 일을 이곳에서 확인합니다.',waiting:false,reference:'',createdAt,origin:'test'};
  }
  function valid(x){return x&&typeof x.id==='string'&&/^TEST-[\w-]+$/.test(x.id)&&typeof x.title==='string'&&x.title.trim()&&x.title.length<=120&&typeof x.original==='string'&&x.original.trim()&&x.original.length<=3000&&teams.includes(x.team)&&priorities.includes(x.priority)&&x.origin==='test'&&x.state==='접수'&&Array.isArray(x.evidence)&&typeof x.createdAt==='string'&&Number.isFinite(Date.parse(x.createdAt));}
  function combine(seed,extras){const rows=seed.slice(),ids=new Set(rows.map(x=>x.id));for(const x of extras)if(valid(x)&&!ids.has(x.id)){rows.push(create(x,x.id,x.createdAt));ids.add(x.id);}return rows;}
  const canRead=(x,role)=>role==='운영 관리자'||x.team===role;
  const canRespond=(x,role)=>canRead(x,role)&&x.state==='담당자 응답 대기';
  const api={teams,priorities,states,filter,order,initialView,create,combine,valid,canRead,canRespond};
  if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.VOC_MODEL=api;
})(globalThis);
