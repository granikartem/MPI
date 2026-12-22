#!/usr/bin/env bash
# Playwright E2E: окружение, зависимости, браузер, автозапуск стенда, прогон, отчёты.
# Подключается после common.sh и stand.sh.

e2e_dir() { printf '%s' "$REPO_ROOT/tests/e2e"; }

# Значения по умолчанию для Playwright (см. tests/e2e/README.md и support/api.ts).
apply_e2e_env_defaults() {
  export E2E_BASE_URL="$(e2e_base_url)"
  export E2E_WORKERS="${E2E_WORKERS:-2}"
  export E2E_ADMIN_LOGIN="${E2E_ADMIN_LOGIN:-admin}"
  export E2E_ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-admin}"
  export E2E_PASSWORD="${E2E_PASSWORD:-Passw0rd-e2e}"
  export E2E_WALKTHROUGH_DIR="${E2E_WALKTHROUGH_DIR:-walkthrough}"
}

# Путь к Chromium, который Playwright считает текущим (с учётом PLAYWRIGHT_BROWSERS_PATH).
print_chromium_path() {
  local dir
  dir="$(e2e_dir)"
  ( cd "$dir" && node -e "const {chromium}=require('playwright-core'); process.stdout.write(chromium.executablePath())" 2>/dev/null ) || true
}

# Зависимости: node_modules (npm ci при отсутствии), Chromium (install при отсутствии).
ensure_e2e_deps() {
  local dir exe
  dir="$(e2e_dir)"
  has_cmd node || die "Node.js не найден в PATH — для Playwright нужен Node 20+."
  has_cmd npm || die "npm не найден в PATH — для Playwright нужен npm."

  if [[ ! -x "$dir/node_modules/.bin/playwright" ]]; then
    info "tests/e2e/node_modules отсутствуют — выполняю npm ci..."
    ( cd "$dir" && npm ci ) || die "npm ci завершился с ошибкой (см. вывод выше)."
    ok "Зависимости Playwright установлены (npm ci)."
  fi

  exe="$(print_chromium_path)"
  if [[ -z "$exe" || ! -x "$exe" ]]; then
    # В этом окружении браузеры лежат в tests/e2e/node_modules (PLAYWRIGHT_BROWSERS_PATH=0).
    if [[ -z "${PLAYWRIGHT_BROWSERS_PATH:-}" && -d "$dir/node_modules/playwright-core/.local-browsers" ]]; then
      export PLAYWRIGHT_BROWSERS_PATH=0
      detail "Найдены локальные браузеры в node_modules → PLAYWRIGHT_BROWSERS_PATH=0"
      exe="$(print_chromium_path)"
    fi
  fi
  if [[ -z "$exe" || ! -x "$exe" ]]; then
    info "Chromium для Playwright не найден — выполняю npx playwright install chromium..."
    ( cd "$dir" && npx playwright install chromium ) || die "Не удалось установить Chromium для Playwright."
    exe="$(print_chromium_path)"
  fi
  if [[ -z "$exe" || ! -x "$exe" ]]; then
    die "Chromium для Playwright не найден (путь: ${exe:-не определён}). Выполните: cd tests/e2e && npx playwright install chromium"
  fi
  detail "Chromium: $exe"
}

# Параллельный Playwright опасен: у прогонов общие tests/e2e/artifacts/test-results и
# playwright-report, и второй прогон очищает артефакты первого (ENOENT в trace/скриншотах).
# Не блокируем запуск (вдруг это чужой долгий прогон), но громко предупреждаем.
warn_if_parallel_playwright() {
  has_cmd pgrep || return 0
  local others
  others="$(pgrep -fl 'playwright.*test' 2>/dev/null || true)"
  if [[ -n "$others" ]]; then
    warn "Обнаружен другой процесс Playwright — у прогонов общие tests/e2e/artifacts и playwright-report:"
    printf '%s\n' "$others" | sed 's/^/      /' >&2
    warn "Возможны ENOENT в артефактах и перезапись отчёта. Дождитесь завершения чужого прогона (или согласуйте окно)."
  fi
}

# Короткая сводка из artifacts/results.json (пишется json-репортёром Playwright).
playwright_stats() {
  local f
  f="$(e2e_dir)/artifacts/results.json"
  [[ -f "$f" ]] || return 0
  has_cmd node || return 0
  node -e 'const r=require(process.argv[1]); const s=r.stats||{}; const g=(k)=>s[k]==null?"?":s[k]; console.log("    Playwright: expected "+g("expected")+", unexpected "+g("unexpected")+", skipped "+g("skipped")+", flaky "+g("flaky")+", длительность "+((s.duration||0)/1000).toFixed(0)+" с");' "$f" 2>/dev/null || true
}

# Собрать галерею шагов walkthrough/index.html из снимков ui.snap() (после e2e).
build_walkthrough() {
  local dir wdir
  dir="$(e2e_dir)"
  wdir="${E2E_WALKTHROUGH_DIR:-walkthrough}"
  case "$wdir" in
    /*) ;;
    *) wdir="$dir/$wdir" ;;
  esac
  if [[ ! -d "$wdir" ]]; then
    warn "Каталог walkthrough не найден ($wdir) — сначала выполните make e2e (снимки делаются во время прогона)."
    return 1
  fi
  ( cd "$dir" && node scripts/build-walkthrough.mjs ) || return 1
  ok "Галерея walkthrough: $wdir/index.html"
}

# Прогон Playwright: run_e2e_suite <заголовок> <project|""> <grep|""> [доп. аргументы playwright]
run_e2e_suite() {
  local label="$1" project="$2" grep="$3"
  shift 3
  section "Playwright: $label"
  apply_e2e_env_defaults
  ensure_stand_for_e2e
  ensure_e2e_deps

  local dir args=()
  dir="$(e2e_dir)"
  if [[ -n "$project" ]]; then args+=("--project=$project"); fi
  if [[ -n "$grep" ]]; then args+=("--grep" "$grep"); fi

  info "E2E_BASE_URL=$E2E_BASE_URL · E2E_WORKERS=$E2E_WORKERS · admin=$E2E_ADMIN_LOGIN"
  detail "HTML-отчёт: tests/e2e/playwright-report/index.html · JSON: tests/e2e/artifacts/results.json"
  warn_if_parallel_playwright
  rm -f "$dir/artifacts/results.json"
  local started=$SECONDS rc=0
  ( cd "$dir" && npx playwright test ${args[@]+"${args[@]}"} "$@" ) || rc=$?
  local elapsed=$(( SECONDS - started ))
  playwright_stats
  if (( rc == 0 )); then
    ok "Playwright: $label — успешно за $(format_duration "$elapsed")."
  else
    err "Playwright: $label — код $rc, $(format_duration "$elapsed")."
    detail "HTML-отчёт: tests/e2e/playwright-report/index.html"
    detail "Трассы упавших: tests/e2e/artifacts/test-results/"
    detail "Повтор одного UC с показом браузера: ./scripts/run-tests.sh e2e:uc \"UC-7\" --headed"
  fi
  return "$rc"
}

cmd_e2e() {
  run_e2e_suite "все 96 тестов (34 UC × desktop/mobile)" "" "" "$@" || return $?
  if build_walkthrough; then :; else warn "Галерея walkthrough не собрана — выполните make walkthrough вручную."; fi
  cmd_report
  return 0
}

cmd_e2e_desktop() {
  run_e2e_suite "desktop 1024×768 (48 тестов)" "desktop" "" "$@"
}

cmd_e2e_mobile() {
  run_e2e_suite "mobile Pip-Boy 512×256 (48 тестов)" "mobile" "" "$@"
}

cmd_e2e_uc() {
  local grep=""
  if [[ "${1:-}" == "--" ]]; then
    shift
    grep="${1:-}"
  else
    grep="${1:-}"
  fi
  if [[ -n "$grep" ]]; then shift; fi
  if [[ -z "$grep" ]]; then
    err "Не указан фильтр UC."
    detail 'Примеры: ./scripts/run-tests.sh e2e:uc -- "UC-7" · make e2e-uc UC="UC-7"'
    return 2
  fi
  run_e2e_suite "UC по фильтру «${grep}» (оба проекта)" "" "$grep" "$@"
}

cmd_e2e_install() {
  section "Playwright: установка зависимостей и Chromium"
  apply_e2e_env_defaults
  ensure_e2e_deps
  ok "Готово: можно запускать make e2e."
}

cmd_walkthrough() {
  section "Walkthrough: галерея шагов"
  export E2E_WALKTHROUGH_DIR="${E2E_WALKTHROUGH_DIR:-walkthrough}"
  has_cmd node || die "Node.js не найден в PATH."
  build_walkthrough || die "Не удалось собрать walkthrough. Сначала выполните make e2e."
}

# Печать пути отчёта: report_path <подпись> <путь>.
report_path() {
  local label="$1" path="$2"
  if [[ -e "$path" ]]; then
    printf '  %s✔ %s%s: %s\n' "$C_GREEN" "$label" "$C_RESET" "$path"
  else
    printf '  %s· %s: %s (пока нет)%s\n' "$C_DIM" "$label" "$path" "$C_RESET"
  fi
}

cmd_report() {
  local open=0 html
  if [[ "${1:-}" == "--open" || "${REPORT_OPEN:-0}" == 1 ]]; then open=1; fi
  export E2E_WALKTHROUGH_DIR="${E2E_WALKTHROUGH_DIR:-walkthrough}"

  section "Отчёты и артефакты"
  local e2e wdir
  e2e="$(e2e_dir)"
  wdir="$E2E_WALKTHROUGH_DIR"
  case "$wdir" in
    /*) ;;
    *) wdir="$e2e/$wdir" ;;
  esac
  report_path "Playwright HTML" "$e2e/playwright-report/index.html"
  report_path "Playwright JSON" "$e2e/artifacts/results.json"
  report_path "Playwright traces" "$e2e/artifacts/test-results"
  report_path "Walkthrough" "$wdir/index.html"
  report_path "Backend JUnit HTML" "$REPO_ROOT/backend/build/reports/tests/test/index.html"
  report_path "JaCoCo" "$REPO_ROOT/backend/build/reports/jacoco/test/html/index.html"
  report_path "k6 smoke" "$REPO_ROOT/tests/load/results/${LOAD_REVISION:-smoke-local}"
  printf '\n'
  detail "Открыть HTML Playwright: make report OPEN=1"
  detail "Пересобрать walkthrough: make walkthrough · очистить отчёты: make clean-reports"

  if (( open == 1 )); then
    html="$e2e/playwright-report/index.html"
    if [[ ! -f "$html" ]]; then
      err "HTML-отчёт Playwright не найден — сначала выполните make e2e."
      return 1
    fi
    if has_cmd open; then
      open "$html" && ok "Открываю: $html"
    elif has_cmd xdg-open; then
      xdg-open "$html" >/dev/null 2>&1 &
      ok "Открываю: $html"
    else
      warn "Не найден open/xdg-open — откройте файл вручную: $html"
    fi
  fi
  return 0
}

# Удалить только сгенерированные отчёты/артефакты; исходники, node_modules и БД не трогает.
cmd_clean_reports() {
  section "Очистка отчётов и артефактов"
  local targets=(
    "tests/e2e/playwright-report"
    "tests/e2e/artifacts"
    "tests/e2e/walkthrough"
    "backend/build/reports/tests"
    "backend/build/test-results"
    "backend/build/reports/jacoco"
    "backend/build/ui-evidence"
    "tests/load/results/${LOAD_REVISION:-smoke-local}"
  )
  local t p
  for t in "${targets[@]}"; do
    p="$REPO_ROOT/$t"
    case "$p" in
      "$REPO_ROOT"/*) ;;
      *) die "Отказ: небезопасный путь $p" ;;
    esac
    if [[ -e "$p" ]]; then
      rm -rf -- "$p"
      ok "Удалено: $t"
    else
      detail "Нет: $t"
    fi
  done
  ok "Отчёты очищены. Исходники, node_modules, БД и прочие результаты нагрузочных прогонов не затронуты."
}
