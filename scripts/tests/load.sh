#!/usr/bin/env bash
# 5.2.6 · Нагрузочное тестирование: k6 nominal.js (короткий режим; LOAD_FULL=1 — полный).
# Запуск из любой директории: scripts/tests/load.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" load "$@"
