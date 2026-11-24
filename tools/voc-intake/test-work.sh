#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
ROOT="$(cd "$TOOL_DIR/../.." && pwd)"
"$JAVAC_BIN" -sourcepath "$TOOL_DIR/src" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/VocIntake.java" "$TOOL_DIR/src/WorkLedger.java" "$TOOL_DIR/test/WorkLedgerTest.java"
exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -Dvoc.root="$ROOT" -cp "$TOOL_DIR/build:$CLASSPATH" WorkLedgerTest "$@"
