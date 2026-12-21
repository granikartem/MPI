import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { isoDatePlus } from '../support/api'

/**
 * UC-5: планирование маршрута.
 * 1) Диспетчер формирует ручной маршрут в форме заявки (PRIMM → NIPTON 40 км, NIPTON → NOVAC 55 км).
 * 2) В карточке рейса через «Изменить маршрут» меняет расстояние участка — ETA пересчитывается.
 */
test('UC-5 · Ручной маршрут в заявке и его изменение в карточке', async ({ seed, ui }) => {
  const page = ui.page
  const routeName = 'Ручной маршрут UC-5: Primm — Nipton — Novac'
  const departureDate = isoDatePlus(3)

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('request-form')).toBeVisible()

  // Ручной режим маршрута.
  await page.getByTestId('request-form-route-mode-manual').click()
  await expect(page.getByTestId('request-form-route-segments')).toBeVisible()
  await page.getByTestId('request-form-route-name-input').fill(routeName)

  await page.getByTestId('request-form-route-segment-0-from').selectOption('PRIMM')
  await page.getByTestId('request-form-route-segment-0-to').selectOption('NIPTON')
  await page.getByTestId('request-form-route-segment-0-distance').fill('40')

  // Второй участок добавляется кнопкой «+ участок»: NIPTON → NOVAC.
  await page.getByTestId('request-form-route-segment-add').click()
  await expect(page.getByTestId('request-form-route-segment-1')).toBeVisible()
  await expect(page.getByTestId('request-form-route-segment-1-from')).toHaveValue('NIPTON')
  await expect(page.getByTestId('request-form-route-segment-1-to')).toHaveValue('NOVAC')
  await page.getByTestId('request-form-route-segment-1-distance').fill('55')

  await expect(page.getByTestId('request-form-path')).toHaveText('Путь заявки · Primm → Novac')

  await page.getByTestId('request-form-departure-date').fill(departureDate)
  await page.getByTestId('request-form-route-departure-time').fill('08:00')
  await page.getByTestId('request-form-cargo-description').fill('UC-5 ручной маршрут')
  await page.getByTestId('request-form-cargo-value').fill('1000')
  await snapAt(ui, 'request-form-route-segments', 'Форма: ручной маршрут Primm → Nipton → Novac, 40 + 55 км')

  await page.getByTestId('request-form-submit').click()
  await expect(page.getByTestId('trip-detail')).toBeVisible()
  const id = await page.getByTestId('trip-detail').getAttribute('data-request-id')
  expect(id).toBeTruthy()

  // Карточка: сегменты ручного маршрута и ETA 95 км / 4 км/ч = 23,75 ч.
  await expect(page.getByTestId('trip-route-name')).toContainText(routeName)
  await expect(page.getByTestId('trip-route-name')).toContainText(/RT-\d+/)
  await expect(page.getByTestId('trip-segment-0')).toContainText('Primm → Nipton')
  await expect(page.getByTestId('trip-segment-0')).toContainText('40 км')
  await expect(page.getByTestId('trip-segment-1')).toContainText('Nipton → Novac')
  await expect(page.getByTestId('trip-segment-1')).toContainText('55 км')
  await expect(page.getByTestId('trip-eta')).toContainText('23,75 ч в пути')
  await snapAt(ui, 'trip-eta', 'Карточка: сегменты ручного маршрута и ETA 23,75 ч')

  // --- изменение маршрута в карточке ---------------------------------------
  await page.getByTestId('trip-route-edit').click()
  const routeForm = page.getByTestId('trip-route-form')
  await expect(routeForm).toBeVisible()
  await expect(page.getByTestId('trip-route-name-input')).toHaveValue(routeName)
  await expect(page.getByTestId('trip-route-segment-0-distance')).toHaveValue('40')
  await expect(page.getByTestId('trip-route-segment-1-distance')).toHaveValue('55')

  await page.getByTestId('trip-route-segment-1-distance').fill('75')
  await snapAt(ui, 'trip-route-form', 'Редактор маршрута в карточке: расстояние второго участка 75 км')
  await page.getByTestId('trip-route-save').click()

  // Форма закрылась, карточка перечитала документы: 40 + 75 = 115 км → 28,75 ч.
  await expect(routeForm).toHaveCount(0)
  await expect(page.getByTestId('trip-segment-0')).toContainText('40 км')
  await expect(page.getByTestId('trip-segment-1')).toContainText('75 км')
  await expect(page.getByTestId('trip-eta')).toContainText('28,75 ч в пути')
  await snapAt(ui, 'trip-eta', 'После изменения маршрута: 115 км и пересчитанный ETA 28,75 ч')

  // В реестре ETA тоже обновился: 28,75 ч = 1 д 4 ч 45 мин.
  await ui.closeTripCard()
  await expect(page.getByTestId(`registry-row-${id}`)).toBeVisible()
  await expect(page.getByTestId(`registry-route-${id}`)).toContainText(routeName)
  await expect(page.getByTestId(`registry-eta-${id}`)).toContainText('1 д 4 ч 45 мин')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: ETA пересчитан после изменения маршрута')
})
