# 문의 수신 연결 — 담당 B (기능 3·4)

> 문서 범위: 이 문서는 해당 부품의 계약·단계별 개발 기록입니다. 본문의 “현재”, 미지원 설명과 검사 결과는 각 기록 시점에 한정합니다. 이후 지정 문의의 Salesforce 수신·화면 응답·동일 문의 반영 제한 시험은 [저장소 안내](../../README.md)의 현황과 구분해 읽습니다. 새 문의 자동 발견·접수 전체 연결과 운영 완료를 입증한 문서는 아닙니다.

## real-org-connection-003 — 확정 댓글 본문충돌과 신규 한도 분리

확정 APPLIED/REJECTED 경계 댓글의 본문이 변경되면 기존 `REJECTED_CONFLICT` 거부와 원래 intent/result 보존은 유지하되, `duplicate_conflicts`로 별도 집계한다. 신규 `processed`/`rejected`/`duplicates`에는 포함하지 않아 inclusive cursor + `max_events=1`에서도 뒤의 정상 Y를 처리한다. 이는 댓글 본문변경 허용이나 원래 결과 덮어쓰기가 아니다. UNKNOWN/손상 장부의 보류 우선순위, 현재 권한 검사, cursor 영속저장 성공 후 since 갱신은 변경하지 않았다.

새 합성 시험은 원래 X가 APPLIED인 경우와 REJECTED인 경우를 각각 실제 assertion RED→GREEN으로 재현하고, Y handler만 한 번 실행·X 원기록 지문 보존·무GET/무AI 재실행·cursor 전진을 확인한다. 기존 충돌 검사는 새 집계 계약으로 기대 필드를 옮기고 `processed=0`/`rejected=0` 조건을 추가했다. 실패 은폐용 완화가 아니라 충돌 거부/한도 미소모를 더 엄격히 검사한다. 증거는 `docs/verification/real-org-connection-003/`다. 실제 Salesforce 댓글 본문변경 경로/수정권한은 검증하지 않았다. JSON 응답 조립 부담과 설정 위치 UX는 이번 수정 범위 밖의 미완료로 유지한다.

## real-org-connection-001 후속 (현재 A 소유)

이번 승인/소유권은 `real-org-roundtrip-scope-2026-11-21.md`, 정확한 새 실행 계약은 `salesforce-adapter.md` 첫 절을 따른다. 기존 설정에 선택 `execution_policy:<절대 scratch 정책 파일>`과 `model_replay:null`을 추가하면 같은 단일 Case·장부의 유한 모델 정책을 재사용한다. replay와 동시 선택은 거부한다. 정책 Scope/장부/만료/중지를 Source 호출 전, 엔진 전, 이벤트 경계에서 검사한다. 정책·모델 선택은 기존 장부에 고정하고 현재 작성자 권한/요청/버전/불명/cursor 보호는 그대로 유지한다.

기존 과거 19시 고정 상한만 최신 승인에 따라 최대3시간의 명시 deadline으로 대체했다. runtime/건수/poll/interval 한도는 유지하며 정책 경로 deadline은 정책 만료 이내여야 한다. 기존 JSONL은 여전히 합성 파일 전용이며 실제 읽기/쓰기·모델로 확장하지 않았다. poll은 댓글을 쓰지 않는다. 실제 쓰기는 호스트 별도 `salesforce.sh reflect`와 사전 안전확인이 필요하고 현재는 금지 유지다. Deliverability `All Email`을 알림없음으로 보지 않는다.

아래 001~004의 수치·고정시한·replay 전용 설명은 당시 기록이며 새 코드의 전체 검증이나 실 org 운전 결과로 재사용하지 않는다. 새 소유부분 검증은 `docs/verification/real-org-connection-001/`에 별도 보존한다.

## 002 보완 — 고정 Salesforce Source를 연결한 유한 polling CLI

현재 제품 진입점은 **`bash tools/voc-intake/inbox.sh poll --settings <설정.json>`** 이다. JSONL 파일만 받던 001의 빈 구간에 A `SalesforceCommentSource.fetch(Instant since)`를 연결했다. 실제 `sf` 읽기 Source와 합성 모델 replay를 조합하는 코드이며, 모든 운전을 영구 stub으로 막지 않는다. **실제 org에서는 정확한 시험 Case 미지정으로 실행하지 않았다.** 이 작업의 Source/제품 CLI 시험은 가짜 `sf` 실행파일과 합성 자료만 사용했다. 실제 직원 인증·실 org 외부 polling 성공·댓글 왕복 성공을 주장하지 않는다.

경로: 고정 Scope → A Source의 Organization/Case/비공개 댓글 조회 → 완전한 페이지/원래 Case 대조 → A `receive(template, config, tool, replay)` → 원래 요청을 같은 B 장부에 고정 → 공급자 ParentId/CreatedById로 댓글을 이벤트화 → 기존 B `receive`/ScreenReview → 현재 원본 검증. B에서 주문 엔진 start/resume이나 권한 정책을 새로 만들지 않는다. 실 org 쓰기·고객 발송은 연결하지 않는다. 기존 엔진의 주문/화면 조치는 계속 **로컬 합성 서비스** 대상이다.

### 설정과 안전한 차단

설정 파일은 현재 프로필 scratch 하위이며 정확한 키는 다음과 같다.

- `schema_version:1`, `scope_file`, `registry`, `adapter_registry`, `template`, `workflow_config`, `model_replay`, `creator_reviewers`, `since`
- `max_polls`, `max_events`, `max_runtime_ms`, `interval_ms`, `deadline`, `stop_file`

`scope_file`은 A CLI의 기존 6필드 설정(`org_id`, `case_id`, `approved_synthetic`, `subject`, `description`, `order_id`)이다. 정확한 승인 시험 Case가 없을 때는 **`scope_file:null`** 로 둔다. 이 경우 Source 생성/fetch 전에 `BLOCKED_EXACT_CASE_REQUIRED`, 종료 2로 끝난다. `approved_synthetic:false`도 같은 차단이다. 임의 실 Case에 true를 넣는 것은 승인이 아니다.

CLI에는 임의 endpoint/명령/모델/실제 쓰기 활성화 옵션이 없다. `model_replay`의 1~6번 JSON fixture 내용·위치를 장부에 고정하고 재시작 때 변경을 거부한다. 실제 모델 실행으로 fallback하지 않는다. Java Source/transport 주입은 신뢰된 시험 호출자의 책임이며 Java 샌드박스 보장이 아니다.

```bash
export TMPDIR="$(mktemp -d "$HERMES_HOME/cache/scratch/inbox-poll.XXXXXX")"
bash tools/voc-intake/inbox.sh poll --help
# 새로 준비한 승인 설정만 사용. 완료된 검증 설정/운전은 재실행하지 않음.
bash tools/voc-intake/inbox.sh poll --settings <새-scratch/poll-settings.json>
```

### 댓글 프로토콜과 공급자 식별자

`CommentBody`는 JSON 객체이며 정확한 최상위 필드는 `protocol:"VOC_SCREEN_REPLY_V1"`, `type`, `workflow_id`, `inquiry_id`, `work_id`, `request_id`, `request_version`, `item_id`다. `type:"REPLY"`에는 기존 ScreenReview 형식의 `reply`를 추가한다. `ACCEPT_REVIEW`에는 추가하지 않는다.

- 질문/판단/완료보고는 `reply.items[].kind`의 `QUESTION`, `JUDGEMENT`, `CORRECTION_REPORTED`를 기존 handler에 전달한다. 판단·보고는 명시 인수가 필요하다. 금액 항목은 필터 검토로 처리하지 않는다.
- org/Case/작성자/댓글 ID는 본문에서 받지 않는다. 공급자 `ParentId`, `CreatedById`, `Id`를 A `identity()`로 형식·18자리 체크섬 검증한 뒤 canonical 15자리로 연결한다. 허용 계정은 trusted `creator_reviewers` 매핑으로만 선택하며 현재 실제 정책 검사는 기존 B/core를 재사용한다.
- 원문 18자리 ID·본문·날짜는 poll audit와 댓글 의도 기록에 따로 보존한다. 잘못된 ID를 trim/대소문자 정정/잘라 통과시키지 않는다. B 내부 reply 번호는 본문 선언이 아니라 `sf-<공급자 댓글 canonical ID>`로 만든다. 본문의 원래 번호도 audit에서 지우지 않는다.
- 구조가 잘못된 댓글·미매핑 계정·옛 요청 버전·다른 항목은 해당 댓글의 REJECTED 결과를 기록하고 다음 댓글을 처리한다. 필수 공급자 metadata/ID/부모/공개 상태·페이지 정합성 오류는 A Source 계약상 공급자 장애이며 페이지를 소비하지 않는다.

### cursor·중복·장애

`SalesforcePollingRunner`가 `poll-scope.json`, `poll-cursor.json`, `poll-audit-*.json`, `comment-<identity>.intent/result.json`을 저장한다. A의 시작 장부와 기존 B의 요청·응답 장부는 그대로 소유권을 유지한다. B 요청 고정 helper만 일반 Scope를 받을 수 있도록 좁게 재사용했다.

- A는 since를 밀리초로 내림하고 `CreatedDate >= query_since`로 조회한다. B는 처리/명확한 거부가 확정된 시각까지만 cursor를 전진시키고 canonical 댓글 ID로 중복 제거한다. 동일 시각의 미처리 댓글은 재시작 후에도 받는다.
- 처리 결과가 있고 cursor 저장만 유실되면 저장된 중복 근거로 cursor만 복구한다. 엔진/handler/주문을 다시 실행하지 않는다. 의도만 있고 결과가 없으면 불명으로 보류하고 자동 재호출하지 않는다.
- 정책 검사 자체/장부/Source 오류는 bad event로 영구 skip하지 않는다. 마지막 확실한 cursor에서 `HELD_SOURCE_OR_SYSTEM`으로 종료한다. 이미 확정 처리한 앞선 댓글의 결과까지 되돌리지 않는다.
- `max_polls`/`max_events`는 각각 1~1000, runtime은 최대 3시간, interval은 1~60000ms다. stop/deadline/runtime을 Source 호출 전과 이벤트 경계에서 검사한다. 승인 deadline인 2026-11-21 19:00 KST 이후 새 운전은 허용하지 않는다. 진행 중인 sf/HTTP 호출을 강제 취소하는 하드 실시간 보장은 아니다.
- **페이지 한계:** 현재 A Source는 정렬된 완전한 최대 100건 한 페이지만 반환한다. 초과/nextRecordsUrl/done=false는 보류하며 B가 임의 잘라 소비하거나 무한 페이지 조회하지 않는다. 100건 초과의 대량·동일 시각 backlog 자동 배수, 이미 cursor보다 과거에 뒤늦게 나타난 자료의 무조건 수신은 보장하지 않는다.

### 검증과 미확인

새 inbox-runner-002 검증 (로컬 보관·Git 공유 제외: `docs/verification/inbox-runner-002/README.md`): 기존 447 + 당시 A 78 + B 68 = **593 PASS / 17개 스크립트 종료 0**. B는 종전 43개와 새 polling 25개를 함께 실행했다. 최종 복제본과 원본 소스 지문 불일치 0이다.

실제 shell CLI·A sf Source 코드를 가짜 sf subprocess로 실행해 신규 Case→인수→완료보고→현재 로컬 HTTP 검증→별도 프로세스 재시작을 확인했다. 실 org 호출·새 라이브 모델은 0회다. `scope_file:null`의 제품 CLI에서 fake-sf 호출도 추가 0회임을 확인했다. **실제 Salesforce 연결 코드의 존재/합성 검증과 실제 외부 polling 성공은 다르다.** 시험 Case 지정·실제 직원 Auth·실서비스 데이터/권한/부하 검증·PC 종료 중 실행·CRM 쓰기·고객 발송은 남아 있다. 네 기능 전체 완료는 아니다.

---

## 001 로컬 파일 계약 — 아래는 당시 구현 기록

이하의 ‘JSONL만 지원/Source는 Java 시험 경계’ 설명은 001 당시 범위다. 현재 polling CLI 보완은 위 002 절을 기준으로 읽으며, 완료된 `docs/verification/inbox-runner-001/` 원본은 변경하지 않았다.

## 판정과 승인 경계

**같은 문의의 합성 사람 응답을 기존 ScreenReview로 연결하고, 파일 이벤트를 유한 반복 수신하는 부분을 구현·시험했다. Salesforce 새 문의/댓글 자동수신 전체 완료가 아니다.**

- 기능 3: 고정 org/Case/댓글/원래 문의·workflow·업무·요청·버전·항목 대조 → 신뢰 설정의 공급자 `created_by_id` 매핑 → 기존 검토 인수/질문/판단/완료보고 처리. 현재 원본·권한·중지·업무 재검사는 기존 `ScreenReview`가 수행한다.
- 기능 4: 고정 합성 JSONL feed, 유한 간격/이벤트 수/실행시간/deadline, 영속 cursor·prefix 지문·수신 ID 중복 제거. Java API의 고정 합성 `CASE_RECEIVE`는 A의 실제 `SalesforceAdapter.receive(...)`를 호출한다.
- 실제 org Case/댓글 수집·쓰기·반영·직원 인증은 **미확인/차단**이다. B 구현은 `SfReader`를 만들지 않으며 실제 댓글 목록을 조회하지 않았다. 새 라이브 모델 호출·설치·배포·고객 발송·전원 설정·keepawake·자동예약도 하지 않았다.
- 최신 개별 구현 승인이 이번 소유 신규 파일에 한해 AGENTS.md의 코치 전용/매 변경 개별 확인/예전 시간 제한을 대체한다. 나머지 보존·실자료·발송 금지 원칙은 유지한다. PRD/core/A 소유 파일은 수정하지 않았다.

## A와 B의 소유권

공유 기준: salesforce-adapter.md (로컬 보관·Git 공유 제외: `docs/development/salesforce-adapter.md`).

| 대상 | 소유·호출 |
|---|---|
| 외부 Case 원문/고정 scope/시작 의도/동일 문의의 workflow | A `SalesforceAdapter`가 소유. B는 `receive(template, config, tool, syntheticReplay)`를 호출할 뿐 start/resume 장부를 재구현하지 않음 |
| 합성 배달 이벤트 ID·수신 의도·접수 결과·파일 cursor | B `VocInboxRunner`의 작은 수신 장부 |
| 검토 요청·현재 정책·인수·항목별 응답·현재 원본 검증·workflow 진행 | 기존 `ScreenReview`/`VocWorkflow`/업무·실행 장부를 그대로 재사용 |
| CRM 결과 반영/미리보기 | A/기존 연결부 소유. B는 CRM 반영을 호출하지 않음 |

B 구현 파일은 `tools/voc-intake/src/VocInboxRunner.java`, `inbox.sh`, `test/VocInboxRunnerTest.java`, `test-inbox.sh` 네 개다. 문서와 증거는 이 문서 및 `docs/verification/inbox-runner-001/`에만 추가했다.

### 현재 남은 공유 경계

1. A에는 사람 댓글 수신 API가 없다. B가 별도 실 org 댓글 조회를 만들지 않았으며 파일 공급자의 합성 메타데이터를 검증한다.
2. 신규 Case Source에 신뢰된 `creator_reviewers`를 지정하면 **A가 반환한 원래 workflow·화면 요청을 읽어 같은 B 장부에 binding을 자동 고정**한다. `received-case-binding.json`은 Source 지문·org/Case·workflow·업무·요청·버전·항목·reviewer 매핑을 연결한다. 같은 feed의 사람 이벤트와 실제 별도 JVM 재시작으로 이어지는 것을 검증했다. 임의 범위 발견·운영 재배정/요청 교체의 자동 이관은 하지 않는다.
3. `CASE_RECEIVE`의 Source는 현재 Java API/시험 경계다. 사용자 `inbox.sh run`은 응답/기존 문의 참조 파일을 받으며, 이전 Source가 고정한 binding도 읽어 응답 수신을 이어간다. Source 없는 신규 Case 이벤트는 `HELD_SYSTEM_OR_UNKNOWN`, cursor 유지다. 이를 bad event로 영구 건너뛰지 않는다. 실제 댓글 구독/외부 반복수신 CLI는 없다.
4. A의 15/18자리 ID 검사·canonical identity를 재사용한다. B **응답 binding/feed는 15자리 합성 식별자만** 받는다. 18자리 응답 feed를 자동으로 잘라 통과시키지 않는다. 시험의 신뢰 binding 생성자가 A의 검증된 `identity()` 결과를 명시적으로 사용했다. 운영 ID 원문 정책을 완성했다는 뜻이 아니다.

## 기능 3 — 응답 연결

### 신뢰 설정

설정의 정확한 최상위 키는 `schema_version:1`, `synthetic:true`, `bindings`다. binding은 최대 20개이며 정확한 필드는 다음과 같다.

- `org_id`, `case_id`, `workflow_directory`
- `workflow_id`, `inquiry_id`, `work_id`, `request_id`, `request_version`, `item_id`
- `creator_reviewers`: 공급자 CreatedById → 합성 reviewer 이름의 고정 매핑

신뢰 설정·workflow·수신 registry·feed·stop 파일은 현재 `HERMES_HOME/cache/scratch/` 하위만 허용한다. 원래 workflow와 registry는 서로 포함할 수 없다. 기존 `docs/verification/...` 완료 문의에 실행하는 경로는 거부한다. 설정 지문을 registry의 `scope.json`에 고정하며 조용한 범위 변경·재인증·자동 이관은 하지 않는다. `bindings:[]`는 신규 합성 Case Source 전용으로 가능하다.

이 매핑은 **합성 공급자 메타데이터의 신뢰 경계**다. 본문의 “나는 관리자” 문장이나 `actor`/`role`/`permissions` 필드가 신원·권한을 부여하지 않는다. 실제 Salesforce의 CreatedBy 출처를 인증했거나 실제 직원 로그인·권한 서버를 연결했다는 뜻이 아니다. 파일을 쓸 수 있는 동일 OS 사용자를 적대적 멀티테넌트로 격리하는 샌드박스도 아니다.

### 응답 이벤트

JSONL 한 줄은 완결된 JSON 객체 하나이며 줄바꿈이 추가되기 전에는 소비하지 않는다. `REPLY` 이벤트의 정확한 키:

`type`, `synthetic`, `org_id`, `case_id`, `comment_id`, `created_by_id`, `workflow_id`, `inquiry_id`, `work_id`, `request_id`, `request_version`, `item_id`, `reply`.

`reply`는 기존 ScreenReview 형식 그대로다: `request_id`, `request_version`, `work_id`, `reply_id`, `items`. 현재 `item_id`는 `FILTER_REVIEW` 하나다.

| 종류 | 처리 |
|---|---|
| `REPLY` / `QUESTION` | 기존 당시 근거 설명만. 인수·새 AI·원본 GET·재개 아님 |
| `REPLY` / `JUDGEMENT` | 명시적으로 검토를 인수한 reviewer의 메모만 저장. 완료·검증 신호 아님 |
| `REPLY` / `CORRECTION_REPORTED` | 명시적 인수 필요. 기존 현재 거래/화면 HTTP GET 검증 → 조건 충족 범위만 같은 문의 후속 진행 |
| `ACCEPT_REVIEW` | `reply` 키 없이 같은 연결 envelope. 기존 `ScreenReview.accept`의 화면검토 범위만 명시 인수 |
| `INQUIRY_REFERENCE` | `reply` 없이 기존 문의의 읽기 전용 참조/요약. 새 문의 시작이나 재조사 아님 |

금액검토 항목/다른 요청·버전/다른 업무는 화면검토로 대체하지 않고 거부한다. 금액검토 응답 처리기를 새로 만들지 않았다. 검토 인수는 문의 전체/주문 송신 업무의 인계도 아니다.

중복 키는 `(org_id, case_id, comment_id)`다. 동일 댓글 ID의 다른 본문·응답자는 거부한다. 중복에서도 현재 서비스/검토자 권한과 원래 요청 연결을 확인한 뒤 접수 확인만 반환한다. 동일 응답에 새 GET/AI/주문 송신을 하지 않는다. 저장된 결과에는 실제 인증/수신이 미연결임을 표시한다.

## 기능 4 — 제한된 반복수신과 재시작

### 로컬 운전

새 TMPDIR을 현재 프로필 scratch 안에 지정한다. 다음은 **새로 준비한 합성 응답 feed**용 명령 형식이다. 보존 완료 폴더/증거를 실행 입력으로 사용하지 않는다.

```bash
export TMPDIR="$(mktemp -d "$HERMES_HOME/cache/scratch/inbox-run.XXXXXX")"
bash tools/voc-intake/inbox.sh --help
bash tools/voc-intake/inbox.sh run \
  --config <scratch/신뢰설정.json> --registry <scratch/수신장부> \
  --inbox <scratch/합성이벤트.jsonl> \
  --max-events 20 --max-runtime-ms 60000 --interval-ms 1000 \
  --deadline 2026-11-21T10:00:00Z --stop-file <scratch/STOP>
```

수신·중복 처리·거부 기록까지 포함한 소비 이벤트 수를 `consumed`로, 개별 거부를 `rejected`로 구분한다. `APPLIED`는 수신/기존 handler 호출 성공이지 업무 해결 성공이 아니다. 프로그램의 고정 최대 deadline은 승인 시각 `2026-11-21 19:00 KST`다. 이후의 새 운전 승인을 의미하지 않는다.

- `max-events`: 1~1000, `max-runtime-ms`: 1ms~3시간, `interval-ms`: 1~60000ms. 필수 옵션을 생략하거나 무한값을 주면 거부한다.
- cursor는 같은 절대 feed 경로/설정 지문/소비한 줄 수/소비 prefix 지문에 고정한다. prefix 변경·잘림·다른 feed 교체는 보류한다.
- feed는 최대 2MiB·완성된 10000줄, 이벤트는 32KiB다. 초과 시 임의 절삭/무한 탐색하지 않는다.
- 사람 응답을 기다리는 workflow가 다음 합성 수신을 막지 않는다. 서로 다른 고정 Case 두 건으로 확인했다. 다만 실행 중인 한 handler/신규 문의 조사는 동기 호출이다. 운영 병렬 작업 큐·긴 AI 작업의 비동기 스케줄러를 구현한 것은 아니다.
- 반복 시간/stop/deadline은 이벤트 경계에서 협력적으로 검사한다. 이미 시작한 기존 handler/HTTP를 강제 취소하는 하드 실시간 타이머가 아니다. PC 수면·종료 중 실행을 보장하지 않는다.

### A의 신규 문의 API 연결

`SyntheticCaseSource(adapterRegistry, scope, syntheticRecord, template, workflowConfig, tool, syntheticReplay, creatorReviewers)`를 신뢰된 Java 호출자가 생성하고 `run(..., caseSource)`에 명시적으로 넘긴다. 마지막 매핑을 생략하면 신규 문의 수신만 하며 사람 binding을 임의로 만들지 않는다.

- Source는 `SalesforceAdapter.Scope`와 **로컬 합성 record 전용 Reader**만 사용한다. `SfReader`/임의 endpoint를 받지 않는다. scope/원문/주문 검사는 A `checkedSource`를 재사용한다.
- `CASE_RECEIVE` 이벤트 키는 정확히 `type`, `synthetic`, `org_id`, `case_id`, `event_id`다. 이벤트가 경로·원문·모델·승인을 선택하지 않는다. 고정 Source는 장부에 지문과 함께 고정한다.
- 새 이벤트는 A `receive(...)`를 호출한다. 같은 배달 ID는 B 장부 참조만 반환하고, 다른 배달 ID의 같은 Case는 A 시작 장부가 같은 workflow를 반환한다. B에서 직접 `VocWorkflow.start/resume`을 호출하지 않는다.
- 화면 검토 요청이 생성되고 신뢰된 reviewer 매핑이 있으면 그 요청의 원래 연결만 같은 B 장부에 고정한다. 아직 화면 요청이 없거나 금액검토라면 화면 binding을 만들어내지 않는다. 사람 이벤트 본문이 binding이나 신원을 선택하지 못한다.
- 합성 신규 문의 시작은 기존 엔진의 합성 모델 replay·로컬 주문/화면 HTTP를 실제 실행한다. 새 라이브 AI 호출은 없다. Source 생성/Reader는 실 org 승인 우회 수단이 아니다.
- 이번 파일 공급자가 **Salesforce 변경을 스스로 발견하거나 댓글을 내려받지는 않는다**. fixed Case source 1개와 고정 응답 binding을 대상으로 하는 로컬 계약이다.

### 장애와 결과불명

외부/기존 handler 호출 전에 `CREATE_NEW + force(true)`로 수신 의도를 남기고, 완료 결과는 별도 새 파일로 만든다. 의도만 남으면 `UNKNOWN_NO_RETRY`이며 재호출하지 않는다. 시작은 A 장부에도 별도로 보호된다. 이는 파일 장부 전체 삭제/악의적 변조/분산 DB/모든 전원장애의 exactly-once 보장이 아니다.

- 명확한 이벤트 형식 오류·범위 밖·미매핑 응답자·현재 reviewer 권한 거부만 `EventRejected`로 기록하고 다음 줄로 간다.
- 정책 파일 읽기 실패·현재 정책/업무 지문 손상·수신 장부 손상·설정 미연결·불명 결과는 **거부 이벤트로 영구 소비하지 않는다**. cursor를 유지하고 `HELD_SYSTEM_OR_UNKNOWN`으로 운전을 종료한다.
- 공용 저장/권한 검사 장애에서는 그 feed를 안전하게 보류한다. 다른 업무까지 성공/실패로 바꾸지 않는다. 독립 feed의 분산 복구 관리자는 범위 밖이다.
- 정책 복구 후 아직 의도가 없는 이벤트는 다시 받을 수 있다. 의도가 있는 불명 이벤트는 보존 근거의 수동 확인/복구 판단이 필요하며, 같은 이벤트 자동 재실행·무한 재시도는 없다.
- ScreenReview가 완료보고의 현재 조회 실패를 `PENDING`으로 저장한 경우, 수신 사실과 검증대기를 분리한다. 같은 응답의 재수신은 새 검증을 실행하지 않는다.

## 검증과 부족한 부분

최종 동결 통합 회귀는 **기존 447 + A 43 + B 43 = 533건 PASS / 17개 스크립트 exit 0**이다. 회귀 중 소스 변경 0, 종료 후 현재 소스와 시험 스냅샷 불일치 0을 확인했다. 자동 binding 기록 유실도 범위 밖 이벤트로 영구 소비하지 않도록 RED → GREEN으로 보완했다. 앞선 개발 중 A assertion/설정 지문 예외 실패 및 소스 변경 관측도 원출력으로 보존했다. 상세 소스 해시·명령·보존 대조·판정은 검증 보고서 (로컬 보관·Git 공유 제외: `docs/verification/inbox-runner-001/README.md`)를 본다. 이 결과를 이후 변경본이나 실 org 성공으로 확대하지 않는다.

남은 것: 실제 승인 시험 Case 지정, 실제 직원/CreatedBy 출처 인증, 실제 댓글 수신 transport, 운영 재배정/요청 교체의 이관 정책, A의 운영 읽기 연결과 B 파일 반복수신의 제품 CLI 통합, PC 종료 중 지속 실행, 상시 운영/스케줄/알림, 고객 발송·CRM 쓰기·문의 종결. 이 항목들은 완료로 표시하지 않는다.

## 003 독립 리뷰 보완 — 기능 3/4 한정

위 001 기록과 별도로, 현재 제품은 `SalesforcePollingRunner`와 `inbox.sh poll --settings <scratch/설정.json>`을 제공한다. 고정 Scope의 A `SalesforceCommentSource.fetch(since)` → A `receive` → 원래 화면요청 binding → 공급자 댓글 → B/ScreenReview 경로다. Source의 공급자 ID/CreatedBy/ParentId만 신원으로 사용한다. 실제 실행은 정확한 승인 시험 Case 미지정으로 하지 않았으며, 모델은 합성 replay, 외부 쓰기/고객발송은 미연결이다. 이 연결 구현과 실제 org 운전 확인은 다르다.

이번 보완은 새 기능이 아니라 기존 경계의 네 결함 수정이다.

1. **불명 결과 우선**: polling intent가 있으면 결과의 존재·digest·상태·접수결과를 먼저 확인한다. 결과가 없거나 손상/불명이면 변경 본문이라도 hold하고 뒤의 더 늦은 댓글도 처리하지 않는다. 확정 결과가 있을 때만 본문 충돌을 거부·소비한다.
2. **중복의 현재 작성자 권한**: APPLIED 중복도 기존 B `validate`로 현재 binding/요청/정책/작성자 reviewer 권한을 확인한다. `ScreenReview.handle/accept`나 증거 GET은 재실행하지 않는다. 명확한 작성자 권한 철회는 거부, 정책 읽기·검사 자체 장애는 시스템 hold다. 이전 확정 결과는 덮어쓰지 않는다. 서비스의 읽기 권한만 확인하는 것으로 작성자 권한을 대신하지 않는다.
3. **기존 JSONL 증거 링크**: B `validate`에서 core를 읽기 전에 workflow 트리를 최대 10,000 경로까지, 링크를 따라가지 않고 검사하고 `human-request.json.evidence_record`의 부모 경로도 `noLinks`로 확인한다. followups 및 그 아래 중첩 증거 부모 링크를 시스템 hold로 처리한다. core는 수정하지 않았다. 검사 후 악의적인 동시 파일 교체까지 막는 파일시스템 샌드박스는 아니다.
4. **cursor 표시**: polling cursor의 영속저장이 성공한 뒤에만 memory `since`를 갱신한다. 저장 실패 때 보고 `since`는 이전 영속 경계이며 확정 접수결과는 보존한다. 재시작은 현재 권한을 다시 확인하고 handler 없이 cursor만 복구한다.

### A 004 시험 경계 적용

합성 sf Source 시험은 `SfReader.forTest(scope, absoluteFakeSf)`와 `# SYNTHETIC_SF_TEST_ONLY_NO_NETWORK` 표식의 명시적 scratch 실행파일을 사용한다. PATH의 sf는 차단 sentinel이다. 제품 CLI에 fake 활성화 flag/환경옵션은 추가하지 않았다. 별도 시험 JVM이 제품 `SalesforcePollingRunner.cli`에 이 Reader로 만든 SourceFactory를 주입하여 새 문의/응답/재시작을 실행한다. **이것은 실제 Source 코드를 사용한 CLI API 시험이며 production shell의 Salesforce 수신 실행이나 실 org 인증 성공이 아니다.** shell 자체는 help와 Case 미지정 차단을 별도로 새 실행했다.

### 새 검증

중요 3건/표시 1건 각각 실제 assertion RED(exit 1) → GREEN(exit 0)을 보존했다. 003 소스 스냅샷의 제품 17개 스크립트를 새 scratch 복제본에서 다시 실행하여 **기존 core 447 + A 91 + B 78 = 616 PASS, 비정상 종료/실패 assertion 0**을 확인했다. 이전 593 PASS나 002의 fake-sf 증거를 새 버전의 통과 근거로 재사용하지 않았다. 상세 명령·실패·지문·보존 대조: inbox-runner-003 검증 보고서 (로컬 보관·Git 공유 제외: `docs/verification/inbox-runner-003/README.md`). 001/002 증거는 불변이다.

## 004 결합조건 보완 — 중복 한도와 JSONL 결과불명

이번 수정은 B 소유 3개 Java 파일과 이 문서/새 004 증거에 한정한다. A/core/셸/데이터/완료 001~003 증거는 변경하지 않는다.

1. polling의 기존 확정 APPLIED 댓글에 현재 작성자 권한이 없으면 계속 권한을 거부하되 **`duplicate_rejected`에 별도 집계**한다. 이 관측은 `processed`·`rejected`·`duplicates`에 더하지 않으므로 신규 `max_events`를 소모하지 않는다. 기존 APPLIED 결과와 현재 권한 검사·무handler/무GET 중복 처리를 유지한다. 처음부터 고정한 두 reviewer 중 A의 X 처리 → A 비활성 → B의 늦은 Y 추가 → `max_events=1` 새 runner 수신으로 Y 처리와 cursor 전진을 확인했다. 다른 한도/페이지/운영 스케줄 기능은 추가하지 않았다.
2. 기존 JSONL `receive`도 잠금 안에서 최소 `org_id`/`case_id`/`comment_id`로 intent/result를 먼저 찾는다. 의도/결과의 지문·키·구조를 검사하고 result 없음·손상·UNKNOWN이면 현재 본문/작성자 권한 검사보다 먼저 hold한다. 확정 APPLIED 결과일 때만 현재 검증·본문 충돌 검사 뒤 저장 receipt를 반환한다. 새 이벤트는 기존 검증 후 처리한다. UNKNOWN X의 본문 변경 또는 reviewer 비활성 뒤 정상 Y가 있어도 cursor/거부 수 0, X 장부와 양쪽 업무 상태 불변, Y 미진입이다.

두 결합조건의 7개 세부 사례(기아 1개, JSONL result 없음/손상/UNKNOWN × 본문 변경/권한 철회 6개)를 각각 **실행 assertion RED(exit 1) → GREEN(exit 0)**으로 검증했다. 새 scratch 복제본의 17개 제품 시험은 **기존 core 447 + A 91 + B 85 = 623 PASS, 비정상 종료/실패 assertion 0**이다. 과거 616 PASS를 새 결합조건 입증으로 사용하지 않았다. 실제 org 호출/새 라이브 모델 호출은 0회이며 실 org 응답 왕복·직원 인증은 미확인이다.

보고서·RED/GREEN·회귀·소스 지문·보존 대조: inbox-runner-004 (로컬 보관·Git 공유 제외: `docs/verification/inbox-runner-004/README.md`).

> 공유 범위: `docs/verification/`의 원본과 비공개 개발 문서는 로컬 보관 자료입니다. 해당 경로·명령은 과거 실행 설명일 수 있으며 새 복제본에서 바로 실행할 수 있는 안내가 아닙니다. 완료 폴더에 대한 serve·report·재운전으로 시험을 반복하지 말고, 승인된 새 scratch 환경만 사용합니다.
