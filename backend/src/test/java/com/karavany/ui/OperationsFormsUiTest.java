package com.karavany.ui;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * UI-81…UI-101 — формы подготовки и сопровождения рейса и консоли суперпользователя (TestPlan 5.2.4, пп. 3–4;
 * протокол 7.4.4, строка UI-02 / US-2; требование к формам — US-4; полевые формы — на Pip-Boy, TestPlan 8.1).
 * <p>
 * Формы: команда (UC-9), груз-манифест (UC-11), припасы (UC-13), полевые события (UC-16, UC-17, UC-19), доставка
 * (UC-14), сверка манифеста (UC-15), финансовый отчёт (UC-21), смена статуса (UC-2), организация (UC-32), первый
 * диспетчер (UC-33), подписка (UC-34). Для каждого поля — подсказка, пустое обязательное и недопустимое значение
 * с сообщением у поля и сохранением ввода, исправление; для каждой формы — сохранение с обновлённой карточкой
 * и записью в списке. Данные готовятся через REST-помощники в своей организации.
 */
@DisplayName("UI-81…UI-101 / US-2, US-4, UC-2, UC-9…UC-21, UC-32…UC-34 — формы подготовки, полевые формы, отчёт, статус, организация")
class OperationsFormsUiTest extends FormUiTestBase {

    /** Полевой профиль Pip-Boy 512×256 с сенсорным вводом (TestPlan 8.1). */
    private static final ClientConfig PIP_BOY = ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE);
    private static final Set<String> UNMARKED_POINT = Set.of("Следующая", "В очереди", "—");

    // ================================================================== UI-81: команда рейса

    @Test
    @DisplayName("UI-81 / US-4, UC-9 — команда рейса: подсказки ролей, незаполненная обязательная роль названа, занятый сотрудник — ошибка с сохранением выбора, исправленная команда в карточке")
    void teamForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        UUID other = newRequest(org, 1000);
        UUID spareGuard = createStaff(org, "GUARD", unique("guar"));
        UUID master = org.userId("CARAVAN_MASTER");
        UUID guard = org.userId("GUARD");
        UUID medic = org.userId("MEDIC");
        loginAs(org, "DISPATCHER", "/requests");
        openTrip(id);
        waitText("team-missing-roles", "Караван-мастер");

        click("team-edit");
        waitVisible("team-form");
        assertHint("team-role-CARAVAN_MASTER", "Караван-мастер");
        assertHint("team-role-GUARD", "Капитан охраны");
        assertHint("team-role-MEDIC", "Полевой медик");
        select("team-role-CARAVAN_MASTER", master.toString());
        click("team-save");
        waitGone("team-form");
        waitVisible("team-member-" + master);
        waitText("team-missing-roles", "Капитан охраны");
        assertThat(text("team-missing-roles")).as("заполненная роль снята из обязательных").doesNotContain("Караван-мастер");

        click("team-edit");
        waitVisible("team-form");
        assertThat(value("team-role-CARAVAN_MASTER")).as("назначенный мастер в форме").isEqualTo(master.toString());
        select("team-role-GUARD", guard.toString());
        select("team-role-MEDIC", medic.toString());
        putJson(org.as("DISPATCHER"), "/api/requests/" + other + "/team",
                List.of(Map.of("role", "GUARD", "userId", guard.toString(), "extraGuard", false)))
                .andExpect(status().isOk());
        click("team-save");
        waitText("team-error", "уже назначен на другой рейс");
        assertThat(value("team-role-GUARD")).as("выбор сохранён").isEqualTo(guard.toString());
        assertThat(value("team-role-MEDIC")).isEqualTo(medic.toString());
        evidence("UI-81", "team-busy");

        select("team-role-GUARD", spareGuard.toString());
        click("team-save");
        waitGone("team-form");
        waitVisible("team-member-" + spareGuard);
        assertThat(isPresent("team-member-" + master)).isTrue();
        assertThat(isPresent("team-member-" + medic)).isTrue();
        assertThat(isPresent("team-member-" + guard)).isFalse();
        assertThat(isPresent("team-error")).isFalse();
        evidence("UI-81", "team-saved");
    }

    // ================================================================== UI-82…UI-87: груз-манифест

    static Stream<Arguments> manifestFields() {
        return Stream.of(
                arguments("manifest-item-0-name", "Наименование"),
                arguments("manifest-item-0-quantity", "Количество"),
                arguments("manifest-item-0-unit", "Единица"),
                arguments("manifest-item-0-packaging", "Упаковка"),
                arguments("manifest-item-0-seal", "Номер пломбы"),
                arguments("manifest-note", "Примечание к приёмке"));
    }

    @ParameterizedTest(name = "UI-82 / US-4, UC-11 — поле {0}: подсказка «{1}»")
    @MethodSource("manifestFields")
    @DisplayName("UI-82 / US-4, UC-11 — у каждого поля манифеста есть подсказка")
    void everyManifestFieldHasHint(String field, String expected) throws Exception {
        openManifestForm();
        assertHint(field, expected);
    }

    static Stream<Arguments> requiredManifestFields() {
        return Stream.of(
                arguments("manifest-item-0-name", "Наименование"),
                arguments("manifest-item-0-quantity", "Количество"),
                arguments("manifest-item-0-unit", "Единица"),
                arguments("manifest-item-0-packaging", "Упаковка"),
                arguments("manifest-item-0-seal", "Номер пломбы"));
    }

    @ParameterizedTest(name = "UI-83 / US-4, UC-11 альт. 4а — пустое «{1}»: сообщение у поля, ввод сохранён, после исправления манифест сохранён")
    @MethodSource("requiredManifestFields")
    @DisplayName("UI-83 / US-4, UC-11 — пустое обязательное поле манифеста")
    void emptyManifestFieldIsReported(String field, String title) throws Exception {
        openManifestForm();
        Map<String, String> item = fillManifestItem(0, "Ящики " + unique("ui83"), "12", "шт", "ящик", "SEAL-83");
        type(field, "");

        click("manifest-save");

        assertRejectedAtField(field);
        assertThat(isPresent("manifest-table")).as("манифест не сохранён").isFalse();
        item.forEach((other, typed) -> {
            if (!other.equals(field)) {
                assertThat(value(other)).as("ввод поля %s сохранён", other).isEqualTo(typed);
            }
        });
        evidence("UI-83", "empty-" + field);

        type(field, item.get(field));
        click("manifest-save");
        waitGone("manifest-form");
        waitText("manifest-row-0-name", item.get("manifest-item-0-name"));
        assertThat(text("manifest-row-0-seal")).isEqualTo("SEAL-83");
    }

    static Stream<Arguments> invalidManifestValues() {
        return Stream.of(
                arguments("manifest-item-0-quantity", "-2", "12", null, "отрицательное количество"),
                arguments("manifest-item-0-quantity", "1.5", "12", null, "дробное количество"),
                arguments("manifest-item-0-name", "   ", "Ящики", "Заполните поле «Наименование»", "наименование из пробелов"),
                arguments("manifest-item-0-seal", "   ", "SEAL-84", "Заполните поле «Номер пломбы»", "пломба из пробелов"));
    }

    @ParameterizedTest(name = "UI-84 / US-4, UC-11 альт. 4а — {4}: сообщение, ввод сохранён, после исправления манифест сохранён")
    @MethodSource("invalidManifestValues")
    @DisplayName("UI-84 / US-4, UC-11 — недопустимое значение в манифесте и исправление")
    void invalidManifestValueIsReported(String field, String invalid, String fixed, String serverMessage, String title)
            throws Exception {
        openManifestForm();
        Map<String, String> item = fillManifestItem(0, "Ящики", "12", "шт", "ящик", "SEAL-84");
        type(field, invalid);

        click("manifest-save");

        if (serverMessage == null) {
            assertRejectedAtField(field);
        } else {
            waitText("manifest-error", serverMessage);
        }
        assertThat(value(field)).as("введённое не стёрто").isEqualTo(invalid);
        assertThat(isPresent("manifest-table")).isFalse();
        assertThat(value("manifest-item-0-packaging")).isEqualTo(item.get("manifest-item-0-packaging"));
        evidence("UI-84", "invalid-" + field);

        type(field, fixed);
        click("manifest-save");
        waitGone("manifest-form");
        waitVisible("manifest-row-0");
        assertThat(isPresent("manifest-error")).isFalse();
    }

    @Disabled("Дефект: поле «Количество» манифеста стирает ведущий ноль — введённый «0» исчезает (сообщение говорит "
            + "о пустом поле вместо минимума 1), ввод не сохраняется; TestPlan 5.2.4 п. 3, US-4, UC-11 альт. 4а; "
            + "frontend/src/components/WarehouseSections.tsx:55 (value={item.quantity || ''} при числовом состоянии)")
    @Test
    @DisplayName("UI-85 / US-4, UC-11 — введённый «0» в количестве позиции остаётся в поле, сообщение у поля о минимуме")
    void zeroQuantityIsKeptAndReported() throws Exception {
        openManifestForm();
        fillManifestItem(0, "Ящики", "0", "шт", "ящик", "SEAL-85");
        assertThat(value("manifest-item-0-quantity")).as("введённое значение сохранено").isEqualTo("0");
        click("manifest-save");
        assertRejectedAtField("manifest-item-0-quantity");
    }

    @Test
    @DisplayName("UI-86 / US-2, UC-11 — манифест из двух позиций с примечанием: таблица в карточке, при редактировании поля заполнены сохранённым")
    void manifestWithTwoItemsIsSaved() throws Exception {
        openManifestForm();
        fillManifestItem(0, "Консервы", "10", "шт", "ящик", "SEAL-86");
        clickCentered("manifest-item-add");
        waitVisible("manifest-item-1");
        fillManifestItem(1, "Вода", "5", "л", "канистра", "SEAL-86");
        type("manifest-note", "Хрупкое: не кантовать");
        click("manifest-save");

        waitGone("manifest-form");
        device().waitRowCount("manifest-row-", 2);
        assertThat(text("manifest-row-0-name")).isEqualTo("Консервы");
        assertThat(text("manifest-row-1-quantity")).isEqualTo("5 л");
        assertThat(text("manifest-row-1-packaging")).isEqualTo("канистра");
        assertThat(text("manifest-note-text")).isEqualTo("Хрупкое: не кантовать");
        assertThat(text("manifest-edit")).isEqualTo("Редактировать манифест");
        evidence("UI-86", "manifest");

        click("manifest-edit");
        waitVisible("manifest-form");
        assertThat(value("manifest-item-1-name")).isEqualTo("Вода");
        assertThat(value("manifest-note")).isEqualTo("Хрупкое: не кантовать");
    }

    static Stream<Arguments> manifestPlaceholders() {
        return requiredManifestFields();
    }

    @Disabled("Дефект: обязательные поля груз-манифеста без placeholder-подсказок — US-4 требует подсказки (placeholder) "
            + "для обязательных полей ключевых форм (UC-11); frontend/src/components/WarehouseSections.tsx:54-59")
    @ParameterizedTest(name = "UI-87 / US-4, UC-11 — placeholder у обязательного поля «{1}»")
    @MethodSource("manifestPlaceholders")
    @DisplayName("UI-87 / US-4, UC-11 — обязательные поля манифеста имеют placeholder-подсказку")
    void manifestFieldsHavePlaceholders(String field, String title) throws Exception {
        openManifestForm();
        assertThat(placeholder(field)).as("placeholder поля «%s»", title).isNotBlank();
    }

    // ================================================================== UI-88, UI-89: припасы

    @Test
    @DisplayName("UI-88 / US-4, UC-13 — приход на склад: подсказки, пустое, нулевое и отрицательное количество у поля, исправленный приход в таблице")
    void supplyReceiptForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        loginAs(org, "WAREHOUSE_KEEPER", "/requests");
        openTrip(id);
        click("supplies-receipt-toggle");
        waitVisible("supplies-receipt-form");
        assertHint("supplies-receipt-kind", "Категория");
        assertHint("supplies-receipt-quantity", "Количество");
        select("supplies-receipt-kind", "WATER");

        click("supplies-receipt-submit");
        assertRejectedAtField("supplies-receipt-quantity");
        for (String invalid : List.of("0", "-3", "2.5")) {
            type("supplies-receipt-quantity", invalid);
            click("supplies-receipt-submit");
            assertRejectedAtField("supplies-receipt-quantity");
            assertThat(value("supplies-receipt-quantity")).as("введённое не стёрто").isEqualTo(invalid);
            assertThat(value("supplies-receipt-kind")).as("категория сохранена").isEqualTo("WATER");
        }
        evidence("UI-88", "receipt-invalid");

        type("supplies-receipt-quantity", "50");
        click("supplies-receipt-submit");
        waitText("supplies-available-WATER", "50");
        assertThat(value("supplies-receipt-quantity")).as("форма прихода очищена").isEmpty();
        assertThat(isPresent("supplies-error")).isFalse();
    }

    @Test
    @DisplayName("UI-89 / US-4, UC-13 — резерв припасов: отрицательное у поля, больше свободного остатка — сообщение, ввод сохранён; исправленный резерв в таблице")
    void supplyReserveForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        postJson(org.as("WAREHOUSE_KEEPER"), "/api/requests/" + id + "/supplies/receipts", Map.of("kind", "WATER", "quantity", 50))
                .andExpect(status().isOk());
        loginAs(org, "WAREHOUSE_KEEPER", "/requests");
        openTrip(id);
        waitText("supplies-available-WATER", "50");
        click("supplies-edit");
        waitVisible("supplies-reserve-WATER");
        assertHint("supplies-reserve-WATER", "Резерв · Вода");
        assertHint("supplies-reserve-FOOD", "Резерв · Еда");

        type("supplies-reserve-WATER", "");
        click("supplies-save");
        assertRejectedAtField("supplies-reserve-WATER");

        type("supplies-reserve-WATER", "-1");
        click("supplies-save");
        assertRejectedAtField("supplies-reserve-WATER");

        type("supplies-reserve-WATER", "60");
        click("supplies-save");
        waitText("supplies-error", "Вода: требуется 60, доступно 50");
        assertThat(value("supplies-reserve-WATER")).as("ввод сохранён").isEqualTo("60");
        assertThat(text("supplies-reserved-WATER")).isEqualTo("0");
        evidence("UI-89", "reserve-error");

        type("supplies-reserve-WATER", "20");
        click("supplies-save");
        waitGone("supplies-reserve-WATER");
        waitText("supplies-reserved-WATER", "20");
        assertThat(isPresent("supplies-error")).isFalse();
    }

    // ================================================================== UI-90…UI-92: полевые события (Pip-Boy)

    @Test
    @DisplayName("UI-90 / US-1, US-4, UC-19 — инцидент на Pip-Boy 512×256: подсказки, каждое пустое обязательное поле и координаты вне диапазона у поля, исправленное событие в журнале")
    void incidentForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        openDevice("pip-boy", PIP_BOY);
        loginAs(org, "CARAVAN_MASTER", "/requests");
        openTrip(id);
        List<String> before = rowKeys("field-event-");
        click("field-action-incident");
        waitVisible("field-form");
        assertThat(device().attribute("field-form", "data-kind")).isEqualTo("INCIDENT");
        assertHint("field-form-incident-type", "Тип инцидента");
        assertHint("field-form-incident-severity", "Тяжесть");
        assertHint("field-form-incident-description", "Что произошло");
        assertHint("field-form-latitude", "Широта");
        assertHint("field-form-longitude", "Долгота");
        String description = "Обвал на дороге " + unique("ui90");

        click("field-form-submit");
        assertRejectedAtField("field-form-incident-type");
        select("field-form-incident-type", "BREAKDOWN");
        click("field-form-submit");
        assertRejectedAtField("field-form-incident-severity");
        select("field-form-incident-severity", "LOW");
        click("field-form-submit");
        assertRejectedAtField("field-form-incident-description");
        type("field-form-incident-description", description);
        click("field-form-submit");
        assertRejectedAtField("field-form-latitude");
        type("field-form-latitude", "91");
        type("field-form-longitude", "-115.2");
        click("field-form-submit");
        assertRejectedAtField("field-form-latitude");
        type("field-form-latitude", "35.7");
        type("field-form-longitude", "-181");
        click("field-form-submit");
        assertRejectedAtField("field-form-longitude");
        assertThat(value("field-form-incident-description")).as("описание сохранено").isEqualTo(description);
        assertThat(value("field-form-incident-type")).isEqualTo("BREAKDOWN");
        assertThat(value("field-form-latitude")).isEqualTo("35.7");
        evidence("UI-90", "incident-invalid");

        type("field-form-longitude", "-115.2");
        click("field-form-submit");
        waitGone("field-form");
        String event = waitNewRow("field-event-", before);
        assertThat(device().attribute("field-event-" + event, "data-kind")).isEqualTo("INCIDENT");
        waitText("field-event-" + event + "-description", description);
        assertThat(text("field-event-" + event + "-incident")).contains("Поломка").contains("Низкая");
        assertThat(text("field-event-" + event + "-meta")).contains("35.7").contains("-115.2");
        evidence("UI-90", "incident-saved");
    }

    @Disabled("Дефект: обязательные поля координат формы инцидента без placeholder-подсказок — US-4 требует подсказки "
            + "(placeholder) для обязательных полей ключевых форм (UC-19); frontend/src/components/FieldOperations.tsx:146, :148")
    @ParameterizedTest(name = "UI-91 / US-4, UC-19 — placeholder у обязательного поля {0}")
    @MethodSource("incidentPlaceholders")
    @DisplayName("UI-91 / US-4, UC-19 — обязательные поля формы инцидента имеют placeholder-подсказку")
    void incidentFieldsHavePlaceholders(String field) throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        loginAs(org, "CARAVAN_MASTER", "/requests");
        openTrip(id);
        click("field-action-incident");
        waitVisible("field-form");
        assertThat(placeholder(field)).as("placeholder поля %s", field).isNotBlank();
    }

    static Stream<Arguments> incidentPlaceholders() {
        return Stream.of(arguments("field-form-incident-description"), arguments("field-form-latitude"),
                arguments("field-form-longitude"));
    }

    @Test
    @DisplayName("UI-92 / US-1, US-4, UC-16, UC-17 — отметка контрольной точки на Pip-Boy 512×256: пустые и недопустимые координаты у поля, примечание сохранено, точка отмечена")
    void checkpointForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        openDevice("pip-boy", PIP_BOY);
        loginAs(org, "CARAVAN_MASTER", "/requests");
        openTrip(id);
        String point = rowKeys("field-point-").get(0);
        waitText("field-point-" + point + "-mark", "Следующая");
        click("field-action-checkpoint");
        waitVisible("field-form");
        assertThat(device().attribute("field-form", "data-kind")).isEqualTo("CHECKPOINT");
        assertHint("field-form-note", "Примечание");
        String note = "Пыльная буря " + unique("ui92");
        type("field-form-note", note);

        click("field-form-submit");
        assertRejectedAtField("field-form-latitude");
        type("field-form-latitude", "-90.5");
        type("field-form-longitude", "200");
        click("field-form-submit");
        assertRejectedAtField("field-form-latitude");
        type("field-form-latitude", "35.8");
        click("field-form-submit");
        assertRejectedAtField("field-form-longitude");
        assertThat(value("field-form-note")).as("примечание сохранено").isEqualTo(note);
        evidence("UI-92", "checkpoint-invalid");

        type("field-form-longitude", "-115.1");
        click("field-form-submit");
        waitGone("field-form");
        device().waitUntil("контрольная точка отмечена", d -> !UNMARKED_POINT.contains(text("field-point-" + point + "-mark")));
        device().waitUntil("примечание в журнале", d -> findAll("field-event-").stream()
                .anyMatch(element -> element.getText().contains(note)));
    }

    // ================================================================== UI-93: доставка (Pip-Boy)

    @Test
    @DisplayName("UI-93 / US-1, US-4, UC-14 — подтверждение доставки на Pip-Boy 512×256: подсказки, каждое пустое обязательное поле и координаты вне диапазона у поля, подтверждение в карточке, статус «Доставлен»")
    void deliveryForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        openDevice("pip-boy", PIP_BOY);
        loginAs(org, "CARAVAN_MASTER", "/requests");
        openTrip(id);
        click("delivery-start");
        waitVisible("delivery-form");
        assertHint("delivery-seal-code", "Номер пломбы");
        assertHint("delivery-seal-intact", "Состояние пломбы");
        assertHint("delivery-recipient-input", "Получатель");
        assertHint("delivery-latitude", "Широта");
        assertHint("delivery-longitude", "Долгота");
        assertHint("delivery-note", "Примечание");
        assertHint("delivery-confirmed", "Груз передан получателю");
        String recipient = "Склад Novac " + unique("ui93");

        click("delivery-submit");
        assertRejectedAtField("delivery-seal-code");
        type("delivery-seal-code", DEFAULT_SEAL);
        click("delivery-submit");
        assertRejectedAtField("delivery-seal-intact");
        select("delivery-seal-intact", "yes");
        click("delivery-submit");
        assertRejectedAtField("delivery-recipient-input");
        type("delivery-recipient-input", recipient);
        click("delivery-submit");
        assertRejectedAtField("delivery-latitude");
        type("delivery-latitude", "95");
        type("delivery-longitude", "-115.07");
        click("delivery-submit");
        assertRejectedAtField("delivery-latitude");
        type("delivery-latitude", "35.97");
        type("delivery-longitude", "-200");
        click("delivery-submit");
        assertRejectedAtField("delivery-longitude");
        type("delivery-longitude", "-115.07");
        type("delivery-note", "Передано старшему смены");
        click("delivery-submit");
        assertRejectedAtField("delivery-confirmed");
        assertThat(value("delivery-recipient-input")).as("ввод сохранён").isEqualTo(recipient);
        assertThat(value("delivery-seal-code")).isEqualTo(DEFAULT_SEAL);
        evidence("UI-93", "delivery-invalid");

        setChecked("delivery-confirmed", true);
        click("delivery-submit");
        waitText("delivery-recipient", recipient);
        assertThat(text("delivery-seal")).contains(DEFAULT_SEAL).contains("целая");
        assertThat(text("delivery-note-text")).isEqualTo("Передано старшему смены");
        waitText("trip-status", "Доставлен");
        evidence("UI-93", "delivery-saved");
    }

    // ================================================================== UI-94: сверка манифеста

    @Test
    @DisplayName("UI-94 / US-4, UC-15 — сверка манифеста: пустое и отрицательное «Принято», не выбрано состояние пломбы, расхождение без причины — у поля; результат «Расхождение» в карточке")
    void receptionForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        deliver(org, id, DEFAULT_SEAL);
        loginAs(org, "WAREHOUSE_KEEPER", "/requests");
        openTrip(id);
        click("reception-start");
        waitVisible("reception-form");
        assertHint("reception-item-0-received", "Принято");
        assertHint("reception-seal-code", "Номер пломбы");
        assertHint("reception-seal-intact", "Состояние пломбы");
        assertHint("reception-note", "Примечание");
        assertThat(value("reception-item-0-received")).as("количество по манифесту подставлено").isEqualTo("10");
        assertThat(value("reception-seal-code")).isEqualTo(DEFAULT_SEAL);

        type("reception-item-0-received", "");
        click("reception-submit");
        assertRejectedAtField("reception-item-0-received");
        type("reception-item-0-received", "-1");
        click("reception-submit");
        assertRejectedAtField("reception-item-0-received");

        type("reception-item-0-received", "9");
        assertThat(text("reception-item-0-diff")).isEqualTo("-1");
        click("reception-submit");
        assertRejectedAtField("reception-seal-intact");
        select("reception-seal-intact", "yes");
        click("reception-submit");
        assertRejectedAtField("reception-note");
        assertHint("reception-note", "Причина расхождения");
        assertThat(value("reception-item-0-received")).as("ввод сохранён").isEqualTo("9");
        evidence("UI-94", "reception-invalid");

        type("reception-note", "Недостача одного ящика");
        click("reception-submit");
        waitText("reception-result", "Расхождение");
        assertThat(text("reception-seal")).contains(DEFAULT_SEAL).contains("целая");
        assertThat(text("reception-note-text")).isEqualTo("Недостача одного ящика");
        device().waitRowCount("reception-line-", 2);
        evidence("UI-94", "reception-saved");
    }

    // ================================================================== UI-95: финансовый отчёт

    @Test
    @DisplayName("UI-95 / US-2, US-4, UC-21 — финансовый отчёт: отрицательная стоимость у поля, неверная валюта — сообщение, ввод сохранён; сформированный отчёт с итогом")
    void financeForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        completeTrip(org, id);
        setRatesForAll(org, 10);
        loginAs(org, "DISPATCHER", "/requests");
        click("registry-scope-completed");
        openTrip(id);
        click("finance-load");
        waitVisible("finance-form");
        waitText("finance-missing-title", "не хватает данных");
        assertHint("finance-fee-amount", "Стоимость перевозки");
        assertHint("finance-fee-currency", "Валюта");
        List<String> priceFields = findAll("finance-price-").stream()
                .map(element -> element.getDomAttribute("data-testid")).toList();
        assertThat(priceFields).isNotEmpty();
        for (String price : priceFields) {
            assertHint(price, "Цена за единицу");
        }

        type("finance-fee-amount", "-10");
        click("finance-submit");
        assertRejectedAtField("finance-fee-amount");

        type("finance-fee-amount", "500");
        type("finance-fee-currency", "12");
        for (String price : priceFields) {
            type(price, "2");
        }
        click("finance-submit");
        waitText("finance-error", "Проверьте стоимость перевозки и валюту");
        assertThat(value("finance-fee-amount")).as("ввод сохранён").isEqualTo("500");
        assertThat(value("finance-fee-currency")).isEqualTo("12");
        assertThat(value(priceFields.get(0))).isEqualTo("2");
        assertThat(isPresent("finance-total")).isFalse();
        evidence("UI-95", "finance-error");

        type("finance-fee-currency", "CAPS");
        click("finance-submit");
        waitText("finance-total", "Итог по рейсу");
        assertThat(isPresent("finance-error")).isFalse();
        assertThat(rowKeys("finance-entry-")).isNotEmpty();
        assertThat(text("finance-submit")).isEqualTo("Пересчитать и заменить отчёт");
        waitVisible("finance-download");
        evidence("UI-95", "finance-report");
    }

    // ================================================================== UI-96: смена статуса

    @Test
    @DisplayName("UI-96 / US-4, UC-2 альт. 6б — задержка: без причины действие недоступно с объяснением, слишком длинная причина — сообщение, ввод сохранён; статус и история обновлены")
    void statusModalReason() throws Exception {
        TestOrg org = newOrganization();
        UUID id = readyRequest(org);
        depart(org, id);
        loginAs(org, "DISPATCHER", "/requests");
        click("registry-status-badge-" + id);
        waitVisible("status-modal");
        waitVisible("status-modal-apply-DELAYED");
        assertHint("status-modal-reason", "Причина перехода");
        assertThat(placeholder("status-modal-reason")).isEqualTo("Обязательна при фиксации задержки");

        assertThat(isEnabled("status-modal-apply-DELAYED")).as("без причины задержка недоступна").isFalse();
        assertThat(text("status-modal-blocked-DELAYED")).isEqualTo("Укажите причину перехода");

        String tooLong = "x".repeat(1001);
        type("status-modal-reason", tooLong);
        waitGone("status-modal-blocked-DELAYED");
        click("status-modal-apply-DELAYED");
        waitText("status-modal-error", "Причина не должна превышать 1000 символов");
        assertThat(value("status-modal-reason")).as("ввод сохранён").hasSize(1001);
        assertThat(device().attribute("status-modal-current", "data-status")).isEqualTo("EN_ROUTE");
        evidence("UI-96", "status-error");

        String reason = "Песчаная буря " + unique("ui96");
        type("status-modal-reason", reason);
        click("status-modal-apply-DELAYED");
        device().waitAttribute("status-modal-current", "data-status", "DELAYED");
        assertThat(text("status-modal-current")).contains("Задержка");
        device().waitUntil("запись истории с причиной", d -> findAll("status-modal-history-row-").stream()
                .anyMatch(row -> row.getText().contains(reason)));
        click("status-modal-close");
        waitGone("status-modal");
        device().waitAttribute("registry-status-badge-" + id, "data-status", "DELAYED");
        waitText("registry-last-reason-" + id, reason);
        evidence("UI-96", "status-saved");
    }

    // ================================================================== UI-97…UI-99: организация

    static Stream<Arguments> organizationFields() {
        return Stream.of(
                arguments("organizations-form-name", "НАЗВАНИЕ ОРГАНИЗАЦИИ"),
                arguments("organizations-form-tier-BASIC", "BASIC"),
                arguments("organizations-form-legal-address", "ЮРИДИЧЕСКИЙ АДРЕС"),
                arguments("organizations-form-primary-contact", "ОСНОВНОЙ КОНТАКТ"),
                arguments("organizations-form-contact-channel", "HOLOPHONE / EMAIL"),
                arguments("organizations-form-region", "REGION"),
                arguments("organizations-form-skip-dispatcher", "Пропустить назначение диспетчера"),
                arguments("organizations-form-dispatcher-name", "ФИО"),
                arguments("organizations-form-dispatcher-login", "ЛОГИН"),
                arguments("organizations-form-dispatcher-password", "INITIAL PASSWORD"),
                arguments("organizations-form-dispatcher-contact", "EMAIL / HOLOPHONE"));
    }

    @ParameterizedTest(name = "UI-97 / US-4, UC-32 — поле {0}: подсказка «{1}»")
    @MethodSource("organizationFields")
    @DisplayName("UI-97 / US-4, UC-32 — у каждого поля формы организации есть подсказка")
    void everyOrganizationFieldHasHint(String field, String expected) throws Exception {
        loginAsSuperuser("/organizations");
        waitVisible("organizations-form");
        assertHint(field, expected);
    }

    @Test
    @DisplayName("UI-98 / US-4, UC-32 — создание организации: занятое название — сообщение у поля, короткий пароль диспетчера — сообщение, ввод сохранён; созданная организация в реестре")
    void organizationIsCreatedAfterCorrections() throws Exception {
        String taken = unique("Орг-занято");
        organizationWithoutDispatcher(taken);
        loginAsSuperuser("/organizations");
        waitVisible("organizations-form");
        String name = unique("Орг-ui98");
        String login = unique("disp98");

        type("organizations-form-name", taken);
        click("organizations-form-tier-PRO");
        type("organizations-form-region", "Mojave · Primm");
        type("organizations-form-dispatcher-name", "Диспетчер " + name);
        type("organizations-form-dispatcher-login", login);
        type("organizations-form-dispatcher-password", PASSWORD);
        click("organizations-form-submit");
        waitText("organizations-form-error", "уже существует");
        assertThat(text("organizations-form-error")).contains("выберите другое имя");
        assertThat(device().attribute("organizations-form-name", "class")).as("поле названия помечено").contains("input-error");
        assertThat(device().attribute("organizations-form-tier-PRO", "aria-pressed")).isEqualTo("true");
        assertThat(value("organizations-form-dispatcher-login")).isEqualTo(login);
        evidence("UI-98", "org-duplicate");

        type("organizations-form-name", name);
        type("organizations-form-dispatcher-password", "short");
        click("organizations-form-submit");
        waitText("organizations-form-error", "Пароль: от 8");
        assertThat(value("organizations-form-name")).as("ввод сохранён").isEqualTo(name);
        assertThat(value("organizations-form-region")).isEqualTo("Mojave · Primm");

        List<String> before = rowKeys("organizations-row-");
        type("organizations-form-dispatcher-password", PASSWORD);
        click("organizations-form-submit");
        waitText("organizations-form-success", "Организация " + name + " создана");
        assertThat(isPresent("organizations-form-error")).isFalse();
        String created = waitNewRow("organizations-row-", before);
        assertThat(text("organizations-row-" + created + "-name")).isEqualTo(name);
        assertThat(text("organizations-row-" + created + "-tier")).isEqualTo("PRO");
        assertThat(text("organizations-row-" + created + "-users")).isEqualTo("1");
        evidence("UI-98", "org-created");
    }

    static Stream<Arguments> requiredOrganizationFields() {
        return Stream.of(
                arguments("organizations-form-name", "Название организации"),
                arguments("organizations-form-dispatcher-name", "ФИО диспетчера"),
                arguments("organizations-form-dispatcher-login", "Логин диспетчера"),
                arguments("organizations-form-dispatcher-password", "Пароль диспетчера"));
    }

    @Disabled("Дефект: пустое обязательное поле формы организации не сопровождается сообщением — кнопка "
            + "«CREATE ORGANIZATION» молча становится неактивной, сообщение у поля не показывается; TestPlan 5.2.4 п. 3, "
            + "US-4, UC-32; frontend/src/pages/Organizations.tsx:67-73, :282 (disabled={busy || !canCreate})")
    @ParameterizedTest(name = "UI-99 / US-4, UC-32 — пустое «{1}»: сообщение у поля")
    @MethodSource("requiredOrganizationFields")
    @DisplayName("UI-99 / US-4, UC-32 — пустое обязательное поле формы организации сопровождается сообщением у поля")
    void emptyOrganizationFieldIsReported(String field, String title) throws Exception {
        loginAsSuperuser("/organizations");
        waitVisible("organizations-form");
        type("organizations-form-name", unique("Орг-ui99"));
        type(field, "");
        assertThat(isEnabled("organizations-form-submit")).as("отправка доступна, чтобы показать сообщение у поля").isTrue();
        click("organizations-form-submit");
        assertRejectedAtField(field);
    }

    // ================================================================== UI-100: первый диспетчер

    @Test
    @DisplayName("UI-100 / US-4, UC-33 — первый диспетчер: подсказки, пустое и короткий пароль у поля, занятый логин — сообщение, ввод сохранён; после назначения форма скрыта, пользователь в реестре")
    void firstDispatcherForm() throws Exception {
        String takenLogin = SUPERUSER_LOGIN;
        UUID org = organizationWithoutDispatcher(unique("Орг-ui100"));
        loginAsSuperuser("/organizations");
        click("organizations-row-" + org + "-manage");
        waitVisible("org-admin-dispatcher-form");
        assertHint("org-admin-dispatcher-name", "ФИО");
        assertHint("org-admin-dispatcher-login", "Логин");
        assertHint("org-admin-dispatcher-password", "Начальный пароль, от 8 символов");
        assertHint("org-admin-dispatcher-contact", "Канал связи");
        assertThat(text("organizations-row-" + org + "-users")).isEqualTo("0");

        click("org-admin-dispatcher-submit");
        assertRejectedAtField("org-admin-dispatcher-name");
        type("org-admin-dispatcher-name", "Первый диспетчер");
        type("org-admin-dispatcher-login", takenLogin);
        type("org-admin-dispatcher-password", "short");
        click("org-admin-dispatcher-submit");
        assertRejectedAtField("org-admin-dispatcher-password");
        assertThat(value("org-admin-dispatcher-password")).isEqualTo("short");

        type("org-admin-dispatcher-password", PASSWORD);
        click("org-admin-dispatcher-submit");
        waitText("org-admin-dispatcher-error", "уже существует");
        assertThat(value("org-admin-dispatcher-name")).as("ввод сохранён").isEqualTo("Первый диспетчер");
        assertThat(value("org-admin-dispatcher-login")).isEqualTo(takenLogin);
        evidence("UI-100", "dispatcher-error");

        type("org-admin-dispatcher-login", unique("first"));
        click("org-admin-dispatcher-submit");
        waitGone("org-admin-dispatcher-form");
        waitText("organizations-row-" + org + "-users", "1");
        waitVisible("org-admin-subscription-form");
    }

    // ================================================================== UI-101: подписка

    @Test
    @DisplayName("UI-101 / US-4, UC-34 — подписка: пустой срок у поля, срок в прошлом и тот же уровень — сообщение, ввод сохранён; продление и смена уровня в реестре")
    void subscriptionForm() throws Exception {
        UUID org = organizationWithoutDispatcher(unique("Орг-ui101"));
        String periodEnd = LocalDate.now().plusDays(400).toString();
        loginAsSuperuser("/organizations");
        click("organizations-row-" + org + "-manage");
        waitVisible("org-admin-subscription-form");
        assertHint("org-admin-subscription-action", "Действие с подпиской");
        assertThat(value("org-admin-subscription-action")).isEqualTo("RENEW");
        assertHint("org-admin-subscription-period-end", "Срок действия");

        fill("org-admin-subscription-period-end", "");
        click("org-admin-subscription-submit");
        assertRejectedAtField("org-admin-subscription-period-end");

        fill("org-admin-subscription-period-end", "2020-01-01");
        click("org-admin-subscription-submit");
        waitText("org-admin-subscription-error", "Срок подписки не может быть в прошлом");
        assertThat(value("org-admin-subscription-period-end")).as("ввод сохранён").isEqualTo("2020-01-01");
        evidence("UI-101", "subscription-error");

        fill("org-admin-subscription-period-end", periodEnd);
        click("org-admin-subscription-submit");
        waitText("organizations-row-" + org + "-subscription", "до " + periodEnd);
        waitText("org-admin-subscription-status", "до " + periodEnd);

        select("org-admin-subscription-action", "CHANGE_TIER");
        waitVisible("org-admin-subscription-tier");
        assertHint("org-admin-subscription-tier", "Уровень подписки");
        select("org-admin-subscription-tier", "STANDARD");
        click("org-admin-subscription-submit");
        waitText("org-admin-subscription-error", "уже выбран уровень STANDARD");
        select("org-admin-subscription-tier", "PRO");
        click("org-admin-subscription-submit");
        waitText("organizations-row-" + org + "-tier", "PRO");
        evidence("UI-101", "subscription-saved");
    }

    // ================================================================== помощники

    /** Открывает карточку рейса из реестра и ждёт документов. */
    private void openTrip(UUID id) {
        click("registry-open-" + id);
        waitVisible("trip-detail");
        waitVisible("trip-path");
    }

    /** Новая заявка, кладовщик открывает форму манифеста. */
    private void openManifestForm() throws Exception {
        TestOrg org = newOrganization();
        UUID id = newRequest(org, 1000);
        loginAs(org, "WAREHOUSE_KEEPER", "/requests");
        openTrip(id);
        waitText("manifest-edit", "Создать манифест");
        click("manifest-edit");
        waitVisible("manifest-form");
    }

    /** Заполняет позицию манифеста и возвращает введённые значения по идентификаторам полей. */
    private Map<String, String> fillManifestItem(int index, String name, String quantity, String unit, String packaging,
                                                 String seal) {
        String prefix = "manifest-item-" + index + "-";
        Map<String, String> values = new java.util.LinkedHashMap<>();
        values.put(prefix + "name", name);
        values.put(prefix + "quantity", quantity);
        values.put(prefix + "unit", unit);
        values.put(prefix + "packaging", packaging);
        values.put(prefix + "seal", seal);
        values.forEach(this::type);
        return values;
    }
}
