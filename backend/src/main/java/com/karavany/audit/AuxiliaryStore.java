package com.karavany.audit;

/**
 * Данные вспомогательного хранилища MongoDB, запись которых не должна мешать основным операциям PostgreSQL
 * (SAD, разделы 9 и 10; SRS RL-1, RL-4). Ключ — имя раздела в ответе {@code /api/health}.
 */
public enum AuxiliaryStore {

    /** Журнал аудита (коллекция {@code audit_event}). */
    AUDIT("audit"),
    /** Подробные снимки расчёта риска (коллекция {@code risk_assessment}); итоги риска лежат в самой заявке. */
    RISK_SNAPSHOTS("riskSnapshots");

    private final String key;

    AuxiliaryStore(String key) {
        this.key = key;
    }

    public String key() {
        return key;
    }
}
