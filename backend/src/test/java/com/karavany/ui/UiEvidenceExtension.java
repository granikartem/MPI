package com.karavany.ui;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.LifecycleMethodExecutionExceptionHandler;
import org.junit.jupiter.api.extension.TestExecutionExceptionHandler;
import org.junit.jupiter.api.extension.TestWatcher;
import org.opentest4j.TestAbortedException;

import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Доказательства сбоя UI-теста (TestPlan 5.2.4, п. 8): снимок экрана, HTML страницы и журнал консоли
 * каждого открытого устройства пишутся в {@code build/ui-evidence/<класс>/}. Срабатывает до {@code @AfterEach},
 * пока браузеры ещё открыты; исключение пробрасывается дальше без изменений. Итог каждого теста дописывается
 * строкой в {@code build/ui-evidence/ui-runs.tsv} (время, класс, тест, статус, устройства и версии браузеров, шаги).
 */
public class UiEvidenceExtension implements TestExecutionExceptionHandler, LifecycleMethodExecutionExceptionHandler,
        TestWatcher {

    @Override
    public void handleTestExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
        capture(context, throwable);
        throw throwable;
    }

    @Override
    public void handleBeforeEachMethodExecutionException(ExtensionContext context, Throwable throwable) throws Throwable {
        capture(context, throwable);
        throw throwable;
    }

    @Override
    public void testSuccessful(ExtensionContext context) {
        record(context, "PASSED", null);
    }

    @Override
    public void testFailed(ExtensionContext context, Throwable cause) {
        record(context, "FAILED", cause);
    }

    @Override
    public void testAborted(ExtensionContext context, Throwable cause) {
        record(context, "ABORTED", cause);
    }

    @Override
    public void testDisabled(ExtensionContext context, Optional<String> reason) {
        UiTestBase.appendRun(String.join("\t", LocalDateTime.now().toString(), context.getRequiredTestClass().getSimpleName(),
                context.getDisplayName(), "DISABLED", "", reason.orElse("")));
    }

    private static void record(ExtensionContext context, String status, Throwable cause) {
        String summary = context.getTestInstance().filter(UiTestBase.class::isInstance)
                .map(test -> ((UiTestBase) test).runSummary).orElse("");
        String reason = cause == null ? "" : String.valueOf(cause.getMessage()).replaceAll("\\s+", " ");
        UiTestBase.appendRun(String.join("\t", LocalDateTime.now().toString(), context.getRequiredTestClass().getSimpleName(),
                context.getDisplayName(), status, summary, reason));
    }

    private static void capture(ExtensionContext context, Throwable throwable) {
        if (throwable instanceof TestAbortedException) {
            return;
        }
        context.getTestInstance()
                .filter(UiTestBase.class::isInstance)
                .map(UiTestBase.class::cast)
                .ifPresent(test -> test.captureEvidence(context, throwable));
    }
}
