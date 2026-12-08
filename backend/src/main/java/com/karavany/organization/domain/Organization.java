package com.karavany.organization.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "organization")
public class Organization {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_key")
    private String tenantKey;

    private String name;

    @Column(name = "subscription_tier")
    private String subscriptionTier;

    @Column(name = "legal_address")
    private String legalAddress;

    @Column(name = "primary_contact")
    private String primaryContact;

    @Column(name = "contact_channel")
    private String contactChannel;

    private String region;
    private String status = "ACTIVE";

    @Column(name = "subscription_status")
    private String subscriptionStatus = SubscriptionStatus.ACTIVE.name();

    @Column(name = "subscription_period_end")
    private LocalDate subscriptionPeriodEnd;

    @Column(name = "created_at", updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected Organization() {
    }

    public Organization(String tenantKey, String name, String subscriptionTier,
                        String legalAddress, String primaryContact,
                        String contactChannel, String region) {
        this.tenantKey = tenantKey;
        this.name = name;
        this.subscriptionTier = subscriptionTier;
        this.legalAddress = legalAddress;
        this.primaryContact = primaryContact;
        this.contactChannel = contactChannel;
        this.region = region;
    }

    public UUID getId() {
        return id;
    }

    public String getTenantKey() {
        return tenantKey;
    }

    public String getName() {
        return name;
    }

    public String getSubscriptionTier() {
        return subscriptionTier;
    }

    public String getLegalAddress() {
        return legalAddress;
    }

    public String getPrimaryContact() {
        return primaryContact;
    }

    public String getContactChannel() {
        return contactChannel;
    }

    public String getRegion() {
        return region;
    }

    public String getStatus() {
        return status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDate getSubscriptionPeriodEnd() {
        return subscriptionPeriodEnd;
    }

    /** Сохранённое состояние подписки, без учёта наступившего срока. */
    public SubscriptionStatus getSubscriptionStatus() {
        return SubscriptionStatus.valueOf(subscriptionStatus);
    }

    /**
     * Состояние на указанную дату (UC-34, альт. 1б): активная подписка с прошедшим сроком
     * считается истёкшей, даже если плановая обработка ещё не записала это в базу.
     */
    public SubscriptionStatus subscriptionStatusOn(LocalDate today) {
        SubscriptionStatus stored = getSubscriptionStatus();
        if (stored == SubscriptionStatus.ACTIVE && subscriptionPeriodEnd != null
                && subscriptionPeriodEnd.isBefore(today)) {
            return SubscriptionStatus.EXPIRED;
        }
        return stored;
    }

    /** UC-34: активация, продление или блокировка. */
    public void applySubscription(SubscriptionStatus newStatus, LocalDate periodEnd) {
        this.subscriptionStatus = newStatus.name();
        this.subscriptionPeriodEnd = periodEnd;
    }

    /** UC-34: смена уровня доступа. */
    public void changeTier(SubscriptionTier tier) {
        this.subscriptionTier = tier.name();
    }
}
