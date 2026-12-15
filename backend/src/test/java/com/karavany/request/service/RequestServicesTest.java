package com.karavany.request.service;

import com.karavany.testsupport.TestAudit;
import com.karavany.audit.AuditEvent;
import com.karavany.audit.AuditEventRepository;
import com.karavany.audit.RequestAudit;
import com.karavany.operations.TripOperationsStore;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparationStore;
import com.karavany.request.domain.ActorRole;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.domain.RequestStatusHistory;
import com.karavany.request.repository.CaravanRequestRepository;
import com.karavany.request.repository.RequestStatusHistoryRepository;
import com.karavany.request.service.RequestService.RouteSelection;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskResult;
import com.karavany.risk.RiskService;
import com.karavany.route.domain.Route;
import com.karavany.route.service.RoutePlanner;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-51…FUNC-54 / UC-1, UC-2, UC-12: сервисы заявки на перевозку. */
class RequestServicesTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private final CaravanRequestRepository requests = mock(CaravanRequestRepository.class);
    private final OrganizationRepository organizations = mock(OrganizationRepository.class);
    private final RoutePlanner planner = mock(RoutePlanner.class);
    private final EtaService eta = mock(EtaService.class);
    private final RiskService risk = mock(RiskService.class);
    private final RequestStatusService status = mock(RequestStatusService.class);
    private final RequestAudit audit = mock(RequestAudit.class);
    private final RequestService service = new RequestService(requests, organizations, planner, eta, risk, status, audit);

    private final Organization org = TestData.organization(ORG_ID, "Crimson");
    private final Route route = new Route("RT-1", "Primm → Novac", true);
    private final UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);

    @BeforeEach
    void setUp() {
        when(organizations.findById(ORG_ID)).thenReturn(Optional.of(org));
        when(planner.select(any(), any(), any(), any(), any(), any())).thenReturn(route);
        when(eta.computeHours(route)).thenReturn(6.5);
        when(risk.calculate(any(), anyInt())).thenReturn(
                new RiskResult(70, "OK", "Усилить охрану", "now", 5, 30, 40, List.of()));
        when(requests.saveAndFlush(any(CaravanRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(requests.save(any(CaravanRequest.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private CaravanRequest draft() {
        CaravanRequest request = new CaravanRequest(org, "Primm", "Novac", LocalDate.of(2026, 12, 10), "Груз", 500, route);
        ReflectionTestUtils.setField(request, "id", UUID.randomUUID());
        return request;
    }

    private static RouteSelection selection() {
        return new RouteSelection(UUID.randomUUID(), null, null, LocalTime.of(8, 0));
    }

    // ---------- RequestService ----------

    @Test
    @DisplayName("FUNC-51 / UC-1 / FR-1 — заявка создаётся с маршрутом, ETA, риском, историей и аудитом")
    void createsRequest() {
        CaravanRequest created = service.create(ORG_ID, " Primm ", " Novac ", LocalDate.of(2026, 12, 10),
                "Инструменты", 500, selection(), dispatcher);

        assertThat(created.getOrigin()).isEqualTo("Primm");
        assertThat(created.getDestination()).isEqualTo("Novac");
        assertThat(created.getEtaHours()).isEqualTo(6.5);
        assertThat(created.getRiskScore()).isEqualTo(70);
        assertThat(created.getDepartureTime()).isEqualTo(LocalTime.of(8, 0));
        verify(status).recordCreation(created);
        verify(audit).record(eq("REQUEST_CREATED"), eq(created), eq(dispatcher), any());
    }

    @Test
    @DisplayName("FUNC-51 / UC-1 / FR-1 — неизвестная организация и пустая дата отправки отклоняются")
    void createValidation() {
        assertThatThrownBy(() -> service.create(UUID.randomUUID(), "A", "B", LocalDate.now(), "x", 0,
                selection(), dispatcher)).hasMessage("Организация не найдена");
        assertThatThrownBy(() -> service.create(ORG_ID, "A", "B", null, "x", 0, selection(), dispatcher))
                .hasMessage("Укажите дату отправки");
    }

    @Test
    @DisplayName("FUNC-51 / UC-1 / FR-1 — описание груза: 2000 символов принимается, 2001 отклоняется до записи маршрута")
    void cargoDescriptionLengthBoundary() {
        assertThat(service.create(ORG_ID, "A", "B", LocalDate.now(), "Я".repeat(2000), 0, selection(), dispatcher))
                .isNotNull();

        assertThatThrownBy(() -> service.create(ORG_ID, "A", "B", LocalDate.now(), "Я".repeat(2001), 0,
                selection(), dispatcher))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Описание груза не должно превышать 2000 символов");
        verify(planner, times(1)).select(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("FUNC-51 / UC-1 / FR-1 — список заявок берётся по организации")
    void listsByOrganization() {
        var one = draft();
        when(requests.findByOrganization_IdOrderByCreatedAtDesc(ORG_ID)).thenReturn(List.of(one));

        assertThat(service.findByOrganization(ORG_ID)).containsExactly(one);
    }

    @Test
    @DisplayName("FUNC-52 / UC-5 / FR-1 — смена маршрута на этапе подготовки пересчитывает ETA и риск")
    void updatesRoute() {
        CaravanRequest request = draft();

        service.updateRoute(request, selection(), dispatcher);

        assertThat(request.getEtaHours()).isEqualTo(6.5);
        verify(audit).record(eq("REQUEST_ROUTE_CHANGED"), eq(request), eq(dispatcher), any());
        verify(risk).saveAssessment(any(), any());
    }

    @Test
    @DisplayName("FUNC-52 / UC-5 / FR-2 — после выхода на маршрут менять маршрут и ценность нельзя")
    void preparationStageIsRequired() {
        CaravanRequest request = draft();
        request.changeStatus(RequestStatus.EN_ROUTE);

        assertThatThrownBy(() -> service.updateRoute(request, selection(), dispatcher))
                .isInstanceOf(StatusTransitionException.class);
        assertThatThrownBy(() -> service.updateCargoValue(request, 10, dispatcher))
                .isInstanceOf(StatusTransitionException.class);
    }

    @Test
    @DisplayName("FUNC-53 / UC-12 / FR-14 — изменение ценности пересчитывает риск; то же значение ничего не делает")
    void cargoValueChangeRecalculatesRisk() {
        CaravanRequest request = draft();

        service.updateCargoValue(request, 500, dispatcher);
        verify(audit, never()).record(any(), any(), any(), any());

        service.updateCargoValue(request, 9000, dispatcher);

        assertThat(request.getCargoValueCaps()).isEqualTo(9000);
        verify(risk).calculate(route, 9000);
        verify(audit).record(eq("CARGO_VALUE_CHANGED"), eq(request), eq(dispatcher), any());
    }

    @Test
    @DisplayName("FUNC-53 / UC-7 / FR-6 — расчёт без маршрута отклоняется; очистка риска удаляет оценки")
    void riskRecalculationAndClearing() {
        CaravanRequest noRoute = new CaravanRequest(org, "A", "B", LocalDate.now(), "x", 0, null);
        assertThatThrownBy(() -> service.recalculateRisk(noRoute)).hasMessage("Выберите маршрут для расчёта риска");

        CaravanRequest request = draft();
        request.applyRisk(70, "OK", "r");
        service.clearRisk(request);

        assertThat(request.getRiskScore()).isNull();
        assertThat(request.getRiskStatus()).isEqualTo("NA");
        verify(risk).deleteAssessments(request.getId());
        UUID id = UUID.randomUUID();
        var assessment = mock(RiskAssessment.class);
        when(risk.latestAssessment(id)).thenReturn(Optional.of(assessment));
        assertThat(service.latestRiskAssessment(id)).containsSame(assessment);
    }

    // ---------- RequestStatusService ----------

    private final CaravanRequestRepository statusRequests = mock(CaravanRequestRepository.class);
    private final RequestStatusHistoryRepository history = mock(RequestStatusHistoryRepository.class);
    private final AuditEventRepository auditEvents = mock(AuditEventRepository.class);
    private final RequestReadinessGuard readiness = mock(RequestReadinessGuard.class);
    private final RequestStatusService statusService =
            new RequestStatusService(statusRequests, history, TestAudit.log(auditEvents), readiness);

    @Test
    @DisplayName("FUNC-54 / UC-2 / FR-3 — допустимый переход сохраняет заявку, историю и аудит")
    void changesStatus() {
        CaravanRequest request = draft();
        when(statusRequests.save(request)).thenReturn(request);

        statusService.changeStatus(request, RequestStatus.READY, ActorRole.DISPATCHER, " Кассандра ", " готово ");

        assertThat(request.getStatus()).isEqualTo(RequestStatus.READY);
        ArgumentCaptor<RequestStatusHistory> entry = ArgumentCaptor.forClass(RequestStatusHistory.class);
        verify(history).saveAndFlush(entry.capture());
        assertThat(entry.getValue().getFromStatus()).isEqualTo(RequestStatus.DRAFT);
        assertThat(entry.getValue().getActorName()).isEqualTo("Кассандра");
        assertThat(entry.getValue().getReason()).isEqualTo("готово");
        verify(auditEvents).save(any(AuditEvent.class));
    }

    @Test
    @DisplayName("FUNC-54 / UC-2 / FR-2 — недопустимые переходы, чужая роль, отсутствие причины и блокировка отклоняются")
    void statusRejections() {
        CaravanRequest request = draft();

        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.DRAFT, ActorRole.DISPATCHER, "a", null))
                .hasMessageContaining("уже находится");
        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.DELIVERED, ActorRole.DISPATCHER, "a", null))
                .hasMessageContaining("Недопустимый переход");
        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.READY, ActorRole.CARAVAN_MASTER, "a", null))
                .hasMessageContaining("не может выполнить");

        when(readiness.blockerFor(request, RequestStatus.READY)).thenReturn("Назначьте команду");
        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.READY, ActorRole.DISPATCHER, "a", null))
                .hasMessage("Назначьте команду");

        request.changeStatus(RequestStatus.EN_ROUTE);
        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.DELAYED, ActorRole.SYSTEM, "s", " "))
                .hasMessageContaining("нужно указать причину");

        request.changeStatus(RequestStatus.CLOSED);
        assertThatThrownBy(() -> statusService.changeStatus(request, RequestStatus.READY, ActorRole.DISPATCHER, "a", null))
                .hasMessageContaining("финальный");
    }

    @Test
    @DisplayName("FUNC-54 / UC-2 / FR-2 — причина смены статуса: 1000 символов принимается, 1001 отклоняется как ошибка запроса")
    void reasonLengthBoundary() {
        CaravanRequest request = draft();
        when(statusRequests.save(any(CaravanRequest.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(statusService.changeStatus(request, RequestStatus.CANCELLED, ActorRole.DISPATCHER, "a",
                "Я".repeat(1000)).getStatus()).isEqualTo(RequestStatus.CANCELLED);

        CaravanRequest other = draft();
        assertThatThrownBy(() -> statusService.changeStatus(other, RequestStatus.CANCELLED, ActorRole.DISPATCHER, "a",
                "Я".repeat(1001)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Причина не должна превышать 1000 символов");
        assertThat(other.getStatus()).isEqualTo(RequestStatus.DRAFT);
    }

    @Test
    @DisplayName("FUNC-54 / UC-14 / FR-15 — подтверждение доставки идёт мимо блокировки и не пишет аудит смены статуса")
    void confirmsDelivery() {
        CaravanRequest request = draft();
        request.changeStatus(RequestStatus.EN_ROUTE);
        when(statusRequests.save(request)).thenReturn(request);
        when(readiness.blockerFor(any(), any())).thenReturn("Заполните подтверждение доставки");

        statusService.confirmDelivery(request, "Мастер", null);

        assertThat(request.getStatus()).isEqualTo(RequestStatus.DELIVERED);
        verify(auditEvents, never()).save(any());
    }

    @Test
    @DisplayName("FUNC-54 / UC-2 / FR-3 — история, создание и доступные переходы с причиной блокировки")
    void historyCreationAndAvailableTransitions() {
        CaravanRequest request = draft();
        when(readiness.blockerFor(request, RequestStatus.READY)).thenReturn("Назначьте команду");

        statusService.recordCreation(request);
        var transitions = statusService.availableTransitions(request);
        statusService.history(request.getId());

        verify(history).save(any(RequestStatusHistory.class));
        verify(history).findByRequest_IdOrderByOccurredAtAsc(request.getId());
        assertThat(transitions).extracting(RequestStatusService.AvailableTransition::to)
                .containsExactly(RequestStatus.READY, RequestStatus.CANCELLED);
        assertThat(transitions.get(0).blockedReason()).isEqualTo("Назначьте команду");
        assertThat(transitions.get(1).blockedReason()).isNull();
    }

    // ---------- RequestReadinessGuard и RequestAccess ----------

    private final TripPreparationStore preparation = mock(TripPreparationStore.class);
    private final TripOperationsStore operations = mock(TripOperationsStore.class);
    private final RequestReadinessGuard guard = new RequestReadinessGuard(preparation, operations);

    @Test
    @DisplayName("FUNC-54 / UC-9 / FR-10 — выход на маршрут блокируется до команды, манифеста и припасов")
    void readinessBlockers() {
        CaravanRequest request = draft();
        UUID id = request.getId();
        var master = new CrewMember(Role.CARAVAN_MASTER, UUID.randomUUID(), "Мастер", true, false);
        var guardMember = new CrewMember(Role.GUARD, UUID.randomUUID(), "Охрана", true, false);

        when(preparation.crew(id)).thenReturn(List.of());
        assertThat(guard.blockerFor(request, RequestStatus.EN_ROUTE)).startsWith("Назначьте обязательные роли");

        when(preparation.crew(id)).thenReturn(List.of(master, guardMember));
        when(preparation.manifest(id)).thenReturn(Optional.empty());
        assertThat(guard.blockerFor(request, RequestStatus.READY)).isEqualTo("Сохраните груз-манифест с пломбой");

        when(preparation.manifest(id)).thenReturn(Optional.of(new Manifest(List.of(), "")));
        when(preparation.reservedSupplies(id)).thenReturn(new EnumMap<>(SupplyKind.class));
        assertThat(guard.blockerFor(request, RequestStatus.EN_ROUTE)).isEqualTo("Зарезервируйте припасы");

        var supplies = new EnumMap<SupplyKind, Integer>(SupplyKind.class);
        supplies.put(SupplyKind.WATER, 1);
        when(preparation.reservedSupplies(id)).thenReturn(supplies);
        assertThat(guard.blockerFor(request, RequestStatus.EN_ROUTE)).isNull();
        assertThat(guard.blockerFor(request, RequestStatus.DELIVERED)).contains("подтверждение доставки");
        assertThat(guard.blockerFor(request, RequestStatus.CANCELLED)).isNull();
    }

    @Test
    @DisplayName("FUNC-54 / UC-14 / FR-17 — закрытие рейса ждёт сверку манифеста; возобновление движения не требует манифеста")
    void closingAndResumingRules() {
        CaravanRequest request = draft();
        UUID id = request.getId();
        var delivery = new Delivery(UUID.randomUUID(), UUID.randomUUID(), "S", true, true, "p", "", OffsetDateTime.now(), 0, 0);
        when(preparation.delivery(id)).thenReturn(Optional.of(delivery));
        when(operations.hasReception(id)).thenReturn(false);
        assertThat(guard.blockerFor(request, RequestStatus.CLOSED)).isEqualTo("Завершите сверку манифеста при приёмке");
        when(operations.hasReception(id)).thenReturn(true);
        assertThat(guard.blockerFor(request, RequestStatus.CLOSED)).isNull();

        request.changeStatus(RequestStatus.DELAYED);
        when(preparation.crew(id)).thenReturn(List.of(
                new CrewMember(Role.CARAVAN_MASTER, UUID.randomUUID(), "М", true, false),
                new CrewMember(Role.GUARD, UUID.randomUUID(), "Г", true, false)));
        assertThat(guard.blockerFor(request, RequestStatus.EN_ROUTE)).isNull();
    }

    @Test
    @DisplayName("FUNC-54 / UC-9 / FR-10 — требуется ли медик, определяет риск; лишняя охрана не заменяет капитана")
    void missingRolesDependOnRisk() {
        CaravanRequest request = draft();
        request.applyRisk(90, "OK", "r");
        var master = new CrewMember(Role.CARAVAN_MASTER, UUID.randomUUID(), "М", true, false);
        var extraGuard = new CrewMember(Role.GUARD, UUID.randomUUID(), "Г", true, true);

        assertThat(guard.missingRoles(request, List.of(master, extraGuard))).contains(Role.GUARD);
        assertThat(guard.missingRoles(request, List.of(master))).isNotEmpty();
    }

    @Test
    @DisplayName("FUNC-54 / UC-16 / FR-18 — действие доступно только назначенному активному караван-мастеру")
    void assignedMasterIsRequired() {
        CaravanRequest request = draft();
        UUID masterId = UUID.randomUUID();
        when(preparation.crew(request.getId())).thenReturn(List.of(
                new CrewMember(Role.CARAVAN_MASTER, masterId, "М", true, false)));

        guard.requireAssignedMaster(request, masterId);
        assertThatThrownBy(() -> guard.requireAssignedMaster(request, UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-54 / UC-1 / FR-24 — доступ к рейсу идёт через организацию сессии; чужой рейс — 404")
    void requestAccessScopesByOrganization() {
        var repository = mock(CaravanRequestRepository.class);
        var access = new RequestAccess(repository);
        CaravanRequest request = draft();
        when(repository.findByIdAndOrganization_Id(request.getId(), ORG_ID)).thenReturn(Optional.of(request));
        when(repository.lockForUpdate(request.getId(), ORG_ID)).thenReturn(Optional.of(request));

        assertThat(access.read(request.getId(), dispatcher, null)).isSameAs(request);
        assertThat(access.lock(request.getId(), dispatcher, null)).isSameAs(request);
        assertThatThrownBy(() -> access.read(UUID.randomUUID(), dispatcher, null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> access.lock(UUID.randomUUID(), dispatcher, null))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> access.read(request.getId(), dispatcher, UUID.randomUUID()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-54 / UC-1 / FR-35 — запись аудита заявки содержит рейс и автора")
    void requestAuditContainsRequestAndActor() {
        var events = mock(AuditEventRepository.class);
        CaravanRequest request = draft();

        new RequestAudit(TestAudit.log(events)).record("TEST", request, dispatcher, java.util.Map.of("k", "v"));

        ArgumentCaptor<AuditEvent> captor = ArgumentCaptor.forClass(AuditEvent.class);
        verify(events).save(captor.capture());
        assertThat(captor.getValue().getDetails()).containsEntry("k", "v")
                .containsEntry("requestId", request.getId()).containsEntry("actorName", dispatcher.fullName());
        assertThat(captor.getValue().getOrganizationId()).isEqualTo(ORG_ID);
    }
}
