package com.karavany.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.karavany.ui.Browser;
import com.karavany.ui.ClientConfig;
import com.karavany.ui.NetworkProfile;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * CFG-01…CFG-07: матрица клиентских конфигураций (TestPlan 5.2.11, 8.1; DC-3…DC-5). Файл
 * {@code backend/src/test/resources/config/matrix.json} — единственный источник строк: desktop Chrome 1024×768
 * Online, Pip-Boy Chrome 512×256 Online touch и Pip-Boy Chrome 256×128 Online touch (DPR 1).
 *
 * <p>Тест читает матрицу и проверяет её согласованность с кодом {@link ClientConfig}/{@link NetworkProfile}/
 * {@link Browser} и с проектами Playwright {@code tests/e2e/playwright.config.ts} (desktop 1024×768; mobile
 * 512×256, isMobile + hasTouch, DPR 1). Допустимые строки проверяются валидатором, недопустимые (чужой браузер
 * или сеть, touch у desktop, viewport вне 8.1, повтор/несовпадение ключа, пропуск поля) отклоняются.
 * Сценарии Selenium по строкам матрицы не запускаются: базовый UI-слой проверяется Playwright-проектами, а
 * Selenium-набор по аудиту нестабилен (см. docs/BackendTestGaps.md).
 */
class ClientConfigMatrixTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonNode MATRIX = loadMatrix();
    private static final Path REPO_ROOT = Path.of("..").toAbsolutePath().normalize();
    private static final String DESKTOP_KEY = "chrome-1024x768-online";
    private static final String PIPBOY_512_KEY = "chrome-512x256-online-touch";
    private static final String PIPBOY_256_KEY = "chrome-256x128-online-touch";

    // ================================================================== CFG-01: обязательные строки и ClientConfig

    @Test
    @DisplayName("CFG-01 / DC-4, DC-5, 8.1: матрица содержит обязательные строки desktop chrome-1024x768-online, Pip-Boy "
            + "chrome-512x256-online-touch и chrome-256x128-online-touch; ключ и поля строки совпадают с ClientConfig.of / "
            + "desktop / pipBoy, DPR = 1")
    void requiredRowsMatchClientConfig() {
        JsonNode rows = MATRIX.get("rows");
        assertThat(rows.isArray()).isTrue();
        assertThat(rows).hasSizeGreaterThanOrEqualTo(3);
        List<String> keys = new ArrayList<>();
        rows.forEach(row -> keys.add(row.get("key").asText()));
        assertThat(keys).contains(DESKTOP_KEY, PIPBOY_512_KEY, PIPBOY_256_KEY);
        assertThat(new HashSet<>(keys)).as("ключи строк уникальны").hasSize(keys.size());

        JsonNode desktopRow = row(DESKTOP_KEY);
        JsonNode pip512Row = row(PIPBOY_512_KEY);
        JsonNode pip256Row = row(PIPBOY_256_KEY);

        // Строка — ровно то, что собирает ClientConfig.of из её же полей (ключ выводится из параметров).
        for (JsonNode row : rows) {
            ClientConfig config = toClientConfig(row);
            assertThat(config.key()).as("ключ строки %s", row.get("key").asText()).isEqualTo(row.get("key").asText());
            assertThat(config.width()).isEqualTo(row.get("width").asInt());
            assertThat(config.height()).isEqualTo(row.get("height").asInt());
            assertThat(config.touch()).isEqualTo(row.get("touch").asBoolean());
        }

        // Фабрики ClientConfig дают те же строки, что и матрица.
        assertThat(ClientConfig.desktop(Browser.CHROME)).isEqualTo(toClientConfig(desktopRow));
        assertThat(ClientConfig.desktop(Browser.CHROME).key()).isEqualTo(DESKTOP_KEY);
        assertThat(ClientConfig.desktop(Browser.CHROME).viewport()).isEqualTo("1024×768");
        assertThat(ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE)).isEqualTo(toClientConfig(pip512Row));
        assertThat(ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE).key()).isEqualTo(PIPBOY_512_KEY);
        assertThat(ClientConfig.pipBoy(512, 256, NetworkProfile.ONLINE).viewport()).isEqualTo("512×256");
        assertThat(ClientConfig.pipBoy(256, 128, NetworkProfile.ONLINE)).isEqualTo(toClientConfig(pip256Row));
        assertThat(ClientConfig.pipBoy(256, 128, NetworkProfile.ONLINE).key()).isEqualTo(PIPBOY_256_KEY);

        // Стационарный — мышь, полевые — сенсорный ввод; DPR матрицы и UI-стенда всегда 1 (8.1, п. 2).
        assertThat(toClientConfig(desktopRow).touch()).isFalse();
        assertThat(desktopRow.get("profile").asText()).isEqualTo("desktop");
        assertThat(pip512Row.get("profile").asText()).isEqualTo("pipboy");
        assertThat(pip256Row.get("profile").asText()).isEqualTo("pipboy");
        assertThat(toClientConfig(pip512Row).touch()).isTrue();
        assertThat(toClientConfig(pip256Row).touch()).isTrue();
        assertThat(MATRIX.get("defaults").get("deviceScaleFactor").asInt()).isEqualTo(1);
    }

    // ================================================================== CFG-02: допустимость каждой строки

    static Stream<Arguments> rowArguments() {
        List<Arguments> result = new ArrayList<>();
        MATRIX.get("rows").forEach(row -> result.add(Arguments.of(row.get("key").asText(), row)));
        return result.stream();
    }

    @ParameterizedTest(name = "CFG-02 / DC-4, DC-5, 8.1 — строка {0}: допустимые браузер, сеть, viewport и touch")
    @MethodSource("rowArguments")
    @DisplayName("CFG-02 / DC-4, DC-5, 8.1: каждая строка матрицы допустима — браузер и сеть из allowed, viewport из 8.1, "
            + "touch только у Pip-Boy, ключ выведен из параметров и проверяется валидатором")
    void everyMatrixRowIsValid(String key, JsonNode row) {
        validateRow(row, new HashSet<>());
        JsonNode allowed = MATRIX.get("allowed");
        assertThat(texts(allowed.get("browsers"))).contains(row.get("browser").asText());
        assertThat(texts(allowed.get("networks"))).contains(row.get("network").asText());
        assertThat(texts(allowed.get("profiles"))).contains(row.get("profile").asText());
        assertThat(texts(allowed.get("viewports")))
                .contains(row.get("width").asInt() + "x" + row.get("height").asInt());

        ClientConfig config = toClientConfig(row);
        assertThat(config.key()).isEqualTo(key);
        assertThat(config.touch()).as("сенсорный ввод только у Pip-Boy").isEqualTo("pipboy".equals(row.get("profile").asText()));
        assertThat(config.network()).isEqualTo(NetworkProfile.parse(row.get("network").asText()));
        assertThat(config.browser()).isEqualTo(Browser.parse(row.get("browser").asText()));
        assertThat(MATRIX.get("defaults").get("deviceScaleFactor").asInt()).isEqualTo(1);
    }

    // ================================================================== CFG-03: недопустимые строки отклоняются

    @Test
    @DisplayName("CFG-03 / DC-4, DC-5, 8.1: валидатор матрицы отклоняет недопустимые строки — чужой браузер или сеть, "
            + "touch у desktop, viewport вне 8.1, повтор или несовпадение ключа, пропуск поля; корректные строки проходят")
    void invalidMatrixRowsAreRejected() {
        JsonNode rows = MATRIX.get("rows");
        Set<String> seen = new HashSet<>();
        for (JsonNode row : rows) {
            validateRow(row, seen);
        }
        ObjectNode desktop = (ObjectNode) row(DESKTOP_KEY).deepCopy();
        ObjectNode pipboy = (ObjectNode) row(PIPBOY_512_KEY).deepCopy();

        List<ObjectNode> invalid = new ArrayList<>();
        invalid.add(with(desktop, "browser", "opera"));            // браузера нет в allowed (Opera — только ручной чек-лист)
        invalid.add(with(desktop, "network", "4g"));               // сети нет в 8.1
        invalid.add(with(desktop, "touch", true));                 // desktop — мышь, не сенсор
        invalid.add(with(desktop, "width", 0));                    // viewport должен быть положительным
        invalid.add(with(desktop, "key", "chrome-1024x768-online-touch")); // ключ не выводится из параметров
        ObjectNode noHeight = desktop.deepCopy();
        noHeight.remove("height");                                 // обязательное поле пропущено
        invalid.add(noHeight);
        ObjectNode wrongViewport = with(desktop, "width", 800);
        wrongViewport.put("height", 600);
        wrongViewport.put("key", "chrome-800x600-online");        // 800×600 нет среди viewport 8.1
        invalid.add(wrongViewport);
        ObjectNode pipboyMouse = with(pipboy, "touch", false);
        pipboyMouse.put("key", "chrome-512x256-online");           // Pip-Boy обязан быть сенсорным
        invalid.add(pipboyMouse);

        for (ObjectNode bad : invalid) {
            assertThatThrownBy(() -> validateRow(bad, new HashSet<>()))
                    .as("строка %s должна быть отклонена", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        // Повтор ключа отклоняется, даже если строка сама по себе корректна.
        assertThatThrownBy(() -> validateRow(desktop, new HashSet<>(Set.of(DESKTOP_KEY))))
                .isInstanceOf(IllegalArgumentException.class);

        // Исходные строки матрицы не испорчены проверками копий.
        for (JsonNode row : rows) {
            validateRow(row, new HashSet<>());
        }
    }

    // ================================================================== CFG-04: согласованность с Playwright

    @Test
    @DisplayName("CFG-04 / DC-4, DC-5, 5.2.11: проекты Playwright desktop (chromium 1024×768) и mobile (chromium 512×256, "
            + "isMobile, hasTouch, DPR 1) согласованы со строками матрицы; строки с playwrightProject ссылаются на "
            + "существующие проекты, у 256×128 проекта нет")
    void playwrightProjectsMatchMatrix() throws IOException {
        Path configPath = REPO_ROOT.resolve("tests").resolve("e2e").resolve("playwright.config.ts");
        assertThat(configPath).as("файл проектов Playwright").exists();
        String ts = Files.readString(configPath, StandardCharsets.UTF_8);

        assertThat(countMatches(ts, "name:\\s*'desktop'")).isEqualTo(1);
        assertThat(countMatches(ts, "name:\\s*'mobile'")).isEqualTo(1);

        Matcher desktop = Pattern.compile("name:\\s*'desktop'[\\s\\S]*?browserName:\\s*'chromium'[\\s\\S]*?"
                + "viewport:\\s*\\{\\s*width:\\s*(\\d+),\\s*height:\\s*(\\d+)\\s*}").matcher(ts);
        assertThat(desktop.find()).as("проект desktop: chromium и viewport").isTrue();
        assertThat(Integer.parseInt(desktop.group(1))).isEqualTo(1024);
        assertThat(Integer.parseInt(desktop.group(2))).isEqualTo(768);

        Matcher mobile = Pattern.compile("name:\\s*'mobile'[\\s\\S]*?browserName:\\s*'chromium'[\\s\\S]*?"
                + "viewport:\\s*\\{\\s*width:\\s*(\\d+),\\s*height:\\s*(\\d+)\\s*}[\\s\\S]*?"
                + "screen:\\s*\\{\\s*width:\\s*(\\d+),\\s*height:\\s*(\\d+)\\s*}[\\s\\S]*?"
                + "isMobile:\\s*true[\\s\\S]*?hasTouch:\\s*true[\\s\\S]*?deviceScaleFactor:\\s*(\\d+)").matcher(ts);
        assertThat(mobile.find()).as("проект mobile: chromium, viewport 512×256, isMobile, hasTouch, DPR 1").isTrue();
        assertThat(Integer.parseInt(mobile.group(1))).isEqualTo(512);
        assertThat(Integer.parseInt(mobile.group(2))).isEqualTo(256);
        assertThat(Integer.parseInt(mobile.group(3))).isEqualTo(512);
        assertThat(Integer.parseInt(mobile.group(4))).isEqualTo(256);
        assertThat(Integer.parseInt(mobile.group(5))).isEqualTo(1);

        // Матрица и Playwright перечисляют одни и те же проекты, и параметры строк совпадают с проектами.
        Set<String> matrixProjects = new HashSet<>();
        for (JsonNode row : MATRIX.get("rows")) {
            JsonNode project = row.get("playwrightProject");
            if (project == null || project.isNull()) {
                continue;
            }
            matrixProjects.add(project.asText());
            if ("desktop".equals(project.asText())) {
                assertThat(row.get("width").asInt()).isEqualTo(1024);
                assertThat(row.get("height").asInt()).isEqualTo(768);
                assertThat(row.get("touch").asBoolean()).isFalse();
            } else if ("mobile".equals(project.asText())) {
                assertThat(row.get("width").asInt()).isEqualTo(512);
                assertThat(row.get("height").asInt()).isEqualTo(256);
                assertThat(row.get("touch").asBoolean()).isTrue();
                assertThat(row.get("profile").asText()).isEqualTo("pipboy");
            } else {
                throw new AssertionError("Неизвестный проект Playwright в матрице: " + project.asText());
            }
        }
        assertThat(matrixProjects).containsExactlyInAnyOrder("desktop", "mobile");

        // У минимального Pip-Boy 256×128 отдельного проекта Playwright нет — строка не должна молча притворяться
        // покрытой проектом.
        JsonNode small = row(PIPBOY_256_KEY);
        assertThat(small.has("playwrightProject")).isTrue();
        assertThat(small.get("playwrightProject").isNull()).isTrue();
        long withoutProject = 0;
        for (JsonNode row : MATRIX.get("rows")) {
            if (row.has("playwrightProject") && row.get("playwrightProject").isNull()) {
                withoutProject++;
            }
        }
        assertThat(withoutProject).as("строки без проекта Playwright — только 256×128").isEqualTo(1);
    }

    // ================================================================== CFG-05: применение строки через -Dui.*

    @Test
    @DisplayName("CFG-05 / DC-4, DC-5, 8.1: строка матрицы применяется через системные свойства -Dui.* — умолчание даёт "
            + "desktop chrome-1024x768-online, -Dui.viewport=512x256 -Dui.touch=true — строку Pip-Boy; неверный "
            + "viewport отклоняется")
    void matrixRowIsAppliedFromSystemProperties() {
        List<String> keys = List.of("ui.browser", "ui.viewport", "ui.network", "ui.touch");
        Map<String, String> saved = new LinkedHashMap<>();
        keys.forEach(key -> saved.put(key, System.getProperty(key)));
        try {
            keys.forEach(System::clearProperty);
            ClientConfig defaults = ClientConfig.fromSystemProperties();
            assertThat(defaults).isEqualTo(toClientConfig(row(DESKTOP_KEY)));
            assertThat(defaults.key()).isEqualTo(DESKTOP_KEY);
            assertThat(defaults.touch()).isFalse();

            System.setProperty("ui.browser", "chrome");
            System.setProperty("ui.viewport", "512x256");
            System.setProperty("ui.network", "online");
            System.setProperty("ui.touch", "true");
            ClientConfig pipBoy = ClientConfig.fromSystemProperties();
            assertThat(pipBoy).isEqualTo(toClientConfig(row(PIPBOY_512_KEY)));
            assertThat(pipBoy.key()).isEqualTo(PIPBOY_512_KEY);
            assertThat(pipBoy.touch()).isTrue();
            assertThat(pipBoy.viewport()).isEqualTo("512×256");

            // Сетевой профиль limited из allowed: тот же viewport и touch, меняется только сеть.
            System.setProperty("ui.network", "limited");
            ClientConfig limited = ClientConfig.fromSystemProperties();
            assertThat(limited.key()).isEqualTo("chrome-512x256-limited-touch");
            assertThat(limited.network()).isEqualTo(NetworkProfile.LIMITED);
            assertThat(limited.touch()).isTrue();

            // Заведомо неверный viewport не игнорируется молча.
            System.setProperty("ui.viewport", "512");
            assertThatThrownBy(ClientConfig::fromSystemProperties).isInstanceOf(IllegalArgumentException.class);
        } finally {
            keys.forEach(key -> {
                String value = saved.get(key);
                if (value == null) {
                    System.clearProperty(key);
                } else {
                    System.setProperty(key, value);
                }
            });
        }
    }

    // ================================================================== CFG-06: сетевые профили и браузеры

    @Test
    @DisplayName("CFG-06 / DC-4, 8.1 п. 3: сетевые профили allowed и NetworkProfile согласованы — online 10 Мбит/с RTT "
            + "100 мс, limited 256 Кбит/с RTT 1000 мс, offline без связи; браузеры allowed совпадают с Browser, "
            + "неизвестные значения отклоняются")
    void allowedNetworksAndBrowsersMatchCode() {
        JsonNode allowed = MATRIX.get("allowed");
        assertThat(texts(allowed.get("networks"))).containsExactly("online", "limited", "offline");
        assertThat(texts(allowed.get("networks"))).containsExactlyElementsOf(
                Arrays.stream(NetworkProfile.values()).map(NetworkProfile::key).toList());
        assertThat(texts(allowed.get("browsers"))).containsExactly("chrome", "firefox");
        assertThat(texts(allowed.get("browsers"))).containsExactlyElementsOf(
                Arrays.stream(Browser.values()).map(Browser::key).toList());

        assertThat(NetworkProfile.ONLINE.downloadKbps()).isEqualTo(10_000);
        assertThat(NetworkProfile.ONLINE.latencyMs()).isEqualTo(100);
        assertThat(NetworkProfile.ONLINE.timeoutMultiplier()).isEqualTo(2);
        assertThat(NetworkProfile.ONLINE.throughputBytesPerSecond()).isEqualTo(1_250_000L);
        assertThat(NetworkProfile.ONLINE.offline()).isFalse();

        assertThat(NetworkProfile.LIMITED.downloadKbps()).isEqualTo(256);
        assertThat(NetworkProfile.LIMITED.latencyMs()).isEqualTo(1000);
        assertThat(NetworkProfile.LIMITED.timeoutMultiplier()).isEqualTo(8);
        assertThat(NetworkProfile.LIMITED.throughputBytesPerSecond()).isEqualTo(32_000L);

        assertThat(NetworkProfile.OFFLINE.downloadKbps()).isZero();
        assertThat(NetworkProfile.OFFLINE.latencyMs()).isZero();
        assertThat(NetworkProfile.OFFLINE.offline()).isTrue();
        assertThat(NetworkProfile.OFFLINE.throughputBytesPerSecond()).isZero();

        assertThatThrownBy(() -> NetworkProfile.parse("4g")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Browser.parse("opera")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ClientConfig.of(Browser.CHROME, 0, 768, NetworkProfile.ONLINE, false))
                .isInstanceOf(IllegalArgumentException.class);

        ClientConfig limited = ClientConfig.of(Browser.CHROME, 512, 256, NetworkProfile.LIMITED, true);
        assertThat(limited.key()).isEqualTo("chrome-512x256-limited-touch");
        assertThat(limited.network().timeoutMultiplier()).isEqualTo(8);
    }

    // ================================================================== CFG-07: версии серверных компонентов

    @Test
    @DisplayName("CFG-07 / DC-3, DC-4, DC-5, 5.2.11 п. 5, 8.2: версии серверных компонентов в docker-compose.yml, "
            + "mock-integrations/Dockerfile и build.gradle согласованы с SAD / 8.2 — PostgreSQL 16, MongoDB 7, "
            + "mock-intel Node 22, Spring Boot 3.3.5, Java 21")
    void serverComponentVersionsMatchSad() throws IOException {
        String compose = Files.readString(REPO_ROOT.resolve("docker-compose.yml"), StandardCharsets.UTF_8);
        assertThat(compose).contains("image: postgres:16");
        assertThat(compose).contains("image: mongo:7");

        // 22.12.2026 Wasteland Intel + NCR — собственный Node-мок с веб-пультом вместо WireMock
        // (контракт /threats и /ncr/tolls/{code} сохранён; см. docs/MockServices.md).
        assertThat(compose).contains("mock-intel:").contains("build: ./mock-integrations");
        String mockDockerfile = Files.readString(REPO_ROOT.resolve("mock-integrations").resolve("Dockerfile"),
                StandardCharsets.UTF_8);
        assertThat(mockDockerfile).contains("FROM node:22-alpine");
        assertThat(Files.exists(REPO_ROOT.resolve("mock-integrations").resolve("server.js"))).isTrue();

        String gradle = Files.readString(REPO_ROOT.resolve("backend").resolve("build.gradle"), StandardCharsets.UTF_8);
        assertThat(gradle).contains("id 'org.springframework.boot' version '3.3.5'");
        assertThat(gradle).contains("JavaLanguageVersion.of(21)");

        String sad = Files.readString(REPO_ROOT.resolve("docs").resolve("SAD.md"), StandardCharsets.UTF_8);
        assertThat(sad).contains("Spring Boot 3.3.5");
        assertThat(sad).contains("PostgreSQL 16");
        assertThat(sad).contains("MongoDB 7");
    }

    // ================================================================== помощники

    private static JsonNode loadMatrix() {
        try (InputStream in = ClientConfigMatrixTest.class.getClassLoader().getResourceAsStream("config/matrix.json")) {
            assertThat(in).as("backend/src/test/resources/config/matrix.json должен быть в classpath").isNotNull();
            return JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException("Не удалось прочитать config/matrix.json", e);
        }
    }

    private static JsonNode row(String key) {
        for (JsonNode row : MATRIX.get("rows")) {
            if (key.equals(row.get("key").asText())) {
                return row;
            }
        }
        throw new AssertionError("В матрице нет строки " + key);
    }

    private static ClientConfig toClientConfig(JsonNode row) {
        return ClientConfig.of(Browser.parse(row.get("browser").asText()), row.get("width").asInt(),
                row.get("height").asInt(), NetworkProfile.parse(row.get("network").asText()),
                row.get("touch").asBoolean());
    }

    /**
     * Валидатор строки матрицы: обязательные поля, допустимые значения allowed, положительный viewport из 8.1,
     * touch только у Pip-Boy (и только Chrome), ключ выведен из параметров и уникален.
     */
    private static void validateRow(JsonNode row, Set<String> seenKeys) {
        if (row == null || !row.isObject()) {
            throw new IllegalArgumentException("Строка матрицы должна быть объектом");
        }
        for (String field : List.of("key", "browser", "width", "height", "network", "touch", "profile")) {
            if (!row.hasNonNull(field)) {
                throw new IllegalArgumentException("В строке матрицы нет обязательного поля «" + field + "»");
            }
        }
        if (!row.get("width").isInt() || !row.get("height").isInt() || !row.get("touch").isBoolean()) {
            throw new IllegalArgumentException("Поля width/height/touch имеют неверный тип");
        }
        String key = row.get("key").asText();
        if (!seenKeys.add(key)) {
            throw new IllegalArgumentException("Повторяющийся ключ строки матрицы: " + key);
        }
        JsonNode allowed = MATRIX.get("allowed");
        String browser = row.get("browser").asText();
        String network = row.get("network").asText();
        String profile = row.get("profile").asText();
        if (!texts(allowed.get("browsers")).contains(browser)) {
            throw new IllegalArgumentException("Браузер «" + browser + "» не входит в allowed.browsers");
        }
        if (!texts(allowed.get("networks")).contains(network)) {
            throw new IllegalArgumentException("Сеть «" + network + "» не входит в allowed.networks");
        }
        if (!texts(allowed.get("profiles")).contains(profile)) {
            throw new IllegalArgumentException("Профиль «" + profile + "» не входит в allowed.profiles");
        }
        int width = row.get("width").asInt();
        int height = row.get("height").asInt();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Viewport должен быть положительным: " + width + "x" + height);
        }
        if (!texts(allowed.get("viewports")).contains(width + "x" + height)) {
            throw new IllegalArgumentException("Viewport " + width + "x" + height + " не входит в допустимые 8.1");
        }
        boolean touch = row.get("touch").asBoolean();
        if ("pipboy".equals(profile) && !touch) {
            throw new IllegalArgumentException("Полевой Pip-Boy обязан быть сенсорным (touch=true)");
        }
        if ("desktop".equals(profile) && touch) {
            throw new IllegalArgumentException("Стационарный терминал — мышь, touch=false");
        }
        if ("pipboy".equals(profile) && !"chrome".equals(browser)) {
            throw new IllegalArgumentException("Pip-Boy эмулируется только в Chrome");
        }
        Browser parsedBrowser = Browser.parse(browser);
        NetworkProfile parsedNetwork = NetworkProfile.parse(network);
        String derivedKey = ClientConfig.of(parsedBrowser, width, height, parsedNetwork, touch).key();
        if (!derivedKey.equals(key)) {
            throw new IllegalArgumentException("Ключ «" + key + "» не совпадает с ClientConfig.of: " + derivedKey);
        }
    }

    private static ObjectNode with(ObjectNode base, String field, String value) {
        ObjectNode copy = base.deepCopy();
        copy.put(field, value);
        return copy;
    }

    private static ObjectNode with(ObjectNode base, String field, int value) {
        ObjectNode copy = base.deepCopy();
        copy.put(field, value);
        return copy;
    }

    private static ObjectNode with(ObjectNode base, String field, boolean value) {
        ObjectNode copy = base.deepCopy();
        copy.put(field, value);
        return copy;
    }

    private static List<String> texts(JsonNode array) {
        List<String> result = new ArrayList<>();
        array.forEach(node -> result.add(node.asText()));
        return result;
    }

    private static int countMatches(String text, String regex) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }
}
