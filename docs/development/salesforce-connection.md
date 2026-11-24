# Salesforce 형식 Case 한 건의 로컬 연결 계약

> 문서 범위: 이 문서는 해당 부품의 계약·단계별 개발 기록입니다. 본문의 “현재”, 미지원 설명과 검사 결과는 각 기록 시점에 한정합니다. 이후 지정 문의의 Salesforce 수신·화면 응답·동일 문의 반영 제한 시험은 [저장소 안내](../../README.md)의 현황과 구분해 읽습니다. 새 문의 자동 발견·접수 전체 연결과 운영 완료를 입증한 문서는 아닙니다.

## 완료 범위

**합성 Salesforce Case 한 건 수신 → 기존 Java 엔진 → 같은 Case의 내부 결과 댓글 → HTTP readback** 한 경로를 격리 로컬 시험으로 검증했다. 실제 Salesforce 어댑터 연결 완료가 아니다. 실제 org 조회·쓰기·배포·인증은 구현·실행하지 않았다.

최신 사용자 결정은 Salesforce를 첫 시험 대상으로 삼고 기존 처리 엔진을 재사용하는 것이다. 인계문의 시스템 미정과 PRD 10절의 초기 현황을 최신 상태로 적용하지 않았다. 이번 승인 범위에 따라 기존 PRD나 핵심 엔진을 수정하지 않고 이 개발 문서에 좁은 기술 선택을 기록한다.

## 작은 연결부와 기존 제품

- 신규 `tools/voc-intake/src/SalesforceConnection.java`: 고정 연결 인스턴스, Case 수신·입력 연결, 반영 장부, 내부 댓글 계약, 결과 조회.
- 신규 `tools/voc-intake/test/SalesforceConnectionTest.java`: 루프백 CRM 서버와 합성 모델 응답을 이용한 한 기능의 계약·경계 시험.
- 신규 `tools/voc-intake/test-salesforce.sh`: 기존 JDK/Gson을 검사하고 새 scratch build에서만 컴파일·실행. 다운로드·설치·기존 build 쓰기 없음.
- 기존 `VocIntake.validateInput`, `WorkLedger`, `VocWorkflow.start`, `InquirySummary.view`를 호출한다. 기존 엔진·화면 소스 수정 없음.

이 연결은 Java 호출 경계이며 **사용자용 Salesforce CLI, OAuth, 운영 서버, 자동 수신, Salesforce 화면 삽입을 제공하지 않는다.** 기존 InquiryServer의 iframe 보안을 완화하지 않았다.

## 연결 인스턴스와 수신

신뢰된 시험 운전자가 생성자에서 **registry root, 정확한 루프백 endpoint, org ID, Case ID**를 고정한다. 이후 `receive`/`reflect` 호출에는 store나 workflow 경로를 받지 않는다. 엔진 입력 템플릿과 설정은 신뢰된 로컬 운전자 자료이며 HTTP 문의가 경로·역할·권한을 선택하지 않는다.

1. `http://127.0.0.1:<고정포트>`만 허용한다. HTTPS 실 org·다른 호스트·사용자정보·쿼리·fragment·리다이렉트·OS 프록시를 사용하지 않는다.
2. `/services/data/v65.0/sobjects/Organization/<orgId>`와 `/sobjects/Case/<caseId>`를 GET하여 고정 식별자와 대조한다.
3. Case의 `IsClosed`는 반드시 boolean이며 true이면 수신·반영을 보류한다.
4. 외부 시스템 + org ID + Case ID로 장부 디렉터리를 정하고 파일 잠금을 잡는다. 고정 `workflow/` 외에 새 start 경로를 선택하지 못한다.
5. 첫 수신은 원문·지문·설정 지문·고정 workflow·시작 의도를 먼저 저장한 뒤 기존 엔진을 시작한다.
6. 같은 수신은 같은 workflow 참조만 반환한다. 중단된 시작도 재분류·start·resume으로 우회하지 않는다. 자동 복구하지 못한 경계는 기존 근거 확인 대상으로 남긴다.

보장은 **같은 설치의 같은 신뢰된 장부** 범위다. 설치/장부 전체를 고의로 복제하거나 지운 뒤 새 설치로 운전하는 전역 중복 방지, 분산 DB 보장을 주장하지 않는다.

### 원문·버전·합성 여부

- `Subject`, `Description`, `Order_Number__c`, `Id`의 지문과 `LastModifiedDate`를 분리한다. 처음의 전체 Case 응답은 `source_original`에 보존한다.
- 제목·원문·주문이 바뀌면 기존 입력·처리를 덮어쓰지 않는다. 댓글 생성으로 수정시각만 달라진 경우에는 동일 수신으로 유지한다.
- `source_system = salesforce-contract:<orgId>`, `source_record_id = <CaseId>`가 WorkLedger의 원접수에도 이어진다.
- reporter·점포·담당 역할은 기존 합성 템플릿에서 유지한다. Case의 주문번호는 허용된 합성 주문과 정확히 같아야 한다.
- `syntheticContract:true`는 신뢰된 시험 운전자의 합성 선언이지 인증·권한·실자료 판별 기능이 아니다. 실자료를 `synthetic:true`로 위장해서 넘기는 사용은 지원하지 않는다.
- 이번 합성 계약은 엄격한 **15자리 org/Case/댓글 ID**만 받는다. 18자리 실 ID 정규화·실 org 지원은 없다.

## 내부 결과 기록 후보

**기술적 기본 후보는 비공개 CaseComment 추가**다. 기존 Case 원문·Status·담당자를 덮지 않고, 이미 있는 `Case.Order_Number__c`로 입력 주문을 대조할 수 있어 추가 메타데이터를 요구하지 않는다. 이 선택은 실제 org 쓰기 승인이 아니다.

루프백 POST 본문은 정확히 `ParentId`, `CommentBody`, `IsPublished:false`만 가진다. 본문에는 고유 marker, 원래 workflow/문의/업무/조치 번호, 확인된 사실·관측시각, 다음 행동·남은 책임, 미해결·고객 미발송을 담는다. 4,000 UTF-8 바이트를 초과하면 자르지 않고 거부한다.

**비공개와 알림 미발송은 서로 다르다.** `IsNotificationSelected`의 실제 org 지원을 확인하지 않았으므로 임의로 보내지 않는다. Flow/Trigger/Support Settings 등 자동화가 어떤 알림·외부 효과를 만드는지 전혀 검증하지 않았다. 따라서 실제 Salesforce 통신 자체가 코드에서 차단되어 있다. 고객 노출·메일 발송·상태 종료를 안전하게 검증했다는 의미가 아니다.

공식 문서와 로컬 자산:
- [CaseComment 객체](https://developer.salesforce.com/docs/platform/object-reference/references/standard-objects/object-casecomment.html): ParentId, IsPublished, 본문 4,000바이트, 알림 필드의 조건.
- [REST 레코드 생성](https://developer.salesforce.com/docs/platform/api-rest/guide/dome-sobject-create.html): sObject POST 계약.
- [REST SOQL 조회](https://developer.salesforce.com/docs/atlas.en-us.api_rest.meta/api_rest/dome_query.htm): query, done, nextRecordsUrl.
- `force-app/main/default/objects/Case/fields/Order_Number__c.field-meta.xml`: 기존 로컬 주문번호 필드. 이번에 수정하지 않았다.

## 반영·응답 유실과 결과 조회

`reflect(false)`는 **dry-run**이다. boolean 인자가 없는 호출은 제공하지 않는다. `reflect(true)`도 실제 org 쓰기 권한이 아니라 고정 루프백 계약의 POST 허용 선택일 뿐이다.

- `binding.json`은 Case 원문/엔진 입력/설정/실행 참조를 연결한다.
- `reflection.json`은 고정된 업무 결과 버전·marker·댓글 본문·CRM 계약 상태를 저장한다. 업무 결과와 CRM 상태를 섞어 기존 workflow를 수정하지 않는다.
- `send-attempt.json`은 **CREATE_NEW + force(true)**로 한 번만 만드는 전송시도 장벽이다. 생성 뒤 제품은 덮거나 삭제하지 않는다.
- 반영 장부의 필수 필드·자료형·scope·상태·attempted·댓글 ID와 별도 시도 장벽의 일관성을 검사한다. reflection만 과거 DRY_RUN으로 되감아도 장벽이 남으면 POST하지 않는다. 손상·저장 중단은 보류 대상으로 남긴다.
- POST 성공 응답만으로 VERIFIED가 되지 않는다. 같은 Case의 댓글을 독립 GET query로 읽어 **marker + 전체 본문 + ParentId + IsPublished:false + 댓글 ID**를 대조한다.
- 응답 유실/HTTP 오류 뒤는 RESULT_UNKNOWN이며 GET 확인만 허용한다. CRM 복구는 엔진 `start`/`resume`·주문 재송신을 호출하지 않는다.
- 조회가 100건을 넘거나 미완료이면 보류한다. 무한 페이지 탐색·무조건 POST 반복은 하지 않는다.
- 기존 증거 경로의 조상 symlink 및 workflow 내부 링크를 결과 reader 실행 전에 검사한다. hostile한 로컬 사용자의 동시 파일 교체까지 원자적으로 방어하는 샌드박스는 아니다.

`show()`는 외부 조회 없이 기존 업무 결과와 저장된 계약 상태를 함께 반환한다. 성공 시험에서는 다음을 동시에 확인했다.

- `actual_salesforce_status: NOT_CONNECTED`
- `contract_reflection_status: VERIFIED`
- `business_result.status: WAITING_HUMAN`
- `resolved:false`, `customer_response_status:NOT_SENT`

기존 엔진의 `crm_reflection_status:NOT_CONNECTED`를 성공으로 덮지 않는다. `show`는 저장 상태 조회이며 Salesforce 현재 상태의 재검증이 아니다.

## 검증 실행

현재 실행 프로필의 새 scratch 하위에 TMPDIR을 지정한다. 다른 프로필로 전환하거나 전역 설정을 바꾸지 않는다.

```bash
TMPDIR="$(mktemp -d "$HERMES_HOME/cache/scratch/sf-contract.XXXXXX")" \
  bash tools/voc-intake/test-salesforce.sh
```

기존 제품 회귀는 원본 공용 build를 덮지 않도록 새 scratch 복제본에서만 실행한다.

```bash
python3 docs/verification/salesforce-connection-001/run-regression.py
```

최종 실행은 **기존 426 + 신규 21 = 447 PASS, FAIL 0**, 15개 제품 시험 스크립트 모두 종료코드 0이다. 상세 명령·RED/GREEN·원출력·해시는 검증 보고서 (로컬 보관·Git 공유 제외: `docs/verification/salesforce-connection-001/README.md`)를 본다. 모델 응답은 합성이며 새 라이브 AI 호출은 0회다.

## 미지원·남은 승인 — 이번 작업에서는 착수하지 않음

- 실제 org/인증·직원 권한·실자료·알림·화면 삽입·사용자 CLI·상시 수신 미지원.
- 실제 시험 Case의 정확한 org/ID/범위 승인, 인증정보 분리, Flow/Trigger/알림 및 API/필드 지원 확인 전 실제 연결은 금지한다. 이번 코드의 localhost 제한을 풀어 사용하는 방법은 제공하지 않는다.
- GET 이후 POST 사이 원문/종료 상태의 원자적 비교·갱신 보장은 없다. API 버전 65.0과 로컬 응답 모양이 실제 org에서 적합한지도 미검증이다.
- 한 결과 스냅샷의 반영만 지원한다. 이후 업무결과가 바뀌면 `reflect`는 자동 덮어쓰기/새 댓글 생성을 거부한다. `show`의 현재 업무 결과와 저장 반영 버전 간 추가 대조는 미구현이므로 저장된 계약 상태를 새 결과의 반영 성공으로 해석하면 안 된다.
- 로컬 장부에 시도 근거가 전혀 없는데 동일 marker 댓글이 외부에서 미리 주입된 경우의 장부 정합성 보강은 이번 최종 버전에 포함하지 않았다. 시험은 이 설치가 만든 단일 시도와 그 재확인 경로를 검증한다.
- 파일 장부 전체의 악의적 삭제/동시 변조·전원 장애의 모든 원자 복구·자동 재시도는 보장하지 않는다.

**이 한 기능의 로컬 계약 검증을 끝으로 중단한다. 후속 기능이나 실제 org 연결을 시작하지 않는다.**

> 공유 범위: `docs/verification/`의 원본과 비공개 개발 문서는 로컬 보관 자료입니다. 해당 경로·명령은 과거 실행 설명일 수 있으며 새 복제본에서 바로 실행할 수 있는 안내가 아닙니다. 완료 폴더에 대한 serve·report·재운전으로 시험을 반복하지 말고, 승인된 새 scratch 환경만 사용합니다.
