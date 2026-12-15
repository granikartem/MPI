package com.karavany.common.health;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditRetentionIndex;
import com.karavany.risk.RiskAssessment;
import com.karavany.testsupport.TestAudit;
import org.bson.Document;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexDefinition;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FUNC-64: индексы выборок MongoDB из даталогической модели SAD — {@code audit_event {organizationId: 1,
 * occurredAt: -1}} и {@code risk_assessment {requestId: 1, computedAt: -1}} (PF-1, RL-4, FR-7) — и их отражение в
 * {@code /api/health} (RL-1). MongoTemplate и операции индексов заменены заглушками Mockito.
 */
class MongoIndexesTest {

    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final IndexOperations auditOps = mock(IndexOperations.class);
    private final IndexOperations riskOps = mock(IndexOperations.class);

    @Test
    @DisplayName("FUNC-64 / PF-1, RL-4, FR-7 — при старте создаются индексы audit_event {organizationId: 1, "
            + "occurredAt: -1} и risk_assessment {requestId: 1, computedAt: -1}")
    void createsMissingIndexesAtStartup() {
        when(mongo.indexOps(AuditEvent.class)).thenReturn(auditOps);
        when(mongo.indexOps(RiskAssessment.class)).thenReturn(riskOps);
        when(auditOps.getIndexInfo()).thenReturn(List.of(ttlIndex()));
        when(riskOps.getIndexInfo()).thenReturn(List.of());
        MongoIndexes indexes = new MongoIndexes(mongo);

        indexes.run(null);

        verify(auditOps).ensureIndex(argThat((IndexDefinition definition) ->
                definition.getIndexKeys().equals(new Document("organizationId", 1).append("occurredAt", -1))
                        && "audit_event_org_occurred".equals(definition.getIndexOptions().get("name"))));
        verify(riskOps).ensureIndex(argThat((IndexDefinition definition) ->
                definition.getIndexKeys().equals(new Document("requestId", 1).append("computedAt", -1))
                        && "risk_assessment_request_computed".equals(definition.getIndexOptions().get("name"))));
        assertThat(indexes.isEnsured()).isTrue();
        assertThat(indexes.report()).containsExactly(Map.entry("auditEventByOrganization", "ok"),
                Map.entry("riskAssessmentByRequest", "ok"));
    }

    @Test
    @DisplayName("FUNC-64 / PF-1 — повторный старт идемпотентен: индекс с теми же полями и направлениями под любым "
            + "именем не пересоздаётся, индекс с другим направлением не засчитывается")
    void existingIndexIsKept() {
        when(mongo.indexOps(AuditEvent.class)).thenReturn(auditOps);
        when(mongo.indexOps(RiskAssessment.class)).thenReturn(riskOps);
        when(auditOps.getIndexInfo()).thenReturn(List.of(ttlIndex(),
                info("custom_audit", "organizationId", Sort.Direction.ASC, "occurredAt", Sort.Direction.DESC)));
        when(riskOps.getIndexInfo()).thenReturn(List.of(
                info("risk_assessment_request_computed", "requestId", Sort.Direction.ASC, "computedAt", Sort.Direction.DESC)));
        MongoIndexes indexes = new MongoIndexes(mongo);

        indexes.ensure();
        verify(auditOps, never()).ensureIndex(any());
        verify(riskOps, never()).ensureIndex(any());
        assertThat(indexes.isEnsured()).isTrue();

        IndexOperations ascending = mock(IndexOperations.class);
        when(mongo.indexOps(RiskAssessment.class)).thenReturn(ascending);
        when(ascending.getIndexInfo()).thenReturn(List.of(
                info("by_request_asc", "requestId", Sort.Direction.ASC, "computedAt", Sort.Direction.ASC)));
        indexes.ensure();
        verify(ascending).ensureIndex(any());
    }

    @Test
    @DisplayName("FUNC-64 / RL-1 — недоступная при старте MongoDB старт не останавливает: индекс помечен отсутствующим, "
            + "остальные создаются")
    void mongoOutageDoesNotStopStartup() {
        when(mongo.indexOps(AuditEvent.class)).thenThrow(new DataAccessResourceFailureException("MongoDB недоступна"));
        when(mongo.indexOps(RiskAssessment.class)).thenReturn(riskOps);
        when(riskOps.getIndexInfo()).thenReturn(List.of());
        MongoIndexes indexes = new MongoIndexes(mongo);

        indexes.run(null);

        assertThat(indexes.isEnsured()).isFalse();
        assertThat(indexes.report()).containsEntry("auditEventByOrganization", "missing")
                .containsEntry("riskAssessmentByRequest", "ok");
        assertThat(indexes.ensureQuietly()).isFalse();
        assertThatThrownBy(indexes::ensure).isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    @DisplayName("FUNC-64 / RL-1, PF-1 — отсутствующий индекс выборки даёт в health degraded и раздел mongoIndexes; "
            + "при доступной MongoDB health повторяет создание и возвращается к ok")
    void missingIndexIsReportedAndRetriedByHealth() {
        when(mongo.indexOps(AuditEvent.class))
                .thenThrow(new DataAccessResourceFailureException("MongoDB недоступна")).thenReturn(auditOps);
        when(mongo.indexOps(RiskAssessment.class)).thenReturn(riskOps);
        when(auditOps.getIndexInfo()).thenReturn(List.of());
        when(riskOps.getIndexInfo()).thenReturn(List.of());
        MongoIndexes indexes = new MongoIndexes(mongo);
        HealthController controller = new HealthController(mock(JdbcTemplate.class), mongo, TestAudit.writes(),
                ensuredRetention(), indexes);

        assertThat(controller.health()).containsEntry("mongo", "up").containsEntry("status", "degraded")
                .containsEntry("mongoIndexes", Map.of("auditEventByOrganization", "missing",
                        "riskAssessmentByRequest", "ok"));
        assertThat(controller.health()).containsEntry("status", "ok")
                .containsEntry("mongoIndexes", Map.of("auditEventByOrganization", "ok", "riskAssessmentByRequest", "ok"));
        verify(auditOps).ensureIndex(any());
    }

    @Test
    @DisplayName("FUNC-64 / RL-1 — при недоступной MongoDB health не пытается создать индексы и показывает их "
            + "отсутствующими")
    void healthDoesNotRetryWhenMongoIsDown() {
        MongoTemplate brokenMongo = mock(MongoTemplate.class);
        when(brokenMongo.executeCommand(any(Document.class))).thenThrow(new IllegalStateException("mongo"));
        MongoIndexes indexes = new MongoIndexes(brokenMongo);
        HealthController controller = new HealthController(mock(JdbcTemplate.class), brokenMongo, TestAudit.writes(),
                ensuredRetention(), indexes);

        assertThat(controller.health()).containsEntry("mongo", "down").containsEntry("status", "degraded")
                .containsEntry("mongoIndexes", Map.of("auditEventByOrganization", "missing",
                        "riskAssessmentByRequest", "missing"));
        verify(brokenMongo, never()).indexOps(any(Class.class));
    }

    private static AuditRetentionIndex ensuredRetention() {
        AuditRetentionIndex retention = mock(AuditRetentionIndex.class);
        when(retention.isEnsured()).thenReturn(true);
        when(retention.retentionDays()).thenReturn(180);
        return retention;
    }

    private static IndexInfo ttlIndex() {
        return new IndexInfo(List.of(IndexField.create("occurredAt", Sort.Direction.ASC)), "audit_event_ttl",
                false, false, null);
    }

    private static IndexInfo info(String name, String first, Sort.Direction firstDirection,
                                  String second, Sort.Direction secondDirection) {
        return new IndexInfo(List.of(IndexField.create(first, firstDirection), IndexField.create(second, secondDirection)),
                name, false, false, null);
    }
}
