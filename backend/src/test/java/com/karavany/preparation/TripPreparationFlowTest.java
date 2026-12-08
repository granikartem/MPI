package com.karavany.preparation;

import com.karavany.audit.RequestAudit;
import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.Assignment;
import com.karavany.preparation.TripPreparation.CargoItem;
import com.karavany.preparation.TripPreparation.CrewMember;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.DeliveryInput;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.StaffMember;
import com.karavany.preparation.TripPreparation.SupplyBalance;
import com.karavany.preparation.TripPreparation.SupplyKind;
import com.karavany.preparation.TripPreparation.SupplyLine;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.SessionUser;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-60 / UC-8…14 / FR-8…13: подготовка рейса — команда, манифест, припасы, доставка и веб-слой. */
class TripPreparationFlowTest {

    private static final UUID ORG_ID = UUID.randomUUID();

    private final TripPreparationStore store = mock(TripPreparationStore.class);
    private final RequestReadinessGuard readiness = mock(RequestReadinessGuard.class);
    private final RequestStatusService status = mock(RequestStatusService.class);
    private final RequestAudit audit = mock(RequestAudit.class);
    private final TripPreparationService service = new TripPreparationService(store, readiness, status, audit);

    private final UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
    private final UserPrincipal keeper = TestData.principal(Role.WAREHOUSE_KEEPER, ORG_ID);
    private final UserPrincipal master = TestData.principal(Role.CARAVAN_MASTER, ORG_ID);
    private CaravanRequest request;

    @BeforeEach
    void setUp() {
        request = newRequest();
        when(readiness.missingRoles(any(), any())).thenReturn(List.of());
    }

    private static CaravanRequest newRequest() {
        CaravanRequest created = new CaravanRequest(TestData.organization(ORG_ID, "Орг"), "Primm", "Novac",
                LocalDate.of(2026, 12, 10), "ящики", 100, null);
        ReflectionTestUtils.setField(created, "id", UUID.randomUUID());
        return created;
    }

    private static StaffMember staff(UUID id, Role role, boolean active, UUID busy) {
        return new StaffMember(id, "Сотрудник", role, active, busy, busy == null ? null : RequestStatus.READY);
    }

    private static CargoItem cargo(String name, Integer quantity, String seal) {
        return new CargoItem(name, quantity, "шт", "ящик", seal);
    }

    private static MockHttpServletRequest http(UserPrincipal principal) {
        MockHttpServletRequest http = new MockHttpServletRequest();
        SessionUser.store(http.getSession(), principal);
        return http;
    }

    // ---------------------------------------------------------------- overview

    @Test
    @DisplayName("FUNC-60 / UC-8 / FR-8 — обзор подготовки: роли склада и диспетчера видят всё, посторонний — нет")
    void overviewAccess() {
        UUID guardId = UUID.randomUUID();
        UserPrincipal guard = new UserPrincipal(guardId, "g", "Охранник", Role.GUARD, ORG_ID, false);
        when(store.crew(request.getId())).thenReturn(List.of(
                new CrewMember(Role.GUARD, guardId, "Охранник", true, false)));
        when(store.reservedSupplies(request.getId())).thenReturn(Map.of(SupplyKind.WATER, 4));
        when(store.availableStock(ORG_ID, request.getId())).thenReturn(Map.of(SupplyKind.WATER, 10L));

        var asKeeper = service.overview(request, keeper);
        var asDispatcher = service.overview(request, dispatcher);
        var asCrew = service.overview(request, guard);

        SupplyBalance water = asKeeper.supplies().stream().filter(s -> s.kind() == SupplyKind.WATER).findFirst().orElseThrow();
        assertThat(water.reserved()).isEqualTo(4);
        assertThat(water.available()).isEqualTo(6);
        assertThat(asKeeper.manifest()).isNull();
        assertThat(asKeeper.delivery()).isNull();
        assertThat(asDispatcher.supplies()).allSatisfy(s -> assertThat(s.available()).isZero());
        assertThat(asCrew.team().crew()).hasSize(1);
        assertThatThrownBy(() -> service.overview(request, TestData.principal(Role.MEDIC, ORG_ID)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-60 / UC-13 / FR-11 — для отменённого рейса резерв возвращается на склад")
    void cancelledRequestReleasesReservation() {
        request.changeStatus(RequestStatus.CANCELLED);
        when(store.reservedSupplies(request.getId())).thenReturn(Map.of(SupplyKind.FOOD, 3));
        when(store.availableStock(ORG_ID, request.getId())).thenReturn(Map.of(SupplyKind.FOOD, 7L));

        var overview = service.overview(request, keeper);

        assertThat(overview.supplies()).filteredOn(s -> s.kind() == SupplyKind.FOOD)
                .singleElement().satisfies(s -> assertThat(s.available()).isEqualTo(7));
    }

    @Test
    @DisplayName("FUNC-60 / UC-9 / FR-9 — список сотрудников запрашивается для организации заявки")
    void staffDelegatesToStore() {
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(staff(UUID.randomUUID(), Role.GUARD, true, null)));

        assertThat(service.staff(request)).hasSize(1);
    }

    // ---------------------------------------------------------------- team

    @Test
    @DisplayName("FUNC-60 / UC-9 / FR-9 — команда сохраняется: по одному на ключевую роль и доп. охрана")
    void saveTeamHappyPath() {
        UUID masterId = UUID.randomUUID();
        UUID guardId = UUID.randomUUID();
        UUID extraId = UUID.randomUUID();
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(
                staff(masterId, Role.CARAVAN_MASTER, true, null),
                staff(guardId, Role.GUARD, true, null),
                staff(extraId, Role.GUARD, true, null)));
        List<Assignment> team = List.of(new Assignment(Role.CARAVAN_MASTER, masterId, false),
                new Assignment(Role.GUARD, guardId, false), new Assignment(Role.GUARD, extraId, true));

        service.saveTeam(request, team, dispatcher);

        verify(store).lockStaff(eq(ORG_ID), anyList());
        verify(store).saveCrew(request.getId(), team);
        verify(audit).record(eq("TRIP_CREW_CHANGED"), eq(request), eq(dispatcher), any());
    }

    @Test
    @DisplayName("FUNC-60 / UC-9 / FR-9 — некорректные назначения отклоняются до записи")
    void saveTeamRejectsInvalidAssignments() {
        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> service.saveTeam(request, null, dispatcher)).hasMessageContaining("Укажите назначения");
        for (List<Assignment> bad : List.of(
                java.util.Arrays.asList((Assignment) null),
                List.of(new Assignment(Role.GUARD, null, false)),
                List.of(new Assignment(null, id, false)),
                List.of(new Assignment(Role.DISPATCHER, id, false)),
                List.of(new Assignment(Role.GUARD, id, false), new Assignment(Role.MEDIC, id, false)))) {
            assertThatThrownBy(() -> service.saveTeam(request, bad, dispatcher))
                    .hasMessageContaining("роль и уникального сотрудника");
        }
        for (List<Assignment> bad : List.of(
                List.of(new Assignment(Role.GUARD, id, false), new Assignment(Role.GUARD, UUID.randomUUID(), false)),
                List.of(new Assignment(Role.MEDIC, id, true)))) {
            assertThatThrownBy(() -> service.saveTeam(request, bad, dispatcher))
                    .hasMessageContaining("один сотрудник");
        }
        verify(store, never()).saveCrew(any(), anyList());
    }

    @Test
    @DisplayName("FUNC-60 / UC-9 / FR-9 — недоступный и занятый сотрудник, этап не подготовки")
    void saveTeamRejectsUnavailableStaff() {
        UUID id = UUID.randomUUID();
        List<Assignment> team = List.of(new Assignment(Role.GUARD, id, false));

        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of());
        assertThatThrownBy(() -> service.saveTeam(request, team, dispatcher)).hasMessageContaining("недоступен");
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(staff(id, Role.MEDIC, true, null)));
        assertThatThrownBy(() -> service.saveTeam(request, team, dispatcher)).hasMessageContaining("недоступен");
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(staff(id, Role.GUARD, false, null)));
        assertThatThrownBy(() -> service.saveTeam(request, team, dispatcher)).hasMessageContaining("недоступен");
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(staff(id, Role.GUARD, true, UUID.randomUUID())));
        assertThatThrownBy(() -> service.saveTeam(request, team, dispatcher))
                .isInstanceOf(StatusTransitionException.class).hasMessageContaining("уже назначен");

        request.changeStatus(RequestStatus.EN_ROUTE);
        assertThatThrownBy(() -> service.saveTeam(request, team, dispatcher))
                .isInstanceOf(StatusTransitionException.class).hasMessageContaining("этапе подготовки");
    }

    @Test
    @DisplayName("FUNC-60 / UC-9 — рейс, начатый до внедрения системы, с неполной командой можно достроить")
    void legacyRequestMayCompleteTeam() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        ReflectionTestUtils.setField(request, "legacyInProgress", true);
        when(readiness.missingRoles(any(), any())).thenReturn(List.of(Role.MEDIC));
        UUID id = UUID.randomUUID();
        when(store.staff(ORG_ID, request.getId())).thenReturn(List.of(staff(id, Role.MEDIC, true, null)));

        service.saveTeam(request, List.of(new Assignment(Role.MEDIC, id, false)), dispatcher);

        verify(store).saveCrew(eq(request.getId()), anyList());
    }

    // ---------------------------------------------------------------- manifest

    @Test
    @DisplayName("FUNC-60 / UC-12 / FR-12 — манифест нормализуется и сохраняется, пломбы попадают в аудит")
    void saveManifest() {
        Manifest saved = service.saveManifest(request,
                new Manifest(List.of(cargo(" Патроны ", 3, "S-1"), cargo("Вода", 1, "S-1")), " заметка "), keeper);

        assertThat(saved.items().get(0).name()).isEqualTo("Патроны");
        assertThat(saved.note()).isEqualTo("заметка");
        verify(store).saveManifest(request.getId(), saved);
        verify(audit).record(eq("CARGO_MANIFEST_SAVED"), eq(request), eq(keeper), any());
    }

    @Test
    @DisplayName("FUNC-60 / UC-12 / FR-12 — манифест: пустой, нулевое количество, пустые и слишком длинные поля")
    void saveManifestValidation() {
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(null, null), keeper))
                .hasMessageContaining("хотя бы одна позиция");
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(), null), keeper))
                .hasMessageContaining("хотя бы одна позиция");
        assertThatThrownBy(() -> service.saveManifest(request,
                new Manifest(java.util.Arrays.asList((CargoItem) null), null), keeper))
                .hasMessageContaining("целым положительным");
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(cargo("x", 0, "S")), null), keeper))
                .hasMessageContaining("целым положительным");
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(cargo("x", null, "S")), null), keeper))
                .hasMessageContaining("целым положительным");
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(cargo(" ", 1, "S")), null), keeper))
                .hasMessageContaining("Наименование");
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(cargo("x", 1, null)), null), keeper))
                .hasMessageContaining("Номер пломбы");
        assertThatThrownBy(() -> service.saveManifest(request,
                new Manifest(List.of(cargo("x", 1, "S")), "я".repeat(2001)), keeper))
                .hasMessageContaining("до 2000 символов");
        request.changeStatus(RequestStatus.EN_ROUTE);
        assertThatThrownBy(() -> service.saveManifest(request, new Manifest(List.of(cargo("x", 1, "S")), null), keeper))
                .isInstanceOf(StatusTransitionException.class);
    }

    @Test
    @DisplayName("FUNC-60 / UC-12 — рейс «в пути» без манифеста (перенесённый) можно дополнить манифестом")
    void legacyRequestMayAddManifest() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        ReflectionTestUtils.setField(request, "legacyInProgress", true);

        service.saveManifest(request, new Manifest(List.of(cargo("x", 1, "S")), null), keeper);

        verify(store).saveManifest(eq(request.getId()), any());
    }

    // ---------------------------------------------------------------- supplies

    @Test
    @DisplayName("FUNC-60 / UC-13 / FR-11 — резерв сохраняет только положительные количества")
    void reserveSupplies() {
        when(store.availableStock(ORG_ID, request.getId())).thenReturn(Map.of(SupplyKind.WATER, 10L));

        service.reserve(request, List.of(new SupplyLine(SupplyKind.WATER, 5), new SupplyLine(SupplyKind.FOOD, 0)), keeper);

        verify(store).lockStock(ORG_ID);
        verify(store).saveSupplies(request.getId(), List.of(new SupplyLine(SupplyKind.WATER, 5)));
        verify(audit).record(eq("TRIP_SUPPLIES_RESERVED"), eq(request), eq(keeper), any());
    }

    @Test
    @DisplayName("FUNC-60 / UC-13 / FR-11 — резерв: не указано, дубль категории, отрицательное, этап не подготовки")
    void reserveValidation() {
        assertThatThrownBy(() -> service.reserve(request, null, keeper)).hasMessageContaining("Укажите количества");
        assertThatThrownBy(() -> service.reserve(request, List.of(new SupplyLine(SupplyKind.WATER, 1),
                new SupplyLine(SupplyKind.WATER, 2)), keeper)).hasMessageContaining("несколько раз");
        assertThatThrownBy(() -> service.reserve(request, List.of(new SupplyLine(SupplyKind.WATER, -1)), keeper))
                .hasMessageContaining("не меньше 0");
        assertThatThrownBy(() -> service.reserve(request, java.util.Arrays.asList((SupplyLine) null), keeper))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reserve(request, List.of(new SupplyLine(null, 1)), keeper))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.reserve(request, List.of(new SupplyLine(SupplyKind.WATER, null)), keeper))
                .isInstanceOf(IllegalArgumentException.class);
        request.changeStatus(RequestStatus.DELIVERED);
        assertThatThrownBy(() -> service.reserve(request, List.of(), keeper))
                .isInstanceOf(StatusTransitionException.class);
    }

    @Test
    @DisplayName("FUNC-60 / UC-13 / FR-11 — приём на склад: положительное количество, иначе ошибка")
    void receiveStock() {
        service.receiveStock(request, new SupplyLine(SupplyKind.MEDICAL, 5), keeper);

        verify(store).receiveStock(eq(ORG_ID), eq(new SupplyLine(SupplyKind.MEDICAL, 5)));
        verify(audit).record(eq("SUPPLY_STOCK_RECEIVED"), eq(request), eq(keeper), any());
        assertThatThrownBy(() -> service.receiveStock(request, new SupplyLine(SupplyKind.MEDICAL, 0), keeper))
                .hasMessageContaining("не меньше 1");
    }

    // ---------------------------------------------------------------- delivery

    private DeliveryInput input(UUID eventId, String seal, Boolean intact) {
        return new DeliveryInput(eventId, seal, intact, " Получатель ", null,
                OffsetDateTime.parse("2026-12-10T12:00:00Z"), 36.1, -115.2);
    }

    @Test
    @DisplayName("FUNC-60 / UC-14 / FR-13 — доставка: проверка пломбы, подтверждение статуса и аудит")
    void deliverSuccessAndSealMismatch() {
        request.changeStatus(RequestStatus.EN_ROUTE);
        when(store.manifest(request.getId())).thenReturn(Optional.of(new Manifest(List.of(cargo("x", 1, "S-1")), null)));
        when(store.insertDelivery(eq(request.getId()), any())).thenReturn(true);

        Delivery matching = service.deliver(request, input(UUID.randomUUID(), "S-1", true), master);
        Delivery different = service.deliver(request, input(UUID.randomUUID(), "S-2", false), master);

        assertThat(matching.sealMatches()).isTrue();
        assertThat(matching.recipient()).isEqualTo("Получатель");
        assertThat(different.sealMatches()).isFalse();
        verify(status).confirmDelivery(request, master.fullName(), "Груз передан, пломба цела");
        verify(status).confirmDelivery(request, master.fullName(), "Груз передан, зафиксировано расхождение по пломбе");
    }

    @Test
    @DisplayName("FUNC-60 / UC-14 / FR-13 — повтор того же события идемпотентен, чужое событие отклоняется")
    void deliverIdempotency() {
        UUID eventId = UUID.randomUUID();
        Delivery saved = new Delivery(eventId, master.userId(), "S-1", true, true, "Я", "", OffsetDateTime.now(), 1, 1);
        when(store.delivery(request.getId())).thenReturn(Optional.of(saved));

        assertThat(service.deliver(request, input(eventId, "S-1", true), master)).isSameAs(saved);
        assertThatThrownBy(() -> service.deliver(request, input(UUID.randomUUID(), "S-1", true), master))
                .hasMessageContaining("уже зарегистрирована");
        verify(readiness, org.mockito.Mockito.times(2)).requireAssignedMaster(request, master.userId());
    }

    @Test
    @DisplayName("FUNC-60 / UC-14 / FR-13 — доставка: не в пути, нет манифеста, занятый идентификатор события")
    void deliverRejections() {
        DeliveryInput data = input(UUID.randomUUID(), "S-1", true);
        assertThatThrownBy(() -> service.deliver(request, data, master)).hasMessageContaining("только для рейса в пути");
        request.changeStatus(RequestStatus.EN_ROUTE);
        assertThatThrownBy(() -> service.deliver(request, data, master)).hasMessageContaining("нужен манифест");
        when(store.manifest(request.getId())).thenReturn(Optional.of(new Manifest(List.of(cargo("x", 1, "S-1")), null)));
        when(store.insertDelivery(eq(request.getId()), any())).thenReturn(false);
        assertThatThrownBy(() -> service.deliver(request, data, master)).hasMessageContaining("уже использован");
        verify(status, never()).confirmDelivery(any(), any(), any());
    }

    @Test
    @DisplayName("FUNC-60 / UC-14 / FR-13 — проверка данных доставки: обязательные поля, длина, координаты")
    void verifyDeliveryValidation() {
        Manifest manifest = new Manifest(List.of(cargo("x", 1, "S-1")), null);
        UUID actor = UUID.randomUUID();
        UUID event = UUID.randomUUID();
        OffsetDateTime at = OffsetDateTime.now();

        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(null, "S-1", true, "Я", null, at, 1.0, 1.0), actor, manifest))
                .hasMessageContaining("идентификатор события");
        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(event, "S-1", true, "Я", null, null, 1.0, 1.0), actor, manifest))
                .hasMessageContaining("идентификатор события");
        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(event, "S-1", null, "Я", null, at, 1.0, 1.0), actor, manifest))
                .hasMessageContaining("идентификатор события");
        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(event, " ", true, "Я", null, at, 1.0, 1.0), actor, manifest))
                .hasMessageContaining("Номер пломбы");
        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(event, "S-1", true, " ", null, at, 1.0, 1.0), actor, manifest))
                .hasMessageContaining("Получатель");
        for (Double bad : new Double[]{null, Double.NaN, 91.0, -91.0}) {
            assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                    new DeliveryInput(event, "S-1", true, "Я", null, at, bad, 1.0), actor, manifest))
                    .hasMessageContaining("широту");
        }
        assertThatThrownBy(() -> TripPreparationService.verifyDelivery(
                new DeliveryInput(event, "S-1", true, "Я", null, at, 1.0, 181.0), actor, manifest))
                .hasMessageContaining("долготу");
    }

    // ---------------------------------------------------------------- web

    @Test
    @DisplayName("FUNC-60 / UC-8…14 / FR-24 — контроллер подготовки: роли и делегирование сервису")
    void controllerRolesAndDelegation() {
        RequestAccess access = mock(RequestAccess.class);
        TripPreparationService mockedService = mock(TripPreparationService.class);
        TripPreparationController controller = new TripPreparationController(access, mockedService);
        UUID id = request.getId();
        when(access.read(any(), any(), any())).thenReturn(request);
        when(access.lock(any(), any(), any())).thenReturn(request);

        controller.overview(id, null, http(dispatcher));
        controller.staff(id, http(dispatcher));
        controller.saveTeam(id, List.of(), http(dispatcher));
        controller.saveManifest(id, new Manifest(List.of(), null), http(keeper));
        controller.reserve(id, List.of(), http(keeper));
        controller.receive(id, new SupplyLine(SupplyKind.WATER, 1), http(keeper));
        controller.deliver(id, input(UUID.randomUUID(), "S", true), http(master));

        verify(mockedService).staff(request);
        verify(mockedService).saveTeam(request, List.of(), dispatcher);
        assertThatThrownBy(() -> controller.staff(id, http(keeper))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.saveTeam(id, List.of(), http(keeper))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.saveManifest(id, new Manifest(List.of(), null), http(dispatcher)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.reserve(id, List.of(), http(dispatcher))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.receive(id, new SupplyLine(SupplyKind.WATER, 1), http(dispatcher)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> controller.deliver(id, input(UUID.randomUUID(), "S", true), http(keeper)))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(controller.badRequest(new IllegalArgumentException("a")).message()).isEqualTo("a");
        assertThat(controller.conflict(new StatusTransitionException("b")).message()).isEqualTo("b");
    }

    @Test
    @DisplayName("FUNC-60 / UC-9 / FR-24 — список сотрудников организации доступен только диспетчеру")
    void staffControllerIsDispatcherOnly() {
        StaffController controller = new StaffController(store);
        when(store.staff(ORG_ID, null)).thenReturn(List.of(staff(UUID.randomUUID(), Role.GUARD, true, null)));

        assertThat(controller.staff(http(dispatcher))).hasSize(1);
        assertThatThrownBy(() -> controller.staff(http(keeper))).isInstanceOf(AccessDeniedException.class);
    }
}
