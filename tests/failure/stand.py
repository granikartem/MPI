#!/usr/bin/env python3
"""Помощник стенда для сценариев REC-01…REC-06 (TestPlan 5.2.10) и репетиций INSTALL-01…05 (5.2.12).

Работает только через публичный REST-контракт backend (те же тела запросов, что в
backend/src/test/java/com/karavany/integration/IntegrationTestBase.java и TripIntegrationTestBase.java),
в хранилища напрямую не пишет. Все созданные объекты и сессии сохраняются в файле состояния,
каждая операция периода отказа дописывается строкой в журнал CSV — по нему затем сверяются
пропуски аудита (REC-02) и сохранность данных (REC-04, INSTALL-02…05).

Сессии ролей (cookie JSESSIONID) берутся при подготовке и переиспользуются: вход сам пишет
событие аудита в MongoDB, поэтому при остановленной MongoDB новый вход может быть недоступен.
Сессии живут в памяти backend: после перезапуска backend выполните `relogin`.

Примеры (из корня репозитория, стенд tests/failure/docker-compose.test.yml):
  python tests/failure/stand.py seed --state rec.json
  python tests/failure/stand.py seed --state inst.json --dispatcher-only     # версия 4d90d4d без /api/users
  python tests/failure/stand.py request --state rec.json --ready --tag REC-01-A
  python tests/failure/stand.py op --state rec.json --journal rec01.csv registry
  python tests/failure/stand.py op --state rec.json --journal rec01.csv create --tag REC-01-NEW
  python tests/failure/stand.py op --state rec.json --journal rec01.csv cancel --request <id>
  python tests/failure/stand.py op --state rec.json --journal rec01.csv event --kind LOADED --request <id>
  python tests/failure/stand.py op --state rec.json --journal rec01.csv login
  python tests/failure/stand.py relogin --state rec.json
  python tests/failure/stand.py replay --state rec.json --request <id> --body entry.json

Только стандартная библиотека Python 3.10+. Адрес backend: --api или MPITEST_API
(по умолчанию http://localhost:57080).
"""
from __future__ import annotations

import argparse
import csv
import datetime as dt
import json
import os
import socket
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

ADMIN_LOGIN = "admin"            # суперпользователь из миграции V7; пароль не меняется
ADMIN_PASSWORD = "admin"
PASSWORD = "Passw0rd-rec"        # начальный пароль создаваемых пользователей (от 8 символов)
TEMPLATE_PRIMM_NOVAC = "bbbbbbbb-0000-0000-0000-000000000002"   # шаблон маршрута из V2
PRIMM = (35.6100, -115.3900)
SEAL = "SEAL-REC"
ROLES = ["DISPATCHER", "WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC"]
SUPPLY_KINDS = ["WATER", "FOOD", "AMMUNITION", "MEDICAL"]
JOURNAL_FIELDS = ["started_at_utc", "finished_at_utc", "duration_ms", "operation", "role",
                  "object_id", "event_id", "http_status", "outcome"]


class Response:
    def __init__(self, status: int, raw: bytes, headers, started: float, finished: float):
        self.status = status
        self.raw = raw
        self.headers = headers
        self.started = started
        self.finished = finished

    @property
    def text(self) -> str:
        return self.raw.decode("utf-8", errors="replace")

    def json(self):
        try:
            return json.loads(self.text)
        except ValueError:
            return None

    def cookie(self) -> str | None:
        if self.headers is None:
            return None
        for value in self.headers.get_all("Set-Cookie") or []:
            first = value.split(";", 1)[0].strip()
            if first.startswith("JSESSIONID="):
                return first
        return None


def call(api: str, method: str, path: str, body=None, cookie: str | None = None, timeout: float = 90) -> Response:
    data = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(api.rstrip("/") + path, data=data, method=method)
    request.add_header("Accept", "application/json")
    if data is not None:
        request.add_header("Content-Type", "application/json")
    if cookie:
        request.add_header("Cookie", cookie)
    started = time.time()
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return Response(response.status, response.read(), response.headers, started, time.time())
    except urllib.error.HTTPError as error:
        return Response(error.code, error.read(), error.headers, started, time.time())
    except (urllib.error.URLError, socket.timeout, TimeoutError, ConnectionError) as error:
        # 0 — ответа нет совсем: соединение отвергнуто, оборвано или истёк таймаут клиента.
        return Response(0, str(error).encode("utf-8"), None, started, time.time())


def require(response: Response, expected: int, what: str):
    if response.status != expected:
        sys.exit(f"{what}: ожидался HTTP {expected}, получен {response.status}: {response.text[:500]}")
    return response.json()


def iso(ts: float) -> str:
    return dt.datetime.fromtimestamp(ts, dt.timezone.utc).isoformat(timespec="milliseconds")


def now_iso() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="milliseconds")


def short() -> str:
    return uuid.uuid4().hex[:8]


def load(path: str) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def save(path: str, state: dict) -> None:
    Path(path).write_text(json.dumps(state, ensure_ascii=False, indent=2), encoding="utf-8")


def login(api: str, user_login: str, password: str) -> str:
    response = call(api, "POST", "/api/auth/login", {"login": user_login, "password": password})
    require(response, 200, f"вход {user_login}")
    cookie = response.cookie()
    if not cookie:
        sys.exit(f"вход {user_login}: в ответе нет cookie JSESSIONID")
    return cookie


def create_user(api: str, state: dict, role: str) -> dict:
    user_login = f"{role.lower()[:4]}-{short()}"
    body = {"organizationId": state["organizationId"], "fullName": f"{role} {state['organizationName']}",
            "role": role, "login": user_login, "initialPassword": PASSWORD}
    created = require(call(api, "POST", "/api/users", body, state["admin"]["cookie"]), 201, f"создание {role}")
    user = {"id": created["id"], "login": user_login, "cookie": login(api, user_login, PASSWORD)}
    state["users"].setdefault(role, []).append(user)
    return user


def session(state: dict, role: str) -> str:
    return state["users"][role][0]["cookie"]


def cmd_seed(args) -> None:
    api = args.api
    admin_cookie = login(api, ADMIN_LOGIN, ADMIN_PASSWORD)
    name = f"REC-{short()}"
    dispatcher_login = f"disp-{short()}"
    created = require(call(api, "POST", "/api/organizations", {
        "name": name, "subscriptionTier": "STANDARD",
        "firstDispatcher": {"fullName": f"Диспетчер {name}", "login": dispatcher_login,
                            "initialPassword": PASSWORD, "contactChannel": "tg"}}, admin_cookie), 201, "организация")
    state = {"api": api, "organizationId": created["id"], "organizationName": name,
             "password": PASSWORD, "admin": {"login": ADMIN_LOGIN, "cookie": admin_cookie},
             "users": {"DISPATCHER": [{"id": created["firstDispatcher"]["id"], "login": dispatcher_login,
                                       "cookie": login(api, dispatcher_login, PASSWORD)}]},
             "requests": []}
    if not args.dispatcher_only:
        # /api/users появился в b9f9e1e (UC-26); для предыдущей версии (4d90d4d) — только диспетчер.
        for role in ROLES[1:]:
            create_user(api, state, role)
    save(args.state, state)
    print(json.dumps({"organizationId": state["organizationId"], "organizationName": name,
                      "users": {r: [u["login"] for u in us] for r, us in state["users"].items()},
                      "password": PASSWORD}, ensure_ascii=False, indent=2))


def new_request_body(tag: str) -> dict:
    return {"origin": "Primm", "destination": "Novac",
            "departureDate": (dt.date.today() + dt.timedelta(days=3)).isoformat(),
            "cargoDescription": f"Ящики {tag}", "cargoValueCaps": 1000,
            "routeId": TEMPLATE_PRIMM_NOVAC, "departureTime": "08:00"}


def make_ready(api: str, state: dict, request_id: str) -> dict:
    """Команда, манифест, припасы и DRAFT → READY — как TripIntegrationTestBase.makeReady."""
    base = f"/api/requests/{request_id}"
    dispatcher = session(state, "DISPATCHER")
    overview = require(call(api, "GET", base + "/preparation", cookie=dispatcher), 200, "обзор подготовки")
    advice = overview.get("recommendation") or {}
    guards_needed = max(1, int(advice.get("minimumGuards") or 1))
    missing = set(overview.get("team", {}).get("missingRoles") or [])
    medic_needed = "MEDIC" in missing or bool(advice.get("requiresMedic"))

    staff = require(call(api, "GET", base + "/staff", cookie=dispatcher), 200, "сотрудники")
    free: dict[str, list[str]] = {}
    for member in staff:
        if member.get("active") and not member.get("busyRequestId"):
            free.setdefault(member["role"], []).append(member["id"])
    by_id = {u["id"]: u for us in state["users"].values() for u in us}

    def pick(role: str) -> dict:
        while free.get(role):
            candidate = free[role].pop(0)
            if candidate in by_id:
                return by_id[candidate]
        return create_user(api, state, role)

    master = pick("CARAVAN_MASTER")
    team = [{"role": "CARAVAN_MASTER", "userId": master["id"], "extraGuard": False}]
    for i in range(guards_needed):
        team.append({"role": "GUARD", "userId": pick("GUARD")["id"], "extraGuard": i > 0})
    if medic_needed:
        team.append({"role": "MEDIC", "userId": pick("MEDIC")["id"], "extraGuard": False})
    saved = require(call(api, "PUT", base + "/team", team, dispatcher), 200, "команда")
    if saved.get("missingRoles"):
        sys.exit(f"после назначения команды остались роли: {saved['missingRoles']}")

    keeper = session(state, "WAREHOUSE_KEEPER")
    require(call(api, "PUT", base + "/manifest", {"note": "Манифест стенда REC", "items": [
        {"name": "Ящики с консервами", "quantity": 10, "unit": "шт", "packaging": "ящик", "sealCode": SEAL},
        {"name": "Канистры с водой", "quantity": 5, "unit": "шт", "packaging": "канистра", "sealCode": SEAL}]},
        keeper), 200, "манифест")
    for kind in SUPPLY_KINDS:
        require(call(api, "POST", base + "/supplies/receipts", {"kind": kind, "quantity": 50}, keeper), 200,
                f"приход {kind}")
    require(call(api, "PUT", base + "/supplies", [{"kind": k, "quantity": 10} for k in SUPPLY_KINDS], keeper),
            200, "резерв припасов")
    require(call(api, "POST", base + "/status", {"targetStatus": "READY", "reason": "Рейс укомплектован"},
                 dispatcher), 200, "DRAFT → READY")
    return master


def cmd_request(args) -> None:
    state = load(args.state)
    api = args.api
    created = require(call(api, "POST", "/api/requests", new_request_body(args.tag),
                           session(state, "DISPATCHER")), 201, "заявка")
    entry = {"id": created["id"], "tag": args.tag, "createdAt": now_iso(), "status": "DRAFT"}
    if args.ready:
        master = make_ready(api, state, created["id"])
        entry.update(status="READY", masterLogin=master["login"], masterId=master["id"])
    state["requests"].append(entry)
    save(args.state, state)
    print(json.dumps(entry, ensure_ascii=False))


def master_cookie(state: dict, request_id: str) -> tuple[str, str]:
    for entry in state["requests"]:
        if entry["id"] == request_id and entry.get("masterLogin"):
            for user in state["users"].get("CARAVAN_MASTER", []):
                if user["login"] == entry["masterLogin"]:
                    return user["cookie"], user["login"]
    sys.exit(f"для заявки {request_id} в состоянии нет назначенного караван-мастера (нужен request --ready)")


def journal(path: str, operation: str, role: str, response: Response, object_id: str = "", event_id: str = ""):
    new = not Path(path).exists()
    with open(path, "a", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=JOURNAL_FIELDS)
        if new:
            writer.writeheader()
        writer.writerow({"started_at_utc": iso(response.started), "finished_at_utc": iso(response.finished),
                         "duration_ms": int((response.finished - response.started) * 1000),
                         "operation": operation, "role": role, "object_id": object_id, "event_id": event_id,
                         "http_status": response.status, "outcome": response.text.replace("\n", " ")[:300]})
    print(f"{operation}: HTTP {response.status} за {int((response.finished - response.started) * 1000)} мс"
          f"{' · ' + object_id if object_id else ''}{' · event ' + event_id if event_id else ''}")


def cmd_op(args) -> None:
    state = load(args.state)
    api = args.api
    name = args.operation
    if name == "health":
        journal(args.journal, name, "-", call(api, "GET", "/api/health"))
    elif name == "login":
        user = state["users"]["DISPATCHER"][0]
        response = call(api, "POST", "/api/auth/login", {"login": user["login"], "password": state["password"]})
        journal(args.journal, name, "DISPATCHER", response, user["id"])
    elif name == "registry":
        response = call(api, "GET", "/api/requests/registry", cookie=session(state, "DISPATCHER"))
        journal(args.journal, name, "DISPATCHER", response, state["organizationId"])
    elif name == "create":
        response = call(api, "POST", "/api/requests", new_request_body(args.tag), session(state, "DISPATCHER"))
        body = response.json() if response.status == 201 else None
        object_id = body["id"] if isinstance(body, dict) and "id" in body else ""
        if object_id:
            state["requests"].append({"id": object_id, "tag": args.tag, "createdAt": now_iso(), "status": "DRAFT"})
            save(args.state, state)
        journal(args.journal, f"create:{args.tag}", "DISPATCHER", response, object_id)
    elif name == "cancel":
        response = call(api, "POST", f"/api/requests/{args.request}/status",
                        {"targetStatus": "CANCELLED", "reason": "Сценарий REC"}, session(state, "DISPATCHER"))
        journal(args.journal, name, "DISPATCHER", response, args.request)
    elif name == "event":
        cookie, _ = master_cookie(state, args.request)
        event_id = args.event_id or str(uuid.uuid4())
        body = {"eventId": event_id, "kind": args.kind, "occurredAt": now_iso(),
                "latitude": PRIMM[0], "longitude": PRIMM[1]}
        response = call(api, "POST", f"/api/requests/{args.request}/events", body, cookie)
        journal(args.journal, f"event:{args.kind}", "CARAVAN_MASTER", response, args.request, event_id)
    else:
        sys.exit(f"неизвестная операция {name}")


def cmd_relogin(args) -> None:
    state = load(args.state)
    api = args.api
    state["admin"]["cookie"] = login(api, ADMIN_LOGIN, ADMIN_PASSWORD)
    for users in state["users"].values():
        for user in users:
            user["cookie"] = login(api, user["login"], state["password"])
    save(args.state, state)
    print("сессии обновлены")


def cmd_replay(args) -> None:
    """Повторная отправка события очереди полевого клиента (значение ключа mpi.field.<userId>.<eventId>)."""
    state = load(args.state)
    payload = json.loads(Path(args.body).read_text(encoding="utf-8"))
    request_id = args.request or payload.get("requestId")
    event = payload.get("input", payload)
    cookie, _ = master_cookie(state, request_id)
    response = call(args.api, "POST", f"/api/requests/{request_id}/events", event, cookie)
    print(f"HTTP {response.status}: {response.text[:500]}")
    if args.journal:
        journal(args.journal, f"replay:{event.get('kind')}", "CARAVAN_MASTER", response, request_id,
                event.get("eventId", ""))


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--api", default=os.environ.get("MPITEST_API", "http://localhost:57080"))
    sub = parser.add_subparsers(dest="command", required=True)

    p = sub.add_parser("seed", help="организация и пользователи всех ролей, сессии")
    p.add_argument("--state", required=True)
    p.add_argument("--dispatcher-only", action="store_true",
                   help="только организация с первым диспетчером (версии без /api/users)")
    p.set_defaults(func=cmd_seed)

    p = sub.add_parser("request", help="заявка Primm → Novac; --ready доводит её до READY")
    p.add_argument("--state", required=True)
    p.add_argument("--tag", default="REC")
    p.add_argument("--ready", action="store_true")
    p.set_defaults(func=cmd_request)

    p = sub.add_parser("op", help="одна операция с записью в журнал CSV")
    p.add_argument("--state", required=True)
    p.add_argument("--journal", required=True)
    p.add_argument("operation", choices=["health", "login", "registry", "create", "cancel", "event"])
    p.add_argument("--request")
    p.add_argument("--kind", choices=["LOADED", "DEPARTED"], default="LOADED")
    p.add_argument("--event-id")
    p.add_argument("--tag", default="REC")
    p.set_defaults(func=cmd_op)

    p = sub.add_parser("relogin", help="новые сессии всех пользователей (после перезапуска backend)")
    p.add_argument("--state", required=True)
    p.set_defaults(func=cmd_relogin)

    p = sub.add_parser("replay", help="повтор события из очереди полевого клиента")
    p.add_argument("--state", required=True)
    p.add_argument("--request")
    p.add_argument("--body", required=True)
    p.add_argument("--journal")
    p.set_defaults(func=cmd_replay)

    args = parser.parse_args()
    if args.command == "op" and args.operation in ("cancel", "event") and not args.request:
        parser.error("для cancel и event нужен --request")
    args.func(args)


if __name__ == "__main__":
    main()
