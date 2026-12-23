#!/usr/bin/env bash
# 5.2.11 · Конфигурационное тестирование: ClientConfigMatrixTest + MongoTimeoutConfigTest.
# Запуск из любой директории: scripts/tests/configuration.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" configuration "$@"
