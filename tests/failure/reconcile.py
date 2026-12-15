#!/usr/bin/env python3
"""Сверка пропусков аудита и сохранности данных по журналу операций (TestPlan 5.2.10, п. 5).

Вход:
  --journal  CSV, который пишет `stand.py op` (операции периода отказа и после возврата);
  --audit    выгрузка audit.js (JSON Lines) за то же окно;
  --pg-container  контейнер PostgreSQL стенда (по умолчанию mpitest-rec-postgres-1) — для каждой
                  операции проверяется, появилась ли её запись в оперативных данных.

Для каждой строки журнала печатается: операция, идентификатор объекта/события, HTTP-статус,
наличие записи в PostgreSQL, число записей аудита и вердикт:
  OK                     — подтверждённая операция сохранена ровно с одной записью аудита,
                           либо отклонённая операция не оставила ни данных, ни аудита;
  ПРОПУСК АУДИТА         — данные сохранены, записи аудита нет  → дефект RL-4;
  ПОВТОРНЫЙ АУДИТ        — записей аудита больше одной на один идентификатор → дефект RL-4;
  ЛОЖНОЕ ПОДТВЕРЖДЕНИЕ   — клиент получил 2xx, а записи в PostgreSQL нет → дефект RL-1/RL-2;
  ЧАСТИЧНОЕ ИЗМЕНЕНИЕ    — клиент получил ошибку, а запись в PostgreSQL появилась
                           (кроме событий, позже доставленных повтором с тем же eventId);
  АУДИТ БЕЗ ДАННЫХ       — запись аудита есть, а данных нет.
Итоговые счётчики переносятся в строку REC-02 / REC-04 протокола 7.4.10.

Пример:
  python tests/failure/reconcile.py --journal rec01.csv --audit audit.jsonl > rec02-reconcile.txt
"""
from __future__ import annotations

import argparse
import csv
import json
import subprocess
import sys
import uuid
from collections import defaultdict


def psql(container: str, sql: str) -> str:
    result = subprocess.run(["docker", "exec", "-i", container, "psql", "-U", "karavany", "-d", "karavany",
                             "-At", "-c", sql], capture_output=True, text=True, encoding="utf-8")
    if result.returncode != 0:
        sys.exit(f"psql: {result.stderr.strip()}")
    return result.stdout.strip()


def uuid_literal(value: str) -> str:
    # Значение приходит из журнала стенда, но в SQL подставляется только после проверки формата.
    return str(uuid.UUID(value))


def main() -> None:
    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--journal", required=True)
    parser.add_argument("--audit", required=True)
    parser.add_argument("--pg-container", default="mpitest-rec-postgres-1")
    args = parser.parse_args()

    audit = [json.loads(line) for line in open(args.audit, encoding="utf-8") if line.strip().startswith("{")]
    by_request = defaultdict(list)
    by_event = defaultdict(list)
    by_user = defaultdict(list)
    for record in audit:
        if record.get("requestId"):
            by_request[(record["type"], record["requestId"])].append(record)
        if record.get("eventId"):
            by_event[(record["type"], record["eventId"])].append(record)
        if record.get("userId"):
            by_user[(record["type"], record["userId"])].append(record)

    rows = list(csv.DictReader(open(args.journal, encoding="utf-8")))
    delivered_later = {row["event_id"] for row in rows
                       if row["event_id"] and row["http_status"].startswith("2")}
    counters = defaultdict(int)
    print("operation | object_id | event_id | http | pg | audit | verdict")
    for row in rows:
        op, status = row["operation"], row["http_status"]
        ok = status.startswith("2")
        object_id, event_id = row["object_id"], row["event_id"]
        pg, records = None, []
        if op.startswith("create:"):
            if object_id:
                pg = psql(args.pg_container, f"select count(*) from caravan_request where id = '{uuid_literal(object_id)}'") == "1"
                records = by_request[("REQUEST_CREATED", object_id)]
            else:
                pg = False  # идентификатор не выдан: заявки с этим тегом в журнале нет
        elif op == "cancel":
            pg = psql(args.pg_container,
                      f"select status from caravan_request where id = '{uuid_literal(object_id)}'") == "CANCELLED"
            records = [r for r in by_request[("REQUEST_STATUS_CHANGED", object_id)] if r.get("to") == "CANCELLED"]
        elif op.startswith("event:") or op.startswith("replay:"):
            kind = op.split(":", 1)[1]
            pg = psql(args.pg_container,
                      f"select count(*) from trip_field_event where event_id = '{uuid_literal(event_id)}'") == "1"
            records = by_event[("TRIP_" + kind, event_id)]
        elif op == "login":
            pg = ok  # вход не создаёт оперативных данных, проверяется только аудит
            records = by_user[("LOGIN_SUCCEEDED", object_id)] if ok else []
        else:
            print(f"{op} | {object_id} | {event_id} | {status} | - | - | чтение, сверка не требуется")
            continue

        if ok and not pg:
            verdict = "ЛОЖНОЕ ПОДТВЕРЖДЕНИЕ"
        elif not ok and pg and not (event_id and event_id in delivered_later):
            verdict = "ЧАСТИЧНОЕ ИЗМЕНЕНИЕ"
        elif pg and len(records) == 0:
            verdict = "ПРОПУСК АУДИТА"
        elif len(records) > 1:
            verdict = "ПОВТОРНЫЙ АУДИТ"
        elif not pg and records:
            verdict = "АУДИТ БЕЗ ДАННЫХ"
        else:
            verdict = "OK"
        counters[verdict] += 1
        print(f"{op} | {object_id} | {event_id} | {status} | {'да' if pg else 'нет'} | {len(records)} | {verdict}")

    print()
    print("Итого: " + ", ".join(f"{k}: {v}" for k, v in sorted(counters.items())))
    gaps = [r for r in rows if r["operation"].startswith(("create:", "cancel", "event:", "replay:"))]
    print(f"Операций изменения в журнале: {len(gaps)}")


if __name__ == "__main__":
    main()
