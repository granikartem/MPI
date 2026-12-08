package com.karavany.request.web;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.request.domain.ActorRole;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RegistryScope;
import com.karavany.request.domain.RegistrySort;
import com.karavany.request.domain.RequestRegistry;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.domain.RequestStatusHistory;
import com.karavany.request.repository.CaravanRequestRepository;
import com.karavany.request.repository.RequestStatusHistoryRepository;
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.RequestReadinessGuard;
import com.karavany.request.service.RequestRegistryService;
import com.karavany.request.service.RequestRegistryService.RegistryView;
import com.karavany.request.service.RequestService;
import com.karavany.request.service.RequestService.RouteSelection;
import com.karavany.request.service.RequestStatusService;
import com.karavany.request.service.RequestStatusService.AvailableTransition;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.request.web.RequestController.CreateRequest;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskResult;
import com.karavany.route.domain.Checkpoint;
import com.karavany.route.domain.Route;
import com.karavany.route.domain.RouteSegment;
import com.karavany.security.AccessDeniedException;
import com.karavany.security.SessionUser;
import com.karavany.security.UnauthenticatedException;
import com.karavany.security.UserPrincipal;
import com.karavany.testsupport.TestData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** FUNC-57 / UC-1…4 / FR-1, FR-24: веб-слой заявок, статусов и реестра — роли, организация из сессии, формат ответов. */
class RequestWebTest {

    private static final UUID ORG_ID = UUID.randomUUID();
    private static final UUID OTHER_ORG = UUID.randomUUID();

    private final RequestService service = mock(RequestService.class);
    private final RequestAccess access = mock(RequestAccess.class);
    private final RequestStatusService statusService = mock(RequestStatusService.class);
    private final RequestReadinessGuard readiness = mock(RequestReadinessGuard.class);
    private final RequestRegistryService registryService = mock(RequestRegistryService.class);

    private final RequestController requests = new RequestController(service, access);
    private final RequestStatusController statuses = new RequestStatusController(access, statusService, readiness);
    private final RequestRegistryController registry = new RequestRegistryController(registryService);

    private static MockHttpServletRequest http(UserPrincipal principal) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (principal != null) {
            SessionUser.store(request.getSession(), principal);
        }
        return request;
    }

    private static CaravanRequest request(Route route) {
        Organization organization = TestData.organization(ORG_ID, "Орг");
        CaravanRequest request = new CaravanRequest(organization, "Primm", "Novac", LocalDate.of(2026, 12, 10),
                "ящики", 100, route);
        ReflectionTestUtils.setField(request, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(request, "createdAt", OffsetDateTime.parse("2026-12-01T10:00:00Z"));
        return request;
    }

    private static Route route() {
        Route route = new Route("RT-1", "Primm → Novac", true);
        ReflectionTestUtils.setField(route, "id", UUID.randomUUID());
        Checkpoint from = mock(Checkpoint.class);
        Checkpoint to = mock(Checkpoint.class);
        when(from.getCode()).thenReturn("PRIMM");
        when(from.getName()).thenReturn("Primm");
        when(to.getCode()).thenReturn("NOVAC");
        when(to.getName()).thenReturn("Novac");
        route.getSegments().add(new RouteSegment(route, 1, from, to, 20.0));
        return route;
    }

    // ---------------------------------------------------------------- RequestController

    @Test
    @DisplayName("FUNC-57 / UC-1 / FR-24 — список заявок берётся для организации из сессии; чужую указать нельзя")
    void listUsesSessionOrganization() {
        CaravanRequest request = request(route());
        when(service.findByOrganization(ORG_ID)).thenReturn(List.of(request));
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);

        List<RequestController.RequestResponse> list = requests.list(null, http(dispatcher));

        assertThat(list).hasSize(1);
        RequestController.RequestResponse response = list.get(0);
        assertThat(response.id()).isEqualTo(request.getId());
        assertThat(response.organizationId()).isEqualTo(ORG_ID);
        assertThat(response.routeCode()).isEqualTo("RT-1");
        assertThat(response.status()).isEqualTo("DRAFT");
        assertThat(response.statusLabel()).isEqualTo("Черновик");
        assertThatThrownBy(() -> requests.list(OTHER_ORG, http(dispatcher)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.list(null, http(null)))
                .isInstanceOf(UnauthenticatedException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-1 / FR-1 — создание доступно диспетчеру, ценность груза по умолчанию 0")
    void createByDispatcher() {
        CaravanRequest created = request(null);
        when(service.create(eq(ORG_ID), any(), any(), any(), any(), eq(0), any(RouteSelection.class), any()))
                .thenReturn(created);
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        CreateRequest body = new CreateRequest(null, "Primm", "Novac", LocalDate.of(2026, 12, 10), "ящики",
                null, UUID.randomUUID(), null, null, LocalTime.of(8, 0));

        RequestController.RequestResponse response = requests.create(body, http(dispatcher));

        assertThat(response.id()).isEqualTo(created.getId());
        assertThat(response.routeCode()).isNull();
        assertThat(response.routeName()).isNull();
    }

    @Test
    @DisplayName("FUNC-57 / UC-1 / FR-24 — создание недоступно кладовщику и караван-мастеру")
    void createForbiddenForOtherRoles() {
        CreateRequest body = new CreateRequest(null, "A", "B", LocalDate.now(), "x", null, null, null, null, null);

        assertThatThrownBy(() -> requests.create(body, http(TestData.principal(Role.WAREHOUSE_KEEPER, ORG_ID))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.create(body, http(TestData.principal(Role.CARAVAN_MASTER, ORG_ID))))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-1 / FR-1 — карточка заявки: с маршрутом-шаблоном и без маршрута")
    void detailWithAndWithoutRoute() {
        Route route = route();
        CaravanRequest withRoute = request(route);
        CaravanRequest withoutRoute = request(null);
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(access.read(eq(withRoute.getId()), eq(dispatcher), any())).thenReturn(withRoute);
        when(access.read(eq(withoutRoute.getId()), eq(dispatcher), any())).thenReturn(withoutRoute);

        RequestController.RequestDetail first = requests.detail(withRoute.getId(), null, http(dispatcher));
        RequestController.RequestDetail second = requests.detail(withoutRoute.getId(), null, http(dispatcher));

        assertThat(first.template()).isTrue();
        assertThat(first.routeId()).isEqualTo(route.getId());
        assertThat(first.segments()).hasSize(1);
        assertThat(first.segments().get(0).fromCode()).isEqualTo("PRIMM");
        assertThat(second.template()).isFalse();
        assertThat(second.routeId()).isNull();
        assertThat(second.segments()).isEmpty();
    }

    @Test
    @DisplayName("FUNC-57 / UC-5, UC-2 / FR-1 — смена маршрута и ценности груза только у диспетчера")
    void updateRouteAndCargoValue() {
        CaravanRequest request = request(route());
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(access.lock(request.getId(), dispatcher, null)).thenReturn(request);
        when(service.updateRoute(eq(request), any(), eq(dispatcher))).thenReturn(request);
        when(service.updateCargoValue(request, 250, dispatcher)).thenReturn(request);

        assertThat(requests.updateRoute(request.getId(),
                new RouteSelection(null, "Свой", List.of(), null), http(dispatcher)).id()).isEqualTo(request.getId());
        assertThat(requests.updateCargoValue(request.getId(),
                new RequestController.CargoValue(JsonNodeFactory.instance.numberNode(250)), http(dispatcher)).id())
                .isEqualTo(request.getId());

        UserPrincipal master = TestData.principal(Role.CARAVAN_MASTER, ORG_ID);
        assertThatThrownBy(() -> requests.updateRoute(request.getId(),
                new RouteSelection(null, null, null, null), http(master)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.updateCargoValue(request.getId(),
                new RequestController.CargoValue(JsonNodeFactory.instance.numberNode(1)), http(master)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-7 / FR-6 — пересчёт и сброс риска доступны диспетчеру и суперпользователю")
    void riskRecalculationAndClearing() {
        CaravanRequest request = request(route());
        UserPrincipal superuser = TestData.principal(Role.SUPERUSER, null);
        when(access.lock(request.getId(), superuser, ORG_ID)).thenReturn(request);
        when(service.recalculateRisk(request)).thenReturn(request);
        when(service.clearRisk(request)).thenReturn(request);

        assertThat(requests.recalculateRisk(request.getId(), ORG_ID, http(superuser)).id()).isEqualTo(request.getId());
        assertThat(requests.clearRisk(request.getId(), ORG_ID, http(superuser)).id()).isEqualTo(request.getId());
        UserPrincipal guard = TestData.principal(Role.GUARD, ORG_ID);
        assertThatThrownBy(() -> requests.recalculateRisk(request.getId(), null, http(guard)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> requests.clearRisk(request.getId(), null, http(guard)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-7 / FR-6 — оценка риска возвращается по участкам; без оценки — ошибка запроса")
    void riskAssessmentResponse() {
        CaravanRequest request = request(route());
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(access.read(eq(request.getId()), eq(dispatcher), any())).thenReturn(request);
        RiskResult result = new RiskResult(70, "OK", "рекомендация", "2026-12-01", 5, 30, 40,
                List.of(new RiskResult.SegmentRisk("A-B", 2, List.of("рейдеры"))));
        when(service.latestRiskAssessment(request.getId()))
                .thenReturn(Optional.of(new RiskAssessment(request.getId(), result, Instant.EPOCH)));

        RequestController.RiskAssessmentResponse response = requests.risk(request.getId(), null, http(dispatcher));

        assertThat(response.score()).isEqualTo(70);
        assertThat(response.threatSum()).isEqualTo(5);
        assertThat(response.segments()).singleElement().satisfies(segment -> {
            assertThat(segment.segment()).isEqualTo("A-B");
            assertThat(segment.threats()).containsExactly("рейдеры");
        });

        UUID missing = UUID.randomUUID();
        when(access.read(eq(missing), eq(dispatcher), any())).thenReturn(request);
        when(service.latestRiskAssessment(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> requests.risk(missing, null, http(dispatcher)))
                .hasMessageContaining("Оценка риска не найдена");
    }

    @Test
    @DisplayName("FUNC-57 / UC-1 / FR-1 — ценность груза: целое 0…2 147 483 647, иначе ошибка")
    void cargoValueParsing() {
        var factory = JsonNodeFactory.instance;

        assertThat(RequestController.cargoValue(null, true)).isZero();
        assertThat(RequestController.cargoValue(factory.numberNode(12), false)).isEqualTo(12);
        for (var bad : List.of(factory.textNode("5"), factory.numberNode(1.5), factory.numberNode(-1),
                factory.numberNode(3_000_000_000L), factory.nullNode())) {
            assertThatThrownBy(() -> RequestController.cargoValue(bad, false))
                    .hasMessageContaining("Ценность груза должна быть целым числом");
        }
        assertThatThrownBy(() -> RequestController.cargoValue(null, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-1 — обработчики ошибок: 400 для неверных данных, 409 для конфликта статуса")
    void errorHandlers() {
        assertThat(requests.handleBadRequest(new IllegalArgumentException("плохо")).message()).isEqualTo("плохо");
        assertThat(requests.handleConflict(new StatusTransitionException("конфликт")).message()).isEqualTo("конфликт");
        assertThat(statuses.handleBadRequest(new IllegalArgumentException("плохо")).message()).isEqualTo("плохо");
        assertThat(statuses.handleConflict(new StatusTransitionException("конфликт")).message()).isEqualTo("конфликт");
        assertThat(registry.handleBadRequest(new IllegalArgumentException("плохо")).message()).isEqualTo("плохо");
    }

    // ---------------------------------------------------------------- RequestStatusController

    @Test
    @DisplayName("FUNC-57 / UC-4 / FR-4 — доступные переходы статуса отдаются с ролями и причиной блокировки")
    void statusInfo() {
        CaravanRequest request = request(route());
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(access.read(eq(request.getId()), eq(dispatcher), any())).thenReturn(request);
        when(statusService.availableTransitions(request)).thenReturn(List.of(
                new AvailableTransition(RequestStatus.READY, "Подтвердить готовность",
                        Set.of(ActorRole.DISPATCHER), false, "нет экипажа")));

        RequestStatusController.StatusInfoResponse info = statuses.status(request.getId(), null, http(dispatcher));

        assertThat(info.status()).isEqualTo("DRAFT");
        assertThat(info.terminal()).isFalse();
        assertThat(info.transitions()).singleElement().satisfies(t -> {
            assertThat(t.to()).isEqualTo("READY");
            assertThat(t.toLabel()).isEqualTo("Готов к отправке");
            assertThat(t.roles()).containsExactly("DISPATCHER");
            assertThat(t.blockedReason()).isEqualTo("нет экипажа");
            assertThat(t.reasonRequired()).isFalse();
        });
    }

    @Test
    @DisplayName("FUNC-57 / UC-4 / FR-4 — диспетчер меняет статус; караван-мастер — только назначенный на рейс")
    void changeStatusByDispatcherAndMaster() {
        CaravanRequest request = request(route());
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        UserPrincipal master = TestData.principal(Role.CARAVAN_MASTER, ORG_ID);
        when(access.lock(eq(request.getId()), any(), any())).thenReturn(request);
        when(statusService.changeStatus(eq(request), eq(RequestStatus.READY), any(), any(), any()))
                .thenReturn(request);

        statuses.changeStatus(request.getId(), new RequestStatusController.ChangeStatusRequest("ready", null),
                http(dispatcher));
        statuses.changeStatus(request.getId(), new RequestStatusController.ChangeStatusRequest("READY", "ok"),
                http(master));

        verify(readiness).requireAssignedMaster(request, master.userId());
        verify(statusService).changeStatus(request, RequestStatus.READY, ActorRole.DISPATCHER,
                dispatcher.fullName(), null);
        verify(statusService).changeStatus(request, RequestStatus.READY, ActorRole.CARAVAN_MASTER,
                master.fullName(), "ok");
        assertThatThrownBy(() -> statuses.changeStatus(request.getId(),
                new RequestStatusController.ChangeStatusRequest("READY", null),
                http(TestData.principal(Role.GUARD, ORG_ID)))).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> statuses.changeStatus(request.getId(),
                new RequestStatusController.ChangeStatusRequest("летит", null), http(dispatcher)))
                .hasMessageContaining("Неизвестный статус");
    }

    @Test
    @DisplayName("FUNC-57 / UC-4 / FR-4 — журнал статусов: первое событие без «из статуса», остальные с ним")
    void statusHistory() {
        CaravanRequest request = request(route());
        UserPrincipal dispatcher = TestData.principal(Role.DISPATCHER, ORG_ID);
        when(access.read(eq(request.getId()), eq(dispatcher), any())).thenReturn(request);
        when(statusService.history(request.getId())).thenReturn(List.of(
                new RequestStatusHistory(request, null, RequestStatus.DRAFT, ActorRole.SYSTEM, "Система", null),
                new RequestStatusHistory(request, RequestStatus.DRAFT, RequestStatus.READY, ActorRole.DISPATCHER,
                        "Иван", "готов")));

        List<RequestStatusController.StatusHistoryResponse> history =
                statuses.history(request.getId(), null, http(dispatcher));

        assertThat(history).hasSize(2);
        assertThat(history.get(0).fromStatus()).isNull();
        assertThat(history.get(0).fromLabel()).isNull();
        assertThat(history.get(0).actorRoleLabel()).isEqualTo("Система");
        assertThat(history.get(1).fromStatus()).isEqualTo("DRAFT");
        assertThat(history.get(1).toLabel()).isEqualTo("Готов к отправке");
        assertThat(history.get(1).reason()).isEqualTo("готов");
    }

    // ---------------------------------------------------------------- RequestRegistryController

    @Test
    @DisplayName("FUNC-57 / UC-3 / FR-3 — реестр: срез «Архив» недоступен караван-мастеру, организация из сессии")
    void registryAccessAndMapping() {
        var entries = List.of(
                new com.karavany.request.domain.RegistryEntry(UUID.randomUUID(), "RT-1", "Маршрут", "A", "B",
                        LocalDate.of(2026, 12, 10), "груз", 10, 5.0, 85, "OK",
                        com.karavany.risk.RiskLevel.CRITICAL, "нет", RequestStatus.DELAYED,
                        OffsetDateTime.parse("2026-12-02T10:00:00Z"), ActorRole.DISPATCHER, "Иван", "дождь",
                        OffsetDateTime.parse("2026-12-01T10:00:00Z")),
                new com.karavany.request.domain.RegistryEntry(UUID.randomUUID(), null, null, "A", "B",
                        LocalDate.of(2026, 12, 11), "груз", 10, null, null, "NA",
                        com.karavany.risk.RiskLevel.UNKNOWN, null, RequestStatus.DRAFT,
                        null, null, null, null, null));
        RequestRegistry.Summary summary = RequestRegistry.summarize(entries, RegistryScope.ACTIVE);
        when(registryService.load(any(), any(), any(), any(), eq(false), any(), any(), any()))
                .thenReturn(new RegistryView(ORG_ID, RegistryScope.ACTIVE, RegistrySort.RISK_DESC, 50, 2, false,
                        OffsetDateTime.now(), summary, entries));
        UserPrincipal master = TestData.principal(Role.CARAVAN_MASTER, ORG_ID);

        RequestRegistryController.RegistryResponse response = registry.registry(null, null, null, null, false,
                "risk_desc", 50, null, http(master));

        assertThat(response.scope()).isEqualTo("ACTIVE");
        assertThat(response.scopeLabel()).isEqualTo("Активные");
        assertThat(response.sort()).isEqualTo("RISK_DESC");
        assertThat(response.rows()).hasSize(2);
        RequestRegistryController.RegistryRowResponse first = response.rows().get(0);
        assertThat(first.riskLevel()).isEqualTo("CRITICAL");
        assertThat(first.lastStatusActorRole()).isEqualTo("DISPATCHER");
        assertThat(first.attention()).extracting(RequestRegistryController.AttentionResponse::code)
                .contains("DELAYED");
        RequestRegistryController.RegistryRowResponse second = response.rows().get(1);
        assertThat(second.lastStatusActorRole()).isNull();
        assertThat(second.lastStatusActorRoleLabel()).isNull();
        assertThat(response.summary().byStatus()).containsKey("DELAYED");
        assertThat(response.summary().scopeTotal()).isEqualTo(2);

        assertThatThrownBy(() -> registry.registry(null, "completed", null, null, false, null, null, null, http(master)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> registry.registry(OTHER_ORG, null, null, null, false, null, null, null, http(master)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("FUNC-57 / UC-3 — неверный тип параметра реестра даёт 400 с именем параметра")
    void registryTypeMismatch() {
        MethodArgumentTypeMismatchException e = new MethodArgumentTypeMismatchException("abc", UUID.class,
                "organizationId", null, new IllegalArgumentException());

        assertThat(registry.handleTypeMismatch(e).message()).contains("organizationId").contains("abc");
    }

    // ---------------------------------------------------------------- RequestRegistryService

    @Test
    @DisplayName("FUNC-57 / UC-3 / FR-3 — сборка реестра: организация обязательна и должна существовать")
    void registryServiceValidation() {
        CaravanRequestRepository requestsRepo = mock(CaravanRequestRepository.class);
        RequestStatusHistoryRepository historyRepo = mock(RequestStatusHistoryRepository.class);
        OrganizationRepository orgs = mock(OrganizationRepository.class);
        RequestRegistryService loader = new RequestRegistryService(requestsRepo, historyRepo, orgs);

        assertThatThrownBy(() -> loader.load(null, null, null, null, false, null, null, null))
                .hasMessage("Не указана организация");
        assertThatThrownBy(() -> loader.load(ORG_ID, null, null, null, false, null, null, null))
                .hasMessageContaining("Организация не найдена");
        when(orgs.findById(ORG_ID)).thenReturn(Optional.of(TestData.organization(ORG_ID, "Орг")));
        when(requestsRepo.findByOrganization_IdOrderByCreatedAtDesc(ORG_ID)).thenReturn(List.of());

        RegistryView empty = loader.load(ORG_ID, null, null, null, false, null, null, null);

        assertThat(empty.rows()).isEmpty();
        assertThat(empty.truncated()).isFalse();
        assertThat(empty.scope()).isEqualTo(RegistryScope.ACTIVE);
        assertThat(empty.sort()).isEqualTo(RegistrySort.CREATED_DESC);
        assertThatThrownBy(() -> loader.load(ORG_ID, "ACTIVE", null, null, false, null, null, "поиск"))
                .hasMessageContaining("доступен в архиве");
    }

    @Test
    @DisplayName("FUNC-57 / UC-3 / FR-3 — реестр содержит последнюю смену статуса и фильтрует по срезу")
    void registryServiceBuildsRows() {
        CaravanRequestRepository requestsRepo = mock(CaravanRequestRepository.class);
        RequestStatusHistoryRepository historyRepo = mock(RequestStatusHistoryRepository.class);
        OrganizationRepository orgs = mock(OrganizationRepository.class);
        RequestRegistryService loader = new RequestRegistryService(requestsRepo, historyRepo, orgs);
        when(orgs.findById(ORG_ID)).thenReturn(Optional.of(TestData.organization(ORG_ID, "Орг")));
        CaravanRequest active = request(route());
        active.changeStatus(RequestStatus.DELAYED);
        CaravanRequest noHistory = request(null);
        CaravanRequest done = request(route());
        done.changeStatus(RequestStatus.CLOSED);
        when(requestsRepo.findByOrganization_IdOrderByCreatedAtDesc(ORG_ID))
                .thenReturn(List.of(active, noHistory, done));
        RequestStatusHistory first = new RequestStatusHistory(active, RequestStatus.DRAFT, RequestStatus.READY,
                ActorRole.DISPATCHER, "Иван", "готов");
        RequestStatusHistory last = new RequestStatusHistory(active, RequestStatus.EN_ROUTE, RequestStatus.DELAYED,
                ActorRole.CARAVAN_MASTER, "Пётр", "буря");
        when(historyRepo.findByRequest_IdInOrderByOccurredAtAsc(any())).thenReturn(List.of(first, last));

        RegistryView view = loader.load(ORG_ID, null, null, null, false, null, 10, null);

        assertThat(view.rows()).hasSize(2);
        assertThat(view.shown()).isEqualTo(2);
        assertThat(view.rows()).anySatisfy(row -> {
            assertThat(row.lastStatusActorName()).isEqualTo("Пётр");
            assertThat(row.lastStatusReason()).isEqualTo("буря");
            assertThat(row.routeCode()).isEqualTo("RT-1");
        });
        assertThat(view.rows()).anySatisfy(row -> {
            assertThat(row.routeCode()).isNull();
            assertThat(row.lastStatusActorName()).isNull();
        });
        assertThat(view.summary().active()).isEqualTo(2);
        assertThat(view.summary().completed()).isEqualTo(1);

        RegistryView archive = loader.load(ORG_ID, "completed", null, null, false, null, null, null);
        assertThat(archive.rows()).hasSize(1);
    }
}
