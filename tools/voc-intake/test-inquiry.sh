#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/"*.java "$TOOL_DIR/test/WorkflowTest.java" "$TOOL_DIR/test/VocWorkflowTest.java" "$TOOL_DIR/test/ScreenReviewTest.java" "$TOOL_DIR/test/InquirySummaryTest.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -Dvoc.tool.home="$TOOL_DIR" -cp "$TOOL_DIR/build:$CLASSPATH" InquirySummaryTest "$@"
