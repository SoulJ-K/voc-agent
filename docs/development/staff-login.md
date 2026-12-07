# 가상 직원 로그인

관리자·팀장 계정과 팀 내 배정·다른 팀 이관 관리의 현재 구현은 [전체 관리자와 팀장 계정](staff-management.md)을 참고한다. 아래의 초기 로그인·협업 기록과 검증 시점을 구분한다.

2026-11-27에 기준 커밋 `4f2eb9bd449cceca2e69e78200015d4d113abefd`에서 분리한 `codex/staff-login`과 `codex/team-questions`의 작업 중 소스를 새 로컬 복제본에서 결합해 검증했다.

## 실행

두 소스를 결합한 폴더에서 `bash tools/voc-intake/staff-login.sh <새 합성 수신 장부 경로>`를 실행한다. 기존 프로필의 JDK 21과 고정된 두 라이브러리가 필요하다. 실행한 터미널에서 주문팀(order), 배송팀(shipping), 결제팀(payment)의 가상 비밀번호를 각각 정한다. 브라우저에서 출력된 로컬 주소를 열고 해당 아이디와 비밀번호를 입력한다.

인증에 성공한 계정만 부서 질문 기능의 계정표로 전달한다. 질문에 지정한 대상 팀은 수신처다. 서버는 작성자와 작성 팀을 인증 계정에서 결정한다. 작업함과 여기서 연 상세 서버는 요청마다 같은 세션을 확인한다. 로그아웃은 서버 세션을 즉시 만료시키고, 탭으로 돌아오면 화면을 가린 상태에서 세션을 다시 확인한다. 직원 로그인마다 백그라운드 재조회 작업을 추가로 시작하지 않는다.

## 결합 및 검증

부서 질문 가지의 작업함·상세·팀 질문 장부·화면과 로그인 가지의 인증·세션 검사를 함께 사용했다. 공통 파일인 InquiryPortal의 두 필드 선언을 모두 보존했고 InquiryServer에서도 상세 권한과 세션 검사를 함께 유지했다. 로그인 가지의 실행 연결 파일은 staff-integration/StaffTeamApp.java에 있다.

| 결합한 소스 | SHA-256 |
|---|---|
| InquiryPortal.java | 2ba9cc012c6d77e73cd419e61aeb10311e58e96fde86060fca4e3842d01898c9 |
| InquiryServer.java | 520e8fa947523f139640f2b526dd27ec4ab052b1480b2a3646768fed6c3d88a3 |
| StaffLogin.java | 4da78ad6b079d197b26bdc32231fd7ff48b0f90b9b1745ac450d497f6f8f00ff |
| TeamQuestions.java | f92025ccf7c72980df32ae80182b55a287f531a6769a2afbaaedb3f4720592b4 |
| team-workspace.html | 24f9008ba77632711ca9d00ac1c4b4f41b9e779ad82898045bb4cfb2519c7b7b |

- 새 가상 문의 0001에서 주문팀이 배송팀에 질문했고, 같은 브라우저에서 배송팀으로 로그인해 작업함에서 답변을 저장했다. 주문팀 재로그인 후 답변 작성자·본문과 처리 결과 보고 버튼을 확인했다.
- 결제팀 전환 후 같은 문의 상세 주소는 접근 제한을 표시했다. 이전 작업함·기존 상세 탭·브라우저 뒤로 가기·새로고침에서 주문팀과 배송팀 본문이 표시되지 않았다.
- StaffLoginTest, StaffSessionTest, TeamQuestionsTest가 통과했다. 로그아웃 직전 쿠키로 이전 작업함과 상세의 읽기 주소를 다시 요청했을 때 두 서버 모두 401을 반환했다.
- 기존 작업함 검사 `bash tools/voc-intake/test-inquiry-portal.sh all`이 종료 코드 0으로 통과했다. 검증 범위는 해당 검사와 위 사용자 흐름이다. 전체 제품 회귀 시험과 운영 직원 인증은 범위 밖이다.
- 로컬 증거는 활성 프로필의 `cache/scratch/staff-login.AZFESN/`에 있다. 파일별 입력·결합 소스 지문은 `source-manifest.tsv`, 브라우저 결과는 `browser-result.txt`, 화면 12장은 `captures/index.html`, 검사 출력은 `final-tests.txt`와 `portal-tests-final.txt`에 보존했다. 계정 비밀번호·쿠키는 검증 자료에 포함하지 않았다.

## 자동 접수 결제 문의의 개인 Slack 알림

Salesforce에서 자동 접수한 가상 문의의 담당과 업무 대상이 결제팀일 때, 현재 업무가 조회·판단 대기(`WAITING_TEAM`, `WAITING`, `READ_ONLY_REVIEW`) 또는 결제 승인 대기(`WAITING_APPROVAL`, `PENDING_APPROVAL`, `PAYMENT_REVIEW`)인지 확인하고 알림을 보낸다. 결제 승인 대기 상세에서 권한자는 금전 조치 보류 또는 원본 재조사를 선택할 수 있다. 기록에 있는 내부 `case_identity`와 업무 ID를 사용한다. Salesforce 원문 번호는 기존 문의 상세에서 그대로 확인한다. 일반 팀 계정은 기존 열람 범위가 유지되며, 자동 접수 결제 문의의 판단 제출에는 해당 문의에 배정된 개인 계정이 필요하다. 기존 수동 접수와 팀 질문·이관 흐름은 기존 권한 경로를 사용한다.

실제 발송 승인을 받은 통합 시험에서는 자동 접수와 같은 **새 가상 처리 폴더**에 `staff-notifications.json`을 준비한다. 아래 값은 형식 예시다. `case_identity`에는 Salesforce 원문 번호 대신 승인된 한 건의 내부 문의 식별자를, `slack_user`에는 수신에 동의한 개인 Slack 사용자 ID를 넣는다. `expires_at`에는 승인 종료 시각을 ISO 8601 형식으로 넣는다. 개인 계정 이름과 비밀번호는 해당 수신자에게만 전달한다.

```json
{
  "case_identity": "00000000-0000-0000-0000-000000000000",
  "staff_account": "staff-payment-reviewer",
  "slack_user": "U000000001",
  "expires_at": "2026-12-01T12:00:00Z"
}
```

Slack 앱 봇의 `im:write`는 개인 메시지 대화창을 열고, `chat:write`는 그 대화창에 메시지를 보낸다. Slack 앱의 **App Home → Messages Tab**도 켜야 한다. 탭이 꺼져 있으면 개인 대화창 확인은 성공하더라도 메시지 발송은 `messages_tab_disabled`로 거절된다. 봇 토큰과 가상 직원 비밀번호(12자 이상)는 각각 `VOC_STAFF_SLACK_BOT_TOKEN`, `VOC_STAFF_REVIEWER_PASSWORD` 환경 변수로만 전달한다. 로그인 주소를 재시작 뒤에도 유지해야 하면 빈 로컬 포트 번호를 `VOC_STAFF_PORT`에 지정한다. 실행 폴더에는 기존에 사용한 두 고정 라이브러리가 필요하다. [Slack 개인 대화창 열기](https://docs.slack.dev/reference/methods/conversations.open/), [Slack 메시지 보내기](https://docs.slack.dev/reference/methods/chat.postMessage/)

```bash
bash tools/voc-intake/staff-login.sh --resolution-notifications <자동 접수와 같은 새 가상 처리 폴더>
```

별도 실행은 가상 처리 폴더의 업무 상태를 10초마다 확인한다. 실행할 때 읽은 단일 문의·계정·Slack 목적지만 사용하며 설정 변경, 만료 또는 처리 폴더의 `stop` 파일을 확인하면 발송을 멈춘다. Slack 메시지에는 고정 안내와 문의 링크가 들어간다. 고객 원문, 초안, 주문·결제 정보, Salesforce 번호와 링크 미리보기는 포함하지 않는다. 링크는 서비스가 실행 중인 Mac에서 열고, 가상 개인 계정으로 로그인한 뒤 기존 문의 상세 화면의 문의 원문과 담당 업무를 확인한다.

통합 시험 성공은 수신자가 해당 봇과의 Slack 개인 대화창에서 실제 메시지 한 건을 확인하고, 링크에서 해당 문의 상세가 열렸을 때 기록한다. `staff-notification-attempts/<문의 ID>-<업무 ID>.json`의 `SLACK_ACCEPTED`와 `channel`·`message_ts`는 Slack 접수 응답을 대조하는 데 쓴다. `RESULT_UNKNOWN`이면 기존 개인 대화창부터 확인한다. `NOT_SENT`는 개인 대화창이나 발송 직전 권한을 확인하지 못했거나 Slack이 발송을 명시적으로 거절한 상태다. `reason`에는 발송 단계와 Slack 오류 이름 또는 통신 상태만 기록한다. 시도 기록은 상태와 관계없이 자동 재발송을 막으므로 삭제해서 다시 보내지 않는다.

가상 전송기 검사는 활성 프로필 아래의 새 격리 복제본에서 `bash tools/voc-intake/test-inquiry-portal.sh staff-notifications`로 실행한다.

## 자동 접수 문의의 직원 댓글과 개인 이관

가상 협업 작업함은 자동 접수와 같은 새 가상 처리 폴더를 사용한다. 폴더의 `collaboration-staff.json`에는 아래 형식의 가상 직원 등록 정보를 둔다. 팀 소속과 업무 판단 권한을 별도로 기록한다.

```json
{
  "synthetic": true,
  "staff": [
    {"account":"staff-order","team":"주문팀","display_name":"가상 주문 담당","permissions":[]},
    {"account":"staff-payment","team":"결제팀","display_name":"가상 결제 검토자","permissions":["PAYMENT_REVIEW"]}
  ]
}
```

등록된 계정마다 고유한 가상 비밀번호를 설정한다. 실행 환경의 `VOC_COLLABORATION_PASSWORDS`에 직원 계정에서 비밀번호로 연결하는 JSON을 전달하며, 비밀번호를 명령 인수·로그·파일에 기록하지 않는다. 기존 가상 직원 로그인과 단일 슬랙 알림 시험은 기존 실행 옵션을 사용한다.

```bash
bash tools/voc-intake/staff-login.sh --resolution-collaboration <자동 접수와 같은 새 가상 처리 폴더>
```

1. 현재 담당자가 자동 접수 문의 상세의 **직원 댓글**에서 팀을 태그한다. 태그된 팀이 같은 문의에서 답할 수 있다.
2. 댓글창에서 해당 문의에 필요한 권한을 가진 개인을 태그한다. 대상자 작업함에 나 또는 우리 팀이 태그된 문의가 표시되고, 담당은 그대로 유지된다.
3. **이관 요청**으로 개인과 수락 기한을 지정한다. 대상자가 수락하면 문의 담당이 바뀌고 기존 댓글은 같은 문의에 남는다. 결제 판단은 결제 권한과 해당 문의의 담당 권한을 함께 확인한다.
4. 태그 작업함 표시는 가상 협업 기능에서 확인한다. 실제 슬랙 대화창에 메시지가 도착하는 시험은 별도의 발송 승인 범위를 사용한다.
