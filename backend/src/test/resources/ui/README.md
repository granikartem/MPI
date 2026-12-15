# UI-тесты на Selenium поверх `UiTestBase`

Инструкция для авторов тестов интерфейса (TestPlan 5.2.4, протокол 7.4.4) и клиентских конфигурационных
тестов (TestPlan 5.2.11, протокол 7.4.11). Эмуляция полевого клиента Pip-Boy — TestPlan 8.1.

## Что поднимает база

`com.karavany.ui.UiTestBase` (наследник `integration.TripIntegrationTestBase` → `IntegrationTestBase`):

1. **Backend** — полное приложение `@SpringBootTest(webEnvironment = RANDOM_PORT)` поверх общих контейнеров
   `testsupport.SharedContainers`: PostgreSQL 16, MongoDB 7 (Testcontainers) и WireMock со стабами
   `mock-integrations/mappings` (Wasteland Intel, NCR). Контейнеры одни на весь прогон JVM — и для
   интеграционных, и для UI-тестов. Миграции Flyway применяются при старте контекста.
2. **Frontend** — `testsupport.FrontendServer`: `node frontend/node_modules/vite/bin/vite.js --host 127.0.0.1
   --port <свободный> --strictPort` с `VITE_API_PROXY=http://127.0.0.1:<порт backend>`. Один процесс на класс
   тестов (стартует в первом `@BeforeEach`, гасится в `@AfterAll` вместе с esbuild). Журнал Vite —
   `build/ui-evidence/vite-<порт>.log`. Нет `frontend/node_modules` — выполнить `npm ci` в `frontend`.
3. **Браузеры** — логические устройства `UiDevice`: отдельный профиль во временном каталоге
   (`--user-data-dir` у Chrome, `-profile` у Firefox) на каждое устройство, viewport и сеть строки матрицы
   `ClientConfig`. Закрываются и удаляются в `@AfterEach`. Драйверы (chromedriver, geckodriver) скачивает
   Selenium Manager в `~/.cache/selenium`.
4. **Доказательства** — `UiEvidenceExtension`: при сбое теста или `@BeforeEach` (до `@AfterEach`, пока браузеры
   открыты) для каждого устройства пишутся `build/ui-evidence/<Класс>/<метод>-<время>-<устройство>.png|.html|.log`
   (снимок, HTML страницы, журнал консоли браузера, адрес, версия браузера, строка матрицы, сеть) и
   `<метод>-<время>-steps.log`. Итог каждого теста дописывается в `build/ui-evidence/ui-runs.tsv`:
   время, класс, `@DisplayName`, `PASSED|FAILED|ABORTED|DISABLED`, устройства с версиями браузеров, число шагов,
   причина. Это сырьё для протоколов 7.4.4 и 7.4.11.

## Как запускать

Из каталога `backend` (JDK 21, Docker для Testcontainers):

```bash
JAVA_HOME=/c/.jdks/corretto-21.0.3 ./gradlew test --tests 'com.karavany.ui.*UiTest' --console=plain
JAVA_HOME=/c/.jdks/corretto-21.0.3 ./gradlew test --tests 'com.karavany.ui.LoginUiTest' --console=plain
```

Параметры (`-D…` командной строки Gradle передаются в JVM тестов, см. `build.gradle`):

| Свойство | По умолчанию | Назначение |
| --- | --- | --- |
| `ui.browser` | `chrome` | `chrome` или `firefox` — браузер устройства по умолчанию |
| `ui.viewport` | `1024x768` | viewport устройства по умолчанию; Pip-Boy — `256x128`, `512x256` |
| `ui.network` | `online` | `online` (10 Мбит/с, RTT 100 мс), `limited` (256 Кбит/с, RTT 1000 мс), `offline` |
| `ui.touch` | `false` | сенсорный ввод (полевой профиль) |
| `ui.headless` | `true` | `false` — видимое окно браузера для отладки |
| `ui.timeout.seconds` | `10` | базовое ожидание; умножается на 2 (online), 8 (limited) |
| `ui.chrome.binary`, `ui.firefox.binary` | из системы | путь к бинарнику браузера |
| `ui.node` | `node` из PATH | путь к node для Vite |
| `webdriver.chrome.driver`, `webdriver.gecko.driver` | Selenium Manager | явный путь к драйверу (без интернета) |

Пример: `./gradlew test --tests 'com.karavany.ui.LoginUiTest' -Dui.browser=firefox -Dui.headless=false`.

Проверено на стенде: Chrome 159.0.8154.58 + chromedriver 159.0.8154.59, Firefox 162.0 + geckodriver 0.37.1,
Selenium 4.55.0. Opera не установлена и в Selenium 4 своего драйвера не имеет — её строки ведутся по чек-листу.

## Как написать тест

Размещение и имя: `backend/src/test/java/com/karavany/ui/<Экран>UiTest.java`, класс наследует `UiTestBase`;
`@DisplayName` метода — идентификатор кейса и требование: `UI-NN / US-N|UC-N|макет: …`. Конфигурационные тесты —
`com.karavany.config`, `@DisplayName` `CFG-<DC-N>-<сценарий>-<ключ строки>`.

```java
@DisplayName("UI-02 / UC-1: форма новой заявки")
class RequestFormUiTest extends UiTestBase {

    @Test
    @DisplayName("UI-02 / US-4, UC-1: пустая ценность груза — заявка не отправлена, остальной ввод сохранён")
    void emptyCargoValueKeepsInput() throws Exception {
        TestOrg org = newOrganization();                 // свои данные — через REST (MockMvc)
        loginAs(org, "DISPATCHER", "/requests");         // вход через форму на нужном экране
        resetSteps();                                    // мерить шаги только самого действия

        type("request-form-cargo-description", "Ящики");
        type("request-form-cargo-value", "");
        click("request-form-submit");

        assertThat(value("request-form-cargo-description")).isEqualTo("Ящики");
        assertThat(isPresent("trip-detail")).isFalse();  // карточка новой заявки не открылась
        screenshot("empty-cargo-value");
    }
}
```

Правила (TestPlan 5.2.4, пп. 1–8; нарушение — тест не принимается):

- **Только `data-testid`.** Идентификаторы — в `testids.md` рядом. Нет нужного — добавить атрибут во
  `frontend/src` по схеме `<экран>-<элемент>` (kebab-case, ключ строки в конце: `registry-row-<id>`),
  дописать справочник, проверить `npm run build` в `frontend`. XPath, классы, тексты для поиска не использовать;
  текст элемента проверяется после поиска по `data-testid`.
- **Свои данные.** `newOrganization()` создаёт организацию с диспетчером, кладовщиком, караван-мастером,
  охранником и медиком (логины `org.login(role)`, пароль `PASSWORD`); `newRequest(org, caps)`, `readyRequest(…)`,
  `depart(…)`, `deliver(…)`, `completeTrip(…)` и прочие помощники `TripIntegrationTestBase` готовят заявку в нужном
  состоянии через REST. Пароль и профиль `admin`, общие справочники не менять. Не полагаться на порядок тестов.
- **Ожидания** — только `waitVisible`, `waitGone`, `waitText`, `waitAttribute`, `waitRowCount`, `waitUntil`
  (WebDriverWait с таймаутом устройства). `Thread.sleep` запрещён.
- **Шаги** (US-1 ≤ 5): шаг — действие, меняющее экран или отправляющее данные. Считаются `open`, `reload`, `back`,
  `click`. Не считаются `type`, `fill`, `select`, `setChecked`. `steps()` — число, `stepLog()` — последовательность
  для протокола; `resetSteps()` после подготовки (входа).
- **Внешние сбои** — WireMock `EXTERNAL` (стабы переопределяются в тесте, сбрасываются перед каждым), сеть —
  `device().network(NetworkProfile.LIMITED|OFFLINE)`.
- **Расхождение продукта со спецификацией** — тест пишется по спецификации и помечается
  `@Disabled("Дефект: <что не так>; <SRS/UC/макет>; <файл:строка>")`. Подгонять ожидание под продукт нельзя.
- Тексты (`@DisplayName`, комментарии) — на русском; идентификаторы кода — на английском.

## API `UiTestBase`

Устройства и конфигурация:

```java
protected ClientConfig clientConfig()                                   // строка устройства по умолчанию; переопределяемо
protected UiDevice openDevice(String name, ClientConfig config)         // новый браузер со своим профилем, становится текущим
protected UiDevice restartDevice(String name)                           // перезапуск браузера с тем же профилем (IndexedDB сохраняется)
protected UiDevice useDevice(String name)                               // сделать открытое устройство текущим
protected UiDevice device()                                             // текущее; при первом вызове открывает "main" по clientConfig()
protected String frontendUrl()                                          // http://127.0.0.1:<порт Vite>
protected int backendPort()                                             // порт backend
protected String environment()                                          // "chrome 159.0… · 1024×768 · online · мышь" для протокола
```

Вход через форму (UC-25):

```java
protected void loginAs(TestOrg org, String role)                        // форма на /login (после входа приложение показывает стартовую страницу)
protected void loginAs(TestOrg org, String role, String path)           // открыть path, войти — остаться на path (рекомендуется)
protected void loginAsSuperuser(String path)                            // admin/admin
protected void loginWithForm(String path, String login, String password) // общий случай; отказ во входе — AssertionError
```

Шаги и доказательства:

```java
protected int steps()
protected List<String> stepLog()
protected void resetSteps()
protected Path screenshot(String name)                                  // build/ui-evidence/<Класс>/<метод>-<name>.png
protected Path evidenceDir()                                            // build/ui-evidence/<Класс>
```

Помощники текущего устройства (то же, что у `UiDevice`):

```java
protected UiDevice open(String path)
protected UiDevice click(String testId)
protected UiDevice type(String testId, String text)
protected UiDevice fill(String testId, String value)
protected UiDevice select(String testId, String value)
protected UiDevice setChecked(String testId, boolean checked)
protected WebElement find(String testId)
protected List<WebElement> findAll(String testIdPrefix)
protected List<String> rowKeys(String testIdPrefix)
protected String text(String testId)
protected String value(String testId)
protected boolean isPresent(String testId)
protected UiDevice waitVisible(String testId)
protected UiDevice waitGone(String testId)
protected UiDevice waitText(String testId, String substring)
```

Унаследованные REST-помощники для подготовки данных: `newOrganization()`, `newRequest(TestOrg, int)`,
`superuser()`, `login(String, String)`, `postJson`, `getJson`, `body(...)`, `unique(String)`, `jdbc`, `EXTERNAL`,
`PASSWORD`, `FIELD_ROLES`, `TEMPLATE_PRIMM_NOVAC` и рейсовые `prepareTeam`, `prepareManifest`, `prepareSupplies`,
`makeReady`, `readyRequest`, `depart`, `deliver`, `receive`, `closeTrip`, `completeTrip`, `statusOf`, `eventBody`,
`changeStatus`, `createStaff` (сигнатуры — в `integration/IntegrationTestBase` и `TripIntegrationTestBase`).

## API `UiDevice`

```java
// навигация (шаги)
UiDevice open(String path)               // ждёт оболочку; после первой загрузки применяет сеть строки матрицы
UiDevice reload()
UiDevice back()
String currentPath()                     // "/requests?org=…"
// поиск — только data-testid
static By testId(String id)
static By testIdPrefix(String prefix)
WebElement find(String id)               // ждёт видимости
WebElement findPresent(String id)        // ждёт появления в DOM
List<WebElement> findAll(String prefix)  // без ожидания
List<String> rowKeys(String prefix)      // ключи строк: UUID, число или КОД (поля строк отбрасываются)
boolean isPresent(String id)             // без ожидания
boolean isDisplayed(String id)
String text(String id)
String value(String id)
String attribute(String id, String attribute)   // data-status, aria-pressed, disabled …
boolean isEnabled(String id)
// действия
UiDevice click(String id)                // шаг
UiDevice type(String id, String text)    // клавиатура: очистить и ввести
UiDevice fill(String id, String value)   // нативный сеттер + input/change: для date и time
UiDevice select(String id, String value)
UiDevice selectByText(String id, String text)
UiDevice setChecked(String id, boolean checked)
// ожидания
<T> T waitUntil(String description, Function<WebDriver, T> condition)
<T> T waitUntil(String description, Duration timeout, Function<WebDriver, T> condition)
UiDevice waitVisible(String id)
UiDevice waitGone(String id)
UiDevice waitText(String id, String substring)
UiDevice waitAttribute(String id, String attribute, String value)
UiDevice waitRowCount(String prefix, int count)
Duration timeout()                       // ui.timeout.seconds × множитель сетевого профиля
// вёрстка, сеть, сведения
long horizontalOverflow()                // 0 — горизонтальной прокрутки нет
boolean isClipped(String id)             // текст обрезан контейнером
Path screenshot(Path dir, String fileName)
List<String> drainConsole()              // журнал консоли браузера с прошлого вызова
UiDevice network(NetworkProfile profile) // ONLINE | LIMITED | OFFLINE (Chrome, CDP)
NetworkProfile network()                 // применённый профиль (null до первой загрузки)
String browserName(); String browserVersion(); ClientConfig config(); String name(); Path profileDir()
WebDriver driver(); Object js(String script, Object... args)   // js — для проверок состояния, не для поиска
```

`ClientConfig` — строка матрицы:

```java
record ClientConfig(String key, Browser browser, int width, int height, NetworkProfile network, boolean touch)
static ClientConfig of(Browser browser, int width, int height, NetworkProfile network, boolean touch) // key = chrome-512x256-limited-touch
static ClientConfig desktop(Browser browser)                         // 1024×768, online, мышь
static ClientConfig pipBoy(int width, int height, NetworkProfile n)  // Chrome, сенсор
static ClientConfig fromSystemProperties()                           // ui.browser / ui.viewport / ui.network / ui.touch
String viewport()                                                    // "1024×768"
```

`Browser` — `CHROME`, `FIREFOX` (`parse("chrome")`, `key()`); `NetworkProfile` — `ONLINE`, `LIMITED`, `OFFLINE`
(`parse("limited")`, `key()`, `latencyMs()`, `downloadKbps()`, `throughputBytesPerSecond()`).

## Эмуляция Pip-Boy и конфигураций (TestPlan 8.1, 5.2.11)

- **Viewport.** Chrome — DevTools Device Mode: `Emulation.setDeviceMetricsOverride` (DPR 1), при `touch` —
  `Emulation.setTouchEmulationEnabled`. Firefox — размер окна с поправкой на рамку и `layout.css.devPixelsPerPx=1`.
  Фактический `innerWidth×innerHeight` сверяется при открытии устройства; несовпадение — ошибка, а не тихая подмена.
- **Сеть.** Chrome — `Network.emulateNetworkConditions` через `ChromiumDriver.executeCdpCommand` (не зависит от
  версии DevTools). Первая загрузка оболочки идёт без ограничений, профиль строки применяется сразу после неё
  (8.1, п. 1: «дождаться загрузки оболочки»). Переключение — `device().network(...)`. Firefox эмулировать канал
  не умеет: устройство Firefox со строкой `limited`/`offline` прерывает тест (`TestAbortedException`) с причиной —
  в отчёте это «непроверенная строка», а не молчаливый пропуск. `online` в Firefox — локальный канал без ограничения.
- **Ограниченная связь и dev-сервер.** Vite отдаёт модули по одному, поэтому полная перезагрузка страницы на профиле
  `limited` занимает десятки секунд; ожидания там растянуты в 8 раз. Не перезагружайте страницу на `limited` без
  нужды; полная проверка очереди при Offline — `network(OFFLINE)`, действия, `network(ONLINE)`.
- **Логические устройства.** Несколько Pip-Boy в одном тесте — `openDevice("pip-boy-1", …)`,
  `openDevice("pip-boy-2", …)`; профили не пересекаются. `restartDevice(name)` — браузер закрыт и открыт заново
  с тем же профилем (IndexedDB, localStorage, cookie на месте).
- **Версия браузера в протокол** — `device().browserVersion()` либо `environment()`; она же попадает в `ui-runs.tsv`.

Самопроверка эмуляции — `UiInfrastructureUiTest` (viewport 256×128 и 512×256, RTT профилей, Offline,
раздельные профили). Если она падает, результаты полевых строк недостоверны.

## Навигация, макеты и состояния (UI-10…UI-35)

| Класс | Кейсы | Что проверяет (TestPlan 5.2.4) |
| --- | --- | --- |
| `NavigationUiTest` | UI-10…UI-16 | п. 2: каждый экран карты переходов под разрешённой (UI-10) и запрещённой (UI-11) ролью — прямая ссылка без сессии и в сессии, обновление, «Назад» после ухода по ссылке приложения; без сессии (UI-12); «Назад» после выхода (UI-13); цепочки переходов диспетчера (UI-14) и суперпользователя с выбором организации (UI-15); карточка рейса после обновления (UI-16, дефект) |
| `LayoutUiTest` | UI-20…UI-23 | п. 6: экран в окне 1024×768 (UI-20) и в профилях Pip-Boy 512×256 / 256×128 (UI-21): нет горизонтальной прокрутки документа, ключевые блоки не обрезаны (у блока и ближайшего контейнера с `overflow-x ≠ visible` `scrollWidth ≤ clientWidth`, блок внутри окна), статус и риск — текстом. Снимок при любом исходе: `build/ui-evidence/LayoutUiTest/<UI-NN>-<экран>-<viewport>.png`. UI-22, UI-23 — строки с дефектом вёрстки |
| `ScreenStatesUiTest` | UI-30…UI-35 | п. 5: нет данных (UI-30); ограниченная связь (UI-31); Offline (UI-32; UI-33 — дефект: отсутствие связи показывается как «данных нет»); Wasteland Intel 500/таймаут (UI-34); NCR 500/таймаут при отметке КПП (UI-35). Снимки — `build/ui-evidence/ScreenStatesUiTest/<метод>-<состояние>.png` |

## Формы (UI-60…UI-101, протокол 7.4.4, строка UI-02)

| Класс | Кейсы | Что проверяет (TestPlan 5.2.4, пп. 3–4; US-4) |
| --- | --- | --- |
| `RequestFormUiTest` | UI-60…UI-68 | форма заявки (UC-1, UC-5, UC-12), ценность и маршрут в карточке; UI-67, UI-68 — дефекты (нет placeholder, поле расстояния стирает ведущий ноль) |
| `UserFormUiTest` | UI-70…UI-80 | создание учётной записи, смена роли, ставка, деактивация, сброс, профиль (UC-26…UC-31); UI-79, UI-80 — дефекты |
| `OperationsFormsUiTest` | UI-81…UI-101 | команда, манифест, припасы, инцидент и контрольная точка (Pip-Boy 512×256), доставка (Pip-Boy), сверка, финотчёт, смена статуса, организация, первый диспетчер, подписка; UI-85, UI-87, UI-91, UI-99 — дефекты |

Общие проверки — `FormUiTestBase`: `hint(id)` (placeholder, aria-label, текст `<label>`), `assertRejectedAtField(id)`
(Constraint Validation API: поле `:invalid`, непустой `validationMessage`, фокус на поле — там браузер показывает
сообщение), `evidence(UI-NN, экран)` — снимок `<метод>-<UI-NN>-<экран>-<Ш>x<В>.png`. Ошибка сервера проверяется
по тексту `…-error` (`role="alert"`) формы, сохранение ввода — по `value` полей.

Сеть в `ScreenStatesUiTest` переключается после входа (`device().network(...)`), ожидания при этом считаются от
строки матрицы (Online, ×2). Таймаут внешних клиентов backend — 2 с, поэтому «таймаут» в заглушке — задержка 3,5 с.

## Известные особенности продукта, важные для тестов

- Без сессии любой путь показывает форму входа; после входа на `/login` (и `/`) открывается стартовая страница,
  а не консоль роли — дефект, см. `LoginUiTest#loginPageOpensRoleInterface`. Для тестов экранов входите сразу на
  нужном пути: `loginAs(org, role, "/requests")`.
- Карточка рейса открывается поверх консоли (`trip-detail`), отдельного адреса у неё нет; после создания заявки
  она открывается сама.
- Созданные через `newOrganization()` пользователи имеют признак «сменить пароль» (`user-bar-profile` с текстом
  «профиль — смените пароль»), работе это не мешает.

## Если не запускается

- `Vite не ответил` — смотреть `build/ui-evidence/vite-<порт>.log`; нет `node_modules` — `npm ci` в `frontend`.
- Браузер не стартует — проверить `~/.cache/selenium` (драйвер под версию браузера); без интернета скачать
  chromedriver/geckodriver вручную в `backend/build/drivers` и передать `-Dwebdriver.chrome.driver=…` /
  `-Dwebdriver.gecko.driver=…`; нестандартный путь браузера — `-Dui.chrome.binary=…`, `-Dui.firefox.binary=…`.
- Два Gradle одновременно не запускать: общий каталог сборки.
