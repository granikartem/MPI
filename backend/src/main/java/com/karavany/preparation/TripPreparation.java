package com.karavany.preparation;

import com.karavany.organization.domain.Role;
import com.karavany.request.domain.RequestStatus;
import com.karavany.risk.RiskRecommendation;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class TripPreparation {

    private TripPreparation() {}

    public enum SupplyKind {
        WATER, FOOD, AMMUNITION, REPAIR_KIT, MEDICAL
    }

    public record Assignment(Role role, UUID userId, boolean extraGuard) {}

    public record CrewMember(Role role, UUID userId, String name, boolean active, boolean extraGuard) {}

    public record StaffMember(UUID id, String name, Role role, boolean active, UUID busyRequestId, RequestStatus busyStatus) {}

    public record Team(List<CrewMember> crew, List<Role> missingRoles) {}

    public record CargoItem(String name, Integer quantity, String unit, String packaging, String sealCode) {}

    public record Manifest(List<CargoItem> items, String note) {}

    public record SupplyLine(SupplyKind kind, Integer quantity) {}

    public record SupplyBalance(SupplyKind kind, int reserved, long available) {}

    public record DeliveryInput(UUID eventId, String sealCode, Boolean sealIntact, String recipient, String note,
                                OffsetDateTime deliveredAt, Double latitude, Double longitude) {}

    public record Delivery(UUID eventId, UUID actorId, String sealCode, boolean sealIntact, boolean sealMatches,
                           String recipient, String note, OffsetDateTime deliveredAt, double latitude, double longitude) {}

    public record Overview(Team team, RiskRecommendation recommendation, String riskStatus, Manifest manifest,
                           List<SupplyBalance> supplies, Delivery delivery) {}
}
