package com.karavany.request.service;

import com.karavany.operations.TripOperationsStore;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.risk.RiskRecommendation;
import com.karavany.security.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
public class RequestReadinessGuard {

    public static final Set<Role> CREW_ROLES = Set.of(Role.CARAVAN_MASTER, Role.GUARD, Role.MEDIC);

    private final TripPreparationStore preparation;
    private final TripOperationsStore operations;

    public RequestReadinessGuard(TripPreparationStore preparation, TripOperationsStore operations) {
        this.preparation = preparation;
        this.operations = operations;
    }

    public List<Role> missingRoles(CaravanRequest request, List<CrewMember> crew) {
        var required = EnumSet.of(Role.CARAVAN_MASTER, Role.GUARD);
        var advice = RiskRecommendation.from(request.getRiskScore(), request.getRiskStatus());
        if (advice != null && advice.requiresMedic()) {
            required.add(Role.MEDIC);
        }
        crew.stream().filter(member -> member.active() && !member.extraGuard())
                .map(CrewMember::role).forEach(required::remove);
        return List.copyOf(required);
    }

    public String blockerFor(CaravanRequest request, RequestStatus target) {
        if (target == RequestStatus.CLOSED && preparation.delivery(request.getId()).isPresent()
                && !operations.hasReception(request.getId())) {
            return "Завершите сверку манифеста при приёмке";
        }
        if (target == RequestStatus.DELIVERED) {
            return "Заполните подтверждение доставки в карточке рейса";
        }
        if (target != RequestStatus.EN_ROUTE && target != RequestStatus.READY) {
            return null;
        }
        var missing = missingRoles(request, preparation.crew(request.getId()));
        if (!missing.isEmpty()) {
            return "Назначьте обязательные роли: " + missing.stream().map(Role::label).collect(Collectors.joining(", "));
        }
        if (request.isLegacyInProgress() || request.getStatus() == RequestStatus.DELAYED) {
            return null;
        }
        if (preparation.manifest(request.getId()).isEmpty()) {
            return "Сохраните груз-манифест с пломбой";
        }
        if (preparation.reservedSupplies(request.getId()).isEmpty()) {
            return "Зарезервируйте припасы";
        }
        return null;
    }

    public void requireAssignedMaster(CaravanRequest request, UUID actorId) {
        if (preparation.crew(request.getId()).stream().noneMatch(member -> member.active()
                && member.role() == Role.CARAVAN_MASTER && member.userId().equals(actorId))) {
            throw new AccessDeniedException("Действие доступно назначенному караван-мастеру рейса");
        }
    }
}
