package com.karavany.operations;

import com.karavany.audit.RequestAudit;
import com.karavany.operations.TripOperations.*;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.ActorRole;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class TripOperationsService {
    private final TripOperationsStore store;
    private final TripPreparationStore preparation;
    private final RequestReadinessGuard readiness;
    private final RequestStatusService status;
    private final RequestAudit audit;
    private final NcrCheckpointClient ncr;

    public TripOperationsService(TripOperationsStore store, TripPreparationStore preparation,
                                 RequestReadinessGuard readiness, RequestStatusService status,
                                 RequestAudit audit, NcrCheckpointClient ncr) {
        this.store = store;
        this.preparation = preparation;
        this.readiness = readiness;
        this.status = status;
        this.audit = audit;
        this.ncr = ncr;
    }

    Overview overview(CaravanRequest request, UserPrincipal actor) {
        UUID id = request.getId();
        requireTripReader(request, actor);
        var points = points(request);
        var reception = store.reception(id).orElse(null);
        return new Overview(points, gates(points), store.events(id), store.recoveries(id), reception,
                reception == null && request.getStatus() == RequestStatus.DELIVERED && mayReceive(request, actor));
    }

    Event record(CaravanRequest request, EventInput input, UserPrincipal actor) {
        if (input.eventId() == null || input.kind() == null || input.occurredAt() == null) {
            throw new IllegalArgumentException("Укажите идентификатор, тип и время события");
        }
        if (input.kind() == Kind.INCIDENT) {
            requireAssignedFieldUser(request, actor);
        } else {
            requireMaster(request, actor);
        }
        UUID id = request.getId();
        if (preparation.deliveryEventExists(input.eventId())) {
            throw conflict("Идентификатор события уже используется");
        }
        var events = store.events(id);
        var previous = events.stream().filter(event -> event.eventId().equals(input.eventId())).findFirst();
        if (previous.isPresent()) {
            var event = previous.get();
            if (event.actorId().equals(actor.userId()) && sameContent(event, input)) {
                return event;
            }
            throw conflict("Идентификатор события уже используется");
        }

        double latitude = coordinate(input.latitude(), 90);
        double longitude = coordinate(input.longitude(), 180);
        RoutePoint point = null;
        GatePassage gate = null;
        Incident incident = null;
        switch (input.kind()) {
            case LOADED -> {
                requireStatus(request, RequestStatus.READY);
                if (events.stream().anyMatch(event -> event.kind() == Kind.LOADED)) {
                    throw conflict("Загрузка уже отмечена");
                }
            }
            case DEPARTED -> {
                requireStatus(request, RequestStatus.READY);
                var loading = events.stream().filter(event -> event.kind() == Kind.LOADED).findFirst()
                        .orElseThrow(() -> conflict("Сначала отметьте завершение загрузки"));
                if (input.occurredAt().isBefore(loading.occurredAt())) {
                    throw conflict("Выход указан раньше завершения загрузки");
                }
            }
            case CHECKPOINT -> {
                requireStatus(request, RequestStatus.EN_ROUTE);
                point = nextCheckpoint(points(request), events, input.position(), input.occurredAt());
            }
            case GATE -> {
                requireStatus(request, RequestStatus.EN_ROUTE);
                Gate selected = gate(request, input.gate());
                if (events.stream().anyMatch(event -> event.gate() != null
                        && event.gate().code().equals(selected.code()))) {
                    throw conflict("Прохождение этого КПП уже отмечено");
                }
                gate = passage(selected, input.gate());
            }
            case INCIDENT -> {
                requireStatus(request, RequestStatus.EN_ROUTE, RequestStatus.DELAYED);
                incident = validateIncident(request, input.incident());
            }
        }
        var event = new Event(input.eventId(), input.kind(), actor.userId(), actor.fullName(), input.occurredAt(),
                latitude, longitude, point, optional(input.note()), gate, incident);
        if (!store.addEvent(id, event)) {
            throw conflict("Идентификатор события уже используется");
        }
        if (input.kind() == Kind.DEPARTED) {
            status.changeStatus(request, RequestStatus.EN_ROUTE, ActorRole.CARAVAN_MASTER, actor.fullName(), null);
        }
        if (incident != null && request.getStatus() == RequestStatus.EN_ROUTE
                && (incident.severity() == Severity.HIGH || incident.severity() == Severity.CRITICAL)) {
            status.changeStatus(request, RequestStatus.DELAYED, ActorRole.SYSTEM, "Система",
                    "Зарегистрирован инцидент " + event.eventId());
        }
        audit.record("TRIP_" + event.kind().name(), request, actor, store.auditDocument(event));
        return event;
    }

    Toll quote(CaravanRequest request, String code, UserPrincipal actor) {
        requireMaster(request, actor);
        return ncr.quote(gate(request, code)).orElseThrow(() -> conflict("Данные NCR о пошлине недоступны"));
    }

    Event confirmToll(CaravanRequest request, UUID eventId, GateInput input, UserPrincipal actor) {
        requireMaster(request, actor);
        var event = findEvent(request, eventId, Kind.GATE);
        if (!event.gate().code().equals(input.code())) {
            throw new IllegalArgumentException("КПП не соответствует ранее сохранённой отметке");
        }
        if (event.gate().amount() != null) {
            return event;
        }
        var confirmed = passage(gate(request, input), input);
        if (confirmed.amount() == null) {
            throw conflict("Получите данные NCR и подтвердите пошлину");
        }
        var updated = new Event(event.eventId(), event.kind(), event.actorId(), event.actorName(), event.occurredAt(),
                event.latitude(), event.longitude(), event.point(), event.note(), confirmed, null);
        store.updateGate(request.getId(), updated);
        audit.record("TRIP_TOLL_CONFIRMED", request, actor, store.auditDocument(updated));
        return updated;
    }

    Recovery recover(CaravanRequest request, UUID incidentId, RecoveryInput input, UserPrincipal actor) {
        if (actor.role() != Role.DISPATCHER) {
            requireMaster(request, actor);
        }
        findEvent(request, incidentId, Kind.INCIDENT);
        if (input.kind() == null) {
            throw new IllegalArgumentException("Выберите вид помощи");
        }
        var existing = store.recoveries(request.getId()).stream()
                .filter(item -> item.incidentId().equals(incidentId)).findFirst();
        if (existing.isPresent()) {
            return existing.get();
        }
        var recovery = new Recovery(incidentId, input.kind(), required(input.detail(), "Опишите требуемую помощь"),
                actor.userId(), actor.fullName(), OffsetDateTime.now());
        store.addRecovery(recovery);
        audit.record("TRIP_RECOVERY_REQUESTED", request, actor, store.auditDocument(recovery));
        return recovery;
    }

    Reception receive(CaravanRequest request, ReceptionInput input, UserPrincipal actor) {
        if (!mayReceive(request, actor)) {
            throw new AccessDeniedException("Приёмка доступна кладовщику или назначенному караван-мастеру при отсутствии кладовщика");
        }
        boolean receivedByMaster = actor.role() == Role.CARAVAN_MASTER;
        if (receivedByMaster && !input.noReceivingWarehouseKeeper()) {
            throw new IllegalArgumentException("Подтвердите отсутствие кладовщика на принимающей стороне");
        }
        requireStatus(request, RequestStatus.DELIVERED);
        UUID id = request.getId();
        if (store.hasReception(id)) {
            throw conflict("Приёмка рейса уже завершена");
        }
        var delivery = preparation.delivery(id).orElseThrow(() -> conflict("Сначала подтвердите доставку"));
        var manifest = preparation.manifest(id).orElseThrow(() -> conflict("Для приёмки нужен манифест"));
        if (input.quantities() == null || input.quantities().size() != manifest.items().size()
                || input.quantities().stream().anyMatch(q -> q == null || q < 0)) {
            throw new IllegalArgumentException("Укажите фактическое количество по каждой позиции");
        }
        if (input.sealIntact() == null) {
            throw new IllegalArgumentException("Укажите состояние пломбы");
        }
        String sealCode = required(input.sealCode(), "Укажите номер пломбы");
        if (sealCode.length() > 64) {
            throw new IllegalArgumentException("Номер пломбы должен содержать не более 64 символов");
        }
        var lines = new ArrayList<ReceptionLine>();
        for (int i = 0; i < manifest.items().size(); i++) {
            var item = manifest.items().get(i);
            lines.add(new ReceptionLine(i + 1, item.name(), item.unit(), item.quantity(), input.quantities().get(i)));
        }
        boolean matches = input.sealIntact() && delivery.sealIntact() && delivery.sealMatches()
                && sealCode.equals(delivery.sealCode()) && lines.stream().allMatch(line -> line.expected() == line.received());
        String note = matches ? optional(input.note()) : required(input.note(), "Укажите причину расхождения");
        var reception = new Reception(lines, sealCode, input.sealIntact(), matches, note, actor.userId(),
                actor.fullName(), OffsetDateTime.now(), receivedByMaster);
        store.addReception(id, reception);
        audit.record("TRIP_RECEPTION_COMPLETED", request, actor, store.auditDocument(reception));
        return reception;
    }

    static RoutePoint nextCheckpoint(List<RoutePoint> points, List<Event> events, Integer position, OffsetDateTime time) {
        var last = events.stream().filter(event -> event.kind() == Kind.CHECKPOINT || event.kind() == Kind.DEPARTED)
                .reduce((a, b) -> b);
        int nextPosition = last.filter(event -> event.point() != null).map(event -> event.point().position() + 1).orElse(1);
        var next = points.stream().filter(point -> point.position() == nextPosition).findFirst()
                .orElseThrow(() -> conflict("Все контрольные точки маршрута отмечены"));
        if (position == null || position != nextPosition
                || last.filter(event -> time.isBefore(event.occurredAt())).isPresent()) {
            throw conflict("Следующая контрольная точка маршрута: " + next.name());
        }
        return next;
    }

    private GatePassage passage(Gate gate, GateInput input) {
        String receipt = optional(input.receipt());
        if (input.amount() == null && (input.currency() == null || input.currency().isBlank())) {
            return new GatePassage(gate.code(), gate.name(), null, null, receipt, null);
        }
        if (!NcrCheckpointClient.validAmount(input.amount()) || !NcrCheckpointClient.validCurrency(input.currency())) {
            throw new IllegalArgumentException("Проверьте сумму пошлины и исходную валюту");
        }
        var quote = ncr.quote(gate).orElse(null);
        if (quote == null) {
            return new GatePassage(gate.code(), gate.name(), null, null, receipt, null);
        }
        if ((quote.amount().compareTo(input.amount()) != 0 || !quote.currency().equals(input.currency()))
                && receipt.isBlank()) {
            throw new IllegalArgumentException("Для исправленной суммы или валюты укажите номер квитанции");
        }
        return new GatePassage(gate.code(), quote.name(), input.amount(), input.currency(), receipt, quote.asOf());
    }

    private Incident validateIncident(CaravanRequest request, Incident incident) {
        if (incident == null || incident.type() == null || incident.severity() == null) {
            throw new IllegalArgumentException("Укажите тип и тяжесть инцидента");
        }
        var participants = incident.participants() == null ? List.<UUID>of() : incident.participants().stream().distinct().toList();
        var crew = preparation.crew(request.getId()).stream().map(member -> member.userId()).collect(Collectors.toSet());
        if (!crew.containsAll(participants)) {
            throw new IllegalArgumentException("Участники должны входить в команду рейса");
        }
        return new Incident(incident.type(), incident.severity(),
                required(incident.description(), "Опишите инцидент"), participants);
    }

    private Event findEvent(CaravanRequest request, UUID eventId, Kind kind) {
        return store.events(request.getId()).stream().filter(event -> event.eventId().equals(eventId)
                && event.kind() == kind).findFirst().orElseThrow(() -> conflict("Событие рейса не найдено"));
    }

    private boolean mayReceive(CaravanRequest request, UserPrincipal actor) {
        if (actor.role() == Role.WAREHOUSE_KEEPER) {
            return true;
        }
        return actor.role() == Role.CARAVAN_MASTER && assigned(request, actor);
    }

    private void requireTripReader(CaravanRequest request, UserPrincipal actor) {
        if (RequestReadinessGuard.CREW_ROLES.contains(actor.role())) {
            requireAssignedFieldUser(request, actor);
        }
    }

    private boolean assigned(CaravanRequest request, UserPrincipal actor) {
        return preparation.crew(request.getId()).stream().anyMatch(member -> member.active()
                && member.role() == actor.role() && member.userId().equals(actor.userId()));
    }

    private void requireAssignedFieldUser(CaravanRequest request, UserPrincipal actor) {
        if (!RequestReadinessGuard.CREW_ROLES.contains(actor.role()) || !assigned(request, actor)) {
            throw new AccessDeniedException("Действие доступно назначенному участнику рейса");
        }
    }

    private void requireMaster(CaravanRequest request, UserPrincipal actor) {
        actor.requireRole(Role.CARAVAN_MASTER);
        readiness.requireAssignedMaster(request, actor.userId());
    }

    private static List<RoutePoint> points(CaravanRequest request) {
        var points = new ArrayList<RoutePoint>();
        if (request.getRoute() != null) {
            for (var segment : request.getRoute().getSegments()) {
                var point = segment.getTo();
                points.add(new RoutePoint(points.size() + 1, point.getCode(), point.getName()));
            }
        }
        return points;
    }

    private static List<Gate> gates(List<RoutePoint> points) {
        return NcrCheckpointClient.GATES.stream()
                .filter(gate -> points.stream().anyMatch(point -> point.code().equals(gate.checkpointCode()))).toList();
    }

    private static Gate gate(CaravanRequest request, GateInput input) {
        if (input == null) {
            throw new IllegalArgumentException("Выберите КПП");
        }
        return gate(request, input.code());
    }

    private static Gate gate(CaravanRequest request, String code) {
        return gates(points(request)).stream().filter(gate -> gate.code().equals(code)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("КПП не принадлежит маршруту рейса"));
    }

    private static void requireStatus(CaravanRequest request, RequestStatus... allowed) {
        if (!List.of(allowed).contains(request.getStatus())) {
            throw conflict("Действие недоступно в текущем статусе рейса");
        }
    }

    private static double coordinate(Double value, int bound) {
        if (value == null || !Double.isFinite(value) || Math.abs(value) > bound) {
            throw new IllegalArgumentException("Укажите корректные координаты события");
        }
        return value;
    }

    private static String required(String value, String message) {
        String cleaned = optional(value);
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException(message);
        }
        return cleaned;
    }

    private static String optional(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.strip();
        if (cleaned.length() > 2000) {
            throw new IllegalArgumentException("Текст должен содержать не более 2000 символов");
        }
        return cleaned;
    }

    /**
     * Совпадает ли тело повторного события с сохранённым: момент времени (по мгновению, с учётом смещения),
     * координаты, примечание и содержательные поля своего типа (КТ, КПП, инцидент). Серверные производные
     * поля (название КПП, tariffAsOf, точка маршрута) не сравниваются — они однозначно следуют из тела запроса.
     */
    private static boolean sameContent(Event event, EventInput input) {
        if (event.kind() != input.kind() || !event.occurredAt().toInstant().equals(input.occurredAt().toInstant())
                || !sameCoordinate(input.latitude(), event.latitude())
                || !sameCoordinate(input.longitude(), event.longitude())
                || !normalized(input.note()).equals(normalized(event.note()))) {
            return false;
        }
        return switch (event.kind()) {
            case LOADED, DEPARTED -> true;
            case CHECKPOINT -> event.point() != null && input.position() != null
                    && event.point().position() == input.position();
            case GATE -> sameGate(event.gate(), input.gate());
            case INCIDENT -> sameIncident(event.incident(), input.incident());
        };
    }

    private static boolean sameCoordinate(Double input, double stored) {
        return input != null && (input == stored || Double.compare(input, stored) == 0);
    }

    private static boolean sameGate(GatePassage stored, GateInput input) {
        if (stored == null || input == null || !stored.code().equals(input.code())
                || !normalized(input.receipt()).equals(normalized(stored.receipt()))) {
            return false;
        }
        if (stored.amount() == null || input.amount() == null) {
            if (stored.amount() != null || input.amount() != null) {
                return false;
            }
            return stored.currency() == null
                    ? input.currency() == null || input.currency().isBlank()
                    : stored.currency().equals(input.currency());
        }
        return stored.amount().compareTo(input.amount()) == 0 && stored.currency() != null
                && stored.currency().equals(input.currency());
    }

    private static boolean sameIncident(Incident stored, Incident input) {
        if (stored == null || input == null || stored.type() != input.type() || stored.severity() != input.severity()
                || !normalized(input.description()).equals(normalized(stored.description()))) {
            return false;
        }
        return participants(stored.participants()).equals(participants(input.participants()));
    }

    private static Set<UUID> participants(List<UUID> participants) {
        return participants == null ? Set.of()
                : participants.stream().filter(Objects::nonNull).collect(Collectors.toSet());
    }

    private static String normalized(String value) {
        return value == null ? "" : value.strip();
    }

    private static StatusTransitionException conflict(String message) {
        return new StatusTransitionException(message);
    }
}
