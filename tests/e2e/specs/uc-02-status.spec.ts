import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-2: управление статусами заявки из окна статуса (клик по бейджу статуса в реестре).
 * 1) READY → CANCELLED: доступные переходы, блокировка чужой роли, история, терминальный статус.
 * 2) EN_ROUTE → DELAYED: причина обязательна, статус и запись в истории обновляются.
 */
test('UC-2 · Отмена готового рейса из окна статуса', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest({ cargoDescription: 'UC-2 отмена готового рейса', cargoValueCaps: 1000 })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-status-badge-${id}`)).toContainText('Готов к отправке')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: рейс готов к отправке')

  await ui.openStatusModal(id)
  await expect(page.getByTestId('status-modal-current')).toContainText('Готов к отправке')
  await expect(page.getByTestId('status-modal-route')).toContainText('Primm → Novac')

  // Переходы из READY: отмена доступна диспетчеру, выпуск — только караван-мастеру.
  await expect(page.getByTestId('status-modal-transition-CANCELLED')).toBeVisible()
  await expect(page.getByTestId('status-modal-apply-CANCELLED')).toBeEnabled()
  await expect(page.getByTestId('status-modal-apply-CANCELLED')).toContainText('Отменить рейс до выхода')
  await expect(page.getByTestId('status-modal-transition-EN_ROUTE')).toBeVisible()
  await expect(page.getByTestId('status-modal-apply-EN_ROUTE')).toBeDisabled()
  await expect(page.getByTestId('status-modal-blocked-EN_ROUTE')).toContainText(
    'Действие доступно роли: Караван-мастер',
  )

  // История уже содержит создание заявки и перевод в READY.
  const history = page.getByTestId('status-modal-history')
  await expect(history).toContainText('Заявка создана')
  await expect(history).toContainText('Рейс укомплектован')
  await expect(history).toContainText('Готов к отправке')
  await snapAt(ui, 'status-modal-transitions', 'Окно статуса: доступные переходы, блокировка роли и история')

  await page.getByTestId('status-modal-apply-CANCELLED').click()
  await expect(page.getByTestId('status-modal-current')).toContainText('Отменён')
  await expect(page.getByTestId('status-modal-terminal')).toContainText('Статус финальный')
  await expect(page.getByTestId('status-modal-history')).toContainText('Готов к отправке → Отменён')
  await expect(page.getByTestId('status-modal-transition-EN_ROUTE')).toHaveCount(0)
  await expect(page.getByTestId('status-modal-transition-CANCELLED')).toHaveCount(0)
  await snapAt(ui, 'status-modal-terminal', 'Рейс отменён: статус финальный, история пополнилась')

  await page.getByTestId('status-modal-close').click()
  await expect(page.getByTestId('status-modal')).toHaveCount(0)

  // Отменённый рейс — терминальный, в срезе «Активные» его уже нет; он виден в архиве.
  await expect(page.getByTestId(`registry-row-${id}`)).toHaveCount(0)
  await page.getByTestId('registry-scope-completed').click()
  await expect(page.getByTestId(`registry-row-${id}`)).toBeVisible()
  await expect(page.getByTestId(`registry-status-badge-${id}`)).toContainText('Отменён')
  await expect(page.getByTestId(`registry-last-actor-${id}`)).toContainText('Диспетчер')
  await snapAt(ui, `registry-row-${id}`, 'Архив: строка рейса со статусом «Отменён»')

  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toContainText('Отменён')
  await expect(page.getByTestId('trip-history')).toContainText('Готов к отправке')
  await expect(page.getByTestId(/^trip-history-row-/).last()).toContainText('Отменён')
  await snapAt(ui, 'trip-status', 'Карточка отменённого рейса')

  // UI-16: у открытой карточки есть адрес (?trip=…), обновление страницы её не закрывает.
  await expect(page).toHaveURL(new RegExp(`[?&]trip=${id}`))
  await page.reload()
  await expect(page.getByTestId('trip-detail')).toBeVisible()
  await expect(page.getByTestId('trip-status')).toContainText('Отменён')
  await snapAt(ui, 'trip-status', 'Карточка рейса пережила обновление страницы')

  // Закрытие карточки убирает параметр trip из адреса.
  await ui.closeTripCard()
  await expect(page).not.toHaveURL(/[?&]trip=/)
})

test('UC-2 · Задержка в пути требует причину и попадает в историю', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest({ cargoDescription: 'UC-2 задержка в пути', cargoValueCaps: 1000 })
  await seed.depart(id)

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-status-badge-${id}`)).toContainText('В пути')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: рейс в пути')

  await ui.openStatusModal(id)
  await expect(page.getByTestId('status-modal-current')).toContainText('В пути')
  await expect(page.getByTestId('status-modal-transition-DELAYED')).toBeVisible()

  // Без причины «Зафиксировать задержку» заблокирована с подсказкой.
  await expect(page.getByTestId('status-modal-apply-DELAYED')).toBeDisabled()
  await expect(page.getByTestId('status-modal-blocked-DELAYED')).toContainText('Укажите причину перехода')
  await expect(page.getByTestId('status-modal-blocked-DELIVERED')).toContainText('подтверждение доставки')
  await snapAt(ui, 'status-modal-blocked-DELAYED', 'Задержка без причины: кнопка заблокирована, показана подсказка')

  const reason = 'Песчаная буря на участке Nipton — Novac'
  await page.getByTestId('status-modal-reason').fill(reason)
  await expect(page.getByTestId('status-modal-apply-DELAYED')).toBeEnabled()
  await page.getByTestId('status-modal-apply-DELAYED').click()

  await expect(page.getByTestId('status-modal-current')).toContainText('Задержка')
  await expect(page.getByTestId('status-modal-history')).toContainText('В пути → Задержка')
  await expect(page.getByTestId('status-modal-history')).toContainText(reason)
  await snapAt(ui, 'status-modal-history', 'Задержка зафиксирована: причина и актор в истории')

  await page.getByTestId('status-modal-close').click()
  await expect(page.getByTestId('status-modal')).toHaveCount(0)

  // Строка реестра обновилась: статус, отметка внимания и причина последнего перехода.
  await expect(page.getByTestId(`registry-status-badge-${id}`)).toContainText('Задержка')
  await expect(page.getByTestId(`registry-attention-${id}-DELAYED`)).toContainText('Задержка')
  await expect(page.getByTestId(`registry-last-reason-${id}`)).toContainText(reason)
  await expect(page.getByTestId(`registry-last-actor-${id}`)).toContainText('Диспетчер')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: статус «Задержка» и отметка «Внимание»')

  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toContainText('Задержка')
  await expect(page.getByTestId('trip-history')).toContainText(reason)
  await snapAt(ui, 'trip-status', 'Карточка рейса: статус «Задержка» и причина в истории')
})
