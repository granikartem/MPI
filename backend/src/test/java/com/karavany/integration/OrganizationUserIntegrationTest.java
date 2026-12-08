package com.karavany.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.audit.AuditEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * INT-30…INT-59: организации и учётные записи (UC-26…UC-34, FR-24, FR-25, FR-27…FR-35).
 *
 * <p>Контроллеры {@code OrganizationController} и {@code UserController}: штатный и каждый ошибочный
 * ответ, состояние в PostgreSQL (организация, пользователь, хэш пароля, флаги) и аудит в MongoDB.
 * Каждый тест заводит собственную организацию и не зависит от остальных.
 */
class OrganizationUserIntegrationTest extends IntegrationTestBase {

    @Autowired
    private MongoTemplate mongo;

    /** Организация с единственным диспетчером и его сессией. */
    private record Org(UUID id, String name, UUID dispatcherId, String dispatcherLogin, MockHttpSession dispatcher) {
    }

    /** Сотрудник, созданный диспетчером; пароль — {@link #PASSWORD}. */
    private record Member(UUID id, String login) {
    }

    // ================================================================== UC-32: создание организации

    @Test
    @DisplayName("INT-30 / UC-32, FR-25, FR-27 — организация с первым диспетчером: 201, записи в PostgreSQL (bcrypt, смена пароля при входе) и аудит в MongoDB")
    void createsOrganizationWithFirstDispatcher() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Орг");
        String login = unique("disp");

        JsonNode created = read(createOrganization(admin, "  " + name + "  ", "pro",
                dispatcherPayload("Первый Диспетчер", login, PASSWORD)).andExpect(status().isCreated()));

        UUID orgId = idOf(created);
        UUID dispatcherId = idOf(created.get("firstDispatcher"));
        assertThat(created.get("name").asText()).isEqualTo(name);
        assertThat(created.get("subscriptionTier").asText()).isEqualTo("PRO");
        assertThat(created.get("tenantKey").asText()).startsWith("tnt_");
        assertThat(created.get("userCount").asInt()).isEqualTo(1);
        assertThat(created.get("hasDispatcher").asBoolean()).isTrue();
        assertThat(created.get("firstDispatcher").get("login").asText()).isEqualTo(login);
        assertThat(created.get("firstDispatcher").get("role").asText()).isEqualTo("DISPATCHER");
        assertThat(created.get("firstDispatcher").get("active").asBoolean()).isTrue();
        assertThat(created.toString()).doesNotContain(PASSWORD);

        Map<String, Object> organization = jdbc.queryForMap(
                "select name, subscription_tier from organization where id = ?", orgId);
        assertThat(organization.get("name")).isEqualTo(name);
        assertThat(organization.get("subscription_tier")).isEqualTo("PRO");

        Map<String, Object> dispatcher = userRow(dispatcherId);
        assertThat(dispatcher.get("organization_id")).isEqualTo(orgId.toString());
        assertThat(dispatcher.get("role")).isEqualTo("DISPATCHER");
        assertThat((String) dispatcher.get("password_hash")).startsWith("$2").isNotEqualTo(PASSWORD);
        assertThat(dispatcher.get("must_change_password")).isEqualTo(true);
        assertThat(dispatcher.get("active")).isEqualTo(true);

        List<AuditEvent> events = audit("ORGANIZATION_CREATED", orgId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getUserId()).isEqualTo(dispatcherId);
        assertThat(events.get(0).getDetails())
                .containsEntry("firstDispatcher", login)
                .containsEntry("subscriptionTier", "PRO")
                .containsEntry("organizationName", name);
        assertThat(events.get(0).getDetails().toString()).doesNotContain(PASSWORD).doesNotContain("$2a$");

        JsonNode me = read(getJson(login(login, PASSWORD), "/api/auth/me").andExpect(status().isOk()));
        assertThat(me.get("organizationId").asText()).isEqualTo(orgId.toString());
        assertThat(me.get("role").asText()).isEqualTo("DISPATCHER");
        assertThat(me.get("mustChangePassword").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("INT-31 / UC-32 альт. 6а, FR-25 — организация без первого диспетчера: 201, пользователей нет, в аудите назначение пропущено")
    void createsOrganizationWithoutDispatcher() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Орг");

        JsonNode created = read(createOrganization(admin, name, "BASIC", null).andExpect(status().isCreated()));

        UUID orgId = idOf(created);
        assertThat(created.get("firstDispatcher").isNull()).isTrue();
        assertThat(created.get("userCount").asInt()).isZero();
        assertThat(created.get("hasDispatcher").asBoolean()).isFalse();
        assertThat(created.get("subscriptionTier").asText()).isEqualTo("BASIC");
        assertThat(organizationsNamed(name)).isEqualTo(1);
        assertThat(usersInOrganization(orgId)).isZero();

        List<AuditEvent> events = audit("ORGANIZATION_CREATED", orgId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getUserId()).isNull();
        assertThat(events.get(0).getDetails()).containsEntry("firstDispatcher", "SKIPPED");
    }

    @Test
    @DisplayName("INT-32 / UC-32 альт. 3а, FR-25 — название организации занято (без учёта регистра): 400, вторая организация не создана")
    void rejectsDuplicateOrganizationName() throws Exception {
        MockHttpSession admin = superuser();
        String name = unique("Caravan");
        createOrganization(admin, name, "STANDARD", null).andExpect(status().isCreated());

        JsonNode error = read(createOrganization(admin, name.toUpperCase(Locale.ROOT), "PRO", null)
                .andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains("Организация с таким названием уже существует");
        assertThat(organizationsNamed(name)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select subscription_tier from organization where lower(name) = lower(?)",
                String.class, name)).isEqualTo("STANDARD");
    }

    static Stream<Arguments> invalidOrganizations() {
        return Stream.of(
                Arguments.of("пустое название", "   ", "STANDARD", "Название организации обязательно"),
                Arguments.of("название не передано", null, "STANDARD", "Название организации обязательно"),
                Arguments.of("неизвестный уровень подписки", "@unique", "GOLD", "Неизвестный уровень подписки"),
                Arguments.of("уровень подписки не передан", "@unique", null, "Уровень подписки обязателен"));
    }

    @ParameterizedTest(name = "INT-33 [{index}] {0}")
    @MethodSource("invalidOrganizations")
    @DisplayName("INT-33 / UC-32 альт. 3а, FR-25 — некорректные данные организации: 400 с причиной, организация не создана")
    void rejectsInvalidOrganization(String caseName, String name, String tier, String message) throws Exception {
        String marker = unique("addr");
        String effectiveName = "@unique".equals(name) ? unique("Орг") : name;

        JsonNode error = read(postJson(superuser(), "/api/organizations",
                map("name", effectiveName, "subscriptionTier", tier, "legalAddress", marker))
                .andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains(message);
        assertThat(jdbc.queryForObject("select count(*) from organization where legal_address = ?",
                Integer.class, marker)).isZero();
    }

    static Stream<Arguments> invalidFirstDispatchers() {
        return Stream.of(
                Arguments.of("логин короче 3 символов", "Иван Петров", "ab", PASSWORD, "Логин: от 3 до 64"),
                Arguments.of("логин кириллицей", "Иван Петров", "диспетчер", PASSWORD, "Логин: от 3 до 64"),
                Arguments.of("пустой логин", "Иван Петров", "   ", PASSWORD, "Логин обязателен"),
                Arguments.of("пароль короче 8 символов", "Иван Петров", "@unique", "Pa55wrd", "Пароль: от 8 до 128"),
                Arguments.of("пустой пароль", "Иван Петров", "@unique", "", "Пароль обязателен"),
                Arguments.of("пароль совпадает с логином", "Иван Петров", "SameAsLogin1", "sameaslogin1",
                        "Пароль не должен совпадать с логином"),
                Arguments.of("пустое ФИО", "   ", "@unique", PASSWORD, "ФИО обязательно"),
                Arguments.of("ФИО длиннее 255 символов", "Я".repeat(256), "@unique", PASSWORD, "ФИО: не более 255"));
    }

    @ParameterizedTest(name = "INT-34 [{index}] {0}")
    @MethodSource("invalidFirstDispatchers")
    @DisplayName("INT-34 / UC-32 альт. 6б, UC-33 альт. 4а, FR-28 — политика ФИО, логина и пароля первого диспетчера: 400, ни организации, ни пользователя")
    void rejectsInvalidFirstDispatcherOnCreate(String caseName, String fullName, String login, String password,
                                                String message) throws Exception {
        String effectiveLogin = "@unique".equals(login) ? unique("disp") : login;
        String name = unique("Орг");

        JsonNode error = read(createOrganization(superuser(), name, "STANDARD",
                dispatcherPayload(fullName, effectiveLogin, password)).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains(message);
        assertThat(organizationsNamed(name)).isZero();
        assertThat(usersWithLogin(effectiveLogin.trim())).isZero();
    }

    @Test
    @DisplayName("INT-35 / UC-32 альт. 3а, FR-28 — логин первого диспетчера занят: 400, организация не создана, аудита создания нет (без частичных изменений)")
    void rejectsOrganizationWhenDispatcherLoginTaken() throws Exception {
        MockHttpSession admin = superuser();
        String takenLogin = unique("disp");
        createOrganization(admin, unique("Орг"), "STANDARD", dispatcherPayload("Диспетчер А", takenLogin, PASSWORD))
                .andExpect(status().isCreated());
        String name = unique("Орг");

        JsonNode error = read(createOrganization(admin, name, "STANDARD",
                dispatcherPayload("Диспетчер Б", takenLogin.toUpperCase(Locale.ROOT), PASSWORD))
                .andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains("Пользователь с таким логином уже существует");
        assertThat(organizationsNamed(name)).isZero();
        assertThat(usersWithLogin(takenLogin)).isEqualTo(1);
        assertThat(mongo.count(new Query(Criteria.where("type").is("ORGANIZATION_CREATED")
                .and("details.organizationName").is(name)), AuditEvent.class)).isZero();
    }

    // ================================================================== FR-25: консоль организаций

    @Test
    @DisplayName("INT-36 / FR-25, UC-33 — список организаций суперпользователю: 200, число пользователей и признак назначенного диспетчера")
    void listsOrganizationsForSuperuser() throws Exception {
        MockHttpSession admin = superuser();
        String withName = unique("Орг");
        UUID withDispatcher = idOf(read(createOrganization(admin, withName, "STANDARD",
                dispatcherPayload("Диспетчер", unique("disp"), PASSWORD)).andExpect(status().isCreated())));
        UUID withoutDispatcher = orgWithoutDispatcher(admin);

        JsonNode list = read(getJson(admin, "/api/organizations").andExpect(status().isOk()));

        assertThat(list.isArray()).isTrue();
        JsonNode with = findById(list, withDispatcher);
        assertThat(with.get("name").asText()).isEqualTo(withName);
        assertThat(with.get("userCount").asInt()).isEqualTo(1);
        assertThat(with.get("hasDispatcher").asBoolean()).isTrue();
        assertThat(with.get("firstDispatcher").isNull()).isTrue();
        JsonNode without = findById(list, withoutDispatcher);
        assertThat(without.get("userCount").asInt()).isZero();
        assertThat(without.get("hasDispatcher").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("INT-37 / FR-25, FR-26 — консоль организаций только суперпользователю: диспетчеру 403, без сессии 401 (список, создание, первый диспетчер, подписка); состояние не меняется")
    void organizationConsoleIsSuperuserOnly() throws Exception {
        Org org = orgWithDispatcher();
        UUID orphan = orgWithoutDispatcher(superuser());
        String name = unique("Орг");

        JsonNode listDenied = read(getJson(org.dispatcher(), "/api/organizations").andExpect(status().isForbidden()));
        assertThat(listDenied.get("code").asText()).isEqualTo("ACCESS_DENIED");
        JsonNode createDenied = read(postJson(org.dispatcher(), "/api/organizations",
                map("name", name, "subscriptionTier", "STANDARD")).andExpect(status().isForbidden()));
        assertThat(createDenied.get("code").asText()).isEqualTo("ACCESS_DENIED");

        JsonNode anonymous = read(getJson(null, "/api/organizations").andExpect(status().isUnauthorized()));
        assertThat(anonymous.get("code").asText()).isEqualTo("UNAUTHENTICATED");
        postJson(null, "/api/organizations", map("name", name, "subscriptionTier", "STANDARD"))
                .andExpect(status().isUnauthorized());
        String anonymousLogin = unique("disp");
        String subscriptionBefore = subscriptionState(orphan);
        JsonNode anonymousAssign = read(postJson(null, firstDispatcherUrl(orphan),
                dispatcherPayload("Аноним", anonymousLogin, PASSWORD)).andExpect(status().isUnauthorized()));
        assertThat(anonymousAssign.get("code").asText()).isEqualTo("UNAUTHENTICATED");
        JsonNode anonymousSubscription = read(patchJson(null, subscriptionUrl(orphan), map("action", "BLOCK"))
                .andExpect(status().isUnauthorized()));
        assertThat(anonymousSubscription.get("code").asText()).isEqualTo("UNAUTHENTICATED");

        assertThat(organizationsNamed(name)).isZero();
        assertThat(usersInOrganization(orphan)).isZero();
        assertThat(usersWithLogin(anonymousLogin)).isZero();
        assertThat(subscriptionState(orphan)).isEqualTo(subscriptionBefore);
        assertThat(audit("FIRST_DISPATCHER_ASSIGNED", orphan)).isEmpty();
        assertThat(audit("SUBSCRIPTION_BLOCK", orphan)).isEmpty();
    }

    // ================================================================== UC-33: первый диспетчер

    @Test
    @DisplayName("INT-38 / UC-33, FR-25, FR-27 — первый диспетчер организации без пользователей: 201, учётка в PostgreSQL, аудит, вход работает")
    void assignsFirstDispatcher() throws Exception {
        MockHttpSession admin = superuser();
        UUID orgId = orgWithoutDispatcher(admin);
        String login = unique("disp");

        JsonNode assigned = read(postJson(admin, firstDispatcherUrl(orgId),
                dispatcherPayload("Назначенный Диспетчер", login, PASSWORD)).andExpect(status().isCreated()));

        UUID dispatcherId = idOf(assigned.get("firstDispatcher"));
        assertThat(assigned.get("hasDispatcher").asBoolean()).isTrue();
        assertThat(assigned.get("userCount").asInt()).isEqualTo(1);
        assertThat(assigned.get("firstDispatcher").get("role").asText()).isEqualTo("DISPATCHER");
        assertThat(assigned.get("firstDispatcher").get("login").asText()).isEqualTo(login);

        Map<String, Object> row = userRow(dispatcherId);
        assertThat(row.get("organization_id")).isEqualTo(orgId.toString());
        assertThat(row.get("role")).isEqualTo("DISPATCHER");
        assertThat((String) row.get("password_hash")).startsWith("$2");
        assertThat(row.get("must_change_password")).isEqualTo(true);
        assertThat(row.get("active")).isEqualTo(true);

        List<AuditEvent> events = audit("FIRST_DISPATCHER_ASSIGNED", orgId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getActor()).isEqualTo("SUPERUSER");
        assertThat(events.get(0).getUserId()).isEqualTo(dispatcherId);
        assertThat(events.get(0).getDetails()).containsEntry("login", login).containsEntry("actorLogin", "admin");
        assertThat(events.get(0).getDetails().toString()).doesNotContain(PASSWORD);

        JsonNode users = read(getJson(login(login, PASSWORD), "/api/users").andExpect(status().isOk()));
        assertThat(users.size()).isEqualTo(1);
        assertThat(users.get(0).get("id").asText()).isEqualTo(dispatcherId.toString());
    }

    @Test
    @DisplayName("INT-39 / UC-33 альт. 4б — повторное назначение первого диспетчера: 400, второй пользователь не создан")
    void rejectsSecondFirstDispatcher() throws Exception {
        MockHttpSession admin = superuser();
        UUID orgId = orgWithoutDispatcher(admin);
        postJson(admin, firstDispatcherUrl(orgId), dispatcherPayload("Первый", unique("disp"), PASSWORD))
                .andExpect(status().isCreated());
        String secondLogin = unique("disp");

        JsonNode error = read(postJson(admin, firstDispatcherUrl(orgId),
                dispatcherPayload("Второй", secondLogin, PASSWORD)).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains("Первый диспетчер уже назначен");
        assertThat(usersInOrganization(orgId)).isEqualTo(1);
        assertThat(usersWithLogin(secondLogin)).isZero();
        assertThat(audit("FIRST_DISPATCHER_ASSIGNED", orgId)).hasSize(1);
    }

    @Test
    @DisplayName("INT-40 / UC-33 альт. 4а — логин занят или пароль не по политике: 400, пользователь не создан; исправленные данные принимаются")
    void rejectsInvalidFirstDispatcherAndAcceptsCorrection() throws Exception {
        MockHttpSession admin = superuser();
        String takenLogin = unique("disp");
        createOrganization(admin, unique("Орг"), "STANDARD", dispatcherPayload("Чужой", takenLogin, PASSWORD))
                .andExpect(status().isCreated());
        UUID orgId = orgWithoutDispatcher(admin);

        JsonNode taken = read(postJson(admin, firstDispatcherUrl(orgId),
                dispatcherPayload("Диспетчер", takenLogin, PASSWORD)).andExpect(status().isBadRequest()));
        assertThat(taken.get("message").asText()).contains("Пользователь с таким логином уже существует");
        String freshLogin = unique("disp");
        JsonNode weak = read(postJson(admin, firstDispatcherUrl(orgId),
                dispatcherPayload("Диспетчер", freshLogin, "short")).andExpect(status().isBadRequest()));
        assertThat(weak.get("message").asText()).contains("Пароль: от 8 до 128");

        assertThat(usersInOrganization(orgId)).isZero();
        assertThat(audit("FIRST_DISPATCHER_ASSIGNED", orgId)).isEmpty();

        // Возврат к шагу 3: исправленные данные проходят.
        postJson(admin, firstDispatcherUrl(orgId), dispatcherPayload("Диспетчер", freshLogin, PASSWORD))
                .andExpect(status().isCreated());
        assertThat(usersInOrganization(orgId)).isEqualTo(1);
    }

    @Test
    @DisplayName("INT-41 / UC-33, UC-34, FR-25 — несуществующая организация: 404; назначение диспетчера и подписка не суперпользователем: 403 без изменений")
    void organizationAdministrationRequiresExistingOrgAndSuperuser() throws Exception {
        MockHttpSession admin = superuser();
        UUID missing = UUID.randomUUID();
        String login = unique("disp");

        JsonNode notFound = read(postJson(admin, firstDispatcherUrl(missing),
                dispatcherPayload("Диспетчер", login, PASSWORD)).andExpect(status().isNotFound()));
        assertThat(notFound.get("message").asText()).isEqualTo("Организация не найдена");
        assertThat(usersWithLogin(login)).isZero();
        JsonNode subscriptionNotFound = read(patchJson(admin, subscriptionUrl(missing), map("action", "BLOCK"))
                .andExpect(status().isNotFound()));
        assertThat(subscriptionNotFound.get("message").asText()).isEqualTo("Организация не найдена");

        Org org = orgWithDispatcher();
        UUID orphan = orgWithoutDispatcher(admin);
        String before = subscriptionState(org.id());

        JsonNode assignDenied = read(postJson(org.dispatcher(), firstDispatcherUrl(orphan),
                dispatcherPayload("Самозванец", unique("disp"), PASSWORD)).andExpect(status().isForbidden()));
        assertThat(assignDenied.get("code").asText()).isEqualTo("ACCESS_DENIED");
        JsonNode subscriptionDenied = read(patchJson(org.dispatcher(), subscriptionUrl(org.id()),
                map("action", "BLOCK")).andExpect(status().isForbidden()));
        assertThat(subscriptionDenied.get("code").asText()).isEqualTo("ACCESS_DENIED");

        assertThat(usersInOrganization(orphan)).isZero();
        assertThat(subscriptionState(org.id())).isEqualTo(before);
        assertThat(audit("SUBSCRIPTION_BLOCK", org.id())).isEmpty();
    }

    // ================================================================== UC-34: подписка

    @Test
    @DisplayName("INT-42 / UC-34, FR-25 — блокировка подписки: 200, BLOCKED в PostgreSQL и аудите, сотрудники теряют доступ (403), данные сохранены; активация возвращает доступ")
    void blockingSubscriptionRevokesAccessButKeepsData() throws Exception {
        MockHttpSession admin = superuser();
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");

        JsonNode blocked = read(patchJson(admin, subscriptionUrl(org.id()), map("action", "BLOCK"))
                .andExpect(status().isOk()));

        assertThat(blocked.get("organizationId").asText()).isEqualTo(org.id().toString());
        assertThat(blocked.get("status").asText()).isEqualTo("BLOCKED");
        assertThat(blocked.get("statusLabel").asText()).isEqualTo("Заблокирована");
        assertThat(blocked.get("tier").asText()).isEqualTo("STANDARD");
        assertThat(jdbc.queryForObject("select subscription_status from organization where id = ?",
                String.class, org.id())).isEqualTo("BLOCKED");
        List<AuditEvent> events = audit("SUBSCRIPTION_BLOCK", org.id());
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getActor()).isEqualTo("SUPERUSER");
        assertThat(events.get(0).getDetails()).containsEntry("statusTo", "BLOCKED");

        JsonNode denied = read(getJson(org.dispatcher(), "/api/users").andExpect(status().isForbidden()));
        assertThat(denied.get("code").asText()).isEqualTo("ACCESS_DENIED");
        assertThat(denied.get("message").asText()).contains("заблокирована");
        loginAttempt(guard.login(), PASSWORD).andExpect(status().isForbidden());

        assertThat(usersInOrganization(org.id())).isEqualTo(2);
        assertThat(userRow(guard.id()).get("active")).isEqualTo(true);

        patchJson(admin, subscriptionUrl(org.id()), map("action", "ACTIVATE",
                "periodEnd", LocalDate.now().plusDays(30).toString())).andExpect(status().isOk());
        JsonNode users = read(getJson(org.dispatcher(), "/api/users").andExpect(status().isOk()));
        assertThat(users.size()).isEqualTo(2);
    }

    @Test
    @DisplayName("INT-43 / UC-34 (в т. ч. альт. 1б), FR-25 — смена уровня, активация, продление активной и истёкшей подписки: 200, уровень, срок и состояние в PostgreSQL, событие аудита на каждое действие")
    void changesTierActivatesAndRenewsSubscription() throws Exception {
        MockHttpSession admin = superuser();
        UUID orgId = orgWithoutDispatcher(admin);
        LocalDate today = LocalDate.now();
        LocalDate activeUntil = today.plusDays(30);
        LocalDate renewedUntil = today.plusDays(90);

        JsonNode tier = read(patchJson(admin, subscriptionUrl(orgId), map("action", "change_tier", "tier", "pro"))
                .andExpect(status().isOk()));
        assertThat(tier.get("tier").asText()).isEqualTo("PRO");
        assertThat(jdbc.queryForObject("select subscription_tier from organization where id = ?",
                String.class, orgId)).isEqualTo("PRO");

        patchJson(admin, subscriptionUrl(orgId), map("action", "BLOCK")).andExpect(status().isOk());
        JsonNode activated = read(patchJson(admin, subscriptionUrl(orgId), map("action", "ACTIVATE",
                "tier", "BASIC", "periodEnd", activeUntil.toString())).andExpect(status().isOk()));
        assertThat(activated.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(activated.get("statusLabel").asText()).isEqualTo("Активна");
        assertThat(activated.get("tier").asText()).isEqualTo("BASIC");
        assertThat(activated.get("periodEnd").asText()).isEqualTo(activeUntil.toString());
        assertThat(subscriptionState(orgId)).isEqualTo("ACTIVE|BASIC|" + activeUntil);

        JsonNode renewed = read(patchJson(admin, subscriptionUrl(orgId), map("action", "RENEW",
                "periodEnd", renewedUntil.toString())).andExpect(status().isOk()));
        assertThat(renewed.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(renewed.get("periodEnd").asText()).isEqualTo(renewedUntil.toString());
        assertThat(subscriptionState(orgId)).isEqualTo("ACTIVE|BASIC|" + renewedUntil);

        // Альт. 1б: срок своей организации сдвинут в прошлое — подписка считается истёкшей; продление её возобновляет.
        LocalDate expiredOn = today.minusDays(1);
        LocalDate afterExpiryUntil = today.plusDays(120);
        jdbc.update("update organization set subscription_period_end = ? where id = ?", expiredOn, orgId);
        JsonNode resumed = read(patchJson(admin, subscriptionUrl(orgId), map("action", "RENEW",
                "periodEnd", afterExpiryUntil.toString())).andExpect(status().isOk()));
        assertThat(resumed.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(resumed.get("periodEnd").asText()).isEqualTo(afterExpiryUntil.toString());
        assertThat(subscriptionState(orgId)).isEqualTo("ACTIVE|BASIC|" + afterExpiryUntil);

        assertThat(audit("SUBSCRIPTION_CHANGE_TIER", orgId)).hasSize(1);
        assertThat(audit("SUBSCRIPTION_BLOCK", orgId)).hasSize(1);
        List<AuditEvent> activations = audit("SUBSCRIPTION_ACTIVATE", orgId);
        assertThat(activations).hasSize(1);
        assertThat(activations.get(0).getDetails())
                .containsEntry("statusFrom", "BLOCKED").containsEntry("statusTo", "ACTIVE")
                .containsEntry("tierFrom", "PRO").containsEntry("tierTo", "BASIC")
                .containsEntry("periodEndTo", activeUntil.toString());
        List<AuditEvent> renewals = audit("SUBSCRIPTION_RENEW", orgId);
        assertThat(renewals).hasSize(2);
        assertThat(renewals).anySatisfy(event -> assertThat(event.getDetails())
                .containsEntry("statusFrom", "ACTIVE")
                .containsEntry("periodEndFrom", activeUntil.toString())
                .containsEntry("periodEndTo", renewedUntil.toString()));
        assertThat(renewals).anySatisfy(event -> assertThat(event.getDetails())
                .containsEntry("statusFrom", "EXPIRED").containsEntry("statusTo", "ACTIVE")
                .containsEntry("periodEndFrom", expiredOn.toString())
                .containsEntry("periodEndTo", afterExpiryUntil.toString()));
    }

    static Stream<Arguments> invalidSubscriptionChanges() {
        return Stream.of(
                Arguments.of("ACTIVATE при активной подписке", "ACTIVE", "ACTIVATE", null, 60, "Подписка уже активна"),
                Arguments.of("RENEW заблокированной подписки", "BLOCKED", "RENEW", null, 60, "сначала активируйте"),
                Arguments.of("BLOCK заблокированной подписки", "BLOCKED", "BLOCK", null, null, "Подписка уже заблокирована"),
                Arguments.of("CHANGE_TIER на текущий уровень", "ACTIVE", "CHANGE_TIER", "STANDARD", null, "уже выбран уровень"),
                Arguments.of("CHANGE_TIER на неизвестный уровень", "ACTIVE", "CHANGE_TIER", "GOLD", null, "Неизвестный уровень подписки"),
                Arguments.of("CHANGE_TIER без уровня", "ACTIVE", "CHANGE_TIER", null, null, "Уровень подписки обязателен"),
                Arguments.of("RENEW на срок не позже текущего", "ACTIVE", "RENEW", null, 30, "Новый срок должен быть позже текущего"),
                Arguments.of("RENEW на дату в прошлом", "ACTIVE", "RENEW", null, -1, "Срок подписки не может быть в прошлом"),
                Arguments.of("ACTIVATE без срока", "BLOCKED", "ACTIVATE", null, null, "Укажите срок действия подписки"),
                Arguments.of("ACTIVATE на дату в прошлом", "BLOCKED", "ACTIVATE", null, -1, "Срок подписки не может быть в прошлом"),
                Arguments.of("неизвестное действие", "ACTIVE", "EXTEND", null, 60, "Неизвестное действие с подпиской"),
                Arguments.of("действие не выбрано", "ACTIVE", " ", null, 60, "Выберите действие с подпиской"));
    }

    @ParameterizedTest(name = "INT-44 [{index}] {0}")
    @MethodSource("invalidSubscriptionChanges")
    @DisplayName("INT-44 / UC-34 альт. 5а — недопустимый переход или параметры подписки: 400 с причиной, подписка и аудит не меняются")
    void rejectsInvalidSubscriptionChange(String caseName, String initialState, String action, String tier,
                                          Integer periodEndDays, String message) throws Exception {
        MockHttpSession admin = superuser();
        UUID orgId = orgWithoutDispatcher(admin);
        // Одна точка отсчёта на весь тест: случай «срок не позже текущего» не зависит от перехода через полночь.
        LocalDate today = LocalDate.now();
        // Явное исходное состояние: ACTIVE со сроком +30 дней либо BLOCKED.
        patchJson(admin, subscriptionUrl(orgId), map("action", "BLOCK")).andExpect(status().isOk());
        if ("ACTIVE".equals(initialState)) {
            patchJson(admin, subscriptionUrl(orgId), map("action", "ACTIVATE",
                    "periodEnd", today.plusDays(30).toString())).andExpect(status().isOk());
        }
        String before = subscriptionState(orgId);
        long auditBefore = auditCount(orgId);
        String periodEnd = periodEndDays == null ? null : today.plusDays(periodEndDays).toString();

        JsonNode error = read(patchJson(admin, subscriptionUrl(orgId),
                map("action", action, "tier", tier, "periodEnd", periodEnd)).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains(message);
        assertThat(subscriptionState(orgId)).isEqualTo(before);
        assertThat(auditCount(orgId)).isEqualTo(auditBefore);
    }

    // ================================================================== UC-26: создание учётной записи

    @ParameterizedTest(name = "INT-45 [{index}] роль {0}")
    @CsvSource({
            "DISPATCHER, Диспетчер",
            "CARAVAN_MASTER, Караван-мастер",
            "WAREHOUSE_KEEPER, Кладовщик",
            "GUARD, Охранник",
            "MEDIC, Полевой медик"
    })
    @DisplayName("INT-45 / UC-26, FR-28, FR-35 — диспетчер создаёт сотрудника каждой роли: 201, учётка в своей организации (bcrypt, смена пароля), аудит без пароля, вход работает")
    void dispatcherCreatesUserOfEachRole(String role, String label) throws Exception {
        Org org = orgWithDispatcher();
        String login = unique("user");

        JsonNode created = read(postJson(org.dispatcher(), "/api/users", map("fullName", "Сотрудник " + label,
                "role", role, "login", login, "initialPassword", PASSWORD, "contactChannel", "tg"))
                .andExpect(status().isCreated()));

        UUID userId = idOf(created);
        assertThat(created.get("role").asText()).isEqualTo(role);
        assertThat(created.get("roleLabel").asText()).isEqualTo(label);
        assertThat(created.get("login").asText()).isEqualTo(login);
        assertThat(created.get("active").asBoolean()).isTrue();
        assertThat(created.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(created.get("rateCaps").isNull()).isTrue();
        assertThat(created.toString()).doesNotContain(PASSWORD);

        Map<String, Object> row = userRow(userId);
        assertThat(row.get("organization_id")).isEqualTo(org.id().toString());
        assertThat(row.get("role")).isEqualTo(role);
        assertThat((String) row.get("password_hash")).startsWith("$2").isNotEqualTo(PASSWORD);
        assertThat(row.get("must_change_password")).isEqualTo(true);
        assertThat(row.get("active")).isEqualTo(true);

        List<AuditEvent> events = audit("USER_CREATED", org.id(), userId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getActor()).isEqualTo("DISPATCHER");
        assertThat(events.get(0).getDetails()).containsEntry("role", role).containsEntry("login", login)
                .containsEntry("actorLogin", org.dispatcherLogin());
        assertThat(events.get(0).getDetails().toString()).doesNotContain(PASSWORD).doesNotContain("$2a$");

        JsonNode list = read(getJson(org.dispatcher(), "/api/users").andExpect(status().isOk()));
        findById(list, userId);
        JsonNode me = read(getJson(login(login, PASSWORD), "/api/auth/me").andExpect(status().isOk()));
        assertThat(me.get("role").asText()).isEqualTo(role);
        assertThat(me.get("organizationId").asText()).isEqualTo(org.id().toString());
    }

    @Test
    @DisplayName("INT-46 / UC-26 альт. 3б, FR-27, FR-28 — недопустимая роль: неизвестная или пустая — 400, SUPERUSER — 403; пользователь не создан")
    void rejectsInadmissibleRole() throws Exception {
        Org org = orgWithDispatcher();
        String unknownLogin = unique("user");
        String noRoleLogin = unique("user");
        String superLogin = unique("user");

        JsonNode unknown = read(postJson(org.dispatcher(), "/api/users", map("fullName", "Пилот", "role", "PILOT",
                "login", unknownLogin, "initialPassword", PASSWORD)).andExpect(status().isBadRequest()));
        assertThat(unknown.get("message").asText()).contains("Неизвестная роль");
        JsonNode noRole = read(postJson(org.dispatcher(), "/api/users", map("fullName", "Без роли", "role", null,
                "login", noRoleLogin, "initialPassword", PASSWORD)).andExpect(status().isBadRequest()));
        assertThat(noRole.get("message").asText()).contains("Роль обязательна");
        JsonNode superuser = read(postJson(org.dispatcher(), "/api/users", map("fullName", "Второй админ",
                "role", "SUPERUSER", "login", superLogin, "initialPassword", PASSWORD))
                .andExpect(status().isForbidden()));
        assertThat(superuser.get("code").asText()).isEqualTo("ACCESS_DENIED");

        assertThat(usersWithLogin(unknownLogin)).isZero();
        assertThat(usersWithLogin(noRoleLogin)).isZero();
        assertThat(usersWithLogin(superLogin)).isZero();
        assertThat(usersInOrganization(org.id())).isEqualTo(1);
        assertThat(audit("USER_CREATED", org.id())).isEmpty();
    }

    static Stream<Arguments> invalidNewUsers() {
        return Stream.of(
                Arguments.of("логин занят (без учёта регистра)", "Сотрудник", "@taken", PASSWORD,
                        "Пользователь с таким логином уже существует"),
                Arguments.of("логин короче 3 символов", "Сотрудник", "ab", PASSWORD, "Логин: от 3 до 64"),
                Arguments.of("логин с пробелом внутри", "Сотрудник", "ivan petrov", PASSWORD, "Логин: от 3 до 64"),
                Arguments.of("пароль короче 8 символов", "Сотрудник", "@unique", "Pa55wrd", "Пароль: от 8 до 128"),
                Arguments.of("пароль длиннее 128 символов", "Сотрудник", "@unique", "P".repeat(129), "Пароль: от 8 до 128"),
                Arguments.of("пароль совпадает с логином", "Сотрудник", "SameAsLogin2", "SAMEASLOGIN2",
                        "Пароль не должен совпадать с логином"),
                Arguments.of("пустое ФИО", "  ", "@unique", PASSWORD, "ФИО обязательно"));
    }

    @ParameterizedTest(name = "INT-47 [{index}] {0}")
    @MethodSource("invalidNewUsers")
    @DisplayName("INT-47 / UC-26 альт. 3а, FR-28 — логин занят или данные не по политике: 400 с причиной, пользователь не создан, аудита нет")
    void rejectsInvalidNewUser(String caseName, String fullName, String login, String password, String message)
            throws Exception {
        Org org = orgWithDispatcher();
        String effectiveLogin = switch (login) {
            case "@taken" -> org.dispatcherLogin().toUpperCase(Locale.ROOT);
            case "@unique" -> unique("user");
            default -> login;
        };

        JsonNode error = read(postJson(org.dispatcher(), "/api/users", map("fullName", fullName, "role", "GUARD",
                "login", effectiveLogin, "initialPassword", password)).andExpect(status().isBadRequest()));

        assertThat(error.get("message").asText()).contains(message);
        assertThat(usersInOrganization(org.id())).isEqualTo(1);
        assertThat(usersWithLogin(effectiveLogin)).isEqualTo("@taken".equals(login) ? 1 : 0);
        assertThat(audit("USER_CREATED", org.id())).isEmpty();
    }

    @Test
    @DisplayName("INT-48 / UC-26 альт. 1а, FR-25 — суперпользователь управляет пользователями через organizationId: 201 в выбранной организации; без организации 400, несуществующая 404")
    void superuserCreatesUserInSelectedOrganization() throws Exception {
        MockHttpSession admin = superuser();
        UUID orgId = orgWithoutDispatcher(admin);
        String login = unique("guar");

        JsonNode created = read(postJson(admin, "/api/users", map("organizationId", orgId, "fullName", "Охранник",
                "role", "GUARD", "login", login, "initialPassword", PASSWORD)).andExpect(status().isCreated()));

        UUID userId = idOf(created);
        assertThat(userRow(userId).get("organization_id")).isEqualTo(orgId.toString());
        List<AuditEvent> events = audit("USER_CREATED", orgId, userId);
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getActor()).isEqualTo("SUPERUSER");
        assertThat(events.get(0).getDetails()).containsEntry("actorLogin", "admin");
        JsonNode list = read(getJson(admin, "/api/users?organizationId=" + orgId).andExpect(status().isOk()));
        assertThat(list.size()).isEqualTo(1);
        assertThat(list.get(0).get("id").asText()).isEqualTo(userId.toString());

        String noOrgLogin = unique("guar");
        JsonNode noOrg = read(postJson(admin, "/api/users", map("fullName", "Охранник", "role", "GUARD",
                "login", noOrgLogin, "initialPassword", PASSWORD)).andExpect(status().isBadRequest()));
        assertThat(noOrg.get("message").asText()).contains("Суперпользователь должен указать организацию");
        JsonNode listNoOrg = read(getJson(admin, "/api/users").andExpect(status().isBadRequest()));
        assertThat(listNoOrg.get("message").asText()).contains("Суперпользователь должен указать организацию");

        String missingOrgLogin = unique("guar");
        JsonNode missing = read(postJson(admin, "/api/users", map("organizationId", UUID.randomUUID(),
                "fullName", "Охранник", "role", "GUARD", "login", missingOrgLogin, "initialPassword", PASSWORD))
                .andExpect(status().isNotFound()));
        assertThat(missing.get("message").asText()).isEqualTo("Организация не найдена");
        assertThat(usersWithLogin(noOrgLogin)).isZero();
        assertThat(usersWithLogin(missingOrgLogin)).isZero();
    }

    // ================================================================== FR-24: изоляция организаций

    @Test
    @DisplayName("INT-49 / FR-24, FR-26, UC-26…UC-28, UC-31 — список пользователей только своей организации; чужая organizationId — 403; полевой роли управление пользователями недоступно (403), без сессии — 401; записи не изменены")
    void userListIsIsolatedByOrganization() throws Exception {
        Org a = orgWithDispatcher();
        Member guardA = addUser(a, "GUARD");
        Org b = orgWithDispatcher();

        JsonNode list = read(getJson(a.dispatcher(), "/api/users").andExpect(status().isOk()));
        Set<String> listed = new HashSet<>();
        list.forEach(node -> listed.add(node.get("id").asText()));
        Set<String> expected = new HashSet<>(jdbc.queryForList(
                "select id::text from app_user where organization_id = ?", String.class, a.id()));
        assertThat(listed).isEqualTo(expected).contains(guardA.id().toString(), a.dispatcherId().toString())
                .doesNotContain(b.dispatcherId().toString());

        JsonNode foreignList = read(getJson(a.dispatcher(), "/api/users?organizationId=" + b.id())
                .andExpect(status().isForbidden()));
        assertThat(foreignList.get("code").asText()).isEqualTo("ACCESS_DENIED");
        String foreignLogin = unique("user");
        postJson(a.dispatcher(), "/api/users", map("organizationId", b.id(), "fullName", "Подсадной",
                "role", "GUARD", "login", foreignLogin, "initialPassword", PASSWORD)).andExpect(status().isForbidden());
        assertThat(usersInOrganization(b.id())).isEqualTo(1);
        assertThat(usersWithLogin(foreignLogin)).isZero();

        MockHttpSession guardSession = login(guardA.login(), PASSWORD);
        JsonNode guardList = read(getJson(guardSession, "/api/users").andExpect(status().isForbidden()));
        assertThat(guardList.get("code").asText()).isEqualTo("ACCESS_DENIED");
        String guardCreated = unique("user");
        postJson(guardSession, "/api/users", map("fullName", "Друг охранника", "role", "GUARD",
                "login", guardCreated, "initialPassword", PASSWORD)).andExpect(status().isForbidden());
        assertThat(usersWithLogin(guardCreated)).isZero();

        // Полевая роль не меняет роль, активность и ставку даже в своей организации.
        Map<String, Object> dispatcherBefore = userRow(a.dispatcherId());
        String dispatcherUrl = "/api/users/" + a.dispatcherId();
        List<ResultActions> guardAttempts = List.of(
                patchJson(guardSession, dispatcherUrl + "/role", map("role", "GUARD")),
                postJson(guardSession, dispatcherUrl + "/deactivate", map()),
                postJson(guardSession, dispatcherUrl + "/activate", map()),
                patchJson(guardSession, dispatcherUrl + "/rate", map("rateCaps", 100)));
        for (ResultActions attempt : guardAttempts) {
            attempt.andExpect(status().isForbidden());
            assertThat(read(attempt).get("code").asText()).isEqualTo("ACCESS_DENIED");
        }

        // Без сессии — 401 на любой метод управления пользователями.
        JsonNode anonymousList = read(getJson(null, "/api/users").andExpect(status().isUnauthorized()));
        assertThat(anonymousList.get("code").asText()).isEqualTo("UNAUTHENTICATED");
        String anonymousLogin = unique("user");
        postJson(null, "/api/users", map("organizationId", a.id(), "fullName", "Аноним", "role", "GUARD",
                "login", anonymousLogin, "initialPassword", PASSWORD)).andExpect(status().isUnauthorized());
        patchJson(null, dispatcherUrl + "/role", map("role", "GUARD")).andExpect(status().isUnauthorized());
        postJson(null, dispatcherUrl + "/deactivate", map()).andExpect(status().isUnauthorized());
        postJson(null, dispatcherUrl + "/reset-credentials", map("newPassword", "Anon-Passw0rd"))
                .andExpect(status().isUnauthorized());
        patchJson(null, dispatcherUrl + "/rate", map("rateCaps", 100)).andExpect(status().isUnauthorized());
        patchJson(null, "/api/users/me", map("currentPassword", PASSWORD, "newPassword", "Anon-Passw0rd"))
                .andExpect(status().isUnauthorized());

        assertThat(usersWithLogin(anonymousLogin)).isZero();
        assertThat(userRow(a.dispatcherId())).isEqualTo(dispatcherBefore);
        assertThat(mongo.count(new Query(Criteria.where("organizationId").is(a.id()).and("type")
                .in("USER_ROLE_CHANGED", "USER_DEACTIVATED", "USER_ACTIVATED", "USER_RATE_CHANGED",
                        "USER_CREDENTIALS_RESET", "USER_CREDENTIALS_CHANGED")), AuditEvent.class)).isZero();
    }

    @Test
    @DisplayName("INT-50 / FR-24, UC-27 альт. 4а, UC-28 альт. 3б, UC-30 альт. 4а, UC-31 альт. 3а — диспетчер не управляет пользователем чужой организации: 403 на каждую операцию, запись не изменена; несуществующий пользователь (деактивация, восстановление, ставка) — 404")
    void dispatcherCannotManageForeignUser() throws Exception {
        Org a = orgWithDispatcher();
        Org b = orgWithDispatcher();
        Member target = addUser(b, "GUARD");
        Map<String, Object> before = userRow(target.id());
        String base = "/api/users/" + target.id();

        List<ResultActions> attempts = List.of(
                patchJson(a.dispatcher(), base + "/role", map("role", "MEDIC")),
                patchJson(a.dispatcher(), base + "/role?organizationId=" + b.id(), map("role", "MEDIC")),
                postJson(a.dispatcher(), base + "/deactivate", map()),
                postJson(a.dispatcher(), base + "/activate", map()),
                postJson(a.dispatcher(), base + "/reset-credentials",
                        map("newLogin", unique("hijk"), "newPassword", "Hijack-Passw0rd")),
                patchJson(a.dispatcher(), base + "/rate", map("rateCaps", 100)));
        for (ResultActions attempt : attempts) {
            attempt.andExpect(status().isForbidden());
            assertThat(read(attempt).get("code").asText()).isEqualTo("ACCESS_DENIED");
        }

        assertThat(userRow(target.id())).isEqualTo(before);
        long changes = mongo.count(new Query(Criteria.where("organizationId").is(b.id())
                .and("userId").is(target.id()).and("type").ne("USER_CREATED")), AuditEvent.class);
        assertThat(changes).isZero();

        String unknown = "/api/users/" + UUID.randomUUID();
        List<ResultActions> missing = List.of(
                postJson(a.dispatcher(), unknown + "/deactivate", map()),
                postJson(a.dispatcher(), unknown + "/activate", map()),
                patchJson(a.dispatcher(), unknown + "/rate", map("rateCaps", 100)));
        for (ResultActions attempt : missing) {
            attempt.andExpect(status().isNotFound());
            assertThat(read(attempt).get("message").asText()).isEqualTo("Пользователь не найден");
        }
        assertThat(mongo.count(new Query(Criteria.where("organizationId").is(a.id()).and("type")
                .in("USER_DEACTIVATED", "USER_ACTIVATED", "USER_RATE_CHANGED")), AuditEvent.class)).isZero();
    }

    // ================================================================== UC-27: смена роли

    @Test
    @DisplayName("INT-51 / UC-27, FR-29, FR-35 — смена роли: 200, роль в PostgreSQL, аудит «из → в», новая роль действует без повторного входа")
    void changesRoleAndAppliesItImmediately() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        MockHttpSession guardSession = login(guard.login(), PASSWORD);
        getJson(guardSession, "/api/users").andExpect(status().isForbidden());

        JsonNode changed = read(patchJson(org.dispatcher(), "/api/users/" + guard.id() + "/role",
                map("role", "dispatcher")).andExpect(status().isOk()));

        assertThat(changed.get("role").asText()).isEqualTo("DISPATCHER");
        assertThat(changed.get("roleLabel").asText()).isEqualTo("Диспетчер");
        Map<String, Object> row = userRow(guard.id());
        assertThat(row.get("role")).isEqualTo("DISPATCHER");
        assertThat(row.get("organization_id")).isEqualTo(org.id().toString());
        assertThat(row.get("active")).isEqualTo(true);
        List<AuditEvent> events = audit("USER_ROLE_CHANGED", org.id(), guard.id());
        assertThat(events).hasSize(1);
        assertThat(events.get(0).getDetails()).containsEntry("from", "GUARD").containsEntry("to", "DISPATCHER")
                .containsEntry("actorLogin", org.dispatcherLogin());

        getJson(guardSession, "/api/users").andExpect(status().isOk());
    }

    @Test
    @DisplayName("INT-52 / UC-27 альт. 4а — недопустимая смена роли: та же, неизвестная или пустая — 400, SUPERUSER — 403, несуществующий пользователь — 404; роль не изменена")
    void rejectsInadmissibleRoleChange() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        String url = "/api/users/" + guard.id() + "/role";

        JsonNode same = read(patchJson(org.dispatcher(), url, map("role", "GUARD")).andExpect(status().isBadRequest()));
        assertThat(same.get("message").asText()).contains("У пользователя уже роль");
        JsonNode unknown = read(patchJson(org.dispatcher(), url, map("role", "PILOT")).andExpect(status().isBadRequest()));
        assertThat(unknown.get("message").asText()).contains("Неизвестная роль");
        JsonNode empty = read(patchJson(org.dispatcher(), url, map("role", null)).andExpect(status().isBadRequest()));
        assertThat(empty.get("message").asText()).contains("Роль обязательна");
        JsonNode superuser = read(patchJson(org.dispatcher(), url, map("role", "SUPERUSER"))
                .andExpect(status().isForbidden()));
        assertThat(superuser.get("code").asText()).isEqualTo("ACCESS_DENIED");
        JsonNode missing = read(patchJson(org.dispatcher(), "/api/users/" + UUID.randomUUID() + "/role",
                map("role", "MEDIC")).andExpect(status().isNotFound()));
        assertThat(missing.get("message").asText()).isEqualTo("Пользователь не найден");

        assertThat(userRow(guard.id()).get("role")).isEqualTo("GUARD");
        assertThat(audit("USER_ROLE_CHANGED", org.id())).isEmpty();
    }

    @Test
    @DisplayName("INT-53 / FR-31, UC-27 альт. 4б, UC-28 альт. 3а — последнего активного диспетчера нельзя понизить или деактивировать (в т. ч. самому и суперпользователю): 400; со вторым диспетчером — можно")
    void lastActiveDispatcherIsProtected() throws Exception {
        MockHttpSession admin = superuser();
        Org org = orgWithDispatcher();
        String self = "/api/users/" + org.dispatcherId();

        JsonNode demote = read(patchJson(org.dispatcher(), self + "/role", map("role", "GUARD"))
                .andExpect(status().isBadRequest()));
        assertThat(demote.get("message").asText()).contains("последнего активного диспетчера");
        JsonNode selfDeactivate = read(postJson(org.dispatcher(), self + "/deactivate", map())
                .andExpect(status().isBadRequest()));
        assertThat(selfDeactivate.get("message").asText()).contains("последнего активного диспетчера");
        JsonNode bySuperuser = read(postJson(admin, self + "/deactivate?organizationId=" + org.id(), map())
                .andExpect(status().isBadRequest()));
        assertThat(bySuperuser.get("message").asText()).contains("последнего активного диспетчера");
        Map<String, Object> row = userRow(org.dispatcherId());
        assertThat(row.get("role")).isEqualTo("DISPATCHER");
        assertThat(row.get("active")).isEqualTo(true);
        assertThat(audit("USER_DEACTIVATED", org.id())).isEmpty();

        // Появился второй активный диспетчер — правило FR-31 больше не мешает.
        Member second = addUser(org, "DISPATCHER");
        JsonNode deactivated = read(postJson(org.dispatcher(), self + "/deactivate", map())
                .andExpect(status().isOk()));
        assertThat(deactivated.get("active").asBoolean()).isFalse();
        assertThat(userRow(org.dispatcherId()).get("active")).isEqualTo(false);
        getJson(org.dispatcher(), "/api/auth/me").andExpect(status().isUnauthorized());

        // Теперь последний активный — второй диспетчер.
        MockHttpSession secondSession = login(second.login(), PASSWORD);
        JsonNode lastAgain = read(patchJson(secondSession, "/api/users/" + second.id() + "/role",
                map("role", "GUARD")).andExpect(status().isBadRequest()));
        assertThat(lastAgain.get("message").asText()).contains("последнего активного диспетчера");
        assertThat(userRow(second.id()).get("role")).isEqualTo("DISPATCHER");
    }

    // ================================================================== UC-28: деактивация

    @Test
    @DisplayName("INT-54 / UC-28, FR-30, FR-35 — деактивация и восстановление: active в PostgreSQL, аудит, сессия теряет доступ (401), вход — 403; повтор — 400")
    void deactivatesAndReactivatesUser() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        MockHttpSession guardSession = login(guard.login(), PASSWORD);
        String base = "/api/users/" + guard.id();

        JsonNode deactivated = read(postJson(org.dispatcher(), base + "/deactivate", map()).andExpect(status().isOk()));
        assertThat(deactivated.get("active").asBoolean()).isFalse();
        assertThat(userRow(guard.id()).get("active")).isEqualTo(false);
        List<AuditEvent> deactivations = audit("USER_DEACTIVATED", org.id(), guard.id());
        assertThat(deactivations).hasSize(1);
        assertThat(deactivations.get(0).getDetails()).containsEntry("login", guard.login());

        JsonNode sessionLost = read(getJson(guardSession, "/api/auth/me").andExpect(status().isUnauthorized()));
        assertThat(sessionLost.get("code").asText()).isEqualTo("UNAUTHENTICATED");
        JsonNode loginDenied = read(loginAttempt(guard.login(), PASSWORD).andExpect(status().isForbidden()));
        assertThat(loginDenied.get("message").asText()).isEqualTo("Учётная запись деактивирована");
        JsonNode again = read(postJson(org.dispatcher(), base + "/deactivate", map()).andExpect(status().isBadRequest()));
        assertThat(again.get("message").asText()).contains("уже деактивирована");

        JsonNode activated = read(postJson(org.dispatcher(), base + "/activate", map()).andExpect(status().isOk()));
        assertThat(activated.get("active").asBoolean()).isTrue();
        assertThat(userRow(guard.id()).get("active")).isEqualTo(true);
        assertThat(audit("USER_ACTIVATED", org.id(), guard.id())).hasSize(1);
        getJson(login(guard.login(), PASSWORD), "/api/auth/me").andExpect(status().isOk());
        JsonNode activeAgain = read(postJson(org.dispatcher(), base + "/activate", map())
                .andExpect(status().isBadRequest()));
        assertThat(activeAgain.get("message").asText()).contains("уже активна");
    }

    // ================================================================== UC-29: свои учётные данные

    @Test
    @DisplayName("INT-55 / UC-29, FR-32, FR-35 — смена собственных логина и пароля: 200, новые данные в PostgreSQL, старый вход невозможен, роль и организация прежние, аудит без пароля")
    void changesOwnCredentials() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        MockHttpSession guardSession = login(guard.login(), PASSWORD);
        String oldHash = (String) userRow(guard.id()).get("password_hash");
        String newLogin = unique("guard");
        String newPassword = "N3w-Passw0rd";

        JsonNode updated = read(patchJson(guardSession, "/api/users/me", map("currentPassword", PASSWORD,
                "newLogin", newLogin, "newPassword", newPassword)).andExpect(status().isOk()));

        assertThat(updated.get("login").asText()).isEqualTo(newLogin);
        assertThat(updated.get("mustChangePassword").asBoolean()).isFalse();
        assertThat(updated.get("role").asText()).isEqualTo("GUARD");
        Map<String, Object> row = userRow(guard.id());
        assertThat(row.get("login")).isEqualTo(newLogin);
        assertThat((String) row.get("password_hash")).startsWith("$2").isNotEqualTo(oldHash);
        assertThat(row.get("must_change_password")).isEqualTo(false);
        assertThat(row.get("role")).isEqualTo("GUARD");
        assertThat(row.get("organization_id")).isEqualTo(org.id().toString());

        List<AuditEvent> events = audit("USER_CREDENTIALS_CHANGED", org.id(), guard.id());
        assertThat(events).hasSize(1);
        @SuppressWarnings("unchecked")
        List<Object> changed = (List<Object>) events.get(0).getDetails().get("changed");
        assertThat(changed).containsExactlyInAnyOrder("login", "password");
        assertThat(events.get(0).getDetails().toString()).doesNotContain(newPassword).doesNotContain(PASSWORD);

        JsonNode me = read(getJson(guardSession, "/api/auth/me").andExpect(status().isOk()));
        assertThat(me.get("login").asText()).isEqualTo(newLogin);
        loginAttempt(guard.login(), PASSWORD).andExpect(status().isUnauthorized());
        loginAttempt(guard.login(), newPassword).andExpect(status().isUnauthorized());
        loginAttempt(newLogin, PASSWORD).andExpect(status().isUnauthorized());
        login(newLogin, newPassword);
    }

    @Test
    @DisplayName("INT-56 / UC-29 альт. 3а, FR-32 — ошибки смены своих данных: неверный текущий пароль, занятый или некорректный логин, слабый пароль, нечего менять — 400, данные не изменены")
    void rejectsInvalidOwnCredentialsChange() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        MockHttpSession guardSession = login(guard.login(), PASSWORD);
        Map<String, Object> before = userRow(guard.id());

        Map<Map<String, Object>, String> attempts = new LinkedHashMap<>();
        attempts.put(map("currentPassword", "Wrong-Passw0rd", "newPassword", "N3w-Passw0rd"),
                "Текущий пароль указан неверно");
        attempts.put(map("newPassword", "N3w-Passw0rd"), "Текущий пароль указан неверно");
        attempts.put(map("currentPassword", PASSWORD, "newLogin", org.dispatcherLogin().toUpperCase(Locale.ROOT)),
                "Пользователь с таким логином уже существует");
        attempts.put(map("currentPassword", PASSWORD, "newLogin", "логин"), "Логин: от 3 до 64");
        attempts.put(map("currentPassword", PASSWORD, "newLogin", guard.login()), "Новый логин совпадает с текущим");
        attempts.put(map("currentPassword", PASSWORD, "newPassword", "short"), "Пароль: от 8 до 128");
        attempts.put(map("currentPassword", PASSWORD), "Укажите новый логин или новый пароль");
        for (Map.Entry<Map<String, Object>, String> attempt : attempts.entrySet()) {
            JsonNode error = read(patchJson(guardSession, "/api/users/me", attempt.getKey())
                    .andExpect(status().isBadRequest()));
            assertThat(error.get("message").asText()).as(attempt.getKey().toString()).contains(attempt.getValue());
        }

        assertThat(userRow(guard.id())).isEqualTo(before);
        assertThat(audit("USER_CREDENTIALS_CHANGED", org.id(), guard.id())).isEmpty();
        login(guard.login(), PASSWORD);
    }

    // ================================================================== UC-30: сброс учётных данных

    @Test
    @DisplayName("INT-57 / UC-30, FR-33, FR-35 — сброс учётных данных диспетчером и суперпользователем: 200, must_change_password=true, старый пароль/логин не действуют, аудит без пароля")
    void resetsCredentials() throws Exception {
        MockHttpSession admin = superuser();
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        String ownPassword = "Own-Passw0rd";
        patchJson(login(guard.login(), PASSWORD), "/api/users/me",
                map("currentPassword", PASSWORD, "newPassword", ownPassword)).andExpect(status().isOk());
        assertThat(userRow(guard.id()).get("must_change_password")).isEqualTo(false);
        String url = "/api/users/" + guard.id() + "/reset-credentials";
        String tempPassword = "Temp-Passw0rd-1";

        JsonNode reset = read(postJson(org.dispatcher(), url, map("newPassword", tempPassword))
                .andExpect(status().isOk()));

        assertThat(reset.get("mustChangePassword").asBoolean()).isTrue();
        assertThat(reset.get("login").asText()).isEqualTo(guard.login());
        Map<String, Object> row = userRow(guard.id());
        assertThat(row.get("must_change_password")).isEqualTo(true);
        assertThat(row.get("role")).isEqualTo("GUARD");
        assertThat(row.get("organization_id")).isEqualTo(org.id().toString());
        loginAttempt(guard.login(), ownPassword).andExpect(status().isUnauthorized());
        JsonNode me = read(getJson(login(guard.login(), tempPassword), "/api/auth/me").andExpect(status().isOk()));
        assertThat(me.get("mustChangePassword").asBoolean()).isTrue();
        List<AuditEvent> byDispatcher = audit("USER_CREDENTIALS_RESET", org.id(), guard.id());
        assertThat(byDispatcher).hasSize(1);
        assertThat(byDispatcher.get(0).getDetails()).containsEntry("loginChanged", false)
                .containsEntry("targetLogin", guard.login()).containsEntry("actorLogin", org.dispatcherLogin());
        assertThat(byDispatcher.get(0).getDetails().toString()).doesNotContain(tempPassword);

        String newLogin = unique("guar");
        String adminPassword = "Admin-Reset-1";
        JsonNode byAdmin = read(postJson(admin, url + "?organizationId=" + org.id(),
                map("newLogin", newLogin, "newPassword", adminPassword)).andExpect(status().isOk()));
        assertThat(byAdmin.get("login").asText()).isEqualTo(newLogin);
        assertThat(userRow(guard.id()).get("login")).isEqualTo(newLogin);
        loginAttempt(guard.login(), adminPassword).andExpect(status().isUnauthorized());
        login(newLogin, adminPassword);
        List<AuditEvent> resets = audit("USER_CREDENTIALS_RESET", org.id(), guard.id());
        assertThat(resets).hasSize(2);
        AuditEvent superuserReset = resets.stream().filter(e -> "SUPERUSER".equals(e.getActor())).findFirst()
                .orElseThrow(() -> new AssertionError("Нет события сброса от суперпользователя"));
        assertThat(superuserReset.getDetails()).containsEntry("loginChanged", true).containsEntry("targetLogin", newLogin);
    }

    @Test
    @DisplayName("INT-58 / UC-30 альт. 4а, FR-33 — ошибки сброса: занятый или некорректный логин, пароль не по политике — 400, полевая роль — 403, неизвестный пользователь — 404; данные не изменены")
    void rejectsInvalidCredentialsReset() throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");
        Member medic = addUser(org, "MEDIC");
        Map<String, Object> before = userRow(guard.id());
        String url = "/api/users/" + guard.id() + "/reset-credentials";

        Map<Map<String, Object>, String> attempts = new LinkedHashMap<>();
        attempts.put(map("newLogin", medic.login(), "newPassword", "Reset-Passw0rd"),
                "Пользователь с таким логином уже существует");
        attempts.put(map("newLogin", "ab", "newPassword", "Reset-Passw0rd"), "Логин: от 3 до 64");
        attempts.put(map(), "Пароль обязателен");
        attempts.put(map("newPassword", "short"), "Пароль: от 8 до 128");
        attempts.put(map("newPassword", guard.login()), "Пароль не должен совпадать с логином");
        for (Map.Entry<Map<String, Object>, String> attempt : attempts.entrySet()) {
            JsonNode error = read(postJson(org.dispatcher(), url, attempt.getKey()).andExpect(status().isBadRequest()));
            assertThat(error.get("message").asText()).as(attempt.getKey().toString()).contains(attempt.getValue());
        }

        JsonNode fieldRole = read(postJson(login(medic.login(), PASSWORD), url, map("newPassword", "Reset-Passw0rd"))
                .andExpect(status().isForbidden()));
        assertThat(fieldRole.get("code").asText()).isEqualTo("ACCESS_DENIED");
        JsonNode missing = read(postJson(org.dispatcher(), "/api/users/" + UUID.randomUUID() + "/reset-credentials",
                map("newPassword", "Reset-Passw0rd")).andExpect(status().isNotFound()));
        assertThat(missing.get("message").asText()).isEqualTo("Пользователь не найден");

        assertThat(userRow(guard.id())).isEqualTo(before);
        assertThat(audit("USER_CREDENTIALS_RESET", org.id())).isEmpty();
        login(guard.login(), PASSWORD);
    }

    // ================================================================== UC-31: ставка

    static Stream<Arguments> rates() {
        return Stream.of(
                Arguments.of("нижняя граница 0", "0", 200, 0),
                Arguments.of("верхняя граница 1 000 000", "1000000", 200, 1_000_000),
                Arguments.of("сверх границы 1 000 001", "1000001", 400, null),
                Arguments.of("отрицательная ставка", "-1", 400, null),
                Arguments.of("ставка не указана", "null", 400, null),
                Arguments.of("не число", "\"abc\"", 400, null));
    }

    @ParameterizedTest(name = "INT-59 [{index}] {0}")
    @MethodSource("rates")
    @DisplayName("INT-59 / UC-31, FR-34, FR-35 — ставка сотрудника: границы 0 и 1 000 000 принимаются, 1 000 001, отрицательная, пустая и не-число — 400; rate_caps и аудит соответствуют")
    void setsRateWithinBounds(String caseName, String rawRate, int expectedStatus, Integer expectedRate)
            throws Exception {
        Org org = orgWithDispatcher();
        Member guard = addUser(org, "GUARD");

        MvcResult result = patchRaw(org.dispatcher(), "/api/users/" + guard.id() + "/rate",
                "{\"rateCaps\":" + rawRate + "}").andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(expectedStatus);
        assertThat(userRow(guard.id()).get("rate_caps")).isEqualTo(expectedRate);
        List<AuditEvent> events = audit("USER_RATE_CHANGED", org.id(), guard.id());
        if (expectedRate != null) {
            JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
            assertThat(body.get("rateCaps").asInt()).isEqualTo(expectedRate);
            assertThat(events).hasSize(1);
            assertThat(events.get(0).getDetails()).containsEntry("to", expectedRate)
                    .containsEntry("actorLogin", org.dispatcherLogin());
        } else {
            assertThat(events).isEmpty();
        }
    }

    // ================================================================== помощники

    private static Map<String, Object> map(Object... keyValues) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            result.put((String) keyValues[i], keyValues[i + 1]);
        }
        return result;
    }

    /** Тело ответа как UTF-8 (кириллица в сообщениях об ошибках). */
    private JsonNode read(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray());
    }

    private static UUID idOf(JsonNode node) {
        return UUID.fromString(node.get("id").asText());
    }

    private static JsonNode findById(JsonNode array, UUID id) {
        for (JsonNode node : array) {
            if (id.toString().equals(node.path("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("В ответе нет записи " + id);
    }

    private ResultActions patchJson(MockHttpSession session, String url, Object payload) throws Exception {
        return patchRaw(session, url, json.writeValueAsString(payload));
    }

    private ResultActions patchRaw(MockHttpSession session, String url, String rawJson) throws Exception {
        var request = patch(url).contentType(MediaType.APPLICATION_JSON).content(rawJson);
        return mvc.perform(session == null ? request : request.session(session));
    }

    private ResultActions loginAttempt(String login, String password) throws Exception {
        return postJson(null, "/api/auth/login", map("login", login, "password", password));
    }

    private static String firstDispatcherUrl(UUID organizationId) {
        return "/api/organizations/" + organizationId + "/first-dispatcher";
    }

    private static String subscriptionUrl(UUID organizationId) {
        return "/api/organizations/" + organizationId + "/subscription";
    }

    private static Map<String, Object> dispatcherPayload(String fullName, String login, String password) {
        return map("fullName", fullName, "login", login, "initialPassword", password, "contactChannel", "radio");
    }

    private ResultActions createOrganization(MockHttpSession admin, String name, String tier,
                                             Map<String, Object> firstDispatcher) throws Exception {
        return postJson(admin, "/api/organizations", map("name", name, "subscriptionTier", tier,
                "legalAddress", "Пустошь, 1", "primaryContact", "Связной", "contactChannel", "radio",
                "region", "Мохаве", "firstDispatcher", firstDispatcher));
    }

    private UUID orgWithoutDispatcher(MockHttpSession admin) throws Exception {
        return idOf(read(createOrganization(admin, unique("Орг"), "STANDARD", null).andExpect(status().isCreated())));
    }

    /** Организация с единственным диспетчером (дешевле {@link #newOrganization()}: один пользователь). */
    private Org orgWithDispatcher() throws Exception {
        String name = unique("Орг");
        String dispatcherLogin = unique("disp");
        JsonNode created = read(createOrganization(superuser(), name, "STANDARD",
                dispatcherPayload("Диспетчер " + name, dispatcherLogin, PASSWORD)).andExpect(status().isCreated()));
        return new Org(idOf(created), name, idOf(created.get("firstDispatcher")), dispatcherLogin,
                login(dispatcherLogin, PASSWORD));
    }

    private Member addUser(Org org, String role) throws Exception {
        String userLogin = unique(role.toLowerCase(Locale.ROOT).substring(0, 4));
        JsonNode created = read(postJson(org.dispatcher(), "/api/users", map("fullName", role + " " + org.name(),
                "role", role, "login", userLogin, "initialPassword", PASSWORD)).andExpect(status().isCreated()));
        return new Member(idOf(created), userLogin);
    }

    private Map<String, Object> userRow(UUID userId) {
        return jdbc.queryForMap("select organization_id::text as organization_id, login, role, password_hash, "
                + "must_change_password, active, rate_caps from app_user where id = ?", userId);
    }

    private int usersInOrganization(UUID organizationId) {
        Integer count = jdbc.queryForObject("select count(*) from app_user where organization_id = ?",
                Integer.class, organizationId);
        return count == null ? 0 : count;
    }

    private int usersWithLogin(String login) {
        Integer count = jdbc.queryForObject("select count(*) from app_user where lower(login) = lower(?)",
                Integer.class, login);
        return count == null ? 0 : count;
    }

    private int organizationsNamed(String name) {
        Integer count = jdbc.queryForObject("select count(*) from organization where lower(name) = lower(?)",
                Integer.class, name);
        return count == null ? 0 : count;
    }

    /** Состояние подписки одной строкой: статус|уровень|срок (или «-» для бессрочной). */
    private String subscriptionState(UUID organizationId) {
        return jdbc.queryForObject("select subscription_status || '|' || subscription_tier || '|' || "
                + "coalesce(subscription_period_end::text, '-') from organization where id = ?",
                String.class, organizationId);
    }

    private List<AuditEvent> audit(String type, UUID organizationId) {
        return mongo.find(new Query(Criteria.where("type").is(type).and("organizationId").is(organizationId)),
                AuditEvent.class);
    }

    private List<AuditEvent> audit(String type, UUID organizationId, UUID userId) {
        return mongo.find(new Query(Criteria.where("type").is(type).and("organizationId").is(organizationId)
                .and("userId").is(userId)), AuditEvent.class);
    }

    private long auditCount(UUID organizationId) {
        return mongo.count(new Query(Criteria.where("organizationId").is(organizationId)), AuditEvent.class);
    }
}
