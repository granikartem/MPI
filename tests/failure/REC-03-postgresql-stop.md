# REC-03 / RL-2, RL-1 / UC-1, UC-2, UC-3, UC-16, UC-25: остановка PostgreSQL

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы),
строка REC-03 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210).
Парный сценарий возврата — [REC-04](REC-04-postgresql-start.md), выполняется сразу после REC-03 на том же
стенде, с файлом состояния `$WORK/state-pg.json` и журналом `$WORK/rec03.csv`. Общие команды — [README](README.md).

## Ожидаемое поведение

PostgreSQL — обязательная зависимость (5.2.10, п. 1; SAD 3.2, DC-4): в ней все оперативные данные,
пользователи и история статусов. При её отказе:

- серверные операции чтения и изменения оперативных данных недоступны: клиент получает
  контролируемую ошибку (HTTP 5xx с телом ошибки) в пределах таймаута, а не зависание;
- ни одна операция не подтверждается как успешная, частичных изменений нет; в MongoDB не
  появляются записи аудита о неуспешных операциях;
- `/api/health` показывает `"postgres":"down"`;
- backend не стартует без PostgreSQL и пишет понятную диагностику (Flyway не может получить соединение);
- локальная фиксация полевого события на устройстве остаётся возможной (RL-1): событие стоит в
  очереди клиента и не помечается доставленным.

Прогноз по коду: пул HikariCP ждёт соединение 30 с (`connectionTimeout` по умолчанию), поэтому
ошибки придут примерно через 30 с; `SessionInterceptor` перепроверяет пользователя в PostgreSQL
на каждом защищённом запросе (`SessionGuard.revalidate`), так что недоступны и чтения по уже
открытой сессии. `/api/health` отвечает HTTP 200 и `"status":"degraded"` — так же, как при отказе
MongoDB (`backend/src/main/java/com/karavany/common/health/HealthController.java:28–36`): вид
зависимости ответ не различает, это записывается как расхождение с 5.2.10 п. 3.

## 1. Исходное состояние служб

| № | Действие | Ожидаемое наблюдение | Записать |
| --- | --- | --- | --- |
| 1.1 | `$DC ps` | все 5 служб `running`, `postgres` и `mongo` — `healthy` | `$WORK/services-before-pg.txt` |
| 1.2 | `curl -s -w ' %{http_code}\n' $MPITEST_API/api/health` | `200`, `"postgres":"up"`, `"mongo":"up"`, `"status":"ok"` | ответ |
| 1.3 | `$PG -c 'select max(version::int) from flyway_schema_history where success'` | `10` (миграции V1…V10 применены) | версия схемы |

## 2. Подготовка данных

```bash
python tests/failure/stand.py seed --state "$WORK/state-pg.json"
python tests/failure/stand.py request --state "$WORK/state-pg.json" --tag REC-03-A           # DRAFT — для отмены
python tests/failure/stand.py request --state "$WORK/state-pg.json" --tag REC-03-B --ready   # READY — полевые события
counts before-pg "$WORK/state-pg.json"
```

Полевой клиент (подготовка к шагу 5.6) — по эмуляции [8.1](../../docs/TestPlan.md#81-base-system-hardware-базовое-аппаратное-обеспечение):

1. Запустить отдельный экземпляр Chrome с собственным каталогом профиля (одно логическое
   устройство — один каталог, см. [REC-05, шаг 2](REC-05-pipboy-offline.md#2-устройство-pip-boy)):
   `"/c/Program Files/Google/Chrome/Application/chrome.exe" --user-data-dir="$(cygpath -w "$TEMP")\\mpitest-pipboy-rec03" --no-first-run --new-window http://localhost:57173 &`
2. DevTools (F12) → Device Mode (Ctrl+Shift+M) → устройство «Pip-Boy 256×128»
   (256×128, DPR 1, Mobile — создаётся так же, как в REC-05).
3. Войти караван-мастером заявки B (логин — поле `requests[].masterLogin` в `state-pg.json`,
   пароль — `password`), открыть рейс B в реестре. Вход выполнять **до** остановки PostgreSQL.

## 3. Контрольные количества до отказа

Файлы `$WORK/pg-counts-before-pg.txt`, `$WORK/mongo-counts-before-pg.txt`; начало окна аудита:

```bash
export SINCE=$(date -u +%FT%TZ); echo "SINCE=$SINCE" >> "$WORK/timeline.txt"
```

## 4. Отключение PostgreSQL

```bash
mark "REC-03 stop postgres"
$DC stop postgres
$DC ps postgres                    # Exited (0); том mpitest-rec_pgdata сохранён
```

## 5. Операции во время отказа (backend запущен)

```bash
export OP="python tests/failure/stand.py op --state $WORK/state-pg.json --journal $WORK/rec03.csv"
```

| № | Операция (UC) | Команда / действие | Ожидается | Записать |
| --- | --- | --- | --- | --- |
| 5.1 | Диагностика | `$OP health` | `"postgres":"down"`; ответ в пределах таймаута пула | ответ, длительность |
| 5.2 | Реестр рейсов (UC-3) | `$OP registry` | 5xx с телом ошибки, без данных; не 200 с пустым списком | код, тело, длительность |
| 5.3 | Создание заявки (UC-1) | `$OP create --tag REC-03-NEW` | 5xx, заявка не создана | код, длительность |
| 5.4 | Отмена A (UC-2) | `$OP cancel --request <A>` | 5xx, статус A не изменён | код, длительность |
| 5.5 | Полевое событие LOADED по B через API (UC-16) | `$OP event --kind LOADED --request <B>` | 5xx, событие не принято | код, eventId, длительность |
| 5.6 | Полевое событие в клиенте (UC-16, RL-1) | В профиле Pip-Boy: «Отметить загрузку» → заполнить → сохранить | Событие видно в блоке «Этапы рейса и полевой журнал» с текстом «ожидает синхронизации»; в DevTools → Application → Local Storage → `http://localhost:57173` появился ключ `mpi.field.<userId>.<eventId>` | eventId, снимок экрана и значения ключа `$WORK/rec03-queue.png` |
| 5.7 | Вход (UC-25) | `$OP login` | 5xx или отказ, сессия не выдана | код |
| 5.8 | Web-клиент диспетчера | Обновить страницу реестра в обычном профиле | Понятный текст ошибки, а не пустой реестр как «нет данных» | снимок `$WORK/rec03-ui.png`, текст |

После 5.6 подождать один цикл отправки клиента (15 с, `fieldQueue.ts`) и повторно открыть
Local Storage: ключ должен остаться, в записи нет поля `error` (ошибка 5xx не считается отказом
сервера по существу, событие будет отправлено повторно). Ожидание — опросом: обновлять вкладку
Application до 30 с, а не фиксированной паузой.

Проверка отсутствия ложных записей аудита во время отказа:

```bash
docker cp tests/failure/audit.js mpitest-rec-mongo-1:/tmp/audit.js
docker exec -e SINCE="$SINCE" mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > "$WORK/audit-pg-outage.jsonl"
```

Ожидается: в выгрузке нет `REQUEST_CREATED`, `REQUEST_STATUS_CHANGED`, `TRIP_LOADED` для объектов
организации REC-03; допустим только `LOGIN_FAILED`, если вход дошёл до записи аудита.
Контрольные количества во время отказа: `counts outage-pg "$WORK/state-pg.json"` — часть PostgreSQL
даёт ошибку подключения, часть MongoDB показывает, что `audit_event` не вырос на операции 5.2–5.5.

## 6. Старт backend во время отказа

```bash
mark "REC-03 restart backend without postgres"
docker restart mpitest-rec-backend-1
for i in $(seq 1 60); do
  state=$(docker inspect -f '{{.State.Status}}' mpitest-rec-backend-1)
  [ "$state" = "exited" ] && break
  curl -sf $MPITEST_API/api/health >/dev/null && break
  sleep 2
done
docker inspect -f '{{.State.Status}} exit={{.State.ExitCode}}' mpitest-rec-backend-1
docker logs --since 3m mpitest-rec-backend-1 > "$WORK/rec03-backend-start.log" 2>&1
grep -n -E "Flyway|HikariPool|UnknownHost|Connection refused|APPLICATION FAILED TO START" "$WORK/rec03-backend-start.log" | head
```

Ожидается: контейнер `exited`, код выхода ≠ 0 (в override `restart: "no"`, поэтому он не
перезапускается в цикле); в журнале — `APPLICATION FAILED TO START` либо исключение создания
бина `flyway`/`entityManagerFactory` с причиной `UnknownHostException: postgres` или `Connection refused`.
`/api/health` не отвечает (соединение отвергнуто). Если backend всё же стартовал — фактический
результат записывается и заводится дефектом RL-2 (запуск без обязательной зависимости).

Полевой клиент в это время: событие 5.6 остаётся в очереди, повторные попытки получают ошибку
связи (Vite proxy отвечает 502/504), ключ в Local Storage сохраняется.

## 7. Возврат

Возврат PostgreSQL, старт backend и сверка — [REC-04](REC-04-postgresql-start.md). Профиль браузера
Pip-Boy не закрывать и данные сайта не очищать.

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-03 / PostgreSQL остановлена (`$DC stop postgres`, время из `timeline.txt`) |
| Проверяемая операция | реестр, создание, отмена, полевое событие (API и клиент), вход, запуск backend |
| Ожидается | Оперативные операции недоступны; ложных подтверждений нет; backend не стартует с диагностикой; локальная фиксация возможна |
| Фактический результат и время | коды и длительности 5.1–5.7 из `rec03.csv`; ключ очереди 5.6; состояние и выдержка журнала старта (п. 6) |
| Статус / доказательство | Пройден, если 5.2–5.5 и 5.7 — 5xx без изменений, 5.6 — событие в очереди, п. 6 — отказ старта с понятной причиной; дефект RL-2 при 2xx без данных или старте без PostgreSQL; расхождение `/api/health` (одинаковый `degraded`) записать отдельно. Файлы: `rec03.csv`, `timeline.txt`, `audit-pg-outage.jsonl`, `rec03-backend-start.log`, снимки |

Дополнительно в шапку: состояние служб до испытания, способ отключения, идентификатор профиля
Chrome, `userId` караван-мастера, локальный `eventId` события 5.6.
