# 자동수신·작업함·관련 문의·상세 연결 마감

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


## 판정

**현재 원본의 로컬·합성 연결은 저장된 검증과 문서 수정 전 지문 대조로 확인했다. 다만 문서 수정 후 최종 보존·Git·문서 SHA 대조 명령이 실행 차단되어 이번 마감의 최종 확인은 미완료다. 실제 Salesforce 새 Case 자동수신·운영 사용 완료도 아니다.** 기존 구현을 새로 만들거나 정교화하지 않았다. 독립 통합담당의 새 실행을 이번 마감담당이 저장된 명령·exit·원출력·입력 및 문서 수정 전 현재 소스 지문에 대조하고, 구현 당시 문서의 상태 안내만 갱신했다. 감독자가 시험을 직접 실행한 것으로 기록하지 않는다.

기준 브랜치는 `feat/salesforce-auto-intake`, HEAD는 `47ba7f10527f22b8bce047206f406db6805f836d`다. 작업 시작의 추적 수정·미추적 제품 파일은 기존 변경이며 그대로 보존한다. 별도 대시보드/내 업무 worktree·세션은 이번 대상이 아니다.

## 실제로 되는 사용자 흐름

1. **새 합성 문의 발견·선저장 → 기존 엔진 전달:** 한정된 시험 묶음의 원문·출처를 저장한 뒤 기존 실행부로 전달한다. 긴 조사나 사람 대기가 다음 수신을 막지 않는 합성 검사, 재전달·불명 결과의 재실행 방지 검사를 통과했다. 실제 org의 새 Case 수신 운전은 하지 않았다.
2. **작업함에서 상태 확인:** 독립 통합담당의 실제 브라우저에 사람대기 2·수신 1·결과불명 1행을 구분했다. 저장 `RUNNING`은 현재 프로세스 생존의 증명이 아니며, 불명 건은 ‘재실행하지 않음’으로 남긴다. 목록 열기가 자동 처리의 시작 조건은 아니다.
3. **같은 주문의 관련 문의 → 개별 상세:** Catalog가 현재 열람 가능한 최소 행을 제공하고, Portal이 실제 `RelatedInquiryLookup.select`로 정확한 주문번호를 선택한다. 정확 번호는 4행, 접미사가 다른 번호는 0행이었다. 문의 종류·종료 여부로 임의 제외하거나 같은 주문의 문의·업무·권한을 합치지 않는다. 다른 유형·종료된 문의의 포함은 B 단위검사 범위에서도 확인했다.
4. **기존 상세에서 질문·동일 응답 재전달·검토 인수:** 원문 → 확인된 진행/막힘 → 문장 속 구체 근거 → 필요한 행동 → 접힌 이력을 유지한다. 질문은 기존 근거로 기록하고 새 조사를 시작하지 않는다. 같은 본문·`reply_id` 재전달은 추가 기록 없이 기존 응답을 참조한다. 이는 버튼을 다시 눌러 새 ID가 생기는 경우의 중복 보장과 다르다. 합성 검토 인수 후에도 `WAITING_HUMAN`이며 **전체 해결·전체 책임 이관이 아니다.**

GET·검색·열기·재열기는 업무 파일 199개 무변경이었다. 동일 답변 재전달은 202개 무변경, 질문·인수는 허용된 로컬 기록만 바뀌었고 추가 원본 GET·업무 모델·주문 POST는 없었다는 저장 대조다. 초기 합성 엔진의 가상 주문 POST와 그 뒤 질문·인수의 POST 0을 구별한다. 저장 근거 열람은 현재 외부 재조회나 변경 승인이 아니다.

## 권한과 결과 표시의 경계

- 상세 이동은 Host/Origin 검사 후 **Origin 없는 GET `/` + query 없음 + navigate/document**에만 same-site를 허용한다. `Sec-Fetch-User`는 필수가 아니다. cross-site·same-site API/POST·잘못된 Host/Origin/query·CSRF 누락/오류는 계속 거부한다. 새 예외나 권한 확대는 추가하지 않았다.
- reviewer 없는 상세는 읽기 전용이며 직접 응답/인수 POST도 403이다. 합성 읽기 권한 회수 뒤 내용과 재열기는 거부하고 독립 문의는 유지했다. 이미 브라우저에 전달된 내용을 원격 삭제하는 기능은 아니다. 합성 신원·로컬 헤더 검사를 실제 직원 로그인·운영 인증으로 표현하지 않는다.
- 작업함의 ‘현재 결과 CRM 미반영/미확인’은 저장 반영 기록의 상태다. 이번 작업함에서 연 상세의 `NOT_CONNECTED`는 **그 화면의 CRM 자동 반영 정책이 연결되지 않았다는 뜻**이다. 업무 실패·전체 문의 해결이나 기존 Salesforce 반영 어댑터 전체의 미구현을 뜻하지 않는다. 고객 발송·Case 종결과도 별개다.
- 조사 당시 조건 재평가 구현과 최초 결과 생성 구현을 구분한다. 저장 상세의 소스 버전·구현 코드 위치는 미확인으로 남기며 현재 소스로 과거 출처를 채우지 않았다.

## 직접 대조한 증거와 한계

기존 완료 증거는 독립 통합검증 001 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/README.md`), 실행 기록 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/execution.json`), 원출력 체크섬 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/SHA256SUMS.txt`)이다. **모두 로컬 보존·Git 제외 자료**로, 공개 문서 배포에 포함됐다고 가정하지 않는다.

| 독립 통합담당의 실제 명령 | 저장 exit | 원출력 PASS 줄 |
|---|---:|---:|
| `bash tools/voc-intake/test-inquiry-portal.sh` | 0 | 8 |
| `bash tools/voc-intake/test-related-inquiries.sh` | 0 | 5 |
| `bash tools/voc-intake/test-discovery.sh` | 0 | 34 |
| `bash tools/voc-intake/test-discovery.sh regressions` | 0 | 26 |

마감 시 다음을 새로 읽기 대조했다. **이번에 제품 시험·브라우저·서버를 다시 실행한 결과가 아니다.**

- `source-before.json`·`source-after.json`·`source-current.json`의 내용과 SHA-256이 동일하다. manifest SHA-256: `f93b97b82621dd21b5bde6e802d260316544cdb3c21930bcfcb22fbcf92e9156`.
- 그 tools manifest 427개가 현재 원본과 일치하고 누락/추가/내용 변경이 없다. 기존 공용 `tools/voc-intake/build/`는 저장 manifest의 제외영역이다. 생성된 class를 새 소스로 오인하지 않고 별도 시작 보존 snapshot에 포함했다. 문서 수정 후 보존 대조는 실행 차단으로 미완료다.
- 네 명령의 입력 각 436개는 사전/사후와 현재 원본이 일치한다. 원출력의 PASS 목록·SHA를 `execution.json`과 대조하고 `SHA256SUMS.txt`의 43개 항목도 일치함을 확인했다.
- 문서 수정 전 tools 지문 대조는 완료했다. **문서 수정 후 전체 보존·문서 SHA·Git 마감·링크 검사 명령은 승인 전달 채널 종료로 실행 차단됐다.** 수정 전 대조 (로컬 보존: `docs/verification/intake-workspace-closeout-001/comparison-before.json`)와 차단 기록 (로컬 보존: `docs/verification/intake-workspace-closeout-001/closeout-blocked.json`)을 구분한다. `currentproducthash-comparison.json`, `git-end.json`, 문서 최종 SHA는 생성·확인하지 못했으며 성공으로 간주하지 않는다. 수정 전 현재 tools 지문 (로컬 보존: `docs/verification/intake-workspace-closeout-001/current-product-sha256.json`)은 소스 버전 관리나 커밋의 대체물이 아니다.
- 기존 임시 서버 종료 증거 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/server-shutdown.json`)는 네 포트의 listener 없음과 접속 실패를 기록한다. 이번에 서버를 새로 띄우지 않았다. 과거 종료 확인을 현재 서비스 가동 보장으로 바꾸지 않는다.

**현재 결합본의 전체 회귀는 미수행이다.** 과거 584 PASS는 그 당시 소스 성적이며 이후 A/B 결합본 전체의 성적으로 전용하지 않는다. 이번 범위는 위 네 명령과 저장된 실제 브라우저 여정의 한정 검증이다. 심각한 데이터 손상·권한 우회·원문 유실·불명 결과 재실행의 새 반례는 이번 한정 대조에서 발견하지 않았다. 운영 안전 전체를 증명한 것은 아니다.

## 남은 수동 구간·미완료·승인 보류

- 신뢰된 호스트가 유한 수신 설정·장부·현재 권한을 고정하고 프로세스를 시작해야 한다. 작업함/상세도 로컬 프로세스가 필요하다. PC 종료 중 지속 실행·자동 재기동·배포·상시 수신·실제 직원 로그인/운영 접속은 미구현·미검증이다.
- 현재 사람대기는 ‘PAID 제외 조건이 의도된 것인지’의 검토가 남았다. 인수는 판단·필터 변경·완료보고·독립 결과 확인·문의 종결을 대신하지 않는다. `ScreenReviewTest.humanFix`와 거절된 helper 또는 같은 효과의 대체 경로는 실행하지 않았다.
- 질문과 응답은 기존 상세에서 한 번만 입력하는 로컬 경로다. 이번 입구에 CRM 자동 반영이 연결되지 않았고 고객 발송·종결도 하지 않았다. 같은 답을 CRM에 다시 입력하게 하는 운영 대안을 이번 마감에서 추가하지 않았다.
- 실제 Salesforce 새 Case 자동수신 시험은 여전히 **미실행·새 승인 대기**다. `voc` 안전상태를 현재 조회하고, 새 고유 시험 묶음의 합성 Case 정확 2건을 생성·읽기 후 기존 합성 replay로 엔진에 전달하는 안은 **제안일 뿐 실행 승인 아님**이다. 실행하더라도 실AI false·댓글/고객발송/종결/기존 Case 수집/설정변경 없음·유한 기간과 한도 고정이 별도 범위여야 한다. 이번 사용자 부재 지시를 새 Case 쓰기·org 접근·범위 수집 허가로 확대하지 않았다.
- 이번에는 실제 org/sf 인증·읽기·쓰기, Hermes 업무 AI, 실제 금전거래, 메일/전원 설정, 설치·배포·권한 확대·외부 공개를 실행하지 않았다. 불명 결과는 원래 시도·실제 외부 결과 확인 전 재실행하지 않는다.
- 대량 pagination, cursor 이전 자료의 무조건 수신, 배정/원문 정정 자동 이관, 여러 설치 간 전역 exactly-once는 이번 완료 범위가 아니다. [자동수신 개발 기록](salesforce-auto-intake.md)의 과거 한정 검사와 남은 경계를 보존한다.

## 선별 커밋 후보와 제외·보류 — 실행 권한 없음

현재 기준점에 의존하는 변경은 **하나의 정직한 기능 기준점 후보**로 검토한다. 과거 기능별 이력을 새로 꾸미지 않는다. 아래는 경로 제안이며 내용 전체의 비밀정보/개인정보 검사·의존성 확인·staged export 검증 또는 커밋 승인이 아니다. `git add .`·stage·commit·merge·stash·reset·clean·원격 생성·push는 하지 않았다. 원격 등록은 시작 확인에서 없었고, 이번 마감 재조회는 실행 차단으로 미확인이다.

제품·시험의 추가/수정 후보(`tools/voc-intake/` 기준):

```text
portal.sh
src/InquiryCatalog.java
src/InquiryPortal.java
src/InquiryServer.java
src/RelatedInquiryLookup.java
src/SalesforceAdapter.java
src/SalesforceDiscoveryRunner.java
src/SalesforcePollingRunner.java
test-discovery.sh
test-inquiry-portal.sh
test-related-inquiries.sh
test/InquiryCatalogTest.java
test/InquiryPortalTest.java
test/RelatedInquiryLookupTest.java
test/SalesforceAdapterTest.java
test/SalesforceDiscoveryRegressionTest.java
test/SalesforceDiscoveryTest.java
```

- 문서 검토 후보: `docs/development/inquiry-portal.md`, `related-inquiry-lookup.md`, `salesforce-auto-intake.md`, `intake-workspace-closeout.md`. 앞의 구현 문서에는 개인 PC 절대경로가 포함돼 있으므로 **그 상태로 공개 가능 판정은 보류**한다. 이 마감에서 과거 원문을 정제·삭제하지 않았다. 현행 `AGENTS.md`는 이미 기준 규칙으로 유지하며 이번에 수정하지 않았다.
- 재현용 가상자료·비밀값 없는 고정 시험정책과 `tools/voc-intake/test/fixtures/`는 기존 버전과의 의존성을 함께 검토한다. 선택된 wrapper는 위 네 명령이며 실제 실행부·Java/보조 언어 전체의 의존성 감사나 깨끗한 export 실행을 이번에 수행했다고 주장하지 않는다. 필수 입력을 ‘로그’라는 이유로 무조건 제외하지 않는다.
- 기본 제외/로컬 보존: `.sf/`, `.sfdx/`, `.env*`의 비밀값, 인증·토큰·실행 승인 파일, `node_modules/`, `tools/voc-intake/build/`, `lib/*.jar`, 실행별 runs·장부·원본 응답, `docs/verification/` 원로그·중복 복제본·runtime 및 **모든 검증 스크린샷**. `.env.example` 등 비밀값 없는 예제는 별도 검토 대상이다. 제외는 삭제가 아니다.
- 새 마감 지문·검증 요약은 공개용 선별·내용 검토 전에는 현재 `.gitignore`대로 로컬 보존한다. ignored 증거 링크를 맞추려고 원본을 다시 포함하지 않는다.
- `docs/design/voc-workspace-target-v1.html`과 별도 대시보드/내 업무 worktree는 **이번 후보에서 보류·미접촉**한다. 다른 프로필·사용자 수정·기존 미추적 파일도 그대로다. GitHub 인증 확인·프로젝트 원격 등록·업로드 성공은 서로 별개이며 이번에는 외부 인증/접속도 하지 않았다.

## 재개 첫 행동

**먼저 이 마감 대조와 현재 브랜치/HEAD·작업 트리·tools 지문을 읽기 전용으로 확인한다.** 지문이 같으면 완료된 시험/runtime를 다시 운전하지 않는다. 로컬 확인을 새로 요구받은 경우에만 새 활성 프로필 scratch·새 build·새 합성 문의를 만들고 승인된 한정 명령을 사용한다. 서버 주소를 과거 포트로 추측하지 않는다.

실제 새 Case 자동수신으로 넘어가려면 호스트가 **새 쓰기/읽기 범위의 명시 승인과 현재 안전 조건**부터 확보한다. 승인이 없으면 org 행동은 보류한 채 이 로컬 마감 상태를 유지한다. 데이터 손상·권한 우회·원문 유실·불명 결과 재실행 위험이 새로 나오면 source 수정·우회 없이 정확한 파일/행·반례·미실행 외부 행동을 남기고 해당 작업을 멈춘다.
