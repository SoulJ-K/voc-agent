#!/usr/bin/env bash
# No installation, external AI, CRM or existing runtime access.
set -euo pipefail
: "${HERMES_HOME:?활성 프로필 경로 필요}"
REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd -P)"
python3 - "$REPO" <<'PY'
import sys,pathlib,tempfile,shutil,subprocess,os,json,hashlib
repo=pathlib.Path(sys.argv[1]);scratch=pathlib.Path(os.environ['HERMES_HOME'])/'cache/scratch';scratch.mkdir(parents=True,exist_ok=True)
run=pathlib.Path(tempfile.mkdtemp(prefix='voc-timesale-verification-',dir=scratch));copy=run/'copy';build=run/'build';build.mkdir()
for rel in ['tools/voc-intake','docs/design/voc-console-baseline','data/connection-check','data/synthetic-operations','public/voc']:
 shutil.copytree(repo/rel,copy/rel,ignore=shutil.ignore_patterns('build','*.png','*.jpg','.env','*password*','*token*'))
files={str(p.relative_to(copy)):hashlib.sha256(p.read_bytes()).hexdigest() for p in copy.rglob('*') if p.is_file()}
(run/'source-fingerprints.json').write_text(json.dumps(files,ensure_ascii=False,indent=2))
cp=str(build)+':'+str(copy/'tools/voc-intake/lib')+'/*';javac=pathlib.Path('/opt/homebrew/opt/openjdk@21/bin/javac');java=str(javac.with_name('java'))
sources=[str(p) for d in ['src','test'] for p in (copy/'tools/voc-intake'/d).glob('*.java')]
compile_cmd=[str(javac),'--release','21','--add-modules','jdk.httpserver','-Xlint:all','-Werror','-cp',cp,'-d',str(build)]+sources
results=[]
def execute(name,cmd,timeout=120):
 try:
  r=subprocess.run(cmd,cwd=copy,env=os.environ,capture_output=True,text=True,timeout=timeout);exit=r.returncode;output=r.stdout+r.stderr
 except subprocess.TimeoutExpired as e:
  exit=124;output=str(e)
 (run/(name+'.log')).write_text(output)
 results.append({'name':name,'exit':exit,'command':cmd,'log':name+'.log','log_sha256':hashlib.sha256(output.encode()).hexdigest()})
 print(name,'exit',exit,flush=True)
 if exit:print(output[-1800:],flush=True)
 return exit
if execute('compile',compile_cmd)==0:
 for test in ['TimesalePresentationHoldTest','TimesalePublicWorkspaceLinkTest','ExistingCaseRepliesTest','ExistingSalesforceReplyTest','ExistingReplyFlowTest','ExistingCustomerDraftCallbackTest','ManualCrmStaffReplyTest','OperationsAdminSeederTest','TimesaleEditedProposalFlowTest','TimesaleRuleReviewTest','TimesaleCustomerLinkTest','TimesalePreparedStartTest','TimesaleConsecutiveRefreshTest','SalesforceTimesaleResetTest','SalesforceScopedResetRuntimeTest','SalesforceSourceFreezeTest','TimesaleStopConfirmationTest','TimesaleInquiryDisplayTest','SalesforceReplayRuntimeTest','SalesforceTimesaleReplayParentTest','TimesalePresentationWindowTest','TimesaleBulkResponsivenessTest','SalesforceTimesaleTransportTest','TimesaleSalesforceEngineTest','SalesforceTimesalePipelineTest','SalesforceSingleRunHostTest','SalesforceTimesaleCollectorTest','TimesaleReplayHostTest','TimesaleReplaySlackParentTest','TimesaleIntegratedRuntimeTest','SalesforceCaseCatalogTest','StaffOriginalReadTest','CaseEvidenceSourceTest','CaseEvidenceWorkflowTest','HistoricalBackfillTest','HistoricalFeedbackTest','LiveConsoleRuntimeTest','TimesaleWorkspaceTest','TimesaleSlackTest','TimesaleSlackBoundaryTest','TimesaleSlackBootstrapTest','TimesalePresentationTest','TimesaleAiCompactTest','TimesaleFastProfileTest','TimesaleBulkReplyTest','TimesaleBulkBoundaryTest','TimesalePublicReplyTest','TimesaleCustomerReplyBoundaryTest','TimesaleAutomationTest','TimesaleApprovalBoundaryTest','TimesaleStreamingTest','TimesaleStateStoreTest','TimesaleAiTest','TimesaleCorpusTest','TimesaleAiFlowTest','TimesaleDetectorTest','TimesaleRulesTest','TimesaleFlowTest','TimesaleHttpTest','TimesaleRecoveryTest','ResolutionPortalTest','ConsoleIntakeIntegrationTest','ConsoleConnectedTest','CustomerIntakeTest','StaffManagementTest','StaffNotificationsTest','MainDevelopmentIntegrationTest','CaseRevisionTest','ResolutionOperationsTest','ResolutionEngineBridgeTest','ServerAiModelTest','PublicVocServerTest','LocalApiRunnerTest']:
  execute(test,[java,'--add-modules','jdk.httpserver','-Dvoc.root='+str(copy),'-cp',cp,test]+([str(run)] if test=='TimesaleSlackBootstrapTest' else []))
 execute('node',['node','--test',str(copy/'tools/voc-intake/test/ExistingReplyUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleRuleReviewDomTest.cjs'),str(copy/'tools/voc-intake/test/IntakeConnectionTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleWorkspaceUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleSalesforceUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleDomainUiTest.cjs'),str(copy/'tools/voc-intake/test/ServerCatalogLoadingUiTest.cjs'),str(copy/'tools/voc-intake/test/StaffLoginDestinationUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleBulkUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesalePresentationUiTest.cjs'),str(copy/'tools/voc-intake/test/TimesaleSlackUiTest.cjs'),str(copy/'tools/voc-intake/test/customer-intake-ui.test.cjs'),str(copy/'tools/voc-intake/test/customer-reply-refresh.test.cjs'),str(copy/'tools/voc-intake/test/inquiry-permission-ui.test.cjs'),str(copy/'tools/voc-intake/test/PublicPreviewTest.cjs'),str(copy/'tools/voc-intake/test/ConsoleContractTest.cjs'),str(copy/'docs/design/voc-console-baseline/model.test.cjs')])
(run/'results.json').write_text(json.dumps({'source':str(repo),'copy':str(copy),'build':str(build),'results':results},ensure_ascii=False,indent=2))
print('EVIDENCE',run,flush=True)
print('FAILED',sum(x['exit']!=0 for x in results),flush=True)
sys.exit(any(x['exit']!=0 for x in results))
PY
