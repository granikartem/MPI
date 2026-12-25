#!/usr/bin/env bash
# Внутренний раннер scripts/tests/*.sh: запускает вид через scripts/run-tests.sh kind:<вид>,
# дублирует вывод в reports/test-runs/<run-id>/<вид>.log и пишет строку итога в summary.tsv.
set -uo pipefail

KIND="${1:-}"; shift || true
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ROOT="$(cd "$HERE/../.." && pwd -P)"
# shellcheck source=../lib/common.sh
. "$ROOT/scripts/lib/common.sh"

if [[ -z "$KIND" ]]; then err "Не указан вид тестирования"; exit 2; fi

RUN_ID="${TEST_RUN_ID:-$(date +%Y%m%d-%H%M%S)}"
RUN_DIR="${TEST_RUN_DIR:-$ROOT/reports/test-runs/$RUN_ID}"
export TEST_RUN_ID="$RUN_ID" TEST_RUN_DIR="$RUN_DIR"
export LOAD_REVISION="${LOAD_REVISION:-$RUN_ID}"
mkdir -p "$RUN_DIR"
LOG="$RUN_DIR/$KIND.log"
SUMMARY="$RUN_DIR/summary.tsv"
if [[ ! -f "$SUMMARY" ]]; then
  printf 'kind\tstatus\tseconds\tfinished_utc\tlog\n' > "$SUMMARY"
fi

started=$(date +%s)
info "Вид: $KIND · лог: $LOG"
"$ROOT/scripts/run-tests.sh" "kind:$KIND" "$@" 2>&1 | tee "$LOG"
rc=${PIPESTATUS[0]}
elapsed=$(( $(date +%s) - started ))
if [[ "$KIND" == "helios" ]]; then
  status=SKIP
elif (( rc == 0 )); then
  status=PASS
else
  status=FAIL
fi
printf '%s\t%s\t%s\t%s\t%s\n' "$KIND" "$status" "$elapsed" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$LOG" >> "$SUMMARY"
if [[ "$status" == "PASS" ]]; then
  ok "Итог вида $KIND: PASS ($(format_duration "$elapsed"))"
elif [[ "$status" == "SKIP" ]]; then
  detail "Итог вида $KIND: SKIP — только Гелиос, на этой машине не запускается"
else
  err "Итог вида $KIND: FAIL ($(format_duration "$elapsed")) — см. $LOG"
fi
detail "Лог: $LOG"

# Протокол 7.4.x этого вида — сразу после любого одиночного запуска (db.sh, business-cycle.sh, …)
# обновляется в docs/protocols/ (только свой файл + строка RUN-ID в README). Полный комплект
# 7.4.1–7.4.12 пересобирает run-all.sh в конце (или ./scripts/tests/protocols.sh по полному прогону).
if [[ "$KIND" != "helios" && "$KIND" != "single" ]] && command -v python3 >/dev/null 2>&1; then
  if python3 "$ROOT/scripts/tests/protocols.py" "$RUN_DIR" --only "$KIND" >/dev/null 2>&1; then
    detail "Протокол вида $KIND обновлён: docs/protocols/ (RUN-ID $RUN_ID)"
  else
    warn "Не удалось сгенерировать протокол вида $KIND (scripts/tests/protocols.py)"
  fi
fi
exit "$rc"
