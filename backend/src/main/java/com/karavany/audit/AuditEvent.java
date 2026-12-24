package com.karavany.audit;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Audit event stream for platform and tenant operations. */
@Document("audit_event")
public class AuditEvent {

    @Id
    private String id;
    private String type;
    private String actor;
    private UUID organizationId;
    private UUID userId;
    private Map<String, Object> details;
    private Instant occurredAt;

    public AuditEvent() {
    }

    public AuditEvent(String type, String actor, UUID organizationId, UUID userId,
                      Map<String, Object> details, Instant occurredAt) {
        this.type = type;
        this.actor = actor;
        this.organizationId = organizationId;
        this.userId = userId;
        this.details = details;
        this.occurredAt = occurredAt;
    }

    public static AuditEvent organizationCreated(UUID organizationId, UUID dispatcherId,
                                                  String organizationName, String subscriptionTier,
                                                  String dispatcherLogin) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("organizationName", organizationName);
        details.put("subscriptionTier", subscriptionTier);
        details.put("firstDispatcher", dispatcherLogin == null ? "SKIPPED" : dispatcherLogin);
        return new AuditEvent("ORGANIZATION_CREATED", "SUPERUSER", organizationId,
                dispatcherId, details, Instant.now());
    }

    public static AuditEvent requestStatusChanged(UUID organizationId, UUID requestId,
                                                  String fromStatus, String toStatus,
                                                  String actorRole, String actorName, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("requestId", requestId);
        details.put("from", fromStatus);
        details.put("to", toStatus);
        details.put("actorName", actorName == null ? "—" : actorName);
        details.put("reason", reason == null ? "—" : reason);
        return new AuditEvent("REQUEST_STATUS_CHANGED", actorRole, organizationId,
                null, details, Instant.now());
    }

    /** UC-25: успешный вход. */
    public static AuditEvent loginSucceeded(com.karavany.security.UserPrincipal principal) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("login", principal.login());
        details.put("role", principal.role().name());
        return new AuditEvent("LOGIN_SUCCEEDED", principal.role().name(),
                principal.organizationId(), principal.userId(), details, Instant.now());
    }

    /** UC-25, альт. потоки 3a/3б: неудачная попытка входа. */
    public static AuditEvent loginFailed(String login, String reason) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("login", login);
        details.put("reason", reason);
        return new AuditEvent("LOGIN_FAILED", "ANONYMOUS", null, null, details, Instant.now());
    }

    /** UC-25: выход из системы. */
    public static AuditEvent loggedOut(com.karavany.security.UserPrincipal principal) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("login", principal.login());
        return new AuditEvent("LOGGED_OUT", principal.role().name(),
                principal.organizationId(), principal.userId(), details, Instant.now());
    }

    /**
     * FR-35: операция управления пользователями — кто, когда и что изменил.
     * Пароли и их хэши в {@code details} не попадают.
     */
    public static AuditEvent userManagement(String type, com.karavany.security.UserPrincipal actor,
                                            UUID organizationId, UUID targetUserId,
                                            Map<String, Object> details) {
        Map<String, Object> payload = new LinkedHashMap<>(details);
        payload.put("actorLogin", actor.login());
        payload.put("actorName", actor.fullName());
        return new AuditEvent(type, actor.role().name(), organizationId, targetUserId,
                payload, Instant.now());
    }

    /** UC-34: изменение подписки, в том числе автоматическое истечение (актор — SYSTEM). */
    public static AuditEvent subscriptionChanged(String type, String actorRole, UUID actorId,
                                                 UUID organizationId, Map<String, Object> details) {
        return new AuditEvent(type, actorRole, organizationId, actorId,
                new LinkedHashMap<>(details), Instant.now());
    }

    public String getId() {
        return id;
    }

    void assignId() {
        if (id == null) {
            id = new org.bson.types.ObjectId().toHexString();
        }
    }

    public String getType() {
        return type;
    }

    public String getActor() {
        return actor;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getUserId() {
        return userId;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }
}
