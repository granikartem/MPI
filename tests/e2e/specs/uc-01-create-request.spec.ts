import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { TEMPLATE_PRIMM_NOVAC, isoDatePlus } from '../support/api'

/**
 * UC-1: диспетчер создаёт заявку на перевозку через форму (шаблон Primm → Novac).
 * Альтернативный поток: пустая ценность груза — браузерная валидация, заявка не создаётся.
 */
test('UC-1 · Создание заявки по шаблону Primm → Novac', async ({ seed, ui }) => {
  const page = ui.page
  const cargoDescription = 'Ящики с консервами для Novac (UC-1)'
  const departureDate = isoDatePlus(3)

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('registry-empty-organization')).toBeVisible()
  await snapAt(ui, 'registry-empty-organization', 'Пустой реестр новой организации')

  const form = page.getByTestId('request-form')
  await expect(form).toBeVisible()

  // Явно выбираем шаблон: не полагаемся на порядок загрузки routes/checkpoints
  // (в форме начальный routeId вычисляется один раз при монтировании).
  await expect(page.getByTestId('request-form-route-mode-template')).toBeEnabled()
  await page.getByTestId('request-form-route-mode-template').click()
  const templateSelect = page.getByTestId('request-form-route-template')
  await expect(templateSelect).toBeVisible()
  await templateSelect.selectOption(TEMPLATE_PRIMM_NOVAC)

  await expect(page.getByTestId('request-form-path')).toHaveText('Путь заявки · Primm → Novac')
  await expect(page.getByTestId('request-form-route-preview-segment-0')).toContainText('Primm → Nipton · 40 км')
  await expect(page.getByTestId('request-form-route-preview-segment-1')).toContainText('Nipton → Novac · 55 км')

  await page.getByTestId('request-form-departure-date').fill(departureDate)
  await page.getByTestId('request-form-route-departure-time').fill('08:00')
  await page.getByTestId('request-form-cargo-description').fill(cargoDescription)

  // Альтернативный поток: пустая ценность → браузерная валидация, запрос на создание не уходит.
  const cargoValue = page.getByTestId('request-form-cargo-value')
  await cargoValue.fill('')
  await page.getByTestId('request-form-submit').click()
  await expect(page.getByTestId('trip-detail')).toHaveCount(0)
  await expect(form).toBeVisible()
  await expect(page.getByTestId('request-form-error')).toHaveCount(0)
  expect(await cargoValue.evaluate((el) => (el as HTMLInputElement).validity.valueMissing)).toBe(true)
  const beforeCreate = await (await seed.actor('DISPATCHER')).get('/api/requests')
  expect(beforeCreate).toHaveLength(0)
  await snapAt(ui, 'request-form-cargo-value', 'Пустая ценность — браузерная валидация не даёт создать заявку')

  // Заполняем ценность и создаём заявку.
  await cargoValue.fill('1000')
  await snapAt(ui, 'request-form-route-preview', 'Форма заявки заполнена: Primm → Novac, ценность 1000 крышек')
  await page.getByTestId('request-form-submit').click()

  await expect(page.getByTestId('trip-detail')).toBeVisible()
  await expect(page.getByTestId('trip-status')).toContainText('Черновик')
  const id = await page.getByTestId('trip-detail').getAttribute('data-request-id')
  expect(id).toBeTruthy()

  // Карточка созданной заявки: путь, сегменты, ETA, риск и рекомендация.
  await expect(page.getByTestId('trip-path')).toContainText('Primm → Novac')
  await expect(page.getByTestId('trip-route-name')).toContainText('Primm -> Novac')
  await expect(page.getByTestId('trip-segment-0')).toContainText('Primm → Nipton')
  await expect(page.getByTestId('trip-segment-0')).toContainText('40 км')
  await expect(page.getByTestId('trip-segment-1')).toContainText('Nipton → Novac')
  await expect(page.getByTestId('trip-segment-1')).toContainText('55 км')
  await expect(page.getByTestId('trip-eta')).toContainText('23,75 ч в пути')
  await expect(page.getByTestId('trip-eta-note')).toContainText('Расчёт при 4 км/ч')
  await expect(page.getByTestId('trip-cargo')).toContainText(cargoDescription)
  await expect(page.getByTestId('trip-cargo')).toContainText('1 000 крышек')
  await expect(page.getByTestId('trip-recommendation')).toContainText('Средний риск: охрана ≥4, стандартные припасы')
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 52')
  await expect(page.getByTestId('trip-guards')).toContainText('0 из 4 рекомендованных')
  await expect(page.getByTestId('trip-history')).toContainText('Заявка создана')
  await snapAt(ui, 'trip-status', 'Карточка заявки: статус «Черновик», маршрут, ETA, risk_score и рекомендация')

  await ui.closeTripCard()

  // Строка в реестре: статус, маршрут, ETA, риск, рекомендация и ценность.
  const row = page.getByTestId(`registry-row-${id}`)
  await expect(row).toBeVisible()
  await expect(page.getByTestId(`registry-status-${id}`)).toContainText('Черновик')
  await expect(page.getByTestId(`registry-path-${id}`)).toContainText('Primm → Novac')
  await expect(page.getByTestId(`registry-departure-${id}`)).toContainText(departureDate)
  await expect(page.getByTestId(`registry-cargo-${id}`)).toContainText(cargoDescription)
  await expect(page.getByTestId(`registry-cargo-value-${id}`)).toContainText('1000 крышек')
  await expect(page.getByTestId(`registry-eta-${id}`)).toContainText('23 ч 45 мин')
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk 52')
  await expect(page.getByTestId(`registry-risk-level-${id}`)).toContainText('Средний')
  await expect(page.getByTestId(`registry-recommendation-${id}`)).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await snapAt(ui, `registry-row-${id}`, 'Строка созданной заявки в реестре')

  // Заявка ровно одна и с тем же идентификатором, что открылся в карточке.
  const created = await (await seed.actor('DISPATCHER')).get('/api/requests')
  expect(created.map((request: any) => request.id)).toEqual([id])
  expect(created[0].status).toBe('DRAFT')
  expect(created[0].cargoValueCaps).toBe(1000)
})
