package com.karavany.request.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.karavany.organization.domain.Role;
import com.karavany.request.domain.CaravanRequest;
import com.karavany.request.service.EtaService;
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.RequestService;
import com.karavany.request.service.RequestService.RouteSelection;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.risk.RiskAssessment;
import com.karavany.route.service.RoutePlanner.SegmentSpec;
import com.karavany.route.web.RouteController.Segment;
import com.karavany.security.SessionUser;
import com.karavany.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/requests")
public class RequestController {

    private final RequestService service;
    private final RequestAccess access;

    public RequestController(RequestService service, RequestAccess access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<RequestResponse> list(@RequestParam(required = false) UUID organizationId,
                                      HttpServletRequest http) {
        // FR-24: организация берётся из сессии, параметр допустим только для суперпользователя (FR-25).
        UUID scope = SessionUser.require(http).resolveOrganization(organizationId);
        return service.findByOrganization(scope).stream().map(RequestResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public RequestResponse create(@RequestBody CreateRequest body, HttpServletRequest http) {
        UserPrincipal principal = SessionUser.require(http);
        principal.requireRole(Role.DISPATCHER, Role.SUPERUSER);
        UUID organizationId = principal.resolveOrganization(body.organizationId());
        return RequestResponse.from(service.create(organizationId, body.origin(), body.destination(), body.departureDate(),
                body.cargoDescription(), cargoValue(body.cargoValueCaps(), true),
                new RouteSelection(body.routeId(), body.routeName(), body.segments(), body.departureTime()), principal));
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public RequestDetail detail(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                HttpServletRequest http) {
        CaravanRequest request = access.read(id, SessionUser.require(http), organizationId);
        var route = request.getRoute();
        return new RequestDetail(RequestResponse.from(request), route == null ? null : route.getId(),
                route != null && route.isTemplate(),
                route == null ? List.of() : route.getSegments().stream().map(Segment::from).toList());
    }

    @PutMapping("/{id}/route")
    @Transactional
    public RequestResponse updateRoute(@PathVariable UUID id, @RequestBody RouteSelection selection,
                                       HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return RequestResponse.from(service.updateRoute(access.lock(id, actor, null), selection, actor));
    }

    @PutMapping("/{id}/cargo-value")
    @Transactional
    public RequestResponse updateCargoValue(@PathVariable UUID id, @RequestBody CargoValue body,
                                            HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return RequestResponse.from(service.updateCargoValue(
                access.lock(id, actor, null), cargoValue(body.cargoValueCaps(), false), actor));
    }

    @PostMapping("/{id}/risk-score")
    @Transactional
    public RequestResponse recalculateRisk(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                           HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER, Role.SUPERUSER);
        return RequestResponse.from(service.recalculateRisk(access.lock(id, actor, organizationId)));
    }

    @DeleteMapping("/{id}/risk")
    @Transactional
    public RequestResponse clearRisk(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                     HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER, Role.SUPERUSER);
        return RequestResponse.from(service.clearRisk(access.lock(id, actor, organizationId)));
    }

    @GetMapping("/{id}/risk")
    @Transactional(readOnly = true)
    public RiskAssessmentResponse risk(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                       HttpServletRequest http) {
        access.read(id, SessionUser.require(http), organizationId);
        RiskAssessment a = service.latestRiskAssessment(id)
                .orElseThrow(() -> new IllegalArgumentException("Оценка риска не найдена для заявки: " + id));
        List<SegmentRiskResponse> segments = a.getSegments().stream()
                .map(s -> new SegmentRiskResponse(s.segment(), s.threatLevel(), s.threats()))
                .toList();
        return new RiskAssessmentResponse(a.getRequestId(), a.getScore(), a.getStatus(),
                a.getRecommendation(), a.getAsOf(), a.getComputedAt(),
                a.getThreatSum(), a.getBase(), a.getCargoFactor(), segments);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleBadRequest(IllegalArgumentException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(StatusTransitionException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse handleConflict(StatusTransitionException e) {
        return new ErrorResponse(e.getMessage());
    }

    static int cargoValue(JsonNode value, boolean allowAbsent) {
        if (allowAbsent && value == null) {
            return 0;
        }
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0) {
            throw new IllegalArgumentException("Ценность груза должна быть целым числом от 0 до 2 147 483 647 крышек");
        }
        return value.intValue();
    }

    public record CreateRequest(UUID organizationId, String origin, String destination, LocalDate departureDate,
                                String cargoDescription, JsonNode cargoValueCaps, UUID routeId,
                                String routeName, List<SegmentSpec> segments, LocalTime departureTime) {
    }

    public record CargoValue(JsonNode cargoValueCaps) {}

    public record RequestDetail(RequestResponse request, UUID routeId, boolean template, List<Segment> segments) {}

    public record RequestResponse(UUID id, UUID organizationId, String origin, String destination,
                                  LocalDate departureDate, String cargoDescription, int cargoValueCaps,
                                  String routeCode, String routeName, Double etaHours, Integer riskScore,
                                  String riskStatus, String recommendation, String status, String statusLabel,
                                  OffsetDateTime createdAt, LocalTime departureTime, LocalDateTime etaArrival,
                                  boolean legacyInProgress) {
        static RequestResponse from(CaravanRequest r) {
            return new RequestResponse(r.getId(),
                    r.getOrganization() != null ? r.getOrganization().getId() : null,
                    r.getOrigin(), r.getDestination(), r.getDepartureDate(),
                    r.getCargoDescription(), r.getCargoValueCaps(),
                    r.getRoute() != null ? r.getRoute().getCode() : null,
                    r.getRoute() != null ? r.getRoute().getName() : null,
                    r.getEtaHours(), r.getRiskScore(), r.getRiskStatus(), r.getRecommendation(),
                    r.getStatus().name(), r.getStatus().label(), r.getCreatedAt(), r.getDepartureTime(),
                    EtaService.arrival(r.getDepartureDate(), r.getDepartureTime(), r.getEtaHours()), r.isLegacyInProgress());
        }
    }

    public record SegmentRiskResponse(String segment, int threatLevel, List<String> threats) {
    }

    public record RiskAssessmentResponse(UUID requestId, Integer score, String status, String recommendation,
                                         String asOf, Instant computedAt, int threatSum, int base,
                                         int cargoFactor, List<SegmentRiskResponse> segments) {
    }

    public record ErrorResponse(String message) {
    }
}
