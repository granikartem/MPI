package com.karavany.audit;

import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * TTL-индекс журнала аудита: MongoDB сама удаляет записи старше {@code karavany.audit.retention-days}
 * (SAD, раздел 9, «Автоочистка журнала аудита»; RL-5 — не менее 3 месяцев). Приложение пакетную очистку не делает.
 *
 * <p>Индекс создаётся при старте и идемпотентен: если он уже есть с тем же сроком — ничего не меняется, с другим —
 * срок обновляется командой {@code collMod}. MongoDB — вспомогательное хранилище, поэтому её недоступность при старте
 * старт не останавливает: индекс помечается отсутствующим ({@code /api/health}: {@code auditRetention.ttlIndex =
 * missing}) и создаётся повторно при следующей проверке здоровья.
 */
@Component
public class AuditRetentionIndex implements ApplicationRunner {

    public static final String INDEX_NAME = "audit_event_ttl";
    public static final String TIME_FIELD = "occurredAt";

    private static final Logger log = LoggerFactory.getLogger(AuditRetentionIndex.class);

    private final MongoTemplate mongo;
    private final AuditProperties properties;
    private volatile boolean ensured;

    public AuditRetentionIndex(MongoTemplate mongo, AuditProperties properties) {
        this.mongo = mongo;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        ensureQuietly();
    }

    /** Создаёт или выравнивает индекс; отказ MongoDB пишется в лог и не пробрасывается. */
    public boolean ensureQuietly() {
        try {
            ensure();
        } catch (RuntimeException e) {
            ensured = false;
            log.warn("MongoDB: TTL-индекс журнала аудита не создан, повтор при проверке /api/health", e);
        }
        return ensured;
    }

    /** Создаёт индекс или выравнивает его срок; исключение MongoDB пробрасывается. */
    public void ensure() {
        long seconds = properties.retentionSeconds();
        IndexOperations ops = mongo.indexOps(AuditEvent.class);
        // Только индекс ровно по occurredAt: составной {organizationId: 1, occurredAt: -1} (MongoIndexes) — не TTL-индекс.
        Optional<IndexInfo> existing = ops.getIndexInfo().stream()
                .filter(info -> info.getIndexFields().stream().map(IndexField::getKey).toList().equals(List.of(TIME_FIELD)))
                .findFirst();
        if (existing.isEmpty()) {
            ops.ensureIndex(new Index().on(TIME_FIELD, Sort.Direction.ASC)
                    .expire(Duration.ofSeconds(seconds)).named(INDEX_NAME));
            log.info("MongoDB: создан TTL-индекс журнала аудита, срок хранения {} сут.", properties.retentionDays());
        } else if (!existing.get().getExpireAfter().map(Duration::toSeconds).filter(s -> s == seconds).isPresent()) {
            mongo.executeCommand(new Document("collMod", mongo.getCollectionName(AuditEvent.class))
                    .append("index", new Document("name", existing.get().getName())
                            .append("expireAfterSeconds", seconds)));
            log.info("MongoDB: срок TTL-индекса журнала аудита изменён на {} сут.", properties.retentionDays());
        }
        ensured = true;
    }

    public boolean isEnsured() {
        return ensured;
    }

    public int retentionDays() {
        return properties.retentionDays();
    }
}
