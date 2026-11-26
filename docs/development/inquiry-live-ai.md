# 상세·작업함의 호스트 승인 AI 조사 재개

## 연결 범위

`inquiry.sh serve`와 `portal.sh`의 호스트 옵션 `--review-ai-policy <절대경로>`가 기존 사람 응답 → 현재 원본 검증 → `HumanReview.resume` → `Investigator`/`QueryProbe`를 실제 `VocIntake.callHermes`에 연결한다. 기본값은 계속 `NO_MODEL`이다. URL·API JSON·화면으로 모델/명령/검토자/권한/경로를 고르지 않는다. 화면 배치와 기존 1·2·4·5 처리부를 다시 구현하지 않는다.

- 시작, GET, 열기, 초안, 인수, 질문, 판단 메모, 중복 응답은 AI 호출을 시작하지 않는다.
- 금액·통화의 필수 항목을 현재 원본으로 확인한 새 완료보고만 읽기 전용 조사를 재개한다. 일부만 확인되면 나머지를 기다린다.
- 기존 workflow 초기 한도(최대 6회)는 초기 처리용이다. 새 정책의 **별도 후속 한도는 최대 3회**이며 초기 계수를 올리거나 초기 설정을 바꾸지 않는다. 현재 재개는 보통 조회 요청 → 관측 대조 → 다음 행동 판단의 3회다. 모델이 더 많은 왕복을 요구하면 한도에서 보류하며 자동 반복하지 않는다.
- 1회 대기는 기존 config의 180초(최대 600초)와 전달 timeout, 승인 만료까지 남은 시간 중 최솟값이다. 보통 최대 3 × 180초의 대기이며, CLI 종료로 gateway 작업 취소까지 보장하지 않는다.
- 최초 수신/검증/재개 이벤트 장벽과 `runs/review-ai-call-{1..3}.json`의 CREATE_NEW 슬롯이 재개와 호출을 중복 실행하지 않게 한다. 슬롯은 호출 **전**에 저장되며 유실/오류도 소비한 것으로 남는다. 수신 성공과 후속 보류는 분리한다. 승인 파일 변경·만료·중지 및 늦은 AI 결과를 다시 검사한다.
- 주문 송신, 고객 발송, Case 종결은 이 재개 경로에 없다. 금액/통화 값 일치는 금전 정정이나 조치 허가가 아니다.

## 호스트 정책

새 가상 문의의 입력 SHA-256와 workflow 절대경로, 현재 `HERMES_HOME`, 유한 만료, scratch의 중지 파일, 1~3회 한도를 고정한다. 정책의 모델/명령/인증 선택 필드는 허용하지 않는다.

```json
{
  "schema_version": 1,
  "approved_synthetic": true,
  "profile_home": "<현재 프로필 절대경로>",
  "expires_at": "<새 승인 만료 ISO-8601>",
  "stop_file": "<새 scratch>/AI-STOP",
  "max_model_calls": 3,
  "bindings": [{"workflow_dir": "<새 문의 절대경로>", "input_sha256": "<실제 입력 바이트 SHA-256>"}]
}
```

정책은 새 fixture를 준비할 때 새로 생성한다. 과거 완료 문의/만료 승인 파일을 갱신·재사용하지 않는다. 첫 호출부터 파일의 바이트 지문을 고정하고 매 호출 전후 비교한다. 승인 없는 별도 문의는 같은 작업함에서도 재개할 수 없다.

`VocIntake.callHermes`의 실제 자식 프로세스가 환경을 비운 후 기존 허용목록(PATH/HOME/HERMES_HOME/TMPDIR/LANG/LC_ALL/JAVA_HOME)만 전달한다. 독립 intake 컴파일을 유지하려고 기존 SalesforceAdapter helper의 본체를 VocIntake로 옮겼고 기존 helper는 위임한다. Java 시험 transport 주입을 환경 격리된 실제 모델 호출이라고 부르지 않는다. 제공자/모델은 기존 openai-codex / gpt-6.1-sol-900k 그대로다. safe-mode와 빈 native toolsets를 요청하지만 실제 도구 snapshot/사용 세션 대조는 호스트의 라이브 확인 사항이다.

## 새 가상 문의 준비·브라우저 운전

스크립트는 새 활성 프로필 scratch export에 고정 JAR 두 개가 이미 있을 때만 실행한다. 설치/다운로드하지 않는다. `live-ai-journey.sh`는 제품 transport 선택과 기존 portal을 사용하되 CRM 읽기·쓰기는 생성한 **명시적 절대 fake-sf**에 고정하는 호스트 시험 운전자다. 실제 sf fallback은 없다. 실제 회사/org 자료가 아니다.

```bash
# 새 export에서, 현재 프로필 HERMES_HOME / 새 scratch TMPDIR / 기존 JDK 21 지정
bash tools/voc-intake/live-ai-journey.sh prepare payment
bash tools/voc-intake/live-ai-journey.sh prepare screen
```

각 명령의 마지막 줄은 새 `journey.json` 절대경로다. 두 종류 모두 dashboard에서 시작하며 인수/질문/메모/보고는 **미실행 상태**다. 각각 독립 문의도 하나 둔다. payment는 금액 19000/통화 USD의 충돌 원본이고 screen은 기존 화면 검토 요청이다. 화면 필터를 수정하는 helper/동일효과 변경은 없다.

메타데이터를 읽어 `ai_policy`를 확인한 호스트만 아래 첫 명령을 실행한다. **startup는 AI 0회**이며 브라우저에서 새 보고가 필수 검증을 통과할 때만 호출한다.

```bash
# 양성 라이브는 새 payment 한 건만: 실제 AI / fake CRM
bash tools/voc-intake/live-ai-journey.sh serve <payment-journey.json> --review-ai-policy <그 메타데이터의 ai_policy>
# 화면 검토는 AI 미연결: 읽기 전용 검증 / fake CRM
bash tools/voc-intake/live-ai-journey.sh serve <screen-journey.json>
```

stdout의 `url`이 대시보드 진입 URL이다. PID도 출력한다. Ctrl+C로 작업함이 연 모든 상세 서버를 함께 종료한다. 독립 inquiry 및 same-Case binding은 호스트 고정이고 UI가 선택하지 않는다. 일반 제품 CLI도 `portal.sh --registry ... --reviewer ... --review-ai-policy ...` 또는 `inquiry.sh serve --workflow-dir ... --reviewer ... --review-ai-policy ...`로 켤 수 있으나, 실제 org 접근이 미승인이므로 이번 전체 여정에는 위 fake 고정 운전자를 사용한다.

### 호스트 여정 순서

1. 1280/375 실제 렌더: dashboard → 필터 → 상세 → 질문/메모 → 초안 수정·저장·재열기 → 인수. `observe`와 실제 HTTP 응답에서 AI 슬롯 0, 독립 문의 불변을 대조한다.
2. payment의 원본 금액만 가상 운전자가 바꾼다. `correct-amount <journey.json>` 실행 후 UI에서 금액 항목만 보고한다. 부분 검증·통화 대기·AI 0을 확인한다. 이 검증 전 초안 편집을 유지하면 근거 변경 후 저장 409를 확인할 수 있다.
3. `correct-currency <journey.json>` 실행 후 UI에서 통화 항목 보고. 이는 **가상 원본 변경 모사**이지 제품의 결제 쓰기가 아니다. 실제 AI는 이 시점 한 번의 재개에서만 최대 3회다. 응답 원문을 정답 fixture로 덮어쓰지 않는다.
4. 같은 Case fake CRM 내부 댓글과 독립 readback을 대조하고 내 업무로 복귀한다. 새 보고 재전송/GET/질문에서 AI·원본 재조회·댓글 추가가 없는지 비교한다.
5. screen도 질문/메모/인수/완료보고를 UI로 진행하되 필터는 바꾸지 않는다. 보고만으로 해결되지 않으며 WAITING_HUMAN·미발송·미종결을 유지해야 한다. 같은 Case CRM 반영은 가능하다.
6. 늦은 요청/뒤로가기 폐기는 실제 DOM에서 별도 관측한다. 마지막에 `revoke <journey.json>`로 새 가상 문의의 읽기 권한을 회수하고 stale 화면/뒤로가기가 내용을 다시 노출하지 않는지 본다. 권한 복구나 완료 fixture 초기화를 하지 않는다. 네이티브 BFCache persisted=true를 실제 관측하지 못하면 미확인으로 남긴다.

### 실제 결과 검증(정답을 AI 입력에 넣지 않음)

```bash
bash tools/voc-intake/live-ai-journey.sh observe <journey.json>
```

`observe`는 저장 자료만 읽는다. `view`, 실제 슬롯 경로, 각 manifest의 session_id/state, 독립 fake CRM comments, Case IsClosed, 독립 문의/화면 바이트 불변, 주문 POST 수를 반환한다. payment 주문 POST는 0, screen의 초기 합성 주문 POST는 fixture 준비 당시 1이며 **보고 이후 증가가 없어야** 한다. 초기 합성 세션은 재개 실세션과 구분한다. 실제 신규 세션은 `runs/payment-reply-*/.../resumption/...`의 manifest/command/stdout/stderr/observations/decision을 읽고 현재 프로필의 정확한 세션 snapshot과 대조한다.

정상 성공은 수신 receipt의 READ_ONLY_NEXT_ACTION_RECORDED + 같은 재개 manifest 성공 + 실제 observation/decision 검사와 session 대조를 함께 만족해야 한다. RESUMED 하나만 보고 성공으로 표시하지 않는다. 금액/통화 검증 뒤 다음 행동이 기록되어도 문의 전체는 HELD이며 자동 실행·종결은 아니다. 실패/timeout/유실은 RECORDED_FOLLOWUP_HELD_NO_RETRY와 이미 저장된 수신/조회/호출 기록을 보존해야 한다. 동일 문의를 다시 실행해 성공으로 바꾸지 않는다.

## 합성 검사

`test-inquiry-live-ai.sh`는 실제 Hermes 추론 없이 실제 production 자식 프로세스 환경 격리, 호스트 opt-in, 제품 CLI startup, portal → payment 응답 → 재개 → fake CRM 연결, 부분/중복, 한도·timeout·정책변경·중지·늦은 회수, 새 fixture 미인수 상태/독립 문의를 검사한다. 새 assertion RED는 환경 격리, 연결 부재, CLI 옵션 부재, 늦은 호스트 중지, fixture 부재에서 각각 확인한다. 나머지 경계는 최종 GREEN으로 확인한다. 실제 AI/브라우저/실제 org 성공 증거가 아니다.

금지된 화면 필터 수정 helper가 포함된 `test-inquiry.sh`, `test-screen-review.sh`, `test-inbox.sh`, 전체 `test-salesforce-adapter.sh` 기본 실행은 하지 않는다. 허용된 관련 wrapper와 후속 Node를 별도로 실제 실행한 원출력·소스 지문을 인계 기록에서 확인한다.
