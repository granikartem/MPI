package com.karavany.ui;

import java.util.Locale;

/**
 * Браузер строки матрицы (TestPlan 5.2.4, 5.2.11). Запускается локально установленный браузер,
 * драйвер находит Selenium Manager. Opera в Selenium 4 отдельного драйвера не имеет и на стенде
 * не установлена — её строки матрицы ведутся по ручному чек-листу.
 */
public enum Browser {
    CHROME("chrome"),
    FIREFOX("firefox");

    private final String key;

    Browser(String key) {
        this.key = key;
    }

    /** Ключ строки матрицы: chrome, firefox. */
    public String key() {
        return key;
    }

    public static Browser parse(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (Browser browser : values()) {
            if (browser.key.equals(normalized)) {
                return browser;
            }
        }
        throw new IllegalArgumentException("Неизвестный браузер «" + value + "»; допустимо: chrome, firefox");
    }
}
