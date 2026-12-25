package com.karavany.security;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditLog;
import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.repository.AppUserRepository;
import com.karavany.organization.domain.SubscriptionStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * Аутентификация пользователя (UC-25).
 *
 * <p>Саморегистрации нет: учётные записи заводят UC-26 и UC-33 (FR-27), поэтому здесь только
 * вход и выход. Сообщение об ошибке одинаково для неизвестного логина и неверного пароля —
 * чтобы по ответу нельзя было перебирать существующие логины.
 */
@Service
public class AuthService {

    private static final String INVALID_CREDENTIALS = "Неверный логин или пароль";

    private final AppUserRepository userRepository;
    private final PasswordHasher passwordHasher;
    private final AuditLog auditLog;

    public AuthService(AppUserRepository userRepository,
                       PasswordHasher passwordHasher,
                       AuditLog auditLog) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.auditLog = auditLog;
    }

    /**
     * Основной поток UC-25: проверка логина, пароля и активности учётной записи.
     *
     * @throws UnauthenticatedException логин неизвестен или пароль неверен (альт. поток 3а)
     * @throws AccessDeniedException    учётная запись деактивирована (альт. поток 3б, FR-30)
     *                                  или подписка организации не даёт доступа (UC-34)
     */
    @Transactional
    public UserPrincipal login(String login, String password) {
        String normalizedLogin = login == null ? "" : login.trim();
        if (normalizedLogin.isEmpty() || password == null || password.isEmpty()) {
            throw new UnauthenticatedException(INVALID_CREDENTIALS);
        }

        AppUser user = userRepository.findByLoginIgnoreCase(normalizedLogin).orElse(null);
        if (user == null) {
            auditLog.recordRejectedAttempt(AuditEvent.loginFailed(normalizedLogin, "UNKNOWN_LOGIN"));
            throw new UnauthenticatedException(INVALID_CREDENTIALS);
        }

        if (!passwordHasher.matches(password, user.getPasswordHash())) {
            auditLog.recordRejectedAttempt(AuditEvent.loginFailed(normalizedLogin, "BAD_PASSWORD"));
            throw new UnauthenticatedException(INVALID_CREDENTIALS);
        }

        if (!user.isActive()) {
            auditLog.recordRejectedAttempt(AuditEvent.loginFailed(normalizedLogin, "INACTIVE"));
            throw new AccessDeniedException("Учётная запись деактивирована");
        }

        if (user.getOrganization() != null) {
            SubscriptionStatus subscription = user.getOrganization().subscriptionStatusOn(LocalDate.now());
            if (!subscription.grantsAccess()) {
                auditLog.recordRejectedAttempt(AuditEvent.loginFailed(normalizedLogin, "SUBSCRIPTION_" + subscription));
                throw new AccessDeniedException("Подписка организации: " + subscription.label().toLowerCase()
                        + ". Обратитесь к администратору платформы");
            }
        }

        user.markLoggedIn();
        userRepository.save(user);

        UserPrincipal principal = UserPrincipal.of(user);
        auditLog.record(AuditEvent.loginSucceeded(principal));
        return principal;
    }

    /**
     * Название организации пользователя для шапки терминала (диспетчеру и другим ролям
     * список /api/organizations недоступен — он только для суперпользователя, FR-25).
     * У суперпользователя организации нет — null.
     */
    @Transactional(readOnly = true)
    String organizationName(UserPrincipal principal) {
        if (principal.organizationId() == null) {
            return null;
        }
        return userRepository.findById(principal.userId())
                .map(AppUser::getOrganization)
                .map(Organization::getName)
                .orElse(null);
    }

    /** Выход: фиксируется в аудите, сессию закрывает веб-слой. */
    public void logout(UserPrincipal principal) {
        if (principal != null) {
            auditLog.record(AuditEvent.loggedOut(principal));
        }
    }
}
