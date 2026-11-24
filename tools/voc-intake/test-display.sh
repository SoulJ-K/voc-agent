#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/"*.java "$TOOL_DIR/test/WorkflowTest.java" "$TOOL_DIR/test/ExecutionSafetyTest.java" "$TOOL_DIR/test/OrderResendTest.java" "$TOOL_DIR/test/VisibilityFollowupTest.java" "$TOOL_DIR/test/DisplayEvidenceTest.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" DisplayEvidenceTest "$@"
