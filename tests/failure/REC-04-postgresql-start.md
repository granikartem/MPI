# REC-04 / RL-2, RL-3 / UC-1, UC-3, UC-16: возврат PostgreSQL, запуск backend и сверка данных

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы),
строка REC-04 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210).
Продолжение [REC-03](REC-03-postgresql-stop.md): тот же стенд, `$WORK/state-pg.json`, журнал `$WORK/rec03.csv`,
окно `SINCE` и профиль Chrome Pip-Boy с событием в очереди. Общие команды — [README](README.md).

## Ожидаемое поведение

- После запуска PostgreSQL backend стартует теми же средствами, Flyway подтверждает схему без
  повторного применения миграций, `/api/health` — `"status":"ok"`.
- Данные, сохранённые до отказа, на месте: контрольные количества «до» и «после» совпадают с
  учётом только тех операций, которые выполнены после возврата.
- Операций периода отказа в данных нет (ни одна не подтверждалась).
- Новые операции выполняются.
- Событие, зафиксированное на устройстве во время отказа, доставляется после возврата связи с
  сервером не позднее 60 с (RL-3) и учитывается один раз (без повторного этапа).
- Кратковременный отказ PostgreSQL при работающем backend проходит без перезапуска backend:
  пул соединений восстанавливается сам.

## 1. Исходное состояние служб

| № | Действие | Ожидаемое наблюдение |
| --- | --- | --- |
| 1.1 | `$DC ps -a` | `postgres` и `backend` — `exited`, `mongo`, `mock-intel`, `frontend` — `running` (конец REC-03) |
| 1.2 | DevTools профиля Pip-Boy → Application → Local Storage | ключ `mpi.field.<userId>.<eventId>` события 5.6 из REC-03 на месте |

## 2. Возврат PostgreSQL и запуск backend

```bash
mark "REC-04 start postgres"
$DC start postgres
for i in $(seq 1 60); do [ "$(docker inspect -f '{{.State.Health.Status}}' mpitest-rec-postgres-1)" = healthy ] && break; sleep 2; done
mark "REC-04 postgres healthy"
docker start mpitest-rec-backend-1
for i in $(seq 1 90); do curl -s $MPITEST_API/api/health | grep -q '"status":"ok"' && break; sleep 2; done
mark "REC-04 backend health ok"
docker logs --since 5m mpitest-rec-backend-1 > "$WORK/rec04-backend-start.log" 2>&1
grep -n -E "Successfully validated|is up to date|Started KaravanyApplication" "$WORK/rec04-backend-start.log"
```

Ожидается: PostgreSQL `healthy`; в журнале backend Flyway `Successfully validated 10 migrations`
и `Schema "public" is up to date. No migration necessary.`, затем `Started KaravanyApplication in … seconds`;
`/api/health` — `200`, `"postgres":"up"`, `"mongo":"up"`, `"status":"ok"`.
Время от `start postgres` до `backend health ok` — из `timeline.txt` (время восстановления).

## 3. Сверка сохранности данных

```bash
python tests/failure/stand.py relogin --state "$WORK/state-pg.json"     # сессии потеряны при перезапуске backend
counts after-pg "$WORK/state-pg.json"
diff "$WORK/pg-counts-before-pg.txt" "$WORK/pg-counts-after-pg.txt"
$PG -c "select id, status from caravan_request where organization_id = '<org из state-pg.json>' order by created_at"
```

Ожидается: `diff` пуст — до шагов 4–5 ни одна строка не изменилась (операции периода отказа не
подтверждались и не сохранились); заявка A — `DRAFT`, B — `READY`; заявки с тегом `REC-03-NEW` нет.
Отличие — дефект: строка журнала `rec03.csv` с 5xx и записью в БД означает частичное изменение.

```bash
docker cp tests/failure/audit.js mpitest-rec-mongo-1:/tmp/audit.js
docker exec -e SINCE="$SINCE" mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > "$WORK/audit-pg.jsonl"
python tests/failure/reconcile.py --journal "$WORK/rec03.csv" --audit "$WORK/audit-pg.jsonl" > "$WORK/rec04-reconcile.txt"
```

Ожидается для строк периода отказа: вердикт `OK` (отклонено без данных и без аудита).

## 4. Доставка очереди полевого клиента (RL-3)

1. В профиле Pip-Boy обновить страницу (F5). Сессия потеряна при перезапуске backend — клиент
   покажет форму входа. `mark "REC-04 pipboy relogin"`, войти тем же караван-мастером.
2. После входа клиент отправляет очередь сразу (при монтировании) и далее каждые 15 с
   (`frontend/src/fieldQueue.ts`). В DevTools → Network отфильтровать `events`: виден
   `POST /api/requests/<B>/events` с телом, где `eventId` равен ключу из Local Storage, ответ `200`.
3. Опросом (обновление вкладки Application, не дольше 60 с) дождаться исчезновения ключа
   `mpi.field.<userId>.<eventId>`; запись «ожидает синхронизации» пропала, в журнале рейса
   появилось событие «Загрузка».

```bash
$PG -c "select event_id, kind, occurred_at from trip_field_event where event_id = '<eventId>'"
$MONGO --eval "db.audit_event.find({type: 'TRIP_LOADED', 'details.eventId': '<eventId>'}, {occurredAt: 1}).forEach(d => printjson(d))"
```

Ожидается: ровно одна строка `trip_field_event`; ровно одна запись `TRIP_LOADED` с этим `eventId`.
Время доставки = `audit_event.occurredAt` (время сервера) − время `REC-04 pipboy relogin` из
`timeline.txt` (момент, когда связь клиента с сервером восстановлена); критерий ≤ 60 с.
Время по вкладке Network (столбец Time и момент запроса) записывается вторым источником.
`occurred_at` в `trip_field_event` — время фиксации на устройстве, оно раньше и в расчёт не идёт.

## 5. Новые операции и кратковременный отказ без перезапуска backend

```bash
python tests/failure/stand.py op --state "$WORK/state-pg.json" --journal "$WORK/rec04.csv" registry
python tests/failure/stand.py op --state "$WORK/state-pg.json" --journal "$WORK/rec04.csv" create --tag REC-04-NEW
python tests/failure/stand.py op --state "$WORK/state-pg.json" --journal "$WORK/rec04.csv" cancel --request <A>

mark "REC-04 short postgres outage"
$DC stop postgres
python tests/failure/stand.py op --state "$WORK/state-pg.json" --journal "$WORK/rec04.csv" registry    # ожидается 5xx
$DC start postgres
for i in $(seq 1 60); do curl -s $MPITEST_API/api/health | grep -q '"postgres":"up"' && break; sleep 2; done
mark "REC-04 postgres back, backend not restarted"
python tests/failure/stand.py op --state "$WORK/state-pg.json" --journal "$WORK/rec04.csv" registry    # ожидается 200
docker inspect -f '{{.State.StartedAt}}' mpitest-rec-backend-1     # время старта не изменилось
```

Ожидается: первые три операции — 2xx; реестр во время короткого отказа — 5xx; после возврата
реестр снова 200 без перезапуска backend (время старта контейнера то же, сессия та же).
Если после возврата требуется перезапуск backend — фиксируется фактический результат и дефект RL-2.

## 6. Уборка

```bash
$DC down -v
docker ps -a --filter name=mpitest-rec      # пусто
```

Закрыть экземпляр Chrome устройства и удалить его каталог: `rm -rf "$TEMP/mpitest-pipboy-rec03"`.

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-04 / PostgreSQL запущена, backend запущен (`timeline.txt`) |
| Проверяемая операция | Запуск backend, сверка данных, доставка очереди клиента, новые операции, короткий отказ без перезапуска |
| Ожидается | Данные сохранны, операции доступны; событие очереди доставлено ≤ 60 с ровно один раз |
| Фактический результат и время | время восстановления (п. 2); `diff` контрольных количеств (п. 3); время доставки события и число записей (п. 4); коды `rec04.csv` (п. 5) |
| Статус / доказательство | Пройден при пустом `diff`, вердиктах `OK` в `rec04-reconcile.txt`, доставке ≤ 60 с без повтора и восстановлении без перезапуска; иначе Не пройден с дефектом RL-2 или RL-3. Файлы: `rec04-backend-start.log`, `pg-counts-*-pg.txt`, `rec04-reconcile.txt`, `rec04.csv`, снимок Network |
