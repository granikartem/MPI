# Исправление backend-дефектов аудита (task-9)

Дата: 2026-12-22. Ветка: рабочая копия `MPI`. Область: только `backend/src/main/java`,
`backend/src/test/java` (новые/включённые тесты) и этот отчёт. `docs/TestPlan.md`, `frontend/**`,
`tests/e2e/**`, `mock-integrations/**` не изменялись.

Основание: [TestPlanAudit.md](TestPlanAudit.md), дефекты 1–3 (backend), и
[IntegrationGapsReport.md](IntegrationGapsReport.md), раздел 5. Дефект 4 (гонка `RequestForm`) — frontend,
в этой задаче не исправлялся.

## Что исправлено

### 1. Коллизия `eventId` между `trip_field_event` и `delivery_confirmation` (дефект 2)

Один UUID больше нельзя принять и полевым событием, и подтверждением доставки — в обе стороны и между
разными рейсами. Проверки выполняются до любых записей, поэтому побочных эффектов (смена статуса, строка
доставки, история, аудит) у отклонённого запроса нет.

| Где | Что сделано |
| --- | --- |
| `TripPreparationStore` | Новые чтения: `fieldEventExists(eventId)` — есть ли `eventId` в `trip_field_event` любого рейса; `deliveryEventExists(eventId)` — есть ли в `delivery_confirmation`; `departureTime(requestId)` — см. п. 4. |
| `TripPreparationService.deliver` | После идемпотентного повтора и до проверки статуса/манифеста: если `eventId` уже есть в `trip_field_event` — 409 «Идентификатор события уже используется». `delivery_confirmation.event_id` по-прежнему защищён unique-индексом (`insertDelivery ... on conflict do nothing`). |
| `TripOperationsService.record` | После проверки прав: если `eventId` уже есть в `delivery_confirmation` (любого рейса) — 409 «Идентификатор события уже используется». |

Закрывает INT-274 (доставка с id события LOADED), INT-275 (доставка с id события GATE) и INT-276 (GATE
другого рейса с id подтверждения доставки).

### 2. Повтор события с тем же `eventId`, но изменённым телом (дефект 2/п. 13 пробелов)

`TripOperationsService.record` раньше при совпадении `eventId`, автора и `kind` сразу возвращал сохранённое
событие. Теперь повтор идемпотентен только при совпадении **содержимого**; иначе — 409
«Идентификатор события уже используется» без второго инцидента, смены статуса и аудита.

`sameContent(event, input)` сравнивает по смыслу:

- `kind`; `occurredAt` — по мгновению (`toInstant()`), поэтому одинаковый момент в другом смещении — тот же;
- координаты `latitude`/`longitude` и `note` (с нормализацией trim, как при первой записи);
- для `CHECKPOINT` — номер точки (`position` сохранённой точки маршрута);
- для `GATE` — `code`, `amount` (`compareTo`), `currency`, `receipt`; серверные производные `name` и
  `tariffAsOf` не сравниваются;
- для `INCIDENT` — `type`, `severity`, `description` (trim) и `participants` как множество UUID.

Серверные производные поля (название КПП, `tariffAsOf`, объект `point`) не сравниваются: они однозначно
следуют из тела запроса. Одинаковое тело по-прежнему возвращает прежний ответ (INT-221…INT-234, INT-265…269,
INT-271…273, INT-230/231 — зелёные). Закрывает INT-270 (INCIDENT LOW → HIGH).

### 3. Доставка с `deliveredAt` раньше выхода (дефект 3, UC-16 шаг 5)

`TripPreparationService.deliver` после валидации тела доставки проверяет:

```text
deliveredAt.toInstant() < departureTime.toInstant()  →  400
«Время доставки не может быть раньше времени выхода рейса»
```

Сравнение идёт по мгновению, а не по локальной строке времени: одинаковый момент в другом смещении
принимается, более ранний — отклоняется. `departureTime` (см. п. 4) берётся из события `DEPARTED`, а для
ручного перехода `READY → EN_ROUTE` — из времени первого перехода в `EN_ROUTE` в истории статусов. Если
времени выхода нет вовсе (унаследованный рейс, см. INT-128), проверка не срабатывает — прежнее поведение
сохранено. Нарушение порядка не создаёт доставку, переход в `DELIVERED`, запись истории и аудит.

### 4. Ручной переход `READY → EN_ROUTE` без события `DEPARTED` и финансовый отчёт (дефект 1)

Выбран минимально инвазивный путь без записи фиктивного `DEPARTED` в журнал полевых событий (смысл
`trip_field_event` не меняется, ручной переход не порождает `TRIP_DEPARTED` и не ломает подсчёт событий).

- `TripPreparationStore.departureTime(requestId)`: время первого события `DEPARTED` рейса (`trip_field_event`
  по `sequence_no`); если события нет — время первого перехода в `EN_ROUTE` из `request_status_history`
  (`to_status = 'EN_ROUTE'`, по `occurred_at`). Пусто, если нет ни того, ни другого.
- `FinanceReportService.tripDays`: вместо поиска только `DEPARTED` в `store.events()` использует
  `preparation.departureTime(requestId)`. Если время выхода или доставки неизвестно — по-прежнему 0 суток и
  пробел «Время выхода и доставки рейса (для расчёта оплаты команды)».
- `TripPreparationService.deliver`: та же `departureTime` используется для проверки из п. 3, поэтому правило
  «доставка не раньше выхода» работает и для ручного выхода.

Теперь сценарий аудита (READY → ручной EN_ROUTE → доставка → приёмка → CLOSED → `POST /finance-report`)
формирует отчёт: `report != null`, `totalCaps` равен независимому расчёту (`стоимость перевозки − ставка ×
сутки − припасы − пошлина`), отчёт сохранён в `trip_finance_report`, аудит `FINANCE_REPORT_GENERATED` записан.

## Включённые и новые тесты

`RiskSnapshotIdempotencyIntegrationTest` (INT-263…INT-276): сняты `@Disabled` у INT-270, INT-274, INT-275,
INT-276; из `@DisplayName` убраны «(по спецификации)» и «[@Disabled: дефект]»; обновлён Javadoc класса
(коллизии eventId и изменённое тело теперь штатно обнаруживаются). Класс: 14 запусков, 14 passed, 0 skipped.

Новый `DefectFixesIntegrationTest` (5 тестов, только через REST):

| Тест | Проверка |
| --- | --- |
| `deliveryEarlierThanDepartedEventIsRejected` | `deliveredAt` на 1 с раньше `DEPARTED` (другое смещение) → 400 с точным сообщением; статус EN_ROUTE, нет доставки/истории DELIVERED/аудита, события не изменены. |
| `deliveryEarlierThanManualDepartureIsRejected` | Ручной `READY → EN_ROUTE` (события `DEPARTED` нет), `deliveredAt` раньше времени перехода → 400 без побочных эффектов. |
| `deliveryComparedByInstantAcrossOffsetsIsAccepted` | `DEPARTED` в `+03:00`, `deliveredAt` в UTC позже по мгновению (локально выглядит «раньше») → 200, DELIVERED. |
| `deliveryAtDepartureInstantIsAccepted` | `deliveredAt` равен мгновению `DEPARTED` (другое смещение) → граница «не раньше» включительна, 200. |
| `manualEnRouteTripGetsFinanceReport` | Ручной EN_ROUTE → доставка → приёмка → CLOSED → `POST /finance-report`: `report != null`, `missing` пуст, `totalCaps` равен независимому расчёту по суткам из истории, отчёт в БД, аудит 1, история статусов DRAFT→READY→EN_ROUTE→DELIVERED→CLOSED. |

`FinanceReportTest` (юнит): в `setUp` добавлена заглушка `preparation.departureTime(requestId)` (сервис
теперь читает выход через неё); существующий тест «без выхода рейса сутки неизвестны» явно возвращает
`Optional.empty()`; добавлены 2 теста — fallback на время перехода в `EN_ROUTE` без события `DEPARTED` и
«без выхода сутки неизвестны → пробел в отчёте». Старые утверждения не ослаблялись: 15/15.

Другие существующие тесты не менялись; новых правил они не нарушили (доставки в них идут с `now()` после
`DEPARTED`/ручного выхода; унаследованный рейс INT-128 без времени выхода по-прежнему доставляется).

## Результаты прогонов

Окружение: JDK 21, Gradle 9.6.0, `GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps`; PostgreSQL 16 и MongoDB 7
в Testcontainers; WireMock.

### Целевой прогон (после правок)

```bash
cd backend && GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps \
  JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
  ./gradlew test \
    --tests 'com.karavany.integration.RiskSnapshotIdempotencyIntegrationTest' \
    --tests 'com.karavany.integration.DefectFixesIntegrationTest' \
    --tests 'com.karavany.operations.FinanceReportTest' \
    --tests 'com.karavany.operations.TripOperationsServiceTest' \
    --tests 'com.karavany.operations.TripOperationsFlowTest' \
    --tests 'com.karavany.preparation.TripPreparationFlowTest' \
    --console=plain
```

**BUILD SUCCESSFUL (36 с): 77 тестов, 77 passed, 0 failed, 0 skipped.**

| Класс | Тестов |
| --- | ---: |
| `RiskSnapshotIdempotencyIntegrationTest` | 14 |
| `DefectFixesIntegrationTest` | 5 |
| `FinanceReportTest` | 15 |
| `TripOperationsFlowTest` | 20 |
| `TripOperationsServiceTest` | 4 |
| `TripPreparationFlowTest` | 19 |

### Широкий регресс (команда из задачи)

```bash
cd backend && GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps \
  JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home \
  ./gradlew test \
    --tests 'com.karavany.integration.*' \
    --tests 'com.karavany.cycle.*' \
    --tests 'com.karavany.operations.*' \
    --tests 'com.karavany.preparation.*' \
    --tests 'com.karavany.request.*' \
    --console=plain
```

**BUILD SUCCESSFUL (6 мин 36 с): 27 классов, 660 тестов, 660 passed, 0 failed, 0 skipped.**

| Класс | Тестов | | Класс | Тестов |
| --- | ---: | --- | --- | ---: |
| `CaravanCycleTest` | 2 | | `FinanceReportIntegrationTest` | 22 |
| `AuthAccessIntegrationTest` | 54 | | `FoundationSmokeIntegrationTest` | 2 |
| `DefectFixesIntegrationTest` | 5 | | `OrganizationUserIntegrationTest` | 66 |
| `EvidenceCaptureIntegrationTest` | 1 | | `RequestLifecycleIntegrationTest` | 100 |
| `ExternalFaultsIntegrationTest` | 31 | | `RiskSnapshotIdempotencyIntegrationTest` | 14 |
| `ExternalSystemsIntegrationTest` | 53 | | `RollbackFinalStepIntegrationTest` | 25 |
| `TransactionIntegrityIntegrationTest` | 28 | | `TripFlowSmokeIntegrationTest` | 2 |
| `TripOperationsIntegrationTest` | 40 | | `TripPreparationIntegrationTest` | 91 |
| `FinanceReportTest` | 15 | | `TripOperationsFlowTest` | 20 |
| `TripOperationsServiceTest` | 4 | | `TripPreparationFlowTest` | 19 |
| `TripPreparationServiceTest` | 3 | | `RequestRegistryTest` | 15 |
| `RequestStatusMachineTest` | 10 | | `ArchiveSearchTest` | 2 |
| `EtaServiceTest` | 1 | | `RequestServicesTest` | 19 |
| `RequestWebTest` | 16 | | | |

Примечание к прогону: первый запуск интеграционных тестов был заблокирован не связанной с задачей
незавершённой правкой `Checkpoint`/V12 в параллельной ветке (`PSQLException: column f1_0.mapx does not
exist`). После добавления `@Column(name = "map_x")/@Column(name = "map_y")` владельцем той правки оба
прогона выше прошли.

## Риски и что осталось

1. **Проверка коллизий `eventId` — на уровне сервиса (check-then-insert), без нового DB-ограничения.**
   Последовательные запросы (в т. ч. между рейсами) отклоняются корректно; теоретическая гонка двух
   одновременных запросов с одним новым UUID (полевое событие + доставка) может проскочить обе проверки,
   так как уникальность сейчас раздельная: PK `trip_field_event` и unique `delivery_confirmation.event_id`.
   Для гарантии на уровне БД стоит добавить триггер/общую таблицу идентификаторов или advisory-lock; в
   рамках задачи ограничились сервисными проверками (INT-274…276 — последовательные, зелёные).
2. **Повтор доставки с тем же `eventId`, но изменённым телом** по-прежнему идемпотентно возвращает
   сохранённую доставку (сравнение тела не вводилось — дефект аудита и INT-270 касаются полевых событий).
3. **Fallback `departureTime` берёт первый переход в `EN_ROUTE`.** Для полевого выхода приоритет у события
   `DEPARTED`; для ручного выхода — время перехода `READY → EN_ROUTE`. У унаследованного рейса без события и
   без истории (статус выставлен напрямую) время выхода неизвестно: `tripDays = 0`, доставка не блокируется
   проверкой времени (совместимость с INT-128). Если такой рейс сначала был `DELAYED`, а затем
   `DELAYED → EN_ROUTE`, fallback возьмёт время возобновления — другого источника времени выхода у
   унаследованных данных нет.
4. **Дефект 4 (гонка `RequestForm`) — frontend**, не исправлялся и не проверялся.
5. **Не запускались:** UI/Selenium-тесты (`com.karavany.ui.*`), а также unit-классы вне перечисленных пакетов
   (`audit`, `common`, `config`, `db`, `security`); их состояние — вне объёма этой задачи.
6. `docs/TestPlan.md` не изменялся; следственные документы (`TestPlanAudit.md`, `IntegrationGapsReport.md`)
   оставлены как исторические свидетельства аудита.

## Изменённые файлы

- `backend/src/main/java/com/karavany/preparation/TripPreparationStore.java`
- `backend/src/main/java/com/karavany/preparation/TripPreparationService.java`
- `backend/src/main/java/com/karavany/operations/TripOperationsService.java`
- `backend/src/main/java/com/karavany/operations/FinanceReportService.java`
- `backend/src/test/java/com/karavany/integration/RiskSnapshotIdempotencyIntegrationTest.java` (снят `@Disabled` у 4 тестов, обновлены `@DisplayName`/Javadoc)
- `backend/src/test/java/com/karavany/integration/DefectFixesIntegrationTest.java` (новый, 5 тестов)
- `backend/src/test/java/com/karavany/operations/FinanceReportTest.java` (заглушка нового чтения + 2 новых теста)
- `docs/DefectFixes.md` (этот отчёт)
