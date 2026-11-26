#!/usr/bin/env bash
# G1 only: offline, fresh active-profile scratch copy, no common.sh downloads.
set -euo pipefail
: "${HERMES_HOME:?active profile required}" "${TMPDIR:?fresh scratch TMPDIR required}"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
case "$TOOL" in "$SCRATCH"/*) ;; *) exit 1;; esac
case "$(cd "$TMPDIR" && pwd -P)" in "$SCRATCH"/*) ;; *) exit 1;; esac
for spec in 'gson-2.13.2.jar dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0' 'error_prone_annotations-2.41.0.jar a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc'; do
  read -r name expected <<< "$spec"
  [[ -f "$TOOL/lib/$name" && ! -L "$TOOL/lib/$name" ]] || exit 1
  read -r digest unused < <(shasum -a 256 "$TOOL/lib/$name"); [[ "$digest" == "$expected" ]] || exit 1
done
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
BUILD="$(mktemp -d "$SCRATCH/closeout-crm-build.XXXXXX")"
CP="$TOOL/lib/gson-2.13.2.jar:$TOOL/lib/error_prone_annotations-2.41.0.jar"
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -encoding UTF-8 -Xlint:all -Werror -cp "$CP" -sourcepath "$TOOL/src:$TOOL/test" -d "$BUILD" "$TOOL/test/InquiryCloseoutCrmTest.java"
exec "$JDK/bin/java" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$TOOL/../.." && pwd)" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$CP" InquiryCloseoutCrmTest "$@"
