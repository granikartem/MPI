package com.karavany.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Проверка наличия сессии перед любым обращением к API (UC-25, FR-26).
 *
 * <p>Исключения регистрируются в {@link WebConfig}: вход/выход и health должны работать
 * до аутентификации.
 */
@Component
public class SessionInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        SessionUser.require(request);
        return true;
    }
}
