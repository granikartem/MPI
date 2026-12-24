/**
 * Исполняющая часть профиля (TestPlan 5.2.5–5.2.7): метрики, HTTP-обёртка с проверкой ожидаемого кода,
 * функции-шаги ролей поверх публичного HTTP-контракта, монитор состояния, аварийная остановка и сверка.
 *
 * Требования: PF-1…PF-4, RL-1, RL-3. Версия профиля — profile.js (PROFILE_VERSION).
 * Сценарии performance.js, nominal.js и stress.js подключают этот модуль и различаются только планом ступеней.
 *
 * Сессия — cookie JSESSIONID (AuthController: POST /api/auth/login создаёт новую сессию на каждый вход),
 * поэтому у каждой учётной записи свой CookieJar внутри ВП. Организация берётся из сессии (FR-24): все
 * запросы идут без organizationId, данные — только своей организации из манифеста.
 */
import http from 'k6/http';
import exec from 'k6/execution';
import { sleep } from 'k6';
import { Counter, Gauge, Rate, Trend } from 'k6/metrics';
import { SharedArray } from 'k6/data';
import * as P from '../profile.js';

// ------------------------------------------------------------------ метрики (5.2.5, шаг 5; 5.2.6, шаг 7)

export const M = {
    /** Предложенные бизнес-операции (op, role, block). Одна операция может состоять из нескольких запросов. */
    offered: new Counter('ops_offered'),
    /** Завершённые: ожидаемый код и признак принятия (идентификатор, статус, позиция в ответе). */
    completed: new Counter('ops_completed'),
    /** Время бизнес-операции, мс (для карточки — время параллельной загрузки всех её запросов). */
    opDuration: new Trend('op_duration', true),
    /** Доля запросов с неожиданным ответом (5.2.6: < 1 %). */
    unexpected: new Rate('errors_unexpected'),
    unexpectedCount: new Counter('errors_unexpected_count'),
    /** 5.2.7, шаг 5: отказ управляем — код из перечня, непустое сообщение, в пределах таймаута. */
    controlled: new Counter('failures_controlled'),
    uncontrolled: new Counter('failures_uncontrolled'),
    scriptErrors: new Counter('script_errors'),
    /** События: первая отправка уникального eventId, первое подтверждение, отказ сервера. */
    eventsSent: new Counter('events_sent'),
    eventsAccepted: new Counter('events_accepted_unique'),
    eventsRejected: new Counter('events_rejected'),
    /** RL-3: задержка от фиксации на устройстве до подтверждения сервером, мс (link: online | queued). */
    eventDelay: new Trend('event_delivery_delay_ms', true),
    /** Длина локальной очереди полевого устройства после итерации (очередь незавершённых операций клиента). */
    queueDepth: new Trend('field_queue_depth'),
    fieldIdle: new Counter('field_idle_iterations'),
    /** Момент нарушения порога, с от старта сценариев (criterion: PF-4, RL-3, errors, health; hard: 1 — жёсткое). */
    degradeAt: new Trend('degradation_at_s'),
    healthMs: new Trend('health_duration', true),
    healthDegraded: new Counter('health_degraded'),
    vusSampled: new Trend('vus_active_sampled'),
    stageUsers: new Gauge('stage_target_users'),
    /** Сверка в завершающем шаге: события и доставки прогона, найденные в хранилище. */
    reconcileStored: new Counter('reconcile_events_stored'),
    reconcileDuplicated: new Counter('reconcile_events_duplicated'),
    reconcileTrips: new Counter('reconcile_trips_touched'),
    /** Рейсы, открытые (READY/EN_ROUTE/DELAYED) при старте, и те из них, что не получили ни одного события прогона. */
    tripsOpenAtStart: new Counter('trips_open_at_start'),
    reconcileUntouched: new Counter('reconcile_trips_open_untouched'),
    reconcileRequests: new Counter('reconcile_requests'),
    reconcileStatus: new Counter('reconcile_trip_status'),
    reconcileErrors: new Counter('reconcile_errors'),
    /** STRESS-02 и аварийная остановка. */
    burstFlushMs: new Trend('burst_flush_duration', true),
    canaryAcked: new Counter('stress_canary_acked'),
    canaryLost: new Counter('stress_canary_lost'),
    aborted: new Counter('stress_aborted'),
};

// ------------------------------------------------------------------ данные наполнения

let D = null;
let CTX = null;
let T0 = 0;

/**
 * Манифест data/seed.mjs раскладывается по SharedArray: один экземпляр на все ВП. read — функция сценария,
 * вызывающая open() в его init-контексте; при отсутствии файла возвращает null (k6 inspect проходит без данных).
 */
export function defineData(read) {
    const one = (name, pickFn) => new SharedArray(name, () => {
        const m = read();
        return m ? pickFn(m) : [];
    });
    const meta = one('meta', (m) => [{
        orgId: m.organization.id, orgName: m.organization.name, password: m.password, seed: m.seed,
        dataTag: m.dataTag, scale: m.scale, generatedAt: m.generatedAt, profileVersion: m.profileVersion,
        baseUrl: m.baseUrl, params: m.params, routes: m.routes, ranges: m.ranges,
        counts: {
            activeTrips: m.activeTrips.length, historyTrips: m.historyTrips.length, prepDrafts: m.prepDrafts.length,
            dispatchers: m.users.dispatchers.length, keepers: m.users.keepers.length, masters: m.users.masters.length,
            guards: m.users.guards.length, medics: m.users.medics.length,
        },
    }]);
    D = {
        ready: meta.length > 0,
        meta: meta.length > 0 ? meta[0] : null,
        trips: one('trips', (m) => m.activeTrips),
        history: one('history', (m) => m.historyTrips),
        dispatchers: one('dispatchers', (m) => m.users.dispatchers),
        keepers: one('keepers', (m) => m.users.keepers),
        prep: one('prep', (m) => m.prepDrafts),
    };
    return D;
}

/** ctx: { kind: performance | nominal | stress, plan, fieldSlots }. */
export function configure(ctx) {
    CTX = ctx;
}

// ------------------------------------------------------------------ HTTP

const JSON_HEADERS = { 'Content-Type': 'application/json', Accept: 'application/json' };
const ALLOWED_FAIL = P.envStr('ALLOWED_FAIL_CODES', '400,401,403,404,409,429,503').split(',').map((v) => Number(v.trim()));
const TIMEOUT_MS = P.REQUEST_TIMEOUT_SEC * 1000;
const callbacks = {};

function expectedCallback(expect) {
    const key = expect.join(',');
    if (!callbacks[key]) callbacks[key] = http.expectedStatuses(...expect);
    return callbacks[key];
}

function params(acct, name, expect, idempotencyKey) {
    return {
        jar: acct ? acct.jar : undefined,
        // Idempotency-Key: события и доставка идемпотентны по eventId; заголовок разрешает HTTP-клиенту k6 (Go)
        // повторить запрос на закрытом сервером keep-alive соединении вместо ошибки EOF.
        headers: idempotencyKey ? Object.assign({ 'Idempotency-Key': idempotencyKey }, JSON_HEADERS) : JSON_HEADERS,
        tags: { name },
        timeout: `${P.REQUEST_TIMEOUT_SEC}s`,
        responseCallback: expectedCallback(expect),
    };
}

export function elapsedSec() {
    return T0 ? (Date.now() - T0) / 1000 : 0;
}

function degrade(criterion, hard) {
    M.degradeAt.add(elapsedSec(), { criterion, hard: hard ? '1' : '0' });
}

export function jsonField(res, selector) {
    try {
        return selector === undefined ? res.json() : res.json(selector);
    } catch (e) {
        return undefined;
    }
}

function parseTime(value) {
    if (typeof value === 'number') return value < 1e11 ? value * 1000 : value;
    if (!value) return 0;
    const t = Date.parse(String(value).replace(/(\.\d{3})\d+/, '$1'));
    return Number.isFinite(t) ? t : 0;
}

/** Проверка ответа: ожидаемый код → успех; иначе счётчики неожиданных ошибок и классификация отказа. */
export function judge(res, expect, name) {
    const ok = expect.indexOf(res.status) >= 0;
    M.unexpected.add(!ok, { name });
    if (!ok) {
        const code = String(res.status);
        M.unexpectedCount.add(1, { code, name });
        const message = jsonField(res, 'message');
        const controlled = ALLOWED_FAIL.indexOf(res.status) >= 0 && res.timings.duration < TIMEOUT_MS
            && typeof message === 'string' && message.trim().length > 0;
        (controlled ? M.controlled : M.uncontrolled).add(1, { code, name });
        degrade('errors', !controlled);
    }
    return ok;
}

const accounts = {};

/** Учётная запись внутри ВП: свой CookieJar, вход по требованию. */
export function account(user) {
    if (!accounts[user.login]) accounts[user.login] = { login: user.login, id: user.id, jar: new http.CookieJar(), ok: false };
    return accounts[user.login];
}

export function ensureLogin(acct) {
    if (acct.ok) return true;
    const res = http.post(`${P.BASE_URL}/api/auth/login`, JSON.stringify({ login: acct.login, password: D.meta.password }),
        params(acct, 'POST /api/auth/login', [200]));
    const ok = judge(res, [200], 'POST /api/auth/login');
    const userId = ok ? jsonField(res, 'userId') : undefined;
    acct.ok = !!userId;
    if (userId) acct.id = userId;
    return acct.ok;
}

/** Запрос от имени учётной записи; 401 сбрасывает сессию (повторный вход при следующем обращении). */
export function call(acct, method, path, body, name, expect, idempotencyKey) {
    if (acct && !acct.ok) ensureLogin(acct);
    const res = http.request(method, `${P.BASE_URL}${path}`, body === null || body === undefined ? null : JSON.stringify(body),
        params(acct, name, expect, idempotencyKey));
    judge(res, expect, name);
    if (res.status === 401 && acct) acct.ok = false;
    return res;
}

/** Параллельные запросы одной операции (карточка рейса загружается браузером одновременно). */
function batchGet(acct, items) {
    const responses = http.batch(items.map((item) => ({
        method: 'GET', url: `${P.BASE_URL}${item.path}`, params: params(acct, item.name, [200]),
    })));
    let ok = true;
    responses.forEach((res, i) => {
        if (!judge(res, [200], items[i].name)) ok = false;
        if (res.status === 401) acct.ok = false;
    });
    return { ok, responses };
}

/** Бизнес-операция: предложена → выполнена → завершена, если fn вернула true. */
function op(role, name, fn) {
    const block = P.BLOCKS[name] || 'other';
    try {
        exec.vu.metrics.tags.block = block;
    } catch (e) { /* вне ВП (teardown) теги не ставятся */ }
    const tags = { op: name, role, block };
    M.offered.add(1, tags);
    const started = Date.now();
    let ok = false;
    try {
        ok = fn() === true;
    } catch (e) {
        M.scriptErrors.add(1, { op: name });
        console.error(`Операция ${name}: ${e}`);
    }
    const duration = Date.now() - started;
    M.opDuration.add(duration, tags);
    if (ok) M.completed.add(1, tags);
    if (role === 'stationary' && duration > P.THRESHOLDS.stationaryMaxMs) degrade('PF-4', true);
    return ok;
}

function logId(t, id, extra) {
    if (P.LOG_EVENT_IDS) console.log(JSON.stringify(Object.assign({ t, id }, extra || {})));
}

/** Текущее окно плана → тег stage для всех метрик ВП (разогрев не попадает в измерение). */
function setStage() {
    const w = P.windowAt(CTX.plan.windows, elapsedSec());
    exec.vu.metrics.tags.stage = w.label;
    return w;
}

// ------------------------------------------------------------------ setup / вход итерации

export function setupCommon() {
    if (!D || !D.ready) {
        throw new Error(`Нет манифеста данных (${P.DATA_MANIFEST}). Сначала выполните node data/seed.mjs (см. README.md)`);
    }
    const health = http.get(`${P.BASE_URL}/api/health`, { tags: { name: 'GET /api/health' }, timeout: '10s' });
    if (health.status !== 200) {
        throw new Error(`Стенд ${P.BASE_URL} недоступен: GET /api/health → ${health.status} ${health.error || ''}`);
    }
    const probe = account(D.dispatchers[0]);
    if (!ensureLogin(probe)) throw new Error(`Не удалось войти диспетчером ${probe.login}: манифест не от этого стенда?`);
    const me = http.get(`${P.BASE_URL}/api/auth/me`, params(probe, 'GET /api/auth/me', [200]));
    if (jsonField(me, 'organizationId') !== D.meta.orgId) {
        throw new Error(`Организация диспетчера не совпадает с манифестом (${D.meta.orgId})`);
    }
    // Повторный прогон на тех же данных с тем же SEED/RUN_TAG дал бы те же eventId: сервер отклонил бы их как
    // занятые (PK trip_field_event.event_id), а сверка смешала бы прогоны. Проверяем выборку рейсов заранее.
    const ns = P.namespace();
    for (let i = 0; i < Math.min(10, D.trips.length); i++) {
        const ops = http.get(`${P.BASE_URL}/api/requests/${D.trips[i].id}/operations`, params(probe, 'GET /api/requests/{id}/operations', [200]));
        const used = (jsonField(ops, 'events') || []).some((e) => {
            const d = P.decodeEventId(e.eventId);
            return d && d.ns === ns;
        });
        if (used) throw new Error(`В хранилище уже есть события пространства ${ns} (SEED=${P.SEED}, RUN_TAG=${P.RUN_TAG}): задайте новый RUN_TAG`);
    }
    // Рабочий срез на момент старта: доставленные в прошлых прогонах рейсы из него выбывают (PF-2 — по открытым).
    const openTrips = [];
    for (let i = 0; i < D.trips.length; i += 20) {
        const ids = [];
        for (let j = i; j < Math.min(i + 20, D.trips.length); j++) ids.push(D.trips[j].id);
        const res = batchGet(probe, ids.map((id) => ({ path: `/api/requests/${id}/status`, name: 'setup status' })));
        res.responses.forEach((r, n) => {
            if (['READY', 'EN_ROUTE', 'DELAYED'].indexOf(jsonField(r, 'status')) >= 0) openTrips.push(ids[n]);
        });
    }
    M.tripsOpenAtStart.add(openTrips.length);
    if (openTrips.length < P.DATA.activeTrips) {
        console.warn(`Открытых рейсов ${openTrips.length} < ${P.DATA.activeTrips}: рабочий срез исчерпан прошлыми прогонами, пересоздайте данные`);
    }
    if (CTX.fieldSlots > D.trips.length) {
        console.warn(`Полевых слотов ${CTX.fieldSlots} больше, чем рейсов ${D.trips.length}: часть полевых ВП будет простаивать`);
    }
    return {
        t0: Date.now(), namespace: P.namespace(), kind: CTX.kind, profile: P.describeProfile(),
        data: { ...D.meta, password: undefined }, windows: CTX.plan.windows, fieldSlots: CTX.fieldSlots, openTrips,
    };
}

/**
 * Роль и слот ВП — по exec.vu.idInTest. Во время основного сценария других сценариев нет (наблюдатель nominal.js
 * стартует после его полного завершения), поэтому k6 создаёт ровно maxUsers ВП с номерами 1…maxUsers и на
 * верхней ступени все слоты заняты. Порядок выдачи ВП в k6 не гарантирован (проверено: монитор параллельным
 * сценарием получал номер 3), поэтому параллельный монитор не используется: его работу выполняет ВП № 1
 * (первый диспетчер) раз в MONITOR_PERIOD.
 */
export function mainIteration(data) {
    T0 = data.t0;
    setStage();
    exec.vu.metrics.tags.block = 'none';
    const role = P.roleOf(exec.vu.idInTest);
    if (exec.vu.idInTest === 1) monitorTick(false);
    if (role.kind === 'stationary') stationaryIteration(role);
    else fieldIteration(role);
}

// ------------------------------------------------------------------ стационарные роли

let myDrafts = [];

function iterationRng(kind) {
    return P.rng(P.hash32(P.SEED, kind, exec.vu.idInTest, exec.vu.iterationInScenario));
}

function today(offsetDays) {
    const d = new Date(Date.now() + offsetDays * 86400000);
    return d.toISOString().slice(0, 10);
}

function randomTrip(r) {
    return D.trips[Math.floor(r() * D.trips.length)];
}

function stationaryIteration(role) {
    const users = role.role === 'DISPATCHER' ? D.dispatchers : D.keepers;
    const acct = account(users[role.roleNo % users.length]);
    if (ensureLogin(acct)) {
        const r = iterationRng('stationary');
        const weights = role.role === 'DISPATCHER' ? P.WEIGHTS.DISPATCHER : P.WEIGHTS.WAREHOUSE_KEEPER;
        let name = P.pick(weights, r());
        if (name === 'STATUS_CANCEL' && myDrafts.length === 0) name = 'CREATE';
        if (name === 'FINANCE' && D.history.length === 0) name = 'REGISTRY';
        const prep = D.prep[role.index % D.prep.length];
        op('stationary', name, () => STATIONARY_STEPS[name](acct, r, role, prep));
    }
    sleep(P.ROLES.stationary.pauseSec);
}

const ACTIVE_STATUSES = ['DRAFT', 'READY', 'EN_ROUTE', 'DELAYED', 'DELIVERED'];
const SORTS = ['CREATED_DESC', 'DEPARTURE_ASC', 'RISK_DESC', 'STATUS_CHANGED_DESC'];

function qs(pairs) {
    return pairs.filter((p) => p[1] !== undefined && p[1] !== null)
        .map((p) => `${encodeURIComponent(p[0])}=${encodeURIComponent(p[1])}`).join('&');
}

const STATIONARY_STEPS = {
    /** UC-3: реестр; архив (COMPLETED) доступен только диспетчеру (RequestRegistryController). */
    REGISTRY(acct, r, role) {
        const archive = role.role === 'DISPATCHER' && r() < 0.15;
        const pairs = [['scope', archive ? 'COMPLETED' : 'ACTIVE'], ['sort', SORTS[Math.floor(r() * SORTS.length)]],
            ['limit', [50, 100, 200][Math.floor(r() * 3)]]];
        if (!archive && r() < 0.3) pairs.push(['status', ACTIVE_STATUSES[Math.floor(r() * ACTIVE_STATUSES.length)]]);
        if (r() < 0.2) pairs.push(['riskLevel', r() < 0.5 ? 'HIGH' : 'MEDIUM']);
        if (archive && r() < 0.3) pairs.push(['query', 'novac']);
        if (!archive && r() < 0.1) pairs.push(['attentionOnly', 'true']);
        const res = call(acct, 'GET', `/api/requests/registry?${qs(pairs)}`, null, 'GET /api/requests/registry', [200]);
        return res.status === 200 && Array.isArray(jsonField(res, 'rows'));
    },
    /** Карточка рейса: заявка, статус и переходы, история статусов, полевые операции, подготовка. */
    CARD(acct, r, role) {
        const id = role.role === 'DISPATCHER' && D.history.length > 0 && r() < 0.2
            ? D.history[Math.floor(r() * D.history.length)].id : randomTrip(r).id;
        const base = `/api/requests/${id}`;
        const items = role.role === 'DISPATCHER'
            ? [[base, 'GET /api/requests/{id}'], [`${base}/status`, 'GET /api/requests/{id}/status'],
                [`${base}/status-history`, 'GET /api/requests/{id}/status-history'],
                [`${base}/operations`, 'GET /api/requests/{id}/operations'], [`${base}/preparation`, 'GET /api/requests/{id}/preparation']]
            : [[base, 'GET /api/requests/{id}'], [`${base}/status`, 'GET /api/requests/{id}/status'],
                [`${base}/preparation`, 'GET /api/requests/{id}/preparation']];
        const result = batchGet(acct, items.map((i) => ({ path: i[0], name: i[1] })));
        return result.ok && jsonField(result.responses[0], 'request.id') === id;
    },
    /** UC-1: заявка по шаблону маршрута; ценность < 5000 крышек (без обязательного медика). */
    CREATE(acct, r) {
        const routes = D.meta.routes;
        const route = routes[Math.floor(r() * routes.length)];
        const body = {
            origin: route.origin, destination: route.destination, departureDate: today(P.randInt(r, 1, 30)),
            cargoDescription: `${P.runMarker()} нагрузочный прогон: груз ВП ${exec.vu.idInTest}`,
            cargoValueCaps: P.randInt(r, 100, P.DATA.cargoMaxCaps), routeId: route.id,
        };
        const res = call(acct, 'POST', '/api/requests', body, 'POST /api/requests', [201]);
        const id = jsonField(res, 'id');
        if (res.status !== 201 || jsonField(res, 'status') !== 'DRAFT' || !id) return false;
        myDrafts.push(id);
        return true;
    },
    /** UC-6: DRAFT → CANCELLED по заявке, созданной этим ВП (без гонок с другими ВП). */
    STATUS_CANCEL(acct) {
        const id = myDrafts.shift();
        const res = call(acct, 'POST', `/api/requests/${id}/status`,
            { targetStatus: 'CANCELLED', reason: 'Нагрузочный прогон: отмена черновика' }, 'POST /api/requests/{id}/status', [200]);
        return res.status === 200 && jsonField(res, 'status') === 'CANCELLED';
    },
    /** UC-9: состав команды заявки подготовки; повторное сохранение того же состава идемпотентно. */
    PREPARATION(acct, r, role, prep) {
        const base = `/api/requests/${prep.id}`;
        const read = batchGet(acct, [{ path: `${base}/preparation`, name: 'GET /api/requests/{id}/preparation' },
            { path: `${base}/staff`, name: 'GET /api/requests/{id}/staff' }]);
        const res = call(acct, 'PUT', `${base}/team`, prep.team, 'PUT /api/requests/{id}/team', [200]);
        const missing = jsonField(res, 'missingRoles');
        return read.ok && res.status === 200 && Array.isArray(missing) && missing.length === 0;
    },
    /** UC-21: финансовый отчёт архивного рейса; каждая 5-я операция пересчитывает его с заменой. */
    FINANCE(acct, r) {
        const id = D.history[Math.floor(r() * D.history.length)].id;
        if (r() < 0.2) {
            const body = { deliveryFee: P.DATA.deliveryFee, supplyPrices: P.DATA.supplyPrices, rates: {}, replace: true };
            const res = call(acct, 'POST', `/api/requests/${id}/finance-report`, body, 'POST /api/requests/{id}/finance-report', [200]);
            const missing = jsonField(res, 'missing');
            return res.status === 200 && Array.isArray(missing) && missing.length === 0 && !!jsonField(res, 'report.totalCaps');
        }
        const res = call(acct, 'GET', `/api/requests/${id}/finance-report`, null, 'GET /api/requests/{id}/finance-report', [200]);
        return res.status === 200 && jsonField(res, 'receptionRecorded') !== undefined;
    },
    NOTICES(acct) {
        const res = call(acct, 'GET', '/api/requests/incident-notices', null, 'GET /api/requests/incident-notices', [200]);
        return res.status === 200 && Array.isArray(jsonField(res));
    },
    /** UC-11: груз-манифест заявки подготовки (две позиции с пломбой заявки). */
    MANIFEST(acct, r, role, prep) {
        const items = P.DATA.manifestItems.map((i) => Object.assign({}, i, { sealCode: prep.sealCode, quantity: i.quantity + P.randInt(r, 0, 3) }));
        const res = call(acct, 'PUT', `/api/requests/${prep.id}/manifest`, { items, note: 'Нагрузочный прогон' },
            'PUT /api/requests/{id}/manifest', [200]);
        const saved = jsonField(res, 'items');
        return res.status === 200 && Array.isArray(saved) && saved.length === items.length;
    },
    /** UC-10, FR-8: резерв припасов заявки подготовки (перезапись резерва). */
    SUPPLIES(acct, r, role, prep) {
        const lines = [{ kind: 'WATER', quantity: P.randInt(r, 1, 5) }, { kind: 'FOOD', quantity: P.randInt(r, 1, 5) }];
        const res = call(acct, 'PUT', `/api/requests/${prep.id}/supplies`, lines, 'PUT /api/requests/{id}/supplies', [200]);
        return res.status === 200 && Array.isArray(jsonField(res));
    },
    STOCK(acct, r, role, prep) {
        const kinds = Object.keys(P.DATA.supplyPrices);
        const res = call(acct, 'POST', `/api/requests/${prep.id}/supplies/receipts`,
            { kind: kinds[Math.floor(r() * kinds.length)], quantity: 10 }, 'POST /api/requests/{id}/supplies/receipts', [200]);
        return res.status === 200 && Array.isArray(jsonField(res));
    },
};

// ------------------------------------------------------------------ полевые устройства

let device = null;

function newTripState(t) {
    return {
        index: t.index, id: t.id, status: t.status, points: t.points || 0, nextPos: 1, gatesLeft: [], loaded: false,
        loadedAt: 0, lastTime: 0, received: false, isProtected: !!t.protected, sealCode: t.sealCode,
        quantities: t.quantities, master: t.master, guard: t.guard, medic: t.medic || null, broken: false,
    };
}

function applyOverview(trip, ov) {
    const events = (ov && ov.events) || [];
    trip.points = ((ov && ov.points) || []).length;
    let maxPos = 0;
    let last = 0;
    const gatesDone = {};
    for (const e of events) {
        const at = parseTime(e.occurredAt);
        if (e.kind === 'CHECKPOINT' && e.point) {
            maxPos = Math.max(maxPos, e.point.position);
            last = Math.max(last, at);
        } else if (e.kind === 'DEPARTED') {
            last = Math.max(last, at);
        } else if (e.kind === 'LOADED') {
            trip.loaded = true;
            trip.loadedAt = at;
        } else if (e.kind === 'GATE' && e.gate) {
            gatesDone[e.gate.code] = true;
        }
    }
    trip.nextPos = maxPos + 1;
    trip.lastTime = last;
    trip.gatesLeft = ((ov && ov.gates) || []).map((g) => g.code).filter((code) => !gatesDone[code]);
    trip.received = !!(ov && ov.reception);
}

/** Синхронизация рейса с сервером: статус и полевые события (повторный прогон стартует с фактического состояния). */
function syncTrip(trip) {
    const master = account(trip.master);
    if (!ensureLogin(master)) {
        // Разовый сбой входа (например, status 0 на старте ramp) не должен навсегда исключать рейс
        // из рабочего среза: без этого один неудачный syncTrip оставлял trip.broken=true и рейс
        // не получал ни одного события (reconcile_trips_open_untouched > 0). Следующая попытка
        // (fresh / incident / sync) повторит вход; при устойчивой ошибке сработают обычные retry.
        return false;
    }
    const base = `/api/requests/${trip.id}`;
    const res = batchGet(master, [{ path: `${base}/operations`, name: 'GET /api/requests/{id}/operations' },
        { path: `${base}/status`, name: 'GET /api/requests/{id}/status' }]);
    if (!res.ok) return false;
    applyOverview(trip, jsonField(res.responses[0]));
    trip.status = jsonField(res.responses[1], 'status');
    return true;
}

function initDevice(role) {
    const own = [];
    if (role.index < CTX.fieldSlots) {
        for (let t = role.index; t < D.trips.length; t += CTX.fieldSlots) own.push(newTripState(D.trips[t]));
    }
    device = { slot: role.index, trips: own, queue: [], acked: {}, deliveries: 0, synced: false };
}

const isMoving = (t) => !t.broken && (t.status === 'EN_ROUTE' || t.status === 'DELAYED');
const isOpen = (t) => !t.broken && ['READY', 'EN_ROUTE', 'DELAYED'].indexOf(t.status) >= 0;

function coords(r) {
    return { latitude: Number((35.5 + r() * 0.7).toFixed(5)), longitude: Number((-115.6 + r() * 0.7).toFixed(5)) };
}

function iso(ms) {
    return new Date(ms).toISOString();
}

/** Событие, зафиксированное на устройстве: идентификатор и время фиксации назначаются до отправки. */
function fixEvent(trip, acct, kind, body, source, k, link, opName) {
    const id = P.eventId(P.namespace(), source, exec.vu.idInTest, exec.vu.iterationInScenario, k);
    const fixedAt = Date.now();
    return {
        id, kind, tripId: trip.id, trip, acct, link, op: opName, fixedAt, sent: false, deferred: false, source,
        body: Object.assign({ eventId: id, kind, occurredAt: iso(body.occurredAtMs || fixedAt) }, body.payload),
    };
}

function acceptEvent(ev) {
    if (device && device.acked[ev.id]) return;
    if (device) device.acked[ev.id] = true;
    const delay = Date.now() - ev.fixedAt;
    const source = P.SOURCE_NAMES[ev.source];
    M.eventsAccepted.add(1, { source, kind: ev.kind, link: ev.link });
    M.eventDelay.add(delay, { link: ev.link, source });
    if (ev.link === 'online' && delay > P.THRESHOLDS.eventDelayMaxMs) degrade('RL-3', true);
    if (ev.deferred) M.completed.add(1, { op: ev.op, role: 'field', block: P.BLOCKS[ev.op] || 'other' });
    logId('ack', ev.id, { trip: ev.tripId, kind: ev.kind, delayMs: delay });
}

/**
 * Отправка события: 200 и тот же eventId в ответе — принято; 5xx, обрыв и 401 — повтор с тем же eventId
 * (идемпотентность TripOperationsService.record); остальные 4xx — отказ (событие снимается, как в PWA).
 */
function sendEvent(ev) {
    if (!ensureLogin(ev.acct)) return 'retry';
    if (!ev.sent) {
        ev.sent = true;
        if (ev.link === 'queued' && ev.op) M.offered.add(1, { op: ev.op, role: 'field', block: P.BLOCKS[ev.op] || 'other' });
        M.eventsSent.add(1, { source: P.SOURCE_NAMES[ev.source], kind: ev.kind });
        logId('sent', ev.id, { trip: ev.tripId, kind: ev.kind, source: P.SOURCE_NAMES[ev.source] });
    }
    const res = call(ev.acct, 'POST', `/api/requests/${ev.tripId}/events`, ev.body, 'POST /api/requests/{id}/events', [200], ev.id);
    if (res.status === 200 && jsonField(res, 'eventId') === ev.id) {
        acceptEvent(ev);
        return 'ok';
    }
    if (res.status === 0 || res.status >= 500 || res.status === 401) return 'retry';
    M.eventsRejected.add(1, { kind: ev.kind, code: String(res.status) });
    logId('rejected', ev.id, { trip: ev.tripId, code: res.status });
    return 'rejected';
}

/**
 * Досылка локальной очереди. DEFECT (SAD.md:316): «при появлении связи очередь уходит одним запросом», но в API
 * есть только POST /api/requests/{id}/events с одним EventInput (TripOperationsController.record), и PWA
 * отправляет очередь по одному событию (frontend/src/fieldQueue.ts:49). Пакет эмулируется последовательной
 * отправкой; при отказе сервера досылка приостанавливается до следующей итерации, как в PWA.
 */
function flushQueue() {
    while (device.queue.length > 0) {
        const ev = device.queue[0];
        const result = sendEvent(ev);
        if (result === 'retry') return;
        device.queue.shift();
    }
}

function sendOnline(ev) {
    const result = sendEvent(ev);
    if (result === 'retry') {
        ev.deferred = true;
        device.queue.push(ev);
        return false;
    }
    return result === 'ok';
}

function reporterFor(trip, r) {
    let who = P.pick(P.INCIDENT_REPORTER, r());
    if (who === 'MEDIC' && !trip.medic) who = 'GUARD';
    return account(who === 'GUARD' ? trip.guard : (who === 'MEDIC' ? trip.medic : trip.master));
}

function incidentEvent(trip, r, k, link, allowHigh) {
    let severity = P.pick(P.INCIDENT_SEVERITY, r());
    if (severity === 'HIGH' && !allowHigh) severity = 'MEDIUM';
    const type = P.INCIDENT_TYPES[Math.floor(r() * P.INCIDENT_TYPES.length)];
    return fixEvent(trip, reporterFor(trip, r), 'INCIDENT', {
        payload: Object.assign(coords(r), {
            note: '', incident: { type, severity, description: `${P.runMarker()}: инцидент ${type} нагрузочного прогона`, participants: [] },
        }),
    }, P.SOURCE.FIELD, k, link, 'INCIDENT');
}

function resume(trip) {
    return op('field', 'STATUS_RESUME', () => {
        const res = call(account(trip.master), 'POST', `/api/requests/${trip.id}/status`, { targetStatus: 'EN_ROUTE' },
            'POST /api/requests/{id}/status', [200]);
        if (res.status === 200 && jsonField(res, 'status') === 'EN_ROUTE') {
            trip.status = 'EN_ROUTE';
            return true;
        }
        syncTrip(trip);
        return false;
    });
}

const FIELD_STEPS = {
    INCIDENT(trip, r) {
        const ev = incidentEvent(trip, r, 0, 'online', true);
        const severity = ev.body.incident.severity;
        const ok = sendOnline(ev);
        if (ok && severity === 'HIGH' && trip.status === 'EN_ROUTE') trip.status = 'DELAYED';
        return ok;
    },
    CHECKPOINT(trip, r) {
        const position = trip.nextPos;
        const at = Math.max(Date.now(), trip.lastTime + 1000);
        const ev = fixEvent(trip, account(trip.master), 'CHECKPOINT', { occurredAtMs: at, payload: Object.assign(coords(r), { position }) },
            P.SOURCE.FIELD, 0, 'online', 'CHECKPOINT');
        const result = sendEvent(ev);
        if (result === 'ok') {
            trip.nextPos = position + 1;
            trip.lastTime = at;
            return true;
        }
        if (result === 'retry') {
            ev.deferred = true;
            device.queue.push(ev);
            trip.nextPos = position + 1;
            trip.lastTime = at;
            return false;
        }
        syncTrip(trip);
        return false;
    },
    GATE(trip, r) {
        const master = account(trip.master);
        const code = trip.gatesLeft[Math.floor(r() * trip.gatesLeft.length)];
        const quote = call(master, 'GET', `/api/requests/${trip.id}/ncr/tolls/${code}`, null, 'GET /api/requests/{id}/ncr/tolls/{code}', [200]);
        const gate = quote.status === 200
            ? { code, amount: jsonField(quote, 'amount'), currency: jsonField(quote, 'currency'), receipt: '' }
            : { code, amount: null, currency: null, receipt: '' };
        const ev = fixEvent(trip, master, 'GATE', { payload: Object.assign(coords(r), { gate }) }, P.SOURCE.FIELD, 0, 'online', 'GATE');
        trip.gatesLeft = trip.gatesLeft.filter((c) => c !== code);
        const result = sendEvent(ev);
        if (result === 'retry') {
            ev.deferred = true;
            device.queue.push(ev);
            return false;
        }
        if (result === 'rejected') syncTrip(trip);
        return result === 'ok' && quote.status === 200;
    },
    LOADED(trip, r) {
        const ev = fixEvent(trip, account(trip.master), 'LOADED', { payload: coords(r) }, P.SOURCE.FIELD, 0, 'online', 'LOADED');
        const ok = sendOnline(ev);
        if (ok) {
            trip.loaded = true;
            trip.loadedAt = ev.fixedAt;
        } else {
            syncTrip(trip);
        }
        return ok;
    },
    DEPARTED(trip, r) {
        const at = Math.max(Date.now(), trip.loadedAt + 1000);
        const ev = fixEvent(trip, account(trip.master), 'DEPARTED', { occurredAtMs: at, payload: coords(r) }, P.SOURCE.FIELD, 0, 'online', 'DEPARTED');
        const ok = sendOnline(ev);
        if (ok) {
            trip.status = 'EN_ROUTE';
            trip.lastTime = at;
        } else {
            syncTrip(trip);
        }
        return ok;
    },
    SYNC(trip) {
        return syncTrip(trip);
    },
    /** UC-14: подтверждение доставки (рейс → DELIVERED); событие доставки тоже имеет eventId устройства. */
    DELIVERY(trip, r) {
        const master = account(trip.master);
        const id = P.eventId(P.namespace(), P.SOURCE.DELIVERY, exec.vu.idInTest, exec.vu.iterationInScenario, 0);
        const fixedAt = Date.now();
        const body = Object.assign({ eventId: id, sealCode: trip.sealCode, sealIntact: true, recipient: 'Склад пункта назначения', note: '', deliveredAt: iso(fixedAt) }, coords(r));
        M.eventsSent.add(1, { source: 'delivery', kind: 'DELIVERY' });
        logId('sent', id, { trip: trip.id, kind: 'DELIVERY', source: 'delivery' });
        const res = call(master, 'POST', `/api/requests/${trip.id}/delivery`, body, 'POST /api/requests/{id}/delivery', [200], id);
        if (res.status === 200 && jsonField(res, 'eventId') === id && jsonField(res, 'sealMatches') === true) {
            trip.status = 'DELIVERED';
            device.deliveries++;
            acceptEvent({ id, kind: 'DELIVERY', tripId: trip.id, link: 'online', source: P.SOURCE.DELIVERY, fixedAt, deferred: false });
            return true;
        }
        syncTrip(trip);
        return false;
    },
    /** UC-15: приёмка назначенным мастером при отсутствии кладовщика (TripOperationsService.receive). */
    RECEPTION(trip) {
        const body = { quantities: trip.quantities, sealIntact: true, sealCode: trip.sealCode, note: '', noReceivingWarehouseKeeper: true };
        const res = call(account(trip.master), 'POST', `/api/requests/${trip.id}/reception`, body, 'POST /api/requests/{id}/reception', [200]);
        const ok = res.status === 200 && jsonField(res, 'matches') === true;
        if (ok) trip.received = true;
        return ok;
    },
};

function choose(list, r) {
    return list.length ? list[Math.floor(r() * list.length)] : null;
}

/** Применимость операции к состоянию рейсов устройства; неприменимая заменяется по цепочке → INCIDENT → SYNC. */
function resolveFieldOp(name, r) {
    const trips = device.trips;
    const moving = trips.filter(isMoving);
    const candidates = {
        DELIVERY: () => (moving.length >= 2 && device.deliveries < P.FIELD.maxDeliveriesPerDevice
            ? trips.filter((t) => t.status === 'EN_ROUTE' && !t.isProtected && t.points > 0 && t.nextPos > t.points) : []),
        CHECKPOINT: () => moving.filter((t) => t.points > 0 && t.nextPos <= t.points),
        GATE: () => moving.filter((t) => t.gatesLeft.length > 0),
        STAGE: () => trips.filter((t) => !t.broken && t.status === 'READY'),
        INCIDENT: () => moving,
        SYNC: () => trips.filter((t) => !t.broken),
    };
    const chain = { DELIVERY: 'CHECKPOINT', CHECKPOINT: 'INCIDENT', GATE: 'INCIDENT', STAGE: 'INCIDENT', INCIDENT: 'STAGE_OR_SYNC', SYNC: null };
    let current = name;
    const tried = {};
    while (current && !tried[current]) {
        tried[current] = true;
        if (current === 'STAGE_OR_SYNC') {
            const ready = candidates.STAGE();
            if (ready.length) return ['STAGE', choose(ready, r)];
            current = 'SYNC';
            continue;
        }
        const list = candidates[current]();
        if (list.length) return [current, choose(list, r)];
        current = chain[current];
    }
    return [null, null];
}

function fieldIteration(role) {
    if (!device) initDevice(role);
    if (device.trips.length === 0) {
        M.fieldIdle.add(1);
        sleep(P.ROLES.field.pauseSec);
        return;
    }
    if (!device.synced) {
        device.trips.forEach(syncTrip);
        device.synced = true;
    }
    const r = iterationRng('field');
    // STRESS-02: в момент burst клиенты «восстанавливают связь» и обязаны дослать очередь.
    // Проверку burst делаем раньше жребия offline — иначе offline-итерация съедает момент
    // восстановления и может отложить досылку до конца сценария (плавающее 140 из 160).
    if (burstDue(role)) {
        burstFlush(role);
        M.queueDepth.add(device.queue.length);
        sleep(fieldPause(role));
        return;
    }
    const offline = r() < P.FIELD.offlineShare;
    if (offline) {
        // Связи нет: инцидент фиксируется в локальной очереди (RL-1), отправка — в следующей итерации со связью.
        const trip = choose(device.trips.filter(isMoving), r);
        if (trip) {
            // Предложенной операция считается при первой отправке на сервер (sendEvent), а не при фиксации без связи.
            const ev = incidentEvent(trip, r, 0, 'queued', false);
            ev.deferred = true;
            device.queue.push(ev);
        }
    } else {
        if (device.queue.length) flushQueue();
        let wanted = P.pick(P.WEIGHTS.FIELD, r());
        // Очередь не досылается (сервер отказывает): упорядоченные этапы не отправляются раньше неё.
        if (device.queue.length && ['CHECKPOINT', 'GATE', 'STAGE', 'DELIVERY'].indexOf(wanted) >= 0) wanted = 'INCIDENT';
        let [name, trip] = resolveFieldOp(wanted, r);
        // Каждый рейс устройства получает операцию в первых итерациях: покрытие всего рабочего среза (PF-2)
        // не зависит от жребия. READY → LOADED, в пути → INCIDENT.
        const fresh = device.queue.length ? null : device.trips.filter((t) => !t.touched && isOpen(t))[0];
        if (fresh) {
            name = fresh.status === 'READY' ? 'STAGE' : 'INCIDENT';
            trip = fresh;
        }
        if (trip) trip.touched = true;
        if (name && trip) {
            const needsMove = name === 'CHECKPOINT' || name === 'GATE' || name === 'DELIVERY';
            if (needsMove && trip.status === 'DELAYED') {
                if (resume(trip)) op('field', name, () => FIELD_STEPS[name](trip, r));
            } else if (name === 'STAGE') {
                const stage = trip.loaded ? 'DEPARTED' : 'LOADED';
                op('field', stage, () => FIELD_STEPS[stage](trip, r));
            } else if (name === 'DELIVERY') {
                if (op('field', 'DELIVERY', () => FIELD_STEPS.DELIVERY(trip, r))) op('field', 'RECEPTION', () => FIELD_STEPS.RECEPTION(trip));
            } else {
                op('field', name, () => FIELD_STEPS[name](trip, r));
            }
        }
    }
    M.queueDepth.add(device.queue.length);
    sleep(fieldPause(role));
}

// ------------------------------------------------------------------ монитор, канарейка, аварийная остановка

let monitorState = null;

/**
 * Монитор (LOAD-06): GET /api/health каждые MONITOR_PERIOD с; число активных ВП; в стрессе — канарейка
 * целостности (подтверждённое событие обязано читаться из хранилища) и аварийная остановка (5.2.7, шаг 3).
 * Системные показатели JVM/контейнера снимает data/monitor.mjs по тем же окнам (Actuator открыт только для health, info).
 */
export function monitorIteration(data) {
    T0 = data.t0;
    setStage();
    monitorTick(true);
    sleep(P.MONITOR.periodSec);
}

function monitorTick(force) {
    if (!monitorState) monitorState = { healthFails: 0, loop: 0, canary: [], lastCanaryAt: 0, canaryAcct: null, lastAt: 0 };
    const st = monitorState;
    if (!force && Date.now() - st.lastAt < P.MONITOR.periodSec * 1000) return;
    st.lastAt = Date.now();
    const w = P.windowAt(CTX.plan.windows, elapsedSec());
    exec.vu.metrics.tags.block = 'LOAD-06';
    st.loop++;
    M.stageUsers.add(w.users);
    M.vusSampled.add(exec.instance.vusActive);
    const res = http.get(`${P.BASE_URL}/api/health`, { tags: { name: 'GET /api/health', monitor: '1' }, timeout: '10s' });
    M.healthMs.add(res.timings.duration);
    const healthy = res.status === 200 && jsonField(res, 'status') === 'ok';
    if (healthy) {
        st.healthFails = 0;
    } else {
        st.healthFails++;
        M.healthDegraded.add(1, { postgres: String(jsonField(res, 'postgres') || 'n/a'), code: String(res.status) });
        degrade('health', jsonField(res, 'postgres') !== 'up');
    }
    if (CTX.kind === 'stress') stressGuards(st, w);
    exec.vu.metrics.tags.block = 'none';
}

function abortRun(reason, w) {
    M.aborted.add(1, { reason, stage: w.label });
    console.error(`Аварийная остановка на окне ${w.label} (${w.users} пользователей): ${reason}`);
    exec.test.abort(`STRESS: ${reason}; достигнутая ступень ${w.label}`);
}

function stressGuards(st, w) {
    const abort = CTX.plan.abort;
    if (st.healthFails >= abort.healthFails) {
        abortRun(`health не «ok» ${st.healthFails} раз подряд (исчерпание пула/памяти или отказ БД)`, w);
        return;
    }
    if (Date.now() - st.lastCanaryAt < abort.canaryEverySec * 1000) return;
    st.lastCanaryAt = Date.now();
    const trip = D.trips[0];
    if (!st.canaryAcct) st.canaryAcct = { login: trip.guard.login, id: trip.guard.id, jar: new http.CookieJar(), ok: false };
    const acct = st.canaryAcct;
    if (!ensureLogin(acct)) return;
    const id = P.eventId(P.namespace(), P.SOURCE.CANARY, exec.vu.idInTest, st.loop, 0);
    const body = {
        eventId: id, kind: 'INCIDENT', occurredAt: iso(Date.now()), latitude: 35.61, longitude: -115.39, note: '',
        incident: { type: 'OTHER', severity: 'LOW', description: `${P.runMarker()}: канарейка целостности`, participants: [] },
    };
    const post = http.post(`${P.BASE_URL}/api/requests/${trip.id}/events`, JSON.stringify(body), params(acct, 'POST canary', [200], id));
    if (post.status === 200 && jsonField(post, 'eventId') === id) {
        st.canary.push(id);
        M.canaryAcked.add(1);
    }
    const read = http.get(`${P.BASE_URL}/api/requests/${trip.id}/operations`, params(acct, 'GET canary', [200]));
    if (read.status !== 200) return;
    const stored = {};
    (jsonField(read, 'events') || []).forEach((e) => { stored[e.eventId] = true; });
    const lost = st.canary.filter((cid) => !stored[cid]);
    if (lost.length) {
        M.canaryLost.add(lost.length);
        abortRun(`подтверждённые события не найдены в хранилище: ${lost.join(', ')}`, w);
    }
}

// ------------------------------------------------------------------ STRESS-02: накопленные очереди

/**
 * STRESS-02 (только stress.js): полевые устройства со слотом < clients одновременно «восстанавливают связь» в момент
 * burst.startSec и отправляют накопленную очередь из queueSize инцидентов LOW (время фиксации — в прошлом, через
 * spacingSec) по рейсу с номером слота — он из защищённого диапазона и не доставляется. Пауза предыдущей итерации
 * укорачивается так, чтобы все клиенты проснулись в один момент. DEFECT (SAD.md:316): пакетной передачи нет —
 * очередь уходит последовательными запросами (размер пакета batchSize фиксируется в протоколе как требуемый).
 */
function burstStartMs() {
    return CTX.kind === 'stress' ? T0 + CTX.plan.burst.startSec * 1000 : Infinity;
}

function burstDue(role) {
    return CTX.kind === 'stress' && !device.burstDone && role.index < CTX.plan.burst.clients && Date.now() >= burstStartMs();
}

function fieldPause(role) {
    const pause = P.ROLES.field.pauseSec;
    if (CTX.kind !== 'stress' || device.burstDone || role.index >= CTX.plan.burst.clients) return pause;
    const left = (burstStartMs() - Date.now()) / 1000;
    return left > 0 && left < pause ? left : pause;
}

function burstFlush(role) {
    device.burstDone = true;
    exec.vu.metrics.tags.block = 'STRESS-02';
    const cfg = CTX.plan.burst;
    const trip = device.trips.filter((t) => t.index === role.index)[0];
    if (!trip || !isMoving(trip)) {
        M.scriptErrors.add(1, { op: 'BURST' });
        console.error(`STRESS-02: у клиента ${role.index} нет рейса в пути с номером слота`);
        return;
    }
    const acct = account(trip.guard);
    const started = Date.now();
    const it = exec.vu.iterationInScenario;
    const queue = [];
    for (let k = 0; k < cfg.queueSize; k++) {
        const id = P.eventId(P.namespace(), P.SOURCE.BURST, exec.vu.idInTest, it, k);
        const fixedAt = started - (cfg.queueSize - k) * cfg.spacingSec * 1000;
        queue.push({
            id, kind: 'INCIDENT', tripId: trip.id, trip, acct, link: 'queued', source: P.SOURCE.BURST, fixedAt, sent: false, deferred: false,
            body: {
                eventId: id, kind: 'INCIDENT', occurredAt: iso(fixedAt), latitude: 35.9, longitude: -115.1, note: '',
                incident: { type: 'OTHER', severity: 'LOW', description: `${P.runMarker()}: очередь клиента ${role.index + 1}, событие ${k + 1}`, participants: [] },
            },
        });
    }
    while (queue.length && Date.now() - started < cfg.maxDurationSec * 1000) {
        const result = sendEvent(queue[0]);
        if (result === 'retry') {
            sleep(P.FIELD.retryPauseSec);
            continue;
        }
        queue.shift();
    }
    M.burstFlushMs.add(Date.now() - started, { complete: queue.length ? '0' : '1' });
}

// ------------------------------------------------------------------ сверка (LOAD-05, STRESS-02, 5.2.7 шаг 8)

/**
 * Завершающий шаг: события и доставки прогона (пространство namespace()) читаются из хранилища через
 * GET /api/requests/{id}/operations и /preparation по всем рейсам рабочего среза; заявки прогона — по метке
 * в cargoDescription. Итоги — счётчики reconcile_*; сравнение с отправленным и подтверждённым — в handleSummary,
 * поидентификаторная сверка журнала — data/reconcile.mjs.
 */
export function reconcile(data) {
    T0 = data.t0;
    const acct = account(D.dispatchers[0]);
    if (!ensureLogin(acct)) {
        M.reconcileErrors.add(1, { step: 'login' });
        return;
    }
    const ns = P.namespace();
    const seen = {};
    const touchedIds = {};
    const chunk = 10;
    for (let i = 0; i < D.trips.length; i += chunk) {
        const trips = [];
        for (let j = i; j < Math.min(i + chunk, D.trips.length); j++) trips.push(D.trips[j]);
        const items = [];
        trips.forEach((t) => {
            items.push({ path: `/api/requests/${t.id}/operations`, name: 'reconcile operations' });
            items.push({ path: `/api/requests/${t.id}/preparation`, name: 'reconcile preparation' });
            items.push({ path: `/api/requests/${t.id}/status`, name: 'reconcile status' });
        });
        const res = batchGet(acct, items);
        trips.forEach((t, n) => {
            const ops = res.responses[n * 3];
            const prep = res.responses[n * 3 + 1];
            const status = res.responses[n * 3 + 2];
            if (ops.status !== 200 || prep.status !== 200 || status.status !== 200) {
                M.reconcileErrors.add(1, { step: 'trip' });
                return;
            }
            let touched = false;
            (jsonField(ops, 'events') || []).forEach((e) => {
                const d = P.decodeEventId(e.eventId);
                if (!d || d.ns !== ns) return;
                touched = true;
                const source = P.SOURCE_NAMES[d.source] || 'other';
                if (seen[e.eventId]) {
                    M.reconcileDuplicated.add(1, { source });
                } else {
                    seen[e.eventId] = true;
                    M.reconcileStored.add(1, { source, kind: e.kind });
                    logId('stored', e.eventId, { trip: t.id, kind: e.kind, source });
                }
            });
            const delivery = jsonField(prep, 'delivery');
            if (delivery && delivery.eventId) {
                const d = P.decodeEventId(delivery.eventId);
                if (d && d.ns === ns) {
                    touched = true;
                    M.reconcileStored.add(1, { source: 'delivery', kind: 'DELIVERY' });
                    logId('stored', delivery.eventId, { trip: t.id, kind: 'DELIVERY', source: 'delivery' });
                }
            }
            if (touched) {
                M.reconcileTrips.add(1);
                touchedIds[t.id] = true;
            }
            M.reconcileStatus.add(1, { status: String(jsonField(status, 'status')) });
        });
    }
    const untouched = (data.openTrips || []).filter((id) => !touchedIds[id]);
    M.reconcileUntouched.add(untouched.length);
    if (untouched.length) console.warn(`Открытые при старте рейсы без событий прогона: ${untouched.slice(0, 20).join(', ')}${untouched.length > 20 ? '…' : ''}`);
    const list = call(acct, 'GET', '/api/requests', null, 'reconcile requests', [200]);
    const marker = P.runMarker(ns);
    (jsonField(list) || []).forEach((r) => {
        if (r.cargoDescription && r.cargoDescription.indexOf(marker) === 0) M.reconcileRequests.add(1, { status: r.status });
    });
}
