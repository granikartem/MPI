package com.karavany.organization.domain;

import java.util.Arrays;
import java.util.Locale;

/** Уровни подписки из Vision 4.4. */
public enum SubscriptionTier {

    BASIC, STANDARD, PRO;

    public static SubscriptionTier of(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Уровень подписки обязателен");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(tier -> tier.name().equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Неизвестный уровень подписки: " + value));
    }
}
