# Моки внешних сервисов: Wasteland Intel и NCR

Документ описывает замену WireMock на собственный лёгкий мок-сервис с веб-пультом:
`mock-integrations/` (Node.js, только stdlib, без npm-зависимостей). Полный справочник
по API и ограничениям — в [mock-integrations/README.md](../mock-integrations/README.md).

## Зачем и что изменилось

| | Было (WireMock) | Стало (mock-intel на Node.js) |
|---|---|---|
| Запуск | `image: wiremock/wiremock:3.9.1` + volume | `build: ./mock-integrations`, `node:22-alpine` |
| Данные | статические `mappings/*.json` | те же дефолты из `mappings/threats.json` + живое состояние |
| Управление | `/__admin/mappings` (curl/JSON) | UI `http://localhost:8089/` и `POST /__mock/*` |
| Сценарии | только статика | ручной ввод, случайный режим по таймеру, пресеты, 503/задержка |
| Контракт для backend | `GET /threats`, `GET /ncr/tolls/{code}` | **тот же** (без изменений в backend) |

- Сервис в `docker-compose.yml` по-прежнему называется `mock-intel`, порт `8089:8080`;
  `INTEL_BASE_URL` / `NCR_BASE_URL` backend (`http://mock-intel:8080`) не менялись.
- `mock-integrations/mappings/*.json` **не изменялись**: это эталон дефолтов и стабы для
  Java-интеграционных тестов (они поднимают свой WireMock с этими файлами).
- `mappings/threats.json` теперь расширен новыми сегментами (на момент написания — 32 участка); первые
  четыре базовых сегмента и `asOf` — прежние, поэтому существующие 98 Playwright-сценариев
  и Java-тесты получают те же значения по умолчанию.
- Сервер читает `mappings/threats.json` при старте и **перечитывает на каждом запросе**:
  новые сегменты карты подхватываются без перезапуска (в compose каталог `mappings`
  смонтирован в контейнер read-only).
- Сегмент, которого нет в конфиге, не ломает расчёт: на него отдаётся детерминированный
  дефолт `{threatLevel: 2, threats: ["RAIDERS"]}`.

Файлы: [mock-integrations/server.js](../mock-integrations/server.js),
[mock-integrations/public/index.html](../mock-integrations/public/index.html),
[style.css](../mock-integrations/public/style.css), [app.js](../mock-integrations/public/app.js),
[Dockerfile](../mock-integrations/Dockerfile), [README.md](../mock-integrations/README.md),
[mappings/threats.json](../mock-integrations/mappings/threats.json).

## Запуск

```bash
# Docker Compose (штатный стенд) — пересоздаст только mock-intel
docker compose up -d --build mock-intel
# UI:  http://localhost:8089/
# API: http://localhost:8089/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC
docker compose logs -f mock-intel
```

> Если стенд уже запущен со старым WireMock-контейнером `mpi-mock-intel-1`, для перехода
> достаточно `docker compose up -d --build mock-intel`. Остальные контейнеры не затрагиваются.

```bash
# Локально, без Docker (порт 8080 по умолчанию; 8090 — если 8080 занят backend'ом)
PORT=8090 MOCK_STATE_FILE=/tmp/mock-state.json node mock-integrations/server.js
# UI: http://localhost:8090/
cd mock-integrations && npm start        # то же самое

# Автотесты мока (13 шт., node:test, без зависимостей)
node --test mock-integrations/test/

# Проверка compose-конфига
docker compose config --quiet
```

Переменные: `PORT` (8080), `HOST` (0.0.0.0), `MOCK_MAPPINGS_DIR`, `MOCK_PUBLIC_DIR`,
`MOCK_STATE_FILE` (по умолчанию `mock-integrations/.state/state.json`, в Docker —
`/app/.state/state.json`), `MOCK_PERSIST=0` — не сохранять состояние на диск.
Healthcheck образа/сервиса — `GET /health`.

## UI: пульт на `http://localhost:8089/`

![Пульт мок-сервиса: ручной режим](mock-ui.png)

Тёмный «терминальный» стиль в духе основного клиента (зелёный моноширинный, сканлайны),
всё на русском, без внешних CDN. Страница опрашивает `GET /__mock/state` раз в 1 секунду.

Что есть на экране:

- **телеметрия**: текущий режим, `asOf` данных, время последнего обновления на сервере,
  состояние автообновления, обратный отсчёт до следующего тика;
- **переключатель режима** «РУЧНОЙ» / «СЛУЧАЙНЫЙ»; **пресеты** «Спокойно», «Напряжённо»,
  «Шторм», «Хаос» (применяются сразу, `asOf = сейчас`, ручной режим);
- **текущее состояние**: карточки всех участков (уровень 0–5, шкала, угрозы), текущие тарифы
  NCR, фильтр по участку/угрозе, JSON текущего ответа `/threats`; изменившиеся карточки
  подсвечиваются;
- **ручная форма**: `asOf` (ISO-8601 с offset; кнопки «Сейчас», «−25 ч → STALE»,
  «Взять текущие»), для каждого участка — уровень 0–5 и угрозы через запятую, три тарифа
  NCR, фильтр, кнопка **«Применить ручные значения»**;
- **случайный режим**: тумблер «Автообновление», скорость 1–120 с (поле + кнопки
  2/5/15/30/60), диапазоны уровней 0..5 и тарифов, «Применить настройки»,
  «Перегенерировать сейчас», индикатор «АВТООБНОВЛЕНИЕ АКТИВНО · следующий тик через N с»;
- **инъекция сбоев**: задержка ответа (мс) и ответ 503 — по умолчанию выключено;
  при включении сверху баннер «ИНЪЕКЦИЯ СБОЕВ АКТИВНА»;
- **служебное**: «Сбросить к дефолтам», шпаргалка curl.

Всё состояние хранится на сервере (перезагрузка вкладки не сбрасывает настройки).
Элементы имеют `data-testid` (`mode-random`, `random-toggle`, `apply-manual`, `preset-chaos`,
`current-seg-PRIMM-NIPTON`, `current-toll-CAMP_SEARCHLIGHT`, `manual-seg-PRIMM-NIPTON-level`,
`fault-error503`, ...). Скриншот случайного режима: [mock-ui-random.png](mock-ui-random.png).

## Режимы состояния

### manual — ручной

Оператор задаёт `asOf`, для каждого участка `threatLevel` (0..5) и `threats`, суммы тарифов.
«Применить» (`POST /__mock/manual`) сохраняет ручной черновик, включает ручной режим,
останавливает таймер и сразу подменяет `current` (выдачу `/threats` и `/ncr/tolls/*`).
`current.asOf = manual.asOf`.

- По умолчанию: `asOf = 2287-10-21T08:00:00+00:00`, четыре базовых сегмента из
  `mappings/threats.json`, тарифы 80/120/240 CAPS.
- Валидация: уровень — целое 0..5; `threats` — непустой список (метки нормализуются:
  верхний регистр, пробелы → `_`); тариф — 0..1e9, ≤2 знаков; `asOf` — ISO-8601 с offset;
  неизвестный сегмент/КПП → 400. Ошибка не меняет состояние.
- Можно передать только часть полей (часть участков/тарифов) — остальное сохраняется.
- **`asOf` может быть старым** — это не ошибка мока, а полезный сценарий: backend сам решит,
  что данные несвежие (см. «Влияние на risk_score»). Кнопка «−25 ч → STALE» ставит
  `asOf = сейчас − 25 ч`.
- Переход «СЛУЧАЙНЫЙ → РУЧНОЙ» (кнопка или `POST /__mock/state {"mode":"manual"}`) применяет
  ручной черновик из формы, а не последние случайные значения. Кнопка «Взять текущие»
  копирует текущие значения (включая `asOf`) в форму без применения.

### random — случайный

Каждые `intervalSec` секунд (1–120; по умолчанию 5) сервер генерирует новые значения:
уровни — в `levelMin..levelMax` (0..5), тарифы — в `tollMin..tollMax` (по умолчанию 20..400),
угрозы — из пула по уровню; `asOf = now`. Если диапазон позволяет, новый уровень каждого
участка, набор угроз и сумма каждого КПП **отличаются от предыдущих** — на демо/проверке
изменения видно сразу.

- Тумблер «Автообновление» (`random.enabled`) включает/выключает таймер. В ручном режиме
  он неактивен; включение тумблера запускает случайный режим.
- Пауза (`enabled:false`): значения заморожены, `nextTickAt:null`. «Перегенерировать сейчас»
  (`POST /__mock/random/tick`) делает одну генерацию и на паузе, таймер не включает.
- Переключение `manual → random` с `enabled:true` сразу генерирует значения и запускает
  таймер; с `enabled:false` — входит в случайный режим на паузе.
- Смена `intervalSec` перезапускает отсчёт; смена диапазонов применяется со следующего тика.
- В снимке состояния: `mode:"random"`, `autoActive:true`, `nextTickAt` — время следующего тика.
- Пресеты: `calm` «Спокойно» (уровни 0–1, тарифы 40/60/120), `tense` «Напряжённо» (2–3,
  80/120/240), `storm` «Шторм» (3–4, 160/240/480), `chaos` «Хаос» (4–5, 400/600/1000).
  Применяются сразу (`POST /__mock/preset {"name":"chaos"}`), ручной режим, `asOf = сейчас`.

### Инъекция сбоев и сброс

- `delayMs` (0..10000, по умолчанию 0) — задержка ответа `/threats` и `/ncr/tolls/*`; UI,
  `/__mock/*`, `/health` не задерживаются.
- `error503:true` (по умолчанию false) — эти же эндпоинты отвечают `503`.
- `POST /__mock/reset` / «Сбросить к дефолтам» — ручной режим, значения из
  `mappings/threats.json`, тарифы 80/120/240, random по умолчанию, сбои выключены.
- `delayMs ≥ 2000` превышает read-timeout backend-клиентов (2 с) → риск `NA`, тарифы Н/Д.
  Для «медленного, но живого» ответа используйте 200–1500 мс.

## API состояния (кратко)

Полный справочник с полями и валидацией — в [README](../mock-integrations/README.md#api-управления).
`BASE=http://localhost:8089` (локально с `PORT=8090` — соответствующий порт).

| Метод | Путь | Назначение |
|---|---|---|
| GET | `/__mock/state` | снимок состояния (его опрашивает UI; его же возвращают POST'ы) |
| POST | `/__mock/state` | частично: `mode`, `enabled`, `intervalSec`, `levelMin/Max`, `tollMin/Max`, `delayMs`, `error503` |
| POST | `/__mock/manual` | применить ручные `asOf`, `segments`, `tolls` (включает manual) |
| POST | `/__mock/random/tick` | сгенерировать сейчас (алиасы `/__mock/regenerate`, `/__mock/tick`) |
| POST | `/__mock/preset` | `{"name":"calm\|tense\|storm\|chaos"}` |
| POST | `/__mock/reset` | сброс к дефолтам |

Поля `random`/`faults` можно передавать и вложенно: `{"random":{"intervalSec":2},"faults":{"delayMs":300}}`.

```bash
BASE=http://localhost:8089

# дефолтный контракт backend
curl -s "$BASE/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC"     # уровни 4 и 3, asOf 2287-10-21T08:00:00+00:00
curl -s "$BASE/threats?segments=NEW-SEGMENT"                   # детерминированный дефолт: 2, ["RAIDERS"]
curl -s "$BASE/ncr/tolls/CAMP_SEARCHLIGHT"                     # 120 CAPS
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/ncr/tolls/UNKNOWN"  # 404 JSON

# случайный режим: каждые 2 с, уровни 0..5, тарифы 50..200
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{
  "mode":"random","enabled":true,"intervalSec":2,"levelMin":0,"levelMax":5,"tollMin":50,"tollMax":200}'
curl -s "$BASE/__mock/state" | jq '{mode,autoActive,nextTickAt,asOf:.current.asOf}'

# пауза / возобновление / перегенерировать сейчас / ручной режим
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"enabled":false}'
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"enabled":true}'
curl -s -X POST "$BASE/__mock/random/tick"
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"mode":"manual"}'

# ручные значения
curl -s -X POST "$BASE/__mock/manual" -H 'Content-Type: application/json' -d '{
  "asOf":"2026-12-22T00:00:00+03:00",
  "segments":[{"segment":"PRIMM-NIPTON","threatLevel":5,"threats":["LEGION","DEATHCLAW"]}],
  "tolls":{"CAMP_SEARCHLIGHT":150.5}}'

# пресет, инъекция сбоя, сброс
curl -s -X POST "$BASE/__mock/preset" -H 'Content-Type: application/json' -d '{"name":"chaos"}'
curl -s -X POST "$BASE/__mock/state" -H 'Content-Type: application/json' -d '{"error503":true,"delayMs":300}'
curl -s -X POST "$BASE/__mock/reset"
```

Состояние (режим, `current`, ручной черновик, настройки random, сбои) — на сервере.
После каждого изменения оно атомарно пишется в `MOCK_STATE_FILE` и восстанавливается при
перезапуске процесса/`docker restart`. В Docker файл лежит в слое контейнера
(`/app/.state/state.json`, без named volume): пересоздание контейнера возвращает дефолты.
Перед тестовым прогоном после ручных экспериментов — `POST /__mock/reset`.

## Как это влияет на `risk_score` и тарифы

`RiskService` (backend) считает: `base = min(100, 6 × Σ threatLevel)`,
`score = min(100, base + cargoFactor)`, где `cargoFactor` = 0 / 10 / 20 / 30 для ценности
груза < 1000 / ≥ 1000 / ≥ 5000 / ≥ 20000 CAPS; уровни: ≥ 30 — средний, ≥ 60 — высокий,
≥ 80 — критический. `asOf` старше 24 ч → `riskStatus = "STALE"` (пометка «Данные об угрозах
устарели»), иначе `OK`; недоступность/невалидный ответ → `NA` («Н/Д, требует пересчёта»).

| Сценарий | Σ уровней | score при грузе 1000 | Итог |
|---|---:|---:|---|
| Дефолт `PRIMM-NIPTON → NIPTON-NOVAC` | 4 + 3 = 7 | 42 + 10 = 52 | «Средний» (как в текущих e2e) |
| Пресет «Хаос» на том же маршруте | 5 + 5 = 10 | 60 + 10 = 70 | «Высокий риск» |
| Пресет «Спокойно» | 0..1 на участок | 12–22 (2 участка) | «Низкий» |
| Неизвестный сегмент (нет в карте) | +2 | +12 к base | риск считается, не `NA` |
| Ручной `asOf` = сейчас − 25 ч | — | как обычно | `STALE`, «данные устарели» |
| `error503:true` / `delayMs ≥ 2000` | — | — | риск `NA`, тарифы Н/Д (таймаут 2 с) |

- **Уровни 4–5 на нескольких участках → высокий риск.** Один участок уровня 4 добавляет
  к base 24 балла; комбинация 4–5 на двух и более участках быстро выводит score к 60+.
- Дефолтные значения сохранены, поэтому существующие сценарии (например, Primm → Novac,
  груз 1000 → 52) не меняются.
- Новый сегмент, отсутствующий в `mappings/threats.json`, получает `threatLevel 2` и
  `["RAIDERS"]` → `+12` к base; backend не уходит в `NA`.
- Если backend не смог получить/разобрать отчёт (503, таймаут, `asOf` без offset, нет
  запрошенного сегмента, дубль сегмента, пустые `threats`, уровень вне 0..5) — `NA`.

**NCR.** `NcrCheckpointClient.quote` принимает котировку, только если `gateCode` совпал,
`name` непустой, `0 ≤ amount ≤ 1e9` (≤2 знаков), `currency` из `[A-Z]{3,8}` и `asOf`
не старше 24 ч. Иначе котировка недоступна: в UI «Данные NCR недоступны. Пошлина останется
неподтверждённой». Поэтому старый `asOf` в ручном режиме даёт одновременно `STALE` по риску
и Н/Д по тарифам; неизвестный код КПП (404), 503 и таймаут — тоже Н/Д.

Значения по умолчанию для NCR: `MOJAVE_OUTPOST` — 80, `CAMP_SEARCHLIGHT` — 120,
`HOOVER_DAM` — 240, `currency: "CAPS"`, `asOf` — общий с `/threats`.

## Новые сегменты и устойчивость к расширению карты

- Карта — `mock-integrations/mappings/threats.json`, поле `response.jsonBody.segments`
  (исходный WireMock-формат; plain `{asOf, segments}` и массив мэппингов тоже понимаются).
- Сервер перечитывает файл на каждом `/threats`, `/__mock/state` и случайном тике.
  В compose `./mock-integrations/mappings` смонтирован в `/app/mappings` (ro) — правка
  на хосте подхватывается без пересборки и перезапуска.
- Новый сегмент сразу появляется в `current`, в UI и ручной форме; при ручном режиме получает
  значения из карты, в случайном — участвует в следующих тиках. Существующие ручные правки
  не затираются; удалённые из карты сегменты из состояния автоматически не удаляются.
- Запрос сегмента, которого нет ни в карте, ни в состоянии: `{segment, threatLevel:2,
  threats:["RAIDERS"]}` — в состояние он не добавляется.
- Битый/недоступный `threats.json`: предупреждение в лог, используется последняя удачная
  конфигурация, а при её отсутствии — встроенная копия четырёх базовых сегментов.
- Ручная форма принимает только известные сегменты (иначе 400); добавлять новые — через карту.

## Ограничения

- Только локальный/тестовый стенд: без авторизации, TLS и rate-limit; CORS открыт (`*`).
- Один процесс и один файл состояния; не для нескольких реплик. Файл состояния в Docker —
  без named volume (пересоздание контейнера сбрасывает к дефолтам).
- Нет совместимости с WireMock Admin API (`/__admin/...`): e2e-тесты глобальные заглушки
  и раньше не меняли; Java-интеграционные тесты используют собственный WireMock и
  `mappings/*.json` — их это не затрагивает. Скрипты, ходившие в `/__admin`, нужно перевести
  на `/__mock/*`.
- Случайность — `Math.random()`; «отличие от предыдущего» гарантируется только когда диапазон
  позволяет (при `levelMin == levelMax` уровень не меняется и т. п.).
- `threats` всегда непустой (требование контракта): даже уровень 0 получает метки из
  «низкого» пула; «отсутствие угроз» не моделируется.
- Ручной `asOf` не ограничен по давности/будущему. Дефолт `2287-10-21` — дата в будущем,
  backend считает её свежей (`OK`); старый `asOf` → `STALE`/Н/Д (см. выше).
- Задержка `delayMs` действует на все внешние вызовы, включая 404; > 2000 мс приводит к
  таймауту backend-клиента (это ожидаемый сценарий деградации, а не «медленный ответ»).
- UI обновляется polling'ом раз в 1 с: тики чаще 1 с могут визуально «проскакивать»,
  серверные значения при этом актуальны.
- Лимиты: ≤ 200 сегментов на запрос `/threats`; ≤ 20 угроз на участок (метка ≤ 48 символов);
  тело запроса ≤ 1 MiB; `delayMs` ≤ 10000; `intervalSec` 1..120; `amount` ≤ 1e9, ≤ 2 знаков.
- Пресет и `POST /__mock/manual` перезаписывают ручной черновик; не отправленные правки
  формы при пресете/сбросе теряются. `ncr-tolls.json` (mustache-шаблон WireMock) не парсится:
  имена и тарифы КПП заданы в `server.js` (`GATES`, 80/120/240) и меняются через UI/manual.

## Проверка

- `node --check mock-integrations/server.js`, `node --check mock-integrations/public/app.js` — OK.
- `node --test mock-integrations/test/` — 13/13 тестов (дефолты, `/threats` с дублями/неизвестным
  сегментом, `/ncr/tolls`, ручной режим и валидация, пресеты, random-тик/пауза/тик-сейчас,
  задержка/503, сброс, перечитывание карты, персистентность, UI-статика).
- Playwright-сценарий пульта (headless Chromium, локальный сервер на 8090): ручной ввод через
  форму, фильтры, random-тик с интервалом 2 с, пауза/возобновление, возврат в manual,
  пресет «Хаос», сброс, 503, `asOf −25 ч`, отсутствие ошибок консоли; скриншоты — в этом
  каталоге.
- `docker compose config --quiet` — OK; `docker compose build mock-intel` — образ собран;
  контейнер на отдельном порту 18090 — `healthy`, дефолты и random работают.
- Проверочный `curl`: `/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC` → уровни 4 и 3;
  `/threats?segments=NEW-SEGMENT` → 2 / `RAIDERS`; `/ncr/tolls/CAMP_SEARCHLIGHT` → 120 CAPS;
  `/ncr/tolls/UNKNOWN` → 404; `GET /` → 200 HTML.

Во время проверки существующие контейнеры (`mpi-mock-intel-1`, `mpi-e2e-*`, backend/frontend)
не останавливались. 98 Playwright-тестов и Java-интеграционные тесты в рамках задачи не
запускались; сохранение дефолтов для них проверено автотестами мока.

## Связанные документы

- [mock-integrations/README.md](../mock-integrations/README.md) — полный справочник API, режимов и ограничений.
- [mappings/threats.json](../mock-integrations/mappings/threats.json), [mappings/ncr-tolls.json](../mock-integrations/mappings/ncr-tolls.json).
- Backend: [WastelandIntelClient.java](../backend/src/main/java/com/karavany/risk/WastelandIntelClient.java),
  [RiskService.java](../backend/src/main/java/com/karavany/risk/RiskService.java),
  [NcrCheckpointClient.java](../backend/src/main/java/com/karavany/operations/NcrCheckpointClient.java).
- [docker-compose.yml](../docker-compose.yml) — сервис `mock-intel`.
