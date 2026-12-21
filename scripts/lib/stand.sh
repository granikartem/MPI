#!/usr/bin/env bash
# Стенд: status / up / down и автозапуск для Playwright. Подключается после common.sh.

# Диагностика: frontend, /api/health через frontend, прямой backend, docker-контейнеры.
# Код возврата: 0 — стенд готов к Playwright, 2 — не готов.
stand_status() {
  section "Стенд «Караваны»"
  local base backend base_code back_code body healthy=0
  base="$(e2e_base_url)"
  backend="$(backend_url)"
  printf '  Репозиторий : %s\n' "$REPO_ROOT"
  printf '  Frontend    : %s\n' "$base"
  printf '  Backend     : %s\n' "$backend"

  base_code="$(http_status "$base/")"
  back_code="$(http_status "$backend/api/health")"
  if health_ok "$base"; then healthy=1; fi

  printf '\n'
  if [[ "$base_code" == 200 || "$base_code" == 304 ]]; then
    ok "Frontend доступен: $base/ → HTTP $base_code"
  else
    err "Frontend недоступен: $base/ → HTTP $base_code"
  fi

  body="$(health_body "$base")"
  if [[ -n "$body" ]]; then
    printf '  /api/health: status=%s postgres=%s mongo=%s\n' \
      "$(health_field "$body" status last)" \
      "$(health_field "$body" postgres)" \
      "$(health_field "$body" mongo)"
  fi
  if (( healthy == 1 )); then
    ok "API здоров: $base/api/health → status=ok, postgres=up, mongo=up"
  elif [[ -n "$body" ]]; then
    err "API отвечает, но не готов: $(printf '%s' "$body" | cut -c1-240)"
  else
    err "API недоступен: $base/api/health (HTTP $base_code)"
  fi
  if [[ "$back_code" != 200 ]]; then
    detail "Прямой backend $backend/api/health → HTTP $back_code (Playwright проверяет /api/health через frontend)"
  fi

  printf '\n  Docker / compose:\n'
  if ! has_cmd docker; then
    detail "docker не найден в PATH — состояние контейнеров не проверялось."
  elif ! docker info >/dev/null 2>&1; then
    detail "Docker Engine недоступен — состояние контейнеров не проверялось."
  else
    local ps_out mpi_out
    ps_out="$( cd "$REPO_ROOT" && docker compose ps 2>/dev/null || true )"
    if [[ -n "$ps_out" ]]; then
      printf '%s\n' "$ps_out" | sed 's/^/    /'
    else
      detail "Контейнеров compose-проекта нет (стенд поднят не через compose)."
    fi
    mpi_out="$(docker ps --filter 'name=mpi-' --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}\t{{.Ports}}' 2>/dev/null || true)"
    if [[ -n "$mpi_out" ]]; then
      printf '\n  Контейнеры mpi-*:\n'
      printf '%s\n' "$mpi_out" | sed 's/^/    /'
    fi
  fi

  printf '\n'
  if (( healthy == 1 )); then
    ok "Стенд готов к Playwright (E2E_BASE_URL=$base)."
    return 0
  fi
  err "Стенд НЕ готов. Поднимите его: make up (или docker compose up -d --build) и дождитесь /api/health → ok."
  detail "Если порты заняты (в этом окружении занят 5432) — см. docs/TestScripts.md, раздел «Стенд и порты»."
  return 2
}

# Поднять стенд через docker compose (идемпотентно: здоровый стенд не трогает).
stand_up() {
  local base
  base="$(e2e_base_url)"
  if health_ok "$base"; then
    ok "Стенд уже запущен и здоров: $base/api/health → ok"
    return 0
  fi
  if [[ "${DRY_RUN:-0}" == 1 ]]; then
    info "[dry-run] docker compose up -d --build, затем ожидание $base/api/health (HEALTH_TIMEOUT=${HEALTH_TIMEOUT:-240} с)"
    return 0
  fi
  has_cmd docker || die "docker не найден в PATH — установите Docker Desktop / Docker Engine или используйте уже поднятый стенд (E2E_BASE_URL / E2E_NO_AUTOSTART=1)."
  docker info >/dev/null 2>&1 || die "Docker Engine недоступен (Docker Desktop не запущен?). Запустите Docker или используйте уже поднятый стенд."

  info "Поднимаю стенд: docker compose up -d --build (первая сборка может занять несколько минут)..."
  local rc=0
  ( cd "$REPO_ROOT" && docker compose up -d --build ) || rc=$?
  if (( rc != 0 )); then
    err "docker compose up завершился с кодом $rc."
    detail "Если порт 5432/27017/8080/5173/8089 занят другим процессом — compose не сможет стартовать."
    detail "В этом окружении порт 5432 занят чужим postgres: используйте уже поднятый стенд (make status), см. docs/TestScripts.md."
    detail "Логи: docker compose logs --tail=100 backend frontend"
    return "$rc"
  fi

  local timeout="${HEALTH_TIMEOUT:-240}"
  info "Ожидаю готовность: $base/api/health (таймаут ${timeout} с)..."
  if ! wait_health "$base" "$timeout"; then
    err "Стенд не стал готов за ${timeout} с."
    ( cd "$REPO_ROOT" && docker compose ps ) || true
    detail "Логи: docker compose logs --tail=100 backend frontend"
    detail "Увеличьте HEALTH_TIMEOUT (сейчас ${timeout} с) или проверьте: curl -s $base/api/health"
    return 1
  fi
  ok "Стенд готов: $base (status=ok, postgres=up, mongo=up)"
}

# Остановить compose-стенд. Volumes сохраняются; хост-процессы и чужие контейнеры не трогаются.
stand_down() {
  if [[ "${DRY_RUN:-0}" == 1 ]]; then
    info "[dry-run] docker compose down (volumes сохраняются)"
    return 0
  fi
  has_cmd docker || die "docker не найден в PATH."
  docker info >/dev/null 2>&1 || die "Docker Engine недоступен."

  local running rc=0
  running="$( cd "$REPO_ROOT" && docker compose ps -q 2>/dev/null || true )"
  if [[ -z "$running" ]]; then
    ok "Compose-стенд не запущен — останавливать нечего."
    detail "Хост-процессы backend/frontend и контейнеры других проектов не затрагиваются."
    return 0
  fi

  info "Останавливаю сервисы compose-проекта «$(basename "$REPO_ROOT")» (volumes с данными сохраняются):"
  ( cd "$REPO_ROOT" && docker compose ps ) | sed 's/^/    /' || true
  ( cd "$REPO_ROOT" && docker compose down ) || rc=$?
  if (( rc != 0 )); then
    err "docker compose down завершился с кодом $rc."
    return "$rc"
  fi
  ok "Compose-стенд остановлен. Volumes сохранены (down выполнен без -v)."
  warn "Хост-процессы backend/frontend скрипт не останавливает; контейнеры других проектов (например mpi-e2e-*) не затрагиваются."
}

# Автозапуск стенда для e2e: если health уже отвечает — просто используем его.
ensure_stand_for_e2e() {
  local base
  base="$(e2e_base_url)"
  if health_ok "$base"; then
    ok "Стенд доступен: $base/api/health → ok"
    return 0
  fi
  if [[ "${E2E_NO_AUTOSTART:-0}" == 1 ]]; then
    warn "Стенд недоступен ($base/api/health), E2E_NO_AUTOSTART=1 — автозапуск отключён."
    die "Поднимите стенд: make up, или задайте рабочий E2E_BASE_URL (сейчас $base)."
  fi
  case "$base" in
    http://127.0.0.1:5173|http://localhost:5173) ;;
    *)
      die "Стенд недоступен: $base/api/health. Автозапуск docker compose предусмотрен только для http://127.0.0.1:5173 (сейчас E2E_BASE_URL=$base). Поднимите стенд вручную или проверьте адрес."
      ;;
  esac
  warn "Стенд не отвечает на $base/api/health — поднимаю docker compose (E2E_NO_AUTOSTART=1 отключает автозапуск)..."
  stand_up || die "Не удалось поднять стенд для e2e. См. docs/TestScripts.md → «Стенд и порты»."
  health_ok "$base" || die "После docker compose up стенд не отвечает: $base/api/health. См. docker compose logs backend frontend."
  ok "Стенд готов: $base"
}
