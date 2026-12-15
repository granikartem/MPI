package com.karavany.organization;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.organization.service.UserService;
import com.karavany.organization.service.UserService.CreateUserCommand;
import com.karavany.organization.service.UserService.OwnCredentialsCommand;
import com.karavany.organization.service.UserService.ResetCredentialsCommand;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.PasswordHasher;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-36…FUNC-43 / UC-26…UC-31 / FR-28…FR-35: управление учётными записями организации. */
class UserServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID OTHER_ORG_ID = UUID.randomUUID();

    private AppUserRepository users;
    private OrganizationRepository organizations;
    private AuditEventRepository audit;
    private PasswordHasher hasher;
    private UserService service;

    private Organization org;
    private UserPrincipal dispatcher;

    @BeforeEach
    void setUp() {
        users = mock(AppUserRepository.class);
        organizations = mock(OrganizationRepository.class);
        audit = mock(AuditEventRepository.class);
        hasher = new PasswordHasher();
        service = new UserService(users, organizations, hasher, TestAudit.log(audit));

        org = TestData.organization(ORG_ID, "Crimson Caravan");
        dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(org));
        when(users.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private AppUser member(Role role, String login) {
        AppUser user = TestData.user(UUID.randomUUID(), org, role, login);
        when(users.findById(user.getId())).thenReturn(Optional.of(user));
        return user;
    }

    private AppUser foreignUser() {
        AppUser foreign = TestData.user(UUID.randomUUID(), TestData.organization(OTHER_ORG_ID, "Other"),
                Role.GUARD, "foreign");
        when(users.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        return foreign;
    }

    private AppUser memberWithPassword(String login, String password) {
        AppUser user = member(Role.GUARD, login);
        ReflectionTestUtils.setField(user, "passwordHash", hasher.hash(password));
        return user;
    }

    private static UserPrincipal selfOf(AppUser user) {
        return new UserPrincipal(user.getId(), user.getLogin(), "Джо", Role.GUARD, ORG_ID, false);
    }

    private AuditEvent savedAudit() {
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).save(captor.capture());
        return captor.getValue();
    }

    // ---------- UC-26 ----------

    @Test
    @DisplayName("FUNC-36 / UC-26 / FR-28 — диспетчер создаёт активную учётную запись в своей организации")
    void createsUserInOwnOrganization() {
        AppUser created = service.create(dispatcher, null,
                new CreateUserCommand(" Джо Кобб ", "guard", " joe.cobb ", "caravan-42", " radio:3 "));

        assertThat(created.getFullName()).isEqualTo("Джо Кобб");
        assertThat(created.getLogin()).isEqualTo("joe.cobb");
        assertThat(created.getRole()).isEqualTo("GUARD");
        assertThat(created.getOrganization()).isSameAs(org);
        assertThat(created.getContactChannel()).isEqualTo("radio:3");
        assertThat(created.isActive()).isTrue();
        assertThat(created.isMustChangePassword()).isTrue();
        assertThat(created.getPasswordHash()).isNotEqualTo("caravan-42");
        assertThat(hasher.matches("caravan-42", created.getPasswordHash())).isTrue();
    }

    @Test
    @DisplayName("FUNC-36 / UC-26 / FR-35 — создание попадает в аудит без пароля и его хэша")
    void creationIsAuditedWithoutPassword() {
        service.create(dispatcher, null,
                new CreateUserCommand("Джо Кобб", "GUARD", "joe.cobb", "caravan-42", null));

        AuditEvent event = savedAudit();
        assertThat(event.getType()).isEqualTo("USER_CREATED");
        assertThat(event.getOrganizationId()).isEqualTo(ORG_ID);
        assertThat(event.getDetails()).containsEntry("login", "joe.cobb").containsEntry("role", "GUARD");
        assertThat(event.getDetails().toString()).doesNotContain("caravan-42").doesNotContain("$2");
    }

    @Test
    @DisplayName("FUNC-36 / UC-26 / FR-25 — суперпользователь создаёт пользователя в выбранной организации")
    void superuserCreatesInChosenOrganization() {
        UserPrincipal superuser = TestData.principal(Role.SUPERUSER, null);

        AppUser created = service.create(superuser, ORG_ID,
                new CreateUserCommand("Джо Кобб", "DISPATCHER", "joe.cobb", "caravan-42", null));

        assertThat(created.getOrganization()).isSameAs(org);
        assertThatThrownBy(() -> service.create(superuser, null,
                new CreateUserCommand("Джо", "GUARD", "joe.cobb", "caravan-42", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-36 / UC-26 / FR-28 — организация создаваемого пользователя должна существовать")
    void unknownOrganizationIsNotFound() {
        UserPrincipal superuser = TestData.principal(Role.SUPERUSER, null);

        assertThatThrownBy(() -> service.create(superuser, UUID.randomUUID(),
                new CreateUserCommand("Джо", "GUARD", "joe.cobb", "caravan-42", null)))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    @DisplayName("FUNC-37 / UC-26 / FR-28 — альт. 3а: занятый логин отклоняется независимо от регистра")
    void duplicateLoginIsRejected() {
        AppUser existing = member(Role.GUARD, "joe.cobb");
        when(users.findByLoginIgnoreCase("Joe.Cobb")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо Кобб", "GUARD", "Joe.Cobb", "caravan-42", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Пользователь с таким логином уже существует");
        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "ab", "bad login", "кириллица", "a/b"})
    @DisplayName("FUNC-37 / UC-26 / FR-28 — альт. 3а: недопустимый логин отклоняется")
    void invalidLoginIsRejected(String login) {
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо Кобб", "GUARD", login, "caravan-42", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "short", "joe.cobb"})
    @DisplayName("FUNC-37 / UC-26 / FR-28 — альт. 3а: слабый или совпадающий с логином пароль отклоняется")
    void invalidPasswordIsRejected(String password) {
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо Кобб", "GUARD", "joe.cobb", password, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-37 / UC-26 / FR-28 — альт. 3а: пустое ФИО и неизвестная роль отклоняются")
    void missingFullNameOrUnknownRoleIsRejected() {
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand(" ", "GUARD", "joe.cobb", "caravan-42", null)))
                .hasMessage("ФИО обязательно");
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо", "PILOT", "joe.cobb", "caravan-42", null)))
                .hasMessageContaining("Неизвестная роль");
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо", null, "joe.cobb", "caravan-42", null)))
                .hasMessage("Роль обязательна");
    }

    @Test
    @DisplayName("FUNC-38 / UC-26 / FR-28 — альт. 3б: роль суперпользователя вне полномочий диспетчера")
    void superuserRoleIsOutOfPower() {
        assertThatThrownBy(() -> service.create(dispatcher, null,
                new CreateUserCommand("Джо", "SUPERUSER", "joe.cobb", "caravan-42", null)))
                .isInstanceOf(AccessDeniedException.class);
        verify(users, never()).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"CARAVAN_MASTER", "WAREHOUSE_KEEPER", "GUARD", "MEDIC"})
    @DisplayName("FUNC-38 / UC-26 / FR-26 — полевые роли не управляют учётными записями")
    void onlyDispatcherManagesUsers(String roleName) {
        UserPrincipal field = TestData.principal(Role.valueOf(roleName), ORG_ID);

        assertThatThrownBy(() -> service.list(field, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.create(field, null,
                new CreateUserCommand("Джо", "GUARD", "joe.cobb", "caravan-42", null)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-38 / UC-26 / FR-24 — диспетчер не создаёт пользователя в чужой организации")
    void foreignOrganizationIsRejected() {
        assertThatThrownBy(() -> service.create(dispatcher, OTHER_ORG_ID,
                new CreateUserCommand("Джо", "GUARD", "joe.cobb", "caravan-42", null)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-36 / UC-26 / FR-28 — список организации берётся по организации инициатора")
    void listsUsersOfOwnOrganization() {
        AppUser first = member(Role.GUARD, "a.one");
        when(users.findAllByOrganization_IdOrderByFullNameAsc(ORG_ID)).thenReturn(List.of(first));

        assertThat(service.list(dispatcher, null)).containsExactly(first);
    }

    // ---------- UC-27 ----------

    @Test
    @DisplayName("FUNC-39 / UC-27 / FR-29 — роль меняется и изменение попадает в аудит")
    void changesRole() {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        AppUser changed = service.changeRole(dispatcher, null, guard.getId(), "medic");

        assertThat(changed.getRole()).isEqualTo("MEDIC");
        AuditEvent event = savedAudit();
        assertThat(event.getType()).isEqualTo("USER_ROLE_CHANGED");
        assertThat(event.getDetails()).containsEntry("from", "GUARD").containsEntry("to", "MEDIC");
    }

    @Test
    @DisplayName("FUNC-39 / UC-27 / FR-29 — альт. 4а: чужой и неизвестный пользователь, та же роль, роль суперпользователя")
    void roleChangeRejections() {
        AppUser foreign = foreignUser();
        AppUser guard = member(Role.GUARD, "joe.cobb");

        assertThatThrownBy(() -> service.changeRole(dispatcher, null, foreign.getId(), "MEDIC"))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.changeRole(dispatcher, null, UUID.randomUUID(), "MEDIC"))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.changeRole(dispatcher, null, guard.getId(), "GUARD"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.changeRole(dispatcher, null, guard.getId(), "SUPERUSER"))
                .isInstanceOf(AccessDeniedException.class);
        verify(audit, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-39 / UC-27 / FR-31 — альт. 4б: нельзя лишить организацию последнего диспетчера")
    void lastDispatcherCannotBeDemoted() {
        AppUser only = member(Role.DISPATCHER, "boss");
        when(users.countByOrganization_IdAndRoleAndActiveTrue(ORG_ID, "DISPATCHER")).thenReturn(1);

        assertThatThrownBy(() -> service.changeRole(dispatcher, null, only.getId(), "GUARD"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("последнего активного диспетчера");
        assertThat(only.getRole()).isEqualTo("DISPATCHER");
    }

    @Test
    @DisplayName("FUNC-39 / UC-27 / FR-31 — при втором диспетчере понижение разрешено")
    void dispatcherCanBeDemotedWhenAnotherExists() {
        AppUser one = member(Role.DISPATCHER, "boss");
        when(users.countByOrganization_IdAndRoleAndActiveTrue(ORG_ID, "DISPATCHER")).thenReturn(2);

        assertThat(service.changeRole(dispatcher, null, one.getId(), "GUARD").getRole()).isEqualTo("GUARD");
    }

    // ---------- UC-28 ----------

    @Test
    @DisplayName("FUNC-40 / UC-28 / FR-30 — учётная запись деактивируется, событие пишется в аудит")
    void deactivatesUser() {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        AppUser result = service.deactivate(dispatcher, null, guard.getId());

        assertThat(result.isActive()).isFalse();
        assertThat(savedAudit().getType()).isEqualTo("USER_DEACTIVATED");
    }

    @Test
    @DisplayName("FUNC-40 / UC-28 / FR-31 — альт. 3а: последнего активного диспетчера отключить нельзя")
    void lastDispatcherCannotBeDeactivated() {
        AppUser only = member(Role.DISPATCHER, "boss");
        when(users.countByOrganization_IdAndRoleAndActiveTrue(ORG_ID, "DISPATCHER")).thenReturn(1);

        assertThatThrownBy(() -> service.deactivate(dispatcher, null, only.getId()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("последнего активного диспетчера");
        assertThat(only.isActive()).isTrue();
    }

    @Test
    @DisplayName("FUNC-40 / UC-28 / FR-30 — диспетчера можно отключить, если есть другой активный")
    void dispatcherCanBeDeactivatedWhenAnotherExists() {
        AppUser one = member(Role.DISPATCHER, "boss");
        when(users.countByOrganization_IdAndRoleAndActiveTrue(ORG_ID, "DISPATCHER")).thenReturn(2);

        assertThat(service.deactivate(dispatcher, null, one.getId()).isActive()).isFalse();
    }

    @Test
    @DisplayName("FUNC-40 / UC-28 / FR-30 — альт. 3б: чужой пользователь и повторная деактивация отклоняются")
    void deactivationRejections() {
        AppUser foreign = foreignUser();
        AppUser inactive = member(Role.GUARD, "gone");
        inactive.deactivate();

        assertThatThrownBy(() -> service.deactivate(dispatcher, null, foreign.getId()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.deactivate(dispatcher, null, inactive.getId()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-40 / UC-28 / FR-30 — доступ восстанавливается; активную запись восстановить нельзя")
    void activatesUser() {
        AppUser inactive = member(Role.GUARD, "gone");
        inactive.deactivate();
        AppUser active = member(Role.GUARD, "here");

        assertThat(service.activate(dispatcher, null, inactive.getId()).isActive()).isTrue();
        assertThat(savedAudit().getType()).isEqualTo("USER_ACTIVATED");
        assertThatThrownBy(() -> service.activate(dispatcher, null, active.getId()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------- UC-29 ----------

    @Test
    @DisplayName("FUNC-41 / UC-29 / FR-32 — пользователь меняет логин и пароль, роль и организация сохраняются")
    void changesOwnCredentials() {
        AppUser me = memberWithPassword("joe.cobb", "old-password");
        me.requirePasswordChange();

        AppUser result = service.updateOwnCredentials(selfOf(me),
                new OwnCredentialsCommand("old-password", "joe.new", "new-password-1"));

        assertThat(result.getLogin()).isEqualTo("joe.new");
        assertThat(hasher.matches("new-password-1", result.getPasswordHash())).isTrue();
        assertThat(result.isMustChangePassword()).isFalse();
        assertThat(result.getRole()).isEqualTo("GUARD");
        assertThat(result.getOrganization()).isSameAs(org);
        AuditEvent event = savedAudit();
        assertThat(event.getType()).isEqualTo("USER_CREDENTIALS_CHANGED");
        assertThat(event.getDetails().get("changed")).isEqualTo(List.of("login", "password"));
        assertThat(event.getDetails().toString()).doesNotContain("new-password-1");
    }

    @Test
    @DisplayName("FUNC-41 / UC-29 / FR-32 — можно сменить только пароль или только логин")
    void changesOnlyOneCredential() {
        AppUser me = memberWithPassword("joe.cobb", "old-password");

        AppUser passwordOnly = service.updateOwnCredentials(selfOf(me),
                new OwnCredentialsCommand("old-password", null, "new-password-1"));
        assertThat(passwordOnly.getLogin()).isEqualTo("joe.cobb");
        AppUser loginOnly = service.updateOwnCredentials(selfOf(me),
                new OwnCredentialsCommand("new-password-1", "joe.renamed", null));
        assertThat(loginOnly.getLogin()).isEqualTo("joe.renamed");
        assertThat(hasher.matches("new-password-1", loginOnly.getPasswordHash())).isTrue();
    }

    @Test
    @DisplayName("FUNC-41 / UC-29 / FR-32 — альт. 3а: неверный текущий пароль, пустой запрос, занятый логин, слабый пароль")
    void ownCredentialRejections() {
        AppUser me = memberWithPassword("joe.cobb", "old-password");
        AppUser taken = member(Role.GUARD, "taken");
        when(users.findByLoginIgnoreCase("taken")).thenReturn(Optional.of(taken));
        UserPrincipal self = selfOf(me);

        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand("wrong", null, "new-password-1")))
                .hasMessage("Текущий пароль указан неверно");
        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand(null, null, "new-password-1")))
                .hasMessage("Текущий пароль указан неверно");
        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand("old-password", " ", "")))
                .hasMessage("Укажите новый логин или новый пароль");
        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand("old-password", "JOE.COBB", null)))
                .hasMessage("Новый логин совпадает с текущим");
        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand("old-password", "taken", null)))
                .hasMessage("Пользователь с таким логином уже существует");
        assertThatThrownBy(() -> service.updateOwnCredentials(self,
                new OwnCredentialsCommand("old-password", null, "short")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-41 / UC-29 / FR-32 — тот же логин при смене пароля допустим; неизвестный пользователь — 404")
    void ownCredentialsEdgeCases() {
        AppUser me = memberWithPassword("joe.cobb", "old-password");
        UserPrincipal ghost = new UserPrincipal(UUID.randomUUID(), "ghost", "Призрак", Role.GUARD, ORG_ID, false);

        assertThat(service.updateOwnCredentials(selfOf(me),
                new OwnCredentialsCommand("old-password", "Joe.Cobb", "new-password-1")).getLogin())
                .isEqualTo("joe.cobb");
        assertThatThrownBy(() -> service.updateOwnCredentials(ghost,
                new OwnCredentialsCommand("x", null, "new-password-1")))
                .isInstanceOf(NoSuchElementException.class);
    }

    // ---------- UC-30 ----------

    @Test
    @DisplayName("FUNC-42 / UC-30 / FR-33 — сброс задаёт временный пароль и требует смены при входе")
    void resetsCredentials() {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        AppUser result = service.resetCredentials(dispatcher, null, guard.getId(),
                new ResetCredentialsCommand("joe.reset", "temporary-77"));

        assertThat(result.getLogin()).isEqualTo("joe.reset");
        assertThat(hasher.matches("temporary-77", result.getPasswordHash())).isTrue();
        assertThat(result.isMustChangePassword()).isTrue();
        AuditEvent event = savedAudit();
        assertThat(event.getType()).isEqualTo("USER_CREDENTIALS_RESET");
        assertThat(event.getDetails().toString()).doesNotContain("temporary-77");
    }

    @Test
    @DisplayName("FUNC-42 / UC-30 / FR-33 — сброс без смены логина и суперпользователем в выбранной организации")
    void resetKeepsLoginAndWorksForSuperuser() {
        AppUser guard = member(Role.GUARD, "joe.cobb");
        UserPrincipal superuser = TestData.principal(Role.SUPERUSER, null);

        AppUser result = service.resetCredentials(superuser, ORG_ID, guard.getId(),
                new ResetCredentialsCommand("JOE.COBB", "temporary-77"));

        assertThat(result.getLogin()).isEqualTo("joe.cobb");
    }

    @Test
    @DisplayName("FUNC-42 / UC-30 / FR-33 — альт. 4а: чужая организация, занятый логин, слабый пароль")
    void resetRejections() {
        AppUser guard = member(Role.GUARD, "joe.cobb");
        AppUser taken = member(Role.GUARD, "taken");
        when(users.findByLoginIgnoreCase("taken")).thenReturn(Optional.of(taken));
        UserPrincipal foreignDispatcher = TestData.principal(Role.DISPATCHER, OTHER_ORG_ID);

        assertThatThrownBy(() -> service.resetCredentials(foreignDispatcher, null, guard.getId(),
                new ResetCredentialsCommand(null, "temporary-77")))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.resetCredentials(dispatcher, null, guard.getId(),
                new ResetCredentialsCommand("taken", "temporary-77")))
                .hasMessage("Пользователь с таким логином уже существует");
        assertThatThrownBy(() -> service.resetCredentials(dispatcher, null, guard.getId(),
                new ResetCredentialsCommand(null, "weak")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---------- UC-31 ----------

    @Test
    @DisplayName("FUNC-43 / UC-31 / FR-34 — ставка назначается и изменяется, прежнее значение попадает в аудит")
    void assignsAndChangesRate() {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        assertThat(service.setRate(dispatcher, null, guard.getId(), 120).getRateCaps()).isEqualTo(120);
        assertThat(service.setRate(dispatcher, null, guard.getId(), 150).getRateCaps()).isEqualTo(150);

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit, times(2)).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getDetails()).containsEntry("to", 120);
        assertThat(captor.getAllValues().get(1).getDetails()).containsEntry("from", 120).containsEntry("to", 150);
        assertThat(captor.getValue().getType()).isEqualTo("USER_RATE_CHANGED");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 1_000_000})
    @DisplayName("FUNC-43 / UC-31 / FR-34 — граничные допустимые ставки: 0, 1, максимум")
    void boundaryRatesAreAccepted(int rate) {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        assertThat(service.setRate(dispatcher, null, guard.getId(), rate).getRateCaps()).isEqualTo(rate);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1_000_001})
    @DisplayName("FUNC-43 / UC-31 / FR-34 — альт. 3а: отрицательная и чрезмерная ставки отклоняются")
    void invalidRatesAreRejected(int rate) {
        AppUser guard = member(Role.GUARD, "joe.cobb");

        assertThatThrownBy(() -> service.setRate(dispatcher, null, guard.getId(), rate))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(guard.getRateCaps()).isNull();
    }

    @Test
    @DisplayName("FUNC-43 / UC-31 / FR-34 — пустая ставка и чужая организация отклоняются")
    void rateRejections() {
        AppUser guard = member(Role.GUARD, "joe.cobb");
        UserPrincipal foreignDispatcher = TestData.principal(Role.DISPATCHER, OTHER_ORG_ID);

        assertThatThrownBy(() -> service.setRate(dispatcher, null, guard.getId(), null))
                .hasMessage("Укажите ставку в крышках");
        assertThatThrownBy(() -> service.setRate(foreignDispatcher, null, guard.getId(), 100))
                .isInstanceOf(AccessDeniedException.class);
    }
}
