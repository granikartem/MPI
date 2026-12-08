package com.karavany.organization.service;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.PasswordHasher;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Управление учётными записями организации: UC-26…UC-31 (FR-28…FR-35).
 *
 * <p>Все операции выполняются в организации, которую определяет {@link UserPrincipal#resolveOrganization}:
 * диспетчер — в своей, суперпользователь — в выбранной (FR-24, FR-25). Каждое изменение пишется в
 * аудит без паролей и их хэшей (FR-35).
 */
@Service
public class UserService {

    /** Верхняя граница ставки — защита от опечатки, не бизнес-лимит. */
    static final int MAX_RATE_CAPS = 1_000_000;

    private static final Role[] ADMINS = {Role.DISPATCHER, Role.SUPERUSER};

    private final AppUserRepository users;
    private final OrganizationRepository organizations;
    private final PasswordHasher passwordHasher;
    private final AuditEventRepository audit;

    public UserService(AppUserRepository users, OrganizationRepository organizations,
                       PasswordHasher passwordHasher, AuditEventRepository audit) {
        this.users = users;
        this.organizations = organizations;
        this.passwordHasher = passwordHasher;
        this.audit = audit;
    }

    public record CreateUserCommand(String fullName, String role, String login,
                                    String initialPassword, String contactChannel) {
    }

    public record OwnCredentialsCommand(String currentPassword, String newLogin, String newPassword) {
    }

    public record ResetCredentialsCommand(String newLogin, String newPassword) {
    }

    /** UC-26, шаг 6 / UC-27, шаг 1: пользователи организации. */
    @Transactional(readOnly = true)
    public List<AppUser> list(UserPrincipal actor, UUID requestedOrganizationId) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        return users.findAllByOrganization_IdOrderByFullNameAsc(organizationId);
    }

    /** UC-26: создать активную учётную запись в организации инициатора. */
    @Transactional
    public AppUser create(UserPrincipal actor, UUID requestedOrganizationId, CreateUserCommand command) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);

        String fullName = CredentialPolicy.requireFullName(command.fullName());
        Role role = Role.of(command.role());
        if (role == Role.SUPERUSER) {
            // Альт. 3б: суперпользователя организация создать не может — он не принадлежит ни одной.
            throw new AccessDeniedException("Роль «" + role.label() + "» вне полномочий создающего");
        }
        String login = CredentialPolicy.requireLogin(command.login());
        String password = CredentialPolicy.requirePassword(command.initialPassword(), login);
        requireLoginFree(login, null);

        Organization organization = organizations.findById(organizationId)
                .orElseThrow(() -> new NoSuchElementException("Организация не найдена"));
        AppUser user = new AppUser(organization, fullName, login, passwordHasher.hash(password),
                role.name(), clean(command.contactChannel()));
        user.requirePasswordChange();
        AppUser saved = users.save(user);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("login", login);
        details.put("role", role.name());
        details.put("fullName", fullName);
        record(actor, "USER_CREATED", organizationId, saved.getId(), details);
        return saved;
    }

    /** UC-27: сменить роль пользователя своей организации. */
    @Transactional
    public AppUser changeRole(UserPrincipal actor, UUID requestedOrganizationId, UUID userId, String newRoleName) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        AppUser user = target(organizationId, userId);

        Role newRole = Role.of(newRoleName);
        if (newRole == Role.SUPERUSER) {
            throw new AccessDeniedException("Роль «" + newRole.label() + "» вне полномочий диспетчера");
        }
        Role oldRole = Role.of(user.getRole());
        if (oldRole == newRole) {
            throw new IllegalArgumentException("У пользователя уже роль «" + newRole.label() + "»");
        }
        if (oldRole == Role.DISPATCHER && user.isActive()) {
            requireAnotherActiveDispatcher(organizationId, "лишить организацию последнего активного диспетчера");
        }

        user.changeRole(newRole);
        users.save(user);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", oldRole.name());
        details.put("to", newRole.name());
        record(actor, "USER_ROLE_CHANGED", organizationId, user.getId(), details);
        return user;
    }

    /** UC-28: деактивировать учётную запись; последнего диспетчера отключить нельзя (FR-31). */
    @Transactional
    public AppUser deactivate(UserPrincipal actor, UUID requestedOrganizationId, UUID userId) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        AppUser user = target(organizationId, userId);

        if (!user.isActive()) {
            throw new IllegalArgumentException("Учётная запись уже деактивирована");
        }
        if (Role.of(user.getRole()) == Role.DISPATCHER) {
            requireAnotherActiveDispatcher(organizationId, "деактивировать последнего активного диспетчера");
        }

        user.deactivate();
        users.save(user);
        record(actor, "USER_DEACTIVATED", organizationId, user.getId(), Map.of("login", user.getLogin()));
        return user;
    }

    /** Восстановление доступа ранее деактивированному пользователю (обратная операция UC-28). */
    @Transactional
    public AppUser activate(UserPrincipal actor, UUID requestedOrganizationId, UUID userId) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        AppUser user = target(organizationId, userId);

        if (user.isActive()) {
            throw new IllegalArgumentException("Учётная запись уже активна");
        }
        user.activate();
        users.save(user);
        record(actor, "USER_ACTIVATED", organizationId, user.getId(), Map.of("login", user.getLogin()));
        return user;
    }

    /** UC-29: изменить собственные логин и/или пароль; роль и организация не затрагиваются. */
    @Transactional
    public AppUser updateOwnCredentials(UserPrincipal actor, OwnCredentialsCommand command) {
        AppUser user = users.findById(actor.userId())
                .orElseThrow(() -> new NoSuchElementException("Пользователь не найден"));

        if (!passwordHasher.matches(command.currentPassword() == null ? "" : command.currentPassword(),
                user.getPasswordHash())) {
            throw new IllegalArgumentException("Текущий пароль указан неверно");
        }
        boolean loginGiven = command.newLogin() != null && !command.newLogin().isBlank();
        boolean passwordGiven = command.newPassword() != null && !command.newPassword().isEmpty();
        if (!loginGiven && !passwordGiven) {
            throw new IllegalArgumentException("Укажите новый логин или новый пароль");
        }

        String newLogin = loginGiven ? CredentialPolicy.requireLogin(command.newLogin()) : null;
        if (newLogin != null && newLogin.equalsIgnoreCase(user.getLogin())) {
            newLogin = null;
            if (!passwordGiven) {
                throw new IllegalArgumentException("Новый логин совпадает с текущим");
            }
        }
        String effectiveLogin = newLogin != null ? newLogin : user.getLogin();
        String newHash = passwordGiven
                ? passwordHasher.hash(CredentialPolicy.requirePassword(command.newPassword(), effectiveLogin))
                : null;
        if (newLogin != null) {
            requireLoginFree(newLogin, user.getId());
        }

        user.changeCredentials(newLogin, newHash);
        users.save(user);

        List<String> changed = new ArrayList<>();
        if (newLogin != null) {
            changed.add("login");
        }
        if (newHash != null) {
            changed.add("password");
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("changed", changed);
        UUID organizationId = user.getOrganization() == null ? null : user.getOrganization().getId();
        record(actor, "USER_CREDENTIALS_CHANGED", organizationId, user.getId(), details);
        return user;
    }

    /** UC-30: сбросить учётные данные пользователя; он обязан сменить пароль при следующем входе. */
    @Transactional
    public AppUser resetCredentials(UserPrincipal actor, UUID requestedOrganizationId, UUID userId,
                                    ResetCredentialsCommand command) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        AppUser user = target(organizationId, userId);

        boolean loginGiven = command.newLogin() != null && !command.newLogin().isBlank();
        String newLogin = loginGiven ? CredentialPolicy.requireLogin(command.newLogin()) : null;
        if (newLogin != null && newLogin.equalsIgnoreCase(user.getLogin())) {
            newLogin = null;
        }
        String effectiveLogin = newLogin != null ? newLogin : user.getLogin();
        String hash = passwordHasher.hash(CredentialPolicy.requirePassword(command.newPassword(), effectiveLogin));
        if (newLogin != null) {
            requireLoginFree(newLogin, user.getId());
        }

        user.resetCredentials(newLogin, hash);
        users.save(user);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("loginChanged", newLogin != null);
        details.put("targetLogin", user.getLogin());
        record(actor, "USER_CREDENTIALS_RESET", organizationId, user.getId(), details);
        return user;
    }

    /** UC-31: назначить или изменить ставку (крышек за сутки рейса). */
    @Transactional
    public AppUser setRate(UserPrincipal actor, UUID requestedOrganizationId, UUID userId, Integer rateCaps) {
        actor.requireRole(ADMINS);
        UUID organizationId = actor.resolveOrganization(requestedOrganizationId);
        AppUser user = target(organizationId, userId);

        if (rateCaps == null) {
            throw new IllegalArgumentException("Укажите ставку в крышках");
        }
        if (rateCaps < 0) {
            throw new IllegalArgumentException("Ставка не может быть отрицательной");
        }
        if (rateCaps > MAX_RATE_CAPS) {
            throw new IllegalArgumentException("Ставка не может превышать " + MAX_RATE_CAPS + " крышек");
        }

        Integer previous = user.getRateCaps();
        user.assignRate(rateCaps);
        users.save(user);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", previous);
        details.put("to", rateCaps);
        record(actor, "USER_RATE_CHANGED", organizationId, user.getId(), details);
        return user;
    }

    private AppUser target(UUID organizationId, UUID userId) {
        AppUser user = users.findById(userId)
                .orElseThrow(() -> new NoSuchElementException("Пользователь не найден"));
        if (user.getOrganization() == null || !organizationId.equals(user.getOrganization().getId())) {
            throw new AccessDeniedException("Нет доступа к пользователю другой организации");
        }
        return user;
    }

    /** FR-31: в организации должен остаться хотя бы один другой активный диспетчер. */
    private void requireAnotherActiveDispatcher(UUID organizationId, String action) {
        if (users.countByOrganization_IdAndRoleAndActiveTrue(organizationId, Role.DISPATCHER.name()) <= 1) {
            throw new IllegalArgumentException("Нельзя " + action);
        }
    }

    private void requireLoginFree(String login, UUID ownerId) {
        users.findByLoginIgnoreCase(login)
                .filter(existing -> ownerId == null || !ownerId.equals(existing.getId()))
                .ifPresent(existing -> {
                    throw new IllegalArgumentException("Пользователь с таким логином уже существует");
                });
    }

    private void record(UserPrincipal actor, String type, UUID organizationId, UUID targetId,
                        Map<String, Object> details) {
        audit.save(AuditEvent.userManagement(type, actor, organizationId, targetId, details));
    }

    private String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
