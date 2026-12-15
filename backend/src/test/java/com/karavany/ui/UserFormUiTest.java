package com.karavany.ui;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * UI-70…UI-80 — формы учётных записей: создание (UC-26), смена роли (UC-27), деактивация (UC-28), профиль (UC-29),
 * сброс учётных данных (UC-30), ставка (UC-31). TestPlan 5.2.4, пп. 3–4; протокол 7.4.4, строка UI-02 / US-2;
 * требования US-4 (подсказки и валидация) и US-5 (операции диспетчер выполняет сам).
 * <p>
 * Данные — своя организация через REST ({@code newOrganization()}), вход — через форму. Пароль и профиль
 * {@code admin} не меняются: профиль проверяется на охраннике своей организации.
 */
@DisplayName("UI-70…UI-80 / US-2, US-4, US-5, UC-26…UC-31 — формы учётных записей и профиля")
class UserFormUiTest extends FormUiTestBase {

    private static final String NEW_PASSWORD = "Passw0rd-ui-new";

    // ================================================================== UI-70: подсказки

    static Stream<Arguments> userFields() {
        return Stream.of(
                arguments("create", "users-form-full-name", "ФИО", "UC-26"),
                arguments("create", "users-form-role", "Роль", "UC-26"),
                arguments("create", "users-form-login", "Логин", "UC-26"),
                arguments("create", "users-form-password", "Начальный пароль", "UC-26"),
                arguments("create", "users-form-contact", "Канал связи", "UC-26"),
                arguments("row", "role", "Роль", "UC-27"),
                arguments("row", "rate", "Ставка", "UC-31"),
                arguments("reset", "reset-login", "Новый логин", "UC-30"),
                arguments("reset", "reset-password", "Временный пароль, от 8 символов", "UC-30"),
                arguments("profile", "profile-current-password", "Текущий пароль", "UC-29"),
                arguments("profile", "profile-new-login", "Новый логин", "UC-29"),
                arguments("profile", "profile-new-password", "Новый пароль", "UC-29"),
                arguments("profile", "profile-repeat-password", "Повтор нового пароля", "UC-29"));
    }

    @ParameterizedTest(name = "UI-70 / US-4, {3} — поле {1}: подсказка «{2}»")
    @MethodSource("userFields")
    @DisplayName("UI-70 / US-4, UC-26…UC-31 — у каждого поля форм учётных записей есть подсказка")
    void everyUserFieldHasHint(String screen, String field, String expected, String requirement) throws Exception {
        TestOrg org = newOrganization();
        String testId = field;
        switch (screen) {
            case "create" -> {
                loginAs(org, "DISPATCHER", "/users");
                waitVisible("users-form");
                assertThat(text("users-form-hint")).contains("Пароль не короче 8 символов");
            }
            case "row" -> {
                loginAs(org, "DISPATCHER", "/users");
                testId = row(org.userId("GUARD"), field);
            }
            case "reset" -> {
                loginAs(org, "DISPATCHER", "/users");
                click(row(org.userId("GUARD"), "reset"));
                testId = row(org.userId("GUARD"), field);
            }
            case "profile" -> loginAs(org, "GUARD", "/profile");
            default -> throw new IllegalArgumentException(screen);
        }
        waitVisible(testId);
        assertHint(testId, expected);
    }

    // ================================================================== UI-71: сохранение

    @Test
    @DisplayName("UI-71 / US-5, UC-26 — допустимые значения: сообщение об успехе, строка пользователя в списке, форма очищена")
    void validUserIsCreatedAndListed() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/users");
        waitVisible("users-row-" + org.userId("GUARD"));
        List<String> before = rowKeys("users-row-");
        resetSteps();
        String login = unique("ui71");
        String fullName = "Охранник " + login;

        type("users-form-full-name", fullName);
        select("users-form-role", "GUARD");
        type("users-form-login", login);
        type("users-form-password", NEW_PASSWORD);
        type("users-form-contact", "голофон 71");
        for (String field : List.of("users-form-full-name", "users-form-role", "users-form-login", "users-form-password",
                "users-form-contact")) {
            assertAccepted(field);
        }
        click("users-form-submit");

        waitText("users-form-success", "Создана учётная запись " + login);
        assertThat(text("users-form-success")).contains("Охранник");
        String id = waitNewRow("users-row-", before);
        assertThat(text(row(id, "name"))).contains(fullName);
        assertThat(text(row(id, "login"))).isEqualTo(login);
        assertThat(value(row(id, "role"))).isEqualTo("GUARD");
        assertThat(text(row(id, "access"))).contains("Активна");
        assertThat(isPresent(row(id, "must-change-password"))).as("начальный пароль требует смены").isTrue();
        assertThat(value("users-form-full-name")).as("форма очищена после сохранения").isEmpty();
        assertThat(value("users-form-login")).isEmpty();
        assertThat(steps()).as("создание учётной записи — одно действие").isEqualTo(1);
        evidence("UI-71", "users");
    }

    // ================================================================== UI-72: пустое обязательное поле

    static Stream<Arguments> requiredUserFields() {
        return Stream.of(
                arguments("users-form-full-name", "ФИО"),
                arguments("users-form-login", "Логин"),
                arguments("users-form-password", "Начальный пароль"));
    }

    @ParameterizedTest(name = "UI-72 / US-4, UC-26 альт. 3а — пустое «{1}»: сообщение у поля, ввод сохранён, после исправления учётная запись создана")
    @MethodSource("requiredUserFields")
    @DisplayName("UI-72 / US-4, UC-26 — пустое обязательное поле формы учётной записи")
    void emptyRequiredUserFieldIsReported(String field, String title) throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/users");
        waitVisible("users-row-" + org.userId("GUARD"));
        List<String> before = rowKeys("users-row-");
        String login = unique("ui72");
        fillUserForm("Медик " + login, "MEDIC", login, NEW_PASSWORD);
        String kept = value(field);
        type(field, "");

        click("users-form-submit");

        assertRejectedAtField(field);
        assertThat(isPresent("users-form-success")).isFalse();
        assertThat(value("users-form-role")).as("выбранная роль сохранена").isEqualTo("MEDIC");
        for (String other : List.of("users-form-full-name", "users-form-login", "users-form-password")) {
            if (!other.equals(field)) {
                assertThat(value(other)).as("ввод поля %s сохранён", other).isNotEmpty();
            }
        }
        assertThat(rowKeys("users-row-")).containsExactlyInAnyOrderElementsOf(before);
        evidence("UI-72", "empty-" + field);

        type(field, kept);
        click("users-form-submit");
        waitText("users-form-success", "Создана учётная запись " + login);
        waitNewRow("users-row-", before);
    }

    // ================================================================== UI-73: недопустимое значение

    static Stream<Arguments> invalidUserValues() {
        return Stream.of(
                arguments("users-form-password", "short7", null, "пароль короче 8 символов"),
                arguments("users-form-login", "ab", "Логин: от 3 до 64 символов", "логин из двух символов"),
                arguments("users-form-login", "логин", "латинские буквы", "логин кириллицей"),
                arguments("users-form-login", "@GUARD", "уже существует", "логин уже занят"),
                arguments("users-form-password", "@LOGIN", "не должен совпадать с логином", "пароль равен логину"));
    }

    @ParameterizedTest(name = "UI-73 / US-4, UC-26 — {3}: сообщение, ввод сохранён, после исправления учётная запись создана")
    @MethodSource("invalidUserValues")
    @DisplayName("UI-73 / US-4, UC-26 — недопустимое значение в форме учётной записи и исправление")
    void invalidUserValueIsReportedAndFixable(String field, String invalid, String serverMessage, String title)
            throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/users");
        waitVisible("users-row-" + org.userId("GUARD"));
        List<String> before = rowKeys("users-row-");
        String login = unique("ui73");
        String fullName = "Кладовщик " + login;
        fillUserForm(fullName, "WAREHOUSE_KEEPER", login, NEW_PASSWORD);
        String bad = switch (invalid) {
            case "@GUARD" -> org.login("GUARD");
            case "@LOGIN" -> login;
            default -> invalid;
        };
        String good = value(field);
        type(field, bad);

        click("users-form-submit");

        if (serverMessage == null) {
            assertRejectedAtField(field);
        } else {
            waitText("users-form-error", serverMessage);
        }
        assertThat(isPresent("users-form-success")).isFalse();
        assertThat(value(field)).as("недопустимое значение не стёрто").isEqualTo(bad);
        assertThat(value("users-form-full-name")).as("остальной ввод сохранён").isEqualTo(fullName);
        assertThat(value("users-form-role")).isEqualTo("WAREHOUSE_KEEPER");
        assertThat(rowKeys("users-row-")).containsExactlyInAnyOrderElementsOf(before);
        evidence("UI-73", "invalid-" + field + "-" + (serverMessage == null ? "browser" : "server"));

        type(field, good);
        click("users-form-submit");
        waitText("users-form-success", "Создана учётная запись " + login);
        assertThat(isPresent("users-form-error")).as("ошибка снята после исправления").isFalse();
        String id = waitNewRow("users-row-", before);
        assertThat(value(row(id, "role"))).isEqualTo("WAREHOUSE_KEEPER");
    }

    // ================================================================== UI-74: смена роли

    @Test
    @DisplayName("UI-74 / US-5, UC-27 — смена роли: подтверждение и отмена, недопустимая смена роли единственного диспетчера с сообщением, новая роль в списке после обновления")
    void roleChangeWithConfirmation() throws Exception {
        TestOrg org = newOrganization();
        UUID guard = org.userId("GUARD");
        UUID self = org.userId("DISPATCHER");
        loginAs(org, "DISPATCHER", "/users");
        waitVisible(row(guard, "role"));

        select(row(guard, "role"), "MEDIC");
        waitText(row(guard, "confirm"), "Сменить роль «Охранник» на «Полевой медик»?");
        click(row(guard, "role-cancel"));
        waitGone(row(guard, "confirm"));
        assertThat(value(row(guard, "role"))).as("отмена вернула прежнюю роль").isEqualTo("GUARD");

        select(row(self, "role"), "GUARD");
        click(row(self, "role-confirm"));
        waitText(row(self, "error"), "Нельзя");
        assertThat(value(row(self, "role"))).as("выбор сохранён до исправления").isEqualTo("GUARD");
        evidence("UI-74", "role-error");
        click(row(self, "role-cancel"));
        waitGone(row(self, "role-confirm"));
        assertThat(value(row(self, "role"))).isEqualTo("DISPATCHER");

        resetSteps();
        select(row(guard, "role"), "MEDIC");
        click(row(guard, "role-confirm"));
        waitGone(row(guard, "confirm"));
        assertThat(value(row(guard, "role"))).isEqualTo("MEDIC");
        assertThat(steps()).as("смена роли диспетчером — одно подтверждение").isEqualTo(1);
        device().reload();
        waitVisible(row(guard, "role"));
        assertThat(value(row(guard, "role"))).as("новая роль сохранена").isEqualTo("MEDIC");
    }

    // ================================================================== UI-75: ставка

    @Test
    @DisplayName("UI-75 / US-4, UC-31 — ставка сотрудника: отрицательное значение — сообщение в строке, ввод сохранён; исправленная ставка сохранена")
    void rateFormRejectsNegativeAndSaves() throws Exception {
        TestOrg org = newOrganization();
        UUID medic = org.userId("MEDIC");
        loginAs(org, "DISPATCHER", "/users");
        waitVisible(row(medic, "rate"));

        type(row(medic, "rate"), "-5");
        click(row(medic, "rate-save"));
        waitText(row(medic, "error"), "Ставка не может быть отрицательной");
        assertThat(value(row(medic, "rate"))).as("ввод сохранён").isEqualTo("-5");
        evidence("UI-75", "rate-negative");

        type(row(medic, "rate"), "1000001");
        click(row(medic, "rate-save"));
        waitText(row(medic, "error"), "Ставка не может превышать");

        type(row(medic, "rate"), "120");
        click(row(medic, "rate-save"));
        waitGone(row(medic, "error"));
        device().waitUntil("ставка сохранена", d -> !isEnabled(row(medic, "rate-save")));
        device().reload();
        waitVisible(row(medic, "rate"));
        assertThat(value(row(medic, "rate"))).as("ставка в списке после обновления").isEqualTo("120");
    }

    // ================================================================== UI-76: деактивация

    @Test
    @DisplayName("UI-76 / US-5, UC-28 — деактивация с подтверждением и отменой, восстановление; состояние в списке")
    void deactivateAndActivate() throws Exception {
        TestOrg org = newOrganization();
        UUID guard = org.userId("GUARD");
        loginAs(org, "DISPATCHER", "/users");
        waitVisible(row(guard, "deactivate"));

        click(row(guard, "deactivate"));
        waitText(row(guard, "confirm"), "Деактивировать " + org.login("GUARD") + "?");
        click(row(guard, "deactivate-cancel"));
        waitGone(row(guard, "confirm"));
        assertThat(text(row(guard, "access"))).contains("Активна");

        resetSteps();
        click(row(guard, "deactivate"));
        click(row(guard, "deactivate-confirm"));
        waitText(row(guard, "access"), "Деактивирована");
        assertThat(steps()).as("деактивация диспетчером — два действия").isEqualTo(2);
        waitVisible(row(guard, "activate"));
        evidence("UI-76", "deactivated");

        click(row(guard, "activate"));
        waitText(row(guard, "access"), "Активна");
        waitVisible(row(guard, "deactivate"));
    }

    // ================================================================== UI-77: сброс учётных данных

    @Test
    @DisplayName("UI-77 / US-5, UC-30 — сброс учётных данных: занятый логин — сообщение, ввод сохранён; после исправления новый логин в списке")
    void resetCredentials() throws Exception {
        TestOrg org = newOrganization();
        UUID medic = org.userId("MEDIC");
        loginAs(org, "DISPATCHER", "/users");
        click(row(medic, "reset"));
        waitVisible(row(medic, "reset-password"));

        type(row(medic, "reset-login"), org.login("GUARD"));
        type(row(medic, "reset-password"), "Temp-pass-77");
        click(row(medic, "reset-confirm"));
        waitText(row(medic, "error"), "уже существует");
        assertThat(value(row(medic, "reset-login"))).isEqualTo(org.login("GUARD"));
        assertThat(value(row(medic, "reset-password"))).isEqualTo("Temp-pass-77");
        evidence("UI-77", "reset-error");

        String newLogin = unique("ui77");
        type(row(medic, "reset-login"), newLogin);
        click(row(medic, "reset-confirm"));
        waitGone(row(medic, "confirm"));
        waitText(row(medic, "login"), newLogin);
        assertThat(isPresent(row(medic, "must-change-password"))).as("временный пароль требует смены").isTrue();
    }

    // ================================================================== UI-78: профиль

    @Test
    @DisplayName("UI-78 / US-4, UC-29 — профиль: пустой текущий пароль у поля, несовпадение повтора, неверный текущий пароль — сообщения, ввод сохранён; после исправления данные изменены")
    void profileForm() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "GUARD", "/profile");
        waitVisible("profile-form");
        String newLogin = unique("ui78");

        type("profile-new-login", newLogin);
        type("profile-new-password", NEW_PASSWORD);
        type("profile-repeat-password", NEW_PASSWORD);
        click("profile-submit");
        assertRejectedAtField("profile-current-password");
        assertThat(value("profile-new-login")).isEqualTo(newLogin);

        type("profile-current-password", PASSWORD);
        type("profile-repeat-password", NEW_PASSWORD + "x");
        click("profile-submit");
        waitText("profile-error", "не совпадают");
        assertThat(value("profile-new-login")).as("ввод сохранён").isEqualTo(newLogin);
        assertThat(value("profile-new-password")).isEqualTo(NEW_PASSWORD);
        evidence("UI-78", "profile-mismatch");

        type("profile-current-password", "wrong-" + PASSWORD);
        type("profile-repeat-password", NEW_PASSWORD);
        click("profile-submit");
        waitText("profile-error", "Текущий пароль указан неверно");
        assertThat(value("profile-new-login")).isEqualTo(newLogin);

        type("profile-current-password", PASSWORD);
        click("profile-submit");
        waitText("profile-success", "Учётные данные изменены");
        assertThat(isPresent("profile-error")).isFalse();
        waitText("profile-identity", "логин " + newLogin);
        assertThat(isPresent("profile-must-change")).as("признак смены пароля снят").isFalse();
        assertThat(value("profile-new-login")).as("форма очищена").isEmpty();
    }

    // ================================================================== UI-79: элементы строки без сообщения

    static Stream<Arguments> silentRowControls() {
        return Stream.of(
                arguments("rate-empty", "пустая ставка (UC-31)"),
                arguments("rate-fraction", "дробная ставка 1.5 (UC-31, поле step=1)"),
                arguments("reset-short", "временный пароль короче 8 символов (UC-30)"));
    }

    @Disabled("Дефект: поля строки пользователя не сообщают о недопустимом вводе — при пустой ставке и коротком "
            + "временном пароле кнопка просто неактивна без текста причины (placeholder исчезает при вводе), дробная "
            + "ставка 1.5 молча сохраняется как 1; TestPlan 5.2.4 п. 3, US-4, UC-30, UC-31; "
            + "frontend/src/pages/Users.tsx:200-203, :236 (кнопки вне формы, без проверки и сообщения)")
    @ParameterizedTest(name = "UI-79 / US-4 — {1}: видимое сообщение у поля, значение не принято")
    @MethodSource("silentRowControls")
    @DisplayName("UI-79 / US-4, UC-30, UC-31 — недопустимый ввод в строке пользователя сопровождается сообщением")
    void rowControlsReportInvalidInput(String kind, String title) throws Exception {
        TestOrg org = newOrganization();
        UUID medic = org.userId("MEDIC");
        loginAs(org, "DISPATCHER", "/users");
        waitVisible(row(medic, "rate"));
        switch (kind) {
            case "rate-empty" -> {
                type(row(medic, "rate"), "");
                assertExplained(row(medic, "rate-save"), row(medic, "error"));
            }
            case "rate-fraction" -> {
                type(row(medic, "rate"), "1.5");
                click(row(medic, "rate-save"));
                device().waitUntil("ответ на сохранение ставки", d -> isPresent(row(medic, "error"))
                        || !isEnabled(row(medic, "rate-save")));
                assertThat(isPresent(row(medic, "error"))).as("сообщение о дробной ставке").isTrue();
                assertThat(value(row(medic, "rate"))).as("введённое не подменено").isEqualTo("1.5");
            }
            case "reset-short" -> {
                click(row(medic, "reset"));
                type(row(medic, "reset-password"), "short");
                assertExplained(row(medic, "reset-confirm"), row(medic, "error"));
            }
            default -> throw new IllegalArgumentException(kind);
        }
    }

    // ================================================================== UI-80: placeholder (US-4)

    static Stream<Arguments> userPlaceholders() {
        return Stream.of(
                arguments("users-form-full-name", "ФИО"),
                arguments("users-form-login", "Логин"),
                arguments("users-form-password", "Начальный пароль"));
    }

    @Disabled("Дефект: обязательные поля формы «Новая учётная запись» без placeholder-подсказок — US-4 требует "
            + "подсказки (placeholder) для обязательных полей ключевых форм (UC-26); frontend/src/pages/Users.tsx:135, :141, :143")
    @ParameterizedTest(name = "UI-80 / US-4, UC-26 — placeholder у обязательного поля «{1}»")
    @MethodSource("userPlaceholders")
    @DisplayName("UI-80 / US-4, UC-26 — обязательные поля формы учётной записи имеют placeholder-подсказку")
    void userFieldsHavePlaceholders(String field, String title) throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/users");
        waitVisible("users-form");
        assertThat(placeholder(field)).as("placeholder поля «%s»", title).isNotBlank();
    }

    // ================================================================== помощники

    private static String row(Object userId, String field) {
        return "users-row-" + userId + "-" + field;
    }

    private void fillUserForm(String fullName, String role, String login, String password) {
        type("users-form-full-name", fullName);
        select("users-form-role", role);
        type("users-form-login", login);
        type("users-form-password", password);
        type("users-form-contact", "голофон");
    }

    /**
     * Недопустимый ввод объяснён пользователю: кнопка доступна (и тогда нажатие даёт сообщение) либо рядом есть
     * видимый текст причины.
     */
    private void assertExplained(String button, String message) {
        if (isEnabled(button)) {
            click(button);
            waitVisible(message);
        } else {
            assertThat(isPresent(message)).as("кнопка %s неактивна — нужна видимая причина", button).isTrue();
        }
    }
}
