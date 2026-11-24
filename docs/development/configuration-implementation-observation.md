# 조사 당시 조건 재평가 구현 관측

> 문서 범위: 이 문서는 해당 부품의 계약·단계별 개발 기록입니다. 본문의 “현재”, 미지원 설명과 검사 결과는 각 기록 시점에 한정합니다. 이후 지정 문의의 Salesforce 수신·화면 응답·동일 문의 반영 제한 시험은 [저장소 안내](../../README.md)의 현황과 구분해 읽습니다. 새 문의 자동 발견·접수 전체 연결과 운영 완료를 입증한 문서는 아닙니다.

## 확인한 것과 확인하지 않은 것

새 합성 화면 조사에서 **조사 당시 조건 재평가 구현**을 설정 상세에 연결한다. `SyntheticDisplayService`의 기존 조건 평가가 실행되는 동안 `StackWalker(RETAIN_CLASS_REFERENCE)`로 실제 `Class` 참조를 대조한 프레임의 클래스·메서드·JVM descriptor를 얻는다. 해당 호출이 산출한 주문 일치/점포 일치/상태 포함/최종 포함 결과의 지문과 함께 저장한다. 표시 위치를 소스 문자열에서 만들어내지 않는다.

이 관측은 **최초 조회 결과를 생성한 당시의 코드 관측이 아니다.** initialize의 최초 평가에는 채집을 요청하지 않는다. 새 조사 GET에서 당시 저장된 모델·조건을 기존 평가 메서드로 다시 평가한 실행만 확인한다. 별도 조회 프로그램, 빌드 manifest, 플랫폼 전환은 도입하지 않는다.

`debug_file`/`debug_line`은 있으면 **실행 클래스 디버그 메타정보**다. 절대 소스 경로·소스 버전·실제로 로드된 클래스 바이트 지문·운영 코드·외부 기업 구현은 미확인이다. 현재 디스크 `.java` 또는 `.class` 리소스를 로드된 바이트로 가정하거나 읽지 않는다. 기존 `code_location`도 미확인을 유지한다.

## 새 출처와 순수 검증

- 합성 상태 schema_version 2와 기존 응답 계약은 유지한다. 새 `configuration_origin.schema_version=2`만 `implementation_observation`(자체 schema_version 1, 명시적 재평가 범위)을 가진다. 프레임 채집 불가이면 JSON null이며 구현 미확인을 표시한다.
- 기존 상태 v1/기존 상태 v2 + 출처 v1/출처 없는 옛 기록은 변경하지 않는다. 새 관측을 소급 생성하지 않는다. 미지원 출처/관측 버전·필수 필드 누락·메서드/descriptor 변조는 거부 또는 화면 미확인으로 처리한다.
- `evaluation(model,query)`와 `usage(state)`는 순수 조건 재검증이다. 선택적 관측 인자가 있는 동일 평가 구현에서만 채집한다. 저장 report 재검증과 InquirySummary 열람은 관측 인자를 넘기지 않으며 새로운 StackWalker 채집을 하지 않는다.
- 저장 관측의 지원 메서드/descriptor를 검사하는 문자열은 **기록 계약 검증 기준**이지 실행 관측을 만들어내는 값이 아니다. 저장된 파일명/행을 현재 소스·프레임과 비교하지 않는다. 현재 소스 삭제·행 이동으로 과거 유효 기록을 무효화하지 않는다.
- 기존 ConfigurationProvenance의 instance/target/query/backend anchor/설정 바이트 SHA/상태 버전 결속, DisplayInvestigation의 원래 문의·접수·정책·현재 권한·잠금 재검사와 report ID 결속을 그대로 재사용한다. DisplayInvestigation 소스 변경은 필요하지 않았다.
- report ID는 관측을 포함한 출처 전체에 결속된다. 이는 기존 로컬 무결성 검사다. 임의 쓰기 권한자가 report ID까지 전부 재생성하는 공격을 막는 서명이나 빌드 출처 보장은 아니다.

## 화면과 시험 경계

기존 C3 설정 펼침에 재평가 구현/디버그 메타정보/소스 버전 행만 추가한다. 원문·상태·검토 버튼·CSP·textContent·기존 좁은 화면 overflow-wrap은 유지한다. 화면 생성/반복 읽기에서 파일 지문 및 원본 GET 횟수 불변을 확인했다. 실제 브라우저/HTTP GET 동작 확인은 호스트의 새 fixture 검증으로 남긴다.

신규 `test-configuration-implementation.sh`는 활성 프로필의 새 scratch 복제본에서만 실행하며 기존 고정 jar가 없으면 다운로드하지 않고 중단한다. 엄격 전체 Java 컴파일과 관측/변조/fallback/옛 계약/현재 소스 삭제/새 읽기 전용 HTML fixture 검사를 수행한다. `--regression`은 기존 시험 메서드 중 필터 수정 helper를 실행하지 않는 부분만 재사용한다. 승인 시간초과가 난 필터 수정 helper 및 동일 효과의 수정 경로를 재시도하지 않는다. 따라서 전체 회귀 완료 주장이 아니다.

실제 assertion RED→GREEN, 원출력, 최종 지문, 새 fixture 위치는 검증 기록 (로컬 보관·Git 공유 제외: `docs/verification/configuration-implementation-001/README.md`)과 `frozen-results.json`에 남긴다. 호스트 새 전체 통합 검사(거절된 수정 경로는 계속 제외/별도 판단), 브라우저 375px/펼침/반복 GET·검토 동작 및 독립 검토 후 최종 마감한다.

> 공유 범위: `docs/verification/`의 원본과 비공개 개발 문서는 로컬 보관 자료입니다. 해당 경로·명령은 과거 실행 설명일 수 있으며 새 복제본에서 바로 실행할 수 있는 안내가 아닙니다. 완료 폴더에 대한 serve·report·재운전으로 시험을 반복하지 말고, 승인된 새 scratch 환경만 사용합니다.
