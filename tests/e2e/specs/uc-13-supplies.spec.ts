import { test, expect } from '../support/fixtures'

/**
 * UC-13 «Зарезервировать припасы».
 * Кладовщик оформляет приход воды на склад (50 ед.), затем резервирует 10 единиц под
 * DRAFT-рейс. Доступный остаток и резерв пересчитываются в карточке рейса.
 */
test('UC-13 · приход воды и резерв припасов кладовщиком', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.createRequest()

  await ui.login(seed.org, 'WAREHOUSE_KEEPER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await ui.snap('Карточка DRAFT-рейса · раздел припасов кладовщика')

  // Исходно склад пуст: свободного остатка и резерва нет.
  await expect(page.getByTestId('supplies-reserved-WATER')).toHaveText('0')
  await expect(page.getByTestId('supplies-available-WATER')).toHaveText('0')

  // 1. Приход воды: 50 единиц на склад.
  await page.getByTestId('supplies-receipt-toggle').click()
  await page.getByTestId('supplies-receipt-kind').selectOption('WATER')
  await page.getByTestId('supplies-receipt-quantity').fill('50')
  await ui.snap('Приход на склад · вода 50')
  await page.getByTestId('supplies-receipt-submit').click()

  await expect(page.getByTestId('supplies-available-WATER')).toHaveText('50')
  await ui.snap('Свободный остаток воды обновился: 50')

  // 2. Резерв под рейс: 10 единиц воды (остальные категории форма отправляет нулями).
  await page.getByTestId('supplies-edit').click()
  await page.getByTestId('supplies-reserve-WATER').fill('10')
  await ui.snap('Форма резерва · вода 10')
  await page.getByTestId('supplies-save').click()

  await expect(page.getByTestId('supplies-reserved-WATER')).toHaveText('10')
  await expect(page.getByTestId('supplies-available-WATER')).toHaveText('40')
  await ui.snap('Резерв сохранён: вода 10, свободно 40')

  // Подготовка рейса в API подтверждает сохранённый резерв; остаток склада видит кладовщик.
  const keeper = await seed.actor('WAREHOUSE_KEEPER')
  const prep = await keeper.get(`/api/requests/${id}/preparation`)
  const water = prep.supplies.find((item: any) => item.kind === 'WATER')
  expect(water.reserved).toBe(10)
  expect(water.available).toBe(40)
})
