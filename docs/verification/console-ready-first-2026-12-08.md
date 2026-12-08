# 시연 준비와 기존 문의 표시 분리

## 변경과 범위

- 기준 `8829c68`. 기존에는 최초 목록 응답을 받아도 새 회차 정리·준비가 끝날 때까지 목록에 반영하지 않아 빈 화면이 계속 보였다.
- 새 회차 준비에 앞서 기존 문의를 먼저 표시한다. 운영 관리자는 현재 회차의 문의 번호를 기존 관리 조회에서 읽어 이전 가상 문의만 제외한다. 일반 직원의 관리 조회 권한은 넓히지 않았다.
- 준비 중에도 기존 원문·저장된 조사 결과·이력을 읽을 수 있다. 이때만 변경·답변 등록 권한 표시를 임시로 내리고, 새 회차와 새 요청 인증값을 확인한 후 서버의 최신 권한으로 복원한다. 원본 문의와 직원 권한은 수정하지 않는다.
- 준비 중 선택한 기존 문의는 준비가 끝나도 유지한다. 새 회차에 없는 이전 시험 문의는 새 목록으로 돌아간다.
- 준비 실패 때도 기존 문의를 남기고 결과를 확인하지 못했다고 표시한다. 준비 요청을 자동으로 다시 전송하지 않는다.
- 사전 로그인 대기, Slack의 현재 회차 열람, 30초 예약, F5 재연과 기존 처리 기능은 유지한다. **유입은 회차 준비가 완료된 뒤 30초 예약으로 시작하며, 클릭부터 유입까지의 총시간을 고정하거나 외부 정리 시간을 없앤 변경은 아니다.**

## 자동 검사

기존 158건을 먼저 표시하는 새 검사 실패를 확인한 뒤 수정했다. 격리 사본의 아래 화면 검사 128개가 종료 코드 0, 실패 0으로 통과했다.

```sh
node --test tools/voc-intake/test/ConsoleContractTest.cjs tools/voc-intake/test/StaffLoginDestinationUiTest.cjs tools/voc-intake/test/TimesaleWorkspaceUiTest.cjs tools/voc-intake/test/TimesaleUiTest.cjs tools/voc-intake/test/TimesaleSalesforceUiTest.cjs tools/voc-intake/test/ServerCatalogLoadingUiTest.cjs tools/voc-intake/test/customer-reply-refresh.test.cjs tools/voc-intake/test/inquiry-permission-ui.test.cjs
node --check docs/design/voc-console-baseline/connected.js
node --check docs/design/voc-console-baseline/timesale-workspace.js
```

준비가 끝나지 않는 동안 기존 158건 표시, 이전 100건 제외, 원문 열람·변경 폼 제거·후속 권한 복원, 실패 시 보존, AI가 다른 유형으로 분류한 이전 시험의 번호 대조, 일반 직원 권한 유지, Slack 열람 구분과 선택한 상세 유지가 포함된다. 전체 Java 회귀를 새로 수행하지 않았다.

## 지연을 넣은 브라우저 검증

사용자 시험과 분리된 새 가상 서버에서 기존 문의 6건과 이전 시험 100건을 만들고 다음 회차 준비에 20초 지연을 넣었다. 실제 AI·Salesforce·Slack은 호출하지 않았다.

- 첫 브라우저 검사에서 AI 별도 분류 문의에는 표시 정보가 없어 이전 100건이 섞이는 것을 발견했다. 현재 회차의 정확한 문의 번호를 대조하도록 보강했다.
- 다음 검사에서 목록은 빨리 보였으나 준비 후 보던 상세가 목록으로 바뀌었다. 기존 문의 선택을 보존하도록 수정했다.
- 최종 새 환경에서는 클릭 후 약 253ms에 기존 6건이 표시됐다. 이전 100건은 제외됐고 준비 상태가 보였다. 약 333ms 시점에 기존 문의 상세로 이동해 원문을 읽었고 변경 폼은 없었다.
- 20초 지연 후에도 같은 문의 상세와 원문이 유지됐고 관리 폼이 복원됐다. 새 회차는 `SCHEDULED`, 예약 지연은 30초였다.

이는 격리된 로컬 검증의 관측 시간이다. 실제 158건 및 Salesforce·네트워크의 응답 시간을 같은 수치로 보장하지 않는다. 초기 검사 결과와 최종 성공 원출력·브라우저 관측은 각각 보존했다.

## 로컬 반영과 보존

- 현재 로컬에는 표시 파일 3개만 적용했다. 원본 표시 파일은 별도 보관했다.
- 사용자 탭을 이동·새로고침하지 않았고 서버를 재시작하지 않았다. 실제 문의 유입·승인·답변·이전 시험 삭제는 이번 검증에서 실행하지 않았다.
- 적용 전후 프로세스, 회차, 회차 수, 준비 문서 수가 같았으며 현재 문의 전체와 직원 계정 파일의 SHA-256이 일치했다.
- 이미 열린 화면은 이전 표시 코드를 유지한다. 다음에 운영실 문서를 열 때 적용된다. 공개 도메인 런타임은 이번에 변경하지 않았다.

| 표시 파일 | 검증한 SHA-256 |
| --- | --- |
| `docs/design/voc-console-baseline/index.html` | `4dbbb019b6cfe179e50fb74c73f5f6d29a9c86fd778c5588216ca0caecafd7f9` |
| `docs/design/voc-console-baseline/connected.js` | `5efc7545899e9daa089843a506ff4a4137bb3203b451b4cb5b72681716f42b84` |
| `docs/design/voc-console-baseline/timesale-workspace.js` | `40275cf19dc197a85cbdcf8c2f5eb7a4b5f2b312d40d53f86ef68b61ec4447df` |

검사 원출력·원본 표시 파일·보존 대조는 개인 로컬 자료로 남겼다. 실제 문의 원문·계정표·인증값·스크린샷은 커밋하지 않는다.
