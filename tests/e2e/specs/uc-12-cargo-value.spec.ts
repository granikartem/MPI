import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-12: указание и изменение ценности груза.
 * В карточке рейса через trip-cargo-edit диспетчер меняет ценность 1000 → 5000 крышек:
 * trip-cargo обновляется, risk_score пересчитывается (52 → 62), рекомендация меняется
 * на «Высокий риск: охрана ≥6…», ценность видна в реестре.
 * Отрицательное значение блокируется браузерной валидацией и не сохраняется.
 */
test('UC-12 · Изменение ценности груза с пересчётом риска и рекомендации', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.createRequest({ cargoDescription: 'UC-12 груз для переоценки', cargoValueCaps: 1000 })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-cargo-value-${id}`)).toContainText('1000 крышек')
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk 52')

  await ui.openTrip(id)
  await expect(page.getByTestId('trip-cargo')).toContainText('UC-12 груз для переоценки')
  await expect(page.getByTestId('trip-cargo')).toContainText('1 000 крышек')
  await expect(page.getByTestId('trip-recommendation')).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 52')
  await expect(page.getByTestId('trip-guards')).toContainText('0 из 4 рекомендованных')
  await snapAt(ui, 'trip-cargo', 'Исходно: 1000 крышек, risk_score 52, средний риск')

  // --- изменение ценности груза ---------------------------------------------
  await page.getByTestId('trip-cargo-edit').click()
  const cargoForm = page.getByTestId('trip-cargo-form')
  await expect(cargoForm).toBeVisible()
  await expect(page.getByTestId('trip-cargo-value')).toHaveValue('1000')
  await page.getByTestId('trip-cargo-value').fill('5000')
  await snapAt(ui, 'trip-cargo-value', 'Форма ценности груза: вводим 5000 крышек')

  await page.getByTestId('trip-cargo-save').click()
  await expect(cargoForm).toHaveCount(0)
  await expect(page.getByTestId('trip-cargo')).toContainText('5 000 крышек')
  await expect(page.getByTestId('trip-recommendation')).toContainText(
    'Высокий риск: охрана ≥6, усиленные припасы',
  )
  await expect(page.getByTestId('trip-recommendation')).toContainText('risk_score 62')
  await expect(page.getByTestId('trip-guards')).toContainText('0 из 6 рекомендованных')
  await snapAt(ui, 'trip-recommendation', 'Ценность 5000: risk_score 62, рекомендация «Высокий риск: охрана ≥6»')

  // Реестр показывает новую ценность, риск и рекомендацию.
  await ui.closeTripCard()
  await expect(page.getByTestId(`registry-cargo-value-${id}`)).toContainText('5000 крышек')
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk 62')
  await expect(page.getByTestId(`registry-risk-level-${id}`)).toContainText('Высокий')
  await expect(page.getByTestId(`registry-recommendation-${id}`)).toContainText(
    'Высокий риск: охрана ≥6, усиленные припасы',
  )
  await snapAt(ui, `registry-row-${id}`, 'Реестр: новая ценность 5000, risk_score 62 и уровень «Высокий»')

  // Разбор risk_score подтверждает пересчёт: база 42 + коэффициент 20 = 62.
  await ui.openRiskModal(id)
  await expect(page.getByTestId('risk-modal-base')).toHaveText('42')
  await expect(page.getByTestId('risk-modal-cargo-factor')).toHaveText('+20')
  await expect(page.getByTestId('risk-modal-score')).toHaveText('62')
  await snapAt(ui, 'risk-modal-score', 'Разбор risk_score: база 42 + коэффициент ценности +20 = 62')
  await page.getByTestId('risk-modal-close').click()

  // --- отрицательная ценность: браузерная валидация, значение не меняется ---
  await ui.openTrip(id)
  await page.getByTestId('trip-cargo-edit').click()
  await expect(cargoForm).toBeVisible()
  await page.getByTestId('trip-cargo-value').fill('-1')
  await page.getByTestId('trip-cargo-save').click()
  await expect(cargoForm).toBeVisible()
  await expect(page.getByTestId('trip-save-error')).toHaveCount(0)
  await expect(page.getByTestId('trip-cargo')).toContainText('5 000 крышек')
  expect(
    await page.getByTestId('trip-cargo-value').evaluate((el) => (el as HTMLInputElement).validity.rangeUnderflow),
  ).toBe(true)
  await snapAt(ui, 'trip-cargo-value', 'Отрицательная ценность: браузерная валидация не даёт сохранить')
  await page.getByTestId('trip-cargo-cancel').click()
  await expect(cargoForm).toHaveCount(0)

  // Значение на сервере осталось 5000.
  const detail = await (await seed.actor('DISPATCHER')).get(`/api/requests/${id}`)
  expect(detail.request.cargoValueCaps).toBe(5000)
  expect(detail.request.riskScore).toBe(62)
  await expect(page.getByTestId('trip-cargo')).toContainText('5 000 крышек')
  await snapAt(ui, 'trip-cargo', 'После отмены: ценность по-прежнему 5000 крышек')
})
