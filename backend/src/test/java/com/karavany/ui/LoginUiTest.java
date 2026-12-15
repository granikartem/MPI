package com.karavany.ui;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * UI-00 — дымовой UI-тест инфраструктуры (TestPlan 5.2.4): вход через форму UC-25 в Chrome/Firefox
 * по строке матрицы ({@code -Dui.browser}, {@code -Dui.viewport}, {@code -Dui.network}).
 */
@DisplayName("UI-00 / UC-25: вход через форму")
class LoginUiTest extends UiTestBase {

    @Test
    @DisplayName("UI-00 / UC-25, осн. поток: диспетчер входит через форму и попадает в консоль своей организации")
    void dispatcherLogsInThroughFormAndSeesConsole() throws Exception {
        TestOrg org = newOrganization();

        open("/requests");
        waitVisible("login-form");
        assertThat(text("login-hint")).contains("администратор");
        type("login-username", org.login("DISPATCHER"));
        type("login-password", PASSWORD);
        click("login-submit");

        waitVisible("console-page");
        waitVisible("registry");
        waitVisible("request-form");
        assertThat(text("user-bar-name")).contains(org.name());
        assertThat(isPresent("login-form")).isFalse();
        assertThat(device().currentPath()).isEqualTo("/requests");
        assertThat(steps()).as("открыть экран и нажать «Войти»: %s", stepLog()).isEqualTo(2);
        assertThat(device().horizontalOverflow()).as("горизонтальная прокрутка на %s", environment()).isZero();
        screenshot("console");
    }

    @Test
    @DisplayName("UI-00 / UC-25, альт. поток 3а: неверный пароль — сообщение у формы, ввод логина сохранён, после исправления вход выполняется")
    void wrongPasswordShowsMessageAndKeepsInput() throws Exception {
        TestOrg org = newOrganization();
        String login = org.login("DISPATCHER");

        open("/requests");
        type("login-username", login);
        type("login-password", "wrong-" + PASSWORD);
        click("login-submit");

        waitText("login-error", "Неверный логин или пароль");
        assertThat(value("login-username")).isEqualTo(login);
        assertThat(isPresent("console-page")).isFalse();
        screenshot("wrong-password");

        type("login-password", PASSWORD);
        click("login-submit");
        waitVisible("console-page");
        assertThat(isPresent("login-error")).isFalse();
    }

    @Test
    @DisplayName("UI-00 / UC-25: выход завершает сессию — после обновления страницы снова форма входа")
    void logoutEndsSession() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("console-page");

        click("user-bar-logout");
        waitVisible("login-form");
        device().reload();
        waitVisible("login-form");
        assertThat(isPresent("console-page")).isFalse();
    }

    @Test
    @Disabled("Дефект: после входа на /login диспетчер попадает на стартовую страницу с кнопками обеих консолей,"
            + " а не в интерфейс своей роли (UC-25 осн. поток, шаг 5); App.tsx: путь /login не обрабатывается"
            + " и рендерится Landing")
    @DisplayName("UI-00 / UC-25, шаг 5: вход на /login открывает доступный роли интерфейс — консоль диспетчера")
    void loginPageOpensRoleInterface() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER");
        waitVisible("console-page");
        assertThat(isPresent("landing-page")).isFalse();
    }
}
