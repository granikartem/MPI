package com.karavany.ui;

import java.util.Locale;

/**
 * Строка матрицы клиентской конфигурации (TestPlan 5.2.11, п. 1): единственный источник различий
 * между прогонами одного сценария. Стационарный терминал — окно от 1024×768, полевой Pip-Boy —
 * 256×128 и 512×256 с сенсорным вводом (TestPlan 8.1, п. 2). DPR всегда 1.
 *
 * @param key     ключ строки для отчёта и {@code @DisplayName}, например {@code chrome-1024x768-online}
 * @param browser браузер
 * @param width   ширина viewport, CSS-пиксели
 * @param height  высота viewport, CSS-пиксели
 * @param network сетевой профиль 8.1
 * @param touch   сенсорный ввод (полевой профиль)
 */
public record ClientConfig(String key, Browser browser, int width, int height, NetworkProfile network, boolean touch) {

    public ClientConfig {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Размер viewport должен быть положительным: " + width + "x" + height);
        }
    }

    /** Строка с ключом, собранным из параметров: {@code <браузер>-<Ш>x<В>-<сеть>[-touch]}. */
    public static ClientConfig of(Browser browser, int width, int height, NetworkProfile network, boolean touch) {
        String key = browser.key() + "-" + width + "x" + height + "-" + network.key() + (touch ? "-touch" : "");
        return new ClientConfig(key, browser, width, height, network, touch);
    }

    /** Стационарный терминал: 1024×768, Online, мышь. */
    public static ClientConfig desktop(Browser browser) {
        return of(browser, 1024, 768, NetworkProfile.ONLINE, false);
    }

    /** Полевой клиент Pip-Boy (TestPlan 8.1): Chrome, заданный viewport и сеть, сенсорный ввод. */
    public static ClientConfig pipBoy(int width, int height, NetworkProfile network) {
        return of(Browser.CHROME, width, height, network, true);
    }

    /**
     * Конфигурация из системных свойств для отладки одиночного прогона:
     * {@code -Dui.browser=chrome|firefox}, {@code -Dui.viewport=1024x768}, {@code -Dui.network=online|limited|offline},
     * {@code -Dui.touch=true}. Без свойств — стационарный Chrome 1024×768 Online.
     */
    public static ClientConfig fromSystemProperties() {
        Browser browser = Browser.parse(System.getProperty("ui.browser", "chrome"));
        String[] size = System.getProperty("ui.viewport", "1024x768").toLowerCase(Locale.ROOT).split("x");
        if (size.length != 2) {
            throw new IllegalArgumentException("ui.viewport ожидается в виде <ширина>x<высота>, например 1024x768");
        }
        NetworkProfile network = NetworkProfile.parse(System.getProperty("ui.network", "online"));
        boolean touch = Boolean.parseBoolean(System.getProperty("ui.touch", "false"));
        return of(browser, Integer.parseInt(size[0].trim()), Integer.parseInt(size[1].trim()), network, touch);
    }

    /** Размер окна для отчёта: {@code 1024×768}. */
    public String viewport() {
        return width + "×" + height;
    }
}
