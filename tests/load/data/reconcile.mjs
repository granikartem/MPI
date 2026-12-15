#!/usr/bin/env node
/**
 * Поидентификаторная сверка событий прогона (TestPlan 5.2.6, шаги 5–6; 5.2.7, шаг 8; требования PF-3, RL-1, RL-3).
 *
 * Вход — журнал k6, записанный с --log-output=file=<путь> (форматы logfmt и --log-format=json): строки
 * {"t":"sent"|"ack"|"rejected"|"stored","id":…}. sent/ack/rejected пишут ВП при отправке, stored — завершающий
 * шаг (teardown) по данным хранилища (GET /api/requests/{id}/operations и /preparation).
 *
 * Выход — <журнал без расширения>-reconcile.json и сводка в консоль:
 *   lost              — подтверждено сервером, но не найдено в хранилище (потеря подтверждённых записей);
 *   storedNotSent     — найдено в хранилище, но не отправлялось этим прогоном (чужая запись в пространстве прогона);
 *   storedWithoutAck  — отправлено, ответ не получен (обрыв/таймаут), но запись есть (идемпотентный повтор сработал);
 *   unconfirmed       — отправлено, не подтверждено и не найдено (не доставлено к концу прогона);
 *   duplicated        — идентификатор найден в хранилище более одного раза (повторный учёт).
 * Журнал k6 дописывается между запусками, поэтому сверка ведётся отдельно по каждому пространству идентификаторов
 * (первые 8 знаков eventId = SEED + RUN_TAG); --ns=<пространство> оставляет одно. Код выхода 1 при
 * lost/duplicated/storedNotSent > 0 хотя бы в одном пространстве.
 *
 * Запуск: node data/reconcile.mjs results/<ревизия>/nominal-events.log [--ns=ae4cca40]
 */
import { readFileSync, writeFileSync } from 'node:fs';

const file = process.argv.slice(2).find((a) => !a.startsWith('--'));
const onlyNs = (process.argv.slice(2).find((a) => a.startsWith('--ns=')) || '').slice(5) || null;
if (!file) {
    console.error('Использование: node data/reconcile.mjs <журнал k6>');
    process.exit(2);
}

function message(line) {
    line = line.trim();
    if (!line) return null;
    let msg = null;
    if (line.startsWith('{')) {
        try {
            const outer = JSON.parse(line);
            msg = typeof outer.msg === 'string' ? outer.msg : null;
            if (!msg && outer.t && outer.id) return outer;
        } catch (e) {
            return null;
        }
    } else {
        const m = /msg="((?:[^"\\]|\\.)*)"/.exec(line);
        if (m) {
            try {
                msg = JSON.parse(`"${m[1]}"`);
            } catch (e) {
                return null;
            }
        }
    }
    if (!msg || !msg.startsWith('{')) return null;
    try {
        const parsed = JSON.parse(msg);
        return parsed && parsed.t && parsed.id ? parsed : null;
    } catch (e) {
        return null;
    }
}

const spaces = new Map();
for (const line of readFileSync(file, 'utf8').split(/\r?\n/)) {
    const m = message(line);
    if (!m || !['sent', 'ack', 'rejected', 'stored'].includes(m.t)) continue;
    const ns = String(m.id).slice(0, 8);
    if (onlyNs && ns !== onlyNs) continue;
    if (!spaces.has(ns)) spaces.set(ns, { sent: new Map(), ack: new Map(), rejected: new Map(), stored: new Map() });
    const target = spaces.get(ns)[m.t];
    target.set(m.id, (target.get(m.id) || []).concat([m]));
}

function reconcileSpace(ns, { sent, ack: acked, rejected, stored }) {
    const ids = (map, pred) => [...map.keys()].filter(pred);
    const delays = [...acked.values()].map((v) => v[0].delayMs).filter((d) => typeof d === 'number').sort((a, b) => a - b);
    const report = {
        namespace: ns,
        counts: { sent: sent.size, acked: acked.size, rejected: rejected.size, stored: stored.size },
        lost: ids(acked, (id) => !stored.has(id)),
        storedNotSent: ids(stored, (id) => !sent.has(id) && stored.get(id)[0].source !== 'canary'),
        storedWithoutAck: ids(stored, (id) => sent.has(id) && !acked.has(id)),
        unconfirmed: ids(sent, (id) => !acked.has(id) && !stored.has(id) && !rejected.has(id)),
        duplicated: ids(stored, (id) => stored.get(id).length > 1),
        ackedTwice: ids(acked, (id) => acked.get(id).length > 1),
        delayMs: delays.length ? { max: delays[delays.length - 1], p95: delays[Math.floor(delays.length * 0.95)], median: delays[Math.floor(delays.length / 2)] } : null,
        bySource: {},
    };
    for (const list of stored.values()) {
        const source = list[0].source || 'other';
        report.bySource[source] = (report.bySource[source] || 0) + 1;
    }
    return report;
}

const reports = [...spaces.entries()].map(([ns, data]) => reconcileSpace(ns, data));
const out = file.replace(/\.[^./\\]+$/, '') + '-reconcile.json';
writeFileSync(out, JSON.stringify({ file, namespaces: reports }, null, 2), 'utf8');
let bad = false;
for (const r of reports) {
    console.log(`[${r.namespace}] отправлено ${r.counts.sent}, подтверждено ${r.counts.acked}, отклонено ${r.counts.rejected}, в хранилище ${r.counts.stored}; `
        + `потеряно ${r.lost.length}, повторно учтено ${r.duplicated.length}, чужих ${r.storedNotSent.length}, `
        + `записано без подтверждения ${r.storedWithoutAck.length}, не доставлено ${r.unconfirmed.length}`);
    if (r.lost.length || r.duplicated.length || r.storedNotSent.length) bad = true;
}
if (!reports.length) console.log('В журнале нет записей sent/ack/stored (LOG_EVENT_IDS=0 или другой файл?)');
console.log(`Отчёт: ${out}`);
process.exit(bad ? 1 : 0);
