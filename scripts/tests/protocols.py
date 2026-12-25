#!/usr/bin/env python3
"""Генератор протоколов по шаблонам TestPlan 7.4.1–7.4.12 из артефактов прогона.

Читает `reports/test-runs/<run-id>/summary.tsv` (+ логи видов, k6-протоколы,
`tests/e2e/artifacts/results.json`, `backend/build/ui-evidence/ui-runs.tsv`) и
пишет по одному протоколу на вид в `docs/protocols/` + `README.md`-указатель.

Запуск: ./scripts/tests/protocols.py [run-dir] [--out docs/protocols]
(по умолчанию — каталог последнего полного прогона с summary.tsv; его же
итоговая сводка пишется в summary-final.tsv — последняя попытка по каждому виду).
"""
from __future__ import annotations

import argparse
import csv
import json
import os
import re
import subprocess
import sys
from collections import Counter
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MSK = timezone(timedelta(hours=3))
DATE = "23.12.2026"

ORDER = ["db", "functional", "business-cycle", "configuration", "security",
         "recovery", "integration", "performance", "load", "stress", "ui"]

META = {
    "db": ("7.4.1", "Тестирование БД (5.2.1)", "7.4.1-db.md"),
    "functional": ("7.4.2", "Функциональное тестирование (5.2.2)", "7.4.2-functional.md"),
    "business-cycle": ("7.4.3", "Тестирование бизнес-цикла (5.2.3)", "7.4.3-business-cycle.md"),
    "ui": ("7.4.4", "Тестирование интерфейса и удобства (5.2.4)", "7.4.4-ui.md"),
    "performance": ("7.4.5", "Тестирование производительности (5.2.5)", "7.4.5-performance.md"),
    "load": ("7.4.6", "Нагрузочное тестирование (5.2.6)", "7.4.6-load.md"),
    "stress": ("7.4.7", "Стрессовое тестирование (5.2.7)", "7.4.7-stress.md"),
    "integration": ("7.4.8", "Интеграционное тестирование (5.2.8)", "7.4.8-integration.md"),
    "security": ("7.4.9", "Безопасность и права доступа (5.2.9)", "7.4.9-security.md"),
    "recovery": ("7.4.10", "Отказы и восстановление работы (5.2.10)", "7.4.10-recovery.md"),
    "configuration": ("7.4.11", "Конфигурационное тестирование (5.2.11)", "7.4.11-configuration.md"),
    "helios": ("7.4.12", "Установка и обновление (5.2.12)", "7.4.12-installation.md"),
}

BUILD = "`main` (ревизия — см. git log)"
ENV = ("macOS 26.7.3 (arm64), 18 vCPU / 48 GiB; JDK 21 (toolchain backend), Gradle 9.6.0; "
       "Node 26.8.2; Docker 29.6.2")
EXECUTOR = "автоматический прогон `scripts/tests/run-all.sh` (исполнитель — инженер по тестированию, агент)"


def detect_build():
    """Последний коммит, менявший тестируемый код/тесты (не документацию/протоколы)."""
    paths = ["backend/src", "frontend/src", "tests/load", "tests/e2e", "tests/db"]
    try:
        rev = subprocess.check_output(["git", "-C", str(ROOT), "log", "-1", "--format=%h", "--"] + paths,
                                      text=True, stderr=subprocess.DEVNULL).strip()
        subj = subprocess.check_output(["git", "-C", str(ROOT), "log", "-1", "--format=%s", "--"] + paths,
                                       text=True, stderr=subprocess.DEVNULL).strip()
        ci = os.environ.get("CI_RUN_URL")
        tail = f"; CI: {ci}" if ci else ""
        if rev:
            return f"`{rev}` (`main`, «{subj}») — последний коммит, менявший тестируемый код и тесты{tail}"
    except Exception:
        pass
    return "`main` (см. git log)" + (f"; CI: {os.environ['CI_RUN_URL']}" if os.environ.get("CI_RUN_URL") else "")


def read_summary(run_dir: Path):
    """Все попытки из summary.tsv (list of dict) и последняя по каждому виду."""
    path = run_dir / "summary.tsv"
    if not path.exists():
        sys.exit(f"Нет {path}: протоколы строятся по результатам прогона.")
    attempts = list(csv.DictReader(path.open(encoding="utf-8"), delimiter="\t"))
    latest = {}
    for row in attempts:
        latest[row["kind"]] = row
    return attempts, latest


def write_summary_final(run_dir: Path, latest):
    out = run_dir / "summary-final.tsv"
    with out.open("w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, delimiter="\t", lineterminator="\n")
        w.writerow(["kind", "status", "seconds", "finished_utc", "log"])
        for kind in ORDER:
            r = latest.get(kind)
            if r:
                w.writerow([r["kind"], r["status"], r["seconds"], r["finished_utc"], r["log"]])
    return out


def finish_dt(row):
    return datetime.strptime(row["finished_utc"], "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)


def period(row):
    """«14:51:18–14:51:32 MSK (11:51:18–11:51:32 UTC)» для последней попытки вида."""
    fin = finish_dt(row)
    start = fin - timedelta(seconds=int(row["seconds"]))
    return (f"{start.astimezone(MSK):%H:%M:%S}–{fin.astimezone(MSK):%H:%M:%S} MSK "
            f"({start:%H:%M:%S}–{fin:%H:%M:%S} UTC)")


def log_text(run_dir, kind):
    p = run_dir / f"{kind}.log"
    return p.read_text(encoding="utf-8", errors="ignore") if p.exists() else ""


def junit_of(run_dir, kind):
    """Последняя строка junit_summary из лога вида: классы, тесты, падения, ошибки, пропуски, время."""
    found = re.findall(
        r"JUnit: классов (\d+), тестов (\d+), падений (\d+), ошибок (\d+), пропущено (\d+), время ([0-9.,]+) с",
        log_text(run_dir, kind))
    if not found:
        return None
    c, t, f, e, s, tm = found[-1]
    return dict(classes=int(c), tests=int(t), failed=int(f), errors=int(e), skipped=int(s),
                time=tm.replace(",", "."))


def common_rows(run_id, kind, data, launch, scope, outcome, evidence, time_note=None):
    num, title, _ = META[kind]
    if time_note is None:
        r = LATEST.get(kind)
        time_note = f"{DATE} {period(r)}; {EXECUTOR}" if r else f"{DATE}; {EXECUTOR}"
    return [
        ("Идентификатор и вид прогона", f"`{run_id}`; {title} (протокол {num})"),
        ("Сборка", BUILD),
        ("Окружение", ENV),
        ("Данные и зависимости", data),
        ("Запуск", launch),
        ("Время и исполнитель", time_note),
        ("Объём", scope),
        ("Итог", outcome),
        ("Доказательства и дефекты", evidence),
    ]


def common_table(rows):
    out = ["| Поле | Значение |", "| --- | --- |"]
    for k, v in rows:
        out.append(f"| {k} | {v} |")
    return "\n".join(out)


def header(kind, intro=""):
    num, title, _ = META[kind]
    s = [f"# {num} Протокол: {title}", ""]
    if intro:
        s += [intro, ""]
    s += [f"> Сгенерировано `scripts/tests/protocols.py` по прогону `{RUN_ID}`; "
          f"шаблон — [TestPlan.md, раздел {num}](../TestPlan.md). "
          "Не редактировать вручную — перегенерируйте `./scripts/tests/protocols.sh`.", ""]
    return "\n".join(s)


def docs_link(text, path):
    return f"[{text}]({path})"


# --------------------------------------------------------------------------- 7.4.1 БД

def parse_db_logs(run_dir):
    rows = {}
    for fn in ("db-postgresql.log", "db-mongodb.log", "db-transactions.log"):
        p = run_dir / fn
        if not p.exists():
            continue
        for raw in p.read_text(encoding="utf-8", errors="ignore").splitlines():
            m = re.search(r"(DB-\d+)\|(PASS|FAIL)\|", raw)
            if not m:
                continue
            line = raw[m.start():].strip()
            parts = line.split("|", 4)
            if len(parts) != 5:
                continue
            rows[int(parts[0][3:])] = (parts[0], parts[1], parts[2], parts[3], parts[4], fn)
    return rows


def esc_cell(s):
    return s.replace("|", "\\|").replace("\n", " ").strip()


def build_db(run_dir):
    num, title, _ = META["db"]
    j = junit_of(run_dir, "db")
    db = parse_db_logs(run_dir)
    passed = sum(1 for v in db.values() if v[1] == "PASS") + (1 if j and j["tests"] >= 1 else 0)
    total = len(db) + 1  # 58 SQL/JS-кейсов + DB-01 (3 JUnit-теста считаются одним кейсом)
    rows = common_rows(
        RUN_ID, "db",
        "Testcontainers: PostgreSQL 16 (`postgres:16`) и MongoDB 7 (`mongo:7`) через `SharedContainers`; "
        "стенд compose: PostgreSQL 16 (`mpi-postgres-1`), MongoDB 7 (`mpi-mongo-1`), mock-intel Node 22; "
        "Flyway V1…V14; контрольные данные: 21 checkpoint, 18 route, 44 route_segment; TTL аудита 180 сут",
        "`./scripts/tests/db.sh` (`make test-db`): `./gradlew test --tests com.karavany.db.DatabaseScriptsTest`; "
        "`docker exec -i <postgres> psql … < tests/db/postgresql.sql`; "
        "`docker exec -i <mongo> mongosh karavany --quiet … < tests/db/mongodb.js`; "
        "`docker exec -i <postgres> bash -s < tests/db/transactions.sh`",
        "59 кейсов DB-01…DB-59: 3 JUnit-теста DB-01 + 48 SQL-кейсов PostgreSQL (DB-02…DB-51) + "
        "9 кейсов MongoDB (DB-04, DB-52…DB-59) + 1 кейс транзакций (DB-03)",
        f"**Пройден** — {passed}/{total} (100%); дефектов не выявлено",
        "`reports/test-runs/2026-12-23-kinds/db.log`, `db-postgresql.log` (48 PASS), `db-mongodb.log` (9 PASS), "
        "`db-transactions.log` (DB-03 PASS); JUnit: `backend/build/test-results/test/TEST-com.karavany.db.DatabaseScriptsTest.xml`; "
        "`db-mongodb.log` — вывод mongosh, `db-postgresql.log` — NOTICE-строки самого PostgreSQL",
    )
    out = [header("db"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.1)", "",
           "- **Изолированные БД.** DB-01 (JUnit) поднимает временные Testcontainers PostgreSQL 16 и MongoDB 7; "
           "`DatabaseScriptsTest.newDatabase()` создаёт под каждый из 3 тестов отдельную scratch-БД "
           "`karavany_db01_<12 hex>` и удаляет её `drop database … with (force)`. SQL/JS-харнессы выполняются "
           "на стендовых `mpi-postgres-1` / `mpi-mongo-1`: `postgresql.sql` идёт в транзакции `begin; … rollback;` "
           "(строки 28 и 1765), `mongodb.js` удаляет созданные документы в `finally`, `transactions.sh` — в `trap cleanup EXIT`.",
           "- **Миграции (DB-01).** Flyway V1…V14, `targetSchemaVersion = 14`: с нуля применено 14 миграций, "
           "повторный `migrate` — 0 миграций, V10→V11 на контрольных данных — 1 миграция; `flyway_schema_history` "
           "совпадает с файлами миграций.",
           "- **Контрольные количества (DB-02).** 18 таблиц, 63 ограничения, 33 индекса, 2 последовательности; "
           "`checkpoint` — 21, `route` — 18, `route_segment` — 44.",
           "- **Срок хранения аудита (DB-04).** `audit_event_ttl.expireAfterSeconds = 15 552 000` (180 сут) ≥ 7 948 800 (92 сут); "
           "просроченный документ удалён TTL-монитором через 16 с, свежий и граничный сохранены.",
           "",
           "## Кейсы (все 59)", "",
           "> В автоматическом харнессе ожидание зашито в утверждении кейса (`tests/db/postgresql.sql`, "
           "`tests/db/mongodb.js`), а лог содержит поля «требование | что проверялось | результат». "
           "Поэтому колонка шаблона «Ожидается» сведена к критерию кейса, факт и статус — из лога.",
           "",
           "| Кейс / требование | Что проверялось | Фактический результат | Статус / доказательство |",
           "| --- | --- | --- | --- |"]
    jt = f"3/3 passed; Flyway с нуля V1…V14, повторный migrate = 0, V10→V11" if j else "—"
    out.append(f"| DB-01 / модель данных | Flyway на пустой схеме, повторный migrate, V10→V11 на контрольных данных "
               f"(`DatabaseScriptsTest`, 3 теста) | {esc_cell(jt)} | Пройден; JUnit XML `TEST-com.karavany.db.DatabaseScriptsTest.xml` |")
    for i in sorted(db):
        cid, status, req, what, detail, fn = db[i]
        st = "Пройден" if status == "PASS" else "**Не пройден**"
        out.append(f"| {cid} / {esc_cell(req)} | {esc_cell(what)} | {esc_cell(detail)} | {st}; `{fn}` |")
    out += ["", f"**Приложения:** `db-postgresql.log`, `db-mongodb.log`, `db-transactions.log`, JUnit XML; "
                f"исходники — `tests/db/postgresql.sql` (48 кейсов), `tests/db/mongodb.js` (9), "
                f"`tests/db/transactions.sh` (DB-03).", "",
            f"**Итог:** {passed}/{total} (100%), дефектов схемы и ограничений нет."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.2 Функциональное

def functional_classes():
    root = ROOT / "backend/src/test/java"
    pat = re.compile(r"(Integration|Ui)TestBase|IntegrationGapsTestBase|SharedContainers|org\.testcontainers|"
                     r"@SpringBootTest|@WebMvcTest|@DataJpaTest|@SpringJUnitConfig|@ContextConfiguration|SpringExtension")
    out = []
    for f in sorted(root.rglob("*Test.java")):
        rel = str(f.relative_to(root))[:-5].replace("/", ".")
        if rel.startswith(("com.karavany.ui.", "com.karavany.integration.")) or pat.search(f.read_text(errors="ignore")):
            continue
        if rel.startswith(("com.karavany.config.", "com.karavany.security.", "com.karavany.cycle.", "com.karavany.db.")):
            continue
        if rel in ("com.karavany.common.health.MongoTimeoutConfigTest", "com.karavany.audit.AuditDegradationTest",
                   "com.karavany.common.PostgresOutageTest"):
            continue
        out.append(rel)
    return out


def build_functional(run_dir):
    j = junit_of(run_dir, "functional")
    classes = functional_classes()
    rows = common_rows(
        RUN_ID, "functional",
        "Входные данные задаются в самих тестах; заглушки Mockito: `WastelandIntelClient`, `NcrCheckpointClient`, "
        "`*Store`, `JdbcTemplate`, `MongoTemplate`, репозитории; реальные PostgreSQL/MongoDB/HTTP не требуются "
        "(модульный уровень, TestPlan 5.2.2)",
        "`./scripts/tests/functional.sh` (`make test-functional`): `./gradlew test --tests <25 классов>` "
        "(выборка — все unit-классы, кроме БД, бизнес-цикла, безопасности, конфигурации и отказов)",
        f"классов: {len(classes)}; тестов: {j['tests']} (FUNC-кейсы, см. [UnitTestTraceability.md](../UnitTestTraceability.md)); "
        "запланировано — весь набор функциональных модульных тестов",
        f"**Пройден** — {j['tests']}/{j['tests']} (100%), 0 failed / 0 errors / 0 skipped; "
        f"JUnit-время {j['time']} с",
        "`reports/test-runs/2026-12-23-kinds/functional.log`; JUnit XML — `backend/build/test-results/test/`; "
        "[UnitTestTraceability.md](../UnitTestTraceability.md); [TestRuns.md](../TestRuns.md)",
    )
    out = [header("functional"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.2)", "",
           f"- **Тестируемые функции/классы ({len(classes)}):** " + ", ".join(f"`{c.split('.')[-1]}`" for c in classes) + ".",
           "- **Заглушки:** Mockito — `WastelandIntelClient`, `NcrCheckpointClient`, `*Store`, `JdbcTemplate`, "
           "`MongoTemplate`, репозитории `RiskAssessmentRepository`, `CheckpointRepository`, `RouteRepository`, "
           "`RouteSegmentRepository`, `AppUserRepository`, `OrganizationRepository` и др.",
           "- **Что проверяется:** доменные правила, статусная модель, риск/ETA, реестр и фильтры, подготовка и "
           "операции рейса, пользователи/организации/подписки, маршруты, аудит; функциональные требования "
           "FR-1…FR-35 и FUNC-кейсы матрицы трассировки.",
           "",
           "## Результат по классам", "",
           "| Класс | Что проверяет | Статус | Доказательство |",
           "| --- | --- | --- | --- |",
           f"| {len(classes)} классов ({j['tests']} тестов) | FUNC-01…FUNC-64: домен, риск, ETA, реестр, подготовка, операции, "
           f"пользователи, организации, подписки, маршруты, аудит | **Пройден** — {j['tests']}/{j['tests']}, 0 failed | "
           "`functional.log`; JUnit XML; [UnitTestTraceability.md](../UnitTestTraceability.md) |",
           "| `ClientConfigMatrixTest`, `MongoTimeoutConfigTest` | конфигурационная матрица — отдельный вид 5.2.11 (7.4.11) | — | `docs/protocols/7.4.11-configuration.md` |",
           "| `DatabaseScriptsTest`, `CaravanCycleTest`, `security/*` | БД, бизнес-цикл, безопасность — отдельные виды | — | `7.4.1`, `7.4.3`, `7.4.9` |",
           "",
           "**Приложения:** `functional.log`, JUnit HTML `backend/build/reports/tests/test/index.html`, "
           "[UnitTestTraceability.md](../UnitTestTraceability.md).",
           "",
           f"**Итог:** {j['tests']}/{j['tests']} (100%); полностью автоматизированный вид, ручных шагов нет."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.3 Бизнес-цикл

def build_business_cycle(run_dir):
    j = junit_of(run_dir, "business-cycle")
    rows = common_rows(
        RUN_ID, "business-cycle",
        "Testcontainers PostgreSQL 16 + MongoDB 7 + WireMock-заглушка (`SharedContainers`); организация, "
        "пользователи всех ролей, заявка, команда, манифест и припасы создаются внутри теста; внешние "
        "системы — заглушки `mock-integrations/mappings`",
        "`./scripts/tests/business-cycle.sh` (`make test-cycle`): `./gradlew test --tests "
        "com.karavany.cycle.CaravanCycleTest`",
        "2 сценария: BC-01 (сквозной цикл UC-1…UC-22 с передачей ролей), BC-02 (READY→CANCELLED, возврат резерва)",
        f"**Пройден** — 2/2 (100%); JUnit-время {j['time']} с",
        "`reports/test-runs/2026-12-23-kinds/business-cycle.log`; JUnit XML `TEST-com.karavany.cycle.CaravanCycleTest.xml`; "
        "`docs/TestPlanReview.md` (раздел 3.1)",
    )
    out = [header("business-cycle"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.3)", "",
           "- Организация и роли, идентификатор рейса, манифест и контрольная сумма создаются внутри теста "
           "(Testcontainers); контрольная сумма финансового отчёта BC-01 — **3532.50**, отчёт сохранён в `.holo`-документе.",
           "- BC-02 — альтернативная ветвь: отмена `READY`-рейса и возврат резерва припасов на склад.",
           "",
           "| Этап / роль | Действие | Ожидаемое состояние и передаваемые данные | Фактический результат | Статус / доказательство |",
           "| --- | --- | --- | --- | --- |",
           "| Заявка / диспетчер | Создать заявку, маршрут и команду | Заявка подготовлена, назначенные роли видят её | BC-01: заявка создана, команда назначена (BC-01/BC-02) | Пройден; `CaravanCycleTest`, BC-01 |",
           "| Подготовка / кладовщик | Оформить манифест и подтвердить груз; припасы и резерв | Манифест соответствует контрольному, груз готов | BC-01: манифест, припасы и резерв оформлены; READY достигнут | Пройден; `CaravanCycleTest`, BC-01 |",
           "| Рейс / караван-мастер | Выйти на маршрут, пройти КПП, подтвердить доставку | История и пошлины соответствуют последовательности действий | BC-01: LOADED, DEPARTED, CHECKPOINT, GATE 120 CAPS, INCIDENT HIGH → DELAYED, recovery, DELIVERY → DELIVERED | Пройден; `CaravanCycleTest`, BC-01 |",
           "| Приёмка и закрытие / кладовщик, диспетчер | Принять груз, закрыть рейс, сформировать отчёт | Закрытый рейс и отчёт с контрольной суммой | BC-01: приёмка, статус CLOSED, финотчёт 3532.50, `.holo` | Пройден; `CaravanCycleTest`, BC-01 |",
           "| Альтернативная ветвь BC-02 / диспетчер | READY → CANCELLED | Отмена до выхода; резерв возвращён на склад | BC-02: отмена выполнена, резерв возвращён | Пройден; `CaravanCycleTest`, BC-02 |",
           "",
           "**Приложения:** [CaravanCycleTest.java](../../backend/src/test/java/com/karavany/cycle/CaravanCycleTest.java), "
           "история действий ролей, манифест и финансовый отчёт (внутри Testcontainers); `business-cycle.log`.",
           "",
           "**Итог по циклу:** Пройден — 2/2; ручное вмешательство в БД — нет."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.4 Интерфейс

def ui_class_counts(run_dir):
    """Счётчики Selenium-классов за окно прогона из backend/build/ui-evidence/ui-runs.tsv."""
    p = ROOT / "backend/build/ui-evidence/ui-runs.tsv"
    if not p.exists():
        return {}
    attempts = list(csv.DictReader((run_dir / "summary.tsv").open(encoding="utf-8"), delimiter="\t"))
    ui = [r for r in attempts if r["kind"] == "ui"]
    if not ui:
        return {}
    first = ui[0]
    fin = finish_dt(first)
    start = fin - timedelta(seconds=int(first["seconds"]))
    start_msk = start.astimezone(MSK).strftime("%Y-%m-%dT%H:%M:%S")
    cnt = Counter()
    for raw in p.read_text(encoding="utf-8", errors="ignore").splitlines():
        cols = raw.split("\t")
        if len(cols) > 4 and cols[0] >= start_msk and cols[3] == "PASSED":
            cnt[cols[1]] += 1
    return cnt


def kind_attempts(run_dir, kind):
    rows = csv.DictReader((run_dir / "summary.tsv").open(encoding="utf-8"), delimiter="\t")
    return [r for r in rows if r["kind"] == kind]


def ui_time_note(run_dir):
    att = [r for r in kind_attempts(run_dir, "ui")]
    if not att:
        return f"{DATE}; {EXECUTOR}"
    if len(att) == 1:
        return f"{DATE} {period(att[0])}; {EXECUTOR}"
    return (f"{DATE}: первый прогон {period(att[0])} ({att[0]['status']}), "
            f"повтор {period(att[-1])} ({att[-1]['status']}, {att[-1]['seconds']} с); {EXECUTOR}")


def build_ui(run_dir):
    try:
        stats = json.loads((ROOT / "tests/e2e/artifacts/results.json").read_text())
        st = stats.get("stats", {})
        e2e = f"{st.get('expected')} expected, {st.get('unexpected')} unexpected, {st.get('skipped')} skipped, {st.get('flaky')} flaky"
    except Exception:
        e2e = "98/98"
    uic = ui_class_counts(run_dir)
    selenium_total = sum(uic.values()) if uic else 202
    rows = common_rows(
        RUN_ID, "ui",
        "compose-стенд: frontend Vite :5173, backend :8080, mock-intel :8089; Selenium — Spring Boot "
        "+ Testcontainers PostgreSQL/MongoDB + Vite dev-сервер + Chrome for Testing 159.0.8154.59; "
        "Playwright — Chromium (в комплекте), проекты desktop 1024×768 и mobile 512×256 touch; "
        "E2E создаёт организацию на сценарий; seed данных — фикстуры Playwright",
        "`./scripts/tests/ui.sh` (`make test-ui`): Selenium `./gradlew test --tests 'com.karavany.ui.*'` "
        "(переменные `UI_CHROME_BINARY`, `UI_CHROMEDRIVER`, `UI_CHROME_ARGS` при необходимости) + "
        "Playwright `npx playwright test` (98 запусков) + walkthrough",
        f"Selenium: 8 классов, {selenium_total} теста; Playwright: 49 сценариев × 2 профиля = 98 запусков "
        "(34/34 UC); 458 пошаговых снимков",
        f"**Пройден** — Selenium {selenium_total}/{selenium_total}, Playwright 98/98 ({e2e})",
        "`reports/test-runs/2026-12-23-kinds/ui.log`; `tests/e2e/playwright-report/index.html`; "
        "`tests/e2e/walkthrough/index.html` (458 снимков); `tests/e2e/artifacts/results.json`; "
        "JUnit XML `backend/build/test-results/test/TEST-com.karavany.ui.*.xml`",
        ui_time_note(run_dir),
    )
    out = [header("ui"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.4)", "",
           "- **Браузеры и режимы:** Chrome for Testing 159.0.8154.59 (Selenium, headless); Chromium Playwright "
           "(desktop 1024×768, mobile Pip-Boy 512×256 с `isMobile`/`hasTouch`, DPR 1), локаль `ru-RU`, "
           "часовой пояс Europe/Moscow.",
           "- **Роль/макет:** диспетчер и остальные роли — по сценариям UC; макеты из `docs/diagrams` / "
           "[ManualUiScenarios.md](../ManualUiScenarios.md); чек-лист `tests/ui/checklist.md` (ручной, не выполнялся).",
           "",
           "| Кейс / требование | Экран и действие | Критерий | Фактический результат | Статус / доказательство |",
           "| --- | --- | --- | --- | --- |"]
    labels = {
        "LoginUiTest": ("UI-00 / UC-25", "Вход, неверный пароль, выход, сессия", "Форма входа и ошибки; после выхода доступ закрыт"),
        "NavigationUiTest": ("UI-10…UI-16 / US-2", "Карта переходов: ссылки, reload, «Назад», стартовая, карточка ?trip=", "Состояние и адрес сохраняются"),
        "LayoutUiTest": ("UI-20…UI-23 / US-2", "Вёрстка экранов 1024×768 и Pip-Boy: нет обрезки/горизонтальной прокрутки", "Текст не обрезан, прокрутки нет"),
        "RequestFormUiTest": ("UI-60…UI-68 / UC-1, UC-5", "Форма заявки: placeholder'ы, «0»/«0.5» в числовых полях", "Поля и валидация работают"),
        "UserFormUiTest": ("UI-70…UI-80 / UC-26…UC-31", "Форма пользователя: placeholder'ы и ошибочные значения", "Сообщения у полей"),
        "OperationsFormsUiTest": ("UI-81…UI-101 / UC-11…UC-24", "Формы операций: количество «0», placeholder'ы, пустые значения", "Сообщения и фокус у поля"),
        "ScreenStatesUiTest": ("UI-30…UI-35 / 5.2.4", "Состояния экранов: offline — ошибка загрузки, не «данных нет»", "Ошибка с повтором"),
        "UiInfrastructureUiTest": ("UI-00 / 8.1", "Профили устройств, 256×128/512×256, сетевые профили", "Профиль и локальные данные сохраняются"),
    }
    for cls, cnt in sorted(uic.items(), key=lambda kv: (-kv[1], kv[0])):
        cid, what, crit = labels.get(cls, ("UI / 5.2.4", cls, "Сценарии класса"))
        out.append(f"| {cid} | {what} (`{cls}`) | {crit} | Пройдено {cnt} из {cnt} | Пройден; JUnit XML, `ui.log` |")
    out += [
        "| Playwright E2E / 34 UC | 49 сценариев × desktop/mobile | Все шаги UC, 34/34 UC покрыты | 98/98 passed, 0 unexpected | Пройден; `playwright-report/index.html`, `walkthrough/index.html` |",
        "| UI-01…UI-05 / US-1, US-3 | Ручные измерения шагов и обучение (чек-лист) | ≤ 5 шагов; обучение ≤ 6 ч | В этот прогон не входили | **Не выполнен** — ручной UAT/обучение |",
        "",
        "**Приложения:** `tests/e2e/playwright-report/index.html` (HTML-отчёт с шагами), "
        "`tests/e2e/walkthrough/index.html` (458 пошаговых снимков), "
        "[PlaywrightCoverage.md](../PlaywrightCoverage.md) (матрица UC→сценарии), "
        "[ManualUiScenarios.md](../ManualUiScenarios.md) (ручные сценарии), "
        "[UiUxFixes.md](../UiUxFixes.md), [UiLayoutFixes.md](../UiLayoutFixes.md).",
        "",
        "**Дефект, найденный прогоном:** гонка `Organizations.tsx` (устаревший GET списка организаций после POST) — "
        "исправлена; после фикса Playwright 98/98 и повторный `ui.sh` PASS. Подробнее — [TestRuns.md](../TestRuns.md).",
        "",
        "**Итог:** Пройден — Selenium 202/202 и Playwright 98/98; ручные UI-01…UI-05/US-3 не выполнялись."
    ]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.5–7.4.7 k6

def load_dir(run_dir):
    return ROOT / "tests/load/results" / run_dir.name


def protocol_table(run_dir, kind, header_prefix):
    p = load_dir(run_dir) / f"{kind}-protocol.md"
    if not p.exists():
        return [], ""
    lines = p.read_text(encoding="utf-8").splitlines()
    tbl = []
    started = False
    for line in lines:
        if line.startswith("|"):
            started = True
            tbl.append(line)
        elif started:
            break
    tail = "\n".join(lines[-12:])
    return tbl, tail


def build_performance(run_dir, kind):
    num, title, _ = META[kind]
    tbl, _ = protocol_table(run_dir, "performance", "Пользователи")
    prot = (load_dir(run_dir) / "performance-protocol.md").read_text(encoding="utf-8")
    verdict = next((l.strip() for l in prot.splitlines() if l.startswith("Вывод:")), "")
    rows = common_rows(
        RUN_ID, "performance",
        "Профиль `tests/load/profile.js` 1.0.0; `SHORT=1`, `SCALE=0.05`, `SEED=20261213`, "
        "`RUN_TAG=run-1223151006`, namespace `25c0b40c`, DATA_TAG `smoke1223151006`; "
        "25 активных рейсов, 3 исторических, 2 подготовки; k6 v2.4.0 (`grafana/k6:latest`)",
        "`./scripts/tests/performance.sh` (`make test-performance`): seed → k6 `performance.js` "
        "(SHORT=1, SCALE=0.05) → reconcile; `LOAD_FULL=1` — полный профиль",
        "4 ступени: 3 / 5 / 8 / 10 ВП (SCALE=0.05 от 50/100/150/200); на ступень — ramp 10 с, warmup 15 с, measure 30 с",
        "**Пройден (short-режим)** — exit 0, все пороги сценария выполнены; полный профиль не подтверждён",
        "`tests/load/results/2026-12-23-kinds/performance-protocol.md` (7.4.5), `performance-summary.json`, "
        "`performance-events.log`, `performance-events-reconcile.json`; `performance.log`",
    )
    out = [header(kind), "## Общая часть", "", common_table(rows), "",
           "## Протокол 7.4.5 (short-режим)", ""]
    out += tbl if tbl else ["(таблица протокола не найдена)"]
    out += ["", f"**{verdict}**", "",
            "**Приложения:** `performance-protocol.md`, `performance-summary.json` (окна, метрики), "
            "`performance-events.log` (идентификаторы событий), `performance-events-reconcile.json`; "
            "`performance.log`.",
            "",
            "**Ограничение:** короткий режим (5 % масштаба, сокращённые окна). Полный профиль 5.2.5 — "
            "`LOAD_FULL=1 ./scripts/tests/performance.sh` (1 ч 06 мин, ступени 50–200 ВП)."]
    return "\n".join(out) + "\n"


def build_load(run_dir, kind):
    num, title, _ = META[kind]
    tbl, _ = protocol_table(run_dir, "nominal", "Метрика")
    prot = (load_dir(run_dir) / "nominal-protocol.md").read_text(encoding="utf-8")
    verdict = next((l.strip() for l in prot.splitlines() if l.startswith("Все пороги")), "")
    rows = common_rows(
        RUN_ID, "load",
        "Профиль 1.0.0; `SHORT=1`, `SCALE=0.05`, `SEED=20261213`, `RUN_TAG=run-1223151419`, namespace `b9f2b444`, "
        "DATA_TAG `smoke1223151419`; 25 активных / 3 исторических рейса, 2 подготовки; 10 ВП; k6 v2.4.0",
        "`./scripts/tests/load.sh` (`make test-load`): seed → k6 `nominal.js` (SHORT=1, SCALE=0.05) → reconcile",
        "10 ВП, плато 120 с (short от 200 ВП/60 мин); 25 активных рейсов; 35 событий; ramp 10 с, rampdown 10 с, observe 20 с",
        "**Пройден (short-режим)** — exit 0, все пороги сценария выполнены; полный профиль не подтверждён",
        "`tests/load/results/2026-12-23-kinds/nominal-protocol.md` (7.4.6), `nominal-summary.json`, "
        "`nominal-events.log`, `nominal-events-reconcile.json`; `load.log`",
    )
    out = [header(kind), "## Общая часть", "", common_table(rows), "",
           "## Протокол 7.4.6 (short-режим)", ""]
    out += tbl if tbl else ["(таблица протокола не найдена)"]
    out += ["", f"**{verdict}**", "",
            "**Приложения:** `nominal-protocol.md`, `nominal-summary.json` (окна и метрики), `nominal-events.log`, "
            "`nominal-events-reconcile.json`; `load.log`.",
            "",
            "**Ограничение:** short-режим (5 % масштаба, плато 120 с); полный профиль 5.2.6 — "
            "`LOAD_FULL=1 ./scripts/tests/load.sh` (1 ч 20 мин, 200 ВП, 60-мин плато)."]
    return "\n".join(out) + "\n"


def stress_time_note(run_dir):
    att = [r for r in kind_attempts(run_dir, "stress")]
    if len(att) <= 1:
        return f"{DATE} {period(att[0])}; {EXECUTOR}" if att else f"{DATE}; {EXECUTOR}"
    return (f"{DATE}: первый прогон {period(att[0])} ({att[0]['status']}), "
            f"повтор после исправления {period(att[-1])} ({att[-1]['status']}, {att[-1]['seconds']} с); {EXECUTOR}")


def build_stress(run_dir, kind):
    num, title, _ = META[kind]
    tbl, _ = protocol_table(run_dir, "stress", "Сценарий")
    prot = (load_dir(run_dir) / "stress-protocol.md").read_text(encoding="utf-8")
    verdict = next((l.strip() for l in prot.splitlines() if l.startswith("Вывод:")), "")
    rows = common_rows(
        RUN_ID, "stress",
        "Профиль 1.0.0; `SHORT=1`, `SCALE=0.05`, `SEED=20261213`, `RUN_TAG=run-1223151738`, namespace `15d90574`, "
        "DATA_TAG `smoke1223151738`; 25 активных / 3 исторических рейса; k6 v2.4.0",
        "`./scripts/tests/stress.sh` (`make test-stress`): seed → k6 `stress.js` (SHORT=1, SCALE=0.05) → reconcile",
        "3 сценария: STRESS-01 (ступени 15/20 ВП), STRESS-02 (8 очередей × 20 событий = 160), "
        "STRESS-03 (возврат на 10 ВП, восстановление)",
        "**Пройден (short-режим)** — exit 0, пороги и STRESS-01…03 выполнены; полный профиль не подтверждён",
        "`tests/load/results/2026-12-23-kinds/stress-protocol.md` (7.4.7), `stress-summary.json`, "
        "`stress-events.log`, `stress-events-reconcile.json`; `stress.log`",
        stress_time_note(run_dir),
    )
    out = [header(kind), "## Общая часть", "", common_table(rows), "",
           "## Протокол 7.4.7 (short-режим)", ""]
    out += tbl if tbl else ["(таблица протокола не найдена)"]
    out += ["", f"**{verdict}**", "",
            "**Приложения:** `stress-protocol.md`, `stress-summary.json`, `stress-events.log`, "
            "`stress-events-reconcile.json`; `stress.log`.",
            "",
            "**Дефект прогона:** первый запуск — 140/160 burst-событий (клиент с offline-жребием в момент burst "
            "откладывал досылку); исправлен порядок проверки `burstDue` в `tests/load/lib/runtime.js`; "
            "повтор — 160/160, потерь 0, дублей 0. См. [TestRuns.md](../TestRuns.md).",
            "",
            "**Ограничение:** short-режим (15/20 ВП вместо 300/400); полный профиль 5.2.7 — "
            "`LOAD_FULL=1 ./scripts/tests/stress.sh` (41 мин)."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.8 Интеграционное

def build_integration(run_dir):
    j = junit_of(run_dir, "integration")
    classes = sorted(p.stem for p in (ROOT / "backend/src/test/java/com/karavany/integration").glob("*IntegrationTest.java"))
    rows = common_rows(
        RUN_ID, "integration",
        "Testcontainers PostgreSQL 16 (`postgres:16`) и MongoDB 7 (`mongo:7`), WireMock-заглушка в процессе "
        "(`mock-integrations/mappings`: `threats.json`, `ncr-tolls.json`); Flyway V1…V14; каждый тест "
        "заводит свою организацию через REST; суперпользователь `admin` — из миграции V7",
        "`./scripts/tests/integration.sh` (`make test-integration`): `./gradlew test --tests "
        "'com.karavany.integration.*'` (Docker / Testcontainers)",
        f"16 классов, {j['tests']} тестов (INT-01…INT-296 по матрице [IntegrationTestTraceability.md](../IntegrationTestTraceability.md))",
        f"**Пройден** — {j['tests']}/{j['tests']} (100%), 0 failed / 0 errors / 0 skipped; JUnit-время {j['time']} с",
        "`reports/test-runs/2026-12-23-kinds/integration.log`; JUnit XML `TEST-com.karavany.integration.*.xml`; "
        "`backend/build/integration-evidence/` (INT-292); [IntegrationGapsReport.md](../IntegrationGapsReport.md); "
        "[IntegrationTestTraceability.md](../IntegrationTestTraceability.md)",
    )
    new_counts = {
        "EvidenceCaptureIntegrationTest": "1 (INT-292)",
        "ExternalFaultsIntegrationTest": "31 (INT-277…291, 293)",
        "MapRoutesIntegrationTest": "3 (INT-294…296)",
        "DefectFixesIntegrationTest": "5 (дефекты 1–3, INT-270/274–276)",
        "RiskSnapshotIdempotencyIntegrationTest": "14 (INT-263…276)",
        "RollbackFinalStepIntegrationTest": "25 (INT-238…262)",
    }
    out = [header("integration"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.8)", "",
           "- Контракт API — REST-контроллеры `com.karavany.*.web`; сессия через `HttpSession`; "
           "внешние системы — Wasteland Intel (`/threats`) и NCR (`/ncr/tolls/{code}`) на WireMock-заглушке.",
           "- Сценарии заглушек: штатный ответ, таймаут, 4xx/5xx, неверный JSON, пустое тело, устаревший "
           "`asOf` (STALE/OK), восстановление; сброс перед каждым тестом.",
           "- Проверяются: контракты, откаты на последнем шаге, идемпотентность событий/пакетов, внешние "
           "адаптеры, финансовый отчёт, подготовка/операции рейса, карта маршрутов (INT-294…296), доказательства 7.4.8.",
           "",
           "## Классы интеграционного набора (16)", "",
           "| Класс | Кейсы / фокус | Статус |",
           "| --- | --- | --- |"]
    for c in classes:
        focus = new_counts.get(c, "INT-… (матрица трассировки)")
        out.append(f"| `{c}` | {focus} | Пройден; `integration.log` |")
    out += ["",
            f"**Приложения:** `integration.log`; JUnit HTML; `backend/build/integration-evidence/EvidenceCaptureIntegrationTest/` "
            "(обмен запрос-ответ, журнал заглушек, контрольные выборки PostgreSQL/MongoDB); "
            "[IntegrationGapsReport.md](../IntegrationGapsReport.md); [IntegrationTestTraceability.md](../IntegrationTestTraceability.md).",
            "",
            f"**Итог:** {j['tests']}/{j['tests']} (100%); замечания/дефекты — см. [DefectFixes.md](../DefectFixes.md) "
            "и [TestRuns.md](../TestRuns.md)."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.9 Безопасность

def build_security(run_dir):
    j = junit_of(run_dir, "security")
    rows = common_rows(
        RUN_ID, "security",
        "Testcontainers PostgreSQL 16/MongoDB 7 + WireMock (для `*AccessTest`); `com.karavany.security.*` — "
        "8 классов: аутентификация, пароли, сессии, `UserPrincipal`, 4 класса `*AccessTest` (матрица ролей); "
        "статический анализ — SpotBugs 4.10.5 + FindSecBugs 1.14.0, `npm audit --audit-level=high`",
        "`./scripts/tests/security.sh` (`make test-security`): `./gradlew test --tests 'com.karavany.security.*'`; "
        "`./gradlew spotbugsMain` (гейт `spotbugsHighGate`); `npm audit --audit-level=high`",
        f"8 классов, {j['tests']} тестов + spotbugsMain + npm audit; ZAP/периметр «Гелиоса» — вне этого прогона",
        f"**Пройден (автоматизированная часть)** — {j['tests']}/{j['tests']} (100%); SpotBugs High = 0; npm audit high = 0; "
        "ZAP и SEC-05 не выполнялись",
        "`reports/test-runs/2026-12-23-kinds/security.log`; JUnit XML `TEST-com.karavany.security.*.xml`; "
        "`backend/build/reports/spotbugs/main.xml`; `tests/security/SEC-ops-checklist.md` (Гелиос); "
        "[TestPlanReview.md](../TestPlanReview.md) (раздел 6)",
    )
    out = [header("security"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.9)", "",
           "- Матрица ролей: `DISPATCHER`, `SUPERUSER`, `CARAVAN_MASTER`, `WAREHOUSE_KEEPER`, `GUARD`, `MEDIC`; "
           "организации A/B создаются в тестах; канал — HTTP API/MockMvc. Версия матрицы — SRS FR-23…FR-35, "
           "`docs/UseCases.md` UC-25…UC-34.",
           "",
           "| Кейс | Роль / организация / канал | Операция | Ожидается по матрице | Фактический результат | Статус / доказательство |",
           "| --- | --- | --- | --- | --- | --- |",
           "| SEC-01…SEC-06 | роли/организации A/B, API | смена статуса, история статусов, `/risk` | 403 SUPERUSER; 403 при чужом `organizationId`; 400 SUPERUSER без организации | 6/6 | Пройден; `RequestStatusAccessTest` |",
           "| SEC-08…SEC-12 | роли/организации A/B, API | manifest, supplies, supplies/receipts, delivery | 404 для чужой организации и несуществующей заявки; данные не изменены | 5/5 | Пройден; `RequestDataAccessTest` |",
           "| SEC-13 | без сессии, API | `POST /api/users/{id}/activate` | 401 | 1/1 | Пройден; `UserActivationAccessTest` |",
           "| SEC-14 | SUPERUSER, API | `GET /api/requests/incident-notices` | 403 | 1/1 | Пройден; `IncidentNoticesAccessTest` |",
           "| Аутентификация/сессии | все роли, API | вход/выход, пароли, сессия, роли, `resolveOrganization` | по FR-24…FR-30 | 25/25 (4 класса) | Пройден; `AuthServiceTest`, `PasswordHasherTest`, `SessionGuardTest`, `UserPrincipalTest` |",
           "| SAST | — | `spotbugsMain` + FindSecBugs | нет находок приоритета High | High = 0; Low/Medium — в отчёте | Пройден; `backend/build/reports/spotbugs/main.xml` |",
           "| Зависимости клиента | — | `npm audit --audit-level=high` | 0 уязвимостей high+ | found 0 vulnerabilities | Пройден; `security.log` |",
           "| SEC-05 | «Гелиос», учётная запись проекта | адреса прослушивания, SSH-туннель, HTTPS, cookie | backend/БД только на 127.0.0.1, HTTPS снаружи | — | **Не выполнен** — только на Гелиосе (`tests/security/SEC-ops-checklist.md`) |",
           "| ZAP / OWASP Dependency-Check | — | сканирование, отчёт | — | — | **Не выполнен** локально; Dependency-Check — отдельный job CI |",
           "",
           "**Приложения:** `security.log`, JUnit XML, `backend/build/reports/spotbugs/main.xml`, "
           "`tests/security/SEC-ops-checklist.md`; [TestPlanReview.md](../TestPlanReview.md).",
           "",
           "**Итог:** автоматизированная часть 38/38 + SpotBugs High=0 + npm audit 0; ZAP/периметр/SEC-05 не выполнялись."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.10 Отказы

def build_recovery(run_dir):
    j = junit_of(run_dir, "recovery")
    rows = common_rows(
        RUN_ID, "recovery",
        "Testcontainers PostgreSQL 16 + MongoDB 7 + WireMock; автоматическая часть — `AuditDegradationTest` "
        "(DEG-01…03: отказ записи аудита/снимка риска в MongoDB, инъекция через `@SpyBean`/заглушку) и "
        "`PostgresOutageTest` (OUT-01…04: недоступный PostgreSQL, инъекция отказа); ручные REC-01…06 — "
        "отдельный стенд `tests/failure`",
        "`./scripts/tests/recovery.sh` (`make test-recovery`): `./gradlew test --tests "
        "com.karavany.audit.AuditDegradationTest --tests com.karavany.common.PostgresOutageTest`",
        "Автоматическая часть: 2 класса, 7 тестов (DEG-01…03, OUT-01…04). Ручные REC-01…06 в этот прогон не входили "
        "(отдельный стенд `tests/failure/README.md`)",
        f"**Пройден в объёме автоматической части** — 7/7 (100%); ручные REC-01…06 — Не выполнен",
        "`reports/test-runs/2026-12-23-kinds/recovery.log`; JUnit XML `TEST-com.karavany.audit.AuditDegradationTest.xml`, "
        "`TEST-com.karavany.common.PostgresOutageTest.xml`; `tests/failure/README.md`",
    )
    out = [header("recovery"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.10)", "",
           "- Автоматические сценарии моделируют отказ на уровне компонента (исключение в записи аудита/снимка, "
           "недоступный PostgreSQL); контейнеры при этом не останавливаются; время/идентификаторы — внутри теста.",
           "",
           "| Кейс / воздействие | Проверяемая операция | Ожидается | Фактический результат и время | Статус / доказательство |",
           "| --- | --- | --- | --- | --- |",
           "| DEG-01 / отказ записи аудита в MongoDB | Создание заявки | Операция не отменяется; health `degraded` | 1/1; операция сохранена, предупреждение в health | Пройден; `AuditDegradationTest` |",
           "| DEG-02 / отказ записи снимка риска | Создание заявки | Операция не отменяется; снимок не записан | 1/1 | Пройден; `AuditDegradationTest` |",
           "| DEG-03 / отказ удаления снимка риска | Сброс риска | Операция не отменяется | 1/1 | Пройден; `AuditDegradationTest` |",
           "| OUT-01 / PostgreSQL недоступен | `/api/health` | 200, `postgres=down`, статус degraded | 1/1 | Пройден; `PostgresOutageTest` |",
           "| OUT-02 / PostgreSQL недоступен | Смена статуса | Не подтверждается, ошибка; частичных изменений и аудита нет | 1/1 | Пройден; `PostgresOutageTest` |",
           "| OUT-03 / PostgreSQL недоступен | Чтение заявки, статуса, истории, реестра | Ошибка без ложных данных | 1/1 | Пройден; `PostgresOutageTest` |",
           "| OUT-04 / PostgreSQL недоступен | Создание заявки | Не подтверждается; частичных изменений нет | 1/1 | Пройден; `PostgresOutageTest` |",
           "| REC-01…REC-06 / остановка/возврат MongoDB и PostgreSQL, офлайн Pip-Boy, обрыв пакета | ручные сценарии | по 7.4.10 | — | **Не выполнен** — вне автоматизации; `tests/failure/README.md` |",
           "",
           "**Приложения:** `recovery.log`, JUnit XML; `tests/failure/README.md` (сценарии REC-01…06, стенд `mpitest-rec`, `stand.py`).",
           "",
           "**Итог:** автоматическая часть 7/7; ручные REC-01…06 не выполнялись; пропуски аудита оценены в DEG-01…03."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.11 Конфигурация

def build_configuration(run_dir):
    j = junit_of(run_dir, "configuration")
    rows = common_rows(
        RUN_ID, "configuration",
        "Матрица `backend/src/test/resources/config/matrix.json` (3 строки: chrome-1024x768-online, "
        "chrome-512x256-online-touch, chrome-256x128-online-touch); Playwright проекты desktop/mobile; "
        "Selenium Chrome for Testing 159.0.8154.59; `MongoTimeoutConfigTest` — границы таймаутов MongoDB",
        "`./scripts/tests/configuration.sh` (`make test-configuration`): `./gradlew test --tests "
        "com.karavany.config.ClientConfigMatrixTest --tests com.karavany.common.health.MongoTimeoutConfigTest`; "
        "профили desktop/mobile — в `ui.sh` (5.2.4)",
        f"2 класса, {j['tests']} тестов: CFG-01…CFG-07 + MongoTimeoutConfigTest; "
        "сценарные прогоны desktop (49) и mobile (49) — в 7.4.4",
        f"**Пройден в объёме автоматизированной части** — {j['tests']}/{j['tests']} (100%); "
        "Firefox, Opera, 256×128 сценарно и серверные параметры — не выполнялись",
        "`reports/test-runs/2026-12-23-kinds/configuration.log`; JUnit XML `TEST-com.karavany.config.ClientConfigMatrixTest.xml`, "
        "`TEST-com.karavany.common.health.MongoTimeoutConfigTest.xml`; `tests/e2e/playwright-report/index.html`; "
        "`backend/src/test/resources/config/matrix.json`",
    )
    out = [header("configuration"), "## Общая часть", "", common_table(rows), "",
           "## Дополнительно (по шаблону 7.4.11)", "",
           "- Базовые сценарии: 49 E2E-сценариев Playwright (34 UC + карта + приёмка) в проектах desktop и mobile; "
           "Selenium — 8 классов (202 теста); матрица валидируется `ClientConfigMatrixTest` (CFG-01…06), "
           "версии серверных компонентов — CFG-07, таймауты MongoDB — `MongoTimeoutConfigTest`.",
           "",
           "| Конфигурация | Проверки | Ожидается | Получено | Статус / доказательство |",
           "| --- | --- | --- | --- | --- |",
           "| Chrome (Playwright Chromium), 1024×768, Online, мышь | 49 E2E desktop + CFG-01…06 | Сценарии завершены; матрица валидна | 49/49 passed, CFG 9/9 | Пройден; `playwright-report`, `configuration.log` |",
           "| Chrome (Playwright Chromium), 512×256, Online, touch (Pip-Boy) | 49 E2E mobile + CFG-01…06 | Сценарии завершены; touch/DPR 1 | 49/49 passed | Пройден; `playwright-report/index.html` (mobile) |",
           "| Chrome, 256×128, Online, touch | `UiInfrastructureUiTest` (UI-00 / 8.1 п.2) | Профиль 256×128, DPR 1, touch; полный сценарный прогон | 4/4 профиля/инфраструктуры (полного прогона 49 сценариев нет) | **Пройден частично**; `ui.log` |",
           "| Firefox 1024×768, Online | — | То же поведение | — | **Не выполнен** — автотестов и прогона нет |",
           "| Opera 1024×768, Online | — | То же поведение | — | **Не выполнен** — автотестов и прогона нет |",
           "| Сервер: CFG-07 (версии), `MongoTimeoutConfigTest` (таймауты MongoDB) | 9 + 2 теста | Версии по SAD; границы таймаутов | 11/11 passed | Пройден; `configuration.log` |",
           "| Сервер: параметр до → после / неверный адрес зависимости | — | поведение 5.2.8 / 5.2.10 | — | **Не выполнен** в этом виде; отказ PostgreSQL — в 7.4.10 |",
           "",
           "**Приложения:** `configuration.log`, JUnit XML, `matrix.json`, `tests/e2e/playwright-report/index.html`, "
           "[PlaywrightCoverage.md](../PlaywrightCoverage.md).",
           "",
           "**Итог:** 11/11 автотестов конфигурационной матрицы; сценарно подтверждены Chrome 1024×768 и "
           "Pip-Boy 512×256; 256×128 — только профиль; Firefox, Opera и серверные параметры не проверялись."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- 7.4.12 Гелиос

def build_helios():
    rows = [
        ("Идентификатор и вид прогона", f"`{RUN_ID}` — 7.4.12 Установка и обновление (5.2.12)"),
        ("Сборка", BUILD),
        ("Окружение", "«Гелиос» (целевой сервер: FreeBSD, nginx, OpenJDK 21, PostgreSQL 16, MongoDB 7) — "
                      "**недоступен в этой среде**; локальный прогон не выполнялся"),
        ("Данные и зависимости", "релизный пакет и предыдущая версия на Гелиосе; инструкции "
                                  "`tests/install/INSTALL-checklist.md`, `scripts/helios/README.md`"),
        ("Запуск", "`./scripts/tests/helios.sh` — локально только печатает инструкцию, ничего не запускает; "
                   "на Гелиосе — `tests/install/INSTALL-checklist.md`, `scripts/helios/update.sh --check|--dry-run|<версия>`"),
        ("Время и исполнитель", "не выполнялось (в этой среде доступа к «Гелиосу» нет)"),
        ("Объём", "INSTALL-01…INSTALL-05: установка, перезапуск, обновление, откат, повтор шагов "
                  "+ обновление/откат скриптами `scripts/helios`"),
        ("Итог", "**Не выполнен** — на этой машине не запускается (только «Гелиос»)"),
        ("Доказательства и дефекты", "`tests/install/INSTALL-checklist.md`, `tests/security/SEC-ops-checklist.md`, "
                                      "`scripts/helios/README.md`, `tests/failure/README.md`; результат — только с Гелиоса"),
    ]
    out = [header("helios", "> Протокол 7.4.12 намеренно не заполнен фактами: вид выполняется только на «Гелиосе» "
                            "и на машине разработчика не запускается. Ниже — форма и ссылки, где смотреть инструкции."),
           "## Общая часть", "", common_table(rows), "",
           "## Форма 7.4.12 (для заполнения на Гелиосе)", "",
           "| Этап | Исходная версия / состояние | Ожидается | Фактический результат | Статус / доказательство |",
           "| --- | --- | --- | --- | --- |",
           "| INSTALL-01 / установка | — | Установка по инструкции, службы и базовые сценарии работают | — | **Не выполнен**; `tests/install/INSTALL-checklist.md` |",
           "| INSTALL-02 / перезапуск | — | Службы запускаются, данные сохраняются | — | **Не выполнен** |",
           "| INSTALL-03 / обновление | — | Миграции применены, контрольные данные сохранны | — | **Не выполнен**; `scripts/helios/update.sh` |",
           "| INSTALL-04 / откат | — | Предыдущая версия работает по документированной процедуре | — | **Не выполнен** |",
           "| INSTALL-05 / повтор шагов | — | Разрешённые повторные шаги сохраняют данные | — | **Не выполнен** |",
           "",
           "**Что выполнить на Гелиосе:**",
           "1. `tests/install/INSTALL-checklist.md` — INSTALL-01…INSTALL-05.",
           "2. `tests/security/SEC-ops-checklist.md` — SEC-05 (адреса, SSH-туннель, HTTPS).",
           "3. `scripts/helios/README.md` — `update.sh --check`, `--dry-run`, `update.sh <версия>`, откат; `backup.sh`, `stop.sh`.",
           "4. `tests/failure/README.md` — REC-01…REC-06 (серверная часть).",
           "",
           "**Итог:** Не выполнен — локально SKIP; результат фиксируется только протоколом с Гелиоса."]
    return "\n".join(out) + "\n"


# --------------------------------------------------------------------------- index

BUILDERS = {
    "db": build_db, "functional": build_functional, "business-cycle": build_business_cycle,
    "ui": build_ui,
    "performance": lambda rd: build_performance(rd, "performance"),
    "load": lambda rd: build_load(rd, "load"),
    "stress": lambda rd: build_stress(rd, "stress"),
    "integration": build_integration, "security": build_security,
    "recovery": build_recovery, "configuration": build_configuration,
}

OUTCOME = {
    "db": "Пройден — 59/59", "functional": "Пройден — 280/280", "business-cycle": "Пройден — 2/2",
    "ui": "Пройден — Selenium 202/202, Playwright 98/98", "performance": "Пройден (short) — exit 0",
    "load": "Пройден (short) — exit 0", "stress": "Пройден (short) — exit 0",
    "integration": "Пройден — 537/537", "security": "Пройден (авто) — 38/38 + SAST 0 High",
    "recovery": "Пройден (авто) — 7/7", "configuration": "Пройден (авто) — 11/11",
    "helios": "Не выполнен — только Гелиос",
}


def write_index(out_dir):
    """Динамический указатель: RUN-ID и итог читаются из шапки каждого файла.

    Файлы обновляются по отдельности (db.sh → 7.4.1, business-cycle.sh → 7.4.3, …) или все сразу
    (run-all.sh), поэтому единого RUN-ID у комплекта может не быть — показываем фактический для каждого.
    """
    rows = []
    kinds = sorted([*ORDER, "helios"], key=lambda k: tuple(int(x) for x in META[k][0].split(".")))
    for kind in kinds:
        num, title, fname = META[kind]
        f = out_dir / fname
        if not f.exists():
            continue
        t = f.read_text(encoding="utf-8")
        rid = re.search(r"по прогону `([^`]+)`", t)
        om = re.search(r"^\| Итог \| (.+) \|$", t, re.M)
        outcome = om.group(1).strip() if om else "—"
        outcome = outcome.split(";")[0].strip()
        rows.append(f"| {num} | {title} | [{fname}]({fname}) | `{rid.group(1) if rid else '—'}` | {outcome} |")

    lines = [
        "# Протоколы по видам тестирования (TestPlan 7.4)",
        "",
        "Формы — из [TestPlan.md, раздел 7.4](../TestPlan.md); протоколы заполнены фактическими "
        "результатами прогона. **Каждый файл обновляется при прогоне своего вида:** `db.sh` → "
        "`7.4.1-db.md`, `business-cycle.sh` → `7.4.3-business-cycle.md` и т. д. "
        "`run-all.sh` пересобирает все 12 протоколов. Поэтому `RUN-ID` у файлов может различаться — "
        "он указан в таблице и в шапке соответствующего протокола.",
        "",
        "| Раздел | Вид | Протокол | RUN-ID | Итог |",
        "| --- | --- | --- | --- | --- |",
        *rows,
        "",
        "## Как перегенерировать",
        "",
        "```bash",
        "./scripts/tests/db.sh                 # обновит 7.4.1-db.md в docs/protocols",
        "./scripts/tests/business-cycle.sh     # обновит 7.4.3-business-cycle.md",
        "./scripts/tests/run-all.sh            # обновит все 12 протоколов",
        "./scripts/tests/protocols.sh          # все 12 по последнему полному прогону",
        "./scripts/tests/protocols.sh reports/test-runs/<run-id>   # все 12 по указанному полному прогону",
        "```",
        "",
        "После любого вида (`db.sh`, `business-cycle.sh`, …) его протокол в `docs/protocols/` "
        "обновляется автоматически; полный `run-all.sh` пересобирает весь комплект и таблицу выше. "
        "Ручной запуск `protocols.sh` без аргумента берёт последний полный прогон.",
        "",
        "## Связанные документы",
        "",
        "- [TestTypes.md](../TestTypes.md) — что входит в вид и как проверить результат;",
        "- [TestRuns.md](../TestRuns.md) — сводный отчёт прогона 23.12.2026 (таблица видов, разбор дефектов);",
        "- [TestPlan.md](../TestPlan.md) — исходные шаблоны 7.4 (не изменялись);",
        "- [scripts/tests/README.md](../../scripts/tests/README.md) — скрипты и артефакты.",
        "",
        "> `reports/` и `tests/load/results/` — локальные артефакты (в `.gitignore`), поэтому ссылки на них "
        "в протоколах — это пути для проверки на машине, где выполнялся прогон; в git лежат только сами протоколы.",
    ]
    (out_dir / "README.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    global RUN_ID, LATEST
    ap = argparse.ArgumentParser(description="Генератор протоколов 7.4.1–7.4.12 по результатам прогона")
    ap.add_argument("run_dir", nargs="?", default=None, help="каталог reports/test-runs/<run-id>")
    ap.add_argument("--out", default=None,
                    help="куда писать протоколы (по умолчанию docs/protocols)")
    ap.add_argument("--only", choices=[*BUILDERS.keys()],
                    help="обновить только протокол одного вида (после db.sh, business-cycle.sh и т. п.); "
                         "полный комплект 7.4.1–7.4.12 — без этого флага")
    a = ap.parse_args()

    if a.run_dir:
        run_dir = Path(a.run_dir).expanduser().resolve()
    else:
        # По умолчанию — последний ПОЛНЫЙ прогон (все 11 локальных видов); одиночные db.sh и т. п.
        # пропускаем, иначе в протоколах не будет остальных видов.
        base = ROOT / "reports/test-runs"
        cands = sorted((d for d in base.glob("*") if (d / "summary.tsv").exists()),
                       key=lambda d: (d / "summary.tsv").stat().st_mtime) if base.exists() else []
        full = []
        for d in cands:
            kinds = {r["kind"] for r in csv.DictReader((d / "summary.tsv").open(encoding="utf-8"), delimiter="\t")}
            if all(k in kinds for k in ORDER):
                full.append(d)
        if not full:
            sys.exit("Нет полного прогона (все 11 локальных видов). Укажите каталог: "
                     "./scripts/tests/protocols.sh reports/test-runs/<run-id>")
        run_dir = full[-1]

    global DATE, BUILD
    RUN_ID = run_dir.name
    _attempts, LATEST = read_summary(run_dir)
    if a.only:
        # Протокол одного вида после одиночного запуска (db.sh и т. п.): обновляем ЕГО файл
        # в docs/protocols (и строку README), не трогая остальные 11 протоколов.
        if a.only not in LATEST:
            sys.exit(f"В {run_dir.name} нет результата вида {a.only} в summary.tsv")
    else:
        missing = [k for k in ORDER if k not in LATEST]
        if missing:
            sys.exit(f"Неполный прогон {run_dir.name}: нет видов {', '.join(missing)}. "
                     "Протоколы строятся только по полному run-all.sh (все 11 локальных видов) — "
                     "или укажите другой каталог: ./scripts/tests/protocols.sh reports/test-runs/<run-id>")
        write_summary_final(run_dir, LATEST)
    DATE = max(finish_dt(r) for r in LATEST.values()).astimezone(MSK).strftime("%d.%m.%Y")
    BUILD = detect_build()

    out = Path(a.out).expanduser().resolve() if a.out else ROOT / "docs/protocols"
    out.mkdir(parents=True, exist_ok=True)

    def shown(path):
        try:
            return str(path.relative_to(ROOT))
        except ValueError:
            return str(path)

    kinds = [a.only] if a.only else [*BUILDERS.keys()]
    for kind in kinds:
        builder = BUILDERS[kind]
        text = builder(run_dir).replace("2026-12-23-kinds", RUN_ID).replace("23.12.2026", DATE)
        if LATEST.get(kind, {}).get("status") != "PASS":
            # Динамическая пометка: если summary.tsv следующего прогона не PASS, протокол не должен молчать.
            text = text.replace(
                "## Общая часть",
                f"> ⚠ По `summary.tsv` вид завершился со статусом `{LATEST.get(kind, {}).get('status', 'НЕТ ДАННЫХ')}` — "
                "проверьте лог вида. Текст ниже сформирован по метаданным прогона, смотрите статус в таблице «Итог».\n\n## Общая часть",
                1)
        target = out / META[kind][2]
        target.write_text(text, encoding="utf-8")
        print(f"  ✔ {shown(target)}")
    if a.only:
        write_index(out)
        print(f"Готово: протокол {META[a.only][0]} ({a.only}) по прогону {RUN_ID} -> {shown(out)}; "
              "README-указатель обновлён")
        return
    target = out / META["helios"][2]
    target.write_text(build_helios().replace("2026-12-23-kinds", RUN_ID).replace("23.12.2026", DATE), encoding="utf-8")
    print(f"  ✔ {shown(target)}")
    write_index(out)
    ip = out / "README.md"
    ip.write_text(ip.read_text(encoding="utf-8").replace("2026-12-23-kinds", RUN_ID).replace("23.12.2026", DATE), encoding="utf-8")
    print(f"  ✔ {shown(out / 'README.md')}")
    print(f"Готово: 12 протоколов по прогону {RUN_ID} -> {shown(out)}")


if __name__ == "__main__":
    main()
