package com.karavany.preparation;

import com.karavany.organization.domain.Role;
import com.karavany.preparation.TripPreparation.Assignment;
import com.karavany.preparation.TripPreparation.Delivery;
import com.karavany.preparation.TripPreparation.DeliveryInput;
import com.karavany.preparation.TripPreparation.Manifest;
import com.karavany.preparation.TripPreparation.Overview;
import com.karavany.preparation.TripPreparation.StaffMember;
import com.karavany.preparation.TripPreparation.SupplyBalance;
import com.karavany.preparation.TripPreparation.SupplyLine;
import com.karavany.preparation.TripPreparation.Team;
import com.karavany.request.service.RequestAccess;
import com.karavany.request.service.StatusTransitionException;
import com.karavany.request.web.RequestController.ErrorResponse;
import com.karavany.security.SessionUser;
import com.karavany.security.UserPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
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

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/requests/{id}")
public class TripPreparationController {

    private final RequestAccess access;
    private final TripPreparationService service;

    public TripPreparationController(RequestAccess access, TripPreparationService service) {
        this.access = access;
        this.service = service;
    }

    @GetMapping("/preparation")
    @Transactional(readOnly = true)
    public Overview overview(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                             HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        return service.overview(access.read(id, actor, organizationId), actor);
    }

    @GetMapping("/staff")
    @Transactional(readOnly = true)
    public List<StaffMember> staff(@PathVariable UUID id, HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return service.staff(access.read(id, actor, null));
    }

    @PutMapping("/team")
    @Transactional
    public Team saveTeam(@PathVariable UUID id, @RequestBody List<Assignment> team, HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.DISPATCHER);
        return service.saveTeam(access.lock(id, actor, null), team, actor);
    }

    @PutMapping("/manifest")
    @Transactional
    public Manifest saveManifest(@PathVariable UUID id, @RequestBody Manifest manifest, HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.WAREHOUSE_KEEPER);
        return service.saveManifest(access.lock(id, actor, null), manifest, actor);
    }

    @PutMapping("/supplies")
    @Transactional
    public List<SupplyBalance> reserve(@PathVariable UUID id, @RequestBody List<SupplyLine> supplies,
                                       HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.WAREHOUSE_KEEPER);
        return service.reserve(access.lock(id, actor, null), supplies, actor);
    }

    @PostMapping("/supplies/receipts")
    @Transactional
    public List<SupplyBalance> receive(@PathVariable UUID id, @RequestBody SupplyLine line, HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.WAREHOUSE_KEEPER);
        return service.receiveStock(access.read(id, actor, null), line, actor);
    }

    @PostMapping("/delivery")
    @Transactional
    public Delivery deliver(@PathVariable UUID id, @RequestBody DeliveryInput delivery, HttpServletRequest http) {
        UserPrincipal actor = SessionUser.require(http);
        actor.requireRole(Role.CARAVAN_MASTER);
        return service.deliver(access.lock(id, actor, null), delivery, actor);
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
