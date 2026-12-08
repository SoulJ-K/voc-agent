#!/usr/bin/env bash
# --salesforce requires a host-issued synthetic intake policy; never silently falls back.
set -euo pipefail
SALESFORCE_ENABLED=false
CATALOG_ENABLED="${VOC_CONSOLE_SALESFORCE_CATALOG:-false}"
[[ "$CATALOG_ENABLED" == true || "$CATALOG_ENABLED" == false ]] || { printf '%s\n' '전체 목록 조회 설정은 true 또는 false만 허용합니다.' >&2; exit 2; }
if [[ "$CATALOG_ENABLED" == true ]]; then
    : "${VOC_APPROVED_ORG_ID:?전체 목록의 승인 개발 조직 설정 필요}"
fi
if [[ "${1:-}" == --fixed && "${2:-}" == --salesforce && $# -eq 2 ]]; then
    SALESFORCE_ENABLED=true
    set -- --fixed
fi
[[ "${1:-}" == --live || "${1:-}" == --synthetic || "${1:-}" == --fixed ]] || { printf '%s\n' '사용: HERMES_HOME=<활성 프로필> bash run-console-connected.sh --synthetic|--live|--fixed [진행 중 시험 자료 경로]; Salesforce 연결: --fixed --salesforce'; exit 2; }
: "${HERMES_HOME:?활성 프로필 경로 필요}"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ROOT="$(cd "$TOOL/../.." && pwd -P)"
SCRATCH="$HERMES_HOME/cache/scratch"
PORT_OPTIONS=(-Dvoc.console.port="${VOC_CONSOLE_PORT:-48765}")
if [[ "$1" == --fixed ]]; then
    FIXED_DATA="$SCRATCH/voc-fixed-preview-data"
    [[ "${2:-}" == '' ]] || { printf '%s\n' '--fixed는 고정 자료 폴더를 사용합니다.' >&2; exit 2; }
    [[ -d "$FIXED_DATA" && ! -L "$FIXED_DATA" ]] || { printf '%s\n' "고정 가상 자료 폴더가 필요합니다: $FIXED_DATA" >&2; exit 2; }
    if [[ "$SALESFORCE_ENABLED" == true ]]; then
        [[ -f "$FIXED_DATA/salesforce-portal-policy.json" && ! -L "$FIXED_DATA/salesforce-portal-policy.json" ]] || {
            printf '%s\n' '가상 문의의 Salesforce 저장·조회 승인 설정이 필요합니다.' >&2; exit 2;
        }
    fi
    set -- --fixed "$FIXED_DATA"
    PORT_OPTIONS=(-Dvoc.console.port=48765 -Dvoc.console.customer-verified.port=48766
        -Dvoc.console.product.port=48770 -Dvoc.console.payment.port=48771
        -Dvoc.console.shipping.port=48772 -Dvoc.console.store-operations.port=48773 -Dvoc.console.quality.port=48774
        -Dvoc.console.fixed-preview=true)
fi
BUILD_ROOT="$(mktemp -d "$SCRATCH/voc-console-connected.XXXXXX")"
mkdir -p "$BUILD_ROOT/tools" "$BUILD_ROOT/docs/design" "$BUILD_ROOT/build"
cp -R "$TOOL" "$BUILD_ROOT/tools/voc-intake"
cp -R "$ROOT/docs/design/voc-console-baseline" "$BUILD_ROOT/docs/design/"
JAR="$BUILD_ROOT/tools/voc-intake/lib/gson-2.13.2.jar"
ANNOTATIONS="$BUILD_ROOT/tools/voc-intake/lib/error_prone_annotations-2.41.0.jar"
[[ "$(shasum -a 256 "$JAR" | cut -d ' ' -f 1)" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]]
[[ "$(shasum -a 256 "$ANNOTATIONS" | cut -d ' ' -f 1)" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]]
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home}"
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$BUILD_ROOT/build" "$BUILD_ROOT/tools/voc-intake/src/"*.java "$BUILD_ROOT/tools/voc-intake/test/"*.java
ARGS=("$BUILD_ROOT/preview-urls.json"); [[ -z "${2:-}" ]] || ARGS+=("$2")
[[ "$1" == --live ]] || ARGS+=("--synthetic-preview")
printf '실행 복제본: %s\n' "$BUILD_ROOT"
if [[ "$1" == --fixed && "$SALESFORCE_ENABLED" == true ]]; then
    exec "$JDK/bin/java" --add-modules jdk.httpserver "${PORT_OPTIONS[@]}" \
        -Dvoc.portal.salesforce=true -Dvoc.console.salesforce-catalog=true \
        -Dvoc.root="$BUILD_ROOT" -Dvoc.tool.home="$BUILD_ROOT/tools/voc-intake" \
        -cp "$BUILD_ROOT/build:$JAR:$ANNOTATIONS" VocConsoleApp "$FIXED_DATA" "$BUILD_ROOT/preview-urls.json"
fi
exec "$JDK/bin/java" --add-modules jdk.httpserver "${PORT_OPTIONS[@]}" "-Dvoc.portal.salesforce=$SALESFORCE_ENABLED" "-Dvoc.console.salesforce-catalog=$CATALOG_ENABLED" -Dvoc.root="$BUILD_ROOT" -cp "$BUILD_ROOT/build:$JAR:$ANNOTATIONS" ConsoleConnectedTest "${ARGS[@]}"
