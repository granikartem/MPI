#!/usr/bin/env bash
# 5.2.3 · Тестирование бизнес-цикла: CaravanCycleTest (BC-01, BC-02).
# Запуск из любой директории: scripts/tests/business-cycle.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" business-cycle "$@"
