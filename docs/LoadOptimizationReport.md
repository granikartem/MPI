# Оптимизация отклика нагрузочного тестирования 5.2.6 — 24.12.2026

Связанные документы: [TestRuns.md](TestRuns.md), [TestTypes.md](TestTypes.md),
[TestPlanReview.md](TestPlanReview.md), [TestPlan.md](TestPlan.md) (5.2.6, 7.4.6).

## Коротко

- В присланном сравнении локальный Docker уже был примерно в 13 раз быстрее «Гелиоса» по p95,
  но **max отклика трёх стационарных операций (CREATE, PREPARATION, STOCK) превышал 1 с**;
  доставка события online формально не проходила порог 60 с (60,274 с), ошибок было 0,04 %.
- Причина найдена и подтверждена профилированием: **один запрос `TripPreparationStore.staff()`**,
  который после 5 исполнений на соединении (pgjdbc `prepareThreshold=5`) переключался на
  generic-план PostgreSQL и вырастал с 5–6 мс до ~0,43–0,56 с на вызов. `PREPARATION` вызывает его
  дважды, получалось median 838 / p95 973 / max 1069 мс на полном объёме данных.
- Запрос переписан через `DISTINCT ON` вместо `LEFT JOIN LATERAL` (тот же результат, ~2 мс и на
  generic-плане). Дополнительно убрана лишняя блокировка строки организации в `receiveStock`.
  Попытка поднять Hikari pool до 20 была отменена после падения CI (см. §6.3): оставлены дефолтные 10.
- После правок `PREPARATION`: **median 13 / p95 20 / max 21 мс**; все стационарные операции
  укладываются в порог ≤ 1 с с большим запасом. Регрессия: **11 из 11 видов — PASS**.
  Полный прогон 5.2.6 (200 ВП, 60 минут плато) — см. раздел 5.

## 1. Условия сравнения

Стенд: macOS (arm64, 18 vCPU / 48 GiB), backend — контейнер `mpi-backend-1` (JDK 21),
PostgreSQL 16 `mpi-postgres-1`, MongoDB 7 `mpi-mongo-1`, mock-intel, k6 v2.4.0 в контейнере.
Данные — полный объём `SCALE=1`: 500 активных рейсов (400 EN_ROUTE, 92 READY, 8 DELAYED),
1800 закрытых рейсов истории за 90 дней, 20 заявок подготовки, 1190 пользователей.

Основное сравнение «до/после» — на сокращённом плато 120 с при полном объёме данных
(`SHORT=1 SCALE=1 HISTORY_DAYS=90`, 200 ВП): `reports/test-runs/2026-12-24-baseline/` и
`reports/test-runs/2026-12-24-opt/` (k6-протоколы — `tests/load/results/2026-12-24-baseline/`
и `tests/load/results/2026-12-24-opt/`). Полный 60-минутный прогон — раздел 5.

## 2. Что показало профилирование

`pg_stat_statements` (сброшен непосредственно перед началом k6), baseline-прогон:

- всего ~54,5 тыс. SQL, ~57 с суммарного DB time;
- **`staff()` — 130 вызовов, 48,5 с (85–89 % всего DB time), mean 373 мс, max 514 мс**;
- `PREPARATION` (k6 `op_duration`, плато): n=58, **median 838 / p95 973 / max 1069 мс**;
- остальные стационарные операции: REGISTRY p95 48 / max 58 мс, CARD 8 / 13, CREATE 11 / 12,
  STOCK 14 / 15, SUPPLIES 12 / 18, FINANCE 8 / 11 — то есть max > 1 с воспроизводился только
  у PREPARATION.

Причина — параметро-зависимый план `TripPreparationStore.staff()` (до правки —
`app_user LEFT JOIN LATERAL (… ORDER BY r.created_at DESC, r.id LIMIT 1)` по каждому из 1090
сотрудников):

| Исполнение | План | Время | Buffer hits |
| --- | --- | --- | --- |
| первые 5 (custom plan) | `Left Join` + `Index Only Scan` по `trip_crew_member`, 1090 итераций | 4–6 мс | ~17,6 тыс. |
| с 6-го (generic plan `plan_cache_mode=auto`) | на каждого из 1090 сотрудников — `Index Scan using ix_caravan_request_org_created` по ~582 заявкам организации; 634 380 циклов | **425–562 мс** | **2,58 млн** |

После 5 исполнений на соединении PostgreSQL выбирает generic-план: оценка `rows=6` для
`app_user` из-за неселективных параметров делает дешёвым вариант «индекс по организации на каждого
сотрудника». `PREPARATION` = `GET /preparation` + `GET /staff` + `PUT /team`, причём `PUT /team`
([TripPreparationService.java:85](../backend/src/main/java/com/karavany/preparation/TripPreparationService.java#L85))
снова зовёт `staff()` — отсюда два медленных вызова на операцию (~750 мс) и ~1 с отклика.
С ростом числа заявок (CREATE добавляет DRAFT в течение прогона) generic-план деградирует
линейно; 10 соединений Hikari при 200 ВП и 5 параллельных GET на карточку начинали
задерживать и другие записи — вероятное объяснение CREATE/STOCK > 1 с и 60-секундной
задержки доставки из присланного сравнения (одна ошибка/retry online-события = +30 с паузы).

## 3. Что изменено

1. **`TripPreparationStore.staff()`** ([TripPreparationStore.java:47-72](../backend/src/main/java/com/karavany/preparation/TripPreparationStore.java#L47-L72)) —
   `LEFT JOIN LATERAL` заменён на `DISTINCT ON (c.user_id)`-подзапрос по занятым сотрудникам:
   - было: для каждого сотрудника отдельный `LIMIT 1`-поиск по истории его рейсов;
   - стало: один проход по активным назначениям организации (`DRAFT/READY/EN_ROUTE/DELAYED`),
     `DISTINCT ON` выбирает последний рейс на сотрудника, затем `LEFT JOIN` к списку сотрудников.
   - Результат совпадает построчно (сверено на 1090 сотрудниках для нескольких requestId и `NULL`),
     но это **2,4 мс mean / 4,8 max** вместо 373 / 514 мс; при `force_generic_plan` — 2,07 мс
     против 560 мс (2,6 млн buffer hits).
2. **`receiveStock`** ([TripPreparationService.java:145-151](../backend/src/main/java/com/karavany/preparation/TripPreparationService.java#L145-L151)) —
   убрана `store.lockStock(organizationId)` (`SELECT … FOR UPDATE` по строке организации).
   Приход атомарен (`insert … on conflict do update quantity = supply_stock.quantity + excluded.quantity`),
   а `FOR UPDATE` на организации конфликтовал по FK (`FOR KEY SHARE`) с `INSERT caravan_request`
   (CREATE). Резерв (`reserve`) по-прежнему блокирует строку организации.
3. **Hikari pool — откат.** Поднимал `maximum-pool-size` до 20 «на всякий случай» под 200 ВП, но
   откатил: в CI один общий `./gradlew test` поднимает несколько Spring-контекстов, каждый со своим
   пулом, и 20×N упирается в `max_connections` Testcontainers PostgreSQL
   (`FATAL: sorry, too many clients already` → 202 UI-теста падают на старте контекста).
   С дефолтными 10 и локальный, и CI-прогон проходят; выигрыш даёт `staff()`, а не размер пула.

Миграций/новых индексов нет — схема не менялась.

## 4. Результат «до / после» (полный объём данных, 200 ВП, плато 120 с)

200 ВП, 500 активных рейсов, 1800 истории, 20 подготовок; k6 `nominal.js` SHORT=1 SCALE=1.

| Операция | baseline med / p95 / max, мс | после med / p95 / max, мс |
| --- | --- | --- |
| PREPARATION | 837.5 / 973 / **1069** | **13 / 20 / 21** |
| REGISTRY | 34 / 48 / 58 | 39 / 51 / 58 |
| CARD | 4 / 8 / 13 | 4 / 9 / 15 |
| CREATE | 4 / 11 / 12 | 6 / 12 / 13 |
| STATUS_CANCEL | 3 / 5 / 8 | 4 / 10 / 14 |
| FINANCE | 3 / 8 / 11 | 4 / 9 / 12 |
| NOTICES | 3 / 8 / 11 | 7 / 14 / 17 |
| MANIFEST | 3 / 9 / 13 | 4 / 8 / 8 |
| SUPPLIES | 8 / 12 / 18 | 11 / 18 / 19 |
| STOCK | 5.5 / 14 / 15 | 7 / 14 / 15 |

- baseline: `thresholdsFailed = [reconcile_trips_open_untouched: count<1,
  op_duration{role:stationary,stage:PLATEAU}: max<=1000]`;
- после: `thresholdsFailed = [reconcile_trips_open_untouched: count<1]` — 7 из 500 рейсов не успели
  получить первое событие за 120 с (это свойство сокращённого плато, а не дефект; в полном 60-мин
  прогоне порог выполняется, см. раздел 5; штатный short `SCALE=0.05` тоже PASS);
- ошибок 0 в обоих прогонах, доставка online max 84 → 87 мс, событий 583 → 582.

`pg_stat_statements` после правок: в коротком прогоне `staff()` — 130 вызовов, 0,32 с суммарно,
mean **2,43 мс**, max 4,8; в полном прогоне — 4802 вызова, **mean 3,25 мс, max 11,5 мс**, 15,6 с
суммарно (≈1,5 % DB time против 48,5 с / 86 % в baseline).

## 5. Полный прогон 5.2.6 после оптимизации

**RUN-ID:** `2026-12-24-load-full-3` — итоговый полный прогон на merged-коде (`3003c05` audit-outbox + `staff()` / `receiveStock` / `syncTrip`, V14); `LOAD_FULL=1` (SHORT=0, SCALE=1, HISTORY_DAYS=90),
200 ВП, ramp 5 мин → **плато 60 мин** → ramp-down 5 мин → observe 10 мин.
Артефакты: `reports/test-runs/2026-12-24-load-full-3/load.log`,
`tests/load/results/2026-12-24-load-full-3/nominal-protocol.md`, `nominal-summary.json`.

**Итог: `load PASS`, k6 — код 0, `thresholdsFailed: []`.**
Прогон 24.12.2026 22:15–23:36 MSK, 4834 с (80 мин 34 с), 90 910 HTTP-запросов.

| Метрика 5.2.6 | Фактическое значение | Оценка |
| --- | --- | --- |
| Пользователи | 200…200 активных ВП на всём плато 3600 с | хорошо |
| Пропускная способность | предложено **15,02** / завершено **15,02** операций/с; остаток 7 (0,01 %) | хорошо |
| Суточный объём | 500 активных рейсов; **500/500** с событиями; 17 526 уникальных событий отправлено / принято / в хранилище; потеряно 0, дублей 0 | хорошо |
| Отклик стационарных операций | **max 133 мс** (REGISTRY), p95 57, медиана 8; все 10 типов ≤ 1 с | хорошо |
| Доставка событий online | **max 30 101 мс** ≤ 60 000 | хорошо |
| Неожиданные ошибки | **19 / 90 910 = 0,02 %** < 1 %; 19×401, неуправляемых 0; потерь/порчи 0 | хорошо |
| Ресурсы | health≠ok 0; строка «Ресурсы» — «Не завершён (нужен внешний замер)»: JFR/monitor.mjs вне k6 (как и в методике) | — |

Отклик по операциям на полном плато (медиана / p95 / max, мс):

| Операция | med | p95 | max |
| --- | --- | --- | --- |
| REGISTRY | 48 | 64 | 133 |
| CARD | 4 | 9 | 18 |
| CREATE | 5 | 12 | 21 |
| STATUS_CANCEL | 3 | 9 | 17 |
| PREPARATION | 13 | 23 | 33 |
| FINANCE | 3 | 8 | 15 |
| NOTICES | 14 | 29 | 45 |
| MANIFEST | 3 | 8 | 16 |
| SUPPLIES | 10 | 19 | 29 |
| STOCK | 6 | 14 | 18 |

Сверка журнала (`reconcile.mjs`): отправлено 17 526, подтверждено 17 526, в хранилище 17 526;
потеряно 0, повторно учтено 0, чужих 0; `tripsTouched = 500`, `tripsOpenUntouched = 0`.
Сводка: `tests/load/results/2026-12-24-load-full-3/nominal-summary.json` и `nominal-protocol.md`.

> `load-full-3` выполнялся на сборке с `maximum-pool-size: 20`; после CI-отката пула до 10
> сделан контрольный короткий full-data прогон `2026-12-24-postrevert-load` (200 ВП, 120 с):
> `stationaryMaxMs = 64` (REGISTRY), PREPARATION 16 / 25 / 27 мс, CREATE 6 / 12 / 14, ошибок 0,
> доставка 86 мс. Единственный `thresholdsFailed` — тот же short-артефакт
> `reconcile_trips_open_untouched: 7` (120-секундное плато; в полном прогоне 0). Т.е. откат пула
> не ухудшил отклик.

Предыдущий полный прогон `2026-12-24-load-full-2` (20:11–21:32 MSK, до merge `3003c05`) —
тоже **PASS**: `stationaryMaxMs 79`, PREPARATION 13 / 23 / 31 мс, 17 521 событие, ошибки 0,02 %,
`tripsOpenUntouched = 0`.

### Примечание: первый полный прогон и правка сценария

Первый полный запуск (`2026-12-24-load-full`, 18:48–20:08 MSK) тоже уложился в пороги отклика
(`PREPARATION` max 26 мс, общий `stationaryMaxMs` 72 мс, доставка 30,09 с, ошибки 0,02 %), но
`thresholdsFailed = [reconcile_trips_open_untouched: count<1]`: один из 500 рейсов (index 98) не
получил ни одного события. Причина — не приложение, а хрупкость сценария: у ВП 132 на старте
ramp был разовый сетевой сбой (`status 0`) при `ensureLogin` мастера, после чего `syncTrip`
навсегда ставил `trip.broken = true` и рейс исключался из `fresh`-выбора. В
`tests/load/lib/runtime.js` (`syncTrip`) `trip.broken = true` при неудачном входе убран: следующая
итерация повторяет вход/операцию (обычные retry), а не теряет рейс навсегда. После
исправления сценария полный прогон `2026-12-24-load-full-2` — PASS; после merge `3003c05` (V14)
итоговый `2026-12-24-load-full-3` — тоже PASS, `tripsOpenUntouched = 0`.


## 6. Регрессия

### 6.3. CI: `too many clients` после Hikari 20 — откат

После push CI-джоб `backend` (`./gradlew spotbugsMain test jacocoTestCoverageVerification`) упал:
**1080 тестов, 202 failed** — все UI-тесты Selenium (`LayoutUiTest`, `UserFormUiTest`,
`OperationsFormsUiTest`, …). В отчёте `backend-reports` корневая причина:
`org.postgresql.util.PSQLException: FATAL: sorry, too many clients already` при Flyway-старте
Spring-контекста. Причина — `maximum-pool-size: 20` из нашей правки: в одном JVM одновременно
живут несколько Spring-контекстов (UI/интеграционные/аудит), и несколько пулов по 20 соединений
исчерпывают `max_connections` тестового PostgreSQL. Правка откачена (возвращены дефолтные 10
соединений, `KARAVANY_DB_POOL_SIZE` больше не вводится); основной выигрыш — `staff()` — не затронут.
После отката CI **зелёный**: run `51660990627` — `success` (17m47s, 1080 тестов / 0 failed),
spotbugs High=0, JaCoCo-порог пройден, 202 UI-теста Selenium снова проходят.

### 6.1. До вливания `3003c05` (audit-outbox): `2026-12-24-opt-full`

Все 11 локальных видов **PASS**: db 51 с, functional 11 с, business-cycle 16 с, configuration 7 с,
security 33 с, recovery 22 с, integration 369 с, ui 744 с (Selenium 202 + Playwright 98),
performance 253 с, load 198 с, stress 183 с. Сводка: `reports/test-runs/2026-12-24-opt-full/summary.tsv`.

### 6.2. После rebase поверх `3003c05` (audit-outbox, V14): `2026-12-24-postmerge-full`

Все 11 локальных видов снова **PASS**:

| Вид | Итог | Секунд |
| --- | --- | --- |
| db | PASS | 40 |
| functional | PASS | 11 |
| business-cycle | PASS | 17 |
| configuration | PASS | 6 |
| security | PASS | 34 |
| recovery | PASS | 21 |
| integration | PASS | 367 |
| ui (Selenium 202 + Playwright 98) | PASS | 656 |
| performance (short) | PASS | 253 |
| load (short) | PASS | 198 |
| stress (short) | PASS | 185 |

- сводка: `reports/test-runs/2026-12-24-postmerge-full/summary.tsv`;
- новый `AuditOutboxTest` — 2/2 PASS; functional теперь 25 классов / 280 тестов (включая `AuditLogTest`,
  `AuditRetentionTest`, `AuditOutboxTest`);
- V14 добавляет `audit_outbox` (18 таблиц, 63 ограничения, 33 индекса): эталон `DB-02` в
  `tests/db/postgresql.sql` обновлён, `db.sh` — PASS 48/0 + 9/0 + 1/0;
- после merge короткий full-data нагрузочный прогон `2026-12-24-postmerge-load`
  (200 ВП, плато 120 с, полный объём данных): `stationaryMaxMs` **62**, PREPARATION med 15 / p95 21 /
  max 23 мс, CREATE max 22, REGISTRY max 62, ошибок 0 — т.е. outbox не ухудшил отклик
  (единственный fail — тот же short-артефакт `reconcile_trips_open_untouched`: 7 рейсов не успели
  получить событие за 120 с; в полном 60-мин прогоне — 0).

Selenium-часть UI запускалась с `UI_CHROME_BINARY`/`UI_CHROMEDRIVER`/`UI_CHROME_ARGS`
(Chrome for Testing 159.0.8154.59 из `backend/build/audit/selenium/`), как описано в
[TestTypes.md](TestTypes.md); запуск UI без этих переменных падает на `NoSuchDriverException`
(не из-за кода).

## 7. Как воспроизвести

```bash
# после правок — пересобрать backend
docker compose build backend && docker compose up -d backend

# «до» — на коммите fff9f5d (до оптимизации): SHORT=1, полный объём данных, 200 ВП × 120 с
TEST_RUN_ID=baseline LOAD_SCALE=1 LOAD_HISTORY_DAYS=90 ./scripts/tests/load.sh

# «после» — тот же профиль
TEST_RUN_ID=opt LOAD_SCALE=1 LOAD_HISTORY_DAYS=90 ./scripts/tests/load.sh

# полный 5.2.6 (≈80 мин)
TEST_RUN_ID=full LOAD_FULL=1 ./scripts/tests/load.sh

# регрессия всех видов (≈30 мин; UI — с путями Chrome из TestTypes.md)
./scripts/tests/run-all.sh
```
