package com.karavany.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * Хранение контекста пользователя в HTTP-сессии (UC-25).
 *
 * <p>Сессия — единственный источник организации для остальных прецедентов (FR-24): организацию
 * больше нельзя передать параметром запроса.
 */
public final class SessionUser {

    static final String ATTRIBUTE = "karavany.principal";

    private SessionUser() {
    }

    public static void store(HttpSession session, UserPrincipal principal) {
        session.setAttribute(ATTRIBUTE, principal);
    }

    /** Текущий пользователь или {@code null}, если сессии нет. */
    public static UserPrincipal find(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return null;
        }
        Object value = session.getAttribute(ATTRIBUTE);
        return value instanceof UserPrincipal principal ? principal : null;
    }

    /** Текущий пользователь; отсутствие сессии — 401 (FR-26). */
    public static UserPrincipal require(HttpServletRequest request) {
        UserPrincipal principal = find(request);
        if (principal == null) {
            throw new UnauthenticatedException("Требуется вход в систему");
        }
        return principal;
    }
}
