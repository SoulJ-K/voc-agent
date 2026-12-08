# 같은 주문의 관련 문의 조회 — FR-04 최소 서비스

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


## 최신 마감 판정 — Catalog/Portal·기존 상세 결합 확인

**범위 안내:** 아래 지문 대조는 문서 수정 전에 완료했다. 문서 수정 후 최종 보존·Git·문서 SHA 검사는 실행 차단으로 미완료이며, 차단된 명령을 우회하지 않았다. [차단·잔여 확인](intake-workspace-closeout.md)을 함께 본다.

독립 통합담당이 현재 결합본의 새 합성 수신·실제 브라우저에서 작업함 → 같은 주문 검색 → 기존 상세 → 질문·동일 응답 재전달·검토 인수까지 실행했다. 이번 마감담당은 시험·서버를 다시 실행하지 않고 저장된 명령·exit·원출력·사전/사후/현재 지문을 원본에 재대조했다.

- `test-related-inquiries.sh` 5 PASS, 작업함 8 PASS, discovery 34 PASS 및 별도 regressions 26 PASS이며 각각 exit 0이다. 현재 tools manifest 427개와 각 명령의 입력 436개에 불일치가 없다. 전체 회귀나 과거 584 PASS의 새 결합본 재검증을 뜻하지 않는다.
- Portal `/api/related`가 **실제 `RelatedInquiryLookup.select`**에 현재 열람 가능한 최소 행만 넘긴다. 정확한 `ORDER-TEST-001`은 4행, 접미사가 다른 번호는 0행이었다. 각 문의 식별자와 개별 상세를 유지하고, 검색·열기·재열기로 업무를 시작하거나 재실행하지 않았다.
- 조회·검색·상세는 저장 관측의 열람이다. 권한 회수 뒤 해당 내용은 숨기고 독립 문의는 유지했다. 정상 빈 검색과 입력 손상/권한 거부를 혼동하지 않는다. 같은 주문의 문의를 합치거나 조치 권한을 부여하지 않는다.
- 질문·검토 인수는 로컬 기록이며 전체 해결이 아니다. 이 경로의 CRM 자동 반영·고객 발송은 미연결이고, 실제 Salesforce 새 Case 운전·실AI·직원 인증·운영 배포·PC 종료 중 상주는 미검증 또는 미구현이다.

근거: 독립 통합검증 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/README.md`), 명령·exit·원출력 지문 (로컬 보존: `docs/verification/inquiry-workspace-integration-001/execution.json`), 문서 수정 전 현재 지문 대조 (로컬 보존: `docs/verification/intake-workspace-closeout-001/comparison-before.json`), [완료·보류](intake-workspace-closeout.md). verification 링크는 **로컬 보존 자료이며 현재 Git 제외 대상**이다.

## 이하: 담당 B의 구현 당시 기록 보존

아래 ‘미검증’은 B 단독 검사 당시의 구분이다. Catalog/Portal·기존 상세의 현재 한정 결합 판정은 위 안내가 우선하며, 당시 원출력·범위는 수정하지 않는다.

## 구현 범위와 연결 계약

`tools/voc-intake/src/RelatedInquiryLookup.java`의 단일 진입점:

```java
static JsonObject select(JsonArray visibleInquiries, String reportedOrderId)
```

**입력 전제:** `visibleInquiries`는 Catalog가 경로·호출자별 열람 권한·기록 무결성을 검사한 뒤 제공하는 최소 행 배열이다. 이 서비스는 그 권한을 새로 부여하거나 검증하는 인증 서비스가 아니다. 원시 discovery 행을 그대로 넣고 “허용된 문의”라고 취급하면 안 된다. 실제 직원 인증·운영 권한은 이 부품에서 구현하지 않았다. API/UI와 상세 진입 시 현재 권한 재검사는 담당 A의 Catalog/Portal 연결 범위다.

| 필드 | 자료형 |
|---|---|
| `case_identity` | 비어 있지 않은 문자열. Catalog가 검증한 개별 상세 식별자 그대로 유지 |
| `inquiry_id` | 비어 있지 않은 문자열. 별도 문의번호 그대로 유지 |
| `order_id` | 문자열 또는 명시적 JSON null |
| `subject` | 비어 있지 않은 문자열 |
| `status` | 비어 있지 않은 문자열. 상태값을 화이트리스트로 제한하지 않음 |
| `reported_at` | `Instant.parse` 가능한 문자열 또는 명시적 JSON null |
| `detail_available` | JSON boolean. 문자열/숫자를 boolean으로 강제변환하지 않음 |

위 필드는 모두 존재해야 한다. 출력에는 이 7개 필드만 deep copy로 투영하며, 입력에 추가 필드가 있어도 반환하지 않는다. 원문·경로·토큰·다른 주문 객체·유형 필드를 결과에 복사하지 않는다. 자유문장 자체의 비밀정보 제거는 Catalog의 최소정보 제공 책임이며 이 서비스가 문장 의미를 자동 검열한다고 주장하지 않는다.

반환값은 다음 4개 필드뿐이다.

```json
{
  "order_id": "ORDER-TEST-001",
  "query_status": "VALID",
  "inquiries": [],
  "current_external_verified": false
}
```

- 주문 형식은 기존 `WorkLifecycle.validatePolicy` 및 `SalesforceDiscoveryRunner.Settings`가 사용하는 `[A-Za-z0-9_-]{1,100}`을 따른다. 기존 합성 주문 `data/connection-check/intake-only/voc.json`의 `ORDER-TEST-001`과 호환된다. 형식 검사는 주문 존재·접근 권한의 증명이 아니다.
- 주문번호는 플랫폼 전체 고유번호의 **정확한 문자열 일치**로 비교한다. trim·대소문자 변환·부분일치·점포 대체·다른 후보 추정은 하지 않는다.
- 요청 주문번호가 null/빈 값/형식 부적합이면 `INVALID_NOT_GROUPED`와 빈 배열을 반환한다. `order_id`에는 요청값을 변형 없이 유지하며, 요청값 null은 JSON null이다. 정상 형식이지만 일치 문의가 없어도 `VALID`와 빈 배열이다.
- 행의 `order_id`가 명시적 null이면 어느 주문에도 묶지 않는다. 행 자체의 부적합 주문번호는 입력 손상으로 거부한다.
- 상태·유형·종료 여부로 제외하지 않는다. 같은 주문이어도 개별 `case_identity`와 `inquiry_id`를 보존하며 문의·업무·조치를 합치지 않는다.
- 입력 행 순서를 유지한다. 없는 접수 시각을 만들거나 현재 시각으로 채우지 않는다. `detail_available:false`도 그대로 유지한다.
- 같은 `inquiry_id`의 최소 7필드 본체가 동일한 재전달은 처음 나온 한 행만 유지한다. 최소 본체가 충돌하면 `IllegalArgumentException`으로 전체 선택을 거부한다. 부가 숨김 필드는 비교·노출 대상이 아니다.
- 누락 필드·잘못된 자료형·잘못된 시각·중복 본체 충돌은 `RELATED_INQUIRY_INPUT_REJECTED:`로 시작하는 예외다. 예외에 입력 원문/식별자 값을 넣지 않는다. 정상 빈 검색으로 숨기지 말고 Portal에서 검증 오류로 처리해야 한다. 다른 주문 행이나 요청 주문번호가 잘못된 경우에도 입력 손상 검사는 생략하지 않는다.
- 입력 배열·행을 바꾸지 않는다. 결과 변경과 입력 변경도 서로 영향을 주지 않는다.

외부 조회, 파일 열람/기록, 엔진 실행/재시작, 조치, 권한 확대, 고객 발송, Case 종료는 없다. `current_external_verified`는 항상 false이며 저장된 입력을 선택한 결과를 현재 외부 확인으로 표시하지 않는다.

## 합성 검증

담당 B 한정 검사다. JDK 21과 기존 고정 SHA-256의 Gson/어노테이션 JAR를 재사용했다. 설치·다운로드·`common.sh` 호출 없이, 새 활성 프로필 scratch 복제본과 매번 새 build에서 두 Java 파일만 명시적 sourcepath로 컴파일했다. 담당 A의 동시 개발 파일은 컴파일하지 않는다.

최종 실행 환경:

```bash
export HERMES_HOME=<활성-프로필>
export TMPDIR=<활성-프로필>/cache/scratch/related-inquiry-b-ygpd5_fk
bash "$TMPDIR/copy/tools/voc-intake/test-related-inquiries.sh"
```

종료 코드 `0`, `javac --release 21 -Xlint:all -Werror` 경고 없음. 실제 원출력의 검사군은 다음과 같다.

```text
PASS sameOrderKeepsSeparateDetails
PASS missingOrInvalidOrderIsNotGrouped
PASS projectionIsMinimalAndDetached
PASS malformedRowsAreRejected
PASS conflictingInquiryBodiesAreRejected
RESULT passed=5 failed=0
```

정상 사례는 같은 주문의 종료된 주문 문의·사람 대기 중인 결제 문의 두 건과 다른 주문 한 건이다. 두 건만 선택하고 각각의 상세 식별자를 보존한다. 없는 주문 단서/부적합 번호/빈 정상 검색/대소문자·부분일치 금지, 원본 불변·숨김 필드 제외·복사 독립성, 잘못된 필드 거부, 중복 본체 충돌 거부를 포함한다. 5는 검사군 수이며 제품 완료율이나 실제 처리 성공 건수가 아니다.

TDD 원출력은 같은 scratch 루트의 `red-initial.log`(서비스 없음 assertion, exit 1), `red-order-validation-assertion.log`(null 주문 처리 assertion, exit 1), `red-malformed.log`(문자열 boolean 수용 assertion, exit 1), `red-duplicates.log`(중복 본체 수용 assertion, exit 1)에 있다. 각 RED의 뒤쪽 모든 경계를 개별 RED로 확인했다고 주장하지 않는다. 나머지 세부 경계는 최종 GREEN으로 확인했다. 초기 null 행의 제품 예외 원출력은 `red-order-validation.log`에 별도로 보존했다.

최종 원출력 절대경로:
`<활성-프로필>/cache/scratch/related-inquiry-b-ygpd5_fk/green-final.log`

SHA-256: `c5069b7224ade7f3b336f60e1e9431b3a32667d367504840f35715250277152a`

최종 명령·환경·종료 코드·제품/복제본 소스 지문은 같은 루트 `final-evidence.json`에 보존했다.

| 최종 소스 (`tools/voc-intake/` 기준) | SHA-256 |
|---|---|
| `src/RelatedInquiryLookup.java` | `e4a8a1485372c7d2479f7488ace128d4ca38b2a51b5088eabd11610a73c9191b` |
| `test/RelatedInquiryLookupTest.java` | `201982bedd36567494ac1bfea6f2d3b659cbb90aebd876a0da4a97ad44d58c16` |
| `test-related-inquiries.sh` | `22e92293186de5106d944ca27b9f67de7f9dc68402892872a5ea3b0d3f616dcc` |

**미검증:** A의 Catalog/Portal API·UI 결합, 상세 URL 실제 이동/렌더링, 호스트 독립 통합 검증, 전체 제품 회귀, 실제 Salesforce/org, 실제 AI, 실제 직원 권한. 이 한정 검사 결과를 그 범위의 성공으로 확대하지 않는다. 기존 완료 verification/live/trial/runtime는 변경하거나 재실행하지 않았다. Git 스테이징·커밋·push도 하지 않았다.
