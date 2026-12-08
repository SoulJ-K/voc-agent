const {test}=require('node:test');
const assert=require('node:assert/strict');
const ui=require('../ui/timesale.js');
const base='https://ohwhatif.fun/voc/',run='11111111-1111-4111-8111-111111111111';
test('explicit same-application public links preserve the pinned run',()=>{
 const link=base+'?run_id='+run+'#timesale';assert.equal(ui.slackIssueLink(link,base),link);
 for(const url of ['https://evil.test/voc/?run_id='+run+'#timesale',base+'?run_id='+run+'&run_id='+run+'#timesale',base+'api/timesale/approve?run_id='+run+'#timesale','https://ohwhatif.fun/?run_id='+run+'#timesale'])assert.equal(ui.slackIssueLink(url,base),'');
 assert.equal(ui.slackIssueLink(link),'');assert.equal(ui.slackIssueLink('http://127.0.0.1:51234/?run_id='+run+'#timesale',base),'');
});
test('public customer links stay on the customer mount and the selected original inquiry',()=>{
 const row={case_identity:run,customer_case_url:'https://ohwhatif.fun/support/#case/'+run};assert.equal(ui.customerCaseLink(row,base),row.customer_case_url);
 for(const url of ['http://127.0.0.1:51234/#case/'+run,'https://evil.test/support/#case/'+run,base+'#case/'+run,'https://ohwhatif.fun/support/?next=/voc/#case/'+run])assert.equal(ui.customerCaseLink({...row,customer_case_url:url},base),'');
});
