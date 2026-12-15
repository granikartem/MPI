# REC-05 / RL-1 / UC-14, UC-16, UC-17, UC-19: полевой клиент без связи и перезапуск клиента

Вид: [5.2.10](../../docs/TestPlan.md#5210-failure-and-recovery-testing-тестирование-отказов-и-восстановления-работы), п. 6,
строка REC-05 [протокола 7.4.10](../../docs/TestPlan.md#7410-протокол-отказов-и-восстановления-работы-5210);
эмуляция устройства — [TestPlan 8.1](../../docs/TestPlan.md#81-base-system-hardware-базовое-аппаратное-обеспечение).
Продолжение — [REC-06](REC-06-pipboy-network-break.md) на том же экземпляре браузера и той же очереди.
Стенд и общие команды — [README](README.md).

## Ожидаемое поведение

- Без связи караван-мастер фиксирует этапы рейса, контрольную точку и инцидент; каждое событие
  получает идентификатор на устройстве и встаёт в локальную очередь, ввод не ждёт сервер (RL-1, SAD 9).
- Очередь и идентификаторы переживают перезагрузку страницы и перезапуск браузера без очистки
  данных профиля: после перезапуска в очереди те же события с теми же `eventId` в том же порядке.
- Пока связи нет, ни одно событие не помечается доставленным и не исчезает из очереди.

## Где на самом деле хранится очередь

TestPlan 8.1 п. 4 и протокол 7.4.10 говорят об IndexedDB, диаграмма развёртывания SAD — об
«IndexedDB: очередь событий». В коде клиента очередь хранится в **`localStorage`** источника
`http://localhost:57173` (IndexedDB не используется):

| Очередь | Модуль | Ключ | Значение |
| --- | --- | --- | --- |
| Полевые события UC-16…UC-19 | `frontend/src/fieldQueue.ts` | `mpi.field.<userId>.<eventId>` | `{"requestId", "input": {"eventId", "kind", "occurredAt", "latitude", "longitude", "position"?, "note", "gate"?, "incident"?}, "queuedAt", "error"?}` |
| Подтверждение доставки UC-14 | `frontend/src/deliveryQueue.ts` | `mpi.delivery.<userId>.<requestId>` | `{"requestId", "data": {"eventId", "sealCode", "sealIntact", "recipient", "note", "deliveredAt", "latitude", "longitude"}, "error"?}` |

`eventId` создаётся `crypto.randomUUID()` в момент сохранения формы
(`frontend/src/components/FieldOperations.tsx:106`, `DeliverySection.tsx:40`); порядок отправки —
по `queuedAt`. Наблюдение ведётся в DevTools → Application → **Local Storage**, снимок очереди —
командой в Console (ниже). Расхождение документации с реализацией записано в дефекты.

Снимок очереди (DevTools → Console на вкладке клиента; результат попадает в буфер обмена,
вставить в файл каталога прогона):

```js
copy(JSON.stringify(Object.fromEntries(Object.keys(localStorage).filter(k => k.startsWith('mpi.'))
  .sort().map(k => [k, JSON.parse(localStorage.getItem(k))])), null, 2))
```

## 1. Исходное состояние

| № | Действие | Ожидаемое наблюдение |
| --- | --- | --- |
| 1.1 | `$DC ps`; `curl -s $MPITEST_API/api/health` | все службы `running`, `"status":"ok"` |
| 1.2 | Подготовка рейса: `python tests/failure/stand.py seed --state "$WORK/state-field.json"`, затем `python tests/failure/stand.py request --state "$WORK/state-field.json" --tag REC-05-B --ready` | заявка B в статусе READY, назначенный караван-мастер — `requests[0].masterLogin` |
| 1.3 | `$PG -c "select count(*) from trip_field_event where request_id = '<B>'"` | `0` |

## 2. Устройство Pip-Boy

Одно логическое устройство — отдельный экземпляр Chrome со своим каталогом профиля (8.1 п. 1:
очереди разных устройств не смешиваются; отдельный процесс позволяет перезапускать «устройство»,
не закрывая основной браузер):

```bash
export PIPBOY_DIR="$(cygpath -w "$TEMP")\\mpitest-pipboy-01"
"/c/Program Files/Google/Chrome/Application/chrome.exe" --user-data-dir="$PIPBOY_DIR" --no-first-run --new-window http://localhost:57173 &
```

1. Дождаться загрузки оболочки клиента (форма «Вход в систему»).
2. F12 → Device Mode (Ctrl+Shift+M) → Dimensions → Edit… → Add custom device:
   «Pip-Boy 256×128» — 256 × 128, Device pixel ratio 1, User agent type Mobile (сенсорный ввод);
   «Pip-Boy 512×256» — 512 × 256, DPR 1, Mobile. Выбрать «Pip-Boy 256×128», масштаб 100%
   (если DevTools уменьшает изображение — проверка всё равно на фактическом viewport, масштаб
   записать в протокол).
3. Network → Throttling → Add… → Custom profiles:
   «Pip-Boy Online» — Download 10240 kbit/s, Upload 10240 kbit/s, Latency 100 ms;
   «Pip-Boy ограниченная» — 256 kbit/s, 256 kbit/s, Latency 1000 ms.
   Offline — встроенный профиль.
4. Войти караван-мастером рейса B (логин из `state-field.json`, пароль — поле `password`),
   нажать «Открыть терминал диспетчера» (путь `/requests`), открыть карточку рейса B, блок «Этапы рейса и полевой журнал». Профиль сети — «Pip-Boy Online».
5. В Console выполнить `JSON.parse(localStorage.getItem('x') ?? 'null')` — проверка, что Console
   открыт на вкладке клиента; снимок очереди — пустой объект `{}`.

Записать в протокол: версия Chrome (`chrome://version`), устройство, DPR, масштаб, сетевой профиль,
`userId` караван-мастера (Console: `Object.keys(localStorage)` после первого события или
`fetch('/api/auth/me').then(r => r.json()).then(console.log)` до отключения связи).

## 3. Фиксация событий без связи

```bash
mark "REC-05 offline"
```

Network → Throttling → **Offline** (в шапке DevTools появится предупреждающий значок). Далее в
карточке рейса B, не перезагружая страницу:

| № | Действие (UC) | Шагов (US-1) | Ожидается |
| --- | --- | --- | --- |
| 3.1 | «Отметить загрузку» → «Сохранить событие» (UC-16) | записать | Строка «Загрузка · ожидает синхронизации»; ключ `mpi.field.<userId>.<eventId>` с `kind: LOADED` |
| 3.2 | «Отметить выход» → «Сохранить событие» (UC-16) | записать | «Выход · ожидает синхронизации»; ключ с `kind: DEPARTED`; доступны действия движения |
| 3.3 | «Отметить <первая контрольная точка>» → «Сохранить событие» (UC-17), если у маршрута есть контрольные точки | записать | В таблице этапов у точки «В очереди»; ключ с `kind: CHECKPOINT`, `position` |
| 3.4 | «Сообщить об инциденте» → тип, тяжесть `LOW` (минимальная), описание, координаты вручную → «Сохранить событие» (UC-19) | записать | «Инцидент · ожидает синхронизации»; ключ с `kind: INCIDENT` и блоком `incident` |

После каждого действия обновить вкладку Application → Local Storage. Через 30 с (два цикла
отправки по 15 с) убедиться, что ни один ключ не исчез и ни в одном нет поля `error`: клиент
не пытается отправлять при `navigator.onLine === false` (`fieldQueue.ts`, функция `flush`).

```js
// Console: число событий и идентификаторы в порядке отправки
Object.keys(localStorage).filter(k => k.startsWith('mpi.field.')).map(k => JSON.parse(localStorage.getItem(k)))
  .sort((a, b) => a.queuedAt - b.queuedAt).map(e => `${e.input.kind} ${e.input.eventId}`)
```

Сохранить снимок очереди в `$WORK/rec05-queue-offline.json` и снимок экрана `$WORK/rec05-offline.png`.
Сервер событий не получил: `$PG -c "select count(*) from trip_field_event where request_id = '<B>'"` — `0`.

Повторить действие 3.1 на устройстве «Pip-Boy 512×256» не требуется: вторая конфигурация
проверяется в 5.2.11 (CFG) и 5.2.4 (UI); здесь записать только, что на 256×128 все кнопки
шагов 3.1–3.4 видны без горизонтальной прокрутки (или перечислить, какие нет).

## 4. Перезагрузка страницы без связи

```bash
mark "REC-05 reload offline"
```

F5 при включённом Offline.

Ожидается по 8.1 и SAD 9: оболочка клиента загружается с устройства, очередь отображается.
Прогноз по коду: у клиента нет service worker и манифеста PWA (`frontend/index.html`, `vite.config.ts`,
`package.json`), поэтому Chrome покажет страницу «Нет подключения к интернету» — оболочка с устройства
не загружается. Фактический результат записать как есть, при прогнозируемом исходе — дефект
(SAD 9 «Оболочка приложения хранится на устройстве», TestPlan 8.1 п. 1; влияет на RL-1:
открыть рейс без связи после перезапуска нельзя).

Очередь при этом не теряется — проверяется в шаге 5.

## 5. Перезапуск клиента без очистки данных профиля

```bash
mark "REC-05 close pipboy"
```

1. Закрыть окно экземпляра Chrome устройства (крестик окна). Экземпляр с отдельным
   `--user-data-dir` завершается вместе с последним окном; основной браузер не затрагивается.
2. ```bash
   mark "REC-05 start pipboy"
   "/c/Program Files/Google/Chrome/Application/chrome.exe" --user-data-dir="$PIPBOY_DIR" --no-first-run --new-window http://localhost:57173/requests &
   ```
3. Сразу открыть DevTools → Application → Local Storage → `http://localhost:57173`.
   Настройки сети DevTools при перезапуске сбрасываются, страница загрузится по сети. Cookie
   сессии `JSESSIONID` — сеансовая и при закрытии экземпляра удаляется, поэтому клиент
   покажет форму входа и **отправлять очередь не начнёт**: отправка работает только у вошедшего
   пользователя (`useFieldQueue` в `frontend/src/pages/Console.tsx:150`).
4. Сохранить снимок очереди в `$WORK/rec05-queue-restart.json` и сравнить с предыдущим:

```bash
python - "$WORK/rec05-queue-offline.json" "$WORK/rec05-queue-restart.json" <<'PY'
import json, sys
a, b = (json.load(open(p, encoding="utf-8")) for p in sys.argv[1:3])
order = lambda q: [v["input"]["eventId"] for k, v in sorted(q.items(), key=lambda kv: kv[1].get("queuedAt", 0)) if k.startswith("mpi.field.")]
print("до:   ", order(a)); print("после:", order(b))
print("совпадает" if a == b else "РАЗЛИЧАЕТСЯ")
PY
```

Ожидается: «совпадает» — те же ключи, `eventId`, порядок и содержимое.
Если экземпляр восстановил сессию и успел отправить очередь (ключи исчезли), шаг считается
выполненным по серверным данным: идентификаторы `trip_field_event.event_id` рейса B должны
совпасть с `eventId` снимка `rec05-queue-offline.json`, а условие «не отправлять без связи»
проверено шагом 3; в протоколе отметить отклонение от сценария.

Не входить в систему — продолжение в [REC-06](REC-06-pipboy-network-break.md).

## Строка протокола 7.4.10

| Поле | Источник |
| --- | --- |
| Кейс / воздействие | REC-05 / Offline (DevTools) и перезапуск экземпляра Chrome устройства (`timeline.txt`) |
| Проверяемая операция | Создать локальные события 3.1–3.4, перезагрузить страницу, перезапустить клиент |
| Ожидается | Очередь и идентификаторы сохранены |
| Фактический результат и время | число и `eventId` до/после (`rec05-queue-offline.json`, `rec05-queue-restart.json`, вывод сравнения); результат перезагрузки без связи (шаг 4); число шагов 3.1–3.4 |
| Статус / доказательство | Пройден при совпадении снимков и отсутствии отправки без связи; результат шага 4 оценивается отдельно (дефект PWA не отменяет сохранность очереди, но записывается). Доказательство: снимок Local Storage (вместо «снимка IndexedDB» шаблона), снимки экрана |

Ограничения эмуляции (8.1): характеристики ARM-устройства, память 1 ГБ и автономность не
подтверждаются; очередь в `localStorage` ограничена квотой источника (около 5 МБ в Chrome) —
объём очереди за 3 ч без связи (Vision 9.2, SAD) этим сценарием не проверяется.
