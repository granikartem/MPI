package com.karavany.ui;

import java.util.Locale;

/**
 * Сетевые профили полевого клиента из TestPlan 8.1, п. 3. Эмулируются через Chrome DevTools
 * ({@code Network.emulateNetworkConditions}); Firefox эмуляцию канала не поддерживает.
 *
 * @param key               ключ строки матрицы
 * @param downloadKbps      пропускная способность, Кбит/с (0 — без связи)
 * @param latencyMs         RTT, мс
 * @param timeoutMultiplier во сколько раз растут ожидания интерфейса на этом профиле
 */
public enum NetworkProfile {
    /** Online — 10 Мбит/с, RTT 100 мс. */
    ONLINE("online", 10_000, 100, 2),
    /** Ограниченная связь — 256 Кбит/с, RTT 1000 мс. */
    LIMITED("limited", 256, 1000, 8),
    /** Offline — отсутствие связи. */
    OFFLINE("offline", 0, 0, 1);

    private final String key;
    private final int downloadKbps;
    private final int latencyMs;
    private final int timeoutMultiplier;

    NetworkProfile(String key, int downloadKbps, int latencyMs, int timeoutMultiplier) {
        this.key = key;
        this.downloadKbps = downloadKbps;
        this.latencyMs = latencyMs;
        this.timeoutMultiplier = timeoutMultiplier;
    }

    public String key() {
        return key;
    }

    public int downloadKbps() {
        return downloadKbps;
    }

    public int latencyMs() {
        return latencyMs;
    }

    public int timeoutMultiplier() {
        return timeoutMultiplier;
    }

    public boolean offline() {
        return this == OFFLINE;
    }

    /** Пропускная способность в байтах в секунду, как её ждёт CDP. */
    public long throughputBytesPerSecond() {
        return downloadKbps * 1000L / 8;
    }

    public static NetworkProfile parse(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (NetworkProfile profile : values()) {
            if (profile.key.equals(normalized)) {
                return profile;
            }
        }
        throw new IllegalArgumentException("Неизвестный сетевой профиль «" + value + "»; допустимо: online, limited, offline");
    }
}
