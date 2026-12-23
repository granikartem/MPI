#!/usr/bin/env bash
# 5.2.4 · Тестирование интерфейса: Selenium UI + Playwright E2E (desktop + mobile) + walkthrough.
# Запуск из любой директории: scripts/tests/ui.sh [доп. аргументы Gradle]
# Подробности: scripts/tests/README.md · docs/TestTypes.md
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$HERE/_run-kind.sh" ui "$@"
