#!/usr/bin/env bash
set -euo pipefail
T="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
S="$(cd "${HERMES_HOME:?}/cache/scratch" && pwd -P)"
case "$T" in "$S"/*) ;; *) exit 1;; esac
case "$(cd "${TMPDIR:?}" && pwd -P)" in "$S"/*) ;; *) exit 1;; esac
(cd "$T/lib" && printf '%s\n' 'dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0  gson-2.13.2.jar' 'a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc  error_prone_annotations-2.41.0.jar' | shasum -a 256 -c -)
source "$T/common.sh"
"$JAVAC_BIN" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$CLASSPATH" -sourcepath "$T/src:$T/test" -d "$T/build" "$T/test/InquiryHumanResponseIntegrationTest.java" "$T/test/MultiDepartmentTest.java"
"$JAVA_BIN" --add-modules jdk.httpserver -Djava.io.tmpdir="$TMPDIR" -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$T/../.." && pwd)" -Dvoc.tool.home="$T" -cp "$T/build:$CLASSPATH" InquiryHumanResponseIntegrationTest "$@"
if [[ $# -eq 0 ]]; then
  "$JAVA_BIN" --add-modules jdk.httpserver -Djava.io.tmpdir="$TMPDIR" -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$T/../.." && pwd)" -Dvoc.tool.home="$T" -cp "$T/build:$CLASSPATH" MultiDepartmentTest
  node "$T/test/inquiry-permission-ui.test.cjs" departmentDetail "$TMPDIR/multi-detail.json"
  node "$T/test/inquiry-permission-ui.test.cjs" humanHttpPayload "$TMPDIR/human-detail-partial-view.json"
fi
