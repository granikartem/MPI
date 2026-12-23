#!/usr/bin/env bash
# 5.2.10 · Отказы и восстановление (авто): AuditDegradationTest + PostgresOutageTest; ручные REC-01…06 — tests/failure.
# Запуск из любой директории: scripts/tests/recovery.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" recovery "$@"
