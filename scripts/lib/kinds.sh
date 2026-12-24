#!/usr/bin/env bash
# Виды тестирования по TestPlan 5.2.1–5.2.12: отдельная команда на каждый вид.
# Подключается из scripts/run-tests.sh; обёртки для людей — scripts/tests/*.sh.
#
#   kind:db           5.2.1  БД: DB-01 (JUnit/Testcontainers) + tests/db/* (PostgreSQL, MongoDB, транзакции)
#   kind:functional   5.2.2  функциональные модульные (без БД/цикла/безопасности/конфигурации/отказов)
#   kind:business-cycle 5.2.3  CaravanCycleTest (BC-01, BC-02)
#   kind:ui           5.2.4  Selenium UI + Playwright E2E (desktop/mobile) + walkthrough
#   kind:performance  5.2.5  k6 performance.js (короткий режим; полный — LOAD_FULL=1)
#   kind:load         5.2.6  k6 nominal.js (короткий режим; полный — LOAD_FULL=1)
#   kind:stress       5.2.7  k6 stress.js (короткий режим; полный — LOAD_FULL=1)
#   kind:integration  5.2.8  com.karavany.integration.* (Testcontainers)
#   kind:security     5.2.9  com.karavany.security.* + spotbugsMain + npm audit
#   kind:recovery     5.2.10 AuditDegradationTest + PostgresOutageTest (автоматическая часть; REC-01…06 — вручную)
#   kind:configuration 5.2.11 ClientConfigMatrixTest + MongoTimeoutConfigTest
#   kind:helios       5.2.12 только на «Гелиосе» — локально ничего не запускает, печатает инструкцию
#   kind:single       один backend-тест по имени класса/метода (--tests), например
#                     ./scripts/tests/single.sh com.karavany.cycle.CaravanCycleTest
#
# Результаты: backend/build/reports/tests/test/index.html (JUnit), backend/build/reports/spotbugs/,
# tests/e2e/playwright-report/, tests/load/results/<TEST_RUN_ID>/, reports/test-runs/<run-id>/.

# Общий запуск Gradle с фильтрами --tests по классам.
kind_gradle_run() {
  local title="$1"; shift
  resolve_java_home
  resolve_gradle_user_home
  local args=() f
  for f in "$@"; do args+=(--tests "$f"); done
  local started=$SECONDS rc=0
  ( cd "$REPO_ROOT/backend" && ./gradlew test --console=plain ${args[@]+"${args[@]}"} ) || rc=$?
  local elapsed=$(( SECONDS - started ))
  if (( rc == 0 )); then
    ok "Готово: $title — за $(format_duration "$elapsed")."
  else
    err "Провал: $title — код Gradle $rc, $(format_duration "$elapsed")."
  fi
  junit_summary
  detail "JUnit HTML: backend/build/reports/tests/test/index.html"
  return "$rc"
}

# Вспомогательное: контейнер сервиса запущенного compose-стенда (пусто, если стенд не поднят).
kind_compose_container() {
  ( cd "$REPO_ROOT" && docker compose ps -q "$1" 2>/dev/null | head -n 1 ) || true
}

# ------------------------------------------------------------------ 5.2.1 БД

cmd_kind_db() {
  section "5.2.1 · Тестирование БД (DB-01…DB-59)"
  resolve_java_home
  resolve_gradle_user_home
  local rc=0
  local outdir="${TEST_RUN_DIR:-$REPO_ROOT/backend/build/test-runs/db}"
  mkdir -p "$outdir"

  kind_gradle_run "DB-01: DatabaseScriptsTest (Flyway V1…V14)" "com.karavany.db.DatabaseScriptsTest" || rc=1

  if ! has_cmd docker || ! docker info >/dev/null 2>&1; then
    err "Docker недоступен — SQL/JS-харнесс БД требует запущенного стенда (make up) и docker exec."
    return 1
  fi
  local pgc mongoc
  pgc="$(kind_compose_container postgres)"
  mongoc="$(kind_compose_container mongo)"
  if [[ -z "$pgc" || -z "$mongoc" ]]; then
    err "Контейнеры стенда postgres/mongo не запущены — выполните make up (или docker compose up -d)."
    return 1
  fi

  # DB-02…DB-51: tests/db/postgresql.sql (psql внутри контейнера стенда; всё откатывается).
  local pglog="$outdir/db-postgresql.log" pgpass pgfail
  info "DB-02…DB-51: tests/db/postgresql.sql → psql ($pgc)"
  if docker exec -i "$pgc" psql -U karavany -d karavany -X -q -At -v ON_ERROR_STOP=1 \
      < "$REPO_ROOT/tests/db/postgresql.sql" > "$pglog" 2>&1; then
    pgpass="$(grep -c '|PASS|' "$pglog" || true)"
    pgfail="$(grep -c '|FAIL|' "$pglog" || true)"
    if (( pgfail == 0 && pgpass > 0 )); then
      ok "PostgreSQL-харнесс: PASS $pgpass, FAIL $pgfail"
    else
      err "PostgreSQL-харнесс: PASS $pgpass, FAIL $pgfail — см. $pglog"
      grep '|FAIL|' "$pglog" | head -n 5 | while IFS= read -r line; do detail "${line#NOTICE:  }"; done
      rc=1
    fi
  else
    err "psql завершился с ошибкой — см. $pglog"
    pgpass=0; pgfail=0; rc=1
  fi
  detail "Лог: $pglog"

  # DB-04, DB-52…DB-59: tests/db/mongodb.js (mongosh внутри контейнера; TTL-ожидание до 150 с).
  local mongolog="$outdir/db-mongodb.log" mongopass mongofail
  info "DB-04, DB-52…DB-59: tests/db/mongodb.js → mongosh ($mongoc)"
  if docker exec -i "$mongoc" mongosh karavany --quiet < "$REPO_ROOT/tests/db/mongodb.js" > "$mongolog" 2>&1; then
    mongopass="$(grep -c '|PASS|' "$mongolog" || true)"
    mongofail="$(grep -c '|FAIL|' "$mongolog" || true)"
    if (( mongofail == 0 && mongopass > 0 )); then
      ok "MongoDB-харнесс: PASS $mongopass, FAIL $mongofail"
    else
      err "MongoDB-харнесс: PASS $mongopass, FAIL $mongofail — см. $mongolog"
      grep '|FAIL|' "$mongolog" | head -n 5 | while IFS= read -r line; do detail "$line"; done
      rc=1
    fi
  else
    err "mongosh завершился с ошибкой — см. $mongolog"
    mongopass=0; mongofail=0; rc=1
  fi
  detail "Лог: $mongolog"

  # DB-03: tests/db/transactions.sh — два соединения; нужен bash 4+ (coproc), поэтому запускаем bash из контейнера.
  local txnlog="$outdir/db-transactions.log" txnpass=0 txnfail=0
  info "DB-03: tests/db/transactions.sh → bash в контейнере PostgreSQL"
  if docker exec -i -e TEST_PG_URL="${DB_TEST_PG_URL:-postgresql://karavany:karavany@127.0.0.1:5432/karavany}" \
      "$pgc" bash -s < "$REPO_ROOT/tests/db/transactions.sh" > "$txnlog" 2>&1; then
    txnpass="$(grep -c 'DB-03|PASS|' "$txnlog" || true)"
    txnfail="$(grep -c 'DB-03|FAIL|' "$txnlog" || true)"
    if (( txnpass == 1 && txnfail == 0 )); then
      ok "Транзакции СУБД (DB-03): PASS 1"
    else
      err "Транзакции СУБД (DB-03): PASS $txnpass, FAIL $txnfail — см. $txnlog"
      rc=1
    fi
  else
    err "transactions.sh завершился с ошибкой — см. $txnlog"
    rc=1
  fi
  detail "Лог: $txnlog"

  info "Сводка 5.2.1: JUnit DB-01 + PostgreSQL PASS $pgpass / FAIL $pgfail · MongoDB PASS $mongopass / FAIL $mongofail · DB-03 PASS $txnpass"
  if (( rc == 0 )); then
    ok "5.2.1 БД: все проверки пройдены."
  else
    err "5.2.1 БД: есть падения — см. логи в $outdir."
  fi
  return "$rc"
}

# ------------------------------------------------------------------ 5.2.2 Функциональное

cmd_kind_functional() {
  section "5.2.2 · Функциональное тестирование (модульные тесты)"
  resolve_java_home
  resolve_gradle_user_home

  # Всё из unit-группы, что относится к другим видам (БД, бизнес-цикл, безопасность,
  # конфигурация, отказы), исключаем — у них свои скрипты.
  local group fqcn
  SELECTED_TESTS=()
  while IFS=$'\t' read -r group fqcn; do
    [[ "$group" == unit ]] || continue
    case "$fqcn" in
      com.karavany.config.*|com.karavany.common.health.MongoTimeoutConfigTest|com.karavany.security.*|com.karavany.cycle.*|com.karavany.db.*|com.karavany.audit.AuditDegradationTest|com.karavany.common.PostgresOutageTest) continue ;;
      *) SELECTED_TESTS+=("$fqcn") ;;
    esac
  done < <(discover_backend_tests)
  if (( ${#SELECTED_TESTS[@]} == 0 )); then
    die "Не найдено функциональных тестовых классов."
  fi
  info "Функциональные классы: ${#SELECTED_TESTS[@]} (БД, бизнес-цикл, безопасность, конфигурация и отказы — в своих видах)"
  if [[ "${VERBOSE:-0}" == 1 ]]; then
    printf '      %s\n' "${SELECTED_TESTS[@]}"
  fi
  kind_gradle_run "5.2.2 Функциональные модульные тесты" "${SELECTED_TESTS[@]}" "$@"
}

# ------------------------------------------------------------------ 5.2.3 Бизнес-цикл

cmd_kind_business_cycle() {
  section "5.2.3 · Тестирование бизнес-цикла (BC-01, BC-02)"
  kind_gradle_run "5.2.3 Бизнес-цикл: CaravanCycleTest" "com.karavany.cycle.CaravanCycleTest" "$@"
}

# ------------------------------------------------------------------ 5.2.4 Интерфейс

cmd_kind_ui() {
  section "5.2.4 · Тестирование интерфейса: Selenium + Playwright E2E"
  local rc=0
  # На macOS/в песочнице Chrome может требовать явные пути и флаги (аналог переменных CI):
  #   UI_CHROME_ARGS="--no-sandbox --disable-gpu" UI_CHROME_BINARY=... UI_CHROMEDRIVER=... scripts/tests/ui.sh
  local extra=()
  [[ -n "${UI_CHROME_BINARY:-}" ]] && extra+=("-Dui.chrome.binary=$UI_CHROME_BINARY")
  [[ -n "${UI_CHROMEDRIVER:-}" ]] && extra+=("-Dwebdriver.chrome.driver=$UI_CHROMEDRIVER")
  [[ -n "${UI_CHROME_ARGS:-}" ]] && extra+=("-Dui.chrome.args=$UI_CHROME_ARGS")
  cmd_ui ${extra[@]+"${extra[@]}"} "$@" || rc=1
  if (( rc == 0 )); then
    cmd_e2e || rc=1
  else
    warn "Selenium-часть не прошла — Playwright E2E всё равно запускаю."
    cmd_e2e || rc=1
  fi
  if (( rc == 0 )); then
    ok "5.2.4 Интерфейс: Selenium и Playwright E2E пройдены."
  else
    err "5.2.4 Интерфейс: есть падения (Selenium и/или Playwright)."
  fi
  detail "Ручной чек-лист: docs/ManualUiScenarios.md · tests/ui/checklist.md"
  return "$rc"
}

# ------------------------------------------------------------------ 5.2.5–5.2.7 нагрузка

cmd_kind_performance() {
  section "5.2.5 · Тестирование производительности (k6 performance.js)"
  cmd_load_smoke performance "$@"
}

cmd_kind_load() {
  section "5.2.6 · Нагрузочное тестирование (k6 nominal.js)"
  cmd_load_smoke nominal "$@"
}

cmd_kind_stress() {
  section "5.2.7 · Стресс-тестирование (k6 stress.js)"
  cmd_load_smoke stress "$@"
}

# ------------------------------------------------------------------ 5.2.8 Интеграционное

cmd_kind_integration() {
  section "5.2.8 · Интеграционное тестирование (com.karavany.integration.*)"
  kind_gradle_run "5.2.8 Интеграционные тесты (Testcontainers)" "com.karavany.integration.*" "$@"
}

# ------------------------------------------------------------------ 5.2.9 Безопасность

cmd_kind_security() {
  section "5.2.9 · Безопасность и права доступа"
  resolve_java_home
  resolve_gradle_user_home
  local rc=0

  kind_gradle_run "5.2.9 Матрица доступа и аутентификация: com.karavany.security.*" "com.karavany.security.*" || rc=1

  info "Статический анализ: SpotBugs + FindSecBugs (spotbugsMain + spotbugsHighGate)…"
  local started=$SECONDS
  if ( cd "$REPO_ROOT/backend" && ./gradlew spotbugsMain --console=plain ); then
    ok "spotbugsMain: гейт High пройден (находок High нет), $(format_duration $(( SECONDS - started )))."
  else
    err "spotbugsMain / spotbugsHighGate: есть находки High или ошибка сборки."
    rc=1
  fi
  detail "Отчёт: backend/build/reports/spotbugs/main.xml"

  if has_cmd npm; then
    info "Аудит зависимостей клиента: npm audit --audit-level=high…"
    if ( cd "$REPO_ROOT/frontend" && npm audit --audit-level=high ); then
      ok "npm audit: уязвимостей уровня high+ нет."
    else
      err "npm audit: есть уязвимости high+."
      rc=1
    fi
  else
    warn "npm не найден — npm audit пропущен (в CI выполняется отдельным job)."
  fi

  detail "ZAP и сетевой периметр «Гелиоса» — только на Гелиосе: tests/security/SEC-ops-checklist.md, scripts/tests/helios.sh"
  return "$rc"
}

# ------------------------------------------------------------------ 5.2.10 Отказы и восстановление

cmd_kind_recovery() {
  section "5.2.10 · Тестирование отказов и восстановления (автоматическая часть)"
  kind_gradle_run "5.2.10 Отказы: AuditDegradationTest + PostgresOutageTest" \
    "com.karavany.audit.AuditDegradationTest" "com.karavany.common.PostgresOutageTest" "$@"
  detail "Ручные сценарии REC-01…REC-06 — tests/failure/README.md (отдельный стенд); локально не запускаются."
}

# ------------------------------------------------------------------ 5.2.11 Конфигурационное

cmd_kind_configuration() {
  section "5.2.11 · Конфигурационное тестирование (матрица конфигураций)"
  kind_gradle_run "5.2.11 Матрица конфигураций: ClientConfigMatrixTest + MongoTimeoutConfigTest" \
    "com.karavany.config.ClientConfigMatrixTest" "com.karavany.common.health.MongoTimeoutConfigTest" "$@"
  detail "Профили desktop/mobile проверяются в 5.2.4 (scripts/tests/ui.sh); Firefox/Opera/256×128 — не автоматизированы."
}

# ------------------------------------------------------------------ 5.2.12 Установка (Гелиос)

cmd_kind_helios() {
  section "5.2.12 · Установка и обновление на «Гелиосе» — на этой машине не запускается"
  cat <<'EOF'
  Вид 5.2.12 (плюс серверные части 5.2.9–5.2.11) выполняется только на «Гелиосе»:
  нужны SSH-доступ под учётной записью проекта, FreeBSD/nginx/PostgreSQL/MongoDB и релизный пакет.
  На локальной машине разработчика эти проверки не запускаются (результаты — только с Гелиоса).

  Что выполнить на Гелиосе (по порядку):
    1. tests/install/INSTALL-checklist.md      — INSTALL-01…INSTALL-05: установка, параметры, health, вход, реестр.
    2. tests/security/SEC-ops-checklist.md     — SEC-05: адреса прослушивания, SSH-туннель, HTTPS, cookie.
    3. scripts/helios/README.md                — обновление: update.sh --check, --dry-run, update; откат; backup/stop.
    4. tests/failure/REC-01…REC-06 (README.md) — сценарии отказа/восстановления на стенде Гелиоса (серверная часть).

  Скрипты управления на Гелиосе: scripts/helios/{update.sh,backup.sh,stop.sh,update-check.py}
  (копируются в ~/karavany/; локально не запускаются — требуют действующего развёртывания).
EOF
  detail "Локальные виды (5.2.1–5.2.11) запускаются своими скриптами: см. scripts/tests/README.md"
  ok "5.2.12: локально пропущено (Гелиос)."
  return 0
}

# ------------------------------------------------------------------ одиночный тест

cmd_kind_single() {
  local target="${1:-}"
  if [[ -z "$target" ]]; then
    err "Укажите класс или метод: ./scripts/tests/single.sh com.karavany.cycle.CaravanCycleTest [метод]"
    return 2
  fi
  shift || true
  section "Одиночный backend-тест: $target"
  resolve_java_home
  resolve_gradle_user_home
  local started=$SECONDS rc=0
  ( cd "$REPO_ROOT/backend" && ./gradlew test --console=plain --tests "$target" "$@" ) || rc=$?
  local elapsed=$(( SECONDS - started ))
  if (( rc == 0 )); then
    ok "Одиночный тест ${target} пройден за $(format_duration "$elapsed")."
  else
    err "Одиночный тест ${target} упал: код Gradle $rc, $(format_duration "$elapsed")."
  fi
  junit_summary
  detail "JUnit HTML: backend/build/reports/tests/test/index.html"
  return "$rc"
}
