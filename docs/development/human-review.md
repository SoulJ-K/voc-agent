# 사람 요청·응답 확인·안전한 범위 재개 — 5번 첫 연결

## 무엇이 연결됐나

**주문·결제 원본이 서로 다르면 필요한 항목만 로컬 요청함에 넣고, 사람 응답을 수신하면 원본 재확인과 허용된 조사 재개까지 이어집니다.**

요청함은 사람이 확인할 항목과 근거를 저장하는 목록입니다. 현재는 Java 명령행으로 읽고 응답하는 로컬 연결부이며, 회사 메신저나 실제 직원 계정에 연결한 화면은 아닙니다.

```text
4번에서 원본 충돌 확인·사람 검토 필요 판단
  → 요청번호·버전·필요 항목·당시 근거를 장부에 저장
  → 요청을 받은 사람이 검토 범위만 명시적으로 인수
  → 응답 수신(handle)
       ├─ 질문: 당시 기록으로 답변, 새 조회·재개 없음
       ├─ 판단 메모/추가조사: 항목별 보류, 완료로 바꾸지 않음
       ├─ 중복 응답: 수신 확인만, 새 후속 작업 없음
       └─ 처리결과 보고: 현재 원본·권한·정책 재검사
            ├─ 불일치/미확인/다른 필수조건 남음: 계속 보류
            └─ 모든 필수항목 확인: 조회·다음 행동 판단만 자동 재개
```

예를 들어 주문 원본은 18,000원, 결제 원본은 19,000원이면 금액 검토를 요청합니다. 사람이 “정정 완료”라고 해도 원본이 그대로면 재개하지 않습니다. 금액과 통화가 모두 문제인 경우, 금액만 일치했다고 전체 업무를 재개하지 않습니다. 금액값 일치 확인은 결제 처리의 적법성이나 재전송 실행 허가를 뜻하지 않습니다.

## 이번 구현 범위

- 첫 요청 생성은 `PAYMENT_ORDER_MISMATCH`의 **금액·통화 충돌**에 한정합니다. 다른 사유를 전건 승인 요청으로 바꾸지 않고 명확히 거부합니다.
- 생성·검토 인수·응답·원본 검증·재개를 서로 다른 이벤트로 남깁니다. 기존 문의/업무/분류 근거와 최초 담당 인수 시각은 유지합니다.
- 사람은 해당 **검토 범위**만 인수합니다. 원접수 책임은 `VOC_INTAKE`, 주문 업무의 책임과 인수 계정은 기존 `ORDER_OPERATIONS` / `ORDER_READ_AGENT`입니다. 전체 담당 변경·외부 잔여작업 인수는 구현하지 않았습니다.
- 실제 알림 상태는 `NOT_SENT`입니다. 로컬 요청함에 보이는 것과 메신저 전달·직원의 수신/인수를 혼동하지 않습니다.
- 자동 재개는 `READ_ORIGINS` / `PROPOSE_NEXT_ACTION` 범위뿐입니다. 재전송·신규 주문·추가 결제·환불·취소·고객 발송·VOC 종료는 하지 않습니다.
- 기한·자동 재확인 주기·대체 연락 채널은 미정이며, `deadline:null`, `followup_schedule:NOT_CONFIGURED`로 표시합니다. 담당/대체 역할 표시는 실제 알림이나 예약 실행이 아닙니다.

## 파일과 역할

기준 경로는 `tools/voc-intake/`입니다.

| 파일 | 역할 |
|---|---|
| `src/ReviewLedger.java` | 근거에 맞는 요청 항목 생성, 응답/권한 검사, 사람 검토 이력 재생 |
| `src/HumanReview.java` | 요청함·인수·수신·현재 원본 검증·자동 후속 처리의 명령행 연결 |
| `src/WorkLifecycle.java` | 기존 v2 장부에 사람 검토 이벤트와 `RESUME_AFTER_REVIEW` 연결 |
| `src/Investigator.java` | 최초 인수를 반복하지 않고 기존 조회·판단 흐름 재사용 |
| `src/OriginApi.java`, `src/QueryProbe.java`, `src/NextAction.java` | 기존 실제 HTTP 조회와 관측/다음 행동 검사 재사용 |
| `review.sh`, `test-review.sh`, `test/HumanReviewTest.java` | 실행과 자동 검사 |
| `data/connection-check/intake-only/trial-human-review-policy.json` | 첫 가상 업무에만 범위를 준 검토 정책 |

새 DB·프레임워크·알림 서비스·MCP 등록·전역 설정은 추가하지 않았습니다.

## 명령

```bash
bash tools/voc-intake/review.sh --help
bash tools/voc-intake/test-review.sh
```

각 동작을 나누어 확인할 때는 다음 명령을 씁니다.

| 명령 | 하는 일 | AI 호출 |
|---|---|---|
| `create` | 마지막 충돌 판단에 연결된 요청 생성. 같은 요청 재생성은 무변경 | 없음 |
| `show` | 허용된 로컬 요청·이력 조회 | 없음 |
| `accept` | 검토 범위의 인수 수락 | 없음 |
| `reply` | 항목별 응답 수신만 저장 | 없음 |
| `verify` | 세 원본을 실제 HTTP로 재조회하고 항목별 확인 | 없음 |
| `resume` | 모든 필수항목을 다시 확인한 뒤 조회·판단 재개 | 있음 |
| `handle` | **수신 → 필요한 검증 → 허용된 범위 자동 재개**를 한 번에 연결 | 검증 통과 분기만 |
| `withdraw` | 요청 철회·버전 증가, 늦은 응답 차단 | 없음 |

모든 명령은 `--work-record`, `--work-id`, `--review-policy`, `--actor`를 명시합니다. `accept/verify/resume/withdraw`는 요청번호·버전, `reply/handle`은 응답 파일을 받습니다. `handle`은 자동 실행 계정도 `--service-actor`로 따로 받습니다. 구체 옵션은 도움말을 따릅니다.

### 수신 후 자동 후속 처리

아래 변수는 **새로 준비한 별도 합성 시험 장부·그 업무에만 범위를 준 정책**을 가리켜야 합니다. 완료된 검증 업무를 초기화하거나 아래 명령으로 다시 처리하지 마세요.

```bash
bash tools/voc-intake/review.sh handle \
  --work-record "$WORK_FILE" --work-id "$WORK_ID" \
  --review-policy "$REVIEW_POLICY" \
  --actor REVIEWER-TEST-001 --service-actor ORDER_READ_AGENT \
  --reply "$REPLY_FILE" \
  --policy data/connection-check/intake-only/trial-read-policy.json \
  --origins "$SYNTHETIC_ORIGINS" --runs-dir "$RUNS_DIR"
```

`handle`은 보고를 장부에 먼저 저장하고, 처리결과 보고에만 검증을 붙입니다. 질문이나 중복 수신 때문에 새 조사를 시작하지 않습니다. 필수조건이 남으면 기다리고, 모두 확인되면 재개 직전 다시 조회합니다. 외부 알림/CRM 수신 어댑터와 상주 작업자는 아직 없으며, 현재 수신 경계는 이 명령/Java 메서드입니다.

### AI 없이 현재 요청 보기

아래는 호출 형식이며 기존 실행 기록이나 실제 업무 식별자가 아닙니다. 새 합성 문의에서 생성한 기록과 그 문의에 결속된 시험 정책을 명시합니다.

```bash
bash tools/voc-intake/review.sh show \
  --work-record <WORK_RECORD> \
  --work-id <SYNTHETIC_WORK_ID> \
  --review-policy <MATCHING_SYNTHETIC_POLICY> \
  --actor REVIEWER-TEST-001
```

일반 업무 장부 조회는 기존 `assign.sh --show <업무기록.json>`를 그대로 씁니다.

## 응답 형식과 인수·권한

응답은 `request_id`, 숫자 `request_version`, `work_id`, 고유 `reply_id`, `items`를 명시합니다. 각 항목은 `item_id`, `kind`, `message`를 포함하며 질문에는 `question_code`도 필요합니다.

- `QUESTION`: `WHY_TARGET`, `WHY_ME`, `WHY_POLICY`, `WHY_BLOCKED`, `OTHER`. 당시 출처·조회시각·정책·미확인만 설명합니다. 모르는 이유를 지어내거나 새 조회 결과인 것처럼 답하지 않습니다.
- `INVESTIGATE`: 추가조사가 필요한 항목. 완료/승인이 아닙니다.
- `JUDGEMENT`: 판단 메모 수신. 실제 정정 결과가 아니므로 조건을 해소하지 않습니다.
- `CORRECTION_REPORTED`: 처리결과 **주장**. 검토를 인수한 응답자만 제출할 수 있고, 현재 원본을 다시 확인해야 합니다.

항목을 섞어 응답할 수 있지만 중복·미요청 항목·다른 업무/요청·다른 버전·임의 권한 필드는 묶음 전체를 거부합니다. `APPROVE_ALL` / `TAKE_OVER` 등은 지원하지 않습니다. 같은 응답번호의 다른 본문/응답자는 과거 기록을 덮어쓰지 않습니다.

검토 정책은 사람의 역할·해당 업무·주문·점포·현재 권한을 검사합니다. 생성/검증/재개의 권한은 나눠 검사하고, 관계없는 검토자 변경으로 현재 허용된 검증 전체를 중지하지 않습니다. 정책/대상/원본/요청 철회는 조회 경계와 늦은 결과 반영 전에 다시 확인합니다.

**`--actor`는 신뢰된 시험 운전자가 선택한 합성 신원입니다. 실제 직원 로그인·기업 권한 검증을 구현한 것이 아닙니다.** 운영 연결에서는 인증된 응답자와 서비스 실행 주체를 신뢰된 경계에서 받아야 합니다. 응답 JSON 자체가 신원·권한을 정하지 않습니다.

## 현재 상태와 실패 처리

- 요청: `OPEN` → `VERIFICATION_PENDING` / `PARTIALLY_VERIFIED` → `READY_TO_RESUME` → `RESUMED`.
- 업무: `WAITING_FOR_HUMAN_REVIEW` → `HUMAN_REVIEW_VERIFIED` → 기존 `INVESTIGATING` / `OBSERVATIONS_READY` / `NEXT_ACTION_RECORDED`.
- 보고는 받았으나 조회가 안 되면 `VERIFICATION_PENDING`으로 남깁니다. 사람의 말을 실제 반영 사실로 치환하지 않습니다.
- 이전에 확인한 항목도 이후 답변을 검증할 때 현재 원본으로 다시 확인합니다. 일치가 깨지면 다시 미확인으로 둡니다.
- 요청 철회는 새 버전과 사유를 남기고 해당 검토를 보류합니다. VOC 해결·외부 작업 취소·다른 업무 중지가 아닙니다.
- 원본 결과와 서버 감사 흔적은 다음 단계 전에 저장합니다. 응답 유실 시 실제 서버 흔적은 보존하되 받지 못한 결과를 만들지 않습니다.
- 수신/원본 검증/모델/장부/실행 파일 저장 실패를 자동 반복하지 않습니다. 이미 기록된 수신·근거를 보존하고 manifest와 장부를 대조합니다. 모델 timeout 뒤 gateway 작업이 중단됐다고 가정하지 않습니다.

기록은 로컬 검증용입니다. 실제 기업 권한의 원자적 보장·분산 처리·전송 직전 중지·외부 조건부 실행/중복 방지·장애 후 자동 복구·PC 종료 후 지속 실행은 이번 검증에 포함하지 않았습니다.

## 확인한 결과

- 신규 자동 검사 **59개 + 기존 회귀 183개 = 242개 통과**. 자동 검사에서는 모델 응답을 합성/재생하고 원본은 실제 루프백 HTTP로 조회했습니다.
- 실제 Hermes 조사 재개 **2건**을 확인했습니다. 기존 금액 충돌 업무를 이어간 시험, 별도 합성 업무에서 한 번의 `handle` 수신으로 자동 후속 처리한 시험입니다.
- 실제 모델 세션 3개·추론 호출 9회·중복 제거한 HTTP GET 결과 27개를 세션 export·서버 흔적·원본·장부와 대조했습니다. 별도 업무의 최초 조사 호출도 이 집계에 포함합니다.
- 사람 응답과 외부 수동 정정은 **시험 운전자가 만든 합성 입력/가상 원본 변경**입니다. 실제 직원의 수락이나 운영 결제 정정으로 설명하지 않습니다.
- 최종 제안은 `CHECK_RESEND_SAFETY`이며 8개 실행 안전 미확인을 유지합니다. 외부 조치 권한은 `NONE`, VOC 해결은 미확인, 고객 발송은 `NOT_SENT`입니다.

근거: [검증 기록](../verification/human-review-001/README.md).

**다음 작업:** 6번, 실제 조치를 준비하기 전 대상·권한·정책·중복·중지 조건을 함께 검사하는 안전 통제입니다. 아직 주문 재전송을 실행하지 않습니다.
