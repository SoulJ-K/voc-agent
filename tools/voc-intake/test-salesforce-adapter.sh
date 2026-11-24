#!/usr/bin/env bash
set -euo pipefail
SF_ADAPTER_TEST=1 bash "$(dirname "${BASH_SOURCE[0]}")/salesforce.sh" "$@"
