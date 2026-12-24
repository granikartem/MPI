package com.karavany.common.health;

import com.karavany.audit.AuditRetentionIndex;
import com.karavany.audit.AuxiliaryStore;
import com.karavany.audit.AuxiliaryWrites;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Диагностика зависимостей (TestPlan 5.2.10, RL-1, RL-4, RL-5).
 *
 * <p>Ответ различает виды зависимостей: {@code postgres} — обязательная (без неё операции с оперативными данными не
 * выполняются), {@code mongo} — вспомогательная (журнал аудита и снимки риска; основные операции без неё идут).
 * Разделы {@code audit} и {@code riskSnapshots} показывают накопленные отказы записи в MongoDB
 * ({@link AuxiliaryWrites}: status, failures, lastFailureAt, lastError), {@code auditRetention} — срок хранения
 * журнала и наличие TTL-индекса, {@code mongoIndexes} — индексы выборок MongoDB из модели данных SAD
 * ({@link MongoIndexes}). В {@code dependencies} перечислено, какая зависимость обязательная.
 *
 * <p>Общий {@code status}: {@code ok} — обе зависимости доступны, непогашенных отказов записи нет, TTL-индекс и
 * индексы выборок есть; иначе {@code degraded}. Ответ формируется всегда, в том числе при недоступном PostgreSQL ({@code postgres: down}):
 * каждая проверка ловит свою ошибку, а сам обработчик к базам вне проверок не обращается.
 */
@RestController
@RequestMapping("/api/health")
public class HealthController {

    private final JdbcTemplate jdbcTemplate;
    private final MongoTemplate mongoTemplate;
    private final AuxiliaryWrites auxiliaryWrites;
    private final AuditRetentionIndex retentionIndex;
    private final MongoIndexes mongoIndexes;

    public HealthController(JdbcTemplate jdbcTemplate, MongoTemplate mongoTemplate,
                            AuxiliaryWrites auxiliaryWrites, AuditRetentionIndex retentionIndex,
                            MongoIndexes mongoIndexes) {
        this.jdbcTemplate = jdbcTemplate;
        this.mongoTemplate = mongoTemplate;
        this.auxiliaryWrites = auxiliaryWrites;
        this.retentionIndex = retentionIndex;
        this.mongoIndexes = mongoIndexes;
    }

    @GetMapping
    public Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", "karavany");
        result.put("timestamp", OffsetDateTime.now().toString());
        String postgres = checkPostgres();
        String mongo = checkMongo();
        result.put("postgres", postgres);
        result.put("mongo", mongo);
        result.put("dependencies", Map.of("postgres", "required", "mongo", "auxiliary"));
        Map<String, Object> audit = auxiliaryWrites.report(AuxiliaryStore.AUDIT);
        if ("up".equals(postgres)) {
            try {
                Map<String, Object> pending = jdbcTemplate.queryForMap("SELECT count(*) AS pending, "
                        + "count(*) FILTER (WHERE created_at < current_timestamp - interval '30 seconds') AS overdue "
                        + "FROM audit_outbox");
                audit.put("pendingEvents", pending.get("pending"));
                if (pending.get("overdue") instanceof Number overdue && overdue.longValue() > 0) {
                    audit.put("status", "degraded");
                }
            } catch (RuntimeException error) {
                audit.put("pendingEvents", null);
                audit.put("status", "degraded");
            }
        } else {
            audit.put("pendingEvents", null);
        }
        result.put(AuxiliaryStore.AUDIT.key(), audit);
        result.put(AuxiliaryStore.RISK_SNAPSHOTS.key(), auxiliaryWrites.report(AuxiliaryStore.RISK_SNAPSHOTS));
        boolean ttlIndex = retentionIndex.isEnsured() || ("up".equals(mongo) && retentionIndex.ensureQuietly());
        Map<String, Object> retention = new LinkedHashMap<>();
        retention.put("days", retentionIndex.retentionDays());
        retention.put("ttlIndex", ttlIndex ? "ok" : "missing");
        result.put("auditRetention", retention);
        boolean queryIndexes = mongoIndexes.isEnsured() || ("up".equals(mongo) && mongoIndexes.ensureQuietly());
        result.put("mongoIndexes", mongoIndexes.report());

        boolean ok = "up".equals(postgres) && "up".equals(mongo) && ttlIndex && queryIndexes
                && "ok".equals(audit.get("status"))
                && !auxiliaryWrites.degraded(AuxiliaryStore.RISK_SNAPSHOTS);
        result.put("status", ok ? "ok" : "degraded");
        return result;
    }

    private String checkPostgres() {
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return "up";
        } catch (Exception e) {
            return "down";
        }
    }

    private String checkMongo() {
        try {
            mongoTemplate.executeCommand(new Document("ping", 1));
            return "up";
        } catch (Exception e) {
            return "down";
        }
    }
}
