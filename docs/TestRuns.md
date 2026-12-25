# Результаты прогона по видам тестирования — 23.12.2026

Полный локальный прогон всех видов TestPlan **5.2.1–5.2.11** (5.2.12 «Гелиос» на этой машине не
запускается — см. ниже). Запуск: `./scripts/tests/run-all.sh` (`TEST_RUN_ID=2026-12-23-kinds`),
затем — точечные перезапуски после исправлений (описаны в разделе «Что было найдено»).

- **Ревизия:** `main` @ `298ce50` (после `git pull` от 23.12.2026) + доработки этого прогона
  (скрипты видов, правки `tests/db/postgresql.sql`, `Organizations.tsx`, `tests/load/lib/runtime.js`);
- **Окружение:** macOS (arm64), JDK 21, Node 26.8.2, Docker 29.6.2, Chrome for Testing 159.0.8154.59
  (Selenium), Chromium Playwright, k6 `grafana/k6:latest` в Docker;
- **Стенд:** compose-проект `mpi` — backend `:8080`, frontend `:5173`, mock-intel `:8089`,
  PostgreSQL 16 (`:15432`), MongoDB 7 (`:27017`), `/api/health` → `status=ok`.
- **Протоколы по шаблонам TestPlan 7.4.1–7.4.12:** [docs/protocols/README.md](protocols/README.md) — по одному заполненному протоколу на вид; обновляются автоматически после каждого вида (`db.sh` → 7.4.1 и т. д.) и все сразу в `run-all.sh` (`scripts/tests/protocols.py`).
- **Оптимизация 24.12.2026:** [LoadOptimizationReport.md](LoadOptimizationReport.md) — причина хвоста >1 с (generic-план `staff()`), внесённые правки, повторный полный прогон 5.2.6 (200 ВП × 60 мин, PASS) и регрессия 11/11.
- **Артефакты прогона (локально, не в git):** `reports/test-runs/2026-12-23-kinds/`
  (`summary.tsv` — журнал всех попыток, `summary-final.tsv` — итоговая сводка, `<вид>.log`),
  `tests/load/results/2026-12-23-kinds/`, `tests/e2e/playwright-report/`, `tests/e2e/walkthrough/`,
  `backend/build/reports/tests/test/index.html`, `backend/build/reports/spotbugs/`.

## Итог: 11 из 11 локальных видов — PASS

| Вид | Скрипт | Итог | Проверок | Время | Ключевой артефакт |
| --- | --- | --- | ---: | ---: | --- |
| **5.2.1** БД | `scripts/tests/db.sh` | ✅ PASS | 3 JUnit + 48 psql + 9 mongosh + 1 транзакции = **59 кейсов DB-01…DB-59** | 14 с | `reports/test-runs/2026-12-23-kinds/db*.log` |
| **5.2.2** Функциональное | `scripts/tests/functional.sh` | ✅ PASS | 24 класса / **278 тестов** | 10 с | JUnit HTML; `functional.log` |
| **5.2.3** Бизнес-цикл | `scripts/tests/business-cycle.sh` | ✅ PASS | 1 класс / **2 теста** (BC-01, BC-02) | 16 с | JUnit HTML; `business-cycle.log` |
| **5.2.4** Интерфейс | `scripts/tests/ui.sh` | ✅ PASS | Selenium **202 теста** (8 классов) + Playwright **98** (49×2) | 9 мин 26 с Selenium + 1 мин 24 с E2E; повтор E2E — 84 с | `playwright-report/index.html`, `walkthrough/index.html` |
| **5.2.5** Производительность | `scripts/tests/performance.sh` | ✅ PASS (short) | k6 `performance.js`, ступени 3/5/8/10 ВП | 4 мин 13 с | `tests/load/results/2026-12-23-kinds/performance-protocol.md` |
| **5.2.6** Нагрузочное | `scripts/tests/load.sh` | ✅ PASS (short) | k6 `nominal.js`, 10 ВП, плато 120 с | 3 мин 19 с | `.../nominal-protocol.md` |
| **5.2.7** Стресс | `scripts/tests/stress.sh` | ✅ PASS (short) | k6 `stress.js`, 15/20 ВП, burst 160/160 | 3 мин 05 с | `.../stress-protocol.md` |
| **5.2.8** Интеграционное | `scripts/tests/integration.sh` | ✅ PASS | 16 классов / **537 тестов** | 6 мин 02 с | JUnit HTML; `backend/build/integration-evidence/` |
| **5.2.9** Безопасность | `scripts/tests/security.sh` | ✅ PASS | 8 классов / **38 тестов**; SpotBugs High = 0; npm audit high = 0 | 30 с | `security.log`, `backend/build/reports/spotbugs/main.xml` |
| **5.2.10** Отказы | `scripts/tests/recovery.sh` | ✅ PASS | 2 класса / **7 тестов** (DEG-01…03, OUT-01…04) | 21 с | JUnit HTML; `recovery.log` |
| **5.2.11** Конфигурационное | `scripts/tests/configuration.sh` | ✅ PASS | 2 класса / **11 тестов** (CFG-01…07 и MongoTimeout) | 6 с | JUnit HTML; `configuration.log` |
| **5.2.12** Установка | `scripts/tests/helios.sh` | ⏭ SKIP локально | **не запускается на этой машине** — только «Гелиос» | — | `tests/install/INSTALL-checklist.md`, `scripts/helios/README.md` |

Сводно: **1078 JUnit-тестов** (включая 202 Selenium) + **98** Playwright-запусков + **58** кейсов
DB-харнессов + 3 k6-сценария — все успешно; **0 failed, 0 skipped**. Время `run-all` (без
повторных прогонов) — около 29 минут.

## Что было найдено и исправлено в ходе прогона

1. **DB-харнесс после миграций V12/V13** (до `run-all`, preflight): `tests/db/postgresql.sql` падал
   на 6 кейсах (DB-02, DB-10, DB-11, DB-15, DB-16, DB-17) — эталон схемы не знал о колонках
   `checkpoint.map_x/map_y` (NOT NULL) и CHECK `ck_checkpoint_map_range`. Эталон обновлён (колонки,
   описание Java-типов, CHECK, вставки фикстур), после чего: PostgreSQL 48 PASS / 0 FAIL,
   MongoDB 9 PASS / 0 FAIL, DB-03 PASS, DB-01 3/3. Это не изменение продукта, а актуализация
   тестового харнесса под уже принятую схему.
2. **Playwright UC-32 (2 теста: desktop + mobile)** — при первом прогоне `ui.sh`: Selenium 202/202
   прошёл, но в Playwright после создания организации строка не появлялась в реестре (при 500+
   организациях). Причина — гонка: React StrictMode шлёт два `GET /api/organizations`, и один
   устаревший ответ завершался после `POST` и перезаписывал список без новой организации.
   Исправлено в `frontend/src/pages/Organizations.tsx` (счётчик `loadSeq` игнорирует устаревшие
   ответы, после создания список обновляется локально). Проверка: UC-32 — 4/4 passed; полный
   Playwright — 98/98 passed; `ui.sh` перезапущен — PASS (84 с, Selenium взят из кэша Gradle 8/202,
   Playwright 98/98).
3. **Стресс, STRESS-02 (burst)** — при первом прогоне `stress.js` отправлено 140 из 160 событий
   (7 из 8 очередей): клиент, у которого в момент burst выпадал жребий offline (10 %), откладывал
   досылку и мог не успеть до конца сценария. В `tests/load/lib/runtime.js` проверка `burstDue`
   поднята перед offline-веткой (в момент восстановления связи клиент обязан дослать очередь).
   После исправления: отправлено 160/160, подтверждено 160, в хранилище 160, потерь/дублей 0;
   STRESS-01/03 — пройдены; `stress.sh` перезапущен — PASS (3 мин 05 с).

Сырой журнал попыток — `reports/test-runs/2026-12-23-kinds/summary.tsv` (там `ui FAIL → ui PASS`,
`stress FAIL → stress PASS`), итоговая сводка — `summary-final.tsv`; полный вывод `run-all` и
повторных запусков — `run-all.log`, `ui-rerun.log`, `stress-rerun.log`.

## Как проверить результат

Каждый вид описан в [TestTypes.md](TestTypes.md) (что входит, критерий, ручная проверка). Быстро:

```bash
# 1. Итоговая сводка прогона
cat reports/test-runs/2026-12-23-kinds/summary-final.tsv
# kind status seconds finished_utc log — 11 строк PASS (5.2.12 локально не запускался)

# 2. Перечитать логи конкретных видов
grep -E 'JUnit:|PASS|FAIL|threshold' reports/test-runs/2026-12-23-kinds/{db,functional,integration,ui}.log

# 3. Отчёты
open backend/build/reports/tests/test/index.html          # JUnit: все классы, 1078 тестов
open tests/e2e/playwright-report/index.html                # Playwright: 98 passed
open tests/e2e/walkthrough/index.html                      # 458 пошаговых снимков
cat tests/load/results/2026-12-23-kinds/nominal-protocol.md     # протокол 7.4.6
cat tests/load/results/2026-12-23-kinds/performance-protocol.md # 7.4.5
cat tests/load/results/2026-12-23-kinds/stress-protocol.md      # 7.4.7

# 4. Перезапустить один вид / один тест
./scripts/tests/db.sh
./scripts/tests/single.sh com.karavany.cycle.CaravanCycleTest
make e2e-uc UC="UC-7"
```

Конкретные числа для сверки:

- **БД:** `grep -c '|PASS|' reports/test-runs/2026-12-23-kinds/db-postgresql.log` = **48**;
  `db-mongodb.log` = **9**; `db-transactions.log` — `DB-03|PASS`; JUnit `DatabaseScriptsTest` —
  3 теста, 0 падений.
- **Функциональные:** в `functional.log` — `JUnit: классов 24, тестов 278, падений 0, ошибок 0,
  пропущено 0`. (Прежняя `make unit` — 30 классов / 314 тестов, включая SEC/CFG и др.)
- **Бизнес-цикл:** `JUnit: классов 1, тестов 2, падений 0`.
- **Интеграционное:** `JUnit: классов 16, тестов 537, падений 0, ошибок 0, пропущено 0`.
- **Безопасность:** `JUnit: классов 8, тестов 38`; `grep -c 'priority="1"' backend/build/reports/spotbugs/main.xml` → **0**;
  `npm audit --audit-level=high` → `found 0 vulnerabilities`.
- **Отказы:** `JUnit: классов 2, тестов 7`.
- **Конфигурация:** `JUnit: классов 2, тестов 11`.
- **Интерфейс:** JUnit `com.karavany.ui.*` — 8 классов, **202** теста, 0 падений; Playwright
  `artifacts/results.json` → `expected 98, unexpected 0, skipped 0, flaky 0`.
- **k6:** exit code 0 у всех трёх сценариев; `nominal-protocol.md` — «Все пороги сценария
  выполнены», 10 ВП, 25 рейсов, 35 событий, ошибки 0/195, доставка 90 мс; `performance-protocol.md`
  — ступени 3/5/8/10 ВП, ошибки 0 %, max отклик 15 мс; `stress-protocol.md` — STRESS-01/02/03
  пройдены, 160/160 burst, потерь 0, дублей 0, восстановление 0 с.

## Что осталось за рамками этого прогона

- **5.2.12 «Гелиос» и серверные части 5.2.9–5.2.11** — не запускались на этой машине (так и
  задумано): `tests/install/INSTALL-checklist.md`, `tests/security/SEC-ops-checklist.md`,
  `scripts/helios/README.md`, `tests/failure/README.md`.
- **Полные (не short) нагрузочные прогоны 5.2.5–5.2.7** — 40–80 мин каждый, запускаются вручную
  `LOAD_FULL=1 ./scripts/tests/{performance,load,stress}.sh`. Short-режим подтверждает механику,
  пороги и сверку, но не полный профиль 200/400 пользователей и 60-минутное плато (см.
  `tests/load/README.md`, `docs/LoadTestSmokeReport.md`).
- Ручные сценарии **REC-01…REC-06** (`tests/failure`), **ZAP/периметр**, физический Pip-Boy,
  Firefox/Opera, viewport 256×128 и ручной UAT — вне автоматизации; перечислены в [TestTypes.md](TestTypes.md).
