package com.karavany.security;

/** Нет действующей сессии либо вход не удался (UC-25, FR-26). */
public class UnauthenticatedException extends RuntimeException {

    public UnauthenticatedException(String message) {
        super(message);
    }
}
