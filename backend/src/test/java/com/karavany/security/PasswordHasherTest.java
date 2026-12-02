package com.karavany.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FUNC-29 / UC-25 / FR-26: хранение паролей. */
class PasswordHasherTest {

    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    @DisplayName("FUNC-29 / UC-25 / FR-26 — пароль не хранится в открытом виде и проверяется по хэшу")
    void hashesAndVerifies() {
        String hash = hasher.hash("caravan-42");

        assertThat(hash).isNotEqualTo("caravan-42");
        assertThat(hasher.matches("caravan-42", hash)).isTrue();
        assertThat(hasher.matches("caravan-43", hash)).isFalse();
    }

    @Test
    @DisplayName("FUNC-29 / UC-25 / FR-26 — одинаковые пароли дают разные хэши (соль)")
    void hashIsSalted() {
        assertThat(hasher.hash("caravan-42")).isNotEqualTo(hasher.hash("caravan-42"));
    }

    @Test
    @DisplayName("FUNC-29 / UC-25 / FR-26 — учётки со старым хэшем sha256 продолжают входить")
    void legacyHashIsAccepted() {
        String legacy = "sha256:f5ba893990e87fb1fd998bfa31a562b2f2d8b9f1ced4a3fc4343c082765e5850";

        assertThat(hasher.matches("admin", legacy)).isTrue();
        assertThat(hasher.matches("wrong", legacy)).isFalse();
        assertThat(hasher.isOutdated(legacy)).isTrue();
        assertThat(hasher.isOutdated(hasher.hash("admin"))).isFalse();
    }

    @Test
    @DisplayName("FUNC-29 / UC-25 / FR-26 — пустой пароль не хэшируется")
    void blankPasswordIsRejected() {
        assertThatThrownBy(() -> hasher.hash("  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Пароль обязателен");
    }
}
