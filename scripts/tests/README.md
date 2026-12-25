# Скрипты по видам тестирования

По одному исполняемому скрипту на каждый вид из [TestPlan 5.2.1–5.2.12](../../docs/TestPlan.md#52-planned-test-types-применяемые-виды-тестирования).
Скрипты работают из любой директории, возвращают 0 при успехе и ненулевой код при падении. Каждый
запуск пишет лог и строку итога в `reports/test-runs/<run-id>/` (локальные артефакты, не коммитятся):

- `<вид>.log` — полный вывод запуска;
- `summary.tsv` — `вид`, `PASS/FAIL/SKIP`, секунды, время UTC, путь к логу.

Описание видов, фактические результаты и инструкции «как проверить» — [docs/TestTypes.md](../../docs/TestTypes.md)
и [docs/TestRuns.md](../../docs/TestRuns.md). Быстрый старт: `./scripts/tests/run-all.sh` или
`make test-all`.

## Виды и скрипты

| Вид (TestPlan) | Скрипт | Цель Make | Что запускается | Ориентир по времени |
| --- | --- | --- | --- | --- |
| 5.2.1 БД | [`db.sh`](db.sh) | `make test-db` | `DatabaseScriptsTest` (DB-01, Testcontainers) + `tests/db/postgresql.sql`, `mongodb.js`, `transactions.sh` через контейнеры стенда | ~20 с |
| 5.2.2 Функциональное | [`functional.sh`](functional.sh) | `make test-functional` | 24 модульных класса (без БД, цикла, безопасности, конфигурации и отказов) | ~10–20 с |
| 5.2.3 Бизнес-цикл | [`business-cycle.sh`](business-cycle.sh) | `make test-cycle` | `CaravanCycleTest` (BC-01, BC-02) | ~15–30 с |
| 5.2.4 Интерфейс | [`ui.sh`](ui.sh) | `make test-ui` | Selenium UI-тесты (8 классов) + Playwright E2E (49 сценариев × desktop/mobile = 98 запусков) + walkthrough | Selenium + E2E, долго |
| 5.2.5 Производительность | [`performance.sh`](performance.sh) | `make test-performance` | k6 `tests/load/performance.js` — short-режим (SHORT=1, SCALE=0.05) | ~4–5 мин |
| 5.2.6 Нагрузочное | [`load.sh`](load.sh) | `make test-load` | k6 `tests/load/nominal.js` — short-режим | ~3–5 мин |
| 5.2.7 Стресс | [`stress.sh`](stress.sh) | `make test-stress` | k6 `tests/load/stress.js` — short-режим | ~3–4 мин |
| 5.2.8 Интеграционное | [`integration.sh`](integration.sh) | `make test-integration` | `com.karavany.integration.*` (Testcontainers) | ~5–7 мин |
| 5.2.9 Безопасность | [`security.sh`](security.sh) | `make test-security` | `com.karavany.security.*` + `spotbugsMain`/`spotbugsHighGate` + `npm audit --audit-level=high` | ~1 мин |
| 5.2.10 Отказы | [`recovery.sh`](recovery.sh) | `make test-recovery` | `AuditDegradationTest` + `PostgresOutageTest` (авто-часть); ручные REC-01…06 — `tests/failure` | ~20–30 с |
| 5.2.11 Конфигурационное | [`configuration.sh`](configuration.sh) | `make test-configuration` | `ClientConfigMatrixTest` + `MongoTimeoutConfigTest` | ~10 с |
| 5.2.12 Установка | [`helios.sh`](helios.sh) | `make test-helios` | **на этой машине не запускается** — печатает инструкцию для «Гелиоса» | 0 с |

Дополнительно:

- [`protocols.sh`](protocols.sh) (`make test-protocols`) — пересобрать протоколы **7.4.1–7.4.12** в
  [`docs/protocols/`](../../docs/protocols/README.md) по артефактам последнего полного прогона
  (`scripts/tests/protocols.py`). **После любого вида его протокол обновляется автоматически:**
  `db.sh` → `7.4.1-db.md`, `business-cycle.sh` → `7.4.3-business-cycle.md`, …; `run-all.sh` пересобирает
  все 12 и обновляет `README.md`-указатель (там виден RUN-ID каждого файла).
- [`run-all.sh`](run-all.sh) — последовательно все локальные виды 5.2.1–5.2.11;
  `./scripts/tests/run-all.sh db stress` — только перечисленные. 5.2.12 не входит.
- [`single.sh`](single.sh) — один backend-тест по имени класса или метода:
  `./scripts/tests/single.sh com.karavany.cycle.CaravanCycleTest`
  или `./scripts/tests/single.sh 'com.karavany.cycle.CaravanCycleTest#someMethod'`.
- `make test-single TEST=...` — то же из Makefile.

## Общие переменные

| Переменная | Назначение |
| --- | --- |
| `TEST_RUN_ID` | имя каталога итогов; по умолчанию `YYYYMMDD-HHMMSS` (для load-видов это же `LOAD_REVISION`) |
| `TEST_RUN_DIR` | явный каталог итогов (по умолчанию `reports/test-runs/<TEST_RUN_ID>`) |
| `ARGS` (make) | дополнительные аргументы Gradle для JUnit-видов, например `VERBOSE=1` — список классов |
| `UI_CHROME_BINARY`, `UI_CHROMEDRIVER`, `UI_CHROME_ARGS` | путь к Chrome/драйверу и флаги для Selenium (нужны, если Selenium Manager недоступен; в CI не нужны) |
| `LOAD_FULL=1` | полный профиль k6 (SCALE=1, SHORT=0, 40–80 мин) вместо короткого; по умолчанию short-режим |
| `LOAD_SCALE`, `LOAD_HISTORY_DAYS`, `LOAD_SEED`, `LOAD_TAG`, `LOAD_RUN_TAG` | параметры seed/сценария k6 (см. `docs/TestScripts.md`) |
| `VERBOSE=1` | печатать списки выбранных классов |

## Требования

- JDK 21 и Gradle wrapper (backend); при недоступном `~/.gradle` скрипты используют
  `GRADLE_USER_HOME_FALLBACK` (`/tmp/gradle-home-backend-gaps`).
- Docker Desktop/Engine — для Testcontainers (5.2.1 DB-01, 5.2.3, 5.2.8, 5.2.9 ACCESS, 5.2.10, 5.2.11
  MongoTimeout?) и для контейнеров стенда. Перед `db.sh` / `ui.sh` / load-видами стенд должен быть поднят:
  `make up` (или `docker compose up -d --build`), health — `make status`.
- Node 20+ и `frontend/node_modules` + Chromium — для Playwright (`make e2e-install`), Chrome — для Selenium.
- k6 запускается через Docker-образ `grafana/k6:latest` (или локальный `k6`, если установлен).
- Для `db.sh` нужны контейнеры `postgres` и `mongo` запущенного compose-стенда (скрипт находит их через
  `docker compose ps -q`); SQL- и JS-харнессы выполняются через `docker exec` и не требуют локальных `psql`/`mongosh`.

## Как устроены результаты

```
reports/test-runs/<run-id>/
  summary.tsv             # kind status seconds finished_utc log
  db.log, functional.log, ...   # полный вывод каждого вида
  db-postgresql.log, db-mongodb.log, db-transactions.log
tests/load/results/<run-id>/   # performance/nominal/stress: *-protocol.md, *-summary.json, *-events.log
tests/e2e/playwright-report/   # HTML-отчёт Playwright после ui.sh
tests/e2e/walkthrough/index.html
backend/build/reports/tests/test/index.html   # JUnit HTML
backend/build/reports/spotbugs/main.xml       # SpotBugs/FindSecBugs
```

`docs/TestRuns.md` — зафиксированный сводный отчёт последнего полного прогона (дата, ревизия, цифры,
ссылки на артефакты и инструкции по проверке). `reports/` и `tests/load/results/` — локальные артефакты,
в git не входят.

## Ограничения

- 5.2.12 (установка/обновление на «Гелиосе») скриптом **не** запускается: `helios.sh` только печатает, что
  и где выполнять на сервере (`tests/install/INSTALL-checklist.md`, `tests/security/SEC-ops-checklist.md`,
  `scripts/helios/README.md`, `tests/failure/README.md`).
- k6-виды по умолчанию — **short-режим** (SHORT=1, SCALE=0.05): он проверяет работоспособность сценариев и
  пороги сокращённого профиля, но не подтверждает полные 200/400 пользователей и 60-мин плато. Полный
  профиль — `LOAD_FULL=1` (долго, 40–80 мин; см. `tests/load/README.md`).
- Ручные сценарии REC-01…REC-06, ZAP/периметр, физический Pip-Boy, Firefox/Opera и 256×128 — вне
  автоматизации, описаны в `docs/TestTypes.md`.
