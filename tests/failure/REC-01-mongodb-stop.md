# REC-01 / RL-2, RL-4 / UC-1, UC-2, UC-3, UC-16, UC-25: остановка MongoDB

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы),
строка REC-01 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210).
Парный сценарий возврата — [REC-02](REC-02-mongodb-start.md), выполняется сразу после REC-01 на том же
стенде, с тем же файлом состояния и журналом. Стенд и общие команды (`$DC`, `$PG`, `$MONGO`,
`counts`, `mark`) — [README](README.md).

## Ожидаемое поведение

MongoDB — вспомогательная зависимость (5.2.10, п. 1; SAD 3.2, 9): в ней журнал аудита
(`audit_event`) и снимки оценки риска (`risk_assessment`). При её отказе по плану:

- основные операции с данными PostgreSQL продолжаются: вход, реестр рейсов, создание заявки,
  переход статуса, приём полевого события;
- ни одна операция не подтверждается клиенту как успешная, если её данные не сохранены;
- утрата функции видна в `/api/health` (`"mongo": "down"`);
- backend стартует при остановленной MongoDB (вспомогательная зависимость допускает старт);
- каждая подтверждённая операция без записи аудита учитывается как пропуск и сверяется в REC-02.

## Прогноз по коду (проверить фактом)

Запись аудита выполняется в той же транзакции PostgreSQL, что и изменение, без перехвата ошибки:
`RequestService.create` (`backend/src/main/java/com/karavany/request/service/RequestService.java:58–79`,
`audit.record` в строке 77), `RequestStatusService.changeStatus` (`…/RequestStatusService.java:63–118`,
`auditEventRepository.save` в строке 112), `AuthService.login` (`…/security/AuthService.java:44–81`),
`TripOperationsController.record` (`@Transactional`, строка 52). Драйвер MongoDB по умолчанию ждёт
выбора сервера 30 с (`serverSelectionTimeoutMS`, в `application.yml` не переопределён).
Поэтому вероятный фактический результат: операции изменения и вход отвечают HTTP 500 примерно
через 30 с, изменения PostgreSQL откатываются, а чтение по уже открытой сессии работает.
Если так и окажется — это дефект RL-2 / критерия успеха 5.2.10 («Без MongoDB основные операции
PostgreSQL доступны») и расхождение с SAD 10 («событие в MongoDB пишется тем же вызовом сервиса,
но вне этой транзакции»). Сценарий не подгоняется под прогноз: ожидание остаётся по плану,
фактический результат записывается как есть.

## 1. Исходное состояние служб

| № | Действие | Ожидаемое наблюдение | Записать |
| --- | --- | --- | --- |
| 1.1 | `$DC ps` | `postgres`, `mongo` — `running (healthy)`; `mock-intel`, `backend`, `frontend` — `running` | вывод в `$WORK/services-before.txt` |
| 1.2 | `curl -s -w ' %{http_code} %{time_total}\n' $MPITEST_API/api/health` | `200`, `"postgres":"up"`, `"mongo":"up"`, `"status":"ok"` | ответ и время |
| 1.3 | `docker exec mpitest-rec-mongo-1 mongosh --quiet --eval 'db.version()'`, `$PG -c 'select version()'` | `7.0.x`, `PostgreSQL 16.x` | версии для шапки протокола |
| 1.4 | `docker inspect -f '{{.Image}} {{.State.StartedAt}}' mpitest-rec-backend-1` | образ и время старта backend | сборка для шапки протокола |

## 2. Подготовка данных

```bash
python tests/failure/stand.py seed --state "$WORK/state.json"                       # организация REC-xxxx, все роли
python tests/failure/stand.py request --state "$WORK/state.json" --tag REC-01-A      # DRAFT — для отмены во время отказа
python tests/failure/stand.py request --state "$WORK/state.json" --tag REC-01-B --ready   # READY — для полевого события
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/rec01.csv" registry   # контрольное чтение, 200
counts before
```

Идентификаторы заявок A и B выводятся командой `request` и сохраняются в `$WORK/state.json`
(`requests[].id`). Ожидается: `seed` и `request` завершаются без ошибок, `registry` — HTTP 200.

## 3. Контрольные количества до отказа

Файлы `$WORK/pg-counts-before.txt` и `$WORK/mongo-counts-before.txt` (функция `counts`, README).
Дополнительно зафиксировать начало окна аудита:

```bash
export SINCE=$(date -u +%FT%TZ); echo "SINCE=$SINCE" >> "$WORK/timeline.txt"
```

## 4. Отключение MongoDB

```bash
mark "REC-01 stop mongo"
$DC stop mongo
$DC ps mongo                       # Exited (0); том mpitest-rec_mongodata сохранён
```

Способ — штатная остановка контейнера (SIGTERM, данные на томе остаются). Сетевое имя `mongo`
пропадает из DNS сети `mpitest-rec_default`, поэтому драйвер не может выбрать сервер.

## 5. Операции во время отказа

Каждая операция выполняется командой `stand.py op` и попадает в журнал `$WORK/rec01.csv` со
временем начала и конца, длительностью, идентификатором и HTTP-статусом. Номера A и B — из шага 2.

```bash
export OP="python tests/failure/stand.py op --state $WORK/state.json --journal $WORK/rec01.csv"
```

| № | Операция (UC) | Команда | Ожидается по плану | Записать |
| --- | --- | --- | --- | --- |
| 5.1 | Диагностика | `$OP health` | `200`, `"mongo":"down"`, `"postgres":"up"`, `"status":"degraded"`; ответ не дольше таймаута драйвера | ответ и длительность |
| 5.2 | Реестр рейсов (UC-3) по открытой сессии | `$OP registry` | `200`, рейсы A и B в списке | код, длительность |
| 5.3 | Создание заявки (UC-1) | `$OP create --tag REC-01-NEW` | `201`, заявка сохранена в `caravan_request`, risk_score рассчитан либо помечен; запись аудита отсутствует (учитывается в REC-02) | код, id, длительность |
| 5.4 | Переход статуса A: DRAFT → CANCELLED (UC-2) | `$OP cancel --request <A>` | `200`, статус CANCELLED и строка `request_status_history` | код, длительность |
| 5.5 | Полевое событие LOADED по B (UC-16) | `$OP event --kind LOADED --request <B>` | `200`, строка `trip_field_event` с этим `event_id` | код, eventId, длительность |
| 5.6 | Новый вход диспетчера (UC-25) | `$OP login` | `200`; запись `LOGIN_SUCCEEDED` отсутствует (пропуск аудита) | код, длительность |
| 5.7 | То же в web-клиенте | Открыть http://localhost:57173, войти диспетчером организации REC (логин и пароль — вывод `seed`), открыть реестр | Реестр отображается; при отказе операции — понятный текст ошибки, а не пустой экран | снимок экрана `$WORK/rec01-ui.png`, текст ошибки |

Сразу после операций — контрольная выборка PostgreSQL того же объёма, что в шаге 3:

```bash
counts outage          # часть MongoDB даст ошибку подключения — это ожидаемо
$PG -c "select id, status from caravan_request where organization_id = (select organization_id from caravan_request where id = '<A>')"
```

Для каждой операции 5.3–5.6 сравнить HTTP-статус с фактом в PostgreSQL:
`2xx` без записи — ложное подтверждение (дефект); `5xx` с записью — частичное изменение (дефект).
Окончательная сверка — `reconcile.py` в REC-02.

## 6. Старт backend во время отказа

```bash
mark "REC-01 restart backend without mongo"
docker restart mpitest-rec-backend-1
for i in $(seq 1 60); do curl -sf $MPITEST_API/api/health >/dev/null && break; sleep 2; done
docker logs --since 3m mpitest-rec-backend-1 > "$WORK/rec01-backend-start.log" 2>&1
curl -s -w ' %{http_code}\n' $MPITEST_API/api/health
```

`docker restart` перезапускает только контейнер backend и не трогает зависимости (в отличие от
`$DC up`, который по `depends_on: condition: service_healthy` попытался бы поднять MongoDB).
Опрос `/api/health` — вместо фиксированной паузы; при неуспехе за 120 с старт считается неудачным.

Ожидается: в журнале `Started KaravanyApplication`, Flyway `Schema "public" is up to date`,
`/api/health` — `200` с `"mongo":"down"`. После перезапуска сессии потеряны (хранятся в памяти
backend): `stand.py relogin` при остановленной MongoDB, вероятно, завершится ошибкой — это
повторяет наблюдение 5.6 и записывается как факт. Сессии восстанавливаются в REC-02 после
возврата MongoDB.

## 7. Возврат

Возврат MongoDB и сверка после него — сценарий [REC-02](REC-02-mongodb-start.md). Если REC-02 в
этом прогоне не выполняется, вернуть службу `$DC start mongo` и отметить REC-02 «Не выполнен».

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-01 / MongoDB остановлена (`$DC stop mongo`, время из `timeline.txt`) |
| Проверяемая операция | реестр, создание заявки, переход статуса, полевое событие, вход, запуск backend |
| Ожидается | Основные операции PostgreSQL доступны; сбой MongoDB виден в `/api/health` |
| Фактический результат и время | коды и длительности 5.1–5.6 из `rec01.csv`; факт в PostgreSQL (`pg-counts-outage.txt`); результат старта (п. 6) |
| Статус / доказательство | Пройден — только если 5.2–5.6 дали 2xx с сохранёнными данными и 5.1 показал `mongo: down`; иначе Не пройден с дефектом RL-2. Журналы: `rec01.csv`, `timeline.txt`, `rec01-backend-start.log`, снимок `rec01-ui.png` |

Дополнительно в шапку протокола: состояние служб до испытания (п. 1), способ отключения (п. 4),
идентификаторы организации, заявок A, B, NEW и события LOADED.
