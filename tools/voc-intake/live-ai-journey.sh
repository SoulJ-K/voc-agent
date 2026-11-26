#!/usr/bin/env bash
# Host-only synthetic fixture driver. No startup inference or real sf fallback.
set -euo pipefail
unset JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS
T="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
S="$(cd "${HERMES_HOME:?active profile required}/cache/scratch" && pwd -P)"
case "$T" in "$S"/*) ;; *) printf '%s\n' '새 프로필 scratch export에서만 실행합니다.' >&2; exit 1;; esac
case "$(cd "${TMPDIR:?new scratch required}" && pwd -P)" in "$S"/*) ;; *) exit 1;; esac
case "${1:-}" in test|prepare|serve|observe|correct-amount|correct-currency|revoke) ;; *) printf '%s\n' 'test | prepare payment|screen | serve journey.json [--review-ai-policy 고정정책] | observe journey.json | correct-amount|correct-currency|revoke journey.json' >&2; exit 1;; esac
(cd "$T/lib" && printf '%s\n' 'dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0  gson-2.13.2.jar' 'a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc  error_prone_annotations-2.41.0.jar' | shasum -a 256 -c - >&2)
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
BUILD="$(mktemp -d "$S/inquiry-live-ai-build.XXXXXX")"
CP="$T/lib/gson-2.13.2.jar:$T/lib/error_prone_annotations-2.41.0.jar"
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$CP" -sourcepath "$T/src:$T/test" -d "$BUILD" "$T/src/"*.java "$T/test/InquiryLiveAiTest.java" "$T/test/InquiryLiveAiFixture.java"
MAIN=InquiryLiveAiFixture
if [[ "$1" == test ]]; then MAIN=InquiryLiveAiTest; shift; fi
exec "$JDK/bin/java" --add-modules jdk.httpserver -Djava.io.tmpdir="$TMPDIR" -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$T/../.." && pwd)" -Dvoc.tool.home="$T" -cp "$BUILD:$CP" "$MAIN" "$@"
