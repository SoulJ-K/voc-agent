#!/usr/bin/env bash
# Read-only lookup tests: own sourcepath/build, existing checked jars only.
set -euo pipefail
: "${HERMES_HOME:?active profile required}"
: "${TMPDIR:?active profile scratch TMPDIR required}"
SCRATCH="$(cd "$HERMES_HOME/cache/scratch" && pwd -P)"
TEMP_ROOT="$(cd "$TMPDIR" && pwd -P)"
case "$TEMP_ROOT" in "$SCRATCH"|"$SCRATCH"/*) ;; *) printf '%s\n' 'TMPDIR must be active profile scratch' >&2; exit 1;; esac
TOOL="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR="$TOOL/lib/gson-2.13.2.jar"
ANNOTATIONS="$TOOL/lib/error_prone_annotations-2.41.0.jar"
read -r digest unused < <(shasum -a 256 "$JAR")
[[ "$digest" == dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0 ]] || exit 1
read -r digest unused < <(shasum -a 256 "$ANNOTATIONS")
[[ "$digest" == a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc ]] || exit 1
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA_BIN="$JAVA_HOME/bin/java"; JAVAC_BIN="$JAVA_HOME/bin/javac"
elif [[ -x /opt/homebrew/opt/openjdk@21/bin/javac ]]; then
  JAVA_BIN=/opt/homebrew/opt/openjdk@21/bin/java; JAVAC_BIN=/opt/homebrew/opt/openjdk@21/bin/javac
elif [[ -x /usr/local/opt/openjdk@21/bin/javac ]]; then
  JAVA_BIN=/usr/local/opt/openjdk@21/bin/java; JAVAC_BIN=/usr/local/opt/openjdk@21/bin/javac
else
  JAVA_BIN="$(command -v java)"; JAVAC_BIN="$(command -v javac)"
fi
BUILD="$(mktemp -d "${TMPDIR%/}/related-inquiry-build.XXXXXX")"
printf 'BUILD=%s\n' "$BUILD"
SOURCES=("$TOOL/test/RelatedInquiryLookupTest.java" "$TOOL/src/RelatedInquiryLookup.java")
"$JAVAC_BIN" --release 21 -Xlint:all -Werror -encoding UTF-8 \
  -sourcepath "$TOOL/src:$TOOL/test" -cp "$JAR:$ANNOTATIONS" -d "$BUILD" "${SOURCES[@]}"
exec "$JAVA_BIN" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$TEMP_ROOT" \
  -cp "$BUILD:$JAR:$ANNOTATIONS" RelatedInquiryLookupTest "$@"
