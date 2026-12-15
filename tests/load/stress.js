/**
 * 5.2.7 Stress Testing — граница устойчивой нагрузки, управляемая деградация и восстановление.
 *
 * Профиль 5.2.6 (profile.js, версия PROFILE_VERSION 1.0.0) наследуется целиком: роли, доли, паузы, семя и размеры
 * пакетов; переопределены только ступени нагрузки (stressPlan).
 *
 * Блоки:
 *   STRESS-01 — PF-1, PF-4: ступени 300 и 400 пользователей по STRESS_HOLD (10 мин), метки S300/S400; для каждого
 *               порога фиксируется первая ступень и момент нарушения (degradation_at_s{criterion}: PF-4, RL-3,
 *               errors, health); каждый отказ проверяется на управляемость: код из ALLOWED_FAIL_CODES, непустое
 *               сообщение, в пределах REQUEST_TIMEOUT, иначе failures_uncontrolled;
 *   STRESS-02 — RL-1, RL-3: одновременная отправка STRESS_QUEUE_CLIENTS (150) накопленных очередей по
 *               STRESS_QUEUE_SIZE событий во время ступени 400 (через STRESS_BURST_OFFSET от её начала): полевые
 *               устройства со слотом < 150 в один момент «восстанавливают связь» и досылают очередь (тег
 *               block=STRESS-02, source=burst); отправленное, подтверждённое и найденное считается по eventId;
 *   STRESS-03 — PF-1…PF-4, RL-3: возврат на 200 пользователей без перезапуска; окно REC200 (10 мин) — на
 *               восстановление, RECCHK — проверка порогов 5.2.6; время восстановления = последний жёсткий выход за
 *               порог в REC200 минус начало окна.
 *
 * Аварийная остановка (заранее заданное условие): монитор прекращает прогон exec.test.abort(), если подтверждённое
 * событие-канарейка не читается из хранилища (потеря подтверждённых записей), если GET /api/health не «ok»
 * ABORT_HEALTH_FAILS раз подряд (исчерпание пула или памяти, отказ БД); пороги с abortOnFail — при
 * ABORT_UNCONTROLLED неуправляемых отказов или доле ошибок ≥ ABORT_ERROR_RATE. Достигнутая ступень сохраняется
 * в stress_aborted{stage} и stage_target_users.
 *
 * Правило вывода: граница мощности — первая ступень, на которой нарушен хотя бы один порог 5.2.6 (ошибки ≥ 1 %,
 * отклик > 1 с, доставка > 60 с, завершено/предложено < 0,99), вместе с пользователями и операциями/с; превышение
 * 1 с само по себе не провал. Стресс пройден, если нет неуправляемых отказов, потерь и дубликатов подтверждённых
 * событий, а после снижения до 200 пороги восстановлены за ≤ 10 мин.
 *
 * DEFECT (STRESS-02): SAD.md:316 требует, чтобы очередь полевого клиента уходила одним запросом и записывалась
 * одной операцией; в API нет пакетного приёма (TripOperationsController: POST /api/requests/{id}/events принимает
 * один EventInput), поэтому пакет STRESS_BATCH_SIZE эмулируется последовательной отправкой.
 */
import * as P from './profile.js';
import * as R from './lib/runtime.js';
import { buildSummary, summaryThresholds, TREND_STATS } from './lib/summary.js';

const GRACE = P.ROLES.field.pauseSec + 15;
const PLAN = P.stressPlan();

function readManifest() {
    try {
        return JSON.parse(open(P.DATA_MANIFEST));
    } catch (e) {
        return null;
    }
}

R.defineData(readManifest);
// Рейсы делятся между полевыми слотами верхней ступени. Клиенты STRESS-02 —
// полевые устройства со слотом < STRESS_QUEUE_CLIENTS: их рейсы с номером слота защищены от доставки.
R.configure({ kind: 'stress', plan: PLAN, fieldSlots: P.fieldSlotsFor(PLAN.maxUsers) });

const EXPECTED_BURST = PLAN.burst.clients * PLAN.burst.queueSize;

export const options = {
    scenarios: {
        // Единственный сценарий на время нагрузки: номера ВП 1…maxUsers; монитор совмещён с ВП № 1 (lib/runtime.js).
        main: {
            executor: 'ramping-vus', startVUs: 0, stages: PLAN.stages, exec: 'main',
            gracefulRampDown: `${GRACE}s`, gracefulStop: `${GRACE}s`,
        },
    },
    thresholds: summaryThresholds(PLAN.windows, {
        failures_uncontrolled: ['count<1', { threshold: `count<${PLAN.abort.uncontrolled}`, abortOnFail: true, delayAbortEval: '1m' }],
        errors_unexpected: [{ threshold: `rate<${PLAN.abort.errorRate}`, abortOnFail: true, delayAbortEval: '2m' }],
        stress_canary_lost: ['count<1'],
        reconcile_events_duplicated: ['count<1'],
        'events_sent{source:burst}': [`count>=${EXPECTED_BURST}`],
        'errors_unexpected{stage:RECCHK}': [`rate<${P.THRESHOLDS.errorRate}`],
        'op_duration{role:stationary,stage:RECCHK}': [`max<=${P.THRESHOLDS.stationaryMaxMs}`],
        'event_delivery_delay_ms{link:online,stage:RECCHK}': [`max<=${P.THRESHOLDS.eventDelayMaxMs}`],
    }),
    summaryTrendStats: TREND_STATS,
    setupTimeout: '5m',
    teardownTimeout: '15m',
    userAgent: `karavany-load/${P.PROFILE_VERSION}`,
    tags: { test: 'stress', profile: P.PROFILE_VERSION },
};

export function setup() {
    return R.setupCommon();
}

export function main(data) {
    R.mainIteration(data);
}

/** 5.2.7, шаг 8: сверка по журналу отправки — ровно один эффект на подтверждённое событие. */
export function teardown(data) {
    R.reconcile(data);
}

export function handleSummary(data) {
    return buildSummary('stress', data, PLAN);
}
