# Виды тестирования: скрипты, результаты, как проверить

Документ описывает, как запустить каждый вид тестирования из
[TestPlan 5.2.1–5.2.12](TestPlan.md#52-planned-test-types-применяемые-виды-тестирования) **отдельным
скриптом**, где смотреть результат и как убедиться, что он действительно получен. Фактические
цифры последнего полного локального прогона — в [TestRuns.md](TestRuns.md); общая обвязка
(`make`, `run-tests.sh`, отчёты) — в [TestScripts.md](TestScripts.md).

**Протоколы по шаблонам 7.4:** для каждого вида сформирован отдельный заполненный протокол
7.4.1–7.4.12 — [`docs/protocols/README.md`](protocols/README.md). Запуск вида обновляет его
протокол автоматически (`db.sh` → `7.4.1-db.md`, `business-cycle.sh` → `7.4.3-business-cycle.md`, …);
`run-all.sh` пересобирает все 12. Ручная пересборка — `./scripts/tests/protocols.sh`
(по последнему полному прогону) или `make test-protocols`.

## Быстрый старт

```bash
./scripts/tests/run-all.sh              # все локальные виды 5.2.1–5.2.11 (долго, ~15–25 мин)
./scripts/tests/db.sh                   # один вид — пример: 5.2.1 БД
./scripts/tests/run-all.sh db stress    # только перечисленные виды
./scripts/tests/single.sh com.karavany.cycle.CaravanCycleTest   # один backend-тест
./scripts/tests/helios.sh               # 5.2.12: только печатает инструкцию для «Гелиоса»
```

Те же виды доступны из `Makefile`: `make test-db`, `make test-functional`, `make test-cycle`,
`make test-ui`, `make test-performance`, `make test-load`, `make test-stress`,
`make test-integration`, `make test-security`, `make test-recovery`, `make test-configuration`,
`make test-helios`, `make test-all`, `make test-single TEST=...`.

Каждый скрипт пишет полный лог и строку итога в `reports/test-runs/<run-id>/`:

- `<вид>.log` — весь вывод;
- `summary.tsv` — `вид`, `PASS`/`FAIL`/`SKIP`, секунды, время UTC, путь к логу.

Каталог `<run-id>` — это `TEST_RUN_ID` (по умолчанию `YYYYMMDD-HHMMSS`); для k6-видов он же
используется как `LOAD_REVISION` → `tests/load/results/<run-id>/`. `reports/` и `tests/load/results/`
— локальные артефакты и в git не входят; зафиксированный итог — в [TestRuns.md](TestRuns.md).

## Виды, скрипты и что считается результатом

| Вид (TestPlan) | Скрипт / make | Что именно запускается | Критерий успеха | Где смотреть результат |
| --- | --- | --- | --- | --- |
| **5.2.1** БД | [`scripts/tests/db.sh`](../scripts/tests/db.sh) · `make test-db` | `DatabaseScriptsTest` (DB-01, Testcontainers) + `tests/db/postgresql.sql` (48 кейсов), `tests/db/mongodb.js` (9), `tests/db/transactions.sh` (DB-03, 1) | JUnit 3/3; 0 строк `|FAIL|` в psql/mongosh/транзакциях | `reports/test-runs/<id>/db-postgresql.log`, `db-mongodb.log`, `db-transactions.log`, `db.log`; JUnit HTML |
| **5.2.2** Функциональное | [`functional.sh`](../scripts/tests/functional.sh) · `make test-functional` | 24 модульных класса без БД, бизнес-цикла, безопасности, конфигурации и отказов (278 тестов) | 0 failed/errors/skipped | `backend/build/reports/tests/test/index.html`; `reports/test-runs/<id>/functional.log` |
| **5.2.3** Бизнес-цикл | [`business-cycle.sh`](../scripts/tests/business-cycle.sh) · `make test-cycle` | `CaravanCycleTest` (BC-01 полный цикл UC-1…UC-22, BC-02 отмена с резервом) — 2 теста | 2/2 passed | JUnit HTML; `reports/test-runs/<id>/business-cycle.log` |
| **5.2.4** Интерфейс | [`ui.sh`](../scripts/tests/ui.sh) · `make test-ui` | Selenium: 8 классов `com.karavany.ui.*` (202 теста); Playwright E2E: 49 сценариев × desktop/mobile = 98 запусков + walkthrough | Selenium 0 failed; Playwright `expected 98 / unexpected 0 / flaky 0` | `backend/build/reports/tests/test/index.html`; `tests/e2e/playwright-report/index.html`; `tests/e2e/walkthrough/index.html`; `tests/e2e/artifacts/results.json` |
| **5.2.5** Производительность | [`performance.sh`](../scripts/tests/performance.sh) · `make test-performance` | k6 `tests/load/performance.js` — короткий режим (SHORT=1, SCALE=0.05, ступени 3/5/8/10 ВП) | exit 0, пороги short-режима выполнены; протокол и сверка записаны | `tests/load/results/<id>/performance-protocol.md`, `-summary.json`, `-events.log` |
| **5.2.6** Нагрузочное | [`load.sh`](../scripts/tests/load.sh) · `make test-load` | k6 `tests/load/nominal.js` — короткий режим (10 ВП, плато 120 с, 25 рейсов) | exit 0, пороги short-режима выполнены | `tests/load/results/<id>/nominal-protocol.md`, `-summary.json`, `-events.log` |
| **5.2.7** Стресс | [`stress.sh`](../scripts/tests/stress.sh) · `make test-stress` | k6 `tests/load/stress.js` — короткий режим (ступени 15/20 ВП, burst 160 событий, восстановление) | exit 0, пороги и STRESS-01…03 выполнены | `tests/load/results/<id>/stress-protocol.md`, `-summary.json`, `-events.log` |
| **5.2.8** Интеграционное | [`integration.sh`](../scripts/tests/integration.sh) · `make test-integration` | `com.karavany.integration.*` — 16 классов, 537 тестов, Testcontainers PostgreSQL/MongoDB/мок | все INT-тесты passed, 0 skipped | JUnit HTML; `backend/build/integration-evidence/` (INT-292); `docs/IntegrationGapsReport.md` |
| **5.2.9** Безопасность | [`security.sh`](../scripts/tests/security.sh) · `make test-security` | `com.karavany.security.*` (8 классов, 38 тестов) + `spotbugsMain`/`spotbugsHighGate` + `npm audit --audit-level=high` | 38/38 passed; SpotBugs High = 0; npm audit high = 0 | JUnit HTML; `backend/build/reports/spotbugs/main.xml`; вывод `npm audit` в `security.log` |
| **5.2.10** Отказы | [`recovery.sh`](../scripts/tests/recovery.sh) · `make test-recovery` | Авто-часть: `AuditDegradationTest` (DEG-01…03) + `PostgresOutageTest` (OUT-01…04) — 7 тестов. Ручные REC-01…06 — вне скрипта | 7/7 passed | JUnit HTML; `reports/test-runs/<id>/recovery.log`; ручные — `tests/failure/README.md` |
| **5.2.11** Конфигурационное | [`configuration.sh`](../scripts/tests/configuration.sh) · `make test-configuration` | `ClientConfigMatrixTest` (CFG-01…07) + `MongoTimeoutConfigTest` — 11 тестов; `backend/src/test/resources/config/matrix.json` | 11/11 passed | JUnit HTML; `reports/test-runs/<id>/configuration.log` |
| **5.2.12** Установка | [`helios.sh`](../scripts/tests/helios.sh) · `make test-helios` | **Только на «Гелиосе»**; локально ничего не запускает — печатает инструкцию | SKIP локально; результат — только с Гелиоса | `tests/install/INSTALL-checklist.md`, `tests/security/SEC-ops-checklist.md`, `scripts/helios/README.md` |

## Подробно: что проверяет вид и как убедиться в результате

### 5.2.1 БД — `./scripts/tests/db.sh`

Что входит:

- **DB-01** — `com.karavany.db.DatabaseScriptsTest` (Testcontainers): Flyway с нуля V1…V14, повторный
  `migrate` без изменений, обновление V10→V11 на контрольных данных; проверяет 21 контрольную точку,
  18 шаблонов, 44 участка и новые координаты/CHECK из V12/V13.
- **DB-02…DB-51** — `tests/db/postgresql.sql` (48 кейсов): таблицы, ограничения, индексы, миграции,
  CHECK, `route_code_seq`, план запроса и т. п.
- **DB-04, DB-52…DB-59** — `tests/db/mongodb.js` (9 кейсов): коллекции `audit_event`/`risk_assessment`,
  индексы, TTL (ждёт до 150 с).
- **DB-03** — `tests/db/transactions.sh`: два соединения PostgreSQL, COMMIT/ROLLBACK (внутри контейнера
  `postgres` — в образе есть bash 4+ для `coproc`).

Как проверяется: SQL/JS-харнессы печатают по строке на кейс `DB-NN|PASS|…` или `DB-NN|FAIL|…`;
скрипт сам считает PASS/FAIL и возвращает ненулевой код при любом `FAIL` или ошибке `psql`/`mongosh`.

Как проверить вручную:

```bash
cat reports/test-runs/<run-id>/summary.tsv | grep '^db'
grep -c '|FAIL|' reports/test-runs/<run-id>/db-postgresql.log   # 0
grep -c '|PASS|' reports/test-runs/<run-id>/db-postgresql.log   # 48
grep -c '|PASS|' reports/test-runs/<run-id>/db-mongodb.log      # 9
grep 'DB-03|PASS' reports/test-runs/<run-id>/db-transactions.log
# HTML JUnit: backend/build/reports/tests/test/index.html → DatabaseScriptsTest (3/3)
```

Харнесс работает на запущенном compose-стенде через `docker exec` (контейнеры находит сам через
`docker compose ps -q postgres|mongo`); данные не портит — PostgreSQL-кейсы идут в транзакциях с
ROLLBACK, MongoDB-кейсы удаляют свои документы, транзакционный скрипт чистит свои строки.

### 5.2.2 Функциональное — `./scripts/tests/functional.sh`

Запускает все модульные тесты, кроме отнесённых к другим видам (БД, бизнес-цикл, безопасность,
конфигурация, отказы): 24 класса, 278 тестов. Это «быстрый обязательный минимум»; прежняя команда
`make unit` по-прежнему запускает всю unit-группу целиком (30 классов, включая SEC/CFG/DB/…) — см.
[TestScripts.md](TestScripts.md).

Как проверить: `JUnit: классов 24, тестов 278, падений 0, ошибок 0, пропущено 0` в
`reports/test-runs/<id>/functional.log`; HTML-отчёт JUnit; или `VERBOSE=1 ./scripts/tests/functional.sh`
покажет список классов.

### 5.2.3 Бизнес-цикл — `./scripts/tests/business-cycle.sh`

`CaravanCycleTest`: BC-01 — сквозной цикл UC-1…UC-22 с передачей ролей (CHECKPOINT, GATE 120 CAPS,
INCIDENT HIGH → DELAYED, recovery, приёмка, CLOSED, отчёт 3532.50, `.holo`); BC-02 — READY→CANCELLED с
возвратом резерва. Как проверить: `JUnit: классов 1, тестов 2, падений 0` и HTML-отчёт.

### 5.2.4 Интерфейс — `./scripts/tests/ui.sh`

- **Selenium**: 8 классов `com.karavany.ui.*` (навигация, вход, формы, состояния экранов, вёрстка
  Pip-Boy/терминала, инфраструктура). Запускается через Gradle (`-Dui.*`), поднимает Vite и Chrome.
- **Playwright E2E**: 49 сценариев (34 UC + карта маршрутов + приёмка караван-мастером) ×
  desktop 1024×768 / mobile 512×256 = 98 запусков, пошаговые снимки → walkthrough.
- Ручной чек-лист: [ManualUiScenarios.md](ManualUiScenarios.md), `tests/ui/checklist.md`.

Как проверить:

```bash
# JUnit-отчёт Selenium: backend/build/reports/tests/test/index.html (классы com.karavany.ui.*)
# Playwright: открыть tests/e2e/playwright-report/index.html или:
cd tests/e2e && npx playwright show-report
cat tests/e2e/artifacts/results.json | python3 -c 'import json,sys; print(json.load(sys.stdin)["stats"])'
# expected 98 / unexpected 0 / flaky 0 / skipped 0
# Пошаговая галерея: tests/e2e/walkthrough/index.html (2 профиля, 458 снимков)
```

Один сценарий Playwright: `make e2e-uc UC="UC-7"`; один Selenium-класс — `./scripts/tests/single.sh
com.karavany.ui.LoginUiTest` (нужны те же `-Dui.chrome.*`, см. ниже).

На macOS/в песочнице Selenium может требовать явные Chrome/драйвер и флаги (Selenium Manager не
может их скачать/запустить Chrome):

```bash
export UI_CHROME_BINARY="$PWD/backend/build/audit/selenium/chrome/mac-arm64/159.0.8154.59/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing"
export UI_CHROMEDRIVER="$PWD/backend/build/audit/selenium/chromedriver/mac-arm64/159.0.8154.59/chromedriver"
export UI_CHROME_ARGS="--no-sandbox --disable-gpu"
./scripts/tests/ui.sh
```

В CI (ubuntu-latest, Chrome предустановлен) эти переменные не нужны.

### 5.2.5–5.2.7 Производительность, нагрузка, стресс — `performance.sh`, `load.sh`, `stress.sh`

Все три используют общий профиль `tests/load/profile.js` (роли, доли, паузы, seed, пороги) и seed
`tests/load/data/seed.mjs`; скрипты вызывают существующий `scripts/run-tests.sh load-smoke <сценарий>`:

- **5.2.5** `performance.js` — ступени 50/100/150/200 (в short-режиме 3/5/8/10 ВП), прогрев/измерение;
- **5.2.6** `nominal.js` — 200 ВП, плато 60 мин (short: 10 ВП, 120 с, 25 рейсов);
- **5.2.7** `stress.js` — 300/400 ВП, досылка очередей, возврат на 200 и восстановление (short:
  15/20 ВП, 160 событий burst, 30 с recovery window).

По умолчанию — **короткий режим** (`SHORT=1`, `SCALE=0.05`, 3 дня истории; ~3–5 мин на вид):
он проверяет, что сценарий, пороги и сверка работают, но **не подтверждает** полный профиль.
Полный профиль: `LOAD_FULL=1 ./scripts/tests/performance.sh` (или `load.sh`/`stress.sh`) —
`SHORT=0`, `SCALE=1`, 40–80 мин, полный объём данных.

Как проверить:

```bash
cat tests/load/results/<run-id>/performance-protocol.md   # таблица протокола 7.4.5 + вердикты
cat tests/load/results/<run-id>/performance-summary.json
# exit code 0 — пороги выполнены; 99 — нарушен порог; 108 — аварийная остановка stress
cat reports/test-runs/<run-id>/summary.tsv | grep -E 'performance|^load|stress'
# сверка журнала: *-events-reconcile.json (lost 0, duplicate 0)
```

`make load-smoke` (старая команда) = короткий `nominal`; `make load-smoke LOAD_SCRIPT=performance`
позволяет выбрать сценарий вручную. Полные прогоны — только отдельным окном, не в `run-all`.

### 5.2.8 Интеграционное — `./scripts/tests/integration.sh`

`com.karavany.integration.*`: контракты REST, откаты на последнем шаге, идемпотентность полевых
событий, внешние адаптеры (Wasteland Intel/NCR), финансовый отчёт, подготовка/операции рейса, карта
маршрутов, доказательства 7.4.8 (`EvidenceCaptureIntegrationTest`, артефакты в
`backend/build/integration-evidence/`). Всего 16 классов, 537 тестов.

Как проверить: `JUnit: классов 16, тестов 537, падений 0` в `integration.log` и JUnit HTML; матрица
`INT-NN → тест` — [IntegrationGapsReport.md](IntegrationGapsReport.md),
[IntegrationTestTraceability.md](IntegrationTestTraceability.md). Отдельный класс:
`./scripts/tests/single.sh com.karavany.integration.MapRoutesIntegrationTest`.

### 5.2.9 Безопасность — `./scripts/tests/security.sh`

- `com.karavany.security.*` — 8 классов, 38 тестов: аутентификация, пароли, сессии, матрица доступа
  (`RequestStatusAccessTest`, `RequestDataAccessTest`, `UserActivationAccessTest`,
  `IncidentNoticesAccessTest`), `AuthServiceTest`, `PasswordHasherTest`, `SessionGuardTest`,
  `UserPrincipalTest`.
- `spotbugsMain` + `spotbugsHighGate` — 0 находок приоритета High; полный отчёт в
  `backend/build/reports/spotbugs/main.xml` (Low/Medium допускаются, High валит сборку).
- `npm audit --audit-level=high` для frontend — 0 уязвимостей high+.

Как проверить:

```bash
grep -E 'JUnit:|spotbugsMain|npm audit' reports/test-runs/<run-id>/security.log
grep -c 'priority="1"' backend/build/reports/spotbugs/main.xml   # 0 (High)
(cd frontend && npm audit --audit-level=high)                    # found 0 vulnerabilities
```

**Не входит** (только «Гелиос»): ZAP-сканирование, сетевой периметр/SEC-05, живой CI,
OWASP Dependency-Check — см. `tests/security/SEC-ops-checklist.md`, `.github/workflows/ci.yml`.

### 5.2.10 Отказы и восстановление — `./scripts/tests/recovery.sh`

Автоматическая часть: `AuditDegradationTest` (DEG-01…DEG-03 — отказ аудита/снимка риска не отменяет
операцию, health `degraded`) + `PostgresOutageTest` (OUT-01…OUT-04 — отказ PostgreSQL: операции не
подтверждаются, частичных изменений и аудита нет) — 7 тестов. Ручные сценарии REC-01…REC-06
(остановка/возврат MongoDB и PostgreSQL, офлайн Pip-Boy, обрыв сети) требуют отдельного стенда
`tests/failure` и выполняются по `tests/failure/README.md`; в скрипт они не входят.

Как проверить: JUnit HTML (2 класса, 7 тестов); `reports/test-runs/<id>/recovery.log`; для ручных —
`tests/failure/results/<дата>/` (журналы и выборки сценария).

### 5.2.11 Конфигурационное — `./scripts/tests/configuration.sh`

`ClientConfigMatrixTest` (CFG-01…CFG-07: матрица `backend/src/test/resources/config/matrix.json`,
строки/проекты Playwright, сетевые профили, версии серверных компонентов — включая проверку
`mock-integrations/Dockerfile` на Node 22 и compose-сервиса `mock-intel`) + `MongoTimeoutConfigTest`
(границы таймаутов MongoDB) — 11 тестов.

Как проверить: JUnit HTML (2 класса, 11 тестов). Профили desktop/mobile подтверждаются в 5.2.4
(Playwright). **Не автоматизировано:** Firefox/Opera, viewport 256×128, физические устройства.

### 5.2.12 Установка и обновление — `./scripts/tests/helios.sh` (не запускается локально)

Этот вид **не выполняется на машине разработчика**: нужен сервер «Гелиос» (SSH, FreeBSD/nginx,
PostgreSQL/MongoDB, релизный пакет). `helios.sh` не запускает никаких тестов — только печатает
инструкцию и завершается успешно (в `summary.tsv` — `SKIP`).

На «Гелиосе» выполняются:

1. `tests/install/INSTALL-checklist.md` — INSTALL-01…INSTALL-05: установка, параметры, `/api/health`,
   вход суперпользователя, реестр.
2. `tests/security/SEC-ops-checklist.md` — SEC-05: адреса прослушивания, SSH-туннель, HTTPS, cookie.
3. `scripts/helios/README.md` — `update.sh --check`, `--dry-run`, `update.sh <версия>`, откат,
   `backup.sh`, `stop.sh`.
4. `tests/failure/REC-01…REC-06` — серверная часть сценариев отказа/восстановления.

То же касается серверных частей 5.2.9 (ZAP/периметр), 5.2.10 (остановка БД на Гелиосе) и 5.2.11
(серверные параметры) — локальные скрипты их не покрывают и не должны: это отдельный контур.

## Что НЕ запускается на этой машине (только «Гелиос»)

- 5.2.12 — установка, обновление, откат (`tests/install`, `scripts/helios`).
- 5.2.9 — ZAP, сетевой периметр, SEC-05, OWASP Dependency-Check (CI отдельным job).
- 5.2.10 — серверные REC-сценарии остановки/возврата БД (ручные `tests/failure`).
- 5.2.11 — серверные параметры и Firefox/Opera/256×128.
- Полные (не short) нагрузочные прогоны 5.2.5–5.2.7 — слишком долгие для локального `run-all`
  (запускаются вручную `LOAD_FULL=1`, отдельным окном).

## Как устроены общие итоги

`./scripts/tests/run-all.sh` создаёт `reports/test-runs/<run-id>/summary.tsv` и логи всех видов
(5.2.1–5.2.11; 5.2.12 пропускается). Сводный человекочитаемый отчёт — [TestRuns.md](TestRuns.md).
Перезапуск одного вида не трогает остальные; при `TEST_RUN_ID=<id>` можно дописать результат в тот же
каталог. `reports/` не коммитится — цифры и ссылки на артефакты фиксируются в [TestRuns.md](TestRuns.md).
