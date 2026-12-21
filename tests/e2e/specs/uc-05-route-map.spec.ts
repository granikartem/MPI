import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { isoDatePlus } from '../support/api'

/**
 * UC-5 / UC-6 / UC-7: карта маршрутов Мохава.
 * Расширенная карта: 21 контрольная точка, 18 шаблонов; выбранный маршрут подсвечивается на SVG-схеме
 * и показывает «N точек · X км». Заявка по новому шаблону Mojave Outpost → New Vegas получает ETA 43,75 ч
 * и risk_score 64 по дефолтным данным Wasteland Intel; в карточке рейса карта тоже отображается.
 */
test('UC-5 · Карта маршрутов: 21 локация, 18 шаблонов и новый маршрут Mojave Outpost → New Vegas', async ({ seed, ui }) => {
  const page = ui.page

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('request-form')).toBeVisible()
  await expect(page.getByTestId('request-form-route-map')).toBeVisible()

  // Справочник карты: все 21 локация и 18 шаблонов доступны из формы заявки.
  const nodes = page.locator('[data-testid^="request-form-route-map-node-"]')
  await expect(nodes).toHaveCount(21)
  await expect(page.getByTestId('request-form-route-map-node-GOODSPRINGS')).toBeVisible()
  await expect(page.getByTestId('request-form-route-map-node-THE_FORT')).toBeVisible()
  await expect(page.getByTestId('request-form-route-map-node-QUARRY_JUNCTION')).toBeVisible()
  const templateSelect = page.getByTestId('request-form-route-template')
  await expect(templateSelect.locator('option')).toHaveCount(18)
  // Шаблон по умолчанию — первый в справочнике (Goodsprings → New Vegas, 4 участка, 190 км).
  await expect(page.getByTestId('request-form-route-map-summary')).toHaveText('Маршрут: 5 точек · 190 км')
  await snapAt(ui, 'request-form-route-map', 'Карта маршрутов Мохава: 21 локация, выбран шаблон по умолчанию')

  // Выбираем новый шаблон по названию (код RT-N может зависеть от уже созданных ручных маршрутов).
  const labels = await templateSelect.locator('option').allTextContents()
  const mojaveOption = labels.find((text) => text.includes('Mojave Outpost -> New Vegas'))
  expect(mojaveOption, 'в справочнике есть новый шаблон Mojave Outpost -> New Vegas').toBeTruthy()
  await templateSelect.selectOption({ label: mojaveOption! })

  await expect(page.getByTestId('request-form-route-map-summary')).toHaveText('Маршрут: 5 точек · 175 км')
  await expect(page.locator('[data-testid^="request-form-route-map-edge-"]')).toHaveCount(4)
  await expect(page.getByTestId('request-form-route-map-node-MOJAVE_OUTPOST')).toHaveClass(/route-map-node--active/)
  await expect(page.getByTestId('request-form-route-map-node-NEW_VEGAS')).toHaveClass(/route-map-node--active/)
  await snapAt(ui, 'request-form-route-map', 'Выбран новый шаблон Mojave Outpost → New Vegas — 5 точек, 175 км')

  // Заявка по новому шаблону: ETA 175/4 = 43,75 ч, risk_score 64 (уровни 1+4+3+1=9 → 54, +10 за 1000 крышек).
  await page.getByTestId('request-form-departure-date').fill(isoDatePlus(3))
  await page.getByTestId('request-form-route-departure-time').fill('08:00')
  await page.getByTestId('request-form-cargo-description').fill('Карта: Mojave Outpost → New Vegas')
  await page.getByTestId('request-form-cargo-value').fill('1000')
  await page.getByTestId('request-form-submit').click()

  await expect(page.getByTestId('trip-detail')).toBeVisible()
  await expect(page.getByTestId('trip-status')).toContainText('Черновик')
  await expect(page.getByTestId('trip-route-name')).toContainText('Mojave Outpost -> New Vegas (через I-15)')
  await expect(page.getByTestId('trip-segment-0')).toContainText('Mojave Outpost → Primm')
  await expect(page.getByTestId('trip-segment-3')).toContainText('Novac → New Vegas')
  await expect(page.getByTestId('trip-eta')).toContainText('43,75 ч в пути')
  await expect(page.getByTestId('trip-recommendation')).toContainText('Высокий риск: охрана ≥6, усиленные припасы')
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 64')

  // В карточке рейса — своя карта, подсвечен выбранный маршрут.
  await expect(page.getByTestId('trip-route-map')).toBeVisible()
  await expect(page.locator('[data-testid^="trip-route-map-node-"]')).toHaveCount(21)
  await expect(page.getByTestId('trip-route-map-summary')).toHaveText('Маршрут: 5 точек · 175 км')
  await expect(page.locator('[data-testid^="trip-route-map-edge-"]')).toHaveCount(4)
  await snapAt(ui, 'trip-route-map', 'Карточка рейса: карта с подсвеченным маршрутом и risk_score 64')
})
