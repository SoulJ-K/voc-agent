# 작업함 상세의 사람 결과보고 → 기존 CRM 반영 연결

> 보존한 과거 개발 기록입니다. 아래 상태·수치·승인 경계는 각 작업 당시의 기록이며 현재 운영 상태를 보장하지 않습니다. 2026-12-08 업로드 검토에서 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 근거 링크를 로컬 보존 위치로 명시했습니다. `verification/`의 실행별 원로그·스크린샷과 `<활성-프로필>` 등 로컬 근거는 GitHub에 포함하지 않으며, 이 문서의 과거 검사를 이번에 다시 수행한 것으로 해석하지 않습니다. 최신 업로드 범위와 검사는 [업로드 마감 기록](github-upload-closeout-20261208.md)을 따릅니다.


## 후속 범위

이 문서는 기존 작업함 마감 뒤 승인된 기능 A의 후속 구현 기록이다. `inquiry-portal.md`의 당시 CRM 미연결 설명과 과거 `closeout-blocked.json`은 역사 기록으로 보존한다. 그 뒤 감독자가 수행한 과거 마감 audit 성공·당시 SHA 대조와 이번 소스 변경 뒤의 검증을 섞지 않는다. 기존 동결·완료 검증 자료는 수정하지 않았다.

기존 단일 상세의 `InquiryServer` → `ScreenReview` → `InquiryReflection` → `SalesforceAdapter.reflect`/독립 readback을 재사용한다. 새 응답 엔진·댓글 전송기·복구기를 만들지 않았다.

## 호스트 연결 계약

```bash
bash tools/voc-intake/portal.sh --registry <기존 discovery 장부> \
  --reviewer <호스트가 고정한 합성 검토자> \
  --reflection-settings <활성 프로필 scratch의 연결설정.json>
```

설정은 신뢰된 호스트가 작성한다. 기존 `ExecutionPolicy`의 단일 Case·정확한 원문·장부·유한 만료·댓글 허용·자동화/알림 안전확인을 확대하거나 자동 생성하지 않는다. 아래는 스키마 설명이며 실행 승인 자료가 아니다.

```json
{
  "schema_version": 1,
  "bindings": [
    {
      "scope": {
        "org_id": "<기존 승인 원문 ID>",
        "case_id": "<기존 승인 원문 ID>",
        "approved_synthetic": true,
        "subject": "<정확한 합성 원문>",
        "description": "<정확한 합성 원문>",
        "order_id": "<기존 승인 주문>"
      },
      "registry": "<선택한 discovery/jobs/Case/adapter의 정확한 절대경로>",
      "execution_policy": "<기존 단일 Case 실행정책의 절대경로>"
    }
  ]
}
```

- 필드는 위와 정확히 일치해야 한다. 설정/정책의 부모 symlink를 거부한다. `bindings`는 1~1000개이며 동일 canonical Case를 두 번 지정하지 않는다.
- startup에서 현재 catalog 권한·수신 원문·기존 adapter/workflow binding을 대조한다. 다른 adapter 경로, 다른 Case, 수신 결과불명, 읽기 전용 신원에 쓰기 연결을 부여하지 않는다.
- 각 연결은 기존 `InquiryReflection`의 flow/binding 지문과 `ExecutionPolicy`에 고정한다. 설정은 startup의 불변 스냅샷이며 정책 변경·회수·만료·중지는 기존 검사로 차단한다. 새 발견 건에 승인 권한을 자동 상속하지 않는다.
- `InquiryPortal(Path,String,Path)`는 그대로다. 새 4인자 생성자의 마지막 `Path`가 연결설정이다. 5인자 생성자의 마지막 fake-sf 경로는 package-private 합성 시험 전용이며 CLI/브라우저 옵션이 아니다.
- 브라우저 `/api/open` 입력은 기존 `case_identity` 하나다. URL·Scope·정책·장부·신원은 지정할 수 없다. 미지정 Case는 기존 미연결 상세로 연다. 미설정/검토자 없는 기본 읽기 전용은 유지한다.

## 언제 반영하는가

`InquiryServer`에서 기존 receipt가 **`RECORDED_AND_VERIFICATION_ATTEMPTED`**인 새 결과보고만 `afterResponse()`로 연결한다. GET·열기·재열기·질문·판단 메모·검토 인수·동일 응답 재수신은 모델/업무/CRM 송신을 하지 않는다. 완료보고의 현재 원본 GET 검증은 기존 처리기가 수행한다.

검증한 보고가 여전히 미확인이어도 그 **미확인 결과 그대로** 같은 Case의 비공개 댓글로 반영하고 전체 payload·ParentId·비공개 여부를 독립 readback한다. CRM 반영 성공은 원래 증상 해결·고객 발송·Case 종료가 아니다. 이번 합성 검증은 필터를 수정하지 않아 `WAITING_HUMAN`, `resolved:false`, 고객 `NOT_SENT`를 유지한다.

CRM 실패는 이미 받은 응답·성공한 기존 주문 처리와 별도로 `HELD`/`RESULT_UNKNOWN`으로 표시한다. 중복·GET·새 보고를 이용해 과거 불명 시도를 재POST하거나 자동 readback하지 않는다. 과거 시도 복구는 기존 별도 `recover-readback` 경로의 책임으로 남긴다.

## 격리 검증

- 신규 assertion RED 두 가지: 작업함 상세 결과보고가 CRM 경로에 도달하지 않음, 기존 상세 질문이 불필요한 CRM POST를 만듦. 컴파일 오류가 아닌 실제 동작 assertion 실패를 먼저 확인했다.
- 새 scratch 복제본/build/문의, 명시 절대 fake-sf와 PATH 후순위 거부 sentinel, 합성 모델 응답만 사용한다. 실제 org·AI·설치·배포·고객 발송·Case 종료는 없다.
- `ScreenReviewTest.humanFix` 및 같은 효과의 필터 변경은 실행하지 않는다. 관련 기존 `InquiryReflectionTest`도 필터 수정 없이 미확인 보고를 검증하도록 맞췄다.
- 신규 연결 시험은 같은 Case 전체 payload/readback, GET·열기 무변경, 질문/인수/메모 무송신, 중복·독립 문의 보존, CRM 유실·오류·본문 충돌·조회 오류, 실제 만료·중지·회수·binding 변경·검토 권한 회수·fake 유실, startup 범위 거부, 실제 제품 Java CLI startup/상세 전달, 자체 서버·자식 종료를 확인한다.
- 재현용 한정 진입점은 새 복제본의 `test-portal-reflection.sh`다. 전체 제품 회귀/실브라우저 렌더링/실제 직원 인증/운영 사용 검증으로 확대하지 않는다.

실제 명령·exit·RED/GREEN 원출력·입력 SHA·변경 diff·최종 대조는 다음 활성 프로필 scratch에 보존한다.

`<활성-프로필>/cache/scratch/portal-crm-followup-pygfdp4_/`

최종 검증 집계와 정확한 파일 SHA는 그 폴더의 `final-summary.json`을 따른다. 감독자는 이 자료와 현재 원본을 읽어 대조하고, 다른 dashboard worktree에는 별도로 변경구간을 통합해야 한다. 이 담당자는 해당 worktree에 접근·복사하지 않았다.
