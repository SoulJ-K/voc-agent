# 여러 문의의 로컬 작업함 → 기존 상세·사람 응답

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


## 최신 마감 판정 — 저장된 결합검증을 현재 지문에 대조

**범위 안내:** 아래 지문 대조는 문서 수정 전에 완료했다. 문서 수정 후 최종 보존·Git·문서 SHA 검사는 실행 차단으로 미완료이며, 차단된 명령을 우회하지 않았다. [차단·잔여 확인](intake-workspace-closeout.md)을 함께 본다.

독립 통합담당이 새 scratch·새 합성 문의에서 **수신 → 작업함(사람대기 2·수신 1·결과불명 1) → 같은 주문 검색 → 기존 상세 → 질문 → 동일 응답 재전달 → 검토 인수**를 실행했다. 실제 브라우저의 loopback 포트 간 이동·렌더링도 확인한 기록이다. 이번 마감담당은 새 시험이나 서버 실행 없이 그 명령·exit·원출력·사전/사후/현재 지문을 읽어 재대조했다.

- 통합 원출력: `test-inquiry-portal.sh` **8**, `test-related-inquiries.sh` **5**, `test-discovery.sh` **34**, `test-discovery.sh regressions` **26 PASS**, 각각 exit 0. 이는 한정 결합검증이지 전체 회귀가 아니다. 과거 584 PASS를 이후 A/B 결합본의 성적으로 전용하지 않는다.
- 저장 tools 지문 427개가 현재 원본과 일치한다. 각 명령의 복제본 입력 436개도 사전/사후 및 현재 원본과 일치한다. 공용 `build/`는 과거 tools manifest의 제외영역이며 이번에도 실행·변경하지 않는다.
- GET·검색·열기·재열기는 업무 파일 무변경이다. 질문은 인수가 아니고, 동일 `reply_id` 재전달은 추가 이벤트 없이 참조만 반환한다. 검토 인수 뒤에도 `WAITING_HUMAN`이며 전체 문의 해결·주문 책임 전체 이관이 아니다.
- Host/Origin·현재 읽기 권한·CSRF 검사와 **Origin 없는 GET `/`·query 없음·navigate/document만 허용하는 same-site 예외**를 유지한다. 실제 직원 로그인·운영 권한의 증명이 아니다.
- 이 작업함에서 연 상세의 CRM 자동 반영은 미연결이며 고객 발송·종결도 없다. 실제 Salesforce 새 Case 자동수신 운전·실AI·PC 종료 중 상주/재기동은 이번 완료 범위가 아니다.

근거: 독립 통합검증 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/README.md`), 실행 명령·exit (로컬 보존: `docs/verification/inquiry-workspace-integration-001/execution.json`), 문서 수정 전 현재 지문 대조 (로컬 보존: `docs/verification/intake-workspace-closeout-001/comparison-before.json`), [완료·보류와 재개 경계](intake-workspace-closeout.md). verification 링크는 **로컬 보존 자료이며 현재 Git 제외 대상**이다. 공개 배포 자료로 간주하지 않는다.

## 이하: 구현 당시 기록 보존

아래의 ‘독립 대조 전/최종 확인 전’은 각 구현 당시 상태다. 현재 로컬 결합검증 판정은 위 최신 안내를 따른다. 당시 실패·수정·개별 검증 기록은 그대로 보존한다.

## 판정: 목록 → 기존 상세 → 질문·인수의 로컬 연결 확인

실제 브라우저의 포트 간 문서 이동을 막던 same-site 충돌은 사용자 명시 승인 범위의 최소 헤더 판정 수정으로 해소했다. 기존 `InquiryServer`의 Host·Origin 검사를 먼저 유지하고, **Origin 없는 GET `/` + RawQuery 없음 + `Sec-Fetch-Mode: navigate` + `Sec-Fetch-Dest: document`만 same-site 예외**로 허용한다. `Sec-Fetch-User`는 필수가 아니다. cross-site 문서/API, same-site API/POST, Origin 있는 same-site 문서, 잘못된 Host/Origin, query는 계속 차단한다. nonce CSP·CSRF·읽기 전용·현재 권한 검사는 그대로다.

기존 브라우저 실패와 RED 로그는 수정하지 않고 보존했다. 새 scratch 복제본의 엄격 컴파일·한정 합성 시험은 **8 PASS, exit 0**이며 입력 440개 변경 0이다. 실제 ego-browser에서 관련 주문 검색 → 목록의 상세 열기 → 기존 상세 질문 제출 → 검토 인수 확인까지 확인했다. 실브라우저가 보낸 상세 이동 헤더도 same-site/navigate/document, Origin 없음으로 관측했다. 탐색 전후 업무 파일 199개 변경은 0이며 질문·인수 뒤 주문/화면 원본과 독립 문의는 그대로다.

이 예외는 루프백 문서 탐색 허용이지 헤더 위조 방지·직원 인증의 완성이 아니다. 감독자 독립 대조·별도 통합담당 최종 확인 전 전체 제품 완료로 판정하지 않는다. 실제 org·실AI·CRM 반영·고객 발송·종결·배포는 이번 시험에 없다.

## 기능과 실행

FR-10의 작은 입구다. 호스트가 지정한 discovery registry **하나**에서 저장 문의를 읽고, Case 번호를 직접 입력하지 않고 목록에서 선택해 기존 상세로 들어간다. 자동 수신기·단일 문의 엔진·사람 응답 처리기는 다시 만들지 않았다.

```bash
bash tools/voc-intake/portal.sh --registry <신뢰된 discovery 장부>
# 새 합성 시험에서 사람 응답까지 사용할 때만 호스트가 신원을 고정한다.
bash tools/voc-intake/portal.sh --registry <신뢰된 discovery 장부> --reviewer HUMAN-TEST-001
```

- JDK 21과 기존 고정 SHA 라이브러리만 재사용한다. 설치·다운로드·공용 build 변경은 하지 않고 활성 프로필 scratch에 새 build를 만든다.
- `127.0.0.1` 임의 포트에 연다. 실제 반환 URL만 사용한다. 종료하면 작업함이 만든 상세 서버도 종료된다.
- `--reviewer`가 없으면 상세도 읽기 전용이다. 지정한 값은 호스트가 선택한 **합성 신원**이며 실제 직원 인증이 아니다.
- 질문·검토 인수·허용된 사람 응답은 기존 `InquiryServer` → `ScreenReview` 경로를 그대로 쓴다. 같은 답을 작업함에도 다시 입력하지 않는다. 이 입구는 CRM 반영 정책을 자동 부여하지 않으므로 기존 상세의 `crm_reflection`은 비연결이다.

## 저장 문의와 상태

`scope.json`과 수신 `record.json`/`ready.json` 지문, canonical Case identity, namespace·생성계정·주문·시각 범위를 검사한다. 원문과 고정 adapter binding·workflow input/config를 대조하고 기존 `InquirySummary.view`의 현재 읽기 권한을 통과한 문의만 노출한다. 처리 전·상세 없는 문의도 고정된 config/읽기 정책 지문과 기존 `READ_SAFETY` 권한을 확인한다. 미완료 수신·손상·링크·읽기 거부는 제목·주문·경로 없이 **확인불가 건수**만 보인다. 독립 정상 문의는 계속 표시한다.

| 표시 상태 | 의미 |
|---|---|
| 수신됨 | ready까지 확인됐고 아직 시도 없음 |
| 처리 중 기록 · 현재 실행 여부 미확인 | 검증된 workflow의 저장 상태가 RUNNING. 프로세스 생존·실시간 처리의 증명이 아님 |
| 사람 확인 대기 | 확정된 discovery outcome과 기존 상세의 현재 WAITING_HUMAN |
| 결과불명 | 시도만 남음, UNKNOWN_NO_RETRY, 또는 RUNNING 아닌 상세가 있어도 discovery outcome이 유실됨. 재실행 없음 |
| 보류·중지·외부 대기·최초 증상 확인 단계 | 기존 workflow 현재 저장 상태. 전체 문의 해결·고객 응대 종료와 구분 |
| 현재 결과 CRM 미반영 | workflow는 있으나 `policy-reflections` 보관이 없음. 업무 상태와 별도로 표시 |
| 현재 결과 CRM 반영 미확인 | 반영 보관 폴더가 있어 이번 입구만으로 최신 결과의 반영 성공을 단정할 수 없음 |

반영 조회를 위해 기존 `SalesforceAdapter.show()`를 호출하지 않는다. 해당 메서드의 lock/디렉터리 생성으로 GET에서 파일 쓰기가 생기는 것을 피한다. 저장 반영 보관이 있다고 최신 결과 VERIFIED로 바꾸지 않으며, 정교한 반영 readback 표시는 기존 승인된 단일 문의 연결부의 책임으로 남긴다.

모든 화면은 **저장 기록 열람이며 현재 외부 재조회가 아님**을 밝힌다. 장부 1000건 한도를 그대로 유지한다. 대규모 pagination·새 queue·상주 자동 수신·알림·배포는 추가하지 않았다.

## A/B 공유 계약과 관련 문의

`InquiryCatalog`가 허용한 최소 행의 필드는 정확히 다음 일곱 개다.

```
case_identity, inquiry_id, order_id, subject, status, reported_at, detail_available
```

- `case_identity`: 기존 ID 검사로 확인한 canonical ID. 형식 오류·체크섬 오류를 보정해 찾지 않는다.
- `inquiry_id`: 내부 문의 ID가 생성됐으면 그 값. 아직 분류되지 않은 수신/초기 처리 건은 저장 원문의 외부 문의 ID다. 내부 ID를 지어내지 않는다. 클릭과 접근 제어는 항상 별도 `case_identity`로 한다.
- discovery receipt에는 주문/생성시각이 있어 그대로 사용한다. 없거나 손상되면 조회불가로 처리하며 값·현재시각을 추측하지 않는다.
- 표시용 반영 상태는 최상위 `reflection_status`의 이미 허용된 Case별 값으로 분리했다. 공유 행에 필드를 추가하지 않는다.
- 주문번호 입력은 `RelatedInquiryLookup.select(visibleInquiries, reportedOrderId)`에 연결한다. 현재 권한을 재검사한 행만 넘기며 종류·종료·진행 상태로 추가 필터링하거나 문의를 합치지 않는다. B 구현의 정확 일치·최소 필드 투영을 재사용한다.

## HTTP 경계

- GET `/`, `/api/view`: 저장 기록 투영만. sf·AI·엔진·상태쓰기·상세 서버 생성 없음.
- POST `/api/open`: 본문은 `case_identity` 하나만. 현재 장부/권한 재검사 후 고정한 workflow의 기존 상세 서버를 시작 또는 재사용하고 서버가 만든 loopback URL만 반환한다. 업무 시작·재개가 아니다.
- POST `/api/related`: 본문은 `order_id` 하나만. 현재 허용 목록에 B의 순수 함수를 적용한다.
- 브라우저는 경로·임의 URL·권한·검토 신원·execution policy를 지정할 수 없다. URL query, 추가 필드, 비JSON/초과 본문을 거부한다.
- loopback 바인딩, 기존 Host/Origin 검사, nonce CSP, POST의 Origin+`X-VOC-Token` 경계를 유지한다. 상세 서버에만 위의 정확한 same-site 문서 이동 예외를 적용한다. same-site API·POST와 cross-site는 계속 차단하며 사람 응답은 상세의 독립 토큰과 현재 권한 검사를 다시 거친다.

## 구현자 합성 검증 — 호스트 독립 대조 전

새 scratch 복제본에서 실행한다.

```bash
TMPDIR=<새 활성 프로필 scratch 복제본> \
PATH=<sf/sfdx/hermes/설치 도구를 거부하는 전용 경로>:/usr/bin:/bin:/usr/sbin:/sbin \
bash <새 복제본>/tools/voc-intake/test-inquiry-portal.sh
```

`catalog`/`portal`로 한정 실행할 수 있다. `demo`는 **새 합성 문의** 두 건을 기존 엔진으로 만든 뒤 별도 수신·불명 기록과 함께 띄우는 수동 UI 검증용이며 과거 완료 문의를 재개하지 않는다. 합성 모델 응답·가상 주문 서비스만 사용한다. `ScreenReviewTest.humanFix` 및 같은 효과의 필터 변경을 호출하지 않는다.

직접 확인하는 범위: 수신 최소 행·GET 무변경, 실제 처리 중 기록, 독립 사람대기/불명, 시도 결과 유실, 현재 결과 미반영, 현재 읽기 권한/고정 정책, receipt 손상·부분저장·symlink 격리, 목록 선택→기존 상세→질문·중복→인수, 읽기 전용, CSRF/Origin/경로·Case 범위 차단, B 관련 문의 연결. 기존 전체 회귀·실제 org·실AI·실제 직원 인증·운영 배포 완료로 확대하지 않는다. 개별 RED는 목록 부재·상세 입구 부재·사람대기 연결·처리 전 정책·처리 중 ID·outcome 유실에서 확인했고, 나머지 경계는 최종 GREEN 확인으로 구분한다.

최종 명령·exit·원출력·소스/입력 SHA는 구현자 인계의 scratch 증거를 따른다. 감독자의 독립 대조 전 제품 전체 완료 판정은 하지 않는다.

### same-site 문서 이동 수정의 증거

- 보존 RED: `<활성-프로필>/cache/scratch/inquiry-portal-a-navigation-red-edv687it/test-all.txt`, exit 1, SHA-256 `e43192ec24fdcb23cda57869fcdd40bc50acbd65a254f740ce3770b4ddf0b2c1`.
- 새 GREEN: `<활성-프로필>/cache/scratch/portal-navigation-green-2r11csgn/test-all.txt`, exit 0, SHA-256 `cf3b0d0179f73d8bbd1d4ef6761ec7dee1b81df01deff68b458501c999bd3adf`. 같은 폴더 `execution.json`에 실제 명령, `inputs-before.json`/`inputs-after.json`에 입력 지문을 보관한다.
- `InquiryPortalTest.navigationSecurity`: 문서 이동의 정확 조건, Sec-Fetch-User 없는 정상 이동, cross-site 문서/API, same-site API/POST, mode/dest/Origin/Host/query 반례, CSRF 없는/잘못된 POST, 무변경을 확인한다. 현재 읽기 권한 회수 뒤 작업함·재열기·상세 GET 거부와 null reviewer의 읽기 전용도 확인한다.
- 실브라우저: `<활성-프로필>/cache/scratch/portal-navigation-browser-8mi86hlb/`의 `01-list.txt`~`09-permission-isolation.txt`, `navigation-real-headers.json`, `navigation-no-writes.json`, `reopen-no-writes.json`, `question-accept-readback.json`, 로컬 `accepted.png`를 보관한다. 정확 주문 검색 4행과 접미사만 다른 주문 0행, 목록 버튼→상세, 질문 제출, 검토 인수 확인, 재열기 URL 재사용을 직접 확인했다. 읽기 전용 창에는 응답 버튼이 없었고, 새 합성 정책의 읽기 권한 회수 뒤 상세 새로 읽기는 거부·작업함은 해당 제목 없이 확인불가 1건/독립 3행을 표시했다. 기존 필터 변경·완료보고·업무 재실행은 하지 않았다.
