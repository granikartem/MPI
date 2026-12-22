# ИС «Караваны»

Информационная система управления караванными перевозками в сеттинге Fallout: New Vegas. Учебный проект в рамках дисциплины МПИ.

## Структура репозитория

```
docs/             — проектная документация (Vision, SRS, SDP, UseCases, BusinessCase, RiskList, Glossary)
  diagrams/       — диаграммы (PlantUML-исходники + отрендеренные PNG)
    sad/          — диаграммы для SAD (23 шт., индекс — docs/SAD_Diagrams.md)
  mockups/        — HTML-макеты и скриншоты интерфейсов
  scripts/        — служебные скрипты (рендер диаграмм и графиков)
  tools/          — внешние инструменты (plantuml.jar)
backend/          — серверная часть (Java 21, Spring Boot, PostgreSQL + MongoDB)
frontend/         — веб-клиент (React 18 + Vite + TypeScript)
mock-integrations/— WireMock-заглушка внешней системы Wasteland Intel
docker-compose.yml
```

Подробный план реализации и статус — [docs/ImplementationPlan.md](docs/ImplementationPlan.md).

## Запуск

Требуется Docker + Docker Compose. Поднимает всё (PostgreSQL 16, MongoDB 7, backend, frontend, mock Wasteland Intel):

```bash
docker compose up -d --build
```

Затем открыть **http://localhost:5173**:
- «Открыть терминал диспетчера» — UC-1/UC-2/UC-3/UC-7.
- «Открыть консоль организаций» — UC-32.

| Сервис | Порт | Назначение |
|--------|------|-----------|
| frontend | 5173 | веб-клиент диспетчера |
| backend | 8080 | REST API |
| postgres | 5432 | оперативные данные (заявки, маршруты, организации, пользователи) |
| mongo | 27017 | снимки оценки риска, audit-события |
| mock-intel | 8089 | заглушка Wasteland Intel (`GET /threats`) |

### Реализовано

Прецеденты **UC-1 (создание заявки)** и **UC-7 (расчёт risk_score)** — см. [docs/ImplementationPlan.md](docs/ImplementationPlan.md).
Прецедент **UC-32 (создать организацию)** — см. [docs/UC-32.md](docs/UC-32.md).
Прецедент **UC-2 (управлять статусами заявки)** — см. [docs/UC-2.md](docs/UC-2.md).
Прецедент **UC-3 (просмотреть реестр рейсов)** — см. [docs/UC-3.md](docs/UC-3.md).

Ключевые эндпоинты:

| Метод | Путь | Назначение |
|-------|------|-----------|
| GET | `/api/health` | доступность PostgreSQL и MongoDB |
| GET | `/api/routes` | шаблоны маршрутов |
| GET | `/api/checkpoints` | контрольные точки (для ручного маршрута) |
| GET/POST | `/api/requests` | реестр / создание заявки (шаблон или ручной маршрут) |
| GET | `/api/requests/registry` | реестр рейсов, в архивном срезе параметр `query` ищет по номеру, маршруту, пунктам, грузу и дате (UC-3/4) |
| GET | `/api/requests/{id}` | карточка рейса с участками маршрута, временем отправки и ETA (UC-4/5/6) |
| PUT | `/api/requests/{id}/route` | выбрать шаблон или сохранить связный ручной маршрут, пересчитать ETA и риск (UC-5/6) |
| PUT | `/api/requests/{id}/cargo-value` | сохранить целую ценность груза в крышках и пересчитать риск (UC-12) |
| POST | `/api/requests/{id}/risk-score` | пересчитать risk_score |
| GET | `/api/requests/{id}/risk` | снимок оценки риска с разбивкой по участкам |
| DELETE | `/api/requests/{id}/risk` | сбросить оценку риска |
| GET | `/api/requests/{id}/status` | текущий статус заявки и доступные переходы (UC-2) |
| POST | `/api/requests/{id}/status` | перевод заявки в новый статус (UC-2) |
| GET | `/api/requests/{id}/status-history` | история изменений статуса (FR-3) |
| GET | `/api/requests/{id}/preparation` | команда, рекомендация, манифест, припасы и подтверждение доставки (UC-8–11, UC-13/14) |
| GET | `/api/requests/{id}/staff` | сотрудники организации и занятость относительно данного рейса (UC-10) |
| GET | `/api/staff` | сотрудники организации и текущая занятость (UC-10) |
| PUT | `/api/requests/{id}/team` | назначения ключевых ролей и дополнительной охраны (UC-9) |
| PUT | `/api/requests/{id}/manifest` | позиции груза с количеством, упаковкой и пломбами (UC-11) |
| POST | `/api/requests/{id}/supplies/receipts` | приход припасов на склад организации (UC-13) |
| PUT | `/api/requests/{id}/supplies` | резерв припасов под рейс с проверкой остатка (UC-13) |
| POST | `/api/requests/{id}/delivery` | принять событие доставки и перевести рейс в Delivered (UC-14) |
| GET/POST | `/api/organizations` | реестр / создание организации с опциональным первым диспетчером |

### Подготовка и доставка рейса

В терминале диспетчер открывает «Карточку рейса», выбирает маршрут, проверяет ETA и рекомендацию, назначает команду. Для выпуска нужны караван-мастер, капитан охраны, манифест и резерв припасов. При критическом риске также нужен полевой медик. Кладовщик заполняет манифест и резервирует запасы в своей организации.

Назначенный караван-мастер переводит рейс в «В пути» и подтверждает доставку из карточки. При обрыве связи открытый терминал сохраняет событие в локальной очереди и отправляет его после восстановления связи. Повтор с тем же `eventId` возвращает сохранённое подтверждение.

ETA рассчитывается при 4 км/ч. Wasteland Intel сообщает уровни угроз, поэтому расчёт времени отображается без поправки на задержки. Для заявок, у которых хранится только дата, расчёт прибытия использует местное время отправления 00:00.

## Быстрый запуск тестов

Все тесты запускаются из корня репозитория через `Makefile` и `scripts/run-tests.sh` (скрипт сам
переходит в корень репозитория и возвращает ненулевой код при падении):

```bash
make help                    # список целей, команд и переменных
make status                  # здоров ли стенд: /api/health, frontend, контейнеры
make unit                    # быстрые модульные тесты backend: 29 классов, 312 тестов, ~20 с
make e2e                     # Playwright: 34 UC × desktop/mobile = 96 тестов (~83 с)
make e2e-uc UC="UC-7"        # один UC в обоих профилях; make e2e-desktop / e2e-mobile — по профилям
make fast                    # unit + e2e — быстрый обязательный минимум
make load-smoke              # короткий k6-смоук (SHORT=1, SCALE=0.05; ~3–5 мин)
make report OPEN=1           # открыть HTML-отчёт Playwright (+ пути остальных отчётов)
```

`make e2e` сам проверяет стенд: если `/api/health` уже отвечает — использует его, иначе поднимает
`docker compose` (в текущем окружении compose конфликтует по порту 5432 — используется уже
поднятый стенд). `npm ci` и Chromium ставятся автоматически при отсутствии. Полное описание целей,
переменных (`E2E_BASE_URL`, `E2E_WORKERS`, `JAVA_HOME`, `GRADLE_USER_HOME`, …), типовых сценариев
и ограничений — [docs/TestScripts.md](docs/TestScripts.md).

## Playwright UI-сценарии: прогнать и посмотреть, как пользоваться интерфейсом

В `tests/e2e/` — сквозные Playwright-сценарии для всех 34 прецедентов (UC-1…UC-34): каждый
выполняется на ПК-терминале (1024×768) и на мобильном Pip-Boy (512×256, сенсорный ввод).
Каждый шаг сохраняет снимок экрана, поэтому прогон — это ещё и наглядная инструкция по UI.

```bash
docker compose up -d --build          # тестовый контур; дождаться /api/health -> "ok"
cd tests/e2e
npm ci
npx playwright install chromium
npm test                              # все UC × desktop + mobile
npm run report                        # HTML-отчёт с пошаговыми снимками
npm run walkthrough                   # галерея walkthrough/index.html
```

- Инструкция по запуску и устройству набора — [tests/e2e/README.md](tests/e2e/README.md)
- Как прогнать каждый сценарий руками (ПК и мобильный UI) — [docs/ManualUiScenarios.md](docs/ManualUiScenarios.md)
- Матрица покрытия UC → сценарии → статусы — [docs/PlaywrightCoverage.md](docs/PlaywrightCoverage.md)
- Отчёт о выполнении исходного TestPlan и закрытии пробелов — [docs/TestPlanReview.md](docs/TestPlanReview.md)

## Доработки 22.12.2026: UX, моки, карта маршрутов, скрипты

- **UX/UI** — исправлены UX-дефекты из аудита: вход с `/login` ведёт в интерфейс роли, у карточки рейса есть URL `?trip=<id>` (F5 сохраняет), placeholder-подсказки, числовые поля сохраняют «0»/«0.5», понятные сообщения для ставки/пароля, offline-ошибки вместо «данных нет», вёрстка Pip-Boy 512×256/256×128 и консоли организаций 1024×768. Подробности: [docs/UiUxFixes.md](docs/UiUxFixes.md), [docs/UiLayoutFixes.md](docs/UiLayoutFixes.md), [docs/DefectFixes.md](docs/DefectFixes.md).
- **Карта маршрутов** — 21 контрольная точка (с координатами для SVG-карты) и 18 шаблонов маршрутов; интерактивная карта в форме заявки и карточке рейса (`RouteMap`). Ручной участок, отсутствующий в сети шаблонов, карта прокладывает по графу через промежуточные города (например, `Primm → Black Mountain` — через Red Rock Canyon и Hidden Valley, 115 км) и предлагает «Разбить по сети». Миграции V12/V13.
- **Моки Wasteland Intel и NCR** — Node-сервис с веб-пультом на http://localhost:8089/ : ручной ввод уровней угроз/тарифов, случайный режим с настраиваемой скоростью, пресеты, 503/задержки. См. [docs/MockServices.md](docs/MockServices.md), [mock-integrations/README.md](mock-integrations/README.md).
- **Запуск тестов** — `make help` / `scripts/run-tests.sh` (см. «Быстрый запуск тестов» выше и [docs/TestScripts.md](docs/TestScripts.md)).

## Документация

Точка входа — [docs/Vision.md](docs/Vision.md) (концепция) и [docs/SRS.md](docs/SRS.md) (требования). Архитектурно значимые прецеденты с диаграммами и макетами — [docs/CoreUseCases.md](docs/CoreUseCases.md).
Диаграммы к документу описания архитектуры (SAD) — [docs/SAD_Diagrams.md](docs/SAD_Diagrams.md).
План тестирования — [docs/TestPlan.md](docs/TestPlan.md) (исходный, не изменялся); аудит — [docs/TestPlanAudit.md](docs/TestPlanAudit.md), отчёт о закрытии пробелов — [docs/TestPlanReview.md](docs/TestPlanReview.md).

## Генерация диаграмм из PUML

Требования: установленная Java (JRE/JDK 11+).

Рендер диаграмм из `docs/diagrams/usecases/` в `docs/diagrams/out/`:

```bash
cd docs
python scripts/render_puml.py --jar tools/plantuml/plantuml.jar --fmt png
```

Рендер диаграмм SAD из `docs/diagrams/sad/`:

```bash
cd docs
python scripts/render_puml.py --jar tools/plantuml/plantuml.jar --src diagrams/sad --out diagrams/out --fmt png
```

Генерация графика окупаемости (требуется Python + matplotlib):

```bash
cd docs
python scripts/render_payback.py
```
