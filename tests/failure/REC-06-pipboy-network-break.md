# REC-06 / RL-3, RL-1 / UC-14, UC-16, UC-17, UC-19: возврат связи, обрыв при отправке и повтор пакета

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы), п. 6,
строка REC-06 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210);
эмуляция — [TestPlan 8.1](../../docs/TestPlan.md#81-base-system-hardware-базовое-аппаратное-обеспечение) п. 3–5.
Продолжение [REC-05](REC-05-pipboy-offline.md): тот же экземпляр Chrome (`$PIPBOY_DIR`), очередь из
4 событий рейса B, состояние `$WORK/state-field.json`. Где хранится очередь и как снимать её
снимок — REC-05, раздел «Где на самом деле хранится очередь». Общие команды — [README](README.md).

## Ожидаемое поведение

- После возврата связи очередь доставляется автоматически, каждое событие — не позднее 60 с с
  момента восстановления связи (RL-3; клиент отправляет при событии `online`, при входе и
  каждые 15 с — `frontend/src/fieldQueue.ts`).
- Обрыв во время отправки не теряет событие: оно остаётся в очереди до подтверждения сервером.
- Повторная отправка события, которое сервер уже принял (ответ потерян), не даёт повторного
  эффекта: сервер возвращает тот же ответ, в БД одна строка, в аудите одна запись (SAD 9 «Приём
  событий без дублей»; ср. INT-221…INT-236).
- Подтверждение доставки (UC-14) из очереди уходит только после полевых событий того же рейса.
- Итог: отправлено = принято, потерь 0, повторов 0.

## 1. Исходное состояние

| № | Действие | Ожидаемое наблюдение |
| --- | --- | --- |
| 1.1 | Экземпляр Chrome устройства открыт после перезапуска (REC-05, шаг 5), на форме входа | Local Storage содержит 4 ключа `mpi.field.<userId>.*` из `rec05-queue-restart.json` |
| 1.2 | `$PG -c "select count(*) from trip_field_event where request_id = '<B>'"` | `0` |
| 1.3 | `export SINCE=$(date -u +%FT%TZ)` | начало окна аудита записано в `timeline.txt` |

## 2. Возврат связи по ограниченному каналу

1. DevTools → Network → Throttling → «Pip-Boy ограниченная» (256 kbit/s, 1000 ms); фильтр `events`;
   включить «Preserve log».
2. `mark "REC-06 link restored (limited)"` — и сразу войти караван-мастером рейса B, открыть
   «Открыть терминал диспетчера» → карточку рейса B.
3. Клиент начинает отправку при входе. В Network видны последовательные
   `POST /api/requests/<B>/events` — по одному на событие, в порядке `queuedAt`.
4. Опросом (обновление Local Storage, не дольше 60 с) дождаться, пока не останется ни одного
   ключа `mpi.field.`; `mark "REC-06 queue empty"`.

```bash
$PG -c "select event_id, kind, occurred_at from trip_field_event where request_id = '<B>' order by sequence_no"
docker cp tests/failure/audit.js mpitest-rec-mongo-1:/tmp/audit.js
docker exec -e SINCE="$SINCE" mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > "$WORK/rec06-audit-1.jsonl"
grep -E '"type":"TRIP_' "$WORK/rec06-audit-1.jsonl"
```

Ожидается: 4 строки `trip_field_event` с `event_id`, равными `eventId` снимка REC-05, в том же
порядке; статус рейса — `EN_ROUTE` (после `DEPARTED`); по одной записи `TRIP_LOADED`, `TRIP_DEPARTED`,
`TRIP_CHECKPOINT`, `TRIP_INCIDENT` на каждый `eventId`. Время доставки каждого события =
`occurredAt` записи аудита (время сервера) − время строки `link restored` в `timeline.txt`;
критерий — каждое ≤ 60 с. Второй источник — время запросов во вкладке Network (экспорт HAR:
правый клик → «Save all as HAR» в `$WORK/rec06-limited.har`).

## 3. Обрыв после приёма сервером (потерянный ответ) — детерминированный вариант

Моделирует случай «сервер записал событие, клиент ответа не получил»: тот же запрос дважды.

1. Throttling → **Offline**. `mark "REC-06 offline-2"`.
2. В карточке рейса B зафиксировать два события: следующую контрольную точку (UC-17) или,
   если точек больше нет, «Сообщить об инциденте» (UC-19, тяжесть `LOW`) — дважды.
3. В Console скопировать значение первого ключа очереди в буфер и сохранить в `$WORK/rec06-entry.json`:
   ```js
   copy(localStorage.getItem(Object.keys(localStorage).filter(k => k.startsWith('mpi.field.'))
     .sort((a, b) => JSON.parse(localStorage.getItem(a)).queuedAt - JSON.parse(localStorage.getItem(b)).queuedAt)[0]))
   ```
4. Доставить это событие на сервер «в обход» клиента — от имени того же караван-мастера
   (сессия из `state-field.json`), как если бы запрос клиента дошёл, а ответ потерялся:
   ```bash
   python tests/failure/stand.py replay --state "$WORK/state-field.json" --body "$WORK/rec06-entry.json" --journal "$WORK/rec06.csv"
   ```
   Ожидается `HTTP 200` и тело события; в Local Storage ключ всё ещё есть (клиент ответа не видел).
5. Throttling → «Pip-Boy Online». `mark "REC-06 link restored (online)"`. Клиент отправляет
   оба события: первое — повтор уже принятого, второе — новое.

Ожидается: оба запроса — `200`; ответ на повтор совпадает с ответом шага 4 (те же `eventId`,
`occurredAt`, `actorId`); оба ключа исчезли не позднее 60 с.

```bash
EID=$(python -c "import json,sys;print(json.load(open(sys.argv[1]))['input']['eventId'])" "$WORK/rec06-entry.json")
$PG -c "select count(*) from trip_field_event where event_id = '$EID'"                                     # ровно 1
$MONGO --eval "print(db.audit_event.countDocuments({'details.eventId': '$EID'}))"                          # ровно 1
```

## 4. Обрыв во время отправки — реальный обрыв канала

1. Throttling → Add… → custom profile «Pip-Boy обрыв»: 256 kbit/s, 256 kbit/s, Latency 5000 ms
   (только создать). Затем Throttling → **Offline**. `mark "REC-06 offline-3"`.
2. Зафиксировать ещё одно событие (инцидент, тяжесть `LOW`), записать его `eventId` из Local Storage.
3. Переключить на «Pip-Boy обрыв» (браузер генерирует событие `online`, клиент сразу начинает
   отправку). Как только в Network появится `POST …/events` со статусом
   `(pending)`, переключить на **Offline**. `mark "REC-06 break during send"`.
   Ожидается: запрос завершился ошибкой сети (`net::ERR_INTERNET_DISCONNECTED`), ключ остался в
   Local Storage без поля `error` (ошибка без HTTP-статуса не считается отказом сервера).
4. Проверить, успел ли сервер принять запрос:
   `$PG -c "select count(*) from trip_field_event where event_id = '<eventId>'"` — 0 или 1;
   записать фактический исход (зависит от того, на каком этапе DevTools оборвал запрос).
5. Throttling → «Pip-Boy Online». `mark "REC-06 link restored (after break)"`. Опросом до 60 с
   дождаться исчезновения ключа.

Ожидается: ровно одна строка `trip_field_event` и одна запись аудита с этим `eventId` при любом
исходе шага 4; ключ исчез. Если ключ получил `error` (например, `409`) — повтор с тем же
`eventId` был отвергнут как конфликт: это дефект идемпотентности (RL-1), записать текст ошибки.

## 5. Подтверждение доставки из очереди (UC-14)

1. Убедиться, что статус рейса B — «В пути» (`EN_ROUTE`), очередь полевых событий пуста.
2. Throttling → Offline. `mark "REC-06 offline-delivery"`.
3. Блок «Доставка» → заполнить номер пломбы `SEAL-REC`, состояние «цела», получателя, координаты,
   отметить подтверждение → «Подтвердить доставку». Ожидается ключ
   `mpi.delivery.<userId>.<B>` с `data.eventId` и надпись об ожидании отправки.
4. Throttling → «Pip-Boy Online». `mark "REC-06 link restored (delivery)"`. Дождаться
   исчезновения ключа (до 60 с).

```bash
$PG -c "select event_id, seal_matches, delivered_at from delivery_confirmation where request_id = '<B>'"   # 1 строка
$PG -c "select status from caravan_request where id = '<B>'"                                               # DELIVERED
```

Ожидается: одна строка `delivery_confirmation` с `event_id` из очереди, `seal_matches = true`,
статус рейса `DELIVERED`, одна запись аудита `DELIVERY_CONFIRMED`.

## 6. Итоговая сверка «отправлено / принято / повторы»

Отправлено — все `eventId`, побывавшие в очереди (снимки `rec05-queue-offline.json`, шаги 3–5).
Принято и повторы:

```bash
$PG -c "select kind, count(*), count(distinct event_id) from trip_field_event where request_id = '<B>' group by kind order by kind"
docker exec -e SINCE="$SINCE" mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > "$WORK/rec06-audit.jsonl"
python - "$WORK/rec06-audit.jsonl" <<'PY'
import collections, json, sys
counts = collections.Counter(json.loads(l)["eventId"] for l in open(sys.argv[1], encoding="utf-8")
                             if l.startswith("{") and json.loads(l).get("eventId") and json.loads(l)["type"].startswith(("TRIP_", "DELIVERY_")))
print("записей аудита на eventId:", dict(counts))
print("повторы:", [e for e, n in counts.items() if n > 1] or "нет")
PY
```

Ожидается: каждый отправленный `eventId` присутствует в `trip_field_event` (или
`delivery_confirmation`) ровно один раз; `count = count(distinct)`; в аудите по одной записи на
`eventId`; ни одного ключа `mpi.` в Local Storage.

## 7. Уборка

Закрыть экземпляр Chrome устройства, удалить каталог профиля `rm -rf "$TEMP/mpitest-pipboy-01"`;
стенд — `$DC down -v`, если других сценариев не осталось.

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-06 / Online (ограниченный канал, затем Online), обрыв при отправке и повтор (`timeline.txt`) |
| Проверяемая операция | Доставить очередь REC-05; повтор принятого события; обрыв во время запроса; подтверждение доставки из очереди |
| Ожидается | ≤ 60 с после возврата связи; нет потерь и повторного эффекта |
| Фактический результат и время | максимальное время доставки (шаги 2–5); отправлено / принято / повторы (шаг 6); исход шага 4.4 |
| Статус / доказательство | Пройден, если каждое событие доставлено ≤ 60 с, потерь и повторов 0; иначе Не пройден с дефектом RL-3 (время) или RL-1 (потеря, повтор, отказ повтора). Файлы: `timeline.txt`, `rec06.csv`, `rec06-audit*.jsonl`, HAR-файлы, снимки Local Storage |

Итоги для протокола: `{синхронизация}` — по этому сценарию и REC-05.
