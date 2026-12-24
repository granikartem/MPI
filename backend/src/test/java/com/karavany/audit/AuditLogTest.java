package com.karavany.audit;

import com.karavany.risk.RiskAssessment;
import com.karavany.risk.RiskAssessmentRepository;
import com.karavany.risk.RiskResult;
import com.karavany.risk.RiskService;
import com.karavany.risk.WastelandIntelClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * FUNC-62: единая точка записи аудита и снимков риска в MongoDB (SAD, разделы 9 и 10; RL-1, RL-4; TestPlan 5.2.10).
 * Транзакция PostgreSQL моделируется настоящим {@link TransactionTemplate} поверх менеджера без ресурса: синхронизации
 * Spring (afterCommit/afterCompletion) срабатывают так же, как с JPA.
 */
class AuditLogTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

    private final AuditEventRepository repository = mock(AuditEventRepository.class);
    private final MutableClock clock = new MutableClock(T0);
    private final AuxiliaryWrites writes = new AuxiliaryWrites(Duration.ofMinutes(15), clock);
    private final AuditOutbox outbox = mock(AuditOutbox.class);
    private final AuditLog audit = new AuditLog(repository, writes, outbox);
    private final TransactionTemplate tx = new TransactionTemplate(new NoResourceTransactionManager());

    @Test
    @DisplayName("FUNC-62 / UC-2, RL-4 — запись аудита откладывается до коммита транзакции PostgreSQL и выполняется после него")
    void writesAfterCommit() {
        AuditEvent event = event("REQUEST_STATUS_CHANGED");

        String result = tx.execute(status -> {
            audit.record(event);
            verify(outbox).enqueue(event);
            verify(repository, never()).save(any());
            return "выполнено";
        });

        assertThat(result).isEqualTo("выполнено");
        verify(repository).save(event);
        verify(outbox).markDelivered(event.getId());
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isZero();
        assertThat(writes.report(AuxiliaryStore.AUDIT)).containsEntry("status", "ok").containsEntry("failures", 0L)
                .containsEntry("lastFailureAt", null);
    }

    @Test
    @DisplayName("FUNC-62 / UC-25, RL-4 — вне транзакции запись аудита выполняется сразу")
    void writesImmediatelyWithoutTransaction() {
        AuditEvent event = event("LOGGED_OUT");

        audit.record(event);

        verify(repository).save(event);
    }

    @Test
    @DisplayName("FUNC-62 / UC-2, RL-4 — откат транзакции (исключение или setRollbackOnly): записи аудита нет вообще")
    void rollbackLeavesNoAudit() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            audit.record(event("REQUEST_CREATED"));
            throw new IllegalStateException("сбой последнего шага");
        })).isInstanceOf(IllegalStateException.class);
        tx.executeWithoutResult(status -> {
            audit.record(event("REQUEST_ROUTE_CHANGED"));
            status.setRollbackOnly();
        });

        verify(repository, never()).save(any());
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isZero();
    }

    @Test
    @DisplayName("FUNC-62 / UC-25, RL-4 — неудачный вход пишется в аудит и после отката транзакции входа")
    void rejectedAttemptIsWrittenAfterRollback() {
        AuditEvent failed = AuditEvent.loginFailed("ghost", "UNKNOWN_LOGIN");

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            audit.recordRejectedAttempt(failed);
            verify(repository, never()).save(any());
            throw new IllegalArgumentException("Неверный логин или пароль");
        })).isInstanceOf(IllegalArgumentException.class);
        audit.recordRejectedAttempt(AuditEvent.loginFailed("ghost", "BAD_PASSWORD"));

        verify(repository, times(2)).save(any());
        verify(repository).save(failed);
    }

    @Test
    @DisplayName("FUNC-62 / UC-2, RL-1, RL-4 — отказ MongoDB после коммита не пробрасывается: операция подтверждена, "
            + "отказ учтён (счётчик, время, тип ошибки), health показывает деградацию")
    void mongoFailureIsCountedNotThrown() {
        when(repository.save(any())).thenThrow(new DataAccessResourceFailureException("MongoDB недоступна"));

        String result = tx.execute(status -> {
            audit.record(event("REQUEST_STATUS_CHANGED"));
            return "статус изменён";
        });
        audit.record(event("LOGGED_OUT"));

        assertThat(result).isEqualTo("статус изменён");
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isEqualTo(2);
        assertThat(writes.degraded(AuxiliaryStore.AUDIT)).isTrue();
        assertThat(writes.degraded(AuxiliaryStore.RISK_SNAPSHOTS)).isFalse();
        assertThat(writes.report(AuxiliaryStore.AUDIT)).containsEntry("status", "degraded")
                .containsEntry("failures", 2L).containsEntry("lastFailureAt", T0.toString())
                .containsEntry("lastError", "DataAccessResourceFailureException")
                .containsEntry("degradationWindow", "PT15M");
    }

    @Test
    @DisplayName("FUNC-62 / RL-4 — правило погашения: деградация держится в окне после последнего отказа, затем "
            + "status = ok, а накопленный счётчик и время последнего отказа остаются")
    void degradationExpiresAfterWindowButCounterStays() {
        assertThat(writes.execute(AuxiliaryStore.AUDIT, "тест", () -> {
            throw new IllegalStateException("отказ");
        })).isFalse();

        clock.advance(Duration.ofMinutes(14));
        assertThat(writes.degraded(AuxiliaryStore.AUDIT)).isTrue();
        clock.advance(Duration.ofMinutes(1));
        assertThat(writes.degraded(AuxiliaryStore.AUDIT)).isFalse();
        assertThat(writes.report(AuxiliaryStore.AUDIT)).containsEntry("status", "ok").containsEntry("failures", 1L)
                .containsEntry("lastFailureAt", T0.toString());
        assertThat(writes.execute(AuxiliaryStore.AUDIT, "тест", () -> { })).isTrue();
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isEqualTo(1);
    }

    @Test
    @DisplayName("FUNC-62 / RL-4 — учёт отказов потокобезопасен: 8 потоков × 50 отказов дают ровно 400")
    void failureCounterIsThreadSafe() throws Exception {
        int threads = 8;
        int perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int j = 0; j < perThread; j++) {
                        writes.execute(AuxiliaryStore.AUDIT, "параллельно", () -> {
                            throw new IllegalStateException("отказ");
                        });
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isEqualTo((long) threads * perThread);
    }

    @Test
    @DisplayName("FUNC-62 / UC-7, RL-1 — снимок риска пишется после коммита; отказ MongoDB не мешает расчёту и учитывается "
            + "в riskSnapshots; при откате снимка и удаления нет")
    void riskSnapshotIsAuxiliary() {
        RiskAssessmentRepository snapshots = mock(RiskAssessmentRepository.class);
        RiskService risk = new RiskService(mock(WastelandIntelClient.class), snapshots, writes);
        UUID requestId = UUID.randomUUID();
        RiskResult result = new RiskResult(70, "OK", "Умеренный риск", "2026-12-13T09:00:00Z", 10, 60, 10, List.of());

        tx.executeWithoutResult(status -> {
            risk.saveAssessment(requestId, result);
            risk.deleteAssessments(requestId);
            status.setRollbackOnly();
        });
        verify(snapshots, never()).save(any());
        verify(snapshots, never()).deleteByRequestId(any());

        tx.executeWithoutResult(status -> risk.saveAssessment(requestId, result));
        verify(snapshots).save(org.mockito.ArgumentMatchers.<RiskAssessment>argThat(s -> requestId.equals(s.getRequestId())
                && s.getScore() == 70 && s.getComputedAt() != null));

        when(snapshots.save(any())).thenThrow(new DataAccessResourceFailureException("MongoDB недоступна"));
        org.mockito.Mockito.doThrow(new DataAccessResourceFailureException("MongoDB недоступна"))
                .when(snapshots).deleteByRequestId(requestId);
        tx.executeWithoutResult(status -> risk.saveAssessment(requestId, result));
        risk.deleteAssessments(requestId);

        assertThat(writes.failures(AuxiliaryStore.RISK_SNAPSHOTS)).isEqualTo(2);
        assertThat(writes.report(AuxiliaryStore.RISK_SNAPSHOTS)).containsEntry("status", "degraded");
        assertThat(writes.failures(AuxiliaryStore.AUDIT)).isZero();
    }

    @Test
    @DisplayName("FUNC-62 / RL-4 — точка записи аудита берёт окно деградации из karavany.audit.degradation-window")
    void windowComesFromProperties() {
        AuxiliaryWrites configured = new AuxiliaryWrites(new AuditProperties(180, Duration.ofMinutes(5)));

        assertThat(configured.report(AuxiliaryStore.AUDIT)).containsEntry("degradationWindow", "PT5M")
                .containsEntry("status", "ok");
        assertThat(AuxiliaryStore.AUDIT.key()).isEqualTo("audit");
        assertThat(AuxiliaryStore.RISK_SNAPSHOTS.key()).isEqualTo("riskSnapshots");
    }

    private static AuditEvent event(String type) {
        return new AuditEvent(type, "DISPATCHER", UUID.randomUUID(), UUID.randomUUID(), Map.of("k", "v"), T0);
    }

    /** Менеджер транзакций без ресурса: только жизненный цикл и синхронизации Spring. */
    private static final class NoResourceTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }

    /** Часы, которые тест сдвигает вручную. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
