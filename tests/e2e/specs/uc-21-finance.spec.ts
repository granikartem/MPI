import { test, expect } from '../support/fixtures'

/**
 * UC-21 «Сформировать финансовый отчёт по рейсу».
 * Диспетчер в карточке доставленного рейса (приёмка пройдена, ставки команде заданы)
 * нажимает «Проверить данные отчёта» → видит недостающие данные; вводит стоимость
 * перевозки 500 и цены припасов 1/2/3/4 → отчёт с расшифровкой и итогом 200 крышек
 * (500 − 2×100 − 10×1 − 10×2 − 10×3 − 10×4).
 */
test('UC-21 · финансовый отчёт: пробелы данных, ввод и итог 200 крышек', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.deliveredRequest()
  await seed.receiveTrip(id)
  await seed.setCrewRates(id, 100)

  const prep = await seed.getPreparation(id)
  const crewCount = prep.team.crew.filter((member: any) => member.active).length
  const prices: Record<string, number> = { WATER: 1, FOOD: 2, AMMUNITION: 3, MEDICAL: 4 }
  const supplyCost = prep.supplies
    .filter((item: any) => item.reserved > 0)
    .reduce((sum: number, item: any) => sum + item.reserved * (prices[item.kind] ?? 0), 0)
  const fee = 500
  const rate = 100
  const expectedTotal = fee - crewCount * rate - supplyCost

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')
  await expect(page.getByTestId('finance')).toBeVisible()
  await ui.snap('Карточка доставленного рейса · раздел «Финансовый отчёт»')

  // 1. Проверка данных: отчёта ещё нет, перечислены пробелы.
  await page.getByTestId('finance-load').click()
  await expect(page.getByTestId('finance-missing')).toBeVisible()
  await expect(page.getByTestId('finance-missing')).toContainText('Стоимость перевозки')
  for (const kind of Object.keys(prices)) {
    await expect(page.getByTestId('finance-missing')).toContainText(`Цена припаса: ${kind}`)
  }
  await expect(page.getByTestId('finance-report-table')).toHaveCount(0)
  await ui.snap('Проверка данных отчёта · перечислены недостающие данные')

  // 2. Ввод стоимости перевозки и цен припасов.
  await page.getByTestId('finance-fee-amount').fill(String(fee))
  for (const [kind, price] of Object.entries(prices)) {
    await page.getByTestId(`finance-price-${kind}`).fill(String(price))
  }
  await ui.snap('Форма отчёта · стоимость 500 и цены припасов 1/2/3/4')
  await page.getByTestId('finance-submit').click()

  // 3. Отчёт сформирован: таблица статей и подтверждённый итог в крышках.
  await expect(page.getByTestId('finance-report-table')).toBeVisible()
  await expect(page.getByTestId('finance-total')).toContainText(`${expectedTotal} крышек`)
  await expect(page.getByTestId('finance-missing')).toHaveCount(0)
  await expect(page.getByTestId('finance-entry-0')).toContainText('Доход: стоимость перевозки')
  await expect(page.getByTestId('finance-entry-0')).toContainText('500')
  await expect(page.getByTestId('finance-entry-1')).toContainText('Оплата команды')
  await expect(page.getByTestId('finance-entry-1')).toContainText('100 кр./сут. × 1 сут.')
  await expect(page.getByTestId('finance-entry-6')).toContainText('Припасы: MEDICAL × 10')
  await expect(page.getByTestId('finance-download')).toBeVisible()
  await ui.snap(`Отчёт сформирован · итог ${expectedTotal} крышек`)

  expect(crewCount).toBe(2)
  expect(supplyCost).toBe(100)
  expect(expectedTotal).toBe(200)
  expect(prep.team.crew.every((member: any) => member.active)).toBe(true)
  const ops = await seed.getOperations(id)
  expect(ops.reception.matches).toBe(true)
})

/**
 * UC-21, альтернатива «не хватает данных»: если команде не назначены ставки (UC-31),
 * сервер не формирует отчёт (report=null и список missing). Клик по кнопке должен явно
 * объяснить причину рядом с формой, а не выглядеть как «ничего не произошло».
 */
test('UC-21 · без ставок команде отчёт не формируется — показывается причина', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.deliveredRequest()
  await seed.receiveTrip(id)

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await ui.waitTripLoaded()

  await page.getByTestId('finance-load').click()
  await expect(page.getByTestId('finance-missing')).toContainText('Ставка сотрудника')

  await page.getByTestId('finance-fee-amount').fill('500')
  for (const [kind, price] of Object.entries({ WATER: 1, FOOD: 2, AMMUNITION: 3, MEDICAL: 4 })) {
    await page.getByTestId(`finance-price-${kind}`).fill(String(price))
  }
  await page.getByTestId('finance-submit').click()

  await expect(page.getByTestId('finance-error')).toContainText('Отчёт не сформирован — не хватает данных')
  await expect(page.getByTestId('finance-error')).toContainText('Ставка сотрудника')
  await expect(page.getByTestId('finance-report-table')).toHaveCount(0)
  await expect(page.getByTestId('finance-missing')).toContainText('Ставка сотрудника')
})
