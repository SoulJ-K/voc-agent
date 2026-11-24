#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src:$TOOL_DIR/test" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/test/InquiryReflectionTest.java"
"$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -Dvoc.tool.home="$TOOL_DIR" -cp "$TOOL_DIR/build:$CLASSPATH" InquiryReflectionTest "$@"
if [[ $# -eq 0 ]]; then
  node "$TOOL_DIR/test/InquirySubmissionTest.cjs" "$ROOT"
fi
