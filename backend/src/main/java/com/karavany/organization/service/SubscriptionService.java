package com.karavany.organization.service;

import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.SubscriptionStatus;
import com.karavany.organization.domain.SubscriptionTier;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.security.UserPrincipal;
import com.karavany.organization.domain.Role;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Управление подписками организаций, UC-34 (FR-25).
 *
 * <p>Доступ организации есть только при активной подписке; данные при блокировке и истечении не
 * удаляются. Подписка без срока бессрочна — так работают организации, созданные до появления UC-34.
 */
@Service
public class SubscriptionService {

    public enum Action { ACTIVATE, RENEW, CHANGE_TIER, BLOCK }

    public record SubscriptionCommand(String action, String tier, LocalDate periodEnd) {
    }

    private final OrganizationRepository organizations;
    private final AuditEventRepository audit;

    public SubscriptionService(OrganizationRepository organizations, AuditEventRepository audit) {
        this.organizations = organizations;
        this.audit = audit;
    }

    /** Ручное действие суперпользователя (основной поток UC-34). */
    @Transactional
    public Organization apply(UserPrincipal actor, UUID organizationId, SubscriptionCommand command) {
        actor.requireRole(Role.SUPERUSER);
        return apply(actor, organizationId, command, LocalDate.now());
    }

    /** То же действие на явно заданную дату — так срок проверяется без обращения к часам. */
    public Organization apply(UserPrincipal actor, UUID organizationId, SubscriptionCommand command,
                              LocalDate today) {
        Organization organization = organizations.findById(organizationId)
                .orElseThrow(() -> new NoSuchElementException("Организация не найдена"));
        Action action = parseAction(command.action());

        SubscriptionStatus beforeStatus = organization.subscriptionStatusOn(today);
        LocalDate beforeEnd = organization.getSubscriptionPeriodEnd();
        String beforeTier = organization.getSubscriptionTier();

        switch (action) {
            case ACTIVATE -> activate(organization, command, beforeStatus, today);
            case RENEW -> renew(organization, command, beforeStatus, beforeEnd, today);
            case CHANGE_TIER -> changeTier(organization, command);
            case BLOCK -> block(organization, beforeStatus);
        }
        organizations.save(organization);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("organizationName", organization.getName());
        details.put("statusFrom", beforeStatus.name());
        details.put("statusTo", organization.subscriptionStatusOn(today).name());
        details.put("tierFrom", beforeTier);
        details.put("tierTo", organization.getSubscriptionTier());
        details.put("periodEndFrom", beforeEnd == null ? null : beforeEnd.toString());
        details.put("periodEndTo", organization.getSubscriptionPeriodEnd() == null
                ? null : organization.getSubscriptionPeriodEnd().toString());
        audit.save(AuditEvent.subscriptionChanged("SUBSCRIPTION_" + action.name(),
                actor.role().name(), actor.userId(), organizationId, details));
        return organization;
    }

    private void activate(Organization organization, SubscriptionCommand command,
                          SubscriptionStatus status, LocalDate today) {
        if (status == SubscriptionStatus.ACTIVE) {
            throw new IllegalArgumentException("Подписка уже активна — для продления выберите «Продлить»");
        }
        LocalDate end = requireFutureEnd(command.periodEnd(), today);
        if (command.tier() != null && !command.tier().isBlank()) {
            organization.changeTier(SubscriptionTier.of(command.tier()));
        }
        organization.applySubscription(SubscriptionStatus.ACTIVE, end);
    }

    private void renew(Organization organization, SubscriptionCommand command, SubscriptionStatus status,
                       LocalDate currentEnd, LocalDate today) {
        if (status == SubscriptionStatus.BLOCKED) {
            throw new IllegalArgumentException("Подписка заблокирована — сначала активируйте её");
        }
        LocalDate end = requireFutureEnd(command.periodEnd(), today);
        if (currentEnd != null && !end.isAfter(currentEnd)) {
            throw new IllegalArgumentException("Новый срок должен быть позже текущего: " + currentEnd);
        }
        organization.applySubscription(SubscriptionStatus.ACTIVE, end);
    }

    private void changeTier(Organization organization, SubscriptionCommand command) {
        SubscriptionTier tier = SubscriptionTier.of(command.tier());
        if (tier.name().equals(organization.getSubscriptionTier())) {
            throw new IllegalArgumentException("У организации уже выбран уровень " + tier.name());
        }
        organization.changeTier(tier);
    }

    private void block(Organization organization, SubscriptionStatus status) {
        if (status == SubscriptionStatus.BLOCKED) {
            throw new IllegalArgumentException("Подписка уже заблокирована");
        }
        organization.applySubscription(SubscriptionStatus.BLOCKED, organization.getSubscriptionPeriodEnd());
    }

    /**
     * Альт. поток 1б: подписки с вышедшим сроком переводятся в «Истекла», событие пишется в аудит.
     * Данные организации не затрагиваются.
     *
     * @return сколько подписок переведено
     */
    @Scheduled(cron = "${karavany.subscription.expiry-cron:0 5 0 * * *}")
    @Transactional
    public int expireDue() {
        return expireDue(LocalDate.now());
    }

    public int expireDue(LocalDate today) {
        List<Organization> due = organizations.findAllBySubscriptionStatusAndSubscriptionPeriodEndBefore(
                SubscriptionStatus.ACTIVE.name(), today);
        for (Organization organization : due) {
            LocalDate end = organization.getSubscriptionPeriodEnd();
            organization.applySubscription(SubscriptionStatus.EXPIRED, end);
            organizations.save(organization);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("organizationName", organization.getName());
            details.put("periodEnd", end.toString());
            audit.save(AuditEvent.subscriptionChanged("SUBSCRIPTION_EXPIRED", "SYSTEM", null,
                    organization.getId(), details));
        }
        return due.size();
    }

    private static Action parseAction(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Выберите действие с подпиской");
        }
        try {
            return Action.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Неизвестное действие с подпиской: " + value);
        }
    }

    private static LocalDate requireFutureEnd(LocalDate end, LocalDate today) {
        if (end == null) {
            throw new IllegalArgumentException("Укажите срок действия подписки");
        }
        if (end.isBefore(today)) {
            throw new IllegalArgumentException("Срок подписки не может быть в прошлом");
        }
        return end;
    }
}
