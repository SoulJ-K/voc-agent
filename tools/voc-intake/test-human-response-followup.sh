#!/usr/bin/env bash
# 명시 합성 transport만 사용. 고정 JAR 사전 검사, 다운로드·실제 Hermes 없음.
set -euo pipefail
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
: "${HERMES_HOME:?활성 프로필 필요}"
export TMPDIR="$HERMES_HOME/cache/scratch"
mkdir -p "$TMPDIR"
for entry in 'gson-2.13.2.jar dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0' 'error_prone_annotations-2.41.0.jar a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc'; do
  read -r jar expected <<< "$entry"
  [[ -f "$TOOL/lib/$jar" ]] || { printf '제공된 JAR 부재: %s\n' "$jar" >&2; exit 1; }
  read -r actual unused < <(shasum -a 256 "$TOOL/lib/$jar")
  [[ "$actual" == "$expected" ]] || { printf 'JAR 지문 불일치\n' >&2; exit 1; }
done
source "$TOOL/common.sh"
ROOT="$(cd "$TOOL/../.." && pwd)"
BUILD="$(mktemp -d "$TMPDIR/human-response-build.XXXXXX")"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL/src" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$BUILD" "$TOOL/src/"*.java "$TOOL/test/WorkflowTest.java" "$TOOL/test/VocWorkflowTest.java" "$TOOL/test/HumanReviewTest.java" "$TOOL/test/HumanResponseFollowupTest.java"
"$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$BUILD:$CLASSPATH" HumanResponseFollowupTest "$@"
printf 'PASS human-response-followup.wrapper-complete\n'
