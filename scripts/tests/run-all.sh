#!/usr/bin/env bash
# Последовательный прогон ВСЕХ локальных видов тестирования (TestPlan 5.2.1–5.2.11).
# 5.2.12 «Гелиос» на этой машине не запускается (см. helios.sh и docs/TestTypes.md).
#
# Использование:
#   scripts/tests/run-all.sh                 # все локальные виды по порядку
#   scripts/tests/run-all.sh db stress       # только указанные виды
#   TEST_RUN_ID=my-run scripts/tests/run-all.sh
# Итоги: reports/test-runs/<run-id>/summary.tsv и <вид>.log
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
ROOT="$(cd "$HERE/../.." && pwd -P)"
# shellcheck source=../lib/common.sh
. "$ROOT/scripts/lib/common.sh"

RUN_ID="${TEST_RUN_ID:-$(date +%Y%m%d-%H%M%S)}"
RUN_DIR="${TEST_RUN_DIR:-$ROOT/reports/test-runs/$RUN_ID}"
export TEST_RUN_ID="$RUN_ID" TEST_RUN_DIR="$RUN_DIR"
export LOAD_REVISION="${LOAD_REVISION:-$RUN_ID}"
mkdir -p "$RUN_DIR"
SUMMARY="$RUN_DIR/summary.tsv"
if [[ ! -f "$SUMMARY" ]]; then
  printf 'kind\tstatus\tseconds\tfinished_utc\tlog\n' > "$SUMMARY"
fi

if (( $# > 0 )); then
  KINDS=("$@")
else
  KINDS=(db functional business-cycle configuration security recovery integration ui performance load stress)
fi

section "Все локальные виды тестирования · run $RUN_ID"
detail "Каталог итогов: $RUN_DIR"
detail "5.2.12 «Гелиос» на этой машине не запускается — см. scripts/tests/helios.sh"

failed=0
for k in "${KINDS[@]}"; do
  if [[ "$k" == "helios" ]]; then
    warn "helios: на этой машине не запускается (только Гелиос) — пропускаю."
    continue
  fi
  if [[ ! -x "$HERE/$k.sh" ]]; then
    err "Неизвестный вид: $k (доступны: db functional business-cycle configuration security recovery integration ui performance load stress helios)"
    failed=1
    continue
  fi
  "$HERE/$k.sh" || failed=1
done

section "Сводка прогона $RUN_ID"
if [[ -f "$SUMMARY" ]]; then
  awk -F'\t' 'NR==1 { printf "%-16s %-6s %-8s %s\n", "вид", "итог", "секунд", "лог"; next }
             { printf "%-16s %-6s %-8s %s\n", $1, $2, $3, $5 }' "$SUMMARY"
fi
if (( failed == 0 )); then
  ok "Все локальные виды завершены без падений (5.2.12 Гелиос не запускался)."
else
  err "Есть падения — см. сводку и логи в $RUN_DIR."
fi
detail "Сводка: $SUMMARY"

if command -v python3 >/dev/null 2>&1; then
  section "Протоколы 7.4.1–7.4.12 → docs/protocols/"
  python3 "$HERE/protocols.py" "$RUN_DIR" --out "$ROOT/docs/protocols" || warn "Не удалось сгенерировать протоколы 7.4 (см. ошибку выше)."
else
  warn "python3 не найден — протоколы 7.4 не сгенерированы (см. scripts/tests/protocols.py)."
fi
exit "$failed"
