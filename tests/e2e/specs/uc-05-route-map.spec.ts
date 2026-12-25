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

/**
 * UC-5: карта — граф сети шаблонов. Ручной участок, которого нет среди рёбер сети
 * (Primm → Black Mountain), не рисуется прямой линией, а раскладывается по кратчайшему
 * пути через промежуточные города: Primm → Red Rock Canyon → Hidden Valley → Black Mountain (115 км).
 * Кнопка «Разбить по сети» переносит этот путь в форму (3 участка 60 + 30 + 25 км).
 */
test('UC-5 · Ручной участок вне сети прокладывается по графу через промежуточные города', async ({ seed, ui }) => {
  const page = ui.page

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('request-form')).toBeVisible()

  await page.getByTestId('request-form-route-mode-manual').click()
  await page.getByTestId('request-form-route-name-input').fill('Через Red Rock и Hidden Valley')
  await page.getByTestId('request-form-route-segment-0-from').selectOption('PRIMM')
  await page.getByTestId('request-form-route-segment-0-to').selectOption('BLACK_MOUNTAIN')
  await page.getByTestId('request-form-route-segment-0-distance').fill('40')

  // В форме — подсказка о пути по сети и кнопка «Разбить по сети».
  const hint = page.getByTestId('request-form-route-segment-0-network-hint')
  await expect(hint).toBeVisible()
  await expect(hint).toContainText('Прямого участка нет — по сети: Primm → Red Rock Canyon → Hidden Valley → Black Mountain · 115 км')
  await expect(page.getByTestId('request-form-route-segment-0-network-apply')).toBeVisible()

  // Карта ведёт маршрут по рёбрам сети, а не прямой линией Primm → Black Mountain.
  await expect(page.getByTestId('request-form-route-map-node-RED_ROCK')).toHaveClass(/route-map-node--active/)
  await expect(page.getByTestId('request-form-route-map-node-HIDDEN_VALLEY')).toHaveClass(/route-map-node--active/)
  await expect(page.getByTestId('request-form-route-map-via-PRIMM-BLACK_MOUNTAIN')).toContainText(
    'Primm → Red Rock Canyon → Hidden Valley → Black Mountain · 115 км')
  await expect(page.getByTestId('request-form-route-map-summary')).toHaveText('Маршрут: 4 точек · 40 км · по сети 115 км')
  await expect(page.locator('[data-testid^="request-form-route-map-edge-"]')).toHaveCount(3)
  await snapAt(ui, 'request-form-route-map', 'Ручной участок Primm → Black Mountain: карта ведёт путь по сети через Red Rock и Hidden Valley')

  // «Разбить по сети» заменяет участок цепочкой рёбер с расстояниями из шаблонов.
  await page.getByTestId('request-form-route-segment-0-network-apply').click()
  await expect(page.getByTestId('request-form-route-segment-0-from')).toHaveValue('PRIMM')
  await expect(page.getByTestId('request-form-route-segment-0-to')).toHaveValue('RED_ROCK')
  await expect(page.getByTestId('request-form-route-segment-0-distance')).toHaveValue('60')
  await expect(page.getByTestId('request-form-route-segment-1-from')).toHaveValue('RED_ROCK')
  await expect(page.getByTestId('request-form-route-segment-1-to')).toHaveValue('HIDDEN_VALLEY')
  await expect(page.getByTestId('request-form-route-segment-1-distance')).toHaveValue('30')
  await expect(page.getByTestId('request-form-route-segment-2-from')).toHaveValue('HIDDEN_VALLEY')
  await expect(page.getByTestId('request-form-route-segment-2-to')).toHaveValue('BLACK_MOUNTAIN')
  await expect(page.getByTestId('request-form-route-segment-2-distance')).toHaveValue('25')
  await expect(hint).toHaveCount(0)
  await expect(page.getByTestId('request-form-route-map-summary')).toHaveText('Маршрут: 4 точек · 115 км')
  await snapAt(ui, 'request-form-route-map', 'После «Разбить по сети»: 3 участка 60 + 30 + 25 км, карта без изменений')

  // Сохранение: 115 км → ETA 28,75 ч; risk_score 64 (уровни 3+3+3 → 54, +10 за груз 1000).
  await page.getByTestId('request-form-departure-date').fill(isoDatePlus(3))
  await page.getByTestId('request-form-route-departure-time').fill('08:00')
  await page.getByTestId('request-form-cargo-description').fill('Ручной маршрут по сети через Red Rock')
  await page.getByTestId('request-form-cargo-value').fill('1000')
  await page.getByTestId('request-form-submit').click()

  await expect(page.getByTestId('trip-detail')).toBeVisible()
  await expect(page.getByTestId('trip-route-name')).toContainText('Через Red Rock и Hidden Valley')
  await expect(page.getByTestId('trip-segment-0')).toContainText('Primm → Red Rock Canyon')
  await expect(page.getByTestId('trip-segment-1')).toContainText('Red Rock Canyon → Hidden Valley')
  await expect(page.getByTestId('trip-segment-2')).toContainText('Hidden Valley → Black Mountain')
  await expect(page.getByTestId('trip-eta')).toContainText('28,75 ч в пути')
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 64')
  await expect(page.getByTestId('trip-route-map-summary')).toHaveText('Маршрут: 4 точек · 115 км')
})

/**
 * Регрессия: карточка рейса открывается не только диспетчером. Караван-мастер (а также другие
 * участники рейса) должен видеть карту маршрута, а не заглушку «Карта маршрутов загружается…».
 * Проверяем, что фронт загружает /api/routes и /api/checkpoints для всех ролей.
 */
test('UC-5 · Карта маршрута видна караван-мастеру в карточке рейса', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await ui.waitTripLoaded()

  await expect(page.getByTestId('trip-route-map')).toBeVisible()
  await expect(page.getByTestId('trip-route-map-empty')).toHaveCount(0)
  await expect(page.locator('[data-testid^="trip-route-map-node-"]')).toHaveCount(21)
  await expect(page.getByTestId('trip-route-map-summary')).toHaveText('Маршрут: 3 точек · 95 км')
  await expect(page.getByTestId('trip-route-map-node-PRIMM')).toHaveClass(/route-map-node--active/)
  await expect(page.getByTestId('trip-route-map-node-NOVAC')).toHaveClass(/route-map-node--active/)
})
