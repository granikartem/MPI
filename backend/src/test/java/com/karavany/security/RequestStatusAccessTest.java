package com.karavany.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.integration.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SEC-01…SEC-06: доступ к статусу, истории статусов и разбору риска заявки (TestPlan 5.2.9, матрица ролей и
 * изоляция организаций FR-24, FR-25, FR-26). Закрывают пробелы из «Известные пробелы покрытия» (пп. 1, 3):
 * суперпользователь не меняет статус через /status; чужой organizationId для /status, /status-history и /risk
 * даёт 403; суперпользователь без organizationId для /status и /status-history получает 400.
 *
 * <p>Каждый тест создаёт свои организации и заявки; после отказа проверяется, что статус, история и аудит не
 * изменились, а тело ответа не содержит данных чужой заявки.
 */
class RequestStatusAccessTest extends IntegrationTestBase {

    private static final String FOREIGN_ORG = "Нет доступа к данным чужой организации";
    private static final String SUPERUSER_NEEDS_ORG = "Суперпользователь должен указать организацию";

    @Autowired
    private MongoTemplate mongo;

    @Test
    @DisplayName("SEC-01 / UC-2, UC-25, FR-2, FR-25, FR-26: POST /api/requests/{id}/status под суперпользователем → "
            + "403 ACCESS_DENIED, статус DRAFT и история статусов не меняются, аудита смены статуса нет")
    void superuserCannotChangeRequestStatus() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession admin = superuser();

        postJson(admin, "/api/requests/" + requestId + "/status",
                Map.of("targetStatus", "READY", "reason", "Суперпользователь пытается сменить статус"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("Действие недоступно для роли «Суперпользователь»"));

        assertThat(jdbc.queryForObject("select status from caravan_request where id = ?", String.class, requestId))
                .isEqualTo("DRAFT");
        assertThat(jdbc.queryForList("select to_status from request_status_history where request_id = ? order by occurred_at",
                String.class, requestId)).containsExactly("DRAFT");
        assertThat(auditCount(org, "REQUEST_STATUS_CHANGED")).isZero();
        // Статус-информация под суперпользователем с явной организацией по-прежнему доступна.
        getJson(admin, "/api/requests/" + requestId + "/status?organizationId=" + org.id())
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DRAFT"));
    }

    @Test
    @DisplayName("SEC-02 / UC-25, FR-24, FR-26: GET /api/requests/{id}/status с organizationId чужой организации → "
            + "403 ACCESS_DENIED без данных заявки; в своей организации параметр разрешён")
    void foreignOrganizationParameterIsForbiddenForStatus() throws Exception {
        TestOrg own = newOrganization();
        TestOrg foreign = newOrganization();
        UUID ownId = newRequest(own, 1000);
        UUID foreignId = newRequest(foreign, 1000);

        MvcResult rejected = getJson(own.as("DISPATCHER"),
                "/api/requests/" + foreignId + "/status?organizationId=" + foreign.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(FOREIGN_ORG))
                .andReturn();
        assertThat(rejected.getResponse().getContentAsString()).doesNotContain(foreignId.toString());

        getJson(own.as("DISPATCHER"), "/api/requests/" + ownId + "/status?organizationId=" + own.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(ownId.toString()))
                .andExpect(jsonPath("$.status").value("DRAFT"));
    }

    @Test
    @DisplayName("SEC-03 / UC-25, FR-24, FR-26: GET /api/requests/{id}/status-history с organizationId чужой организации → "
            + "403 ACCESS_DENIED без записей истории; в своей организации параметр разрешён")
    void foreignOrganizationParameterIsForbiddenForStatusHistory() throws Exception {
        TestOrg own = newOrganization();
        TestOrg foreign = newOrganization();
        UUID ownId = newRequest(own, 1000);
        UUID foreignId = newRequest(foreign, 1000);

        MvcResult rejected = getJson(own.as("DISPATCHER"),
                "/api/requests/" + foreignId + "/status-history?organizationId=" + foreign.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(FOREIGN_ORG))
                .andReturn();
        assertThat(rejected.getResponse().getContentAsString()).doesNotContain(foreignId.toString())
                .doesNotContain("Заявка создана");

        JsonNode history = body(getJson(own.as("DISPATCHER"),
                "/api/requests/" + ownId + "/status-history?organizationId=" + own.id())
                .andExpect(status().isOk()));
        assertThat(history).hasSize(1);
        assertThat(history.get(0).get("toStatus").asText()).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("SEC-04 / UC-7, UC-25, FR-24, FR-26: GET /api/requests/{id}/risk с organizationId чужой организации → "
            + "403 ACCESS_DENIED без оценки риска; в своей организации параметр разрешён")
    void foreignOrganizationParameterIsForbiddenForRisk() throws Exception {
        TestOrg own = newOrganization();
        TestOrg foreign = newOrganization();
        UUID ownId = newRequest(own, 1000);
        UUID foreignId = newRequest(foreign, 1000);

        MvcResult rejected = getJson(own.as("DISPATCHER"),
                "/api/requests/" + foreignId + "/risk?organizationId=" + foreign.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(FOREIGN_ORG))
                .andReturn();
        assertThat(rejected.getResponse().getContentAsString()).doesNotContain(foreignId.toString())
                .doesNotContain("threatSum");

        getJson(own.as("DISPATCHER"), "/api/requests/" + ownId + "/risk?organizationId=" + own.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(ownId.toString()))
                .andExpect(jsonPath("$.score").isNumber());
    }

    @Test
    @DisplayName("SEC-05 / UC-25, FR-25: GET /api/requests/{id}/status под суперпользователем без organizationId → "
            + "400 с причиной; с выбранной организацией — 200 и статус заявки")
    void superuserNeedsOrganizationForStatus() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession admin = superuser();

        getJson(admin, "/api/requests/" + requestId + "/status")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));

        getJson(admin, "/api/requests/" + requestId + "/status?organizationId=" + org.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestId").value(requestId.toString()))
                .andExpect(jsonPath("$.status").value("DRAFT"));
    }

    @Test
    @DisplayName("SEC-06 / UC-25, FR-25: GET /api/requests/{id}/status-history под суперпользователем без organizationId → "
            + "400 с причиной; с выбранной организацией — 200 и история заявки")
    void superuserNeedsOrganizationForStatusHistory() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession admin = superuser();

        getJson(admin, "/api/requests/" + requestId + "/status-history")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(SUPERUSER_NEEDS_ORG));

        JsonNode history = body(getJson(admin,
                "/api/requests/" + requestId + "/status-history?organizationId=" + org.id())
                .andExpect(status().isOk()));
        assertThat(history).hasSize(1);
        assertThat(history.get(0).get("toStatus").asText()).isEqualTo("DRAFT");
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }
}
