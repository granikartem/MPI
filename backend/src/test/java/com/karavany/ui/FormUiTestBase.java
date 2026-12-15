package com.karavany.ui;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.MediaType;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Общие проверки форм (TestPlan 5.2.4, пп. 3–4; протокол 7.4.4, строка UI-02): подсказка поля, отказ в недопустимом
 * значении с сообщением у поля и сохранением ввода, исправление, сохранение.
 * <p>
 * «Сообщение у поля» — либо встроенная проверка браузера (Constraint Validation API: поле {@code :invalid},
 * непустой {@code validationMessage}, фокус переведён на поле — именно там браузер показывает всплывающее сообщение),
 * либо текст ошибки формы ({@code role="alert"}) после ответа сервера. Элементы ищутся только по {@code data-testid};
 * {@link UiDevice#js} используется лишь для чтения состояния уже найденного элемента.
 */
abstract class FormUiTestBase extends UiTestBase {

    /** Состояние поля по Constraint Validation API. */
    record FieldState(boolean valid, String message, boolean focused, String value) {
    }

    private static final String HINT_SCRIPT = """
            const el = arguments[0];
            const parts = [];
            if (el.getAttribute('placeholder')) parts.push(el.getAttribute('placeholder'));
            if (el.getAttribute('aria-label')) parts.push(el.getAttribute('aria-label'));
            if (el.labels) for (const label of el.labels) parts.push(label.innerText);
            if (el.tagName === 'BUTTON' || el.tagName === 'SUMMARY') parts.push(el.innerText);
            return parts.join(' | ').replace(/\\s+/g, ' ').trim();
            """;

    private static final String STATE_SCRIPT = """
            const el = arguments[0];
            const valid = el.checkValidity();
            return [valid, el.validationMessage || '', document.activeElement === el, el.value == null ? '' : String(el.value)];
            """;

    /** Подсказка поля: placeholder, aria-label и текст связанной подписи (label) — то, что видит пользователь. */
    protected String hint(String testId) {
        return String.valueOf(device().js(HINT_SCRIPT, device().findPresent(testId)));
    }

    /** Подсказка именно в placeholder (US-4: «подсказки (placeholder) для обязательных полей»). */
    protected String placeholder(String testId) {
        String placeholder = device().attribute(testId, "placeholder");
        return placeholder == null ? "" : placeholder.trim();
    }

    protected FieldState fieldState(String testId) {
        List<?> raw = (List<?>) device().js(STATE_SCRIPT, device().findPresent(testId));
        return new FieldState(Boolean.TRUE.equals(raw.get(0)), String.valueOf(raw.get(1)), Boolean.TRUE.equals(raw.get(2)),
                String.valueOf(raw.get(3)));
    }

    protected boolean isEnabled(String testId) {
        return device().isEnabled(testId);
    }

    /**
     * Нажатие на элемент внутри прокручиваемой карточки рейса: элемент сначала прокручивается в центр её области
     * (у нижнего края окна карточки нажатие перехватывает сама карточка). Считается шагом, как {@link #click}.
     */
    protected UiDevice clickCentered(String testId) {
        device().js("arguments[0].scrollIntoView({block: 'center', inline: 'nearest'});", device().findPresent(testId));
        return click(testId);
    }

    /** Подсказка поля непуста и содержит ожидаемый текст подписи. */
    protected void assertHint(String testId, String expected) {
        assertThat(hint(testId)).as("подсказка поля %s", testId).isNotBlank().containsIgnoringCase(expected);
    }

    /**
     * Браузер отклонил отправку: поле недопустимо, сообщение у поля непустое, фокус на поле
     * (там браузер показывает сообщение). Возвращает текст сообщения для протокола.
     */
    protected String assertRejectedAtField(String testId) {
        FieldState state = fieldState(testId);
        assertThat(state.valid()).as("поле %s отклонено проверкой формы", testId).isFalse();
        assertThat(state.message()).as("сообщение у поля %s", testId).isNotBlank();
        assertThat(state.focused()).as("фокус переведён на поле %s с сообщением", testId).isTrue();
        return state.message();
    }

    /** Поле прошло проверку браузера. */
    protected void assertAccepted(String testId) {
        FieldState state = fieldState(testId);
        assertThat(state.valid()).as("поле %s допустимо: %s", testId, state.message()).isTrue();
    }

    /** Снимок-доказательство: {@code <UI-NN>-<экран>-<Ш>x<В>.png} в каталоге класса. */
    protected Path evidence(String caseId, String screen) {
        ClientConfig config = device().config();
        return screenshot(caseId + "-" + screen + "-" + config.width() + "x" + config.height());
    }

    /** Ждёт, пока в списке с префиксом появится новая строка, и возвращает её ключ. */
    protected String waitNewRow(String prefix, List<String> before) {
        return device().waitUntil("новая строка " + prefix, driver -> rowKeys(prefix).stream()
                .filter(key -> !before.contains(key)).findFirst().orElse(null));
    }

    // ------------------------------------------------------------------ REST-подготовка

    /** Ставка сотрудника (UC-31) через REST под диспетчером организации. */
    protected void setRate(TestOrg org, UUID userId, int rateCaps) throws Exception {
        mvc.perform(patch("/api/users/" + userId + "/rate").session(org.as("DISPATCHER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("rateCaps", rateCaps))))
                .andExpect(status().isOk());
    }

    /** Ставки всем пользователям организации (для расчёта финансового отчёта, UC-21). */
    protected void setRatesForAll(TestOrg org, int rateCaps) throws Exception {
        JsonNode users = body(getJson(org.as("DISPATCHER"), "/api/users").andExpect(status().isOk()));
        for (JsonNode user : users) {
            setRate(org, UUID.fromString(user.get("id").asText()), rateCaps);
        }
    }

    /** Организация без пользователей (UC-32 с пропуском первого диспетчера), создана суперпользователем. */
    protected UUID organizationWithoutDispatcher(String name) throws Exception {
        JsonNode created = body(mvc.perform(post("/api/organizations").session(superuser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", name, "subscriptionTier", "STANDARD"))))
                .andExpect(status().isCreated()));
        return UUID.fromString(created.get("id").asText());
    }
}
