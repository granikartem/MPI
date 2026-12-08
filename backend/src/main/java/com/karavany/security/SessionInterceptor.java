package com.karavany.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Проверка сессии перед любым обращением к API (UC-25, FR-26).
 *
 * <p>Кроме наличия сессии, на каждом запросе перечитывается пользователь: деактивированная
 * учётная запись теряет доступ сразу (FR-30), а смена роли вступает в силу без повторного входа.
 * Исключения регистрируются в {@link WebConfig}: вход/выход и health работают до аутентификации.
 */
@Component
public class SessionInterceptor implements HandlerInterceptor {

    private final SessionGuard guard;

    public SessionInterceptor(SessionGuard guard) {
        this.guard = guard;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        UserPrincipal stored = SessionUser.require(request);
        UserPrincipal fresh;
        try {
            fresh = guard.revalidate(stored);
        } catch (UnauthenticatedException e) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
            throw e;
        }
        if (!fresh.equals(stored)) {
            SessionUser.store(request.getSession(), fresh);
        }
        return true;
    }
}
