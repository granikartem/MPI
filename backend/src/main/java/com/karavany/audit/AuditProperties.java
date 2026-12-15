package com.karavany.audit;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Настройки журнала аудита ({@code karavany.audit.*}).
 *
 * @param retentionDays     срок хранения записей журнала в сутках: по нему строится TTL-индекс MongoDB (SAD, раздел 9,
 *                          «Автоочистка журнала аудита»). RL-5 требует не менее 3 месяцев, поэтому значение меньше
 *                          {@value #MIN_RETENTION_DAYS} суток отклоняется и приложение не стартует
 * @param degradationWindow сколько после последнего отказа записи во вспомогательное хранилище {@code /api/health}
 *                          показывает деградацию (правило погашения — в {@link AuxiliaryWrites})
 */
@ConfigurationProperties("karavany.audit")
public record AuditProperties(@DefaultValue("180") int retentionDays,
                              @DefaultValue("15m") Duration degradationWindow) {

    /** 3 месяца с запасом на самые длинные (31 + 31 + 30 = 92 суток). */
    public static final int MIN_RETENTION_DAYS = 92;

    public AuditProperties {
        if (retentionDays < MIN_RETENTION_DAYS) {
            throw new IllegalArgumentException("karavany.audit.retention-days = " + retentionDays
                    + ": срок хранения журнала аудита должен быть не меньше " + MIN_RETENTION_DAYS
                    + " суток (RL-5: не менее 3 месяцев)");
        }
        if (degradationWindow == null || degradationWindow.isNegative() || degradationWindow.isZero()) {
            throw new IllegalArgumentException("karavany.audit.degradation-window = " + degradationWindow
                    + ": окно деградации должно быть положительным");
        }
    }

    /** Срок хранения в секундах — значение {@code expireAfterSeconds} TTL-индекса. */
    public long retentionSeconds() {
        return Duration.ofDays(retentionDays).toSeconds();
    }
}
