#!/usr/bin/env bash
# 새 복제본에서만 실행. AI/외부 org/완료 사례 재실행 없음.
set -euo pipefail
CHECK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
case "$CHECK_DIR" in
  "${HERMES_HOME:?활성 프로필 HERMES_HOME 필요}/cache/scratch/"*) ;;
  *) printf '%s\n' '활성 프로필의 새 scratch 복제본에서만 실행합니다.' >&2; exit 2 ;;
esac
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src:$TOOL_DIR/test" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/"*.java "$TOOL_DIR/test/"*.java
if [[ "${1:-}" == "--regression" ]]; then
  for test in DisplayEvidenceTest InquirySummaryTest ScreenReviewTest VocWorkflowTest; do
    "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" "$test"
  done
  exit 0
fi
if [[ $# -eq 0 ]]; then
  for mode in origin alias bytes boundaries legacy ui; do
    "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" ConfigurationProvenanceTest "$mode"
  done
  exit 0
fi
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" ConfigurationProvenanceTest "$@"
