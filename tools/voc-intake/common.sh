#!/usr/bin/env bash
# JDK와 고정된 JSON 라이브러리만 사용한다. 전역 설정·설치·프로필은 변경하지 않는다.
set -euo pipefail
TOOL_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ -n "${JAVA_HOME:-}" ]]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
  JAVAC_BIN="$JAVA_HOME/bin/javac"
elif [[ -x /opt/homebrew/opt/openjdk@21/bin/javac ]]; then
  JAVA_BIN=/opt/homebrew/opt/openjdk@21/bin/java
  JAVAC_BIN=/opt/homebrew/opt/openjdk@21/bin/javac
elif [[ -x /usr/local/opt/openjdk@21/bin/javac ]]; then
  JAVA_BIN=/usr/local/opt/openjdk@21/bin/java
  JAVAC_BIN=/usr/local/opt/openjdk@21/bin/javac
else
  JAVA_BIN="$(command -v java || true)"
  JAVAC_BIN="$(command -v javac || true)"
fi
if [[ ! -x "$JAVA_BIN" || ! -x "$JAVAC_BIN" ]]; then
  printf '%s\n' 'JDK 21 이상이 필요합니다. 자동 설치하지 않습니다.' >&2
  exit 1
fi
ensure_jar() {
  local destination="$1" url="$2" expected="$3" download digest unused
  if [[ ! -f "$destination" ]]; then
    if [[ -z "${TMPDIR:-}" || ! -d "$TMPDIR" ]]; then
      printf '%s\n' '다운로드 임시 파일을 둘 TMPDIR이 필요합니다.' >&2; exit 1
    fi
    mkdir -p "$TOOL_DIR/lib"
    download="$(mktemp "${TMPDIR%/}/voc-dependency.XXXXXX")"
    curl --fail --silent --show-error --location --max-time 60 "$url" --output "$download"
    read -r digest unused < <(shasum -a 256 "$download")
    if [[ "$digest" != "$expected" ]]; then
      printf '%s\n' '라이브러리 체크섬 불일치. 실행하지 않습니다.' >&2; exit 1
    fi
    mv "$download" "$destination"
  fi
  read -r digest unused < <(shasum -a 256 "$destination")
  if [[ "$digest" != "$expected" ]]; then
    printf '%s\n' '라이브러리 체크섬 불일치. 실행하지 않습니다.' >&2; exit 1
  fi
}
JAR="$TOOL_DIR/lib/gson-2.13.2.jar"
ANNOTATIONS="$TOOL_DIR/lib/error_prone_annotations-2.41.0.jar"
ensure_jar "$JAR" https://repo.maven.apache.org/maven2/com/google/code/gson/gson/2.13.2/gson-2.13.2.jar \
  dd0ce1b55a3ed2080cb70f9c655850cda86c206862310009dcb5e5c95265a5e0
ensure_jar "$ANNOTATIONS" https://repo.maven.apache.org/maven2/com/google/errorprone/error_prone_annotations/2.41.0/error_prone_annotations-2.41.0.jar \
  a56e782b5b50811ac204073a355a21d915a2107fce13ec711331ad036f660fcc
CLASSPATH="$JAR:$ANNOTATIONS"
mkdir -p "$TOOL_DIR/build"
