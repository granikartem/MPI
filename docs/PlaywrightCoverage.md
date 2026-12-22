# Покрытие UC Playwright-сценариями

Сформировано автоматически из `tests/e2e/artifacts/results.json` (`npm run coverage`).

- Прогон: **23.12.2026, 00:25:59**; проекты: `desktop` (1024×768) и `mobile` (Pip-Boy 512×256, touch).
- Всего тестов (запусков с учётом проектов): **98** passed, **0** failed, **0** flaky, **0** skipped.
- Покрыто прецедентов: **34/34** (UC-1…UC-34).
- Каждый сценарий выполняется в обоих проектах; шаги и снимки — в `tests/e2e/playwright-report/index.html` и `tests/e2e/walkthrough/index.html`.

| UC | Файл сценария | Сценарий | desktop | mobile |
| --- | --- | --- | --- | --- |
| UC-1 | [uc-01-create-request.spec.ts](../tests/e2e/specs/uc-01-create-request.spec.ts) | UC-1 · Создание заявки по шаблону Primm → Novac | ✅ passed | ✅ passed |
| UC-2 | [uc-02-status.spec.ts](../tests/e2e/specs/uc-02-status.spec.ts) | UC-2 · Задержка в пути требует причину и попадает в историю | ✅ passed | ✅ passed |
| UC-2 | [uc-02-status.spec.ts](../tests/e2e/specs/uc-02-status.spec.ts) | UC-2 · Отмена готового рейса из окна статуса | ✅ passed | ✅ passed |
| UC-3 | [uc-03-registry.spec.ts](../tests/e2e/specs/uc-03-registry.spec.ts) | UC-3 · Реестр: сводка, строки, фильтры и сортировка по risk_score | ✅ passed | ✅ passed |
| UC-4 | [uc-04-archive.spec.ts](../tests/e2e/specs/uc-04-archive.spec.ts) | UC-4 · Архив: поиск и фильтрация завершённых рейсов | ✅ passed | ✅ passed |
| UC-5 | [uc-05-route-map.spec.ts](../tests/e2e/specs/uc-05-route-map.spec.ts) | UC-5 · Карта маршрутов: 21 локация, 18 шаблонов и новый маршрут Mojave Outpost → New Vegas | ✅ passed | ✅ passed |
| UC-5 | [uc-05-route.spec.ts](../tests/e2e/specs/uc-05-route.spec.ts) | UC-5 · Ручной маршрут в заявке и его изменение в карточке | ✅ passed | ✅ passed |
| UC-5 | [uc-05-route-map.spec.ts](../tests/e2e/specs/uc-05-route-map.spec.ts) | UC-5 · Ручной участок вне сети прокладывается по графу через промежуточные города | ✅ passed | ✅ passed |
| UC-6 | [uc-06-eta.spec.ts](../tests/e2e/specs/uc-06-eta.spec.ts) | UC-6 · Расчёт ETA и пересчёт после изменения маршрута | ✅ passed | ✅ passed |
| UC-7 | [uc-07-risk.spec.ts](../tests/e2e/specs/uc-07-risk.spec.ts) | UC-7 · Разбор risk_score: удаление и пересчёт оценки | ✅ passed | ✅ passed |
| UC-8 | [uc-08-recommendation.spec.ts](../tests/e2e/specs/uc-08-recommendation.spec.ts) | UC-8 · Рекомендация по охране для среднего и критического риска | ✅ passed | ✅ passed |
| UC-9 | [uc-09-team.spec.ts](../tests/e2e/specs/uc-09-team.spec.ts) | UC-9 · Назначение команды рейса через карточку | ✅ passed | ✅ passed |
| UC-9 | [uc-09-team.spec.ts](../tests/e2e/specs/uc-09-team.spec.ts) | UC-9 · Переход в «В пути» заблокирован без обязательных ролей | ✅ passed | ✅ passed |
| UC-10 | [uc-10-staff.spec.ts](../tests/e2e/specs/uc-10-staff.spec.ts) | UC-10 · Справочник сотрудников: занятость и отбор свободных | ✅ passed | ✅ passed |
| UC-11 | [uc-11-manifest.spec.ts](../tests/e2e/specs/uc-11-manifest.spec.ts) | UC-11 · Создание груз-манифеста кладовщиком | ✅ passed | ✅ passed |
| UC-12 | [uc-12-cargo-value.spec.ts](../tests/e2e/specs/uc-12-cargo-value.spec.ts) | UC-12 · Изменение ценности груза с пересчётом риска и рекомендации | ✅ passed | ✅ passed |
| UC-13 | [uc-13-supplies.spec.ts](../tests/e2e/specs/uc-13-supplies.spec.ts) | UC-13 · приход воды и резерв припасов кладовщиком | ✅ passed | ✅ passed |
| UC-14 | [uc-14-delivery.spec.ts](../tests/e2e/specs/uc-14-delivery.spec.ts) | UC-14 · доставка с несовпадающим номером пломбы фиксирует расхождение | ✅ passed | ✅ passed |
| UC-14 | [uc-14-delivery.spec.ts](../tests/e2e/specs/uc-14-delivery.spec.ts) | UC-14 · подтверждение доставки с целой пломбой из манифеста | ✅ passed | ✅ passed |
| UC-15 | [uc-15-reception.spec.ts](../tests/e2e/specs/uc-15-reception.spec.ts) | UC-15 · приёмка караван-мастером, когда на принимающей стороне нет кладовщика | ✅ passed | ✅ passed |
| UC-15 | [uc-15-reception.spec.ts](../tests/e2e/specs/uc-15-reception.spec.ts) | UC-15 · приёмка: количества совпадают с манифестом | ✅ passed | ✅ passed |
| UC-15 | [uc-15-reception.spec.ts](../tests/e2e/specs/uc-15-reception.spec.ts) | UC-15 · приёмка: расхождение по количеству требует причины | ✅ passed | ✅ passed |
| UC-16 | [uc-16-stages.spec.ts](../tests/e2e/specs/uc-16-stages.spec.ts) | UC-16 · караван-мастер фиксирует загрузку и выход на маршрут | ✅ passed | ✅ passed |
| UC-17 | [uc-17-checkpoint.spec.ts](../tests/e2e/specs/uc-17-checkpoint.spec.ts) | UC-17 · отметка контрольной точки Nipton | ✅ passed | ✅ passed |
| UC-18 | [uc-18-gate.spec.ts](../tests/e2e/specs/uc-18-gate.spec.ts) | UC-18 · КПП Camp Searchlight: пошлина 120 CAPS из NCR и квитанция | ✅ passed | ✅ passed |
| UC-18 | [uc-18-gate.spec.ts](../tests/e2e/specs/uc-18-gate.spec.ts) | UC-18 · КПП без данных NCR: пошлина ждёт подтверждения и уточняется | ✅ passed | ✅ passed |
| UC-19 | [uc-19-incident.spec.ts](../tests/e2e/specs/uc-19-incident.spec.ts) | UC-19 · инцидент HIGH переводит рейс в «Задержка» и уведомляет диспетчера | ✅ passed | ✅ passed |
| UC-20 | [uc-20-recovery.spec.ts](../tests/e2e/specs/uc-20-recovery.spec.ts) | UC-20 · запрос помощи (эвакуация) по инциденту | ✅ passed | ✅ passed |
| UC-21 | [uc-21-finance.spec.ts](../tests/e2e/specs/uc-21-finance.spec.ts) | UC-21 · финансовый отчёт: пробелы данных, ввод и итог 200 крышек | ✅ passed | ✅ passed |
| UC-22 | [uc-22-holotape.spec.ts](../tests/e2e/specs/uc-22-holotape.spec.ts) | UC-22 · экспорт сформированного отчёта на голотейп (.holo) | ✅ passed | ✅ passed |
| UC-23 | [uc-23-intel.spec.ts](../tests/e2e/specs/uc-23-intel.spec.ts) | UC-23 · Wasteland Intel: угрозы и актуальность в разборе risk_score | ✅ passed | ✅ passed |
| UC-24 | [uc-24-ncr.spec.ts](../tests/e2e/specs/uc-24-ncr.spec.ts) | UC-24 · данные NCR о пошлине КПП Camp Searchlight (120 CAPS) | ✅ passed | ✅ passed |
| UC-24 | [uc-24-ncr.spec.ts](../tests/e2e/specs/uc-24-ncr.spec.ts) | UC-24 · данные NCR по всем КПП маршрута Goodsprings → New Vegas | ✅ passed | ✅ passed |
| UC-25 | [uc-25-auth.spec.ts](../tests/e2e/specs/uc-25-auth.spec.ts) | UC-25 · вход со страницы /login открывает интерфейс роли | ✅ passed | ✅ passed |
| UC-25 | [uc-25-auth.spec.ts](../tests/e2e/specs/uc-25-auth.spec.ts) | UC-25 · вход, сохранение сессии и выход | ✅ passed | ✅ passed |
| UC-25 | [uc-25-auth.spec.ts](../tests/e2e/specs/uc-25-auth.spec.ts) | UC-25 · стартовая с выбором — только у суперпользователя, остальные роли сразу в терминале | ✅ passed | ✅ passed |
| UC-26 | [uc-26-create-user.spec.ts](../tests/e2e/specs/uc-26-create-user.spec.ts) | UC-26 · диспетчер создаёт учётную запись и новый пользователь входит | ✅ passed | ✅ passed |
| UC-26 | [uc-26-create-user.spec.ts](../tests/e2e/specs/uc-26-create-user.spec.ts) | UC-26 · занятый логин отклоняется с ошибкой формы | ✅ passed | ✅ passed |
| UC-27 | [uc-27-change-role.spec.ts](../tests/e2e/specs/uc-27-change-role.spec.ts) | UC-27 · диспетчер меняет роль пользователя и она сохраняется | ✅ passed | ✅ passed |
| UC-27 | [uc-27-change-role.spec.ts](../tests/e2e/specs/uc-27-change-role.spec.ts) | UC-27 · последнего активного диспетчера нельзя лишить роли | ✅ passed | ✅ passed |
| UC-28 | [uc-28-deactivate-user.spec.ts](../tests/e2e/specs/uc-28-deactivate-user.spec.ts) | UC-28 · деактивация закрывает доступ, восстановление возвращает | ✅ passed | ✅ passed |
| UC-28 | [uc-28-deactivate-user.spec.ts](../tests/e2e/specs/uc-28-deactivate-user.spec.ts) | UC-28 · последнего активного диспетчера нельзя деактивировать | ✅ passed | ✅ passed |
| UC-29 | [uc-29-profile.spec.ts](../tests/e2e/specs/uc-29-profile.spec.ts) | UC-29 · пользователь меняет свои логин и пароль | ✅ passed | ✅ passed |
| UC-30 | [uc-30-reset-credentials.spec.ts](../tests/e2e/specs/uc-30-reset-credentials.spec.ts) | UC-30 · диспетчер сбрасывает учётные данные, пользователь входит с временным паролем | ✅ passed | ✅ passed |
| UC-31 | [uc-31-user-rate.spec.ts](../tests/e2e/specs/uc-31-user-rate.spec.ts) | UC-31 · диспетчер назначает и меняет ставку сотрудника | ✅ passed | ✅ passed |
| UC-32 | [uc-32-create-organization.spec.ts](../tests/e2e/specs/uc-32-create-organization.spec.ts) | UC-32 · занятое название организации отклоняется | ✅ passed | ✅ passed |
| UC-32 | [uc-32-create-organization.spec.ts](../tests/e2e/specs/uc-32-create-organization.spec.ts) | UC-32 · суперпользователь создаёт организацию с первым диспетчером | ✅ passed | ✅ passed |
| UC-33 | [uc-33-first-dispatcher.spec.ts](../tests/e2e/specs/uc-33-first-dispatcher.spec.ts) | UC-33 · суперпользователь назначает первого диспетчера организации | ✅ passed | ✅ passed |
| UC-34 | [uc-34-subscription.spec.ts](../tests/e2e/specs/uc-34-subscription.spec.ts) | UC-34 · суперпользователь управляет подпиской организации | ✅ passed | ✅ passed |

## Сводка по прецедентам

| UC | Сценариев | desktop | mobile |
| --- | ---: | --- | --- |
| UC-1 | 1 | 1/1 passed | 1/1 passed |
| UC-2 | 2 | 2/2 passed | 2/2 passed |
| UC-3 | 1 | 1/1 passed | 1/1 passed |
| UC-4 | 1 | 1/1 passed | 1/1 passed |
| UC-5 | 3 | 3/3 passed | 3/3 passed |
| UC-6 | 1 | 1/1 passed | 1/1 passed |
| UC-7 | 1 | 1/1 passed | 1/1 passed |
| UC-8 | 1 | 1/1 passed | 1/1 passed |
| UC-9 | 2 | 2/2 passed | 2/2 passed |
| UC-10 | 1 | 1/1 passed | 1/1 passed |
| UC-11 | 1 | 1/1 passed | 1/1 passed |
| UC-12 | 1 | 1/1 passed | 1/1 passed |
| UC-13 | 1 | 1/1 passed | 1/1 passed |
| UC-14 | 2 | 2/2 passed | 2/2 passed |
| UC-15 | 3 | 3/3 passed | 3/3 passed |
| UC-16 | 1 | 1/1 passed | 1/1 passed |
| UC-17 | 1 | 1/1 passed | 1/1 passed |
| UC-18 | 2 | 2/2 passed | 2/2 passed |
| UC-19 | 1 | 1/1 passed | 1/1 passed |
| UC-20 | 1 | 1/1 passed | 1/1 passed |
| UC-21 | 1 | 1/1 passed | 1/1 passed |
| UC-22 | 1 | 1/1 passed | 1/1 passed |
| UC-23 | 1 | 1/1 passed | 1/1 passed |
| UC-24 | 2 | 2/2 passed | 2/2 passed |
| UC-25 | 3 | 3/3 passed | 3/3 passed |
| UC-26 | 2 | 2/2 passed | 2/2 passed |
| UC-27 | 2 | 2/2 passed | 2/2 passed |
| UC-28 | 2 | 2/2 passed | 2/2 passed |
| UC-29 | 1 | 1/1 passed | 1/1 passed |
| UC-30 | 1 | 1/1 passed | 1/1 passed |
| UC-31 | 1 | 1/1 passed | 1/1 passed |
| UC-32 | 2 | 2/2 passed | 2/2 passed |
| UC-33 | 1 | 1/1 passed | 1/1 passed |
| UC-34 | 1 | 1/1 passed | 1/1 passed |

## Непокрытые и отложенные сценарии

Все 34 прецедента покрыты хотя бы одним сценарием.

> Ручной прогон каждого UC описан в [ManualUiScenarios.md](ManualUiScenarios.md);
> итог проверки TestPlan — в [TestPlanReview.md](TestPlanReview.md).
