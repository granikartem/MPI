package com.karavany.ui;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openqa.selenium.JavascriptExecutor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * UI-00 — самопроверка эмуляции полевого клиента Pip-Boy (TestPlan 8.1): viewport и DPR, сенсорный ввод,
 * сетевые профили Online / ограниченная связь / Offline и раздельные профили логических устройств.
 * Если эти проверки падают, результаты UI- и конфигурационных тестов на полевых строках матрицы недостоверны.
 */
@DisplayName("UI-00 / TestPlan 8.1: эмуляция полевого клиента")
class UiInfrastructureUiTest extends UiTestBase {

    /** Время ответа /api/health из страницы, мс; при отказе сети — -1. */
    private static final String MEASURE_FETCH = """
            const done = arguments[arguments.length - 1];
            const started = performance.now();
            fetch('/api/health', { cache: 'no-store' })
                .then(r => r.text().then(() => done(Math.round(performance.now() - started))))
                .catch(() => done(-1));
            """;

    private long fetchMillis(UiDevice device) {
        Object value = ((JavascriptExecutor) device.driver()).executeAsyncScript(MEASURE_FETCH);
        return ((Number) value).longValue();
    }

    @DisplayName("UI-00 / 8.1 п. 2: viewport Pip-Boy фактический, DPR 1, сенсорный ввод")
    @ParameterizedTest(name = "UI-00 / 8.1 п. 2: Pip-Boy {0}×{1}, DPR 1, сенсорный ввод")
    @CsvSource({"256, 128", "512, 256"})
    void pipBoyViewportIsActual(int width, int height) {
        UiDevice pipBoy = openDevice("pip-boy", ClientConfig.pipBoy(width, height, NetworkProfile.ONLINE));
        pipBoy.open("/requests");
        pipBoy.waitVisible("login-form");

        List<?> metrics = (List<?>) pipBoy.js("return [window.innerWidth, window.innerHeight, window.devicePixelRatio,"
                + " navigator.maxTouchPoints];");
        assertThat(((Number) metrics.get(0)).intValue()).isEqualTo(width);
        assertThat(((Number) metrics.get(1)).intValue()).isEqualTo(height);
        assertThat(((Number) metrics.get(2)).doubleValue()).isEqualTo(1.0);
        assertThat(((Number) metrics.get(3)).intValue()).as("сенсорный ввод").isPositive();
        screenshot("pip-boy-" + width + "x" + height);
    }

    @Test
    @DisplayName("UI-00 / 8.1 п. 3: профили связи — Online (RTT 100 мс), ограниченная (RTT 1000 мс), Offline и возврат")
    void networkProfilesAreEmulated() {
        UiDevice pipBoy = openDevice("pip-boy", ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE));
        pipBoy.open("/requests");
        pipBoy.waitVisible("login-form");

        assertThat(pipBoy.network()).isEqualTo(NetworkProfile.ONLINE);
        assertThat(fetchMillis(pipBoy)).as("Online: RTT 100 мс").isBetween(100L, 950L);

        pipBoy.network(NetworkProfile.LIMITED);
        assertThat(fetchMillis(pipBoy)).as("ограниченная связь: RTT 1000 мс").isGreaterThanOrEqualTo(1000L);

        pipBoy.network(NetworkProfile.OFFLINE);
        assertThat(fetchMillis(pipBoy)).as("Offline: запрос не проходит").isEqualTo(-1L);
        assertThat(pipBoy.js("return navigator.onLine;")).isEqualTo(false);

        pipBoy.network(NetworkProfile.ONLINE);
        assertThat(fetchMillis(pipBoy)).as("связь восстановлена").isPositive();
    }

    @Test
    @DisplayName("UI-00 / 8.1 п. 1, 4: у каждого логического устройства свой профиль; перезапуск сохраняет локальные данные")
    void devicesHaveSeparateProfiles() {
        UiDevice first = openDevice("pip-boy-1", ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE));
        first.open("/requests");
        first.js("localStorage.setItem('mpitest-device', 'first');");

        UiDevice second = openDevice("pip-boy-2", ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE));
        second.open("/requests");
        assertThat(second.js("return localStorage.getItem('mpitest-device');")).isNull();
        assertThat(second.profileDir()).isNotEqualTo(first.profileDir());

        UiDevice restarted = restartDevice("pip-boy-1");
        restarted.open("/requests");
        assertThat(restarted.js("return localStorage.getItem('mpitest-device');")).isEqualTo("first");
        assertThat(steps()).as("три открытия экрана: %s", stepLog()).isEqualTo(3);
    }
}
