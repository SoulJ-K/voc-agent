const {test}=require('node:test');
const assert=require('node:assert/strict');
const M=require('./model.js');
const seed=require('./data.js');
test('기존 15건을 초기 전체 목록에 보존',()=>{
  assert.equal(seed.length,15);
  assert.equal(M.filter(seed,{}).length,15);
  assert.equal(new Set(seed.map(x=>x.id)).size,15);
});
test('팀·상태·우선순위를 교집합으로 적용하고 초기화',()=>{
  const filters={team:'결제운영팀',state:'조사 중',priority:'높음'};
  const rows=M.filter(seed,filters);
  assert.ok(rows.length>0);
  assert.ok(rows.every(x=>x.team===filters.team&&x.state===filters.state&&x.priority===filters.priority));
  assert.equal(M.filter(seed,{q:'존재하지않는문의'}).length,0);
  assert.equal(M.filter(seed,{}).length,15);
});
test('추가는 기존 데이터 불변·중복 방지·원문 보존',()=>{
  const before=JSON.stringify(seed);
  const extra=M.create({title:'시험 제목',original:'가상 원문',team:'고객지원팀',priority:'보통'},'TEST-one','2026-12-01T00:00:00Z');
  const rows=M.combine(seed,[extra,extra]);
  assert.equal(rows.length,16);
  assert.equal(JSON.stringify(seed),before);
  assert.equal(rows.at(-1).original,'가상 원문');
  assert.equal(M.combine(seed,[{...extra,id:seed[0].id}]).length,15);
  assert.throws(()=>M.create({title:' ',original:'x',team:'고객지원팀',priority:'보통'},'TEST-two'));
});
test('새 문의의 조사 결과를 꾸미지 않음 / 직원별 상세와 행동 구분',()=>{
  const extra=M.create({title:'시험',original:'원문',team:'고객지원팀',priority:'보통'},'TEST-permission');
  assert.equal(extra.state,'접수');
  assert.equal(extra.evidence.length,0);
  assert.equal(M.canRead(extra,'고객지원팀'),true);
  assert.equal(M.canRead(extra,'결제운영팀'),false);
  assert.equal(M.canRespond(extra,'운영 관리자'),false);
  const waiting={...extra,state:'담당자 응답 대기'};
  assert.equal(M.canRespond(waiting,'고객지원팀'),true);
  assert.equal(M.canRespond(waiting,'결제운영팀'),false);
});
test('깨진 추가 데이터는 거부하고 기존 레코드는 유지',()=>{
  assert.equal(M.combine(seed,[null,{}, {id:'TEST-corrupt'}]).length,15);
});

test('내 팀 기본 보기와 명시적인 전체 팀 선택·상세 복귀를 구분한다',()=>{
 const defaults={source:'work',team:'주문팀'};
 assert.deepEqual(M.initialView('#list',defaults),{source:'work',team:'주문팀'});
 assert.deepEqual(M.initialView('#list?source=work&team=',defaults),{source:'work',team:''});
 assert.deepEqual(M.initialView('#list?source=salesforce',defaults),{source:'salesforce',team:''});
 assert.deepEqual(M.initialView('#list?source=work&team=배송팀',defaults),{source:'work',team:'배송팀'});
});
test('실제 문의는 시안과 분리하고 개인 배정 건이 선택한 정렬보다 먼저 온다',()=>{
 const rows=[{id:'unassigned',team:'주문팀',catalogSource:'local',createdAt:'2026-12-07',priority:'긴급',my_work:true},
  {id:'mine',team:'주문팀',catalogSource:'local',createdAt:'2026-12-01',priority:'낮음',assignedToMe:true},
  {id:'other',team:'배송팀',catalogSource:'salesforce'}, {id:'demo',team:'주문팀',catalogSource:'demo'}];
 const filtered=M.filter(rows,{source:'work',team:'주문팀'});assert.equal(filtered.length,2);
 for(const sort of ['original','newest','priority'])assert.equal(M.order(filtered,sort)[0].id,'mine');
 assert.equal(rows[0].id,'unassigned','원래 배열을 변경하지 않음');
 assert.equal(M.filter(rows,{source:'work'}).length,3);
});

test('자연어 제목으로 표시해도 원래 Salesforce 이슈 제목과 문의 번호를 검색한다',()=>{
 const rows=Array.from({length:100},(_,i)=>({id:'crm-'+i,displayId:String(1907+i).padStart(8,'0'),title:'마지막 화면에서 혜택이 사라졌어요 '+i,original:'라이브에서 본 금액으로 사고 싶어요.',source:'Salesforce',catalogSource:'salesforce',server:{subject:'[FASHION-TRIAL-SYNTHETIC100] TS-'+String(i+1).padStart(3,'0')+' · 타임세일 문의',timesale_display:{label:'답변 등록 완료'}}}));
 const before=JSON.stringify(rows);
 assert.equal(M.filter(rows,{q:'타임세일'}).length,100);
 assert.equal(M.filter(rows,{q:'타임 세일'}).length,100);
 assert.equal(M.filter(rows,{q:'００００１９０７'}).length,1);
 assert.equal(M.filter(rows,{q:'답변 등록 완료'}).length,100);
 assert.equal(M.filter(rows,{q:'없는 문의'}).length,0);
 assert.equal(M.filter(rows,{q:'타임세일',source:'local'}).length,0);
 assert.equal(JSON.stringify(rows),before);
});
