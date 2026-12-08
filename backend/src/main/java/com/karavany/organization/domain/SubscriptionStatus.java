package com.karavany.organization.domain;

/**
 * Состояние подписки организации (UC-34).
 *
 * <p>Доступ к операциям организации есть только при {@link #ACTIVE}; данные при смене состояния
 * не удаляются.
 */
public enum SubscriptionStatus {

    ACTIVE("Активна"),
    EXPIRED("Истекла"),
    BLOCKED("Заблокирована");

    private final String label;

    SubscriptionStatus(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean grantsAccess() {
        return this == ACTIVE;
    }
}
