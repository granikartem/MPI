#!/usr/bin/env bash
# 5.2.12 · Установка и обновление на «Гелиосе» — только на Гелиосе; локально ничего не запускает, печатает инструкцию.
# Запуск из любой директории: scripts/tests/helios.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" helios "$@"
