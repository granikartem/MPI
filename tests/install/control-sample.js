// Контрольная выборка MongoDB для INSTALL-02…05 (TestPlan 5.2.12, п. 5): количество документов
// по коллекциям и записей аудита по типам. Тот же скрипт до остановки и после запуска; сравнение — diff.
//
// Локальная репетиция (Git Bash, MSYS_NO_PATHCONV=1):
//   docker cp tests/install/control-sample.js mpitest-inst-mongo-1:/tmp/control-sample.js
//   docker exec mpitest-inst-mongo-1 mongosh karavany --quiet --file /tmp/control-sample.js
// «Гелиос»:
//   mongosh "mongodb://127.0.0.1:{MONGO_PORT}/karavany" --quiet --file control-sample.js

print('audit_event|' + db.audit_event.countDocuments({}));
print('risk_assessment|' + db.risk_assessment.countDocuments({}));
db.audit_event.aggregate([{ $group: { _id: '$type', n: { $sum: 1 } } }, { $sort: { _id: 1 } }])
  .forEach((row) => print('audit_type|' + row._id + '|' + row.n));
const last = db.audit_event.find({}, { occurredAt: 1 }).sort({ occurredAt: -1 }).limit(1).toArray();
print('audit_last|' + (last.length ? last[0].occurredAt.toISOString() : '-'));
