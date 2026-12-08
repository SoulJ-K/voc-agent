const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs'),path=require('node:path'),vm=require('node:vm');
const ui=path.resolve(__dirname,'../../../docs/design/voc-console-baseline');
function firstScreen(){
 const nodes=new Map();const node=id=>{if(!nodes.has(id))nodes.set(id,{value:'',hidden:id==='catalog-source-label',textContent:'',innerHTML:''});return nodes.get(id);};
 const ctx={window:{VOC_TOKEN:'server-csrf'},document:{getElementById:node},VOC_MODEL:require(path.join(ui,'model.js')),VOC_SEED:require(path.join(ui,'data.js')),localStorage:{length:0},URLSearchParams};
 vm.createContext(ctx);const source=fs.readFileSync(path.join(ui,'app.js'),'utf8');vm.runInContext(source.slice(0,source.indexOf('function updateFilters')),ctx);
 return{ctx,node,render:()=>vm.runInContext('loadRows();renderRows();rows.length',ctx)};
}
test('서버 목록 첫 조회 전에는 예시 15건을 전체 문의로 표시하지 않는다',()=>{
 const page=firstScreen();assert.equal(page.render(),0);assert.doesNotMatch(page.node('metrics').innerHTML,/>15/);assert.match(page.node('data-count').textContent,/목록.*확인 중/);assert.equal(page.node('empty').hidden,true);
});
test('서버 첫 조회 실패도 예시 문의로 대체하지 않고 미확인 상태를 남긴다',()=>{
 const page=firstScreen();page.ctx.window.VOC_CATALOG_ERROR=true;assert.equal(page.render(),0);assert.match(page.node('data-count').textContent,/목록.*확인하지 못/);assert.doesNotMatch(page.node('rows').innerHTML,/VOC-1042/);
});
