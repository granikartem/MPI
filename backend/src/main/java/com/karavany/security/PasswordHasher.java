package com.karavany.security;

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Хэширование и проверка паролей (UC-25, FR-26).
 *
 * <p>Новые пароли хэшируются BCrypt. Учётки, заведённые до UC-25, хранят хэш в формате
 * {@code sha256:...} — он продолжает проверяться, чтобы существующие пользователи не потеряли
 * доступ; при следующей смене пароля хэш автоматически становится BCrypt.
 */
@Component
public class PasswordHasher {

    private static final String LEGACY_PREFIX = "sha256:";
    private static final String LEGACY_SALT = "karavany:";

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    public String hash(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new IllegalArgumentException("Пароль обязателен");
        }
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String storedHash) {
        if (rawPassword == null || storedHash == null) {
            return false;
        }
        if (storedHash.startsWith(LEGACY_PREFIX)) {
            return constantTimeEquals(legacyHash(rawPassword), storedHash);
        }
        return encoder.matches(rawPassword, storedHash);
    }

    /** Нужен ли перехэш: хэш остался в устаревшем формате. */
    public boolean isOutdated(String storedHash) {
        return storedHash != null && storedHash.startsWith(LEGACY_PREFIX);
    }

    private String legacyHash(String rawPassword) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((LEGACY_SALT + rawPassword).getBytes(StandardCharsets.UTF_8));
            return LEGACY_PREFIX + HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.UTF_8),
                right.getBytes(StandardCharsets.UTF_8));
    }
}
