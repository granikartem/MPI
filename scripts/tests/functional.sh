#!/usr/bin/env bash
# 5.2.2 · Функциональное тестирование: модульные классы без БД, бизнес-цикла, безопасности, конфигурации и отказов.
# Запуск из любой директории: scripts/tests/functional.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" functional "$@"
