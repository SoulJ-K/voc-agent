# 공개 주소의 실제 AI 접수·조사 연결

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


2026-12-07 사용자 요청으로 기존 로컬 기능을 공개 `/support/`·`/voc/`에서 같은 실행본·자료로 사용하도록 연결했다. 기준 브랜치는 `codex/voc-salesforce-full-catalog`, 기준 커밋은 `7b905f7b261f270f2d44b3bf7b0a07ac0a94fc5c`다. 미커밋 작업이며 push·PR·main 병합은 하지 않았다.

## 현재 경로

`https://ohwhatif.fun/support/`와 `https://ohwhatif.fun/voc/`는 기존 Caddy·임시 SSH 통로·맥의 경로 중계기를 거쳐 각각 48766·48765의 같은 Java 실행본을 사용한다. 도메인이나 서버의 Caddy·SSH 설정은 변경하지 않았다. 새로운 클라우드 이전·설치·상시 서비스 등록은 이번 범위가 아니다.

실행 진입점은 `tools/voc-intake/src/VocConsoleApp.java`다. 시연용 `ConsoleConnectedTest` 및 고정 응답 생성기를 실제 실행 경로에서 제거했다. 접수와 조사는 기존 `CustomerIntake`·`ResolutionWorkflow`·`SalesforcePortalIntake`를 사용한다. 현재 실제 모델은 기존 `gpt-6.1-sol`이며, 도구 사용을 차단한 Codex app-server JSON 연결을 사용한다.

- 접수 모델 기록: `CODEX_APP_SERVER_CHATGPT`
- 조사 모델 기록: `CODEX_APP_SERVER_INVESTIGATION`
- Salesforce 신규 가상 문의 관찰: 기존 `SalesforceAutoIntake`의 승인된 제목 표식과 시작 경계·중복 방지를 유지한다.
- 고객 접수 저장 시도 복구: 현재 승인 정책의 기존 `binding.json`·`attempt.json`을 읽고 같은 Case를 독립 재조회한다. 실제 Salesforce 저장을 반복하지 않고, 처리 기록 연결이 빠진 경우만 기존 엔진으로 연결한다.
- 공개 화면은 실행 모드·자동 감시 상태를 표시한다. 기존 기록을 소급하여 실제 AI 결과로 바꾸지 않는다.

`run-console-connected.sh --fixed --salesforce`도 기존 비공개 환경과 승인 정책을 받아 이 실제 실행 진입점으로 시작하도록 수정했다. `--synthetic` 등 별도 시안 실행과 구분한다. 인증값은 코드·문서에 넣지 않는다.

## 실패 원인과 수정

### 서버 교체 뒤 열려 있던 고객 화면의 접수 거절

이전 고객 화면이 갖고 있던 요청 확인값과 새 서버의 값이 다른 것을 지문으로 대조했다. 화면 조회는 가능하지만 POST가 거절되는 상황을 공개 주소에서 재현했다. 고객 `post()`는 현재 `/api/view`를 읽어 확인값을 갱신한 뒤 요청한다. 서버가 바뀌어 접수 검토 단계가 사라진 경우 원문·문의 식별자를 유지하고 재확인을 요구하며, 확인 POST를 자동으로 반복하지 않는다. 이 API는 기존 동일 출처·호스트·고객 범위 검사를 유지한다.

### Salesforce 저장 뒤 로컬 처리 기록 연결이 빠진 경우

실제 새 Case `00001174`는 Salesforce와 기존 저장 시도 장부에 있었지만 공유 `cases/`에 없었다. 현재 승인 정책과 원래 요청을 대조하여 같은 Case를 다시 읽고 연결했다. 새 Case를 만들지 않았다. 실제 AI 조사 결과 품질팀의 `WAITING_CUSTOMER` 상태로 연결됐다. 사용자에게 들은 ‘비옷’ 문의와 이 건이 같은 문의인지는 확인하지 못했다. 제목·원문에 ‘비옷’이 정확히 일치하는 새 문의는 찾지 못했으며, 닫힌 화면의 원문·접수번호를 임의 복원하지 않았다.

### 최초 조사 모델 응답 시간 초과

공개 접수 시험 `00001175`의 최초 Codex exec 조사 호출이 응답 없이 90초 제한에 도달해 `HELD`가 됐다. 이를 성공으로 취급하지 않았다. 같은 입력을 기존 app-server 연결로 호출해 약 7.3초 안에 올바른 첫 조회를 받은 것을 확인하고, 실제 조사 연결을 이 방식으로 바꿨다. 첫 결정이 미확인이고 처리·확인 범위·조치 기록이 없는 경우에만 호스트가 한 번 재개할 수 있도록 제한했다. `00001175`는 같은 접수번호로 1회 재개해 완료했으며 새 접수나 Salesforce POST를 반복하지 않았다.

## 실제 공개 주소 검증

공개 고객 상품 화면에서 가상 상품 문의 한 건을 실제 버튼으로 접수했다.

1. 실제 AI가 원문을 정리했다. 접수 검토 기록의 모델 종류를 확인했고 `fallback=false`였다.
2. 고객이 확인·등록한 뒤 Salesforce 저장과 독립 재조회를 확인했다. 문의번호는 `00001175`다.
3. 고객 화면과 `/voc/`에서 같은 번호·원문·Case 연결을 확인했다. Salesforce 독립 조회 결과도 정확히 한 건이며 원문이 일치했다.
4. 실제 조사 AI가 공식 상품 자료를 조회했고 상품팀으로 연결했다. 최종 내부 상태는 `PRODUCT_ANSWERED`다.
5. 검증된 자료의 답은 트레일 플렉스 러닝화 안개색 270 mm 옵션, 무게 310 g, 한 짝·깔창 포함 기준이었다. 실제 조사 app-server 호출 기록 2개가 모두 성공했다.
6. Salesforce 상태는 `New`로 유지됐다. 고객 공개 댓글 자동 등록·메일·Slack·실제 거래·자동 종결을 수행하지 않았다.

검사 시점에는 Salesforce 149건과 기존 로컬 문의 9건을 합친 업무 목록 158건이다. 원래 147건에 사용자 접수 `00001174`와 검증용 `00001175`가 추가된 수다. 이는 과거 목록 읽기 연결까지 검증한 시점의 기록이다. 이후 사용자가 기존 미배정 145건의 실제 AI 분류·배정·조사를 별도로 승인했으며, 아래 후속 처리와 구분한다.

## 보존과 권한

기존 13개 직원 계정·비밀번호 환경을 값 변경 없이 프로세스에 승계했다. 기존 공유 자료 36개 파일은 원래 SHA-256 지문과 동일하다. 기존 11건의 원문·답변·이력과 Salesforce 연결 2건을 보존했고, 실제 새 저장 2건을 기존 번호로 연결했다.

모든 직원의 원문 열람, 내 팀 기본 보기와 개인 배정 우선 정렬, 기존 배정·답변 권한을 유지한다. 고객은 기존 고객 범위만 보며 직원 API를 사용할 수 없다. 고객 화면에는 Salesforce 문의번호가 있을 때 그 번호를 표시하고 내부 UUID 연결은 유지한다.

현재 자동 실행 권한은 분류·조회·조사·검증된 결과 기록 범위다. AI가 별도 조치를 선택하면 기존 실행 검증에 더해 읽기 조사 제한을 적용한다. 기존 고객 접수 Case 생성 승인은 유지하되, 다른 Salesforce 쓰기·고객 발송·거래·Slack 발송 승인을 확장하지 않았다.

## 검증 범위와 증거

최종 독립 scratch에서 제품 소스만으로 Java 21 `--release 21 -Xlint:all -Werror` 컴파일을 통과했다. 관련 Java 검사 7개 묶음, Node 검사 38개, 경로 중계 검사 7개를 통과했다. 새 검사는 연결 확인값 갱신, 검토 단계 유실 시 무전송, 접수 시도 복구의 무중복, 결과 없는 첫 조사에만 1회 재개를 확인한다. 전체 프로젝트 회귀를 수행한 것은 아니다.

현재 실행·검증 폴더: `<활성-프로필>/cache/scratch/voc-live-service-xlfxmc7u/`, 최종 확인 PID 50328.

- `source-fingerprints.json`, 각 Java 검사 로그·`java-results.json`, `node.log`
- `resume-inquiry.log`, `public-proof.json`, `final-data-verification.json`
- 실제 데이터 범위의 `intake-ai/`, `investigation-ai/` 내 호출 기록과 문의별 모델 이력
- 초기 연결 오류와 transport 시험은 `voc-live-runtime-1pnb4zah`, `voc-live-connected-runtime-3awillc4`, `voc-public-live-final-8awvr79m`의 별도 자료를 보존한다.

호출 원로그·가상 원문 대량 복제·캡처·인증 환경은 Git에 포함하지 않는다. 현재는 맥·게이트웨이·임시 통로가 실행되는 동안 제공되는 연결이며, PC 종료·잠자기·통신 단절 뒤 자동 복구와 상시 운영은 별도 검증하지 않았다.


## 기존 미배정 145건 후속 처리 — 완료 검증

사용자가 145건 전체에 실제 AI 분류·팀 배정·조사를 명시 승인했다. `SalesforceHistoricalBackfill`은 사용자 화면에서 호출할 수 없는 호스트 명령으로, SHA-256이 고정된 가상 문의 목록을 먼저 전부 검사한다. 조회된 149건 중 기존 연결 4건을 제외한 145건이며, Closed 30건도 포함한다. 다른 org나 기존 109건 전용 `FashionCaseReader`의 신뢰 경계는 변경하지 않았다.

처리는 기존 `ResolutionWorkflow`를 사용한다. Salesforce Id로 같은 내부 문의에 연결하고 기존 기록이 있으면 다시 접수하지 않는다. 별도 과거 문의 표식을 사용하여 신규 문의 감시기의 대기열과 섞지 않는다. 두 처리 연결이 기존 파일 잠금을 공유하며, 각 연결은 한 문의씩 분류·조사한다. 첫 AI 응답에서 원문 인용·분류 이유·담당 팀을 검증하고, 원문 구간별 확인 범위와 조회·인계 결과를 보존한다. 고객·거래 소유권을 독립 확인하지 못하면 임의 연결하거나 조회하지 않으며 필요한 자료와 확인 업무를 남긴다.

분류 결과의 팀 이름 형식 검증과 고객의 ‘취소해 주세요’ 같은 원문 인용을 실행 지시와 구분하는 문제를 실제 첫 2건에서 확인해 수정했다. 인용은 원문에 존재해야 하며, 실제 실행 결정의 허용 목록과 직원 업무의 위험 지시 차단은 유지한다. 처리 결과나 조치가 적용되지 않은 읽기 조사만 최대 조사 단계 3회 안에서 호스트가 재개할 수 있다. 조회 성공 뒤 다음 응답이 유실됐을 때에도 이전 관측을 보존하고 필요한 원본을 다시 읽는다. 이전 호출·분류·이력은 지우지 않는다. 분류 검증 전에는 미배정으로 표시하며, 이전 형식 거절 사유를 다음 실제 모델 입력에 제공한다. 서버가 분류나 답변을 대신 만들어 통과시키지 않는다. 응답 없는 호출의 재개에서는 같은 모델의 대기 시간만 60초로 늘리며 공개 신규 접수의 기본 30초는 유지한다.

신규 `HistoricalBackfillTest`는 Closed 포함, 원문 보존, 팀 분류, 반복 전달 시 무호출·무변경, 고객 호출 거절, 145번째 항목까지 선검사, 허용 팀 외 거절, 원문 인용과 위험 실행 지시 구분 및 응답 시간 범위를 검사한다. 새 scratch의 Java 21 컴파일과 관련 Java 11개 묶음, Node 38개가 통과했다. 전체 회귀를 수행했다는 의미는 아니다.

- 1차 실제 실행·원본 지문·고정 대상 목록: `<활성-프로필>/cache/scratch/voc-historical-ai-rzcaiv4v/`
- 최종 소스의 독립 build·회귀·재개 검증: `<활성-프로필>/cache/scratch/voc-historical-feedback-ajxy0u41/`
- 대량 원문·모델 원로그·화면 캡처는 로컬 검증 자료로만 보존한다.

2026-12-07 17:50 KST 최종 대조 결과, 대상 145건 전부 실제 AI 분류와 팀 배정·조사 결과가 저장됐다. 답변 준비 `READY` 6건, 고객 정보 대기 `WAITING_CUSTOMER` 7건, 담당 팀 확인 대기 `WAITING_TEAM` 132건이며, `HELD`·조사 중·미접수는 0건이다. 개인 담당자를 임의 선택하지 않았다. 이는 145건의 문제 해결이나 고객 안내 완료를 뜻하지 않는다. 거래 소유권·거래 원본을 확인할 수 없는 건은 누가 어떤 자료를 대조해야 하는지 남겼다. 10건에서는 실제 정책 자료 조회 관측을 저장했고 관측 10개가 VERIFIED였다. 나머지 문의의 미제공 거래 자료를 조회했다고 표시하지 않는다.

1차 145건 중 54건이 응답 시간 초과·형식 검증으로 보류됐고, 이미 결과가 저장된 91건은 건너뛰었다. 재개 뒤 남은 형식 보류 9건에는 실제 거절 사유를 제공해 최종 검증했다. 전체 모델 요청은 221회이고 대응하는 실제 호출 기록을 모두 찾았다. 전송 응답 성공 기록은 179개, 시간 초과 등 미확인 기록은 42개다. 전송 성공을 형식 검증·업무 완료로 취급하지 않았으며 이전 실패 기록도 보존했다. 최종 실행 보류는 0건이다.

최종 담당 팀은 결제팀 20, 주문팀 19, 배송팀 15, 전시운영팀 35, 상품팀 7, 매장운영팀 35, 품질팀 14건이다. 한 건은 추가 정책 조사 후 AI가 매장운영팀에서 결제팀으로 연결했고 최초 분류 이유와 최종 확인 업무를 보존했다.

독립 Salesforce 조회를 전후 승인된 voc Developer Edition 조직 확인으로 감싸 실행했다. 기존 149건의 Id·번호·제목·본문·상태와 연결 필드가 모두 그대로였고, 대상 Closed 30건도 유지됐다. 로컬 처리 기록은 158건이며 Salesforce 연결 149건·기존 로컬 9건이다. 같은 Salesforce Id의 중복 연결은 0건이다. 기존 자료 45개 파일의 SHA-256이 전부 동일하고 기존 13개 계정 설정도 유지됐다. 기존 로그인 서버 PID 50328을 재시작하지 않았으며 세션 저장소를 교체하지 않았다.

실제 공개 주소에서 직원 API의 Salesforce 원문 149건을 독립 조회와 전부 대조했다. 대상 145건 모두 연결·팀 배정·최종 상태가 표시됐고, 전체 업무 목록 158건·팀 미배정 0건·업무 미연결 0건을 확인했다. 7개 팀의 대표 문의 상세를 실제 브라우저로 열어 원문·번호·팀·실제 AI 표시·담당 업무를 검사했다. 00001042는 배송 원문과 배송팀 업무이며 Salesforce Closed와 내부 상태가 구분된다. 고객 화면에서 대상 145건의 내부 문의 Id가 노출되지 않았다. staff-payment의 기존 비밀번호로 공개 로그인에 성공했고 기본 결제팀 목록과 기존 개인 배정 2건의 최상단 표시를 확인했다.

공개 화면의 ‘표시 전용, 자동 조사 없음’은 Salesforce 전체 목록 조회 자체의 성격을 설명하는 기존 문구다. 이번 145건 조사는 명시 승인된 별도 호스트 명령으로 실행했으며, 목록 4초 조회가 매번 모델이나 전체 Salesforce 조회를 실행하도록 바꾸지 않았다.

최종 증거는 첫 실행 폴더의 `final-data-verification.json`, `independent-after.json`과 최종 소스 폴더의 `public-final-proof.json`, `public-render-samples.json`, `public-staff-payment.json`, `source-fingerprints.json`, `verification-inputs.json`에 있다. 화면 캡처는 로컬에만 보존한다. 과거 시험·중간 소스 복제본과 원래 공개 실행 폴더는 수정하지 않았다.


### 변경 파일과 실행한 검증 명령

- `ResolutionWorkflow.java`: 별도 과거 문의 수신, 미배정 초기 표시, 원문 근거의 분류 저장, 적용된 조치 없는 읽기 조사 재개.
- `ResolutionAgent.java`: 과거 문의 분류 계약, 정확한 범위 역할·필드 제약, 실제 형식 거절 사유 전달, 호스트 응답 대기 시간.
- `CustomerIntakeConnection.java`: 기본 30초 유지와 호스트가 선택한 30~90초 범위의 응답 대기.
- `SalesforceHistoricalBackfill.java`: 전체 대상 선검사·지문 고정·2개 읽기 처리 연결·중복 생략·결과 장부.
- `HistoricalBackfillTest.java`, `HistoricalFeedbackTest.java`: 경계·중복·권한·읽기 재개·거절 사유 전달 검사.
- 본 문서: 실제 처리와 보존·공개 검증 결과.

다음은 위 새 scratch에서 실제 실행한 명령의 형태다. 완료된 검증 폴더를 다시 실행하라는 안내가 아니다.

```sh
R=<활성-프로필>/cache/scratch/voc-historical-feedback-ajxy0u41
/opt/homebrew/opt/openjdk@21/bin/javac --release 21 -Xlint:all -Werror -cp "$R/tools/voc-intake/lib/*" -d "$R/production-build" "$R"/tools/voc-intake/src/*.java
# 제품 소스 독립 컴파일: 종료 코드 0
# 새 build의 Java 검사: 아래 11개 모두 종료 코드 0
# HistoricalBackfillTest HistoricalFeedbackTest LiveConsoleRuntimeTest ResolutionPortalTest
# ConsoleConnectedTest ConsoleIntakeIntegrationTest StaffOriginalReadTest StaffManagementTest
# SalesforceAutoIntakeTest SalesforcePortalIntakeTest SalesforceCaseCatalogTest
node --test "$R/tools/voc-intake/test/ConsoleContractTest.cjs" "$R/docs/design/voc-console-baseline/model.test.cjs" "$R/tools/voc-intake/test/IntakeConnectionTest.cjs"
# 38/38 통과, 종료 코드 0
python3 <활성-프로필>/cache/scratch/voc-historical-ai-rzcaiv4v/verify-final.py
# 원문·중복·실제 모델 기록·원래 자료 보존·독립 Salesforce 대조: 종료 코드 0
```

실제 접속 확인 URL은 `https://ohwhatif.fun/voc/`와 `https://ohwhatif.fun/support/`다. Salesforce 쓰기·고객 댓글 발송·메일·Slack·거래·자동 종결은 실행하지 않았다. 커밋·push·PR·main 병합은 하지 않았다. 맥과 기존 임시 연결에 의존하는 운영 제약은 그대로다.
