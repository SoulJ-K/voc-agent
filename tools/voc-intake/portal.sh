#!/usr/bin/env bash
# Local stored-inquiry entrance. Optional host-bound result reflection.
set -euo pipefail
if [[ "${1:-}" == --help ]]; then
  printf '%s\n' '사용법: bash tools/voc-intake/portal.sh --registry 신뢰된_discovery_장부 [--reviewer 합성검토자] [--reflection-settings 호스트_CRM연결설정.json] [--review-ai-policy 호스트_AI재개승인.json]' '가상 패션 문의: --synthetic-resolution 현재_프로필_scratch_범위 --team-account 가상_계정 (별도 가상 시스템에만 기록)' '자동 접수: --synthetic-resolution 시험_범위 --team-account crm-auto-intake (voc의 FASHION-AUTO/VOC/DEMO 표시 신규 문의를 약 20초마다 조회. 재시작 시 같은 범위 폴더 사용)' '팀 협업 화면: --registry 장부 --team-account order|shipping|payment (별도 가상 계정으로 시작)' '기본 읽기 전용·AI 미연결. --review-ai-policy는 새 가상 문의·현재 프로필·유한 시각·중지·별도 재개 한도 최대 3회를 고정합니다. 필수 원본 검증 뒤 조사만 재개하며 startup/조회/초안/인수/질문/중복은 AI를 호출하지 않습니다.' '호스트의 합성 신원 선택은 직원 인증이 아닙니다.' 'CRM 연결은 reviewer와 기존 단일 Case execution policy를 호스트가 명시한 문의만 허용합니다.' '목록/열기/질문/인수/중복은 CRM 송신을 시작하지 않습니다. 새 결과보고의 기존 검증 뒤 같은 Case 반영·readback만 연결합니다.' '고객 발송·종결·수신/업무 재실행은 제공하지 않습니다. Ctrl+C로 작업함과 여기서 연 상세 서버를 함께 종료합니다.'
  exit 0
fi
: "${HERMES_HOME:?active profile required}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
JAR="$TOOL/lib/gson-2.13.2.jar"; ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR"); [[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS"); [[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
BUILD="$(mktemp -d "$SCRATCH/portal-build.XXXXXX")"
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$BUILD" "$TOOL/src/"*.java
exec "$JDK/bin/java" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" InquiryPortal "$@"
