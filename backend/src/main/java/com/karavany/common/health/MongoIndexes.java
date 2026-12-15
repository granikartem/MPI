package com.karavany.common.health;

import com.karavany.audit.AuditEvent;
import com.karavany.risk.RiskAssessment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Индексы выборок MongoDB из даталогической модели SAD (DB_Datalogical_ImplementationView; PF-1):
 * <ul>
 *   <li>{@code audit_event {organizationId: 1, occurredAt: -1}} — журнал организации, сначала новые (RL-4);</li>
 *   <li>{@code risk_assessment {requestId: 1, computedAt: -1}} — последний снимок оценки риска заявки
 *       ({@code RiskAssessmentRepository.findFirstByRequestIdOrderByComputedAtDesc}, FR-7).</li>
 * </ul>
 * TTL-индекс журнала аудита создаёт {@link com.karavany.audit.AuditRetentionIndex}; этот класс его не трогает.
 *
 * <p>Индексы создаются при старте и идемпотентны: индекс с тем же набором полей и направлений (под любым именем)
 * считается уже созданным и не пересоздаётся. MongoDB — вспомогательное хранилище, поэтому её отказ при старте
 * старт не останавливает: индекс помечается отсутствующим ({@code /api/health}: {@code mongoIndexes.<индекс> =
 * missing}) и создаётся повторно при следующей проверке здоровья с доступной MongoDB.
 */
@Component
public class MongoIndexes implements ApplicationRunner {

    /** Индекс выборки: ключ раздела health, коллекция-класс, имя индекса и поля с направлениями. */
    public record QueryIndex(String key, Class<?> document, String name, List<IndexField> fields) {

        Index definition() {
            Index index = new Index().named(name);
            fields.forEach(field -> index.on(field.getKey(), field.getDirection()));
            return index;
        }
    }

    public static final QueryIndex AUDIT_BY_ORGANIZATION = new QueryIndex("auditEventByOrganization", AuditEvent.class,
            "audit_event_org_occurred", List.of(IndexField.create("organizationId", Sort.Direction.ASC),
            IndexField.create("occurredAt", Sort.Direction.DESC)));
    public static final QueryIndex RISK_BY_REQUEST = new QueryIndex("riskAssessmentByRequest", RiskAssessment.class,
            "risk_assessment_request_computed", List.of(IndexField.create("requestId", Sort.Direction.ASC),
            IndexField.create("computedAt", Sort.Direction.DESC)));
    public static final List<QueryIndex> INDEXES = List.of(AUDIT_BY_ORGANIZATION, RISK_BY_REQUEST);

    private static final Logger log = LoggerFactory.getLogger(MongoIndexes.class);

    private final MongoTemplate mongo;
    private final Map<String, Boolean> ensured = new ConcurrentHashMap<>();

    public MongoIndexes(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void run(ApplicationArguments args) {
        ensureQuietly();
    }

    /** Создаёт недостающие индексы; отказ MongoDB по каждому индексу пишется в лог и не пробрасывается. */
    public boolean ensureQuietly() {
        for (QueryIndex index : INDEXES) {
            try {
                ensure(index);
            } catch (RuntimeException e) {
                ensured.put(index.key(), false);
                log.warn("MongoDB: индекс {} не создан, повтор при проверке /api/health", index.name(), e);
            }
        }
        return isEnsured();
    }

    /** Создаёт недостающие индексы; исключение MongoDB пробрасывается. */
    public void ensure() {
        INDEXES.forEach(this::ensure);
    }

    private void ensure(QueryIndex index) {
        IndexOperations ops = mongo.indexOps(index.document());
        boolean present = ops.getIndexInfo().stream().anyMatch(info -> info.getIndexFields().equals(index.fields()));
        if (!present) {
            ops.ensureIndex(index.definition());
            log.info("MongoDB: создан индекс {} коллекции {}", index.name(), mongo.getCollectionName(index.document()));
        }
        ensured.put(index.key(), true);
    }

    public boolean isEnsured() {
        return INDEXES.stream().allMatch(index -> ensured.getOrDefault(index.key(), false));
    }

    /** Раздел {@code mongoIndexes} ответа {@code /api/health}: {@code ok} или {@code missing} по каждому индексу. */
    public Map<String, String> report() {
        Map<String, String> report = new LinkedHashMap<>();
        INDEXES.forEach(index -> report.put(index.key(), ensured.getOrDefault(index.key(), false) ? "ok" : "missing"));
        return report;
    }
}
