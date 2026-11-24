#!/usr/bin/env bash
# 새 scratch build만 사용하며 설치·모델·org 호출 없음.
set -euo pipefail
: "${TMPDIR:?현재 프로필 scratch 안의 TMPDIR 필요}"
: "${HERMES_HOME:?현재 프로필 필요}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TEMP_ROOT="$(cd "$TMPDIR" && pwd -P)"
case "$TEMP_ROOT" in "$SCRATCH"/*) ;; *) printf '%s\n' '현재 HERMES_HOME/cache/scratch 하위 TMPDIR 필요' >&2; exit 1;; esac
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$TOOL/lib/gson-2.13.2.jar"
ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR")
[[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS")
[[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
if [[ -n "${JAVA_HOME:-}" ]]; then JAVA_BIN="$JAVA_HOME/bin/java"; JAVAC_BIN="$JAVA_HOME/bin/javac"
elif [[ -x /opt/homebrew/opt/openjdk@21/bin/javac ]]; then JAVA_BIN=/opt/homebrew/opt/openjdk@21/bin/java; JAVAC_BIN=/opt/homebrew/opt/openjdk@21/bin/javac
else JAVA_BIN="$(command -v java)"; JAVAC_BIN="$(command -v javac)"; fi
BUILD="$(mktemp -d "${TMPDIR%/}/inbox-test-build.XXXXXX")"
"$JAVAC_BIN" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$BUILD" "$TOOL/src/"*.java "$TOOL/test/WorkflowTest.java" "$TOOL/test/VocWorkflowTest.java" "$TOOL/test/ScreenReviewTest.java" "$TOOL/test/SalesforceConnectionTest.java" "$TOOL/test/VocInboxRunnerTest.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$TOOL/../.." && pwd)" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" VocInboxRunnerTest "$@"
