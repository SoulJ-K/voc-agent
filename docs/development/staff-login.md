# 가상 직원 로그인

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
