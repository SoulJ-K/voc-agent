# 화면 검토 응답 → 현재 자료 검증 → 같은 문의 후속 처리

> 문서 범위: 이 문서는 해당 부품의 계약·단계별 개발 기록입니다. 본문의 “현재”, 미지원 설명과 검사 결과는 각 기록 시점에 한정합니다. 이후 지정 문의의 Salesforce 수신·화면 응답·동일 문의 반영 제한 시험은 [저장소 안내](../../README.md)의 현황과 구분해 읽습니다. 새 문의 자동 발견·접수 전체 연결과 운영 완료를 입증한 문서는 아닙니다.

## 지금 무엇이 되는가

**화면 필터 검토를 맡은 합성 담당자가 수정 결과를 보고하면, 제품의 `handle` 한 번이 현재 거래·화면 조회와 검증을 이어갑니다.** 합성 조회에서 같은 주문의 표시를 확인한 경우에만 같은 문의를 `READY_FOR_CLOSEOUT`으로 진행합니다.

이는 **마무리 검토를 할 준비**이지 전체 문의 해결·고객 응대 완료·CRM 반영이 아닙니다. `resolved:false`, 고객 `NOT_SENT`, CRM `NOT_CONNECTED`를 유지합니다.

사람의 “고쳤습니다”는 점검 요청서와 같습니다. 예를 들어 필터를 수정했다는 보고가 와도 프로그램이 현재 주문·결제·접수·화면 조회를 다시 대조해 실제 포함 여부를 확인합니다. 필터가 그대로이거나 자료를 읽지 못하면 계속 기다립니다.

## 연결 흐름

```text
start 한 번: 분류 → 조사 → 허용된 기존 주문 접수 → 결과 확인 → 화면 필터 검토 대기
  → accept-review: 담당자가 화면 검토 범위만 인수
  → 담당자의 외부 수정 (제품 기능이 아님)
  → handle 한 번
       ├─ 질문: 당시 근거 설명, 새 AI/HTTP/인수/재개 없음
       ├─ 판단 메모: 수신만 저장, 조회·재개 없음
       ├─ 같은 응답 중복: 기존 접수 확인만 반환
       └─ 수정 완료보고: 수신 저장 → 현재 거래·화면 GET → 권한/범위/근거 재검사
            ├─ 표시 확인: 같은 문의 READY_FOR_CLOSEOUT
            └─ 그대로/충돌/중지/권한 회수/조회 실패: WAITING_HUMAN
```

AI는 기존 분류·원본 조회 선택·다음 행동 판단을 맡습니다. **화면 진단과 응답 검증은 기존 근거 비교 규칙이며 새 AI 호출은 없습니다.**

## 제품 진입점

```bash
bash tools/voc-intake/workflow.sh --help
bash tools/voc-intake/workflow.sh accept-review --workflow-dir <기존 실행폴더> --actor HUMAN-TEST-001
bash tools/voc-intake/workflow.sh handle --workflow-dir <기존 실행폴더> --actor HUMAN-TEST-001 --reply <응답.json>
bash tools/voc-intake/workflow.sh show --workflow-dir <기존 실행폴더>
```

`accept-review`는 검토 범위의 인수입니다. 문의 책임 `VOC_INTAKE`, 주문 업무 책임 `ORDER_OPERATIONS`, 최초 업무 인수자 `ORDER_READ_AGENT`를 바꾸지 않습니다. `--actor`는 신뢰된 합성 운전자의 신원 선택이며 실제 직원 로그인·인증이 아닙니다.

완료된 검증 폴더에 새 응답을 보내거나 사람 수정 helper를 실행하지 마세요. 아래 검증은 이미 마쳤으며 읽기 전용 `show` 또는 `verify-final.py`로 확인합니다.

## 응답 형식

```json
{
  "request_id": "<human-request.json의 실제 요청 번호>",
  "request_version": 1,
  "work_id": "<실제 업무 번호>",
  "reply_id": "<새 고유 응답 번호>",
  "items": [
    {
      "item_id": "FILTER_REVIEW",
      "kind": "CORRECTION_REPORTED",
      "message": "필터 수정 결과 보고"
    }
  ]
}
```

- 현재 항목은 `FILTER_REVIEW` 하나이며 종류는 `QUESTION`, `JUDGEMENT`, `CORRECTION_REPORTED`입니다.
- `QUESTION`에는 `question_code`를 추가합니다. `WHY_BLOCKED`, `WHY_ME`, `WHY_POLICY`, `OTHER`를 받습니다. 기록으로 모르는 질문은 모른다고 남기며 새 조사를 자동 실행하지 않습니다.
- 판단·완료보고는 검토를 인수한 담당자만 제출합니다. 질문 자체를 인수로 해석하지 않습니다.
- 요청번호·버전·업무·항목·응답번호 형식을 검사합니다. 응답 JSON의 임의 역할/권한 필드는 받지 않습니다.
- 같은 응답번호·본문·응답자는 현재 읽기/응답 권한을 확인하고 기존 접수 확인만 반환합니다. 다른 본문/응답자이면 거부합니다.
- 조회 실패 후 같은 응답을 다시 보내도 자동 재검증하지 않습니다. 보존 증거를 확인하고 별도 새 응답 또는 복구 판단이 필요합니다. 자동 예약·무한 재시도는 없습니다.

## 정책과 저장 자료

기본 설정 `trial-integrated-workflow-screen-review-v2`는 선택 필드 `screen_review_policy`로 `trial-screen-review-v1`을 연결합니다. 이 필드가 없는 과거 설정·완료 실행은 기존 방식으로 읽으며 검토 이력을 소급 생성하지 않습니다.

| 파일 | 역할 |
|---|---|
| `src/ScreenReview.java` | 검토 범위 연결, 인수·수신·중복 검사, 당시 근거 설명, 기존 화면 조사 재사용, 후속 상태 연결 |
| `src/VocWorkflow.java` | `accept-review`/`handle` CLI, 선택 정책, 요약에서 검토 이력 함께 읽기 |
| `human-request.json` | 생성 당시의 원래 요청. 인수/응답 때문에 덮어쓰지 않음 |
| `screen-review-policy.json` | 이 실행의 현재 로컬 합성 정책. 서비스 권한·검토자·주문·점포·문의 범위 |
| `screen-review.json` | 인수·응답·검증 이벤트. 원래 요청 지문과 함께 이력 검사 |
| `runs/screen-reply-*/` | 실제 수신 본문·정책·설명·HTTP 감사 흔적·검증 증거 |
| `summary.json` / `show` | 이력에서 계산한 현재 검토 상태와 같은 문의의 후속 상태 |

서비스에는 `READ_SCREEN_REVIEW`, `VERIFY_SCREEN_REVIEW`만, 검토자에는 `ACCEPT_REVIEW`, `RESPOND_REVIEW`만 줍니다. `external_action_permission`은 `NONE`입니다. 현재 로컬 정책 파일을 확인하는 합성 경계이며 기업 권한 서버 연동은 아닙니다.

## 무엇을 실제로 다시 확인하는가

기존 `DisplayInvestigation`과 `VisibilityFollowup`을 재사용합니다.

1. 현재 문의 입력/통합 설정, 중지 여부, 서비스·검토자 권한과 인수자 확인.
2. 기존 업무 지문·담당 인수·원래 조치 결과 보존 확인.
3. 유일한 거래 기준 `backend/`를 실제 GET으로 읽어 주문·결제·접수·표시 확인.
4. `display/`를 실제 GET으로 읽어 처리 이력·화면용 주문·필터·조회 결과 확인.
5. 주문·점포·원본 지문·인스턴스·접수증·현재 버전 대조.
6. 결과 적용 직전 권한·중지·업무·거래/화면 버전 재검사.
7. 표시를 확인한 범위만 최초 증상 해소로 기록. 원래 업무 인수·접수증·조치 번호 보존.

완료보고만 있고 원본이 그대로면 `UNVERIFIED`로 대기합니다. 조회 실패나 적용 직전 변화는 `PENDING`으로 보류합니다. 받지 못한 응답을 만들어 넣거나 기록 복구를 위해 주문을 다시 보내지 않습니다.

## 시험의 사람 역할과 제품을 구분하기

`ScreenReviewTest.humanFix`와 `test-screen-review.sh simulate-human`은 **합성 담당자가 외부 필터를 수정한 상황을 만드는 시험 운전자**입니다. 새 격리 시험 폴더에만 사용합니다. 제품 `ScreenReview.handle`은 이 helper를 호출하지 않고 읽기·검증만 합니다.

helper는 실제 필터 계산 결과에 맞춰 합성 표시 상태와 원본 버전 연결을 바꾸며 `human-performed-change.json`에 전후 상태와 `SYNTHETIC_HUMAN_ACTION_NOT_AGENT_ACTION`을 남깁니다. 실제 직원의 수정·운영 화면 렌더링 확인·제품의 화면 자동 수정으로 설명하지 않습니다.

## 검증 결과와 한계

새 증거: screen-reply-002 검증 기록 (로컬 보관·Git 공유 제외: `docs/verification/screen-reply-002/README.md`).

- 최종 현재 코드: 기존 404개 + 화면 응답 12개 = **416개 통과·실패 0개**. 자동 검사에서는 모델 응답과 사람 조치만 합성합니다.
- 실제 AI 포함 새 문의 1건: 추론 4회·정확한 영속 세션 2개, HTTP GET 15회·POST 1회, 기존 주문 접수증 1개.
- 사람 응답 처리 구간: 거래·화면 GET 2회, 새 AI 0회·POST 0회. 같은 문의·업무·조치·외부 인스턴스·최초 업무 인수 유지.
- 최종 `READY_FOR_CLOSEOUT`, 합성 조회의 최초 미표시 해소 확인. 전체 해결·알림 발송·고객 발송·CRM 반영은 미완료.
- 운영 인증·외부 응답 수신 어댑터·상주 실행·재확인 예약·모든 중단 지점의 원자적 복구·운영 분산 안전은 미구현입니다. 요청 철회/재배정의 운영 수명주기 전체도 이번 연결에 포함하지 않습니다.

**다음 작업 제안:** 같은 문의의 확인 사실·남은 책임을 마무리 검토용 초안으로 모으는 범위를 정합니다. 고객 발송·CRM 쓰기·문의 종결은 각각 별도 기준과 승인이 필요하며 이번 완료가 자동 실행 승인은 아닙니다.

> 공유 범위: `docs/verification/`의 원본과 비공개 개발 문서는 로컬 보관 자료입니다. 해당 경로·명령은 과거 실행 설명일 수 있으며 새 복제본에서 바로 실행할 수 있는 안내가 아닙니다. 완료 폴더에 대한 serve·report·재운전으로 시험을 반복하지 말고, 승인된 새 scratch 환경만 사용합니다.
