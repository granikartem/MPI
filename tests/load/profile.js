/**
 * Общий профиль нагрузки ИС «Караваны» для 5.2.5 (performance.js), 5.2.6 (nominal.js) и 5.2.7 (stress.js).
 *
 * Требования: PF-1 (до 200 одновременно активных пользователей), PF-2 (до 500 активных рейсов в день),
 * PF-3 (до 10 000 событий в день), PF-4 (отклик операций стационарных терминалов ≤ 1 с),
 * RL-3 (событие с полевого устройства при наличии связи доставлено ≤ 60 с с момента фиксации).
 * Версия профиля: см. PROFILE_VERSION. Профиль меняется только здесь; сценарии переопределяют
 * лишь ступени нагрузки (TestPlan 5.2.7, шаг 1).
 *
 * Правило вывода (5.2.5): наибольшая устойчивая ступень — последняя, где завершённые операции растут
 * вместе с предложенными (завершено/предложено ≥ 0,99, завершено/с больше, чем на предыдущей ступени),
 * доля неожиданных ошибок < 1 %, максимальный отклик стационарных операций ≤ 1 с и задержка доставки
 * событий при связи ≤ 60 с; если верхняя ступень устойчива — предел не достигнут, фиксируется нижняя
 * подтверждённая граница.
 *
 * Модуль чистый (без импортов k6): его же импортирует скрипт наполнения data/seed.mjs под Node 20+,
 * поэтому переменные окружения читаются и из __ENV (k6), и из process.env (Node).
 *
 * Источник состава операций — публичный HTTP-контракт контроллеров backend/src/main/java/com/karavany:
 * AuthController (/api/auth), RequestRegistryController, RequestController, RequestStatusController,
 * TripPreparationController, TripOperationsController, StaffController, RouteController, HealthController.
 */

export const PROFILE_VERSION = '1.0.0';

const ENV = typeof __ENV !== 'undefined' ? __ENV
    : (typeof process !== 'undefined' && process.env ? process.env : {});

function raw(name) {
    const value = ENV[name];
    return value === undefined || value === null || String(value).trim() === '' ? undefined : String(value).trim();
}

export function envStr(name, fallback) {
    const value = raw(name);
    return value === undefined ? fallback : value;
}

export function envNum(name, fallback) {
    const value = raw(name);
    if (value === undefined) return fallback;
    const parsed = Number(value);
    if (!Number.isFinite(parsed)) throw new Error(`Переменная ${name}: ожидается число, получено «${value}»`);
    return parsed;
}

export function envBool(name, fallback) {
    const value = raw(name);
    if (value === undefined) return fallback;
    return ['1', 'true', 'yes', 'да'].includes(value.toLowerCase());
}

/** Длительность в секундах: «90», «90s», «15m», «1h». В сокращённом режиме берётся short, если переменная не задана. */
export function envDur(name, full, short) {
    const value = raw(name);
    if (value === undefined) return SHORT ? short : full;
    const match = /^(\d+(?:\.\d+)?)(s|m|h)?$/.exec(value);
    if (!match) throw new Error(`Переменная ${name}: ожидается длительность вида 90s, 15m или 1h, получено «${value}»`);
    const mult = { s: 1, m: 60, h: 3600 }[match[2] || 's'];
    return Math.round(Number(match[1]) * mult);
}

// ------------------------------------------------------------------ параметры прогона

/** Сокращённый режим для проверки сценария: короткие фазы; пороги объёма масштабируются по длительности. */
export const SHORT = envBool('SHORT', false);
/** Семя генератора: порядок действий, идентификаторы событий, данные наполнения. */
export const SEED = Math.trunc(envNum('SEED', 20261213));
/**
 * Метка прогона. Входит в пространство идентификаторов событий: повторный прогон на накопленном объёме
 * выполняется сменой RUN_TAG (или SEED), а не правкой сценария.
 */
export const RUN_TAG = envStr('RUN_TAG', 'r1');
/** Масштаб числа пользователей и объёма данных (1 — проектный профиль PF-1…PF-3). */
export const SCALE = envNum('SCALE', 1);
export const BASE_URL = envStr('BASE_URL', 'http://host.docker.internal:8080').replace(/\/+$/, '');
export const REQUEST_TIMEOUT_SEC = envDur('REQUEST_TIMEOUT', 30, 30);
export const RESULTS_DIR = envStr('RESULTS_DIR', 'results').replace(/\/+$/, '');
export const REVISION = envStr('REVISION', 'local');
export const LOG_EVENT_IDS = envBool('LOG_EVENT_IDS', true);
export const DATA_MANIFEST = envStr('DATA_MANIFEST', './data/manifest.json');

export function scaled(base, min = 1) {
    return Math.max(min, Math.round(base * SCALE));
}

// ------------------------------------------------------------------ роли, доли, паузы (5.2.6, шаг 3)

/**
 * Группы виртуальных пользователей. Соотношение стационарных и полевых — 50 : 150 = 1 : 3 — сохраняется на
 * любой ступени: роль ВП определяется по его номеру циклом из RATIO.stationary + RATIO.field позиций.
 */
export const ROLES = {
    stationary: {
        users: envNum('STATIONARY_USERS', 50),
        pauseSec: envNum('STATIONARY_PAUSE', 5),
        // Из каждых 10 стационарных ВП: 7 диспетчеров (DISPATCHER), 3 кладовщика (WAREHOUSE_KEEPER).
        dispatchersPer10: envNum('DISPATCHERS_PER_10', 7),
    },
    field: {
        users: envNum('FIELD_USERS', 150),
        pauseSec: envNum('FIELD_PAUSE', 30),
    },
};

function gcd(a, b) {
    return b === 0 ? a : gcd(b, a % b);
}

const RATIO_GCD = gcd(ROLES.stationary.users, ROLES.field.users) || 1;
export const RATIO = {
    stationary: ROLES.stationary.users / RATIO_GCD,
    field: ROLES.field.users / RATIO_GCD,
};

/** Позиции кладовщиков в каждом десятке стационарных ВП, равномерно: при 7 : 3 — 1, 4, 7 (есть уже при 2 ВП). */
const KEEPER_POSITIONS = (() => {
    const k = 10 - ROLES.stationary.dispatchersPer10;
    return Array.from({ length: k }, (_, j) => Math.round(((j + 0.5) * 10) / k) - 1);
})();

/**
 * Роль ВП по номеру (exec.vu.idInTest, с 1): «stationary» с порядковым номером среди стационарных либо
 * «field» с номером слота полевого устройства. Отображение взаимно однозначно, поэтому у двух ВП не бывает
 * общего слота, а значит и общих рейсов.
 */
export function roleOf(vuId) {
    const i = vuId - 1;
    const period = RATIO.stationary + RATIO.field;
    const block = Math.floor(i / period);
    const pos = i % period;
    if (pos < RATIO.stationary) {
        const index = block * RATIO.stationary + pos;
        const keeperPos = KEEPER_POSITIONS.indexOf(index % 10);
        const tens = Math.floor(index / 10);
        if (keeperPos >= 0) {
            return { kind: 'stationary', index, role: 'WAREHOUSE_KEEPER', roleNo: tens * KEEPER_POSITIONS.length + keeperPos };
        }
        const before = KEEPER_POSITIONS.filter((p) => p < index % 10).length;
        return { kind: 'stationary', index, role: 'DISPATCHER', roleNo: tens * (10 - KEEPER_POSITIONS.length) + (index % 10) - before };
    }
    return { kind: 'field', index: block * RATIO.field + (pos - RATIO.stationary), role: 'FIELD' };
}

/** Число полевых слотов среди номеров 1…totalVUs: на столько слотов делятся рейсы рабочего среза. */
export function fieldSlotsFor(totalVUs) {
    let slots = 0;
    for (let id = 1; id <= totalVUs; id++) {
        if (roleOf(id).kind === 'field') slots++;
    }
    return slots;
}

/**
 * Доли бизнес-операций (веса, сумма 100) по ролям. Каждая операция — функция-шаг поверх публичного
 * контракта (lib/runtime.js); выбор — взвешенный жребий от генератора с семенем (SEED, ВП, итерация).
 */
export const WEIGHTS = {
    // Диспетчер (UC-1, UC-3, UC-4, UC-6, UC-9, UC-21; FR-24 — только своя организация).
    DISPATCHER: {
        REGISTRY: 30,        // GET /api/requests/registry — реестр с фильтрами и сортировкой (UC-3)
        CARD: 25,            // карточка рейса: GET /api/requests/{id}, /status, /status-history, /operations, /preparation
        CREATE: 8,           // POST /api/requests — создание заявки по шаблону маршрута (UC-1)
        STATUS_CANCEL: 8,    // POST /api/requests/{id}/status DRAFT → CANCELLED по своей заявке (UC-6)
        PREPARATION: 9,      // GET /preparation, GET /staff, PUT /team на заявке подготовки (UC-9)
        FINANCE: 12,         // GET /finance-report по архивному рейсу, каждая 5-я — POST с заменой (UC-21)
        NOTICES: 8,          // GET /api/requests/incident-notices — оповещения об инцидентах
    },
    // Кладовщик (UC-10, UC-11; FR-8).
    WAREHOUSE_KEEPER: {
        REGISTRY: 25,        // реестр активных рейсов
        CARD: 20,            // GET /api/requests/{id}, /status, /preparation
        MANIFEST: 25,        // PUT /api/requests/{id}/manifest на заявке подготовки (UC-11)
        SUPPLIES: 20,        // PUT /api/requests/{id}/supplies — резерв припасов (UC-10)
        STOCK: 10,           // POST /api/requests/{id}/supplies/receipts — приход на склад
    },
    // Полевое устройство (караван-мастер, охранник, медик рейса; UC-14…UC-19).
    FIELD: {
        INCIDENT: 55,        // POST /events kind=INCIDENT (LOW/MEDIUM/HIGH) — не ограничено машиной состояний
        CHECKPOINT: 15,      // POST /events kind=CHECKPOINT — строго следующая точка маршрута
        GATE: 8,             // GET /ncr/tolls/{code} + POST /events kind=GATE — КПП маршрута, один раз
        STAGE: 6,            // POST /events kind=LOADED, затем DEPARTED — рейс READY → EN_ROUTE
        SYNC: 12,            // GET /api/requests/{id}/operations — синхронизация состояния рейса
        DELIVERY: 4,         // POST /delivery (→ DELIVERED) и POST /reception — после всех контрольных точек
    },
};

/** Тяжесть инцидента: HIGH переводит рейс EN_ROUTE → DELAYED (TripOperationsService.record), мастер затем возобновляет. */
export const INCIDENT_SEVERITY = { LOW: 70, MEDIUM: 28, HIGH: 2 };
/** Кто фиксирует инцидент: любой назначенный участник рейса (CREW_ROLES). Медик — если он в команде. */
export const INCIDENT_REPORTER = { GUARD: 50, CARAVAN_MASTER: 40, MEDIC: 10 };
export const INCIDENT_TYPES = ['ATTACK', 'BREAKDOWN', 'CARGO_LOSS', 'INJURY', 'WEATHER', 'OTHER'];

/** Полевой клиент (8.1, п. 5: k6 воспроизводит обмен 150 устройств, сохранение PWA-очереди проверяется в браузере). */
export const FIELD = {
    /** Доля итераций без связи: событие фиксируется в локальной очереди и уходит в следующей итерации со связью. */
    offlineShare: envNum('FIELD_OFFLINE_SHARE', 0.1),
    /** Не более стольких доставок на одно устройство за прогон, чтобы рабочий срез не исчерпался. */
    maxDeliveriesPerDevice: envNum('FIELD_MAX_DELIVERIES', 1),
    /** Пауза между попытками досылки очереди после отказа сервера — как таймер PWA (frontend/src/fieldQueue.ts, 15 с). */
    retryPauseSec: envNum('FIELD_RETRY_PAUSE', 15),
};

/** Операции → блок сценария нагрузочного прогона и требование (5.2.6, шаг 1: тег LOAD-<номер>). */
export const BLOCKS = {
    REGISTRY: 'LOAD-01', CARD: 'LOAD-01', NOTICES: 'LOAD-01',
    CREATE: 'LOAD-02', STATUS_CANCEL: 'LOAD-02', PREPARATION: 'LOAD-02', FINANCE: 'LOAD-02',
    MANIFEST: 'LOAD-02', SUPPLIES: 'LOAD-02', STOCK: 'LOAD-02',
    INCIDENT: 'LOAD-03', CHECKPOINT: 'LOAD-03', GATE: 'LOAD-03', LOADED: 'LOAD-03', DEPARTED: 'LOAD-03',
    STATUS_RESUME: 'LOAD-03', SYNC: 'LOAD-03',
    DELIVERY: 'LOAD-04', RECEPTION: 'LOAD-04',
};

export const BLOCK_REQUIREMENTS = {
    'LOAD-01': 'PF-1, PF-4 — чтение на стационарных терминалах',
    'LOAD-02': 'PF-1, PF-2, PF-4 — изменения на стационарных терминалах',
    'LOAD-03': 'PF-3, RL-3 — полевые события',
    'LOAD-04': 'PF-2 — доставка и приёмка рейса',
    'LOAD-05': 'PF-2, PF-3 — сверка отправленного и принятого',
    'LOAD-06': '5.2.6 «Ресурсы» — наблюдение за состоянием сервера',
    'STRESS-01': 'PF-1, PF-4 — ступени 300 и 400 пользователей',
    'STRESS-02': 'RL-1, RL-3 — одновременная отправка накопленных очередей',
    'STRESS-03': 'PF-1…PF-4, RL-3 — восстановление на 200 пользователях',
};

export const STATIONARY_OPS = [...new Set([...Object.keys(WEIGHTS.DISPATCHER), ...Object.keys(WEIGHTS.WAREHOUSE_KEEPER)])];
export const FIELD_OPS = ['INCIDENT', 'CHECKPOINT', 'GATE', 'LOADED', 'DEPARTED', 'STATUS_RESUME', 'SYNC', 'DELIVERY', 'RECEPTION'];

// ------------------------------------------------------------------ пороги требований

export const THRESHOLDS = {
    errorRate: envNum('MAX_ERROR_RATE', 0.01),          // 5.2.6: неожиданных ошибок < 1 %
    stationaryMaxMs: envNum('MAX_STATIONARY_MS', 1000), // PF-4
    eventDelayMaxMs: envNum('MAX_EVENT_DELAY_MS', 60000), // RL-3
    completionRatio: envNum('MIN_COMPLETION_RATIO', 0.99), // нет растущего отставания
    dailyEvents: envNum('DAILY_EVENTS', 10000),         // PF-3
    activeTrips: envNum('ACTIVE_TRIPS', 500),           // PF-2
    users: 200,                                         // PF-1
    recoveryWindowSec: envDur('RECOVERY_WINDOW', 600, 30), // 5.2.7: восстановление ≤ 10 мин
};

// ------------------------------------------------------------------ данные (scripts data/seed.mjs)

export const DATA = {
    activeTrips: scaled(THRESHOLDS.activeTrips),
    /** Доля рейсов в READY: на них выполняются LOADED и DEPARTED; остальные заранее переведены в EN_ROUTE. */
    readyShare: envNum('READY_SHARE', 0.2),
    /** Первые N рейсов не доставляются: на них опираются очереди STRESS-02 и канарейка аварийной остановки. */
    protectedTrips: scaled(envNum('PROTECTED_TRIPS', 150)),
    prepDrafts: Math.max(2, scaled(envNum('PREP_DRAFTS', 20))),
    /** Учётные записи стационарных ролей — на верхнюю ступень стресса (400 × 1/4 = 100 = 70 + 30). */
    dispatchers: scaled(envNum('DISPATCHER_ACCOUNTS', 70)),
    keepers: scaled(envNum('KEEPER_ACCOUNTS', 30)),
    medicEvery: 10,
    historyDays: envNum('HISTORY_DAYS', 90),
    historyPerDay: scaled(envNum('HISTORY_PER_DAY', 20)),
    cargoMaxCaps: 4999, // < 5000: на шаблоне Goodsprings → New Vegas риск HIGH (60 + 10), медик не обязателен
    supplies: [{ kind: 'WATER', quantity: 2 }, { kind: 'FOOD', quantity: 2 }],
    manifestItems: [
        { name: 'Ящики с консервами', quantity: 10, unit: 'шт', packaging: 'ящик' },
        { name: 'Канистры с водой', quantity: 5, unit: 'шт', packaging: 'канистра' },
    ],
    supplyPrices: { WATER: 5, FOOD: 8, AMMUNITION: 12, REPAIR_KIT: 40, MEDICAL: 25 },
    deliveryFee: { amount: 1500, currency: 'CAPS' },
};

// ------------------------------------------------------------------ ступени и фазы

function pad3(n) {
    return String(n).padStart(3, '0');
}

function plan(segments) {
    // segments: [{ duration, target, label }] → k6 stages и окна с абсолютными границами (секунды от старта сценария).
    const stages = [];
    const windows = [];
    let t = 0;
    for (const s of segments) {
        if (s.duration <= 0) continue;
        stages.push({ duration: `${s.duration}s`, target: s.target });
        windows.push({ label: s.label, from: t, to: t + s.duration, users: s.target, measure: !!s.measure, block: s.block || null });
        t += s.duration;
    }
    return { stages, windows, total: t };
}

/** 5.2.5: ступени 50/100/150/200, на каждой выход, разогрев ≥ 5 мин и измерение ≥ 10 мин (тег stage = S050…). */
export function performancePlan() {
    const steps = envStr('PERF_STEPS', '50,100,150,200').split(',').map((v) => scaled(Number(v.trim())));
    const ramp = envDur('RAMP', 60, 10);
    const warmup = envDur('PERF_WARMUP', 300, 15);
    const measure = envDur('PERF_MEASURE', 600, 30);
    const segments = [];
    for (const users of steps) {
        segments.push({ duration: ramp, target: users, label: 'ramp' });
        segments.push({ duration: warmup, target: users, label: 'warmup' });
        segments.push({ duration: measure, target: users, label: `S${pad3(users)}`, measure: true });
    }
    segments.push({ duration: envDur('RAMP_DOWN', 60, 10), target: 0, label: 'rampdown' });
    return { ...plan(segments), steps, maxUsers: Math.max(...steps) };
}

/** 5.2.6: выход → плато 60 мин (тег stage = PLATEAU) → снижение → наблюдение без нагрузки. */
export function nominalPlan() {
    const users = scaled(ROLES.stationary.users + ROLES.field.users);
    const segments = [
        { duration: envDur('RAMP', 300, 10), target: users, label: 'ramp' },
        { duration: envDur('PLATEAU', 3600, 120), target: users, label: 'PLATEAU', measure: true },
        { duration: envDur('RAMP_DOWN', 300, 10), target: 0, label: 'rampdown' },
        { duration: envDur('OBSERVE', 600, 20), target: 0, label: 'observe' },
    ];
    return { ...plan(segments), maxUsers: users };
}

/**
 * 5.2.7: ступени 300 и 400 по 10 мин (STRESS-01), одновременная отправка 150 накопленных очередей во время
 * ступени 400 (STRESS-02), возврат на 200 и наблюдение восстановления (STRESS-03: окно REC200 — 10 мин на
 * восстановление, затем RECCHK — проверка порогов 5.2.6).
 */
export function stressPlan() {
    const steps = envStr('STRESS_STEPS', '300,400').split(',').map((v) => scaled(Number(v.trim())));
    const ramp = envDur('RAMP', 120, 10);
    const hold = envDur('STRESS_HOLD', 600, 30);
    const recovery = scaled(envNum('STRESS_RECOVERY_USERS', 200));
    const recoveryCheck = envDur('RECOVERY_CHECK', 300, 30);
    const segments = [];
    for (const users of steps) {
        segments.push({ duration: ramp, target: users, label: 'ramp' });
        segments.push({ duration: hold, target: users, label: `S${pad3(users)}`, measure: true, block: 'STRESS-01' });
    }
    segments.push({ duration: envDur('RAMP_DOWN', 60, 10), target: recovery, label: 'ramp' });
    segments.push({ duration: THRESHOLDS.recoveryWindowSec, target: recovery, label: `REC${pad3(recovery)}`, measure: true, block: 'STRESS-03' });
    segments.push({ duration: recoveryCheck, target: recovery, label: 'RECCHK', measure: true, block: 'STRESS-03' });
    segments.push({ duration: envDur('FINAL_RAMP_DOWN', 30, 5), target: 0, label: 'rampdown' });
    const p = plan(segments);
    const top = p.windows.filter((w) => w.block === 'STRESS-01').slice(-1)[0];
    const burst = {
        clients: scaled(envNum('STRESS_QUEUE_CLIENTS', 150)),
        queueSize: Math.min(255, envNum('STRESS_QUEUE_SIZE', 20)),
        /** Размер пакета, которым очередь должна уходить по SAD (один запрос). API пакета не даёт — см. DEFECT в stress.js. */
        batchSize: envNum('STRESS_BATCH_SIZE', 20),
        /** Интервал фиксации событий в накопленной очереди (имитация времени без связи), с. */
        spacingSec: envNum('STRESS_QUEUE_SPACING', 30),
        startSec: top.from + envDur('STRESS_BURST_OFFSET', 300, 10),
        maxDurationSec: envDur('STRESS_BURST_MAX', 600, 60),
    };
    const abort = {
        healthFails: envNum('ABORT_HEALTH_FAILS', 3),
        uncontrolled: envNum('ABORT_UNCONTROLLED', 500),
        errorRate: envNum('ABORT_ERROR_RATE', 0.5),
        canaryEverySec: envDur('CANARY_EVERY', 30, 10),
    };
    return { ...p, steps, recovery, burst, abort, maxUsers: Math.max(...steps) };
}

export const MONITOR = { periodSec: envDur('MONITOR_PERIOD', 10, 5) };

/** Окно плана по секунде от старта сценариев. */
export function windowAt(windows, sec) {
    for (const w of windows) {
        if (sec >= w.from && sec < w.to) return w;
    }
    return { label: 'after', from: windows.length ? windows[windows.length - 1].to : 0, to: Infinity, users: 0, measure: false, block: null };
}

/** Минимум событий за прогон: суточный PF-3 пересчитывается на длительность измеряемого отрезка, если она меньше суток. */
export function minEventsFor(measureSec, fullSec) {
    const fraction = SHORT ? Math.min(1, measureSec / fullSec) : 1;
    return Math.max(1, Math.round(THRESHOLDS.dailyEvents * SCALE * fraction));
}

// ------------------------------------------------------------------ генератор и идентификаторы

/** FNV-1a по частям: стабильный 32-битный хеш для семени генератора и пространства идентификаторов. */
export function hash32(...parts) {
    let h = 0x811c9dc5;
    for (const part of parts) {
        const s = String(part);
        for (let i = 0; i < s.length; i++) {
            h ^= s.charCodeAt(i);
            h = Math.imul(h, 0x01000193);
        }
        h ^= 0x1f;
        h = Math.imul(h, 0x01000193);
    }
    return h >>> 0;
}

/** mulberry32: детерминированный генератор [0, 1). */
export function rng(seed32) {
    let a = seed32 >>> 0;
    return function next() {
        a = (a + 0x6d2b79f5) >>> 0;
        let t = a;
        t = Math.imul(t ^ (t >>> 15), t | 1);
        t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
        return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
    };
}

/** Взвешенный жребий: weights — объект {имя: вес}, r — число [0, 1). */
export function pick(weights, r) {
    const entries = Object.entries(weights).filter(([, w]) => w > 0);
    const total = entries.reduce((sum, [, w]) => sum + w, 0);
    let x = r * total;
    for (const [name, w] of entries) {
        if (x < w) return name;
        x -= w;
    }
    return entries[entries.length - 1][0];
}

export function randInt(r, min, max) {
    return min + Math.floor(r() * (max - min + 1));
}

/** Источник события — тетрада в UUID: полевые ВП, доставка, очереди STRESS-02, канарейка, данные наполнения. */
export const SOURCE = { FIELD: 1, DELIVERY: 2, BURST: 3, CANARY: 4, SEED_ACTIVE: 0xd, SEED_HISTORY: 0xe };
export const SOURCE_NAMES = { 1: 'field', 2: 'delivery', 3: 'burst', 4: 'canary', 13: 'seed', 14: 'history' };

function hex(value, width) {
    return Math.floor(value).toString(16).padStart(width, '0').slice(-width);
}

/** Пространство идентификаторов прогона: 32 бита от (SEED, RUN_TAG). */
export function namespace(seed = SEED, tag = RUN_TAG) {
    return hex(hash32('karavany-load', seed, tag), 8);
}

/**
 * Детерминированный UUID события (версия 8, RFC 9562) из (семя прогона, источник, номер ВП, счётчик итерации, k):
 * ns(32) - vu(16) - 8 src(4) k(8) - a iterHi(12) - iterLo(48). k — номер события в итерации (очередь до 255).
 * У каждого ВП свой непересекающийся диапазон: поле vu уникально, счётчик итерации растёт.
 */
export function eventId(ns, source, vu, iteration, k = 0) {
    const hi = Math.floor(iteration / 2 ** 48);
    const lo = iteration - hi * 2 ** 48;
    return `${ns}-${hex(vu, 4)}-8${hex(source, 1)}${hex(k, 2)}-a${hex(hi, 3)}-${hex(lo, 12)}`;
}

export function decodeEventId(id) {
    const m = /^([0-9a-f]{8})-([0-9a-f]{4})-8([0-9a-f])([0-9a-f]{2})-a([0-9a-f]{3})-([0-9a-f]{12})$/.exec(String(id).toLowerCase());
    if (!m) return null;
    return {
        ns: m[1], vu: parseInt(m[2], 16), source: parseInt(m[3], 16), k: parseInt(m[4], 16),
        iteration: parseInt(m[5], 16) * 2 ** 48 + parseInt(m[6], 16),
    };
}

/** Метка заявок, созданных прогоном (cargoDescription), — по ней завершающий шаг находит их в хранилище. */
export function runMarker(ns = namespace()) {
    return `LT-${ns}`;
}

/** Сводка профиля для протокола (7.4.5–7.4.7: «указать профиль и версию сценария»). */
export function describeProfile() {
    return {
        profileVersion: PROFILE_VERSION, seed: SEED, runTag: RUN_TAG, namespace: namespace(), scale: SCALE, short: SHORT,
        baseUrl: BASE_URL, roles: ROLES, ratio: RATIO, weights: WEIGHTS, incidentSeverity: INCIDENT_SEVERITY,
        incidentReporter: INCIDENT_REPORTER, field: FIELD, thresholds: THRESHOLDS, data: DATA,
    };
}
