package com.karavany.security;

/** Пользователь аутентифицирован, но операция ему не разрешена (FR-24, FR-28). */
public class AccessDeniedException extends RuntimeException {

    public AccessDeniedException(String message) {
        super(message);
    }
}
