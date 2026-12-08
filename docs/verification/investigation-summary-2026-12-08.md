# 조사 결과 요약과 접힌 근거 표시 검증

## 변경 범위

- 기준: `dd7aec5`. 상세 화면의 표시용 JavaScript·CSS와 관련 화면 검사만 변경했다.
- 기본 화면에는 현재 요청별 조사 결과와 확인 여부를 표시한다. 배경 정보는 결과로 반복하지 않는다.
- 원문 지문, 인용 자료, 전체 조사 원문과 처리 시점은 기본으로 닫힌 `근거·처리 이력`에 보존한다. 문의가 변경된 경우 이전 결과라고 표시한다.
- 문의·처리 이력·직원 계정의 저장 형식과 내용, 승인·답변 기능, 인증은 변경하지 않았다.

## 자동 검사

변경 전 새 화면 검사 실패를 확인한 뒤, 격리된 소스 사본에서 다음 명령을 실행했다. 종료 코드 0, 총 109개 성공, 실패 0이었다.

```sh
node --test tools/voc-intake/test/ConsoleContractTest.cjs tools/voc-intake/test/TimesaleUiTest.cjs tools/voc-intake/test/TimesaleWorkspaceUiTest.cjs tools/voc-intake/test/TimesaleSalesforceUiTest.cjs tools/voc-intake/test/ServerCatalogLoadingUiTest.cjs tools/voc-intake/test/customer-reply-refresh.test.cjs tools/voc-intake/test/inquiry-permission-ui.test.cjs
node --check docs/design/voc-console-baseline/connected.js
```

현재 판단과 과거 기록의 분리, 미확인·문의 변경 표시, 다섯 개 이상 요청 보존, HTML 문자 처리, 기존 타임세일·답변·권한 화면 계약을 검사했다. 최초 격리 사본에서 UI 자료 경로를 빠뜨린 실패도 별도 보존했으며, 필요한 UI 자료를 포함한 다음 사본에서 위 결과를 얻었다.

## 실행 중인 로컬 화면 확인

- 사용자 테스트의 기존 탭을 새로고침하거나 이동하지 않았다. 현재 회차 식별값을 지정한 별도 탭으로 같은 문의 상세를 읽었다.
- 기본 화면에서 배송 가능 여부, 3~5일 소요, 필요한 주소 정보가 보였다. 긴 검증 자료는 닫혀 있었다.
- `근거·처리 이력`을 펼쳐 원본 지문·원문·인용 식별값 보존을 확인하고 Enter 키로 다시 닫았다. 펼친 상태에서도 가로 넘침이 없었다.
- 표시 파일 두 개만 적용했으며 서버를 재시작하지 않았다. 적용 전후 프로세스, 시험 회차와 회차 수가 같았고, 확인 대상의 저장된 문의 및 직원 계정 파일의 SHA-256이 일치했다.
- 기존 탭은 이미 읽은 표시 코드를 유지한다. 수정 화면은 별도 확인 탭에서 볼 수 있다. 이 표시 수정 때문에 기존 시험을 새로 시작할 필요는 없다.

## 검증한 파일 지문

| 파일 | SHA-256 |
| --- | --- |
| `docs/design/voc-console-baseline/connected.js` | `68832289bf4bca5834f62891dc9a6740b9faf8a1a0ef16e2c74f65e190b4b2a2` |
| `docs/design/voc-console-baseline/styles.css` | `60d11c1725d89f99446d6b625210a050ff671ee28ec9aa8e3a363cdb16aa05a8` |
| `tools/voc-intake/test/ConsoleContractTest.cjs` | `523943b71010fdaf260f5a6cd02506dfea491256092f44d5a6863d0c565db6d0` |

개인 로컬 보관 자료에는 실패·성공 원출력, 시험 소스 지문, 표시 파일 적용 전 사본, 브라우저 관측과 보존 대조 결과를 남겼다. 실제 문의 원문·계정 자료·인증값·스크린샷은 이 문서나 커밋에 포함하지 않았다.

## 확인하지 않은 범위

표시 수정의 검사이며 전체 Java 회귀 검사나 새로운 Salesforce 문의 생성·AI 조사·Slack 발송은 실행하지 않았다. 공개 도메인에는 이 표시 수정이 아직 적용되지 않았다. Slack 계정과 운영실 직원 계정을 연결하는 자동 로그인 기능은 이번 변경에 포함되지 않는다.
