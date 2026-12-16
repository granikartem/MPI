package com.karavany.security;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Role;

import java.io.Serializable;
import java.util.UUID;

/**
 * Контекст аутентифицированного пользователя (UC-25).
 *
 * <p>{@code organizationId} — та самая изоляция организаций из FR-24: все прецеденты берут
 * организацию отсюда, а не из параметра запроса. У суперпользователя её нет.
 *
 * <p>Хранится в HTTP-сессии, поэтому сериализуем (SpotBugs/FindSecBugs: J2EE_STORE_OF_NON_SERIALIZABLE_OBJECT_INTO_SESSION).
 */
public record UserPrincipal(UUID userId, String login, String fullName, Role role,
                            UUID organizationId, boolean mustChangePassword) implements Serializable {

    private static final long serialVersionUID = 1L;

    public static UserPrincipal of(AppUser user) {
        return new UserPrincipal(
                user.getId(),
                user.getLogin(),
                user.getFullName(),
                Role.of(user.getRole()),
                user.getOrganization() == null ? null : user.getOrganization().getId(),
                user.isMustChangePassword());
    }

    public boolean isSuperuser() {
        return role == Role.SUPERUSER;
    }

    public boolean hasRole(Role... allowed) {
        for (Role candidate : allowed) {
            if (role == candidate) {
                return true;
            }
        }
        return false;
    }

    public void requireRole(Role... allowed) {
        if (!hasRole(allowed)) {
            throw new AccessDeniedException("Действие недоступно для роли «" + role.label() + "»");
        }
    }

    /**
     * Организация, в контексте которой выполняется операция.
     *
     * <p>Суперпользователь работает в выбранной организации (FR-25), остальные — только в своей;
     * попытка указать чужую отклоняется (FR-24).
     */
    public UUID resolveOrganization(UUID requested) {
        if (isSuperuser()) {
            if (requested == null) {
                throw new IllegalArgumentException("Суперпользователь должен указать организацию");
            }
            return requested;
        }
        if (organizationId == null) {
            throw new AccessDeniedException("У учётной записи нет организации");
        }
        if (requested != null && !requested.equals(organizationId)) {
            throw new AccessDeniedException("Нет доступа к данным чужой организации");
        }
        return organizationId;
    }
}
