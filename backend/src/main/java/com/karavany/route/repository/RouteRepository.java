package com.karavany.route.repository;

import com.karavany.route.domain.Route;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RouteRepository extends JpaRepository<Route, UUID> {

    List<Route> findByTemplateTrue();

    Optional<Route> findByIdAndTemplateTrue(UUID id);

    @Query(value = "select nextval('route_code_seq')", nativeQuery = true)
    long nextCodeNumber();
}
