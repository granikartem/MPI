#!/usr/bin/env node
/**
 * Наполнение стенда для 5.2.5–5.2.7 (TestPlan 5.2.6, шаг 2) только через публичный REST API, вне измерений.
 *
 * Требования: PF-1 (учётные записи всех ролей), PF-2 (рабочий срез: 500 активных рейсов READY/EN_ROUTE),
 * PF-3 (полевые события истории), история за 90 дней (накопленный объём). Профиль: ../profile.js.
 *
 * Что создаётся (размеры — параметры, по умолчанию из profile.js × SCALE):
 *   1. Организация (суперпользователь admin, POST /api/organizations) с первым диспетчером; пароль admin не меняется.
 *   2. Пользователи всех ролей организации (POST /api/users под диспетчером, UC-26): DISPATCHER, WAREHOUSE_KEEPER,
 *      CARAVAN_MASTER и GUARD — по одному на рейс (сотрудник занят одним активным рейсом, TripPreparationStore.staff),
 *      MEDIC — на каждый 10-й рейс; ставки полевых сотрудников (PATCH /api/users/{id}/rate) — для финотчёта.
 *   3. Заявки подготовки (DRAFT с командой и манифестом) — на них стационарные роли выполняют подготовку.
 *   4. История: HISTORY_DAYS × HISTORY_PER_DAY закрытых рейсов (дата отправки — в прошлом, события с временем
 *      того дня): READY → LOADED → DEPARTED → CHECKPOINT… → GATE → доставка → приёмка → CLOSED → финотчёт.
 *   5. Рабочий срез: ACTIVE_TRIPS рейсов; доля READY_SHARE остаётся READY, остальные переводятся в EN_ROUTE
 *      событиями LOADED и DEPARTED назначенного мастера.
 *   6. Манифест данных (JSON) для сценариев: организация, пользователи, рейсы, заявки подготовки, история, диапазоны.
 *
 * Запуск: node data/seed.mjs [--KEY=value …] (см. README.md). Параметры также читаются из окружения.
 * Ограничение API: дата создания заявки (created_at) всегда текущая — история отличается датой отправки и
 * временем событий; заполнение created_at задним числом через публичный API невозможно.
 */
import { writeFileSync, mkdirSync, existsSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

for (const arg of process.argv.slice(2)) {
    const m = /^--([A-Za-z_][A-Za-z0-9_]*)=(.*)$/.exec(arg);
    if (m) process.env[m[1]] = m[2];
    else if (arg === '--help' || arg === '-h') {
        console.log('node data/seed.mjs --BASE_URL=http://localhost:8080 --SEED=20261213 --SCALE=1 --OUT=data/manifest.json');
        process.exit(0);
    }
}

const P = await import('../profile.js');
const here = dirname(fileURLToPath(import.meta.url));

const cfg = {
    baseUrl: P.envStr('BASE_URL', 'http://localhost:8080').replace(/\/+$/, ''),
    adminLogin: P.envStr('ADMIN_LOGIN', 'admin'),
    adminPassword: P.envStr('ADMIN_PASSWORD', 'admin'),
    seed: P.SEED,
    dataTag: P.envStr('DATA_TAG', `s${P.SEED}`).replace(/[^A-Za-z0-9._-]/g, '').slice(0, 20),
    scale: P.SCALE,
    password: P.envStr('LOAD_PASSWORD', 'Load-Test-2026'),
    activeTrips: P.envNum('ACTIVE_TRIPS_COUNT', P.DATA.activeTrips),
    readyShare: P.DATA.readyShare,
    protectedTrips: P.DATA.protectedTrips,
    prepDrafts: P.DATA.prepDrafts,
    dispatchers: P.DATA.dispatchers,
    keepers: P.DATA.keepers,
    medicEvery: P.DATA.medicEvery,
    historyDays: P.DATA.historyDays,
    historyPerDay: P.DATA.historyPerDay,
    concurrency: P.envNum('CONCURRENCY', 8),
    stockPerKind: P.envNum('STOCK_PER_KIND', 1000000),
    out: resolve(process.cwd(), P.envStr('OUT', resolve(here, 'manifest.json'))),
    force: P.envBool('FORCE', false),
};
cfg.protectedTrips = Math.min(cfg.protectedTrips, cfg.activeTrips);
const readyCount = Math.min(Math.round(cfg.activeTrips * cfg.readyShare), cfg.activeTrips - cfg.protectedTrips);
const historyTotal = cfg.historyDays * cfg.historyPerDay;
const prefix = `lt.${cfg.dataTag}`;
const rand = P.rng(P.hash32('seed-data', cfg.seed, cfg.dataTag));
const nsSeed = P.namespace(cfg.seed, `seed-${cfg.dataTag}`);

if (existsSync(cfg.out) && !cfg.force) {
    console.error(`Манифест ${cfg.out} уже существует. Укажите другой --OUT, новый --DATA_TAG или --FORCE=1.`);
    process.exit(2);
}

// ------------------------------------------------------------------ HTTP

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let requests = 0;

class Session {
    constructor(login, password) {
        this.login = login;
        this.password = password;
        this.cookie = null;
        this.user = null;
    }

    async signIn() {
        const res = await fetch(`${cfg.baseUrl}/api/auth/login`, {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ login: this.login, password: this.password }),
        });
        requests++;
        if (res.status !== 200) throw new Error(`Вход ${this.login}: ${res.status} ${await res.text()}`);
        const cookie = (res.headers.getSetCookie ? res.headers.getSetCookie() : [res.headers.get('set-cookie') || ''])
            .map((c) => c.split(';')[0]).find((c) => c.startsWith('JSESSIONID='));
        if (!cookie) throw new Error(`Вход ${this.login}: нет cookie JSESSIONID`);
        this.cookie = cookie;
        this.user = await res.json();
        return this;
    }

    async req(method, path, body, expect = [200]) {
        for (let attempt = 1; ; attempt++) {
            let res;
            try {
                res = await fetch(`${cfg.baseUrl}${path}`, {
                    method, headers: { 'Content-Type': 'application/json', Accept: 'application/json', Cookie: this.cookie },
                    body: body === undefined ? undefined : JSON.stringify(body),
                });
            } catch (e) {
                if (attempt < 4) { await sleep(500 * attempt); continue; }
                throw new Error(`${method} ${path}: ${e.message}`);
            }
            requests++;
            const text = await res.text();
            if (expect.includes(res.status)) return text ? JSON.parse(text) : null;
            if (res.status === 401 && attempt < 4) { await this.signIn(); continue; }
            if (res.status >= 500 && attempt < 4) { await sleep(500 * attempt); continue; }
            throw new Error(`${method} ${path} (${this.login}) → ${res.status}: ${text.slice(0, 500)}`);
        }
    }
}

async function pool(items, limit, fn) {
    const results = new Array(items.length);
    let next = 0;
    let done = 0;
    const started = Date.now();
    async function worker() {
        while (next < items.length) {
            const i = next++;
            results[i] = await fn(items[i], i);
            done++;
            if (done % 100 === 0 || done === items.length) {
                process.stdout.write(`\r  ${done}/${items.length} (${Math.round((Date.now() - started) / 1000)} с)   `);
            }
        }
    }
    await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
    if (items.length) process.stdout.write('\n');
    return results;
}

const pad = (n, w = 4) => String(n).padStart(w, '0');
const iso = (ms) => new Date(ms).toISOString();
const day = (offsetDays) => new Date(Date.now() + offsetDays * 86400000).toISOString().slice(0, 10);
const intIn = (min, max) => min + Math.floor(rand() * (max - min + 1));

function manifestItems(sealCode) {
    return P.DATA.manifestItems.map((i) => ({ ...i, sealCode }));
}

// ------------------------------------------------------------------ шаги

async function createOrganization() {
    const admin = await new Session(cfg.adminLogin, cfg.adminPassword).signIn();
    const login = `${prefix}.d${pad(0)}`;
    const org = await admin.req('POST', '/api/organizations', {
        name: `Нагрузка ${cfg.dataTag}`, subscriptionTier: 'PRO', legalAddress: 'Мохаве, нагрузочный стенд',
        primaryContact: 'Нагрузочный стенд', contactChannel: 'load@karavany.test', region: 'Мохаве',
        firstDispatcher: { fullName: 'Диспетчер нагрузки 0000', login, initialPassword: cfg.password, contactChannel: '' },
    }, [201]);
    return { org, dispatcher: { id: org.firstDispatcher.id, login } };
}

async function createUsers(dispatcher) {
    const specs = [];
    const add = (role, letter, count, from = 0) => {
        for (let i = from; i < count; i++) specs.push({ role, login: `${prefix}.${letter}${pad(i)}`, fullName: `${role} нагрузки ${pad(i)}` });
    };
    add('DISPATCHER', 'd', cfg.dispatchers, 1);
    add('WAREHOUSE_KEEPER', 'k', cfg.keepers);
    add('CARAVAN_MASTER', 'm', cfg.activeTrips + cfg.prepDrafts);
    add('GUARD', 'g', cfg.activeTrips + cfg.prepDrafts);
    add('MEDIC', 'n', Math.ceil(cfg.activeTrips / cfg.medicEvery));
    console.log(`Пользователи: ${specs.length + 1}`);
    const created = await pool(specs, cfg.concurrency, async (s, i) => {
        const user = await dispatcher.req('POST', '/api/users', {
            fullName: s.fullName, role: s.role, login: s.login, initialPassword: cfg.password, contactChannel: '',
        }, [201]);
        if (['CARAVAN_MASTER', 'GUARD', 'MEDIC'].includes(s.role)) {
            await dispatcher.req('PATCH', `/api/users/${user.id}/rate`, { rateCaps: 50 + (i % 10) * 10 });
        }
        return { role: s.role, id: user.id, login: s.login };
    });
    const by = (role) => created.filter((u) => u.role === role).map(({ id, login }) => ({ id, login }));
    return { dispatchers: by('DISPATCHER'), keepers: by('WAREHOUSE_KEEPER'), masters: by('CARAVAN_MASTER'), guards: by('GUARD'), medics: by('MEDIC') };
}

async function loadRoutes(dispatcher) {
    const templates = await dispatcher.req('GET', '/api/routes');
    return templates.map((r) => ({
        id: r.id, code: r.code, name: r.name, origin: r.segments[0].fromCode,
        destination: r.segments[r.segments.length - 1].toCode, points: r.segments.length,
        pointCodes: r.segments.map((s) => s.toCode),
    }));
}

function team(master, guard, medic) {
    const list = [{ role: 'CARAVAN_MASTER', userId: master.id, extraGuard: false }, { role: 'GUARD', userId: guard.id, extraGuard: false }];
    if (medic) list.push({ role: 'MEDIC', userId: medic.id, extraGuard: false });
    return list;
}

/** Заявка до READY: создание, команда, манифест, резерв припасов, перевод диспетчером. */
async function prepare(s, { route, departureDate, crew, sealCode, ready, label }) {
    const created = await s.dispatcher.req('POST', '/api/requests', {
        origin: route.origin, destination: route.destination, departureDate,
        cargoDescription: `Нагрузка ${cfg.dataTag}: ${label}`, cargoValueCaps: intIn(100, P.DATA.cargoMaxCaps), routeId: route.id,
    }, [201]);
    const id = created.id;
    const saved = await s.dispatcher.req('PUT', `/api/requests/${id}/team`, crew);
    if (saved.missingRoles.length) throw new Error(`Рейс ${id}: не хватает ролей ${saved.missingRoles.join(', ')}`);
    await s.keeper.req('PUT', `/api/requests/${id}/manifest`, { items: manifestItems(sealCode), note: 'Нагрузочный стенд' });
    if (ready) {
        await s.keeper.req('PUT', `/api/requests/${id}/supplies`, P.DATA.supplies);
        const status = await s.dispatcher.req('POST', `/api/requests/${id}/status`, { targetStatus: 'READY', reason: 'Рейс укомплектован' });
        if (status.status !== 'READY') throw new Error(`Рейс ${id}: статус ${status.status} вместо READY`);
    }
    return id;
}

function eventBody(id, kind, at, extra = {}) {
    return { eventId: id, kind, occurredAt: iso(at), latitude: 35.61, longitude: -115.39, note: '', ...extra };
}

async function depart(master, id, idOf, start) {
    await master.req('POST', `/api/requests/${id}/events`, eventBody(idOf(0), 'LOADED', start));
    await master.req('POST', `/api/requests/${id}/events`, eventBody(idOf(1), 'DEPARTED', start + 15 * 60000));
}

async function history(s, routes, users) {
    if (!historyTotal) return [];
    console.log(`История: ${historyTotal} закрытых рейсов за ${cfg.historyDays} дн.`);
    const workers = Math.min(cfg.concurrency, cfg.activeTrips);
    const masters = await Promise.all(users.masters.slice(0, workers).map((m) => new Session(m.login, cfg.password).signIn()));
    const items = Array.from({ length: historyTotal }, (_, h) => h);
    const busy = new Array(workers).fill(false);
    return pool(items, workers, async (h) => {
        const w = busy.indexOf(false);
        busy[w] = true;
        try {
            const dayAgo = cfg.historyDays - Math.floor(h / cfg.historyPerDay);
            const route = routes[h % routes.length];
            const sealCode = `${prefix}-H${pad(h, 5)}`;
            const id = await prepare(s, {
                route, departureDate: day(-dayAgo), crew: team(users.masters[w], users.guards[w]), sealCode, ready: true, label: `история ${h}`,
            });
            const master = masters[w];
            const idOf = (k) => P.eventId(nsSeed, P.SOURCE.SEED_HISTORY, 0, h, k);
            const start = Date.now() - dayAgo * 86400000 + intIn(0, 6) * 3600000;
            await depart(master, id, idOf, start);
            const ops = await master.req('GET', `/api/requests/${id}/operations`);
            let k = 2;
            for (const point of ops.points) {
                const at = start + (point.position + 1) * 2 * 3600000;
                await master.req('POST', `/api/requests/${id}/events`, eventBody(idOf(k++), 'CHECKPOINT', at, { position: point.position }));
                const gate = ops.gates.find((g) => g.checkpointCode === point.code);
                if (gate) {
                    const quote = await master.req('GET', `/api/requests/${id}/ncr/tolls/${gate.code}`);
                    await master.req('POST', `/api/requests/${id}/events`, eventBody(idOf(k++), 'GATE', at + 600000,
                        { gate: { code: gate.code, amount: quote.amount, currency: quote.currency, receipt: '' } }));
                }
                if (rand() < 0.3) {
                    await master.req('POST', `/api/requests/${id}/events`, eventBody(idOf(k++), 'INCIDENT', at + 1200000,
                        { incident: { type: 'WEATHER', severity: 'LOW', description: 'Пыльная буря (история нагрузки)', participants: [] } }));
                }
            }
            const deliveredAt = start + (ops.points.length + 2) * 2 * 3600000;
            await master.req('POST', `/api/requests/${id}/delivery`, {
                eventId: idOf(k++), sealCode, sealIntact: true, recipient: 'Склад назначения', note: '', deliveredAt: iso(deliveredAt),
                latitude: 36.17, longitude: -115.14,
            });
            const quantities = P.DATA.manifestItems.map((i) => i.quantity);
            const reception = await s.keeper.req('POST', `/api/requests/${id}/reception`,
                { quantities, sealIntact: true, sealCode, note: '', noReceivingWarehouseKeeper: false });
            if (!reception.matches) throw new Error(`История ${id}: приёмка с расхождением`);
            await s.dispatcher.req('POST', `/api/requests/${id}/status`, { targetStatus: 'CLOSED', reason: 'Рейс завершён' });
            const finance = await s.dispatcher.req('POST', `/api/requests/${id}/finance-report`,
                { deliveryFee: P.DATA.deliveryFee, supplyPrices: P.DATA.supplyPrices, rates: {}, replace: false });
            if (finance.missing.length) console.warn(`\nИстория ${id}: финотчёт не сформирован — ${finance.missing.join('; ')}`);
            return { id, departureDate: day(-dayAgo) };
        } finally {
            busy[w] = false;
        }
    });
}

async function activeSlice(s, routes, users) {
    console.log(`Рабочий срез: ${cfg.activeTrips} рейсов (READY ${readyCount}, EN_ROUTE ${cfg.activeTrips - readyCount})`);
    const items = Array.from({ length: cfg.activeTrips }, (_, i) => i);
    return pool(items, cfg.concurrency, async (i) => {
        const route = routes[i % routes.length];
        const medic = i % cfg.medicEvery === 0 ? users.medics[i / cfg.medicEvery] : null;
        const sealCode = `${prefix}-A${pad(i)}`;
        const isReady = i >= cfg.activeTrips - readyCount;
        const id = await prepare(s, {
            route, departureDate: day(0), crew: team(users.masters[i], users.guards[i], medic), sealCode, ready: true, label: `рейс ${i}`,
        });
        if (!isReady) {
            const master = await new Session(users.masters[i].login, cfg.password).signIn();
            await depart(master, id, (k) => P.eventId(nsSeed, P.SOURCE.SEED_ACTIVE, 0, i, k), Date.now() - 20 * 60000);
        }
        return {
            index: i, id, routeId: route.id, routeCode: route.code, points: route.points, status: isReady ? 'READY' : 'EN_ROUTE',
            protected: i < cfg.protectedTrips, sealCode, quantities: P.DATA.manifestItems.map((m) => m.quantity),
            master: users.masters[i], guard: users.guards[i], medic,
        };
    });
}

async function prepDrafts(s, routes, users) {
    console.log(`Заявки подготовки: ${cfg.prepDrafts}`);
    const items = Array.from({ length: cfg.prepDrafts }, (_, j) => j);
    return pool(items, cfg.concurrency, async (j) => {
        const route = routes[j % routes.length];
        const n = cfg.activeTrips + j;
        const crew = team(users.masters[n], users.guards[n]);
        const sealCode = `${prefix}-P${pad(j)}`;
        const id = await prepare(s, { route, departureDate: day(30), crew, sealCode, ready: false, label: `подготовка ${j}` });
        return { id, team: crew, sealCode };
    });
}

// ------------------------------------------------------------------ main

const started = Date.now();
console.log(`Наполнение ${cfg.baseUrl}: seed ${cfg.seed}, DATA_TAG ${cfg.dataTag}, SCALE ${cfg.scale}`);
const { org, dispatcher: firstDispatcher } = await createOrganization();
console.log(`Организация ${org.name} (${org.id})`);
const dispatcher = await new Session(firstDispatcher.login, cfg.password).signIn();
const users = await createUsers(dispatcher);
users.dispatchers.unshift(firstDispatcher);
const keeper = await new Session(users.keepers[0].login, cfg.password).signIn();
const s = { dispatcher, keeper };
const routes = await loadRoutes(dispatcher);
if (!routes.length) throw new Error('Нет шаблонов маршрутов (V2__seed_routes.sql)');

const prep = await prepDrafts(s, routes, users);
// Склад организации: приход на заявке подготовки (POST /supplies/receipts требует рейс в пути запроса).
for (const kind of Object.keys(P.DATA.supplyPrices)) {
    await keeper.req('POST', `/api/requests/${prep[0].id}/supplies/receipts`, { kind, quantity: cfg.stockPerKind });
}
const historyTrips = await history(s, routes, users);
const activeTrips = await activeSlice(s, routes, users);

const manifest = {
    formatVersion: 1, profileVersion: P.PROFILE_VERSION, generatedAt: new Date().toISOString(), baseUrl: cfg.baseUrl,
    seed: cfg.seed, dataTag: cfg.dataTag, scale: cfg.scale,
    params: {
        activeTrips: cfg.activeTrips, readyTrips: readyCount, protectedTrips: cfg.protectedTrips, prepDrafts: cfg.prepDrafts,
        dispatchers: users.dispatchers.length, keepers: users.keepers.length, historyDays: cfg.historyDays,
        historyPerDay: cfg.historyPerDay, concurrency: cfg.concurrency, stockPerKind: cfg.stockPerKind, requests,
        durationSec: Math.round((Date.now() - started) / 1000),
    },
    organization: { id: org.id, name: org.name, tenantKey: org.tenantKey },
    password: cfg.password,
    users,
    routes,
    activeTrips,
    prepDrafts: prep,
    historyTrips,
    ranges: {
        loginPrefix: prefix,
        seedEventNamespace: nsSeed,
        eventIdLayout: 'ns(32)-vu(16)-8 src(4) k(8)-a iterHi(12)-iterLo(48); src: 1 поле, 2 доставка, 3 очередь STRESS-02, 4 канарейка, d/e — наполнение',
        tripOwnership: 'рейс t принадлежит полевому слоту t mod fieldSlots; слот — номер ВП среди полевых (profile.roleOf)',
        protectedTrips: `0…${cfg.protectedTrips - 1} — не доставляются (очереди STRESS-02, канарейка — рейс 0)`,
    },
};
mkdirSync(dirname(cfg.out), { recursive: true });
writeFileSync(cfg.out, JSON.stringify(manifest, null, 1), 'utf8');
console.log(`Готово за ${manifest.params.durationSec} с, запросов ${requests}. Манифест: ${cfg.out}`);
