package com.karavany.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Запись во вспомогательное хранилище MongoDB вне транзакции PostgreSQL и учёт её отказов.
 *
 * <p>SAD (разделы 9 и 10): транзакция охватывает только PostgreSQL, событие в MongoDB пишется после неё, общей
 * транзакции у хранилищ нет. Поэтому запись откладывается до успешного коммита ({@link #afterCommit}); при откате
 * её нет вовсе. Вне транзакции запись выполняется сразу. Отказ MongoDB основную операцию не отменяет и клиенту не
 * пробрасывается (RL-1): он пишется в лог и учитывается здесь, а {@code /api/health} показывает деградацию, чтобы
 * пропуск аудита не скрывался успехом операции (RL-4, TestPlan 5.2.10).
 *
 * <p><b>Правило погашения.</b> Счётчик {@code failures} накапливается с момента старта экземпляра и не сбрасывается:
 * счётчик отражает попытки записи, в том числе те, которые затем были восстановлены из очереди аудита. Признак {@code status = degraded}
 * держится, пока с последнего отказа прошло меньше окна {@code karavany.audit.degradation-window} (по умолчанию
 * 15 минут); после окна без новых отказов хранилище снова считается исправным ({@code ok}), но {@code failures} и
 * {@code lastFailureAt} остаются в ответе.
 */
@Component
public class AuxiliaryWrites {

    private static final Logger log = LoggerFactory.getLogger(AuxiliaryWrites.class);

    private final Duration degradationWindow;
    private final Clock clock;
    private final Map<AuxiliaryStore, Tracker> trackers = new EnumMap<>(AuxiliaryStore.class);

    @Autowired
    public AuxiliaryWrites(AuditProperties properties) {
        this(properties.degradationWindow(), Clock.systemUTC());
    }

    public AuxiliaryWrites(Duration degradationWindow, Clock clock) {
        this.degradationWindow = degradationWindow;
        this.clock = clock;
        for (AuxiliaryStore store : AuxiliaryStore.values()) {
            trackers.put(store, new Tracker());
        }
    }

    /**
     * Выполняет запись после успешного коммита текущей транзакции PostgreSQL; при откате запись не выполняется.
     * Без активной транзакции — сразу.
     */
    public void afterCommit(AuxiliaryStore store, String what, Runnable write) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            execute(store, what, write);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                execute(store, what, write);
            }
        });
    }

    /**
     * Выполняет запись после завершения текущей транзакции независимо от исхода — для событий, которые сами
     * фиксируют отклонённую попытку (неудачный вход): откат транзакции их не отменяет. Без транзакции — сразу.
     */
    public void afterCompletion(AuxiliaryStore store, String what, Runnable write) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            execute(store, what, write);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                execute(store, what, write);
            }
        });
    }

    /** Выполняет запись немедленно; исключение не пробрасывается, а учитывается как отказ хранилища. */
    public boolean execute(AuxiliaryStore store, String what, Runnable write) {
        try {
            write.run();
            return true;
        } catch (RuntimeException e) {
            Tracker tracker = trackers.get(store);
            long failures = tracker.failures.incrementAndGet();
            tracker.lastFailureAt.set(clock.instant());
            tracker.lastError.set(e.getClass().getSimpleName());
            log.error("MongoDB: запись не сохранена ({}: {}), отказов с запуска: {}; основная операция выполнена",
                    store.key(), what, failures, e);
            return false;
        }
    }

    /** Есть ли непогашенный отказ: последний отказ моложе окна деградации. */
    public boolean degraded(AuxiliaryStore store) {
        Instant last = trackers.get(store).lastFailureAt.get();
        return last != null && last.plus(degradationWindow).isAfter(clock.instant());
    }

    public long failures(AuxiliaryStore store) {
        return trackers.get(store).failures.get();
    }

    /** Раздел ответа {@code /api/health}: status (ok/degraded), failures, lastFailureAt, lastError. */
    public Map<String, Object> report(AuxiliaryStore store) {
        Tracker tracker = trackers.get(store);
        Instant last = tracker.lastFailureAt.get();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", degraded(store) ? "degraded" : "ok");
        result.put("failures", tracker.failures.get());
        result.put("lastFailureAt", last == null ? null : last.toString());
        result.put("lastError", tracker.lastError.get());
        result.put("degradationWindow", degradationWindow.toString());
        return result;
    }

    private static final class Tracker {
        private final AtomicLong failures = new AtomicLong();
        private final AtomicReference<Instant> lastFailureAt = new AtomicReference<>();
        private final AtomicReference<String> lastError = new AtomicReference<>();
    }
}
