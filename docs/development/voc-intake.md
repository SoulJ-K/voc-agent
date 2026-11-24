# 가상 VOC → Hermes 연결·담당 업무 기록 (1·2번 작업)

`run.sh`는 접수만 된 가상 문의 한 건을 읽어 Hermes에 보내고, 응답을 검사한 뒤 실행별 폴더에 저장합니다. `assign.sh`는 그 결과를 다시 검사해 원접수와 담당 영역별 업무를 로컬 장부에 연결합니다.

`run.sh`의 `response.json`은 분류·담당 영역 **제안**입니다. 별도 `assign.sh` 실행으로 가상검증 환경의 **담당 팀 배정 기록**을 만들 수 있습니다. **담당 인수·조사·주문 조치·고객 발송은 아직 하지 않습니다.** 2번의 사용법과 저장 경계는 [담당 업무 기록](work-records.md)을 참고하세요.

## 1번 실행 — 문의 전달·제안 수신

프로젝트 폴더에서:

```bash
bash tools/voc-intake/run.sh --input data/connection-check/intake-only/voc.json
```

다른 기록 위치와 대기 한도를 지정할 수도 있습니다.

```bash
bash tools/voc-intake/run.sh \
  --input data/connection-check/intake-only/voc.json \
  --runs-dir tools/voc-intake/runs \
  --timeout-seconds 180
```

- 문의 파일을 읽고 검사합니다. 가상자료 표시와 미분류·미배정·접수 상태를 요구합니다.
- 이번 시험용 분류표와 문의만 Hermes에 전달합니다. 시험용 원본·정답 파일은 읽거나 보내지 않습니다.
- Hermes 응답의 문의 번호, 필드·자료형, 분류/팀 대응, 제안 상태, 미확인 원인·주장, 권한·발송 제한을 검사합니다.
- 한 실행은 `hermes chat`을 한 번만 호출하며 실패·시간 초과·응답 거부에서 자동 재시도하지 않습니다.
- 이전 기록을 덮어쓰지 않고 실행마다 새 폴더를 만듭니다.

## 실행 환경과 의존성

- JDK 21 이상, Bash, 설치된 Hermes CLI, 해당 프로필의 기존 추론 인증이 필요합니다.
- `HERMES_HOME`은 현재 사용할 프로필의 실제 폴더로 설정돼 있어야 합니다. 다른 프로필로 자동 전환하지 않습니다.
- Java 우선 원칙에 따라 Java로 구현했습니다. 현재 장비에 있던 `/opt/homebrew/opt/openjdk@21`을 사용했으며 JDK·Maven을 전역 설치하거나 셸 설정을 고치지 않았습니다.
- `JAVA_HOME`이 있으면 우선 사용하고, 없으면 Homebrew JDK 21 경로와 PATH를 확인합니다. 버전이 맞지 않으면 컴파일에서 명확히 실패합니다.
- JSON은 Google Gson 2.13.2를 사용합니다. 직접 JSON 파서를 새로 만들지 않고 Gson의 엄격한 토큰 읽기에 중복 키 차단을 추가했습니다.
- 최초 실행 시에만 Maven Central에서 `lib/gson-2.13.2.jar`와 Gson이 선언한 어노테이션 의존성 `error_prone_annotations-2.41.0.jar`를 받아 고정된 SHA-256으로 검사합니다. 기존 JAR도 매 실행 검사합니다. 전역 패키지를 설치하지 않습니다.
- Gson 라이선스: Apache-2.0. https://github.com/google/gson/blob/gson-parent-2.13.2/LICENSE
- 고정 SHA-256: `dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0`
- 어노테이션 의존성(Apache-2.0)의 고정 SHA-256: `a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc`. 이 의존성을 포함해 `javac -Xlint:all -Werror`도 경고 없이 통과시킵니다.

Hermes 제공자/모델은 기존 검증과 같은 `openai-codex` / `gpt-6.1-sol-900k`로 명시합니다. 다른 AI로 전환하지 않습니다. `--safe-mode`와 명시적 빈 도구 목록으로 개인 규칙/기억·사용자 플러그인/MCP를 넣지 않고, 조회·변경 도구도 주지 않습니다. 기존 프로필 인증은 사용하므로 별도의 인증 격리 환경을 만든 것은 아닙니다.

## 결과 파일

성공하면 출력되는 `RESULT_DIR`에 다음을 저장합니다.

| 파일 | 의미 |
|---|---|
| `input.json` | 검사한 가상 문의 입력 |
| `request.txt` | 실제 전달한 지시와 문의 |
| `stdout.jsonl` | 실제 CLI 출력 이벤트. 실패/거부 때도 진단 자료이며 업무 결과로 쓰지 않음 |
| `stderr.txt` | 오류·세션 안내 출력 |
| `manifest.json` | 실행 상태·시각·명령·문의/세션 연결·자동 재시도 금지 |
| `response.json` | 모든 검사 후 저장된 분류·배정 제안 |

`manifest.json`이 `VALIDATED_PROPOSAL`이고 `response.json`도 있는 경우에만 정상 저장된 제안으로 읽어야 합니다. 파일이 없거나 기록이 모순이면 확인·복구 대상으로 둡니다.

오류 상태:
- `CALL_STARTED`: 호출을 시작했지만 확실한 종료 기록이 없음. 프로세스 장애 뒤에는 실제 세션 상태부터 확인.
- `CALL_FAILED_OR_UNKNOWN`: 호출 실패 또는 송신/응답 상태 불명. 자동 재전달 없음.
- `UNKNOWN_TIMEOUT`: 기다리던 CLI가 시간 초과됨. gateway의 AI 작업까지 취소됐다는 의미가 아님. 세션 식별정보가 있으면 재전달 전에 상태 확인.
- `REJECTED_RESPONSE`: 응답 형식·문의 연결·분류/팀·권한 등의 검사에서 거부. 사용 가능한 결과 파일을 만들지 않음.
- `RECORD_WRITE_FAILED`: 응답을 수신했으나 결과 저장 실패. 호출을 반복하지 않고 남은 원출력/임시 결과·세션으로 기록 복구를 판단.

하드 종료·저장소 자체 장애에서는 상태 기록도 마지막 단계에 머물 수 있습니다. 이를 성공으로 해석하지 않습니다. 입력에 `synthetic: true`가 있다고 실제 비식별성이 자동 보장되는 것은 아니므로 실제 기업·고객 자료는 넣지 마세요.

응답 검사는 구조와 명시된 상태/권한의 검사입니다. 자유 문장의 의미 정확성이나 분류 정확도 전체를 입증하지 않습니다. 시험 분류표는 전체 조직·운영 정책 확정이 아닙니다. 단일 호출의 시간 한도도 전체 제품의 비용·조회 정책값이 아닙니다.

## 테스트

```bash
bash tools/voc-intake/test.sh
```

테스트는 외부 AI를 호출하지 않습니다. 이전 실제 관측 응답·이벤트를 재생하는 시험용 대역과 합성 오류를 사용하며, 이를 라이브 성공으로 집계하지 않습니다. 입력·응답 검사, 호출 옵션, 저장·기록 실패, 중복 결과, 시간 초과·자동 재시도 금지, 셸 문자열을 명령으로 실행하지 않는 동작을 확인합니다. 임시 시험 자료는 `TMPDIR` 아래에 둡니다.

실제 Hermes 호출과 저장된 정확한 세션의 재조회 대조 근거는 `docs/verification/intake-runner-001/`에 별도로 있습니다.

## 파일 범위

코드는 `tools/voc-intake/`에 있습니다. 그 아래 1번 본체는 `src/VocIntake.java`, 테스트는 `test/VocIntakeTest.java`, 실행/테스트 스크립트는 `run.sh`·`test.sh`·`common.sh`입니다. 2번은 `src/WorkLedger.java`, `test/WorkLedgerTest.java`, `assign.sh`·`test-work.sh`입니다. 라이브러리·빌드·실행·업무 기록은 코드 폴더의 `.gitignore`로 제외합니다. 이 구현 담당은 Salesforce 설정·CSV·PRD·`AGENTS.md`를 수정하지 않았습니다.

구현 마무리 중 `AGENTS.md`와 PRD의 위치 안내가 갱신된 것을 읽어 확인했습니다. 현재 요구사항 원본은 `docs/PRD.md`, 루트 `Prd.md`는 안내, 옛 문서는 `docs/archive/`입니다. 이 구현 담당은 해당 이전을 수행하거나 문서를 덮어쓰지 않았습니다. 최신 문서 관리 규칙에 맞춰 이 설명과 담당 업무 설명만 `docs/development/`에 모았습니다.

2번 구현으로 분류·담당 영역 제안과 원접수/담당 업무 기록의 연결이 추가됐습니다. 1번 코드와 프롬프트는 변경하지 않았고, 1번을 실행했다고 자동으로 2번이 수행되지는 않습니다. 다음 3번은 가상 주문·결제·가맹점 조회 기능 연결이며 아직 구현하지 않았습니다.
