# mock-integrations — Wasteland Intel + NCR: Node-мок с веб-пультом

Лёгкая замена WireMock для стенда ИС «Караваны»: один Node.js-сервис без npm-зависимостей
(только stdlib), который отдаёт backend'у те же данные Wasteland Intel и NCR, что и раньше,
но позволяет **менять угрозы и тарифы руками или случайно по таймеру** — через UI на
`http://localhost:8089/` или через API состояния.

- Публичный контракт backend не изменился: `GET /threats`, `GET /ncr/tolls/{code}`.
- Дефолты при старте совпадают с `mappings/threats.json` и тарифами 80 / 120 / 240 CAPS.
- Карта сегментов читается из `mappings/threats.json` при старте **и перечитывается на каждом
  запросе**: новые участки, добавленные в карту, подхватываются без перезапуска.
- Для сегмента, которого нет в конфиге, отдаётся детерминированный дефолт
  `{ threatLevel: 2, threats: ["RAIDERS"] }` — новый маршрут всё равно получит `risk_score`.

Проектная документация: [docs/MockServices.md](../docs/MockServices.md).
Скриншоты UI: [docs/mock-ui.png](../docs/mock-ui.png), [docs/mock-ui-random.png](../docs/mock-ui-random.png).

## Состав

| Файл | Назначение |
|---|---|
| `server.js` | HTTP-сервер: публичный API, `/__mock/*`, случайный таймер, состояние, раздача UI |
| `public/index.html`, `style.css`, `app.js`, `favicon.svg` | тёмный «терминальный» пульт на русском (без внешних CDN) |
| `mappings/threats.json`, `mappings/ncr-tolls.json` | **не трогать**: дефолты сегментов + стабы для Java-тестов/WireMock |
| `test/server.test.mjs` | 13 автотестов (`node:test`, запускают сервер на свободном порту) |
| `Dockerfile`, `.dockerignore` | образ `node:22-alpine`, без `npm install` |
| `package.json` | только метаданные и скрипты `start` / `test`, зависимостей нет |
| `.gitignore` | игнорирует `.state/` (локальный файл состояния) |

## Быстрый старт

### Docker Compose (штатный стенд)

```bash
docker compose up -d --build mock-intel      # только мок; либо весь стенд: docker compose up -d --build
# UI:  http://localhost:8089/
# API: http://localhost:8089/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC
```

Сервис в `docker-compose.yml` называется по-прежнему `mock-intel`, порт `8089:8080`.
`INTEL_BASE_URL` / `NCR_BASE_URL` у backend (`http://mock-intel:8080`) менять не нужно.
Каталог `mock-integrations/mappings` смонтирован в контейнер read-only (`/app/mappings`),
поэтому правки `mappings/threats.json` подхватываются без пересборки.

> В текущем запущенном стенде контейнер `mpi-mock-intel-1` ещё может быть старым WireMock.
> Чтобы перейти на новый мок: `docker compose up -d --build mock-intel` (пересоздаст только его).

### Локально (без Docker)

```bash
node mock-integrations/server.js                 # порт 8080 по умолчанию
PORT=8090 node mock-integrations/server.js       # если 8080 занят backend'ом
# UI: http://localhost:8090/
```

Или из каталога `mock-integrations/`: `npm start` (то же `node server.js`).
Файл состояния по умолчанию — `mock-integrations/.state/state.json` (в `.gitignore`).
Чтобы не трогать его при проверках: `MOCK_STATE_FILE=/tmp/mock-state.json`.

### Переменные окружения

| Переменная | По умолчанию | Смысл |
|---|---|---|
| `PORT` | `8080` | порт HTTP |
| `HOST` | `0.0.0.0` | адрес прослушивания |
| `MOCK_MAPPINGS_DIR` | `<этот каталог>/mappings` | откуда читать `threats.json` |
| `MOCK_PUBLIC_DIR` | `<этот каталог>/public` | статика UI |
| `MOCK_STATE_FILE` | `<этот каталог>/.state/state.json`; в Docker — `/app/.state/state.json` | файл состояния; пустая строка — не сохранять |
| `MOCK_PERSIST` | `1` | `0` — не сохранять состояние на диск (только память) |

### Автотесты

```bash
node --test mock-integrations/test/      # 13 тестов, ~10 c (есть ожидания таймера 1 c)
# или: cd mock-integrations && npm test
```

Тесты поднимают `server.js` отдельным процессом на свободном порту, работают с временной
копией `mappings` и временным файлом состояния — рабочий стенд и `mappings/*.json` не трогаются.
Что покрыто: дефолты, `/threats` (дубли/порядок/неизвестный сегмент), `/ncr/tolls`, ручной
режим и валидация, пресеты, случайный режим с таймером/паузой/тиком, инъекция 503/задержки,
сброс, перечитывание `mappings/threats.json`, сохранение состояния между перезапусками, UI-статика.

## UI: пульт `http://localhost:8089/`

![Пульт мок-сервиса, ручной режим](../docs/mock-ui.png)

Тёмный терминальный стиль в духе основного клиента (зелёный моноширинный, сканлайны).
Страница опрашивает `GET /__mock/state` раз в **1 секунду** и показывает:

- **шапка/телеметрия** — режим, `asOf` данных, время последнего обновления на сервере,
  состояние автообновления, обратный отсчёт до следующего тика (`следующий тик через N с`);
- **режим выдачи** — переключатель «РУЧНОЙ» / «СЛУЧАЙНЫЙ» и пресеты;
- **текущее состояние** — карточки всех участков из `mappings/threats.json`: уровень 0–5,
  шкала, список угроз; тарифы NCR; фильтр по участку/угрозе; JSON-ответ `/threats`;
  изменившиеся при тике карточки подсвечиваются;
- **ручная форма** — `asOf` (ISO-8601 с offset) + кнопки «Сейчас», «−25 ч → STALE»,
  «Взять текущие»; для каждого участка select уровня 0–5 и поле угроз через запятую;
  три тарифа NCR; кнопка **«Применить ручные значения»**; фильтр по участкам;
- **случайный режим** — тумблер «Автообновление», скорость 1–120 с (поле + кнопки 2/5/15/30/60),
  диапазоны уровней и тарифов, «Применить настройки», «Перегенерировать сейчас»,
  индикатор «АВТООБНОВЛЕНИЕ АКТИВНО · следующий тик через N с»;
- **инъекция сбоев** — задержка ответа (мс) и 503 для внешних API (по умолчанию выключено);
  при включении сверху появляется предупреждающий баннер;
- **служебное** — «Сбросить к дефолтам», шпаргалка по curl.

Полезные детали:

- Всё состояние живёт **на сервере**: перезагрузка страницы/другая вкладка видят то же самое.
- В ручной форме `asOf` можно задать произвольно (например, кнопкой «−25 ч → STALE»):
  дата старше 24 ч допустима — backend сам пометит риск как `STALE`, а тарифы NCR отклонит.
- Кнопка «Взять текущие» копирует в форму текущие значения (включая `asOf`) **без применения**.
- Переход «СЛУЧАЙНЫЙ → РУЧНОЙ» применяет сохранённый ручной черновик (то, что в форме).
  Если в форме есть неприменённые правки, клик «РУЧНОЙ» сначала применит их.
- Пресет применяется сразу: ручной режим, `asOf = сейчас`, значения пресета попадают и в форму.
- Тумблер «Автообновление» включает случайный режим (если был ручной) и сразу генерирует значения.
- Все элементы имеют `data-testid` (например `mode-random`, `random-toggle`, `apply-manual`,
  `current-seg-PRIMM-NIPTON`, `current-toll-CAMP_SEARCHLIGHT`, `preset-chaos`,
  `manual-seg-PRIMM-NIPTON-level`, `manual-toll-CAMP_SEARCHLIGHT`, `fault-error503`, ...).

Скриншот случайного режима: [docs/mock-ui-random.png](../docs/mock-ui-random.png).

## Публичный контракт backend

### `GET /threats?segments=A,B,C`

```json
{
  "asOf": "2287-10-21T08:00:00+00:00",
  "segments": [
    { "segment": "PRIMM-NIPTON", "threatLevel": 4, "threats": ["POWDER_GANGERS", "LEGION"] },
    { "segment": "NIPTON-NOVAC", "threatLevel": 3, "threats": ["RADIATION", "DEATHCLAW"] }
  ]
}
```

- Возвращаются **только запрошенные** сегменты, в порядке запроса, каждый ровно один раз
  (дубли в `segments` и в повторяющихся query-параметрах схлопываются; пробелы по краям срезаются).
- `segments` можно не передавать (или передать пустым) — вернутся все известные сегменты
  из состояния; удобно для отладки/UI.
- Неизвестный сегмент **не опускается**: для него отдаётся
  `{ "segment": "<как запросили>", "threatLevel": 2, "threats": ["RAIDERS"] }`.
  Это гарантирует, что новый маршрут получит `risk_score`, даже если его ещё нет в карте.
- `threatLevel` — целое 0..5; `threats` — всегда непустой массив (даже при уровне 0).
- `asOf` — ISO-8601 с offset: в ручном режиме — заданное оператором (по умолчанию
  `2287-10-21T08:00:00+00:00`), в случайном — `new Date().toISOString()` момента генерации.
- За один запрос — не более 200 сегментов (иначе 400).

### `GET /ncr/tolls/{code}`

| `code` | `name` | `amount` по умолчанию |
|---|---|---:|
| `MOJAVE_OUTPOST` | Mojave Outpost | 80 |
| `CAMP_SEARCHLIGHT` | Camp Searchlight | 120 |
| `HOOVER_DAM` | Hoover Dam | 240 |

```json
{ "gateCode": "CAMP_SEARCHLIGHT", "name": "Camp Searchlight", "amount": 120, "currency": "CAPS", "asOf": "2287-10-21T08:00:00+00:00" }
```

- `currency` всегда `CAPS`; `asOf` — тот же, что у `/threats` (общий `current.asOf`).
- `amount` — число от 0 до 1 000 000 000, не более 2 знаков после запятой.
- Неизвестный код → **404** JSON: `{ "error": "Неизвестный код КПП NCR", "code": "...", "knownCodes": [...] }`.
- Если `asOf` старше 24 ч, backend сам отклонит котировку (`NcrCheckpointClient.quote`) —
  это удобный сценарий для проверки деградации.

### `GET /health`

```json
{ "status": "ok", "service": "mock-intel", "version": "1.0.0", "mode": "manual", "uptimeSec": 12, "now": "..." }
```

Используется healthcheck'ом Docker и тестами; сбои/задержки на него не действуют.

### Коды ошибок

| Ситуация | Ответ |
|---|---|
| неизвестный путь | `404 { "error": "Не найдено", "method", "path" }` |
| неподдерживаемый метод | `405 { "error": "Метод не поддерживается", "allowed": [...] }` + `Allow` |
| невалидное тело/поля | `400 { "error": "...", "errors": [...] }` |
| тело > 1 MiB | `413` |
| инъекция 503 | `503 { "error": "...", "injected": true }` + `Retry-After: 1` |

Все JSON-ответы отдаются с `Cache-Control: no-store` и `Access-Control-Allow-Origin: *`
(мок локальный, CORS открыт намеренно). Публичные ответы дополнительно несут заголовки
`X-Mock-Mode` и `X-Mock-Source`.

## Дефолты при старте

Совпадают с `mappings/threats.json` (файл — источник истины, сервер читает его при старте и
перечитывает на запросах). Первые четыре базовых сегмента — прежние:

| segment | threatLevel | threats |
|---|---:|---|
| `GOODSPRINGS-PRIMM` | 2 | `RAIDERS` |
| `PRIMM-NIPTON` | 4 | `POWDER_GANGERS`, `LEGION` |
| `NIPTON-NOVAC` | 3 | `RADIATION`, `DEATHCLAW` |
| `NOVAC-NEW_VEGAS` | 1 | `RAIDERS` |

Остальные участки карты (на момент написания — 32 сегмента) берутся из `mappings/threats.json` как есть;
при добавлении новых сегментов они автоматически появляются в состоянии и UI.
`asOf` по умолчанию — `2287-10-21T08:00:00+00:00`.
Тарифы по умолчанию: 80 / 120 / 240 CAPS. Настройки random по умолчанию:
`{enabled:true, intervalSec:5, levelMin:0, levelMax:5, tollMin:20, tollMax:400}`.
Сбои по умолчанию выключены: `{delayMs:0, error503:false}`.

## Режимы

### manual (ручной)

Оператор задаёт `asOf`, уровни 0–5, список угроз для каждого участка и тарифы.
«Применить» (или `POST /__mock/manual`) сохраняет ручной черновик, **включает ручной режим**
и сразу подменяет `current` (то, что видят `/threats` и `/ncr/tolls/*`); таймер случайного
режима останавливается. `current.asOf` = `manual.asOf`.

- Можно передавать только часть полей: `asOf`, `segments` (часть участков), `tolls` (часть КПП) —
  остальное берётся из предыдущего ручного черновика.
- `segments[].threats` — массив непустых строк (или строка через запятую). Метки нормализуются:
  `trim`, верхний регистр, пробелы → `_` (`death claw` → `DEATH_CLAW`). Пустые/повторяющиеся
  метки, а также уровень вне 0..5 → 400.
- `segments[].segment` должен быть известен (из `mappings/threats.json` или уже есть в состоянии);
  иначе 400. Добавлять произвольные сегменты через ручную форму нельзя — для этого карта.
- Участок без поля `threatLevel`/`threats` сохраняет прежнее значение.
- `tolls` — объект `{ "КОД_КПП": число }`; коды только из таблицы выше; сумма 0..1e9, ≤2 знаков.
- `asOf` — обязателен формат ISO-8601 с offset (`Z` или `±HH:MM`); дата может быть старой
  или будущей — это не ошибка (см. «Влияние на risk_score»).
- Переход из случайного режима в ручной (`POST /__mock/state {"mode":"manual"}`) применяет
  ручной черновик (значения из формы), а не последние случайные значения. Если нужны последние
  случайные — скопируйте их кнопкой «Взять текущие» до переключения.

### random (случайный)

Каждые `intervalSec` секунд (1–120, по умолчанию 5) сервер генерирует новые значения:

- **уровни** — целые в `levelMin..levelMax` (0..5); если в диапазоне больше одного значения,
  новый уровень гарантированно отличается от предыдущего;
- **угрозы** — из пула по уровню: 0–1 → `RAIDERS/SCAVENGERS/RADROACHES/GHOULS`,
  2–3 → `RAIDERS/FIENDS/RADIATION/DEATHCLAW/CAZADORES/GHOULS`,
  4–5 → `POWDER_GANGERS/LEGION/SUPER_MUTANTS/DEATHCLAW/CAZADORES/FIENDS/RADIATION`;
  количество — 1 для 0–1, 1–2 для 2–3, 2 для 4, 2–3 для 5; список всегда непустой и
  по возможности отличается от предыдущего;
- **тарифы** — случайные суммы в `tollMin..tollMax` (по умолчанию 20..400), с копейками
  (≤2 знаков), по возможности отличные от предыдущего значения каждого КПП;
- **`asOf`** = момент генерации (`new Date().toISOString()`), `current.source = "random"`.

Состояние таймера:

- `enabled: true` + `mode: "random"` — автообновление идёт; в снимке `autoActive: true`,
  `nextTickAt` — время следующего тика.
- `enabled: false` — пауза: таймер стоит, значения заморожены; `nextTickAt: null`.
  Кнопка «Перегенерировать сейчас» / `POST /__mock/random/tick` работает и на паузе
  (одна генерация, таймер при этом не включается).
- Переключение `manual → random` с `enabled:true` сразу генерирует значения и запускает таймер;
  с `enabled:false` — входит в случайный режим на паузе без генерации.
- Включение `enabled` (false→true) в случайном режиме генерирует сразу и запускает таймер.
- Изменение `intervalSec` перезапускает обратный отсчёт от текущего момента; изменение
  диапазонов применится со следующего тика (немедленной генерации нет).
- Таймер — один `setTimeout`, перепланируемый после каждого тика; после перезапуска сервера,
  если сохранён `mode:random` + `enabled:true`, таймер продолжает работать.
- `enabled` сам по себе режим не переключает: если `mode:"manual"`, флаг просто сохраняется
  до перехода в случайный режим.

### Пресеты

Применяются сразу (`POST /__mock/preset`), включают ручной режим, ставят `asOf = сейчас`
и заменяют ручной черновик. Значения распределяются по индексу участка в текущем порядке карты
(по кругу), поэтому новые сегменты тоже получают уровень/угрозы.

| `name` | Название | Уровни (по кругу) | Тарифы MOJAVE / CAMP / HOOVER |
|---|---|---|---|
| `calm` | Спокойно | 1, 1, 0, 1 | 40 / 60 / 120 |
| `tense` | Напряжённо | 2, 3, 2, 3 | 80 / 120 / 240 |
| `storm` | Шторм | 3, 4, 4, 3 | 160 / 240 / 480 |
| `chaos` | Хаос | 5, 5, 5, 4 | 400 / 600 / 1000 |

Русские названия (`спокойно`, `напряжённо`, `шторм`, `хаос`) тоже принимаются.
Пример угроз: `calm` — RAIDERS/SCAVENGERS/RADROACHES/...; `chaos` — LEGION + SUPER_MUTANTS,
LEGION + POWDER_GANGERS + DEATHCLAW, ... (полные списки — в `PRESETS` в `server.js`).

### Инъекция сбоев

`POST /__mock/state` с `{"delayMs": 300, "error503": false}` (или вложенно `faults`):

- `delayMs` (0..10000) — задержка перед ответом **только** `/threats` и `/ncr/tolls/*`;
- `error503: true` — эти же эндпоинты отвечают `503` (задержка тоже применяется), включая
  неизвестные коды КПП;
- UI, `/__mock/*`, `/health` и статика не задерживаются и не ломаются — пультом можно
  выключить сбой;
- по умолчанию `{delayMs:0, error503:false}`.

> Осторожно с задержкой: `WastelandIntelClient` и `NcrCheckpointClient` имеют connect/read
> timeout 2 с. `delayMs ≥ 2000` приведёт к таймауту backend'а (риск `NA`, котировка Н/Д) —
> это тоже полезный сценарий, но для «медленного, но живого» ответа используйте 200–1500 мс.

### Сброс

`POST /__mock/reset` — полный сброс к фабричным дефолтам: ручной режим,
`manual/current` из `mappings/threats.json`, тарифы 80/120/240, random `{enabled:true, intervalSec:5,
levelMin:0, levelMax:5, tollMin:20, tollMax:400}`, сбои выключены, таймер остановлен,
`current.source = "default"`. Используйте перед прогоном e2e-тестов, если кто-то менял состояние.

## API управления

Все примеры — для compose-порта `8089`; при локальном запуске с `PORT=8090` замените порт.

```bash
BASE=http://localhost:8089
```

### `GET /__mock/state`

Полный снимок состояния (его же опрашивает UI раз в секунду; его же возвращают все POST'ы
`/__mock/*`). Поля:

| Поле | Смысл |
|---|---|
| `mode` | `manual` \| `random` |
| `autoActive` | `mode === "random" && random.enabled` — идёт ли автообновление |
| `nextTickAt` | ISO-время следующего тика или `null` |
| `serverTime`, `lastUpdatedAt` | часы сервера и время последнего изменения `current` |
| `current` | что сейчас отдаётся: `{asOf, segments[], tolls{}, updatedAt, source}`; `source` ∈ `manual/random/preset/default` |
| `manual` | ручной черновик: `{asOf, segments[], tolls{}}` |
| `random` | `{enabled, intervalSec, levelMin, levelMax, tollMin, tollMax}` |
| `faults` | `{delayMs, error503}` |
| `gates` | `[{code, name}]` — КПП NCR |
| `limits` | допустимые границы полей |
| `presets` | `[{id, label, hint}]` |

```bash
curl -s "$BASE/__mock/state" | jq '{mode, autoActive, nextTickAt, asOf: .current.asOf, random, faults}'
```

### `POST /__mock/state` — режим, скорость, диапазоны, сбои (частичное изменение)

Тело — JSON-объект; любые поля можно опустить. Поля: `mode`, `enabled`, `intervalSec`,
`levelMin`, `levelMax`, `tollMin`, `tollMax`, `delayMs`, `error503`. Их можно передавать
**плоско** или **вложенно** в `random` / `faults` (плоские поля имеют приоритет).
Неизвестные поля и неверные типы → 400, состояние не меняется. Успех → 200 и новый снимок.

```bash
# Включить случайный режим: каждые 2 с, уровни 0..5, тарифы 50..200
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{
  "mode": "random", "enabled": true, "intervalSec": 2,
  "levelMin": 0, "levelMax": 5, "tollMin": 50, "tollMax": 200
}'

# Скорость 5 с (таймер перезапустится), вложенная форма
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' \
  -d '{"random": {"intervalSec": 5}}'

# Пауза / возобновление
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"enabled": false}'
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"enabled": true}'

# Вернуться в ручной режим (применится ручной черновик)
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"mode": "manual"}'

# Задержка 300 мс и 503 для внешних API; затем выключить
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"delayMs": 300}'
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"error503": true}'
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"error503": false, "delayMs": 0}'
```

Ограничения полей: `intervalSec` — целое 1..120; `levelMin/levelMax` — целые 0..5,
`levelMin ≤ levelMax`; `tollMin/tollMax` — 0..1e9, ≤2 знаков, `tollMin ≤ tollMax`;
`delayMs` — целое 0..10000; `enabled`/`error503` — boolean; `mode` — `manual`|`random`.

### `POST /__mock/manual` — применить ручные значения

```bash
curl -s -X POST "$BASE/__mock/manual" -H 'Content-Type: application/json' -d '{
  "asOf": "2026-12-22T00:00:00+03:00",
  "segments": [
    {"segment": "PRIMM-NIPTON", "threatLevel": 5, "threats": ["LEGION", "DEATHCLAW"]},
    {"segment": "NIPTON-NOVAC", "threatLevel": 4, "threats": ["RADIATION"]}
  ],
  "tolls": {"CAMP_SEARCHLIGHT": 150.5}
}'
```

Включает ручной режим, останавливает таймер, возвращает снимок. Валидация — см. «manual».
Ошибка → 400, состояние не меняется (атомарно).

### `POST /__mock/random/tick` — «Перегенерировать сейчас»

```bash
curl -s -X POST "$BASE/__mock/random/tick" | jq '{mode, autoActive, asOf: .current.asOf, updatedAt: .current.updatedAt}'
```

Без тела. Включает `mode:"random"` (если был ручной), генерирует значения с `asOf = сейчас`.
Если `random.enabled:true` — перезапускает таймер; если пауза — остаётся на паузе.
Алиасы: `/__mock/regenerate`, `/__mock/tick`.

### `POST /__mock/preset` — пресет

```bash
curl -s -X POST "$BASE/__mock/preset" -H 'Content-Type: application/json' -d '{"name": "chaos"}'
```

Включает ручной режим, `asOf = сейчас`, возвращает снимок + `appliedPreset`.

### `POST /__mock/reset` — сброс к дефолтам

```bash
curl -s -X POST "$BASE/__mock/reset" | jq '{mode, asOf: .current.asOf, tolls: .current.tolls, random, faults}'
```

## Состояние и персистентность

- Всё состояние (режим, `current`, ручной черновик, настройки random, сбои, таймер) хранится
  **на сервере**; UI лишь рисует снимок и шлёт команды.
- После каждого изменения состояние атомарно пишется в `MOCK_STATE_FILE`
  (`write temp → rename`). При старте сервер его читает; испорченные поля мягко заменяются
  дефолтами. Перезапуск процесса/`docker restart` состояние сохраняет.
- В Docker файл лежит внутри контейнера (`/app/.state/state.json`), без named volume:
  **пересоздание контейнера** (`docker compose up -d --build mock-intel`, `--force-recreate`)
  возвращает дефолты. Это удобно для тестовых прогонов. Для полного сброса без пересоздания —
  `POST /__mock/reset` или кнопка «Сбросить к дефолтам».
- `MOCK_STATE_FILE=/path/file.json` — свой путь; `MOCK_PERSIST=0` или `MOCK_STATE_FILE=` —
  не сохранять (только память).
- Сегменты, добавленные в `mappings/threats.json`, при чтении состояния дописываются в
  `manual`/`current`; уже существующие ручные правки сохраняются. Удалённые из карты сегменты
  из состояния автоматически не удаляются (сброс — `POST /__mock/reset`).

## Расширение карты сегментов

1. Допишите сегмент в `mock-integrations/mappings/threats.json` →
   `response.jsonBody.segments`: `{ "segment": "NEW-A-B", "threatLevel": 3, "threats": ["RAIDERS"] }`.
   Формат файла — исходный WireMock-мэппинг; сервер читает `response.jsonBody` (понимает также
   plain `{asOf, segments}` и массив мэппингов).
2. Ничего перезапускать не нужно: файл перечитывается на каждом `/threats`, `/__mock/state` и
   тике. В compose `mappings` смонтирован в контейнер, поэтому правка на хосте видна сразу.
3. Новый сегмент появляется в `current` (со значениями из карты), в UI и в ручной форме;
   в случайном режиме он участвует в следующих тиках.
4. Запрос сегмента, которого всё ещё нет в карте и состоянии, вернёт детерминированный
   дефолт `{threatLevel: 2, threats: ["RAIDERS"]}` (в состояние он не добавляется).
5. Если `threats.json` временно битый/недоступен — сервер пишет предупреждение в лог и
   использует последнюю удачную конфигурацию, а если её не было — встроенную копию
   четырёх базовых сегментов.

## Влияние на `risk_score` и тарифы

Формула backend'а (`RiskService`): `base = min(100, 6 × Σ threatLevel)`,
`score = min(100, base + cargoFactor)`, где `cargoFactor` = 0 / 10 / 20 / 30 для ценности
груза < 1000 / ≥ 1000 / ≥ 5000 / ≥ 20000 CAPS. Уровни риска: ≥ 30 — средний, ≥ 60 — высокий,
≥ 80 — критический. Поэтому:

- **уровни 4–5 на нескольких участках → высокий риск**: например, пресет «Хаос» на маршруте
  `PRIMM-NIPTON → NIPTON-NOVAC` (уровни 5 + 5) даёт `60 + 10 = 70` при грузе 1000 CAPS → «Высокий»;
- дефолтный Primm → Novac (4 + 3 = 7) при грузе 1000 CAPS даёт `42 + 10 = 52` → «Средний»
  (как и в существующих e2e-сценариях);
- неизвестный сегмент получает 2 (`RAIDERS`) → `+12` к base, риск считается, а не `NA`;
- пресет «Спокойно» (уровни 0–1) при грузе < 1000 даёт `0..12` → «Низкий»;
- если `asOf` старше 24 ч (ручной режим: кнопка «−25 ч → STALE») → `riskStatus = "STALE"`
  (в UI — «Данные об угрозах устарели»), оценка всё ещё считается по уровням;
- если backend не смог получить/разобрать отчёт (таймаут 2 с, 503, `asOf` без offset,
  отсутствует запрошенный сегмент, дубль сегмента в ответе, пустой `threats`/невалидный уровень) →
  `riskStatus = "NA"`, в UI «Н/Д, требует пересчёта». Наш мок по умолчанию таких ответов не даёт.

NCR: `NcrCheckpointClient.quote` принимает только `gateCode` = запрошенный код, непустой `name`,
`0 ≤ amount ≤ 1e9` (≤2 знаков), `currency` из `[A-Z]{3,8}`, `asOf` не старше 24 ч.
Иначе котировка считается недоступной (в UI — «Данные NCR недоступны…», пошлина ожидает
подтверждения). Поэтому `asOf` старше 24 ч в ручном режиме — удобный способ получить
одновременно `STALE` по риску и Н/Д по тарифам. Неизвестный код КПП → 404 → тоже Н/Д.
Инъекция `delayMs ≥ 2000` или `error503:true` → таймаут/503 → риск `NA`, тарифы Н/Д —
полезные сценарии деградации.

## Ограничения

- Только локальный/тестовый стенд: нет авторизации, TLS, rate-limit; CORS `*`.
- Один процесс и один файл состояния — не рассчитан на несколько реплик.
- Нет совместимости с WireMock Admin API (`/__admin/...`). Java-интеграционные тесты, которые
  поднимают собственный WireMock с `mappings/*.json`, это не затрагивает; e2e-тесты и раньше
  не меняли глобальные заглушки.
- Случайность — `Math.random()` (не криптографическая), равномерная; «отличие от предыдущего»
  гарантируется, только когда диапазон позволяет (например, при `levelMin == levelMax` уровень
  не меняется; при `tollMin == tollMax` сумма не меняется).
- `threats` всегда непустой: даже уровень 0 получает 1–2 метки из «низкого» пула — это
  требование контракта, а не «отсутствие угроз».
- Ручной `asOf` не ограничивается по давности/будущему: по умолчанию он в 2287 году (будущее),
  и backend считает такие данные свежими (`OK`); старый `asOf` → `STALE`/Н/Д (см. выше).
- Инъекция задержки действует на все внешние вызовы, включая 404; при `delayMs` больше
  таймаута backend (2 с) ответы фактически не доходят — это ожидаемо.
- Файл состояния в Docker — внутри контейнера (без named volume); пересоздание контейнера
  сбрасывает состояние к дефолтам. Для сохранения между пересозданиями смонтируйте volume
  и задайте `MOCK_STATE_FILE` (например `/data/state.json`).
- UI обновляется polling'ом раз в 1 с (не WebSocket): тики чаще 1 с могут визуально
  «проскакивать» (серверные значения при этом всегда актуальны).
- Лимиты: ≤ 200 сегментов на запрос `/threats`, ≤ 20 угроз на участок, метка ≤ 48 символов,
  тело запроса ≤ 1 MiB, `delayMs` ≤ 10000, `intervalSec` 1..120.
- Пресет и `POST /__mock/manual` перезаписывают ручной черновик; ручные правки формы,
  не отправленные «Применить», при пресете/сбросе теряются.
- `ncr-tolls.json` не парсится (это mustache-шаблон WireMock): имена и тарифы КПП заданы
  в `GATES` в `server.js` (80/120/240) и меняются через UI/`POST /__mock/manual`.

## Проверка (что и как)

```bash
# 1. Синтаксис
node --check mock-integrations/server.js
node --check mock-integrations/public/app.js

# 2. Автотесты мока (13 шт.)
node --test mock-integrations/test/

# 3. Compose-конфиг
docker compose config --quiet

# 4. Локальный запуск на свободном порту и curl-смоук
PORT=8090 MOCK_STATE_FILE=/tmp/mock-state.json node mock-integrations/server.js &
BASE=http://127.0.0.1:8090
curl -s "$BASE/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC"   # 2 сегмента, уровни 4 и 3
curl -s "$BASE/threats?segments=NEW-SEGMENT"                 # дефолт 2 / RAIDERS
curl -s "$BASE/ncr/tolls/CAMP_SEARCHLIGHT"                   # 120 CAPS
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/ncr/tolls/UNKNOWN"   # 404
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' \
  -d '{"mode":"random","intervalSec":2,"enabled":true}'       # затем sleep 3 и снова /__mock/state
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"mode":"manual"}'
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/"             # 200 HTML
```

Проверено при сдаче задачи: 13/13 `node:test`, UI-сценарий Playwright (ручной ввод, фильтры,
random-тик/пауза/возобновление, пресет, сброс, 503, STALE), сборка образа
`mpi-mock-intel` через `docker compose build mock-intel`, запуск контейнера на отдельном
порту 18090 (healthcheck `healthy`, дефолты и random работают), `docker compose config --quiet`.
Существующие контейнеры (`mpi-mock-intel-1` WireMock, `mpi-e2e-*`) при проверке не трогались;
90 Playwright-тестов и Java-интеграционные тесты в рамках этой задачи не запускались — дефолты
для них сохранены (см. «Дефолты при старте»).
