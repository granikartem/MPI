package com.karavany.security;

import com.karavany.audit.AuditEvent;
import com.karavany.integration.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SEC-13: POST /api/users/{id}/activate без сессии (TestPlan 5.2.9, UC-25, UC-28, FR-26, FR-30; пробел п. 5
 * «Известные пробелы покрытия»). Анонимный запрос отклоняется перехватчиком сессии до контроллера: 401
 * UNAUTHENTICATED, учётная запись остаётся деактивированной, аудита USER_ACTIVATED нет. Парный разрешающий
 * случай — диспетчер своей организации активирует сотрудника.
 */
class UserActivationAccessTest extends IntegrationTestBase {

    @Autowired
    private MongoTemplate mongo;

    @Test
    @DisplayName("SEC-13 / UC-25, UC-28, FR-26, FR-30: POST /api/users/{id}/activate без сессии → 401 UNAUTHENTICATED, "
            + "учётка остаётся деактивированной и аудита USER_ACTIVATED нет; диспетчер организации затем активирует")
    void anonymousCannotActivateUser() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");

        postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/deactivate", Map.of())
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        assertThat(active(guardId)).isFalse();
        assertThat(auditCount(org, "USER_DEACTIVATED")).isEqualTo(1);

        // Без сессии — 401; контроллер и сервис не вызываются, состояние и аудит не меняются.
        postJson(null, "/api/users/" + guardId + "/activate", Map.of())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Требуется вход в систему"));
        assertThat(active(guardId)).isFalse();
        assertThat(auditCount(org, "USER_ACTIVATED")).isZero();

        // Парный разрешающий случай: диспетчер активирует сотрудника своей организации.
        postJson(org.as("DISPATCHER"), "/api/users/" + guardId + "/activate", Map.of())
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(true));
        assertThat(active(guardId)).isTrue();
        assertThat(auditCount(org, "USER_ACTIVATED")).isEqualTo(1);
    }

    private Boolean active(UUID userId) {
        return jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, userId);
    }

    private long auditCount(TestOrg org, String type) {
        return mongo.count(Query.query(Criteria.where("organizationId").is(org.id()).and("type").is(type)),
                AuditEvent.class);
    }
}
