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
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.SessionUser;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-61 / UC-15…24 / FR-14…22: выездные операции рейса — события, КПП, инциденты, приёмка и веб-слой. */
class TripOperationsFlowTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-12-10T08:00:00Z");

    private final TripOperationsStore store = mock(TripOperationsStore.class);
    private final TripPreparationStore preparation = mock(TripPreparationStore.class);
    private final RequestReadinessGuard readiness = mock(RequestReadinessGuard.class);
    private final RequestStatusService status = mock(RequestStatusService.class);
    private final RequestAudit audit = mock(RequestAudit.class);
    private final NcrCheckpointClient ncr = mock(NcrCheckpointClient.class);
    private final TripOperationsService service =
            new TripOperationsService(store, preparation, readiness, status, audit, ncr);

    private final UserPrincipal master = TestData.principal(Role.CARAVAN_MASTER, ORG_ID);
    private final UserPrincipal guard = TestData.principal(Role.GUARD, ORG_ID);
    private final UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
    private final UserPrincipal keeper = TestData.principal(Role.WAREHOUSE_KEEPER, ORG_ID);
    private CaravanRequest request;
    private UUID id;

    @BeforeEach
    void setUp() {
        Route route = new Route("RT-1", "Маршрут", true);
        Checkpoint start = point("START", "Старт");
        Checkpoint primm = point("PRIMM", "Primm");
        Checkpoint novac = point("NOVAC", "Novac");
        route.getSegments().add(new RouteSegment(route, 1, start, primm, 10));
        route.getSegments().add(new RouteSegment(route, 2, primm, novac, 10));
        request = new CaravanRequest(TestData.organization(ORG_ID, "Орг"), "Start", "Novac",
                LocalDate.of(2026, 12, 10), "ящики", 100, route);
        id = UUID.randomUUID();
        ReflectionTestUtils.setField(request, "id", id);
        request.changeStatus(RequestStatus.READY);
        when(store.addEvent(eq(id), any())).thenReturn(true);
        when(preparation.crew(id)).thenReturn(List.of(
                new CrewMember(Role.CARAVAN_MASTER, master.userId(), "Мастер", true, false),
                new CrewMember(Role.GUARD, guard.userId(), "Охрана", true, false)));
    }

    private static Checkpoint point(String code, String name) {
        Checkpoint checkpoint = mock(Checkpoint.class);
        when(checkpoint.getCode()).thenReturn(code);
        when(checkpoint.getName()).thenReturn(name);
        return checkpoint;
    }

    private static EventInput input(Kind kind, OffsetDateTime at) {
        return new EventInput(UUID.randomUUID(), kind, at, 36.0, -115.0, null, null, null, null);
    }

    private static Event stored(Kind kind, UUID actorId, OffsetDateTime at, RoutePoint point, GatePassage gate) {
        return new Event(UUID.randomUUID(), kind, actorId, "Имя", at, 1, 1, point, "", gate, null);
    }

    private static MockHttpServletRequest http(UserPrincipal principal) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        SessionUser.store(http.getSession(), principal);
        return http;
    }

    // ---------------------------------------------------------------- overview

    @Test
    @DisplayName("FUNC-61 / UC-15 / FR-14 — обзор: точки маршрута, КПП на пути, право приёмки у кладовщика")
    void overview() {
        request.changeStatus(RequestStatus.DELIVERED);

        Overview asKeeper = service.overview(request, keeper);
        Overview asDispatcher = service.overview(request, dispatcher);

        assertThat(asKeeper.points()).extracting(RoutePoint::code).containsExactly("PRIMM", "NOVAC");
        assertThat(asKeeper.gates()).extracting(Gate::code).containsExactly("MOJAVE_OUTPOST", "CAMP_SEARCHLIGHT");
        assertThat(asKeeper.mayReceive()).isTrue();
        assertThat(asDispatcher.mayReceive()).isFalse();
        assertThatThrownBy(() -> service.overview(request, TestData.principal(Role.MEDIC, ORG_ID)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(service.overview(request, master).mayReceive()).isTrue();
    }

    @Test
    @DisplayName("FUNC-61 / UC-15 — заявка без маршрута не имеет точек и КПП, завершённая приёмка скрывает кнопку")
    void overviewWithoutRoute() {
        CaravanRequest bare = new CaravanRequest(TestData.organization(ORG_ID, "Орг"), "A", "B",
                LocalDate.now(), "x", 0, null);
        ReflectionTestUtils.setField(bare, "id", id);
        bare.changeStatus(RequestStatus.DELIVERED);
        when(store.reception(id)).thenReturn(Optional.of(mock(Reception.class)));

        Overview overview = service.overview(bare, keeper);

        assertThat(overview.points()).isEmpty();
        assertThat(overview.gates()).isEmpty();
        assertThat(overview.mayReceive()).isFalse();
    }

    // ---------------------------------------------------------------- record: common

    @Test
    @DisplayName("FUNC-61 / UC-16 / FR-15 — событие: обязательные поля, права по типу, координаты")
    void recordValidation() {
        assertThatThrownBy(() -> service.record(request,
                new EventInput(null, Kind.LOADED, T0, 1.0, 1.0, null, null, null, null), master))
                .hasMessageContaining("идентификатор, тип и время");
        assertThatThrownBy(() -> service.record(request, input(Kind.LOADED, T0), guard))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.record(request, input(Kind.INCIDENT, T0), dispatcher))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.record(request, input(Kind.INCIDENT, T0), TestData.principal(Role.MEDIC, ORG_ID)))
                .isInstanceOf(AccessDeniedException.class);
        for (Double bad : new Double[]{null, Double.NaN, 90.5}) {
            assertThatThrownBy(() -> service.record(request,
                    new EventInput(UUID.randomUUID(), Kind.LOADED, T0, bad, 1.0, null, null, null, null), master))
                    .hasMessageContaining("координаты");
        }
        assertThatThrownBy(() -> service.record(request,
                new EventInput(UUID.randomUUID(), Kind.LOADED, T0, 1.0, 181.0, null, null, null, null), master))
                .hasMessageContaining("координаты");
        assertThatThrownBy(() -> service.record(request,
                new EventInput(UUID.randomUUID(), Kind.LOADED, T0, 1.0, 1.0, null, "я".repeat(2001), null, null), master))
                .hasMessageContaining("не более 2000");
    }

    @Test
    @DisplayName("FUNC-61 / UC-16 / FR-15 — повтор события тем же автором идемпотентен, чужой идентификатор — конфликт")
    void recordIdempotency() {
        Event previous = stored(Kind.LOADED, master.userId(), T0, null, null);
        when(store.events(id)).thenReturn(List.of(previous));
        EventInput same = new EventInput(previous.eventId(), Kind.LOADED, T0, 1.0, 1.0, null, null, null, null);
        EventInput otherKind = new EventInput(previous.eventId(), Kind.DEPARTED, T0, 1.0, 1.0, null, null, null, null);

        assertThat(service.record(request, same, master)).isSameAs(previous);
        assertThatThrownBy(() -> service.record(request, otherKind, master)).hasMessageContaining("уже используется");
        verify(store, never()).addEvent(any(), any());
    }

    @Test
    @DisplayName("FUNC-61 / UC-16 / FR-15 — загрузка и выход: порядок, статус «Готов к отправке», переход в «В пути»")
    void loadingAndDeparture() {
        assertThatThrownBy(() -> service.record(request, input(Kind.DEPARTED, T0), master))
                .hasMessageContaining("Сначала отметьте завершение загрузки");

        service.record(request, input(Kind.LOADED, T0), master);
        verify(store).addEvent(eq(id), any());

        Event loaded = stored(Kind.LOADED, master.userId(), T0, null, null);
        when(store.events(id)).thenReturn(List.of(loaded));
        assertThatThrownBy(() -> service.record(request, input(Kind.LOADED, T0), master))
                .hasMessageContaining("Загрузка уже отмечена");
        assertThatThrownBy(() -> service.record(request, input(Kind.DEPARTED, T0.minusHours(1)), master))
                .hasMessageContaining("раньше завершения загрузки");

        service.record(request, input(Kind.DEPARTED, T0.plusHours(1)), master);
        verify(status).changeStatus(request, RequestStatus.EN_ROUTE, ActorRole.CARAVAN_MASTER, master.fullName(), null);
        verify(audit).record(eq("TRIP_DEPARTED"), eq(request), eq(master), any());

        request.changeStatus(RequestStatus.DELAYED);
        assertThatThrownBy(() -> service.record(request, input(Kind.LOADED, T0), master))
                .hasMessageContaining("текущем статусе");
    }

    @Test
    @DisplayName("FUNC-61 / UC-16 — если запись события не удалась из-за гонки, возвращается конфликт")
    void recordRaceCondition() {
        when(store.addEvent(eq(id), any())).thenReturn(false);

        assertThatThrownBy(() -> service.record(request, input(Kind.LOADED, T0), master))
                .hasMessageContaining("уже используется");
        verify(status, never()).changeStatus(any(), any(), any(), any(), any());
    }

    // ---------------------------------------------------------------- checkpoints

    @Test
    @DisplayName("FUNC-61 / UC-17 / FR-16 — контрольные точки отмечаются строго по порядку маршрута")
    void checkpoints() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        Event departed = stored(Kind.DEPARTED, master.userId(), T0, null, null);
        when(store.events(id)).thenReturn(List.of(departed));
        EventInput first = new EventInput(UUID.randomUUID(), Kind.CHECKPOINT, T0.plusHours(1), 1.0, 1.0, 1, null, null, null);
        EventInput skipped = new EventInput(UUID.randomUUID(), Kind.CHECKPOINT, T0.plusHours(1), 1.0, 1.0, 2, null, null, null);
        EventInput noPosition = new EventInput(UUID.randomUUID(), Kind.CHECKPOINT, T0.plusHours(1), 1.0, 1.0, null, null, null, null);

        Event recorded = service.record(request, first, master);
        assertThat(recorded.point().code()).isEqualTo("PRIMM");
        assertThatThrownBy(() -> service.record(request, skipped, master)).hasMessageContaining("Следующая контрольная точка");
        assertThatThrownBy(() -> service.record(request, noPosition, master)).hasMessageContaining("Primm");

        Event atPrimm = stored(Kind.CHECKPOINT, master.userId(), T0.plusHours(2), new RoutePoint(1, "PRIMM", "Primm"), null);
        when(store.events(id)).thenReturn(List.of(departed, atPrimm));
        assertThatThrownBy(() -> service.record(request, new EventInput(UUID.randomUUID(), Kind.CHECKPOINT,
                T0.plusHours(1), 1.0, 1.0, 2, null, null, null), master)).hasMessageContaining("Novac");
        assertThat(service.record(request, new EventInput(UUID.randomUUID(), Kind.CHECKPOINT, T0.plusHours(3), 1.0, 1.0,
                2, null, null, null), master).point().code()).isEqualTo("NOVAC");

        Event atNovac = stored(Kind.CHECKPOINT, master.userId(), T0.plusHours(4), new RoutePoint(2, "NOVAC", "Novac"), null);
        when(store.events(id)).thenReturn(List.of(departed, atPrimm, atNovac));
        assertThatThrownBy(() -> service.record(request, new EventInput(UUID.randomUUID(), Kind.CHECKPOINT,
                T0.plusHours(5), 1.0, 1.0, 3, null, null, null), master)).hasMessageContaining("Все контрольные точки");
    }

    // ---------------------------------------------------------------- gates and tolls

    private EventInput gateInput(String code, BigDecimal amount, String currency, String receipt) {
        return new EventInput(UUID.randomUUID(), Kind.GATE, T0.plusHours(1), 1.0, 1.0, null, null,
                new GateInput(code, amount, currency, receipt), null);
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 / FR-17 — КПП: отметка без пошлины, повтор, чужой КПП и пустой выбор")
    void gatePassageWithoutToll() {
        request.changeStatus(RequestStatus.EN_ROUTE);

        Event event = service.record(request, gateInput("MOJAVE_OUTPOST", null, null, null), master);

        assertThat(event.gate().code()).isEqualTo("MOJAVE_OUTPOST");
        assertThat(event.gate().amount()).isNull();
        assertThatThrownBy(() -> service.record(request, gateInput("HOOVER_DAM", null, null, null), master))
                .hasMessageContaining("не принадлежит маршруту");
        assertThatThrownBy(() -> service.record(request,
                new EventInput(UUID.randomUUID(), Kind.GATE, T0, 1.0, 1.0, null, null, null, null), master))
                .hasMessageContaining("Выберите КПП");
        when(store.events(id)).thenReturn(List.of(stored(Kind.GATE, master.userId(), T0, null, event.gate())));
        assertThatThrownBy(() -> service.record(request, gateInput("MOJAVE_OUTPOST", null, null, null), master))
                .hasMessageContaining("уже отмечено");
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 / FR-17 — пошлина сверяется с тарифом NCR; расхождение требует квитанцию")
    void gatePassageWithToll() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        Toll toll = new Toll("MOJAVE_OUTPOST", "Mojave Outpost", new BigDecimal("50"), "CAPS", OffsetDateTime.now());
        when(ncr.quote(any())).thenReturn(Optional.of(toll));

        Event matching = service.record(request, gateInput("MOJAVE_OUTPOST", new BigDecimal("50.00"), "CAPS", null), master);
        assertThat(matching.gate().amount()).isEqualByComparingTo("50");
        assertThat(matching.gate().tariffAsOf()).isEqualTo(toll.asOf());
        assertThatThrownBy(() -> service.record(request, gateInput("MOJAVE_OUTPOST", new BigDecimal("40"), "CAPS", null), master))
                .hasMessageContaining("квитанции");
        assertThatThrownBy(() -> service.record(request, gateInput("MOJAVE_OUTPOST", new BigDecimal("50"), "USD", " "), master))
                .hasMessageContaining("квитанции");
        assertThat(service.record(request, gateInput("MOJAVE_OUTPOST", new BigDecimal("40"), "CAPS", "R-1"), master)
                .gate().receipt()).isEqualTo("R-1");
        for (var bad : List.of(gateInput("MOJAVE_OUTPOST", new BigDecimal("-1"), "CAPS", null),
                gateInput("MOJAVE_OUTPOST", new BigDecimal("1.234"), "CAPS", null),
                gateInput("MOJAVE_OUTPOST", new BigDecimal("1"), "caps", null),
                gateInput("MOJAVE_OUTPOST", null, "CAPS", null))) {
            assertThatThrownBy(() -> service.record(request, bad, master)).hasMessageContaining("сумму пошлины");
        }
        when(ncr.quote(any())).thenReturn(Optional.empty());
        assertThat(service.record(request, gateInput("MOJAVE_OUTPOST", new BigDecimal("50"), "CAPS", null), master)
                .gate().amount()).isNull();
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 / FR-17 — запрос пошлины: только назначенный мастер, NCR недоступен — конфликт")
    void quote() {
        Toll toll = new Toll("MOJAVE_OUTPOST", "Mojave", BigDecimal.TEN, "CAPS", OffsetDateTime.now());
        when(ncr.quote(any())).thenReturn(Optional.of(toll)).thenReturn(Optional.empty());

        assertThat(service.quote(request, "MOJAVE_OUTPOST", master)).isSameAs(toll);
        assertThatThrownBy(() -> service.quote(request, "MOJAVE_OUTPOST", master)).hasMessageContaining("NCR");
        assertThatThrownBy(() -> service.quote(request, "NOWHERE", master)).hasMessageContaining("не принадлежит");
        assertThatThrownBy(() -> service.quote(request, "MOJAVE_OUTPOST", guard)).isInstanceOf(AccessDeniedException.class);
        doThrow(new AccessDeniedException("не назначен")).when(readiness).requireAssignedMaster(request, master.userId());
        assertThatThrownBy(() -> service.quote(request, "MOJAVE_OUTPOST", master)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 / FR-17 — подтверждение пошлины после записи события КПП")
    void confirmToll() {
        GatePassage pending = new GatePassage("MOJAVE_OUTPOST", "Mojave Outpost", null, null, "", null);
        Event event = stored(Kind.GATE, master.userId(), T0, null, pending);
        when(store.events(id)).thenReturn(List.of(event));
        Toll toll = new Toll("MOJAVE_OUTPOST", "Mojave Outpost", new BigDecimal("50"), "CAPS", OffsetDateTime.now());
        GateInput input = new GateInput("MOJAVE_OUTPOST", new BigDecimal("50"), "CAPS", null);

        when(ncr.quote(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirmToll(request, event.eventId(), input, master))
                .hasMessageContaining("подтвердите пошлину");
        when(ncr.quote(any())).thenReturn(Optional.of(toll));
        Event updated = service.confirmToll(request, event.eventId(), input, master);

        assertThat(updated.gate().amount()).isEqualByComparingTo("50");
        verify(store).updateGate(id, updated);
        verify(audit).record(eq("TRIP_TOLL_CONFIRMED"), eq(request), eq(master), any());
        assertThatThrownBy(() -> service.confirmToll(request, event.eventId(),
                new GateInput("CAMP_SEARCHLIGHT", null, null, null), master)).hasMessageContaining("не соответствует");
        assertThatThrownBy(() -> service.confirmToll(request, UUID.randomUUID(), input, master))
                .hasMessageContaining("не найдено");
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 — повторное подтверждение уже заполненной пошлины возвращает событие без изменений")
    void confirmTollIsIdempotent() {
        GatePassage paid = new GatePassage("MOJAVE_OUTPOST", "Mojave", BigDecimal.TEN, "CAPS", "", null);
        Event event = stored(Kind.GATE, master.userId(), T0, null, paid);
        when(store.events(id)).thenReturn(List.of(event));

        assertThat(service.confirmToll(request, event.eventId(),
                new GateInput("MOJAVE_OUTPOST", BigDecimal.TEN, "CAPS", null), master)).isSameAs(event);
        verify(store, never()).updateGate(any(), any());
    }

    // ---------------------------------------------------------------- incidents and recovery

    private EventInput incident(Incident data) {
        return new EventInput(UUID.randomUUID(), Kind.INCIDENT, T0.plusHours(1), 1.0, 1.0, null, null, null, data);
    }

    @Test
    @DisplayName("FUNC-61 / UC-19 / FR-18 — инцидент: валидация, участники из команды, перевод в «Задержку» по тяжести")
    void incidents() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        UUID stranger = UUID.randomUUID();

        assertThatThrownBy(() -> service.record(request, incident(null), guard)).hasMessageContaining("тип и тяжесть");
        assertThatThrownBy(() -> service.record(request, incident(
                new Incident(null, Severity.LOW, "x", null)), guard)).hasMessageContaining("тип и тяжесть");
        assertThatThrownBy(() -> service.record(request, incident(
                new Incident(IncidentType.WEATHER, null, "x", null)), guard)).hasMessageContaining("тип и тяжесть");
        assertThatThrownBy(() -> service.record(request, incident(
                new Incident(IncidentType.WEATHER, Severity.LOW, "x", List.of(stranger))), guard))
                .hasMessageContaining("входить в команду");
        assertThatThrownBy(() -> service.record(request, incident(
                new Incident(IncidentType.WEATHER, Severity.LOW, " ", null)), guard)).hasMessageContaining("Опишите инцидент");

        service.record(request, incident(new Incident(IncidentType.WEATHER, Severity.LOW, "дождь", null)), guard);
        service.record(request, incident(new Incident(IncidentType.ATTACK, Severity.MEDIUM, "налёт",
                List.of(guard.userId(), guard.userId()))), guard);
        verify(status, never()).changeStatus(any(), eq(RequestStatus.DELAYED), any(), any(), any());

        service.record(request, incident(new Incident(IncidentType.ATTACK, Severity.CRITICAL, "бой", List.of())), guard);
        verify(status).changeStatus(eq(request), eq(RequestStatus.DELAYED), eq(ActorRole.SYSTEM), eq("Система"), any());

        request.changeStatus(RequestStatus.DELAYED);
        service.record(request, incident(new Incident(IncidentType.ATTACK, Severity.HIGH, "ещё", null)), guard);
        request.changeStatus(RequestStatus.READY);
        assertThatThrownBy(() -> service.record(request,
                incident(new Incident(IncidentType.ATTACK, Severity.HIGH, "ещё", null)), guard))
                .hasMessageContaining("текущем статусе");
    }

    @Test
    @DisplayName("FUNC-61 / UC-20 / FR-19 — запрос помощи: диспетчер или мастер, один запрос на инцидент")
    void recovery() {
        Event incident = new Event(UUID.randomUUID(), Kind.INCIDENT, guard.userId(), "Охрана", T0, 1, 1, null, "", null,
                new Incident(IncidentType.ATTACK, Severity.HIGH, "бой", List.of()));
        when(store.events(id)).thenReturn(List.of(incident));

        Recovery created = service.recover(request, incident.eventId(),
                new RecoveryInput(RecoveryKind.EVACUATION, " нужна эвакуация "), dispatcher);
        assertThat(created.detail()).isEqualTo("нужна эвакуация");
        verify(store).addRecovery(created);
        verify(audit).record(eq("TRIP_RECOVERY_REQUESTED"), eq(request), eq(dispatcher), any());
        service.recover(request, incident.eventId(), new RecoveryInput(RecoveryKind.SUPPORT, "help"), master);

        when(store.recoveries(id)).thenReturn(List.of(created));
        assertThat(service.recover(request, incident.eventId(),
                new RecoveryInput(RecoveryKind.SUPPORT, "ещё"), dispatcher)).isSameAs(created);

        assertThatThrownBy(() -> service.recover(request, incident.eventId(), new RecoveryInput(null, "x"), dispatcher))
                .hasMessageContaining("вид помощи");
        assertThatThrownBy(() -> service.recover(request, UUID.randomUUID(),
                new RecoveryInput(RecoveryKind.SUPPORT, "x"), dispatcher)).hasMessageContaining("не найдено");
        when(store.recoveries(id)).thenReturn(List.of());
        assertThatThrownBy(() -> service.recover(request, incident.eventId(),
                new RecoveryInput(RecoveryKind.SUPPORT, " "), dispatcher)).hasMessageContaining("Опишите требуемую помощь");
        assertThatThrownBy(() -> service.recover(request, incident.eventId(),
                new RecoveryInput(RecoveryKind.SUPPORT, "x"), guard)).isInstanceOf(AccessDeniedException.class);
    }

    // ---------------------------------------------------------------- reception

    private Delivery delivery(boolean intact, boolean matches) {
        return new Delivery(UUID.randomUUID(), master.userId(), "S-1", intact, matches, "Я", "", T0, 1, 1);
    }

    private void deliveredWithManifest(Delivery delivery) {
        request.changeStatus(RequestStatus.DELIVERED);
        when(preparation.delivery(id)).thenReturn(Optional.of(delivery));
        when(preparation.manifest(id)).thenReturn(Optional.of(new Manifest(List.of(
                new CargoItem("Вода", 5, "шт", "ящик", "S-1"), new CargoItem("Еда", 3, "шт", "ящик", "S-1")), null)));
    }

    @Test
    @DisplayName("FUNC-61 / UC-22 / FR-20 — приёмка без расхождений: примечание не обязательно")
    void receptionMatches() {
        deliveredWithManifest(delivery(true, true));

        Reception reception = service.receive(request, new ReceptionInput(List.of(5, 3), true, "S-1", null, false), keeper);

        assertThat(reception.matches()).isTrue();
        assertThat(reception.lines()).hasSize(2);
        assertThat(reception.noReceivingWarehouseKeeper()).isFalse();
        verify(store).addReception(id, reception);
        verify(audit).record(eq("TRIP_RECEPTION_COMPLETED"), eq(request), eq(keeper), any());
    }

    @Test
    @DisplayName("FUNC-61 / UC-22 / FR-20 — расхождение количества или пломбы требует причину")
    void receptionMismatch() {
        deliveredWithManifest(delivery(true, true));

        for (ReceptionInput bad : List.of(
                new ReceptionInput(List.of(4, 3), true, "S-1", null, false),
                new ReceptionInput(List.of(5, 3), false, "S-1", " ", false),
                new ReceptionInput(List.of(5, 3), true, "S-9", null, false))) {
            assertThatThrownBy(() -> service.receive(request, bad, keeper)).hasMessageContaining("причину расхождения");
        }
        Reception withNote = service.receive(request,
                new ReceptionInput(List.of(4, 3), true, "S-1", "утеряно", false), keeper);
        assertThat(withNote.matches()).isFalse();
        assertThat(withNote.note()).isEqualTo("утеряно");

        deliveredWithManifest(delivery(false, true));
        assertThat(service.receive(request, new ReceptionInput(List.of(5, 3), true, "S-1", "пломба", false), keeper)
                .matches()).isFalse();
        deliveredWithManifest(delivery(true, false));
        assertThat(service.receive(request, new ReceptionInput(List.of(5, 3), true, "S-1", "пломба", false), keeper)
                .matches()).isFalse();
    }

    @Test
    @DisplayName("FUNC-61 / UC-22 / FR-20 — приёмка: права, статус, повтор, отсутствие доставки или манифеста")
    void receptionPreconditions() {
        ReceptionInput ok = new ReceptionInput(List.of(5, 3), true, "S-1", null, true);

        assertThatThrownBy(() -> service.receive(request, ok, dispatcher)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.receive(request, ok, guard)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.receive(request, ok, keeper)).hasMessageContaining("текущем статусе");
        request.changeStatus(RequestStatus.DELIVERED);
        assertThatThrownBy(() -> service.receive(request,
                new ReceptionInput(List.of(5, 3), true, "S-1", null, false), master))
                .hasMessageContaining("отсутствие кладовщика");
        when(store.hasReception(id)).thenReturn(true);
        assertThatThrownBy(() -> service.receive(request, ok, keeper)).hasMessageContaining("уже завершена");
        when(store.hasReception(id)).thenReturn(false);
        assertThatThrownBy(() -> service.receive(request, ok, keeper)).hasMessageContaining("подтвердите доставку");
        when(preparation.delivery(id)).thenReturn(Optional.of(delivery(true, true)));
        assertThatThrownBy(() -> service.receive(request, ok, keeper)).hasMessageContaining("нужен манифест");
    }

    @Test
    @DisplayName("FUNC-61 / UC-22 / FR-20 — приёмка: количества по каждой позиции, состояние и номер пломбы")
    void receptionInputValidation() {
        deliveredWithManifest(delivery(true, true));

        for (List<Integer> bad : List.of(List.of(5), java.util.Arrays.asList(5, null), List.of(5, -1))) {
            assertThatThrownBy(() -> service.receive(request, new ReceptionInput(bad, true, "S-1", null, false), keeper))
                    .hasMessageContaining("по каждой позиции");
        }
        assertThatThrownBy(() -> service.receive(request, new ReceptionInput(null, true, "S-1", null, false), keeper))
                .hasMessageContaining("по каждой позиции");
        assertThatThrownBy(() -> service.receive(request, new ReceptionInput(List.of(5, 3), null, "S-1", null, false), keeper))
                .hasMessageContaining("состояние пломбы");
        assertThatThrownBy(() -> service.receive(request, new ReceptionInput(List.of(5, 3), true, " ", null, false), keeper))
                .hasMessageContaining("номер пломбы");
        assertThatThrownBy(() -> service.receive(request,
                new ReceptionInput(List.of(5, 3), true, "S".repeat(65), null, false), keeper))
                .hasMessageContaining("не более 64");
        Reception byMaster = service.receive(request, new ReceptionInput(List.of(5, 3), true, "S-1", null, true), master);
        assertThat(byMaster.noReceivingWarehouseKeeper()).isTrue();
    }

    // ---------------------------------------------------------------- web

    @Test
    @DisplayName("FUNC-61 / UC-15…24 / FR-24 — контроллер: делегирование сервисам, права и выгрузка отчёта")
    void controller() {
        RequestAccess access = mock(RequestAccess.class);
        TripOperationsService ops = mock(TripOperationsService.class);
        FinanceReportService finance = mock(FinanceReportService.class);
        TripOperationsController controller = new TripOperationsController(access, ops, store, finance);
        when(access.read(any(), any(), any())).thenReturn(request);
        when(access.lock(any(), any(), any())).thenReturn(request);

        controller.overview(id, null, http(master));
        controller.record(id, input(Kind.LOADED, T0), http(master));
        controller.quote(id, "MOJAVE_OUTPOST", http(master));
        controller.confirmToll(id, UUID.randomUUID(), new GateInput("X", null, null, null), http(master));
        controller.recover(id, UUID.randomUUID(), new RecoveryInput(RecoveryKind.SUPPORT, "x"), http(dispatcher));
        controller.receive(id, new ReceptionInput(List.of(), true, "S", null, false), http(keeper));
        controller.finance(id, http(dispatcher));
        controller.generateFinance(id, new FinanceInput(null, null, null, false), http(dispatcher));

        verify(ops).overview(request, master);
        verify(finance).overview(request, dispatcher);

        when(store.incidentNotices(ORG_ID)).thenReturn(List.of());
        assertThat(controller.incidentNotices(http(dispatcher))).isEmpty();
        assertThatThrownBy(() -> controller.incidentNotices(http(master))).isInstanceOf(AccessDeniedException.class);

        FinanceReport report = new FinanceReport(OffsetDateTime.now(), List.of(), BigDecimal.ONE);
        when(store.report(id)).thenReturn(Optional.of(report));
        var exported = controller.export(id, http(dispatcher));
        assertThat(exported.getBody()).isSameAs(report);
        assertThat(exported.getHeaders().getFirst("Content-Disposition")).contains(id.toString());
        when(store.report(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> controller.export(id, http(dispatcher)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> controller.export(id, http(master))).isInstanceOf(AccessDeniedException.class);

        assertThat(controller.badRequest(new IllegalArgumentException("a")).message()).isEqualTo("a");
        assertThat(controller.conflict(new StatusTransitionException("b")).message()).isEqualTo("b");
    }

    @Test
    @DisplayName("FUNC-61 / UC-18 — проверка суммы и валюты пошлины")
    void tollValidators() {
        assertThat(NcrCheckpointClient.validAmount(new BigDecimal("0"))).isTrue();
        assertThat(NcrCheckpointClient.validAmount(new BigDecimal("12.50"))).isTrue();
        assertThat(NcrCheckpointClient.validAmount(null)).isFalse();
        assertThat(NcrCheckpointClient.validAmount(new BigDecimal("-0.01"))).isFalse();
        assertThat(NcrCheckpointClient.validAmount(new BigDecimal("1.001"))).isFalse();
        assertThat(NcrCheckpointClient.validAmount(new BigDecimal("1000000001"))).isFalse();
        assertThat(NcrCheckpointClient.validCurrency("CAPS")).isTrue();
        assertThat(NcrCheckpointClient.validCurrency("caps")).isFalse();
        assertThat(NcrCheckpointClient.validCurrency("AB")).isFalse();
        assertThat(NcrCheckpointClient.validCurrency(null)).isFalse();
    }
}
