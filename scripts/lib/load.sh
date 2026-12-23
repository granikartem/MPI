#!/usr/bin/env bash
# Короткий k6-смоук tests/load: seed (SCALE=0.05, 3 дня истории, новый DATA_TAG) +
# один сценарий SHORT=1 (по умолчанию nominal, ~3–5 мин) + сверка журнала событий.
# Полный профиль 5.2.5–5.2.7 этим не подтверждается — см. docs/LoadTestSmokeReport.md.

cmd_load_smoke() {
  local script="${1:-${LOAD_SCRIPT:-nominal}}"
  if [[ $# -gt 0 ]]; then shift; fi
  local dir="$REPO_ROOT/tests/load"
  # Короткий режим (по умолчанию): SHORT=1, SCALE=0.05, 3 дня истории.
  # Полный профиль 5.2.5–5.2.7: LOAD_FULL=1 → SHORT=0, SCALE=1, HISTORY_DAYS=90 (долго: 40–80 мин).
  local full="${LOAD_FULL:-0}" short="${LOAD_SHORT:-1}" scale history
  if [[ "$full" == 1 || "$full" == true ]]; then
    short=0
    scale="${LOAD_SCALE:-1}"
    history="${LOAD_HISTORY_DAYS:-90}"
  else
    scale="${LOAD_SCALE:-0.05}"
    history="${LOAD_HISTORY_DAYS:-3}"
  fi
  local mode_label="короткий режим"
  if (( short == 0 )); then mode_label="полный профиль"; fi
  local seed="${LOAD_SEED:-20261213}"
  local revision="${LOAD_REVISION:-smoke-local}"
  local stamp data_tag run_tag resdir
  stamp="$(date +%m%d%H%M%S)"
  data_tag="${LOAD_TAG:-smoke$stamp}"
  run_tag="${LOAD_RUN_TAG:-run-$stamp}"
  resdir="$dir/results/$revision"
  local k6_image="${K6_IMAGE:-grafana/k6:latest}"

  section "k6: $script.js — $mode_label (SHORT=$short, SCALE=$scale)"

  if [[ ! -f "$dir/$script.js" ]]; then
    err "Нет сценария tests/load/$script.js. Доступны: nominal, performance, stress."
    return 2
  fi
  has_cmd node || die "Node.js не найден в PATH — нужен для seed.mjs и reconcile.mjs (Node 20+)."

  local backend seed_base
  backend="$(backend_url)"
  seed_base="${LOAD_SEED_BASE_URL:-$backend}"
  if ! health_ok "$backend"; then
    warn "Стенд не готов: $backend/api/health. Сначала поднимите его: make up (или используйте уже поднятый стенд)."
    die "load-smoke требует работающий backend ($backend)."
  fi

  local runner="${LOAD_RUNNER:-auto}" use_docker=0
  if [[ "$runner" == docker ]]; then
    use_docker=1
  elif [[ "$runner" == local ]]; then
    use_docker=0
    has_cmd k6 || die "LOAD_RUNNER=local, но k6 не найден в PATH."
  elif has_cmd k6; then
    use_docker=0
  else
    use_docker=1
  fi
  local k6_base
  if (( use_docker == 1 )); then
    has_cmd docker || die "k6 не найден в PATH, а docker недоступен. Установите k6 или Docker Desktop/Engine."
    docker info >/dev/null 2>&1 || die "Docker Engine недоступен — нужен для запуска k6 в контейнере ($k6_image)."
    k6_base="${LOAD_K6_BASE_URL:-http://host.docker.internal:8080}"
  else
    k6_base="${LOAD_K6_BASE_URL:-$backend}"
  fi

  info "Данные: DATA_TAG=$data_tag · RUN_TAG=$run_tag · SEED=$seed · SCALE=$scale · HISTORY_DAYS=$history"
  detail "Манифест: tests/load/results/$revision/manifest.json · журнал: tests/load/results/$revision/$script-events.log"
  detail "k6: $([[ $use_docker == 1 ]] && printf 'docker %s' "$k6_image" || printf 'локальный k6') · BASE_URL=$k6_base (из контейнера)"

  local seed_args=(--BASE_URL="$seed_base" --SEED="$seed" --SCALE="$scale" --HISTORY_DAYS="$history" --DATA_TAG="$data_tag" --OUT="results/$revision/manifest.json")
  if [[ -f "$resdir/manifest.json" ]]; then seed_args+=(--FORCE=1); fi

  local common_args=(-e BASE_URL="$k6_base" -e SEED="$seed" -e RUN_TAG="$run_tag" -e SCALE="$scale" -e SHORT="$short" -e DATA_MANIFEST="./results/$revision/manifest.json" -e REVISION="$revision" --log-output="file=results/$revision/$script-events.log")
  local docker_args=(run --rm -v "$dir:/scripts" -w /scripts)
  if [[ "$(uname -s)" == "Linux" ]]; then
    docker_args+=(--add-host=host.docker.internal:host-gateway)
  fi

  if [[ "${DRY_RUN:-0}" == 1 ]]; then
    info "[dry-run] mkdir -p tests/load/results/$revision"
    info "[dry-run] cd tests/load && node data/seed.mjs ${seed_args[*]}"
    if (( use_docker == 1 )); then
      info "[dry-run] docker ${docker_args[*]} $k6_image run ${common_args[*]} $script.js"
    else
      info "[dry-run] k6 run ${common_args[*]} $script.js"
    fi
    info "[dry-run] node data/reconcile.mjs results/$revision/$script-events.log"
    return 0
  fi

  mkdir -p "$resdir"
  if [[ -f "$resdir/manifest.json" ]]; then
    detail "Манифест уже есть — перезапишу (seed --FORCE=1, новый DATA_TAG=$data_tag)."
  fi

  info "1/3 Наполняю данные через REST (seed.mjs; ~1–2 с)..."
  local rc=0
  ( cd "$dir" && node data/seed.mjs ${seed_args[@]+"${seed_args[@]}"} ) || rc=$?
  if (( rc != 0 )); then
    err "seed.mjs завершился с кодом $rc — данные не созданы."
    detail "Если DATA_TAG уже использовался, задайте новый: LOAD_TAG=smoke$(date +%H%M%S) make load-smoke, либо не задавайте LOAD_TAG (по умолчанию уникальный)."
    return "$rc"
  fi
  ok "Данные подготовлены: tests/load/results/$revision/manifest.json"

  info "2/3 Запускаю k6 $script.js ($mode_label: SHORT=$short, SCALE=$scale)..."
  local started=$SECONDS
  if (( use_docker == 1 )); then
    if ! docker image inspect "$k6_image" >/dev/null 2>&1; then
      info "Образ $k6_image не найден локально — docker скачает его при запуске (нужна сеть)."
    fi
    ( cd "$dir" && docker ${docker_args[@]+"${docker_args[@]}"} "$k6_image" run ${common_args[@]+"${common_args[@]}"} "$script.js" ) || rc=$?
  else
    ( cd "$dir" && k6 run ${common_args[@]+"${common_args[@]}"} "$script.js" ) || rc=$?
  fi
  local elapsed=$(( SECONDS - started ))

  if (( rc == 0 )); then
    ok "k6 $script.js: пороги выполнены (код 0), $(format_duration "$elapsed")."
  else
    err "k6 $script.js завершился с кодом $rc ($(format_duration "$elapsed")): 99 — нарушен порог, 108 — аварийная остановка стресса."
    detail "Протокол и сводка всё равно записаны: tests/load/results/$revision/$script-protocol.md, $script-summary.json"
    return "$rc"
  fi

  info "3/3 Сверяю журнал событий (reconcile.mjs)..."
  if [[ -f "$resdir/$script-events.log" ]]; then
    local rrc=0
    ( cd "$dir" && node data/reconcile.mjs "results/$revision/$script-events.log" ) || rrc=$?
    if (( rrc == 0 )); then
      ok "Сверка пройдена: потерь и дубликатов не найдено."
    else
      err "Сверка завершилась с кодом $rrc — см. вывод выше и $resdir/$script-events-reconcile.json."
      rc=$rrc
    fi
  else
    warn "Журнал событий не найден: tests/load/results/$revision/$script-events.log — сверка пропущена."
  fi

  detail "Протокол: tests/load/results/$revision/$script-protocol.md · сводка: $script-summary.json · события: $script-events.log"
  if (( short == 1 )); then
    detail "Короткий режим НЕ подтверждает полный профиль 5.2.5–5.2.7; для полного: LOAD_FULL=1 (40–80 мин) — см. docs/LoadTestSmokeReport.md."
  fi
  return "$rc"
}
