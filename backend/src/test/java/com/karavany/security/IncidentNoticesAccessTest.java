package com.karavany.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.integration.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SEC-14: лента инцидентов недоступна суперпользователю (TestPlan 5.2.9, UC-19, UC-25, FR-19, FR-25; пробел п. 4
 * «Известные пробелы покрытия»). GET /api/requests/incident-notices требует роль диспетчера и читает только
 * организацию сессии: суперпользователь получает 403 ACCESS_DENIED и без organizationId, и с ним, а диспетчер
 * своей организации — 200.
 */
class IncidentNoticesAccessTest extends IntegrationTestBase {

    @Test
    @DisplayName("SEC-14 / UC-19, UC-25, FR-19, FR-25: GET /api/requests/incident-notices под суперпользователем → "
            + "403 ACCESS_DENIED (с organizationId и без), лента не раскрывается; диспетчер организации получает 200")
    void superuserCannotReadIncidentNotices() throws Exception {
        TestOrg org = newOrganization();
        newRequest(org, 1000);
        MockHttpSession admin = superuser();

        getJson(admin, "/api/requests/incident-notices")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("Действие недоступно для роли «Суперпользователь»"));
        getJson(admin, "/api/requests/incident-notices?organizationId=" + org.id())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        JsonNode notices = body(getJson(org.as("DISPATCHER"), "/api/requests/incident-notices")
                .andExpect(status().isOk()));
        assertThat(notices.isArray()).isTrue();
        assertThat(notices).isEmpty();
    }
}
