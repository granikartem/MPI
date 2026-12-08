package com.karavany.organization.domain;

import java.util.Arrays;
import java.util.Locale;

/**
 * Ролевая модель системы (UC-25, FR-26).
 *
 * <p>Все роли, кроме {@link #SUPERUSER}, действуют внутри одной организации — это и есть
 * «аутентифицированный пользователь» из диаграмм UC-25 и UC-29. Суперпользователь организации
 * не принадлежит и работает в контексте выбранной (FR-25).
 */
public enum Role {

    SUPERUSER("Суперпользователь"),
    DISPATCHER("Диспетчер"),
    CARAVAN_MASTER("Караван-мастер"),
    WAREHOUSE_KEEPER("Кладовщик"),
    GUARD("Охранник"),
    MEDIC("Полевой медик");

    private final String label;

    Role(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** Принадлежит ли роль организации (в отличие от суперпользователя). */
    public boolean isTenantScoped() {
        return this != SUPERUSER;
    }

    public static Role of(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Роль обязательна");
        }
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        return Arrays.stream(values())
                .filter(role -> role.name().equals(normalized))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Неизвестная роль: " + value));
    }
}
