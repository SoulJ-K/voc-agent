# 2026-12-08 누락 수정·개발 기록 GitHub 반영 마감

## 반영 범위

기존 변경 제안 #10의 최신 제품 커밋 `08798398f4bd760e068a50f6349e4115fa5f321d`를 기준으로 한다. 일반 직원의 30초 자동 시연 시작, 제한된 준비 응답과 관리자 전용 승인·일괄 답변 권한을 담은 수정 7개는 이번 검토 중 동일한 내용으로 먼저 업로드됐다. 새 복제본에서 검사한 7개 파일이 해당 업로드와 바이트 단위로 같음을 대조해 중복 커밋하지 않았다.

이번 추가 커밋은 누락된 개발 기록 10개와 이 마감 문서·선별 검증 요약이다. 문서의 개인 PC 경로를 일반 표기로 바꾸고, GitHub에 없는 실행별 원로그 링크 21개와 개인 위키 링크는 로컬 전용 참고 위치로 명시했다. 과거 기록에는 당시의 검증·미검증·승인 경계를 보존했다. 과거의 ‘미커밋·미업로드’ 설명은 그 작업 당시의 상태이며 이번 반영 여부는 GitHub의 커밋 이력으로 확인한다.

문서 목록:

- [case-source-investigation.md](case-source-investigation.md)
- [inquiry-portal-reflection.md](inquiry-portal-reflection.md)
- [inquiry-portal.md](inquiry-portal.md)
- [inquiry-workspace-review-hold.md](inquiry-workspace-review-hold.md)
- [intake-workspace-closeout.md](intake-workspace-closeout.md)
- [public-live-runtime.md](public-live-runtime.md)
- [related-inquiry-lookup.md](related-inquiry-lookup.md)
- [salesforce-auto-intake-live-trial.md](salesforce-auto-intake-live-trial.md)
- [salesforce-auto-intake.md](salesforce-auto-intake.md)
- [synthetic-operations-investigation.md](synthetic-operations-investigation.md)

## 이번에 직접 확인한 검사

- 마지막 업로드 전 구현 `41852b5`에 새 화면 검사를 적용하면 12개 중 3개 실패, 9개 통과였다. 일반 직원의 관리자 관제 접근 차단과 제한된 시연 준비 경로에서 실패함을 확인했다.
- 최신 수정본의 새 격리 복제본·새 build·가상 문의에서 `bash tools/voc-intake/verify-timesale-local.sh`를 실행했다. Java 21 엄격 컴파일, Java 검사 46묶음, Node 화면 검사 148개가 모두 통과했다. 실행 명령 묶음은 컴파일과 Node 실행을 포함해 48개이며 전부 종료 코드 0이다.
- 일반 직원의 준비 응답에서 원문·분석·초안·관리자 인증값을 제외하고, 승인·일괄 답변·상세 관제를 차단하는 검사를 포함한다. 권한 회수 뒤 읽기와 시연 준비 차단, 이전 회차 인증값 거부, 새 회차·100건 유입·기존 문의 보존도 검사했다.
- 최종 Git 소스와 검증 복제본의 입력 지문을 다시 대조했다. 선별 결과와 변경 파일 지문은 [검증 요약](../verification/github-upload-closeout-20261208.json)에 남겼다.

이는 지정된 자동 검사 묶음이며 저장소의 모든 검사를 실행했다는 뜻은 아니다. 별도 역사적 132건 자료가 필요한 실행기 두 개는 기존 검사 범위와 같이 이번 묶음에도 포함하지 않는다. 실제 AI·Slack 발송·Salesforce 접근·거래·브라우저 렌더링·운영 서버 교체는 이번 업로드 검사에서 수행하지 않았다. 이전 실제 AI·화면 검증은 해당 시점의 기존 요약을 따른다.

## 원본과 비공개 자료 보존

원래 작업 폴더와 최신 통합 작업본의 기존 파일 내용을 수정·삭제하지 않았다. 두 위치에서 각각 368개·469개 원본 파일의 SHA-256이 시작 시점과 같았다. 최신 통합 작업본의 Git 이력은 검토 도중 제품 커밋 `0879839`가 추가된 상태로 존중했으며 되돌리지 않았다. 업로드용 문서 정리와 검사는 새 복제본에서만 수행했다.

인증값·비밀번호·실행 승인 파일·개인 Slack 식별자·실행별 원로그·스크린샷·개인 위키 원문·로컬 라이브러리는 이번 추가 커밋에서 제외했다. 후보에서 검출한 토큰 형식 1건은 기존 업로드에도 있던 명시적 테스트용 가상 값으로 대조했다. 문서에서 실제 조직 식별자·계정 이메일·개인 PC 사용자 경로가 없는지도 검사했다.

이번 반영은 기존 비공개 저장소의 변경 제안 #10에 추가하는 업로드다. `main` 병합·저장소 공개 전환·배포는 포함하지 않는다. 남아 있는 이전 실험 작업본과 과거 시안은 로컬에서 보존하며 현재 기능의 최종 코드로 덮어쓰지 않는다.
