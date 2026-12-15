# Сценарии отказа и восстановления REC-01…REC-06

Ручная и стендовая часть вида [5.2.10 тест-плана](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы).
Результат каждого сценария — строка [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210);
поля строки перечислены в конце каждого файла. Автоматическая часть того же вида
(`*DegradationTest`, `*OutageTest`) — в `backend/src/test/java/com/karavany/<модуль>/`.

| Сценарий | Воздействие | Требования | Прецеденты |
| --- | --- | --- | --- |
| [REC-01](REC-01-mongodb-stop.md) | Остановка MongoDB, операции и старт backend при отказе | RL-2, RL-4 | UC-1, UC-2, UC-3, UC-16, UC-25 |
| [REC-02](REC-02-mongodb-start.md) | Возврат MongoDB, новые операции, сверка аудита периода отказа | RL-4, RL-5, RL-1 | UC-1, UC-2, UC-16, UC-25 |
| [REC-03](REC-03-postgresql-stop.md) | Остановка PostgreSQL, операции и старт backend при отказе | RL-2, RL-1 | UC-1, UC-2, UC-3, UC-16, UC-25 |
| [REC-04](REC-04-postgresql-start.md) | Возврат PostgreSQL, старт backend, сверка данных | RL-2, RL-3 | UC-1, UC-3, UC-16 |
| [REC-05](REC-05-pipboy-offline.md) | Полевой клиент без связи, перезапуск клиента | RL-1 | UC-14, UC-16, UC-17, UC-19 |
| [REC-06](REC-06-pipboy-network-break.md) | Возврат связи, обрыв при отправке, повтор | RL-3, RL-1 | UC-14, UC-16, UC-17, UC-19 |

Порядок: REC-01 → REC-02 и REC-03 → REC-04 — пары «отказ — возврат» на одном стенде и одном
журнале; REC-05 → REC-06 — на одном профиле браузера. Пары между собой независимы: каждая
готовит свою организацию и свои заявки.

## Стенд

Проектный `docker-compose.yml` поднимается **только** с отдельным именем проекта и файлом
переопределения портов [docker-compose.test.yml](docker-compose.test.yml): на рабочем компьютере
заняты 5432, 8080, 5173, 27017, 8089 (чужие контейнеры) и 55432, 57017 (стенд другого вида
испытаний). Чужие контейнеры не останавливать и не перезапускать, `docker system prune` не выполнять.

Команды — из корня репозитория в Git Bash. `MSYS_NO_PATHCONV=1` нужен, чтобы Git Bash не
переписывал пути внутри контейнера (`/tmp/...`).

```bash
export MSYS_NO_PATHCONV=1
export DC="docker compose -p mpitest-rec -f docker-compose.yml -f tests/failure/docker-compose.test.yml"
export PG="docker exec -i mpitest-rec-postgres-1 psql -U karavany -d karavany -At -F |"
export MONGO="docker exec -i mpitest-rec-mongo-1 mongosh karavany --quiet"
export MPITEST_API=http://localhost:57080
export WORK=tests/failure/results/$(date -u +%Y%m%dT%H%M%SZ)   # каталог прогона: журналы, выборки, снимки
mkdir -p "$WORK"

netstat -ano | grep LISTENING | grep -E ":(57432|57027|57089|57080|57173) "   # пусто — порты свободны
$DC up -d --build
$DC ps                                          # 5 служб: postgres, mongo (healthy), mock-intel, backend, frontend
curl -s $MPITEST_API/api/health                 # {"postgres":"up","mongo":"up","status":"ok",...}
```

| Служба | Контейнер | Адрес на рабочем компьютере |
| --- | --- | --- |
| web-клиент (Vite dev server) | `mpitest-rec-frontend-1` | http://localhost:57173 |
| backend | `mpitest-rec-backend-1` | http://localhost:57080 |
| PostgreSQL 16 | `mpitest-rec-postgres-1` | 127.0.0.1:57432, karavany/karavany |
| MongoDB 7 | `mpitest-rec-mongo-1` | 127.0.0.1:57027 |
| WireMock | `mpitest-rec-mock-intel-1` | http://localhost:57089 |

Web-клиент открывать именно по `http://localhost:57173`: полевой клиент создаёт идентификатор
события через `crypto.randomUUID()`, а он доступен только в защищённом контексте (HTTPS или localhost).

Уборка после прогона (удаляет только контейнеры, сеть и тома проекта `mpitest-rec`):

```bash
$DC down -v
docker ps -a --filter name=mpitest-rec    # пусто
```

## Общие средства

- [stand.py](stand.py) — подготовка данных и операции через REST: `seed` (организация и
  пользователи всех ролей, сессии), `request [--ready]` (заявка Primm → Novac, при `--ready` —
  команда, манифест, припасы и статус READY), `op` (одна операция с записью в журнал CSV:
  время начала и конца по UTC, длительность, операция, идентификатор, HTTP-статус, ответ),
  `relogin`, `replay`. Сессии сохраняются в файл состояния: вход пишет аудит в MongoDB, поэтому
  при её остановке войти заново может быть нельзя.
- [audit.js](audit.js) — выгрузка `audit_event` за окно времени в JSON Lines с приведением UUID к строке.
- [reconcile.py](reconcile.py) — сверка журнала операций с PostgreSQL и аудитом: пропуски,
  повторы, ложные подтверждения и частичные изменения перечисляются по идентификаторам.

### Контрольные количества

Снимаются одним и тем же запросом до отказа, во время отказа (если хранилище доступно) и после
возврата; результат сохраняется в файл каталога прогона.

Функция определяется один раз в сессии Git Bash; первый аргумент — метка момента (`before`,
`outage`, `after` с суффиксом сценария), второй — файл состояния `stand.py` (по умолчанию
`$WORK/state.json`), из него берётся организация:

```bash
counts() {
  local ORG STATE=${2:-$WORK/state.json}
  ORG=$(python -c "import json,sys;print(json.load(open(sys.argv[1]))['organizationId'])" "$STATE")
  $PG > "$WORK/pg-counts-$1.txt" <<SQL
select 'organization', count(*) from organization
union all select 'app_user', count(*) from app_user
union all select 'caravan_request', count(*) from caravan_request
union all select 'caravan_request_org', count(*) from caravan_request where organization_id = '$ORG'
union all select 'request_status_history_org', count(*) from request_status_history h
          join caravan_request r on r.id = h.request_id where r.organization_id = '$ORG'
union all select 'trip_field_event_org', count(*) from trip_field_event e
          join caravan_request r on r.id = e.request_id where r.organization_id = '$ORG'
union all select 'delivery_confirmation', count(*) from delivery_confirmation
union all select 'flyway_max_version', max(version::int) from flyway_schema_history where success;
SQL
  $MONGO --eval 'printjson({audit_event: db.audit_event.countDocuments({}), risk_assessment: db.risk_assessment.countDocuments({})})' \
    > "$WORK/mongo-counts-$1.txt"
  cat "$WORK/pg-counts-$1.txt" "$WORK/mongo-counts-$1.txt"
}
mark() { echo "$(date -u +%FT%T.%3NZ) $*" | tee -a "$WORK/timeline.txt"; }
```

Если одно из хранилищ остановлено, его часть выдаёт ошибку подключения — это и есть
наблюдение «во время отказа», файл всё равно сохраняется.

### Журнал времени

Каждое воздействие на службы записывается строкой в `$WORK/timeline.txt` функцией
`mark <действие>` (определена выше): остановка и запуск службы,
переключение сетевого профиля, перезапуск клиента. Строки операций пишет `stand.py op`
в CSV-журнал; оба файла прикладываются к протоколу.

## Найденные заранее расхождения

До прогона по коду и документации выявлены расхождения, которые сценарии должны подтвердить
или опровергнуть фактом (подробности и доказательства — в соответствующих файлах):

1. Запись аудита в MongoDB выполняется внутри транзакции PostgreSQL той же операции
   (`RequestService.create`, `RequestStatusService.changeStatus`, `AuthService.login`,
   `TripOperationsController.record`, `TripPreparationController.deliver` — все `@Transactional`,
   `AuditEventRepository.save` вызывается без перехвата ошибки).
   Ожидание по коду: при остановленной MongoDB вход и операции изменения завершаются ошибкой
   после ожидания выбора сервера драйвером (30 с по умолчанию) и откатываются, то есть основные
   операции PostgreSQL недоступны. Это противоречит критерию успеха 5.2.10 и SAD 10
   («событие в MongoDB пишется … вне этой транзакции»). Сценарий REC-01.
2. `/api/health` отвечает HTTP 200 и `status: degraded` одинаково при отказе MongoDB и PostgreSQL:
   вида зависимости (обязательная/вспомогательная) ответ не различает (5.2.10, п. 3).
3. Очередь полевого клиента хранится в `localStorage` (`frontend/src/fieldQueue.ts`,
   `frontend/src/deliveryQueue.ts`), а не в IndexedDB, как написано в TestPlan 8.1 п. 4,
   протоколе 7.4.10 (REC-05 «снимок IndexedDB») и диаграмме развёртывания SAD.
4. Полевой клиент не является PWA: нет манифеста и service worker, оболочка приложения не
   кэшируется, поэтому перезагрузка страницы без связи невозможна (SAD 9 «оболочка приложения
   хранится на устройстве», TestPlan 8.1 п. 1). Очередь при этом сохраняется в профиле браузера.
5. Очередь отправляется по одному событию на запрос (`POST /api/requests/{id}/events`), а не одним
   пакетом, как описано в SAD 9 «Полевой клиент: очередь и пакетная передача».
6. В `trip_field_event` нет серверного времени приёма: есть только `occurred_at` с устройства.
   Время доставки по RL-3 измеряется по `audit_event.occurredAt` (время сервера) и вкладке Network.
