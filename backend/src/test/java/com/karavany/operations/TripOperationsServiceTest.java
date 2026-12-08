package com.karavany.operations;

import com.karavany.audit.RequestAudit;
import com.karavany.operations.TripOperations.*;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.CargoItem;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.ActorRole;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.UserPrincipal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class TripOperationsServiceTest {
    private static final OffsetDateTime TIME = OffsetDateTime.parse("2026-12-08T12:00:00Z");
    private final UUID requestId = UUID.randomUUID();
    private final UUID organizationId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final TripOperationsStore store = mock(TripOperationsStore.class);
    private final TripPreparationStore preparation = mock(TripPreparationStore.class);
    private final RequestStatusService status = mock(RequestStatusService.class);
    private final RequestAudit audit = mock(RequestAudit.class);
    private final CaravanRequest request = mock(CaravanRequest.class);
    private final TripOperationsService service = new TripOperationsService(store, preparation,
            new RequestReadinessGuard(preparation, store), status, audit, mock(NcrCheckpointClient.class));

    @BeforeEach
    void setUp() {
        when(request.getId()).thenReturn(requestId);
    }

    @Test
    void assignedGuardReportsAnIncidentAndRetryDoesNotRepeatTransition() {
        var actor = actor(Role.GUARD);
        var eventId = UUID.randomUUID();
        var incident = new Incident(IncidentType.BREAKDOWN, Severity.HIGH, "Сломалась повозка", List.of(memberId));
        var input = new EventInput(eventId, Kind.INCIDENT, TIME, 35., -115., null, null, null, incident);
        when(preparation.crew(requestId)).thenReturn(List.of(new CrewMember(Role.GUARD, memberId, "Участник", true, false)));
        when(request.getStatus()).thenReturn(RequestStatus.EN_ROUTE);
        when(store.addEvent(eq(requestId), any(Event.class))).thenReturn(true);

        var event = service.record(request, input, actor);
        when(store.events(requestId)).thenReturn(List.of(event));
        when(request.getStatus()).thenReturn(RequestStatus.DELAYED);

        assertThat(service.record(request, input, actor)).isEqualTo(event);
        verify(status).changeStatus(request, RequestStatus.DELAYED, ActorRole.SYSTEM, "Система",
                "Зарегистрирован инцидент " + eventId);
        verify(store).addEvent(requestId, event);
    }

    @Test
    void checkpointUsesRoutePositionAndRejectsOutOfOrderEvents() {
        var points = List.of(new RoutePoint(1, "NIPTON", "Nipton"), new RoutePoint(2, "NOVAC", "Novac"),
                new RoutePoint(3, "NIPTON", "Nipton"));
        var first = new Event(UUID.randomUUID(), Kind.CHECKPOINT, memberId, "Участник", TIME, 35., -115.,
                points.getFirst(), "", null, null);

        assertThatThrownBy(() -> TripOperationsService.nextCheckpoint(points, List.of(first), 3, TIME))
                .isInstanceOf(StatusTransitionException.class);
        assertThatThrownBy(() -> TripOperationsService.nextCheckpoint(points, List.of(first), 2, TIME.minusMinutes(1)))
                .isInstanceOf(StatusTransitionException.class);
        assertThat(TripOperationsService.nextCheckpoint(points, List.of(first), 2, TIME)).isEqualTo(points.get(1));
    }

    @Test
    void masterMustConfirmTheReceivingWarehouseKeeperIsAbsent() {
        var master = actor(Role.CARAVAN_MASTER);
        when(preparation.crew(requestId)).thenReturn(List.of(
                new CrewMember(Role.CARAVAN_MASTER, memberId, "Участник", true, false)));
        assertThatThrownBy(() -> service.receive(request,
                new ReceptionInput(List.of(5), true, "S-01", "Недостача", false), master))
                .isInstanceOf(IllegalArgumentException.class);

        var input = new ReceptionInput(List.of(5), true, "S-01", "Недостача", true);
        when(request.getStatus()).thenReturn(RequestStatus.DELIVERED);
        when(preparation.delivery(requestId)).thenReturn(Optional.of(
                new Delivery(UUID.randomUUID(), memberId, "S-01", true, true, "Получатель", "", TIME, 35., -115.)));
        when(preparation.manifest(requestId)).thenReturn(Optional.of(
                new Manifest(List.of(new CargoItem("Вода", 6, "шт", "Ящик", "S-01")), "")));
        var reception = service.receive(request, input, master);
        assertThat(reception.matches()).isFalse();
        assertThat(reception.noReceivingWarehouseKeeper()).isTrue();
        assertThat(reception.lines()).containsExactly(new ReceptionLine(1, "Вода", "шт", 6, 5));
        verify(store).addReception(requestId, reception);
    }

    @Test
    void confirmedDeliveryNeedsReceptionBeforeClosing() {
        when(preparation.delivery(requestId)).thenReturn(Optional.of(
                new Delivery(UUID.randomUUID(), memberId, "S-01", true, true, "Получатель", "", TIME, 35., -115.)));
        var guard = new RequestReadinessGuard(preparation, store);
        assertThat(guard.blockerFor(request, RequestStatus.CLOSED)).isNotBlank();
        when(store.hasReception(requestId)).thenReturn(true);
        assertThat(guard.blockerFor(request, RequestStatus.CLOSED)).isNull();
    }

    private UserPrincipal actor(Role role) {
        return new UserPrincipal(memberId, "field", "Участник", role, organizationId, false);
    }
}
