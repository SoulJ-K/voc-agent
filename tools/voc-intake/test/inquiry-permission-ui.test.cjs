"use strict";
// Unit seam: actual inquiry.js in Node VM with a deliberately small DOM, not a browser.
const fs = require("node:fs"), vm = require("node:vm"), assert = require("node:assert/strict"), path = require("node:path");
const tool = path.resolve(__dirname,".."), source = fs.readFileSync(path.join(tool,"ui/inquiry.js"),"utf8");
const fixture = () => ({inquiry:{subject:"SYNTHETIC-PRIVATE-SUBJECT",description:"SYNTHETIC-PRIVATE-BODY",target:{order_id:"PRIVATE-ORDER",store_id:"PRIVATE-STORE"},inquiry_id:"PRIVATE-INQUIRY",work_id:"PRIVATE-WORK",source_system:"SYNTHETIC",source_record_id:"PRIVATE-CASE"},summary:{status:"WAITING_HUMAN",human_request:{request_id:"PRIVATE-REQUEST",version:1,work_id:"PRIVATE-WORK",needed_action:"REQUEST_SCREEN_FILTER_REVIEW",explanation:"PRIVATE-REASON"},last_verified_facts:{accepted:true,visible:false}},timeline:[],evidence:{receipt:{receipt_id:"PRIVATE-RECEIPT"},settings:{}},actions:{accept:true,question:true,report:false},reviewer:"PRIVATE-REVIEWER",observation_notice:"stored synthetic observation",headline:"review",explanation:{explanation:"PRIVATE-EXPLANATION"}});
class Element {
  constructor(id="",tag="div"){this.id=id;this.tagName=tag.toUpperCase();this.children=[];this.listeners={};this.hidden=false;this.disabled=false;this.value="";this._text="";this.open=false;this.content="synthetic-token";}
  get textContent(){return this._text+this.children.map(c=>c.textContent).join("");}
  set textContent(x){this._text=String(x);this.children=[];}
  append(...xs){this.children.push(...xs);}
  replaceChildren(...xs){this.children=xs;this._text="";}
  addEventListener(n,fn){(this.listeners[n]??=[]).push(fn);}
  setAttribute(n,v){this[n]=v;}
  focus(){}
  async fire(n,extra={}){for(const fn of this.listeners[n]||[])await fn({preventDefault(){},...extra});}
}
const tick = () => new Promise(resolve=>setImmediate(resolve));
const response=(value=fixture(),status=200)=>({ok:status===200,status,json:async()=>value});
async function app(live=true){
  const elements=new Map();for(const m of fs.readFileSync(path.join(tool,"ui/inquiry.html"),"utf8").matchAll(/<(\w+)[^>]*\bid="([^"]+)"/g))elements.set(m[2],new Element(m[2],m[1]));
  elements.get("view-data").textContent=JSON.stringify(fixture());
  const window=new Element(),requests=[];let initial=true;
  const context=vm.createContext({LIVE:live,document:{getElementById:id=>elements.get(id),createElement:tag=>new Element("",tag),querySelector:()=>new Element(),querySelectorAll:selector=>selector==="button"?[...elements.values()].filter(e=>e.tagName==="BUTTON"):[]},window,crypto:{randomUUID:()=>"synthetic-unique-id"},fetch:(url,options={})=>{if(initial)return Promise.resolve(response());return new Promise((resolve,reject)=>requests.push({url,options,resolve,reject}));},console,Date});
  vm.runInContext(source,context);const initialState={description:elements.get("description").textContent,viewData:elements.get("view-data").textContent};await tick();initial=false;
  return {initialState,elements,context,window,requests,read:x=>vm.runInContext(x,context),click:id=>elements.get(id).fire("click")};
}
function concealed(a){
  for(const id of ["subject","description","target","reviewer","identifiers","evidence-json","receipt-evidence","settings-evidence","explanation-text"])assert.equal(a.elements.get(id).textContent,"",id+" must be cleared, not only hidden");
  assert.equal(a.read("view"),null,"old view object must be discarded");assert.equal(a.read("pending"),null,"pending identifiers must be discarded");
  assert.equal(a.elements.get("message").value,"");assert.equal(a.elements.get("view-data").textContent,"");assert.equal(a.elements.get("reply-form").hidden,true);
  for(const id of ["accept-button","question-button","report-button","receipt-link","settings-link","submit-reply"])assert.equal(a.elements.get(id).disabled,true,id+" stays disabled");
}
const tests={
  async crmFailureReceipt(){const a=await app();await a.click("question-button");const p=a.elements.get("reply-form").fire("submit");const v=fixture();v.crm_reflection={status:"FAILED",message:"응답 기록 보존 · CRM 반영 실패"};a.requests[0].resolve(response({view:v,receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;assert.match(a.elements.get("crm-reflection").textContent,/FAILED.*CRM 반영 실패/);assert.match(a.elements.get("feedback").textContent,/응답은 수신/);const refresh=a.click("refresh");a.requests[1].resolve(response({},403));await refresh;concealed(a);assert.match(a.elements.get("feedback").textContent,/응답은 수신/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);},
  async lateFailure(){const a=await app();const old=a.click("refresh"),latest=a.click("refresh");a.requests[1].resolve(response());await latest;a.requests[0].reject(new Error("old failed request"));await old;assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);assert.doesNotMatch(a.elements.get("feedback").textContent,/old failed/);},
  async lateJson(){const a=await app();let release;const old=a.click("refresh");a.requests[0].resolve({ok:true,json:()=>new Promise(r=>release=r)});await tick();const latest=a.click("refresh");a.requests[1].resolve(response({},403));await latest;release(fixture());await old;concealed(a);},
  async networkFailure(){const a=await app();const p=a.click("refresh");a.requests[0].reject(new Error("network unavailable"));await p;concealed(a);},
  async postDedupGuard(){const a=await app();await a.click("question-button");const id=a.read("pending.reply_id");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");await a.elements.get("reply-form").fire("submit");assert.equal(a.requests.length,1);assert.equal(JSON.parse(a.requests[0].options.body).reply_id,id);assert.equal(a.requests[0].options.headers["X-VOC-Token"],"synthetic-token");a.requests[0].resolve(response({view:fixture()}));await p;assert.equal(a.read("pending"),null);assert.equal(a.read("busy"),false);},
  async history(){const a=await app();await a.click("question-button");a.elements.get("message").value="PRIVATE-DRAFT";await a.window.fire("pagehide",{persisted:true});concealed(a);const show=a.window.fire("pageshow",{persisted:true});concealed(a);assert.equal(a.requests.length,1);a.requests[0].resolve(response({},403));await show;concealed(a);},
  async initial(){const a=await app();assert.equal(a.initialState.description,"");assert.equal(a.initialState.viewData,"");assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);},
  async static(){const a=await app(false);await a.window.fire("pagehide",{persisted:true});await a.window.fire("pageshow",{persisted:true});assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);await a.click("question-button");await a.elements.get("reply-form").fire("submit");await a.click("refresh");assert.equal(a.read("pending"),null);assert.equal(a.requests.length,0);},
  async postNull(){const a=await app();await a.click("question-button");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");a.requests[0].resolve(response({view:null,view_refresh_required:true,receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;concealed(a);assert.match(a.elements.get("feedback").textContent,/수신|기록/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);assert.equal(a.requests.length,1);},
  async latePost(){const a=await app();await a.click("question-button");a.elements.get("message").value="synthetic question";const p=a.elements.get("reply-form").fire("submit");const refresh=a.click("refresh");a.requests[1].resolve(response({},403));await refresh;a.requests[0].resolve(response({view:fixture(),receipt:{receipt_state:"RECORDED_NO_RESUME"}}));await p;concealed(a);assert.match(a.elements.get("feedback").textContent,/수신|기록/);assert.match(a.elements.get("feedback").textContent,/다시 제출하지/);assert.equal(a.requests.length,2);},
  async postFailure(){const a=await app();await a.click("question-button");const p=a.elements.get("reply-form").fire("submit");a.requests[0].resolve(response({error:"PRIVATE-BACKEND-IDENTIFIER"},403));await p;concealed(a);assert.doesNotMatch(a.elements.get("feedback").textContent,/PRIVATE/);assert.equal(a.elements.get("refresh").disabled,false);},
  async lateGet(){const a=await app();const old=a.click("refresh"),latest=a.click("refresh");a.requests[1].resolve(response({},403));await latest;a.requests[0].resolve(response());await old;concealed(a);assert.match(a.elements.get("feedback").textContent,/권한/);const granted=a.click("refresh");a.requests[2].resolve(response());await granted;assert.equal(a.elements.get("description").textContent,fixture().inquiry.description);},
  async denied(){const a=await app();await a.click("question-button");a.elements.get("message").value="PRIVATE-DRAFT";const p=a.click("refresh");a.requests[0].resolve(response({},403));await p;concealed(a);assert.equal(a.elements.get("refresh").disabled,false);await a.click("question-button");assert.equal(a.read("pending"),null);a.read("render()");concealed(a);},
};
(async()=>{let failed=0;for(const [name,test] of Object.entries(tests)){if(process.argv[2]&&process.argv[2]!==name)continue;try{await test();console.log("PASS inquiry-permission-ui."+name);}catch(e){failed++;console.error("FAIL inquiry-permission-ui."+name+"\n"+e.stack);}}process.exitCode=failed?1:0;})();
