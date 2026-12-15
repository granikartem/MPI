# Перечень INSTALL-01…INSTALL-05: установка, перезапуск, обновление, откат и повтор шагов

Вид: [5.2.12 тест-плана](../../docs/TestPlan.md#5212-installation-testing-тестирование-установки-и-обновления),
форма результата — [протокол 7.4.12](../../docs/TestPlan.md#7412-протокол-установки-и-обновления-5212).
Версия перечня 1.0 от 13.12.2026; ожидаемые результаты записаны до прогона.

## 0. Входная инструкция и её происхождение

План требует разбирать на шаги **deployment checklist и rollback plan** релизного пакета (5.2.12, п. 1).
В репозитории их нет:

- [SDP.md](../../docs/SDP.md) обещает «чек-лист развертывания и rollback plan» в релизном пакете
  v1.0.0 (строка 89), их утверждение Deployment Manager (строка 151) и «rollback checklist» в
  итерации I18 к `v1.0.0-rc.1` 29.11.2026 (строки 215, 236); на 13.12.2026 документов нет.
- [README.md](../../README.md) описывает только запуск стенда разработчика `docker compose up -d --build`
  (порты 5173, 8080, 5432, 27017, 8089, без HTTPS); ни «Гелиоса», ни обновления, ни отката в нём нет.
- [SAD.md](../../docs/SAD.md) 3.3, 7 и диаграмма [DEP_DeploymentView](../../docs/diagrams/sad/DEP_DeploymentView.puml)
  описывают целевое размещение, но не процедуру.

Это расхождение документации (дефект DOC, см. раздел 4). Чтобы перечень был проверяемым,
ниже составлена **рабочая инструкция D-01…D-15** из SAD 3.3/7, DEP_DeploymentView, TestPlan 8.2,
README, `backend/src/main/resources/application.yml` и `docker-compose.yml`. Каждый пункт
INSTALL ссылается на её шаги. До прогона на «Гелиосе» инструкцию утверждает Deployment Manager;
шаги, которые он изменит, переносятся сюда с новой версией перечня.

### 0.1 Противоречия источников, которые инструкция разрешает явно

| Вопрос | SAD 3.3, 7, DEP | TestPlan 8.2, 5.2.9, 5.2.12 | Решение в инструкции |
| --- | --- | --- | --- |
| Установка компонентов | пакеты FreeBSD (`pkg`), службы rc.d под системными пользователями — нужен root | компоненты «под учётной записью проекта» | вариант без root: компоненты из уже установленных пакетов (`pkg info`), запуск скриптами под учётной записью проекта; вариант SAD — только если Deployment Manager подтвердит root |
| Внешний доступ | nginx принимает HTTPS на :443, pf пропускает только TCP 443 | nginx на непривилегированном порту; клиент — «по HTTPS через SSH-туннель» | nginx слушает `127.0.0.1:{HTTPS_PORT}` (> 1024), доступ — только SSH-туннелем |
| Адрес backend | `127.0.0.1:8080` | — | `application.yml` не задаёт `server.address`, Tomcat по умолчанию слушает все интерфейсы; адрес и порт задаются переменными `SERVER_ADDRESS=127.0.0.1`, `SERVER_PORT={API_PORT}` |
| Версии хранилищ | PostgreSQL 16, MongoDB 7.0 (и SRS DC-4, DC-5) | 16 и 7.0 | 16 и 7.0; [Vision.md](../../docs/Vision.md) 9.2 указывает PostgreSQL 14, MongoDB 5.0 и Kafka 3.0 — расхождение (раздел 4) |
| ZFS | отдельные датасеты PostgreSQL, MongoDB и резервных копий | — | без root датасеты не создать: каталоги в домашнем каталоге проекта; наличие датасетов — вопрос инфраструктуры |
| Версия артефакта | `karavany-0.1.0.jar` | релизы `v0.x`…`v1.0.0` (SDP 4.2) | версия в `backend/build.gradle` — `0.1.0` и в текущей ревизии, и в `4d90d4d`; `/actuator/info` пуст (нет build-info). Версия опознаётся по SHA-256 артефакта и коммиту, записанным при сборке |

### 0.2 Параметры, которые задаёт Deployment Manager

`{USER}` — учётная запись проекта; `{HELIOS}` — адрес «Гелиоса»; `{SSH_PORT}`; `{BASE}` =
`$HOME/karavany`; порты из диапазона, разрешённого на «Гелиосе»: `{PG_PORT}`, `{MONGO_PORT}`,
`{API_PORT}`, `{MOCK_PORT}`, `{HTTPS_PORT}`; `{LOCAL_PORT}` — порт туннеля на рабочем компьютере.
Текущая версия — коммит `HEAD` ветки main (схема V1…V10), предыдущая совместимая — `4d90d4d`
(схема V1…V9; V10 добавлена в `b9f9e1e`).

### 0.3 Рабочая инструкция D-01…D-15

Стенд: «Гелиос» (недоступен в этой среде). Команды — `sh` на «Гелиосе» после
`ssh -p {SSH_PORT} {USER}@{HELIOS}`, если не сказано иное.

| Шаг | Действие | Наблюдаемый результат |
| --- | --- | --- |
| D-01 | `freebsd-version; pkg info -E 'openjdk21*' 'postgresql16-server*' 'postgresql16-client*' 'mongodb70*' 'nginx*'; java -version; psql --version; mongod --version; nginx -v` | FreeBSD 14.3-STABLE; пакеты установлены; Java 21, PostgreSQL 16.x, MongoDB 7.0.x, nginx 1.30.x (TestPlan 8.2) |
| D-02 | `mkdir -p {BASE}/releases {BASE}/config {BASE}/logs {BASE}/run {BASE}/data/pg {BASE}/data/mongo {BASE}/backup {BASE}/nginx/conf {BASE}/nginx/logs; chmod 700 {BASE}/config {BASE}/data` | каталоги созданы, `config` и `data` доступны только владельцу |
| D-03 | Копирование релизного пакета с рабочего компьютера: `scp -P {SSH_PORT} karavany-<ver>.tar.gz {USER}@{HELIOS}:{BASE}/releases/`, распаковка в `{BASE}/releases/<ver>/` (`karavany.jar`, `www/`, `mock-integrations/`, `wiremock-standalone-3.9.1.jar`, `SHA256SUMS`, `COMMIT`); `cd {BASE}/releases/<ver> && sha256 -c SHA256SUMS` | контрольные суммы совпадают; `COMMIT` — ожидаемый коммит |
| D-04 | Первичная инициализация PostgreSQL (только при установке): `initdb -D {BASE}/data/pg -E UTF8 --locale=C -U karavany -W`; в `postgresql.conf`: `listen_addresses = '127.0.0.1'`, `port = {PG_PORT}`; `pg_hba.conf` — только `host karavany karavany 127.0.0.1/32 scram-sha-256` | кластер создан |
| D-05 | Запуск PostgreSQL: `pg_ctl -D {BASE}/data/pg -l {BASE}/logs/pg.log -w start`; при установке: `createdb -h 127.0.0.1 -p {PG_PORT} -U karavany -E UTF8 karavany` | `pg_isready -h 127.0.0.1 -p {PG_PORT}` — accepting connections |
| D-06 | Запуск MongoDB: `mongod --dbpath {BASE}/data/mongo --bind_ip 127.0.0.1 --port {MONGO_PORT} --fork --logpath {BASE}/logs/mongod.log --pidfilepath {BASE}/run/mongod.pid` | `mongosh --port {MONGO_PORT} --quiet --eval 'db.adminCommand("ping").ok'` — `1` |
| D-07 | Запуск WireMock (тестовый контур, TestPlan 8.2): `nohup java -jar {BASE}/current/wiremock-standalone-3.9.1.jar --bind-address 127.0.0.1 --port {MOCK_PORT} --root-dir {BASE}/current/mock-integrations > {BASE}/logs/wiremock.log 2>&1 & echo $! > {BASE}/run/wiremock.pid` | `fetch -qo - http://127.0.0.1:{MOCK_PORT}/__admin/mappings` возвращает стабы `threats.json`, `ncr-tolls.json` |
| D-08 | Конфигурация `{BASE}/config/karavany.env` (права 600): `SERVER_ADDRESS=127.0.0.1`, `SERVER_PORT={API_PORT}`, `SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:{PG_PORT}/karavany`, `SPRING_DATASOURCE_USERNAME=karavany`, `SPRING_DATASOURCE_PASSWORD=…`, `SPRING_DATA_MONGODB_URI=mongodb://127.0.0.1:{MONGO_PORT}/karavany`, `INTEL_BASE_URL=http://127.0.0.1:{MOCK_PORT}`, `NCR_BASE_URL=http://127.0.0.1:{MOCK_PORT}` | файл существует, `ls -l` — `-rw-------`; копия хранится рядом с версией: `{BASE}/config/karavany.env.<ver>` |
| D-09 | Выбор версии: `ln -sfn {BASE}/releases/<ver> {BASE}/current` | `readlink {BASE}/current` — `<ver>` |
| D-10 | Запуск backend: `cd {BASE} && set -a && . config/karavany.env && set +a && nohup java -Xms512m -Xmx2g -jar current/karavany.jar > logs/backend.log 2>&1 & echo $! > run/backend.pid` | в `logs/backend.log` — Flyway `Successfully validated N migrations`, `Started KaravanyApplication`; `fetch -qo - http://127.0.0.1:{API_PORT}/api/health` — `"postgres":"up","mongo":"up","status":"ok"` |
| D-11 | nginx: `{BASE}/nginx/conf/nginx.conf` — `pid {BASE}/run/nginx.pid;`, `server { listen 127.0.0.1:{HTTPS_PORT} ssl; ssl_certificate …; ssl_certificate_key …; ssl_protocols TLSv1.2 TLSv1.3; root {BASE}/current/www; location / { try_files $uri /index.html; } location /api/ { proxy_pass http://127.0.0.1:{API_PORT}; } }`; сертификат: `openssl req -x509 -newkey rsa:2048 -nodes -days 365 -subj /CN=localhost -keyout {BASE}/nginx/conf/key.pem -out {BASE}/nginx/conf/cert.pem`; запуск `nginx -p {BASE}/nginx -c conf/nginx.conf` | `nginx -t -p {BASE}/nginx -c conf/nginx.conf` — syntax is ok; процесс запущен |
| D-12 | Доступ с рабочего компьютера: `ssh -p {SSH_PORT} -N -L {LOCAL_PORT}:127.0.0.1:{HTTPS_PORT} {USER}@{HELIOS}`; браузер `https://localhost:{LOCAL_PORT}` | форма входа клиента; `curl -sk https://localhost:{LOCAL_PORT}/api/health` — `status: ok` |
| D-13 | Остановка (обратный порядок): `nginx -p {BASE}/nginx -c conf/nginx.conf -s quit`; `kill $(cat {BASE}/run/backend.pid)` и ожидание завершения процесса; `kill $(cat {BASE}/run/wiremock.pid)`; `mongod --dbpath {BASE}/data/mongo --shutdown`; `pg_ctl -D {BASE}/data/pg -m fast stop` | `sockstat -4 -l -u $(id -u)` — ни одного слушающего порта проекта |
| D-14 | Резервная копия перед обновлением: `pg_dump -h 127.0.0.1 -p {PG_PORT} -U karavany -Fc -f {BASE}/backup/karavany-<old>-<дата>.dump karavany`; `mongodump --port {MONGO_PORT} --db karavany --archive={BASE}/backup/karavany-<old>-<дата>.archive` | файлы созданы, `pg_restore -l` читает дамп |
| D-15 | Откат: остановить backend (D-13, только backend), `ln -sfn {BASE}/releases/<old> {BASE}/current`, вернуть `config/karavany.env.<old>`, запустить D-10. Если схема несовместима — восстановление из D-14 по отдельному инфраструктурному протоколу | `/api/health` — `ok`; поведение — версии `<old>` |

### 0.4 Локальная репетиция на Docker

Выполняется на рабочем компьютере, заменяет «Гелиос» для проверки последовательности шагов и
совместимости схемы, но не платформы (FreeBSD, пакеты, nginx, SSH-туннель здесь не проверяются).
Инфраструктура — проектный `docker-compose.yml` с отдельным именем проекта и портами 56xxx
(файл переопределения общий со сценариями отказа); backend запускается отдельным контейнером из
образа нужной версии — это аналог `java -jar` выбранного артефакта (D-09, D-10, D-15).

```bash
export MSYS_NO_PATHCONV=1
export WORK=tests/install/results/$(date -u +%Y%m%dT%H%M%SZ); mkdir -p "$WORK"
export MPITEST_PG_PORT=56432 MPITEST_MONGO_PORT=56027 MPITEST_MOCK_PORT=56089 MPITEST_API_PORT=56080 MPITEST_WEB_PORT=56173
export DCI="docker compose -p mpitest-inst -f docker-compose.yml -f tests/failure/docker-compose.test.yml"
export MPITEST_API=http://localhost:56080
netstat -ano | grep LISTENING | grep -E ":(56432|56027|56089|56080) "    # пусто

# Артефакты двух версий (аналог релизных пакетов; сборка внутри Docker по backend/Dockerfile)
mkdir -p "$WORK/prev" && git archive 4d90d4d backend | tar -x -C "$WORK/prev"
docker build -t mpitest-karavany:4d90d4d "$WORK/prev/backend"
docker build -t mpitest-karavany:current backend
for t in 4d90d4d current; do
  echo "$t $(docker run --rm --entrypoint sha256sum mpitest-karavany:$t /app/app.jar)" >> "$WORK/artifacts.txt"
done
git rev-parse HEAD >> "$WORK/artifacts.txt"

# Функции репетиции
app_start() {   # $1 — тег образа (версия артефакта)
  docker run -d --name mpitest-inst-app --network mpitest-inst_default -p 127.0.0.1:56080:8080 \
    -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/karavany -e SPRING_DATASOURCE_USERNAME=karavany \
    -e SPRING_DATASOURCE_PASSWORD=karavany -e SPRING_DATA_MONGODB_URI=mongodb://mongo:27017/karavany \
    -e INTEL_BASE_URL=http://mock-intel:8080 -e NCR_BASE_URL=http://mock-intel:8080 \
    --label mpitest.version="$1" "mpitest-karavany:$1"
  for i in $(seq 1 90); do curl -s $MPITEST_API/api/health | grep -q '"status":"ok"' && return 0
    [ "$(docker inspect -f '{{.State.Status}}' mpitest-inst-app)" = exited ] && return 1; sleep 2; done; return 1
}
app_stop() { docker stop -t 30 mpitest-inst-app && docker logs mpitest-inst-app > "$WORK/app-$1.log" 2>&1; docker rm mpitest-inst-app; }
sample() {     # $1 — метка момента
  docker exec -i mpitest-inst-postgres-1 psql -U karavany -d karavany -At -F '|' < tests/install/control-sample.sql > "$WORK/pg-$1.txt"
  docker exec -i mpitest-inst-postgres-1 psql -U karavany -d karavany -At -F '|' < tests/install/schema-state.sql > "$WORK/schema-$1.txt"
  docker cp tests/install/control-sample.js mpitest-inst-mongo-1:/tmp/control-sample.js
  docker exec mpitest-inst-mongo-1 mongosh karavany --quiet --file /tmp/control-sample.js > "$WORK/mongo-$1.txt"
}
```

Уборка после репетиции: `docker rm -f mpitest-inst-app; $DCI down -v; docker image rm mpitest-karavany:4d90d4d mpitest-karavany:current`;
`docker ps -a --filter name=mpitest-inst` — пусто.

## 1. Пункты перечня

Каждый пункт: предусловие, действие (шаги инструкции), ожидаемый результат, способ наблюдения,
требование; затем локальная репетиция. Пункты независимы: у каждого своё предусловие, при
необходимости оно создаётся с нуля (`$DCI down -v`).

### INSTALL-01 / установка (D-01…D-12) — DC-1, DC-3, DC-4, DC-5, SRS 3.6.4, UC-25, UC-1, UC-3

**Стенд: Гелиос (недоступен в этой среде).**

| Поле | Содержание |
| --- | --- |
| Предусловие | Учётная запись проекта, каталог `{BASE}` отсутствует или пуст; пакеты D-01 установлены; релизный пакет текущей версии собран из помеченной ревизии с `SHA256SUMS` и `COMMIT` |
| Действие | D-01…D-12 по порядку |
| Ожидаемый результат | (1) D-01: версии FreeBSD 14.3-STABLE, Java 21, PostgreSQL 16, MongoDB 7.0, nginx 1.30. (2) D-10: в журнале `Migrating schema "public" to version "1 - init"` … `"10 - users and subscription"`, `Successfully applied 10 migrations`, `Started KaravanyApplication`. (3) `/api/health` через туннель: `{"postgres":"up","mongo":"up","status":"ok"}`. (4) `https://localhost:{LOCAL_PORT}` открывает форму входа, сертификат — выпущенный в D-11, TLS 1.2+. (5) Базовые сценарии: вход `admin`, создание организации с первым диспетчером (UC-32/33), вход диспетчером, создание заявки (UC-1) и её появление в реестре (UC-3). (6) `sockstat -4 -6 -l -u $(id -u)` — все порты проекта только на `127.0.0.1` (связь с SEC-05) |
| Наблюдение | журнал прохождения инструкции с выводом каждой команды; `logs/backend.log`; `schema-state.sql`; снимок экрана формы входа и реестра; вывод `sockstat` |
| Требование | DC-1, DC-3…DC-5 (версии), SRS 3.6.4 (HTTPS), SAD 7 (только loopback), UC-25, UC-32, UC-1, UC-3 |

Локальная репетиция:

```bash
$DCI up -d postgres mongo mock-intel
$DCI ps                                                     # postgres, mongo — healthy; mock-intel — running
app_start current; echo "start=$?"                          # start=0
docker logs mpitest-inst-app 2>&1 | grep -E "Migrating schema|Successfully applied|Started KaravanyApplication"
curl -s $MPITEST_API/api/health                             # "postgres":"up","mongo":"up","status":"ok"
sample install
python tests/failure/stand.py seed --state "$WORK/state.json"
python tests/failure/stand.py request --state "$WORK/state.json" --tag INSTALL-01
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/install.csv" registry   # 200
```

Ожидается: 10 миграций применены (`schema-install.txt` — версии 1…10, все `t`; столбцы и индекс V10
на месте); три строки журнала операций — 2xx. HTTPS, nginx, туннель и `sockstat` в репетиции не
проверяются — отмечаются «не применимо локально».

### INSTALL-02 / перезапуск (D-13, D-05…D-07, D-10, D-11) — RL-2, DC-4, DC-5

**Стенд: Гелиос (недоступен в этой среде).**

| Поле | Содержание |
| --- | --- |
| Предусловие | INSTALL-01 выполнен; в БД есть данные базовых сценариев (организация, пользователи, заявка) |
| Действие | Снять контрольные выборки `control-sample.sql` и `control-sample.js`; остановить все компоненты (D-13); запустить их теми же командами (D-05, D-06, D-07, D-10, D-11); снять выборки тем же запросом |
| Ожидаемый результат | После D-13 `sockstat` не показывает портов проекта. После запуска: Flyway `Schema "public" is up to date. No migration necessary`; `/api/health` — `ok`; `diff` выборок до и после пуст; вход прежним пользователем и открытие реестра и карточки заявки проходят (сессии до перезапуска недействительны — ожидаемо, сессия хранится в памяти backend) |
| Наблюдение | `diff pg-before pg-after`, `diff mongo-before mongo-after`; журналы запуска; время от D-13 до `health ok` |
| Требование | RL-2 (восстановление работы после перезапуска), DC-4, DC-5 (сохранность данных в хранилищах), UC-25, UC-3 |

Локальная репетиция:

```bash
sample restart-before
app_stop restart; $DCI stop
$DCI start; for i in $(seq 1 60); do [ "$(docker inspect -f '{{.State.Health.Status}}' mpitest-inst-postgres-1)" = healthy ] && break; sleep 2; done
app_start current; echo "start=$?"
docker logs mpitest-inst-app 2>&1 | grep -E "up to date|Started KaravanyApplication"
sample restart-after
diff "$WORK/pg-restart-before.txt" "$WORK/pg-restart-after.txt" && diff "$WORK/mongo-restart-before.txt" "$WORK/mongo-restart-after.txt" && echo "выборки совпали"
python tests/failure/stand.py relogin --state "$WORK/state.json"
python tests/failure/stand.py op --state "$WORK/state.json" --journal "$WORK/install.csv" registry   # 200
```

Ожидается: «выборки совпали» (вход `relogin` выполняется после второй выборки, так как он сам
пишет аудит `LOGIN_SUCCEEDED`), `Schema "public" is up to date`, реестр 200.

### INSTALL-03 / обновление с предыдущей версии на данных (D-14, D-13, D-03, D-09, D-10) — DC-4, DC-5, FR-1, FR-3, FR-23, UC-1, UC-2, UC-31, UC-34

**Стенд: Гелиос (недоступен в этой среде).**

| Поле | Содержание |
| --- | --- |
| Предусловие | Установлена и работает предыдущая версия `4d90d4d` (схема V1…V9); в ней созданы данные: организация с первым диспетчером, не менее трёх заявок, одна отменена (история статусов), записи аудита |
| Действие | Снять выборки и `schema-state.sql`; резервная копия D-14; остановить backend (D-13, только backend); разложить пакет новой версии (D-03); D-09 на новую версию; D-10; снять выборки тем же запросом |
| Ожидаемый результат | (1) Журнал: `Current version of schema "public": 9`, `Migrating schema "public" to version "10 - users and subscription"`, `Successfully applied 1 migration`. (2) `schema-state.sql`: добавлена строка версии 10, появились `app_user.rate_caps`, `organization.subscription_status`, `organization.subscription_period_end`, индекс `ix_app_user_org_role`. (3) `diff` выборок `control-sample.sql` пуст: V10 только добавляет столбцы, значения прежних не меняются. (4) `select distinct subscription_status from organization` — `ACTIVE`, `subscription_period_end` — `NULL` (бессрочно, как сказано в комментарии V10). (5) Данные предыдущей версии читаются новой: вход прежним диспетчером, реестр со старыми заявками, история статусов отменённой заявки. (6) Новые функции работают на старых данных: диспетчер создаёт пользователя (UC-26) и задаёт ставку (UC-31) |
| Наблюдение | `diff` выборок; `schema-before`/`schema-after`; журнал миграции; ответы API |
| Требование | DC-4, DC-5, FR-1, FR-3 (данные и история сохранены), FR-23, UC-31, UC-34 (новые столбцы), 5.2.12 п. 5 |

Локальная репетиция (с нуля, независимо от INSTALL-01/02):

```bash
docker rm -f mpitest-inst-app 2>/dev/null; $DCI down -v; $DCI up -d postgres mongo mock-intel
app_start 4d90d4d; echo "start=$?"
python tests/failure/stand.py seed --state "$WORK/state-old.json" --dispatcher-only
for t in OLD-1 OLD-2 OLD-3; do python tests/failure/stand.py request --state "$WORK/state-old.json" --tag $t; done
OLD1=$(python -c "import json,sys;print(json.load(open(sys.argv[1]))['requests'][0]['id'])" "$WORK/state-old.json")
python tests/failure/stand.py op --state "$WORK/state-old.json" --journal "$WORK/install.csv" cancel --request "$OLD1"
sample upgrade-before                               # schema-upgrade-before.txt: версии 1…9
docker exec mpitest-inst-postgres-1 pg_dump -U karavany -Fc -f /tmp/before-upgrade.dump karavany     # аналог D-14
app_stop upgrade-old
app_start current; echo "start=$?"
docker logs mpitest-inst-app 2>&1 | grep -E "Current version|Migrating schema|Successfully applied"
sample upgrade-after
diff "$WORK/pg-upgrade-before.txt" "$WORK/pg-upgrade-after.txt" && echo "control-sample совпал"
diff "$WORK/schema-upgrade-before.txt" "$WORK/schema-upgrade-after.txt"    # только версия 10 и объекты V10
docker exec -i mpitest-inst-postgres-1 psql -U karavany -d karavany -At -c "select subscription_status, subscription_period_end is null, count(*) from organization group by 1, 2"
python tests/failure/stand.py relogin --state "$WORK/state-old.json"
python tests/failure/stand.py op --state "$WORK/state-old.json" --journal "$WORK/install.csv" registry
```

Ожидается: «control-sample совпал»; в `schema-*.txt` добавилась только версия 10 и объекты V10;
все организации `ACTIVE` с пустым сроком; реестр 200 со старыми заявками. Если `diff` выборок
MongoDB отличается только числом `LOGIN_*`, это следствие входа и не считается расхождением —
поэтому `relogin` выполняется после выборки.

### INSTALL-04 / откат к предыдущей совместимой версии (D-13, D-15; при несовместимости — D-14 и инфраструктурный протокол) — RL-2, DC-4, FR-25, FR-30, UC-34

**Стенд: Гелиос (недоступен в этой среде).**

Совместимость схемы при откате с текущей версии (V1…V10) на `4d90d4d` (знает V1…V9), оценка до прогона:

- V10 только **добавляет**: столбец `app_user.rate_caps` (NULL допустим), `organization.subscription_status`
  (NOT NULL с DEFAULT `'ACTIVE'`), `organization.subscription_period_end` (NULL допустим), индекс
  `ix_app_user_org_role`. Ни одна таблица и ни один столбец V1…V9 не удалены и не изменены, поэтому
  вставки и чтения предыдущей версии со схемой V10 совместимы.
- Flyway предыдущего артефакта — та же версия (Spring Boot 3.3.5, Flyway 10.x), настройки
  `spring.flyway.*` в `application.yml` не меняют проверку. По умолчанию `validateOnMigrate=true`, но
  `ignoreMigrationPatterns="*:future"`: применённая миграция, которой нет в артефакте (V10 —
  «future» для `4d90d4d`), при валидации игнорируется. **Ожидается:** старт успешен, в журнале
  предупреждение `Schema "public" has a version (10) that is newer than the latest available migration (9) !`,
  ошибки `Validate failed: … applied migration not resolved locally` нет.
- Откат миграции V10 не предусмотрен (undo-скриптов нет); после возврата на текущую версию V10
  уже применена, повторного применения не будет.
- Функциональные ограничения отката (записать в rollback plan): предыдущая версия не знает
  подписок (UC-34) и не проверяет `subscription_status` при входе — организации со статусом
  `BLOCKED`/`EXPIRED` снова получают доступ (FR-25, UC-34); нет управления пользователями
  (`/api/users`, UC-26…UC-31) и перепроверки сессии деактивированного пользователя (`SessionGuard`,
  FR-30); ставки `rate_caps` не используются в финансовом отчёте. Пользователи роли `MEDIC`,
  созданные новой версией, предыдущей версией допускаются (ограничение роли расширено ещё в V8).

| Поле | Содержание |
| --- | --- |
| Предусловие | Работает текущая версия после INSTALL-03 (схема V10) на данных обеих версий; есть каталог предыдущей версии `{BASE}/releases/4d90d4d` и её `config/karavany.env.4d90d4d`; резервная копия D-14 |
| Действие | Снять выборки и `schema-state.sql`; D-15 (остановка backend, `current` → `4d90d4d`, конфигурация предыдущей версии, запуск); снять выборки; базовые сценарии предыдущей версии; затем обратный переход на текущую версию (D-09, D-10) |
| Ожидаемый результат | (1) Старт `4d90d4d` успешен с предупреждением о версии 10 новее доступной (9), `/api/health` — `ok`. (2) `schema-state.sql` не изменился (V10 осталась). (3) `diff` выборок `control-sample.sql` до и после отката пуст. (4) Предыдущая версия работает: вход диспетчером, реестр, создание заявки (UC-1), отмена (UC-2); `GET /api/users` с сессией диспетчера отвечает 404 (функции нет — подтверждение, что работает именно предыдущий артефакт). (5) Записанное предыдущей версией после отката видно текущей после обратного перехода; Flyway при обратном переходе — `up to date`. (6) Если старт предыдущей версии падает на валидации Flyway — схема считается несовместимой: замена артефакта откатом не считается, пункт **блокируется** до протокола инфраструктурного восстановления (D-14) |
| Наблюдение | журнал старта предыдущей версии; `diff` выборок; ответы API; `schema-state.sql` |
| Требование | RL-2, DC-4, 5.2.12 п. 6; ограничения — FR-25, FR-30, UC-26…UC-34 |

Локальная репетиция (продолжает INSTALL-03 или готовит предусловие сама):

```bash
# предусловие с нуля: повторить блок INSTALL-03 до строки "sample upgrade-after" включительно
python tests/failure/stand.py op --state "$WORK/state-old.json" --journal "$WORK/install.csv" create --tag NEW-BEFORE-ROLLBACK
sample rollback-before
app_stop rollback-current
app_start 4d90d4d; echo "start=$?"                  # ожидается 0
docker logs mpitest-inst-app 2>&1 | grep -E "newer than the latest available migration|Validate failed|Started KaravanyApplication"
sample rollback-after
diff "$WORK/pg-rollback-before.txt" "$WORK/pg-rollback-after.txt" && echo "control-sample совпал"
diff "$WORK/schema-rollback-before.txt" "$WORK/schema-rollback-after.txt" && echo "схема не изменилась"
python tests/failure/stand.py relogin --state "$WORK/state-old.json"
python tests/failure/stand.py op --state "$WORK/state-old.json" --journal "$WORK/install.csv" create --tag CREATED-BY-OLD
COOKIE=$(python -c "import json,sys;print(json.load(open(sys.argv[1]))['users']['DISPATCHER'][0]['cookie'])" "$WORK/state-old.json")
curl -s -o /dev/null -w '%{http_code}\n' -H "Cookie: $COOKIE" $MPITEST_API/api/users   # 404 у 4d90d4d, 200 у текущей версии
# обратный переход
app_stop rollback-old; app_start current; echo "start=$?"
docker logs mpitest-inst-app 2>&1 | grep -E "up to date|Started KaravanyApplication"
python tests/failure/stand.py relogin --state "$WORK/state-old.json"
python tests/failure/stand.py op --state "$WORK/state-old.json" --journal "$WORK/install.csv" registry
```

Ожидается: старт предыдущей версии 0 с предупреждением о версии 10; оба `diff` пусты; заявка
`CREATED-BY-OLD` создана предыдущей версией и видна в реестре после обратного перехода.
`GET /api/users` выполняется с сессией диспетчера: у `4d90d4d` контроллера пользователей нет
(перехватчик сессии стоит на `/api/**`, поэтому без сессии ответ был бы `401` при любой версии).
Если `start=1` и в журнале `Validate failed` — фактический результат «схема несовместима», пункт
блокируется, дефект — rollback plan не описывает путь отката.

### INSTALL-05 / повтор разрешённых шагов (D-02, D-03, D-05…D-07, D-09…D-11) — RL-2, DC-4, DC-5

**Стенд: Гелиос (недоступен в этой среде).**

Разрешённые повторные шаги: создание каталогов (D-02), повторная раскладка того же пакета
(D-03), повторный запуск уже запущенного компонента (D-05, D-06, D-07, D-10, D-11), повторное
переключение `current` на ту же версию (D-09), повторный запуск backend той же версией (миграции
не повторяются). Запрещено повторять D-04 (`initdb` поверх существующего кластера) — шаг
защищён проверкой непустого каталога и в повтор не входит.

| Поле | Содержание |
| --- | --- |
| Предусловие | Установлена текущая версия, компоненты запущены, есть данные |
| Действие | Снять выборки; выполнить каждый разрешённый шаг повторно; снять выборки; сравнить конфигурацию (`sha256 {BASE}/config/* {BASE}/nginx/conf/nginx.conf`) до и после |
| Ожидаемый результат | `mkdir -p` и `ln -sfn` — без изменений; повторный `pg_ctl start` — «another server might be running», код ≠ 0, данные не затронуты; повторный `mongod --fork` с тем же `--dbpath` — отказ из-за блокировки `mongod.lock`; повторный запуск backend при занятом порту — `Port {API_PORT} was already in use`, процесс завершается, первый экземпляр продолжает работать; повторный `nginx` — `bind() … failed (48: Address already in use)`. Выборки до и после совпадают, контрольные суммы конфигурации не изменились; ни одного неучтённого изменения на «Гелиосе». Любое действие, которого нет в инструкции и которое потребовалось, записывается в фактический результат и заводится дефектом документации |
| Наблюдение | коды возврата и сообщения повторных команд; `diff` выборок; контрольные суммы конфигурации; `sockstat` — по одному процессу на порт |
| Требование | RL-2, DC-4, DC-5, 5.2.12 п. 7 |

Локальная репетиция:

```bash
sample repeat-before
$DCI up -d postgres mongo mock-intel             # повторный подъём уже запущенных служб: "Running", без пересоздания
docker inspect -f '{{.State.StartedAt}}' mpitest-inst-postgres-1 mpitest-inst-mongo-1   # время старта не изменилось
docker run -d --name mpitest-inst-app2 --network mpitest-inst_default -p 127.0.0.1:56080:8080 mpitest-karavany:current \
  || echo "второй экземпляр на занятом порту не запущен — ожидаемо"
docker rm -f mpitest-inst-app2 2>/dev/null
app_stop repeat-1; app_start current; echo "start=$?"   # повторный запуск той же версии
docker logs mpitest-inst-app 2>&1 | grep -E "up to date"
sample repeat-after
diff "$WORK/pg-repeat-before.txt" "$WORK/pg-repeat-after.txt" && diff "$WORK/schema-repeat-before.txt" "$WORK/schema-repeat-after.txt" && echo "выборки совпали"
```

Ожидается: `$DCI up -d` сообщает `Running` для всех трёх служб и не пересоздаёт контейнеры;
второй экземпляр backend не стартует из-за занятого порта 56080 (`port is already allocated`);
повторный запуск той же версии — `Schema "public" is up to date`; «выборки совпали».

## 2. Порядок и независимость

Нумерация следует порядку инструкции (установка → перезапуск → обновление → откат → повтор).
Каждый пункт имеет собственное предусловие; локальные репетиции INSTALL-03 и INSTALL-04 начинают
с пустых томов (`$DCI down -v`) и не зависят от INSTALL-01/02. На «Гелиосе» INSTALL-03 требует
предварительной установки предыдущей версии — это часть его предусловия, а не результат INSTALL-01.

## 3. Строки протокола 7.4.12

Шапка: «Гелиос» (адрес, FreeBSD `freebsd-version`), версия инструкции (D-01…D-15 из этого файла,
версия 1.0, либо утверждённый deployment checklist), исходная и новая версии (коммиты и SHA-256
из `artifacts.txt`), совместимость схемы при откате (раздел INSTALL-04). Для локальной репетиции —
отдельный протокол с пометкой «Docker, не Гелиос»: он не заменяет пункты на «Гелиосе».

| Этап | Исходная версия / состояние | Ожидается | Фактический результат | Статус / доказательство |
| --- | --- | --- | --- | --- |
| INSTALL-01 / установка | пустой `{BASE}`, пакеты D-01 | 10 миграций, `health ok`, HTTPS через туннель, базовые сценарии, только loopback | `{шаги, health, HTTPS, кейсы, sockstat}` | `{статус; журнал}` |
| INSTALL-02 / перезапуск | текущая версия с данными | `diff` выборок пуст, `up to date`, клиенты открываются | `{состояние, выборки}` | `{статус; журнал}` |
| INSTALL-03 / обновление | `4d90d4d` (V9) → текущая (V10) | V10 применена, `diff` control-sample пуст, новые функции на старых данных | `{миграции, выборки, кейсы}` | `{статус; журнал}` |
| INSTALL-04 / откат | V10 совместима назад (только добавления); путь — замена артефакта D-15 | `4d90d4d` стартует с предупреждением о версии 10, данные сохранны; ограничения записаны | `{результат либо блокировка; ссылка на инфраструктурный протокол}` | `{статус; журнал}` |
| INSTALL-05 / повтор | текущая версия, компоненты запущены | повторы не меняют данные и конфигурацию | `{изменения и выборки}` | `{статус; журнал}` |

Пока на «Гелиосе» пункты не выполнены, итог протокола — «Не завершён»; результаты репетиции
приводятся как подготовительные, с ограничением «платформа не проверена».

## 4. Расхождения документации, найденные при составлении перечня

1. Нет deployment checklist и rollback plan, обещанных SDP (строки 89, 151, 215, 236); README
   описывает только стенд разработчика. Перечень опирается на рабочую инструкцию D-01…D-15.
2. SAD 3.3/7 (root, `pkg`, rc.d, pf, :443, ZFS-датасеты) противоречит TestPlan 8.2, 5.2.9,
   5.2.12 (учётная запись проекта, непривилегированный порт, SSH-туннель).
3. `application.yml` не задаёт `server.address`: без переменной `SERVER_ADDRESS=127.0.0.1` backend
   слушает все интерфейсы, что противоречит SAD 7 («backend … слушают только 127.0.0.1»).
4. SAD 7 называет `/api/health` и `/api/info` эндпоинтами Spring Boot Actuator. `/api/health` —
   собственный контроллер (`HealthController`), Actuator открыт по стандартным путям
   `/actuator/health` и `/actuator/info`, `/api/info` не существует.
5. Версия артефакта `0.1.0` не меняется между релизами (SDP 4.2: `v0.x`…`v1.0.0`), build-info не
   публикуется — версию на «Гелиосе» нельзя наблюдать штатно.
6. Vision 9.2: PostgreSQL 14, MongoDB 5.0, Kafka 3.0 — против SRS DC-4/DC-5, SAD и TestPlan 8.2
   (16, 7.0, Kafka не используется).
7. В SAD и TestPlan нет процедуры резервного копирования/восстановления под учётной записью
   проекта; SAD упоминает `pg_dump`, `mongodump` и ZFS-снапшоты без команд и расписания;
   TestPlan относит готовность копирования к инфраструктуре — пункт отката при несовместимой
   схеме остаётся заблокированным до такого протокола.
8. SAD 9/10 обещают автоочистку журнала аудита TTL-индексом (RL-5), в коде индекс не создаётся
   (`AuditEvent` без `@Indexed(expireAfter…)`, `spring.data.mongodb.auto-index-creation` не включён,
   явного `createIndex` нет). На установку не влияет, но инструкция должна либо создавать индекс,
   либо описание SAD — исправляться.
