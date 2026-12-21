#!/usr/bin/env bash
# Общие помощники scripts/run-tests.sh: вывод, URL стенда, HTTP-проверки.
# Подключается через source; самостоятельно не запускается.
# Совместимо с bash 3.2 (macOS): без mapfile/associative arrays/[[ -v ]].

if [[ -t 1 && -z "${NO_COLOR:-}" ]]; then
  C_RESET=$'\033[0m'
  C_BOLD=$'\033[1m'
  C_DIM=$'\033[2m'
  C_RED=$'\033[31m'
  C_GREEN=$'\033[32m'
  C_YELLOW=$'\033[33m'
  C_BLUE=$'\033[34m'
else
  C_RESET='' C_BOLD='' C_DIM='' C_RED='' C_GREEN='' C_YELLOW='' C_BLUE=''
fi

info()    { printf '%s▸ %s%s\n' "$C_BLUE" "$*" "$C_RESET"; }
ok()      { printf '%s✔ %s%s\n' "$C_GREEN" "$*" "$C_RESET"; }
warn()    { printf '%s! %s%s\n' "$C_YELLOW" "$*" "$C_RESET" >&2; }
err()     { printf '%s✘ %s%s\n' "$C_RED" "$*" "$C_RESET" >&2; }
die()     { err "$*"; exit 1; }
detail()  { printf '%s    %s%s\n' "$C_DIM" "$*" "$C_RESET"; }
section() { printf '\n%s━━ %s ━━%s\n' "$C_BOLD" "$*" "$C_RESET"; }

has_cmd() { command -v "$1" >/dev/null 2>&1; }

# URL web-клиента (Vite): база Playwright и /api/health через прокси frontend.
e2e_base_url() {
  local u="${E2E_BASE_URL:-http://127.0.0.1:5173}"
  while [[ "$u" == */ ]]; do u="${u%/}"; done
  printf '%s' "$u"
}

# URL backend: BACKEND_URL, иначе тот же хост, что у E2E_BASE_URL, порт 8080.
backend_url() {
  local u
  if [[ -n "${BACKEND_URL:-}" ]]; then
    u="$BACKEND_URL"
    while [[ "$u" == */ ]]; do u="${u%/}"; done
    printf '%s' "$u"
    return 0
  fi
  u="$(e2e_base_url)"
  local scheme="${u%%://*}" rest host
  rest="${u#*://}"
  host="${rest%%/*}"
  host="${host%%:*}"
  printf '%s://%s:8080' "$scheme" "$host"
}

# HTTP-код URL (000 при ошибке соединения). Никогда не роняет скрипт из-за set -e.
http_status() {
  curl -sS -o /dev/null -w '%{http_code}' --max-time "${HTTP_TIMEOUT:-5}" "$1" 2>/dev/null || true
}

# Тело GET <BASE>/api/health (пусто при ошибке).
health_body() {
  curl -fsS --max-time "${HTTP_TIMEOUT:-5}" "$1/api/health" 2>/dev/null || true
}

# Стенд готов, если /api/health отвечает status=ok, postgres=up, mongo=up
# (ровно это проверяет tests/e2e/support/global-setup.ts).
health_ok() {
  local body
  body="$(health_body "$1")"
  [[ -n "$body" ]] || return 1
  printf '%s' "$body" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"ok"' || return 1
  printf '%s' "$body" | grep -Eq '"postgres"[[:space:]]*:[[:space:]]*"up"' || return 1
  printf '%s' "$body" | grep -Eq '"mongo"[[:space:]]*:[[:space:]]*"up"' || return 1
  return 0
}

# Ожидание health: wait_health URL ТАЙМАУТ_С. 0 — готов, 1 — таймаут.
wait_health() {
  local base="$1" timeout="${2:-240}" deadline now
  deadline=$(( $(date +%s) + timeout ))
  while :; do
    if health_ok "$base"; then
      printf '\n'
      return 0
    fi
    now=$(date +%s)
    if (( now >= deadline )); then
      printf '\n'
      return 1
    fi
    printf '.'
    sleep 2
  done
}

# Строковое поле JSON-ответа health: health_field BODY KEY [first|last].
health_field() {
  local body="$1" key="$2" which="${3:-first}" out
  out="$(printf '%s' "$body" | grep -o "\"$key\"[[:space:]]*:[[:space:]]*\"[^\"]*\"" | sed 's/.*:[[:space:]]*"\(.*\)"/\1/' || true)"
  if [[ "$which" == last ]]; then printf '%s' "$out" | tail -1; else printf '%s' "$out" | head -1; fi
}

# Секунды → «1 мин 05 с» / «20 с».
format_duration() {
  local s="$1"
  if (( s >= 60 )); then
    printf '%d мин %02d с' $(( s / 60 )) $(( s % 60 ))
  else
    printf '%d с' "$s"
  fi
}
