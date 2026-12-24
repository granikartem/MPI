# Скрипты быстрого запуска тестов

Единая точка входа для всех тестов ИС «Караваны» — корневой [`Makefile`](../Makefile) и
[`scripts/run-tests.sh`](../scripts/run-tests.sh). Скрипт сам переходит в корень репозитория
(запускать можно из любой директории), печатает понятные сообщения, ждёт готовности стенда,
возвращает ненулевой код при падении любого шага и не требует ручной подготовки окружения
сверх перечисленного в разделе «Требования».

Документ актуален на 22.12.2026; фактические результаты проверки — в разделе
[«Проверка скриптов на текущем стенде»](#проверка-скриптов-на-текущем-стенде).

## 1. Состав

| Файл | Назначение |
|---|---|
| [`Makefile`](../Makefile) | Тонкие цели-обёртки (`make fast`, `make e2e`…), `help` — цель по умолчанию |
| [`scripts/run-tests.sh`](../scripts/run-tests.sh) | Единая точка входа: `./scripts/run-tests.sh <команда>` |
| [`scripts/lib/common.sh`](../scripts/lib/common.sh) | Вывод, URL стенда, HTTP/health-проверки (bash 3.2-совместимо) |
| [`scripts/lib/stand.sh`](../scripts/lib/stand.sh) | `status` / `up` / `down`, автозапуск стенда для e2e |
| [`scripts/lib/backend.sh`](../scripts/lib/backend.sh) | Классификация тестовых классов, `unit` / `integration` / `backend-ui` / `backend` |
| [`scripts/lib/e2e.sh`](../scripts/lib/e2e.sh) | Playwright: зависимости, Chromium, прогон, walkthrough, отчёты, очистка |
| [`scripts/lib/load.sh`](../scripts/lib/load.sh) | Короткий k6-смоук: seed → k6 SHORT=1 → reconcile |
| [`scripts/lib/kinds.sh`](../scripts/lib/kinds.sh) | Команды `kind:db`, `kind:functional`, …: по одному запуску на вид тестирования |
| [`scripts/tests/`](../scripts/tests/README.md) | Отдельные скрипты по видам: `db.sh`, `functional.sh`, `business-cycle.sh`, `ui.sh`, `performance.sh`, `load.sh`, `stress.sh`, `integration.sh`, `security.sh`, `recovery.sh`, `configuration.sh`, `helios.sh`, `run-all.sh`, `single.sh` |
| `tests/e2e/` | Playwright-набор: 34 UC + карта + приёмка; 49 сценариев × desktop/mobile = 98 запусков |
| `tests/load/` | k6-сценарии и данные |
| `tests/db/` | SQL/JS-харнессы БД (DB-02…DB-59), используются `scripts/tests/db.sh` |

**Виды тестирования (TestPlan 5.2.1–5.2.12):** на каждый вид — свой скрипт в
[`scripts/tests/`](../scripts/tests/README.md) и цель `make test-*`. Что запускается, как проверить
результат и что не запускается локально (Гелиос) — [TestTypes.md](TestTypes.md); фактические
результаты последнего прогона — [TestRuns.md](TestRuns.md); **протоколы по шаблонам 7.4.1–7.4.12** —
[`docs/protocols/`](protocols/README.md) (генерирует `scripts/tests/protocols.sh`, вызывается
`run-all.sh`; отдельно — `make test-protocols`).

`tests/e2e/package.json`, `playwright.config.ts`, `specs/` и `support/` не менялись — скрипты
вызывают штатные `npx playwright test` и `npm ci`.

## 2. Быстрый старт

```bash
make help                # справка: цели, команды, переменные (то же — make без цели)
make status              # здоров ли стенд
make fast                # unit (~20 с) + e2e (~1,5–2 мин) — быстрый обязательный минимум
make e2e                 # только Playwright: 98 тестов
make report OPEN=1       # открыть HTML-отчёт Playwright; без OPEN=1 — показать все пути
```

Требования: `bash` (на macOS хватает системного 3.2), `curl`, Node.js 20+ и npm,
JDK 21 (для backend), Docker (для `integration`, `load-smoke` и автозапуска стенда),
Chromium ставится Playwright автоматически при отсутствии.

## 3. Цели Makefile и команды скрипта

| Make | Скрипт | Что делает | Ориентир |
|---|---|---|---|
| `help` | `help` | Справка по целям, командам, переменным. Цель по умолчанию | — |
| `status` | `status` | Frontend, `/api/health` через frontend, прямой backend, compose- и `mpi-*`-контейнеры. Код 0 — стенд готов к Playwright, 2 — не готов | ~1 с |
| `up` | `up` | Если `/api/health` уже `ok` — ничего не делает. Иначе `docker compose up -d --build` и ожидание health (`HEALTH_TIMEOUT`, по умолчанию 240 с) | минуты (сборка) |
| `down` | `down` | `docker compose down` сервисов этого compose-проекта; volumes сохраняются; хост-процессы и контейнеры других проектов не трогаются | секунды |
| `unit` | `unit` | Только модульные тесты backend: 30 классов, 314 тестов; integration/UI исключены | ~20 с |
| `integration` | `integration` | Интеграционные тесты (Testcontainers: PostgreSQL 16, MongoDB 7, WireMock). Нужен Docker | минуты |
| `backend-ui` | `backend-ui` | Только Selenium UI-тесты (`com.karavany.ui.*`); нужны Chromium и `frontend/node_modules` | минуты |
| `backend` | `backend` | Полный `./gradlew test`: unit + integration + UI | 10+ мин |
| `e2e` | `e2e` | Playwright: все 98 тестов; проверяет/поднимает стенд; после успеха собирает walkthrough и печатает пути отчётов | ~50 с – 1,5 мин |
| `e2e-desktop` | `e2e:desktop` | Playwright, только проект `desktop` (1024×768): 49 тестов | ~40–60 с |
| `e2e-mobile` | `e2e:mobile` | Playwright, только проект `mobile` (Pip-Boy 512×256, touch): 49 тестов | ~40–60 с |
| `e2e-uc` | `e2e:uc -- "UC-7"` | Playwright по подстроке/регулярке имени теста (`--grep`), оба проекта. `make e2e-uc UC="UC-7"` | ~10 с |
| `e2e-install` | `e2e:install` | `npm ci`, если нет `node_modules`; `npx playwright install chromium`, если нет браузера | зависит от сети |
| `walkthrough` | `walkthrough` | Собрать галерею шагов `tests/e2e/walkthrough/index.html` из снимков `ui.snap()` (после e2e) | ~1 с |
| `load-smoke` | `load-smoke [nominal\|performance\|stress]` | Короткий k6-смоук: seed (`SCALE=0.05`, 3 дня истории, новый `DATA_TAG`) + `SHORT=1` + сверка журнала событий | nominal ~3–5 мин |
| `fast` | `fast` | `unit` → `e2e` последовательно; при падении останавливается | ~1,5–2 мин |
| `full` | `full` | `backend` → `e2e` → `load-smoke` (полный набор, долго) | 15+ мин |
| `report` | `report [--open]` | Показать пути отчётов (Playwright HTML/JSON/traces, walkthrough, JUnit, JaCoCo, k6). `make report OPEN=1` или `--open` — открыть HTML Playwright | — |
| `clean-reports` | `clean-reports` | Удалить только сгенерированные отчёты/артефакты (см. раздел 10) | — |

Дополнительные псевдонимы в скрипте: `e2e-desktop`, `e2e-mobile`, `e2e-uc`, `e2e-install`,
`load:smoke`, `backend-unit`, `backend-integration`, `selenium`, `reports`, `clean`.

Отдельные виды тестирования (TestPlan 5.2.1–5.2.12): `kind:db`, `kind:functional`, `kind:business-cycle`,
`kind:ui`, `kind:performance`, `kind:load`, `kind:stress`, `kind:integration`, `kind:security`,
`kind:recovery`, `kind:configuration`, `kind:helios`, `kind:single <тест>`; из Makefile — `make test-db`,
`make test-functional`, …, `make test-all`, `make test-single TEST=...`. Полное описание —
[TestTypes.md](TestTypes.md).

Любые аргументы после команды скрипта передаются инструменту как есть:

```bash
./scripts/run-tests.sh e2e:uc "UC-7" --headed      # видимый браузер для отладки
./scripts/run-tests.sh e2e --project=desktop --grep "UC-3"
./scripts/run-tests.sh e2e --workers=4
./scripts/run-tests.sh unit --info                 # доп. аргументы Gradle
```

В Makefile для простых случаев есть `ARGS` (пробелы делят на аргументы):
`make unit ARGS="--info"`, `make e2e-uc UC="UC-7" ARGS="--headed"`,
`make e2e ARGS="--grep=UC-7"`. Для сложных значений (с пробелами) удобнее вызывать скрипт напрямую.

## 4. Backend: как выбираются тесты

`unit`, `integration` и `backend-ui` не полагаются на суффикс имени, а классифицируют все
`backend/src/test/java/**/*Test.java` по исходникам:

* **ui** — пакет `com.karavany.ui.*` (Selenium);
* **integration** — пакет `com.karavany.integration.*`, наследники `*IntegrationTestBase` /
  `IntegrationGapsTestBase` / `UiTestBase`, либо файл использует `SharedContainers`,
  `org.testcontainers`, `@SpringBootTest`, `@WebMvcTest`, `@DataJpaTest`, `@SpringJUnitConfig`,
  `@ContextConfiguration`, `SpringExtension`;
* **unit** — всё остальное.

Это важно: в «обычных» пакетах есть интеграционные классы **без** суффикса `IntegrationTest` —
`audit.AuditDegradationTest`, `common.PostgresOutageTest`, `cycle.CaravanCycleTest`,
`db.DatabaseScriptsTest` и четыре `security.*AccessTest`. Фильтр «`--tests com.karavany.security.*`»
захватил бы их (Docker, Testcontainers, минуты), поэтому скрипт передаёт Gradle явные
`--tests <FQCN>` только для классов выбранной группы. Состав групп пересчитывается при каждом
запуске, поэтому новые тесты подхватываются автоматически (если новый интеграционный класс не
наследует базу и не использует Spring/Testcontainers — добавьте ему маркер вроде `@SpringBootTest`
или перенесите в `com.karavany.integration`).

На 22.12.2026: **60** классов `*Test.java` = **29 unit** + **23 integration** + **8 ui**
(состав меняется по мере добавления тестов — скрипт пересчитывает его при каждом запуске;
новый `integration/DefectFixesIntegrationTest` от backend-fix попал в integration автоматически).
Проверить выбор: `VERBOSE=1 make unit` — печатает список классов и счётчики по группам.

Фактический прогон `unit`: **30 классов, 314 тестов, 0 падений, 0 ошибок, 0 пропусков**,
`BUILD SUCCESSFUL in 19s` (wall 20 с) при тёплом Gradle-демоне и кэше. После прогона скрипт
печатает сводку по JUnit XML и путь HTML-отчёта `backend/build/reports/tests/test/index.html`.

### JDK и Gradle

* **`JAVA_HOME`** — если задан и содержит `bin/java`, используется он. Иначе на macOS берётся
  `/usr/libexec/java_home -v 21`, затем проверяется `java` из `PATH`. Backend собирается toolchain 21.
  В текущем окружении: `JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home`.
* **`GRADLE_USER_HOME`** — если задан, используется он. Иначе `~/.gradle`, если туда можно писать;
  если нет (песочница агента) — `/tmp/gradle-home-backend-gaps`: скрипт сам создаст каталог и при
  возможности склонирует туда `~/.gradle/{caches,wrapper}` через APFS clone (`cp -cR`), чтобы кэш
  был тёплым. Путь запасного каталога можно переопределить `GRADLE_USER_HOME_FALLBACK`.
  В текущем окружении `~/.gradle` только для чтения, поэтому используется
  `GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps` (5,7 ГБ, клон `~/.gradle`).

Gradle-прогоны одного checkout'а не стоит запускать параллельно (блокировка проекта и конкуренция
за CPU/Testcontainers); в общем окружении — согласуйте окно. `integration` поднимает собственные
контейнеры Testcontainers на случайных портах и рабочий стенд не затрагивает.

## 5. Playwright E2E

Набор: 34 UC × 2 проекта = **98 тестов** (`desktop` 1024×768 и `mobile` Pip-Boy 512×256),
по 49 на проект. Один прогон — 458 пошаговых снимков, HTML-отчёт, JSON-результаты, трассы падений
и walkthrough-галерея.

Что делает `make e2e` (и `e2e:desktop` / `e2e:mobile` / `e2e:uc`):

1. **Стенд.** Проверяет `GET ${E2E_BASE_URL}/api/health` (по умолчанию `http://127.0.0.1:5173/api/health` —
   ровно то, что проверяет `tests/e2e/support/global-setup.ts`): нужны `status=ok`, `postgres=up`,
   `mongo=up`. Если health уже отвечает — **просто использует стенд** (docker compose не вызывается,
   в текущем окружении так и происходит). Если нет — при `E2E_BASE_URL` по умолчанию
   (`http://127.0.0.1:5173` или `http://localhost:5173`) вызывает `docker compose up -d --build`
   и ждёт health до `HEALTH_TIMEOUT` (240 с). Для нестандартного `E2E_BASE_URL` автозапуск не
   делается: считается, что стенд внешний. `E2E_NO_AUTOSTART=1` отключает автозапуск совсем.
2. **Зависимости.** Если нет `tests/e2e/node_modules` — выполняет `npm ci`. Браузер: определяет
   `chromium.executablePath()`; если браузера нет в стандартном кэше, но есть локальные
   `tests/e2e/node_modules/playwright-core/.local-browsers` (текущее окружение) — сам выставляет
   `PLAYWRIGHT_BROWSERS_PATH=0`. Если браузера нет нигде — `npx playwright install chromium`.
3. **Прогон:** `npx playwright test [--project=…] [--grep …]` из `tests/e2e`; список тестов и
   прогресс выводятся в консоль, `list`-репортёр включён в `playwright.config.ts`.
4. **Итог:** печатает сводку из `artifacts/results.json` (`expected/unexpected/skipped/flaky`,
   длительность), пути отчётов; при падении — код возврата Playwright, пути HTML-отчёта и трасс.
   После успешного полного `e2e` собирается `walkthrough/index.html` и печатаются пути отчётов.

Окружение Playwright (пробрасывается как есть):

| Переменная | По умолчанию | Назначение |
|---|---|---|
| `E2E_BASE_URL` | `http://127.0.0.1:5173` | Адрес web-клиента (Vite/nginx). `/api/health` идёт через его прокси |
| `E2E_WORKERS` | `2` | Число worker'ов Playwright (`--workers` не задаётся скриптом) |
| `E2E_ADMIN_LOGIN` / `E2E_ADMIN_PASSWORD` | `admin` / `admin` | Суперпользователь для подготовки организаций тестами |
| `E2E_PASSWORD` | `Passw0rd-e2e` | Пароль сотрудников, создаваемых тестами |
| `E2E_WALKTHROUGH_DIR` | `walkthrough` | Каталог пошаговых снимков и `index.html` (относительно `tests/e2e`) |
| `E2E_NO_AUTOSTART` | `0` | `1` — не вызывать `docker compose` из e2e |
| `PLAYWRIGHT_BROWSERS_PATH` | авто | Если не задан и браузеров нет в кэше, но есть локальные в `node_modules` — выставляется `0` |
| `HEALTH_TIMEOUT` | `240` | Ожидание `/api/health` после `docker compose up`, секунды |

Примеры:

```bash
make e2e                                   # все 90
make e2e E2E_WORKERS=4                     # быстрее на мощной машине
make e2e-desktop                           # только desktop
make e2e-mobile                            # только mobile
make e2e-uc UC="UC-7"                      # один UC (все тесты с «UC-7» в названии, оба проекта)
./scripts/run-tests.sh e2e:uc "UC-7" --headed   # отладка с видимым браузером
E2E_BASE_URL=http://localhost:5173 make e2e     # другой адрес клиента
E2E_NO_AUTOSTART=1 make e2e                # не поднимать compose, только проверить health
```

> **Не запускайте два Playwright-прогона одновременно** на одном checkout: у них общие
> `tests/e2e/artifacts/test-results` и `tests/e2e/playwright-report`, и старт второго прогона
> очищает артефакты первого — падения вида
> `ENOENT … .playwright-artifacts-*/traces/...` и перезаписанный `results.json`.
> Скрипт предупреждает, если видит другой процесс `playwright test` (`pgrep -fl`), но не блокирует
> запуск. Для параллельной работы используйте другой checkout/каталог вывода.

HTML-отчёт открывается так: `make report OPEN=1` (или `npm run report` в `tests/e2e`).
Подробности по набору, скриншотам и устройству — [`tests/e2e/README.md`](../tests/e2e/README.md).

## 6. Стенд: автозапуск, порты и текущее окружение

Штатный compose (`docker-compose.yml`) публикует порты: `5432` (PostgreSQL), `27017` (MongoDB),
`8089` (mock-intel), `8080` (backend), `5173` (frontend). На чистой машине:

```bash
make up        # docker compose up -d --build + ожидание health
make status
make e2e       # использует поднятый стенд
make down      # docker compose down (volumes сохраняются)
```

**Текущее окружение (22.12.2026, этот репозиторий):** стенд поднят **не через compose**, а на хосте:

| Компонент | Адрес | Как запущен |
|---|---|---|
| backend | `http://127.0.0.1:8080` | хост-процесс (Java jar), `/api/health` → `status=ok` |
| frontend | `http://127.0.0.1:5173` | хост-процесс (Vite dev server) |
| PostgreSQL 16 | `127.0.0.1:15432` | контейнер `mpi-e2e-postgres` |
| MongoDB 7 | `127.0.0.1:37017` | контейнер `mpi-e2e-mongo` |
| WireMock (mock-intel) | `127.0.0.1:8089` | контейнер `mpi-mock-intel-1` (compose-проект `mpi`) |

Порт **5432 занят чужим `my-postgres`** (есть и другие чужие контейнеры, например `n8n-n8n-1`),
поэтому `docker compose up -d --build` в этом окружении **упадёт на конфликте портов**.
Это не ошибка скриптов: `make e2e`/`make status` используют уже поднятый хост-стенд,
`make up` видит здоровый `/api/health` и ничего не делает (идемпотентность). Если стенд не
отвечает, а порты заняты — не останавливайте чужие контейнеры; поднимите стенд вручную
(как он поднят сейчас) либо освободите стандартные порты на чистой машине.

* `make up`: при конфликте портов печатает подсказку (`docker compose logs --tail=100 backend frontend`,
  `HEALTH_TIMEOUT`, ссылку на этот раздел) и возвращает ненулевой код.
* `make down` останавливает **только** сервисы compose-проекта текущего каталога и **не удаляет
  volumes** (вызывается `docker compose down` без `-v`). Хост-процессы backend/frontend и
  контейнеры `mpi-e2e-*` не затрагиваются. Внимание: в текущем окружении в compose-проект входит
  `mpi-mock-intel-1`, поэтому `make down` остановит и его (стенду он нужен) — без необходимости
  `make down` здесь не запускайте. `DRY_RUN=1 make down` показывает, что было бы остановлено.
* `make status` занимает ~1 с и ничего не меняет; код 0 — стенд готов к Playwright, 2 — не готов
  (с подсказкой, что делать). `DRY_RUN=1` поддерживают `up`, `down`, `load-smoke`.

## 7. Нагрузочный смоук (k6)

`make load-smoke` (по умолчанию `nominal`) запускает **короткий** режим сценариев из `tests/load`:

1. **seed** — `node data/seed.mjs --BASE_URL=… --SEED=20261213 --SCALE=0.05 --HISTORY_DAYS=3
   --DATA_TAG=<новый> --OUT=results/<rev>/manifest.json` (≈63 пользователя, 25 рейсов, 3 закрытых
   рейса; 1–2 с). По умолчанию `DATA_TAG` уникален на каждый запуск (`smoke<MMDDHHMMSS>`), чтобы
   повторный запуск не упирался в уже созданные логины; `RUN_TAG` тоже новый.
2. **k6** — `nominal.js` с `SHORT=1`, `SCALE=0.05`, `DATA_MANIFEST=./results/<rev>/manifest.json`,
   `REVISION=<rev>`; события пишутся в `results/<rev>/nominal-events.log`, протокол и сводка — туда же.
   По умолчанию используется Docker-образ `grafana/k6:latest`; `BASE_URL` из контейнера —
   `http://host.docker.internal:8080`. Если в `PATH` есть локальный `k6` (`LOAD_RUNNER=auto`) —
   используется он; `LOAD_RUNNER=docker|local` — принудительно.
3. **reconcile** — `node data/reconcile.mjs results/<rev>/nominal-events.log`: потери/дубликаты;
   ненулевой код сверки делает команду неуспешной. Рядом пишется `nominal-events-reconcile.json`.

Результаты по умолчанию: `tests/load/results/smoke-local/` (`LOAD_REVISION`). Скрипт **не** трогает
`tests/load/results/smoke-20261221/` (результаты отчёта `docs/LoadTestSmokeReport.md`) и
`tests/load/data/manifest-smoke.json`. Журнал `*-events.log` k6 при повторном запуске в тот же
`LOAD_REVISION` дописывается; `reconcile.mjs` разделяет пространства eventId (`SEED` + `RUN_TAG`),
поэтому старые и новые события не смешиваются. Для чистого каталога задайте новый `LOAD_REVISION`
или удалите `smoke-local` через `make clean-reports`.

```bash
make load-smoke                                       # nominal, ~3–5 мин
make load-smoke LOAD_SCRIPT=performance               # или: ./scripts/run-tests.sh load-smoke performance
make load-smoke LOAD_REVISION=smoke-run2              # отдельный каталог результатов
LOAD_TAG=my-smoke-1 LOAD_RUN_TAG=my-run-1 make load-smoke   # фиксированные теги (повторно не использовать)
DRY_RUN=1 make load-smoke                             # только показать команды
```

Переменные: `LOAD_SCRIPT` (`nominal|performance|stress`), `LOAD_REVISION` (`smoke-local`),
`LOAD_SCALE` (`0.05`), `LOAD_HISTORY_DAYS` (`3`), `LOAD_SEED` (`20261213`), `LOAD_TAG`, `LOAD_RUN_TAG`,
`LOAD_RUNNER` (`auto`), `K6_IMAGE` (`grafana/k6:latest`), `LOAD_K6_BASE_URL`
(`http://host.docker.internal:8080`), `LOAD_SEED_BASE_URL` (по умолчанию `BACKEND_URL`).

> Короткий режим — смоук сценариев, а **не** приёмочный нагрузочный прогон: 5 % масштаба и
> сокращённые длительности. Полный профиль 5.2.5–5.2.7 им не подтверждается — см.
> [`docs/LoadTestSmokeReport.md`](LoadTestSmokeReport.md) и [`tests/load/README.md`](../tests/load/README.md).
> Seed создаёт данные в рабочей БД (новая организация и пользователи) и не очищает их;
> запускайте только на тестовом стенде.

## 8. Переменные окружения (сводно)

| Переменная | По умолчанию | Где действует | Значение |
|---|---|---|---|
| `E2E_BASE_URL` | `http://127.0.0.1:5173` | e2e, status, load (хост) | Адрес web-клиента; `/api/health` через frontend |
| `E2E_WORKERS` | `2` | e2e | Worker'ы Playwright |
| `E2E_ADMIN_LOGIN`, `E2E_ADMIN_PASSWORD` | `admin`, `admin` | e2e | Суперпользователь для подготовки данных |
| `E2E_PASSWORD` | `Passw0rd-e2e` | e2e | Пароль создаваемых сотрудников |
| `E2E_WALKTHROUGH_DIR` | `walkthrough` | e2e, walkthrough, report, clean | Каталог снимков/галереи (от `tests/e2e`) |
| `E2E_NO_AUTOSTART` | `0` | e2e | `1` — не поднимать compose |
| `PLAYWRIGHT_BROWSERS_PATH` | авто (`0` при локальных браузерах) | e2e | Где искать/ставить браузеры |
| `HEALTH_TIMEOUT` | `240` | up, e2e | Ожидание `/api/health`, с |
| `HTTP_TIMEOUT` | `5` | status | Таймаут одной HTTP-проверки, с |
| `BACKEND_URL` | `http://<хост E2E_BASE_URL>:8080` | status, load | Прямой адрес backend |
| `JAVA_HOME` | авто: JDK 21 (`/usr/libexec/java_home -v 21`) | backend-команды | JDK 21 |
| `GRADLE_USER_HOME` | `~/.gradle` или `/tmp/gradle-home-backend-gaps` | backend-команды | Кэш Gradle |
| `GRADLE_USER_HOME_FALLBACK` | `/tmp/gradle-home-backend-gaps` | backend-команды | Запасной кэш, если `~/.gradle` не пишется |
| `VERBOSE` | `0` | unit, integration, backend-ui | `1` — печатать выбранные классы и счётчики групп |
| `REPORT_OPEN` | `0` | report | `1` — открыть HTML Playwright (то же — `report --open`) |
| `DRY_RUN` | `0` | up, down, load-smoke | `1` — только показать команды |
| `LOAD_SCRIPT` | `nominal` | load-smoke | `nominal`, `performance`, `stress` |
| `LOAD_REVISION` | `smoke-local` | load-smoke, report, clean | Каталог `tests/load/results/<rev>` |
| `LOAD_SCALE`, `LOAD_HISTORY_DAYS`, `LOAD_SEED` | `0.05`, `3`, `20261213` | load-smoke | Параметры seed/k6 |
| `LOAD_TAG`, `LOAD_RUN_TAG` | уникальные (`smoke<stamp>`, `run-<stamp>`) | load-smoke | `DATA_TAG` и `RUN_TAG` |
| `LOAD_RUNNER` | `auto` | load-smoke | `auto` (локальный k6, иначе docker), `docker`, `local` |
| `K6_IMAGE` | `grafana/k6:latest` | load-smoke | Образ k6 |
| `LOAD_K6_BASE_URL` | `http://host.docker.internal:8080` | load-smoke (docker) | `BASE_URL` для k6 из контейнера |
| `LOAD_SEED_BASE_URL` | `BACKEND_URL` | load-smoke | `BASE_URL` для seed.mjs (с хоста) |
| `NO_COLOR` | — | все | `1` — без ANSI-цветов |

Команды Makefile читают переменные из окружения как обычно: `E2E_WORKERS=4 make e2e`,
`make e2e E2E_WORKERS=4`, `make e2e-uc UC="UC-7"` (переменная `UC`), `make report OPEN=1`
(переменная `OPEN`), `make load-smoke LOAD_SCRIPT=stress`.

## 9. Типовые сценарии

| Ситуация | Команда |
|---|---|
| Проверить, жив ли стенд | `make status` |
| Быстрая проверка после правок | `make fast` (unit → e2e) |
| Только модульные тесты backend | `make unit` |
| Только Playwright | `make e2e` |
| Посмотреть отчёт e2e | `make report OPEN=1` |
| Один UC (например, UC-7) | `make e2e-uc UC="UC-7"` |
| Только мобильный/десктопный профиль | `make e2e-mobile` / `make e2e-desktop` |
| Отладка с видимым браузером | `./scripts/run-tests.sh e2e:uc "UC-7" --headed` |
| Перед PR, затронут backend | `make unit`; при изменении интеграции — `make integration` |
| Полный набор | `make full` |
| Нагрузочный смоук | `make load-smoke` |
| Очистить отчёты | `make clean-reports` |
| Другой адрес стенда | `E2E_BASE_URL=http://host:5173 make e2e` |

## 10. Отчёты и очистка

| Отчёт | Путь |
|---|---|
| Playwright HTML (шаги, снимки, трассы) | `tests/e2e/playwright-report/index.html` |
| Playwright JSON (статистика, результаты) | `tests/e2e/artifacts/results.json` |
| Playwright трассы/вложения упавших | `tests/e2e/artifacts/test-results/` |
| Walkthrough (галерея шагов) | `tests/e2e/walkthrough/index.html` |
| JUnit HTML backend | `backend/build/reports/tests/test/index.html` |
| JaCoCo | `backend/build/reports/jacoco/test/html/index.html` |
| k6-смоук | `tests/load/results/<LOAD_REVISION>/` (`*-protocol.md`, `*-summary.json`, `*-events.log`) |
| Отчёт о нагрузочном смоуке (ручной) | [`docs/LoadTestSmokeReport.md`](LoadTestSmokeReport.md) |

`make report` печатает все пути с отметкой, существуют ли файлы; `make report OPEN=1` открывает
HTML-отчёт Playwright (`open` на macOS, `xdg-open` на Linux).

`make clean-reports` удаляет **только** сгенерированные каталоги:
`tests/e2e/playwright-report`, `tests/e2e/artifacts`, `tests/e2e/walkthrough`,
`backend/build/reports/tests`, `backend/build/test-results`, `backend/build/reports/jacoco`,
`backend/build/ui-evidence`, `tests/load/results/${LOAD_REVISION:-smoke-local}`.
Не затрагиваются исходники, `node_modules`, БД, `backend/build/classes`, результаты других
нагрузочных прогонов (`tests/load/results/smoke-20261221/`) и `tests/load/data/manifest-smoke.json`.
После `clean-reports` отчёты появятся снова после следующего прогона (`make e2e`, `make unit`…).

## 11. Ограничения и предостережения

* **Два Playwright одновременно — нельзя** (см. раздел 5): общие `artifacts/test-results` и
  `playwright-report`; второй прогон очищает артефакты первого → `ENOENT`-падения. Скрипт
  предупреждает о другом процессе `playwright test`.
* **Два Gradle-прогона одновременно — нежелательно** на одном checkout: Gradle сериализует
  задачи проекта; в общем окружении согласуйте окно. `integration` поднимает свои контейнеры
  (Testcontainers) и не конфликтует с рабочим стендом по портам.
* **`docker compose up` в текущем окружении конфликтует по порту 5432** (занят `my-postgres`);
  используйте уже поднятый хост-стенд. Не останавливайте чужие контейнеры (`my-postgres`, `n8n-*`,
  `mpi-e2e-*`) и не запускайте `docker compose down` в общем окружении без необходимости.
* **`down` затрагивает compose-проект**: в текущем окружении это в том числе `mpi-mock-intel-1`,
  нужный стенду. Volumes не удаляются.
* **E2E создаёт данные** в рабочей БД (организации, пользователи, заявки, события) и не очищает их.
  Используйте только тестовый стенд. `load-smoke` тоже добавляет организацию/пользователей/рейсы.
* **Браузеры** — только Chromium (как в `playwright.config.ts`); Firefox/WebKit не запускаются.
* **Selenium UI-тесты** (`backend-ui`, `backend`, `full`) требуют Chrome и `frontend/node_modules`;
  часть из них может быть `@Disabled` по известным дефектам (см. `docs/UiUxFixes.md`,
  `docs/UiLayoutFixes.md`).
* **`load-smoke` — короткий режим** (`SHORT=1`, `SCALE=0.05`), не подтверждает полный профиль
  5.2.5–5.2.7; данные в БД остаются.
* Скрипты написаны под bash 3.2+ (macOS) и Linux; на Linux `JAVA_HOME` обычно задаёт CI
  (`actions/setup-java`), `/usr/libexec/java_home` там отсутствует.
* `tests/e2e/package.json`, `playwright.config.ts`, `specs/`, `support/`, `backend/**`, `frontend/**`
  и `docs/TestPlan.md` этими скриптами не изменялись.

## 12. Проверка скриптов на текущем стенде

Дата: 22.12.2026, ~00:10–00:35 MSK; стенд — хост-процессы backend :8080 и frontend :5173
(health `status=ok, postgres=up, mongo=up`), окружение — macOS (bash 3.2).
Во время прогонов Gradle работал у другого агента (`backend-fix`), поэтому времена e2e завышены.

| Проверка | Команда | Результат |
|---|---|---|
| Справка | `./scripts/run-tests.sh help`, `make help` | rc 0; вывод идентичен; работает из `/tmp` (cd в корень репо) |
| Стенд | `./scripts/run-tests.sh status` | rc 0: frontend HTTP 200, `/api/health` → `status=ok postgres=up mongo=up`, контейнеры показаны |
| Модульные | `./scripts/run-tests.sh unit` | rc 0: **30 классов, 314 тестов, 0 падений/ошибок/пропусков**, `BUILD SUCCESSFUL in 19s`, wall **20 с**; в `test-results` только 30 unit-классов |
| E2E (полный) | `./scripts/run-tests.sh e2e` | rc 0: **98 passed** (49 desktop + 49 mobile), 0 failed / 0 skipped, `expected 98 / unexpected 0 / flaky 0`, Playwright **90 с**, скрипт **1 мин 31 с**; walkthrough — 2 профиля, **458 снимков** (финальный прогон после сценария приёмки караван-мастером без кладовщика) |
| Один UC | `./scripts/run-tests.sh e2e:uc "UC-7" --reporter=line --output=/tmp/pw-uc7-out` | rc 0: **2 passed** (desktop + mobile) за **2,4 с**; полный `results.json` после проверки восстановлен из копии |
| Отчёты | `./scripts/run-tests.sh report` | rc 0; показаны пути Playwright HTML/JSON/traces, walkthrough, JUnit, JaCoCo, k6 smoke (`tests/load/results/smoke-local`) |
| Dry-run | `DRY_RUN=1 ./scripts/run-tests.sh up`, `down`, `load-smoke` | rc 0, команды показаны, стенд не тронут |
| Ошибки | `./scripts/run-tests.sh e2e:uc` (без аргумента), `... nope`, недоступный стенд + `E2E_NO_AUTOSTART=1` | rc 2 / 2 / 1 с понятными сообщениями |
| Очистка | `clean-reports` на изолированной копии каталогов (`/tmp/mpi-clean-test`) | rc 0: удалены ровно 8 перечисленных каталогов; `specs/`, `backend/build/classes`, `tests/load/results/smoke-20261221/` целы |
| Смоук k6 | `make load-smoke` (`LOAD_REVISION=smoke-local`) | rc 0 (повтор): seed 2 с (63 польз., 25 рейсов); k6 `nominal.js` SHORT=1 — **exit 0**, 3 мин 17 с, все пороги выполнены (0 ошибок, health ok), reconcile: потеряно 0 / дубликатов 0. Первый прогон — 99 из-за рестарта backend, см. ниже |

**Итоговый e2e-прогон** (00:24–00:26 MSK 23.12.2026, после сценария приёмки караван-мастером без кладовщика): `./scripts/run-tests.sh e2e` → **98 passed**
(49 desktop + 49 mobile), 0 failed / 0 skipped, `expected 98 / unexpected 0 / flaky 0`,
Playwright **90 с** (1.5m), скрипт **1 мин 31 с**; exit 0. После успеха собрана галерея
`walkthrough/index.html` (2 профиля, 458 снимков) и напечатаны пути отчётов; `results.json`
содержит 98 expected. Состав `tests/e2e/specs`: 35 `uc-*.spec.ts` + 3 helper-файла.

Перед прогоном `support/global-setup.ts` сбрасывает мок внешних сервисов `POST /__mock/reset`
(адрес — `E2E_MOCK_URL`, по умолчанию `http://127.0.0.1:8089`), чтобы ручные правки в пульте
не меняли ожидаемые `risk_score`; если мок недоступен — только предупреждение.

Первый прогон в 00:16–00:17 дал 83 passed / 7 failed: параллельно шёл чужой `playwright test`
(`zz-tmp-uiux.spec.ts`), который очистил общий `artifacts/test-results` — падения были `ENOENT`
в трассах (uc-12, uc-13, uc-14×2, uc-15, uc-18×2), не дефекты продукта. Скрипт вернул код 1 и
напечатал отчёты/трассы/подсказки; после освобождения окна и удаления временной спеки прогон
прошёл полностью. Этот случай и стал причиной предупреждения `warn_if_parallel_playwright`. 

**Смоук k6 — успешный повтор** (00:26:17–00:29:40 MSK; `LOAD_REVISION=smoke-local`,
`DATA_TAG=smoke1222002617`, `RUN_TAG=run-1222002617`). Seed за 2 с (387 запросов):
63 пользователя, 25 рейсов (READY 5, EN_ROUTE 20), 2 заявки подготовки, 3 исторических рейса.
k6 `nominal.js` (`SHORT=1`, `SCALE=0.05`, 10 VU, плато 2 мин) — **exit 0**, 3 мин 17 с,
`thresholdsFailed: []` («Все пороги сценария выполнены»): неожиданных ошибок **0/187** (0 %),
`health_degraded`=0, отклик стационарных операций max 30 мс, доставка событий max 30,1 с
(порог 60 с), 35 событий отправлено / принято / в хранилище (потерь 0, дублей 0).
Reconcile: `[aa1b7ec6] отправлено 35, подтверждено 35, в хранилище 35; потеряно 0,
повторно учтено 0` → rc 0, записан `nominal-events-reconcile.json`. Итог: `make load-smoke` rc 0.
Журнал k6 дописывается между запусками (так устроен harness): в `nominal-events.log` остался и
namespace `efeb515b` от первого, прерванного прогона (`отправлено 34, подтверждено 29,
отклонено 2, в хранилище 29; потеряно 0, дубликатов 0, не доставлено 3`) — reconcile разделяет
пространства eventId, по обоим потеряно 0 и дубликатов 0, поэтому сверка прошла.

Первый прогон (00:22:27–00:25:45) завершился k6 **exit 99**: во время него в ~00:25 backend был
перезапущен с новым jar (миграция V13, PID 11944) — 27×HTTP 401 (сессии сброшены), 14×обрыв
соединения, 2×409, `health_degraded`=2, доставка max 60 121 мс, ошибки 43/245 (17,55 %).
Обёртка и тогда отработала корректно: seed и k6 выполнены, `make` вернул ненулевой код
(`make: *** [load-smoke] Error 99`), протокол и сводка записаны, reconcile не запускался
(выполняется только при rc 0). Повтор после стабилизации backend (по согласованию с lead и
backend-fix) — зелёный (выше).

**Прочее.** `up`/`down` реально не запускались (стенд занят другими агентами; `up` — no-op при
здоровом health; `down` остановил бы `mpi-mock-intel-1`) — проверены `DRY_RUN=1` и логика.
`integration`, `backend-ui`, `backend`, `fast`, `full` не прогонялись целиком: Gradle-окно
занято `backend-fix`, а полный `backend`/`full` занимают 10+ минут. `e2e:desktop`/`e2e:mobile`
отдельно не запускались — полный `e2e` прошёл оба проекта; `e2e:uc` проверен на UC-7.
`unit` прогонялся один раз в 00:13 при тёплом Gradle-демоне; `integration`/`backend` не
запускались, поэтому цифры времени для них — оценка.

## 13. Связанные документы

* [`docs/TestTypes.md`](TestTypes.md) — **виды тестирования 5.2.1–5.2.12**: отдельные скрипты `scripts/tests/*.sh`, что входит и как проверить результат.
* [`docs/TestRuns.md`](TestRuns.md) — фактические результаты последнего полного прогона по видам (23.12.2026) и разбор найденных проблем.
* [`scripts/tests/README.md`](../scripts/tests/README.md) — краткая инструкция по скриптам видов, переменным и артефактам.
* [`tests/e2e/README.md`](../tests/e2e/README.md) — устройство Playwright-набора, команды npm, отчёты.
* [`docs/ManualUiScenarios.md`](ManualUiScenarios.md) — как прогнать каждый UC руками.
* [`docs/PlaywrightCoverage.md`](PlaywrightCoverage.md) — матрица покрытия UC → сценарии.
* [`docs/LoadTestSmokeReport.md`](LoadTestSmokeReport.md) — отчёт о коротком k6-прогоне и его ограничения.
* [`tests/load/README.md`](../tests/load/README.md) — нагрузочные сценарии, профиль, seed/reconcile.
* [`docs/TestPlan.md`](TestPlan.md) — план тестирования (не изменялся).
* [`docs/TestPlanReview.md`](TestPlanReview.md) — отчёт о закрытии пробелов TestPlan.
