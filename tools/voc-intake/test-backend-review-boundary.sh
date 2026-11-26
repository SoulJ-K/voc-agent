#!/usr/bin/env bash
# Focused safe entrypoints; no filter-changing helper or shared build.
set -euo pipefail
: "${HERMES_HOME:?active profile required}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
case "$TOOL" in "$SCRATCH"/*) ;; *) exit 1;; esac
export TMPDIR="${TMPDIR:-$SCRATCH}"
case "$(cd "$TMPDIR" && pwd -P)" in "$SCRATCH"|"$SCRATCH"/*) ;; *) exit 1;; esac
JDK=/opt/homebrew/opt/openjdk@21
JAR="$TOOL/lib/gson-2.13.2.jar"; ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR"); [[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS"); [[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
BUILD="$(mktemp -d "$SCRATCH/backend-review-build.XXXXXX")"
SOURCES=("$TOOL/src/"*.java)
TESTS=(); for name in WorkflowTest VocWorkflowTest ScreenReviewTest SalesforceConnectionTest SalesforceDiscoveryTest InquiryCatalogTest InquiryPortalTest InquiryDashboardTest BackendReviewBoundaryTest; do TESTS+=("$TOOL/test/$name.java"); done
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -sourcepath "$TOOL/src:$TOOL/test" -d "$BUILD" "${SOURCES[@]}" "${TESTS[@]}"
printf 'COMPILE_OK -Xlint:all -Werror build=%s\n' "$BUILD"
CLASS=BackendReviewBoundaryTest
if [[ "${1:-}" == dashboard ]]; then CLASS=InquiryDashboardTest; shift; fi
"$JDK/bin/java" --add-modules jdk.httpserver -Djava.io.tmpdir="$TMPDIR" -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$TOOL/../.." && pwd)" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" "$CLASS" "$@"
