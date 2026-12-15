package com.karavany.audit;

import com.karavany.common.health.HealthController;
import com.karavany.common.health.MongoIndexes;
import com.karavany.testsupport.TestAudit;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FUNC-63: срок хранения журнала аудита (TTL-индекс MongoDB, RL-5; SAD, раздел 9) и диагностика {@code /api/health}
 * с различением обязательной и вспомогательной зависимостей и накопленной деградацией аудита (RL-1, RL-4;
 * TestPlan 5.2.10).
 */
class AuditRetentionTest {

    private static final long DAY = 86_400L;

    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final IndexOperations ops = mock(IndexOperations.class);

    // ------------------------------------------------------------------ свойство karavany.audit.retention-days

    @Test
    @DisplayName("FUNC-63 / RL-5 — срок хранения по умолчанию 180 суток, окно деградации 15 минут")
    void defaultsAreApplied() {
        new ApplicationContextRunner().withUserConfiguration(AuditConfig.class).run(context -> {
            assertThat(context).hasNotFailed();
            AuditProperties properties = context.getBean(AuditProperties.class);
            assertThat(properties.retentionDays()).isEqualTo(180);
            assertThat(properties.retentionSeconds()).isEqualTo(180 * DAY);
            assertThat(properties.degradationWindow()).isEqualTo(Duration.ofMinutes(15));
        });
    }

    @Test
    @DisplayName("FUNC-63 / RL-5 — граница 92 суток допустима, 91 сутки — приложение не стартует с понятным сообщением")
    void retentionBelowThreeMonthsStopsStartup() {
        new ApplicationContextRunner().withUserConfiguration(AuditConfig.class)
                .withPropertyValues("karavany.audit.retention-days=92")
                .run(context -> assertThat(context.getBean(AuditProperties.class).retentionDays()).isEqualTo(92));

        new ApplicationContextRunner().withUserConfiguration(AuditConfig.class)
                .withPropertyValues("karavany.audit.retention-days=91")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure()).rootCause()
                            .hasMessageContaining("karavany.audit.retention-days = 91")
                            .hasMessageContaining("не меньше 92 суток")
                            .hasMessageContaining("RL-5");
                });
    }

    @Test
    @DisplayName("FUNC-63 / RL-5 — окно деградации должно быть положительным")
    void degradationWindowMustBePositive() {
        assertThatThrownBy(() -> new AuditProperties(180, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("degradation-window");
        assertThatThrownBy(() -> new AuditProperties(180, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AuditProperties(30, Duration.ofMinutes(1)))
                .hasMessageContaining("не меньше 92 суток");
    }

    // ------------------------------------------------------------------ TTL-индекс

    @Test
    @DisplayName("FUNC-63 / RL-5 — при старте создаётся TTL-индекс audit_event_ttl по occurredAt с expireAfterSeconds "
            + "из свойства")
    void createsTtlIndexWhenAbsent() {
        when(mongo.indexOps(AuditEvent.class)).thenReturn(ops);
        when(ops.getIndexInfo()).thenReturn(List.of());
        AuditRetentionIndex index = new AuditRetentionIndex(mongo, new AuditProperties(120, Duration.ofMinutes(15)));

        index.run(null);

        verify(ops).ensureIndex(argThat((IndexDefinition definition) ->
                definition.getIndexKeys().equals(new Document("occurredAt", 1))
                        && "audit_event_ttl".equals(definition.getIndexOptions().get("name"))
                        && Long.valueOf(120 * DAY).equals(definition.getIndexOptions().get("expireAfterSeconds"))));
        assertThat(index.isEnsured()).isTrue();
        assertThat(index.retentionDays()).isEqualTo(120);
    }

    @Test
    @DisplayName("FUNC-63 / RL-5 — повторный старт идемпотентен: индекс с тем же сроком не трогается, с другим — срок "
            + "выравнивается collMod")
    void existingIndexIsKeptOrAligned() {
        when(mongo.indexOps(AuditEvent.class)).thenReturn(ops);
        when(mongo.getCollectionName(AuditEvent.class)).thenReturn("audit_event");
        IndexInfo same = ttlInfo(180 * DAY);
        when(ops.getIndexInfo()).thenReturn(List.of(same));
        AuditRetentionIndex index = new AuditRetentionIndex(mongo, new AuditProperties(180, Duration.ofMinutes(15)));

        index.ensure();
        verify(ops, never()).ensureIndex(any());
        verify(mongo, never()).executeCommand(any(Document.class));

        IndexInfo shorter = ttlInfo(100 * DAY);
        when(ops.getIndexInfo()).thenReturn(List.of(shorter));
        index.ensure();
        verify(mongo).executeCommand(new Document("collMod", "audit_event")
                .append("index", new Document("name", "audit_event_ttl").append("expireAfterSeconds", 180 * DAY)));
        assertThat(index.isEnsured()).isTrue();
    }

    @Test
    @DisplayName("FUNC-63 / RL-5 — составной индекс {organizationId: 1, occurredAt: -1} не принимается за TTL-индекс: "
            + "TTL-индекс по occurredAt создаётся, составной не изменяется")
    void compoundIndexIsNotTakenForTtlIndex() {
        when(mongo.indexOps(AuditEvent.class)).thenReturn(ops);
        IndexInfo compound = new IndexInfo(List.of(IndexField.create("organizationId", Sort.Direction.ASC),
                IndexField.create("occurredAt", Sort.Direction.DESC)), "audit_event_org_occurred", false, false, null);
        when(ops.getIndexInfo()).thenReturn(List.of(compound));
        AuditRetentionIndex index = new AuditRetentionIndex(mongo, new AuditProperties(180, Duration.ofMinutes(15)));

        index.ensure();

        verify(ops).ensureIndex(argThat((IndexDefinition definition) ->
                definition.getIndexKeys().equals(new Document("occurredAt", 1))
                        && Long.valueOf(180 * DAY).equals(definition.getIndexOptions().get("expireAfterSeconds"))));
        verify(mongo, never()).executeCommand(any(Document.class));
    }

    @Test
    @DisplayName("FUNC-63 / RL-1, RL-5 — недоступная при старте MongoDB старт не останавливает: индекс помечен "
            + "отсутствующим")
    void mongoOutageDoesNotStopStartup() {
        when(mongo.indexOps(AuditEvent.class)).thenThrow(new DataAccessResourceFailureException("MongoDB недоступна"));
        AuditRetentionIndex index = new AuditRetentionIndex(mongo, new AuditProperties(180, Duration.ofMinutes(15)));

        index.run(null);

        assertThat(index.isEnsured()).isFalse();
        assertThat(index.ensureQuietly()).isFalse();
        assertThatThrownBy(index::ensure).isInstanceOf(DataAccessResourceFailureException.class);
    }

    // ------------------------------------------------------------------ /api/health

    @Test
    @DisplayName("FUNC-63 / RL-1, RL-4 — health различает обязательный PostgreSQL и вспомогательную MongoDB, показывает "
            + "разделы audit, riskSnapshots и auditRetention; без отказов status = ok")
    void healthDistinguishesDependencies() {
        AuxiliaryWrites writes = TestAudit.writes();
        AuditRetentionIndex index = index(true);

        Map<String, Object> health = new HealthController(mock(JdbcTemplate.class), mongo, writes, index,
                queryIndexes()).health();

        assertThat(health).containsEntry("postgres", "up").containsEntry("mongo", "up").containsEntry("status", "ok")
                .containsEntry("dependencies", Map.of("postgres", "required", "mongo", "auxiliary"))
                .containsEntry("auditRetention", Map.of("days", 180, "ttlIndex", "ok"));
        assertThat(section(health, "audit")).containsEntry("status", "ok").containsEntry("failures", 0L);
        assertThat(section(health, "riskSnapshots")).containsEntry("status", "ok");
    }

    @Test
    @DisplayName("FUNC-63 / RL-4 — непогашенный отказ аудита или снимка риска при доступных базах даёт status = degraded "
            + "с числом отказов и временем последнего")
    void auditFailureDegradesHealth() {
        AuxiliaryWrites writes = TestAudit.writes();
        writes.execute(AuxiliaryStore.AUDIT, "аудит", () -> {
            throw new DataAccessResourceFailureException("MongoDB недоступна");
        });
        HealthController controller = new HealthController(mock(JdbcTemplate.class), mongo, writes, index(true),
                queryIndexes());

        Map<String, Object> health = controller.health();
        assertThat(health).containsEntry("postgres", "up").containsEntry("mongo", "up")
                .containsEntry("status", "degraded");
        assertThat(section(health, "audit")).containsEntry("status", "degraded").containsEntry("failures", 1L)
                .containsEntry("lastError", "DataAccessResourceFailureException");
        assertThat(section(health, "audit").get("lastFailureAt")).isNotNull();
        assertThat(section(health, "riskSnapshots")).containsEntry("status", "ok");

        AuxiliaryWrites snapshotsOnly = TestAudit.writes();
        snapshotsOnly.execute(AuxiliaryStore.RISK_SNAPSHOTS, "снимок", () -> {
            throw new IllegalStateException("отказ");
        });
        assertThat(new HealthController(mock(JdbcTemplate.class), mongo, snapshotsOnly, index(true), queryIndexes())
                .health())
                .containsEntry("status", "degraded");
    }

    @Test
    @DisplayName("FUNC-63 / RL-1 — при недоступном PostgreSQL ответ health формируется контролируемо: postgres = down, "
            + "status = degraded, разделы аудита на месте")
    void healthIsFormedWhenPostgresIsDown() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        doThrow(new DataAccessResourceFailureException("PostgreSQL недоступен")).when(jdbc)
                .queryForObject("SELECT 1", Integer.class);

        Map<String, Object> health = new HealthController(jdbc, mongo, TestAudit.writes(), index(true),
                queryIndexes()).health();

        assertThat(health).containsEntry("postgres", "down").containsEntry("mongo", "up")
                .containsEntry("status", "degraded").containsKeys("audit", "riskSnapshots", "auditRetention");
    }

    @Test
    @DisplayName("FUNC-63 / RL-5 — отсутствующий TTL-индекс даёт degraded; health повторяет создание только при доступной "
            + "MongoDB")
    void missingTtlIndexIsRetriedByHealth() {
        AuditRetentionIndex missing = index(false);
        when(missing.ensureQuietly()).thenReturn(false, true);
        HealthController controller = new HealthController(mock(JdbcTemplate.class), mongo, TestAudit.writes(), missing,
                queryIndexes());

        assertThat(controller.health()).containsEntry("status", "degraded")
                .containsEntry("auditRetention", Map.of("days", 180, "ttlIndex", "missing"));
        assertThat(controller.health()).containsEntry("status", "ok")
                .containsEntry("auditRetention", Map.of("days", 180, "ttlIndex", "ok"));
        verify(missing, times(2)).ensureQuietly();

        MongoTemplate brokenMongo = mock(MongoTemplate.class);
        when(brokenMongo.executeCommand(any(Document.class))).thenThrow(new IllegalStateException("mongo"));
        AuditRetentionIndex untouched = index(false);
        Map<String, Object> mongoDown = new HealthController(mock(JdbcTemplate.class), brokenMongo, TestAudit.writes(),
                untouched, queryIndexes()).health();
        assertThat(mongoDown).containsEntry("mongo", "down").containsEntry("status", "degraded");
        verify(untouched, never()).ensureQuietly();
    }

    private static AuditRetentionIndex index(boolean ensured) {
        AuditRetentionIndex index = mock(AuditRetentionIndex.class);
        when(index.isEnsured()).thenReturn(ensured);
        when(index.retentionDays()).thenReturn(180);
        return index;
    }

    /** Индексы выборок MongoDB созданы — их отсутствие проверяется в {@code MongoIndexesTest}. */
    private static MongoIndexes queryIndexes() {
        MongoIndexes indexes = mock(MongoIndexes.class);
        when(indexes.isEnsured()).thenReturn(true);
        when(indexes.report()).thenReturn(Map.of("auditEventByOrganization", "ok", "riskAssessmentByRequest", "ok"));
        return indexes;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> health, String key) {
        return (Map<String, Object>) health.get(key);
    }

    private static IndexInfo ttlInfo(long seconds) {
        IndexInfo info = mock(IndexInfo.class);
        when(info.isIndexForFields(List.of("occurredAt"))).thenReturn(true);
        when(info.getIndexFields()).thenReturn(List.of(IndexField.create("occurredAt", Sort.Direction.ASC)));
        when(info.getName()).thenReturn("audit_event_ttl");
        when(info.getExpireAfter()).thenReturn(java.util.Optional.of(Duration.ofSeconds(seconds)));
        return info;
    }
}
