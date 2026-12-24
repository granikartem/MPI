#!/usr/bin/env bash
# Единая точка входа для запуска тестов ИС «Караваны».
# Запускать из любой директории: скрипт сам переходит в корень репозитория.
# Примеры: ./scripts/run-tests.sh fast · make fast · ./scripts/run-tests.sh help
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd -P)"
export SCRIPT_DIR REPO_ROOT

# shellcheck source=lib/common.sh
. "$SCRIPT_DIR/lib/common.sh"
# shellcheck source=lib/stand.sh
. "$SCRIPT_DIR/lib/stand.sh"
# shellcheck source=lib/backend.sh
. "$SCRIPT_DIR/lib/backend.sh"
# shellcheck source=lib/e2e.sh
. "$SCRIPT_DIR/lib/e2e.sh"
# shellcheck source=lib/load.sh
. "$SCRIPT_DIR/lib/load.sh"
# shellcheck source=lib/kinds.sh
. "$SCRIPT_DIR/lib/kinds.sh"

cd "$REPO_ROOT"

usage() {
  cat <<'EOF'
ИСПОЛЬЗОВАНИЕ
  ./scripts/run-tests.sh <команда> [аргументы]
  make <цель>                      — тонкие обёртки; make без цели = help
  Команду и цель можно запускать из любой директории репозитория.

СТЕНД
  status            проверить стенд: frontend, /api/health (status=ok, postgres/mongo=up), контейнеры;
                    код 0 — стенд готов, 2 — не готов
  up                поднять стенд docker compose, если он ещё не поднят (идемпотентно), и ждать health
  down              остановить compose-стенд (volumes сохраняются; хост-процессы не трогает)

BACKEND (Gradle; JDK 21; ~/.gradle или /tmp/gradle-home-backend-gaps)
  unit              только модульные тесты: 30 классов, 314 тестов, ~20 с (integration/UI исключаются)
  integration       интеграционные тесты (Testcontainers: PostgreSQL, MongoDB, WireMock), долго
  backend-ui        только Selenium UI-тесты (Chromium + frontend/node_modules)
  backend           полный ./gradlew test = unit + integration + UI, долго (10+ мин)

PLAYWRIGHT E2E (tests/e2e; 34 UC × desktop/mobile = 98 тестов, ~50 с)
  e2e               все 98 тестов; при недоступном стенде поднимает docker compose; собирает walkthrough
  e2e:desktop       только desktop 1024×768 (49 тестов)
  e2e:mobile        только mobile Pip-Boy 512×256 (49 тестов)
  e2e:uc -- "UC-7"  тесты одного UC по подстроке имени (оба проекта); можно и без "--"
  e2e:install       установить node_modules (npm ci) и Chromium для Playwright
  walkthrough       собрать галерею шагов tests/e2e/walkthrough/index.html (после e2e)

НАГРУЗКА (tests/load, k6; по умолчанию в Docker)
  load-smoke [nominal|performance|stress]
                    короткий смоук: seed (SCALE=0.05, 3 дня истории, новый DATA_TAG) + k6 SHORT=1;
                    по умолчанию nominal (~3–5 мин); затем сверка журнала events.log (reconcile.mjs)

ВИДЫ ТЕСТИРОВАНИЯ (TestPlan 5.2.1–5.2.12; обёртки scripts/tests/<вид>.sh, описание docs/TestTypes.md)
  kind:db           5.2.1  БД: DatabaseScriptsTest + tests/db/* (PostgreSQL, MongoDB, транзакции)
  kind:functional   5.2.2  функциональные модульные тесты: 24 класса, 278 тестов (без других видов)
  kind:business-cycle 5.2.3  бизнес-цикл CaravanCycleTest (BC-01, BC-02)
  kind:ui           5.2.4  Selenium UI + Playwright E2E (desktop+mobile) + walkthrough
  kind:performance  5.2.5  k6 performance.js (короткий режим; полный — LOAD_FULL=1)
  kind:load         5.2.6  k6 nominal.js (короткий режим; полный — LOAD_FULL=1)
  kind:stress       5.2.7  k6 stress.js (короткий режим; полный — LOAD_FULL=1)
  kind:integration  5.2.8  com.karavany.integration.* (Testcontainers)
  kind:security     5.2.9  com.karavany.security.* + spotbugsMain + npm audit
  kind:recovery     5.2.10 AuditDegradationTest + PostgresOutageTest (ручные REC-01…06 — tests/failure)
  kind:configuration 5.2.11 ClientConfigMatrixTest + MongoTimeoutConfigTest
  kind:helios       5.2.12 только на «Гелиосе»; локально печатает инструкцию и ничего не запускает
  kind:single <тест>        один backend-тест: FQCN или FQCN#метод (например com.karavany.cycle.CaravanCycleTest)
  (протоколы 7.4.1–7.4.12: scripts/tests/protocols.sh → docs/protocols/; run-all.sh делает это сам)
  (обёртки: scripts/tests/db.sh, functional.sh, business-cycle.sh, ui.sh, performance.sh, load.sh,
   stress.sh, integration.sh, security.sh, recovery.sh, configuration.sh, helios.sh, single.sh)

СВОДНЫЕ
  fast              unit + e2e последовательно (~1,5–2 мин) — быстрый обязательный минимум
  full              backend (все Gradle-тесты) + e2e + load-smoke — полный набор, долго
  report [--open]   показать пути отчётов (Playwright HTML/JSON, walkthrough, JUnit, JaCoCo, k6);
                    --open или REPORT_OPEN=1 — открыть HTML-отчёт Playwright
  clean-reports     удалить сгенерированные отчёты/артефакты (исходники и node_modules не трогает)
  help, -h, --help  эта справка

ПРИМЕРЫ
  make status
  make fast
  make e2e E2E_WORKERS=4
  make e2e-uc UC="UC-7"
  make unit VERBOSE=1
  ./scripts/run-tests.sh e2e:uc "UC-7" --headed      # отладка с видимым браузером
  make report OPEN=1
  make load-smoke                                   # короткий k6-смоук nominal
  make load-smoke LOAD_SCRIPT=performance            # другой сценарий (тоже с новым seed)

ПЕРЕМЕННЫЕ ОКРУЖЕНИЯ
  E2E_BASE_URL=http://127.0.0.1:5173   адрес web-клиента для Playwright (по умолчанию)
  E2E_WORKERS=2                        число worker'ов Playwright (по умолчанию 2)
  E2E_ADMIN_LOGIN=admin                суперпользователь для подготовки данных E2E
  E2E_ADMIN_PASSWORD=admin
  E2E_PASSWORD=Passw0rd-e2e            пароль сотрудников, создаваемых E2E
  E2E_WALKTHROUGH_DIR=walkthrough      каталог пошаговых снимков и галереи (от tests/e2e)
  E2E_NO_AUTOSTART=1                   не поднимать docker compose из e2e
  PLAYWRIGHT_BROWSERS_PATH             путь к браузерам; локальные в node_modules определяются сами (=0)
  HEALTH_TIMEOUT=240                   ожидание /api/health после docker compose, с
  BACKEND_URL=http://127.0.0.1:8080    backend для status/load-smoke (по умолчанию — хост E2E_BASE_URL:8080)
  JAVA_HOME=...                        JDK 21; по умолчанию ищется /usr/libexec/java_home -v 21 (macOS)
  GRADLE_USER_HOME=...                 кэш Gradle; при недоступном ~/.gradle — /tmp/gradle-home-backend-gaps
  VERBOSE=1                            печатать список выбранных тестовых классов (unit/integration/backend-ui)
  REPORT_OPEN=1                        report: открыть HTML-отчёт Playwright
  DRY_RUN=1                            up/down/load-smoke: только показать команды, ничего не делать
  LOAD_REVISION=smoke-local            каталог результатов tests/load/results/<rev>
  LOAD_TAG, LOAD_RUN_TAG, LOAD_SEED, LOAD_SCALE, LOAD_HISTORY_DAYS
  LOAD_RUNNER=auto|docker|local        чем запускать k6 (auto: локальный k6, иначе docker)
  K6_IMAGE=grafana/k6:latest           образ k6 для Docker
  LOAD_K6_BASE_URL=http://host.docker.internal:8080   BASE_URL для k6 из контейнера
  LOAD_SEED_BASE_URL                   BASE_URL для seed.mjs (по умолчанию BACKEND_URL)
  NO_COLOR=1                           отключить цвета

ПОДРОБНОСТИ, ограничения и разбор проблем: docs/TestScripts.md
EOF
}

cmd_fast() {
  local started=$SECONDS
  section "fast: unit → e2e"
  cmd_unit || { err "fast остановлен: unit-тесты не прошли."; return 1; }
  cmd_e2e || { err "fast остановлен: e2e не прошли."; return 1; }
  ok "fast завершён за $(format_duration $(( SECONDS - started )))."
}

cmd_full() {
  local started=$SECONDS
  section "full: backend (unit + integration + UI) → e2e → load-smoke"
  cmd_backend || { err "full остановлен на backend."; return 1; }
  cmd_e2e || { err "full остановлен на e2e."; return 1; }
  cmd_load_smoke || { err "full остановлен на load-smoke."; return 1; }
  ok "full завершён за $(format_duration $(( SECONDS - started )))."
}

cmd="${1:-help}"
if [[ $# -gt 0 ]]; then shift; fi

case "$cmd" in
  help|-h|--help) usage ;;
  status|stand-status) stand_status ;;
  up|stand-up) stand_up ;;
  down|stand-down) stand_down ;;
  unit|unit-tests|backend-unit) cmd_unit "$@" ;;
  integration|integration-tests|backend-integration) cmd_integration "$@" ;;
  backend-ui|selenium|ui-selenium) cmd_ui "$@" ;;
  backend|backend-all) cmd_backend "$@" ;;
  e2e|e2e:all) cmd_e2e "$@" ;;
  e2e:desktop|e2e-desktop) cmd_e2e_desktop "$@" ;;
  e2e:mobile|e2e-mobile) cmd_e2e_mobile "$@" ;;
  e2e:uc|e2e-uc) cmd_e2e_uc "$@" ;;
  e2e:install|e2e-install) cmd_e2e_install "$@" ;;
  walkthrough|walk-through) cmd_walkthrough "$@" ;;
  load-smoke|load:smoke) cmd_load_smoke "$@" ;;
  kind:db|db-tests) cmd_kind_db "$@" ;;
  kind:functional|functional-tests) cmd_kind_functional "$@" ;;
  kind:business-cycle|business-cycle-tests|cycle) cmd_kind_business_cycle "$@" ;;
  kind:ui|ui-kind) cmd_kind_ui "$@" ;;
  kind:performance) cmd_kind_performance "$@" ;;
  kind:load) cmd_kind_load "$@" ;;
  kind:stress) cmd_kind_stress "$@" ;;
  kind:integration|integration-tests) cmd_kind_integration "$@" ;;
  kind:security|security-tests) cmd_kind_security "$@" ;;
  kind:recovery|recovery-tests) cmd_kind_recovery "$@" ;;
  kind:configuration|configuration-tests) cmd_kind_configuration "$@" ;;
  kind:helios|helios) cmd_kind_helios "$@" ;;
  kind:single|single) cmd_kind_single "$@" ;;
  fast) cmd_fast "$@" ;;
  full) cmd_full "$@" ;;
  report|reports) cmd_report "$@" ;;
  clean-reports|clean) cmd_clean_reports "$@" ;;
  *)
    err "Неизвестная команда: $cmd"
    printf '\n' >&2
    usage >&2
    exit 2
    ;;
esac
