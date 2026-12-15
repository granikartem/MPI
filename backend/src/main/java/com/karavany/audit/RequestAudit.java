package com.karavany.audit;

import com.karavany.request.domain.CaravanRequest;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class RequestAudit {

    private final AuditLog events;

    public RequestAudit(AuditLog events) {
        this.events = events;
    }

    public void record(String type, CaravanRequest request, UserPrincipal actor, Map<String, Object> details) {
        Map<String, Object> payload = new LinkedHashMap<>(details);
        payload.put("requestId", request.getId());
        payload.put("actorName", actor.fullName());
        events.record(new AuditEvent(type, actor.role().name(), request.getOrganization().getId(),
                actor.userId(), payload, Instant.now()));
    }
}
