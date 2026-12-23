#!/usr/bin/env bash
# 5.2.7 · Стресс-тестирование: k6 stress.js (короткий режим; LOAD_FULL=1 — полный).
# Запуск из любой директории: scripts/tests/stress.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" stress "$@"
