// Выгрузка журнала аудита (MongoDB, коллекция audit_event) для сверки пропусков REC-02 / REC-04.
//
// Запуск (контейнер стенда mpitest-rec-mongo-1; SINCE — начало окна в UTC, ISO-8601):
//   docker cp tests/failure/audit.js mpitest-rec-mongo-1:/tmp/audit.js
//   docker exec -e SINCE=2026-12-13T10:00:00Z mpitest-rec-mongo-1 mongosh karavany --quiet --file /tmp/audit.js > audit.jsonl
//
// Одна строка — одна запись аудита: id, type, actor, occurredAt, organizationId, userId,
// requestId, eventId, to (целевой статус). UUID приводятся к строке: Spring Boot 3 по умолчанию
// пишет UUID как BinData подтипа 3 (JAVA_LEGACY, байты половин в обратном порядке), подтип 4 — стандартный.

function uuidString(value) {
  if (value === null || value === undefined) return null;
  if (typeof value === 'string') return value;
  if (value.sub_type !== undefined && typeof value.toString === 'function') {
    let hex = value.toString('hex');
    if (value.sub_type === 3) {
      const reverse = (s) => s.match(/../g).reverse().join('');
      hex = reverse(hex.slice(0, 16)) + reverse(hex.slice(16, 32));
    }
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20, 32)].join('-');
  }
  return String(value);
}

const since = new Date(process.env.SINCE || '1970-01-01T00:00:00Z');
db.getCollection('audit_event').find({ occurredAt: { $gte: since } }).sort({ occurredAt: 1 }).forEach((doc) => {
  const details = doc.details || {};
  print(JSON.stringify({
    id: String(doc._id),
    type: doc.type,
    actor: doc.actor,
    occurredAt: doc.occurredAt ? doc.occurredAt.toISOString() : null,
    organizationId: uuidString(doc.organizationId),
    userId: uuidString(doc.userId),
    requestId: uuidString(details.requestId),
    eventId: uuidString(details.eventId),
    to: details.to || null,
  }));
});
