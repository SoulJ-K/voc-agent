#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
"$JAVAC_BIN" -sourcepath "$TOOL_DIR/src" --add-modules jdk.httpserver -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/VocIntake.java" "$TOOL_DIR/src/WorkLedger.java" "$TOOL_DIR/src/OriginApi.java" "$TOOL_DIR/src/QueryProbe.java"
exec "$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.tool.home="$TOOL_DIR" -cp "$TOOL_DIR/build:$CLASSPATH" QueryProbe "$@"
