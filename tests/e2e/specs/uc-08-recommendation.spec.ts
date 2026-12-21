import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { TEMPLATE_GOODSPRINGS_NEW_VEGAS, isoDatePlus } from '../support/api'

/**
 * UC-8: рекомендация по минимальному составу охраны и припасам.
 * Primm → Novac, 1000 крышек → risk_score 52, «Средний риск: охрана ≥4…» (медик не нужен).
 * Goodsprings → New Vegas, 20 000 крышек → risk_score 90, «Критический риск: охрана ≥8,
 * медик обязателен…», в обязательных ролях появляется полевой медик.
 */
test('UC-8 · Рекомендация по охране для среднего и критического риска', async ({ seed, ui }) => {
  const page = ui.page

  const mediumId = await seed.createRequest({
    cargoDescription: 'UC-8 средний риск',
    cargoValueCaps: 1000,
    departureDate: isoDatePlus(3),
  })
  const criticalId = await seed.createRequest({
    origin: 'Goodsprings',
    destination: 'New Vegas',
    routeId: TEMPLATE_GOODSPRINGS_NEW_VEGAS,
    cargoDescription: 'UC-8 критический риск',
    cargoValueCaps: 20000,
    departureDate: isoDatePlus(3),
  })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  // Рекомендация видна уже в строках реестра.
  await expect(page.getByTestId(`registry-recommendation-${mediumId}`)).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId(`registry-risk-badge-${mediumId}`)).toContainText('risk 52')
  await expect(page.getByTestId(`registry-recommendation-${criticalId}`)).toContainText(
    'Критический риск: охрана ≥8, медик обязателен, удвоенные припасы',
  )
  await expect(page.getByTestId(`registry-risk-badge-${criticalId}`)).toContainText('risk 90')
  await snapAt(ui, 'registry-table', 'Реестр: рекомендации по среднему и критическому риску')

  // --- средний риск: Primm → Novac, 1000 крышек -----------------------------
  await ui.openTrip(mediumId)
  await expect(page.getByTestId('trip-recommendation')).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 52')
  await expect(page.getByTestId('trip-guards')).toContainText('0 из 4 рекомендованных')
  await expect(page.getByTestId('trip-risk-stale')).toHaveCount(0)
  // Для среднего риска медик не обязателен.
  await expect(page.getByTestId('team-missing-roles')).toContainText('Караван-мастер, Капитан охраны')
  await expect(page.getByTestId('team-missing-roles')).not.toContainText('Полевой медик')
  await snapAt(ui, 'trip-recommendation', 'Средний риск: рекомендация «охрана ≥4», медик не требуется')
  await ui.closeTripCard()

  // --- критический риск: Goodsprings → New Vegas, 20 000 крышек -------------
  await ui.openTrip(criticalId)
  await expect(page.getByTestId('trip-recommendation')).toContainText(
    'Критический риск: охрана ≥8, медик обязателен, удвоенные припасы',
  )
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 90')
  await expect(page.getByTestId('trip-guards')).toContainText('0 из 8 рекомендованных')
  await expect(page.getByTestId('team-missing-roles')).toContainText(
    'Караван-мастер, Капитан охраны, Полевой медик',
  )
  await snapAt(ui, 'trip-recommendation', 'Критический риск: рекомендация «охрана ≥8 + медик обязателен», медик в обязательных ролях')
  await ui.closeTripCard()

  // Разбор risk_score для критического рейса: 10 угроз → база 60 + 30 за ценность = 90.
  await ui.openRiskModal(criticalId)
  await expect(page.getByTestId('risk-modal-threat-sum')).toHaveText('10')
  await expect(page.getByTestId('risk-modal-base')).toHaveText('60')
  await expect(page.getByTestId('risk-modal-cargo-factor')).toHaveText('+30')
  await expect(page.getByTestId('risk-modal-score')).toHaveText('90')
  await expect(page.getByTestId('risk-modal-recommendation')).toContainText('Критический риск: охрана ≥8')
  await snapAt(ui, 'risk-modal-score', 'risk_score 90 = база 60 (10 угроз × 6) + коэффициент ценности +30')
  await page.getByTestId('risk-modal-close').click()
  await expect(page.getByTestId('risk-modal')).toHaveCount(0)
})
