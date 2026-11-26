#!/usr/bin/env bash
set -euo pipefail
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "${1:-}" != "browser-serve" ]]; then exec node "$TOOL/test/inquiry-permission-ui.test.cjs" "$@"; fi
shift
# Caller must use a fresh scratch copy and an explicit active-profile TMPDIR.
: "${TMPDIR:?new scratch TMPDIR required}"
for jar in "$TOOL/lib/gson-2.13.2.jar" "$TOOL/lib/error_prone_annotations-2.41.0.jar"; do
  [[ -f "$jar" ]] || { printf 'Missing existing dependency; no downloads allowed: %s\n' "$jar" >&2; exit 1; }
done
source "$TOOL/common.sh"
ROOT="$(cd "$TOOL/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL/src:$TOOL/test" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL/build" "$TOOL"/src/*.java "$TOOL/test/InquiryPermissionUiTest.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Djava.io.tmpdir="$TMPDIR" -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -Dvoc.tool.home="$TOOL" -cp "$TOOL/build:$CLASSPATH" InquiryPermissionUiTest "$@"
