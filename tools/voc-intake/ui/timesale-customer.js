(function(root,factory){'use strict';const api=factory();if(typeof module==='object'&&module.exports)module.exports=api;else api.mount(root.document,root.fetch.bind(root),root.location,root.setTimeout.bind(root));})(typeof globalThis!=='undefined'?globalThis:this,function(){
  'use strict';
  function render(doc,view){
    const set=(id,text)=>{doc.getElementById(id).textContent=text;},answered=view.status==='ANSWERED'&&view.public_replies.length>0,money=value=>Number(value).toLocaleString('ko-KR')+'원';
    set('public-case-number','문의번호 '+view.case_number);set('public-subject',view.subject);set('public-product',view.product_name);set('public-original-price','상품 금액 '+money(view.original_price));set('public-confirmed-price',view.confirmed_amount===null?'확인된 할인 금액은 답변 등록 후 안내됩니다.':'확인된 할인 금액 '+money(view.confirmed_amount));set('public-description',view.description);set('public-status',answered?'답변 등록 완료':'답변 확인 중');set('public-progress',answered?'담당자의 답변이 등록되었습니다. 아래 답변 내용을 확인해 주세요.':'문의 내용을 확인하고 있습니다. 담당자가 검토한 답변을 등록하면 알려드립니다.');
    const answers=doc.getElementById('public-answers');answers.replaceChildren();
    for(const reply of view.public_replies){const article=doc.createElement('article'),name=doc.createElement('strong'),body=doc.createElement('p'),date=doc.createElement('small');name.textContent='OVREET 고객지원';body.className='shop-original';body.textContent=reply.body;date.textContent=new Date(reply.registered_at).toLocaleString('ko-KR');article.append(name,body,date);answers.append(article);}
    if(!answered){const pending=doc.createElement('p');pending.textContent='아직 등록된 담당자 답변이 없습니다.';answers.append(pending);}
    doc.getElementById('public-inquiry').hidden=false;set('customer-view-notice','');
  }
  function mount(doc,fetcher,location,schedule){
    let busy=false,stopped=false,last='';const endpoint=location.pathname+'/view';
    async function refresh(){if(busy||stopped||doc.hidden)return;busy=true;try{
      const response=await fetcher(endpoint,{method:'GET',cache:'no-store',credentials:'omit',redirect:'error',referrerPolicy:'no-referrer'});if(!response.ok){if([403,404,405].includes(response.status))stopped=true;throw Error('현재 문의 링크를 확인할 수 없습니다. 담당자가 안내한 현재 회차 링크를 다시 열어 주세요.');}
      const view=await response.json(),encoded=JSON.stringify(view);if(encoded!==last||doc.getElementById('public-inquiry').hidden){render(doc,view);last=encoded;}
    }catch(error){doc.getElementById('public-inquiry').hidden=true;doc.getElementById('customer-view-notice').textContent=error.message||'문의 내용을 다시 확인하고 있습니다.';}finally{busy=false;}}
    async function tick(){await refresh();if(!stopped)schedule(tick,2000);}doc.addEventListener('visibilitychange',()=>{if(!doc.hidden)refresh();});tick();return{refresh};
  }
  return{render,mount};
});
