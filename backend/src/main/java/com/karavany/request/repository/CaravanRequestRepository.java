package com.karavany.request.repository;

import com.karavany.request.domain.CaravanRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CaravanRequestRepository extends JpaRepository<CaravanRequest, UUID> {

    List<CaravanRequest> findAllByOrderByCreatedAtDesc();

    List<CaravanRequest> findByOrganization_IdOrderByCreatedAtDesc(UUID organizationId);

    Optional<CaravanRequest> findByIdAndOrganization_Id(UUID id, UUID organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CaravanRequest r where r.id = :id and r.organization.id = :organizationId")
    Optional<CaravanRequest> lockForUpdate(UUID id, UUID organizationId);
}
