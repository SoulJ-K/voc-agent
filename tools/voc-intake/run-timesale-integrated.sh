#!/usr/bin/env bash
# Copy the existing local workspace; Salesforce writes require a scoped single-run or replay approval.
set -euo pipefail
MODE=--live
SOURCE_RUNTIME=
SLACK_SELF=false
REPLAY=false
SALESFORCE_SOURCE=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --source-runtime) [[ $# -ge 2 ]] || exit 2; SOURCE_RUNTIME="$2"; shift 2;;
        --live|--synthetic) MODE="$1"; shift;;
        --slack-self) SLACK_SELF=true; shift;;
        --replay) REPLAY=true; shift;;
        --salesforce-source) SALESFORCE_SOURCE=true; REPLAY=true; shift;;
        *) printf '%s\n' '사용: run-timesale-integrated.sh --source-runtime <기존 자료> [--live|--synthetic] [--slack-self] [--replay] [--salesforce-source]' >&2; exit 2;;
    esac
done
: "${HERMES_HOME:?활성 프로필 경로 필요}"
[[ -n "$SOURCE_RUNTIME" && -d "$SOURCE_RUNTIME" && ! -L "$SOURCE_RUNTIME" ]] || { printf '%s\n' '복제할 기존 운영실 자료가 필요합니다.' >&2; exit 2; }
LIVE=true; [[ "$MODE" != --synthetic ]] || LIVE=false
if [[ "$LIVE" == true ]]; then : "${VOC_APPROVED_ORG_ID:?승인된 Salesforce 개발 조직의 조회 설정 필요}"; fi
if [[ "$SALESFORCE_SOURCE" == true ]]; then
    [[ "$LIVE" == true ]] || exit 2
    if [[ -n "${VOC_TIMESALE_SALESFORCE_REPLAY_POLICY_FILE:-}" ]]; then
        [[ -z "${VOC_TIMESALE_SALESFORCE_POLICY_FILE:-}" && -f "$VOC_TIMESALE_SALESFORCE_REPLAY_POLICY_FILE" && ! -L "$VOC_TIMESALE_SALESFORCE_REPLAY_POLICY_FILE" ]] || exit 2
    else
        [[ -n "${VOC_TIMESALE_SALESFORCE_POLICY_FILE:-}" && -f "$VOC_TIMESALE_SALESFORCE_POLICY_FILE" && ! -L "$VOC_TIMESALE_SALESFORCE_POLICY_FILE" ]] || { printf '%s\n' '실제 AI 모드와 할인 문의 100건의 Salesforce 승인 파일이 필요합니다.' >&2; exit 2; }
    fi
fi
if [[ "$SLACK_SELF" == true ]]; then
    [[ "${VOC_TIMESALE_SLACK_BOT_TOKEN:-}" =~ ^xoxb-[A-Za-z0-9-]+$ ]] || exit 2
    [[ "${VOC_TIMESALE_SLACK_SELF_RECIPIENT:-}" =~ ^[UW][A-Z0-9]{8,30}$ ]] || exit 2
    if [[ "$REPLAY" == true ]]; then
        [[ -z "${VOC_TIMESALE_SLACK_POLICY_FILE:-}" && -n "${VOC_TIMESALE_SLACK_REPLAY_POLICY_FILE:-}" && -f "$VOC_TIMESALE_SLACK_REPLAY_POLICY_FILE" && ! -L "$VOC_TIMESALE_SLACK_REPLAY_POLICY_FILE" ]] || exit 2
    else
        [[ -z "${VOC_TIMESALE_SLACK_REPLAY_POLICY_FILE:-}" && -n "${VOC_TIMESALE_SLACK_POLICY_FILE:-}" && -f "$VOC_TIMESALE_SLACK_POLICY_FILE" && ! -L "$VOC_TIMESALE_SLACK_POLICY_FILE" ]] || exit 2
    fi
fi
umask 077
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO="$(cd "$TOOL/../.." && pwd -P)"
RUN="$(mktemp -d "$HERMES_HOME/cache/scratch/voc-timesale-integrated.XXXXXX")"
mkdir -p "$RUN/tools" "$RUN/docs/design" "$RUN/build" "$RUN/data"
cp -R "$TOOL" "$RUN/tools/voc-intake"
cp -R "$REPO/docs/design/voc-console-baseline" "$RUN/docs/design/"
python3 - "$SOURCE_RUNTIME" "$RUN/data" "$RUN/source-preservation.json" <<'PY'
import hashlib,json,pathlib,shutil,sys
source=pathlib.Path(sys.argv[1]).absolute();target=pathlib.Path(sys.argv[2]);manifest=pathlib.Path(sys.argv[3])
assert source.is_dir() and not source.is_symlink()
assert (source/'cases').is_dir() and (source/'collaboration-staff.json').is_file()
assert not (source/'stop').exists() and not (source/'timesale-state.json').exists(),'사용 중지 또는 이전 행사 자료는 재사용하지 않습니다.'
files=sorted(p for p in source.rglob('*') if p.is_file())
assert not any(p.is_symlink() for p in source.rglob('*')),'링크가 있는 원본은 복제하지 않습니다.'
assert sum(p.stat().st_size for p in files)<=1024*1024*1024,'자료 크기 확인 필요'
hashes={str(p.relative_to(source)):hashlib.sha256(p.read_bytes()).hexdigest() for p in files}
for p in files:
    output=target/p.relative_to(source);output.parent.mkdir(parents=True,exist_ok=True);shutil.copy2(p,output);output.chmod(0o600)
assert all(hashlib.sha256((source/f).read_bytes()).hexdigest()==h and hashlib.sha256((target/f).read_bytes()).hexdigest()==h for f,h in hashes.items()),'복제 중 원본이 변경되어 시작을 보류합니다.'
assert {str(p.relative_to(source)) for p in source.rglob('*') if p.is_file()}==set(hashes),'복제 중 원본 목록이 변경됐습니다.'
manifest.write_text(json.dumps({'source':str(source),'copied_files':len(hashes),'source_sha256':hashes},ensure_ascii=False,indent=2)+'\n')
PY
JAR="$RUN/tools/voc-intake/lib/gson-2.13.2.jar"
ANNOTATIONS="$RUN/tools/voc-intake/lib/error_prone_annotations-2.41.0.jar"
[[ "$(shasum -a 256 "$JAR" | cut -d ' ' -f 1)" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]]
[[ "$(shasum -a 256 "$ANNOTATIONS" | cut -d ' ' -f 1)" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]]
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
"$JDK/bin/javac" --release 21 --add-modules jdk.httpserver -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$RUN/build" "$RUN/tools/voc-intake/src/"*.java "$RUN/tools/voc-intake/test/"*.java
printf '통합 실행 복제본: %s\n' "$RUN"
exec "$JDK/bin/java" --add-modules jdk.httpserver "-Dvoc.timesale.live=$LIVE" "-Dvoc.timesale.replay=$REPLAY" "-Dvoc.timesale.salesforce-source=$SALESFORCE_SOURCE" "-Dvoc.timesale.slack-self=$SLACK_SELF" -Dvoc.timesale.ai.profile=fast -Dvoc.portal.salesforce=false "-Dvoc.console.salesforce-catalog=$LIVE" -Dvoc.model.transport=app-server -Dvoc.root="$RUN" -cp "$RUN/build:$JAR:$ANNOTATIONS" TimesaleIntegratedRuntime "$RUN/data" "$RUN/preview-urls.json" "$RUN/tools/voc-intake"
