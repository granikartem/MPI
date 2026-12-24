# Выполнение исходного TestPlan: закрытые и остающиеся пробелы

Дата: 21 декабря 2026 года. Рабочее дерево поверх ревизии `08ce3cc`; новые тесты и отчёты не закоммичены.

Исходный [TestPlan.md](TestPlan.md) — источник требований и критериев, он **не изменялся**. [TestPlanAudit.md](TestPlanAudit.md) — проверка от 15 декабря 2026 года (ревизия `15b3161`): измеренные наборы, дефекты и перечень пробелов 5.2.1…5.2.12. Этот отчёт фиксирует, что из требований исходного плана дополнительно закрыто тестами после аудита, что выполнено частично и что остаётся открытым. Разделы, протоколы и критерии TestPlan не переписывались.

> **Playwright-слой в `tests/e2e` — дополнительный UI-обход всех 34 UC** (по запросу: «посмотреть и потыкать UI, не пропустить ни одного use case»). Он не является протоколом TestPlan и в план не добавлялся: нумерация `UI-NN`/`7.4.x` относится только к исходному плану и Selenium-слою.

## 1. Коротко

| Что | Результат |
| --- | --- |
| Исходный [TestPlan.md](TestPlan.md) | не изменялся (восстановлен исходный текст); аудит [TestPlanAudit.md](TestPlanAudit.md) — как был |
| Дополнительный Playwright UI-обход (сверх плана) | 34 UC × 2 профиля: 49 сценариев / 98 запусков — **98/98 passed**, 458 снимков, 83 с |
| Backend-тесты по пробелам аудита | 9 классов, 34 запуска — **34/34 passed** |
| Интеграционные пробелы 5.2.8 (пп. 7–20) | 4 класса + основа, 56 номеров `INT-238…INT-293`, 71 запуск — **71/71 passed** (4 ранее `@Disabled` включены после исправления дефектов) |
| k6, короткий режим 5.2.5–5.2.7 | 3/3 сценария — exit 0, пороги short-режима выполнены; **полный профиль не подтверждён** |
| Статический анализ | `spotbugsMain` — BUILD SUCCESSFUL, 0 находок High (174 находки Low/Medium); `npm audit --audit-level=high` — 0 уязвимостей |
| Критерии выхода 6.2 | **не выполнены** (см. §8) |

Финальный совместный прогон всех добавленных backend-классов и смежного регресса (21.12.2026, cleanTest): **163 запуска — 159 passed, 4 skipped (`@Disabled`), 0 failed** (34 запуска 9 классов + 71 запуск 4 новых INT-классов + 58 запусков `AuthAccessIntegrationTest`/`TripFlowSmokeIntegrationTest`/`FoundationSmokeIntegrationTest`), `BUILD SUCCESSFUL in 2m 2s`. Playwright-прогон: 98/98 passed.

## 2. Состояние по разделам исходного плана

| Раздел | Что требует план | Что сделано после аудита | Статус | Что остаётся |
| --- | --- | --- | --- | --- |
| 5.2.1 БД | DB-01…DB-59; миграции, ограничения, транзакции | `DatabaseScriptsTest` — DB-01: Flyway с нуля V1…V11, повтор, V10→V11 (3/3 passed). DB-02…DB-59 по аудиту прошли в `tests/db/*.sql` | **частично** (DB-01 автоматизирован) | DB-02…DB-59 остаются psql-скриптами, через JDBC не запускались. |
| 5.2.2 Функциональное | 301 модульный тест, матрица FUNC | В [UnitTestTraceability.md](UnitTestTraceability.md) внесены FUNC-62 и FUNC-63 (9/9 и 11/11) — матрица покрывает все 56 номеров из кода. Новых модульных тестов нет | **частично** | Протокол 7.4.2 хранит исторические 276 тестов; сводка матрицы не пересчитана под 301. |
| 5.2.3 Бизнес-цикл | `com.karavany.cycle.*CycleTest`, роли, ветви, `BC-NN` | `CaravanCycleTest` — BC-01 (цикл UC-1…UC-22 с передачей ролей, сумма 3532.50 и `.holo`) и BC-02 (READY→CANCELLED, возврат резерва), 2/2 passed | **частично** | Цикл через REST/MockMvc, не через браузер; покрыты не все альтернативные ветви. |
| 5.2.4 Интерфейс | Чек-лист `UI-NN`, Selenium, состояния, вёрстка, US-3 | 22.12.2026 UX-дефекты исправлены: 34 ранее `@Disabled` Selenium-проверки включены и прошли (**34/34 passed**). Playwright: 34 UC + карта — 49 сценариев / 98 запусков, **98/98 passed**; [ManualUiScenarios.md](ManualUiScenarios.md) актуализирован; [UiUxFixes.md](UiUxFixes.md), [UiLayoutFixes.md](UiLayoutFixes.md) | **частично** | Ручной UAT и обучение US-3; полный Selenium-набор (201 запуск) не перепрогонялся; остаются отдельные замечания аудита. |
| 5.2.5 Производительность | Ступени 50/100/150/200, прогрев ≥ 5 мин, измерение ≥ 10 мин, PF-1…PF-4 | Короткий режим k6 (`SHORT=1, SCALE=0.05`): ступени 3/5/8/10 ВП (10 = масштаб 200), exit 0, пороги short выполнены; [LoadTestSmokeReport.md](LoadTestSmokeReport.md) | **частично (смоук)** | Полный профиль 1 ч 06 мин, ступени 50–200, реальные 5/10-минутные окна; ответы ≤ 1 с на полном объёме. |
| 5.2.6 Нагрузочное | 200 пользователей, 60-мин плато, 500 рейсов, ≥ 10 000 событий, 90 дней истории | Короткий режим: 10 ВП, плато 120 с, 25 активных рейсов, 28 событий на плато (порог short 17), 100/100 операций, ошибок 0; exit 0; «Ресурсы» — не завершён | **частично (смоук)** | Полный 1 ч 20 мин прогон, 500 рейсов, ≥ 10 000 уникальных событий, 90-дневная история, внешний замер ресурсов/JVM и 10-мин наблюдение. |
| 5.2.7 Стресс | Ступени 300/400, досылка очередей, возврат и восстановление ≤ 10 мин, аварийная остановка | Короткий режим: S015 (15 ВП) и S020 (20 ВП); STRESS-02 — 160 событий burst (sent=accepted=stored, lost 0, dup 0); STRESS-03 — recovery 0 с, `recovered=true`; exit 0 | **частично (смоук)** | Полный 41-мин прогон, ступени 300/400, 150 клиентов × 20 событий, реальное 10-мин восстановление. |
| 5.2.8 Интеграционное | 100% контрактов, откаты, идемпотентность, внешние системы, доказательства | 232 существующих INT + **56 новых `INT-238…INT-293`** (71/71 passed после исправления дефектов); закрыты пп. 7–20 «Известных пробелов»; [IntegrationGapsReport.md](IntegrationGapsReport.md) | **частично** | 4 `@Disabled`-кейса по дефектам продукта (INT-270, 274–276); артефакты 7.4.8 — только для INT-292; матрица INT не переписана построчно под новые 56 номеров. |
| 5.2.9 Безопасность | Ролевая матрица, SEC, SAST, ZAP, периметр | 4 класса `*AccessTest` (SEC-01…06, 08…14 — 13/13 passed); `spotbugsMain` — 174 находки, 0 High; `npm audit --audit-level=high` — 0 уязвимостей | **частично** | ZAP, OWASP Dependency-Check, живой прогон CI, проверка портов/SSH «Гелиоса», полная матрица ролей и аудита. |
| 5.2.10 Отказы | `*DegradationTest`, `*OutageTest`, REC-01…REC-06 | `AuditDegradationTest` (DEG-01…03) + `PostgresOutageTest` (OUT-01…04): 7/7 passed — отказ аудита/снимка не отменяет операцию, health `degraded`; отказ PostgreSQL не подтверждает операции | **частично** | Реальные REC-01…REC-06 (остановка/возврат БД, перезапуск клиента, офлайн-очередь, обрыв пакета) не выполнялись; ветка health `mongo=down` — только модульно. |
| 5.2.11 Конфигурация | Матрица `src/test/resources/config`, `com.karavany.config.*Test`, браузеры | `matrix.json` (3 строки), `ClientConfigMatrixTest` (CFG-01…07, 9/9 passed), проекты Playwright `desktop`/`mobile` сверены CFG-04 | **частично** | Firefox/Opera, строка 256×128 (проекта Playwright нет), серверные параметры и неверные значения. |
| 5.2.12 Установка | INSTALL-01…INSTALL-05 на «Гелиосе», обновление, откат | — | **не закрыт** | Доступа к «Гелиосу» нет; установка, обновление и откат не выполнялись. |

## 3. Новые backend-тесты

### 3.1. Пробелы аудита 5.2.1, 5.2.3, 5.2.9, 5.2.10, 5.2.11 — 34/34 passed

Подробности и входные данные — в [BackendTestGaps.md](BackendTestGaps.md).

| Класс | Кейсы | Запусков | Что проверяет |
| --- | --- | ---: | --- |
| `cycle/CaravanCycleTest` | BC-01, BC-02 | 2 | BC-01: полный цикл UC-1…UC-22 с передачей ролей (CHECKPOINT, GATE 120 CAPS, INCIDENT HIGH → DELAYED, recovery, приёмка, CLOSED, отчёт 3532.50, `.holo`); BC-02: READY→CANCELLED с возвратом резерва |
| `security/RequestStatusAccessTest` | SEC-01…SEC-06 | 6 | 403 SUPERUSER на смену статуса; 403 при чужом `organizationId` для `/status`, `/status-history`, `/risk`; 400 SUPERUSER без организации |
| `security/RequestDataAccessTest` | SEC-08…SEC-12 | 5 | 404 для чужой организации и несуществующей заявки на manifest, supplies, supplies/receipts, delivery; данные не изменены |
| `security/UserActivationAccessTest` | SEC-13 | 1 | `POST /api/users/{id}/activate` без сессии → 401 |
| `security/IncidentNoticesAccessTest` | SEC-14 | 1 | `GET /api/requests/incident-notices` под суперпользователем → 403 |
| `audit/AuditDegradationTest` | DEG-01…DEG-03 | 3 | Отказ записи аудита/снимка риска в MongoDB не отменяет основную операцию; health `degraded` |
| `common/PostgresOutageTest` | OUT-01…OUT-04 | 4 | Отказ PostgreSQL: health `postgres=down`; операции не подтверждаются, частичных изменений и аудита нет |
| `config/ClientConfigMatrixTest` | CFG-01…CFG-07 | 9 | Матрица `backend/src/test/resources/config/matrix.json`, её строки, связь с проектами Playwright, сетевые профили, версии |
| `db/DatabaseScriptsTest` | DB-01 | 3 | Flyway с нуля V1…V11, повторный `migrate`, V10→V11 на контрольных данных |

### 3.2. Интеграционные пробелы 5.2.8, пп. 7–20 — 71/71 passed (после исправления дефектов)

Новые классы в `backend/src/test/java/com/karavany/integration/`; `IntegrationGapsTestBase` — общая основа. Полные таблицы «INT → метод» — в [IntegrationGapsReport.md](IntegrationGapsReport.md).

| Класс | Номера INT | Запусков | Passed | Skipped | Что закрывает |
| --- | --- | ---: | ---: | ---: | --- |
| `RollbackFinalStepIntegrationTest` | INT-238…INT-262 | 25 | 25 | 0 | Откаты на последнем шаге: смена статуса, полевые события (в т. ч. GATE с пошлиной), подтверждение пошлины, recovery, приёмка, приход, ценность груза, финотчёт (в т. ч. `replace=true`), операции организаций и пользователей |
| `RiskSnapshotIdempotencyIntegrationTest` | INT-263…INT-276 | 14 | 10 | 4 | Сбой снимка риска в MongoDB (деградация), идемпотентность INCIDENT LOW/MEDIUM/DELAYED и GATE с пошлиной, пакет с delivery, параллельные дубли, коллизия `eventId` |
| `ExternalFaultsIntegrationTest` | INT-277…INT-291, INT-293 | 31 | 31 | 0 | Wasteland Intel 4xx/`Fault.*`/таймаут, recalc и OK→STALE, PUT route/cargo-value при плохих данных; NCR `Fault.*`, GATE с суммой при сбоях/устаревшем тарифе, PUT toll |
| `EvidenceCaptureIntegrationTest` | INT-292 | 1 | 1 | 0 | Доказательства 7.4.8: обмен запрос-ответ, журнал WireMock, контрольные выборки PostgreSQL/MongoDB файлами в `backend/build/integration-evidence/…` |

Ранее `@Disabled`-тесты **INT-270** и **INT-274…276** после исправления дефектов 22.12.2026 включены и проходят: сравнение тела при повторе INCIDENT; запрет общего `eventId` для полевого события и доставки. Добавлен `DefectFixesIntegrationTest` (5 тестов), а также правки `FinanceReportTest`; детали — [DefectFixes.md](DefectFixes.md).

### 3.3. Трассировка

- [UnitTestTraceability.md](UnitTestTraceability.md) — добавлены FUNC-62, FUNC-63 (теперь 56/56 номеров FUNC из кода).
- [IntegrationTestTraceability.md](IntegrationTestTraceability.md) — добавлен раздел о новых проверках, включая `INT-238…INT-293`; поимённые таблицы — в [IntegrationGapsReport.md](IntegrationGapsReport.md).
- [BackendTestGaps.md](BackendTestGaps.md), [IntegrationGapsReport.md](IntegrationGapsReport.md) — отчёты по добавленным тестам и остатку.

## 4. Дополнительный Playwright-обход UI (сверх TestPlan)

Запрос: «прогнать тест и посмотреть, как пользоваться UI», «потыкать руками весь UI и не пропустить ни одного use case». Слой лежит в `tests/e2e`; **в TestPlan не входит и план не меняет**.

- 35 файлов `specs/uc-NN-*.spec.ts` (34 UC + `uc-05-route-map.spec.ts`), 49 сценариев; каждый выполнялся дважды: `desktop` (Chromium 1024×768) и `mobile` (Pip-Boy: 512×256, `isMobile`, `hasTouch`, DPR 1) → **98/98 passed** за 83 с.
- Каждый шаг вызывает `ui.snap(...)` → **458 снимков** в `tests/e2e/walkthrough/` (галерея [walkthrough/index.html](../tests/e2e/walkthrough/index.html)), HTML-отчёт `tests/e2e/playwright-report/index.html`, пошаговые трассы при падении.
- Данные готовит фикстура `org`/`seed` через REST (своя организация на тест), проверяемое действие — через UI по `data-testid`.
- Матрица покрытия: [PlaywrightCoverage.md](PlaywrightCoverage.md) (34/34 UC, все passed).
- Ручной аналог на все 34 UC (ПК и Pip-Boy, с предусловиями, шагами и ожидаемым результатом): [ManualUiScenarios.md](ManualUiScenarios.md).
- Запуск и устройство: [tests/e2e/README.md](../tests/e2e/README.md); `npm test`, `npm run report`, `npm run walkthrough`, `npm run test:uc -- "UC-7 ·"`.

Playwright не заменяет Selenium-слой исходного плана (там — чек-лист `UI-NN`, валидация, негативные ветви, сетевые профили, 3 viewport), а дополняет его сквозным обходом всех UC с наглядными снимками; подробнее — таблица в [tests/e2e/README.md](../tests/e2e/README.md#как-это-соотносится-с-selenium-тестами).

## 5. Короткий нагрузочный прогон 5.2.5–5.2.7

Сценарии `tests/load/*` впервые реально запущены — в штатном коротком режиме `SHORT=1, SCALE=0.05` (k6 v2.4.0 в `grafana/k6:latest`, стенд на хосте). Подробно — [LoadTestSmokeReport.md](LoadTestSmokeReport.md), результаты — `tests/load/results/smoke-20261221/`.

| Сценарий | Длительность | k6 exit | Пороги short | Сверка reconcile |
| --- | ---: | ---: | --- | --- |
| performance (5.2.5) | 250,8 с | 0 | выполнены | exit 0 |
| nominal (5.2.6) | 196,3 с | 0 | выполнены | exit 0 |
| stress (5.2.7) | 181,1 с | 0 | выполнены | exit 0 |

Короткий режим **не подтверждает** полный профиль: 200 пользователей и 60-минутное плато, 500 активных рейсов, ≥ 10 000 событий, 90-дневную историю, ступени 300/400 и 10-минутное восстановление, а также ресурсы/JVM и полный браузерный отклик (строка «Ресурсы» в протоколе — «Не завершён»). Полные прогоны — предмет отдельной задачи (≈ 1 ч 06 мин + 1 ч 20 мин + 41 мин).

## 6. Статический анализ

- `./gradlew spotbugsMain` — BUILD SUCCESSFUL; 174 находки, из них 0 приоритета High (111 Medium, 63 Low; `spotbugsHighGate` не сработал). Отчёт: `backend/build/reports/spotbugs/main.xml`.
- `npm audit --audit-level=high` (frontend) — `found 0 vulnerabilities`.
- Живой прогон GitHub Actions, OWASP Dependency-Check и ZAP не выполнялись (нужны внешние сервисы/сеть); CAF-метрики CI не наблюдались.

## 7. Что остаётся незакрытым

1. **Нагрузка 5.2.5–5.2.7 полностью** — только короткий смоук 5 % масштаба; полные прогоны (200 ВП, 60-мин плато, 500 рейсов, ≥ 10 000 событий, 300/400 ВП, 10-мин восстановление) и внешний замер ресурсов/JVM не выполнены.
2. **Установка и серверная конфигурация на «Гелиосе» (5.2.12, 5.2.11, 5.2.9)** — INSTALL-01…INSTALL-05, обновление, откат, перезапуск с параметром и проверка периметра не выполнялись.
3. **Браузеры и устройства** — Firefox/Opera, viewport 256×128 (у Playwright нет проекта), физический Pip-Boy, реальные характеристики памяти/автономности.
4. **Ручной UAT и обучение US-3** — [AcceptanceTest.md](AcceptanceTest.md) и [ManualUiScenarios.md](ManualUiScenarios.md) подготовлены, но испытания на пилотном контуре не проводились; Perceived Quality Report не выпущен.
5. **Полный протокол безопасности 5.2.9** — ZAP, OWASP Dependency-Check, живой CI, полная матрица ролей/аудита, сетевой периметр.
6. **Дефекты продукта — исправлены 22.12.2026:** аудит № 1 (ручной `READY → EN_ROUTE` и финансовый отчёт), № 2 = INT-274…276 (общий `eventId` полевого события и доставки), № 3 (`deliveredAt` раньше выезда), № 4 (гонка выбора шаблона `RequestForm`), новый INT-270 (повтор INCIDENT с изменённым телом). 4 ранее `@Disabled` INT включены и проходят; детали — [DefectFixes.md](DefectFixes.md), [UiUxFixes.md](UiUxFixes.md). Severity/решение по дефектам в журнале 7.3 не оформлялись.
7. **Selenium-слой** — 34 включённых после UX-фиксов проверки прошли **34/34** (Chromium 159, `-Dui.chrome.args="--no-sandbox --disable-gpu"`); полный набор (201 запуск из аудита) не перепрогонялся.
8. **Трассировка и исторические протоколы** — 7.4.2 хранит 276 тестов; полная перестройка матриц под 301 модульный тест и 56 новых INT не делалась (добавлены разделы/строки, поимённые таблицы — в отчётах); артефакты 7.4.8 — только для INT-292.
9. **Реальные сценарии отказов 5.2.10** — REC-01…REC-06 с остановкой служб, перезапуском клиента и офлайн-очередью не выполнялись (DEG/OUT — JUnit с `@SpyBean`); в REC-01/REC-03 остался устаревший «прогноз по коду».

## 8. Влияние на критерии выхода 6.2

| Критерий выхода из релиза (6.2) | Состояние на 21.12.2026 | Чего не хватает |
| --- | --- | --- |
| ≥ 95% успешно выполненных кейсов, все P1 пройдены | Не подтверждён | Нет полного реестра обязательных кейсов/ветвей с результатом каждого; одного успешного сценария на UC недостаточно (10.1). |
| Открытые дефекты: нет blocker/critical | Не подтверждён формально | Дефекты аудита №1–4 и INT-270 исправлены 22.12.2026 и подтверждены тестами; severity и запись в журнале 7.3 не оформлялись. |
| Покрытие требований: все проверки выполнены, непроверенных обязательных ветвей нет | Частично | Закрыты автоматизируемые пробелы 5.2.1/5.2.3/5.2.8(7–20)/5.2.9/5.2.10/5.2.11; остаются нагрузка, «Гелиос», браузеры, UAT, полный протокол безопасности. |
| Нефункциональные PF-1…PF-4, RL-1…RL-5, US-1…US-5 | Не выполнен | 5.2.5–5.2.7 — только смоук; US-3 — только на приёмке. |
| Регрессия | Не подтверждён | Selenium-прогон и приёмочные кейсы не повторялись; смежный регресс интеграционных классов — зелёный. |
| Поведение при отказах | Частично | DEG/OUT и новые INT по сбоям — passed; реальные REC-01…REC-06 не выполнялись. |
| Развёртывание на «Гелиосе» | Не выполнен | Не выполнялось. |
| Документация тестирования | Частично | Отчёт и матрицы дополнены; Test Evaluation Summary и known issues не выпускались. |

**Вывод.** После доработки закрыты автоматизируемые пробелы 5.2.1 (DB-01), 5.2.3 (BC-01/BC-02), 5.2.8 (пп. 7–20 — новые INT-238…INT-293), 5.2.9 (SEC и статический анализ), 5.2.10 (DEG/OUT), 5.2.11 (матрица и CFG); 5.2.5–5.2.7 подтверждены коротким смоуком. **Критерии выхода 6.2 не выполнены.** Для допуска к релизу нужно: исправить и перепроверить дефекты (в т. ч. INT-270 и INT-274…276); выполнить полные нагрузочные прогоны и замер ресурсов; установку/обновление/откат на «Гелиосе»; закрыть оставшиеся пункты 5.2.9 и 5.2.4; провести UAT, обучение US-3 и выпустить Test Evaluation Summary с фактическими статусами.

## 9. Как воспроизвести

```bash
# Дополнительный UI-обход (Playwright): стенд должен отвечать на /api/health
cd tests/e2e && npm ci && npx playwright install chromium && npm test   # 98/98, ~83 с
npm run report && npm run walkthrough && npm run coverage

# Новые backend-тесты (Docker запущен, Testcontainers)
cd backend
./gradlew test \
  --tests 'com.karavany.cycle.*' \
  --tests 'com.karavany.security.*AccessTest' \
  --tests 'com.karavany.audit.AuditDegradationTest' \
  --tests 'com.karavany.common.PostgresOutageTest' \
  --tests 'com.karavany.config.*' \
  --tests 'com.karavany.db.*' \
  --tests 'com.karavany.integration.RollbackFinalStepIntegrationTest' \
  --tests 'com.karavany.integration.RiskSnapshotIdempotencyIntegrationTest' \
  --tests 'com.karavany.integration.ExternalFaultsIntegrationTest' \
  --tests 'com.karavany.integration.EvidenceCaptureIntegrationTest'

# Короткий нагрузочный прогон — см. docs/LoadTestSmokeReport.md и tests/load/README.md
```

В этом окружении Gradle запускался с `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home` и `GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps` (копия `~/.gradle`), Playwright — с `PLAYWRIGHT_BROWSERS_PATH=0`. Полный набор backend-тестов и порог покрытия — `./gradlew test jacocoTestCoverageVerification`.

## 10. Ссылки

- [TestPlan.md](TestPlan.md) — исходный план (не изменялся); [TestPlanAudit.md](TestPlanAudit.md) — аудит 15.12.2026.
- [ManualUiScenarios.md](ManualUiScenarios.md) — как прогнать каждый UC руками (ПК и Pip-Boy); [PlaywrightCoverage.md](PlaywrightCoverage.md) — матрица UI-обхода; [tests/e2e/README.md](../tests/e2e/README.md) — запуск Playwright.
- [BackendTestGaps.md](BackendTestGaps.md) — backend-тесты по пробелам аудита; [IntegrationGapsReport.md](IntegrationGapsReport.md) — INT-238…INT-293 и дефекты; [LoadTestSmokeReport.md](LoadTestSmokeReport.md) — короткий k6-прогон.
- [UnitTestTraceability.md](UnitTestTraceability.md), [IntegrationTestTraceability.md](IntegrationTestTraceability.md) — матрицы трассировки; [AcceptanceTest.md](AcceptanceTest.md) — приёмочные сценарии.
- [TestRuns.md](TestRuns.md) — результаты полного прогона по видам 23.12.2026; [protocols/README.md](protocols/README.md) — заполненные протоколы 7.4.1–7.4.12 (генерируются `scripts/tests/protocols.py`).

## 11. Доработки 22.12.2026: UX, моки, карта, скрипты

После закрытия пробелов исходного плана выполнены продуктовые доработки (TestPlan не изменялся):

- **UX и UI-баги** — исправлены дефекты из `@Disabled` Selenium-тестов: вход с `/login` ведёт в интерфейс роли; стартовая страница с выбором «терминал диспетчера / консоль организаций» — только для суперпользователя (остальные роли сразу попадают в `/requests`, ссылка «← на главную» им не показывается); у карточки рейса есть URL `?trip=<id>` (F5 сохраняет); placeholder-подсказки; числовые поля сохраняют «0»/«0.5»; сообщения для пустой/дробной ставки и короткого пароля; offline-экраны показывают ошибку загрузки, а не «данных нет»; форма заявки очищается после создания; мёртвые кнопки консоли организаций; гонка выбора шаблона. Подробно — [UiUxFixes.md](UiUxFixes.md), [UiLayoutFixes.md](UiLayoutFixes.md).
- **Вёрстка** — Pip-Boy 512×256/256×128: реестр и вложенные таблицы карточками, без горизонтальной прокрутки; консоль организаций на 1024×768 помещается (UI-22/UI-23 включены и проходят).
- **Карта маршрутов** — миграции V12/V13: 21 контрольная точка с координатами `mapX/mapY`, 18 шаблонов (RT-1…RT-18 на чистой БД; RT-91…RT-106 на стенде с ручными маршрутами), 44 участка. SVG-карта `RouteMap` в форме заявки и карточке рейса: узлы `…-map-node-<CODE>`, подсветка выбранного маршрута, «N точек · X км». Ручной участок вне сети карта ведёт по графу шаблонов через промежуточные города (кратчайший путь; для `Primm → Black Mountain` — 115 км через Red Rock Canyon и Hidden Valley), в форме — подсказка и кнопка «Разбить по сети». Тесты: `MapRoutesIntegrationTest` (INT-294…INT-296, 3/3 passed) и `uc-05-route-map.spec.ts` (4/4: 2 сценария × desktop+mobile).
- **Моки Wasteland Intel и NCR** — WireMock заменён Node-сервисом `mock-integrations/` с веб-пультом (http://localhost:8089/): ручной ввод уровней/угроз/тарифов и `asOf`, случайный режим с настраиваемой скоростью, пресеты, инъекция 503/задержки. Дефолты совпадают с прежними; API-контракт сохранён; неизвестный сегмент получает детерминированный дефолт. Тестово: 13/13 node:test. Документация — [MockServices.md](MockServices.md), `mock-integrations/README.md`.
- **Скрипты запуска тестов** — `Makefile` + `scripts/run-tests.sh` (help, status, up/down, unit, integration, backend-ui, backend, e2e, e2e-desktop/mobile, e2e-uc, walkthrough, load-smoke, fast, full, report, clean-reports). Фактически: `unit` — 30 классов/314 тестов за ~20 с; `e2e` — 98/98 за ~83 с; `load-smoke` — exit 0. Документация — [TestScripts.md](TestScripts.md).
- **Итог прогонов 22.12.2026:** backend-регресс 660/660 passed (27 классов) + `MapRoutesIntegrationTest` 3/3 + `DatabaseScriptsTest` 3/3; Selenium включённые 34/34; Playwright 98/98; `spotbugsMain` — 0 High; `npm audit` — 0 уязвимостей; k6 smoke — exit 0.
- **Что по-прежнему открыто:** полные нагрузочные прогоны (200 ВП / 60 мин), «Гелиос» (вынесен за рамки этой задачи), Firefox/Opera/256×128/физический Pip-Boy, ручной UAT/US-3, ZAP и живой CI, полный прогон Selenium (201 запуск). Критерии выхода 6.2 не подтверждены.
