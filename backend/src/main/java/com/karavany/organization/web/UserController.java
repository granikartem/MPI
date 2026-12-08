package com.karavany.organization.web;

import com.karavany.organization.domain.AppUser;
import com.karavany.organization.domain.Role;
import com.karavany.organization.service.UserService;
import com.karavany.organization.service.UserService.CreateUserCommand;
import com.karavany.organization.service.UserService.OwnCredentialsCommand;
import com.karavany.organization.service.UserService.ResetCredentialsCommand;
import com.karavany.security.SessionUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Учётные записи организации (UC-26…UC-31).
 *
 * <p>Организация берётся из сессии (FR-24); параметр {@code organizationId} нужен только
 * суперпользователю, который выбирает организацию для администрирования (FR-25).
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService service;

    public UserController(UserService service) {
        this.service = service;
    }

    @GetMapping
    public List<UserResponse> list(@RequestParam(required = false) UUID organizationId, HttpServletRequest http) {
        return service.list(SessionUser.require(http), organizationId).stream().map(UserResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UserResponse create(@RequestBody CreateUser body, HttpServletRequest http) {
        return UserResponse.from(service.create(SessionUser.require(http), body.organizationId(),
                new CreateUserCommand(body.fullName(), body.role(), body.login(),
                        body.initialPassword(), body.contactChannel())));
    }

    @PatchMapping("/{id}/role")
    public UserResponse changeRole(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                   @RequestBody ChangeRole body, HttpServletRequest http) {
        return UserResponse.from(service.changeRole(SessionUser.require(http), organizationId, id, body.role()));
    }

    @PostMapping("/{id}/deactivate")
    public UserResponse deactivate(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                   HttpServletRequest http) {
        return UserResponse.from(service.deactivate(SessionUser.require(http), organizationId, id));
    }

    @PostMapping("/{id}/activate")
    public UserResponse activate(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                 HttpServletRequest http) {
        return UserResponse.from(service.activate(SessionUser.require(http), organizationId, id));
    }

    @PatchMapping("/me")
    public UserResponse updateOwn(@RequestBody OwnCredentials body, HttpServletRequest http) {
        return UserResponse.from(service.updateOwnCredentials(SessionUser.require(http),
                new OwnCredentialsCommand(body.currentPassword(), body.newLogin(), body.newPassword())));
    }

    @PostMapping("/{id}/reset-credentials")
    public UserResponse reset(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                              @RequestBody ResetCredentials body, HttpServletRequest http) {
        return UserResponse.from(service.resetCredentials(SessionUser.require(http), organizationId, id,
                new ResetCredentialsCommand(body.newLogin(), body.newPassword())));
    }

    @PatchMapping("/{id}/rate")
    public UserResponse setRate(@PathVariable UUID id, @RequestParam(required = false) UUID organizationId,
                                @RequestBody SetRate body, HttpServletRequest http) {
        return UserResponse.from(service.setRate(SessionUser.require(http), organizationId, id, body.rateCaps()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorBody badRequest(IllegalArgumentException e) {
        return new ErrorBody(e.getMessage());
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public ErrorBody notFound(NoSuchElementException e) {
        return new ErrorBody(e.getMessage());
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public ErrorBody conflict() {
        return new ErrorBody("Пользователь с таким логином уже существует");
    }

    public record CreateUser(UUID organizationId, String fullName, String role, String login,
                             String initialPassword, String contactChannel) {
    }

    public record ChangeRole(String role) {
    }

    public record OwnCredentials(String currentPassword, String newLogin, String newPassword) {
    }

    public record ResetCredentials(String newLogin, String newPassword) {
    }

    public record SetRate(Integer rateCaps) {
    }

    public record UserResponse(UUID id, String fullName, String login, String role, String roleLabel,
                               String contactChannel, boolean active, boolean mustChangePassword,
                               Integer rateCaps, OffsetDateTime lastLoginAt, OffsetDateTime createdAt) {
        static UserResponse from(AppUser u) {
            return new UserResponse(u.getId(), u.getFullName(), u.getLogin(), u.getRole(),
                    Role.of(u.getRole()).label(), u.getContactChannel(), u.isActive(),
                    u.isMustChangePassword(), u.getRateCaps(), u.getLastLoginAt(), u.getCreatedAt());
        }
    }

    public record ErrorBody(String message) {
    }
}
