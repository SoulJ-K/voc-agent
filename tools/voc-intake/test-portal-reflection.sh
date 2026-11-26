#!/usr/bin/env bash
# New scratch copies only. No filter mutation, install, live AI or real sf.
set -euo pipefail
: "${HERMES_HOME:?active profile required}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
case "$TOOL" in "$SCRATCH"/*) ;; *) printf '%s\n' '새 프로필 scratch 복제본에서만 시험합니다.' >&2; exit 1;; esac
: "${TMPDIR:?new scratch TMPDIR required}"
case "$(cd "$TMPDIR" && pwd -P)" in "$SCRATCH"/*) ;; *) exit 1;; esac
JAR="$TOOL/lib/gson-2.13.2.jar"; ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR"); [[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS"); [[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
BUILD="$(mktemp -d "$SCRATCH/portal-reflection-build.XXXXXX")"
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -sourcepath "$TOOL/src:$TOOL/test" -d "$BUILD" "$TOOL/test/InquiryPortalReflectionTest.java"
exec "$JDK/bin/java" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$TOOL/../.." && pwd)" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" InquiryPortalReflectionTest "$@"
