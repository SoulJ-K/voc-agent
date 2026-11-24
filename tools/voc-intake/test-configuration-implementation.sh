#!/usr/bin/env bash
# 활성 프로필 새 복제본·새 build 한정. 다운로드/AI/실 org/필터 수정 없음.
set -euo pipefail
CHECK_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
case "$CHECK_DIR" in
  "${HERMES_HOME:?활성 프로필 필요}/cache/scratch/"*) ;;
  *) printf '%s\n' '활성 프로필 새 scratch 복제본에서만 실행합니다.' >&2; exit 2 ;;
esac
for jar in gson-2.13.2.jar error_prone_annotations-2.41.0.jar; do
  [[ -f "$CHECK_DIR/lib/$jar" ]] || { printf '%s\n' '기존 고정 의존성 필요: 설치·다운로드하지 않습니다.' >&2; exit 2; }
done
source "$CHECK_DIR/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src:$TOOL_DIR/test" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/"*.java "$TOOL_DIR/test/"*.java
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" ConfigurationImplementationTest "$@"
