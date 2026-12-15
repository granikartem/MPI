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
 * UI-60…UI-68 — форма новой заявки (UC-1, UC-5, UC-12) и формы маршрута и ценности в карточке рейса
 * (TestPlan 5.2.4, пп. 3–4; протокол 7.4.4, строка UI-02 / US-2; требование к формам — US-4).
 * <p>
 * Для каждого поля: подсказка, допустимое значение, пустое обязательное поле и недопустимое значение — сообщение
 * у поля, введённое сохранено, после исправления форма работает. Для каждой формы — сохранение: обновлённая
 * карточка рейса и строка в реестре. Данные — своя организация через REST, вход — через форму под диспетчером.
 */
@DisplayName("UI-60…UI-68 / US-2, US-4, UC-1, UC-5, UC-12 — форма заявки, маршрут и ценность груза")
class RequestFormUiTest extends FormUiTestBase {

    private static final String PRIMM = "PRIMM";
    private static final String NIPTON = "NIPTON";
    private static final String NOVAC = "NOVAC";

    // ================================================================== UI-60: подсказки

    static Stream<Arguments> requestFormFields() {
        return Stream.of(
                arguments("request-form-departure-date", "Дата отправки", false),
                arguments("request-form-route-departure-time", "Время отправки", false),
                arguments("request-form-route-mode-template", "Шаблон маршрута", false),
                arguments("request-form-route-mode-manual", "Ручной маршрут", false),
                arguments("request-form-route-template", "Маршрут", false),
                arguments("request-form-cargo-description", "Описание груза", false),
                arguments("request-form-cargo-value", "Ценность груза (крышек)", false),
                arguments("request-form-route-name-input", "Название маршрута", true),
                arguments("request-form-route-segment-0-from", "Участок 1, откуда", true),
                arguments("request-form-route-segment-0-to", "Участок 1, куда", true),
                arguments("request-form-route-segment-0-distance", "расстояние в км", true));
    }

    @ParameterizedTest(name = "UI-60 / US-4, UC-1 — поле {0}: подсказка «{1}»")
    @MethodSource("requestFormFields")
    @DisplayName("UI-60 / US-4, UC-1, UC-5 — у каждого поля формы заявки есть подсказка")
    void everyRequestFieldHasHint(String field, String expected, boolean manual) throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        if (manual) {
            click("request-form-route-mode-manual");
            waitVisible("request-form-route-segments");
        }
        assertHint(field, expected);
    }

    // ================================================================== UI-61: сохранение

    @Test
    @DisplayName("UI-61 / US-2, UC-1 — допустимые значения: заявка создана, открыта её карточка, строка в реестре")
    void validRequestIsCreatedAndListed() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        resetSteps();
        String cargo = "Медикаменты " + unique("ui61");

        fill("request-form-departure-date", "2287-11-05");
        fill("request-form-route-departure-time", "09:30");
        select("request-form-route-template", TEMPLATE_PRIMM_NOVAC.toString());
        type("request-form-cargo-description", cargo);
        type("request-form-cargo-value", "750");
        waitText("request-form-path", "Primm → Novac");
        for (String field : List.of("request-form-departure-date", "request-form-route-departure-time",
                "request-form-route-template", "request-form-cargo-description", "request-form-cargo-value")) {
            assertAccepted(field);
        }
        click("request-form-submit");

        waitVisible("trip-detail");
        waitText("trip-cargo", cargo);
        String id = device().attribute("trip-detail", "data-request-id");
        assertThat(text("trip-path")).contains("Primm → Novac");
        assertThat(text("trip-status")).isEqualTo("Черновик");
        assertThat(text("trip-cargo")).contains("750 крышек");
        assertThat(text("trip-route-name")).contains("Primm -> Novac");
        evidence("UI-61", "trip-card");
        click("trip-close");
        waitVisible("registry-row-" + id);
        assertThat(text("registry-cargo-" + id)).contains(cargo);
        assertThat(text("registry-cargo-value-" + id)).isEqualTo("750 крышек");
        assertThat(text("registry-departure-" + id)).isEqualTo("2287-11-05");
        assertThat(text("registry-path-" + id)).isEqualTo("Primm → Novac");
        assertThat(steps()).as("создание заявки — одно действие отправки и закрытие карточки").isEqualTo(2);
        evidence("UI-61", "registry");
    }

    // ================================================================== UI-62: пустое обязательное поле

    static Stream<Arguments> requiredRequestFields() {
        return Stream.of(
                arguments("request-form-departure-date", "Дата отправки", "2287-12-01", false),
                arguments("request-form-cargo-value", "Ценность груза", "300", false),
                arguments("request-form-route-segment-0-distance", "Расстояние участка", "60", true));
    }

    @ParameterizedTest(name = "UI-62 / US-4, UC-1 альт. 8б — пустое «{1}»: сообщение у поля, ввод сохранён, после исправления заявка создана")
    @MethodSource("requiredRequestFields")
    @DisplayName("UI-62 / US-4, UC-1 альт. 8б — пустое обязательное поле формы заявки")
    void emptyRequiredFieldIsReportedAndFixable(String field, String title, String fixed, boolean manual) throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        String cargo = "Ящики " + unique("ui62");
        type("request-form-cargo-description", cargo);
        if (manual) {
            manualSingleSegment("Ручной " + unique("rt"), PRIMM, NOVAC, "60");
        }
        List<String> before = rowKeys("registry-row-");

        setValue(field, "");
        click("request-form-submit");

        String message = assertRejectedAtField(field);
        assertThat(isPresent("trip-detail")).as("заявка не создана").isFalse();
        assertThat(value("request-form-cargo-description")).as("ввод сохранён").isEqualTo(cargo);
        assertThat(rowKeys("registry-row-")).containsExactlyInAnyOrderElementsOf(before);
        evidence("UI-62", "empty-" + field);

        setValue(field, fixed);
        click("request-form-submit");
        waitVisible("trip-detail");
        waitText("trip-cargo", cargo);
        assertThat(message).isNotBlank();
    }

    // ================================================================== UI-63: недопустимое значение (браузер)

    static Stream<Arguments> invalidRequestValues() {
        return Stream.of(
                arguments("request-form-cargo-value", "-1", "300", false, "отрицательная ценность (UC-12 альт. 3а)"),
                arguments("request-form-cargo-value", "12.5", "12", false, "дробная ценность (UC-12 альт. 3а)"),
                arguments("request-form-cargo-value", "2147483648", "1000", false, "ценность больше 2 147 483 647"),
                arguments("request-form-route-segment-0-distance", "-5", "60", true, "отрицательное расстояние участка (UC-5)"));
    }

    @ParameterizedTest(name = "UI-63 / US-4, UC-1 альт. 8б — {4}: «{1}» отклонено у поля, исправлено на «{2}» — заявка создана")
    @MethodSource("invalidRequestValues")
    @DisplayName("UI-63 / US-4, UC-1, UC-5, UC-12 — недопустимое значение в форме заявки и исправление")
    void invalidValueIsReportedAndFixable(String field, String invalid, String fixed, boolean manual, String title)
            throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        String cargo = "Патроны " + unique("ui63");
        type("request-form-cargo-description", cargo);
        if (manual) {
            manualSingleSegment("Ручной " + unique("rt"), PRIMM, NOVAC, "60");
        }

        type(field, invalid);
        click("request-form-submit");

        assertRejectedAtField(field);
        assertThat(fieldState(field).value()).as("недопустимое значение не стёрто").isEqualTo(invalid);
        assertThat(value("request-form-cargo-description")).as("ввод сохранён").isEqualTo(cargo);
        assertThat(isPresent("trip-detail")).as("заявка не создана").isFalse();
        evidence("UI-63", "invalid-" + field);

        type(field, fixed);
        assertAccepted(field);
        click("request-form-submit");
        waitVisible("trip-detail");
        waitText("trip-cargo", cargo);
        if (field.equals("request-form-cargo-value")) {
            assertThat(digitsOnly(text("trip-cargo"))).contains(fixed + "крышек");
        }
    }

    // ================================================================== UI-64: недопустимое значение (сервер)

    @Test
    @DisplayName("UI-64 / US-4, UC-1 альт. 4а, UC-5 — участок из точки в ту же точку: ошибка формы, ввод сохранён, после исправления заявка создана")
    void sameCheckpointSegmentIsRejectedByServer() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        String routeName = "Ручной " + unique("ui64");
        String cargo = "Вода " + unique("ui64");
        type("request-form-cargo-description", cargo);
        manualSingleSegment(routeName, PRIMM, PRIMM, "40");

        click("request-form-submit");

        waitText("request-form-error", "должен соединять разные точки");
        assertThat(isPresent("trip-detail")).isFalse();
        assertThat(value("request-form-route-name-input")).as("название маршрута сохранено").isEqualTo(routeName);
        assertThat(value("request-form-cargo-description")).isEqualTo(cargo);
        assertThat(value("request-form-route-segment-0-distance")).isEqualTo("40");
        evidence("UI-64", "server-error");

        select("request-form-route-segment-0-to", NOVAC);
        click("request-form-submit");
        waitVisible("trip-detail");
        waitText("trip-route-name", routeName);
        assertThat(text("trip-path")).contains("Primm → Novac");
        String id = device().attribute("trip-detail", "data-request-id");
        click("trip-close");
        waitText("registry-route-" + id, routeName);
    }

    // ================================================================== UI-65: ценность груза в карточке

    @Test
    @DisplayName("UI-65 / US-4, UC-12 — ценность груза в карточке: подсказка, пустое и отрицательное значение у поля, исправление обновляет карточку и реестр")
    void cargoValueFormInTripCard() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        loginAs(org, "DISPATCHER", "/requests");
        click("registry-open-" + id);
        click("trip-cargo-edit");
        waitVisible("trip-cargo-form");
        assertHint("trip-cargo-value", "Ценность груза (крышек)");

        type("trip-cargo-value", "");
        click("trip-cargo-save");
        assertRejectedAtField("trip-cargo-value");

        type("trip-cargo-value", "-10");
        click("trip-cargo-save");
        assertRejectedAtField("trip-cargo-value");
        assertThat(value("trip-cargo-value")).isEqualTo("-10");
        assertThat(digitsOnly(text("trip-cargo"))).as("сохранённое значение не изменилось").contains("1000крышек");
        evidence("UI-65", "cargo-invalid");

        type("trip-cargo-value", "640");
        click("trip-cargo-save");
        waitGone("trip-cargo-form");
        waitText("trip-cargo", "640 крышек");
        click("trip-close");
        waitText("registry-cargo-value-" + id, "640 крышек");
    }

    // ================================================================== UI-66: маршрут в карточке

    @Test
    @DisplayName("UI-66 / US-4, UC-5 — маршрут в карточке: ошибка участка у формы, ввод сохранён, исправленный маршрут в карточке и реестре")
    void routeFormInTripCard() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        loginAs(org, "DISPATCHER", "/requests");
        click("registry-open-" + id);
        click("trip-route-edit");
        waitVisible("trip-route-form");
        click("trip-route-mode-manual");
        waitVisible("trip-route-segments");
        assertHint("trip-route-name-input", "Название маршрута");
        assertHint("trip-route-segment-0-distance", "расстояние в км");
        String routeName = "Обход " + unique("ui66");
        type("trip-route-name-input", routeName);
        select("trip-route-segment-0-from", PRIMM);
        select("trip-route-segment-0-to", PRIMM);
        type("trip-route-segment-0-distance", "40");

        click("trip-route-save");
        waitText("trip-save-error", "должен соединять разные точки");
        assertThat(value("trip-route-name-input")).isEqualTo(routeName);
        evidence("UI-66", "route-error");

        type("trip-route-segment-0-distance", "-1");
        click("trip-route-save");
        assertRejectedAtField("trip-route-segment-0-distance");
        assertThat(value("trip-route-segment-0-distance")).isEqualTo("-1");

        select("trip-route-segment-0-to", NIPTON);
        type("trip-route-segment-0-distance", "40");
        assertThat(value("trip-route-segment-1-from")).as("второй участок шаблона перенесён в ручной маршрут").isEqualTo(NIPTON);
        assertThat(value("trip-route-segment-1-to")).isEqualTo(NOVAC);
        type("trip-route-segment-1-distance", "55");
        click("trip-route-save");

        waitGone("trip-route-form");
        waitText("trip-route-name", routeName);
        waitVisible("trip-segment-1");
        click("trip-close");
        waitText("registry-route-" + id, routeName);
    }

    // ================================================================== UI-67: placeholder (US-4)

    static Stream<Arguments> requestPlaceholders() {
        return Stream.of(
                arguments("request-form-cargo-description", "Описание груза (UC-1, шаг 2; макет: «Медикаменты, патроны...»)"),
                arguments("request-form-cargo-value", "Ценность груза (UC-1, шаг 3)"));
    }

    @Disabled("Дефект: у полей формы заявки нет placeholder-подсказок — US-4 требует подсказки (placeholder) для "
            + "обязательных полей ключевых форм (UC-1), макет uc-01-create-request.html задаёт placeholder "
            + "«Медикаменты, патроны...»; frontend/src/components/RequestForm.tsx:52, :56")
    @ParameterizedTest(name = "UI-67 / US-4, UC-1 — placeholder у поля «{1}»")
    @MethodSource("requestPlaceholders")
    @DisplayName("UI-67 / US-4, UC-1, макет — поля ввода формы заявки имеют placeholder-подсказку")
    void requestFieldsHavePlaceholders(String field, String title) throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        assertThat(placeholder(field)).as("placeholder поля %s", title).isNotBlank();
    }

    // ================================================================== UI-68: ведущий ноль в числовом поле

    @Disabled("Дефект: поле расстояния участка стирает ведущий ноль — «0» превращается в пустое поле, «0.5» в «.5» "
            + "(введённое не сохраняется, сообщение говорит о пустом поле вместо минимума 0,01 км); TestPlan 5.2.4 п. 3, "
            + "US-4, UC-5; frontend/src/components/RouteFields.tsx:90 (value={s.distanceKm || ''} при числовом состоянии)")
    @Test
    @DisplayName("UI-68 / US-4, UC-5 — расстояние участка «0,5 км» вводится с клавиатуры, а «0» остаётся в поле с сообщением у поля")
    void distanceWithLeadingZeroIsKept() throws Exception {
        TestOrg org = newOrganization();
        loginAs(org, "DISPATCHER", "/requests");
        waitVisible("request-form");
        manualSingleSegment("Ручной " + unique("ui68"), PRIMM, NOVAC, "0.5");
        String typedHalf = value("request-form-route-segment-0-distance");

        type("request-form-route-segment-0-distance", "0");
        String typedZero = value("request-form-route-segment-0-distance");
        evidence("UI-68", "zero-distance");

        assertThat(typedHalf).as("допустимое расстояние 0,5 км введено с клавиатуры").isEqualTo("0.5");
        assertThat(typedZero).as("введённый «0» не стёрт").isEqualTo("0");
        click("request-form-submit");
        assertRejectedAtField("request-form-route-segment-0-distance");
    }

    // ================================================================== помощники

    /** Текст без пробелов (в том числе неразрывных из форматирования чисел ru-RU). */
    private static String digitsOnly(String text) {
        return text.replaceAll("[\\s\\u00A0\\u202F]", "");
    }

    /** Ручной маршрут из одного участка в форме заявки. */
    private void manualSingleSegment(String name, String from, String to, String distance) {
        click("request-form-route-mode-manual");
        waitVisible("request-form-route-segments");
        type("request-form-route-name-input", name);
        select("request-form-route-segment-0-from", from);
        select("request-form-route-segment-0-to", to);
        type("request-form-route-segment-0-distance", distance);
    }

    /** Значение поля: дата и время — нативным сеттером, остальное — с клавиатуры. */
    private void setValue(String field, String text) {
        if (field.endsWith("-date") || field.endsWith("-time")) {
            fill(field, text);
        } else {
            type(field, text);
        }
    }
}
