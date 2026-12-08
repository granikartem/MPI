package com.karavany.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Общая основа интеграционных тестов (TestPlan 5.2.8): PostgreSQL 16 и MongoDB 7 в Testcontainers,
 * Wasteland Intel и NCR — WireMock. Контейнеры и заглушка поднимаются один раз на весь прогон,
 * миграции Flyway применяются при старте контекста; данные каждый тест создаёт сам (своя организация).
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class IntegrationTestBase {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(DockerImageName.parse("postgres:16"))
            .withDatabaseName("karavany").withUsername("karavany").withPassword("karavany");
    static final MongoDBContainer MONGO = new MongoDBContainer(DockerImageName.parse("mongo:7"));
    /** Одна заглушка для обеих внешних систем; сценарии переопределяются в тесте и сбрасываются перед каждым. */
    protected static final WireMockServer EXTERNAL = new WireMockServer(WireMockConfiguration.options()
            .dynamicPort().usingFilesUnderDirectory("../mock-integrations").globalTemplating(true));

    static {
        POSTGRES.start();
        MONGO.start();
        EXTERNAL.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.mongodb.uri", () -> MONGO.getReplicaSetUrl("karavany"));
        registry.add("intel.base-url", EXTERNAL::baseUrl);
        registry.add("ncr.base-url", EXTERNAL::baseUrl);
    }

    @Autowired
    protected JdbcTemplate jdbc;

    @BeforeEach
    void resetExternalSystems() {
        EXTERNAL.resetAll();
    }

    // ------------------------------------------------------------------ общие помощники

    /** Шаблон маршрута «Primm → Novac» из миграции V2: участки PRIMM-NIPTON и NIPTON-NOVAC, 95 км. */
    protected static final UUID TEMPLATE_PRIMM_NOVAC = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002");
    /** Шаблон «Goodsprings → New Vegas» из миграции V2: четыре участка. */
    protected static final UUID TEMPLATE_GOODSPRINGS_NEW_VEGAS = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000001");
    protected static final String PASSWORD = "Passw0rd-test";

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected ObjectMapper json;

    /** Организация с сотрудниками всех полевых ролей; всё создано через REST под суперпользователем. */
    public record TestOrg(UUID id, String name, Map<String, UUID> userIds, Map<String, String> logins,
                          Map<String, MockHttpSession> sessions) {
        public MockHttpSession as(String role) {
            return sessions.get(role);
        }

        public UUID userId(String role) {
            return userIds.get(role);
        }

        public String login(String role) {
            return logins.get(role);
        }
    }

    protected static final java.util.List<String> FIELD_ROLES =
            java.util.List.of("DISPATCHER", "WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC");

    protected static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected JsonNode body(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    protected JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    protected ResultActions postJson(MockHttpSession session, String url, Object payload) throws Exception {
        var request = post(url).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload));
        return mvc.perform(session == null ? request : request.session(session));
    }

    protected ResultActions getJson(MockHttpSession session, String url) throws Exception {
        var request = get(url);
        return mvc.perform(session == null ? request : request.session(session));
    }

    /** Вход по логину и паролю; возвращает сессию, в которой лежит контекст пользователя. */
    protected MockHttpSession login(String login, String password) throws Exception {
        MvcResult result = postJson(null, "/api/auth/login", Map.of("login", login, "password", password))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    /** Стартовый суперпользователь из миграции V7 (admin / admin); пароль в тестах не меняется. */
    protected MockHttpSession superuser() throws Exception {
        return login("admin", "admin");
    }

    /** Создаёт организацию с диспетчером, кладовщиком, караван-мастером, охранником и медиком. */
    protected TestOrg newOrganization() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Орг");
        String dispatcherLogin = unique("disp");
        JsonNode created = body(postJson(admin, "/api/organizations", Map.of("name", name, "subscriptionTier", "STANDARD",
                "firstDispatcher", Map.of("fullName", "Диспетчер " + name, "login", dispatcherLogin,
                        "initialPassword", PASSWORD, "contactChannel", "tg")))
                .andExpect(status().isCreated()));
        UUID orgId = UUID.fromString(created.get("id").asText());
        Map<String, UUID> ids = new java.util.LinkedHashMap<>();
        Map<String, String> logins = new java.util.LinkedHashMap<>();
        Map<String, MockHttpSession> sessions = new java.util.LinkedHashMap<>();
        ids.put("DISPATCHER", UUID.fromString(created.get("firstDispatcher").get("id").asText()));
        logins.put("DISPATCHER", dispatcherLogin);
        for (String role : FIELD_ROLES) {
            if (role.equals("DISPATCHER")) {
                continue;
            }
            String login = unique(role.toLowerCase().substring(0, 4));
            JsonNode user = body(postJson(admin, "/api/users", Map.of("organizationId", orgId, "fullName", role + " " + name,
                    "role", role, "login", login, "initialPassword", PASSWORD)).andExpect(status().isCreated()));
            ids.put(role, UUID.fromString(user.get("id").asText()));
            logins.put(role, login);
        }
        for (String role : FIELD_ROLES) {
            sessions.put(role, login(logins.get(role), PASSWORD));
        }
        return new TestOrg(orgId, name, ids, logins, sessions);
    }

    /** Заявка диспетчера по шаблону «Primm → Novac»; возвращает идентификатор заявки. */
    protected UUID newRequest(TestOrg org, int cargoValueCaps) throws Exception {
        JsonNode created = body(postJson(org.as("DISPATCHER"), "/api/requests", Map.of("origin", "Primm",
                "destination", "Novac", "departureDate", LocalDate.now().plusDays(3).toString(),
                "cargoDescription", "Ящики", "cargoValueCaps", cargoValueCaps, "routeId", TEMPLATE_PRIMM_NOVAC,
                "departureTime", "08:00")).andExpect(status().isCreated()));
        return UUID.fromString(created.get("id").asText());
    }
}
