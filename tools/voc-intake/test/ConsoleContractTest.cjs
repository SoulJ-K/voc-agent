const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path');
const ui=path.resolve(__dirname,'../../../docs/design/voc-console-baseline');
test('기준 화면이 동일 출처의 실제 처리 연결을 허용한다',()=>{
 const html=fs.readFileSync(path.join(ui,'index.html'),'utf8');
 assert.match(html,/connect-src 'self'/);
 assert.match(html,/src="connected.js"/);
});
test('기존 데이터와 기본 화면의 전체 목록을 보존한다',()=>{
 const data=require(path.join(ui,'data.js'));
 assert.equal(data.length,15);
 assert.equal(data.filter(x=>x.id.startsWith('VOC-')).length,6);
 assert.equal(data.filter(x=>x.id.startsWith('FASHION-')).length,9);
 assert.ok(data.every(x=>Array.isArray(x.legacy)));
});

test('접수 관계·요청·미확인을 근거와 구분하고 HTML을 이스케이프한다',()=>{
 const vm=require('node:vm');const ctx={window:{},esc:value=>String(value??'').replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;')};
 vm.createContext(ctx);vm.runInContext(fs.readFileSync(path.join(ui,'connected.js'),'utf8'),ctx);
 const html=ctx.intakeClaimsHtml({relationships:[{label:'주문 L',quote:'<script>교환'}],requests:[{issue_quote:'주문 S 미수령',desired_quote:'배송 위치 확인'}],unconfirmed:['발생 원인 미확인']});
 assert.ok(html.includes('주문 L')&&html.includes('배송 위치 확인')&&html.includes('발생 원인 미확인'));
 assert.ok(html.includes('&lt;script&gt;')&&!html.includes('<script>'));
 assert.ok(html.includes('원인이나 거래 상태를 확인한 근거와 구분'));
 assert.equal(ctx.intakeClaimsHtml(null),'');
});
