/**
 * 5.2.5 Performance Testing — пропускная способность ИС «Караваны» по ступеням 50/100/150/200 пользователей.
 *
 * Требования: PF-1 (верхняя ступень 200 = предел PF-1), PF-2, PF-3 (пропускная способность в операциях/с и
 * событиях/с), PF-4 (отклик стационарных операций ≤ 1 с), RL-3 (доставка событий при связи ≤ 60 с).
 * Профиль: profile.js, версия PROFILE_VERSION (1.0.0); роли, доли, паузы и семя общие с nominal.js и stress.js.
 *
 * Правило вывода: наибольшая устойчивая ступень — последняя, где завершённые операции растут вместе с
 * предложенными (завершено/предложено ≥ 0,99 и завершено/с выше предыдущей ступени), доля неожиданных
 * ошибок < 1 %, максимальный отклик стационарных операций ≤ 1 с и задержка доставки событий при связи ≤ 60 с;
 * при недостигнутом пределе фиксируется нижняя подтверждённая граница (верхняя ступень).
 *
 * Ступени (options.stages): на каждой выход RAMP, разогрев PERF_WARMUP ≥ 5 мин (тег stage=warmup, в расчёт не
 * входит) и измерение PERF_MEASURE ≥ 10 мин (тег stage=S050/S100/S150/S200). Столбцы протокола 7.4.5 считаются
 * в handleSummary (lib/summary.js) из счётчиков ops_offered, ops_completed, events_accepted_unique, http_reqs,
 * errors_unexpected и трендов op_duration, event_delivery_delay_ms; ресурсы — data/monitor.mjs по тем же окнам.
 *
 * Запуск (README.md): docker run … grafana/k6 run performance.js; переменные BASE_URL, SEED, RUN_TAG, SCALE,
 * PERF_STEPS, RAMP, PERF_WARMUP, PERF_MEASURE, DATA_MANIFEST, REVISION, SHORT=1 — сокращённый режим.
 */
import * as P from './profile.js';
import * as R from './lib/runtime.js';
import { buildSummary, summaryThresholds, TREND_STATS } from './lib/summary.js';

const GRACE = P.ROLES.field.pauseSec + 15;
const PLAN = P.performancePlan();

function readManifest() {
    try {
        return JSON.parse(open(P.DATA_MANIFEST));
    } catch (e) {
        return null;
    }
}

R.defineData(readManifest);
// Рейсы делятся между полевыми слотами основного сценария.
R.configure({ kind: 'performance', plan: PLAN, fieldSlots: P.fieldSlotsFor(PLAN.maxUsers) });

const TOP = `S${String(PLAN.maxUsers).padStart(3, '0')}`;

export const options = {
    scenarios: {
        // Единственный сценарий на время нагрузки: номера ВП 1…maxUsers; монитор совмещён с ВП № 1 (lib/runtime.js).
        main: {
            executor: 'ramping-vus', startVUs: 0, stages: PLAN.stages, exec: 'main',
            gracefulRampDown: `${GRACE}s`, gracefulStop: `${GRACE}s`,
        },
    },
    thresholds: summaryThresholds(PLAN.windows, {
        // Критерий успеха 5.2.5 — на измеряемой ступени 200 пользователей.
        [`errors_unexpected{stage:${TOP}}`]: [`rate<${P.THRESHOLDS.errorRate}`],
        [`op_duration{role:stationary,stage:${TOP}}`]: [`max<=${P.THRESHOLDS.stationaryMaxMs}`],
        [`event_delivery_delay_ms{link:online,stage:${TOP}}`]: [`max<=${P.THRESHOLDS.eventDelayMaxMs}`],
        reconcile_events_duplicated: ['count<1'],
    }),
    summaryTrendStats: TREND_STATS,
    setupTimeout: '5m',
    teardownTimeout: '15m',
    userAgent: `karavany-load/${P.PROFILE_VERSION}`,
    tags: { test: 'performance', profile: P.PROFILE_VERSION },
};

export function setup() {
    return R.setupCommon();
}

export function main(data) {
    R.mainIteration(data);
}

/** Сверка принятых событий по идентификаторам (уникальные eventId прогона в хранилище). */
export function teardown(data) {
    R.reconcile(data);
}

export function handleSummary(data) {
    return buildSummary('performance', data, PLAN);
}
