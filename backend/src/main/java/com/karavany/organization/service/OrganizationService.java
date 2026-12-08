package com.karavany.organization.service;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.domain.SubscriptionTier;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.security.PasswordHasher;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/** Организации (UC-32) и назначение первого диспетчера (UC-33); всё — только для суперпользователя. */
@Service
public class OrganizationService {

    private final OrganizationRepository organizationRepository;
    private final AppUserRepository userRepository;
    private final AuditEventRepository auditEventRepository;
    private final PasswordHasher passwordHasher;

    public OrganizationService(OrganizationRepository organizationRepository,
                               AppUserRepository userRepository,
                               AuditEventRepository auditEventRepository,
                               PasswordHasher passwordHasher) {
        this.organizationRepository = organizationRepository;
        this.userRepository = userRepository;
        this.auditEventRepository = auditEventRepository;
        this.passwordHasher = passwordHasher;
    }

    public record CreateOrganizationCommand(String name, String subscriptionTier,
                                            String legalAddress, String primaryContact,
                                            String contactChannel, String region,
                                            FirstDispatcherCommand firstDispatcher) {
    }

    public record FirstDispatcherCommand(String fullName, String login,
                                         String initialPassword, String contactChannel) {
    }

    /** {@code hasDispatcher} подсказывает интерфейсу, что организации можно назначить первого диспетчера (UC-33). */
    public record OrganizationProvisioning(Organization organization,
                                           AppUser firstDispatcher,
                                           int userCount,
                                           boolean hasDispatcher) {
    }

    @Transactional(readOnly = true)
    public List<OrganizationProvisioning> findAll() {
        return organizationRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(o -> new OrganizationProvisioning(o, null,
                        userRepository.countByOrganization_Id(o.getId()),
                        userRepository.existsByOrganization_IdAndRole(o.getId(), Role.DISPATCHER.name())))
                .toList();
    }

    @Transactional
    public OrganizationProvisioning create(CreateOrganizationCommand command) {
        String name = required(command.name(), "Название организации обязательно");
        String tier = SubscriptionTier.of(command.subscriptionTier()).name();
        if (organizationRepository.findByNameIgnoreCase(name).isPresent()) {
            throw new IllegalArgumentException("Организация с таким названием уже существует");
        }

        FirstDispatcherCommand dispatcherCommand = command.firstDispatcher();
        if (dispatcherCommand != null) {
            validateDispatcher(dispatcherCommand);
        }

        Organization organization = organizationRepository.save(new Organization(
                generateTenantKey(), name, tier,
                clean(command.legalAddress()), clean(command.primaryContact()),
                clean(command.contactChannel()), clean(command.region())
        ));

        AppUser dispatcher = null;
        if (dispatcherCommand != null) {
            dispatcher = createDispatcher(organization, dispatcherCommand);
        }

        auditEventRepository.save(AuditEvent.organizationCreated(
                organization.getId(),
                dispatcher == null ? null : dispatcher.getId(),
                organization.getName(),
                organization.getSubscriptionTier(),
                dispatcher == null ? null : dispatcher.getLogin()
        ));

        return new OrganizationProvisioning(organization, dispatcher, dispatcher == null ? 0 : 1,
                dispatcher != null);
    }

    /**
     * UC-33: первый диспетчер организации, созданной без пользователей.
     *
     * @throws IllegalArgumentException диспетчер уже назначен (альт. 4б), логин занят или данные неверны (4а)
     */
    @Transactional
    public OrganizationProvisioning assignFirstDispatcher(UserPrincipal actor, UUID organizationId,
                                                          FirstDispatcherCommand command) {
        actor.requireRole(Role.SUPERUSER);
        Organization organization = organizationRepository.findById(organizationId)
                .orElseThrow(() -> new NoSuchElementException("Организация не найдена"));
        if (userRepository.existsByOrganization_IdAndRole(organizationId, Role.DISPATCHER.name())) {
            throw new IllegalArgumentException("Первый диспетчер уже назначен");
        }
        validateDispatcher(command);

        AppUser dispatcher = createDispatcher(organization, command);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("organizationName", organization.getName());
        details.put("login", dispatcher.getLogin());
        auditEventRepository.save(AuditEvent.userManagement("FIRST_DISPATCHER_ASSIGNED", actor,
                organizationId, dispatcher.getId(), details));

        return new OrganizationProvisioning(organization, dispatcher,
                userRepository.countByOrganization_Id(organizationId), true);
    }

    private void validateDispatcher(FirstDispatcherCommand dispatcher) {
        CredentialPolicy.requireFullName(dispatcher.fullName());
        String login = CredentialPolicy.requireLogin(dispatcher.login());
        CredentialPolicy.requirePassword(dispatcher.initialPassword(), login);
        if (userRepository.findByLoginIgnoreCase(login).isPresent()) {
            throw new IllegalArgumentException("Пользователь с таким логином уже существует");
        }
    }

    private AppUser createDispatcher(Organization organization, FirstDispatcherCommand command) {
        String login = CredentialPolicy.requireLogin(command.login());
        AppUser dispatcher = new AppUser(
                organization,
                CredentialPolicy.requireFullName(command.fullName()),
                login,
                passwordHasher.hash(command.initialPassword()),
                Role.DISPATCHER.name(),
                clean(command.contactChannel()));
        dispatcher.requirePasswordChange();
        return userRepository.save(dispatcher);
    }

    private String generateTenantKey() {
        return "tnt_" + UUID.randomUUID().toString().substring(0, 8);
    }

    private String required(String value, String message) {
        String cleaned = clean(value);
        if (cleaned == null) {
            throw new IllegalArgumentException(message);
        }
        return cleaned;
    }

    private String clean(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
