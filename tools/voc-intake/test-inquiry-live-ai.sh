#!/usr/bin/env bash
set -euo pipefail
export VOC_ISOLATION_SENTINEL=SYNTHETIC-NOT-A-CREDENTIAL
exec bash "$(dirname "${BASH_SOURCE[0]}")/live-ai-journey.sh" test "$@"
