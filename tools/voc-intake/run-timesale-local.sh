#!/usr/bin/env bash
# New isolated local copy. Live AI reads synthetic data; no real transaction or CRM writes.
set -euo pipefail
MODE=--live
MODE_SELECTED=false
PRESENTATION=false
SLACK_SELF=false
AI_PROFILE=fast
usage(){ printf '%s\n' '사용: run-timesale-local.sh [--live|--synthetic] [--presentation] [--slack-self] [--ai-profile=legacy|fast]'; }
for argument in "$@"; do
    case "$argument" in
        --live|--synthetic)
            [[ "$MODE_SELECTED" == false ]] || { usage >&2; exit 2; }
            MODE="$argument"; MODE_SELECTED=true;;
        --presentation) PRESENTATION=true;;
        --slack-self) SLACK_SELF=true;;
        --ai-profile=legacy|--ai-profile=fast) AI_PROFILE="${argument#--ai-profile=}";;
        --help) usage; exit 0;;
        *) usage >&2; exit 2;;
    esac
done
LIVE=true; [[ "$MODE" != --synthetic ]] || LIVE=false
if [[ "$SLACK_SELF" == true ]]; then
    [[ "${VOC_TIMESALE_SLACK_BOT_TOKEN:-}" =~ ^xoxb-[A-Za-z0-9-]+$ ]] || { printf '%s\n' '자기 알림용 Slack 인증 설정이 필요합니다.' >&2; exit 2; }
    [[ "${VOC_TIMESALE_SLACK_SELF_RECIPIENT:-}" =~ ^[UW][A-Z0-9]{8,30}$ ]] || { printf '%s\n' '승인된 본인 Slack 수신자 설정이 필요합니다.' >&2; exit 2; }
    [[ -n "${VOC_TIMESALE_SLACK_POLICY_FILE:-}" && -f "$VOC_TIMESALE_SLACK_POLICY_FILE" && ! -L "$VOC_TIMESALE_SLACK_POLICY_FILE" ]] || { printf '%s\n' '기간과 단일 실행 범위를 지정한 Slack 승인 정책이 필요합니다.' >&2; exit 2; }
fi
: "${HERMES_HOME:?새 시험 자료를 둘 활성 프로필 경로가 필요합니다}"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO="$(cd "$TOOL/../.." && pwd -P)"
mkdir -p "$HERMES_HOME/cache/scratch"
RUN="$(mktemp -d "$HERMES_HOME/cache/scratch/voc-timesale-local.XXXXXX")"
mkdir -p "$RUN/tools" "$RUN/docs/design" "$RUN/build"
cp -R "$TOOL" "$RUN/tools/voc-intake"
cp -R "$REPO/docs/design/voc-console-baseline" "$RUN/docs/design/"
JAR="$RUN/tools/voc-intake/lib/gson-2.13.2.jar"
ANNOTATIONS="$RUN/tools/voc-intake/lib/error_prone_annotations-2.41.0.jar"
[[ "$(shasum -a 256 "$JAR" | cut -d ' ' -f 1)" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]]
[[ "$(shasum -a 256 "$ANNOTATIONS" | cut -d ' ' -f 1)" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]]
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
"$JDK/bin/javac" --release 21 --add-modules jdk.httpserver -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$RUN/build" "$RUN/tools/voc-intake/src/"*.java "$RUN/tools/voc-intake/test/"*.java
printf '격리 실행 복제본: %s\n' "$RUN"
exec "$JDK/bin/java" --add-modules jdk.httpserver "-Dvoc.timesale.live=$LIVE" "-Dvoc.timesale.presentation=$PRESENTATION" "-Dvoc.timesale.slack-self=$SLACK_SELF" "-Dvoc.timesale.ai.profile=$AI_PROFILE" -Dvoc.model.transport=app-server -Dvoc.root="$RUN" -cp "$RUN/build:$JAR:$ANNOTATIONS" TimesalePreview "$RUN/preview-urls.json" "$RUN/tools/voc-intake"
