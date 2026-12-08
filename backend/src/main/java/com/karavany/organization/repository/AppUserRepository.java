package com.karavany.organization.repository;

import com.karavany.organization.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {

    Optional<AppUser> findByLoginIgnoreCase(String login);

    int countByOrganization_Id(UUID organizationId);

    List<AppUser> findAllByOrganization_IdOrderByFullNameAsc(UUID organizationId);

    /** UC-33: назначен ли организации хотя бы один диспетчер (активный или нет). */
    boolean existsByOrganization_IdAndRole(UUID organizationId, String role);

    /** FR-31: сколько в организации активных пользователей с данной ролью. */
    int countByOrganization_IdAndRoleAndActiveTrue(UUID organizationId, String role);
}
