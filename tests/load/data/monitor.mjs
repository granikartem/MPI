#!/usr/bin/env node
/**
 * Съём системных показателей стенда по тем же отрезкам, что и метрики k6 (TestPlan 5.2.5, шаг 5; 5.2.6, шаг 7 —
 * «Ресурсы»: CPU, память, очереди). Actuator стенда открыт только для health и info (application.yml), поэтому
 * показатели контейнеров берутся из docker stats; память JVM после GC — jcmd <pid> GC.heap_info / JFR отдельно.
 *
 * Режим 1 — запись: node data/monitor.mjs --containers=<имя>[,<имя>…] --out=results/<ревизия>/resources.jsonl [--period=10]
 *   Каждые period секунд дописывает строку {ts, name, cpuPct, memBytes, memPct, pids}. Останов — Ctrl+C.
 *   Только чтение: docker stats --no-stream; контейнеры не запускаются, не останавливаются и не меняются.
 * Режим 2 — сведение: node data/monitor.mjs --merge=results/<ревизия>/<вид>-summary.json --samples=results/<ревизия>/resources.jsonl
 *   Раскладывает выборки по окнам summary.windows (fromIso/toIso) и пишет <вид>-resources.json:
 *   max/avg CPU, max памяти и память в конце окна по каждому контейнеру — столбец «Ресурсы и очередь» протоколов.
 */
import { execFileSync } from 'node:child_process';
import { appendFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';

const args = Object.fromEntries(process.argv.slice(2).map((a) => {
    const m = /^--([^=]+)=(.*)$/.exec(a);
    return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
}));

const UNITS = { b: 1, kb: 1e3, mb: 1e6, gb: 1e9, kib: 1024, mib: 1024 ** 2, gib: 1024 ** 3, tib: 1024 ** 4 };

function bytes(text) {
    const m = /^([\d.]+)\s*([a-z]+)$/i.exec(String(text).trim());
    return m ? Number(m[1]) * (UNITS[m[2].toLowerCase()] || 1) : null;
}

function sample(containers) {
    const out = execFileSync('docker', ['stats', '--no-stream', '--format', '{{json .}}', ...containers], { encoding: 'utf8' });
    const ts = new Date().toISOString();
    return out.split(/\r?\n/).filter(Boolean).map((line) => {
        const s = JSON.parse(line);
        return {
            ts, name: s.Name, cpuPct: parseFloat(s.CPUPerc), memBytes: bytes(String(s.MemUsage).split('/')[0]),
            memPct: parseFloat(s.MemPerc), pids: Number(s.PIDs),
        };
    });
}

if (args.merge) {
    const summary = JSON.parse(readFileSync(args.merge, 'utf8'));
    const samples = readFileSync(args.samples, 'utf8').split(/\r?\n/).filter(Boolean).map((l) => JSON.parse(l));
    const result = summary.windows.map((w) => {
        const from = Date.parse(w.fromIso);
        const to = Date.parse(w.toIso);
        const inside = samples.filter((s) => Date.parse(s.ts) >= from && Date.parse(s.ts) < to);
        const byName = {};
        for (const s of inside) (byName[s.name] = byName[s.name] || []).push(s);
        const containers = Object.fromEntries(Object.entries(byName).map(([name, list]) => [name, {
            samples: list.length,
            cpuMaxPct: Math.max(...list.map((s) => s.cpuPct)),
            cpuAvgPct: Math.round(list.reduce((a, s) => a + s.cpuPct, 0) / list.length * 100) / 100,
            memMaxMiB: Math.round(Math.max(...list.map((s) => s.memBytes)) / 1024 ** 2),
            memEndMiB: Math.round(list[list.length - 1].memBytes / 1024 ** 2),
        }]));
        return { label: w.label, users: w.users, fromIso: w.fromIso, toIso: w.toIso, containers };
    });
    const out = args.merge.replace(/-summary\.json$/, '-resources.json');
    writeFileSync(out, JSON.stringify(result, null, 2), 'utf8');
    for (const w of result.filter((r) => Object.keys(r.containers).length)) {
        console.log(`${w.label} (${w.users}): ${Object.entries(w.containers).map(([n, c]) => `${n} CPU max ${c.cpuMaxPct}% / память max ${c.memMaxMiB} МиБ`).join('; ')}`);
    }
    console.log(`Отчёт: ${out}`);
} else {
    if (!args.containers || !args.out) {
        console.error('Использование: node data/monitor.mjs --containers=<имя>[,<имя>] --out=<файл.jsonl> [--period=10]');
        process.exit(2);
    }
    const containers = args.containers.split(',').map((c) => c.trim()).filter(Boolean);
    const period = Number(args.period || 10) * 1000;
    mkdirSync(dirname(args.out), { recursive: true });
    console.log(`Запись docker stats (${containers.join(', ')}) каждые ${period / 1000} с в ${args.out}; Ctrl+C — стоп`);
    const tick = () => {
        try {
            for (const s of sample(containers)) appendFileSync(args.out, JSON.stringify(s) + '\n');
        } catch (e) {
            console.error(`docker stats: ${e.message}`);
        }
    };
    tick();
    setInterval(tick, period);
}
