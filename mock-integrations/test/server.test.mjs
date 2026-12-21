/**
 * Автотесты мок-сервиса: запускают server.js отдельным процессом на свободном порту
 * (stdlib node:test, без npm-зависимостей).
 *
 * Запуск:  node --test mock-integrations/test/   (или `npm test` из mock-integrations/)
 */
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdirSync, mkdtempSync, readFileSync, writeFileSync, copyFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import net from 'node:net';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..');
const SERVER = join(ROOT, 'server.js');
const PUBLIC_DIR = join(ROOT, 'public');

const BASE_AS_OF = '2287-10-21T08:00:00+00:00';
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ------------------------------------------------------------------ harness

async function freePort() {
  return new Promise((resolve, reject) => {
    const probe = net.createServer();
    probe.once('error', reject);
    probe.listen(0, '127.0.0.1', () => {
      const { port } = probe.address();
      probe.close(() => resolve(port));
    });
  });
}

function startServer({ port, mappingsDir, stateFile, extraEnv = {} }) {
  const child = spawn(process.execPath, [SERVER], {
    env: {
      ...process.env,
      PORT: String(port),
      HOST: '127.0.0.1',
      MOCK_MAPPINGS_DIR: mappingsDir,
      MOCK_STATE_FILE: stateFile,
      MOCK_PUBLIC_DIR: PUBLIC_DIR,
      ...extraEnv,
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let logs = '';
  child.stdout.on('data', (chunk) => { logs += chunk; });
  child.stderr.on('data', (chunk) => { logs += chunk; });
  return { child, port, base: `http://127.0.0.1:${port}`, logs: () => logs };
}

async function waitHealthy(proc) {
  const deadline = Date.now() + 8000;
  while (Date.now() < deadline) {
    if (proc.child.exitCode !== null) throw new Error(`server exited early (${proc.child.exitCode}):\n${proc.logs()}`);
    try {
      const res = await fetch(`${proc.base}/health`);
      if (res.ok) return;
    } catch {
      /* ещё не поднялся */
    }
    await sleep(50);
  }
  throw new Error(`server did not become healthy:\n${proc.logs()}`);
}

async function stopServer(proc) {
  if (!proc || proc.child.exitCode !== null) return;
  proc.child.kill('SIGTERM');
  await Promise.race([once(proc.child, 'exit'), sleep(2500)]);
  if (proc.child.exitCode === null) proc.child.kill('SIGKILL');
}

async function request(base, path, { method = 'GET', body } = {}) {
  const init = { method, headers: { Accept: 'application/json' } };
  if (body !== undefined) {
    init.headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(body);
  }
  const res = await fetch(`${base}${path}`, init);
  const text = await res.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    /* не JSON */
  }
  return { status: res.status, body: json, text, headers: res.headers };
}

const getJson = (base, path) => request(base, path);
const postJson = (base, path, body) => request(base, path, { method: 'POST', body });

async function waitFor(check, { timeout = 5000, interval = 40, label = 'condition' } = {}) {
  const deadline = Date.now() + timeout;
  let last;
  while (Date.now() < deadline) {
    last = await check();
    if (last) return last;
    await sleep(interval);
  }
  throw new Error(`timeout waiting for ${label}`);
}

function mappingSegments() {
  const raw = JSON.parse(readFileSync(join(ROOT, 'mappings', 'threats.json'), 'utf8'));
  return raw.response.jsonBody.segments;
}

const ISO_OFFSET_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2}(?:\.\d{1,9})?)?(?:Z|[+-]\d{2}:?\d{2})$/;

function assertIsoWithOffset(value, what = 'asOf') {
  assert.equal(typeof value, 'string', `${what} должен быть строкой`);
  assert.match(value, ISO_OFFSET_RE, `${what} должен быть ISO-8601 с offset`);
  assert.ok(Number.isFinite(Date.parse(value)), `${what} должен парситься`);
}

// ------------------------------------------------------------------ общий сервер

let main;
let workDir;

before(async () => {
  workDir = mkdtempSync(join(tmpdir(), 'mock-intel-test-'));
  const mappingsDir = join(workDir, 'mappings');
  mkdirSync(mappingsDir, { recursive: true });
  copyFileSync(join(ROOT, 'mappings', 'threats.json'), join(mappingsDir, 'threats.json'));
  const port = await freePort();
  main = startServer({ port, mappingsDir, stateFile: join(workDir, 'state.json') });
  await waitHealthy(main);
});

after(async () => {
  await stopServer(main);
  rmSync(workDir, { recursive: true, force: true });
});

// ------------------------------------------------------------------ тесты

test('UI и статика: GET / отдаёт HTML-пульт, ассеты доступны', async () => {
  const page = await getJson(main.base, '/');
  assert.equal(page.status, 200);
  assert.match(page.headers.get('content-type'), /text\/html/);
  assert.match(page.text, /WASTELAND INTEL/);
  assert.match(page.text, /id="manual-form"/);
  assert.match(page.text, /\/app\.js/);
  assert.match(page.text, /data-testid="apply-manual"/);
  assert.match(page.text, /data-testid="mode-random"/);

  for (const asset of ['/style.css', '/app.js', '/favicon.svg']) {
    const res = await getJson(main.base, asset);
    assert.equal(res.status, 200, `${asset} должен отдаваться`);
  }
  const health = await getJson(main.base, '/health');
  assert.equal(health.status, 200);
  assert.equal(health.body.status, 'ok');
  assert.equal(health.body.service, 'mock-intel');
});

test('дефолты Wasteland Intel: старые уровни/угрозы и asOf сохранены', async () => {
  const res = await getJson(main.base, '/threats?segments=PRIMM-NIPTON,NIPTON-NOVAC');
  assert.equal(res.status, 200);
  assert.equal(res.body.asOf, BASE_AS_OF);
  assert.equal(res.body.segments.length, 2);
  assert.deepEqual(res.body.segments[0], {
    segment: 'PRIMM-NIPTON',
    threatLevel: 4,
    threats: ['POWDER_GANGERS', 'LEGION'],
  });
  assert.deepEqual(res.body.segments[1], {
    segment: 'NIPTON-NOVAC',
    threatLevel: 3,
    threats: ['RADIATION', 'DEATHCLAW'],
  });

  const all = await getJson(main.base, '/threats');
  assert.equal(all.status, 200);
  assert.equal(all.body.asOf, BASE_AS_OF);
  assert.equal(all.body.segments.length, mappingSegments().length, 'без segments должны вернуться все участки из mappings');

  const byName = new Map(all.body.segments.map((segment) => [segment.segment, segment]));
  assert.deepEqual(byName.get('GOODSPRINGS-PRIMM'), { segment: 'GOODSPRINGS-PRIMM', threatLevel: 2, threats: ['RAIDERS'] });
  assert.deepEqual(byName.get('NOVAC-NEW_VEGAS'), { segment: 'NOVAC-NEW_VEGAS', threatLevel: 1, threats: ['RAIDERS'] });
  for (const segment of all.body.segments) {
    assert.ok(Number.isInteger(segment.threatLevel) && segment.threatLevel >= 0 && segment.threatLevel <= 5, `${segment.segment}: уровень 0..5`);
    assert.ok(Array.isArray(segment.threats) && segment.threats.length > 0, `${segment.segment}: непустые threats`);
  }
  assert.equal(new Set(all.body.segments.map((s) => s.segment)).size, all.body.segments.length, 'без дублей');
});

test('контракт /threats: только запрошенные, без дублей, неизвестный сегмент — детерминированный дефолт', async () => {
  const duplicates = await getJson(
    main.base,
    '/threats?segments=GOODSPRINGS-PRIMM,PRIMM-NIPTON,%20GOODSPRINGS-PRIMM%20,NOVAC-NEW_VEGAS',
  );
  assert.equal(duplicates.status, 200);
  assert.deepEqual(duplicates.body.segments.map((s) => s.segment), [
    'GOODSPRINGS-PRIMM', 'PRIMM-NIPTON', 'NOVAC-NEW_VEGAS',
  ]);
  assert.deepEqual(duplicates.body.segments.map((s) => s.threatLevel), [2, 4, 1]);
  assert.ok(!duplicates.body.segments.some((s) => s.segment === 'NIPTON-NOVAC'), 'не запрошенный сегмент не возвращается');

  const unknown = await getJson(main.base, '/threats?segments=NEW-SEGMENT');
  assert.equal(unknown.status, 200);
  assert.equal(unknown.body.segments.length, 1);
  assert.deepEqual(unknown.body.segments[0], { segment: 'NEW-SEGMENT', threatLevel: 2, threats: ['RAIDERS'] });
  assertIsoWithOffset(unknown.body.asOf);

  const mixed = await getJson(main.base, '/threats?segments=NEW-SEGMENT,PRIMM-NIPTON,NEW-SEGMENT');
  assert.deepEqual(mixed.body.segments.map((s) => [s.segment, s.threatLevel]), [
    ['NEW-SEGMENT', 2], ['PRIMM-NIPTON', 4],
  ]);

  const repeatedQuery = await getJson(main.base, '/threats?segments=PRIMM-NIPTON&segments=PRIMM-NIPTON,NIPTON-NOVAC');
  assert.deepEqual(repeatedQuery.body.segments.map((s) => s.segment), ['PRIMM-NIPTON', 'NIPTON-NOVAC']);

  const empty = await getJson(main.base, '/threats?segments=');
  assert.equal(empty.status, 200);
  assert.equal(empty.body.segments.length, mappingSegments().length, 'пустой segments = все известные');
});

test('контракт /ncr/tolls: 80/120/240 CAPS, имена, asOf; неизвестный код — 404 JSON', async () => {
  const expected = {
    MOJAVE_OUTPOST: ['Mojave Outpost', 80],
    CAMP_SEARCHLIGHT: ['Camp Searchlight', 120],
    HOOVER_DAM: ['Hoover Dam', 240],
  };
  for (const [code, [name, amount]] of Object.entries(expected)) {
    const res = await getJson(main.base, `/ncr/tolls/${code}`);
    assert.equal(res.status, 200, code);
    assert.deepEqual(res.body, { gateCode: code, name, amount, currency: 'CAPS', asOf: BASE_AS_OF });
  }
  const unknown = await getJson(main.base, '/ncr/tolls/UNKNOWN');
  assert.equal(unknown.status, 404);
  assert.match(unknown.headers.get('content-type'), /application\/json/);
  assert.equal(typeof unknown.body.error, 'string');
  assert.deepEqual(unknown.body.knownCodes, ['MOJAVE_OUTPOST', 'CAMP_SEARCHLIGHT', 'HOOVER_DAM']);
});

test('ручной режим: POST /__mock/manual применяет asOf, уровни, угрозы и тарифы', async () => {
  await postJson(main.base, '/__mock/reset');
  const asOf = new Date().toISOString();
  const res = await postJson(main.base, '/__mock/manual', {
    asOf,
    segments: [{ segment: 'PRIMM-NIPTON', threatLevel: 5, threats: ['LEGION', 'death claw'] }],
    tolls: { CAMP_SEARCHLIGHT: 150.25 },
  });
  assert.equal(res.status, 200, res.text);
  assert.equal(res.body.mode, 'manual');
  assert.equal(res.body.autoActive, false);
  assert.equal(res.body.current.asOf, asOf);
  assert.equal(res.body.current.source, 'manual');

  const threats = await getJson(main.base, '/threats?segments=PRIMM-NIPTON,GOODSPRINGS-PRIMM');
  assert.equal(threats.body.asOf, asOf);
  const primm = threats.body.segments.find((s) => s.segment === 'PRIMM-NIPTON');
  assert.equal(primm.threatLevel, 5);
  assert.deepEqual(primm.threats, ['LEGION', 'DEATH_CLAW'], 'метки нормализуются в верхний регистр');
  const goodsprings = threats.body.segments.find((s) => s.segment === 'GOODSPRINGS-PRIMM');
  assert.equal(goodsprings.threatLevel, 2, 'незатронутый сегмент сохранил значение');

  const toll = await getJson(main.base, '/ncr/tolls/CAMP_SEARCHLIGHT');
  assert.equal(toll.body.amount, 150.25);
  assert.equal(toll.body.asOf, asOf);
  assert.equal(toll.body.currency, 'CAPS');
  const otherToll = await getJson(main.base, '/ncr/tolls/MOJAVE_OUTPOST');
  assert.equal(otherToll.body.amount, 80, 'незатронутый тариф сохранил значение');
});

test('валидация ручного режима: 400 и состояние не меняется', async () => {
  await postJson(main.base, '/__mock/reset');
  const before = (await getJson(main.base, '/threats?segments=PRIMM-NIPTON')).body;

  const invalid = [
    [{ segments: [{ segment: 'PRIMM-NIPTON', threatLevel: 6 }] }, 'level 6'],
    [{ segments: [{ segment: 'PRIMM-NIPTON', threatLevel: 2, threats: [] }] }, 'пустые threats'],
    [{ segments: [{ segment: 'PRIMM-NIPTON', threatLevel: 2, threats: ['   '] }] }, 'пустая метка'],
    [{ segments: [{ segment: 'NO-SUCH-SEGMENT', threatLevel: 2, threats: ['RAIDERS'] }] }, 'неизвестный сегмент'],
    [{ tolls: { CAMP_SEARCHLIGHT: 1_000_000_001 } }, 'amount > 1e9'],
    [{ tolls: { CAMP_SEARCHLIGHT: 1.234 } }, '3 знака после запятой'],
    [{ tolls: { CAMP_SEARCHLIGHT: -1 } }, 'отрицательный тариф'],
    [{ tolls: { UNKNOWN_GATE: 10 } }, 'неизвестный КПП'],
    [{ asOf: '2026-01-01' }, 'asOf без offset'],
    [{ asOf: 'not-a-date' }, 'asOf не дата'],
    [{}, 'пустое тело'],
  ];
  for (const [body, label] of invalid) {
    const res = await postJson(main.base, '/__mock/manual', body);
    assert.equal(res.status, 400, `${label}: ожидался 400, получено ${res.status} ${res.text}`);
    assert.equal(typeof res.body.error, 'string', `${label}: error должен быть строкой`);
  }

  const after = (await getJson(main.base, '/threats?segments=PRIMM-NIPTON')).body;
  assert.deepEqual(after, before, 'после отклонённых запросов состояние не изменилось');
});

test('устаревший asOf принимается: backend сам решит, что данные STALE', async () => {
  await postJson(main.base, '/__mock/reset');
  const staleAsOf = new Date(Date.now() - 25 * 3600 * 1000).toISOString();
  const res = await postJson(main.base, '/__mock/manual', { asOf: staleAsOf });
  assert.equal(res.status, 200);
  const threats = await getJson(main.base, '/threats?segments=PRIMM-NIPTON');
  assert.equal(threats.body.asOf, staleAsOf);
  const toll = await getJson(main.base, '/ncr/tolls/CAMP_SEARCHLIGHT');
  assert.equal(toll.body.asOf, staleAsOf, 'тарифы получают тот же asOf — backend отклонит их как Н/Д');
  await postJson(main.base, '/__mock/reset');
});

test('пресеты: «Хаос» даёт высокие уровни и asOf = сейчас, «Спокойно» — низкие', async () => {
  await postJson(main.base, '/__mock/reset');
  const startedAt = Date.now();
  const chaos = await postJson(main.base, '/__mock/preset', { name: 'chaos' });
  assert.equal(chaos.status, 200, chaos.text);
  assert.equal(chaos.body.mode, 'manual');
  assert.equal(chaos.body.current.source, 'preset');
  assert.ok(Math.abs(Date.parse(chaos.body.current.asOf) - startedAt) < 5000, 'asOf пресета — сейчас');
  assert.ok(chaos.body.current.segments.every((s) => s.threatLevel >= 4), 'все уровни 4–5');
  assert.ok(chaos.body.current.segments.every((s) => s.threats.length > 0));
  assert.deepEqual(chaos.body.current.tolls, { MOJAVE_OUTPOST: 400, CAMP_SEARCHLIGHT: 600, HOOVER_DAM: 1000 });

  const chaosThreats = await getJson(main.base, '/threats?segments=GOODSPRINGS-PRIMM,PRIMM-NIPTON');
  assert.ok(chaosThreats.body.segments.every((s) => s.threatLevel >= 4));

  const calm = await postJson(main.base, '/__mock/preset', { name: 'calm' });
  assert.equal(calm.status, 200);
  assert.ok(calm.body.current.segments.every((s) => s.threatLevel <= 1), 'все уровни 0–1');
  assert.deepEqual(calm.body.current.tolls, { MOJAVE_OUTPOST: 40, CAMP_SEARCHLIGHT: 60, HOOVER_DAM: 120 });

  const unknown = await postJson(main.base, '/__mock/preset', { name: 'nope' });
  assert.equal(unknown.status, 400);
  await postJson(main.base, '/__mock/reset');
});

test('случайный режим: тики по таймеру меняют уровни/тарифы, asOf = now, пауза и «сейчас»', async () => {
  await postJson(main.base, '/__mock/reset');
  const startedAt = Date.now();
  const start = await postJson(main.base, '/__mock/state', {
    mode: 'random',
    enabled: true,
    intervalSec: 1,
    levelMin: 0,
    levelMax: 5,
    tollMin: 50,
    tollMax: 150,
  });
  assert.equal(start.status, 200, start.text);
  assert.equal(start.body.mode, 'random');
  assert.equal(start.body.autoActive, true);
  assert.equal(start.body.random.intervalSec, 1);
  assert.ok(start.body.nextTickAt, 'nextTickAt должен быть задан');
  assertIsoWithOffset(start.body.current.asOf);
  assert.equal(start.body.current.source, 'random');
  assert.ok(Math.abs(Date.parse(start.body.current.asOf) - startedAt) < 5000, 'asOf = сейчас');

  const first = start.body.current;
  for (const segment of first.segments) {
    assert.ok(segment.threatLevel >= 0 && segment.threatLevel <= 5);
    assert.ok(segment.threats.length > 0);
  }
  for (const amount of Object.values(first.tolls)) {
    assert.ok(amount >= 50 && amount <= 150, `тариф ${amount} в диапазоне 50..150`);
    assert.ok(Math.abs(amount * 100 - Math.round(amount * 100)) < 1e-6, 'не более 2 знаков');
  }

  const second = await waitFor(async () => {
    const snap = (await getJson(main.base, '/__mock/state')).body;
    return snap.current.updatedAt !== first.updatedAt ? snap : null;
  }, { timeout: 4000, label: 'первый случайный тик' });

  assert.notEqual(second.current.asOf, first.asOf);
  assert.ok(Math.abs(Date.parse(second.current.asOf) - Date.now()) < 5000, 'asOf тика = now');
  assert.ok(second.current.asOf.startsWith(new Date().toISOString().slice(0, 10)), 'asOf — сегодняшняя дата');
  const changedLevels = second.current.segments.filter((s, i) => s.threatLevel !== first.segments[i].threatLevel);
  assert.equal(changedLevels.length, first.segments.length, 'уровни всех участков изменились (диапазон 0..5 позволяет)');
  for (const segment of second.current.segments) {
    assert.ok(segment.threatLevel >= 0 && segment.threatLevel <= 5);
    assert.ok(segment.threats.length > 0);
  }
  for (const [code, amount] of Object.entries(second.current.tolls)) {
    assert.ok(amount >= 50 && amount <= 150, `${code}: ${amount} в диапазоне`);
    assert.notEqual(amount, first.tolls[code], `${code}: тариф изменился`);
  }

  // Ещё один тик — снова отличные значения.
  const third = await waitFor(async () => {
    const snap = (await getJson(main.base, '/__mock/state')).body;
    return snap.current.updatedAt !== second.current.updatedAt ? snap : null;
  }, { timeout: 4000, label: 'второй случайный тик' });
  assert.notEqual(third.current.updatedAt, second.current.updatedAt);
  assert.ok(third.current.segments.some((s, i) => s.threatLevel !== second.current.segments[i].threatLevel));

  // Пауза: таймер остановлен, значения заморожены.
  const paused = await postJson(main.base, '/__mock/state', { enabled: false });
  assert.equal(paused.status, 200);
  assert.equal(paused.body.autoActive, false);
  assert.equal(paused.body.nextTickAt, null);
  assert.equal(paused.body.random.enabled, false);
  const frozenAt = paused.body.current.updatedAt;
  await sleep(1500);
  const still = (await getJson(main.base, '/__mock/state')).body;
  assert.equal(still.current.updatedAt, frozenAt, 'на паузе значения не меняются');

  // «Перегенерировать сейчас» работает и на паузе, но таймер не включает.
  const tick = await postJson(main.base, '/__mock/random/tick');
  assert.equal(tick.status, 200, tick.text);
  assert.equal(tick.body.mode, 'random');
  assert.equal(tick.body.autoActive, false);
  assert.notEqual(tick.body.current.updatedAt, frozenAt);
  assertIsoWithOffset(tick.body.current.asOf);
  assert.equal(tick.body.current.source, 'random');
  await sleep(1300);
  const stillAfterTick = (await getJson(main.base, '/__mock/state')).body;
  assert.equal(stillAfterTick.current.updatedAt, tick.body.current.updatedAt, 'после ручного тика таймер по-прежнему на паузе');

  // Некорректные настройки отклоняются.
  for (const body of [
    { intervalSec: 0 }, { intervalSec: 121 }, { intervalSec: 1.5 },
    { levelMin: 4, levelMax: 2 }, { levelMin: -1 }, { levelMax: 6 },
    { tollMin: 500, tollMax: 100 }, { tollMin: -1 }, { tollMax: 1_000_000_001 }, { tollMax: 1.234 },
    { mode: 'bogus' }, { delayMs: 10001 }, { error503: 'yes' },
  ]) {
    const bad = await postJson(main.base, '/__mock/state', body);
    assert.equal(bad.status, 400, `${JSON.stringify(body)}: ожидался 400, получено ${bad.status}`);
  }

  // Возврат в ручной режим: применяется ручной черновик (дефолты), таймер остановлен.
  const manual = await postJson(main.base, '/__mock/state', { mode: 'manual' });
  assert.equal(manual.status, 200);
  assert.equal(manual.body.mode, 'manual');
  assert.equal(manual.body.autoActive, false);
  assert.equal(manual.body.nextTickAt, null);
  assert.deepEqual(manual.body.current.segments, manual.body.manual.segments);
  assert.equal(manual.body.current.asOf, BASE_AS_OF);
  const manualThreats = await getJson(main.base, '/threats?segments=PRIMM-NIPTON');
  assert.equal(manualThreats.body.segments[0].threatLevel, 4);
  await sleep(1200);
  const manualAgain = (await getJson(main.base, '/threats?segments=PRIMM-NIPTON')).body;
  assert.deepEqual(manualAgain, manualThreats.body, 'в ручном режиме значения стабильны');

  // Вложенная форма random и вложенные faults.
  const nested = await postJson(main.base, '/__mock/state', { mode: 'random', random: { enabled: true, intervalSec: 2 } });
  assert.equal(nested.status, 200, nested.text);
  assert.equal(nested.body.mode, 'random');
  assert.equal(nested.body.random.intervalSec, 2);
  assert.ok(nested.body.nextTickAt);
  await postJson(main.base, '/__mock/state', { mode: 'manual' });
  await postJson(main.base, '/__mock/reset');
});

test('инъекция сбоев: задержка и 503 только для внешних API, по умолчанию выключено', async () => {
  await postJson(main.base, '/__mock/reset');
  const defaults = (await getJson(main.base, '/__mock/state')).body.faults;
  assert.deepEqual(defaults, { delayMs: 0, error503: false });

  const delay = await postJson(main.base, '/__mock/state', { faults: { delayMs: 300 } });
  assert.equal(delay.status, 200);
  assert.equal(delay.body.faults.delayMs, 300);

  const startedAt = Date.now();
  const delayed = await getJson(main.base, '/threats?segments=PRIMM-NIPTON');
  const elapsed = Date.now() - startedAt;
  assert.equal(delayed.status, 200);
  assert.ok(elapsed >= 270, `ответ должен задерживаться (${elapsed} мс)`);
  const stateFast = Date.now();
  await getJson(main.base, '/__mock/state');
  assert.ok(Date.now() - stateFast < 250, 'UI/состояние не задерживаются');

  const failing = await postJson(main.base, '/__mock/state', { error503: true, delayMs: 0 });
  assert.equal(failing.status, 200);
  const failThreats = await getJson(main.base, '/threats?segments=PRIMM-NIPTON');
  assert.equal(failThreats.status, 503);
  assert.equal(failThreats.body.injected, true);
  const failToll = await getJson(main.base, '/ncr/tolls/CAMP_SEARCHLIGHT');
  assert.equal(failToll.status, 503);
  const stateAlive = await getJson(main.base, '/__mock/state');
  assert.equal(stateAlive.status, 200);
  const uiAlive = await getJson(main.base, '/');
  assert.equal(uiAlive.status, 200);

  const off = await postJson(main.base, '/__mock/state', { error503: false, delayMs: 0 });
  assert.equal(off.status, 200);
  assert.equal((await getJson(main.base, '/threats?segments=PRIMM-NIPTON')).status, 200);
  await postJson(main.base, '/__mock/reset');
});

test('сброс к дефолтам: /__mock/reset возвращает ручной режим, значения mappings и тарифы 80/120/240', async () => {
  await postJson(main.base, '/__mock/preset', { name: 'chaos' });
  await postJson(main.base, '/__mock/state', { delayMs: 100, error503: true });
  const reset = await postJson(main.base, '/__mock/reset');
  assert.equal(reset.status, 200);
  assert.equal(reset.body.mode, 'manual');
  assert.equal(reset.body.current.asOf, BASE_AS_OF);
  assert.equal(reset.body.current.source, 'default');
  assert.deepEqual(reset.body.faults, { delayMs: 0, error503: false });
  assert.deepEqual(reset.body.random, { enabled: true, intervalSec: 5, levelMin: 0, levelMax: 5, tollMin: 20, tollMax: 400 });
  assert.deepEqual(reset.body.current.tolls, { MOJAVE_OUTPOST: 80, CAMP_SEARCHLIGHT: 120, HOOVER_DAM: 240 });
  const threats = await getJson(main.base, '/threats?segments=GOODSPRINGS-PRIMM,PRIMM-NIPTON,NIPTON-NOVAC,NOVAC-NEW_VEGAS');
  assert.deepEqual(threats.body.segments.map((s) => s.threatLevel), [2, 4, 3, 1]);
  assert.equal(threats.body.asOf, BASE_AS_OF);
});

test('mappings/threats.json перечитывается: новый сегмент подхватывается без перезапуска', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'mock-intel-map-'));
  const mappingsDir = join(dir, 'mappings');
  mkdirSync(mappingsDir, { recursive: true });
  copyFileSync(join(ROOT, 'mappings', 'threats.json'), join(mappingsDir, 'threats.json'));
  const port = await freePort();
  const proc = startServer({ port, mappingsDir, stateFile: join(dir, 'state.json') });
  try {
    await waitHealthy(proc);

    // До правки файла сегмент неизвестен → детерминированный дефолт 2/RAIDERS.
    const before = await getJson(proc.base, '/threats?segments=TEST-NEW-SEGMENT');
    assert.equal(before.status, 200);
    assert.deepEqual(before.body.segments[0], { segment: 'TEST-NEW-SEGMENT', threatLevel: 2, threats: ['RAIDERS'] });

    // Lead дополняет карту — сервер должен перечитать файл по запросу.
    const raw = JSON.parse(readFileSync(join(mappingsDir, 'threats.json'), 'utf8'));
    raw.response.jsonBody.segments.push({ segment: 'TEST-NEW-SEGMENT', threatLevel: 5, threats: ['LEGION', 'RADIATION'] });
    writeFileSync(join(mappingsDir, 'threats.json'), `${JSON.stringify(raw, null, 2)}\n`);

    const snapshot = (await getJson(proc.base, '/__mock/state')).body;
    const added = snapshot.current.segments.find((s) => s.segment === 'TEST-NEW-SEGMENT');
    assert.ok(added, 'новый сегмент появился в состоянии без перезапуска');
    assert.equal(added.threatLevel, 5);
    assert.deepEqual(added.threats, ['LEGION', 'RADIATION']);
    assert.ok(snapshot.manual.segments.some((s) => s.segment === 'TEST-NEW-SEGMENT'), 'и в ручной форме тоже');

    const after = await getJson(proc.base, '/threats?segments=TEST-NEW-SEGMENT');
    assert.equal(after.status, 200);
    assert.equal(after.body.segments[0].threatLevel, 5);
    assert.deepEqual(after.body.segments[0].threats, ['LEGION', 'RADIATION']);

    // Неизвестный сегмент по-прежнему получает дефолт.
    const other = await getJson(proc.base, '/threats?segments=STILL-UNKNOWN');
    assert.deepEqual(other.body.segments[0], { segment: 'STILL-UNKNOWN', threatLevel: 2, threats: ['RAIDERS'] });
  } finally {
    await stopServer(proc);
    rmSync(dir, { recursive: true, force: true });
  }
});

test('состояние сохраняется между перезапусками (MOCK_STATE_FILE)', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'mock-intel-persist-'));
  const mappingsDir = join(dir, 'mappings');
  mkdirSync(mappingsDir, { recursive: true });
  copyFileSync(join(ROOT, 'mappings', 'threats.json'), join(mappingsDir, 'threats.json'));
  const stateFile = join(dir, 'state.json');
  const port = await freePort();

  let proc = startServer({ port, mappingsDir, stateFile });
  try {
    await waitHealthy(proc);
    const customAsOf = new Date().toISOString();
    const applied = await postJson(proc.base, '/__mock/manual', {
      asOf: customAsOf,
      segments: [{ segment: 'GOODSPRINGS-PRIMM', threatLevel: 0, threats: ['NONE'] }],
      tolls: { HOOVER_DAM: 777 },
    });
    assert.equal(applied.status, 200);
    await stopServer(proc);

    proc = startServer({ port, mappingsDir, stateFile });
    await waitHealthy(proc);
    const restored = await getJson(proc.base, '/__mock/state');
    assert.equal(restored.body.mode, 'manual');
    assert.equal(restored.body.current.asOf, customAsOf);
    assert.equal(restored.body.current.segments.find((s) => s.segment === 'GOODSPRINGS-PRIMM').threatLevel, 0);
    assert.equal(restored.body.current.tolls.HOOVER_DAM, 777);
    await postJson(proc.base, '/__mock/reset');
    const afterReset = (await getJson(proc.base, '/__mock/state')).body;
    assert.equal(afterReset.current.asOf, BASE_AS_OF);
    assert.equal(afterReset.current.tolls.HOOVER_DAM, 240);
  } finally {
    await stopServer(proc);
    rmSync(dir, { recursive: true, force: true });
  }
});
