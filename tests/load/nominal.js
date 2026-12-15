/**
 * 5.2.6 Load Testing — длительная работа при проектной нагрузке: 200 пользователей (50 стационарных с паузой 5 с,
 * 150 полевых с паузой 30 с), 500 активных рейсов, ≥ 10 000 уникальных событий, история за 90 дней.
 *
 * Требования: PF-1 (200 пользователей на всём 60-минутном плато), PF-2 (500 активных рейсов), PF-3 (10 000
 * событий), PF-4 (отклик стационарных операций ≤ 1 с), RL-3 (доставка событий при связи ≤ 60 с).
 * Профиль: profile.js, версия PROFILE_VERSION (1.0.0).
 *
 * Группы шагов (тег block у метрик ops_* и op_duration):
 *   LOAD-01 — PF-1, PF-4: реестр, карточка рейса, оповещения об инцидентах (диспетчер, кладовщик);
 *   LOAD-02 — PF-1, PF-2, PF-4: создание заявки, смена статуса, подготовка (команда, манифест, припасы), финотчёт;
 *   LOAD-03 — PF-3, RL-3: полевые события LOADED/DEPARTED/CHECKPOINT/GATE/INCIDENT, возобновление, синхронизация;
 *   LOAD-04 — PF-2: доставка и приёмка;
 *   LOAD-05 — PF-2, PF-3: завершающая сверка отправленных и принятых идентификаторов (teardown);
 *   LOAD-06 — ресурсы 5.2.6: монитор GET /api/health (+ data/monitor.mjs для контейнера и JVM).
 *
 * Правило вывода: прогон успешен, если выполнены все пороги таблицы 5.2.6 — пользователи на плато, завершено/
 * предложено ≥ 0,99, все рейсы рабочего среза получили операции, принято и найдено в хранилище ≥ 10 000
 * уникальных событий без потерь и повторного учёта, max отклика каждой стационарной операции ≤ 1 с, max задержки
 * доставки при связи ≤ 60 с, неожиданных ошибок < 1 %; измеряется только фаза PLATEAU. Строка «Ресурсы»
 * закрывается внешним замером (data/monitor.mjs, JFR); отсутствие измерения — «Не завершён».
 *
 * Фазы: выход RAMP → плато PLATEAU (тег stage=PLATEAU) → снижение RAMP_DOWN → наблюдение OBSERVE без нагрузки.
 * Идентификатор события — детерминированный UUID из (SEED, RUN_TAG, номер ВП, счётчик итерации), у каждого ВП
 * свой непересекающийся диапазон; отправленные/подтверждённые/найденные идентификаторы пишутся в журнал
 * (k6 --log-output=file=…), поидентификаторная сверка — node data/reconcile.mjs.
 */
import * as P from './profile.js';
import * as R from './lib/runtime.js';
import { buildSummary, summaryThresholds, TREND_STATS } from './lib/summary.js';

const GRACE = P.ROLES.field.pauseSec + 15;
const PLAN = P.nominalPlan();
const OBSERVE = PLAN.windows[PLAN.windows.length - 1];

function readManifest() {
    try {
        return JSON.parse(open(P.DATA_MANIFEST));
    } catch (e) {
        return null;
    }
}

R.defineData(readManifest);
// Рейсы делятся между 150 полевыми слотами основного сценария.
R.configure({ kind: 'nominal', plan: PLAN, fieldSlots: P.fieldSlotsFor(PLAN.maxUsers) });

const PLATEAU = PLAN.windows.find((w) => w.label === 'PLATEAU');
const MIN_EVENTS = P.minEventsFor(PLATEAU.to - PLATEAU.from, 3600);

const real = {
    'errors_unexpected{stage:PLATEAU}': [`rate<${P.THRESHOLDS.errorRate}`],
    'op_duration{role:stationary,stage:PLATEAU}': [`max<=${P.THRESHOLDS.stationaryMaxMs}`],
    'event_delivery_delay_ms{link:online,stage:PLATEAU}': [`max<=${P.THRESHOLDS.eventDelayMaxMs}`],
    'vus_active_sampled{stage:PLATEAU}': [`min>=${PLAN.maxUsers}`],
    'health_degraded{stage:PLATEAU}': ['count<1'],
    events_accepted_unique: [`count>=${MIN_EVENTS}`],
    reconcile_events_stored: [`count>=${MIN_EVENTS}`],
    reconcile_events_duplicated: ['count<1'],
    reconcile_errors: ['count<1'],
};
// PF-2: в рабочем срезе при старте ≥ ACTIVE_TRIPS × SCALE открытых рейсов, и каждый из них получил операции.
real.trips_open_at_start = [`count>=${P.DATA.activeTrips}`];
real.reconcile_trips_open_untouched = ['count<1'];

export const options = {
    scenarios: {
        // Нагрузка: выход, плато, снижение. Единственный сценарий на это время — номера ВП 1…maxUsers;
        // монитор совмещён с ВП № 1 (lib/runtime.js).
        main: {
            executor: 'ramping-vus', startVUs: 0, stages: PLAN.stages.slice(0, -1), exec: 'main',
            gracefulRampDown: `${GRACE}s`, gracefulStop: `${GRACE}s`,
        },
        // Наблюдение после снятия нагрузки (LOAD-06): стартует после полного завершения main, чтобы не делить номера ВП.
        observer: {
            executor: 'constant-vus', vus: 1, exec: 'monitor', gracefulStop: '15s',
            startTime: `${OBSERVE.from + GRACE + 1}s`, duration: `${Math.max(10, OBSERVE.to - OBSERVE.from - GRACE - 1)}s`,
        },
    },
    thresholds: summaryThresholds(PLAN.windows, real),
    summaryTrendStats: TREND_STATS,
    setupTimeout: '5m',
    teardownTimeout: '15m',
    userAgent: `karavany-load/${P.PROFILE_VERSION}`,
    tags: { test: 'nominal', profile: P.PROFILE_VERSION },
};

export function setup() {
    return R.setupCommon();
}

export function main(data) {
    R.mainIteration(data);
}

export function monitor(data) {
    R.monitorIteration(data);
}

/** LOAD-05: сверка отправленных идентификаторов с хранилищем и состояния рабочего среза. */
export function teardown(data) {
    R.reconcile(data);
}

export function handleSummary(data) {
    return buildSummary('nominal', data, PLAN);
}
