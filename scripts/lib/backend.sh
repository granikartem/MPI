#!/usr/bin/env bash
# Backend: unit / integration / ui / полный прогон Gradle. Подключается после common.sh.
#
# Классы тестов классифицируются по исходникам (backend/src/test/java), а не по имени:
#   ui          — пакет com.karavany.ui.* (Selenium);
#   integration — пакет com.karavany.integration.*, наследники *IntegrationTestBase /
#                 IntegrationGapsTestBase / UiTestBase либо использование Testcontainers /
#                 SharedContainers / @SpringBootTest и т.п.;
#   unit        — всё остальное.
# Так в unit не попадают интеграционные классы без суффикса IntegrationTest
# (AuditDegradationTest, CaravanCycleTest, DatabaseScriptsTest, PostgresOutageTest,
# security/*AccessTest), которые лежат в «обычных» пакетах.

# JDK 21: JAVA_HOME из окружения, иначе /usr/libexec/java_home -v 21 (macOS), иначе java из PATH.
resolve_java_home() {
  if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
    detail "JAVA_HOME=$JAVA_HOME"
    return 0
  fi
  if [[ -n "${JAVA_HOME:-}" ]]; then
    warn "JAVA_HOME=$JAVA_HOME не содержит bin/java — ищу JDK 21 автоматически."
    unset JAVA_HOME
  fi
  if [[ -x /usr/libexec/java_home ]]; then
    local jh
    jh="$(/usr/libexec/java_home -v 21 2>/dev/null || true)"
    if [[ -n "$jh" ]]; then
      export JAVA_HOME="$jh"
      detail "JAVA_HOME=$JAVA_HOME (JDK 21 найден через /usr/libexec/java_home)"
      return 0
    fi
  fi
  if has_cmd java; then
    local ver
    ver="$(java -version 2>&1 | head -1)"
    case "$ver" in
      *'"21.'*|*'"21"'*) detail "Java 21 из PATH: $ver"; return 0 ;;
    esac
  fi
  die "JDK 21 не найден. Установите JDK 21 или задайте JAVA_HOME=/путь/к/jdk-21 (backend собирается toolchain 21)."
}

# GRADLE_USER_HOME: из окружения; иначе ~/.gradle, если он доступен на запись;
# иначе запасной каталог (по умолчанию /tmp/gradle-home-backend-gaps — так работает
# в песочнице, где ~/.gradle только для чтения). При необходимости кэш клонируется из ~/.gradle.
resolve_gradle_user_home() {
  if [[ -n "${GRADLE_USER_HOME:-}" ]]; then
    mkdir -p "$GRADLE_USER_HOME" 2>/dev/null || true
    detail "GRADLE_USER_HOME=$GRADLE_USER_HOME"
    return 0
  fi
  if [[ ! -e "$HOME/.gradle" ]]; then
    # Штатный случай: Gradle сам создаст ~/.gradle.
    return 0
  fi
  local probe="$HOME/.gradle/.write-probe-$$"
  if ( : > "$probe" ) 2>/dev/null; then
    rm -f "$probe"
    detail "GRADLE_USER_HOME=~/.gradle (по умолчанию)"
    return 0
  fi

  # ~/.gradle недоступен на запись (например, песочница агента).
  local fallback="${GRADLE_USER_HOME_FALLBACK:-/tmp/gradle-home-backend-gaps}"
  if [[ ! -d "$fallback/caches" ]]; then
    mkdir -p "$fallback" 2>/dev/null || die "Не удалось создать $fallback. Задайте GRADLE_USER_HOME вручную."
    if [[ -r "$HOME/.gradle/caches" ]] && cp -cR "$HOME/.gradle/caches" "$fallback/" 2>/dev/null; then
      cp -cR "$HOME/.gradle/wrapper" "$fallback/" 2>/dev/null || true
      detail "Кэш Gradle склонирован из ~/.gradle в $fallback (APFS clone)."
    fi
  fi
  export GRADLE_USER_HOME="$fallback"
  warn "~/.gradle недоступен на запись — использую GRADLE_USER_HOME=$GRADLE_USER_HOME"
}

# Строки «группа<TAB>FQCN» для всех *Test.java в backend/src/test/java.
discover_backend_tests() {
  local root="$REPO_ROOT/backend/src/test/java" rel f fqcn group
  while IFS= read -r f; do
    rel="${f#"$root"/}"
    fqcn="${rel%.java}"
    fqcn="${fqcn//\//.}"
    if [[ "$rel" == com/karavany/ui/* ]]; then
      group=ui
    elif [[ "$rel" == com/karavany/integration/* ]] || \
         grep -qE '(Integration|Ui)TestBase|IntegrationGapsTestBase|SharedContainers|org\.testcontainers|@SpringBootTest|@WebMvcTest|@DataJpaTest|@SpringJUnitConfig|@ContextConfiguration|SpringExtension' "$f"; then
      group=integration
    else
      group=unit
    fi
    printf '%s\t%s\n' "$group" "$fqcn"
  done < <(find "$root" -type f -name '*Test.java' | LC_ALL=C sort)
}

# Заполняет глобальный массив SELECTED_TESTS классами группы $1 (unit|integration|ui).
SELECTED_TESTS=()
collect_backend_group() {
  local wanted="$1" group fqcn
  SELECTED_TESTS=()
  while IFS=$'\t' read -r group fqcn; do
    if [[ "$group" == "$wanted" ]]; then
      SELECTED_TESTS+=("$fqcn")
    fi
  done < <(discover_backend_tests)
}

# Сводка по JUnit XML последнего прогона (backend/build/test-results/test).
junit_summary() {
  local dir="$REPO_ROOT/backend/build/test-results/test" f line n
  local t=0 fl=0 er=0 sk=0 cls=0 tm="0"
  local files=()
  if [[ -d "$dir" ]]; then
    for f in "$dir"/TEST-*.xml; do
      if [[ -f "$f" ]]; then files+=("$f"); fi
    done
  fi
  if (( ${#files[@]} == 0 )); then
    detail "JUnit XML не найден (тесты не запускались)."
    return 0
  fi
  for f in "${files[@]}"; do
    line="$(grep -m1 '<testsuite ' "$f" || true)"
    [[ -n "$line" ]] || continue
    cls=$(( cls + 1 ))
    n="$(printf '%s\n' "$line" | sed -n 's/.* tests="\([0-9][0-9]*\)".*/\1/p')"; t=$(( t + ${n:-0} ))
    n="$(printf '%s\n' "$line" | sed -n 's/.* failures="\([0-9][0-9]*\)".*/\1/p')"; fl=$(( fl + ${n:-0} ))
    n="$(printf '%s\n' "$line" | sed -n 's/.* errors="\([0-9][0-9]*\)".*/\1/p')"; er=$(( er + ${n:-0} ))
    n="$(printf '%s\n' "$line" | sed -n 's/.* skipped="\([0-9][0-9]*\)".*/\1/p')"; sk=$(( sk + ${n:-0} ))
    n="$(printf '%s\n' "$line" | sed -n 's/.* time="\([0-9.][0-9.]*\)".*/\1/p')"
    tm="$(awk -v a="$tm" -v b="${n:-0}" 'BEGIN { printf "%.1f", a + b }')"
  done
  if (( fl + er > 0 )); then
    printf '%s    JUnit: классов %d, тестов %d, падений %d, ошибок %d, пропущено %d, время %s с%s\n' \
      "$C_RED" "$cls" "$t" "$fl" "$er" "$sk" "$tm" "$C_RESET"
  else
    detail "JUnit: классов $cls, тестов $t, падений $fl, ошибок $er, пропущено $sk, время $tm с"
  fi
}

# Общий запуск Gradle-группы: run_gradle_group <unit|integration|ui> <заголовок> [доп. аргументы Gradle]
run_gradle_group() {
  local group="$1" title="$2"
  shift 2
  section "Backend: $title"
  resolve_java_home
  resolve_gradle_user_home

  if [[ "$group" == integration ]]; then
    if ! has_cmd docker || ! docker info >/dev/null 2>&1; then
      die "Для интеграционных тестов нужен Docker: Testcontainers поднимает PostgreSQL 16, MongoDB 7 и WireMock. Docker недоступен."
    fi
    detail "Docker доступен: тесты поднимут собственные контейнеры (Testcontainers), рабочий стенд не затрагивается."
  fi
  if [[ "$group" == ui && ! -d "$REPO_ROOT/frontend/node_modules" ]]; then
    warn "frontend/node_modules отсутствуют — Selenium UI-тестам они нужны: cd frontend && npm ci"
  fi

  collect_backend_group "$group"
  local count=${#SELECTED_TESTS[@]}
  if (( count == 0 )); then
    die "Не найдено ни одного теста группы «${group}» в backend/src/test/java."
  fi
  local args=() t
  for t in "${SELECTED_TESTS[@]}"; do
    args+=(--tests "$t")
  done
  info "Группа «${group}»: классов $count (остальные группы исключены)."
  if [[ "${VERBOSE:-0}" == 1 ]]; then
    printf '      %s\n' "${SELECTED_TESTS[@]}"
    detail "Выбор групп: $(discover_backend_tests | awk -F'\t' '{c[$1]++} END {for (g in c) printf "%s=%d ", g, c[g]}')"
  fi

  local started=$SECONDS rc=0
  ( cd "$REPO_ROOT/backend" && ./gradlew test --console=plain ${args[@]+"${args[@]}"} "$@" ) || rc=$?
  local elapsed=$(( SECONDS - started ))
  if (( rc == 0 )); then
    ok "Готово: $title — за $(format_duration "$elapsed")."
  else
    err "Провал: $title — код Gradle $rc, $(format_duration "$elapsed")."
  fi
  junit_summary
  detail "HTML-отчёт: backend/build/reports/tests/test/index.html"
  return "$rc"
}

cmd_unit() {
  run_gradle_group unit "модульные тесты (unit, без integration и UI)" "$@"
}

cmd_integration() {
  run_gradle_group integration "интеграционные тесты (Testcontainers)" "$@"
}

cmd_ui() {
  run_gradle_group ui "UI-тесты Selenium (Chromium)" "$@"
}

# Полный ./gradlew test: unit + integration + UI. Долго; для быстрых проверок есть unit/e2e.
cmd_backend() {
  section "Backend: полный прогон ./gradlew test (unit + integration + UI)"
  resolve_java_home
  resolve_gradle_user_home
  info "Полный прогон включает Testcontainers-интеграцию и Selenium UI — это долго (обычно 10+ мин)."
  detail "Быстрее по частям: make unit · make integration · make backend-ui"
  local started=$SECONDS rc=0
  ( cd "$REPO_ROOT/backend" && ./gradlew test --console=plain "$@" ) || rc=$?
  local elapsed=$(( SECONDS - started ))
  if (( rc == 0 )); then
    ok "Полный backend-прогон пройден за $(format_duration "$elapsed")."
  else
    err "Полный backend-прогон упал: код Gradle $rc, $(format_duration "$elapsed")."
  fi
  junit_summary
  detail "HTML-отчёт: backend/build/reports/tests/test/index.html; JaCoCo: backend/build/reports/jacoco/test/html/index.html"
  return "$rc"
}
