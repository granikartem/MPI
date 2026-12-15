# REC-02 / RL-4, RL-5, RL-1 / UC-1, UC-2, UC-16, UC-25: возврат MongoDB и сверка аудита периода отказа

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы),
строка REC-02 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210).
Продолжение [REC-01](REC-01-mongodb-stop.md): тот же стенд, `$WORK/state.json`, журнал `$WORK/rec01.csv`
и окно `SINCE`. Общие команды — [README](README.md).

## Ожидаемое поведение

- После запуска MongoDB backend восстанавливает соединение сам, без перезапуска; `/api/health`
  снова `"status":"ok"`.
- Новые операции выполняются и сопровождаются записями аудита (автор, время, тип, содержание — RL-4).
- Операции периода отказа сопоставляются с появившимися записями: каждая подтверждённая клиенту
  операция имеет данные в PostgreSQL; записи аудита, не созданные во время отказа, перечисляются
  по идентификаторам и заводятся дефектом RL-4 (5.2.10, п. 5). Повторной записи аудита
  (повторная доставка) быть не должно; если механизм досылки существует, повтор учитывается явно.
- Записи, сделанные до отказа, сохранились (контрольные количества MongoDB «до» ≤ «после»).
- Невосстановленный пропуск аудита не скрывается успешностью основных операций (критерий успеха 5.2.10).

Механизма досылки аудита после отказа в коде нет (`AuditEventRepository.save` вызывается
синхронно, буфера и повтора нет), поэтому ожидаемый по коду итог: либо операции периода отказа
откатились целиком (тогда пропусков нет, но есть дефект RL-2 из REC-01), либо — если какая-то
операция подтвердилась — её запись аудита потеряна безвозвратно.

## 1. Исходное состояние служб

| № | Действие | Ожидаемое наблюдение |
| --- | --- | --- |
| 1.1 | `$DC ps` | `mongo` — `exited`, остальные `running` (состояние конца REC-01) |
| 1.2 | `curl -s $MPITEST_API/api/health` | `"mongo":"down"`, `"status":"degraded"` |

## 2. Возврат MongoDB

```bash
mark "REC-02 start mongo"
$DC start mongo
for i in $(seq 1 60); do
  curl -s $MPITEST_API/api/health | grep -q '"status":"ok"' && break; sleep 2
done
mark "REC-02 health ok"
curl -s -w ' %{http_code} %{time_total}\n' $MPITEST_API/api/health
```

Ожидается: `$DC ps mongo` — `running (healthy)`; `/api/health` — `"mongo":"up"`, `"status":"ok"`
без перезапуска backend. Время от `start mongo` до `health ok` — из `timeline.txt`.
Если опрос за 120 с не дал `ok` — фиксируется «соединение не восстановлено без перезапуска».

## 3. Сессии и новые операции

```bash
python tests/failure/stand.py relogin --state "$WORK/state.json"          # нужен, если в REC-01 перезапускался backend
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/rec01.csv" login
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/rec01.csv" create --tag REC-02-NEW
python tests/failure/stand.py request --state "$WORK/state.json" --tag REC-02-C            # DRAFT для отмены
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/rec01.csv" cancel --request <C>
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/rec01.csv" event --kind LOADED --request <B>
```

Последняя команда повторяет событие LOADED для заявки B. Если в REC-01 событие было принято,
ожидается `409` «Загрузка уже отмечена» (`TripOperationsService.java:81`, в БД этап дополнительно
защищён уникальным индексом `uq_trip_field_stage`); если оно
откатилось — `200` и первая запись. Оба исхода записываются; повторного этапа быть не должно.

Ожидается: все новые операции — 2xx за время не более 1 с (PF-4 для стационарных операций).

## 4. Контрольные количества после возврата

```bash
counts after
diff "$WORK/pg-counts-before.txt" "$WORK/pg-counts-after.txt"
```

Ожидается: `organization`, `app_user` не уменьшились; прирост `caravan_request_org`,
`request_status_history_org`, `trip_field_event_org` равен числу подтверждённых (2xx) операций
журнала соответствующего типа; `audit_event` «после» ≥ «до» (записи до отказа не потеряны).

## 5. Сверка пропусков аудита

```bash
docker cp tests/failure/audit.js mpitest-rec-mongo-1:/tmp/audit.js
docker exec -e SINCE="$SINCE" mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > "$WORK/audit.jsonl"
python tests/failure/reconcile.py --journal "$WORK/rec01.csv" --audit "$WORK/audit.jsonl" > "$WORK/rec02-reconcile.txt"
cat "$WORK/rec02-reconcile.txt"
```

`reconcile.py` для каждой операции журнала (и периода отказа, и после возврата) сверяет HTTP-статус,
наличие записи в PostgreSQL и число записей аудита и печатает вердикт. Ожидаемое соответствие
операций и типов аудита:

| Операция журнала | Данные PostgreSQL | Тип записи `audit_event` | Ключ сопоставления |
| --- | --- | --- | --- |
| `create:<тег>` | `caravan_request.id` | `REQUEST_CREATED` | `details.requestId` |
| `cancel` | `caravan_request.status = 'CANCELLED'` | `REQUEST_STATUS_CHANGED` с `details.to = CANCELLED` | `details.requestId` |
| `event:LOADED` | `trip_field_event.event_id` | `TRIP_LOADED` | `details.eventId` |
| `login` (200) | — | `LOGIN_SUCCEEDED` | `userId` |
| `login` (не 200) | — | `LOGIN_FAILED` (`details.login`, `details.reason`), если его удалось записать | `details.login` (вручную) |

Правило вывода:

1. Операции после возврата (шаг 3) — каждая с вердиктом `OK`. Иначе дефект RL-4 «аудит не
   восстановился после возврата MongoDB».
2. Операции периода отказа (REC-01, шаг 5) с вердиктом `ПРОПУСК АУДИТА` перечисляются в протоколе
   по идентификаторам (тип операции, `object_id`, `event_id`, время из журнала) и заводятся
   одним дефектом RL-4 со списком.
3. `ПОВТОРНЫЙ АУДИТ` — дефект RL-4 (повторная доставка без идемпотентности).
4. `ЛОЖНОЕ ПОДТВЕРЖДЕНИЕ` или `ЧАСТИЧНОЕ ИЗМЕНЕНИЕ` — дефект RL-2 / FR-3 с выпиской из журнала.
5. Отклонённые во время отказа операции с вердиктом `OK` (ни данных, ни аудита) пропуском аудита
   не считаются, но сама недоступность основной операции уже учтена в REC-01.

Ручная проверка содержания (RL-4) для одной записи каждого типа из шага 3:

```bash
$MONGO --eval "db.audit_event.find({type: {\$in: ['REQUEST_CREATED','REQUEST_STATUS_CHANGED','TRIP_LOADED','LOGIN_SUCCEEDED']}, occurredAt: {\$gte: ISODate('$SINCE')}}).sort({occurredAt: -1}).limit(8).forEach(d => printjson(d))"
```

Ожидается: у каждой записи заполнены `actor` (роль), `occurredAt`, `organizationId`, `details`
с идентификатором объекта и именем автора (`details.actorName`).

## 6. Уборка

Если следующая пара (REC-03/REC-04) выполняется на том же стенде — ничего не удалять: она
создаёт свою организацию. Иначе `$DC down -v` (README).

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-02 / MongoDB запущена (`$DC start mongo`, время из `timeline.txt`) |
| Проверяемая операция | Новые операции (шаг 3), сверка аудита периода отказа (шаг 5) |
| Ожидается | Новые записи сохраняются; пропуски и повторная доставка явно учтены |
| Фактический результат и время | время восстановления `health ok`; коды шага 3; итоговые счётчики `rec02-reconcile.txt`; перечень пропусков по идентификаторам |
| Статус / доказательство | Пройден, если шаг 3 — все `OK`, а каждый пропуск периода отказа перечислен и заведён дефектом RL-4 (сам пропуск — дефект, но не скрыт); Не пройден, если новые операции без аудита, есть ложные подтверждения или пропуски не перечислены. Файлы: `rec01.csv`, `audit.jsonl`, `rec02-reconcile.txt`, `pg-counts-*.txt`, `mongo-counts-*.txt` |

Итоги для протокола фиксируются раздельно: `{основные операции}` — из REC-01,
`{полнота аудита}` — из этого сценария.
