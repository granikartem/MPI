/**
 * Выгрузка результатов в поля протоколов 7.4.5 (производительность), 7.4.6 (нагрузка) и 7.4.7 (стресс)
 * без ручного пересчёта (5.2.5, шаг 5; 5.2.6, шаг 8; 5.2.7, шаг 9).
 *
 * k6 отдаёт в handleSummary только подметрики, на которые объявлены пороги, поэтому summaryThresholds()
 * объявляет «пустые» пороги (count>=0 и т. п.) на все нужные срезы по тегам stage/op/source/code.
 * Файлы: <RESULTS_DIR>/<REVISION>/<вид>-summary.json и <вид>-protocol.md.
 */
import * as P from '../profile.js';

const CODES = ['0', '400', '401', '403', '404', '409', '429', '500', '502', '503', '504'];
const SOURCES = ['field', 'delivery', 'burst', 'canary'];
const CRITERIA = ['PF-4', 'RL-3', 'errors', 'health'];
const TRIP_STATUSES = ['READY', 'EN_ROUTE', 'DELAYED', 'DELIVERED', 'CLOSED', 'CANCELLED', 'DRAFT'];

function add(t, key, rule) {
    t[key] = (t[key] || []).concat([rule]);
}

/** Пороги-объявления подметрик + реальные пороги сценария (real), объединённые по ключу. */
export function summaryThresholds(windows, real) {
    const t = {};
    const labels = [...new Set(windows.filter((w) => w.measure || w.label === 'observe').map((w) => w.label))];
    for (const L of labels) {
        ['ops_offered', 'ops_completed', 'events_accepted_unique', 'events_sent', 'health_degraded',
            'failures_uncontrolled', 'failures_controlled', 'events_rejected'].forEach((m) => add(t, `${m}{stage:${L}}`, 'count>=0'));
        add(t, `http_reqs{stage:${L},scenario:main}`, 'count>=0');
        add(t, `http_reqs{stage:${L},monitor:1}`, 'count>=0');
        add(t, `errors_unexpected{stage:${L}}`, 'rate>=0');
        add(t, `op_duration{role:stationary,stage:${L}}`, 'max>=0');
        add(t, `op_duration{role:field,stage:${L}}`, 'max>=0');
        add(t, `event_delivery_delay_ms{link:online,stage:${L}}`, 'max>=0');
        add(t, `field_queue_depth{stage:${L}}`, 'max>=0');
        add(t, `health_duration{stage:${L}}`, 'max>=0');
        add(t, `vus_active_sampled{stage:${L}}`, 'max>=0');
        add(t, `degradation_at_s{stage:${L},hard:1}`, 'min>=0');
        CODES.forEach((c) => add(t, `errors_unexpected_count{stage:${L},code:${c}}`, 'count>=0'));
        P.STATIONARY_OPS.forEach((op) => add(t, `op_duration{op:${op},role:stationary,stage:${L}}`, 'max>=0'));
    }
    CRITERIA.forEach((c) => add(t, `degradation_at_s{criterion:${c}}`, 'min>=0'));
    CODES.forEach((c) => add(t, `errors_unexpected_count{code:${c}}`, 'count>=0'));
    SOURCES.forEach((s) => {
        add(t, `reconcile_events_stored{source:${s}}`, 'count>=0');
        add(t, `events_accepted_unique{source:${s}}`, 'count>=0');
        add(t, `events_sent{source:${s}}`, 'count>=0');
        add(t, `event_delivery_delay_ms{source:${s}}`, 'max>=0');
    });
    [...P.STATIONARY_OPS, ...P.FIELD_OPS].forEach((op) => {
        add(t, `ops_offered{op:${op}}`, 'count>=0');
        add(t, `ops_completed{op:${op}}`, 'count>=0');
    });
    ['DRAFT', 'CANCELLED'].forEach((s) => add(t, `reconcile_requests{status:${s}}`, 'count>=0'));
    TRIP_STATUSES.forEach((s) => add(t, `reconcile_trip_status{status:${s}}`, 'count>=0'));
    ['reconcile_events_stored', 'reconcile_events_duplicated', 'reconcile_trips_touched', 'reconcile_errors', 'events_sent',
        'trips_open_at_start', 'reconcile_trips_open_untouched',
        'events_accepted_unique', 'events_rejected', 'script_errors', 'stress_canary_lost', 'stress_canary_acked', 'stress_aborted',
        'field_idle_iterations'].forEach((m) => add(t, m, 'count>=0'));
    add(t, 'stage_target_users', 'value>=0');
    add(t, 'burst_flush_duration', 'max>=0');
    for (const [key, rules] of Object.entries(real || {})) {
        t[key] = (t[key] || []).concat(rules);
    }
    return t;
}

export const TREND_STATS = ['avg', 'min', 'med', 'max', 'p(95)', 'p(99)', 'count'];

// ------------------------------------------------------------------ вычисления

function metricsReader(data) {
    const values = (key) => (data.metrics[key] ? data.metrics[key].values : null);
    return {
        values,
        count: (key) => { const v = values(key); return v && typeof v.count === 'number' ? v.count : 0; },
        stat: (key, stat) => { const v = values(key); return v && typeof v[stat] === 'number' && (v.count === undefined || v.count > 0) ? v[stat] : null; },
        rate: (key) => { const v = values(key); return v && (v.passes + v.fails) > 0 ? v.rate : null; },
        passes: (key) => { const v = values(key); return v ? (v.passes || 0) : 0; },
        total: (key) => { const v = values(key); return v ? (v.passes || 0) + (v.fails || 0) : 0; },
    };
}

const r2 = (x) => (x === null || x === undefined || !Number.isFinite(x) ? null : Math.round(x * 100) / 100);
const ms = (x) => (x === null ? '—' : `${Math.round(x)}`);
const show = (x, suffix = '') => (x === null || x === undefined ? '—' : `${x}${suffix}`);

function windowsWithTime(windows, t0) {
    return windows.map((w) => Object.assign({}, w, {
        fromIso: t0 ? new Date(t0 + w.from * 1000).toISOString() : null,
        toIso: t0 ? new Date(t0 + w.to * 1000).toISOString() : null,
    }));
}

function stageStats(m, w) {
    const L = w.label;
    const dur = w.to - w.from;
    const offered = m.count(`ops_offered{stage:${L}}`);
    const completed = m.count(`ops_completed{stage:${L}}`);
    const codes = {};
    CODES.forEach((c) => { const n = m.count(`errors_unexpected_count{stage:${L},code:${c}}`); if (n) codes[c] = n; });
    return {
        label: L, users: w.users, durationSec: dur,
        offeredPerSec: r2(offered / dur), completedPerSec: r2(completed / dur), offered, completed,
        backlog: offered - completed, completionRatio: offered ? r2(completed / offered) : null,
        eventsPerSec: r2(m.count(`events_accepted_unique{stage:${L}}`) / dur),
        eventsAccepted: m.count(`events_accepted_unique{stage:${L}}`),
        // Без запросов монитора (health и канарейка — не часть профиля).
        requestsPerSec: r2(Math.max(0, m.count(`http_reqs{stage:${L},scenario:main}`) - m.count(`http_reqs{stage:${L},monitor:1}`)) / dur),
        errorPct: m.rate(`errors_unexpected{stage:${L}}`) === null ? null : r2(m.rate(`errors_unexpected{stage:${L}}`) * 100),
        errors: m.passes(`errors_unexpected{stage:${L}}`), requests: m.total(`errors_unexpected{stage:${L}}`),
        stationaryMaxMs: r2(m.stat(`op_duration{role:stationary,stage:${L}}`, 'max')),
        stationaryP95Ms: r2(m.stat(`op_duration{role:stationary,stage:${L}}`, 'p(95)')),
        stationaryMedMs: r2(m.stat(`op_duration{role:stationary,stage:${L}}`, 'med')),
        eventDelayMaxMs: r2(m.stat(`event_delivery_delay_ms{link:online,stage:${L}}`, 'max')),
        queueDepthMax: r2(m.stat(`field_queue_depth{stage:${L}}`, 'max')),
        healthDegraded: m.count(`health_degraded{stage:${L}}`),
        healthMaxMs: r2(m.stat(`health_duration{stage:${L}}`, 'max')),
        usersSampledMax: m.stat(`vus_active_sampled{stage:${L}}`, 'max'),
        usersSampledMin: m.stat(`vus_active_sampled{stage:${L}}`, 'min'),
        uncontrolled: m.count(`failures_uncontrolled{stage:${L}}`), controlled: m.count(`failures_controlled{stage:${L}}`),
        codes,
    };
}

function stageVerdict(s) {
    const th = P.THRESHOLDS;
    const reasons = [];
    if (s.errorPct === null || s.errorPct >= th.errorRate * 100) reasons.push(`ошибки ${show(s.errorPct, ' %')}`);
    if (s.stationaryMaxMs === null || s.stationaryMaxMs > th.stationaryMaxMs) reasons.push(`отклик max ${ms(s.stationaryMaxMs)} мс`);
    if (s.eventDelayMaxMs === null || s.eventDelayMaxMs > th.eventDelayMaxMs) reasons.push(`доставка max ${ms(s.eventDelayMaxMs)} мс`);
    if (s.completionRatio === null || s.completionRatio < th.completionRatio) reasons.push(`завершено/предложено ${show(s.completionRatio)}`);
    return { ok: reasons.length === 0, reasons };
}

function firstDegradation(m, windows) {
    const byCriterion = {};
    let first = null;
    for (const c of CRITERIA) {
        const at = m.stat(`degradation_at_s{criterion:${c}}`, 'min');
        if (at === null) continue;
        const w = P.windowAt(windows, at);
        byCriterion[c] = { atSec: r2(at), window: w.label, users: w.users };
        if (!first || at < first.atSec) first = { criterion: c, atSec: r2(at), window: w.label, users: w.users };
    }
    return { first, byCriterion };
}

function reconciliation(m, sources) {
    const rows = {};
    let lost = 0;
    for (const s of sources) {
        const sent = m.count(`events_sent{source:${s}}`);
        const accepted = m.count(`events_accepted_unique{source:${s}}`);
        const stored = m.count(`reconcile_events_stored{source:${s}}`);
        rows[s] = { sent, accepted, stored, lost: Math.max(0, accepted - stored), storedWithoutAck: Math.max(0, stored - accepted) };
        lost += rows[s].lost;
    }
    return {
        bySource: rows, lost, duplicated: m.count('reconcile_events_duplicated'), reconcileErrors: m.count('reconcile_errors'),
        tripsTouched: m.count('reconcile_trips_touched'), tripsOpenAtStart: m.count('trips_open_at_start'),
        tripsOpenUntouched: m.count('reconcile_trips_open_untouched'),
        tripStatus: Object.fromEntries(TRIP_STATUSES.map((s) => [s, m.count(`reconcile_trip_status{status:${s}}`)])),
        requests: { created: m.count('ops_completed{op:CREATE}'), cancelled: m.count('ops_completed{op:STATUS_CANCEL}'),
            storedDraft: m.count('reconcile_requests{status:DRAFT}'), storedCancelled: m.count('reconcile_requests{status:CANCELLED}') },
        deliveries: { completed: m.count('ops_completed{op:DELIVERY}'), stored: m.count('reconcile_events_stored{source:delivery}') },
    };
}

function failedThresholds(data) {
    const failed = [];
    for (const [key, metric] of Object.entries(data.metrics)) {
        for (const [rule, res] of Object.entries(metric.thresholds || {})) {
            if (!res.ok) failed.push(`${key}: ${rule}`);
        }
    }
    return failed;
}

// ------------------------------------------------------------------ протоколы

function performanceProtocol(m, windows) {
    const rows = windows.filter((w) => w.measure).map((w) => {
        const s = stageStats(m, w);
        return Object.assign(s, { verdict: stageVerdict(s) });
    });
    let stable = null;
    let prev = null;
    for (const s of rows) {
        s.grows = prev === null || (s.completedPerSec !== null && prev.completedPerSec !== null && s.completedPerSec > prev.completedPerSec);
        if (s.verdict.ok && s.grows) stable = s;
        prev = s;
    }
    const top = rows[rows.length - 1];
    const conclusion = {
        largestStableStage: stable ? stable.users : null,
        limitReached: !(stable && top && stable.label === top.label),
        throughput: stable ? { opsPerSec: stable.completedPerSec, eventsPerSec: stable.eventsPerSec, requestsPerSec: stable.requestsPerSec } : null,
        text: !stable ? 'Ни одна ступень не устойчива: предел ниже первой ступени'
            : (stable.label === top.label ? `Предел не достигнут; нижняя подтверждённая граница — ${stable.users} пользователей`
                : `Наибольшая устойчивая ступень — ${stable.users} пользователей; ограничивающий ресурс — по столбцу «Ресурсы» и data/monitor.mjs`),
    };
    const md = ['| Пользователи | Предложено, операций/с | Успешно завершено, операций/с | Принято событий/с | Ошибки, % | Отклик max / p95 | Ресурсы и очередь | Вердикт / доказательство |',
        '| --- | --- | --- | --- | --- | --- | --- | --- |'];
    rows.forEach((s) => md.push(`| ${s.users} | ${show(s.offeredPerSec)} | ${show(s.completedPerSec)} | ${show(s.eventsPerSec)} | ${show(s.errorPct)} | ${ms(s.stationaryMaxMs)} / ${ms(s.stationaryP95Ms)} мс | очередь клиента max ${show(s.queueDepthMax)}; отставание ${s.backlog}; health≠ok ${s.healthDegraded}; CPU/память — monitor.mjs | ${s.verdict.ok ? 'Пройдено' : 'Не пройдено: ' + s.verdict.reasons.join('; ')}; запросов/с ${show(s.requestsPerSec)} |`));
    md.push('', `Вывод: ${conclusion.text}.` + (conclusion.throughput ? ` Пропускная способность при данном профиле: ${conclusion.throughput.opsPerSec} операций/с, ${conclusion.throughput.eventsPerSec} событий/с, ${conclusion.throughput.requestsPerSec} запросов/с.` : ''));
    return { rows, conclusion, markdown: md.join('\n') };
}

function nominalProtocol(m, windows, setup) {
    const plateau = windows.find((w) => w.label === 'PLATEAU');
    const s = stageStats(m, plateau);
    const th = P.THRESHOLDS;
    const target = P.scaled(th.users);
    const trips = P.DATA.activeTrips;
    const minEvents = P.minEventsFor(plateau.to - plateau.from, 3600);
    const rec = reconciliation(m, ['field', 'delivery']);
    const accepted = rec.bySource.field.accepted + rec.bySource.delivery.accepted;
    const stored = rec.bySource.field.stored + rec.bySource.delivery.stored;
    const sent = rec.bySource.field.sent + rec.bySource.delivery.sent;
    const ops = P.STATIONARY_OPS.map((op) => ({
        op, max: r2(m.stat(`op_duration{op:${op},role:stationary,stage:PLATEAU}`, 'max')),
        p95: r2(m.stat(`op_duration{op:${op},role:stationary,stage:PLATEAU}`, 'p(95)')),
        med: r2(m.stat(`op_duration{op:${op},role:stationary,stage:PLATEAU}`, 'med')),
    })).filter((o) => o.max !== null);
    const good = (b) => (b ? 'хорошо' : 'плохо');
    const rows = [
        ['Пользователи', `${target} на всём ${Math.round((plateau.to - plateau.from) / 60)}-минутном плато`,
            `${show(s.usersSampledMin)}…${show(s.usersSampledMax)} активных ВП (выборка монитора), плато ${plateau.to - plateau.from} с`,
            good(s.usersSampledMin !== null && s.usersSampledMin >= target)],
        ['Пропускная способность', 'Профиль выполнен, нет растущего отставания',
            `предложено ${show(s.offeredPerSec)} / завершено ${show(s.completedPerSec)} операций/с; остаток ${s.backlog}; очередь клиента max ${show(s.queueDepthMax)}`,
            good(s.completionRatio !== null && s.completionRatio >= th.completionRatio)],
        ['Суточный объём', `${trips} активных рейсов; ≥ ${minEvents} уникальных событий`,
            `открыто при старте ${rec.tripsOpenAtStart}, с событиями ${rec.tripsTouched}, без операций ${rec.tripsOpenUntouched}; отправлено ${sent} / принято ${accepted} / в хранилище ${stored} / потеряно ${rec.lost} / повторно учтено ${rec.duplicated}`,
            good(rec.tripsOpenAtStart >= trips && rec.tripsOpenUntouched === 0 && stored >= minEvents && rec.lost === 0 && rec.duplicated === 0)],
        ['Отклик', 'max ≤ 1 с по каждой стационарной операции',
            ops.map((o) => `${o.op}: HTTP max ${ms(o.max)} / p95 ${ms(o.p95)} / медиана ${ms(o.med)} мс`).join('; ') + '; полный отклик интерфейса — браузерный замер',
            good(ops.length > 0 && ops.every((o) => o.max <= th.stationaryMaxMs))],
        ['Доставка событий', 'max ≤ 60 с при связи', `${ms(s.eventDelayMaxMs)} мс`,
            good(s.eventDelayMaxMs !== null && s.eventDelayMaxMs <= th.eventDelayMaxMs)],
        ['Неожиданные ошибки', '< 1%; нет потерь/порчи данных',
            `${s.errors}/${s.requests}; ${show(s.errorPct)} %; сверка: потеряно ${rec.lost}, дубликатов ${rec.duplicated}, ошибок сверки ${rec.reconcileErrors}`,
            good(s.errorPct !== null && s.errorPct < th.errorRate * 100 && rec.lost === 0 && rec.duplicated === 0 && rec.reconcileErrors === 0)],
        ['Ресурсы', 'Нет OOM/исчерпания пулов; очередь пуста и память в пороге через 10 мин',
            `health≠ok на плато ${s.healthDegraded}, при наблюдении ${m.count('health_degraded{stage:observe}')}; неуправляемых отказов ${s.uncontrolled}; пулы и память — data/monitor.mjs, JFR`,
            'Не завершён (нужен внешний замер)'],
    ];
    const md = ['| Метрика | Критерий из 5.2.6 | Фактическое значение | Оценка | Доказательство / дефект |', '| --- | --- | --- | --- | --- |'];
    rows.forEach((r) => md.push(`| ${r[0]} | ${r[1]} | ${r[2]} | ${r[3]} | ${'nominal-summary.json'} |`));
    return { plateau: s, reconciliation: rec, operations: ops, minEvents, rows, markdown: md.join('\n') };
}

function stressProtocol(m, windows, plan) {
    const loadWindows = windows.filter((w) => w.block === 'STRESS-01');
    const stages = loadWindows.map((w) => { const s = stageStats(m, w); return Object.assign(s, { verdict: stageVerdict(s) }); });
    const degradation = firstDegradation(m, windows);
    const firstStageFail = stages.find((s) => !s.verdict.ok) || null;
    const rec = reconciliation(m, ['field', 'delivery', 'burst']);
    const burst = rec.bySource.burst;
    const expected = plan.burst.clients * plan.burst.queueSize;
    const recWindow = windows.find((w) => w.block === 'STRESS-03' && w.label !== 'RECCHK');
    const check = windows.find((w) => w.label === 'RECCHK');
    const lastHard = recWindow ? m.stat(`degradation_at_s{stage:${recWindow.label},hard:1}`, 'max') : null;
    const recoverySec = recWindow ? (lastHard === null ? 0 : r2(lastHard - recWindow.from)) : null;
    const checkStats = check ? stageStats(m, check) : null;
    const checkVerdict = checkStats ? stageVerdict(Object.assign({}, checkStats, { completionRatio: checkStats.completionRatio === null ? 1 : checkStats.completionRatio })) : null;
    const aborted = m.count('stress_aborted');
    const reached = m.stat('stage_target_users', 'value');
    const recovered = checkVerdict !== null && checkVerdict.ok && recoverySec !== null && recoverySec <= P.THRESHOLDS.recoveryWindowSec && m.count(`degradation_at_s{stage:RECCHK,hard:1}`) === 0;
    const codesText = (s) => Object.entries(s.codes).map(([c, n]) => `${c}×${n}`).join(', ') || 'нет';
    const md = ['| Сценарий | Нагрузка и длительность | Ожидаемое поведение | Фактический результат | Статус / доказательство |', '| --- | --- | --- | --- | --- |'];
    md.push(`| STRESS-01 | ${stages.map((s) => `${s.users} польз. × ${Math.round(s.durationSec / 60)} мин`).join(', ')} | Предел зафиксирован; данные не повреждены, отказы понятны | ${stages.map((s) => `${s.label}: ${show(s.completedPerSec)} оп/с из ${show(s.offeredPerSec)}, ошибки ${show(s.errorPct)} %, max ${ms(s.stationaryMaxMs)} мс, коды ${codesText(s)}, неуправляемых ${s.uncontrolled}`).join('; ')}; первая деградация: ${degradation.first ? `${degradation.first.criterion} на ${degradation.first.window} (${degradation.first.users} польз., ${degradation.first.atSec} с)` : 'нет'}${aborted ? `; аварийная остановка на ступени ${show(reached)} польз.` : ''} | ${m.count('failures_uncontrolled') === 0 && m.count('stress_canary_lost') === 0 ? 'Пройдено' : 'Не пройдено'}; stress-summary.json |`);
    md.push(`| STRESS-02 | ${plan.burst.clients} очередей × ${plan.burst.queueSize} событий | Нет потерь подтверждённых событий и повторного эффекта | отправлено ${burst.sent} из ${expected}, подтверждено ${burst.accepted}, в хранилище ${burst.stored}, потеряно ${burst.lost}, дубликатов ${rec.duplicated}; время досылки max ${ms(m.stat('burst_flush_duration', 'max'))} мс | ${burst.sent === expected && burst.lost === 0 && rec.duplicated === 0 ? 'Пройдено' : 'Не пройдено'}; журнал events.log → data/reconcile.mjs |`);
    md.push(`| STRESS-03 | Снижение до ${plan.recovery} пользователей | Штатные пороги восстановлены за ≤ 10 мин без перезапуска | время восстановления ${show(recoverySec, ' с')}; после: ошибки ${checkStats ? show(checkStats.errorPct, ' %') : '—'}, max ${checkStats ? ms(checkStats.stationaryMaxMs) : '—'} мс, доставка max ${checkStats ? ms(checkStats.eventDelayMaxMs) : '—'} мс | ${recovered ? 'Пройдено' : 'Не пройдено'}; stress-summary.json |`);
    const capacity = firstStageFail ? `деградация на ступени ${firstStageFail.users} (${firstStageFail.verdict.reasons.join('; ')})` : 'деградации на ступенях стресса нет';
    md.push('', `Вывод: граница мощности — ${capacity}; восстановление — ${recovered ? 'успешно' : 'не подтверждено'}.`);
    return { stages, degradation, firstStageFail, burst: { expected, ...burst, duplicated: rec.duplicated }, reconciliation: rec,
        recovery: { recoverySec, recovered, check: checkStats, checkVerdict }, aborted, reachedUsers: reached, markdown: md.join('\n') };
}

// ------------------------------------------------------------------ handleSummary

export function buildSummary(kind, data, plan) {
    const m = metricsReader(data);
    const setup = data.setup_data || null;
    const t0 = setup ? setup.t0 : null;
    const windows = windowsWithTime(plan.windows, t0);
    let protocol;
    if (kind === 'performance') protocol = performanceProtocol(m, windows);
    else if (kind === 'nominal') protocol = nominalProtocol(m, windows, setup);
    else protocol = stressProtocol(m, windows, plan);
    const failed = failedThresholds(data);
    const report = {
        kind, revision: P.REVISION, generatedAt: new Date().toISOString(), testRunDurationMs: data.state ? data.state.testRunDurationMs : null,
        profile: setup ? setup.profile : P.describeProfile(), data: setup ? setup.data : null, windows,
        degradation: firstDegradation(m, windows), protocol: Object.assign({}, protocol, { markdown: undefined }),
        thresholdsFailed: failed, metrics: data.metrics,
    };
    const header = [`# ${kind}: протокол ${{ performance: '7.4.5', nominal: '7.4.6', stress: '7.4.7' }[kind]}`, '',
        `Ревизия ${P.REVISION}; профиль ${P.PROFILE_VERSION}; seed ${P.SEED}; RUN_TAG ${P.RUN_TAG}; пространство событий ${P.namespace()}; SCALE ${P.SCALE}${P.SHORT ? '; сокращённый режим' : ''}.`,
        setup && setup.data ? `Данные: ${setup.data.dataTag}, рейсов ${setup.data.counts.activeTrips} активных / ${setup.data.counts.historyTrips} исторических, подготовка ${setup.data.counts.prepDrafts}; seed наполнения ${setup.data.seed}.` : 'Данные: манифест не загружен.',
        `Окна: ${windows.map((w) => `${w.label} ${w.from}–${w.to} с (${w.users})`).join(', ')}.`, ''];
    const md = header.concat([protocol.markdown, '', failed.length ? `Нарушенные пороги: ${failed.join('; ')}` : 'Все пороги сценария выполнены.']).join('\n');
    const dir = `${P.RESULTS_DIR}/${P.REVISION}`;
    const out = {};
    out[`${dir}/${kind}-summary.json`] = JSON.stringify(report, null, 2);
    out[`${dir}/${kind}-protocol.md`] = md;
    out.stdout = `${md}\n\nРезультаты: ${dir}/${kind}-summary.json, ${dir}/${kind}-protocol.md\n`;
    return out;
}
