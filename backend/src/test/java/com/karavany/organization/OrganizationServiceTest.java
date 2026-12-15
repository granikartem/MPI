package com.karavany.organization;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.organization.service.OrganizationService;
import com.karavany.organization.service.OrganizationService.CreateOrganizationCommand;
import com.karavany.organization.service.OrganizationService.FirstDispatcherCommand;
import com.karavany.organization.service.OrganizationService.OrganizationProvisioning;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.PasswordHasher;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-45 / UC-32, UC-33 / FR-25, FR-27: организации и первый диспетчер. */
class OrganizationServiceTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private OrganizationRepository organizations;
    private AppUserRepository users;
    private AuditEventRepository audit;
    private PasswordHasher hasher;
    private OrganizationService service;

    @BeforeEach
    void setUp() {
        organizations = mock(OrganizationRepository.class);
        users = mock(AppUserRepository.class);
        audit = mock(AuditEventRepository.class);
        hasher = new PasswordHasher();
        service = new OrganizationService(organizations, users, TestAudit.log(audit), hasher);

        when(organizations.save(any(Organization.class))).thenAnswer(inv -> {
            Organization saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", ORG_ID);
            return saved;
        });
        when(users.save(any(AppUser.class))).thenAnswer(inv -> {
            AppUser saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
            return saved;
        });
    }

    private static FirstDispatcherCommand dispatcher(String login) {
        return new FirstDispatcherCommand(" Элис Хоторн ", login, "change-me-2281", " radio:1 ");
    }

    private static CreateOrganizationCommand command(String name, String tier, FirstDispatcherCommand first) {
        return new CreateOrganizationCommand(name, tier, " Freeside ", " Элис ", null, "Mojave", first);
    }

    @Test
    @DisplayName("FUNC-45 / UC-32 / FR-25 — организация создаётся вместе с первым диспетчером и записью аудита")
    void createsOrganizationWithDispatcher() {
        OrganizationProvisioning result = service.create(command(" Crimson ", "pro", dispatcher("disp.hawthorne")));

        assertThat(result.organization().getName()).isEqualTo("Crimson");
        assertThat(result.organization().getSubscriptionTier()).isEqualTo("PRO");
        assertThat(result.organization().getLegalAddress()).isEqualTo("Freeside");
        assertThat(result.firstDispatcher().getRole()).isEqualTo("DISPATCHER");
        assertThat(result.firstDispatcher().getFullName()).isEqualTo("Элис Хоторн");
        assertThat(result.firstDispatcher().isMustChangePassword()).isTrue();
        assertThat(hasher.matches("change-me-2281", result.firstDispatcher().getPasswordHash())).isTrue();
        assertThat(result.userCount()).isEqualTo(1);
        assertThat(result.hasDispatcher()).isTrue();
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).save(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo("ORGANIZATION_CREATED");
    }

    @Test
    @DisplayName("FUNC-45 / UC-32 / FR-25 — альт. 6а: без диспетчера организация создаётся пустой")
    void createsOrganizationWithoutDispatcher() {
        OrganizationProvisioning result = service.create(command("Crimson", "BASIC", null));

        assertThat(result.firstDispatcher()).isNull();
        assertThat(result.userCount()).isZero();
        assertThat(result.hasDispatcher()).isFalse();
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-45 / UC-32 / FR-25 — альт. 3а: название обязательно и уникально, уровень известен")
    void organizationValidation() {
        when(organizations.findByNameIgnoreCase("Crimson"))
                .thenReturn(Optional.of(TestData.organization(UUID.randomUUID(), "Crimson")));

        assertThatThrownBy(() -> service.create(command("Crimson", "BASIC", null)))
                .hasMessage("Организация с таким названием уже существует");
        assertThatThrownBy(() -> service.create(command(" ", "BASIC", null)))
                .hasMessage("Название организации обязательно");
        assertThatThrownBy(() -> service.create(command("New", "GOLD", null)))
                .hasMessageContaining("Неизвестный уровень");
        verify(organizations, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-45 / UC-32 / FR-27 — альт. 6б: данные диспетчера проверяются до создания организации")
    void dispatcherValidationHappensBeforeSave() {
        AppUser taken = TestData.user(UUID.randomUUID(), null, Role.GUARD, "taken");
        when(users.findByLoginIgnoreCase("taken")).thenReturn(Optional.of(taken));

        assertThatThrownBy(() -> service.create(command("New", "BASIC", dispatcher("taken"))))
                .hasMessage("Пользователь с таким логином уже существует");
        assertThatThrownBy(() -> service.create(command("New", "BASIC",
                new FirstDispatcherCommand("Элис", "alice.h", "short", null))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.create(command("New", "BASIC",
                new FirstDispatcherCommand(" ", "alice.h", "change-me-2281", null))))
                .hasMessage("ФИО обязательно");
        verify(organizations, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-45 / UC-32 / FR-25 — реестр организаций показывает число пользователей и наличие диспетчера")
    void listsOrganizations() {
        Organization org = TestData.organization(ORG_ID, "Crimson");
        when(organizations.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(org));
        when(users.countByOrganization_Id(ORG_ID)).thenReturn(3);
        when(users.existsByOrganization_IdAndRole(ORG_ID, "DISPATCHER")).thenReturn(true);

        List<OrganizationProvisioning> all = service.findAll();

        assertThat(all).hasSize(1);
        assertThat(all.get(0).userCount()).isEqualTo(3);
        assertThat(all.get(0).hasDispatcher()).isTrue();
    }

    @Test
    @DisplayName("FUNC-46 / UC-33 / FR-25 — первый диспетчер назначается организации без диспетчера")
    void assignsFirstDispatcher() {
        Organization org = TestData.organization(ORG_ID, "Crimson");
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(org));
        when(users.countByOrganization_Id(ORG_ID)).thenReturn(1);

        OrganizationProvisioning result = service.assignFirstDispatcher(
                TestData.principal(Role.SUPERUSER, null), ORG_ID, dispatcher("disp.hawthorne"));

        assertThat(result.firstDispatcher().getRole()).isEqualTo("DISPATCHER");
        assertThat(result.firstDispatcher().getOrganization()).isSameAs(org);
        assertThat(result.hasDispatcher()).isTrue();
        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(audit).save(captor.capture());
        assertThat(captor.getValue().getType()).isEqualTo("FIRST_DISPATCHER_ASSIGNED");
        assertThat(captor.getValue().getDetails().toString()).doesNotContain("change-me-2281");
    }

    @Test
    @DisplayName("FUNC-46 / UC-33 / FR-25 — альт. 4б: повторное первоначальное назначение отклоняется")
    void secondFirstDispatcherIsRejected() {
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(TestData.organization(ORG_ID, "Crimson")));
        when(users.existsByOrganization_IdAndRole(ORG_ID, "DISPATCHER")).thenReturn(true);

        assertThatThrownBy(() -> service.assignFirstDispatcher(
                TestData.principal(Role.SUPERUSER, null), ORG_ID, dispatcher("disp.two")))
                .hasMessage("Первый диспетчер уже назначен");
        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-46 / UC-33 / FR-25 — альт. 4а: занятый логин, неизвестная организация, не суперпользователь")
    void firstDispatcherRejections() {
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(TestData.organization(ORG_ID, "Crimson")));
        AppUser taken = TestData.user(UUID.randomUUID(), null, Role.GUARD, "taken");
        when(users.findByLoginIgnoreCase("taken")).thenReturn(Optional.of(taken));

        assertThatThrownBy(() -> service.assignFirstDispatcher(
                TestData.principal(Role.SUPERUSER, null), ORG_ID, dispatcher("taken")))
                .hasMessage("Пользователь с таким логином уже существует");
        assertThatThrownBy(() -> service.assignFirstDispatcher(
                TestData.principal(Role.SUPERUSER, null), UUID.randomUUID(), dispatcher("disp.new")))
                .isInstanceOf(NoSuchElementException.class);
        assertThatThrownBy(() -> service.assignFirstDispatcher(
                TestData.principal(Role.DISPATCHER, ORG_ID), ORG_ID, dispatcher("disp.new")))
                .isInstanceOf(AccessDeniedException.class);
    }
}
