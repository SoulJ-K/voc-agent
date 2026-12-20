#!/usr/bin/env bash
# No installs or shared build; run against a fresh scratch copy.
set -euo pipefail
: "${HERMES_HOME:?active profile required}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
case "$TOOL" in "$SCRATCH"/*) ;; *) printf '%s\n' '새 프로필 scratch 복제본에서만 시험합니다.' >&2; exit 1;; esac
export TMPDIR="${TMPDIR:-$SCRATCH}"
case "$(cd "$TMPDIR" && pwd -P)" in "$SCRATCH"|"$SCRATCH"/*) ;; *) exit 1;; esac
JAR="$TOOL/lib/gson-2.13.2.jar"; ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR"); [[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS"); [[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
JDK="${JAVA_HOME:-/opt/homebrew/opt/openjdk@21}"
BUILD="$(mktemp -d "$SCRATCH/portal-build.XXXXXX")"
SOURCES=(); for source in "$TOOL/src/"*.java; do
  SOURCES+=("$source")
done
EXTRA=(); for name in ExistingCaseRepliesTest StaffOriginalReadTest SalesforceCaseCatalogTest StaffManagementTest SalesforcePortalIntakeTest ConsoleConnectedTest ConsoleIntakeIntegrationTest CustomerIntakeTest CustomerIntakeOrderReferenceTest MultiOrderResolutionTest SalesforceAutoIntakeTest ResolutionPortalTest StaffSessionTest StaffNotificationsTest TeamQuestionsTest InquiryPortalTest CustomerDocumentNavigationTest InquiryDashboardTest InquiryWorkspaceTest DisplayPolicyPortalTest DisplayPolicyRoutingTest DisplayPolicyRecoveryTest; do if [[ -f "$TOOL/test/$name.java" ]]; then EXTRA+=("$TOOL/test/$name.java"); fi; done
"$JDK/bin/javac" --add-modules jdk.httpserver --release 21 -Xlint:all -Werror -encoding UTF-8 -cp "$JAR:$ANNOTATIONS" -d "$BUILD" "${SOURCES[@]}" "$TOOL/test/WorkflowTest.java" "$TOOL/test/VocWorkflowTest.java" "$TOOL/test/ScreenReviewTest.java" "$TOOL/test/SalesforceConnectionTest.java" "$TOOL/test/SalesforceDiscoveryTest.java" "$TOOL/test/InquiryCatalogTest.java" "${EXTRA[@]}"
TEST_ARG=""
case "${1:-all}" in
 salesforce-catalog) TESTS=(SalesforceCaseCatalogTest);;
 staff-originals) TESTS=(StaffOriginalReadTest);;
 staff-management) TESTS=(StaffManagementTest);;
 salesforce-portal) TESTS=(SalesforcePortalIntakeTest);;
 console-connected) TESTS=(ConsoleConnectedTest ConsoleIntakeIntegrationTest);;
 customer-intake-live-preview) TESTS=(CustomerIntakeTest); TEST_ARG=live-preview;;
 customer-intake-preview) TESTS=(CustomerIntakeTest); TEST_ARG=preview;;
 customer-intake) TESTS=(CustomerIntakeTest MultiOrderResolutionTest);;
 auto-intake) TESTS=(SalesforceAutoIntakeTest);;
 staff-notifications) TESTS=(StaffNotificationsTest);;
 resolution) TESTS=(ResolutionPortalTest);;
 team-questions) TESTS=(TeamQuestionsTest); TEST_ARG="${2:-}";;
 dashboard) TESTS=(InquiryDashboardTest); TEST_ARG="${2:-}";;
 workspace) TESTS=(InquiryWorkspaceTest); TEST_ARG="${2:-}";;
 catalog) TESTS=(InquiryCatalogTest);;
 portal) TESTS=(InquiryPortalTest);;
 customer-navigation) TESTS=(CustomerDocumentNavigationTest);;
 display-policy) TESTS=(DisplayPolicyRoutingTest DisplayPolicyPortalTest DisplayPolicyRecoveryTest);;
 display-policy-demo) TESTS=(DisplayPolicyPortalTest); TEST_ARG=demo;;
 demo) TESTS=(InquiryPortalTest); TEST_ARG=demo;;
 all) TESTS=(InquiryCatalogTest InquiryPortalTest);;
 *) exit 1;;
esac
for TEST in "${TESTS[@]}"; do
 "$JDK/bin/java" --add-modules jdk.httpserver -Dfile.encoding=UTF-8 -Dvoc.root="$(cd "$TOOL/../.." && pwd)" -Dvoc.tool.home="$TOOL" -cp "$BUILD:$JAR:$ANNOTATIONS" "$TEST" ${TEST_ARG:+"$TEST_ARG"}
done
