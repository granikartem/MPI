#!/usr/bin/env bash
# =====================================================================================================
# ИС «Караваны» — DB-03: транзакции СУБД PostgreSQL 16 (TestPlan 5.2.1, шаг 7; протокол 7.4.1).
#
# CASE DB-03 | FR-3, DC-4 | Транзакции СУБД: связанные изменения в соединении A, наблюдение из соединения B | Ожидается: до COMMIT B не видит ничего; после COMMIT B видит все 4 связанные строки (организация -> сотрудник -> заявка -> история статуса); после ROLLBACK не сохранено ни одно изменение (новые строки отсутствуют, изменённая строка не изменилась)
#
# Два независимых сеанса psql: A — фоновый процесс (coproc), которому команды подаются по одной порции;
# B — отдельные вызовы psql. Момент, когда A выполнил порцию и ждёт в открытой транзакции, B определяет
# опросом pg_stat_activity (application_name, который A выставляет последней командой порции) с таймаутом.
# Граница транзакции сервиса проверяется в 5.2.8 (TransactionIntegrityIntegrationTest), здесь — только СУБД.
#
# Подключение (в порядке приоритета):
#   ./transactions.sh "postgresql://karavany:karavany@localhost:55432/karavany"   — первый аргумент
#   TEST_PG_URL=postgresql://… ./transactions.sh                                    — переменная окружения
#   PG_CONTAINER=mpitest-db-pg ./transactions.sh                                    — psql внутри контейнера
# Результат — строка «DB-03|PASS|…» или «DB-03|FAIL|…»; код возврата 0 только при PASS.
# Данные: своя организация с ключом dbt_txn_<run>; всё созданное удаляется при выходе (trap).
# =====================================================================================================
set -uo pipefail

URL="${1:-${TEST_PG_URL:-}}"
if [ -n "$URL" ]; then
    PSQL=(psql "$URL")
elif [ -n "${PG_CONTAINER:-}" ]; then
    PSQL=(docker exec -i "$PG_CONTAINER" psql -U "${PGUSER:-karavany}" -d "${PGDATABASE:-karavany}")
else
    echo "DB-03|FAIL|FR-3, DC-4|транзакции СУБД: COMMIT и ROLLBACK|не задано подключение: аргумент, TEST_PG_URL или PG_CONTAINER"
    exit 2
fi
PSQL+=(-X -q -At -v ON_ERROR_STOP=1)

RUN="$(date +%s)$RANDOM"
APP="dbt_txn_${RUN}"
ORG="11111111-0000-4000-8000-$(printf '%012d' "$((RUN % 1000000000000))")"
ORG2="22222222-0000-4000-8000-$(printf '%012d' "$((RUN % 1000000000000))")"
USER_ID="33333333-0000-4000-8000-$(printf '%012d' "$((RUN % 1000000000000))")"
REQ="44444444-0000-4000-8000-$(printf '%012d' "$((RUN % 1000000000000))")"
FAILS=()
FACTS=()

# Сеанс B: один запрос — одно отдельное соединение.
q() { "${PSQL[@]}" -c "$1" 2>&1; }

cleanup() {
    if [ -n "${A_PID:-}" ] && kill -0 "$A_PID" 2>/dev/null; then
        printf '\\q\n' >&"${A[1]}" 2>/dev/null
        wait "$A_PID" 2>/dev/null
    fi
    q "delete from request_status_history where request_id = '$REQ';
       delete from caravan_request where id = '$REQ';
       delete from app_user where id = '$USER_ID';
       delete from organization where id in ('$ORG', '$ORG2');" >/dev/null
}
trap cleanup EXIT

# Ожидание: сеанс A с application_name = $1 находится в состоянии $2 (опрос с таймаутом 30 с).
wait_a() {
    local deadline=$((SECONDS + 30)) st
    while [ $SECONDS -lt $deadline ]; do
        st="$(q "select state from pg_stat_activity where application_name = '$1'")"
        [ "$st" = "$2" ] && return 0
        kill -0 "$A_PID" 2>/dev/null || return 1   # A завершился с ошибкой
        sleep 0.2
    done
    return 1
}

check() {   # check <метка> <ожидаемое> <фактическое>
    if [ "$2" = "$3" ]; then FACTS+=("$1 = $3"); else FAILS+=("$1: ожидалось $2, фактически $3"); fi
}

# ---------------------------------------------------------------- сеанс A
coproc A { "${PSQL[@]}" 2>&1; }
A_PID=$!
send() { printf '%s\n' "$1" >&"${A[1]}"; }

# 1. COMMIT: связанные изменения в одной транзакции.
send "set application_name = '${APP}_init';
begin;
insert into organization (id, tenant_key, name, subscription_tier, region) values ('$ORG', '$APP', 'DBT txn $RUN', 'BASIC', 'Мохаве');
insert into app_user (id, organization_id, full_name, login, password_hash, role) values ('$USER_ID', '$ORG', 'DBT txn', '$APP', 'sha256:dbt', 'DISPATCHER');
insert into caravan_request (id, origin, destination, departure_date, organization_id) values ('$REQ', 'Primm', 'Novac', current_date + 1, '$ORG');
insert into request_status_history (request_id, from_status, to_status, actor_role, actor_name) values ('$REQ', null, 'DRAFT', 'DISPATCHER', 'DBT txn');
set application_name = '${APP}_c1';"
if wait_a "${APP}_c1" "idle in transaction"; then
    check "до COMMIT B видит строк" "0" "$(q "select (select count(*) from organization where id = '$ORG') + (select count(*) from app_user where id = '$USER_ID')
        + (select count(*) from caravan_request where id = '$REQ') + (select count(*) from request_status_history where request_id = '$REQ')")"
else
    FAILS+=("сеанс A не выполнил вставки (нет состояния idle in transaction)")
fi
send "commit;
set application_name = '${APP}_c2';"
if wait_a "${APP}_c2" "idle"; then
    check "после COMMIT B видит строк (organization, app_user, caravan_request, request_status_history)" "1,1,1,1" \
        "$(q "select concat_ws(',', (select count(*) from organization where id = '$ORG'), (select count(*) from app_user where id = '$USER_ID'),
              (select count(*) from caravan_request where id = '$REQ'), (select count(*) from request_status_history where request_id = '$REQ'))")"
    check "после COMMIT связи организация-сотрудник-заявка-история (строк join)" "1" \
        "$(q "select count(*) from organization o join app_user u on u.organization_id = o.id
              join caravan_request r on r.organization_id = o.id join request_status_history h on h.request_id = r.id where o.id = '$ORG'")"
else
    FAILS+=("сеанс A не выполнил COMMIT")
fi

# 2. ROLLBACK: новая организация и изменение уже зафиксированной строки — не сохраняется ничего.
send "begin;
insert into organization (id, tenant_key, name, subscription_tier) values ('$ORG2', '${APP}_2', 'DBT txn2 $RUN', 'BASIC');
update organization set region = 'DBT изменено' where id = '$ORG';
update caravan_request set status = 'CANCELLED' where id = '$REQ';
set application_name = '${APP}_r1';"
if wait_a "${APP}_r1" "idle in transaction"; then
    check "до ROLLBACK B видит новую организацию" "0" "$(q "select count(*) from organization where id = '$ORG2'")"
else
    FAILS+=("сеанс A не выполнил изменения перед ROLLBACK")
fi
send "rollback;
set application_name = '${APP}_r2';"
if wait_a "${APP}_r2" "idle"; then
    check "после ROLLBACK новых организаций" "0" "$(q "select count(*) from organization where id = '$ORG2'")"
    check "после ROLLBACK region зафиксированной организации" "Мохаве" "$(q "select region from organization where id = '$ORG'")"
    check "после ROLLBACK статус заявки" "DRAFT" "$(q "select status from caravan_request where id = '$REQ'")"
else
    FAILS+=("сеанс A не выполнил ROLLBACK")
fi

join_by() { local IFS="$1"; shift; echo "$*"; }
if [ "${#FAILS[@]}" -eq 0 ]; then
    echo "DB-03|PASS|FR-3, DC-4|транзакции СУБД: COMMIT виден второму соединению, ROLLBACK не сохраняет ничего|проверок ${#FACTS[@]}: $(join_by ';' "${FACTS[@]}")"
    exit 0
fi
echo "DB-03|FAIL|FR-3, DC-4|транзакции СУБД: COMMIT виден второму соединению, ROLLBACK не сохраняет ничего|$(join_by ';' "${FAILS[@]}")"
exit 1
