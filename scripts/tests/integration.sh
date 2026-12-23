#!/usr/bin/env bash
# 5.2.8 · Интеграционное тестирование: com.karavany.integration.* (Testcontainers).
# Запуск из любой директории: scripts/tests/integration.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" integration "$@"
