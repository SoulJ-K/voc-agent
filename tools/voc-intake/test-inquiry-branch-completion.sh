#!/usr/bin/env bash
# 5번 한정: 합성 transport + 실제 로컬 HTTP/장부. 설치/실제 AI/CRM 없음.
set -euo pipefail
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$TOOL/../.." && pwd)"
PROFILE="${HERMES_HOME:?활성 프로필 필요}"
[[ "${HERMES_HOME:-}" == "$PROFILE" ]] || { printf '%s\n' '활성 프로필 불일치' >&2; exit 1; }
export TMPDIR="$PROFILE/cache/scratch"
[[ -d "$TMPDIR" ]] || exit 1
check_jar() {
  local actual unused
  [[ -f "$TOOL/lib/$1" ]] || { printf '고정 JAR 누락: %s (다운로드 안 함)\n' "$1" >&2; exit 1; }
  read -r actual unused < <(shasum -a 256 "$TOOL/lib/$1")
  [[ "$actual" == "$2" ]] || { printf '%s\n' '고정 JAR SHA 불일치' >&2; exit 1; }
}
check_jar gson-2.13.2.jar dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0
check_jar error_prone_annotations-2.41.0.jar a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc
RUN="$(mktemp -d "$TMPDIR/inquiry-branch-completion.XXXXXX")"
COPY="$RUN/project"
printf 'ARTIFACT_DIR=%s\n' "$RUN"
mkdir -p "$COPY/tools/voc-intake/lib" "$COPY/tools/voc-intake/test/fixtures/intake-runner-001" "$COPY/data/connection-check"
cp -R "$TOOL/src" "$COPY/tools/voc-intake/src"
cp "$TOOL/lib/gson-2.13.2.jar" "$TOOL/lib/error_prone_annotations-2.41.0.jar" "$COPY/tools/voc-intake/lib/"
cp "$TOOL/common.sh" "$TOOL/test-workflow.sh" "$TOOL/"*prompt.txt "$COPY/tools/voc-intake/"
cp "$TOOL/test/WorkflowTest.java" "$TOOL/test/VocWorkflowTest.java" "$TOOL/test/InquiryBranchCompletionTest.java" "$COPY/tools/voc-intake/test/"
cp -R "$TOOL/test/fixtures/intake-runner-001/live-run-1" "$COPY/tools/voc-intake/test/fixtures/intake-runner-001/"
cp -R "$ROOT/data/connection-check/intake-only" "$COPY/data/connection-check/intake-only"
cp "${BASH_SOURCE[0]}" "$RUN/entrypoint.sh"
(cd "$ROOT"; git branch --show-current; git rev-parse HEAD; git status --short; git remote -v) > "$RUN/git-before.txt"
(cd "$COPY"; shasum -a 256 tools/voc-intake/src/*.java tools/voc-intake/test/*.java tools/voc-intake/test/fixtures/intake-runner-001/live-run-1/*.json tools/voc-intake/*.sh tools/voc-intake/*prompt.txt tools/voc-intake/lib/*.jar data/connection-check/intake-only/*.json) > "$RUN/inputs-and-sources.sha256"
# common.sh는 복제본의 이미 검증한 두 JAR만 읽는다. 누락 시 위에서 실패한다.
source "$COPY/tools/voc-intake/common.sh"
set +e
"$JAVAC_BIN" --add-modules jdk.httpserver -sourcepath "$TOOL_DIR/src" -Xlint:all -Werror --release 21 -encoding UTF-8 -cp "$CLASSPATH" -d "$TOOL_DIR/build" "$TOOL_DIR/src/VocWorkflow.java" "$TOOL_DIR/test/WorkflowTest.java" "$TOOL_DIR/test/InquiryBranchCompletionTest.java" > "$RUN/compile.txt" 2>&1
code=$?
printf '%s\n' "$code" > "$RUN/compile.exit"
cat_output() { while IFS= read -r line || [[ -n "$line" ]]; do printf '%s\n' "$line"; done < "$1"; }
cat_output "$RUN/compile.txt"
[[ "$code" == 0 ]] || exit "$code"
"$JAVA_BIN" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$COPY" -Dvoc.branch.artifacts="$RUN/cases" -cp "$TOOL_DIR/build:$CLASSPATH" InquiryBranchCompletionTest > "$RUN/branches.txt" 2>&1
code=$?
printf '%s\n' "$code" > "$RUN/branches.exit"
cat_output "$RUN/branches.txt"
# 영향 wrapper 전체. test-workflow.sh → VocWorkflowTest.main; 후속 Node/helper 없음.
# ScreenReviewTest/humanFix/필터 변경/초안·종결 통합 시험을 실행하지 않는다.
bash "$COPY/tools/voc-intake/test-workflow.sh" > "$RUN/workflow-wrapper.txt" 2>&1
impact=$?
printf '%s\n' "$impact" > "$RUN/workflow-wrapper.exit"
cat_output "$RUN/workflow-wrapper.txt"
(cd "$COPY"; shasum -a 256 -c "$RUN/inputs-and-sources.sha256") > "$RUN/input-preservation.txt" 2>&1
preserved=$?
printf '%s\n' "$preserved" > "$RUN/input-preservation.exit"
set -e
printf 'BRANCH_EXIT=%s\nWORKFLOW_WRAPPER_EXIT=%s\nINPUT_PRESERVATION_EXIT=%s\nARTIFACT_DIR=%s\n' "$code" "$impact" "$preserved" "$RUN"
[[ "$code" == 0 && "$impact" == 0 && "$preserved" == 0 ]]
