package com.karavany.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UI-30…UI-35 — состояния экранов с чтением данных (TestPlan 5.2.4, п. 5; протокол 7.4.4).
 * <p>
 * Для каждого экрана, читающего данные, четыре состояния: нет данных — набор без записей и понятный текст;
 * задержка — сетевой профиль «ограниченная связь» (256 Кбит/с, RTT 1000 мс) и отсутствие связи — Offline
 * (TestPlan 8.1, п. 3; Chrome DevTools через CDP); ошибка внешнего сервиса — заглушка WireMock Wasteland Intel
 * и NCR отвечает 5xx или не отвечает дольше таймаута клиента (2 с). Ожидается понятный текст состояния
 * и сохранение введённых данных. Профиль связи переключается после входа ({@link UiDevice#network}).
 */
@DisplayName("UI-30…UI-35 / US-2, US-4 — состояния экранов: нет данных, задержка, нет связи, сбой внешнего сервиса")
class ScreenStatesUiTest extends UiTestBase {

    /** КПП маршрута «Primm → Novac» (пункт NOVAC), пошлину которого отдаёт NCR. */
    private static final String GATE = "CAMP_SEARCHLIGHT";
    /** Задержка ответа заглушки больше таймаута чтения клиентов Intel и NCR (2 с). */
    private static final int BEYOND_CLIENT_TIMEOUT_MS = 3500;

    // ================================================================== UI-30: нет данных

    static Stream<Arguments> emptyStates() {
        return Stream.of(
                arguments("registry-organization", "Реестр рейсов новой организации", "UC-3"),
                arguments("registry-archive", "Срез «Архив» без завершённых рейсов", "UC-4"),
                arguments("archive-search", "Поиск по архиву без совпадений", "UC-4"),
                arguments("users", "Учётные записи организации без пользователей", "UC-26"),
                arguments("staff", "Справочник сотрудников с пустым отбором", "UC-10"),
                arguments("trip-card", "Карточка нового рейса: команда и манифест", "UC-9, UC-11"),
                arguments("risk-modal", "Окно risk_score без оценки", "UC-7"));
    }

    @ParameterizedTest(name = "UI-30 / US-2, {2} — {1}: нет данных — набор без записей и понятный текст")
    @MethodSource("emptyStates")
    @DisplayName("UI-30 / US-2 — нет данных: набор без записей и понятный текст")
    void emptyDataShowsClearText(String state, String screen, String requirement) throws Exception {
        switch (state) {
            case "registry-organization" -> {
                TestOrg org = newOrganization();
                loginAs(org, "DISPATCHER", "/requests");
                waitText("registry-empty-organization", "В организации ещё нет заявок на перевозку");
                assertThat(isPresent("registry-table")).isFalse();
                assertThat(rowKeys("registry-row-")).isEmpty();
                waitVisible("request-form");
            }
            case "registry-archive" -> {
                TestOrg org = newOrganization();
                newRequest(org, 1000);
                loginAs(org, "DISPATCHER", "/requests");
                device().waitRowCount("registry-row-", 1);
                click("registry-scope-completed");
                waitText("registry-empty-scope", "пока нет рейсов");
                assertThat(rowKeys("registry-row-")).isEmpty();
            }
            case "archive-search" -> {
                TestOrg org = newOrganization();
                UUID closed = newRequest(org, 1000);
                completeTrip(org, closed);
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-scope-completed");
                device().waitRowCount("registry-row-", 1);
                String query = unique("нет-такого-груза");
                type("registry-archive-query", query);
                click("registry-archive-submit");
                waitText("registry-empty-filtered", "не подошёл ни один рейс");
                assertThat(rowKeys("registry-row-")).isEmpty();
                assertThat(value("registry-archive-query")).as("строка поиска сохранена").isEqualTo(query);
            }
            case "users" -> {
                UUID emptyOrg = organizationWithoutUsers();
                loginAsSuperuser("/users?org=" + emptyOrg);
                waitText("users-empty", "Пользователей пока нет");
                assertThat(isPresent("users-table")).isFalse();
                waitVisible("users-form");
            }
            case "staff" -> {
                TestOrg org = newOrganization();
                mvc.perform(post("/api/users/" + org.userId("MEDIC") + "/deactivate").session(org.as("DISPATCHER")))
                        .andExpect(status().isOk());
                loginAs(org, "DISPATCHER", "/requests");
                click("console-staff-toggle");
                waitVisible("console-staff-table");
                select("console-staff-filter-role", "MEDIC");
                setChecked("console-staff-filter-free", true);
                waitText("console-staff-empty", "По этому отбору сотрудники не найдены");
                assertThat(rowKeys("console-staff-row-")).isEmpty();
                assertThat(value("console-staff-filter-role")).as("отбор сохранён").isEqualTo("MEDIC");
            }
            case "trip-card" -> {
                TestOrg org = newOrganization();
                UUID draft = newRequest(org, 1000);
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-open-" + draft);
                waitText("team-empty", "Сотрудники пока не назначены");
                waitText("manifest-empty", "Манифест пока не создан");
                assertThat(rowKeys("team-member-")).isEmpty();
                assertThat(isPresent("manifest-table")).isFalse();
            }
            case "risk-modal" -> {
                TestOrg org = newOrganization();
                UUID draft = newRequest(org, 1000);
                mvc.perform(delete("/api/requests/" + draft + "/risk").session(org.as("DISPATCHER")))
                        .andExpect(status().isOk());
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-risk-badge-" + draft);
                waitText("risk-modal-empty", "Оценка ещё не рассчитана");
                assertThat(isPresent("risk-modal-segments")).isFalse();
            }
            default -> throw new IllegalArgumentException(state);
        }
        screenshot("empty-" + state);
    }

    // ================================================================== UI-31: задержка

    static Stream<Arguments> latencyStates() {
        return Stream.of(
                arguments("registry", "Обновление реестра рейсов", "UC-3"),
                arguments("users", "Переход к учётным записям", "UC-26"),
                arguments("trip-card", "Открытие карточки рейса", "UC-2, UC-9"),
                arguments("staff", "Справочник сотрудников", "UC-10"),
                arguments("risk-modal", "Окно risk_score", "UC-7"));
    }

    @ParameterizedTest(name = "UI-31 / US-2, {2} — {1} при ограниченной связи (256 Кбит/с, RTT 1000 мс): текст загрузки, данные, ввод сохранён")
    @MethodSource("latencyStates")
    @DisplayName("UI-31 / US-2, TestPlan 8.1 — задержка: понятный текст загрузки, затем данные; ввод сохранён")
    void latencyShowsLoadingTextAndKeepsInput(String state, String screen, String requirement) throws Exception {
        TestOrg org = newOrganization();
        UUID draft = newRequest(org, 1000);
        loginAs(org, "DISPATCHER", "/requests");
        device().waitRowCount("registry-row-", 1);
        String typed = "Ввод до задержки " + unique("груз");
        type("request-form-cargo-description", typed);

        device().network(NetworkProfile.LIMITED);
        switch (state) {
            case "registry" -> {
                click("registry-reload");
                waitText("registry-loading-indicator", "обновление");
                waitGone("registry-loading-indicator");
                waitVisible("registry-row-" + draft);
            }
            case "users" -> {
                click("console-nav-users");
                waitText("users-loading", "Загрузка");
                waitVisible("users-row-" + org.userId("DISPATCHER"));
                assertThat(isPresent("users-error")).isFalse();
            }
            case "trip-card" -> {
                click("registry-open-" + draft);
                waitText("trip-loading", "Загрузка");
                waitVisible("trip-path");
                waitText("trip-status", "Черновик");
            }
            case "staff" -> {
                click("console-staff-toggle");
                waitText("console-staff-loading", "Загрузка");
                waitVisible("console-staff-row-" + org.userId("MEDIC"));
            }
            case "risk-modal" -> {
                click("registry-risk-badge-" + draft);
                waitText("risk-modal-loading", "Загрузка");
                waitVisible("risk-modal-score");
            }
            default -> throw new IllegalArgumentException(state);
        }
        screenshot("limited-" + state);
        if (!"users".equals(state)) {
            assertThat(value("request-form-cargo-description")).as("ввод формы заявки сохранён").isEqualTo(typed);
        }
    }

    // ================================================================== UI-32: нет связи

    static Stream<Arguments> offlineStates() {
        return Stream.of(
                arguments("registry", "Обновление реестра рейсов", "UC-3"),
                arguments("console", "Переход в консоль рейсов", "UC-3"),
                arguments("users", "Переход к учётным записям", "UC-26"),
                arguments("trip-card", "Открытие карточки рейса", "UC-2, UC-9"),
                arguments("staff", "Справочник сотрудников", "UC-10"),
                arguments("request-form", "Отправка формы новой заявки", "UC-1, US-4"),
                arguments("user-form", "Отправка формы учётной записи", "UC-26, US-4"));
    }

    @ParameterizedTest(name = "UI-32 / US-2, {2} — {1} без связи (Offline): понятный текст ошибки, ввод сохранён, после возврата связи работает")
    @MethodSource("offlineStates")
    @DisplayName("UI-32 / US-2, TestPlan 8.1 — отсутствие связи: понятный текст, ввод сохранён, восстановление")
    void offlineShowsClearErrorAndKeepsInput(String state, String screen, String requirement) throws Exception {
        TestOrg org = newOrganization();
        UUID draft = newRequest(org, 1000);
        String typed = "Груз без связи " + unique("ящики");
        switch (state) {
            case "registry" -> {
                loginAs(org, "DISPATCHER", "/requests");
                device().waitRowCount("registry-row-", 1);
                type("request-form-cargo-description", typed);
                device().network(NetworkProfile.OFFLINE);
                click("registry-reload");
                waitText("registry-error", "сервер недоступен");
                assertThat(rowKeys("registry-row-")).as("частичные данные не показываются").isEmpty();
                assertThat(value("request-form-cargo-description")).isEqualTo(typed);
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("registry-retry");
                waitVisible("registry-row-" + draft);
                assertThat(value("request-form-cargo-description")).isEqualTo(typed);
            }
            case "console" -> {
                loginAs(org, "DISPATCHER", "/profile");
                waitVisible("profile-form");
                device().network(NetworkProfile.OFFLINE);
                click("profile-nav-requests");
                waitText("console-health", "сервер недоступен");
                waitText("registry-error", "сервер недоступен");
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("registry-retry");
                waitVisible("registry-row-" + draft);
            }
            case "users" -> {
                loginAs(org, "DISPATCHER", "/requests");
                waitVisible("console-nav-users");
                device().network(NetworkProfile.OFFLINE);
                click("console-nav-users");
                waitText("users-error", "Не удалось загрузить пользователей");
                waitVisible("users-form");
                screenshot("offline-" + state);
            }
            case "trip-card" -> {
                loginAs(org, "DISPATCHER", "/requests");
                device().waitRowCount("registry-row-", 1);
                device().network(NetworkProfile.OFFLINE);
                click("registry-open-" + draft);
                waitText("trip-load-error", "Не удалось загрузить документы рейса");
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("trip-load-retry");
                waitVisible("trip-path");
                assertThat(isPresent("trip-load-error")).isFalse();
            }
            case "staff" -> {
                loginAs(org, "DISPATCHER", "/requests");
                waitVisible("console-staff-toggle");
                device().network(NetworkProfile.OFFLINE);
                click("console-staff-toggle");
                waitText("console-staff-error", "Не удалось загрузить список сотрудников");
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("console-staff-retry");
                waitVisible("console-staff-row-" + org.userId("MEDIC"));
            }
            case "request-form" -> {
                loginAs(org, "DISPATCHER", "/requests");
                waitVisible("request-form");
                type("request-form-cargo-description", typed);
                type("request-form-cargo-value", "4321");
                device().network(NetworkProfile.OFFLINE);
                click("request-form-submit");
                waitText("request-form-error", "Ошибка создания заявки");
                assertThat(value("request-form-cargo-description")).isEqualTo(typed);
                assertThat(value("request-form-cargo-value")).isEqualTo("4321");
                assertThat(isPresent("trip-detail")).isFalse();
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("request-form-submit");
                waitText("trip-cargo", typed);
                device().waitRowCount("registry-row-", 2);
            }
            case "user-form" -> {
                loginAs(org, "DISPATCHER", "/users");
                waitVisible("users-table");
                String login = unique("offl");
                type("users-form-full-name", "Охранник без связи");
                select("users-form-role", "GUARD");
                type("users-form-login", login);
                type("users-form-password", PASSWORD);
                device().network(NetworkProfile.OFFLINE);
                click("users-form-submit");
                waitText("users-form-error", "Не удалось создать учётную запись");
                assertThat(value("users-form-full-name")).isEqualTo("Охранник без связи");
                assertThat(value("users-form-login")).isEqualTo(login);
                assertThat(value("users-form-role")).isEqualTo("GUARD");
                screenshot("offline-" + state);
                device().network(NetworkProfile.ONLINE);
                click("users-form-submit");
                waitText("users-form-success", login);
            }
            default -> throw new IllegalArgumentException(state);
        }
    }

    static Stream<Arguments> offlineMisleadingStates() {
        return Stream.of(
                arguments("risk-modal", "Окно risk_score", "UC-7"),
                arguments("organizations", "Консоль организаций", "UC-32"),
                arguments("org-picker", "Выбор организации суперпользователем", "UC-3, FR-25"));
    }

    @ParameterizedTest(name = "UI-33 / US-2, {2} — {1} без связи: сообщение об отсутствии связи, а не «данных нет»")
    @MethodSource("offlineMisleadingStates")
    @Disabled("Дефект: при отсутствии связи экраны сообщают, что данных нет, вместо ошибки загрузки"
            + " (TestPlan 5.2.4 п. 5 — понятный текст состояния): окно risk_score — «Оценка ещё не рассчитана»"
            + " (frontend/src/components/RiskModal.tsx:32 — catch → setRisk(null)), консоль организаций и выбор"
            + " организации — «Организаций пока нет» (frontend/src/pages/Organizations.tsx:59,"
            + " frontend/src/pages/Console.tsx:40 — catch → пустой список)")
    @DisplayName("UI-33 / US-2, TestPlan 8.1 — отсутствие связи не выдаётся за отсутствие данных")
    void offlineIsNotShownAsEmptyData(String state, String screen, String requirement) throws Exception {
        TestOrg org = newOrganization();
        UUID draft = newRequest(org, 1000);
        switch (state) {
            case "risk-modal" -> {
                loginAs(org, "DISPATCHER", "/requests");
                device().waitRowCount("registry-row-", 1);
                device().network(NetworkProfile.OFFLINE);
                click("registry-risk-badge-" + draft);
                waitVisible("risk-modal");
                waitGone("risk-modal-loading");
                assertThat(isPresent("risk-modal-empty")).as("«Оценка ещё не рассчитана» при отсутствии связи").isFalse();
                assertThat(text("risk-modal")).containsAnyOf("Не удалось", "недоступ", "связ");
            }
            case "organizations" -> {
                loginAsSuperuser("/requests");
                waitVisible("console-nav-organizations");
                device().network(NetworkProfile.OFFLINE);
                click("console-nav-organizations");
                waitText("organizations-health", "API недоступен");
                assertThat(isPresent("organizations-registry-empty")).as("«Организаций пока нет» при отсутствии связи").isFalse();
                assertThat(text("organizations-registry")).containsAnyOf("Не удалось", "недоступ", "связ");
            }
            case "org-picker" -> {
                loginAsSuperuser("/organizations");
                waitVisible("organizations-nav-dispatch");
                device().network(NetworkProfile.OFFLINE);
                click("organizations-nav-dispatch");
                waitText("console-health", "сервер недоступен");
                waitVisible("console-org-picker");
                assertThat(isPresent("console-org-picker-empty")).as("«Организаций пока нет» при отсутствии связи").isFalse();
                assertThat(text("console-org-picker")).containsAnyOf("Не удалось", "недоступ", "связ");
            }
            default -> throw new IllegalArgumentException(state);
        }
    }

    // ================================================================== UI-34: сбой Wasteland Intel

    static Stream<Arguments> intelFailures() {
        return Stream.of(
                arguments("recalc", "500", "Пересчёт риска в реестре", "UC-7, UC-23"),
                arguments("recalc", "timeout", "Пересчёт риска в реестре", "UC-7, UC-23"),
                arguments("create", "500", "Создание заявки формой", "UC-1, UC-7"),
                arguments("create", "timeout", "Создание заявки формой", "UC-1, UC-7"),
                arguments("risk-modal", "500", "Окно risk_score", "UC-7, UC-23"));
    }

    @ParameterizedTest(name = "UI-34 / US-2, {3} — {2}: Wasteland Intel отвечает {1} — понятный текст «Intel недоступен», ввод сохранён")
    @MethodSource("intelFailures")
    @DisplayName("UI-34 / US-2, UC-23 — сбой Wasteland Intel: понятный текст и сохранение ввода")
    void intelFailureShowsClearTextAndKeepsInput(String action, String failure, String screen, String requirement)
            throws Exception {
        TestOrg org = newOrganization();
        UUID draft = newRequest(org, 1000);
        loginAs(org, "DISPATCHER", "/requests");
        device().waitRowCount("registry-row-", 1);
        String typed = "Груз при сбое Intel " + unique("ящики");
        type("request-form-cargo-description", typed);
        stubIntel(failure);

        switch (action) {
            case "recalc" -> {
                click("registry-recalc-" + draft);
                device().waitAttribute("registry-risk-badge-" + draft, "data-risk-status", "NA");
                waitText("registry-risk-badge-" + draft, "Н/Д");
                waitText("registry-recommendation-" + draft, "Wasteland Intel недоступен");
                assertThat(value("request-form-cargo-description")).as("ввод формы заявки сохранён").isEqualTo(typed);
            }
            case "create" -> {
                click("request-form-submit");
                waitText("trip-cargo", typed);
                String created = device().attribute("trip-detail", "data-request-id");
                click("trip-close");
                waitGone("trip-detail");
                device().waitAttribute("registry-risk-badge-" + created, "data-risk-status", "NA");
                waitText("registry-recommendation-" + created, "Wasteland Intel недоступен");
            }
            case "risk-modal" -> {
                click("registry-recalc-" + draft);
                device().waitAttribute("registry-risk-badge-" + draft, "data-risk-status", "NA");
                click("registry-risk-badge-" + draft);
                waitText("risk-modal-status-note", "Wasteland Intel недоступен");
                assertThat(value("request-form-cargo-description")).isEqualTo(typed);
            }
            default -> throw new IllegalArgumentException(action);
        }
        screenshot("intel-" + failure + "-" + action);
    }

    // ================================================================== UI-35: сбой NCR

    static Stream<Arguments> ncrFailures() {
        return Stream.of(arguments("500"), arguments("timeout"));
    }

    @ParameterizedTest(name = "UI-35 / US-1, UC-18, UC-24 — пошлина КПП: NCR отвечает {0} — «Данные NCR недоступны», выбор КПП и квитанция сохранены")
    @MethodSource("ncrFailures")
    @DisplayName("UI-35 / US-1, UC-18, UC-24 — сбой NCR при отметке КПП: понятный текст и сохранение ввода")
    void ncrFailureShowsWarningAndKeepsInput(String failure) throws Exception {
        TestOrg org = newOrganization();
        UUID enRoute = readyRequest(org);
        depart(org, enRoute);
        loginAs(org, "CARAVAN_MASTER", "/requests");
        click("registry-open-" + enRoute);
        click("field-action-gate");
        waitVisible("field-form");
        select("field-form-gate", GATE);
        String receipt = "КВ-" + unique("ncr");
        type("field-form-receipt", receipt);
        stubNcr(failure);

        click("field-form-toll-load");
        waitText("field-form-toll-warning", "Данные NCR недоступны");
        assertThat(isPresent("field-form-toll-amount")).as("пошлина без ответа NCR не подставлена").isFalse();
        assertThat(value("field-form-gate")).as("выбранный КПП сохранён").isEqualTo(GATE);
        assertThat(value("field-form-receipt")).as("номер квитанции сохранён").isEqualTo(receipt);
        screenshot("ncr-" + failure);

        EXTERNAL.resetAll();
        click("field-form-toll-load");
        waitVisible("field-form-toll-amount");
        assertThat(isPresent("field-form-toll-warning")).isFalse();
        assertThat(value("field-form-receipt")).isEqualTo(receipt);
    }

    // ================================================================== помощники

    /** Организация, созданная суперпользователем без первого диспетчера (UC-32, альт. поток): пользователей нет. */
    private UUID organizationWithoutUsers() throws Exception {
        JsonNode created = body(mvc.perform(post("/api/organizations").session(superuser())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("name", unique("Пустая"), "subscriptionTier", "STANDARD"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(created.get("id").asText());
    }

    private static ResponseDefinitionBuilder failure(String kind) {
        return "timeout".equals(kind)
                ? aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody("{}").withFixedDelay(BEYOND_CLIENT_TIMEOUT_MS)
                : aResponse().withStatus(Integer.parseInt(kind)).withBody("{\"error\":\"unavailable\"}");
    }

    private static void stubIntel(String kind) {
        EXTERNAL.stubFor(get(urlPathEqualTo("/threats")).atPriority(1).willReturn(failure(kind)));
    }

    private static void stubNcr(String kind) {
        EXTERNAL.stubFor(get(urlPathEqualTo("/ncr/tolls/" + GATE)).atPriority(1).willReturn(failure(kind)));
    }
}
