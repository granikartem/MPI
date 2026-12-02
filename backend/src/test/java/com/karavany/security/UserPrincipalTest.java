package com.karavany.security;

import com.karavany.organization.domain.Role;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** FUNC-30 / UC-25 / FR-24, FR-25: изоляция организаций в контексте пользователя. */
class UserPrincipalTest {

    private static final UUID OWN_ORG = UUID.randomUUID();
    private static final UUID OTHER_ORG = UUID.randomUUID();

    private UserPrincipal dispatcher() {
        return new UserPrincipal(UUID.randomUUID(), "cassandra", "Кассандра Мор",
                Role.DISPATCHER, OWN_ORG, false);
    }

    private UserPrincipal superuser() {
        return new UserPrincipal(UUID.randomUUID(), "admin", "Суперпользователь",
                Role.SUPERUSER, null, true);
    }

    @Test
    @DisplayName("FUNC-30 / UC-25 / FR-24 — пользователь работает только в своей организации")
    void ownOrganizationIsUsed() {
        assertThat(dispatcher().resolveOrganization(null)).isEqualTo(OWN_ORG);
        assertThat(dispatcher().resolveOrganization(OWN_ORG)).isEqualTo(OWN_ORG);
    }

    @Test
    @DisplayName("FUNC-30 / UC-25 / FR-24 — запрос данных чужой организации отклоняется")
    void foreignOrganizationIsRejected() {
        assertThatThrownBy(() -> dispatcher().resolveOrganization(OTHER_ORG))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Нет доступа к данным чужой организации");
    }

    @Test
    @DisplayName("FUNC-30 / UC-25 / FR-25 — суперпользователь работает в явно выбранной организации")
    void superuserChoosesOrganization() {
        assertThat(superuser().resolveOrganization(OTHER_ORG)).isEqualTo(OTHER_ORG);
        assertThatThrownBy(() -> superuser().resolveOrganization(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-30 / UC-25 / FR-26 — роль определяет доступные прецеденты")
    void roleChecks() {
        assertThat(dispatcher().hasRole(Role.DISPATCHER, Role.CARAVAN_MASTER)).isTrue();
        assertThat(dispatcher().hasRole(Role.GUARD)).isFalse();
        assertThat(dispatcher().isSuperuser()).isFalse();
        assertThat(superuser().isSuperuser()).isTrue();
        assertThat(Role.DISPATCHER.isTenantScoped()).isTrue();
        assertThat(Role.SUPERUSER.isTenantScoped()).isFalse();
    }
}
