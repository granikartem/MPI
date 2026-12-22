# Исправления UX/UI по @Disabled Selenium-тестам (task-11)

Область работ: `frontend/src/**` (кроме `index.css` — им занимался `frontend-layout`), `tests/e2e/specs/**`,
`backend/src/test/java/com/karavany/ui/**` (только снятие `@Disabled` у целевых тестов), этот документ.
Не изменялись: `frontend/src/index.css`, `frontend/src/components/RouteMap.*` и `mapX/mapY` (карту
интегрирует lead), `backend/src/main/**`, `mock-integrations/**`, `docs/TestPlan.md`.

Спецификация — `@Disabled`-тесты Selenium (`backend/src/test/java/com/karavany/ui/*UiTest.java`):
11 методов (27 параметризованных запусков) включены, текст «Дефект: …» из аннотаций убран.

## Что исправлено

| № | UI-тест / требование | Что сделано | Файлы |
| --- | --- | --- | --- |
| 1 | **UI-00 / UC-25, шаг 5** — вход с `/login` вёл на Landing | Вход с `/login` открывает интерфейс роли: `SUPERUSER → /organizations`, остальные → `/requests`. Вход с конкретного экрана (`/requests`, `/users?org=…`, `/` и т. п.) по-прежнему остаётся на этом адресе. Активная сессия на `/login` тоже перенаправляется в интерфейс роли (без мигания Landing). | `frontend/src/App.tsx` |
| 2 | **UI-16 / US-2, UC-2, UC-3** — у карточки рейса не было адреса | Карточка хранится в адресе `?trip=<id>`: `/requests?trip=<id>`, у суперпользователя `?org=<id>&trip=<id>` (`org` сохраняется). F5 восстанавливает карточку; закрытие (`×`, оверлей) убирает `trip` из адреса (`replaceState`, без новой записи истории); «Назад»/«Вперёд» браузера переключают карточку. Все точки открытия (реестр, уведомления об инцидентах, очередь доставки, очередь полевых событий, создание заявки) идут через `openTrip`. Фильтры реестра не переносились в URL. | `frontend/src/router.ts` (`currentQuery`, `withQuery`, `replaceQuery`), `frontend/src/pages/Console.tsx` |
| 3 | **UI-67 / US-4, UC-1** — нет placeholder у полей заявки | `request-form-cargo-description`: «Например, медикаменты, патроны...»; `request-form-cargo-value`: «Например, 5000». | `frontend/src/components/RequestForm.tsx` |
| 4 | **UI-68 / US-4, UC-5** — числовое поле стирало «0»/«0.5» | Черновик участка хранит расстояние **строкой** (`SegmentDraft.distanceKm: string`), в `selectedRoute` число получается только при отправке. «0» и «0.5» остаются в поле, `min=0.01` даёт нативную валидацию с фокусом на поле. То же поле в карточке (`trip-route-segment-*`) использует тот же черновик. Остальные числовые поля уже были строковыми (ценность груза, приёмка, финансы, координаты, припасы, ставка). | `frontend/src/components/RouteFields.tsx`, `frontend/src/components/RequestForm.tsx` |
| 5 | **UI-85 / US-4, UC-11** — количество манифеста стирало «0» | Черновик манифеста хранит `quantity` строкой; при сохранении — `Number(...)`. Введённый «0» остаётся, `min=1` даёт нативную валидацию и фокус на поле. | `frontend/src/components/WarehouseSections.tsx` |
| 6 | **UI-87 / US-4, UC-11** — нет placeholder у обязательных полей манифеста | placeholder у `manifest-item-0-name/quantity/unit/packaging/seal`: «Например, Ящики с консервами», «Например, 12», «шт., л, ящик», «Например, ящик», «Например, SEAL-001». | `frontend/src/components/WarehouseSections.tsx` |
| 7 | **UI-91 / US-4, UC-19** — нет placeholder у координат инцидента | placeholder у `field-form-latitude` («Например, 35.7») и `field-form-longitude` («Например, -115.2»); описание инцидента placeholder уже имело. | `frontend/src/components/FieldOperations.tsx` |
| 8 | **UI-99 / US-4, UC-32** — пустые обязательные поля организации блокировались молча | Убрано условие `canCreate` из `disabled` кнопки `organizations-form-submit` (осталось только `busy`). Пустые обязательные поля (`required` уже были) блокируются нативной валидацией: фокус на первом невалидном поле и сообщение браузера. | `frontend/src/pages/Organizations.tsx` |
| 9 | **UI-79 / US-4, UC-30, UC-31** — строка пользователя молчалива при недопустимом вводе | Клиентская проверка до запроса: пустая ставка → «Укажите ставку — целое число от 0 до 1 000 000 крышек за сутки»; дробная → «Ставка должна быть целым числом крышек за сутки»; отрицательная → «Ставка не может быть отрицательной»; больше 1 000 000 → «Ставка не может превышать 1000000 крышек»; короткий временный пароль → «Временный пароль: не короче 8 символов». Сообщение выводится в `users-row-<id>-error` (строка раскрывается и без подтверждения), значение сохраняется («1.5»), кнопка ставки активна при невалидном непустом значении. При пустой ставке/коротком пароле кнопка остаётся disabled, но причина уже видна. Ошибки сбрасываются при изменении ввода/отмене; «Отмена» очищает и ошибку. Тексты серверных ошибок для отрицательной/сверх предела сохранены. | `frontend/src/pages/Users.tsx` |
| 10 | **UI-80 / US-4, UC-26** — нет placeholder у полей пользователя | placeholder у `users-form-full-name` («Например, Иван Петров»), `users-form-login` («Например, i.petrov»), `users-form-password` («Не короче 8 символов»). | `frontend/src/pages/Users.tsx` |
| 11 | **UI-33 / US-2, TestPlan 8.1** — offline показывался как «данных нет» | `RiskModal`: 400 «Оценка риска не найдена…»/404 — это «оценка ещё не рассчитана» (`risk-modal-empty`), а сетевой сбой/5xx — ошибка загрузки `risk-modal-error` с текстом «Не удалось загрузить оценку риска — …» и кнопкой «Повторить» (`risk-modal-retry`). `Organizations`: ошибка загрузки реестра `organizations-registry-error` (`organizations-error`, «Повторить» — `organizations-retry`) вместо `organizations-registry-empty`; на время загрузки — `organizations-registry-loading`. `Console` org-picker: ошибка `console-org-picker-error` вместо `console-org-picker-empty`, загрузка `console-org-picker-loading`, повтор `console-org-picker-retry`. Если браузер уже знает, что связи нет (`navigator.onLine === false`), ошибка показывается сразу при монтировании, без кадра «пустого» списка. | `frontend/src/components/RiskModal.tsx`, `frontend/src/pages/Organizations.tsx`, `frontend/src/pages/Console.tsx` |

### Дополнительные мелкие исправления (п. 11 задачи)

- **Форма заявки после успешного создания очищается** (описание груза, ценность — к значениям по умолчанию,
  дата/маршрут/время — к исходным): повторная отправка не создаёт дубль с прежними данными.
  `frontend/src/components/RequestForm.tsx`.
- **«Мёртвые» кнопки консоли организаций**: `SUBSCRIPTIONS` — прокручивает к реестру и показывает подсказку,
  что подписка в колонке «Подписка» (`organizations-nav-hint`); `AUDIT LOG` — `disabled` с `title`-пояснением,
  что экран журнала аудита не реализован (события хранятся в БД). `frontend/src/pages/Organizations.tsx`.
- **`onFocus` → `select()`** у числовых полей (расстояние участка, количество манифеста, ценность груза,
  ставка, координаты) и полей формы организации: клик по предзаполненному полю выделяет значение, ввод сразу
  заменяет его (удобно и для регрессионных Selenium-прогонов на macOS).
- **Отмена подтверждения в строке пользователя** (`role-cancel`, `deactivate-cancel`, `reset-cancel`) теперь
  снимает и текст ошибки — строка подтверждения закрывается, а не остаётся висеть.
- При входе с `/login` с уже активной сессией показывается заглушка `login-redirect` до перехода в интерфейс роли.

### Новые data-testid (для справки; `backend/src/test/resources/ui/testids.md` не менялся — вне зоны)

`login-redirect`, `risk-modal-error`, `risk-modal-retry`, `organizations-registry-error`, `organizations-error`,
`organizations-retry`, `organizations-registry-loading`, `console-org-picker-error`, `console-org-picker-error-text`,
`console-org-picker-retry`, `console-org-picker-loading`, `organizations-nav-hint`.

## Включённые Selenium-тесты (снят `@Disabled`, убран текст «Дефект: …»)

| Класс | Метод (UI-№) | Запусков |
| --- | --- | ---: |
| `LoginUiTest` | `loginPageOpensRoleInterface` (UI-00 / UC-25) | 1 |
| `NavigationUiTest` | `tripCardSurvivesReload` (UI-16) | 1 |
| `RequestFormUiTest` | `requestFieldsHavePlaceholders` (UI-67) | 2 |
| `RequestFormUiTest` | `distanceWithLeadingZeroIsKept` (UI-68) | 1 |
| `OperationsFormsUiTest` | `zeroQuantityIsKeptAndReported` (UI-85) | 1 |
| `OperationsFormsUiTest` | `manifestFieldsHavePlaceholders` (UI-87) | 5 |
| `OperationsFormsUiTest` | `incidentFieldsHavePlaceholders` (UI-91) | 3 |
| `OperationsFormsUiTest` | `emptyOrganizationFieldIsReported` (UI-99) | 4 |
| `UserFormUiTest` | `rowControlsReportInvalidInput` (UI-79) | 3 |
| `UserFormUiTest` | `userFieldsHavePlaceholders` (UI-80) | 3 |
| `ScreenStatesUiTest` | `offlineIsNotShownAsEmptyData` (UI-33) | 3 |
| **Итого** | **11 методов** | **27** |

`LayoutUiTest` (UI-22/UI-23, вёрстка) — зона `frontend-layout`; `UiDevice.type` — правка lead (см. ниже).

## Обновлённые Playwright-спеки

- `tests/e2e/specs/uc-25-auth.spec.ts`: тест «вход со страницы /login…» теперь ждёт терминал диспетчера
  (`/requests`) и отсутствие `landing-page`, затем проверяет вход суперпользователя с `/login` → `/organizations`.
- `tests/e2e/specs/uc-02-status.spec.ts`: после открытия карточки рейса проверяется `?trip=<id>`, F5 сохраняет
  карточку, закрытие убирает `trip` из адреса.
- `tests/e2e/specs/uc-32-create-organization.spec.ts`: вместо `toBeDisabled()` для пустого названия —
  кнопка активна, клик даёт нативную валидацию (фокус на поле, `validity.valid === false`, непустой
  `validationMessage`).

## Проверка

- `frontend`: `npx tsc --noEmit` — без ошибок; `tests/e2e`: `npx tsc --noEmit` — без ошибок.
- **Playwright (стенд 5173/8080, desktop 1024×768 + mobile 512×256):** полный прогон после правок —
  **90 passed, 0 failed** (1.4 мин, оба проекта). Точечно: `uc-25-auth`, `uc-02-status`,
  `uc-32-create-organization` — 6/6 desktop.
- Дополнительно временным спеком (удалён, в `specs/` не остался) на обоих проектах проверены сценарии
  включённых Selenium-тестов: offline UI-33 (risk-modal, реестр организаций, org-picker с немедленной проверкой
  текста), UI-67/68 (placeholder, «0.5»/«0», фокус и `validity`), сброс формы заявки после создания,
  UI-75/79 (ставка: пустая/дробная/отрицательная/>1e6, короткий пароль, сохранение 120), UI-85/87
  (манифест «0» + фокус, placeholder), UI-99/80 (нативная валидация формы организации, placeholder).
  Все 6 сценариев прошли на desktop и mobile (12 запусков).
- **Selenium-прогон** 27 включённых запусков выполняет lead (Gradle-очередь была занята `backend-fix`;
  по договорённости я Gradle не запускал). Команда:
  `cd backend && GRADLE_USER_HOME=/tmp/gradle-home-backend-gaps JAVA_HOME=/Library/Java/JavaVirtualMachines/jdk-21.jdk/Contents/Home ./gradlew test --tests 'com.karavany.ui.LoginUiTest' --tests 'com.karavany.ui.NavigationUiTest' --tests 'com.karavany.ui.RequestFormUiTest' --tests 'com.karavany.ui.OperationsFormsUiTest' --tests 'com.karavany.ui.UserFormUiTest' --tests 'com.karavany.ui.ScreenStatesUiTest' --console=plain`
  (или точечно по методам).
- Учтено, что на macOS `UiDevice.type()` с `Ctrl+A`/`Backspace` оставлял старый текст в поле (аудит
  `docs/TestPlanAudit.md`); lead исправил `UiDevice.type` (COMMAND+A на macOS + fallback через `select()`).
  Поэтому отдельные `onFocus → select()` в UI добавлены как UX-улучшение, но тесты на них не завязаны.

## Что осталось / вне зоны task-11

- Selenium-прогон включённых тестов (и остальных UI-тестов) — за lead.
- Интеграция `RouteMap` в `RequestForm`/`TripDetail` — lead делает после этой задачи (я её не трогал).
- Дефект из аудита № 4 (первый шаблон маршрута после поздней загрузки справочников — `TemplateChoiceUiTest`)
  в task-11 не входил и не исправлялся.
- `docs/TestPlan.md`, `docs/PlaywrightCoverage.md`, `backend/src/test/resources/ui/testids.md` не обновлялись
  (вне зоны задачи / генерируются отдельно).


> Примечание: числа 90/90 (45+45) в этом отчёте — измерение на момент задачи UX/layout, до добавления сценария `uc-05-route-map.spec.ts`. Итоговый набор — 49 сценариев / 98 запусков, 98/98 passed; см. [PlaywrightCoverage.md](PlaywrightCoverage.md).
