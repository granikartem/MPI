# Справочник `data-testid` фронтенда ИС «Караваны»

Единственный способ поиска элементов в UI-тестах (TestPlan 5.2.4, п. 8) и конфигурационных тестах (5.2.11, п. 4).
Схема имён: `<экран>-<элемент>`, kebab-case. Часть идентификатора в угловых скобках подставляется из данных:

- `<id>` — UUID сущности (заявки, пользователя, организации, события, сотрудника);
- `<i>` — номер позиции с нуля (участок маршрута, позиция манифеста, строка отчёта);
- `<STATUS>` — код статуса заявки: `DRAFT`, `READY`, `EN_ROUTE`, `DELAYED`, `DELIVERED`, `CLOSED`, `CANCELLED`;
- `<LEVEL>` — уровень риска: `UNKNOWN`, `LOW`, `MEDIUM`, `HIGH`, `CRITICAL`;
- `<KIND>` — вид припаса: `WATER`, `FOOD`, `AMMUNITION`, `REPAIR_KIT`, `MEDICAL`;
- `<ROLE>` — роль экипажа: `CARAVAN_MASTER`, `GUARD`, `MEDIC`.

Строки списков ищутся через `UiDevice.rowKeys("<префикс>")`: ключом строки считается UUID, число или
код в верхнем регистре, поэтому поля строки (`users-row-<id>-role`) в счёт не попадают.

Бейджи статуса и риска кроме текста несут атрибуты `data-status="<STATUS>"` и `data-risk-status="OK|STALE|NA"`;
карточка рейса — `data-request-id`, форма полевого события и запись журнала — `data-kind`
(`LOADED`, `DEPARTED`, `CHECKPOINT`, `GATE`, `INCIDENT`). Проверять статус и риск нужно и по тексту (TestPlan 5.2.4, п. 6).

Карта переходов (`frontend/src/App.tsx`): без сессии на любом пути показывается форма входа; после входа
`/requests` — консоль рейсов, `/organizations` — консоль организаций (только суперпользователь, остальным —
консоль рейсов), `/users` — учётные записи, `/profile` — профиль, любой другой путь (в том числе `/login` и `/`) —
стартовая страница.

## Оболочка (`App.tsx`)

| data-testid | Что это |
| --- | --- |
| `app-loading` | «Проверяем сессию…» до ответа `/api/auth/me`; `UiDevice.open` ждёт его исчезновения |

## Вход — UC-25 (`pages/Login.tsx`)

| data-testid | Что это |
| --- | --- |
| `login-page` | Экран входа целиком |
| `login-form` | Форма входа |
| `login-username` | Поле «Логин» |
| `login-password` | Поле «Пароль» |
| `login-submit` | Кнопка «Войти» (неактивна при пустых полях) |
| `login-error` | Сообщение об отказе (`role="alert"`): «Неверный логин или пароль», деактивация, подписка, сервер недоступен |
| `login-hint` | Подсказка «Учётную запись выдаёт администратор…» |

## Стартовая страница (`pages/Landing.tsx`)

| data-testid | Что это |
| --- | --- |
| `landing-page` | Стартовая страница |
| `landing-open-requests` | «Открыть терминал диспетчера» → `/requests` |
| `landing-open-organizations` | «Открыть консоль организаций» → `/organizations` |

## Пользователь в шапке — на всех экранах после входа (`components/UserBar.tsx`)

| data-testid | Что это |
| --- | --- |
| `user-bar` | Блок пользователя |
| `user-bar-name` | «ФИО · роль» |
| `user-bar-profile` | Ссылка «профиль» (или «профиль — смените пароль») |
| `user-bar-logout` | «выход» |

## Консоль рейсов `/requests` (`pages/Console.tsx`)

| data-testid | Что это |
| --- | --- |
| `console-page` | Экран консоли |
| `console-nav-organizations` | «консоль организаций» (суперпользователь) |
| `console-nav-users` | «пользователи» (диспетчер; суперпользователь при выбранной организации) |
| `console-nav-home` | «← на главную» |
| `console-health` | Строка состояния «сервер: … · PG: … · Mongo: …» либо «сервер недоступен» |
| `console-no-organization` | Карточка «Организация не назначена» |
| `console-org-picker` | Выбор организации (суперпользователь без `?org=`) |
| `console-org-picker-empty` | «Организаций пока нет» |
| `console-org-picker-create` | Ссылка «консоли организаций» в пустом выборе |
| `console-org-picker-table` | Таблица организаций |
| `console-org-row-<id>` | Строка организации |
| `console-org-name-<id>`, `console-org-tier-<id>`, `console-org-users-<id>`, `console-org-status-<id>` | Ячейки: название, подписка, пользователи, статус |
| `console-org-open-<id>` | «Рейсы →» |
| `console-org-banner` | Карточка «Рейсы · …» |
| `console-org-title` | Заголовок «Рейсы · <организация>» |
| `console-nav-all-organizations` | «← все организации» (суперпользователь) |
| `console-staff` | Секция «Сотрудники организации» (диспетчер) |
| `console-staff-toggle` | Раскрыть/свернуть список сотрудников (`aria-expanded`) |
| `console-staff-loading` | «Загрузка…» |
| `console-staff-error` | Ошибка загрузки сотрудников |
| `console-staff-retry` | «Повторить» |
| `console-staff-…` | Справочник сотрудников с префиксом `console-staff` — см. «Справочник сотрудников» |
| `console-delivery-queue` | «Очередь доставки» караван-мастера (неотправленные подтверждения) |
| `console-delivery-queue-item-<id заявки>` | Элемент очереди доставки, открывает карточку |
| `console-field-queue` | «Очередь полевых событий» |
| `console-field-queue-item-<id события>` | Элемент очереди полевых событий, открывает карточку |

## Новая заявка — UC-1 (`components/RequestForm.tsx`, на консоли диспетчера)

| data-testid | Что это |
| --- | --- |
| `request-form` | Форма «Новая заявка на перевозку» |
| `request-form-departure-date` | «Дата отправки» (`type=date`; заполнять `fill`) |
| `request-form-route-…` | Редактор маршрута с префиксом `request-form-route` — см. «Редактор маршрута» |
| `request-form-path` | «Путь заявки · откуда → куда» |
| `request-form-cargo-description` | «Описание груза» |
| `request-form-cargo-value` | «Ценность груза (крышек)» |
| `request-form-error` | Ошибка создания (`role="alert"`) |
| `request-form-submit` | «Создать заявку»; после успеха открывается карточка рейса `trip-detail` |

## Редактор маршрута — UC-5 (`components/RouteFields.tsx`)

Префикс `<p>`: `request-form-route` в форме заявки, `trip-route` в карточке рейса.

| data-testid | Что это |
| --- | --- |
| `<p>-departure-time` | «Время отправки» (`type=time`; заполнять `fill`) |
| `<p>-mode` | Переключатель режима |
| `<p>-mode-template` | «Шаблон маршрута» |
| `<p>-mode-manual` | «Ручной маршрут» |
| `<p>-template` | Список шаблонов (значение — UUID шаблона) |
| `<p>-preview` | Участки выбранного шаблона |
| `<p>-preview-segment-<i>` | Участок шаблона «откуда → куда · км» |
| `<p>-segments` | Блок ручного маршрута |
| `<p>-name-input` | «Название маршрута» (не `<p>-name`: `trip-route-name` занят строкой маршрута в карточке) |
| `<p>-segment-<i>` | Строка участка |
| `<p>-segment-<i>-from`, `<p>-segment-<i>-to` | Пункты участка (значение — код КПП) |
| `<p>-segment-<i>-distance` | Расстояние, км |
| `<p>-segment-<i>-remove` | «×» удалить участок |
| `<p>-segment-add` | «+ участок» |

## Справочник сотрудников — UC-10 (`components/StaffDirectory.tsx`)

Префикс `<p>`: `console-staff` на консоли, `team-staff` в команде рейса.

| data-testid | Что это |
| --- | --- |
| `<p>-filter-role` | Отбор по роли (значение — `<ROLE>` или пусто) |
| `<p>-filter-free` | Флажок «Только свободные» |
| `<p>-reload` | «Обновить» |
| `<p>-table` | Таблица сотрудников |
| `<p>-row-<id>` | Строка сотрудника |
| `<p>-name-<id>`, `<p>-role-<id>`, `<p>-busy-<id>` | Ячейки: ФИО, роль, занятость («Свободен», «Неактивен», статус рейса, «На этом рейсе») |
| `<p>-empty` | «По этому отбору сотрудники не найдены» |

## Сообщения об инцидентах — UC-19 (`components/IncidentNotices.tsx`, консоль диспетчера)

| data-testid | Что это |
| --- | --- |
| `incidents` | Секция «Последние сообщения об инцидентах» (нет сообщений — нет секции) |
| `incidents-list` | Список (`aria-live`) |
| `incidents-item-<id события>` | Сообщение |
| `incidents-open-<id события>` | «Тяжесть · описание» — открывает карточку рейса |

## Реестр рейсов — UC-3, UC-4 (`RequestRegistry.tsx`, `RegistrySummary.tsx`, `RegistryFilters.tsx`, `RequestList.tsx`)

| data-testid | Что это |
| --- | --- |
| `registry` | Карточка «Реестр рейсов» |
| `registry-meta` | «данные на … · показано … · в срезе …» |
| `registry-loading-indicator` | «обновление...» во время запроса |
| `registry-reload` | «Обновить» |
| `registry-loading` | «Загрузка реестра рейсов...» (первая загрузка) |
| `registry-error-state` | Состояние ошибки загрузки |
| `registry-error` | Текст ошибки (`role="alert"`) |
| `registry-retry` | «Повторить» |
| `registry-reset-all` | «Сбросить отбор и срез» |
| `registry-empty-organization` | «В организации ещё нет заявок на перевозку» |
| `registry-empty-scope` | «В срезе … пока нет рейсов» |
| `registry-empty-filtered` | «Под выбранные фильтры не подошёл ни один рейс…» |
| `registry-empty-reset-filters` | «Сбросить фильтры» в пустом результате |
| `registry-scope-tabs` | Вкладки среза |
| `registry-scope-active` | «Активные (N)» (`aria-pressed`) |
| `registry-scope-completed` | «Архив (N)» (диспетчер, суперпользователь) |
| `registry-archive-search` | Форма поиска по архиву (срез «Архив») |
| `registry-archive-query` | Поле поиска |
| `registry-archive-submit` | «Найти» |
| `registry-summary` | Плитки сводки |
| `registry-summary-scope-total` | Число рейсов в срезе |
| `registry-summary-status-<STATUS>` | «Статус · N» |
| `registry-summary-risk-<LEVEL>` | «Уровень · N» |
| `registry-summary-attention-total` | Число рейсов, требующих внимания |
| `registry-summary-attention-<CODE>` | `DELAYED`, `AWAITING_CLOSURE`, `RISK_RECALCULATION_REQUIRED`, `RISK_DATA_STALE` |
| `registry-filters` | Панель фильтров |
| `registry-filter-status-<STATUS>` | Фильтр по статусу (`aria-pressed`) |
| `registry-filter-risk-<LEVEL>` | Фильтр по уровню риска (`aria-pressed`) |
| `registry-filter-attention` | Флажок «только требующие внимания» |
| `registry-sort` | «Порядок»: `CREATED_DESC`, `DEPARTURE_ASC`, `RISK_DESC`, `STATUS_CHANGED_DESC` |
| `registry-filter-reset` | «Сбросить фильтры» |
| `registry-list-error` | Ошибка пересчёта риска (`role="alert"`) |
| `registry-table` | Таблица рейсов |
| `registry-row-<id>` | Строка рейса (`rowKeys("registry-row-")` — идентификаторы заявок) |
| `registry-route-<id>` | Маршрут (код · название) |
| `registry-path-<id>` | «Откуда → Куда» |
| `registry-departure-<id>` | Дата отправки |
| `registry-cargo-<id>`, `registry-cargo-value-<id>` | Груз и «N крышек» |
| `registry-eta-<id>` | ETA |
| `registry-risk-<id>` | Ячейка risk_score |
| `registry-risk-badge-<id>` | Бейдж «risk N ⓘ» — открывает `risk-modal` |
| `registry-risk-level-<id>` | Уровень риска текстом |
| `registry-recommendation-<id>` | Рекомендация |
| `registry-status-<id>` | Ячейка статуса |
| `registry-status-badge-<id>` | Бейдж статуса «… ⓘ» — открывает `status-modal` |
| `registry-attention-<id>` | Ячейка «Внимание» |
| `registry-attention-<id>-<CODE>` | Отметка внимания |
| `registry-last-change-<id>`, `registry-last-actor-<id>`, `registry-last-reason-<id>` | Последнее изменение статуса: время, кто, причина |
| `registry-open-<id>` | «Карточка рейса» |
| `registry-recalc-<id>` | «Пересчитать риск» (диспетчер, суперпользователь; не для финальных статусов) |

## Бейджи (`StatusBadge.tsx`, `RiskBadge.tsx`)

Идентификатор задаёт место показа; без него — `status-badge` и `risk-badge`.

| data-testid | Что это |
| --- | --- |
| `registry-status-badge-<id>`, `trip-status`, `status-modal-current`, `status-modal-target-<STATUS>` | Бейдж статуса, атрибут `data-status` |
| `registry-risk-badge-<id>` | Бейдж риска, атрибут `data-risk-status` |

## Окно «Как получен risk_score» — UC-7, UC-8 (`components/RiskModal.tsx`)

| data-testid | Что это |
| --- | --- |
| `risk-modal-overlay` | Затемнение (щелчок закрывает окно) |
| `risk-modal` | Окно (`role="dialog"`) |
| `risk-modal-close` | «✕» |
| `risk-modal-route` | «откуда → куда · маршрут» |
| `risk-modal-loading` | «Загрузка...» |
| `risk-modal-empty` | «Оценка ещё не рассчитана» |
| `risk-modal-as-of` | «Источник: Wasteland Intel, данные на …» |
| `risk-modal-segments` | Таблица участков |
| `risk-modal-segment-<i>`, `risk-modal-segment-<i>-threats`, `risk-modal-segment-<i>-level` | Участок, угрозы, уровень |
| `risk-modal-threat-sum`, `risk-modal-base`, `risk-modal-cargo-factor`, `risk-modal-score` | Шаги расчёта и итог |
| `risk-modal-recommendation` | Рекомендация |
| `risk-modal-status-note` | Актуальность данных («Данные актуальны», устарели, Intel недоступен) |
| `risk-modal-delete` | «Удалить оценку» (диспетчер, суперпользователь) |

## Окно «Статус рейса» — UC-2 (`components/StatusModal.tsx`)

| data-testid | Что это |
| --- | --- |
| `status-modal-overlay` | Затемнение (щелчок закрывает окно) |
| `status-modal` | Окно (`role="dialog"`) |
| `status-modal-close` | «✕» |
| `status-modal-route` | «откуда → куда · маршрут» |
| `status-modal-current` | Текущий статус (бейдж) |
| `status-modal-error` | Ошибка перехода (`role="alert"`) |
| `status-modal-terminal` | «Статус финальный…» |
| `status-modal-reason` | «Причина перехода» |
| `status-modal-transitions` | Доступные переходы |
| `status-modal-transition-<STATUS>` | Блок перехода в статус |
| `status-modal-apply-<STATUS>` | Кнопка действия перехода |
| `status-modal-target-<STATUS>` | Бейдж «→ статус» |
| `status-modal-blocked-<STATUS>` | Почему переход недоступен |
| `status-modal-history` | Таблица истории (FR-3) |
| `status-modal-history-row-<id>` | Запись истории |

## Карточка рейса (`components/TripDetail.tsx`)

| data-testid | Что это |
| --- | --- |
| `trip-overlay` | Затемнение (щелчок закрывает карточку) |
| `trip-detail` | Окно карточки (`role="dialog"`, `data-request-id`) |
| `trip-close` | «×» |
| `trip-loading` | «Загрузка…» |
| `trip-load-error`, `trip-load-retry` | Ошибка загрузки документов и «Повторить» |
| `trip-path` | «откуда → куда · статус» |
| `trip-status` | Бейдж статуса |
| `trip-route-section` | Секция «Маршрут и ETA» |
| `trip-route-name` | Код и название маршрута |
| `trip-segments`, `trip-segment-<i>` | Таблица участков и участок |
| `trip-eta` | «Прибытие · … · N ч в пути» — UC-6 |
| `trip-eta-note` | Пояснение расчёта ETA |
| `trip-route-edit` | «Изменить маршрут» (диспетчер, черновик/готов) |
| `trip-route-form` | Форма маршрута; поля — редактор маршрута с префиксом `trip-route` |
| `trip-route-save`, `trip-route-cancel` | «Сохранить маршрут», «Отмена» |
| `trip-cargo-section` | Секция «Ценность груза и рекомендация» |
| `trip-cargo` | «груз · N крышек» |
| `trip-cargo-edit` | «Изменить ценность» — UC-12 |
| `trip-cargo-form`, `trip-cargo-value` | Форма и поле ценности |
| `trip-cargo-save`, `trip-cargo-cancel` | «Сохранить и пересчитать риск», «Отмена» |
| `trip-recommendation` | Рекомендация и risk_score — UC-8 |
| `trip-recommendation-empty` | «Рекомендация появится после расчёта риска» |
| `trip-guards` | «Назначено охраны · N из M рекомендованных» |
| `trip-risk-stale` | «Данные об угрозах устарели» |
| `trip-save-error` | Ошибка сохранения маршрута/ценности |
| `trip-operations-error` | Ошибка загрузки полевого журнала |
| `trip-history` | Секция «История статусов» |
| `trip-history-row-<id>` | Запись истории |
| `trip-history-empty` | «История пуста» |

## Команда рейса — UC-9 (`components/TeamSection.tsx`)

| data-testid | Что это |
| --- | --- |
| `team` | Секция «Команда рейса» |
| `team-crew` | Список назначенных |
| `team-member-<id пользователя>` | Назначенный сотрудник |
| `team-empty` | «Сотрудники пока не назначены» |
| `team-missing-roles` | «Обязательные роли: …» |
| `team-edit` | «Назначить сотрудников» |
| `team-form` | Форма назначения |
| `team-role-<ROLE>` | Выбор сотрудника на роль (значение — UUID либо пусто) |
| `team-extra-guards` | «Дополнительная охрана» |
| `team-extra-guard-<id>` | Флажок дополнительного охранника |
| `team-save`, `team-cancel` | «Сохранить команду», «Отмена» |
| `team-staff` | Раскрывающийся блок «Сотрудники организации» |
| `team-staff-toggle` | Заголовок блока (раскрывает) |
| `team-staff-load` | «Загрузить сотрудников» |
| `team-staff-…` | Справочник сотрудников с префиксом `team-staff` |
| `team-error` | Ошибка (`role="alert"`) |

## Груз-манифест и припасы — UC-11, UC-13 (`components/WarehouseSections.tsx`)

| data-testid | Что это |
| --- | --- |
| `manifest` | Секция «Груз-манифест» |
| `manifest-empty` | «Манифест пока не создан» |
| `manifest-table`, `manifest-row-<i>` | Таблица манифеста и позиция |
| `manifest-row-<i>-name`, `-quantity`, `-packaging`, `-seal` | Ячейки позиции |
| `manifest-note-text` | Примечание к приёмке |
| `manifest-edit` | «Создать манифест» / «Редактировать манифест» (кладовщик) |
| `manifest-form` | Форма манифеста |
| `manifest-item-<i>` | Позиция формы (fieldset) |
| `manifest-item-<i>-name`, `-quantity`, `-unit`, `-packaging`, `-seal` | Поля позиции |
| `manifest-item-<i>-remove` | «Удалить позицию» |
| `manifest-item-add` | «+ позиция» |
| `manifest-note` | «Примечание к приёмке» |
| `manifest-save`, `manifest-cancel` | «Сохранить манифест», «Отмена» |
| `manifest-error` | Ошибка (`role="alert"`) |
| `supplies` | Секция «Припасы» |
| `supplies-form`, `supplies-table` | Форма и таблица резерва |
| `supplies-row-<KIND>` | Строка категории |
| `supplies-reserved-<KIND>` | «В резерве» |
| `supplies-available-<KIND>` | «На складе свободно» (кладовщик) |
| `supplies-reserve-<KIND>` | Поле нового резерва (в режиме редактирования) |
| `supplies-edit` | «Зарезервировать припасы» |
| `supplies-save`, `supplies-cancel` | «Сохранить резерв», «Отмена» |
| `supplies-receipt` | Раскрывающийся блок «Приход на склад» |
| `supplies-receipt-toggle` | Заголовок блока |
| `supplies-receipt-form`, `supplies-receipt-kind`, `supplies-receipt-quantity`, `supplies-receipt-submit` | Форма прихода: категория, количество, «Принять» |
| `supplies-error` | Ошибка (`role="alert"`) |

## Этапы рейса и полевой журнал — UC-16…UC-20 (`components/FieldOperations.tsx`)

| data-testid | Что это |
| --- | --- |
| `field` | Секция «Этапы рейса и полевой журнал» |
| `field-points` | Таблица контрольных точек |
| `field-point-<n>` | Контрольная точка этапа `n` (номер из колонки «Этап») |
| `field-point-<n>-mark` | Отметка: время, «В очереди», «Следующая», «—» |
| `field-actions` | Кнопки полевых действий |
| `field-action-loaded` | «Отметить загрузку» |
| `field-action-departed` | «Отметить выход» |
| `field-action-checkpoint` | «Отметить <точка>» |
| `field-action-gate` | «Отметить КПП» |
| `field-action-incident` | «Сообщить об инциденте» |
| `field-form-title` | Заголовок формы события |
| `field-form` | Форма события (`data-kind`) |
| `field-form-incident-type`, `field-form-incident-severity`, `field-form-incident-description` | Инцидент: тип, тяжесть, описание |
| `field-form-incident-participants`, `field-form-participant-<id>` | Участники инцидента |
| `field-form-latitude`, `field-form-longitude` | Координаты |
| `field-form-locate` | «Взять координаты устройства» |
| `field-form-note` | «Примечание» |
| `field-form-gate` | Выбор КПП (событие GATE) |
| `field-form-toll-load` | «Получить пошлину из NCR» |
| `field-form-toll-amount`, `field-form-toll-currency` | Пошлина и валюта (после ответа NCR) |
| `field-form-receipt` | «Номер квитанции» |
| `field-form-toll-source` | «КПП · сведения NCR от …» |
| `field-form-toll-warning` | «Данные NCR недоступны…» |
| `field-form-submit`, `field-form-cancel` | «Сохранить событие», «Отмена» |
| `field-form-error` | Ошибка (`role="alert"`) |
| `field-queue-<id события>` | Событие в локальной очереди: «ожидает синхронизации» или ошибка |
| `field-queue-<id события>-retry`, `-discard` | «Повторить отправку», «Удалить отклонённое событие» |
| `field-event-<id>` | Запись журнала (`data-kind`) |
| `field-event-<id>-title`, `-meta`, `-note` | Заголовок, «время · кто · координаты», примечание |
| `field-event-<id>-gate` | КПП и пошлина |
| `field-event-<id>-incident`, `-description`, `-participants` | Инцидент |
| `field-event-<id>-recovery` | «Запрошена помощь…» — UC-20 |
| `field-followup-<id>-open` | «Уточнить пошлину» / «Запросить помощь» |
| `field-followup-<id>-form` | Форма уточнения |
| `field-followup-<id>-toll-load`, `-toll-amount`, `-toll-currency`, `-receipt`, `-toll-source`, `-toll-warning` | Поля пошлины (как в `field-form-…`) |
| `field-followup-<id>-recovery-kind`, `-recovery-detail` | Вид помощи и «Что требуется» |
| `field-followup-<id>-submit`, `-cancel`, `-error` | «Подтвердить», «Отмена», ошибка |

## Доставка — UC-14 (`components/DeliverySection.tsx`)

| data-testid | Что это |
| --- | --- |
| `delivery` | Секция «Доставка» |
| `delivery-result` | Принятое подтверждение |
| `delivery-recipient`, `delivery-seal`, `delivery-place`, `delivery-note-text` | Получатель, пломба, «время · координаты», примечание |
| `delivery-pending` | «Подтверждение сохранено на устройстве…» / «Подтверждение отклонено…» |
| `delivery-retry`, `delivery-discard` | «Повторить отправку», «Удалить отклонённое подтверждение» |
| `delivery-start` | «Подтвердить доставку» (открывает форму) |
| `delivery-form` | Форма подтверждения |
| `delivery-seal-code` | «Номер пломбы» |
| `delivery-seal-intact` | «Состояние пломбы»: `yes` / `no` |
| `delivery-recipient-input` | «Получатель» |
| `delivery-latitude`, `delivery-longitude` | Координаты |
| `delivery-locate` | «Взять координаты устройства» |
| `delivery-note` | «Примечание» |
| `delivery-confirmed` | Флажок «Груз передан получателю» |
| `delivery-submit`, `delivery-cancel` | «Подтвердить доставку», «Отмена» |
| `delivery-empty` | «Подтверждение доставки пока отсутствует» |
| `delivery-needs-manifest` | «Для подтверждения нужен груз-манифест с пломбой» |
| `delivery-error` | Ошибка (`role="alert"`) |

## Сверка манифеста — UC-15 (`components/ReceptionSection.tsx`)

| data-testid | Что это |
| --- | --- |
| `reception` | Секция «Сверка манифеста» |
| `reception-result` | «Совпадение/Расхождение · кто · когда» |
| `reception-seal` | Пломба |
| `reception-no-keeper` | «Приёмку выполнил караван-мастер в отсутствие кладовщика» |
| `reception-table`, `reception-line-<n>` | Итоговая таблица и строка позиции |
| `reception-note-text` | Примечание |
| `reception-start` | «Начать сверку» |
| `reception-form`, `reception-form-table` | Форма сверки и её таблица |
| `reception-item-<i>`, `reception-item-<i>-received`, `reception-item-<i>-diff` | Позиция, поле «Принято», расхождение |
| `reception-seal-code`, `reception-seal-intact` | Пломба и её состояние (`yes` / `no`) |
| `reception-note` | «Примечание» / «Причина расхождения» |
| `reception-no-keeper-check` | Флажок «На принимающей стороне нет кладовщика» (караван-мастер) |
| `reception-submit`, `reception-cancel` | «Завершить приёмку», «Отмена» |
| `reception-empty` | «Результат приёмки пока отсутствует» |
| `reception-error` | Ошибка (`role="alert"`) |

## Финансовый отчёт — UC-21, UC-22 (`components/FinanceSection.tsx`, диспетчер)

| data-testid | Что это |
| --- | --- |
| `finance` | Секция «Финансовый отчёт» |
| `finance-load` | «Проверить данные отчёта» / «Обновить данные» |
| `finance-report-table`, `finance-entry-<i>` | Статьи отчёта |
| `finance-total` | «Итог по рейсу · N крышек · сформирован …» |
| `finance-download` | «Скачать отчёт (.holo)» — UC-22 |
| `finance-missing-title`, `finance-missing`, `finance-missing-<i>` | Недостающие данные |
| `finance-tolls`, `finance-toll-<код КПП>` | Пошлины КПП |
| `finance-form` | Форма расчёта |
| `finance-fee-amount`, `finance-fee-currency` | Стоимость перевозки и валюта |
| `finance-price-<KIND>` | Цена за единицу припаса |
| `finance-rate-<ВАЛЮТА>` | Курс валюты к крышкам |
| `finance-submit` | «Сформировать отчёт» / «Пересчитать и заменить отчёт» |
| `finance-error` | Ошибка (`role="alert"`) |

## Консоль организаций `/organizations` — UC-32…UC-34 (`pages/Organizations.tsx`, `components/OrganizationAdmin.tsx`)

| data-testid | Что это |
| --- | --- |
| `organizations-page` | Экран консоли суперпользователя |
| `organizations-health` | «API … · PG … · Mongo …» / «API недоступен» |
| `organizations-nav-organizations`, `organizations-nav-subscriptions`, `organizations-nav-audit` | Пункты меню (без действий) |
| `organizations-nav-dispatch` | «[ ] DISPATCH» → `/requests` |
| `organizations-nav-stats` | TENANTS / ACTIVE USERS / STATUS |
| `organizations-form` | Форма «CREATE ORGANIZATION» |
| `organizations-form-error` | Ошибка (`role="alert"`) |
| `organizations-form-success` | «◆ Организация … создана · tenant …» |
| `organizations-form-name` | Название |
| `organizations-form-tiers`, `organizations-form-tier-<BASIC|STANDARD|PRO>` | Уровень подписки (`aria-pressed`) |
| `organizations-form-legal-address`, `organizations-form-primary-contact`, `organizations-form-contact-channel`, `organizations-form-region` | Реквизиты |
| `organizations-form-skip-dispatcher` | «SKIP · Пропустить назначение диспетчера» |
| `organizations-form-dispatcher-name`, `-login`, `-password`, `-contact` | Первый диспетчер |
| `organizations-form-back` | «BACK» → `/` |
| `organizations-form-submit` | «CREATE ORGANIZATION» |
| `organizations-registry` | «ORGANIZATION REGISTRY» |
| `organizations-registry-count` | «N TENANTS» |
| `organizations-registry-empty` | «Организаций пока нет» |
| `organizations-registry-table` | Таблица организаций |
| `organizations-row-<id>` | Строка организации |
| `organizations-row-<id>-tenant`, `-name`, `-tier`, `-contact`, `-users`, `-status`, `-subscription` | Ячейки |
| `organizations-row-<id>-manage` | «Управление» / «Скрыть» (`aria-expanded`) |
| `organizations-row-<id>-admin` | Строка управления организацией |
| `organizations-summary` | Панель «SUMMARY» |
| `org-admin` | Управление организацией |
| `org-admin-users` | «Пользователи организации» → `/users?org=<id>` |
| `org-admin-dispatcher-form` | «Первый диспетчер» (если диспетчера нет) — UC-33 |
| `org-admin-dispatcher-name`, `-login`, `-password`, `-contact` | Поля первого диспетчера |
| `org-admin-dispatcher-submit`, `org-admin-dispatcher-error` | «Назначить диспетчера», ошибка |
| `org-admin-subscription-form` | Форма подписки — UC-34 |
| `org-admin-subscription-status` | «Подписка · статус до …» |
| `org-admin-subscription-action` | Действие: `ACTIVATE`, `RENEW`, `CHANGE_TIER`, `BLOCK` |
| `org-admin-subscription-tier` | Уровень (для `ACTIVATE`, `CHANGE_TIER`) |
| `org-admin-subscription-period-end` | Срок действия (`type=date`; для `ACTIVATE`, `RENEW`) |
| `org-admin-subscription-submit`, `org-admin-subscription-error` | «Применить», ошибка |

## Учётные записи `/users` — UC-26…UC-28, UC-30, UC-31 (`pages/Users.tsx`)

| data-testid | Что это |
| --- | --- |
| `users-page` | Экран учётных записей |
| `users-nav-organizations` | «консоль организаций» (суперпользователь) |
| `users-nav-requests` | «← к рейсам» |
| `users-forbidden` | «Недоступно» (роль не диспетчер) |
| `users-no-organization` | «Организация не выбрана» |
| `users-form` | Форма «Новая учётная запись» — UC-26 |
| `users-form-full-name`, `users-form-role`, `users-form-login`, `users-form-password`, `users-form-contact` | Поля; роль — `DISPATCHER`, `WAREHOUSE_KEEPER`, `CARAVAN_MASTER`, `GUARD`, `MEDIC` |
| `users-form-hint` | «Пароль не короче 8 символов…» |
| `users-form-error`, `users-form-success` | Ошибка, «Создана учётная запись …» |
| `users-form-submit` | «Создать» |
| `users-list` | Секция «Пользователи организации» |
| `users-loading`, `users-error`, `users-empty` | Загрузка, ошибка, «Пользователей пока нет» |
| `users-table` | Таблица |
| `users-row-<id>` | Строка пользователя |
| `users-row-<id>-name`, `users-row-<id>-login` | ФИО (и «(вы)»), логин |
| `users-row-<id>-role` | Роль — UC-27 (выбор открывает подтверждение) |
| `users-row-<id>-rate`, `users-row-<id>-rate-save` | Ставка, кр./сут. и «Сохранить» — UC-31 |
| `users-row-<id>-access` | «Активна» / «Деактивирована» |
| `users-row-<id>-must-change-password` | «ждёт смены пароля» |
| `users-row-<id>-deactivate`, `users-row-<id>-activate` | «Деактивировать» — UC-28, «Восстановить» |
| `users-row-<id>-reset` | «Сбросить пароль» — UC-30 |
| `users-row-<id>-confirm` | Строка подтверждения |
| `users-row-<id>-role-confirm`, `-role-cancel` | Подтверждение смены роли |
| `users-row-<id>-deactivate-confirm`, `-deactivate-cancel` | Подтверждение деактивации |
| `users-row-<id>-reset-login`, `-reset-password`, `-reset-confirm`, `-reset-cancel` | Сброс учётных данных |
| `users-row-<id>-error` | Ошибка операции (`role="alert"`) |

## Профиль `/profile` — UC-29 (`pages/Profile.tsx`)

| data-testid | Что это |
| --- | --- |
| `profile-page` | Экран профиля |
| `profile-nav-requests` | «← к рейсам» |
| `profile-form` | Форма «Мои учётные данные» |
| `profile-identity` | «ФИО · роль · логин …» |
| `profile-must-change` | «Пароль выдал администратор — задайте собственный» |
| `profile-current-password`, `profile-new-login`, `profile-new-password`, `profile-repeat-password` | Поля |
| `profile-error`, `profile-success` | Ошибка (`role="alert"`), «Учётные данные изменены…» |
| `profile-submit` | «Сохранить» |
