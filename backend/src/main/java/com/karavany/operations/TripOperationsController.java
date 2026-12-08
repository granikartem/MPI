package com.karavany.operations;

import com.karavany.operations.TripOperations.*;
import com.karavany.organization.domain.Role;
import com.karavany.request.domain.RequestStatus;
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.request.web.RequestController.ErrorResponse;
import com.karavany.security.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/requests")
public class TripOperationsController {
    private final RequestAccess access;
    private final TripOperationsService operations;
    private final TripOperationsStore store;

    public TripOperationsController(RequestAccess access, TripOperationsService operations, TripOperationsStore store) {
        this.access = access;
        this.operations = operations;
        this.store = store;
    }

    @GetMapping("/incident-notices")
    @Transactional(readOnly = true)
    public List<IncidentNotice> incidentNotices(HttpServletRequest http) {
        var actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return store.incidentNotices(actor.resolveOrganization(null));
    }

    @GetMapping("/{id}/operations")
    @Transactional(readOnly = true)
    public Overview overview(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                             HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.overview(access.read(id, actor, organizationId), actor);
    }

    @PostMapping("/{id}/events")
    @Transactional
    public Event record(@PathVariable UUID id, @RequestBody EventInput input, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.record(access.lock(id, actor, null), input, actor);
    }

    @GetMapping("/{id}/ncr/tolls/{code}")
    @Transactional(readOnly = true)
    public Toll quote(@PathVariable UUID id, @PathVariable String code, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.quote(access.read(id, actor, null), code, actor);
    }

    @PutMapping("/{id}/events/{eventId}/toll")
    @Transactional
    public Event confirmToll(@PathVariable UUID id, @PathVariable UUID eventId,
                             @RequestBody GateInput input, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.confirmToll(access.lock(id, actor, null), eventId, input, actor);
    }

    @PostMapping("/{id}/incidents/{incidentId}/recovery")
    @Transactional
    public Recovery recover(@PathVariable UUID id, @PathVariable UUID incidentId,
                            @RequestBody RecoveryInput input, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.recover(access.lock(id, actor, null), incidentId, input, actor);
    }

    @PostMapping("/{id}/reception")
    @Transactional
    public Reception receive(@PathVariable UUID id, @RequestBody ReceptionInput input, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        return operations.receive(access.lock(id, actor, null), input, actor);
    }

    @GetMapping("/{id}/finance-report")
    @Transactional(readOnly = true)
    public FinanceOverview finance(@PathVariable UUID id, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        var request = access.read(id, actor, null);
        if (request.getStatus() != RequestStatus.DELIVERED && request.getStatus() != RequestStatus.CLOSED) {
            throw new StatusTransitionException("Финансовый отчёт доступен после доставки");
        }
        var tolls = store.events(id).stream().filter(event -> event.kind() == Kind.GATE).map(Event::gate).toList();
        boolean received = store.hasReception(id);
        var report = store.report(id).orElse(null);
        var missing = new ArrayList<String>();
        if (report == null) {
            missing.addAll(List.of("Стоимость перевозки", "Ставки команды (UC-31)", "Стоимость припасов"));
            if (!received) {
                missing.add("Результат приёмки");
            }
            if (tolls.stream().anyMatch(toll -> toll.amount() == null)) {
                missing.add("Подтверждённые пошлины");
            }
            if (tolls.stream().anyMatch(toll -> toll.currency() != null && !toll.currency().equals("CAPS"))) {
                missing.add("Курс пересчёта пошлин");
            }
        }
        return new FinanceOverview(report, tolls, received, missing);
    }

    @GetMapping("/{id}/finance-report/holotape")
    @Transactional(readOnly = true)
    public ResponseEntity<FinanceReport> export(@PathVariable UUID id, HttpServletRequest http) {
        var actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        access.read(id, actor, null);
        var report = store.report(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Финансовый отчёт ещё не сформирован"));
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=\"trip-" + id + ".holo\"")
                .body(report);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse badRequest(IllegalArgumentException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(StatusTransitionException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public ErrorResponse conflict(StatusTransitionException e) {
        return new ErrorResponse(e.getMessage());
    }
}
