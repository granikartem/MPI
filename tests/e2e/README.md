# Playwright UI-сценарии ИС «Караваны»

Сквозные сценарии для **всех 34 прецедентов (UC-1…UC-34)** через настоящий интерфейс:
на стационарном терминале диспетчера (**desktop**, 1024×768) и на полевом Pip-Boy
(**mobile**, 512×256, сенсорный ввод, DPR 1). Один и тот же тест запускается в обоих
проектах — так видно, что прецедент выполняется и на ПК, и на мобильном интерфейсе.

Каждый шаг сценария сохраняет снимок экрана: сценарий можно **прогнать и посмотреть,
как пользоваться UI** — в HTML-отчёте Playwright или в галерее `walkthrough/index.html`.

- Как прогнать вручную (пошагово, для человека): [docs/ManualUiScenarios.md](../../docs/ManualUiScenarios.md)
- Матрица покрытия UC → тесты → статусы: [docs/PlaywrightCoverage.md](../../docs/PlaywrightCoverage.md)
- Отчёт о выполнении исходного TestPlan и закрытии пробелов: [docs/TestPlanReview.md](../../docs/TestPlanReview.md)

## Как это соотносится с Selenium-тестами

Selenium и Playwright — инструменты одного класса (автоматизация браузерного UI), но в проекте это
**два разных слоя проверок 5.2.4**, а не дубликаты:

| | Selenium (`backend/src/test/java/com/karavany/ui/*UiTest`) | Playwright (`tests/e2e`) |
| --- | --- | --- |
| Задача | Пункты чек-листа `UI-NN`: валидация и подсказки, негативные значения, состояния экранов, сетевые профили, вёрстка | Сквозной основной путь каждого UC-1…UC-34 на двух профилях + наглядный walkthrough |
| Стек | Java 21, JUnit 5, Spring Boot Test + Testcontainers, Selenium WebDriver, Gradle | TypeScript, Node.js, `@playwright/test`, запуск по уже поднятому стенду |
| Профили | Chrome/Firefox; 1024×768, 512×256, 256×128; online/limited/offline | Chromium: `desktop` 1024×768 и `mobile` 512×256 touch |
| Артефакты | Gradle-отчёт, `build/ui-evidence` при сбое | HTML-отчёт, 446 пошаговых снимков, walkthrough, trace |
| Место в TestPlan | 5.2.4, протокол 7.4.4 (Selenium) | дополнительный UI-слой, вне протоколов плана |

Playwright не заменяет граничные и негативные ветви Selenium, а Selenium не даёт пошагового
представления по всем UC. Playwright — дополнительный слой UI-прогона, добавленный сверх исходного
[TestPlan.md](../../docs/TestPlan.md) (сам план не изменялся); его результаты не входят в протоколы 7.4.4–7.4.12.

## Требования

- Node.js 20+ и npm;
- Docker Desktop / Docker Engine (для тестового контура из `docker-compose.yml`);
- Chromium для Playwright (ставится командой `npx playwright install chromium`, ~150 МБ).

## Быстрый старт

```bash
# 1. Из корня репозитория поднять тестовый контур и дождаться готовности
docker compose up -d --build
curl -s http://127.0.0.1:8080/api/health   # "status":"ok", postgres/mongo = "up"

# 2. Установить зависимости и браузер
cd tests/e2e
npm ci
npx playwright install chromium

# 3. Прогнать все сценарии (34 UC × 2 профиля) и открыть отчёт
npm test
npm run report          # HTML-отчёт: шаги, снимки, трассировки упавших тестов

# 4. Собрать навигационную галерею шагов и матрицу покрытия
npm run walkthrough     # → walkthrough/index.html
npm run coverage        # → docs/PlaywrightCoverage.md
```

> В этом рабочем окружении браузеры Playwright установлены в `tests/e2e/node_modules`
> (`PLAYWRIGHT_BROWSERS_PATH=0`), поэтому запуск без переменной тоже работает — браузер
> берётся из локального каталога. В обычном окружении достаточно `npx playwright install chromium`.

## Команды

| Команда | Что делает |
|---|---|
| `npm test` | Все сценарии в проектах `desktop` и `mobile` (2 worker по умолчанию) |
| `npm run test:desktop` | Только ПК-терминал 1024×768 |
| `npm run test:mobile` | Только Pip-Boy 512×256 (touch, DPR 1) |
| `npm run test:uc -- "UC-7 ·"` | Один прецедент по подстроке имени теста (grep) |
| `npm run test:headed` | Показать браузер (отладка) |
| `npm run test:ui` | Playwright UI Mode (выбор тестов, просмотр шагов) |
| `npm run report` | Открыть HTML-отчёт `playwright-report/index.html` |
| `npm run walkthrough` | Собрать `walkthrough/index.html` — галерею шагов по UC |
| `npm run coverage` | Пересобрать `docs/PlaywrightCoverage.md` из `artifacts/results.json` |
| `npm run typecheck` | Проверка типов TypeScript (`tsc --noEmit`) |
| `npm run install:browser` | Установить Chromium для Playwright |

Переменные окружения:

| Переменная | По умолчанию | Назначение |
|---|---|---|
| `E2E_BASE_URL` | `http://127.0.0.1:5173` | Адрес web-клиента (Vite/nginx) |
| `E2E_WORKERS` | `2` | Число параллельных worker'ов |
| `E2E_WALKTHROUGH_DIR` | `walkthrough` | Каталог пошаговых снимков |
| `E2E_ADMIN_LOGIN` / `E2E_ADMIN_PASSWORD` | `admin` / `admin` | Суперпользователь для подготовки организаций |
| `E2E_PASSWORD` | `Passw0rd-e2e` | Пароль сотрудников, создаваемых тестом |
| `PLAYWRIGHT_BROWSERS_PATH` | по умолчанию Playwright | `0` — браузеры в `node_modules` (локальный режим) |

Примеры:

```bash
npm run test:uc -- "UC-7 ·"                 # все тесты UC-7 в двух проектах
npx playwright test --project=mobile --grep "UC-14 ·"
npx playwright test specs/uc-21-finance.spec.ts --project=desktop --headed
E2E_WORKERS=1 npm test                       # последовательно, легче для слабой машины
E2E_BASE_URL=http://localhost:5173 npm test  # другой адрес клиента
```

## Что происходит при прогоне

1. `globalSetup` (`support/global-setup.ts`) проверяет `GET /api/health` (`status: ok`,
   PostgreSQL и MongoDB `up`) и вход суперпользователя `admin/admin`. Если стенд не поднят —
   тест сразу падает с инструкцией, а не 68 таймаутов.
2. Каждый тест получает **свою организацию** (`org`), созданную через REST суперпользователем:
   диспетчер, кладовщик, караван-мастер, охранник, медик, второй охранник. Логины уникальны
   (`e2e.<токен>.<роль>`), пароль — `E2E_PASSWORD`.
3. Исходные данные рейса готовятся через публичный REST API (`seed`: заявка, команда,
   манифест, припасы, статусы, события, доставка, приёмка, ставки). **Проверяемое действие
   выполняется через интерфейс** — кликами и вводом по `data-testid`.
4. Каждый существенный шаг вызывает `ui.snap('подпись')`: снимок попадает в HTML-отчёт
   (вложение шага) и в `walkthrough/<project>/<сценарий>/NN-подпись.png`.
5. Данные после прогона не удаляются (отдельного API удаления организаций нет) — это
   безопасно: имена и логины уникальны на каждый тест. Сбросить стенд в исходное состояние:
   `docker compose down -v` из корня репозитория (удаляет тома PostgreSQL/MongoDB).

## Структура

```
tests/e2e/
├── playwright.config.ts        # проекты desktop (1024×768) и mobile (512×256, touch)
├── package.json                # скрипты запуска
├── support/
│   ├── api.ts                  # REST-клиент, константы, создание тестовой организации
│   ├── seed.ts                 # Seed: подготовка рейса через REST (команда, манифест, события…)
│   ├── ui.ts                   # Ui: вход через форму, открытие карточки, пошаговые снимки
│   ├── fixtures.ts             # test/expect + фикстуры admin, org, seed, ui
│   └── global-setup.ts         # проверка стенда и admin/admin до прогона
├── specs/
│   ├── uc-01-create-request.spec.ts
│   ├── …
│   └── uc-34-subscription.spec.ts
├── scripts/
│   ├── build-walkthrough.mjs   # галерея walkthrough/index.html
│   └── build-coverage.mjs      # docs/PlaywrightCoverage.md из artifacts/results.json
├── walkthrough/                # генерируется: пошаговые снимки + index.html
├── playwright-report/          # генерируется: HTML-отчёт Playwright
└── artifacts/                  # генерируется: results.json, трассировки, error-context
```

## Как читать сценарий и «посмотреть UI»

- **HTML-отчёт**: `npm run report`. У каждого теста видны шаги, вложения-снимки (подписаны
  по-русски: «01 · Реестр рейсов»), ошибки и trace. Удобно открыть один UC и листать шаги.
- **Галерея**: `npm run walkthrough` → откройте `walkthrough/index.html` в браузере.
  Сценарии сгруппированы по проектам (`desktop` / `mobile`) и UC; на клик — крупный снимок.
- **Отдельный шаг**: `walkthrough/desktop/uc-03-registry__…/02-….png`.
- **Трассировка упавшего теста**: `npx playwright show-trace artifacts/test-results/<…>/trace.zip`.
- **Живой показ**: `npm run test:headed -- --grep "UC-1 ·"` или `npm run test:ui`.

## Как написать новый сценарий

```ts
import { test, expect } from '../support/fixtures'
import { TEMPLATE_PRIMM_NOVAC } from '../support/api'

test('UC-1 · Создать заявку на перевозку по шаблону', async ({ seed, ui }) => {
  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  await ui.page.getByTestId('request-form-cargo-description').fill('Ящики с консервами')
  await ui.page.getByTestId('request-form-cargo-value').fill('750')
  await ui.snap('Заполнили форму новой заявки')

  await ui.page.getByTestId('request-form-submit').click()
  await expect(ui.page.getByTestId('trip-status')).toHaveText('Черновик')
  await ui.snap('Заявка создана — открыта её карточка')
})
```

Правила (те же, что в TestPlan 5.2.4):

- **Только `data-testid`** — `page.getByTestId(...)`. Текст проверяется в `expect(...)`,
  но не используется как локатор. Нет подходящего testid — добавьте атрибут в `frontend/src`.
- **Свои данные**: `org`/`seed` создают уникальную организацию на тест; не используйте
  `admin/admin` в UI и общие данные, не полагайтесь на порядок тестов.
- **Подготовка — через `seed`**, проверяемое действие — через UI. Не подменяйте действие
  прецедента вызовом API.
- **Ожидания — через `expect(...)`** (авто-ожидание Playwright), без `waitForTimeout`.
- **Шаги — `await ui.snap('подпись')`** после действий, меняющих экран.
- **Дефект продукта**: не ослабляйте ожидание. Пишите тест по спецификации, помечайте
  `test.fixme(true, 'Дефект: …')` и сообщайте в [отчёт о пробелах](../../docs/TestPlanReview.md).
- **Заголовок** начинается с `UC-N · …`; файл — `specs/uc-NN-<тема>.spec.ts`.

## Полезные особенности стенда и известные ограничения

- **Wasteland Intel — статическая заглушка** `mock-integrations/mappings/threats.json`:
  `asOf` = 2287-10-21 (дата в будущем относительно системных часов стенда), поэтому
  оценка риска приходит со статусом `OK` и без пометки «Данные об угрозах устарели».
  Для Primm → Novac с ценностью 1000 крышек score = 52 («Средний риск: охрана ≥4…»).
  Ветка `STALE` в Playwright-сценариях не воспроизводится (для неё нужна правка заглушки);
  она покрыта интеграционными тестами бэкенда. Это штатное поведение стенда, не дефект.
- **Тарифы NCR** (`mock-integrations/mappings/ncr-tolls.json`): MOJAVE_OUTPOST — 80 CAPS,
  CAMP_SEARCHLIGHT — 120 CAPS, HOOVER_DAM — 240 CAPS.
- **Pip-Boy 512×256**: часть таблиц шире экрана (известное ограничение из
  `docs/TestPlanAudit.md`); Playwright прокручивает элемент в зону видимости, поэтому
  функциональные проверки на мобильном профиле выполняются. В `walkthrough/mobile` видно,
  как экран выглядит фактически.
- **Ручной переход `READY → EN_ROUTE` через окно статуса** не создаёт событие `DEPARTED`
  (дефект № 1 из `docs/TestPlanAudit.md`), поэтому сквозные сценарии используют кнопки
  «Отметить загрузку» / «Отметить выход» — как и ручная инструкция.
- **Данные не чистятся автоматически**; полный сброс — `docker compose down -v`.
- **Тесты не меняют глобальные заглушки WireMock** — они стабильны и безопасны при
  параллельном запуске.
- Профиль `mobile` — эмуляция Pip-Boy (viewport 512×256, touch, DPR 1), как в TestPlan 8.1;
  реальное железо Pip-Boy не проверяется.
