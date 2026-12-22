# Закрытие пробелов TestPlan в backend-тестах (task-4)

Отчёт по задаче «дописать недостающие работающие backend-тесты» по разделам
[TestPlanAudit.md](TestPlanAudit.md#чего-не-хватает-по-testplan) (5.2.3, 5.2.9, 5.2.10, 5.2.11, 5.2.1) и
[IntegrationTestTraceability.md](IntegrationTestTraceability.md#известные-пробелы-покрытия).

**Ревизия:** `08ce3cc` (+ незакоммиченные файлы этой задачи). **Окружение:** macOS, JDK 21.0.11, Gradle 9.6.0,
Testcontainers PostgreSQL 16 / MongoDB 7, WireMock 3.9.1. Существующие тесты не изменялись; `frontend/`,
`tests/e2e/`, `docs/TestPlan.md` не затрагивались.

## Итог

Добавлено **9 тестовых классов** и файл матрицы конфигураций: **33 кейса** (BC-01…BC-02, SEC-01…SEC-14,
DEG-01…DEG-03, OUT-01…OUT-04, CFG-01…CFG-07, DB-01), **34 запуска JUnit** (CFG-02 параметризован на 3 строки
матрицы). Объединённый прогон: **34/34 passed, 0 failed, 0 skipped, BUILD SUCCESSFUL** (≈39 с).

| Класс | Кейсы | Запусков | Результат |
| --- | --- | ---: | --- |
| [cycle/CaravanCycleTest.java](../backend/src/test/java/com/karavany/cycle/CaravanCycleTest.java) | BC-01, BC-02 | 2 | 2/2 passed |
| [security/RequestStatusAccessTest.java](../backend/src/test/java/com/karavany/security/RequestStatusAccessTest.java) | SEC-01…SEC-06 | 6 | 6/6 passed |
| [security/RequestDataAccessTest.java](../backend/src/test/java/com/karavany/security/RequestDataAccessTest.java) | SEC-08…SEC-12 | 5 | 5/5 passed |
| [security/UserActivationAccessTest.java](../backend/src/test/java/com/karavany/security/UserActivationAccessTest.java) | SEC-13 | 1 | 1/1 passed |
| [security/IncidentNoticesAccessTest.java](../backend/src/test/java/com/karavany/security/IncidentNoticesAccessTest.java) | SEC-14 | 1 | 1/1 passed |
| [audit/AuditDegradationTest.java](../backend/src/test/java/com/karavany/audit/AuditDegradationTest.java) | DEG-01…DEG-03 | 3 | 3/3 passed |
| [common/PostgresOutageTest.java](../backend/src/test/java/com/karavany/common/PostgresOutageTest.java) | OUT-01…OUT-04 | 4 | 4/4 passed |
| [config/ClientConfigMatrixTest.java](../backend/src/test/java/com/karavany/config/ClientConfigMatrixTest.java) | CFG-01…CFG-07 | 9 | 9/9 passed |
| [db/DatabaseScriptsTest.java](../backend/src/test/java/com/karavany/db/DatabaseScriptsTest.java) | DB-01 (3 аспекта) | 3 | 3/3 passed |
| [config/matrix.json](../backend/src/test/resources/config/matrix.json) | матрица (3 строки) | — | читается CFG-01…CFG-05 |

### Команда запуска

```bash
cd backend
GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps \
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
./gradlew test \
  --tests 'com.karavany.cycle.*' \
  --tests 'com.karavany.security.*AccessTest' \
  --tests 'com.karavany.audit.AuditDegradationTest' \
  --tests 'com.karavany.common.PostgresOutageTest' \
  --tests 'com.karavany.config.*' \
  --tests 'com.karavany.db.*' \
  --console=plain
```

`~/.gradle` в песочнице недоступен для записи, поэтому использована копия Gradle user home в
`/tmp/gradle-home-backend-gaps` (вне репозитория; на содержимое проекта не влияет). Отдельные классы:
`--tests 'com.karavany.cycle.*'`, `--tests 'com.karavany.security.*AccessTest'` и т. д. Selenium-тесты
(`com.karavany.ui.*`) не запускались.

Смежный регресс после добавления: `TripFlowSmokeIntegrationTest`, `FoundationSmokeIntegrationTest`,
`AuthAccessIntegrationTest` — `BUILD SUCCESSFUL` (36 с); конфликтов данных и контекстов нет.

---

## 5.2.3. Бизнес-цикл — `com.karavany.cycle.CaravanCycleTest`

Наследует `TripIntegrationTestBase`, работает только через REST (MockMvc) и общие Testcontainers/WireMock;
каждый тест создаёт свою организацию.

**BC-01 / UC-1…UC-22 — полный цикл с передачей ролей.** Диспетчер создаёт заявку (1000 крышек, шаблон
Primm → Novac); диспетчер назначает команду (рекомендация риска MEDIUM — 4 охранника: мастер + 4 охранника,
3 из них дополнительные); кладовщик сохраняет манифест с пломбой `SEAL-001`, принимает по 50 единиц WATER/FOOD/
AMMUNITION/MEDICAL и резервирует по 10; диспетчер переводит DRAFT → READY. Далее мастер: LOADED (статус ещё
READY) → DEPARTED (EN_ROUTE) → CHECKPOINT №1 (NIPTON) → GATE `CAMP_SEARCHLIGHT` с пошлиной 120 CAPS по тарифу
NCR (сумма, валюта и `tariffAsOf` сохранены, NCR вызван ровно один раз) → охранник фиксирует INCIDENT HIGH
ATTACK (системный переход EN_ROUTE → DELAYED, причина содержит eventId) → диспетчер создаёт recovery
SUPPORT → диспетчер возобновляет движение DELAYED → EN_ROUTE → CHECKPOINT №2 (NOVAC) → мастер подтверждает
доставку → кладовщик принимает груз без расхождений → диспетчер закрывает рейс CLOSED.

По ходу проверяются блокеры ручных переходов (пробел п. 1): ручной `→ DELIVERED` через `/status` даёт
409 «Заполните подтверждение доставки в карточке рейса», закрытие до приёмки — 409 «Завершите сверку
манифеста при приёмке»; статус при этом не меняется.

**Финансовый отчёт (UC-21, UC-22) — точная сумма.** Ставки назначаются через `PATCH /api/users/{id}/rate`:
мастер 150, каждый из 4 охранников 100 кр./сут. Выход — вчера, доставка — сегодня, сутки рейса = 2.
Независимый расчёт в тесте по фактическим данным рейса:

```
5000 (перевозка) − 120 (пошлина КПП) − 247.50 (припасы: 10×2.50 + 10×3 + 10×7.25 + 10×12)
     − 1100 (мастер 150×2 + 4 охранника × 100×2) = 3532.50 крышек
```

Сверяется: `report.totalCaps = 3532.50`, 11 строк отчёта (доход + 5 оплат команды + 4 припаса + пошлина),
знаки и подписи строк, сумма строк равна итогу, запись в `trip_finance_report`, событие аудита
`FINANCE_REPORT_GENERATED` (без `REPLACED`), выгрузка `.holo` (`Content-Disposition`, равенство отчёту),
обзор без пробелов. Сверяются история статусов (DRAFT, READY, EN_ROUTE, DELAYED, EN_ROUTE, DELIVERED, CLOSED),
обзор операций (точки, КПП, события, recovery, приёмка), 17 групп аудита и контрольные выборки PostgreSQL.

**BC-02 / UC-2 альт. 1а — READY → CANCELLED и возврат резерва.** После `prepareSupplies` кладовщик видит
reserved=10 / available=40 по каждому виду; второй рейс той же организации не может зарезервировать 50 FOOD
(409 «Еда: требуется 50, доступно 40»). После отмены: статус CANCELLED (терминальный), история DRAFT → READY →
CANCELLED, аудит с причиной; reserved=10, но available=50 по всем видам; `supply_stock` не изменился (по 50);
второй рейс успешно резервирует все 50 единиц каждого вида (available=0); отменённый рейс не принимает
LOADED (409); мастер и охранник отменённого рейса свободны в `/staff` второго рейса.

**Что осталось из 5.2.3.** Передача работы между ролями через браузер (Selenium) в этом классе не
проверяется — только REST; браузерные сценарии закрываются Playwright-слоем `tests/e2e` (параллельные задачи).
Полный перечень обязательных ветвей (ручные переходы EN_ROUTE→DELAYED и т. п.) этим классом не исчерпан —
см. «Известные пробелы покрытия».

---

## 5.2.9. Доступы — `com.karavany.security.*AccessTest`

Тесты используют `IntegrationTestBase` / `TripIntegrationTestBase` (MockMvc + Testcontainers), создают две
организации и свои заявки; после отказа сверяется, что данные не изменились и ответ не раскрывает чужую заявку.
Не дублируют `AuthAccessIntegrationTest`: его INT-20…INT-25 не покрывают перечисленные ниже сочетания.

| Кейс | Проверка | Ожидание |
| --- | --- | --- |
| SEC-01 | `POST /api/requests/{id}/status` под SUPERUSER | 403 `ACCESS_DENIED`; статус DRAFT, история и аудит не изменены; с `organizationId` GET `/status` — 200 |
| SEC-02 | `GET /status?organizationId=<чужая>` диспетчером другой организации | 403, тело без id заявки; свой `organizationId` — 200 |
| SEC-03 | `GET /status-history?organizationId=<чужая>` | 403, без истории; свой — 200 |
| SEC-04 | `GET /risk?organizationId=<чужая>` | 403, без оценки риска; свой — 200 |
| SEC-05 | `GET /status` SUPERUSER без `organizationId` | 400 «Суперпользователь должен указать организацию»; с организацией — 200 |
| SEC-06 | `GET /status-history` SUPERUSER без `organizationId` | 400; с организацией — 200 и история |
| SEC-08 | `PUT /manifest` кладовщиком чужой организации | 404; манифест владельца (2 позиции, SEAL-001) не изменён, аудита нет |
| SEC-09 | `PUT /supplies` кладовщиком чужой организации | 404; резерв владельца (4×10) не изменён |
| SEC-10 | `POST /supplies/receipts` кладовщиком чужой организации | 404; склад ни у кого не пополнен |
| SEC-11 | `POST /delivery` мастером чужой организации | 404; рейс EN_ROUTE, доставки и аудита нет |
| SEC-12 | все 4 операции для несуществующего UUID | 404; записей в PostgreSQL и аудите нет |
| SEC-13 | `POST /api/users/{id}/activate` без сессии | 401 `UNAUTHENTICATED`; учётка остаётся неактивной, `USER_ACTIVATED` нет; затем диспетчер активирует (200) |
| SEC-14 | `GET /api/requests/incident-notices` под SUPERUSER (с `organizationId` и без) | 403 `ACCESS_DENIED`; диспетчер организации — 200 |

SEC-07 не заводился: 400 для `GET /risk` у суперпользователя без `organizationId` уже покрыт INT-86
(`RequestLifecycleIntegrationTest`), дублировать не стали.

**Что осталось из 5.2.9.** Полная матрица «роль × операция» и негативные наборы по всем защищённым операциям
по-прежнему распределены между `AuthAccessIntegrationTest` и интеграционными классами; отдельного полного
протокола безопасности, ZAP и исправления CI (`spotbugsMain`) эта задача не включает.

---

## 5.2.10. Отказы — `AuditDegradationTest`, `PostgresOutageTest`

Классы названы по требованию плана (`*DegradationTest`, `*OutageTest`). Отказы внедряются `@SpyBean`
репозиториев; PostgreSQL и MongoDB настоящие (Testcontainers), откат транзакций и аудит работают по-настоящему.
Откат последнего шага PostgreSQL и аудит уже подробно покрыты `TransactionIntegrityIntegrationTest`
(INT-210…INT-237) — здесь именованные тесты деградации/отказа и ветки, которых там не было.

**`audit.AuditDegradationTest`** (DEG-01…DEG-03; `@DirtiesContext` после каждого метода — чтобы счётчики
`AuxiliaryWrites` не влияли на соседние тесты):

- **DEG-01** — отказ `AuditEventRepository.save` при создании заявки: 201, заявка, история и снимок риска в
  PostgreSQL/MongoDB сохранены, `REQUEST_CREATED` в аудите нет; `/api/health` → 200, `status=degraded`,
  `postgres=up`, `mongo=up`, `audit.status=degraded`, `failures` +1, `lastError=InjectedFailure`,
  `riskSnapshots.status=ok`, `dependencies` = required/auxiliary. После снятия заглушки `makeReady` пишет
  аудит снова (TRIP_CREW_CHANGED, REQUEST_STATUS_CHANGED, 4× SUPPLY_STOCK_RECEIVED), счётчик не растёт,
  признак degraded держится окно 15 минут.
- **DEG-02** — отказ записи снимка риска при создании заявки: 201, `risk_score=52` и рекомендация в PostgreSQL
  сохранены, снимка нет (`GET /risk` → 400), health: `riskSnapshots.status=degraded`, `audit.status=ok`;
  после восстановления `POST /risk-score` сохраняет снимок, счётчик не растёт.
- **DEG-03** — отказ `deleteByRequestId` при `DELETE /risk`: 200, в PostgreSQL «Н/Д», снимок остался в MongoDB,
  health: `riskSnapshots degraded`; после восстановления `POST /risk-score` снова считает риск (снимков 2).
  Ветка отказа удаления снимка ранее не покрывалась.

**`common.PostgresOutageTest`** (OUT-01…OUT-04; `@SpyBean JdbcTemplate` и `CaravanRequestRepository`):

- **OUT-01** — `/api/health` при недоступном PostgreSQL (ошибка `SELECT 1`): 200, `postgres=down`, `mongo=up`,
  `status=degraded`, `dependencies.postgres=required`, `dependencies.mongo=auxiliary`, `audit`/`riskSnapshots`
  в норме; после восстановления — `up/ok`.
- **OUT-02** — смена статуса при отказе `lockForUpdate`: ошибка сервера (исключение/5xx), статус DRAFT и
  история [DRAFT] не изменены, `REQUEST_STATUS_CHANGED` в аудите нет; после восстановления тот же запрос
  проходит 200 → CANCELLED.
- **OUT-03** — чтение (`GET /requests/{id}`, `/status`, `/status-history`, `/requests`) при отказе репозитория
  завершается ошибкой сервера, а не пустым успешным ответом; данные не изменены; после восстановления — 200.
- **OUT-04** — создание заявки при отказе `saveAndFlush`: ошибка сервера, нет ни заявки, ни истории, ни
  снимка риска, ни аудита; после восстановления — 201.

**Что осталось из 5.2.10.** Реальная остановка/возврат PostgreSQL и MongoDB (REC-01…REC-06) на стенде не
выполнялась; ветка `"mongo":"down"` в `/api/health` проверена только модульно (InfrastructureWebTest,
заглушка MongoTemplate), а не реальной остановкой; перезапуск клиента и обрыв передачи (REC-05/REC-06) —
вне backend-тестов. В `tests/failure/REC-01-mongodb-stop.md` и `REC-03-postgresql-stop.md` остался устаревший
«прогноз по коду» (будто аудит пишется в той же транзакции без перехвата) — файлы вне области задачи не
правились.

---

## 5.2.11. Конфигурация — `backend/src/test/resources/config/matrix.json` + `com.karavany.config.*Test`

Матрица (3 строки, ключ = `ClientConfig.of(...).key()`):

| key | browser | viewport | network | touch | profile | playwrightProject |
| --- | --- | --- | --- | --- | --- | --- |
| `chrome-1024x768-online` | chrome | 1024×768 | online | нет | desktop | desktop |
| `chrome-512x256-online-touch` | chrome | 512×256 | online | да | pipboy | mobile |
| `chrome-256x128-online-touch` | chrome | 256×128 | online | да | pipboy | — (проекта нет) |

В файле также: `defaults` (deviceScaleFactor=1, locale=ru-RU, timezone=Europe/Moscow), `allowed` (browsers
chrome/firefox, networks online/limited/offline, profiles desktop/pipboy, viewports 1024x768, 512x256, 256x128),
`sources` и `schemaVersion`. Формат — JSON, читается из classpath (`config/matrix.json`).

`config.ClientConfigMatrixTest`:

- **CFG-01** — обязательные строки на месте; ключ/поля строки совпадают с `ClientConfig.of`; `ClientConfig.desktop`
  и `ClientConfig.pipBoy(512,256,ONLINE)` / `pipBoy(256,128,ONLINE)` равны строкам; DPR=1; touch только у Pip-Boy.
- **CFG-02** (параметризован по 3 строкам) — каждая строка допустима: браузер/сеть/профиль/viewport из
  `allowed`, ключ выведен из параметров, сенсорный ввод только у Pip-Boy.
- **CFG-03** — валидатор отклоняет недопустимые строки: браузер `opera`, сеть `4g`, touch у desktop, viewport
  вне 8.1 (800×600, 0), повтор ключа, несовпадение ключа, пропуск поля, Pip-Boy без touch. Корректные строки
  проходят.
- **CFG-04** — читает `tests/e2e/playwright.config.ts`: проекты `desktop` (chromium, 1024×768) и `mobile`
  (chromium, 512×256, screen 512×256, isMobile, hasTouch, deviceScaleFactor 1); множество проектов совпадает с
  `playwrightProject` строк матрицы; у 256×128 проекта нет.
- **CFG-05** — применение строки через `-Dui.*`: умолчание = `chrome-1024x768-online`; `ui.viewport=512x256`,
  `ui.touch=true`, `ui.network=online` → строка Pip-Boy; `ui.network=limited` → `chrome-512x256-limited-touch`;
  неверный viewport (`512`) отклоняется.
- **CFG-06** — `allowed.networks`/`allowed.browsers` совпадают с `NetworkProfile`/`Browser`; online 10 Мбит/с,
  RTT 100 мс, ×2; limited 256 Кбит/с, RTT 1000 мс, ×8; offline 0; `parse("4g")` и `Browser.parse("opera")`
  отклоняются.
- **CFG-07** — версии серверных компонентов: `docker-compose.yml` (postgres:16, mongo:7, mock-intel: build ./mock-integrations), `mock-integrations/Dockerfile` (node:22-alpine),
  `build.gradle` (Spring Boot 3.3.5, Java 21) и SAD (Spring Boot 3.3.5, PostgreSQL 16, MongoDB 7).

**Что осталось из 5.2.11.** Параметризованный Selenium smoke по строкам матрицы не добавлялся: Selenium-набор
по аудиту нестабилен (13 `@Disabled`, падения UI-60/UI-61 и др.), базовый UI-слой закрывается Playwright
(desktop и mobile). Firefox/Opera, серверные параметры запуска и их перезапуск не проверялись. `256×128`
остаётся ручной/выборочной строкой (проекта Playwright для неё нет).

---

## 5.2.1. БД — `com.karavany.db.DatabaseScriptsTest` (DB-01)

Закрывает отсутствовавший `DatabaseScriptsTest` (DB-01: «Flyway на пустой схеме и схеме предыдущей версии»).
Каждый тест создаёт собственную временную базу в общем PostgreSQL-контейнере и удаляет её после себя;
база `karavany` не затрагивается, psql-скрипты `tests/db` через JDBC не запускаются.

- **DB-01 (с нуля)** — `flyway.migrate()` на пустой базе: 11 миграций (V1…V11), `success`, target 11,
  `flyway_schema_history` = 11 успешных SQL-строк, скрипты и версии совпадают с файлами
  `src/main/resources/db/migration`, `validate()` проходит; seed: 5 КТ, 2 маршрута, 6 участков, admin/SUPERUSER,
  архивная организация; все 4 CHECK из V11 на чистых данных VALIDATED, `uq_route_segment_route_ord` создан.
- **DB-01 (повтор)** — повторный `migrate()`: `migrationsExecuted = 0`, history не изменилась, `validate()`
  проходит; новый экземпляр Flyway видит то же самое.
- **DB-01 (V10 → V11)** — `migrate(target=10)`, затем контрольные данные V10 (заявки с `risk_status='UNKNOWN'`,
  `risk_score=150/120`, `cargo_value_caps=-5`; маршрут с ord 1,1,2; участок с `distance_km=0`), затем V11:
  итоги риска вне модели → `NA` с очисткой балла/рекомендации; корректные заявки не тронуты; дубли ord
  перенумерованы 1…3 с сохранением порядка (10, 20, 30); `ck_*_risk_status`/`ck_*_risk_score` VALIDATED,
  `ck_*_cargo_value` и `ck_route_segment_distance` созданы NOT VALID; новые нарушения отклоняются SQLSTATE
  23514 с именем ограничения; после исправления строк и `VALIDATE CONSTRAINT` оба становятся VALIDATED;
  повторный `migrate()` — 0, `validate()` проходит.

**Что осталось из 5.2.1.** Кейсы DB-02…DB-59 остаются в psql-скрипте `tests/db/postgresql.sql` и
`tests/db/transactions.sh` (DB-03 — транзакции двух соединений); их через JDBC не запускали. DB-01 закрыт
только автоматическими проверками миграций.

---

## Что осталось из «Известных пробелов покрытия» (IntegrationTestTraceability)

- **п. 1** — закрыты блокеры DELIVERED→CLOSED до приёмки и ручного →DELIVERED (BC-01), 403 SUPERUSER на
  `/status` (SEC-01). Остальные ручные переходы (EN_ROUTE→DELAYED/DELAYED→EN_ROUTE, READY→CANCELLED via
  `/status` и т. п.) остаются в списке.
- **п. 2–5** — закрыты SEC-08…SEC-14 (кроме дубля SEC-07).
- **п. 6** — ветка degraded `/api/health` закрыта в реальном контексте DEG-01…DEG-03, OUT-01; «mongo down» —
  модульно в InfrastructureWebTest.
- **п. 7–20** (откаты последнего шага для остальных операций, идемпотентность LOADED/CHECKPOINT/GATE с
  пошлиной, коллизии eventId, отказы WireMock и таймауты, артефакты 7.4.8) — не входили в эту задачу и
  остаются открытыми; частично их покрывают `TransactionIntegrityIntegrationTest` (INT-210…INT-237),
  `ExternalSystemsIntegrationTest`, `TripOperationsIntegrationTest`.
- **5.2.5–5.2.7** (нагрузка), **5.2.12** (установка), полный протокол 5.2.9 (ZAP, CI `spotbugsMain`) —
  вне области задачи.

## Доказательства

- `backend/build/test-results/test/TEST-com.karavany.*.xml` — 34 успешных запуска новых тестов после
  объединённого прогона (файлы перезаписываются каждым запуском `test`).
- `backend/build/reports/tests/test/index.html` — HTML-отчёт.
- Исходники и матрица — ссылки в таблице выше; `docs/BackendTestGaps.md` (этот файл).
