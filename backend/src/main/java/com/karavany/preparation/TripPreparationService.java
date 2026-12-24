package com.karavany.preparation;

import com.karavany.audit.RequestAudit;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.Assignment;
import com.karavany.preparation.TripPreparation.CargoItem;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.DeliveryInput;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.Overview;
import com.karavany.preparation.TripPreparation.StaffMember;
import com.karavany.preparation.TripPreparation.SupplyBalance;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparation.SupplyLine;
import com.karavany.preparation.TripPreparation.Team;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestService;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.risk.RiskRecommendation;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class TripPreparationService {

    private final TripPreparationStore store;
    private final RequestReadinessGuard readiness;
    private final RequestStatusService status;
    private final RequestAudit audit;

    public TripPreparationService(TripPreparationStore store, RequestReadinessGuard readiness,
                                  RequestStatusService status, RequestAudit audit) {
        this.store = store;
        this.readiness = readiness;
        this.status = status;
        this.audit = audit;
    }

    public Overview overview(CaravanRequest request, UserPrincipal actor) {
        if (!actor.hasRole(Role.DISPATCHER, Role.WAREHOUSE_KEEPER, Role.SUPERUSER)
                && store.crew(request.getId()).stream().noneMatch(member -> member.active() && member.userId().equals(actor.userId()))) {
            throw new AccessDeniedException("Документы доступны только участникам рейса");
        }
        return new Overview(team(request), RiskRecommendation.from(request.getRiskScore(), request.getRiskStatus()),
                request.getRiskStatus(), store.manifest(request.getId()).orElse(null),
                supplies(request, actor.hasRole(Role.WAREHOUSE_KEEPER)), store.delivery(request.getId()).orElse(null));
    }

    public List<StaffMember> staff(CaravanRequest request) {
        return store.staff(request.getOrganization().getId(), request.getId());
    }

    public Team saveTeam(CaravanRequest request, List<Assignment> assignments, UserPrincipal actor) {
        if (!request.isLegacyInProgress() || readiness.missingRoles(request, store.crew(request.getId())).isEmpty()) {
            RequestService.requirePreparation(request);
        }
        if (assignments == null) {
            throw new IllegalArgumentException("Укажите назначения для команды");
        }
        var users = new HashSet<UUID>();
        var roles = EnumSet.noneOf(Role.class);
        for (Assignment assignment : assignments) {
            if (assignment == null || assignment.userId() == null || assignment.role() == null
                    || !RequestReadinessGuard.CREW_ROLES.contains(assignment.role()) || !users.add(assignment.userId())) {
                throw new IllegalArgumentException("Укажите роль и уникального сотрудника для каждого назначения");
            }
            if (assignment.extraGuard() ? assignment.role() != Role.GUARD : !roles.add(assignment.role())) {
                throw new IllegalArgumentException("На каждую ключевую роль нужен один сотрудник. Дополнительные места доступны охране");
            }
        }
        store.lockStaff(request.getOrganization().getId(), List.copyOf(users));
        Map<UUID, StaffMember> candidates = staff(request).stream().collect(Collectors.toMap(StaffMember::id, Function.identity()));
        for (Assignment assignment : assignments) {
            StaffMember member = candidates.get(assignment.userId());
            if (member == null || member.role() != assignment.role() || !member.active()) {
                throw new IllegalArgumentException("Выбранный сотрудник недоступен для роли «" + assignment.role().label() + "»");
            }
            if (member.busyRequestId() != null) {
                throw new StatusTransitionException("Сотрудник «" + member.name() + "» уже назначен на другой рейс");
            }
        }
        store.saveCrew(request.getId(), assignments);
        audit.record("TRIP_CREW_CHANGED", request, actor, Map.of("assignments", assignments.stream()
                .map(assignment -> Map.of("role", assignment.role().name(), "userId", assignment.userId(),
                        "extraGuard", assignment.extraGuard())).toList()));
        return team(request);
    }

    public Manifest saveManifest(CaravanRequest request, Manifest data, UserPrincipal actor) {
        if (!request.isLegacyInProgress() || store.manifest(request.getId()).isPresent()) {
            RequestService.requirePreparation(request);
        }
        if (data.items() == null || data.items().isEmpty()) {
            throw new IllegalArgumentException("В манифесте должна быть хотя бы одна позиция");
        }
        Manifest manifest = new Manifest(data.items().stream().map(TripPreparationService::validateCargo).toList(),
                optionalText(data.note(), 2000, "Примечание"));
        store.saveManifest(request.getId(), manifest);
        audit.record("CARGO_MANIFEST_SAVED", request, actor, Map.of("positionCount", manifest.items().size(),
                "seals", manifest.items().stream().map(CargoItem::sealCode).distinct().toList()));
        return manifest;
    }

    public List<SupplyBalance> reserve(CaravanRequest request, List<SupplyLine> lines, UserPrincipal actor) {
        RequestService.requirePreparation(request);
        if (lines == null) {
            throw new IllegalArgumentException("Укажите количества припасов");
        }
        var kinds = EnumSet.noneOf(SupplyKind.class);
        for (SupplyLine line : lines) {
            validateSupply(line, 0);
            if (!kinds.add(line.kind())) {
                throw new IllegalArgumentException("Одна категория припасов указана несколько раз");
            }
        }
        UUID organizationId = request.getOrganization().getId();
        store.lockStock(organizationId);
        Map<SupplyKind, Long> available = store.availableStock(organizationId, request.getId());
        List<SupplyLine> positive = lines.stream().filter(line -> line.quantity() > 0).toList();
        for (SupplyLine line : positive) {
            long balance = available.getOrDefault(line.kind(), 0L);
            if (line.quantity() > balance) {
                throw new StatusTransitionException(label(line.kind()) + ": требуется " + line.quantity() + ", доступно " + balance);
            }
        }
        store.saveSupplies(request.getId(), positive);
        audit.record("TRIP_SUPPLIES_RESERVED", request, actor, Map.of("quantities", positive.stream()
                .collect(Collectors.toMap(line -> line.kind().name(), SupplyLine::quantity))));
        return supplies(request, true);
    }

    public List<SupplyBalance> receiveStock(CaravanRequest request, SupplyLine line, UserPrincipal actor) {
        validateSupply(line, 1);
        UUID organizationId = request.getOrganization().getId();
        // Приход атомарен (insert ... on conflict do update quantity = quantity + excluded.quantity);
        // блокировка строки организации здесь не нужна и только конфликтовала бы с FK-проверкой CREATE.
        store.receiveStock(organizationId, line);
        audit.record("SUPPLY_STOCK_RECEIVED", request, actor,
                Map.of("kind", line.kind().name(), "quantity", line.quantity()));
        return supplies(request, true);
    }

    public Delivery deliver(CaravanRequest request, DeliveryInput data, UserPrincipal actor) {
        readiness.requireAssignedMaster(request, actor.userId());
        var previous = store.delivery(request.getId());
        if (previous.isPresent()) {
            Delivery saved = previous.get();
            if (saved.eventId().equals(data.eventId()) && saved.actorId().equals(actor.userId())) {
                return saved;
            }
            throw new StatusTransitionException("Для рейса уже зарегистрирована доставка");
        }
        if (data.eventId() != null && store.fieldEventExists(data.eventId())) {
            throw new StatusTransitionException("Идентификатор события уже используется");
        }
        if (request.getStatus() != RequestStatus.EN_ROUTE) {
            throw new StatusTransitionException("Доставку можно подтвердить только для рейса в пути");
        }
        Manifest manifest = store.manifest(request.getId())
                .orElseThrow(() -> new StatusTransitionException("Для подтверждения доставки нужен манифест с пломбой"));
        Delivery delivery = verifyDelivery(data, actor.userId(), manifest);
        var departure = store.departureTime(request.getId());
        if (departure.isPresent() && delivery.deliveredAt().toInstant().isBefore(departure.get().toInstant())) {
            throw new IllegalArgumentException("Время доставки не может быть раньше времени выхода рейса");
        }
        if (!store.insertDelivery(request.getId(), delivery)) {
            throw new StatusTransitionException("Идентификатор события доставки уже использован");
        }
        status.confirmDelivery(request, actor.fullName(), delivery.sealIntact() && delivery.sealMatches()
                ? "Груз передан, пломба цела" : "Груз передан, зафиксировано расхождение по пломбе");
        audit.record("DELIVERY_CONFIRMED", request, actor, Map.of("eventId", delivery.eventId(),
                "sealCode", delivery.sealCode(), "sealIntact", delivery.sealIntact(), "sealMatches", delivery.sealMatches(),
                "from", RequestStatus.EN_ROUTE.name(), "to", RequestStatus.DELIVERED.name()));
        return delivery;
    }

    static Delivery verifyDelivery(DeliveryInput data, UUID actorId, Manifest manifest) {
        if (data.eventId() == null || data.deliveredAt() == null || data.sealIntact() == null) {
            throw new IllegalArgumentException("Укажите идентификатор события, время доставки и состояние пломбы");
        }
        String sealCode = requiredText(data.sealCode(), 64, "Номер пломбы");
        boolean matches = manifest.items().stream().anyMatch(item -> item.sealCode().equals(sealCode));
        return new Delivery(data.eventId(), actorId, sealCode, data.sealIntact(), matches,
                requiredText(data.recipient(), 255, "Получатель"), optionalText(data.note(), 2000, "Примечание"),
                data.deliveredAt(), coordinate(data.latitude(), 90, "широту"), coordinate(data.longitude(), 180, "долготу"));
    }

    private Team team(CaravanRequest request) {
        var crew = store.crew(request.getId());
        return new Team(crew, readiness.missingRoles(request, crew));
    }

    private List<SupplyBalance> supplies(CaravanRequest request, boolean showStock) {
        var reserved = store.reservedSupplies(request.getId());
        var available = showStock ? store.availableStock(request.getOrganization().getId(), request.getId()) : Map.<SupplyKind, Long>of();
        return Arrays.stream(SupplyKind.values())
                .map(kind -> {
                    int allocated = reserved.getOrDefault(kind, 0);
                    long free = available.getOrDefault(kind, 0L)
                            - (request.getStatus() == RequestStatus.CANCELLED ? 0 : allocated);
                    return new SupplyBalance(kind, allocated, Math.max(0, free));
                })
                .toList();
    }

    private static CargoItem validateCargo(CargoItem item) {
        if (item == null || item.quantity() == null || item.quantity() < 1) {
            throw new IllegalArgumentException("Количество груза должно быть целым положительным числом");
        }
        return new CargoItem(requiredText(item.name(), 255, "Наименование"), item.quantity(),
                requiredText(item.unit(), 32, "Единица измерения"), requiredText(item.packaging(), 255, "Упаковка"),
                requiredText(item.sealCode(), 64, "Номер пломбы"));
    }

    private static void validateSupply(SupplyLine line, int min) {
        if (line == null || line.kind() == null || line.quantity() == null || line.quantity() < min) {
            throw new IllegalArgumentException("Укажите категорию и целое количество припасов не меньше " + min);
        }
    }

    private static String label(SupplyKind kind) {
        return switch (kind) {
            case WATER -> "Вода";
            case FOOD -> "Еда";
            case AMMUNITION -> "Боеприпасы";
            case REPAIR_KIT -> "Ремкомплекты";
            case MEDICAL -> "Медприпасы";
        };
    }

    private static String requiredText(String value, int maxLength, String field) {
        String clean = optionalText(value, maxLength, field);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Заполните поле «" + field + "»");
        }
        return clean;
    }

    private static String optionalText(String value, int maxLength, String field) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > maxLength) {
            throw new IllegalArgumentException("Поле «" + field + "» допускает до " + maxLength + " символов");
        }
        return clean;
    }

    private static double coordinate(Double value, double maxAbs, String label) {
        if (value == null || !Double.isFinite(value) || Math.abs(value) > maxAbs) {
            throw new IllegalArgumentException("Проверьте " + label + " места доставки");
        }
        return value;
    }
}
