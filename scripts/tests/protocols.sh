#!/usr/bin/env bash
# Пересобрать протоколы 7.4.1–7.4.12 (docs/protocols/) по артефактам прогона.
# Запуск: ./scripts/tests/protocols.sh [reports/test-runs/<run-id>]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec python3 "$HERE/protocols.py" "$@"
