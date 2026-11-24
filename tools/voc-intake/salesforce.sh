#!/usr/bin/env bash
# 설치 없이 현재 프로필 scratch에서만 빌드한다.
set -euo pipefail
: "${HERMES_HOME:?현재 프로필 필요}" "${TMPDIR:?scratch TMPDIR 필요}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TEMP_ROOT="$(cd "$TMPDIR" && pwd -P)"
case "$TEMP_ROOT" in "$SCRATCH"/*) ;; *) printf '%s\n' '프로필 scratch 하위 TMPDIR 필요' >&2; exit 1;; esac
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$TOOL/lib/gson-2.13.2.jar"
ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
[[ -f "$JAR" && -f "$ANNOTATIONS" ]] || { printf '%s\n' '기존 의존성 필요. 설치하지 않음' >&2; exit 1; }
read -r digest unused < <(shasum -a 256 "$JAR")
[[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]]
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS")
[[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]]
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
[[ -x "$JDK/bin/javac" && -x "$JDK/bin/java" ]] || { printf '%s\n' '기존 JDK21 필요' >&2; exit 1; }
BUILD="$(mktemp -d "$TEMP_ROOT/sf-adapter-build.XXXXXX")"
ROOT="$(cd "$TOOL/../.." && pwd)"
# A 진입점과 참조된 core만 컴파일한다. 무관한 B 개발 소스를 glob으로 포함하지 않는다.
SOURCES=("$TOOL/src/SalesforceCli.java" "$TOOL/src/SalesforceCommentSource.java" "$TOOL/src/SalesforceWriteTransport.java")
MAIN=SalesforceCli
if [[ "${SF_ADAPTER_TEST:-0}" == 1 ]]; then
  SOURCES+=("$TOOL/test/WorkflowTest.java" "$TOOL/test/VocWorkflowTest.java" "$TOOL/test/ScreenReviewTest.java" "$TOOL/test/SalesforceConnectionTest.java" "$TOOL/test/SalesforceAdapterTest.java")
  MAIN=SalesforceAdapterTest
fi
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -sourcepath "$TOOL/src" -cp "$JAR:$ANNOTATIONS" -d "$BUILD" "${SOURCES[@]}"
exec "$JDK/bin/java" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" "$MAIN" "$@"
