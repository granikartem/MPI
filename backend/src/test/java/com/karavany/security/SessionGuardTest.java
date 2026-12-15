package com.karavany.security;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.domain.SubscriptionStatus;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-48 / UC-25, UC-27, UC-28, UC-34 / FR-26, FR-30: перепроверка сессии на каждом запросе. */
class SessionGuardTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    private AppUserRepository users;
    private SessionGuard guard;
    private Organization org;

    @BeforeEach
    void setUp() {
        users = mock(AppUserRepository.class);
        guard = new SessionGuard(users);
        org = TestData.organization(ORG_ID, "Crimson");
    }

    private AppUser stored(Role role) {
        AppUser user = TestData.user(UUID.randomUUID(), org, role, "joe.cobb");
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    @Test
    @DisplayName("FUNC-48 / UC-27 / FR-29 — смена роли видна сразу: контекст строится по записи в базе")
    void roleChangeIsVisibleImmediately() {
        AppUser user = stored(Role.GUARD);
        UserPrincipal stale = UserPrincipal.of(user);
        user.changeRole(Role.MEDIC);

        assertThat(guard.revalidate(stale, TODAY).role()).isEqualTo(Role.MEDIC);
    }

    @Test
    @DisplayName("FUNC-48 / UC-28 / FR-30 — деактивированный пользователь теряет доступ без повторного входа")
    void deactivatedUserLosesAccess() {
        AppUser user = stored(Role.GUARD);
        UserPrincipal stale = UserPrincipal.of(user);
        user.deactivate();

        assertThatThrownBy(() -> guard.revalidate(stale, TODAY)).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-48 / UC-25 / FR-26 — удалённая учётная запись не проходит")
    void missingUserIsRejected() {
        UserPrincipal ghost = TestData.principal(Role.GUARD, ORG_ID);
        when(users.findById(ghost.userId())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guard.revalidate(ghost, TODAY)).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-48 / UC-34 / FR-25 — заблокированная и истёкшая подписки закрывают доступ организации")
    void inactiveSubscriptionBlocksAccess() {
        AppUser user = stored(Role.DISPATCHER);
        UserPrincipal principal = UserPrincipal.of(user);

        org.applySubscription(SubscriptionStatus.BLOCKED, null);
        assertThatThrownBy(() -> guard.revalidate(principal, TODAY))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("заблокирована");

        org.applySubscription(SubscriptionStatus.ACTIVE, TODAY.minusDays(1));
        assertThatThrownBy(() -> guard.revalidate(principal, TODAY))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("истекла");

        org.applySubscription(SubscriptionStatus.ACTIVE, TODAY);
        assertThat(guard.revalidate(principal, TODAY)).isEqualTo(principal);
    }

    @Test
    @DisplayName("FUNC-48 / UC-25 / FR-25 — суперпользователь без организации проходит; публичный метод берёт текущую дату")
    void superuserHasNoSubscription() {
        AppUser admin = TestData.user(UUID.randomUUID(), null, Role.SUPERUSER, "admin");
        when(users.findById(admin.getId())).thenReturn(Optional.of(admin));

        assertThat(guard.revalidate(UserPrincipal.of(admin)).isSuperuser()).isTrue();
    }

    @Test
    @DisplayName("FUNC-48 / UC-25 / FR-26 — перехватчик пропускает OPTIONS, требует сессию и обновляет контекст")
    void interceptorRefreshesPrincipal() {
        AppUser user = stored(Role.GUARD);
        UserPrincipal stale = UserPrincipal.of(user);
        user.changeRole(Role.MEDIC);
        SessionInterceptor interceptor = new SessionInterceptor(guard);

        MockHttpServletRequest options = new MockHttpServletRequest("OPTIONS", "/api/x");
        assertThat(interceptor.preHandle(options, new MockHttpServletResponse(), null)).isTrue();

        MockHttpServletRequest anonymous = new MockHttpServletRequest("GET", "/api/x");
        assertThatThrownBy(() -> interceptor.preHandle(anonymous, new MockHttpServletResponse(), null))
                .isInstanceOf(UnauthenticatedException.class);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/x");
        SessionUser.store(request.getSession(true), stale);
        assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), null)).isTrue();
        assertThat(SessionUser.require(request).role()).isEqualTo(Role.MEDIC);
    }

    @Test
    @DisplayName("FUNC-48 / UC-28 / FR-30 — при деактивации перехватчик закрывает сессию")
    void interceptorInvalidatesSessionOfDeactivatedUser() {
        AppUser user = stored(Role.GUARD);
        UserPrincipal stale = UserPrincipal.of(user);
        user.deactivate();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/x");
        SessionUser.store(request.getSession(true), stale);

        assertThatThrownBy(() -> new SessionInterceptor(guard)
                .preHandle(request, new MockHttpServletResponse(), null))
                .isInstanceOf(UnauthenticatedException.class);
        assertThat(SessionUser.find(request)).isNull();
    }

    @Test
    @DisplayName("FUNC-48 / UC-34 / FR-25 — вход организации с заблокированной подпиской отклоняется и пишется в аудит")
    void loginIsRejectedForBlockedSubscription() {
        var repo = mock(AppUserRepository.class);
        var audit = mock(AuditEventRepository.class);
        PasswordHasher hasher = new PasswordHasher();
        AppUser user = new AppUser(org, "Джо", "joe.cobb", hasher.hash("caravan-42"), "DISPATCHER", null);
        org.applySubscription(SubscriptionStatus.BLOCKED, null);
        when(repo.findByLoginIgnoreCase("joe.cobb")).thenReturn(Optional.of(user));

        assertThatThrownBy(() -> new AuthService(repo, hasher, TestAudit.log(audit)).login("joe.cobb", "caravan-42"))
                .isInstanceOf(AccessDeniedException.class).hasMessageContaining("заблокирована");
        verify(audit).save(any(AuditEvent.class));
    }
}
