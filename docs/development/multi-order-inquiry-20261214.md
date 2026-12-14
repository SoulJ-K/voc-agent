# 플리스 두 주문을 한 문의로 처리한 기록

제품 코드 `0afebd1` · 2026년 12월 14일 정리

고객이 최종적으로 요청한 것은 L 사이즈의 가용 재고와 S 사이즈의 배송 정보였다. **해결 마감은 두 조회 결과를 고객에게 안내하고 같은 문의의 처리 기록과 대조했다는 뜻이다.** 교환, 재고 예약, 주문 취소, 실제 배송 완료는 포함하지 않는다.

## 고객의 말과 조회 근거

| 구분 | 고객이 확인한 내용 | 프로그램이 확인한 가상 자료 |
|---|---|---|
| 먼저 받은 L | 소매 박음질 문제를 설명하고 교환 신청을 보류함 | 12월 11일 09시 40분 재고 7개 중 배정 2개를 제외한 가용 재고 5개 |
| 아직 받지 못한 S | 취소 없이 위치와 도착 예정 시간만 요청함 | 같은 날 08시 30분 가상 서부 분류센터에서 이동 중으로 마지막 관측. 배송사 예상 시간은 12월 12일 18시부터 21시까지 |

12월 11일 오전 10시 기준으로 고정한 가상 자료다. 촬영 날짜와 자료의 관측 날짜가 다르다. 소매 상태는 고객의 설명이며 제품 검수 결과로 확정하지 않았다.

## 12월 13일 브라우저 시연

- **접수** — 주문번호를 기억하지 못하는 고객에게 본인 주문 후보를 보여 줬다. L을 선택한 뒤 나머지 S와의 연결을 확인했다. 고객의 추가 답변과 교환 보류 정정이 요약에 반영됐고 등록 전 두 주문번호를 확인했다.
- **조사** — 실제 AI가 고객이 확인한 문장과 주문별 요청을 연결했다. 프로그램이 본인 주문, 상품과 사이즈, 재고 장부, 운송장과 배송사 기록을 대조하고 자료에서 답변 초안을 만들었다.
- **답변과 마감** — 시험 브라우저가 주문팀 역할로 답변을 한 번 등록했다. 처리 결과를 기록·대조하고 해결 마감을 선택했다. 고객 화면을 다시 열어 같은 문의번호, 답변 본문과 마감 상태를 대조했다. 저장된 문의와 로컬 결과 기록도 일치했다.

실제 AI를 사용한 격리된 로컬 시험이다. 외부 Salesforce나 Slack 전송, 실제 직원 사용, 운영 배포를 검증한 회차가 아니다. 원본 녹화와 실행 로그는 로컬에 보관한다.

## 구현 범위와 보류 조건

[접수 처리](../../tools/voc-intake/src/CustomerIntake.java)는 주문번호를 모르는 상황과 주문 생성 여부가 불분명한 상황을 구분한다. 정상 요약이 비어 있으면 원문과 추가 답변을 확인하는 흐름으로 돌린다.

[복수 주문 조회](../../tools/voc-intake/src/MultiOrderResolution.java)는 본인 확인을 거친 로컬 문의 중 고객이 여러 주문의 연결을 확인했고 재고와 배송 요청이 함께 있는 경우에 적용한다. 주문마다 한 개의 조회 요청을 연결한다. 모델이 생략한 요청, 중복 연결, 추가 조치가 필요하다고 표시한 응답은 조회 완료로 처리하지 않는다. 비회원, Salesforce에서 가져온 문의, 주문 정정이나 업무 조치가 이미 있는 문의는 이 경로에서 제외한다.

[업무 처리](../../tools/voc-intake/src/ResolutionWorkflow.java)는 자료가 부족하면 담당 팀에 확인을 요청한다. 담당자 보고와 원본 확인을 구분하고, 기존 주문별 조회 계획으로 자료를 다시 읽는다. 답변 등록과 해결 마감 직전에 원본이 달라지면 이전 근거로 진행할 수 없다. 일반 조사 한도에 도달해도 제출한 보고를 보존하고 보류 사유를 표시한다.

## 12월 14일 공개 전 검사

새 시험 폴더에 공개 대상 파일을 복사하고 기존 검증본의 소스·화면·시험 파일 322개와 대조했다. 새 AI 호출과 외부 서비스 쓰기 없이 다음 항목을 확인했다.

| 검사 | 확인한 결과 |
|---|---|
| [고객 접수](../../tools/voc-intake/test/CustomerIntakeTest.java)와 [응답 재생](../../tools/voc-intake/test/CustomerIntakeOrderReferenceTest.java) | 주문번호 해석, 고객 정정, 빈 요약 방지, 본인 주문 범위와 중복 접수 검사 통과 |
| [복수 주문](../../tools/voc-intake/test/MultiOrderResolutionTest.java) | 운송장 불일치, 재고 변경 후 답변 차단, 위치 변경 후 마감 차단, 다른 팀 보고 거부, 후속 보고 4회 보존과 재조회 통과 |
| `ResolutionPortalTest`와 `ResolutionOperationsTest` | 일반 조사 3회 한도에서 보고 보존, 중복 보고 방지, 마감 조건과 재개 검사 통과 |
| `ConsoleConnectedTest`와 `ConsoleIntakeIntegrationTest` | 답변 권한, 고객 화면 분리, 동일 문의의 답변 연결 검사 통과 |
| 화면 관련 JavaScript 검사 4개 파일 | 72개 통과, 실패와 건너뜀 각 0개 |

### 핵심 검사 재현

JDK 21과 Node.js를 사용한다. 활성 프로필의 `$HERMES_HOME/cache/scratch` 아래에 만든 새 복제본에서 실행한다. `tools/voc-intake/lib/`에 Gson 2.13.2와 Error Prone Annotations 2.41.0이 필요하다. [검사 스크립트](../../tools/voc-intake/test-inquiry-portal.sh)가 두 파일의 지문을 확인한다. 임시 폴더도 새 복제본 안에 둔다.

```bash
export TMPDIR="$(mktemp -d "$PWD/verification-tmp.XXXXXX")"
bash tools/voc-intake/test-inquiry-portal.sh customer-intake
bash tools/voc-intake/test-inquiry-portal.sh resolution
bash tools/voc-intake/test-inquiry-portal.sh console-connected
node --test docs/design/voc-console-baseline/model.test.cjs tools/voc-intake/test/ConsoleContractTest.cjs tools/voc-intake/test/customer-intake-ui.test.cjs tools/voc-intake/test/customer-reply-refresh.test.cjs
```

`customer-intake`는 [과거 가상 리허설의 모델 출력](../../tools/voc-intake/test/fixtures/intake-recording/README.md)을 재생하는 검사와 별도의 가상 장부를 만드는 복수 주문 검사를 포함한다. 고정 응답은 검사에만 사용한다. `ResolutionOperationsTest`는 위 세 실행 모드와 별도로 전체 Java 소스와 시험 클래스를 컴파일한 뒤 실행했다. 이번 확인은 관련 범위에 한정하며 전체 프로젝트 회귀 검사나 공개 주소의 가동 여부를 보증하지 않는다.
