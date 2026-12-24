package com.karavany.audit;

import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.ReplaceOptions;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Постоянная очередь доставки аудита из PostgreSQL в MongoDB. */
@Component
public class AuditOutbox {

    private static final Logger log = LoggerFactory.getLogger(AuditOutbox.class);
    private static final JsonWriterSettings BSON_JSON = JsonWriterSettings.builder()
            .outputMode(JsonMode.EXTENDED).build();
    private static final int BATCH_SIZE = 200;

    private final JdbcTemplate jdbc;
    private final MongoTemplate mongo;
    private final AuxiliaryWrites writes;
    private final Set<String> delivered = ConcurrentHashMap.newKeySet();

    public AuditOutbox(JdbcTemplate jdbc, MongoTemplate mongo, AuxiliaryWrites writes) {
        this.jdbc = jdbc;
        this.mongo = mongo;
        this.writes = writes;
    }

    public void enqueue(AuditEvent event) {
        // Сохраняем BSON с исходными типами UUID, дат и чисел, не обращаясь к серверу MongoDB.
        Document document = new Document();
        mongo.getConverter().write(event, document);
        String payload = document.toBsonDocument(Document.class, collection().getCodecRegistry()).toJson(BSON_JSON);
        jdbc.update("INSERT INTO audit_outbox (event_id, payload) VALUES (?, ?)", event.getId(), payload);
    }

    /** Отклонённая попытка должна пережить откат основной транзакции. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void enqueueRejected(AuditEvent event) {
        enqueue(event);
    }

    public void markDelivered(String eventId) {
        // Не занимаем второе соединение PostgreSQL внутри afterCommit основной транзакции.
        delivered.add(eventId);
    }

    @Scheduled(fixedDelayString = "${karavany.audit.retry-delay-ms:5000}",
            initialDelayString = "${karavany.audit.retry-delay-ms:5000}")
    public void retryPending() {
        try {
            List<String> completed = new ArrayList<>(delivered);
            if (!completed.isEmpty()) {
                jdbc.batchUpdate("DELETE FROM audit_outbox WHERE event_id = ?", completed, BATCH_SIZE,
                        (statement, id) -> statement.setString(1, id));
                delivered.removeAll(completed);
            }
            List<Pending> pending = jdbc.query("SELECT event_id, payload FROM audit_outbox "
                            + "ORDER BY created_at, event_id LIMIT ?",
                    (row, number) -> new Pending(row.getString("event_id"), row.getString("payload")), BATCH_SIZE);
            for (Pending event : pending) {
                boolean success = writes.execute(AuxiliaryStore.AUDIT, "retry:" + event.id(), () -> {
                    BsonDocument document = BsonDocument.parse(event.payload());
                    // При неоднозначном сетевом сбое повтор с тем же MongoDB _id не создаёт дубликат.
                    collection().replaceOne(new BsonDocument("_id", document.get("_id")), document,
                            new ReplaceOptions().upsert(true));
                    jdbc.update("DELETE FROM audit_outbox WHERE event_id = ?", event.id());
                });
                if (!success) {
                    return;
                }
            }
        } catch (RuntimeException error) {
            // Очередь остаётся в PostgreSQL, следующий цикл повторит попытку.
            log.warn("Не удалось обработать очередь аудита: {}", error.getClass().getSimpleName());
        }
    }

    private MongoCollection<BsonDocument> collection() {
        return mongo.getCollection("audit_event").withDocumentClass(BsonDocument.class);
    }

    private record Pending(String id, String payload) {
    }
}
