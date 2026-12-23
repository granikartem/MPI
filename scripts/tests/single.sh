#!/usr/bin/env bash
# Один backend-тест по имени класса или метода: single.sh <FQCN> | <FQCN#method> [аргументы Gradle].
# Запуск из любой директории: scripts/tests/single.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" single "$@"
