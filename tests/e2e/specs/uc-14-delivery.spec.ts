import { test, expect } from '../support/fixtures'
import { DEFAULT_SEAL, NOVAC } from '../support/api'

/**
 * UC-14 «Подтвердить доставку груза (с пломбой)».
 * Караван-мастер в EN_ROUTE открывает подтверждение доставки, вводит пломбу, состояние,
 * получателя и координаты; рейс переходит в «Доставлен».
 */
async function fillDelivery(
  page: import('@playwright/test').Page,
  seal: string,
  note: string,
): Promise<void> {
  await page.getByTestId('delivery-seal-code').fill(seal)
  await page.getByTestId('delivery-seal-intact').selectOption('yes')
  await page.getByTestId('delivery-recipient-input').fill('Склад Novac')
  await page.getByTestId('delivery-latitude').fill(String(NOVAC.latitude))
  await page.getByTestId('delivery-longitude').fill(String(NOVAC.longitude))
  await page.getByTestId('delivery-note').fill(note)
  await page.getByTestId('delivery-confirmed').check()
}

test('UC-14 · подтверждение доставки с целой пломбой из манифеста', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await ui.snap('Карточка рейса в пути · раздел «Доставка»')

  await page.getByTestId('delivery-start').click()
  await expect(page.getByTestId('delivery-form')).toBeVisible()
  await fillDelivery(page, DEFAULT_SEAL, 'Груз передан без замечаний')
  await ui.snap('Форма доставки: пломба, получатель, координаты')

  await page.getByTestId('delivery-submit').click()

  await expect(page.getByTestId('delivery-result')).toBeVisible()
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')
  await expect(page.getByTestId('delivery-recipient')).toContainText('Склад Novac')
  await expect(page.getByTestId('delivery-seal')).toContainText(DEFAULT_SEAL)
  await expect(page.getByTestId('delivery-seal')).toContainText('целая')
  await expect(page.getByTestId('delivery-seal')).not.toContainText('отличается от манифеста')
  await expect(page.getByTestId('delivery-note-text')).toContainText('Груз передан без замечаний')
  await expect(page.getByTestId('delivery-place')).toContainText(String(NOVAC.latitude))
  await ui.snap('Доставка подтверждена · статус «Доставлен»')

  const prep = await seed.getPreparation(id)
  expect(prep.delivery.sealIntact).toBe(true)
  expect(prep.delivery.sealMatches).toBe(true)
  expect(prep.delivery.sealCode).toBe(DEFAULT_SEAL)
})

test('UC-14 · доставка с несовпадающим номером пломбы фиксирует расхождение', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)
  const changedSeal = 'SEAL-CHANGED-777'

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')

  await page.getByTestId('delivery-start').click()
  await fillDelivery(page, changedSeal, 'При вскрытии обнаружен другой номер пломбы')
  await ui.snap('Форма доставки: номер пломбы отличается от манифеста')
  await page.getByTestId('delivery-submit').click()

  await expect(page.getByTestId('delivery-result')).toBeVisible()
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')
  await expect(page.getByTestId('delivery-seal')).toContainText(changedSeal)
  await expect(page.getByTestId('delivery-seal')).toContainText('номер отличается от манифеста')
  await ui.snap('Доставлен · зафиксировано расхождение по пломбе')

  const prep = await seed.getPreparation(id)
  expect(prep.delivery.sealMatches).toBe(false)
  expect(prep.delivery.sealCode).toBe(changedSeal)
})
