package com.karavany.ui;

import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.Keys;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.bidi.log.ConsoleLogEntry;
import org.openqa.selenium.bidi.module.LogInspector;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.chromium.ChromiumDriver;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.logging.LogEntry;
import org.openqa.selenium.logging.LogType;
import org.openqa.selenium.remote.RemoteWebDriver;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Логическое устройство UI-теста: один браузер с собственным профилем (TestPlan 8.1, п. 1), применёнными
 * viewport и сетевым профилем строки матрицы. Элементы ищутся только по {@code data-testid}
 * (TestPlan 5.2.4, п. 8); действия, меняющие экран или отправляющие данные, считаются шагами (п. 7).
 * <p>
 * Создаётся через {@link UiTestBase#openDevice(String, ClientConfig)}; закрывается базовым классом после теста.
 */
public final class UiDevice implements AutoCloseable {

    /** Базовое ожидание элемента; умножается на {@link NetworkProfile#timeoutMultiplier()}. */
    static final Duration BASE_TIMEOUT = Duration.ofSeconds(Long.getLong("ui.timeout.seconds", 10));

    private static final String SET_VALUE_SCRIPT = """
            const el = arguments[0];
            const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype
                : el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
            Object.getOwnPropertyDescriptor(proto, 'value').set.call(el, arguments[1]);
            el.dispatchEvent(new Event('input', { bubbles: true }));
            el.dispatchEvent(new Event('change', { bubbles: true }));
            """;

    /** Ключ строки списка: UUID, номер позиции или код в верхнем регистре. */
    private static final Pattern ROW_KEY = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|\\d+|[A-Z][A-Z0-9_]*");

    private final String name;
    private final ClientConfig config;
    private final String baseUrl;
    private final Path profileDir;
    private final Consumer<String> stepRecorder;
    private final WebDriver driver;
    private final List<String> consoleLog = Collections.synchronizedList(new ArrayList<>());
    private LogInspector logInspector;
    private NetworkProfile appliedNetwork;
    private boolean shellLoaded;

    UiDevice(String name, ClientConfig config, String baseUrl, Path profileDir, Consumer<String> stepRecorder) {
        this.name = name;
        this.config = config;
        this.baseUrl = baseUrl;
        this.profileDir = profileDir;
        this.stepRecorder = stepRecorder;
        this.driver = switch (config.browser()) {
            case CHROME -> startChrome();
            case FIREFOX -> startFirefox();
        };
        applyViewport();
    }

    // ------------------------------------------------------------------ запуск браузера

    private static boolean headless() {
        return Boolean.parseBoolean(System.getProperty("ui.headless", "true"));
    }

    private WebDriver startChrome() {
        ChromeOptions options = new ChromeOptions();
        String binary = System.getProperty("ui.chrome.binary");
        if (binary != null && !binary.isBlank()) {
            options.setBinary(binary);
        }
        if (headless()) {
            options.addArguments("--headless=new");
        }
        options.addArguments(
                "--user-data-dir=" + profileDir,
                "--window-size=" + Math.max(config.width(), 1024) + "," + Math.max(config.height(), 768),
                "--force-device-scale-factor=1",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-search-engine-choice-screen",
                "--disable-features=PasswordLeakDetection",
                "--lang=ru-RU");
        String extraArgs = System.getProperty("ui.chrome.args");
        if (extraArgs != null && !extraArgs.isBlank()) {
            options.addArguments(extraArgs.trim().split("\\s+"));
        }
        options.setExperimentalOption("prefs", Map.of(
                "credentials_enable_service", false,
                "profile.password_manager_enabled", false,
                "profile.password_manager_leak_detection", false));
        // Журнал консоли браузера для доказательств при сбое.
        options.setCapability("goog:loggingPrefs", Map.of(LogType.BROWSER, "ALL"));
        return new ChromeDriver(options);
    }

    private WebDriver startFirefox() {
        if (config.network() != NetworkProfile.ONLINE) {
            throw new org.opentest4j.TestAbortedException("Сетевой профиль «" + config.network().key()
                    + "» не эмулируется в Firefox (нет Chrome DevTools Network); строка матрицы " + config.key()
                    + " — непроверенная, проверяется в Chrome");
        }
        FirefoxOptions options = new FirefoxOptions();
        String binary = System.getProperty("ui.firefox.binary");
        if (binary != null && !binary.isBlank()) {
            options.setBinary(binary);
        }
        if (headless()) {
            options.addArguments("-headless");
        }
        options.addArguments("-profile", profileDir.toString(),
                "--width=" + config.width(), "--height=" + config.height());
        options.addPreference("layout.css.devPixelsPerPx", "1.0");
        options.addPreference("intl.accept_languages", "ru-RU, ru");
        options.addPreference("dom.w3c_touch_events.enabled", config.touch() ? 1 : 0);
        // WebDriver BiDi: журнал консоли (у geckodriver нет классического log endpoint).
        options.setCapability("webSocketUrl", true);
        FirefoxDriver firefox = new FirefoxDriver(options);
        try {
            logInspector = new LogInspector(firefox);
            logInspector.onConsoleEntry((ConsoleLogEntry entry) ->
                    consoleLog.add(Instant.now() + " " + entry.getLevel() + " " + entry.getText()));
            logInspector.onJavaScriptException(entry ->
                    consoleLog.add(Instant.now() + " EXCEPTION " + entry.getText()));
        } catch (RuntimeException e) {
            consoleLog.add("Журнал консоли через BiDi недоступен: " + e.getMessage());
        }
        return firefox;
    }

    /** Viewport строки матрицы: Chrome — DevTools Device Mode, Firefox — размер окна с поправкой на рамку. */
    private void applyViewport() {
        if (driver instanceof ChromiumDriver chromium) {
            chromium.executeCdpCommand("Emulation.setDeviceMetricsOverride", Map.of(
                    "width", config.width(), "height", config.height(), "deviceScaleFactor", 1, "mobile", false));
            if (config.touch()) {
                chromium.executeCdpCommand("Emulation.setTouchEmulationEnabled", Map.of("enabled", true, "maxTouchPoints", 5));
            }
        } else {
            for (int attempt = 0; attempt < 3; attempt++) {
                List<?> inner = (List<?>) js("return [window.innerWidth, window.innerHeight];");
                int dw = config.width() - ((Number) inner.get(0)).intValue();
                int dh = config.height() - ((Number) inner.get(1)).intValue();
                if (dw == 0 && dh == 0) {
                    break;
                }
                Dimension outer = driver.manage().window().getSize();
                driver.manage().window().setSize(new Dimension(outer.getWidth() + dw, outer.getHeight() + dh));
            }
        }
        List<?> inner = (List<?>) js("return [window.innerWidth, window.innerHeight, window.devicePixelRatio];");
        int width = ((Number) inner.get(0)).intValue();
        int height = ((Number) inner.get(1)).intValue();
        if (width != config.width() || height != config.height()) {
            throw new IllegalStateException("Viewport " + width + "x" + height + " вместо " + config.viewport()
                    + " (" + config.key() + ", DPR " + inner.get(2) + ")");
        }
    }

    // ------------------------------------------------------------------ сведения об устройстве

    public String name() {
        return name;
    }

    public ClientConfig config() {
        return config;
    }

    public WebDriver driver() {
        return driver;
    }

    /** Каталог профиля браузера этого логического устройства. */
    public Path profileDir() {
        return profileDir;
    }

    /** Имя браузера из сессии WebDriver (для протокола 7.4.4/7.4.11). */
    public String browserName() {
        return ((RemoteWebDriver) driver).getCapabilities().getBrowserName();
    }

    /** Версия браузера из сессии WebDriver (для протокола 7.4.4/7.4.11). */
    public String browserVersion() {
        return ((RemoteWebDriver) driver).getCapabilities().getBrowserVersion();
    }

    /** Текущий сетевой профиль; {@code null}, пока оболочка не загружена и канал не ограничен. */
    public NetworkProfile network() {
        return appliedNetwork;
    }

    public Duration timeout() {
        return BASE_TIMEOUT.multipliedBy(config.network().timeoutMultiplier());
    }

    // ------------------------------------------------------------------ навигация (шаги)

    /**
     * Открывает путь приложения ({@code /requests}, {@code /users?org=…}) и ждёт, пока оболочка проверит сессию.
     * Первая загрузка идёт без ограничения канала (TestPlan 8.1, п. 1 — «дождаться загрузки оболочки»),
     * после неё применяется сетевой профиль строки. Считается шагом.
     */
    public UiDevice open(String path) {
        step("открыть " + path);
        driver.get(baseUrl + path);
        awaitShell();
        if (!shellLoaded) {
            shellLoaded = true;
            network(config.network());
        }
        return this;
    }

    /** Перезагрузка страницы без очистки профиля. Считается шагом. */
    public UiDevice reload() {
        step("обновить страницу");
        driver.navigate().refresh();
        awaitShell();
        return this;
    }

    /** Кнопка «Назад» браузера. Считается шагом. */
    public UiDevice back() {
        step("назад");
        driver.navigate().back();
        awaitShell();
        return this;
    }

    /** Путь и запрос текущего адреса без хоста: {@code /requests?org=…}. */
    public String currentPath() {
        Object path = js("return window.location.pathname + window.location.search;");
        return String.valueOf(path);
    }

    private void awaitShell() {
        waitUntil("загрузка оболочки приложения", d -> {
            Object ready = js("return document.readyState === 'complete' && !!document.getElementById('root')"
                    + " && document.getElementById('root').childElementCount > 0"
                    + " && !document.querySelector('[data-testid=\"app-loading\"]');");
            return Boolean.TRUE.equals(ready);
        });
    }

    // ------------------------------------------------------------------ поиск по data-testid

    /** Локатор по {@code data-testid} — единственный допустимый способ поиска в UI-тестах. */
    public static By testId(String id) {
        return By.cssSelector("[data-testid='" + id + "']");
    }

    /** Все элементы, чей {@code data-testid} начинается с префикса (строки списков: {@code registry-row-}). */
    public static By testIdPrefix(String prefix) {
        return By.cssSelector("[data-testid^='" + prefix + "']");
    }

    /** Видимый элемент; ждёт его появления. */
    public WebElement find(String id) {
        return waitUntil("видим " + id, ExpectedConditions.visibilityOfElementLocated(testId(id)));
    }

    /** Элемент в DOM (может быть невидим); ждёт его появления. */
    public WebElement findPresent(String id) {
        return waitUntil("есть в DOM " + id, ExpectedConditions.presenceOfElementLocated(testId(id)));
    }

    /** Элементы с префиксом {@code data-testid} без ожидания. */
    public List<WebElement> findAll(String prefix) {
        return driver.findElements(testIdPrefix(prefix));
    }

    /**
     * Ключи строк списка в порядке DOM: для префикса {@code registry-row-} — идентификаторы заявок, для
     * {@code manifest-row-} — номера позиций. Поля строк ({@code users-row-<id>-role}) не считаются: ключом
     * признаётся только UUID, число или код в верхнем регистре ({@code supplies-row-WATER}).
     */
    public List<String> rowKeys(String prefix) {
        List<String> keys = new ArrayList<>();
        for (WebElement element : driver.findElements(testIdPrefix(prefix))) {
            String key = element.getDomAttribute("data-testid").substring(prefix.length());
            if (ROW_KEY.matcher(key).matches()) {
                keys.add(key);
            }
        }
        return keys;
    }

    /** Есть ли элемент в DOM сейчас — без ожидания (проверка отсутствия после ожидания другого элемента). */
    public boolean isPresent(String id) {
        return !driver.findElements(testId(id)).isEmpty();
    }

    public boolean isDisplayed(String id) {
        List<WebElement> found = driver.findElements(testId(id));
        return !found.isEmpty() && found.get(0).isDisplayed();
    }

    /** Видимый текст элемента. */
    public String text(String id) {
        return find(id).getText();
    }

    /** Значение поля ввода. */
    public String value(String id) {
        return findPresent(id).getDomProperty("value");
    }

    /** Атрибут элемента ({@code data-status}, {@code disabled}, {@code aria-pressed} …). */
    public String attribute(String id, String attribute) {
        return findPresent(id).getDomAttribute(attribute);
    }

    public boolean isEnabled(String id) {
        return findPresent(id).isEnabled();
    }

    // ------------------------------------------------------------------ действия

    /** Нажатие на элемент, меняющее экран или отправляющее данные. Считается шагом. */
    public UiDevice click(String id) {
        WebElement element = waitUntil("доступен для нажатия " + id, ExpectedConditions.elementToBeClickable(testId(id)));
        step("нажать " + id);
        element.click();
        return this;
    }

    /**
     * Ввод с клавиатуры: поле очищается и заполняется текстом. Шагом не считается.
     * <p>На macOS Chrome сочетание CONTROL+A не выделяет содержимое поля, поэтому используется
     * платформенное сочетание (COMMAND+A), а если значение всё равно не очистилось — запасной
     * путь через выделение/нативный сеттер (инцидент из аудита UI-68/75/86/99).
     */
    public UiDevice type(String id, String text) {
        WebElement element = find(id);
        element.click();
        // Надёжная очистка: выделяем всё содержимое поля (работает и для type=number, и на macOS,
        // где CONTROL+A не выделяет текст в Chrome), затем Backspace. Если после этого значение
        // осталось (нестандартное поведение), очищаем его нативным сеттером.
        js("arguments[0].focus(); arguments[0].select();", element);
        element.sendKeys(Keys.BACK_SPACE);
        String left = String.valueOf(js("return arguments[0].value == null ? '' : String(arguments[0].value);", element));
        if (!left.isEmpty()) {
            js(SET_VALUE_SCRIPT, element, "");
            js("arguments[0].focus();", element);
        }
        if (!text.isEmpty()) {
            element.sendKeys(text);
        }
        return this;
    }

    /**
     * Установка значения через нативный сеттер и событие input — для полей date/time, где ввод
     * с клавиатуры зависит от локали браузера. Шагом не считается.
     */
    public UiDevice fill(String id, String value) {
        js(SET_VALUE_SCRIPT, find(id), value);
        return this;
    }

    /** Выбор варианта списка по значению {@code value}. Шагом не считается. */
    public UiDevice select(String id, String value) {
        new Select(find(id)).selectByValue(value);
        return this;
    }

    /** Выбор варианта списка по видимому тексту. Шагом не считается. */
    public UiDevice selectByText(String id, String text) {
        new Select(find(id)).selectByVisibleText(text);
        return this;
    }

    /** Флажок в нужное положение. Шагом не считается. */
    public UiDevice setChecked(String id, boolean checked) {
        WebElement element = find(id);
        if (element.isSelected() != checked) {
            element.click();
        }
        return this;
    }

    // ------------------------------------------------------------------ ожидания

    /** Ждёт условие с таймаутом устройства; сообщение попадает в ошибку при истечении. */
    public <T> T waitUntil(String description, Function<WebDriver, T> condition) {
        return waitUntil(description, timeout(), condition);
    }

    public <T> T waitUntil(String description, Duration timeout, Function<WebDriver, T> condition) {
        WebDriverWait wait = new WebDriverWait(driver, timeout, Duration.ofMillis(100));
        wait.withMessage(() -> "Не дождались за " + timeout.toSeconds() + " с: " + description + " [" + name + ", " + config.key() + "]");
        return wait.until(condition);
    }

    public UiDevice waitVisible(String id) {
        find(id);
        return this;
    }

    /** Ждёт, пока элемента не станет в DOM либо он скроется. */
    public UiDevice waitGone(String id) {
        waitUntil("исчез " + id, ExpectedConditions.invisibilityOfElementLocated(testId(id)));
        return this;
    }

    /** Ждёт, пока текст элемента будет содержать подстроку. */
    public UiDevice waitText(String id, String substring) {
        waitUntil("«" + substring + "» в " + id, ExpectedConditions.textToBePresentInElementLocated(testId(id), substring));
        return this;
    }

    /** Ждёт, пока атрибут элемента примет значение. */
    public UiDevice waitAttribute(String id, String attribute, String value) {
        waitUntil(attribute + "=" + value + " у " + id, ExpectedConditions.attributeToBe(testId(id), attribute, value));
        return this;
    }

    /** Ждёт, пока число строк списка ({@link #rowKeys(String)}) станет равным ожидаемому. */
    public UiDevice waitRowCount(String prefix, int count) {
        waitUntil(count + " строк " + prefix + "<ключ>", d -> rowKeys(prefix).size() == count);
        return this;
    }

    // ------------------------------------------------------------------ вёрстка и доказательства

    /** На сколько CSS-пикселей документ шире окна (0 — горизонтальной прокрутки нет). */
    public long horizontalOverflow() {
        Object value = js("return Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth);");
        return ((Number) value).longValue();
    }

    /** Обрезан ли текст элемента (содержимое шире или выше видимой области). */
    public boolean isClipped(String id) {
        Object value = js("const el = arguments[0]; return el.scrollWidth > el.clientWidth + 1"
                + " && getComputedStyle(el).overflowX !== 'visible';", findPresent(id));
        return Boolean.TRUE.equals(value);
    }

    /** Снимок экрана в {@code dir/<имя>.png}. */
    public Path screenshot(Path dir, String fileName) {
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(fileName + ".png");
            Files.write(target, ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES));
            return target;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Журнал консоли браузера, накопленный с прошлого вызова (Chrome — goog:loggingPrefs, Firefox — BiDi). */
    public List<String> drainConsole() {
        List<String> lines = new ArrayList<>();
        if (driver instanceof ChromiumDriver) {
            try {
                for (LogEntry entry : driver.manage().logs().get(LogType.BROWSER)) {
                    lines.add(Instant.ofEpochMilli(entry.getTimestamp()) + " " + entry.getLevel() + " " + entry.getMessage());
                }
            } catch (RuntimeException e) {
                lines.add("Журнал консоли недоступен: " + e.getMessage());
            }
        }
        synchronized (consoleLog) {
            lines.addAll(consoleLog);
            consoleLog.clear();
        }
        return lines;
    }

    /** Снимок, HTML страницы и журнал консоли — доказательства при сбое (TestPlan 5.2.4, п. 8). */
    void captureEvidence(Path dir, String prefix, Throwable failure) {
        String base = prefix + "-" + name;
        try {
            Files.createDirectories(dir);
            try {
                screenshot(dir, base);
            } catch (RuntimeException e) {
                Files.writeString(dir.resolve(base + ".png.txt"), "Снимок не получен: " + e, StandardCharsets.UTF_8);
            }
            StringBuilder log = new StringBuilder()
                    .append("Устройство: ").append(name).append('\n')
                    .append("Строка матрицы: ").append(config).append('\n');
            try {
                log.append("Браузер: ").append(browserName()).append(' ').append(browserVersion()).append('\n')
                        .append("Адрес: ").append(driver.getCurrentUrl()).append('\n');
            } catch (RuntimeException e) {
                log.append("Браузер недоступен: ").append(e.getMessage()).append('\n');
            }
            log.append("Сеть: ").append(appliedNetwork).append('\n')
                    .append("Сбой: ").append(failure).append("\n\n-- журнал консоли --\n");
            drainConsole().forEach(line -> log.append(line).append('\n'));
            Files.writeString(dir.resolve(base + ".log"), log, StandardCharsets.UTF_8);
            try {
                Files.writeString(dir.resolve(base + ".html"), driver.getPageSource(), StandardCharsets.UTF_8);
            } catch (RuntimeException ignored) {
                // страница недоступна — снимка и журнала достаточно
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ сеть

    /**
     * Применяет сетевой профиль TestPlan 8.1 через CDP {@code Network.emulateNetworkConditions}.
     * Firefox поддерживает только ONLINE без ограничения канала — остальное прерывает тест с причиной.
     */
    public UiDevice network(NetworkProfile profile) {
        if (driver instanceof ChromiumDriver chromium) {
            chromium.executeCdpCommand("Network.enable", Map.of());
            Map<String, Object> conditions = new LinkedHashMap<>();
            conditions.put("offline", profile.offline());
            conditions.put("latency", profile.latencyMs());
            conditions.put("downloadThroughput", profile.offline() ? 0 : profile.throughputBytesPerSecond());
            conditions.put("uploadThroughput", profile.offline() ? 0 : profile.throughputBytesPerSecond());
            chromium.executeCdpCommand("Network.emulateNetworkConditions", conditions);
        } else if (profile != NetworkProfile.ONLINE) {
            throw new org.opentest4j.TestAbortedException("Сетевой профиль «" + profile.key()
                    + "» не эмулируется в " + config.browser().key() + " — проверяется в Chrome");
        }
        appliedNetwork = profile;
        return this;
    }

    // ------------------------------------------------------------------ служебное

    /** Выполняет JavaScript на странице (для проверок вёрстки и состояния, не для поиска элементов). */
    public Object js(String script, Object... args) {
        return ((JavascriptExecutor) driver).executeScript(script, args);
    }

    private void step(String description) {
        stepRecorder.accept(name + ": " + description);
    }

    /** Закрывает браузер, оставляя профиль на диске (для перезапуска того же устройства). */
    void quitKeepingProfile() {
        try {
            if (logInspector != null) {
                logInspector.close();
            }
        } catch (RuntimeException ignored) {
            // сессия уже закрыта
        }
        try {
            driver.quit();
        } catch (RuntimeException ignored) {
            // браузер уже завершён
        }
    }

    /** Закрывает браузер и удаляет профиль устройства. */
    @Override
    public void close() {
        quitKeepingProfile();
        deleteProfile();
    }

    /** Удаляет профиль; Chrome может ещё держать файлы — повторяем недолго, остаток уберёт ОС из temp. */
    private void deleteProfile() {
        Instant deadline = Instant.now().plusSeconds(5);
        while (Files.exists(profileDir) && Instant.now().isBefore(deadline)) {
            try (Stream<Path> paths = Files.walk(profileDir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
            } catch (IOException | UncheckedIOException ignored) {
                // файлы ещё заняты
            }
            LockSupport.parkNanos(Duration.ofMillis(200).toNanos());
        }
    }

    @Override
    public String toString() {
        return name + " [" + config.key() + "]";
    }
}
