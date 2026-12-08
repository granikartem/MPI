package com.karavany.request.service;

import com.karavany.audit.RequestAudit;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.repository.OrganizationRepository;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.repository.CaravanRequestRepository;
import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskResult;
import com.karavany.risk.RiskService;
import com.karavany.route.domain.Route;
import com.karavany.route.service.RoutePlanner;
import com.karavany.route.service.RoutePlanner.SegmentSpec;
import com.karavany.security.UserPrincipal;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class RequestService {

    /** Предел поля cargo_description в БД (UC-1, альт. 8б). */
    static final int MAX_CARGO_DESCRIPTION = 2000;

    public record RouteSelection(UUID routeId, String routeName, List<SegmentSpec> segments, LocalTime departureTime) {}

    private final CaravanRequestRepository requests;
    private final OrganizationRepository organizations;
    private final RoutePlanner routes;
    private final EtaService eta;
    private final RiskService risk;
    private final RequestStatusService status;
    private final RequestAudit audit;

    public RequestService(CaravanRequestRepository requests, OrganizationRepository organizations, RoutePlanner routes,
                          EtaService eta, RiskService risk, RequestStatusService status, RequestAudit audit) {
        this.requests = requests;
        this.organizations = organizations;
        this.routes = routes;
        this.eta = eta;
        this.risk = risk;
        this.status = status;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<CaravanRequest> findByOrganization(UUID organizationId) {
        return requests.findByOrganization_IdOrderByCreatedAtDesc(organizationId);
    }

    @Transactional
    public CaravanRequest create(UUID organizationId, String origin, String destination, LocalDate departureDate,
                                 String cargoDescription, int cargoValueCaps, RouteSelection selection,
                                 UserPrincipal actor) {
        Organization organization = organizations.findById(organizationId)
                .orElseThrow(() -> new IllegalArgumentException("Организация не найдена"));
        if (departureDate == null) {
            throw new IllegalArgumentException("Укажите дату отправки");
        }
        if (cargoDescription != null && cargoDescription.length() > MAX_CARGO_DESCRIPTION) {
            throw new IllegalArgumentException(
                    "Описание груза не должно превышать " + MAX_CARGO_DESCRIPTION + " символов");
        }
        Route route = selectRoute(organizationId, origin, destination, selection);
        CaravanRequest request = new CaravanRequest(organization, origin.strip(), destination.strip(), departureDate,
                cargoDescription, cargoValueCaps, route);
        request.planRoute(route, selection.departureTime(), eta.computeHours(route));
        recalculateRisk(request);
        status.recordCreation(request);
        audit.record("REQUEST_CREATED", request, actor, Map.of("routeCode", route.getCode(), "cargoValueCaps", cargoValueCaps));
        return request;
    }

    @Transactional
    public CaravanRequest updateRoute(CaravanRequest request, RouteSelection selection, UserPrincipal actor) {
        requirePreparation(request);
        Route route = selectRoute(request.getOrganization().getId(), request.getOrigin(), request.getDestination(), selection);
        request.planRoute(route, selection.departureTime(), eta.computeHours(route));
        recalculateRisk(request);
        audit.record("REQUEST_ROUTE_CHANGED", request, actor, Map.of("routeCode", route.getCode()));
        return request;
    }

    @Transactional
    public CaravanRequest updateCargoValue(CaravanRequest request, int value, UserPrincipal actor) {
        requirePreparation(request);
        int previous = request.getCargoValueCaps();
        if (previous != value) {
            request.changeCargoValue(value);
            recalculateRisk(request);
            audit.record("CARGO_VALUE_CHANGED", request, actor, Map.of("from", previous, "to", value));
        }
        return request;
    }

    @Transactional
    public CaravanRequest recalculateRisk(CaravanRequest request) {
        if (request.getRoute() == null) {
            throw new IllegalArgumentException("Выберите маршрут для расчёта риска");
        }
        RiskResult result = risk.calculate(request.getRoute(), request.getCargoValueCaps());
        request.applyRisk(result.score(), result.status(), result.recommendation());
        CaravanRequest saved = requests.saveAndFlush(request);
        risk.saveAssessment(saved.getId(), result);
        return saved;
    }

    @Transactional
    public CaravanRequest clearRisk(CaravanRequest request) {
        risk.deleteAssessments(request.getId());
        request.applyRisk(null, "NA", null);
        return requests.save(request);
    }

    public Optional<RiskAssessment> latestRiskAssessment(UUID id) {
        return risk.latestAssessment(id);
    }

    public static void requirePreparation(CaravanRequest request) {
        if (request.getStatus() != RequestStatus.DRAFT && request.getStatus() != RequestStatus.READY) {
            throw new StatusTransitionException("Рейс больше не находится на этапе подготовки");
        }
    }

    private Route selectRoute(UUID organizationId, String origin, String destination, RouteSelection selection) {
        return routes.select(organizationId, origin, destination,
                selection.routeId(), selection.routeName(), selection.segments());
    }
}
