// =====================================================================================================
// ИС «Караваны» — тестирование базы данных MongoDB 7 (TestPlan 5.2.1, шаг 8; протокол 7.4.1).
//
// Запуск (БД приложения после его старта: при старте создаются индексы, в т. ч. TTL журнала аудита):
//   mongosh "$TEST_MONGO_URI" --quiet --file tests/db/mongodb.js
// Автоматический запуск — DatabaseScriptsTest (Testcontainers, MongoDB после старта приложения).
//
// Вход: классы документных коллекций backend/src/main/java/com/karavany — AuditEvent (@Document
// "audit_event") и RiskAssessment (@Document "risk_assessment"); других @Document в коде нет (DB-59).
// Ожидаемый состав полей и индексов — даталогическая модель SAD (DB_Datalogical_ImplementationView).
//
// Каждый кейс объявлен строкой «// CASE DB-NN | требование | что | Ожидается: …» и печатает ровно одну
// строку: DB-NN|PASS|требование|что|подробности  или  DB-NN|FAIL|требование|что|[DEFECT: …; ]причины.
// Проверки, которым продукт сейчас не соответствует по спецификации, помечены комментарием DEFECT.
// Данные: документы помечены идентификатором прогона RUN и удаляются в finally; тестовая TTL-коллекция
// удаляется; коллекции приложения, созданные самим сценарием (их не было до прогона), удаляются, если пусты.
// DB-04 ждёт срабатывания TTL-монитора MongoDB (раз в 60 с): окно наблюдения до 150 с, опрос раз в 2 с.
// =====================================================================================================

const RUN = new ObjectId().toHexString();
const DAY = 86400;
const MIN_TTL = 92 * DAY;              // RL-5: не менее 3 месяцев; SAD: expireAfterSeconds 7 948 800 (92 сут)
const WINDOW_MS = 150 * 1000;          // окно наблюдения TTL
const POLL_MS = 2000;
const APP_COLLECTIONS = ['audit_event', 'risk_assessment'];
const preexisting = db.getCollectionNames();
const created = { audit: [], risk: [] };   // _id документов, вставленных сценарием

const ok = (text) => ({ ok: true, text });
const fail = (text) => ({ ok: false, text });
const expect = (cond, label, actual) => (cond ? ok(label) : fail(`${label}: фактически ${actual}`));

function report(id, req, what, res, defect) {
    const fails = res.filter((r) => !r.ok).map((r) => r.text);
    const oks = res.filter((r) => r.ok).map((r) => r.text);
    if (res.length === 0) fails.push('не выполнено ни одной проверки');
    if (fails.length === 0) {
        print(`${id}|PASS|${req}|${what}|проверок ${res.length}: ${oks.join('; ')}`);
    } else {
        print(`${id}|FAIL|${req}|${what}|${defect ? 'DEFECT: ' + defect + '; ' : ''}${fails.join('; ')}`);
    }
}

// body(res) наполняет res; возвращает текст дефекта, если провалилась проверка с пометкой DEFECT.
function runCase(id, req, what, body) {
    const res = [];
    let defect = null;
    try {
        defect = body(res) || null;
    } catch (e) {
        res.push(fail('непредвиденная ошибка: ' + (e && e.message ? e.message : e)));
    }
    report(id, req, what, res, res.some((r) => !r.ok) ? defect : null);
}

function indexesOf(name) {
    if (!db.getCollectionNames().includes(name)) return [];
    return db.getCollection(name).getIndexes();
}

const keyOf = (idx) => Object.entries(idx.key).map(([k, v]) => `${k}:${Number(v)}`).join(',');

// BSON-типы полей документов: [{_id, types: {поле: тип}}].
function bsonTypes(coll, filter) {
    return coll.aggregate([
        { $match: filter },
        { $limit: 1000 },
        { $project: { types: { $arrayToObject: { $map: { input: { $objectToArray: '$$ROOT' }, as: 'f',
            in: { k: '$$f.k', v: { $type: '$$f.v' } } } } } } },
    ]).toArray();
}

// Сверка состава и типов полей с классом: spec = {поле: {types: [...], required: bool, field: 'Класс.поле: тип'}}.
function checkSchema(collName, spec, res, ownIds) {
    const coll = db.getCollection(collName);
    const docs = bsonTypes(coll, {});
    const problems = new Set();
    for (const d of docs) {
        for (const [k, t] of Object.entries(d.types)) {
            if (!spec[k]) problems.add(`поле документа ${k} без поля класса`);
            else if (!spec[k].types.includes(t)) problems.add(`${k}: тип ${t}, ожидался ${spec[k].types.join('|')} (${spec[k].field})`);
        }
        for (const [k, s] of Object.entries(spec)) {
            if (s.required && !(k in d.types)) problems.add(`нет обязательного поля ${k} (${s.field})`);
        }
    }
    if (problems.size) problems.forEach((p) => res.push(fail(p)));
    else res.push(ok(`документов проверено ${docs.length} (из них записаны приложением, не сценарием: ${coll.countDocuments({ _id: { $nin: ownIds } })}); поля и BSON-типы совпадают с классом`));
}

// Подтип UUID у документов приложения (Spring Data: java-legacy = 3, standard = 4).
function uuidSubtypes(collName, field) {
    const seen = new Set();
    db.getCollection(collName).find({ [field]: { $type: 'binData' } }, { [field]: 1 }).limit(1000)
        .forEach((d) => seen.add(d[field].sub_type));
    return [...seen];
}

function checkValidator(collName, invalidDoc, res) {
    const info = db.getCollectionInfos({ name: collName })[0];
    const validator = info && info.options ? info.options.validator : undefined;
    const coll = db.getCollection(collName);
    if (!validator) {
        let accepted = false;
        try {
            const r = coll.insertOne(invalidDoc);
            accepted = true;
            coll.deleteOne({ _id: r.insertedId });
        } catch (e) {
            res.push(fail('без валидатора недопустимый документ отклонён: ' + e.message));
            return;
        }
        res.push(expect(accepted, 'наблюдение: валидатор $jsonSchema не задан, недопустимый документ принят '
            + '(SAD, DC-5: схема событий заранее не фиксируется; валидатор не требуется, состав полей проверяется в кейсе полей)', accepted));
        return;
    }
    try {
        const r = coll.insertOne(invalidDoc);
        coll.deleteOne({ _id: r.insertedId });
        res.push(fail('валидатор задан, но недопустимый документ принят'));
    } catch (e) {
        res.push(expect(e.code === 121, 'валидатор отклонил недопустимый документ (код 121)', e.code));
    }
}

const AUDIT_SPEC = {
    _id: { types: ['objectId'], required: true, field: 'AuditEvent.id: String' },
    _class: { types: ['string'], required: false, field: 'тип Spring Data' },
    type: { types: ['string'], required: true, field: 'AuditEvent.type: String' },
    actor: { types: ['string'], required: true, field: 'AuditEvent.actor: String' },
    organizationId: { types: ['binData', 'null'], required: false, field: 'AuditEvent.organizationId: UUID' },
    userId: { types: ['binData', 'null'], required: false, field: 'AuditEvent.userId: UUID' },
    details: { types: ['object', 'null'], required: false, field: 'AuditEvent.details: Map' },
    occurredAt: { types: ['date'], required: true, field: 'AuditEvent.occurredAt: Instant' },
};

const RISK_SPEC = {
    _id: { types: ['objectId'], required: true, field: 'RiskAssessment.id: String' },
    _class: { types: ['string'], required: false, field: 'тип Spring Data' },
    requestId: { types: ['binData'], required: true, field: 'RiskAssessment.requestId: UUID' },
    score: { types: ['int', 'null'], required: false, field: 'RiskAssessment.score: Integer' },
    status: { types: ['string'], required: true, field: 'RiskAssessment.status: String' },
    recommendation: { types: ['string', 'null'], required: false, field: 'RiskAssessment.recommendation: String' },
    asOf: { types: ['string', 'null'], required: false, field: 'RiskAssessment.asOf: String' },
    threatSum: { types: ['int'], required: true, field: 'RiskAssessment.threatSum: int' },
    base: { types: ['int'], required: true, field: 'RiskAssessment.base: int' },
    cargoFactor: { types: ['int'], required: true, field: 'RiskAssessment.cargoFactor: int' },
    segments: { types: ['array', 'null'], required: false, field: 'RiskAssessment.segments: List<Segment>' },
    computedAt: { types: ['date'], required: true, field: 'RiskAssessment.computedAt: Instant' },
};

try {
    // =================================================================================================
    // audit_event  <- AuditEvent
    // =================================================================================================

    // CASE DB-52 | RL-4, FR-35, DC-5 | audit_event: состав и BSON-типы полей класса AuditEvent, запись и чтение документа | Ожидается: поля _id(objectId), type, actor(string), organizationId/userId(UUID binData), details(object), occurredAt(date); посторонних полей нет; записанный документ читается без искажений и находится по organizationId
    runCase('DB-52', 'RL-4, FR-35, DC-5', 'audit_event: поля AuditEvent, запись и чтение', (res) => {
        const coll = db.audit_event;
        const doc = {
            _class: 'com.karavany.audit.AuditEvent', type: 'DBT_PROBE', actor: 'SYSTEM',
            organizationId: UUID(), userId: UUID(), details: { dbTestRunId: RUN, note: 'проба записи' },
            occurredAt: new Date(),
        };
        const id = coll.insertOne(doc).insertedId;
        created.audit.push(id);
        const back = coll.findOne({ _id: id });
        res.push(expect(back && back.type === doc.type && back.actor === doc.actor
            && back.details.dbTestRunId === RUN && back.details.note === doc.details.note
            && back.occurredAt.getTime() === doc.occurredAt.getTime()
            && back.organizationId.toString('hex') === doc.organizationId.toString('hex'),
        'запись и чтение документа без искажений', JSON.stringify(back)));
        res.push(expect(coll.countDocuments({ organizationId: doc.organizationId }) === 1,
            'поиск по organizationId находит документ', coll.countDocuments({ organizationId: doc.organizationId })));
        checkSchema('audit_event', AUDIT_SPEC, res, created.audit);
        const subtypes = uuidSubtypes('audit_event', 'organizationId').concat(uuidSubtypes('audit_event', 'userId'));
        res.push(expect(subtypes.every((s) => s === 3 || s === 4), `подтипы UUID: ${[...new Set(subtypes)].join(',')}`, subtypes));
        coll.deleteOne({ _id: id });
        res.push(expect(coll.countDocuments({ _id: id }) === 0, 'документ удалён после проверки', 'остался'));
    });

    // CASE DB-53 | RL-4, DC-5 | audit_event: валидатор на недопустимых данных | Ожидается: при наличии валидатора недопустимый документ отклоняется (код 121); при отсутствии — наблюдение (SAD не требует валидатора), документ удаляется
    runCase('DB-53', 'RL-4, DC-5', 'audit_event: валидатор', (res) => {
        checkValidator('audit_event', { type: 42, occurredAt: 'вчера', dbTestRunId: RUN }, res);
    });

    // CASE DB-54 | RL-4, PF-1 | audit_event: состав индексов по SAD | Ожидается: _id_ и {organizationId: 1, occurredAt: -1} (выборка журнала организации, сначала новые); TTL {occurredAt: 1} проверяется в DB-04
    // DEFECT: индекс {organizationId: 1, occurredAt: -1} задан даталогической моделью SAD, приложение его не создаёт
    // (в примечании SAD индексы MongoDB отнесены к «проектным элементам»).
    runCase('DB-54', 'RL-4, PF-1', 'audit_event: индексы', (res) => {
        const idx = indexesOf('audit_event');
        const keys = idx.map(keyOf);
        res.push(ok(`индексы: ${idx.map((i) => `${i.name}{${keyOf(i)}}${i.expireAfterSeconds !== undefined ? ' TTL ' + i.expireAfterSeconds : ''}`).join(', ') || 'нет (коллекция не создана)'}`));
        res.push(expect(keys.includes('organizationId:1,occurredAt:-1'), 'индекс {organizationId: 1, occurredAt: -1}', 'отсутствует'));
        return 'нет индекса {organizationId: 1, occurredAt: -1} из даталогической модели SAD';
    });

    // CASE DB-04 | RL-5 | audit_event: срок хранения журнала аудита — TTL-индекс и поведение на свежем, граничном и просроченном документах | Ожидается: TTL-индекс {occurredAt: 1} с expireAfterSeconds >= 7948800 (92 сут); свежий документ и документ возрастом (срок − 1 сут) сохранены; документ возрастом (срок + 1 сут) удалён в окне наблюдения 150 с
    // DEFECT (до исправления): TTL-индекса на audit_event в продукте нет — SAD (разделы 9, 10) требует автоочистку TTL-индексом.
    // CASE DB-55 | RL-5 | Механизм TTL MongoDB на отдельной тестовой коллекции | Ожидается: TTL-индекс {occurredAt: 1} expireAfterSeconds 300 создан; свежий документ не удалён; просроченный (возраст 1 ч) удалён в окне наблюдения 150 с
    (function ttlCases() {
        const r04 = [];
        const r55 = [];
        let defect04 = null;
        const now = Date.now();
        const watch = [];   // {coll, id, res, label}
        let real = null;
        let probe = null;
        try {
            // --- DB-04: настоящая коллекция журнала аудита
            const ttlIdx = indexesOf('audit_event').find((i) => keyOf(i) === 'occurredAt:1' && i.expireAfterSeconds !== undefined);
            if (!ttlIdx) {
                r04.push(fail('нет TTL-индекса {occurredAt: 1} на audit_event'));
                defect04 = 'TTL-индекс журнала аудита отсутствует (SAD: автоочистка журнала TTL-индексом, RL-5)';
            } else {
                const ttl = Number(ttlIdx.expireAfterSeconds);
                r04.push(expect(ttl >= MIN_TTL, `TTL-индекс ${ttlIdx.name}: expireAfterSeconds = ${ttl} (${(ttl / DAY).toFixed(1)} сут) >= ${MIN_TTL} (92 сут)`, ttl));
                const mk = (kind, ageSec) => {
                    const id = db.audit_event.insertOne({
                        _class: 'com.karavany.audit.AuditEvent', type: 'DBT_TTL_PROBE', actor: 'SYSTEM',
                        details: { dbTestRunId: RUN, kind }, occurredAt: new Date(now - ageSec * 1000),
                    }).insertedId;
                    created.audit.push(id);
                    return id;
                };
                real = { fresh: mk('fresh', 0), kept: mk('kept', ttl - DAY), expired: mk('expired', ttl + DAY) };
                watch.push({ coll: db.audit_event, id: real.expired, res: r04, label: 'audit_event: просроченный документ (срок + 1 сут)' });
            }
            // --- DB-55: отдельная тестовая коллекция
            const probeName = 'dbt_ttl_probe_' + RUN;
            const pc = db.getCollection(probeName);
            pc.createIndex({ occurredAt: 1 }, { expireAfterSeconds: 300, name: 'ttl_occurredAt' });
            const pIdx = pc.getIndexes().find((i) => i.name === 'ttl_occurredAt');
            r55.push(expect(pIdx && Number(pIdx.expireAfterSeconds) === 300, 'тестовый TTL-индекс {occurredAt: 1}, expireAfterSeconds = 300', JSON.stringify(pIdx)));
            probe = {
                coll: pc,
                fresh: pc.insertOne({ kind: 'fresh', occurredAt: new Date(now) }).insertedId,
                expired: pc.insertOne({ kind: 'expired', occurredAt: new Date(now - 3600 * 1000) }).insertedId,
            };
            watch.push({ coll: pc, id: probe.expired, res: r55, label: 'тестовая коллекция: просроченный документ (возраст 1 ч)' });

            // --- общее окно наблюдения: опрос с таймаутом до удаления всех просроченных документов
            const started = Date.now();
            const goneAt = new Map();
            while (Date.now() - started < WINDOW_MS && goneAt.size < watch.length) {
                for (const w of watch) {
                    if (!goneAt.has(w) && w.coll.countDocuments({ _id: w.id }) === 0) goneAt.set(w, Date.now() - started);
                }
                if (goneAt.size < watch.length) sleep(POLL_MS);
            }
            for (const w of watch) {
                w.res.push(goneAt.has(w)
                    ? ok(`${w.label} удалён через ${(goneAt.get(w) / 1000).toFixed(0)} с`)
                    : fail(`${w.label} не удалён за ${WINDOW_MS / 1000} с`));
            }
            if (real) {
                r04.push(expect(db.audit_event.countDocuments({ _id: real.fresh }) === 1, 'audit_event: свежий документ сохранён', 'удалён'));
                r04.push(expect(db.audit_event.countDocuments({ _id: real.kept }) === 1, 'audit_event: документ возрастом (срок − 1 сут) сохранён', 'удалён'));
            }
            r55.push(expect(pc.countDocuments({ _id: probe.fresh }) === 1, 'тестовая коллекция: свежий документ не удалён', 'удалён'));
        } catch (e) {
            const t = fail('непредвиденная ошибка: ' + (e && e.message ? e.message : e));
            r04.push(t);
            r55.push(t);
        } finally {
            if (probe) probe.coll.drop();
        }
        report('DB-04', 'RL-5', 'audit_event: TTL-индекс срока хранения, свежий/граничный/просроченный документ', r04,
            r04.some((r) => !r.ok) ? defect04 : null);
        report('DB-55', 'RL-5', 'механизм TTL MongoDB на тестовой коллекции', r55, null);
    })();

    // =================================================================================================
    // risk_assessment  <- RiskAssessment
    // =================================================================================================

    // CASE DB-56 | FR-7, FR-14, DC-5 | risk_assessment: состав и BSON-типы полей класса RiskAssessment, запись и чтение снимков | Ожидается: requestId(UUID binData), score/threatSum/base/cargoFactor(int), status/recommendation/asOf(string), segments(array {segment string, threatLevel int, threats [string]}), computedAt(date); последний снимок заявки выбирается сортировкой computedAt desc; удаление по requestId удаляет оба снимка
    runCase('DB-56', 'FR-7, FR-14, DC-5', 'risk_assessment: поля RiskAssessment, запись и чтение', (res) => {
        const coll = db.risk_assessment;
        const requestId = UUID();
        const snap = (score, at) => ({
            _class: 'com.karavany.risk.RiskAssessment', requestId, score: NumberInt(score), status: 'OK',
            recommendation: 'DBT ' + RUN, asOf: new Date(at).toISOString(), threatSum: NumberInt(3), base: NumberInt(10),
            cargoFactor: NumberInt(2), segments: [{ segment: 'PRIMM-NIPTON', threatLevel: NumberInt(3), threats: ['raiders'] }],
            computedAt: new Date(at),
        });
        const t = Date.now();
        const ids = coll.insertMany([snap(40, t - 60000), snap(55, t)]).insertedIds;
        Object.values(ids).forEach((i) => created.risk.push(i));
        const latest = coll.find({ requestId }).sort({ computedAt: -1 }).limit(1).toArray()[0];
        res.push(expect(latest && latest.score === 55 && latest.segments[0].threats[0] === 'raiders',
            'последний снимок заявки (findFirstByRequestIdOrderByComputedAtDesc) — score 55', JSON.stringify(latest)));
        checkSchema('risk_assessment', RISK_SPEC, res, created.risk);
        const badSeg = coll.aggregate([
            { $match: { segments: { $type: 'array' } } }, { $unwind: '$segments' },
            { $match: { $expr: { $not: { $and: [
                { $eq: [{ $type: '$segments' }, 'object'] },
                { $eq: [{ $type: '$segments.segment' }, 'string'] },
                { $eq: [{ $type: '$segments.threatLevel' }, 'int'] },
                { $eq: [{ $type: '$segments.threats' }, 'array'] },
                { $allElementsTrue: [{ $map: { input: { $ifNull: ['$segments.threats', []] }, as: 'x', in: { $eq: [{ $type: '$$x' }, 'string'] } } }] },
            ] } } } },
            { $count: 'n' },
        ]).toArray();
        res.push(expect(badSeg.length === 0, 'элементы segments: {segment: string, threatLevel: int, threats: [string]}',
            badSeg.length ? badSeg[0].n + ' неверных' : 0));
        const subtypes = uuidSubtypes('risk_assessment', 'requestId');
        res.push(expect(subtypes.every((s) => s === 3 || s === 4), `подтипы UUID requestId: ${subtypes.join(',')}`, subtypes));
        const del = coll.deleteMany({ requestId });
        res.push(expect(del.deletedCount === 2, 'удаление по requestId (deleteByRequestId) удалило 2 снимка', del.deletedCount));
    });

    // CASE DB-57 | FR-7, DC-5 | risk_assessment: валидатор на недопустимых данных | Ожидается: при наличии валидатора недопустимый документ отклоняется (код 121); при отсутствии — наблюдение (SAD, DC-5: состав снимка меняется вместе с формулой), документ удаляется
    runCase('DB-57', 'FR-7, DC-5', 'risk_assessment: валидатор', (res) => {
        checkValidator('risk_assessment', { requestId: 'не UUID', score: 'высокий', recommendation: 'DBT ' + RUN }, res);
    });

    // CASE DB-58 | FR-7, PF-1 | risk_assessment: состав индексов по SAD | Ожидается: _id_ и {requestId: 1, computedAt: -1} (выборка последнего снимка заявки)
    // DEFECT: индекс {requestId: 1, computedAt: -1} задан даталогической моделью SAD, приложение его не создаёт
    // (в примечании SAD индексы MongoDB отнесены к «проектным элементам»).
    runCase('DB-58', 'FR-7, PF-1', 'risk_assessment: индексы', (res) => {
        const idx = indexesOf('risk_assessment');
        res.push(ok(`индексы: ${idx.map((i) => `${i.name}{${keyOf(i)}}`).join(', ') || 'нет (коллекция не создана)'}`));
        res.push(expect(idx.map(keyOf).includes('requestId:1,computedAt:-1'), 'индекс {requestId: 1, computedAt: -1}', 'отсутствует'));
        return 'нет индекса {requestId: 1, computedAt: -1} из даталогической модели SAD';
    });

    // CASE DB-59 | DC-5 | Инвентарь коллекций: каждая коллекция БД соответствует классу @Document, покрытому проверками | Ожидается: коллекции только из {audit_event, risk_assessment}
    runCase('DB-59', 'DC-5', 'инвентарь коллекций MongoDB', (res) => {
        const names = db.getCollectionNames().filter((n) => !n.startsWith('system.') && !n.startsWith('dbt_ttl_probe_'));
        const unknown = names.filter((n) => !APP_COLLECTIONS.includes(n));
        res.push(expect(unknown.length === 0, `коллекции: ${names.join(', ') || 'нет'}; все соответствуют AuditEvent/RiskAssessment`,
            'без проверок: ' + unknown.join(', ')));
    });
} finally {
    if (created.audit.length) db.audit_event.deleteMany({ _id: { $in: created.audit } });
    if (created.risk.length) db.risk_assessment.deleteMany({ _id: { $in: created.risk } });
    db.audit_event.deleteMany({ 'details.dbTestRunId': RUN });
    db.audit_event.deleteMany({ dbTestRunId: RUN });
    db.risk_assessment.deleteMany({ recommendation: 'DBT ' + RUN });
    for (const n of APP_COLLECTIONS) {
        if (!preexisting.includes(n) && db.getCollectionNames().includes(n) && db.getCollection(n).countDocuments({}) === 0) {
            db.getCollection(n).drop();
        }
    }
}
