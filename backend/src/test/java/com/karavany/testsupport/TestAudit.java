package com.karavany.testsupport;

import com.karavany.audit.AuditEventRepository;
import com.karavany.audit.AuditLog;
import com.karavany.audit.AuditOutbox;
import com.karavany.audit.AuxiliaryWrites;

import java.time.Clock;
import java.time.Duration;

/**
 * Настоящая точка записи аудита поверх заглушки репозитория: вне транзакции запись идёт сразу, поэтому модульные
 * тесты сверяют {@code AuditEventRepository.save} как раньше.
 */
public final class TestAudit {

    private TestAudit() {
    }

    public static AuxiliaryWrites writes() {
        return new AuxiliaryWrites(Duration.ofMinutes(15), Clock.systemUTC());
    }

    public static AuditLog log(AuditEventRepository repository) {
        return new AuditLog(repository, writes(), org.mockito.Mockito.mock(AuditOutbox.class));
    }
}
