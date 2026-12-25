package com.karavany.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Вход, выход и текущий пользователь (UC-25). */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    public record LoginRequest(@NotBlank String login, @NotBlank String password) {
    }

    public record CurrentUserResponse(UUID userId, String login, String fullName, String role,
                                      String roleLabel, UUID organizationId, boolean mustChangePassword,
                                      String organizationName) {
        static CurrentUserResponse of(UserPrincipal principal, String organizationName) {
            return new CurrentUserResponse(principal.userId(), principal.login(), principal.fullName(),
                    principal.role().name(), principal.role().label(), principal.organizationId(),
                    principal.mustChangePassword(), organizationName);
        }
    }

    private final AuthService authService;
    private final SessionGuard guard;

    public AuthController(AuthService authService, SessionGuard guard) {
        this.authService = authService;
        this.guard = guard;
    }

    @PostMapping("/login")
    public CurrentUserResponse login(@RequestBody LoginRequest body, HttpServletRequest request) {
        UserPrincipal principal = authService.login(body.login(), body.password());
        // Новая сессия на каждый вход: старый идентификатор обесценивается (защита от фиксации сессии).
        HttpSession existing = request.getSession(false);
        if (existing != null) {
            existing.invalidate();
        }
        SessionUser.store(request.getSession(true), principal);
        return CurrentUserResponse.of(principal, authService.organizationName(principal));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        UserPrincipal principal = SessionUser.find(request);
        authService.logout(principal);
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public CurrentUserResponse me(HttpServletRequest request) {
        // Тот же контроль, что и на остальных запросах: деактивированный пользователь получит 401.
        UserPrincipal fresh = guard.revalidate(SessionUser.require(request));
        SessionUser.store(request.getSession(), fresh);
        return CurrentUserResponse.of(fresh, authService.organizationName(fresh));
    }
}
