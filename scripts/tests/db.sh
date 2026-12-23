#!/usr/bin/env bash
# 5.2.1 · Тестирование БД: DB-01 (DatabaseScriptsTest) + tests/db/* (PostgreSQL, MongoDB, транзакции).
# Запуск из любой директории: scripts/tests/db.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" db "$@"
