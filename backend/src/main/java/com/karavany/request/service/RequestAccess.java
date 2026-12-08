package com.karavany.request.service;

import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.repository.CaravanRequestRepository;
import com.karavany.security.UserPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Service
public class RequestAccess {

    private final CaravanRequestRepository requests;

    public RequestAccess(CaravanRequestRepository requests) {
        this.requests = requests;
    }

    public CaravanRequest read(UUID id, UserPrincipal actor, UUID organizationId) {
        return requests.findByIdAndOrganization_Id(id, actor.resolveOrganization(organizationId))
                .orElseThrow(RequestAccess::notFound);
    }

    public CaravanRequest lock(UUID id, UserPrincipal actor, UUID organizationId) {
        return requests.lockForUpdate(id, actor.resolveOrganization(organizationId))
                .orElseThrow(RequestAccess::notFound);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Рейс не найден");
    }
}
