package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import com.karavany.organization.domain.SubscriptionStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-10…INT-29: вход, сессия, роли и изоляция организаций (UC-25, FR-24…FR-27, FR-30, UC-27, UC-34).
 *
 * <p>Контракты: {@code /api/auth/login|logout|me}, перехватчик сессии на каждом запросе {@code /api/**},
 * единый формат отказов {@code 401 UNAUTHENTICATED} / {@code 403 ACCESS_DENIED}, публичный {@code /api/health}.
 * Каждый тест заводит свою организацию; общий суперпользователь admin только читается.
 */
class AuthAccessIntegrationTest extends IntegrationTestBase {

    private static final String INVALID_CREDENTIALS = "Неверный логин или пароль";
    private static final String LOGIN_REQUIRED = "Требуется вход в систему";
    /** Ключ контекста пользователя в HTTP-сессии (SessionUser.ATTRIBUTE). */
    private static final String PRINCIPAL_ATTRIBUTE = "karavany.principal";

    @Autowired
    private MongoTemplate mongo;

    // ------------------------------------------------------------------ вход (UC-25, FR-26)

    @Test
    @DisplayName("INT-10 / UC-25, FR-26 — успешный вход (логин без учёта регистра и пробелов по краям): контекст пользователя в теле, "
            + "новая сессия вместо прежней, last_login_at и событие LOGIN_SUCCEEDED записаны")
    void successfulLoginCreatesSessionAndRecordsLogin() throws Exception {
        TestOrg org = newOrganization();
        UUID masterId = org.userId("CARAVAN_MASTER");
        String login = org.login("CARAVAN_MASTER");
        // Прежняя сессия того же пользователя: повторный вход обязан выдать новую (защита от фиксации сессии).
        MockHttpSession previous = org.as("CARAVAN_MASTER");
        jdbc.update("update app_user set last_login_at = null where id = ?", masterId);
        long succeededBefore = audit("LOGIN_SUCCEEDED", login);
        Instant before = Instant.now().minusSeconds(1);

        MvcResult result = postJson(previous, "/api/auth/login",
                Map.of("login", "  " + login.toUpperCase(Locale.ROOT) + " ", "password", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(masterId.toString()))
                .andExpect(jsonPath("$.login").value(login))
                .andExpect(jsonPath("$.fullName").value("CARAVAN_MASTER " + org.name()))
                .andExpect(jsonPath("$.role").value("CARAVAN_MASTER"))
                .andExpect(jsonPath("$.roleLabel").value("Караван-мастер"))
                .andExpect(jsonPath("$.organizationId").value(org.id().toString()))
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andReturn();

        // Сессия создана, в ней контекст пользователя, и по ней открываются защищённые запросы.
        MockHttpSession session = (MockHttpSession) result.getRequest().getSession(false);
        assertThat(session).isNotNull().isNotSameAs(previous);
        assertThat(session.getAttribute(PRINCIPAL_ATTRIBUTE)).isNotNull();
        assertThat(previous.isInvalid()).isTrue();
        getJson(previous, "/api/auth/me").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        getJson(session, "/api/auth/me").andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(masterId.toString()));
        getJson(session, "/api/requests").andExpect(status().isOk());

        Timestamp lastLogin = lastLogin(masterId);
        assertThat(lastLogin).isNotNull();
        assertThat(lastLogin.toInstant()).isAfterOrEqualTo(before);
        assertThat(audit("LOGIN_SUCCEEDED", login)).isEqualTo(succeededBefore + 1);
    }

    @Test
    @DisplayName("INT-11 / UC-25 альт. 3а, FR-26 — неверный пароль: 401 UNAUTHENTICATED без сессии, LOGIN_FAILED/BAD_PASSWORD в аудите, last_login_at не меняется")
    void wrongPasswordIsRejectedAndAudited() throws Exception {
        TestOrg org = newOrganization();
        String login = org.login("WAREHOUSE_KEEPER");
        Timestamp lastLoginBefore = lastLogin(org.userId("WAREHOUSE_KEEPER"));

        MvcResult result = postJson(null, "/api/auth/login", Map.of("login", login, "password", "Wrong-" + PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value(INVALID_CREDENTIALS))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(audit("LOGIN_FAILED", login, "BAD_PASSWORD")).isEqualTo(1);
        assertThat(lastLogin(org.userId("WAREHOUSE_KEEPER"))).isEqualTo(lastLoginBefore);
    }

    @Test
    @DisplayName("INT-12 / UC-25 альт. 3а, FR-26 — неизвестный логин даёт тот же ответ, что и неверный пароль: перебрать логины по ответу нельзя")
    void unknownLoginIsIndistinguishableFromWrongPassword() throws Exception {
        TestOrg org = newOrganization();

        MvcResult wrongPassword = postJson(null, "/api/auth/login",
                Map.of("login", org.login("GUARD"), "password", "Wrong-" + PASSWORD))
                .andExpect(status().isUnauthorized()).andReturn();
        MvcResult unknownLogin = postJson(null, "/api/auth/login",
                Map.of("login", unique("ghost"), "password", PASSWORD))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value(INVALID_CREDENTIALS))
                .andReturn();

        assertThat(unknownLogin.getResponse().getContentAsString())
                .isEqualTo(wrongPassword.getResponse().getContentAsString());
        assertThat(unknownLogin.getRequest().getSession(false)).isNull();
    }

    @Test
    @DisplayName("INT-13 / UC-25 альт. 3а, FR-26 — попытка входа под неизвестным логином фиксируется в аудите как LOGIN_FAILED")
    void unknownLoginAttemptIsAudited() throws Exception {
        String ghost = unique("ghost");

        postJson(null, "/api/auth/login", Map.of("login", ghost, "password", PASSWORD))
                .andExpect(status().isUnauthorized());

        assertThat(audit("LOGIN_FAILED", ghost)).isEqualTo(1);
    }

    static Stream<Arguments> blankCredentials() {
        return Stream.of(
                Arguments.of("пустой логин", Map.of("login", "", "password", PASSWORD)),
                Arguments.of("логин из пробелов", Map.of("login", "   ", "password", PASSWORD)),
                Arguments.of("пустой пароль", Map.of("login", "admin", "password", "")),
                Arguments.of("поля не переданы", Map.of()));
    }

    @ParameterizedTest(name = "INT-14 / UC-25 альт. 3а, FR-26 — {0}: 401 «Неверный логин или пароль» без сессии")
    @MethodSource("blankCredentials")
    @DisplayName("INT-14 / UC-25 альт. 3а, FR-26 — пустые логин или пароль отклоняются тем же отказом без сессии")
    void blankCredentialsAreRejected(String caseName, Map<String, Object> payload) throws Exception {
        MvcResult result = postJson(null, "/api/auth/login", payload)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value(INVALID_CREDENTIALS))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).as(caseName).isNull();
    }

    @Test
    @DisplayName("INT-15 / UC-25 альт. 3б, FR-30 — деактивированная учётная запись не входит: 403 ACCESS_DENIED без сессии, LOGIN_FAILED/INACTIVE в аудите")
    void deactivatedUserCannotLogIn() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        String login = org.login("GUARD");
        mvc.perform(post("/api/users/" + guardId + "/deactivate").session(org.as("DISPATCHER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        Timestamp lastLoginBefore = lastLogin(guardId);

        MvcResult result = postJson(null, "/api/auth/login", Map.of("login", login, "password", PASSWORD))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("Учётная запись деактивирована"))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(audit("LOGIN_FAILED", login, "INACTIVE")).isEqualTo(1);
        assertThat(lastLogin(guardId)).isEqualTo(lastLoginBefore);
    }

    @ParameterizedTest(name = "INT-16 / UC-25, UC-34, FR-25 — подписка {0}: вход отклонён 403, причина в аудите")
    @ValueSource(strings = {"BLOCKED", "EXPIRED"})
    @DisplayName("INT-16 / UC-25, UC-34, FR-25 — вход в организацию с заблокированной или истёкшей подпиской отклоняется: 403 без сессии, LOGIN_FAILED/SUBSCRIPTION_* в аудите")
    void loginIsRejectedWithoutActiveSubscription(String subscription) throws Exception {
        TestOrg org = newOrganization();
        String login = org.login("DISPATCHER");
        if (subscription.equals("BLOCKED")) {
            patchAs(superuser(), "/api/organizations/" + org.id() + "/subscription", Map.of("action", "BLOCK"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BLOCKED"));
        } else {
            // Срок в прошлом через API не задать (UC-34, 5а) — истечение моделируется датой окончания вчера.
            jdbc.update("update organization set subscription_status = 'ACTIVE', subscription_period_end = ? where id = ?",
                    java.sql.Date.valueOf(LocalDate.now().minusDays(1)), org.id());
        }
        String label = SubscriptionStatus.valueOf(subscription).label().toLowerCase();

        MvcResult result = postJson(null, "/api/auth/login", Map.of("login", login, "password", PASSWORD))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value("Подписка организации: " + label
                        + ". Обратитесь к администратору платформы"))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
        assertThat(audit("LOGIN_FAILED", login, "SUBSCRIPTION_" + subscription)).isEqualTo(1);
    }

    // ------------------------------------------------------------------ выход и текущий пользователь

    @Test
    @DisplayName("INT-17 / UC-25, FR-26 — выход: 204, сессия погашена, следующий /me и защищённый запрос по ней дают 401, "
            + "LOGGED_OUT в аудите ровно один раз; повторный выход и выход без сессии — 204 без записи в аудит")
    void logoutInvalidatesSession() throws Exception {
        TestOrg org = newOrganization();
        MockHttpSession session = org.as("DISPATCHER");

        mvc.perform(post("/api/auth/logout").session(session)).andExpect(status().isNoContent());

        assertThat(session.isInvalid()).isTrue();
        getJson(session, "/api/auth/me").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        getJson(session, "/api/requests").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertThat(audit("LOGGED_OUT", org.login("DISPATCHER"))).isEqualTo(1);

        // Повтор по погашенной сессии и выход без сессии не ошибка, но и не новое событие выхода.
        mvc.perform(post("/api/auth/logout").session(session)).andExpect(status().isNoContent());
        MvcResult anonymous = mvc.perform(post("/api/auth/logout")).andExpect(status().isNoContent()).andReturn();
        assertThat(anonymous.getRequest().getSession(false)).isNull();
        assertThat(audit("LOGGED_OUT", org.login("DISPATCHER"))).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-18 / UC-25, FR-24, FR-25 — /me возвращает контекст сессии: роль и организацию сотрудника, у суперпользователя организации нет")
    void meReturnsSessionContext() throws Exception {
        TestOrg org = newOrganization();

        getJson(org.as("DISPATCHER"), "/api/auth/me").andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(org.userId("DISPATCHER").toString()))
                .andExpect(jsonPath("$.login").value(org.login("DISPATCHER")))
                .andExpect(jsonPath("$.fullName").value("Диспетчер " + org.name()))
                .andExpect(jsonPath("$.role").value("DISPATCHER"))
                .andExpect(jsonPath("$.roleLabel").value("Диспетчер"))
                .andExpect(jsonPath("$.organizationId").value(org.id().toString()));

        JsonNode admin = body(getJson(superuser(), "/api/auth/me").andExpect(status().isOk()));
        assertThat(admin.get("role").asText()).isEqualTo("SUPERUSER");
        assertThat(admin.get("login").asText()).isEqualTo("admin");
        assertThat(admin.hasNonNull("organizationId")).isFalse();
    }

    @Test
    @DisplayName("INT-19 / UC-25, UC-27 — /me после смены роли отдаёт новую роль из БД без повторного входа")
    void meReflectsRoleChange() throws Exception {
        TestOrg org = newOrganization();
        UUID medicId = org.userId("MEDIC");
        MockHttpSession medic = org.as("MEDIC");
        getJson(medic, "/api/auth/me").andExpect(status().isOk()).andExpect(jsonPath("$.role").value("MEDIC"));

        patchAs(org.as("DISPATCHER"), "/api/users/" + medicId + "/role", Map.of("role", "GUARD"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("GUARD"));

        getJson(medic, "/api/auth/me").andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(medicId.toString()))
                .andExpect(jsonPath("$.role").value("GUARD"))
                .andExpect(jsonPath("$.roleLabel").value("Охранник"));
        assertThat(jdbc.queryForObject("select role from app_user where id = ?", String.class, medicId))
                .isEqualTo("GUARD");
    }

    // ------------------------------------------------------------------ 401 / 403 на защищённых эндпоинтах

    @ParameterizedTest(name = "INT-20 / UC-25, FR-26 — {0} {1} без сессии → 401 UNAUTHENTICATED")
    @CsvSource({
            "GET, /api/auth/me",
            "GET, /api/requests",
            "POST, /api/requests",
            "GET, /api/requests/registry",
            "GET, /api/requests/00000000-0000-0000-0000-000000000001",
            "PUT, /api/requests/00000000-0000-0000-0000-000000000001/cargo-value",
            "GET, /api/requests/00000000-0000-0000-0000-000000000001/preparation",
            "POST, /api/requests/00000000-0000-0000-0000-000000000001/events",
            "GET, /api/requests/00000000-0000-0000-0000-000000000001/status-history",
            "POST, /api/requests/00000000-0000-0000-0000-000000000001/status",
            "PUT, /api/requests/00000000-0000-0000-0000-000000000001/team",
            "GET, /api/requests/incident-notices",
            "GET, /api/organizations",
            "POST, /api/organizations",
            "PATCH, /api/organizations/00000000-0000-0000-0000-000000000001/subscription",
            "GET, /api/users",
            "POST, /api/users",
            "PATCH, /api/users/00000000-0000-0000-0000-000000000001/role",
            "POST, /api/users/00000000-0000-0000-0000-000000000001/deactivate",
            "PATCH, /api/users/me",
            "GET, /api/routes",
            "GET, /api/checkpoints",
            "GET, /api/staff"
    })
    @DisplayName("INT-20 / UC-25, FR-26 — запрос к защищённому API без сессии отклоняется 401 UNAUTHENTICATED")
    void protectedEndpointsRequireSession(String method, String url) throws Exception {
        mvc.perform(request(HttpMethod.valueOf(method), url).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value(LOGIN_REQUIRED));
    }

    static Stream<Arguments> forbiddenOperations() {
        return Stream.of(
                Arguments.of("WAREHOUSE_KEEPER", "POST", "/api/requests"),
                Arguments.of("DISPATCHER", "GET", "/api/organizations"),
                Arguments.of("DISPATCHER", "POST", "/api/organizations"),
                Arguments.of("DISPATCHER", "PATCH", "/api/organizations/{org}/subscription"),
                Arguments.of("CARAVAN_MASTER", "GET", "/api/requests/registry?scope=COMPLETED"),
                Arguments.of("GUARD", "POST", "/api/users"),
                Arguments.of("GUARD", "PATCH", "/api/users/{medic}/role"),
                Arguments.of("MEDIC", "POST", "/api/users/{guard}/deactivate"));
    }

    @ParameterizedTest(name = "INT-21 / UC-25, FR-25, FR-26 — {0}: {1} {2} → 403 ACCESS_DENIED")
    @MethodSource("forbiddenOperations")
    @DisplayName("INT-21 / UC-25, FR-25, FR-26 — операция вне полномочий роли отклоняется 403 ACCESS_DENIED, хранилище не меняется")
    void operationOutsideRoleIsForbidden(String role, String method, String urlTemplate) throws Exception {
        TestOrg org = newOrganization();
        String marker = unique("forbidden").toLowerCase();
        String url = urlTemplate.replace("{org}", org.id().toString())
                .replace("{medic}", org.userId("MEDIC").toString())
                .replace("{guard}", org.userId("GUARD").toString());

        mvc.perform(request(HttpMethod.valueOf(method), url).session(org.as(role))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(payloadFor(urlTemplate, marker))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));

        assertThat(countRequests(org.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from app_user where organization_id = ?", Integer.class, org.id()))
                .isEqualTo(FIELD_ROLES.size());
        assertThat(jdbc.queryForObject("select count(*) from app_user where login = ?", Integer.class, marker)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from organization where name = ?", Integer.class, marker)).isZero();
        assertThat(jdbc.queryForObject("select subscription_status from organization where id = ?", String.class, org.id()))
                .isEqualTo("ACTIVE");
        // Роли и активность сотрудников организации не изменились.
        assertThat(jdbc.queryForObject("select count(*) from app_user where organization_id = ? and active",
                Integer.class, org.id())).isEqualTo(FIELD_ROLES.size());
        for (String fieldRole : FIELD_ROLES) {
            assertThat(jdbc.queryForObject("select role from app_user where id = ?", String.class, org.userId(fieldRole)))
                    .as(fieldRole).isEqualTo(fieldRole);
        }
    }

    // ------------------------------------------------------------------ изоляция организаций (FR-24)

    @Test
    @DisplayName("INT-22 / UC-3, UC-25, FR-24 — диспетчер не видит заявку чужой организации: карточка 404, в списке только свои заявки")
    void foreignRequestIsInvisible() throws Exception {
        TestOrg orgA = newOrganization();
        TestOrg orgB = newOrganization();
        UUID ownId = newRequest(orgA, 500);
        UUID foreignId = newRequest(orgB, 1000);

        MvcResult detail = getJson(orgA.as("DISPATCHER"), "/api/requests/" + foreignId)
                .andExpect(status().isNotFound()).andReturn();
        assertThat(detail.getResponse().getContentAsString())
                .doesNotContain(foreignId.toString()).doesNotContain(orgB.id().toString());

        JsonNode list = body(getJson(orgA.as("DISPATCHER"), "/api/requests").andExpect(status().isOk()));
        List<String> ids = new ArrayList<>();
        list.forEach(node -> ids.add(node.get("id").asText()));
        assertThat(ids).contains(ownId.toString()).doesNotContain(foreignId.toString());
    }

    @Test
    @DisplayName("INT-23 / UC-4, UC-25, FR-24 — диспетчер не меняет заявку чужой организации: 404, стоимость груза и статус в БД прежние")
    void foreignRequestCannotBeModified() throws Exception {
        TestOrg orgA = newOrganization();
        TestOrg orgB = newOrganization();
        UUID foreignId = newRequest(orgB, 1000);

        mvc.perform(put("/api/requests/" + foreignId + "/cargo-value").session(orgA.as("DISPATCHER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("cargoValueCaps", 5000))))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForObject("select cargo_value_caps from caravan_request where id = ?", Integer.class, foreignId))
                .isEqualTo(1000);
        assertThat(jdbc.queryForObject("select organization_id from caravan_request where id = ?", UUID.class, foreignId))
                .isEqualTo(orgB.id());
        getJson(orgB.as("DISPATCHER"), "/api/requests/" + foreignId).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.cargoValueCaps").value(1000))
                .andExpect(jsonPath("$.request.status").value("DRAFT"));
    }

    @Test
    @DisplayName("INT-24 / UC-25, FR-24 — параметр organizationId чужой организации у сотрудника отклоняется 403 ACCESS_DENIED")
    void foreignOrganizationParameterIsForbidden() throws Exception {
        TestOrg orgA = newOrganization();
        TestOrg orgB = newOrganization();
        UUID foreignId = newRequest(orgB, 1000);
        String foreignOrg = "organizationId=" + orgB.id();

        for (String url : List.of("/api/requests?" + foreignOrg, "/api/requests/" + foreignId + "?" + foreignOrg,
                "/api/requests/registry?" + foreignOrg, "/api/users?" + foreignOrg)) {
            MvcResult result = getJson(orgA.as("DISPATCHER"), url)
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                    .andExpect(jsonPath("$.message").value("Нет доступа к данным чужой организации"))
                    .andReturn();
            assertThat(result.getResponse().getContentAsString()).as(url).doesNotContain(foreignId.toString());
        }
    }

    @Test
    @DisplayName("INT-25 / UC-25, FR-24, FR-25 — суперпользователь без organizationId получает 400, с выбранной организацией видит её данные")
    void superuserMustChooseOrganization() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        MockHttpSession admin = superuser();

        getJson(admin, "/api/requests").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Суперпользователь должен указать организацию"));
        getJson(admin, "/api/requests/" + requestId).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Суперпользователь должен указать организацию"));

        JsonNode list = body(getJson(admin, "/api/requests?organizationId=" + org.id()).andExpect(status().isOk()));
        List<String> ids = new ArrayList<>();
        list.forEach(node -> ids.add(node.get("id").asText()));
        assertThat(ids).containsExactly(requestId.toString());
        getJson(admin, "/api/requests/" + requestId + "?organizationId=" + org.id()).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.organizationId").value(org.id().toString()));
    }

    // ------------------------------------------------------------------ изменения действуют на открытую сессию

    @Test
    @DisplayName("INT-26 / UC-28, FR-30 — деактивация действует сразу: /me и защищённый запрос по уже открытой сессии дают 401, сессия погашена")
    void deactivationRevokesOpenSession() throws Exception {
        TestOrg org = newOrganization();
        UUID guardId = org.userId("GUARD");
        MockHttpSession guard = org.as("GUARD");
        getJson(guard, "/api/requests").andExpect(status().isOk());

        mvc.perform(post("/api/users/" + guardId + "/deactivate").session(org.as("DISPATCHER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false));
        assertThat(jdbc.queryForObject("select active from app_user where id = ?", Boolean.class, guardId)).isFalse();

        // /api/auth/me перепроверяет учётку сам (вне перехватчика) и тоже отказывает.
        getJson(guard, "/api/auth/me").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Учётная запись деактивирована"));
        getJson(guard, "/api/requests").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Учётная запись деактивирована"));
        assertThat(guard.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("INT-27 / UC-27, FR-26 — смена роли действует сразу: кладовщику отказано в создании заявки, после назначения диспетчером та же сессия создаёт заявку")
    void roleChangeAppliesToOpenSession() throws Exception {
        TestOrg org = newOrganization();
        UUID keeperId = org.userId("WAREHOUSE_KEEPER");
        MockHttpSession keeper = org.as("WAREHOUSE_KEEPER");

        postJson(keeper, "/api/requests", requestPayload()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        assertThat(countRequests(org.id())).isZero();

        patchAs(org.as("DISPATCHER"), "/api/users/" + keeperId + "/role", Map.of("role", "DISPATCHER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("DISPATCHER"));

        postJson(keeper, "/api/requests", requestPayload()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.organizationId").value(org.id().toString()));
        assertThat(countRequests(org.id())).isEqualTo(1);
    }

    @ParameterizedTest(name = "INT-28 / UC-34, FR-25 — подписка {0}: открытая сессия получает 403, после активации доступ возвращается")
    @ValueSource(strings = {"BLOCKED", "EXPIRED"})
    @DisplayName("INT-28 / UC-34, FR-25 — блокировка или истечение подписки закрывает доступ уже открытой сессии (403 ACCESS_DENIED), "
            + "данные организации сохраняются, после активации та же сессия снова работает")
    void inactiveSubscriptionClosesOpenSession(String subscription) throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 700);
        MockHttpSession dispatcher = org.as("DISPATCHER");
        getJson(dispatcher, "/api/requests").andExpect(status().isOk());
        MockHttpSession admin = superuser();

        if (subscription.equals("BLOCKED")) {
            patchAs(admin, "/api/organizations/" + org.id() + "/subscription", Map.of("action", "BLOCK"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.organizationId").value(org.id().toString()))
                    .andExpect(jsonPath("$.status").value("BLOCKED"))
                    .andExpect(jsonPath("$.statusLabel").value("Заблокирована"));
            assertThat(jdbc.queryForObject("select subscription_status from organization where id = ?",
                    String.class, org.id())).isEqualTo("BLOCKED");
        } else {
            // Срок в прошлом через API не задать (UC-34, 5а) — истечение моделируется датой окончания вчера.
            jdbc.update("update organization set subscription_status = 'ACTIVE', subscription_period_end = ? where id = ?",
                    java.sql.Date.valueOf(LocalDate.now().minusDays(1)), org.id());
        }

        String expected = "Подписка организации: " + SubscriptionStatus.valueOf(subscription).label().toLowerCase()
                + ". Обратитесь к администратору платформы";
        getJson(dispatcher, "/api/requests").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(expected));
        getJson(dispatcher, "/api/auth/me").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"))
                .andExpect(jsonPath("$.message").value(expected));
        // 403 по подписке не гасит сессию и не удаляет данные организации.
        assertThat(dispatcher.isInvalid()).isFalse();
        assertThat(countRequests(org.id())).isEqualTo(1);

        String periodEnd = LocalDate.now().plusDays(30).toString();
        patchAs(admin, "/api/organizations/" + org.id() + "/subscription",
                Map.of("action", "ACTIVATE", "periodEnd", periodEnd))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.periodEnd").value(periodEnd));
        assertThat(jdbc.queryForObject("select subscription_status from organization where id = ?",
                String.class, org.id())).isEqualTo("ACTIVE");

        getJson(dispatcher, "/api/requests/" + requestId).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.id").value(requestId.toString()));
    }

    @Test
    @DisplayName("INT-29 / UC-25 — /api/health доступен без сессии и сессию не создаёт")
    void healthIsPublic() throws Exception {
        MvcResult result = getJson(null, "/api/health").andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("karavany"))
                .andExpect(jsonPath("$.status").value("ok"))
                .andReturn();

        assertThat(result.getRequest().getSession(false)).isNull();
    }

    // ------------------------------------------------------------------ помощники

    private ResultActions patchAs(MockHttpSession session, String url, Object payload) throws Exception {
        return mvc.perform(patch(url).session(session).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(payload)));
    }

    private Map<String, Object> requestPayload() {
        return Map.of("origin", "Primm", "destination", "Novac",
                "departureDate", LocalDate.now().plusDays(3).toString(), "cargoDescription", "Ящики",
                "cargoValueCaps", 1000, "routeId", TEMPLATE_PRIMM_NOVAC, "departureTime", "08:00");
    }

    /** Допустимое тело запрещённой операции: отказ должен прийти по роли, а не по содержимому. */
    private Map<String, Object> payloadFor(String urlTemplate, String marker) {
        Map<String, Object> payload = new HashMap<>();
        switch (urlTemplate) {
            case "/api/requests" -> payload.putAll(requestPayload());
            case "/api/organizations" -> {
                payload.put("name", marker);
                payload.put("subscriptionTier", "STANDARD");
            }
            case "/api/organizations/{org}/subscription" -> payload.put("action", "BLOCK");
            case "/api/users/{medic}/role" -> payload.put("role", "DISPATCHER");
            case "/api/users" -> {
                payload.put("fullName", "Новый сотрудник");
                payload.put("role", "GUARD");
                payload.put("login", marker);
                payload.put("initialPassword", PASSWORD);
            }
            default -> {
                // GET-запросы и деактивация тела не требуют.
            }
        }
        return payload;
    }

    private Integer countRequests(UUID organizationId) {
        return jdbc.queryForObject("select count(*) from caravan_request where organization_id = ?",
                Integer.class, organizationId);
    }

    private Timestamp lastLogin(UUID userId) {
        return jdbc.queryForObject("select last_login_at from app_user where id = ?", Timestamp.class, userId);
    }

    private long audit(String type, String login) {
        return mongo.count(Query.query(Criteria.where("type").is(type).and("details.login").is(login)),
                AuditEvent.class);
    }

    private long audit(String type, String login, String reason) {
        return mongo.count(Query.query(Criteria.where("type").is(type).and("details.login").is(login)
                .and("details.reason").is(reason)), AuditEvent.class);
    }
}
