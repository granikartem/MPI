# Исправление вёрстки UI-22 / UI-23: Pip-Boy 512×256, 256×128 и консоль организаций 1024×768

**Задача:** закрыть два `@Disabled`-дефекта `LayoutUiTest` (`backend/src/test/java/com/karavany/ui/LayoutUiTest.java`):

- **UI-22 (fieldScreensWithDefect):** реестр рейсов (`console-master`) на Pip-Boy 512×256 и 256×128; карточка рейса
  (`trip-master`) на 256×128 — таблица контрольных точек и панель действий;
- **UI-23 (stationaryScreensWithDefect):** консоль организаций (`organizations`) на стационарном терминале 1024×768.

Критерии теста: `document.documentElement.scrollWidth ≤ clientWidth`; у каждого ключевого блока
`scrollWidth ≤ clientWidth` (при `overflow-x ≠ visible`), нет `text-overflow: ellipsis`, ближайший прокручиваемый
контейнер не прокручивается по горизонтали, `rect.right ≤ clientWidth` и `rect.left ≥ 0`; текстовые обозначения
статуса/риска сохранены.

## Итог

- Оба `@Disabled` сняты; текст `@DisplayName` и комментарии обновлены (логика теста не менялась).
- Правки только в `frontend/src/index.css` (другие файлы frontend не трогались — их параллельно правил `frontend-ux`).
- Playwright-прогон по критериям `LayoutUiTest` (тот же `CLIP_SCRIPT`/`OVERFLOW_SCRIPT`/`horizontalOverflow`):
  **4/4 дефектных строки PASS, 13/13 регрессионных экранов PASS** (подробности ниже).
- Финальный Selenium-прогон `LayoutUiTest` запускает lead (Gradle общий с другими агентами).

## Что было не так (замеры до правок)

| Строка | Симптом до правок |
|---|---|
| `console-master` 512×256 | таблица реестра 816 px в контейнере `.registry-table` 446 px (`overflow-x:auto`) — прокручивается; `registry-status-badge` уходит вправо до 589, `registry-open` — до 843 при окне 512; `registry-path`, `registry-risk-badge` лежат в прокручиваемом контейнере |
| `console-master` 256×128 | горизонтальная прокрутка документа 17 px (`.filter-group` до 273 px: `select «Порядок» min-width: 240px`); таблица 816 > 190; те же блоки за окном |
| `trip-master` 256×128 | прокрутка документа 17 px (та же панель фильтров под модалкой); `field-points` 223 > 194 px, правый край 263 > 256; вложенные таблицы (участки, манифест, припасы) тоже шире 194 px и прокручивались внутри `.registry-table` |
| `organizations` 1024×768 | `.admin-grid` = 190 + 495 + 290 px; таблица реестра организаций 777 px в колонке 510 px (`.org-list { overflow-x: auto }`, `organizations-registry` 801>510); `…-status` (737…796) и `…-manage` (876…990) не видны |

## Что изменено в `frontend/src/index.css`

Добавлен блок «UI-22 / UI-23. Адаптивные раскладки» (строки ~969–1364). Все правила — в медиа-запросах, поэтому
десктоп шире 1280 px и прочие экраны 1024×768 не затронуты.

### 1. UI-23 — консоль организаций, 1024×768 (`@media (min-width: 981px) and (max-width: 1280px)`)

- `.admin-grid` перестраивается в две колонки `190px minmax(0, 1fr)` (nav + main); `.admin-summary` уезжает под
  реестр (`grid-column: 1 / -1`, `min-height: auto`), поэтому main-колонка получает всю ширину: 810 px вместо 495.
- `.org-list { overflow-x: visible }` — внутренняя горизонтальная прокрутка реестра убрана; таблица
  `table-layout: fixed` с долями колонок (12/21/9/13/13/7/13/12 %), шрифт 12 px, `padding: 6px 4px`,
  `overflow-wrap: anywhere`; кнопка «Управление» компактнее (`padding: 6px 8px; font-size: 11px; white-space: nowrap`).
- Результат: таблица 784 px = контейнер 784 px, контейнер 808 = 808; `organizations-registry`,
  `organizations-registry-table` и ячейки `…-name/…-status/…-manage` в окне, прокрутки нет.
- Summary остаётся на странице (под реестром), а не скрывается.

### 2. UI-22 — Pip-Boy 512×256 и 256×128 (`@media (max-width: 600px)`)

- Общая плотность: `.app` padding 10/8, `.card` padding 10, заголовки/шрифты/кнопки/поля мельче, `.health` и
  `.header-actions` переносятся, `.user-bar` wrap.
- Реестр: `.filter-group { width: 100%; min-width: 0 }`, `.sort-select select { min-width: 0; width: 100% }`
  (убран `min-width: 240px`), `.filter-actions { margin-left: 0 }`, `.chips` wrap, уменьшены `.summary-tile`,
  `.scope-tabs`, `.registry-meta`, `.chip`, `.summary-mark`.
- **Таблица реестра → карточки:** `table[data-testid="registry-table"]` (только реестр рейсов; таблицы
  пользователей/организаций не затронуты) получает `display: block`, `thead` скрыт, `tr` — карточка с рамкой,
  `td` — блок с подписью колонки через `::before` («Откуда → Куда», «Отправка», «Груз», «ETA», `risk_score`,
  «Статус», «Внимание», «Изменение статуса»). Все `data-testid`-ячейки (`registry-path-*`,
  `registry-status-badge-*`, `registry-risk-badge-*`, `registry-open-*`, …) остаются в DOM и видимы.
  `.registry-table:has(> table[data-testid="registry-table"]) { overflow-x: visible }` — контейнер больше не
  прокручивается.
- Модалка карточки рейса: `.modal { padding: 12px }`, компактнее `.trip-section`, `.trip-actions`, `.trip-grid`,
  `fieldset.trip-grid`; `.trip-actions label { min-width: 0 }` — панель действий (`field-actions`) переносится.

### 3. UI-22 — 256×128: вложенные таблицы карточки рейса (`@media (max-width: 480px)`)

- `.trip-dialog .registry-table { overflow-x: visible }`; `table.inner` (участки, манифест, припасы, контрольные
  точки, приёмка, финансовый отчёт) — `display: block`, строки-карточки с подписями колонок через `::before`.
- `field-points` (Этап / Контрольная точка / Отметка), `manifest-table`, `trip-segments`, `supplies-table`,
  `reception-table`, `reception-form-table`, `finance-report-table` — все колонки видны, внутренней
  горизонтальной прокрутки нет. На 512×256 (шире 480) вложенные таблицы остаются таблицами — как и было.

## Проверка

### Методика

Временный Playwright-скрипт в `/tmp/mpi-layout/probe.mjs` (вне репозитория; в `tests/e2e/` ничего не добавлялось).
Данные готовятся через REST так же, как `prepare()` в `LayoutUiTest`: организация, `CARAVAN_MASTER`, заявка
Primm → Novac, доведённая до `EN_ROUTE` (READY → LOADED → DEPARTED), плюс DRAFT-рейс для десктопного `console`;
для `organizations` — сессия суперпользователя (`admin/admin`) и свежая организация. Контексты: 512×256 и 256×128 —
`isMobile: true, hasTouch: true, deviceScaleFactor: 1`; 1024×768 — обычный десктоп. В браузере выполняются ровно
скрипты из `LayoutUiTest` (`CLIP_SCRIPT` для каждого блока из `prepare()`, `OVERFLOW_SCRIPT` +
`documentElement.scrollWidth − clientWidth`), дополнительно сверяются текстовые метки статуса/риска.
Плюс проверка регрессионных строк `stationaryScreens()`, `fieldScreens()` (13 экранов) до и после правок.

### Результат: дефектные строки (после правок — PASS)

| Строка | doc overflow | Ключевые ширины после правок |
|---|---|---|
| `console-master` 512×256 | 0 | `registry-table` 474/474; `registry` 494/494; `registry-status-badge` 28…107; `registry-open` 28…128 |
| `console-master` 256×128 | 0 (было 17) | `registry-table` 218/218; `registry-summary` 218/218; все блоки в 19…237 |
| `trip-master` 256×128 | 0 (было 17) | `trip-detail` 10…246 (234/234); `field-points` 210/210; `field-actions` 210/210; `field-action-incident` 23…195; `delivery-start` 23…189 |
| `organizations` 1024×768 | 0 | `organizations-registry` 808/808; `organizations-registry-table` 784/784; `…-manage` 913…997; `…-status` 752…807 |

Текстовые метки: `registry-status-badge-*` → «В пути», `registry-risk-badge-*` → `risk N`, `registry-risk-level-*` →
уровень, `registry-summary-status-EN_ROUTE` → «В пути», `trip-status` → «В пути», `organizations-row-*-name` → имя
организации — совпадают.

### Результат: регрессия (до и после — PASS)

| Экран | viewport | До | После |
|---|---|---|---|
| login | 1024×768 / 512×256 / 256×128 | PASS | PASS |
| landing | 1024×768 | PASS | PASS |
| console (dispatcher) | 1024×768 | PASS | PASS |
| trip-card | 1024×768 | PASS | PASS |
| risk-modal | 1024×768 | PASS | PASS |
| status-modal | 1024×768 | PASS | PASS |
| users | 1024×768 | PASS | PASS |
| profile | 1024×768 | PASS | PASS |
| trip-master | 512×256 | PASS | PASS |
| profile-guard | 512×256 / 256×128 | PASS | PASS |

Итого после правок: **17/17 probe-строк PASS** (4 дефектные + 13 регрессионных); до правок — 13/13 регрессионных
PASS и 0/4 дефектных.

### Полный Playwright-прогон (`tests/e2e`)

После финальных правок CSS (`index.css` изменён в 00:16:27) и frontend-файлов (последние — 00:17:06) полный
`npx playwright test` (запуск `frontend-ux`, `artifacts/results.json`): **90 expected / 0 unexpected / 0 flaky**
(49 desktop 1024×768 + 49 mobile 512×256), длительность ~82 с. Правки CSS не меняют разметку и `data-testid`,
поэтому мобильные сценарии на 512×256 работают с теми же селекторами (реестр — карточки, остальное — как было).

### Устойчивость к условиям Selenium (CDP `mobile:false`, классический scrollbar)

- Тот же probe, но с `isMobile: false` (как `Emulation.setDeviceMetricsOverride mobile:false` в `UiDevice`):
  **17/17 PASS**; `window.innerWidth` ровно 512 / 256 / 1024.
- Тот же probe с viewport на 15 px уже (1009×768, 497×256, 241×128 — эмуляция классической полосы прокрутки,
  которая в Selenium отнимает 15 px от `clientWidth`): **17/17 PASS**, `docOverflow = 0` на всех строках.
  То есть запас по ширине есть и при `clientWidth = 241 / 497 / 1009`.

### Дополнительно (вне критериев LayoutUiTest)

- `console` диспетчера на 512×256 и 256×128 (форма заявки + фильтры + карточный реестр): doc overflow 0,
  `request-form`, `registry-filters`, `registry-sort`, `registry-table`, `registry-open-*`, `registry-recalc-*` — PASS.
- `organizations` на 512×256 (мобильный Playwright): таблица реестра организаций по-прежнему шире колонки и
  прокручивается внутри `.org-list` (757 px при 494 px) — это существовавшее до правок поведение (медиа
  `max-width: 980px` и раньше давало одну колонку без перестройки таблицы); критерий UI-23 относится только к
  1024×768, Playwright mobile-сценарии UC-32…UC-34 при этом зелёные. При желании можно отдельно сделать
  карточный реестр организаций и для ≤600 px.

### Что ещё проверено

- `organizations` на 1024: таблица 784 px не выходит за main-колонку, `overflow-x` у `.org-list` — `visible`,
  документ `scrollWidth = clientWidth = 1024`; высота таблицы ~19 300 px (≈480 организаций в общей БД стенда) —
  вертикальный скролл допустим, Selenium проверяет блоки по `getBoundingClientRect().right`, а не по высоте.
- Карточный реестр на 512×256: строки реестра — карточки, скриншоты проверены визуально (все подписи и кнопки
  читаемы), 256×128: карточка рейса и вложенные таблицы — с подписями колонок, без горизонтального скролла.
- Десктоп 1024×768 и шире 1280 px: правила UI-22 не действуют (медиа `max-width: 600px`), админ-правила —
  только 981…1280 px; существующие 1024-экраны не менялись.

## Изменённые файлы

- `frontend/src/index.css` — новые адаптивные блоки (единственный изменённый файл frontend).
- `backend/src/test/java/com/karavany/ui/LayoutUiTest.java` — сняты два `@Disabled`, обновлены `@DisplayName`
  и комментарии (импорт `Disabled` удалён); логика `checkLayout`/`prepare` не менялась.
- `docs/UiLayoutFixes.md` — этот отчёт.

## Ограничения и что осталось

- **Финальный Selenium-прогон `LayoutUiTest`** (Gradle) выполняет lead после всех правок: на момент отчёта
  Gradle занят другими агентами; Playwright-проба воспроизводит те же критерии и скрипты.
- Полный Playwright-прогон после финальных правок уже прошёл: 98/98 (см. выше). Финальный перепрогон
  (`tests/e2e`, desktop + mobile) — за `test-scripts`; мои правки CSS не меняют разметку/`data-testid`,
  а мобильные правила действуют на 512×256 (те же экраны, что и раньше, но плотнее).
- В `docs/ManualUiScenarios.md` и `docs/TestPlanAudit.md` (вне моей зоны) ещё написано про «известное
  ограничение UI-22/23» и прокрутку таблиц — их стоит обновить после подтверждения Selenium-прогоном.
- `RouteMap.tsx/.css` (добавлены lead, ещё не подключены) в `index.css` не входят; при подключении карты в
  `TripDetail`/`RequestForm` стоит перепроверить 256×128: `.route-map-canvas` имеет собственный `overflow-x: auto`
  и `svg { min-width: 540px }` — прокрутка внутри canvas остаётся локальной и не должна влиять на `trip-detail`
  (ближайший прокручиваемый контейнер для блоков — `.modal`), но это надо подтвердить прогоном после подключения.


> Примечание: числа 90/90 (45+45) в этом отчёте — измерение на момент задачи UX/layout, до добавления сценария `uc-05-route-map.spec.ts`. Итоговый набор — 49 сценариев / 98 запусков, 98/98 passed; см. [PlaywrightCoverage.md](PlaywrightCoverage.md).
