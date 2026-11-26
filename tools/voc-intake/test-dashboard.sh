#!/usr/bin/env bash
# Focused dashboard projection checks; fresh active-profile scratch only.
set -euo pipefail
exec bash "$(dirname "${BASH_SOURCE[0]}")/test-inquiry-portal.sh" dashboard "$@"
