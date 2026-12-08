package com.karavany.organization;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.domain.SubscriptionStatus;
import com.karavany.organization.domain.SubscriptionTier;
import com.karavany.organization.service.CredentialPolicy;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FUNC-47 / UC-34, UC-26 / FR-25, FR-28: доменные правила организации, ролей и учётных данных. */
class OrganizationDomainTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    @ParameterizedTest
    @CsvSource({
            "ACTIVE, , ACTIVE",
            "ACTIVE, 2026-12-09, ACTIVE",
            "ACTIVE, 2026-12-08, ACTIVE",
            "ACTIVE, 2026-12-07, EXPIRED",
            "EXPIRED, 2027-01-01, EXPIRED",
            "BLOCKED, 2026-12-07, BLOCKED",
            "BLOCKED, 2027-01-01, BLOCKED"
    })
    @DisplayName("FUNC-47 / UC-34 / FR-25 — состояние подписки на дату: срок действует включительно")
    void subscriptionStatusDependsOnPeriodEnd(SubscriptionStatus stored, LocalDate end, SubscriptionStatus expected) {
        Organization org = TestData.organization(UUID.randomUUID(), "Org");
        org.applySubscription(stored, end);

        assertThat(org.subscriptionStatusOn(TODAY)).isEqualTo(expected);
        assertThat(expected.grantsAccess()).isEqualTo(expected == SubscriptionStatus.ACTIVE);
    }

    @Test
    @DisplayName("FUNC-47 / UC-34 / FR-25 — подписки: подписи состояний и разбор уровней")
    void subscriptionLabelsAndTiers() {
        assertThat(SubscriptionStatus.ACTIVE.label()).isEqualTo("Активна");
        assertThat(SubscriptionTier.of(" standard ")).isEqualTo(SubscriptionTier.STANDARD);
        assertThatThrownBy(() -> SubscriptionTier.of("GOLD")).hasMessageContaining("GOLD");
        assertThatThrownBy(() -> SubscriptionTier.of(null)).hasMessage("Уровень подписки обязателен");
    }

    @Test
    @DisplayName("FUNC-47 / UC-26 / FR-26 — роль разбирается без учёта регистра, суперпользователь не привязан к организации")
    void roleParsing() {
        assertThat(Role.of(" guard ")).isEqualTo(Role.GUARD);
        assertThat(Role.SUPERUSER.isTenantScoped()).isFalse();
        assertThat(Role.MEDIC.isTenantScoped()).isTrue();
        assertThatThrownBy(() -> Role.of("PILOT")).hasMessage("Неизвестная роль: PILOT");
        assertThatThrownBy(() -> Role.of(" ")).hasMessage("Роль обязательна");
    }

    @Test
    @DisplayName("FUNC-47 / UC-29 / FR-32 — смена своих данных снимает требование сменить пароль, сброс — включает")
    void credentialStateTransitions() {
        AppUser user = TestData.user(UUID.randomUUID(), null, Role.GUARD, "joe.cobb");

        user.resetCredentials("joe.reset", "temp-hash");
        assertThat(user.isMustChangePassword()).isTrue();
        assertThat(user.getLogin()).isEqualTo("joe.reset");

        user.changeCredentials(null, "own-hash");
        assertThat(user.isMustChangePassword()).isFalse();
        assertThat(user.getPasswordHash()).isEqualTo("own-hash");
        assertThat(user.getLogin()).isEqualTo("joe.reset");

        user.requirePasswordChange();
        user.changeCredentials("joe.new", null);
        assertThat(user.getLogin()).isEqualTo("joe.new");
        assertThat(user.isMustChangePassword()).isTrue();

        user.resetCredentials(null, "temp-2");
        assertThat(user.getLogin()).isEqualTo("joe.new");
    }

    @Test
    @DisplayName("FUNC-47 / UC-31 / FR-34 — ставка хранится у пользователя, смена роли и входа отражаются в записи")
    void userStateChanges() {
        AppUser user = TestData.user(UUID.randomUUID(), null, Role.GUARD, "joe.cobb");

        assertThat(user.getRateCaps()).isNull();
        user.assignRate(90);
        user.changeRole(Role.MEDIC);
        user.markLoggedIn();

        assertThat(user.getRateCaps()).isEqualTo(90);
        assertThat(user.getRole()).isEqualTo("MEDIC");
        assertThat(user.getLastLoginAt()).isNotNull();
        assertThat(user.getCreatedAt()).isNotNull();
        assertThat(user.getContactChannel()).isNull();
    }

    @Test
    @DisplayName("FUNC-47 / UC-32 / FR-25 — карточка организации хранит все реквизиты")
    void organizationAccessors() {
        Organization org = new Organization("tnt_1", "Crimson", "PRO", "Freeside", "Элис", "radio:1", "Mojave");

        assertThat(org.getTenantKey()).isEqualTo("tnt_1");
        assertThat(org.getLegalAddress()).isEqualTo("Freeside");
        assertThat(org.getPrimaryContact()).isEqualTo("Элис");
        assertThat(org.getContactChannel()).isEqualTo("radio:1");
        assertThat(org.getRegion()).isEqualTo("Mojave");
        assertThat(org.getStatus()).isEqualTo("ACTIVE");
        assertThat(org.getCreatedAt()).isNotNull();
        org.changeTier(SubscriptionTier.BASIC);
        assertThat(org.getSubscriptionTier()).isEqualTo("BASIC");
    }

    @Test
    @DisplayName("FUNC-47 / UC-26 / FR-28 — правила логина: нормализация и границы длины 3 и 64 символа")
    void loginPolicyBoundaries() {
        assertThat(CredentialPolicy.requireLogin("  joe.cobb ")).isEqualTo("joe.cobb");
        assertThat(CredentialPolicy.requireLogin("abc")).isEqualTo("abc");
        assertThat(CredentialPolicy.requireLogin("a".repeat(64))).hasSize(64);
        assertThatThrownBy(() -> CredentialPolicy.requireLogin("ab")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialPolicy.requireLogin("a".repeat(65))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialPolicy.requireLogin(null)).hasMessage("Логин обязателен");
    }

    @Test
    @DisplayName("FUNC-47 / UC-26 / FR-28 — правила пароля и ФИО: границы 8 и 128 символов, 255 символов ФИО")
    void passwordAndNamePolicyBoundaries() {
        assertThat(CredentialPolicy.requirePassword("12345678", "joe")).isEqualTo("12345678");
        assertThat(CredentialPolicy.requirePassword("p".repeat(128), null)).hasSize(128);
        assertThatThrownBy(() -> CredentialPolicy.requirePassword("1234567", "joe")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialPolicy.requirePassword("p".repeat(129), "joe")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialPolicy.requirePassword(null, "joe")).hasMessage("Пароль обязателен");
        assertThatThrownBy(() -> CredentialPolicy.requirePassword("JOE.COBB1", "joe.cobb1"))
                .hasMessage("Пароль не должен совпадать с логином");
        assertThat(CredentialPolicy.requireFullName("  Джо ")).isEqualTo("Джо");
        assertThat(CredentialPolicy.requireFullName("я".repeat(255))).hasSize(255);
        assertThatThrownBy(() -> CredentialPolicy.requireFullName("я".repeat(256))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CredentialPolicy.requireFullName(null)).hasMessage("ФИО обязательно");
    }
}
