package com.karavany.organization;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.service.OrganizationService;
import com.karavany.organization.service.OrganizationService.OrganizationProvisioning;
import com.karavany.organization.service.SubscriptionService;
import com.karavany.organization.service.UserService;
import com.karavany.organization.web.OrganizationController;
import com.karavany.organization.web.OrganizationController.CreateOrganization;
import com.karavany.organization.web.OrganizationController.FirstDispatcher;
import com.karavany.organization.web.OrganizationController.SubscriptionChange;
import com.karavany.organization.web.UserController;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.SessionUser;
import com.karavany.security.UnauthenticatedException;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-59 / UC-26…34 / FR-24, FR-25: веб-слой организаций и пользователей — роли и формат ответов. */
class OrganizationWebTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private final OrganizationService organizations = mock(OrganizationService.class);
    private final SubscriptionService subscriptions = mock(SubscriptionService.class);
    private final UserService users = mock(UserService.class);
    private final OrganizationController orgController = new OrganizationController(organizations, subscriptions);
    private final UserController userController = new UserController(users);

    private final UserPrincipal superuser = TestData.principal(Role.SUPERUSER, null);
    private final UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);

    private static MockHttpServletRequest http(UserPrincipal principal) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (principal != null) {
            SessionUser.store(request.getSession(), principal);
        }
        return request;
    }

    private static AppUser user(Role role, String login) {
        return TestData.user(UUID.randomUUID(), TestData.organization(ORG_ID, "Орг"), role, login);
    }

    @Test
    @DisplayName("FUNC-59 / UC-32 / FR-25 — консоль организаций доступна только суперпользователю")
    void organizationListIsSuperuserOnly() {
        Organization organization = TestData.organization(ORG_ID, "Орг");
        AppUser first = user(Role.DISPATCHER, "boss");
        when(organizations.findAll()).thenReturn(List.of(
                new OrganizationProvisioning(organization, first, 3, true),
                new OrganizationProvisioning(organization, null, 0, false)));

        List<OrganizationController.OrganizationResponse> list = orgController.list(http(superuser));

        assertThat(list).hasSize(2);
        assertThat(list.get(0).firstDispatcher().login()).isEqualTo("boss");
        assertThat(list.get(0).userCount()).isEqualTo(3);
        assertThat(list.get(0).subscriptionStatus()).isEqualTo("ACTIVE");
        assertThat(list.get(0).hasDispatcher()).isTrue();
        assertThat(list.get(1).firstDispatcher()).isNull();
        assertThat(list.get(1).hasDispatcher()).isFalse();
        assertThatThrownBy(() -> orgController.list(http(dispatcher))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> orgController.list(http(null))).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-59 / UC-32 / FR-25 — создание организации: с первым диспетчером и без него")
    void organizationCreate() {
        Organization organization = TestData.organization(ORG_ID, "Орг");
        when(organizations.create(any())).thenReturn(new OrganizationProvisioning(organization, null, 0, false));

        var withoutDispatcher = orgController.create(
                new CreateOrganization("Орг", "STANDARD", null, null, null, null, null), http(superuser));
        var withDispatcher = orgController.create(
                new CreateOrganization("Орг", "STANDARD", "адрес", "контакт", "tg", "регион",
                        new FirstDispatcher("Иван", "ivan", "password1", "tg")), http(superuser));

        assertThat(withoutDispatcher.name()).isEqualTo("Орг");
        assertThat(withDispatcher.id()).isEqualTo(ORG_ID);
        assertThatThrownBy(() -> orgController.create(
                new CreateOrganization("Орг", "STANDARD", null, null, null, null, null), http(dispatcher)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-59 / UC-33 / UC-34 — первый диспетчер и смена подписки передаются в сервисы")
    void firstDispatcherAndSubscription() {
        Organization organization = TestData.organization(ORG_ID, "Орг");
        AppUser created = user(Role.DISPATCHER, "ivan");
        when(organizations.assignFirstDispatcher(eq(superuser), eq(ORG_ID), any()))
                .thenReturn(new OrganizationProvisioning(organization, created, 1, true));
        when(subscriptions.apply(eq(superuser), eq(ORG_ID), any())).thenReturn(organization);

        var response = orgController.assignFirstDispatcher(ORG_ID,
                new FirstDispatcher("Иван", "ivan", "password1", null), http(superuser));
        var subscription = orgController.changeSubscription(ORG_ID,
                new SubscriptionChange("RENEW", null, LocalDate.of(2099, 1, 1)), http(superuser));

        assertThat(response.userCount()).isEqualTo(1);
        assertThat(response.firstDispatcher().login()).isEqualTo("ivan");
        assertThat(subscription.organizationId()).isEqualTo(ORG_ID);
        assertThat(subscription.status()).isEqualTo("ACTIVE");
        assertThat(subscription.statusLabel()).isNotBlank();
    }

    @Test
    @DisplayName("FUNC-59 / UC-32 — обработчики ошибок организаций: 404, 400 и конфликт названия")
    void organizationErrorHandlers() {
        assertThat(orgController.handleNotFound(new NoSuchElementException("нет")).message()).isEqualTo("нет");
        assertThat(orgController.handleBadRequest(new IllegalArgumentException("плохо")).message()).isEqualTo("плохо");
        assertThat(orgController.handleConflict().message()).contains("уже заняты");
    }

    @Test
    @DisplayName("FUNC-59 / UC-26…31 — пользователи: операции делегируются сервису с принципалом из сессии")
    void userOperations() {
        AppUser account = user(Role.GUARD, "guard");
        when(users.list(dispatcher, null)).thenReturn(List.of(account));
        when(users.create(eq(dispatcher), any(), any())).thenReturn(account);
        when(users.changeRole(eq(dispatcher), any(), eq(account.getId()), eq("MEDIC"))).thenReturn(account);
        when(users.deactivate(eq(dispatcher), any(), eq(account.getId()))).thenReturn(account);
        when(users.activate(eq(dispatcher), any(), eq(account.getId()))).thenReturn(account);
        when(users.updateOwnCredentials(eq(dispatcher), any())).thenReturn(account);
        when(users.resetCredentials(eq(dispatcher), any(), eq(account.getId()), any())).thenReturn(account);
        when(users.setRate(eq(dispatcher), any(), eq(account.getId()), eq(150))).thenReturn(account);
        MockHttpServletRequest request = http(dispatcher);
        UUID id = account.getId();

        List<UserController.UserResponse> list = userController.list(null, request);
        assertThat(list).singleElement().satisfies(u -> {
            assertThat(u.login()).isEqualTo("guard");
            assertThat(u.roleLabel()).isEqualTo("Охранник");
            assertThat(u.active()).isTrue();
        });
        userController.create(new UserController.CreateUser(null, "Имя", "GUARD", "guard", "password1", null), request);
        userController.changeRole(id, null, new UserController.ChangeRole("MEDIC"), request);
        userController.deactivate(id, null, request);
        userController.activate(id, null, request);
        userController.updateOwn(new UserController.OwnCredentials("old", "new-login", "newpassword"), request);
        userController.reset(id, null, new UserController.ResetCredentials(null, "password2"), request);
        userController.setRate(id, null, new UserController.SetRate(150), request);

        verify(users).deactivate(dispatcher, null, id);
        verify(users).setRate(dispatcher, null, id, 150);
        assertThatThrownBy(() -> userController.list(null, http(null))).isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-59 / UC-26 — обработчики ошибок пользователей: 400, 404 и занятый логин")
    void userErrorHandlers() {
        assertThat(userController.badRequest(new IllegalArgumentException("плохо")).message()).isEqualTo("плохо");
        assertThat(userController.notFound(new NoSuchElementException("нет")).message()).isEqualTo("нет");
        assertThat(userController.conflict().message()).contains("уже существует");
        assertThat(new DataIntegrityViolationException("x")).isNotNull();
    }
}
