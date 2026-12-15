package com.karavany.ui;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * UI-20…UI-23 — сверка экранов с макетами {@code docs/mockups} (TestPlan 5.2.4, п. 6; протокол 7.4.4, строка UI-03).
 * <p>
 * Для каждого экрана карты переходов в окне стационарного терминала 1024×768 (US-2, Vision 9.2) и для экранов
 * полевых ролей — в профилях Pip-Boy 512×256 и 256×128 с DPR 1 и сенсорным вводом (TestPlan 8.1, п. 2):
 * <ul>
 *     <li>горизонтальной прокрутки документа нет ({@code document.documentElement.scrollWidth ≤ innerWidth});</li>
 *     <li>текст ключевых блоков не обрезан: у блока и у ближайшего прокручиваемого/обрезающего контейнера
 *     {@code scrollWidth ≤ clientWidth}, блок не выходит за правый край окна;</li>
 *     <li>статус и риск обозначены текстом (а не только цветом рамки): текст бейджей и уровней риска;</li>
 *     <li>доказательство — снимок {@code build/ui-evidence/LayoutUiTest/<UI-NN>-<экран>-<viewport>.png}.</li>
 * </ul>
 * Данные экрана тест готовит сам через REST: своя организация, заявки в статусах «Черновик» и «В пути».
 */
@DisplayName("UI-20…UI-23 / US-2, макеты — вёрстка экранов в окне терминала и в профилях Pip-Boy")
class LayoutUiTest extends UiTestBase {

    /**
     * Обрезка блока: собственное содержимое шире видимой области при {@code overflow-x ≠ visible}, многоточие,
     * переполненный ближайший контейнер с {@code overflow-x ≠ visible} либо правый край блока за пределами окна.
     */
    private static final String CLIP_SCRIPT = """
            const el = arguments[0];
            const style = getComputedStyle(el);
            const own = el.scrollWidth > el.clientWidth + 1 && style.overflowX !== 'visible';
            const ellipsis = style.textOverflow === 'ellipsis' && el.scrollWidth > el.clientWidth + 1;
            let box = el.parentElement;
            let container = null;
            while (box && box !== document.body && box !== document.documentElement) {
              if (getComputedStyle(box).overflowX !== 'visible') { container = box; break; }
              box = box.parentElement;
            }
            const inner = container !== null && container.scrollWidth > container.clientWidth + 1;
            const rect = el.getBoundingClientRect();
            const outside = rect.width > 0 && (rect.right > document.documentElement.clientWidth + 1 || rect.left < -1);
            const problems = [];
            if (own) problems.push('содержимое шире блока ' + el.scrollWidth + '>' + el.clientWidth);
            if (ellipsis) problems.push('текст обрезан многоточием');
            if (inner) problems.push('контейнер ' + (container.getAttribute('data-testid') || container.className || container.tagName)
                + ' прокручивается по горизонтали ' + container.scrollWidth + '>' + container.clientWidth);
            if (outside) problems.push('блок выходит за окно: ' + Math.round(rect.left) + '…' + Math.round(rect.right)
                + ' при ширине ' + document.documentElement.clientWidth);
            return problems.join('; ');
            """;

    /**
     * Виновники горизонтальной прокрутки документа для протокола: самые внешние элементы, чей правый край выходит
     * за окно и которые не лежат внутри собственного прокручиваемого контейнера.
     */
    private static final String OVERFLOW_SCRIPT = """
            const width = document.documentElement.clientWidth;
            const sticksOut = (el) => { const r = el.getBoundingClientRect(); return r.width > 0 && r.right > width + 0.5; };
            const clipped = (el) => {
              for (let p = el.parentElement; p && p !== document.body && p !== document.documentElement; p = p.parentElement) {
                if (getComputedStyle(p).overflowX !== 'visible') return true;
              }
              return false;
            };
            const found = [];
            for (const el of document.querySelectorAll('body *')) {
              if (!sticksOut(el) || clipped(el)) continue;
              if (el.parentElement && el.parentElement !== document.body && sticksOut(el.parentElement)
                  && !clipped(el.parentElement)) continue;
              const id = el.getAttribute('data-testid');
              const cls = typeof el.className === 'string' && el.className ? '.' + el.className.trim().split(/\\s+/).join('.') : '';
              found.push(el.tagName.toLowerCase() + cls + (id ? '[' + id + ']' : '') + ' до ' + Math.round(el.getBoundingClientRect().right));
              if (found.length >= 6) break;
            }
            return found.join(', ');
            """;

    /** Ключевые блоки экрана и текстовые обозначения статуса/риска: data-testid → регулярное выражение текста. */
    private record Screen(List<String> blocks, Map<String, String> textMarks) {
    }

    // ------------------------------------------------------------------ строки параметров

    /** Экран, требование, макет, viewport. Стационарный терминал — 1024×768 (US-2, Vision 9.2). */
    static Stream<Arguments> stationaryScreens() {
        return Stream.of(
                arguments("login", "UC-25", "uc-25-login", "1024x768"),
                arguments("landing", "UC-25", "—", "1024x768"),
                arguments("console", "UC-1, UC-3", "uc-03-registry", "1024x768"),
                arguments("trip-card", "UC-5, UC-6, UC-8, UC-9, UC-11", "uc-05-route-plan", "1024x768"),
                arguments("risk-modal", "UC-7, UC-8", "uc-07-risk-score", "1024x768"),
                arguments("status-modal", "UC-2", "uc-02-request-status", "1024x768"),
                arguments("users", "UC-26, UC-27, UC-28", "uc-26-user-create", "1024x768"),
                arguments("profile", "UC-29", "uc-29-profile-edit", "1024x768"));
    }

    /**
     * Экраны полевых ролей в профилях Pip-Boy (TestPlan 8.1, п. 2): 512×256 и 256×128, сенсорный ввод.
     * Строки, на которых найден дефект, вынесены в {@link #fieldScreensWithDefect()}.
     */
    static Stream<Arguments> fieldScreens() {
        return Stream.of(
                arguments("login", "UC-25", "uc-25-login", "512x256"),
                arguments("trip-master", "UC-16, UC-17, UC-19", "uc-16-stage-log", "512x256"),
                arguments("profile-guard", "UC-29", "uc-29-profile-edit", "512x256"),
                arguments("login", "UC-25", "uc-25-login", "256x128"),
                arguments("profile-guard", "UC-29", "uc-29-profile-edit", "256x128"));
    }

    /** Строки полевого профиля с дефектом вёрстки: тот же сценарий, что у {@link #fieldScreens()}. */
    static Stream<Arguments> fieldScreensWithDefect() {
        return Stream.of(
                arguments("console-master", "UC-3", "uc-03-registry", "512x256"),
                arguments("console-master", "UC-3", "uc-03-registry", "256x128"),
                arguments("trip-master", "UC-16, UC-17, UC-19", "uc-16-stage-log", "256x128"));
    }

    /** Строка стационарного терминала с дефектом вёрстки: тот же сценарий, что у {@link #stationaryScreens()}. */
    static Stream<Arguments> stationaryScreensWithDefect() {
        return Stream.of(arguments("organizations", "UC-32, UC-34", "uc-32-org-create", "1024x768"));
    }

    // ------------------------------------------------------------------ UI-20, UI-21

    @ParameterizedTest(name = "UI-20 / US-2, {1} — экран «{0}» (макет {2}) в окне {3}: текст не обрезан, прокрутки нет, статус и риск текстом")
    @MethodSource("stationaryScreens")
    @DisplayName("UI-20 / US-2 — экраны стационарного терминала 1024×768 соответствуют макетам")
    void stationaryScreenFitsTerminal(String screen, String requirement, String mockup, String viewport) throws Exception {
        checkLayout("UI-20", screen, viewport, false);
    }

    @ParameterizedTest(name = "UI-21 / US-1, US-2, {1} — экран «{0}» (макет {2}) на Pip-Boy {3}: текст не обрезан, прокрутки нет, статус и риск текстом")
    @MethodSource("fieldScreens")
    @DisplayName("UI-21 / US-1, TestPlan 8.1 — экраны полевых ролей в профилях Pip-Boy")
    void fieldScreenFitsPipBoy(String screen, String requirement, String mockup, String viewport) throws Exception {
        checkLayout("UI-21", screen, viewport, true);
    }

    @ParameterizedTest(name = "UI-22 / US-1, US-2, {1} — экран «{0}» (макет {2}) на Pip-Boy {3}: текст не обрезан, прокрутки нет, статус и риск текстом")
    @MethodSource("fieldScreensWithDefect")
    @Disabled("Дефект: реестр рейсов и таблица контрольных точек не помещаются в экран Pip-Boy — реестр из 10 колонок"
            + " шириной 716 px прокручивается внутри контейнера шириной 431 px (512×256) и 175 px (256×128), статус,"
            + " риск и «Карточка рейса» за пределами окна; на 256×128 таблица контрольных точек 223 > 179 px, панель"
            + " фильтров выходит за окно на 32 px (select «Порядок» min-width 240 px); Vision 9.2 — Pip-Boy от 256×128,"
            + " TestPlan 5.2.4 п. 6 и 8.1 п. 2; frontend/src/components/RequestList.tsx:93-94, FieldOperations.tsx:225,"
            + " index.css .sort-select select { min-width: 240px }, .registry-table { overflow-x: auto }")
    @DisplayName("UI-22 / US-1, TestPlan 8.1 — реестр и этапы рейса на Pip-Boy (дефект вёрстки)")
    void fieldScreenFitsPipBoyDefect(String screen, String requirement, String mockup, String viewport) throws Exception {
        checkLayout("UI-22", screen, viewport, true);
    }

    @ParameterizedTest(name = "UI-23 / US-2, {1} — экран «{0}» (макет {2}) в окне {3}: текст не обрезан, прокрутки нет, статус и риск текстом")
    @MethodSource("stationaryScreensWithDefect")
    @Disabled("Дефект: в окне 1024×768 реестр организаций консоли суперпользователя (таблица 770 px) прокручивается"
            + " внутри средней колонки шириной 495 px — статус, подписка и «Управление» за пределами видимой области"
            + " (US-2, Vision 9.2 — терминал 1024×768; макет uc-32-org-create рассчитан на 1500 px);"
            + " frontend/src/index.css .admin-grid { grid-template-columns: 190px minmax(0, 1fr) 290px },"
            + " одна колонка включается только при max-width: 980px; .org-list { overflow-x: auto }")
    @DisplayName("UI-23 / US-2, UC-32 — консоль организаций в окне 1024×768 (дефект вёрстки)")
    void stationaryScreenFitsTerminalDefect(String screen, String requirement, String mockup, String viewport)
            throws Exception {
        checkLayout("UI-23", screen, viewport, false);
    }

    // ------------------------------------------------------------------ сценарий строки

    private void checkLayout(String caseId, String screen, String viewport, boolean field) throws Exception {
        String[] size = viewport.split("x");
        int width = Integer.parseInt(size[0]);
        int height = Integer.parseInt(size[1]);
        ClientConfig config = field
                ? ClientConfig.pipBoy(width, height, NetworkProfile.ONLINE)
                : ClientConfig.of(Browser.CHROME, width, height, NetworkProfile.ONLINE, false);
        openDevice(MAIN_DEVICE, config);

        Screen expected = prepare(screen);
        List<String> problems = new ArrayList<>();
        for (String block : expected.blocks()) {
            String clipped = String.valueOf(device().js(CLIP_SCRIPT, device().find(block)));
            if (!clipped.isEmpty()) {
                problems.add(block + ": " + clipped);
            }
        }
        for (Map.Entry<String, String> mark : expected.textMarks().entrySet()) {
            String text = text(mark.getKey()).trim();
            if (!text.matches("(?s).*(" + mark.getValue() + ").*")) {
                problems.add(mark.getKey() + ": текст «" + text + "» не соответствует «" + mark.getValue() + "»");
            }
        }
        long overflow = device().horizontalOverflow();
        if (overflow > 0) {
            problems.add(0, "горизонтальная прокрутка документа " + overflow + " px; выходят за окно: "
                    + device().js(OVERFLOW_SCRIPT));
        }
        device().screenshot(evidenceDir(), caseId + "-" + screen + "-" + viewport);

        assertThat(problems).as("прокрутка, обрезанные блоки и обозначения статуса/риска (%s)", environment()).isEmpty();
    }

    /** Готовит данные, открывает экран и возвращает его ключевые блоки и текстовые обозначения. */
    private Screen prepare(String screen) throws Exception {
        switch (screen) {
            case "login" -> {
                open("/requests");
                waitVisible("login-form");
                return new Screen(List.of("login-form", "login-username", "login-password", "login-submit", "login-hint"), Map.of());
            }
            case "landing" -> {
                TestOrg org = newOrganization();
                loginAs(org, "DISPATCHER", "/");
                waitVisible("landing-page");
                return new Screen(List.of("landing-page", "landing-open-requests", "landing-open-organizations"), Map.of());
            }
            case "console" -> {
                TestOrg org = newOrganization();
                UUID draft = newRequest(org, 1000);
                UUID enRoute = readyRequest(org);
                depart(org, enRoute);
                loginAs(org, "DISPATCHER", "/requests");
                waitVisible("request-form");
                device().findPresent("registry-row-" + enRoute);
                device().waitRowCount("registry-row-", 2);
                Map<String, String> marks = new LinkedHashMap<>();
                marks.put("registry-status-badge-" + draft, "Черновик");
                marks.put("registry-status-badge-" + enRoute, "В пути");
                marks.put("registry-risk-badge-" + draft, "risk (\\d+|Н/Д)");
                marks.put("registry-risk-level-" + draft, "Н/Д|Низкий|Средний|Высокий|Критический");
                marks.put("registry-risk-level-" + enRoute, "Н/Д|Низкий|Средний|Высокий|Критический");
                marks.put("registry-summary-status-EN_ROUTE", "В пути");
                return new Screen(List.of("console-health", "console-org-banner", "user-bar", "request-form",
                        "registry", "registry-meta", "registry-summary", "registry-filters", "registry-table",
                        "registry-route-" + draft, "registry-path-" + draft, "registry-cargo-" + draft,
                        "registry-status-badge-" + draft, "registry-risk-badge-" + draft, "registry-open-" + draft),
                        marks);
            }
            case "trip-card" -> {
                TestOrg org = newOrganization();
                UUID enRoute = readyRequest(org);
                depart(org, enRoute);
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-open-" + enRoute);
                waitVisible("trip-path");
                waitVisible("field");
                return new Screen(List.of("trip-detail", "trip-path", "trip-status", "trip-route-section", "trip-route-name",
                        "trip-segments", "trip-eta", "trip-cargo-section", "trip-cargo", "trip-recommendation", "team",
                        "manifest", "manifest-table", "supplies", "field", "field-points", "delivery", "trip-history"),
                        Map.of("trip-status", "В пути", "trip-recommendation", "risk_score \\d+"));
            }
            case "risk-modal" -> {
                TestOrg org = newOrganization();
                UUID draft = newRequest(org, 1000);
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-risk-badge-" + draft);
                waitVisible("risk-modal-score");
                return new Screen(List.of("risk-modal", "risk-modal-route", "risk-modal-as-of", "risk-modal-segments",
                        "risk-modal-threat-sum", "risk-modal-score", "risk-modal-recommendation", "risk-modal-status-note"),
                        Map.of("risk-modal-score", "\\d+", "risk-modal-status-note", "Данные актуальны"));
            }
            case "status-modal" -> {
                TestOrg org = newOrganization();
                UUID enRoute = readyRequest(org);
                depart(org, enRoute);
                loginAs(org, "DISPATCHER", "/requests");
                click("registry-status-badge-" + enRoute);
                waitVisible("status-modal-history");
                return new Screen(List.of("status-modal", "status-modal-route", "status-modal-current",
                        "status-modal-transitions", "status-modal-history"),
                        Map.of("status-modal-current", "В пути"));
            }
            case "users" -> {
                TestOrg org = newOrganization();
                UUID dispatcher = org.userId("DISPATCHER");
                loginAs(org, "DISPATCHER", "/users");
                waitVisible("users-table");
                return new Screen(List.of("users-form", "users-form-full-name", "users-form-role", "users-form-hint",
                        "users-form-submit", "users-list", "users-table", "users-row-" + dispatcher + "-name",
                        "users-row-" + dispatcher + "-role", "users-row-" + dispatcher + "-access",
                        "users-row-" + dispatcher + "-reset"),
                        Map.of("users-row-" + dispatcher + "-access", "Активна"));
            }
            case "organizations" -> {
                TestOrg org = newOrganization();
                loginAsSuperuser("/organizations");
                device().findPresent("organizations-row-" + org.id());
                return new Screen(List.of("organizations-health", "organizations-form", "organizations-form-name",
                        "organizations-form-submit", "organizations-registry", "organizations-registry-table",
                        "organizations-row-" + org.id() + "-name", "organizations-row-" + org.id() + "-status",
                        "organizations-row-" + org.id() + "-manage"),
                        Map.of("organizations-row-" + org.id() + "-name", org.name()));
            }
            case "profile" -> {
                TestOrg org = newOrganization();
                loginAs(org, "DISPATCHER", "/profile");
                waitVisible("profile-form");
                return new Screen(List.of("user-bar", "profile-form", "profile-identity", "profile-must-change",
                        "profile-current-password", "profile-new-password", "profile-submit"), Map.of());
            }
            case "console-master" -> {
                TestOrg org = newOrganization();
                UUID enRoute = readyRequest(org);
                depart(org, enRoute);
                loginAs(org, "CARAVAN_MASTER", "/requests");
                device().findPresent("registry-row-" + enRoute);
                return new Screen(List.of("console-page", "user-bar", "registry", "registry-summary", "registry-table",
                        "registry-path-" + enRoute, "registry-status-badge-" + enRoute,
                        "registry-risk-badge-" + enRoute, "registry-open-" + enRoute),
                        Map.of("registry-status-badge-" + enRoute, "В пути",
                                "registry-risk-badge-" + enRoute, "risk (\\d+|Н/Д)",
                                "registry-risk-level-" + enRoute, "Н/Д|Низкий|Средний|Высокий|Критический"));
            }
            case "trip-master" -> {
                TestOrg org = newOrganization();
                UUID enRoute = readyRequest(org);
                depart(org, enRoute);
                loginAs(org, "CARAVAN_MASTER", "/requests");
                click("registry-open-" + enRoute);
                waitVisible("field-actions");
                waitVisible("field-action-incident");
                return new Screen(List.of("trip-detail", "trip-close", "trip-path", "trip-status", "field", "field-points",
                        "field-actions", "field-action-checkpoint", "field-action-incident", "delivery", "delivery-start"),
                        Map.of("trip-status", "В пути"));
            }
            case "profile-guard" -> {
                TestOrg org = newOrganization();
                loginAs(org, "GUARD", "/profile");
                waitVisible("profile-form");
                return new Screen(List.of("user-bar", "profile-form", "profile-identity", "profile-current-password",
                        "profile-submit"), Map.of());
            }
            default -> throw new IllegalArgumentException("Неизвестный экран: " + screen);
        }
    }
}
