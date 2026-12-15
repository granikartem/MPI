package com.karavany.audit;

import org.springframework.stereotype.Component;

/**
 * Единая точка записи журнала аудита (RL-4, FR-35). Все сервисы пишут аудит только через неё.
 *
 * <p>Запись идёт в MongoDB после успешного коммита транзакции PostgreSQL и вне её (SAD, разделы 9 и 10): при откате
 * операции записи нет, отказ MongoDB операцию не отменяет, а учитывается в {@link AuxiliaryWrites} и виден в
 * {@code /api/health} (раздел {@code audit}).
 */
@Component
public class AuditLog {

    private final AuditEventRepository events;
    private final AuxiliaryWrites writes;

    public AuditLog(AuditEventRepository events, AuxiliaryWrites writes) {
        this.events = events;
        this.writes = writes;
    }

    /** Аудит выполненной операции: пишется только если её транзакция зафиксирована. */
    public void record(AuditEvent event) {
        writes.afterCommit(AuxiliaryStore.AUDIT, event.getType(), () -> events.save(event));
    }

    /**
     * Аудит отклонённой попытки (UC-25, альт. потоки 3а/3б: неудачный вход): сама попытка и есть факт для журнала,
     * поэтому запись делается после завершения транзакции при любом исходе.
     */
    public void recordRejectedAttempt(AuditEvent event) {
        writes.afterCompletion(AuxiliaryStore.AUDIT, event.getType(), () -> events.save(event));
    }
}
