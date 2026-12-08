package com.karavany.organization.service;

import java.util.regex.Pattern;

/**
 * Правила логина и пароля для UC-26, UC-29, UC-30 и UC-33.
 *
 * <p>Требований SRS к сложности пароля нет, поэтому правила минимальны: логин — латиница, цифры и
 * знаки {@code . _ -}, пароль — не короче 8 символов и не совпадает с логином.
 */
public final class CredentialPolicy {

    public static final int MIN_PASSWORD_LENGTH = 8;
    public static final int MAX_PASSWORD_LENGTH = 128;

    private static final Pattern LOGIN = Pattern.compile("[A-Za-z0-9._-]{3,64}");

    private CredentialPolicy() {
    }

    /** Логин без внешних пробелов; пустой и недопустимый отклоняются. */
    public static String requireLogin(String value) {
        String login = value == null ? "" : value.trim();
        if (login.isEmpty()) {
            throw new IllegalArgumentException("Логин обязателен");
        }
        if (!LOGIN.matcher(login).matches()) {
            throw new IllegalArgumentException(
                    "Логин: от 3 до 64 символов — латинские буквы, цифры, точка, дефис и подчёркивание");
        }
        return login;
    }

    public static String requirePassword(String password, String login) {
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("Пароль обязателен");
        }
        if (password.length() < MIN_PASSWORD_LENGTH || password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Пароль: от " + MIN_PASSWORD_LENGTH + " до "
                    + MAX_PASSWORD_LENGTH + " символов");
        }
        if (login != null && password.equalsIgnoreCase(login)) {
            throw new IllegalArgumentException("Пароль не должен совпадать с логином");
        }
        return password;
    }

    public static String requireFullName(String value) {
        String name = value == null ? "" : value.trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("ФИО обязательно");
        }
        if (name.length() > 255) {
            throw new IllegalArgumentException("ФИО: не более 255 символов");
        }
        return name;
    }
}
