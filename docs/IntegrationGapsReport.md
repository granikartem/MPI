# Отчёт о закрытии интеграционных пробелов 7–20 (INT-238…INT-293)

Дата: 21.12.2026. Репозиторий: `/Users/admin/Desktop/unik/MPI`, HEAD `08ce3cc` (рабочее дерево с новыми файлами).
Исходный документ [TestPlan.md](TestPlan.md) не изменялся; существующие тесты, `frontend/` и `tests/e2e/` не затрагивались.
Отчёт — только новый файл в `docs/`; трассировочная матрица [IntegrationTestTraceability.md](IntegrationTestTraceability.md) в рамках этой задачи не правилась.

## 1. Итог

Добавлены 4 новых интеграционных класса и общая основа в `backend/src/test/java/com/karavany/integration/`.
Ими закрыты **пп. 7–20** раздела «Известные пробелы покрытия» [IntegrationTestTraceability.md](IntegrationTestTraceability.md#известные-пробелы-покрытия)
(откаты последнего шага, идемпотентность, параллельные дубли, коллизии `eventId`, сетевые сбои и таймауты Wasteland Intel/NCR, доказательства 7.4.8).

- **56 новых уникальных номеров INT-238…INT-293** (номера 238+ до начала работы не были заняты: в существующих тестах максимум INT-237).
- **71 запуск**: **67 passed, 0 failed, 4 skipped** (`@Disabled` с причиной «Дефект: …» — тесты по спецификации на подтверждённые дефекты продукта).
- Из 56 номеров **52 проходят** (включая параметризованные прогоны), **4 помечены `@Disabled`** как фиксирующие дефекты (INT-270, INT-274, INT-275, INT-276).
- Все пункты 7–20 покрыты тестами; по пп. 16 и части п. 13 продукт ведёт себя не по спецификации — тесты по спецификации отключены с указанием дефекта, правки продукта не вносились (см. раздел 5).
- П. 20 (доказательства 7.4.8) реализован и проверен для нового класса INT-292; файлы доказательств пишутся в `backend/build/integration-evidence/…` (см. раздел 6).

## 2. Запуск и результаты

Команда (из `backend`, только новые классы; полный набор и UI не запускались):

```bash
cd backend
GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps \
JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
./gradlew test \
  --tests 'com.karavany.integration.RollbackFinalStepIntegrationTest' \
  --tests 'com.karavany.integration.RiskSnapshotIdempotencyIntegrationTest' \
  --tests 'com.karavany.integration.ExternalFaultsIntegrationTest' \
  --tests 'com.karavany.integration.EvidenceCaptureIntegrationTest' \
  --console=plain
```

Итог финального совместного прогона: **BUILD SUCCESSFUL in 1m 18s**. Каждый класс до этого прогона запускался отдельно (RollbackFinalStep — 36 с, RiskSnapshotIdempotency — 25 с, ExternalFaults — 47 с, EvidenceCapture — 15 с) и также был зелёным.

| Класс | Номера INT | Запусков | Passed | Skipped (`@Disabled`) | Время JUnit |
| --- | --- | ---: | ---: | ---: | ---: |
| `RollbackFinalStepIntegrationTest` | INT-238…INT-262 | 25 | 25 | 0 | 20,3 с |
| `RiskSnapshotIdempotencyIntegrationTest` | INT-263…INT-276 | 14 | 10 | 4 | 9,1 с |
| `ExternalFaultsIntegrationTest` | INT-277…INT-291, INT-293 | 31 | 31 | 0 | 33,0 с |
| `EvidenceCaptureIntegrationTest` | INT-292 | 1 | 1 | 0 | 9,0 с |
| **Итого** | **56 уникальных INT (238…293)** | **71** | **67** | **4** | **~71 с** |

Отчёты JUnit: `backend/build/reports/tests/test/index.html`,
`backend/build/test-results/test/TEST-com.karavany.integration.*.xml`.
Временный диагностический класс для проверки фактического поведения дефектов после прогона удалён; в дереве остались только 5 новых файлов тестов/основы и этот отчёт.

Устройство новых классов:

- `IntegrationGapsTestBase` — не тестовый класс (без `@Test`): наследует `TripIntegrationTestBase` и добавляет общие помощники —
  `@SpyBean RequestAudit`, `@SpyBean AuditLog`, `@SpyBean RequestStatusHistoryRepository`, `@SpyBean RiskAssessmentRepository`,
  `MongoTemplate`; внедрение `InjectedFailure`, ожидание отказа, `assertSameResponse`, `concurrently`, контрольные выборки
  PostgreSQL/MongoDB, `health()/failures()`, тела событий, `setRate`/`patchJson`.
  Одинаковый набор `@SpyBean` у трёх классов даёт один общий контекст Spring; `EvidenceCaptureIntegrationTest` добавляет
  `@TestConfiguration` с `MockMvcBuilderCustomizer` и получает отдельный контекст.
- Тесты создают собственные данные (`newOrganization()` + `newRequest()` / `readyRequest()` …), не зависят от порядка;
  WireMock-стабы сбрасываются `IntegrationTestBase.resetExternalSystems()` перед каждым тестом.
- Отказы внедряются так, что к моменту исключения строки PostgreSQL уже записаны (или запись аудита зарегистрирована после
  коммита): `RequestAudit.record(...)` после вставки события/строки, `AuditLog.record(...)` после `save` пользователя или
  организации, `RequestStatusHistoryRepository.saveAndFlush(...)` на последнем шаге смены статуса. Ожидается ошибка сервера,
  состояние PostgreSQL равно исходному, событий аудита MongoDB нет; после снятия заглушки тот же запрос проходит.

## 3. Соответствие пробелам 7–20

| Пункт «Известных пробелов» | INT | Статус |
| --- | --- | --- |
| 7. Откат смены статуса: DELIVERED→CLOSED, READY→CANCELLED, ручной EN_ROUTE→DELAYED | INT-238, INT-239, INT-240 | закрыт |
| 8. Откат POST /events: LOADED, CHECKPOINT, GATE, GATE с пошлиной, INCIDENT LOW, INCIDENT MEDIUM | INT-241…INT-246 | закрыт |
| 9. Откат PUT /toll, POST /recovery, POST /reception, POST /supplies/receipts, PUT /cargo-value | INT-247…INT-251 | закрыт |
| 10. Откат POST /finance-report, в т. ч. replace=true (прежний документ остаётся, нет FINANCE_REPORT_REPLACED) | INT-252, INT-253 | закрыт |
| 11. Откат операций организаций/пользователей: first-dispatcher, subscription, POST /api/users, PATCH /role, deactivate, activate, reset-credentials, PATCH /users/me, PATCH /rate | INT-254…INT-262 | закрыт |
| 12. POST /risk-score и DELETE /risk при отказе записи/удаления снимка в MongoDB | INT-263, INT-264 | закрыт (наблюдаемое поведение = деградация по RL-1/RL-4, см. ниже) |
| 13. Идемпотентность INCIDENT LOW/MEDIUM, INCIDENT в DELAYED, GATE с пошлиной, NCR стал недоступен, повтор с чужим телом | INT-265…INT-270 | закрыт; INT-270 — `@Disabled` (дефект) |
| 14. Пакет после разрыва, включающий подтверждение доставки | INT-271 | закрыт |
| 15. Параллельные дубли INCIDENT HIGH и GATE | INT-272, INT-273 | закрыт |
| 16. Коллизия eventId полевого события и подтверждения доставки в обе стороны | INT-274, INT-275, INT-276 | тесты по спецификации, все `@Disabled` (дефект) |
| 17. Wasteland Intel 4xx (404, 429), `Fault.*` (3 вида), граница таймаута | INT-277, INT-278, INT-279 | закрыт |
| 18. POST /risk-score: таймаут, не-JSON/неполный ответ, OK→STALE; PUT /route и PUT /cargo-value: устаревшие данные и неверное тело | INT-280…INT-286 | закрыт |
| 19. NCR: `Fault.*`, GATE с суммой при таймауте/неверном теле/устаревшем тарифе, PUT /events/{eventId}/toll в тех же случаях | INT-287…INT-291, INT-293 | закрыт (INT-293 — дополнительно GET /ncr/tolls при `Fault.*`) |
| 20. Доказательства 7.4.8: обмен запрос-ответ, журнал заглушек, контрольные выборки файлами в build/ | INT-292 | закрыт для нового класса; ограничение — см. раздел 6 |

## 4. Классы и кейсы

### 4.1. `RollbackFinalStepIntegrationTest` — INT-238…INT-262 (25 кейсов, 25 passed)

| INT | Метод | Что проверяется |
| --- | --- | --- |
| 238 | `closingRolledBackWhenHistoryFails` | отказ записи истории DELIVERED→CLOSED: 500, статус DELIVERED, история без CLOSED, нет аудита CLOSED; повтор закрывает рейс и пишет один аудит |
| 239 | `readyCancellationRolledBackWhenHistoryFails` | отказ истории READY→CANCELLED: статус READY, история без CANCELLED, аудита нет; повтор отменяет |
| 240 | `manualDelayRolledBackWhenHistoryFails` | отказ истории ручного EN_ROUTE→DELAYED с причиной: статус EN_ROUTE, нет DELAYED в истории/аудите; повтор с причиной сохраняет причину и аудит |
| 241 | `loadedEventRolledBackOnLastStep` | LOADED: отказ после вставки trip_field_event → события нет, статус READY, нет TRIP_LOADED; повтор сохраняет загрузку и один аудит |
| 242 | `checkpointEventRolledBackOnLastStep` | CHECKPOINT: отказ → события нет, следующая точка Nipton, нет TRIP_CHECKPOINT; повтор отмечает точку |
| 243 | `gateWithoutTollRolledBackOnLastStep` | GATE без пошлины: отказ → события нет, КПП можно отметить повторно, нет TRIP_GATE; повтор сохраняет прохождение |
| 244 | `gateWithTollRolledBackOnLastStep` | GATE с пошлиной 120 CAPS: отказ → нет события, суммы и tariffAsOf; повтор сохраняет пошлину, tariffAsOf и один аудит |
| 245 | `incidentLowRolledBackOnLastStep` | INCIDENT LOW: отказ → нет карточки и уведомления, статус EN_ROUTE, нет TRIP_INCIDENT; повтор сохраняет инцидент без смены статуса |
| 246 | `incidentMediumRolledBackOnLastStep` | INCIDENT MEDIUM: то же, без перехода в DELAYED |
| 247 | `tollConfirmationRolledBackOnLastStep` | PUT /events/{eventId}/toll: отказ после UPDATE → отметка КПП без суммы/валюты/даты тарифа, нет TRIP_TOLL_CONFIRMED; повтор подтверждает 120 CAPS |
| 248 | `recoveryRolledBackOnLastStep` | POST /incidents/{id}/recovery: отказ после INSERT → строки нет, обзор без помощи, нет TRIP_RECOVERY_REQUESTED; повтор сохраняет запрос |
| 249 | `receptionRolledBackOnLastStep` | POST /reception: отказ после INSERT → приёмки нет, обзор без приёмки, нет TRIP_RECEPTION_COMPLETED; повтор сохраняет приёмку |
| 250 | `supplyReceiptRolledBackOnLastStep` | POST /supplies/receipts: отказ после upsert supply_stock → остаток склада 0, нет SUPPLY_STOCK_RECEIVED; повтор доводит WATER до 7 |
| 251 | `cargoValueRolledBackOnLastStep` | PUT /cargo-value: отказ после saveAndFlush и регистрации снимка → ценность 1000, риск 52, снимок 1, нет CARGO_VALUE_CHANGED; повтор даёт 5000, риск 62, второй снимок |
| 252 | `financeReportRolledBackOnLastStep` | POST /finance-report: отказ после upsert trip_finance_report → строки нет, отчёта и .holotape нет, нет FINANCE_REPORT_GENERATED; повтор сохраняет отчёт (итог независимо посчитан) |
| 253 | `financeReportReplacementRolledBackOnLastStep` | POST /finance-report replace=true: отказ после upsert → прежний документ trip_finance_report не изменён, сумма прежняя, нет FINANCE_REPORT_REPLACED; повтор заменяет отчёт и пишет одно событие замены |
| 254 | `firstDispatcherRolledBackOnLastStep` | POST /organizations/{id}/first-dispatcher: отказ после save → пользователя нет, организация без диспетчера, нет FIRST_DISPATCHER_ASSIGNED; повтор создаёт диспетчера |
| 255 | `subscriptionChangeRolledBackOnLastStep` | PATCH /subscription BLOCK: отказ после save → подписка ACTIVE, аудита SUBSCRIPTION_BLOCK нет; повтор блокирует и пишет аудит |
| 256 | `userCreationRolledBackOnLastStep` | POST /api/users: отказ после save → учётной записи нет, число сотрудников прежнее, нет USER_CREATED; повтор создаёт |
| 257 | `roleChangeRolledBackOnLastStep` | PATCH /users/{id}/role: отказ после save → роль GUARD, нет USER_ROLE_CHANGED; повтор меняет на MEDIC |
| 258 | `deactivationRolledBackOnLastStep` | POST /users/{id}/deactivate: отказ после save → active=true, сессия работает, нет USER_DEACTIVATED; повтор деактивирует |
| 259 | `activationRolledBackOnLastStep` | POST /users/{id}/activate: отказ после save → active=false, вход 403, нет USER_ACTIVATED; повтор восстанавливает доступ |
| 260 | `credentialsResetRolledBackOnLastStep` | POST /users/{id}/reset-credentials: отказ после save → логин, хэш и must_change_password прежние, нет USER_CREDENTIALS_RESET; повтор сбрасывает пароль |
| 261 | `ownCredentialsChangeRolledBackOnLastStep` | PATCH /users/me: отказ после save → прежние логин/хэш, старый вход работает, нет USER_CREDENTIALS_CHANGED; повтор меняет данные |
| 262 | `rateChangeRolledBackOnLastStep` | PATCH /users/{id}/rate: отказ после save → rate_caps пуст, нет USER_RATE_CHANGED; повтор ставит 321 и пишет аудит |

### 4.2. `RiskSnapshotIdempotencyIntegrationTest` — INT-263…INT-276 (14 запусков: 10 passed, 4 skipped)

| INT | Метод | Что проверяется |
| --- | --- | --- |
| 263 | `riskRecalculationSurvivesSnapshotWriteFailure` | POST /risk-score при отказе `RiskAssessmentRepository.save`: 200, в PostgreSQL новый риск 64, прежний снимок 52 остаётся (его отдаёт GET /risk), снимков 1, `/api/health` → riskSnapshots degraded (failures +1); после восстановления пересчёт сохраняет снимок 64 |
| 264 | `riskResetSurvivesSnapshotDeleteFailure` | DELETE /risk при отказе `deleteByRequestId`: 200, в PostgreSQL «Н/Д», снимок остался, riskSnapshots degraded; после восстановления POST /risk-score считает риск и сохраняет новый снимок (их 2) |
| 265 | `repeatedLowIncidentHasSingleEffect` | повтор INCIDENT LOW с тем же eventId: тот же ответ, одно событие, одно уведомление, EN_ROUTE, нет DELAYED, один TRIP_INCIDENT |
| 266 | `repeatedMediumIncidentHasSingleEffect` | то же для INCIDENT MEDIUM |
| 267 | `incidentInDelayedStatusIsIdempotent` | после HIGH (DELAYED) новый MEDIUM принимается без смены статуса, его повтор возвращает тот же ответ: 2 события INCIDENT, 1 переход в DELAYED, 1 аудит смены статуса, 2 TRIP_INCIDENT |
| 268 | `repeatedGateWithTollDoesNotCallNcrAgain` | повтор GATE с пошлиной 120 CAPS: тот же ответ, сумма и tariffAsOf совпадают, NCR повторно не вызывается, 1 событие и 1 TRIP_GATE |
| 269 | `repeatedGateWithTollSurvivesNcrOutageBetweenAttempts` | между попытками NCR стал недоступен (503): повтор возвращает прежний ответ с суммой и тем же tariffAsOf, к NCR не обращается, дублей нет |
| 270 | `repeatedIncidentWithChangedBodyConflicts` (`@Disabled`) | по спецификации: повтор INCIDENT с тем же eventId, но изменённым телом (LOW→HIGH) → 409 без смены статуса; **дефект** (см. раздел 5) |
| 271 | `replayedBatchIncludingDeliveryHasSingleEffect` | пакет после разрыва LOADED, DEPARTED, CHECKPOINT, GATE, INCIDENT MEDIUM + delivery: первая передача → DELIVERED, повтор всего пакета возвращает те же ответы, один эффект по каждому eventId, 1 DELIVERED в истории, 1 доставка, по 1 аудиту |
| 272 | `concurrentDuplicateHighIncidentHasSingleDelay` | параллельный INCIDENT HIGH из двух сессий мастера: оба 200 и ответы совпадают, 1 событие, 1 переход EN_ROUTE→DELAYED, 1 история/аудит, 1 уведомление |
| 273 | `concurrentDuplicateGateHasSingleEffect` | параллельный GATE из двух сессий: оба 200, ответы совпадают, 1 событие, 1 TRIP_GATE, статус EN_ROUTE |
| 274 | `deliveryWithLoadedEventIdConflicts` (`@Disabled`) | по спецификации: доставка (EN_ROUTE) с eventId принятого LOADED → 409 без смены статуса; **дефект** |
| 275 | `deliveryWithGateEventIdConflicts` (`@Disabled`) | по спецификации: доставка с eventId принятого GATE → 409; **дефект** |
| 276 | `fieldEventWithDeliveryEventIdConflicts` (`@Disabled`) | по спецификации: полевое событие GATE рейса B с eventId подтверждения доставки рейса A → 409; **дефект** |

### 4.3. `ExternalFaultsIntegrationTest` — INT-277…INT-291, INT-293 (31 запуск, 31 passed)

| INT | Метод (параметризация) | Что проверяется |
| --- | --- | --- |
| 277 | `intelClientErrorMakesRiskUnavailable` (404, 429) | 4xx Intel: заявка 201, risk «Н/Д», снимок NA, отметка RISK_RECALCULATION_REQUIRED; Intel запрошен один раз |
| 278 | `intelNetworkFaultMakesRiskUnavailable` (3 `Fault.*`) | CONNECTION_RESET_BY_PEER, EMPTY_RESPONSE, MALFORMED_RESPONSE_CHUNK: заявка 201, risk «Н/Д», снимок NA, отметка пересчёта; все обращения — к участкам маршрута (JDK может повторить GET: 1–2 обращения) |
| 279 | `intelResponseWithinTimeoutIsAccepted` | ответ Intel с задержкой 1,2 с (таймаут 2 с) принимается: OK, risk 52, снимок OK, одно обращение |
| 280 | `riskRecalculationOnIntelTimeoutMarksUnavailable` | POST /risk-score при таймауте Intel (3 с): 200, NA, новый снимок NA, прежний OK в истории, отметка пересчёта |
| 281 | `riskRecalculationOnInvalidIntelBodyMarksUnavailable` (HTML, обрезанный JSON, неполный набор участков, пустое тело) | POST /risk-score при непригодном ответе Intel: 200, NA, снимок NA, прежний OK остаётся |
| 282 | `riskRecalculationFreshToStale` | POST /risk-score переводит OK→STALE при данных Intel старше 24 ч: risk 52, STALE, рекомендация, снимок STALE, отметка RISK_DATA_STALE |
| 283 | `routeChangeWithStaleIntelMarksRiskStale` | PUT /route при устаревших данных Intel: 200, время выхода сохранено, risk 52 STALE, снимок STALE, отметка RISK_DATA_STALE |
| 284 | `cargoValueChangeWithStaleIntelMarksRiskStale` | PUT /cargo-value при устаревших данных Intel: 200, ценность 5000, risk 62 STALE и рекомендация высокого риска, снимок STALE, отметка RISK_DATA_STALE |
| 285 | `routeChangeWithInvalidIntelBodyMarksRiskUnavailable` | PUT /route при HTML вместо JSON: 200, маршрут/время сохранены, risk «Н/Д», снимок NA, отметка пересчёта |
| 286 | `cargoValueChangeWithInvalidIntelBodyMarksRiskUnavailable` | PUT /cargo-value при неполном ответе Intel: 200, ценность 5000, risk «Н/Д», снимок NA, отметка пересчёта |
| 287 | `gateWithAmountUnderNcrFaultIsSavedWithoutToll` (3 `Fault.*`) | GATE с суммой 120 при сетевом сбое NCR: 200, событие сохранено без суммы/валюты/даты тарифа (сумма молча отброшена), EN_ROUTE, один TRIP_GATE |
| 288 | `gateWithAmountUnderNcrTimeoutIsSavedWithoutToll` | то же при таймауте NCR 3 с |
| 289 | `gateWithAmountUnderNcrInvalidBodyIsSavedWithoutToll` | то же при HTML вместо JSON |
| 290 | `gateWithAmountUnderStaleNcrTariffIsSavedWithoutToll` | то же при тарифе старше 24 ч (25 ч) |
| 291 | `tollConfirmationWithUnavailableNcrIsRejected` (таймаут, HTML, тариф 25 ч, 3 `Fault.*`) | PUT /events/{eventId}/toll при недоступном NCR: 409 «Получите данные NCR и подтвердите пошлину», сумма не записана, TRIP_TOLL_CONFIRMED нет, TRIP_GATE один |
| 293 | `tollQuoteUnderNcrFaultIsRejected` (3 `Fault.*`) | GET /ncr/tolls/{code} при `Fault.*`: 409 «Данные NCR о пошлине недоступны», событий рейса не создано |

### 4.4. `EvidenceCaptureIntegrationTest` — INT-292 (1 passed)

| INT | Метод | Что проверяется |
| --- | --- | --- |
| 292 | `evidenceForExchangeStubJournalAndControlSamples` | полный сценарий (заявка с риском Intel → READY → выход → КПП с пошлиной 120 CAPS через NCR → доставка → приёмка → CLOSED); каждый HTTP-обмен перехвачен `alwaysDo`, в `@AfterEach` выгружены журнал заглушек WireMock и контрольные выборки PostgreSQL/MongoDB; `@AfterEach` проверяет, что все файлы созданы и непусты |

## 5. Дефекты, зафиксированные `@Disabled`-тестами

Правки продукта не вносились. Четыре теста оформлены **по спецификации** и помечены `@Disabled` с причиной «Дефект: …».
Фактическое поведение ниже подтверждено временным диагностическим прогоном (класс после проверки удалён).

### 5.1. Один `eventId` принимается и полевым событием, и подтверждением доставки (INT-274, INT-275, INT-276)

Корень описан в [TestPlanAudit.md](TestPlanAudit.md) (дефект 2). Подтверждены три проявления:

| Сценарий | Ожидание (TestPlan 5.2.8, шаг 6; п. 16 пробелов) | Фактически |
| --- | --- | --- |
| Рейс в EN_ROUTE: принят LOADED с `eventId=X`, затем `POST /delivery` с `eventId=X` (INT-274) | 409, статус EN_ROUTE, доставки/DELIVERED/аудита нет | **200**, статус DELIVERED, `delivery_confirmation.event_id = X` и `trip_field_event.event_id = X` одновременно |
| Рейс в EN_ROUTE: принят GATE с `eventId=X`, затем `POST /delivery` с `eventId=X` (INT-275) | 409 без побочных эффектов | **200**, DELIVERED; `X` в обеих таблицах |
| Рейс A: доставка с `eventId=X`; рейс B в EN_ROUTE: GATE с `eventId=X` (INT-276, обратная сторона) | 409 «Идентификатор события уже используется», отметки КПП и аудита нет | **200**, GATE рейса B сохранён; `X` в `delivery_confirmation` рейса A и `trip_field_event` рейса B |

Причина: `TripPreparationService.deliver` сверяет `eventId` только с `delivery_confirmation` (и только своего рейса), а
`TripOperationsService.record` — только с `trip_field_event` своего рейса; между таблицами (и между рейсами для разных
видов события) коллизия не проверяется. «Обратная сторона» проверяется на другом рейсе, потому что после подтверждения
доставки рейс уже DELIVERED и полевое событие того же рейса и так получает 409 по статусу, а не по коллизии.

### 5.2. Повтор события с тем же `eventId`, но изменённым телом, возвращает прежнее событие вместо 409 (INT-270)

По [TestPlan.md](TestPlan.md) (5.2.8, критерии: «конфликт 409 при чужом или несовпадающем теле») и п. 13 пробелов повтор
INCIDENT с тем же `eventId` и тем же автором, но другим телом (LOW → HIGH) должен отклоняться 409.
Фактически `TripOperationsService.record` при совпадении `eventId`, автора и `kind` сразу возвращает прежнее событие:
**200** с `severity=LOW`, статус остаётся EN_ROUTE, переход в DELAYED не происходит, второго инцидента нет.
То есть автор и тип сверяются, содержимое события — нет.

### 5.3. Замечания по п. 12 (не дефект)

Отказ записи/удаления снимка риска в MongoDB не отменяет операцию PostgreSQL: `POST /risk-score` отвечает 200 с новым
`risk_score` в заявке, `DELETE /risk` — 200 с «Н/Д»; при этом старый снимок остаётся (новый не пишется / удаление не
выполняется), `GET /risk` отдаёт прежний снимок, а `/api/health` показывает `riskSnapshots: degraded` и рост счётчика
`failures`. Это соответствует SAD (разделы 9–10), RL-1 и RL-4 (см. также DEG-02/DEG-03 в `AuditDegradationTest`), поэтому
INT-263/264 фиксируют именно это поведение как ожидаемое. Отказ не скрывается: счётчик и `lastError=InjectedFailure` видны.

## 6. Доказательства 7.4.8 (п. 20)

В `EvidenceCaptureIntegrationTest`:

- вложенная `@TestConfiguration` регистрирует `MockMvcBuilderCustomizer`, который добавляет `builder.alwaysDo(recorder)`;
  `EvidenceRecorder` (реализует `ResultHandler`) для каждого вызова сохраняет метод, URI, query, наличие сессии,
  `Content-Type`, тело запроса, статус, `Content-Type` и тело ответа;
- `@AfterEach` читает `EXTERNAL.getAllServeEvents()` (журнал заглушек WireMock: URL, тело и заголовки запроса/ответа,
  время, статус ответа) и снимает контрольные выборки PostgreSQL и MongoDB;
- файлы пишутся в `backend/build/integration-evidence/EvidenceCaptureIntegrationTest/evidenceForExchangeStubJournalAndControlSamples/`:

| Файл | Содержимое | Размер (финальный прогон) |
| --- | --- | ---: |
| `http-exchanges.json` | 41 обмен запрос-ответ (статусы 200/201) | ~32 000 Б |
| `wiremock-serve-events.json` | 2 обращения: `GET /threats?segments=PRIMM-NIPTON,NIPTON-NOVAC` → 200, `GET /ncr/tolls/CAMP_SEARCHLIGHT` → 200 | 1 539 Б |
| `postgres-control.json` | 7 выборок: `caravan_request` (CLOSED, risk 52, OK), `request_status_history` (5 переходов), `trip_field_event` (LOADED, DEPARTED, GATE 120), `delivery_confirmation`, `trip_reception`, `trip_crew_member`, `trip_supply_reservation` | 3 577 Б |
| `mongo-control.json` | `audit_event` организации (29 событий, включая REQUEST_STATUS_CHANGED, TRIP_GATE, DELIVERY_CONFIRMED, TRIP_RECEPTION_COMPLETED) и снимок `risk_assessment` | 11 330 Б |

`@AfterEach` сам проверяет непустоту всех четырёх файлов, поэтому зелёный INT-292 означает, что артефакты действительно
созданы. Каталог `build/` — результат прогона (не коммитится); файлы пересоздаются при каждом запуске класса
(запускается той же командой Gradle, что в разделе 2). Примеры содержимого: `http-exchanges.json` содержит
`POST /api/requests` → 201 с `"riskScore":52`, `POST .../delivery` → 200; `wiremock-serve-events.json` — ответы заглушек
Intel (`asOf` 2287-10-21) и NCR (120 CAPS).

Ограничение: механизм работает для нового `EvidenceCaptureIntegrationTest`. Распространить его на все 232 существующих
INT-кейса без изменения существующих тестов (или глобального JUnit-расширения) в рамках задачи было нельзя — это остаток
для протокола 7.4.8.

## 7. Что осталось / ограничения

1. **Дефекты продукта (4 `@Disabled`-теста):** INT-270 (повтор с изменённым телом), INT-274/275/276 (коллизия `eventId`
   между полевым событием и доставкой). Тесты написаны по спецификации; после исправления продукта их нужно включить
   (снять `@Disabled`) и убедиться в зелёном.
2. **Доказательства 7.4.8 для существующих 232 INT** — не собираются (нельзя менять существующие тесты); INT-292
   демонстрирует механизм на новом сценарии. См. раздел 6.
3. **Полный прогон** `./gradlew test` и UI/Selenium не выполнялся (по условию задачи); запускались только 4 новых класса.
   Совместимость с существующими классами проверена только общим устройством базы/контекста (одинаковые `@SpyBean`
   сбрасываются после каждого теста; существующие файлы не изменялись).
4. **Поведение JDK при `Fault.*`:** `HttpURLConnection` может сам повторить идемпотентный GET (наблюдалось 1–2 обращения
   к Intel при CONNECTION_RESET_BY_PEER/EMPTY_RESPONSE). В INT-278 это учтено (проверяются участки и результат «Н/Д», а не
   ровно одно обращение); в остальных сценариях число обращений не является предметом проверки.
5. **П. 12:** поведение при отказе MongoDB — деградация (не транзакционный откат); INT-263/264 дополняют DEG-02/DEG-03
   номерами INT и сценарием `POST /risk-score`/`DELETE /risk` именно для снимка риска.
6. **Коллизия «наоборот»** (INT-276) проверяется на другом рейсе — см. пояснение в 5.1.
7. Вне рамок остались прочие пункты «Известных пробелов» 1–6 — они закрыты ранее (`CaravanCycleTest`, `security/*`,
   `AuditDegradationTest`, `PostgresOutageTest`, `ClientConfigMatrixTest`, `DatabaseScriptsTest`) и в этой задаче не
   дублировались.

## 8. Добавленные файлы

- `backend/src/test/java/com/karavany/integration/IntegrationGapsTestBase.java` — общая основа новых тестов (не тестовый класс).
- `backend/src/test/java/com/karavany/integration/RollbackFinalStepIntegrationTest.java` — INT-238…INT-262.
- `backend/src/test/java/com/karavany/integration/RiskSnapshotIdempotencyIntegrationTest.java` — INT-263…INT-276.
- `backend/src/test/java/com/karavany/integration/ExternalFaultsIntegrationTest.java` — INT-277…INT-291, INT-293.
- `backend/src/test/java/com/karavany/integration/EvidenceCaptureIntegrationTest.java` — INT-292, доказательства 7.4.8.
- `docs/IntegrationGapsReport.md` — этот отчёт.

Существующие файлы (`docs/TestPlan.md`, существующие тесты, `frontend/`, `tests/e2e/`) не изменялись.
