#!/usr/bin/env bash
# 합성 HTTP 계약만 실행. 기존 build와 완료 증거에는 쓰지 않는다.
set -euo pipefail
: "${TMPDIR:?현재 프로필 scratch 안의 TMPDIR 필요}"
: "${HERMES_HOME:?현재 실행 프로필 HERMES_HOME 필요}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TEMP_ROOT="$(cd "$TMPDIR" && pwd -P)"
case "$TEMP_ROOT" in "$SCRATCH"/*) ;; *) printf '%s\n' '현재 HERMES_HOME/cache/scratch 하위 TMPDIR 필요' >&2; exit 1;; esac
TOOL_SOURCE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
for dependency in gson-2.13.2.jar error_prone_annotations-2.41.0.jar; do
  [[ -f "$TOOL_SOURCE/lib/$dependency" ]] || { printf '%s\n' '기존 의존성 없음. 설치/다운로드하지 않습니다.' >&2; exit 1; }
done
TOOL_DIR="$TOOL_SOURCE"
# common.sh의 mkdir/download 분기로 들어가지 않는다. 기존 고정 해시만 읽어 검사한다.
JAR="$TOOL_DIR/lib/gson-2.13.2.jar"
ANNOTATIONS="$TOOL_DIR/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR")
[[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || { printf '%s\n' 'Gson 해시 불일치' >&2; exit 1; }
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS")
[[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || { printf '%s\n' 'annotations 해시 불일치' >&2; exit 1; }
CLASSPATH="$JAR:$ANNOTATIONS"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA_BIN="$JAVA_HOME/bin/java"; JAVAC_BIN="$JAVA_HOME/bin/javac"
elif [[ -x /opt/homebrew/opt/openjdk@21/bin/javac ]]; then
  JAVA_BIN=/opt/homebrew/opt/openjdk@21/bin/java; JAVAC_BIN=/opt/homebrew/opt/openjdk@21/bin/javac
else
  JAVA_BIN="$(command -v java || true)"; JAVAC_BIN="$(command -v javac || true)"
fi
[[ -x "$JAVA_BIN" && -x "$JAVAC_BIN" ]] || { printf '%s\n' '기존 JDK 21 필요. 설치하지 않습니다.' >&2; exit 1; }
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
BUILD="$(mktemp -d "${TMPDIR%/}/sf-build.XXXXXX")"
"$JAVAC_BIN" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$CLASSPATH" -d "$BUILD" "$TOOL_DIR/src/"*.java "$TOOL_DIR/test/WorkflowTest.java" "$TOOL_DIR/test/VocWorkflowTest.java" "$TOOL_DIR/test/SalesforceConnectionTest.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -Dvoc.tool.home="$TOOL_DIR" -cp "$BUILD:$CLASSPATH" SalesforceConnectionTest "$@"
