package com.karavany.security;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.AppUser;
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
    private final AuditEventRepository auditEventRepository;

    public AuthService(AppUserRepository userRepository,
                       PasswordHasher passwordHasher,
                       AuditEventRepository auditEventRepository) {
        this.userRepository = userRepository;
        this.passwordHasher = passwordHasher;
        this.auditEventRepository = auditEventRepository;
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
            auditEventRepository.save(AuditEvent.loginFailed(normalizedLogin, "UNKNOWN_LOGIN"));
            throw new UnauthenticatedException(INVALID_CREDENTIALS);
        }

        if (!passwordHasher.matches(password, user.getPasswordHash())) {
            auditEventRepository.save(AuditEvent.loginFailed(normalizedLogin, "BAD_PASSWORD"));
            throw new UnauthenticatedException(INVALID_CREDENTIALS);
        }

        if (!user.isActive()) {
            auditEventRepository.save(AuditEvent.loginFailed(normalizedLogin, "INACTIVE"));
            throw new AccessDeniedException("Учётная запись деактивирована");
        }

        if (user.getOrganization() != null) {
            SubscriptionStatus subscription = user.getOrganization().subscriptionStatusOn(LocalDate.now());
            if (!subscription.grantsAccess()) {
                auditEventRepository.save(AuditEvent.loginFailed(normalizedLogin, "SUBSCRIPTION_" + subscription));
                throw new AccessDeniedException("Подписка организации: " + subscription.label().toLowerCase()
                        + ". Обратитесь к администратору платформы");
            }
        }

        user.markLoggedIn();
        userRepository.save(user);

        UserPrincipal principal = UserPrincipal.of(user);
        auditEventRepository.save(AuditEvent.loginSucceeded(principal));
        return principal;
    }

    /** Выход: фиксируется в аудите, сессию закрывает веб-слой. */
    public void logout(UserPrincipal principal) {
        if (principal != null) {
            auditEventRepository.save(AuditEvent.loggedOut(principal));
        }
    }
}
