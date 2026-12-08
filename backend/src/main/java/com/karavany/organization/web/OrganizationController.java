package com.karavany.organization.web;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Organization;
import com.karavany.organization.domain.Role;
import com.karavany.organization.service.OrganizationService;
import com.karavany.organization.service.OrganizationService.CreateOrganizationCommand;
import com.karavany.organization.service.OrganizationService.FirstDispatcherCommand;
import com.karavany.organization.service.OrganizationService.OrganizationProvisioning;
import com.karavany.organization.service.SubscriptionService;
import com.karavany.organization.service.SubscriptionService.SubscriptionCommand;
import com.karavany.security.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@RestController
@RequestMapping("/api/organizations")
public class OrganizationController {

    private final OrganizationService service;
    private final SubscriptionService subscriptions;

    public OrganizationController(OrganizationService service, SubscriptionService subscriptions) {
        this.service = service;
        this.subscriptions = subscriptions;
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<OrganizationResponse> list(HttpServletRequest http) {
        // FR-25: консоль организаций — только суперпользователь.
        SessionUser.require(http).requireRole(Role.SUPERUSER);
        return service.findAll().stream()
                .map(OrganizationResponse::from)
                .toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public OrganizationResponse create(@RequestBody CreateOrganization body, HttpServletRequest http) {
        SessionUser.require(http).requireRole(Role.SUPERUSER);
        OrganizationProvisioning created = service.create(new CreateOrganizationCommand(
                body.name(), body.subscriptionTier(), body.legalAddress(),
                body.primaryContact(), body.contactChannel(), body.region(),
                body.firstDispatcher() == null ? null : new FirstDispatcherCommand(
                        body.firstDispatcher().fullName(),
                        body.firstDispatcher().login(),
                        body.firstDispatcher().initialPassword(),
                        body.firstDispatcher().contactChannel()
                )
        ));
        return OrganizationResponse.from(created);
    }

    /** UC-33: первый диспетчер для организации, созданной без пользователей. */
    @PostMapping("/{id}/first-dispatcher")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public OrganizationResponse assignFirstDispatcher(@PathVariable UUID id, @RequestBody FirstDispatcher body,
                                                      HttpServletRequest http) {
        return OrganizationResponse.from(service.assignFirstDispatcher(SessionUser.require(http), id,
                new FirstDispatcherCommand(body.fullName(), body.login(), body.initialPassword(),
                        body.contactChannel())));
    }

    /** UC-34: активация, продление, смена уровня или блокировка подписки. */
    @PatchMapping("/{id}/subscription")
    @Transactional
    public SubscriptionResponse changeSubscription(@PathVariable UUID id, @RequestBody SubscriptionChange body,
                                                   HttpServletRequest http) {
        return SubscriptionResponse.from(subscriptions.apply(SessionUser.require(http), id,
                new SubscriptionCommand(body.action(), body.tier(), body.periodEnd())));
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorResponse handleNotFound(NoSuchElementException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleBadRequest(IllegalArgumentException e) {
        return new ErrorResponse(e.getMessage());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorResponse handleConflict() {
        return new ErrorResponse("Название организации или логин уже заняты");
    }

    public record CreateOrganization(String name, String subscriptionTier,
                                     String legalAddress, String primaryContact,
                                     String contactChannel, String region,
                                     FirstDispatcher firstDispatcher) {
    }

    public record FirstDispatcher(String fullName, String login,
                                  String initialPassword, String contactChannel) {
    }

    public record SubscriptionChange(String action, String tier, LocalDate periodEnd) {
    }

    public record SubscriptionResponse(UUID organizationId, String tier, String status, String statusLabel,
                                       LocalDate periodEnd) {
        static SubscriptionResponse from(Organization o) {
            var status = o.subscriptionStatusOn(LocalDate.now());
            return new SubscriptionResponse(o.getId(), o.getSubscriptionTier(), status.name(),
                    status.label(), o.getSubscriptionPeriodEnd());
        }
    }

    public record OrganizationResponse(UUID id, String tenantKey, String name,
                                       String subscriptionTier, String legalAddress,
                                       String primaryContact, String contactChannel,
                                       String region, String status, OffsetDateTime createdAt,
                                       int userCount, UserResponse firstDispatcher,
                                       String subscriptionStatus, String subscriptionStatusLabel,
                                       LocalDate subscriptionPeriodEnd, boolean hasDispatcher) {
        static OrganizationResponse from(OrganizationProvisioning result) {
            Organization o = result.organization();
            var subscription = o.subscriptionStatusOn(LocalDate.now());
            return new OrganizationResponse(o.getId(), o.getTenantKey(), o.getName(),
                    o.getSubscriptionTier(), o.getLegalAddress(), o.getPrimaryContact(),
                    o.getContactChannel(), o.getRegion(), o.getStatus(), o.getCreatedAt(),
                    result.userCount(), result.firstDispatcher() == null
                    ? null : UserResponse.from(result.firstDispatcher()),
                    subscription.name(), subscription.label(), o.getSubscriptionPeriodEnd(),
                    result.hasDispatcher());
        }
    }

    public record UserResponse(UUID id, String fullName, String login,
                               String role, String contactChannel, boolean active,
                               OffsetDateTime createdAt) {
        static UserResponse from(AppUser u) {
            return new UserResponse(u.getId(), u.getFullName(), u.getLogin(),
                    u.getRole(), u.getContactChannel(), u.isActive(), u.getCreatedAt());
        }
    }

    public record ErrorResponse(String message) {
    }
}
