package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** INT-03, INT-04: окружение — контекст поднимается на Testcontainers, миграции применены, помощники работают. */
class FoundationSmokeIntegrationTest extends IntegrationTestBase {

    @Test
    @DisplayName("INT-03 / SAD — контекст стартует на PostgreSQL 16 и MongoDB 7, все миграции Flyway применены")
    void environmentIsUp() throws Exception {
        getJson(null, "/api/health").andExpect(status().isOk())
                .andExpect(jsonPath("$.postgres").value("up")).andExpect(jsonPath("$.mongo").value("up"));
        Integer applied = jdbc.queryForObject("select count(*) from flyway_schema_history where success", Integer.class);
        assertThat(applied).isGreaterThanOrEqualTo(10);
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
