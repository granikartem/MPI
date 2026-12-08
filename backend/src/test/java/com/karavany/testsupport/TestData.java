package com.karavany.testsupport;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.security.UserPrincipal;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.UUID;

/** Фабрики сущностей для модульных тестов: идентификаторы задаются явно, база не нужна. */
public final class TestData {

    private TestData() {
    }

    public static Organization organization(UUID id, String name) {
        Organization organization = new Organization("tnt_" + name.hashCode(), name, "STANDARD",
                null, null, null, null);
        ReflectionTestUtils.setField(organization, "id", id);
        return organization;
    }

    public static AppUser user(UUID id, Organization organization, Role role, String login) {
        AppUser user = new AppUser(organization, "Имя " + login, login, "hash", role.name(), null);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    public static UserPrincipal principal(Role role, UUID organizationId) {
        return new UserPrincipal(UUID.randomUUID(), role.name().toLowerCase(), "Тест " + role.label(),
                role, organizationId, false);
    }
}
