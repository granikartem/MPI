#!/usr/bin/env bash
# 5.2.9 · Безопасность и права доступа: com.karavany.security.* + spotbugsMain + npm audit (ZAP/периметр — Гелиос).
# Запуск из любой директории: scripts/tests/security.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" security "$@"
