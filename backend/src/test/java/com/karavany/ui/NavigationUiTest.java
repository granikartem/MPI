package com.karavany.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * UI-10…UI-16 — навигация по карте переходов (TestPlan 5.2.4, п. 2; протокол 7.4.4).
 * <p>
 * Карта переходов по SRS 3.6.1 и {@code frontend/src/App.tsx}: без сессии на любом пути — форма входа (UC-25);
 * после входа {@code /} — стартовая страница с выбором только у суперпользователя (остальным ролям выбор
 * не нужен: редирект на {@code /requests}), {@code /requests} — консоль рейсов (суперпользователь без
 * {@code ?org=} — выбор организации), {@code /organizations} — консоль организаций (только суперпользователь,
 * FR-25; остальным — их консоль рейсов), {@code /users} — учётные записи (диспетчер и суперпользователь, UC-26;
 * остальным — «Недоступно»), {@code /profile} — профиль (UC-29). Для каждого экрана и роли проверяются прямая
 * ссылка (без сессии и в открытой сессии), обновление страницы и возврат кнопкой «Назад» браузера после перехода
 * по ссылке приложения: ожидается то же состояние экрана либо тот же отказ в доступе.
 * Окно — стационарный терминал 1024×768 (строка матрицы по умолчанию).
 */
@DisplayName("UI-10…UI-16 / US-2, SRS 3.6.1 — навигация по карте переходов")
class NavigationUiTest extends UiTestBase {

    private static final String SUPERUSER = "SUPERUSER";
    private static final String ORG = "{org}";

    // ------------------------------------------------------------------ строки параметров

    /** Экран, требование, роль, адрес, ожидаемое состояние, ссылка приложения для ухода и признак экрана после ухода. */
    static Stream<Arguments> allowedScreens() {
        return Stream.of(
                arguments("Стартовая страница", "UC-25", SUPERUSER, "/", "landing", "landing-open-organizations", "organizations-page"),
                arguments("Консоль рейсов", "UC-3", "DISPATCHER", "/requests", "console", "user-bar-profile", "profile-page"),
                arguments("Консоль рейсов", "UC-3", "WAREHOUSE_KEEPER", "/requests", "console", "user-bar-profile", "profile-page"),
                arguments("Консоль рейсов", "UC-3", "CARAVAN_MASTER", "/requests", "console", "user-bar-profile", "profile-page"),
                arguments("Консоль рейсов", "UC-3", "GUARD", "/requests", "console", "user-bar-profile", "profile-page"),
                arguments("Консоль рейсов", "UC-3", "MEDIC", "/requests", "console", "user-bar-profile", "profile-page"),
                arguments("Выбор организации", "UC-3, FR-25", SUPERUSER, "/requests", "console-picker", "user-bar-profile", "profile-page"),
                arguments("Рейсы организации", "UC-3, FR-25", SUPERUSER, "/requests?org=" + ORG, "console-org", "user-bar-profile", "profile-page"),
                arguments("Консоль организаций", "UC-32", SUPERUSER, "/organizations", "organizations", "organizations-nav-dispatch", "console-page"),
                arguments("Учётные записи", "UC-26", "DISPATCHER", "/users", "users", "users-nav-requests", "console-page"),
                arguments("Учётные записи организации", "UC-26", SUPERUSER, "/users?org=" + ORG, "users", "users-nav-requests", "console-page"),
                arguments("Учётные записи без выбранной организации", "UC-26", SUPERUSER, "/users", "users-no-org", "users-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", "DISPATCHER", "/profile", "profile", "profile-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", "WAREHOUSE_KEEPER", "/profile", "profile", "profile-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", "CARAVAN_MASTER", "/profile", "profile", "profile-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", "GUARD", "/profile", "profile", "profile-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", "MEDIC", "/profile", "profile", "profile-nav-requests", "console-page"),
                arguments("Профиль", "UC-29", SUPERUSER, "/profile", "profile", "profile-nav-requests", "console-page"));
    }

    /** Экран под запрещённой ролью: ожидается отказ в доступе (FR-25 — консоль организаций, UC-26/US-5 — учётные записи). */
    static Stream<Arguments> deniedScreens() {
        return Stream.of(
                arguments("Консоль организаций", "UC-32, FR-25", "DISPATCHER", "/organizations", "denied-organizations", "user-bar-profile", "profile-page"),
                arguments("Консоль организаций", "UC-32, FR-25", "WAREHOUSE_KEEPER", "/organizations", "denied-organizations", "user-bar-profile", "profile-page"),
                arguments("Консоль организаций", "UC-32, FR-25", "CARAVAN_MASTER", "/organizations", "denied-organizations", "user-bar-profile", "profile-page"),
                arguments("Консоль организаций", "UC-32, FR-25", "GUARD", "/organizations", "denied-organizations", "user-bar-profile", "profile-page"),
                arguments("Консоль организаций", "UC-32, FR-25", "MEDIC", "/organizations", "denied-organizations", "user-bar-profile", "profile-page"),
                arguments("Учётные записи", "UC-26, US-5", "WAREHOUSE_KEEPER", "/users", "denied-users", "users-nav-requests", "console-page"),
                arguments("Учётные записи", "UC-26, US-5", "CARAVAN_MASTER", "/users", "denied-users", "users-nav-requests", "console-page"),
                arguments("Учётные записи", "UC-26, US-5", "GUARD", "/users", "denied-users", "users-nav-requests", "console-page"),
                arguments("Учётные записи", "UC-26, US-5", "MEDIC", "/users", "denied-users", "users-nav-requests", "console-page"));
    }

    // ------------------------------------------------------------------ UI-10, UI-11: экран под ролью

    @ParameterizedTest(name = "UI-10 / US-2, {1} — «{0}» ({3}) под разрешённой ролью {2}: прямая ссылка, обновление, возврат — то же состояние")
    @MethodSource("allowedScreens")
    @DisplayName("UI-10 / US-2, SRS 3.6.1 — экран под разрешённой ролью: прямая ссылка, обновление, возврат")
    void allowedRoleKeepsScreenState(String screen, String requirement, String role, String path, String state,
                                     String leaveVia, String leaveMarker) throws Exception {
        walkScreen(role, path, state, leaveVia, leaveMarker);
    }

    @ParameterizedTest(name = "UI-11 / US-2, {1} — «{0}» ({3}) под запрещённой ролью {2}: прямая ссылка, обновление, возврат — отказ в доступе")
    @MethodSource("deniedScreens")
    @DisplayName("UI-11 / US-2, SRS 3.6.1 — экран под запрещённой ролью: прямая ссылка, обновление, возврат — отказ")
    void forbiddenRoleIsDenied(String screen, String requirement, String role, String path, String state,
                               String leaveVia, String leaveMarker) throws Exception {
        walkScreen(role, path, state, leaveVia, leaveMarker);
    }

    /**
     * Общий сценарий строки: прямая ссылка без сессии → форма входа → вход на этом адресе → состояние экрана;
     * обновление страницы; уход по ссылке приложения и «Назад» браузера; прямая ссылка в открытой сессии.
     * После каждого шага — то же состояние и тот же адрес.
     */
    private void walkScreen(String role, String pathTemplate, String state, String leaveVia, String leaveMarker)
            throws Exception {
        TestOrg org = newOrganization();
        String path = pathTemplate.replace(ORG, org.id().toString());

        signIn(org, role, path);
        assertState(state, org, role);
        assertThat(device().currentPath()).as("адрес после входа по прямой ссылке").isEqualTo(path);

        device().reload();
        assertState(state, org, role);
        assertThat(device().currentPath()).as("адрес после обновления").isEqualTo(path);

        click(leaveVia);
        waitVisible(leaveMarker);
        assertThat(device().currentPath()).as("ушли с экрана по ссылке приложения").isNotEqualTo(path);
        device().back();
        assertState(state, org, role);
        assertThat(device().currentPath()).as("адрес после «Назад»").isEqualTo(path);

        open(path);
        assertState(state, org, role);
        assertThat(device().currentPath()).as("адрес прямой ссылки в открытой сессии").isEqualTo(path);
        assertThat(device().horizontalOverflow()).as("горизонтальная прокрутка на %s", environment()).isZero();
    }

    // ------------------------------------------------------------------ UI-12, UI-13: без сессии

    @ParameterizedTest(name = "UI-12 / US-2, UC-25 — прямая ссылка {0} без сессии: форма входа, после обновления — снова форма входа")
    @ValueSource(strings = {"/", "/requests", "/requests?org=" + ORG, "/organizations", "/users", "/profile"})
    @DisplayName("UI-12 / US-2, UC-25 — прямая ссылка без сессии ведёт на форму входа")
    void anonymousDirectLinkShowsLogin(String pathTemplate) throws Exception {
        TestOrg org = newOrganization();
        String path = pathTemplate.replace(ORG, org.id().toString());

        open(path);
        assertState("login", org, null);
        assertThat(device().currentPath()).as("адрес сохраняется для входа на нём же").isEqualTo(path);

        device().reload();
        assertState("login", org, null);
        assertThat(device().currentPath()).isEqualTo(path);
    }

    @Test
    @DisplayName("UI-13 / US-2, UC-25 — после выхода «Назад» и обновление не показывают экраны сессии: только форма входа")
    void backAfterLogoutDoesNotRevealScreens() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        assertState("console", org, "DISPATCHER");
        click("user-bar-profile");
        assertState("profile", org, "DISPATCHER");

        click("user-bar-logout");
        assertState("login", org, null);

        device().back();
        assertState("login", org, null);
        device().reload();
        assertState("login", org, null);
    }

    // ------------------------------------------------------------------ UI-14, UI-15: цепочки переходов

    @Test
    @DisplayName("UI-14 / US-2, US-5, UC-26 — переходы диспетчера: / → консоль → учётные записи → профиль и «Назад» по цепочке")
    void dispatcherTransitionChainAndBack() throws Exception {
        TestOrg org = newOrganization();
        // Стартовая с выбором — только у суперпользователя: диспетчер после входа с "/" сразу в терминале рейсов.
        loginAs(org, "DISPATCHER", "/");
        assertState("console", org, "DISPATCHER");
        assertThat(device().currentPath()).isEqualTo("/requests");
        assertThat(isPresent("landing-page")).as("диспетчеру Landing не показывается").isFalse();

        click("console-nav-users");
        assertState("users", org, "DISPATCHER");
        assertThat(device().currentPath()).isEqualTo("/users");

        click("user-bar-profile");
        assertState("profile", org, "DISPATCHER");
        assertThat(device().currentPath()).isEqualTo("/profile");

        device().back();
        assertState("users", org, "DISPATCHER");
        assertThat(device().currentPath()).isEqualTo("/users");
        device().back();
        assertState("console", org, "DISPATCHER");
        assertThat(device().currentPath()).isEqualTo("/requests");
        assertThat(isPresent("landing-page")).as("«Назад» не возвращает к выбору консолей").isFalse();
    }

    @Test
    @DisplayName("UI-10 / UI-14, UC-25 — стартовая с выбором только у суперпользователя: остальные роли после входа с / сразу в /requests")
    void landingChoiceOnlyForSuperuser() throws Exception {
        TestOrg org = newOrganization();
        for (String role : List.of("DISPATCHER", "WAREHOUSE_KEEPER", "CARAVAN_MASTER", "GUARD", "MEDIC")) {
            loginAs(org, role, "/");
            waitVisible("console-page");
            assertThat(isPresent("landing-page")).as("Landing не показывается роли %s", role).isFalse();
            assertThat(device().currentPath()).as("роль %s сразу попадает в терминал рейсов", role).isEqualTo("/requests");
            assertThat(isPresent("console-nav-home")).as("«на главную» не показывается роли %s", role).isFalse();
            click("user-bar-logout");
            waitVisible("login-form");
            assertThat(device().currentPath()).as("после выхода — снова / с формой входа").isEqualTo("/");
        }

        loginAsSuperuser("/");
        waitVisible("landing-page");
        assertThat(device().currentPath()).isEqualTo("/");
        device().reload();
        waitVisible("landing-page");
        click("landing-open-organizations");
        waitVisible("organizations-page");
        assertThat(device().currentPath()).isEqualTo("/organizations");
        open("/");
        waitVisible("landing-page");
        click("landing-open-requests");
        waitVisible("console-page");
        assertThat(device().currentPath()).isEqualTo("/requests");
        waitVisible("console-nav-home");
    }

    @Test
    @DisplayName("UI-15 / US-2, UC-3, FR-25 — суперпользователь: выбор организации, обновление и «Назад» сохраняют выбранную организацию")
    void superuserOrganizationSelectionSurvivesNavigation() throws Exception {
        TestOrg org = newOrganization();
        String orgPath = "/requests?org=" + org.id();
        loginAsSuperuser("/requests");
        assertState("console-picker", org, SUPERUSER);

        click("console-org-open-" + org.id());
        assertState("console-org", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo(orgPath);

        device().reload();
        assertState("console-org", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo(orgPath);

        click("console-nav-users");
        assertState("users", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo("/users?org=" + org.id());

        device().back();
        assertState("console-org", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo(orgPath);

        click("console-nav-all-organizations");
        assertState("console-picker", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo("/requests");
        device().back();
        assertState("console-org", org, SUPERUSER);
        assertThat(device().currentPath()).isEqualTo(orgPath);
    }

    // ------------------------------------------------------------------ UI-16: карточка рейса

    @Test
    @DisplayName("UI-16 / US-2, UC-2, UC-3 — карточка рейса: обновление страницы сохраняет открытую карточку")
    void tripCardSurvivesReload() throws Exception {
        TestOrg org = newOrganization();
        UUID requestId = newRequest(org, 1000);
        loginAs(org, "DISPATCHER", "/requests");
        click("registry-open-" + requestId);
        device().waitAttribute("trip-detail", "data-request-id", requestId.toString());
        waitVisible("trip-path");
        String cardPath = device().currentPath();

        device().reload();
        device().waitAttribute("trip-detail", "data-request-id", requestId.toString());
        waitVisible("trip-path");
        assertThat(device().currentPath()).isEqualTo(cardPath);
    }

    // ------------------------------------------------------------------ вход и ожидаемые состояния

    private void signIn(TestOrg org, String role, String path) {
        if (SUPERUSER.equals(role)) {
            loginAsSuperuser(path);
        } else {
            loginAs(org, role, path);
        }
    }

    /** Признаки состояния экрана: элементы по data-testid и их текст (данные своей организации). */
    private void assertState(String state, TestOrg org, String role) {
        switch (state) {
            case "login" -> {
                waitVisible("login-form");
                assertThat(isPresent("user-bar")).as("без сессии шапки пользователя нет").isFalse();
                assertThat(isPresent("console-page") || isPresent("users-page") || isPresent("profile-page")
                        || isPresent("organizations-page") || isPresent("landing-page"))
                        .as("без сессии экраны не показываются").isFalse();
            }
            case "landing" -> {
                waitVisible("landing-page");
                assertThat(isPresent("console-page")).isFalse();
            }
            case "console", "denied-organizations" -> {
                waitVisible("console-page");
                waitVisible("registry");
                waitText("user-bar-name", org.name());
                if ("DISPATCHER".equals(role)) {
                    waitVisible("request-form");
                    waitVisible("console-nav-users");
                } else {
                    assertThat(isPresent("request-form")).as("форма заявки только у диспетчера").isFalse();
                    assertThat(isPresent("console-nav-users")).as("учётные записи только у диспетчера").isFalse();
                }
                assertThat(isPresent("console-nav-organizations")).as("консоль организаций — только суперпользователь").isFalse();
                assertThat(isPresent("console-nav-home")).as("«на главную» (Landing) — только суперпользователь").isFalse();
                assertThat(isPresent("organizations-page")).as("консоль организаций не показана").isFalse();
                assertThat(isPresent("organizations-registry")).isFalse();
            }
            case "console-picker" -> {
                waitVisible("console-org-picker");
                device().findPresent("console-org-row-" + org.id());
                assertThat(isPresent("console-org-banner")).isFalse();
            }
            case "console-org" -> {
                waitVisible("console-org-banner");
                waitText("console-org-title", org.name());
                waitVisible("registry");
                assertThat(isPresent("console-org-picker")).isFalse();
            }
            case "organizations" -> {
                waitVisible("organizations-page");
                waitVisible("organizations-form");
                device().findPresent("organizations-row-" + org.id());
            }
            case "users" -> {
                waitVisible("users-page");
                waitVisible("users-form");
                device().findPresent("users-row-" + org.userId("DISPATCHER"));
                assertThat(isPresent("users-forbidden")).isFalse();
            }
            case "users-no-org" -> {
                waitVisible("users-no-organization");
                assertThat(isPresent("users-form")).isFalse();
            }
            case "denied-users" -> {
                waitText("users-forbidden", "Недоступно");
                assertThat(isPresent("users-form")).as("форма создания учётной записи скрыта").isFalse();
                assertThat(isPresent("users-table")).as("список учётных записей скрыт").isFalse();
            }
            case "profile" -> {
                waitVisible("profile-page");
                waitText("profile-identity", SUPERUSER.equals(role) ? SUPERUSER_LOGIN : org.login(role));
            }
            default -> throw new IllegalArgumentException("Неизвестное состояние экрана: " + state);
        }
    }
}
