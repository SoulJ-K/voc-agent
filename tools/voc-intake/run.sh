#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
"$JAVAC_BIN" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/VocIntake.java"
exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -Dvoc.tool.home="$TOOL_DIR" -cp "$TOOL_DIR/build:$CLASSPATH" VocIntake "$@"
