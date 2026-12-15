package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditRetentionIndex;
import com.karavany.common.health.MongoIndexes;
import com.karavany.risk.RiskAssessment;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.index.IndexField;
import org.springframework.data.mongodb.core.index.IndexInfo;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** INT-03, INT-04: окружение — контекст поднимается на Testcontainers, миграции применены, помощники работают. */
class FoundationSmokeIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MongoTemplate mongo;
    @Autowired
    private AuditRetentionIndex retentionIndex;
    @Autowired
    private MongoIndexes mongoIndexes;

    @Test
    @DisplayName("INT-03 / SAD, RL-5 — контекст стартует на PostgreSQL 16 и MongoDB 7, все миграции Flyway применены, "
            + "health различает обязательную и вспомогательную зависимости, TTL-индекс журнала аудита создан на 180 суток, "
            + "индексы выборок audit_event и risk_assessment из модели данных SAD созданы")
    void environmentIsUp() throws Exception {
        getJson(null, "/api/health").andExpect(status().isOk())
                .andExpect(jsonPath("$.postgres").value("up")).andExpect(jsonPath("$.mongo").value("up"))
                .andExpect(jsonPath("$.dependencies.postgres").value("required"))
                .andExpect(jsonPath("$.dependencies.mongo").value("auxiliary"))
                .andExpect(jsonPath("$.audit.status").exists())
                .andExpect(jsonPath("$.riskSnapshots.failures").exists())
                .andExpect(jsonPath("$.auditRetention.days").value(180))
                .andExpect(jsonPath("$.auditRetention.ttlIndex").value("ok"))
                .andExpect(jsonPath("$.mongoIndexes.auditEventByOrganization").value("ok"))
                .andExpect(jsonPath("$.mongoIndexes.riskAssessmentByRequest").value("ok"));
        Integer applied = jdbc.queryForObject("select count(*) from flyway_schema_history where success", Integer.class);
        assertThat(applied).isGreaterThanOrEqualTo(11);

        IndexInfo ttl = mongo.indexOps(AuditEvent.class).getIndexInfo().stream()
                .filter(index -> AuditRetentionIndex.INDEX_NAME.equals(index.getName()))
                .findFirst().orElseThrow();
        assertThat(ttl.isIndexForFields(List.of("occurredAt"))).isTrue();
        assertThat(ttl.getExpireAfter()).contains(Duration.ofDays(180));
        // Повторное выравнивание идемпотентно: индекс один, срок прежний.
        retentionIndex.ensure();
        assertThat(mongo.indexOps(AuditEvent.class).getIndexInfo())
                .filteredOn(index -> index.getIndexFields().equals(List.of(IndexField.create("occurredAt", Sort.Direction.ASC))))
                .hasSize(1)
                .allSatisfy(index -> assertThat(index.getExpireAfter()).contains(Duration.ofDays(180)));

        // Индексы выборок SAD: созданы при старте, повторное создание идемпотентно.
        List<IndexField> byOrganization = List.of(IndexField.create("organizationId", Sort.Direction.ASC),
                IndexField.create("occurredAt", Sort.Direction.DESC));
        List<IndexField> byRequest = List.of(IndexField.create("requestId", Sort.Direction.ASC),
                IndexField.create("computedAt", Sort.Direction.DESC));
        mongoIndexes.ensure();
        assertThat(mongo.indexOps(AuditEvent.class).getIndexInfo()).map(IndexInfo::getIndexFields)
                .containsOnlyOnce(byOrganization);
        assertThat(mongo.indexOps(RiskAssessment.class).getIndexInfo()).map(IndexInfo::getIndexFields)
                .containsOnlyOnce(byRequest);
    }

    @Test
    @DisplayName("INT-04 / UC-1, UC-7 — организация, сотрудники и заявка создаются через REST, риск считается по заглушке Intel")
    void fixturesWork() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);

        JsonNode detail = body(getJson(org.as("DISPATCHER"), "/api/requests/" + requestId).andExpect(status().isOk()));

        assertThat(detail.get("request").get("organizationId").asText()).isEqualTo(org.id().toString());
        assertThat(detail.get("request").get("riskStatus").asText()).isEqualTo("OK");
        assertThat(detail.get("request").get("status").asText()).isEqualTo("DRAFT");
        assertThat(org.sessions()).hasSize(5);
    }
}
