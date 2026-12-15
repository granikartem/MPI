package com.karavany.ui;

import com.karavany.integration.TripIntegrationTestBase;
import com.karavany.testsupport.FrontendServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.openqa.selenium.WebElement;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Основа UI-тестов (TestPlan 5.2.4) и клиентских конфигурационных тестов (5.2.11).
 * <p>
 * Поднимает полное приложение на случайном порту поверх общих контейнеров PostgreSQL 16, MongoDB 7 и WireMock
 * ({@link com.karavany.testsupport.SharedContainers}), фронтенд — dev-сервер Vite с прокси {@code /api} на этот порт
 * ({@link FrontendServer}, один на класс тестов), и браузеры — логические устройства {@link UiDevice}
 * с отдельным профилем каждое. Данные тест готовит сам через REST-помощники {@link TripIntegrationTestBase}
 * ({@code newOrganization()}, {@code newRequest(...)}, {@code readyRequest(...)} …), а проверяет через интерфейс.
 * <p>
 * Правила: элементы — только по {@code data-testid} (справочник {@code src/test/resources/ui/testids.md});
 * ожидания — только {@link UiDevice#waitUntil}; шаг — действие, меняющее экран или отправляющее данные
 * ({@link #steps()}). При сбое {@link UiEvidenceExtension} сохраняет снимок, HTML и журнал консоли
 * в {@code build/ui-evidence/<класс>/}. Браузер в окне: {@code -Dui.headless=false}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ExtendWith(UiEvidenceExtension.class)
@Tag("ui")
public abstract class UiTestBase extends TripIntegrationTestBase {

    /** Корень доказательств UI-прогонов относительно каталога {@code backend}. */
    public static final Path EVIDENCE_ROOT = Path.of("build", "ui-evidence");
    /** Имя устройства по умолчанию. */
    public static final String MAIN_DEVICE = "main";
    /** Пароль стартового суперпользователя из миграции V7; в тестах не меняется. */
    protected static final String SUPERUSER_LOGIN = "admin";
    protected static final String SUPERUSER_PASSWORD = "admin";

    private static FrontendServer frontend;

    @LocalServerPort
    private int backendPort;

    private final Map<String, UiDevice> devices = new LinkedHashMap<>();
    private final List<String> steps = new ArrayList<>();
    private UiDevice current;
    private String testName = "test";
    /** Сводка последнего теста для журнала прогонов (заполняется до закрытия браузеров). */
    String runSummary = "";

    @BeforeEach
    void startFrontend(TestInfo info) {
        testName = info.getTestMethod().map(method -> method.getName()).orElse(info.getDisplayName());
        if (frontend == null || !frontend.alive() || frontend.backendPort() != backendPort) {
            stopFrontend();
            frontend = FrontendServer.start(backendPort, EVIDENCE_ROOT);
        }
        steps.clear();
        runSummary = "";
    }

    @AfterEach
    void closeDevices() {
        runSummary = devices.values().stream()
                .map(device -> device.name() + "=" + device.config().key() + " " + safeVersion(device))
                .collect(Collectors.joining("; ")) + "\tшагов=" + steps.size();
        devices.values().forEach(UiDevice::close);
        devices.clear();
        current = null;
    }

    @AfterAll
    static void stopFrontend() {
        if (frontend != null) {
            frontend.close();
            frontend = null;
        }
    }

    // ------------------------------------------------------------------ конфигурация и устройства

    /**
     * Строка матрицы устройства по умолчанию. Без переопределения — из системных свойств
     * ({@link ClientConfig#fromSystemProperties()}), то есть Chrome 1024×768 Online.
     */
    protected ClientConfig clientConfig() {
        return ClientConfig.fromSystemProperties();
    }

    /**
     * Открывает логическое устройство: новый браузер со своим профилем во временном каталоге, viewport и
     * сеть строки матрицы. Становится текущим. Для параметризованных тестов 5.2.11 — первая строка теста.
     */
    protected UiDevice openDevice(String name, ClientConfig config) {
        if (devices.containsKey(name)) {
            throw new IllegalStateException("Устройство «" + name + "» уже открыто; для перезапуска — restartDevice");
        }
        Path profile = newProfileDir(name);
        UiDevice device = startDevice(name, config, profile);
        devices.put(name, device);
        current = device;
        return device;
    }

    /**
     * Перезапускает браузер устройства с тем же профилем (локальные данные — IndexedDB, localStorage,
     * cookie — сохраняются; TestPlan 8.1, п. 4). Возвращает новое устройство, оно становится текущим.
     */
    protected UiDevice restartDevice(String name) {
        UiDevice old = devices.get(name);
        if (old == null) {
            throw new IllegalStateException("Устройство «" + name + "» не открыто");
        }
        old.quitKeepingProfile();
        UiDevice device = startDevice(name, old.config(), old.profileDir());
        devices.put(name, device);
        current = device;
        return device;
    }

    /** Делает открытое устройство текущим — им пользуются помощники базового класса. */
    protected UiDevice useDevice(String name) {
        UiDevice device = devices.get(name);
        if (device == null) {
            throw new IllegalStateException("Устройство «" + name + "» не открыто");
        }
        current = device;
        return device;
    }

    /** Текущее устройство; при первом обращении открывает {@value #MAIN_DEVICE} по {@link #clientConfig()}. */
    protected UiDevice device() {
        if (current == null) {
            openDevice(MAIN_DEVICE, clientConfig());
        }
        return current;
    }

    private UiDevice startDevice(String name, ClientConfig config, Path profile) {
        try {
            return new UiDevice(name, config, frontend.baseUrl(), profile, steps::add);
        } catch (RuntimeException | Error e) {
            deleteQuietly(profile);
            throw e;
        }
    }

    private static Path newProfileDir(String name) {
        try {
            return Files.createTempDirectory("mpitest-ui-" + name.replaceAll("[^A-Za-z0-9_-]", "_") + "-");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteQuietly(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
        } catch (IOException | UncheckedIOException ignored) {
            // временный каталог уберёт ОС
        }
    }

    // ------------------------------------------------------------------ адреса

    /** Адрес фронтенда: {@code http://127.0.0.1:<порт Vite>}. */
    protected String frontendUrl() {
        return frontend.baseUrl();
    }

    /** Порт backend тестового контекста (на него Vite проксирует {@code /api}). */
    protected int backendPort() {
        return backendPort;
    }

    // ------------------------------------------------------------------ вход через форму (UC-25)

    /** Вход сотрудника TestOrg через форму на {@code /login}; после входа приложение остаётся там, куда отправило. */
    protected void loginAs(TestOrg org, String role) {
        loginWithForm("/login", org.login(role), PASSWORD);
    }

    /**
     * Вход сотрудника TestOrg на нужном экране: открывается {@code path} (без сессии там показывается форма входа),
     * после входа на нём же открывается экран роли. Рекомендуемый способ для тестов экранов.
     */
    protected void loginAs(TestOrg org, String role, String path) {
        loginWithForm(path, org.login(role), PASSWORD);
    }

    /** Вход стартового суперпользователя (admin) на экране {@code path}. */
    protected void loginAsSuperuser(String path) {
        loginWithForm(path, SUPERUSER_LOGIN, SUPERUSER_PASSWORD);
    }

    /** Открывает {@code path}, заполняет форму входа и ждёт, пока она исчезнет; отказ во входе — AssertionError. */
    protected void loginWithForm(String path, String login, String password) {
        UiDevice device = device();
        device.open(path);
        device.find("login-form");
        device.type("login-username", login).type("login-password", password).click("login-submit");
        device.waitUntil("вход " + login, driver -> driver.findElements(UiDevice.testId("login-form")).isEmpty()
                || !driver.findElements(UiDevice.testId("login-error")).isEmpty());
        if (device.isPresent("login-error")) {
            throw new AssertionError("Вход «" + login + "» отклонён: " + device.text("login-error"));
        }
    }

    // ------------------------------------------------------------------ шаги (TestPlan 5.2.4, п. 7)

    /** Число шагов с начала теста либо с {@link #resetSteps()}. */
    protected int steps() {
        return steps.size();
    }

    /** Последовательность шагов для протокола 7.4.4 («число шагов и последовательность»). */
    protected List<String> stepLog() {
        return List.copyOf(steps);
    }

    /** Обнуляет счётчик — например, после входа, чтобы мерить только полевое действие. */
    protected void resetSteps() {
        steps.clear();
    }

    // ------------------------------------------------------------------ помощники текущего устройства

    protected UiDevice open(String path) {
        return device().open(path);
    }

    protected UiDevice click(String testId) {
        return device().click(testId);
    }

    protected UiDevice type(String testId, String text) {
        return device().type(testId, text);
    }

    protected UiDevice fill(String testId, String value) {
        return device().fill(testId, value);
    }

    protected UiDevice select(String testId, String value) {
        return device().select(testId, value);
    }

    protected UiDevice setChecked(String testId, boolean checked) {
        return device().setChecked(testId, checked);
    }

    protected WebElement find(String testId) {
        return device().find(testId);
    }

    protected List<WebElement> findAll(String testIdPrefix) {
        return device().findAll(testIdPrefix);
    }

    /** Ключи строк списка по префиксу ({@code registry-row-} → идентификаторы заявок), см. {@link UiDevice#rowKeys}. */
    protected List<String> rowKeys(String testIdPrefix) {
        return device().rowKeys(testIdPrefix);
    }

    protected String text(String testId) {
        return device().text(testId);
    }

    protected String value(String testId) {
        return device().value(testId);
    }

    protected boolean isPresent(String testId) {
        return device().isPresent(testId);
    }

    protected UiDevice waitVisible(String testId) {
        return device().waitVisible(testId);
    }

    protected UiDevice waitGone(String testId) {
        return device().waitGone(testId);
    }

    protected UiDevice waitText(String testId, String substring) {
        return device().waitText(testId, substring);
    }

    /** Снимок текущего устройства как доказательство: {@code build/ui-evidence/<класс>/<метод>-<имя>.png}. */
    protected Path screenshot(String name) {
        return device().screenshot(evidenceDir(), testName + "-" + name);
    }

    /** Каталог доказательств класса. */
    protected Path evidenceDir() {
        return EVIDENCE_ROOT.resolve(getClass().getSimpleName());
    }

    /** Строка окружения для протокола: {@code chrome 159.0… · 1024×768 · online · мышь}. */
    protected String environment() {
        UiDevice device = device();
        ClientConfig config = device.config();
        return device.browserName() + " " + device.browserVersion() + " · " + config.viewport() + " · "
                + config.network().key() + " · " + (config.touch() ? "сенсор" : "мышь");
    }

    // ------------------------------------------------------------------ доказательства

    /** Вызывается {@link UiEvidenceExtension} при сбое, пока браузеры открыты. */
    void captureEvidence(ExtensionContext context, Throwable failure) {
        Path dir = evidenceDir();
        String prefix = context.getRequiredTestMethod().getName() + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        for (UiDevice device : devices.values()) {
            try {
                device.captureEvidence(dir, prefix, failure);
            } catch (RuntimeException e) {
                failure.addSuppressed(e);
            }
        }
        try {
            Files.createDirectories(dir);
            Files.write(dir.resolve(prefix + "-steps.log"), steps, StandardCharsets.UTF_8);
        } catch (IOException e) {
            failure.addSuppressed(e);
        }
    }

    /** Журнал прогонов {@code build/ui-evidence/ui-runs.tsv}: класс, тест, статус, устройства, шаги. */
    static void appendRun(String line) {
        try {
            Files.createDirectories(EVIDENCE_ROOT);
            Files.writeString(EVIDENCE_ROOT.resolve("ui-runs.tsv"), line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // журнал прогонов вспомогательный
        }
    }

    private static String safeVersion(UiDevice device) {
        try {
            return device.browserName() + " " + device.browserVersion();
        } catch (RuntimeException e) {
            return "?";
        }
    }
}
