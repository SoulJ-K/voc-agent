# 발표 전 로그인 준비와 긴급건 링크 진입 검증

## 동작

- 기준 커밋 `443c7f3`에서 표시 파일과 화면 검사만 변경했다. 직원 인증·권한·1시간 세션 만료·문의 유입 서버는 그대로다.
- 운영실의 `/#login-ready`는 로그인만 준비하는 주소다. 로그인 후에도 대기 화면에 머물며 문의 목록 조회, 발표 준비 요청, 자동 유입 예약을 보내지 않는다. 새로고침과 본문 건너뛰기에도 이 상태를 유지한다.
- `운영실 열기`를 누르면 기존 전체 문의 화면으로 이동하고 기존의 30초 유입 예약을 사용한다. 일반 운영실 주소와 F5의 기존 재연 동작은 유지한다.
- Slack의 현재 회차 링크는 해당 회차와 관제 목적지를 보존한다. 로그인 때문에 문서를 다시 불러온 경우에도 첫 진입은 기존 회차 조회로 처리하고, 한 번 사용한 이동 표시는 제거한다. 다음 F5는 기존 재연 동작을 따른다.
- 외부 사이트 진입 때 첫 요청에 Strict 로그인 쿠키가 빠져도, 같은 출처의 상태 조회로 기존 브라우저 세션을 확인한다. 세션이 없거나 만료되면 로그인 화면을 유지한다. URL에 인증값을 넣거나 Slack 계정만으로 권한을 부여하지 않는다.
- 로그인은 Slack 링크가 열리는 **같은 브라우저·프로필·주소**에서 해야 한다. localhost와 127.0.0.1, 로컬과 공개 도메인, 서로 다른 브라우저는 로그인 상태가 같다고 보장하지 않는다.

## 자동 검사

새 검사 실패를 먼저 확인하고 수정 후 격리 사본에서 아래 화면 검사 119개가 성공했다. 종료 코드 0, 실패 0이다.

```sh
node --test tools/voc-intake/test/ConsoleContractTest.cjs tools/voc-intake/test/StaffLoginDestinationUiTest.cjs tools/voc-intake/test/TimesaleWorkspaceUiTest.cjs tools/voc-intake/test/TimesaleUiTest.cjs tools/voc-intake/test/TimesaleSalesforceUiTest.cjs tools/voc-intake/test/ServerCatalogLoadingUiTest.cjs tools/voc-intake/test/customer-reply-refresh.test.cjs tools/voc-intake/test/inquiry-permission-ui.test.cjs
node --check docs/design/voc-console-baseline/connected.js
node --check docs/design/voc-console-baseline/timesale-workspace.js
```

기존 백엔드 빌드로 `StaffLoginTest`, `StaffSessionTest`, `TimesaleReplayHostTest`도 각각 종료 코드 0이었다. 작업 소스의 Java 104개가 실행 중인 빌드의 소스와 일치함을 대조했다. Java는 수정하지 않았으며 전체 백엔드 회귀를 새로 수행했다고 주장하지 않는다. 관련 화면 검사는 기존 `verify-timesale-local.sh`에 등록되어 있다.

## 실제 브라우저 확인

실제 AI·Salesforce·Slack을 호출하지 않는 별도 가상 시험 서버에서 확인했다.

1. 새 계정으로 로그인 준비 주소에서 로그인했다. `로그인 완료`와 `운영실 열기`가 보였다.
2. 대기 화면을 새로고침한 뒤 로그인 후 35초 이상 경과했을 때도 서버 상태 `READY`, 발표 준비 문서 수 0이었다.
3. `운영실 열기`를 눌렀을 때 `SCHEDULED`, 지연 30초가 기록됐다. 이후 가상 문의가 유입됐다.
4. 같은 브라우저에서 현재 회차의 관제 링크를 열자 로그인 양식 없이 긴급건 프레임이 표시됐다. 회차 수와 준비 문서 수는 각각 1로 유지됐다.
5. 다른 사이트의 링크를 클릭하는 실제 브라우저 이동에서도 추가 로그인 없이 같은 관제가 열렸다. 같은 회차와 준비 문서 수를 유지했다.

## 현재 로컬 적용과 보존

- 실행 중인 서버를 재시작하지 않고 표시 파일 5개만 적용했다. 원본 표시 파일은 별도 보관했다.
- 현재 로컬의 로그인 준비 화면을 열고 대기 문구를 확인했다. 현재 회차의 긴급건 링크도 별도 탭에서 읽었으며 로그인 양식 없이 관제 프레임이 열렸다. 승인·답변 버튼은 누르지 않았다.
- 사용자가 테스트하던 원래 탭을 이동·새로고침하지 않았다. 적용 전후 프로세스, 현재 회차, 회차 수, 발표 준비 문서 수가 같았다. 모든 현재 문의 파일과 직원 계정 파일의 SHA-256도 일치했다.
- 별도 가상 시험 서버만 종료했다. 실제 새 문의 생성·AI 재분석·Slack 재발송·승인·일괄 답변은 이 로그인 검증에서 실행하지 않았다.

## 검증한 표시 파일 지문

| 파일 | SHA-256 |
| --- | --- |
| `docs/design/voc-console-baseline/connected.js` | `9201e1a0b9246398758755d17cdd5f2da6ce3fa5a85e6a6ed5716396ecd91ce4` |
| `docs/design/voc-console-baseline/index.html` | `ea0f20780d6ce422d879f43b3dab2ca1d8136c2ec37063b953748650b172e788` |
| `docs/design/voc-console-baseline/styles.css` | `9f50acd7bbdbe2b549180426ab8b8bfdde99e0cc8db9bbc1999f6b89b29589b9` |
| `docs/design/voc-console-baseline/timesale-workspace.js` | `4ea759ac410b5a8b9eacdbb1293a527bde0c5c3aa04b953dd59613495a56776f` |
| `tools/voc-intake/ui/staff-login.html` | `30d7f4549fa5fe607b2ec61858106e1191a11286cb86ef6616b3e16568e91798` |

실패·성공 검사 원출력, 브라우저 관측, 적용 전 사본과 보존 대조는 개인 로컬 자료로 남겼다. 인증값·직원 계정표·문의 원문·스크린샷은 커밋에 포함하지 않는다.

## 남은 범위

현재 로컬 운영실에 적용한 결과다. 공개 도메인 런타임 적용과 실제 Slack 앱이 선택하는 기본 브라우저 설정은 이 검사에서 변경하지 않았다. Slack 메시지와 같은 목적지 링크를 브라우저에서 검증했으며 새 Slack 메시지를 전송하거나 실제 Slack 앱에서 메시지를 클릭하지 않았다. 별도 브라우저·프로필까지 로그인 상태를 공유하는 계정 연동 기능은 추가하지 않았다.
