# Эксплуатационная часть безопасности: SEC-05, профиль ZAP, ручные проверки

Вид: [5.2.9 тест-плана](../../docs/TestPlan.md#529-security-and-access-control-testing-тестирование-безопасности-и-прав-доступа),
пункты 6–7 техники; форма результата — [протокол 7.4.9](../../docs/TestPlan.md#749-протокол-безопасности-и-прав-доступа-529)
(строка SEC-05 и «сводка сканирования»). Автоматические тесты матрицы ролей (`*AccessTest`, SEC-01…04) —
в `backend/src/test/java/com/karavany/security/`; статический анализ (SpotBugs + FindSecBugs,
`npm audit`, OWASP Dependency-Check) — в сборке, сюда не входит. Версия чек-листа 1.0 от 13.12.2026.

## 1. SEC-05 / RL-4, SRS 3.6.4, SAD 3.3, 7: адреса прослушивания, SSH-туннель и HTTPS на «Гелиосе»

**Стенд: Гелиос (недоступен в этой среде).** Параметры `{USER}`, `{HELIOS}`, `{SSH_PORT}`, `{PG_PORT}`,
`{MONGO_PORT}`, `{API_PORT}`, `{MOCK_PORT}`, `{HTTPS_PORT}`, `{LOCAL_PORT}` — как в
[INSTALL-checklist](../install/INSTALL-checklist.md#02-параметры-которые-задаёт-deployment-manager).
Предусловие — выполнен INSTALL-01 (все компоненты запущены по инструкции D-01…D-12).

Ожидаемое по SAD 3.3/7 и критерию 5.2.9: backend и базы данных слушают только `127.0.0.1`; извне
доступен только HTTPS; по TestPlan 5.2.9/5.2.12 клиент открывается через SSH-туннель. Сканирование
портов «Гелиоса» (`nmap` и т. п.) не выполняется — проверяются только порты проекта собственными
командами учётной записи.

| № | Предусловие | Действие | Ожидаемый результат | Наблюдение |
| --- | --- | --- | --- | --- |
| SEC-05.1 | Сессия SSH на «Гелиосе» | `sockstat -4 -6 -l -u $(id -u)` | Строки только для `java` (`127.0.0.1:{API_PORT}`, `127.0.0.1:{MOCK_PORT}`), `postgres` (`127.0.0.1:{PG_PORT}`), `mongod` (`127.0.0.1:{MONGO_PORT}`), `nginx` (`127.0.0.1:{HTTPS_PORT}`); ни одной строки с `*:` или `0.0.0.0`/`::` | полный вывод `sockstat` в приложение |
| SEC-05.2 | То же | `grep -E 'listen_addresses|^port' {BASE}/data/pg/postgresql.conf`; `grep -v '^#' {BASE}/data/pg/pg_hba.conf`; `ps -o args -p $(cat {BASE}/run/mongod.pid)`; `grep SERVER_ADDRESS {BASE}/config/karavany.env` | `listen_addresses = '127.0.0.1'`; в `pg_hba.conf` нет `trust`, только `scram-sha-256` с `127.0.0.1/32`; у `mongod` — `--bind_ip 127.0.0.1`; `SERVER_ADDRESS=127.0.0.1` | выдержки файлов |
| SEC-05.3 | Рабочий компьютер вне «Гелиоса», туннеля нет | `curl -m 5 -s -o /dev/null -w '%{http_code}\n' http://{HELIOS}:{API_PORT}/api/health`; то же для `{HTTPS_PORT}` по `https://` | соединение не устанавливается (код `000`, «Connection refused» или таймаут) для каждого порта проекта | вывод команд |
| SEC-05.4 | Туннель поднят: `ssh -p {SSH_PORT} -N -L {LOCAL_PORT}:127.0.0.1:{HTTPS_PORT} {USER}@{HELIOS}` | `curl -sk https://localhost:{LOCAL_PORT}/api/health`; браузер `https://localhost:{LOCAL_PORT}` | `"status":"ok"`; форма входа клиента | ответ, снимок |
| SEC-05.5 | Туннель поднят | `openssl s_client -connect localhost:{LOCAL_PORT} -servername localhost </dev/null 2>/dev/null \| openssl x509 -noout -subject -issuer -dates`; `openssl s_client -connect localhost:{LOCAL_PORT} -tls1_1 </dev/null`; то же с `-tls1_2` | сертификат D-11, срок действия не истёк; TLS 1.1 — рукопожатие отклонено; TLS 1.2 — успешно (Vision 9.4: TLS 1.2+) | вывод, срок сертификата |
| SEC-05.6 | Туннель поднят, вход выполнен | DevTools → Network → ответ `POST /api/auth/login`: заголовок `Set-Cookie` | `JSESSIONID` с атрибутами `HttpOnly` и `Secure` | заголовок целиком |
| SEC-05.7 | Туннель поднят | `curl -s -o /dev/null -w '%{http_code}\n' http://localhost:{LOCAL_PORT}/` (HTTP на HTTPS-порт) | `400` от nginx («plain HTTP request was sent to HTTPS port»), данных приложения нет | код |
| SEC-05.8 | Сессия SSH; «Гелиос» многопользовательский | `mongosh --port {MONGO_PORT} --quiet --eval 'db.getSiblingDB("karavany").audit_event.countDocuments({})'` без учётных данных; `psql -h 127.0.0.1 -p {PG_PORT} -U karavany -d karavany -w -c 'select 1'` без пароля | обе команды отказывают в доступе: петлевой адрес не изолирует проект от других учётных записей того же сервера, поэтому хранилища должны требовать аутентификацию | вывод |
| SEC-05.9 | Сразу после установки | Вход `admin` / `admin` через туннель, затем `GET /api/organizations` | Либо вход по паролю из миграции V7 невозможен, либо до смены пароля операции недоступны; инструкция установки содержит шаг смены пароля суперпользователя | ответ, шаг инструкции |

Прогноз по коду и документации (подтверждается или отклоняется фактом, при подтверждении —
находка в сводке раздела 4):

- SEC-05.2: `backend/src/main/resources/application.yml` не задаёт `server.address`, адрес
  зависит только от переменной `SERVER_ADDRESS` инструкции; без неё Tomcat слушает все интерфейсы.
- SEC-05.6: Tomcat ставит `Secure` только для запросов, которые сам считает защищёнными; за nginx
  без `server.forward-headers-strategy` (в `application.yml` не задан) и без
  `server.servlet.session.cookie.secure` приложение видит HTTP — вероятен `JSESSIONID` без `Secure`.
- SEC-05.8: в инструкции и SAD нет настройки аутентификации MongoDB; `mongod` по умолчанию её не требует.
- SEC-05.9: `AuthService.login` не проверяет `must_change_password` (`backend/src/main/java/com/karavany/security/AuthService.java:44–81`),
  флаг только возвращается клиенту (`AuthController.CurrentUserResponse.mustChangePassword`); вход
  `admin`/`admin` даёт полный доступ суперпользователя до смены пароля.
- SAD 3.3 «наружу сетевой фильтр пропускает единственный порт HTTPS» (pf, :443) и TestPlan 5.2.9
  «доступ через SSH-туннель» описывают разные схемы; ожидаемый результат SEC-05.3 соответствует
  схеме с туннелем. Если на «Гелиосе» принята схема SAD (pf + :443), строка SEC-05.3 меняется на
  «доступен только 443/TCP» с утверждением Deployment Manager.

### 1.1 Локальный эквивалент SEC-05 (стенд Docker)

Подтверждает только привязку опубликованных портов стенда; платформу «Гелиоса» не заменяет.

```bash
export MSYS_NO_PATHCONV=1
export MPITEST_PG_PORT=58432 MPITEST_MONGO_PORT=58027 MPITEST_MOCK_PORT=58089 MPITEST_API_PORT=58080 MPITEST_WEB_PORT=58173
export DCS="docker compose -p mpitest-sec -f docker-compose.yml -f tests/failure/docker-compose.test.yml"
$DCS up -d --build
netstat -ano | grep LISTENING | grep -E ":(58432|58027|58089|58080|58173) "   # только 127.0.0.1:<порт>
docker port mpitest-sec-backend-1                                              # 8080/tcp -> 127.0.0.1:58080
docker exec mpitest-sec-mongo-1 mongosh --quiet --eval 'db.getSiblingDB("karavany").audit_event.countDocuments({})'
```

Последняя команда на стенде выполнится без учётных данных — это ожидаемо для стенда (MongoDB из
`docker-compose.yml` без `--auth`) и подтверждает прогноз SEC-05.8 для конфигурации по умолчанию.
Проектный `docker-compose.yml` без файла переопределения публикует PostgreSQL (пароль
`karavany`), MongoDB без аутентификации и backend на всех интерфейсах — для стенда разработчика
это записывается как находка уровня Low с решением «принять для стенда, не переносить на «Гелиос»».

## 2. Профиль ZAP для тестового контура

ZAP запускается **только** по собственному стенду `mpitest-sec` (5.2.9, п. 7). Образ —
`zaproxy/zap-stable` (ZAP 2.15+, TestPlan 8.3). Контейнер ZAP подключается к сетевому пространству
контейнера web-клиента (`--network container:mpitest-sec-frontend-1`), поэтому видит клиент как
`http://localhost:5173`: Vite 5.4.21 отвечает «Blocked request. This host is not allowed» на чужие
имена хостов, а `/api/*` Vite сам проксирует в backend, так что API сканируется через тот же адрес.

Подготовка учётной записи сканера (диспетчер отдельной организации; `admin` не используется):

```bash
python tests/failure/stand.py --api http://localhost:58080 seed --state tests/security/zap/state.json
python -c "import json;s=json.load(open('tests/security/zap/state.json',encoding='utf-8'));print(s['users']['DISPATCHER'][0]['login'], s['password'])"
```

### 2.1 Пассивный профиль (baseline)

```bash
docker run --rm --name mpitest-zap-baseline --network container:mpitest-sec-frontend-1 \
  -v "$(pwd -W)/tests/security/zap:/zap/wrk:rw" -t zaproxy/zap-stable \
  zap-baseline.py -t http://localhost:5173 -j -m 3 -g baseline.conf -r baseline.html -J baseline.json -w baseline.md
echo "exit=$?"     # 0 — нет WARN/FAIL; 1 — есть FAIL; 2 — есть WARN; 3 — ошибка запуска
```

`-j` — AJAX-паук (SPA строит переходы в JavaScript), `-m 3` — 3 минуты паука, `-g baseline.conf`
при первом прогоне создаёт файл правил (все `WARN`). После разбора находок (раздел 3) правила, по
которым находка отклонена с обоснованием, переводятся в `IGNORE`, а правила, нарушение которых
недопустимо (заголовки безопасности, cookie), — в `FAIL`; дальнейшие прогоны —
с `-c baseline.conf` вместо `-g`. Пассивный профиль не меняет данных стенда.

### 2.2 Активный профиль с аутентификацией (Automation Framework)

Готового OpenAPI-описания у backend нет (springdoc не подключён), поэтому `zap-api-scan.py`
(`-f openapi`) неприменим без ручного описания API; вместо него — план
[af-karavany.yaml](zap/af-karavany.yaml): вход JSON-запросом на `/api/auth/login`, затравка
эндпоинтов, обычный и AJAX-паук, пассивное и активное сканирование под диспетчером, отчёты HTML и JSON.

```bash
docker run --rm --name mpitest-zap-af --network container:mpitest-sec-frontend-1 \
  -e ZAP_USER=<логин диспетчера> -e ZAP_PASS=<пароль> \
  -v "$(pwd -W)/tests/security/zap:/zap/wrk:rw" zaproxy/zap-stable \
  zap.sh -cmd -autorun /zap/wrk/af-karavany.yaml
ls tests/security/zap/af-report.html tests/security/zap/af-report.json
```

Активное сканирование отправляет вредные полезные нагрузки и создаёт данные: после прогона
стенд удаляется целиком (`$DCS down -v`). Отчёты и `state.json` в `tests/security/zap/` — артефакты
прогона, прикладываются к протоколу 7.4.9 и не коммитятся без решения пользователя.

### 2.3 Что считать находкой

Находка — каждое предупреждение ZAP (alert) с уникальной парой «правило (pluginId) — URL/параметр»
уровня High, Medium или Low; Informational фиксируется в отчёте, но разбирается только если касается
сессии, аутентификации или раскрытия данных. Группировка: один дефект на правило и причину, а не на
URL. Отдельно от ZAP находками являются расхождения ручных проверок (SEC-05, раздел 3.1).

Не являются находками поставки (отклоняются с обоснованием, но вносятся в сводку):

- признаки dev-сервера Vite (`/@vite/client`, HMR, отсутствие сжатия, исходные модули `/src/*.tsx`):
  на «Гелиосе» клиент отдаёт nginx из `vite build` (D-11) — такая находка проверяется повторно
  на «Гелиосе» вручную, а не принимается на веру;
- отсутствие HTTPS и `Secure` на стенде: стенд работает по HTTP, проверка переносится в SEC-05.5/05.6.

Ожидаемые кандидаты по анализу кода (не подтверждены, перечислены, чтобы не потерять при разборе):
отсутствие `Content-Security-Policy` (10038), `X-Content-Type-Options` (10021) и защиты от фрейминга
(10020) в ответах backend — Spring Security и фильтр заголовков не подключены; `JSESSIONID` без
`SameSite` (10054); открытые `/actuator/health` и `/actuator/info` на backend (за nginx не проксируются).

## 3. Подтверждение и отклонение находок

Для каждой находки:

1. **Воспроизвести** вне ZAP: `curl -si` с тем же методом, путём, телом и cookie, либо браузером;
   сохранить запрос и ответ. Невоспроизводимая — «Отклонена: не воспроизводится» с приложенной
   попыткой.
2. **Отнести к поставке**: проявляется ли на конфигурации «Гелиоса» (nginx + `java -jar`, HTTPS через
   туннель) или только на стенде разработчика. Только стенд — «Отклонена: не относится к поставке»
   со ссылкой на шаг инструкции, который это устраняет, и строкой SEC-05, которая это проверяет.
3. **Определить severity** проекта по влиянию, а не по уровню ZAP: Critical — раскрытие или
   изменение данных чужой организации, обход аутентификации, выполнение кода; High — компрометация
   сессии или учётных данных, раскрытие данных своей организации без прав роли; Medium — условия
   для атак на клиента (отсутствие CSP при наличии точки внедрения, `SameSite`, `Secure`); Low —
   защитные заголовки без практической эксплуатации, раскрытие версий; Info — прочее.
4. **Подтверждённая** — дефект в журнале 7.3 со ссылкой на правило (ZAP pluginId, CWE, OWASP Top 10
   2021), запрос-ответ воспроизведения и severity. Подтверждённые High и выше устраняются до релиза
   (критерий 5.2.9), остальные закрываются дефектом или отклоняются с письменным обоснованием.
5. **Отклонённая** — обоснование одним абзацем: почему не применимо или не эксплуатируемо,
   кто принял решение, дата; правило переводится в `IGNORE` в `baseline.conf` только после этого.

### 3.1 Ручные проверки (дополняют ZAP)

Выполняются на стенде `mpitest-sec` под пользователями организации из `state.json` и второй
организации (второй `stand.py seed --state tests/security/zap/state-b.json`).

| № | Проверка | Действие | Ожидается | Требование |
| --- | --- | --- | --- | --- |
| SEC-M-01 | Перебор пароля | 20 неудачных `POST /api/auth/login` подряд одному логину, затем верный пароль | После порога попытки замедляются или учётная запись временно блокируется; каждая неудача — `LOGIN_FAILED` в аудите | FR-26, RL-4 |
| SEC-M-02 | Фиксация сессии | Запомнить `JSESSIONID` до входа (получить cookie запросом `/api/auth/me`), войти, сравнить | После входа выдаётся новый идентификатор сессии | FR-26 |
| SEC-M-03 | Выход | `POST /api/auth/logout`, затем `GET /api/requests/registry` со старым cookie | `401` | FR-26 |
| SEC-M-04 | Деактивированный пользователь с открытой сессией | Диспетчер деактивирует пользователя B, пока у B открыта сессия; запрос B | `401`, сессия B недействительна | FR-30 |
| SEC-M-05 | Подмена типа содержимого (CSRF) | `POST /api/requests` с `Content-Type: text/plain` и cookie диспетчера | `415`, заявка не создана | SRS 2.4 |
| SEC-M-06 | Доступ к объекту чужой организации из браузера | Под диспетчером A открыть `/requests` и подставить в запрос карточки идентификатор заявки B (DevTools → «Edit and Resend») | `404`, данных B нет | FR-24 |
| SEC-M-07 | Сообщения об ошибках | Запросы с неверным UUID, неверным JSON, превышением длины поля | `400` с сообщением на русском без трассировки стека, имён классов и SQL | SRS 2.4 |
| SEC-M-08 | Раскрытие в аудите и журналах | `docker logs mpitest-sec-backend-1`, выгрузка `audit_event` после входа и сброса пароля | Пароли и хэши паролей не попадают ни в журнал, ни в аудит | RL-4, SAD 3.4 |

## 4. Сводка сканирования и ручных проверок (форма записи)

Одна строка — одна находка; переносится в «отдельную сводку сканирования» протокола 7.4.9.

| № | Находка (источник, правило, URL/параметр) | Подтверждение (как воспроизведено / почему отклонено) | Severity | Дефект | Состояние |
| --- | --- | --- | --- | --- | --- |
| F-01 | `{ZAP baseline / AF / ручная SEC-NN; pluginId, CWE; метод и путь}` | `{curl/браузер; запрос-ответ; конфигурация, где проявляется}` | `{Critical/High/Medium/Low/Info}` | `{номер в журнале 7.3 или «—»}` | `{Открыта / Исправлена (ревизия) / Отклонена (обоснование, кто, дата) / Принята для стенда}` |

Шапка сводки: ревизия (коммит), версия образа `zaproxy/zap-stable` (`docker image inspect -f '{{index .RepoDigests 0}}' zaproxy/zap-stable`),
профили (baseline / AF), длительность, адрес стенда, учётная запись сканера, файлы отчётов.
Итог: `{число находок по severity}`, `{подтверждено/отклонено}`, `{High+ устранены: да/нет}`.

## 5. Уборка

```bash
$DCS down -v
docker ps -a --filter name=mpitest-sec      # пусто
docker ps -a --filter name=mpitest-zap      # пусто (контейнеры ZAP запускаются с --rm)
```
