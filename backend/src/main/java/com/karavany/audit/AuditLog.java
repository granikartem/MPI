package com.karavany.audit;

import org.springframework.stereotype.Component;

/**
 * Единая точка записи журнала аудита (RL-4, FR-35). Все сервисы пишут аудит только через неё.
 *
 * <p>Событие сохраняется в очереди PostgreSQL вместе с основной операцией. После коммита оно отправляется в MongoDB;
 * при сбое очередь сохраняется и повторная доставка выполняется {@link AuditOutbox}.
 */
@Component
public class AuditLog {

    private final AuditEventRepository events;
    private final AuxiliaryWrites writes;
    private final AuditOutbox outbox;

    public AuditLog(AuditEventRepository events, AuxiliaryWrites writes, AuditOutbox outbox) {
        this.events = events;
        this.writes = writes;
        this.outbox = outbox;
    }

    /** Аудит выполненной операции: пишется только если её транзакция зафиксирована. */
    public void record(AuditEvent event) {
        event.assignId();
        outbox.enqueue(event);
        writes.afterCommit(AuxiliaryStore.AUDIT, event.getType(), () -> deliver(event));
    }

    /**
     * Аудит отклонённой попытки (UC-25, альт. потоки 3а/3б: неудачный вход): сама попытка и есть факт для журнала,
     * поэтому запись делается после завершения транзакции при любом исходе.
     */
    public void recordRejectedAttempt(AuditEvent event) {
        event.assignId();
        outbox.enqueueRejected(event);
        writes.afterCompletion(AuxiliaryStore.AUDIT, event.getType(), () -> deliver(event));
    }

    private void deliver(AuditEvent event) {
        events.save(event);
        outbox.markDelivered(event.getId());
    }
}
