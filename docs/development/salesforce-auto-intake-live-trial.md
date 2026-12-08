# 실제 Salesforce 새 문의 자동수신 — 한정 시험 결과

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


## 판정

실제 개발용 `voc`에 새 가상 Case 정확 2건을 생성하고 독립 조회한 뒤, 제품의 production 자동 발견 경로로 두 문의를 받아 기존 엔진에 전달했다. 같은 설정·장부 재시작에서는 새 수신 0건, 추가 엔진 호출 0건을 확인했다. **모델·주문·결제·화면은 합성이며, 실제 직원 운영이나 전체 문의 해결을 입증한 시험이 아니다.**

- 승인: 사용자 구조화 질문의 명시 선택. 원승인 `2026-11-25T05:34:19.725740Z`, 만료 `2026-11-25T06:04:19.725740Z`. 자동연장하지 않았다.
- 실행자: 호스트. 준비 담당자는 새 복제본·build·replay와 fake-sf 검사만 수행했고 실제 org에 접근하지 않았다.
- 고유 묶음: `VOC-SYNTHETIC-be8bb15f5f9241fe99ec97a9a8e7f3a9`.
- 실제 새 Case: `500aj0000400P9FAAU`, `500aj0000400PArAAM`. 같은 `ORDER-TEST-001`의 서로 다른 원문이다. 사람이 매번 Case를 지정하는 운전 대안이 아니라 고유 묶음으로 자동 발견한 시험이다.

## 실제 확인

| 구간 | 결과 |
|---|---|
| 새 가상 Case 생성 | 정확 2건, 반환 ID 각각 별도 조회로 전송 필드 대조 |
| 제품 최초 수신 | exit 0, received 2 / completed 2 / held_or_unknown 0 / pending 0 |
| 같은 설정·장부 재시작 | exit 0, received 0 / 누적 completed 2 / held_or_unknown 0 / pending 0 |
| 재시작 중복 방지 | 추가 엔진 호출 0, 원 장부 관련 185파일 바이트 동일 |
| 엔진 실제 상태 | 두 문의 모두 WAITING_HUMAN, resolved=false |
| 외부 최종 확인 | 두 Case 원문·소유자·연결·상태·수정시각 동일, 해당 두 Case 댓글 0 |
| 모델 | 합성 replay 총 8회, 실제 AI 호출 0 |

실제 경로는 고정 build의 `SalesforcePollingRunner --discovery-settings` → production Source → 실제 `sf` 조회 → 선저장 → 기존 `SalesforceAdapter.receive`/`VocWorkflow`다. 최초 수신 원문과 엔진 입력이 새 두 Case의 독립 조회 원문과 같은지 확인했다. 실제 운전에 fake Source나 fake-sf를 주입하지 않았다.

`completed`는 엔진 전달이 확정된 문의 수이지 해결·고객 안내·종결 수가 아니다. 두 문의는 사람 검토 대기에 도달했다. 제품 원출력의 `actual_salesforce_discovery_verification=NOT_VERIFIED`, `actual_salesforce_write_status=NOT_ATTEMPTED`는 그대로 보존했다. 이 문서의 한정 실제 검증은 호스트의 실제 production CLI 실행과 외부 독립 조회에 근거한다. 수신기 자체의 댓글 쓰기 미시도와 호스트의 별도 Case 2건 생성은 서로 다른 행동이다.

## 안전 확인과 보존

- 실제 비고객 메타데이터에서 지정 org·생성 계정·활성 Status/Origin·필드 제약을 확인했다. 활성 Flow/Apex Trigger/Workflow·자동응답과 Case 알림을 조회했고, 실제 브라우저에서 Deliverability의 `No access`를 읽기 확인했다. 설정·Save는 변경하지 않았다.
- 기본 Assignment/Escalation 규칙은 활성이다. 이를 자동화 전체 0건이라고 표시하지 않는다. 자동배정은 `Sforce-Auto-Assign: FALSE`와 명시 OwnerId로 제한했다. 모든 활성 escalation 항목의 Account 조건은 AccountId/ContactId=null인 이 두 시험 payload에 해당하지 않음을 확인하고 readback에서 null을 대조했다.
- AccountId·ContactId·SuppliedEmail은 null, OwnerId는 승인된 생성 계정이다. 기존 문의·실제 고객자료를 수집하지 않았다. 실제 금전 거래·실AI·내부 댓글 쓰기·고객 발송·Case 종결·설치·배포·설정 변경을 실행하지 않았다.
- 시험 종료 후 해당 장부의 외부 중지 파일을 만들었다. 새 두 Case는 승인 범위대로 종결·삭제하지 않고 남겼다. 이후 운전을 위해 만료·중지를 해제하거나 기존 설정을 갱신하지 않는다.
- 준비 시 동결된 소스 440파일의 지문 불일치 0을 확인했다. 동시에 진행한 작업함 CRM 연결·별도 대시보드의 이후 수정본은 이 시험에 포함하지 않는다. 현재 제품 전체 회귀 결과로 전용하지 않는다.

## 근거

로컬 보존 폴더: `docs/verification/salesforce-discovery-live-be8bb15f-001/`.

- 호스트 최종 요약 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/summary.json`)
- 독립 최종 조회 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/actual/independent-final-readback.json`)
- 최초 원출력 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/actual/first-stdout.txt`), 재시작 원출력 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/actual/restart-stdout.txt`)
- 재시작 검증 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/actual/restart-verification.json`)
- 쓰기 직전 안전 확인 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/actual/host-safety-before-create.json`)
- 현재 메일 설정 브라우저 관측 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/host-preflight/browser-before-create.json`)
- 선별 증거 지문 목록 (로컬 보존: `docs/verification/salesforce-discovery-live-be8bb15f-001/artifact-sha256.json`)

고정 소스·설정·모델 재생 응답·runtime 보존본·정확 실행 명령을 같은 폴더에 남겼다. 이 자료는 로컬 검증 보존이며 Git 이력·원격 백업을 대신하지 않는다. stage·commit·push는 수행하지 않았다.

## 남은 범위

이 실제 시험은 한 페이지에 존재한 두 문의와 동일 장부 재시작의 한정 확인이다. 긴 조사 중 다음 문의 발견·사람 대기 중 후속 수신·저장 실패·범위 밖 차단의 기존 합성 시험을 실제 org에서 모두 재현했다고 표현하지 않는다. 고객 발송·실제 직원 인증·상시 수신·PC 종료 중 운영·새 작업함의 결과 CRM 반영은 별도 구현·검증 범위다. 후속 CRM 연결과 대시보드는 각각 담당자의 수정본을 결합한 뒤 별도 통합 검증으로 판정한다.
