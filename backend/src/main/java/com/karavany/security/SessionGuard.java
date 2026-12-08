package com.karavany.security;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.SubscriptionStatus;
import com.karavany.organization.repository.AppUserRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

/**
 * Перепроверка сессии на каждом запросе: деактивация (UC-28, FR-30), смена роли (UC-27) и
 * состояние подписки организации (UC-34) должны действовать сразу, а не после повторного входа.
 */
@Component
public class SessionGuard {

    private final AppUserRepository users;

    public SessionGuard(AppUserRepository users) {
        this.users = users;
    }

    /**
     * Актуальный контекст пользователя.
     *
     * @throws UnauthenticatedException учётная запись удалена или деактивирована
     * @throws AccessDeniedException    подписка организации не даёт доступа
     */
    @Transactional(readOnly = true)
    public UserPrincipal revalidate(UserPrincipal stale) {
        return revalidate(stale, LocalDate.now());
    }

    UserPrincipal revalidate(UserPrincipal stale, LocalDate today) {
        AppUser user = users.findById(stale.userId())
                .orElseThrow(() -> new UnauthenticatedException("Требуется вход в систему"));
        if (!user.isActive()) {
            throw new UnauthenticatedException("Учётная запись деактивирована");
        }
        Organization organization = user.getOrganization();
        if (organization != null) {
            SubscriptionStatus status = organization.subscriptionStatusOn(today);
            if (!status.grantsAccess()) {
                throw new AccessDeniedException("Подписка организации: " + status.label().toLowerCase()
                        + ". Обратитесь к администратору платформы");
            }
        }
        return UserPrincipal.of(user);
    }
}
