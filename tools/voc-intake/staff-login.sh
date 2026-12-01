#!/usr/bin/env bash
# Combine with codex/team-questions before launching a team workspace.
set -euo pipefail
tool="$(cd "$(dirname "$0")" && pwd -P)"
if [[ ! -f "$tool/src/TeamQuestions.java" ]] || { [[ $# != 1 ]] && [[ $# != 2 || ( "${1:-}" != "--resolution-notifications" && "${1:-}" != "--resolution-collaboration" ) ]]; }; then
  echo '부서 질문 소스와 결합한 폴더에서 합성 장부 경로 한 개를 지정해 주세요.' >&2
  exit 2
fi
jdk="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
build="$(mktemp -d "${HERMES_HOME:?}/cache/scratch/staff-build.XXXXXX")"
(cd "$tool/lib"
shasum -a 256 -c <<'HASH'
dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0  gson-2.13.2.jar
a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc  error_prone_annotations-2.41.0.jar
HASH
)
if [[ $# == 1 ]]; then
  for role in ORDER SHIPPING PAYMENT; do
    key="VOC_DEMO_${role}_PASSWORD"
    if [[ -z "${!key:-}" ]]; then
      read -r -s -p "$role 가상 계정 전용 비밀번호(12자 이상): " value
      echo >&2
      export "$key=$value"
    fi
  done
fi
cp="$tool/lib/gson-2.13.2.jar:$tool/lib/error_prone_annotations-2.41.0.jar"
"$jdk/bin/javac" --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$cp" -d "$build" "$tool"/src/*.java "$tool/staff-integration/StaffTeamApp.java"
exec "$jdk/bin/java" -Dvoc.tool.home="$tool" -cp "$build:$cp" StaffTeamApp "$@"
