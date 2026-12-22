import { test, expect } from '../support/fixtures'
import { DEFAULT_SEAL } from '../support/api'

/**
 * UC-15 «Выполнить сверку манифеста при приёмке».
 * Кладовщик открывает приёмку доставленного рейса: количества предзаполнены из манифеста.
 * Основной поток — «Совпадение»; альтернативный — расхождение по количеству с обязательной
 * причиной и результатом «Расхождение».
 */
test('UC-15 · приёмка: количества совпадают с манифестом', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.deliveredRequest()

  await ui.login(seed.org, 'WAREHOUSE_KEEPER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')
  await ui.snap('Карточка доставленного рейса · раздел приёмки')

  await page.getByTestId('reception-start').click()
  await expect(page.getByTestId('reception-form')).toBeVisible()
  // Кладовщику флажок «нет кладовщика» не показывается — он сам проводит приёмку.
  await expect(page.getByTestId('reception-no-keeper-check')).toHaveCount(0)
  await expect(page.getByTestId('reception-no-keeper-hint')).toHaveCount(0)

  // Форма предзаполнена количествами манифеста (10 шт. и 5 шт.), пломба — из доставки.
  await expect(page.getByTestId('reception-item-0-received')).toHaveValue('10')
  await expect(page.getByTestId('reception-item-1-received')).toHaveValue('5')
  await expect(page.getByTestId('reception-seal-code')).toHaveValue(DEFAULT_SEAL)

  await page.getByTestId('reception-seal-intact').selectOption('yes')
  await page.getByTestId('reception-note').fill('Пломба цела, количество совпадает с манифестом')
  await ui.snap('Форма приёмки предзаполнена · пломба целая')
  await page.getByTestId('reception-submit').click()

  await expect(page.getByTestId('reception-result')).toContainText('Совпадение')
  await expect(page.getByTestId('reception-result')).not.toContainText('Расхождение')
  await expect(page.getByTestId('reception-table')).toBeVisible()
  await expect(page.getByTestId('reception-line-1')).toContainText('Ящики с консервами')
  await expect(page.getByTestId('reception-line-1')).toContainText('10 шт.')
  await expect(page.getByTestId('reception-line-2')).toContainText('Канистры с водой')
  await expect(page.getByTestId('reception-line-2')).toContainText('5 шт.')
  await expect(page.getByTestId('reception-note-text')).toContainText('Пломба цела')
  await ui.snap('Результат приёмки · Совпадение')

  const ops = await seed.getOperations(id)
  expect(ops.reception.matches).toBe(true)
  expect(ops.reception.sealIntact).toBe(true)
  expect(ops.reception.lines.map((line: any) => line.received)).toEqual([10, 5])
})

test('UC-15 · приёмка: расхождение по количеству требует причины', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.deliveredRequest()

  await ui.login(seed.org, 'WAREHOUSE_KEEPER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')

  await page.getByTestId('reception-start').click()
  await expect(page.getByTestId('reception-form')).toBeVisible()
  await expect(page.getByTestId('reception-form')).not.toContainText('Причина расхождения')

  // Фактически принято 4 канистры вместо 5 — появляется обязательное поле причины.
  await page.getByTestId('reception-item-1-received').fill('4')
  await expect(page.getByTestId('reception-item-1-diff')).toHaveText('-1')
  await expect(page.getByTestId('reception-form')).toContainText('Причина расхождения')
  await expect(page.getByTestId('reception-note')).toHaveAttribute('required', '')
  await page.getByTestId('reception-seal-intact').selectOption('yes')
  await page.getByTestId('reception-note').fill('Недостача: не хватает одной канистры воды')
  await ui.snap('Расхождение по количеству · поле причины обязательно')
  await page.getByTestId('reception-submit').click()

  await expect(page.getByTestId('reception-result')).toContainText('Расхождение')
  await expect(page.getByTestId('reception-result')).not.toContainText('Совпадение')
  await expect(page.getByTestId('reception-line-2')).toContainText('4 шт.')
  await expect(page.getByTestId('reception-line-2')).toContainText('-1')
  await expect(page.getByTestId('reception-note-text')).toContainText('Недостача')
  await ui.snap('Результат приёмки · Расхождение')

  const ops = await seed.getOperations(id)
  expect(ops.reception.matches).toBe(false)
  expect(ops.reception.lines[1].expected).toBe(5)
  expect(ops.reception.lines[1].received).toBe(4)
})

/**
 * UC-15, альтернативный поток: на принимающей стороне нет кладовщика — приёмку выполняет
 * назначенный караван-мастер. Флажок «На принимающей стороне нет кладовщика» виден только
 * караван-мастеру, обязателен (без него форма не отправляется) и сохраняется в приёмке.
 */
test('UC-15 · приёмка караван-мастером, когда на принимающей стороне нет кладовщика', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.deliveredRequest()

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')

  await page.getByTestId('reception-start').click()
  await expect(page.getByTestId('reception-form')).toBeVisible()

  // Флажок и пояснение видит караван-мастер; по умолчанию флажок не отмечен.
  const noKeeper = page.getByTestId('reception-no-keeper-check')
  await expect(noKeeper).toBeVisible()
  await expect(noKeeper).not.toBeChecked()
  const hint = page.getByTestId('reception-no-keeper-hint')
  await expect(hint).toContainText('только если кладовщика на приёмке нет')
  await expect(hint).toContainText('Если кладовщик есть — приёмку проводит он')

  await page.getByTestId('reception-seal-intact').selectOption('yes')
  await page.getByTestId('reception-note').fill('Кладовщика на приёмке нет, принял караван-мастер')
  await ui.snap('Приёмка караван-мастером · флажок «нет кладовщика» и подсказка')

  // Без подтверждения браузер не отправляет форму (required), приёмки ещё нет.
  await page.getByTestId('reception-submit').click()
  await expect(page.getByTestId('reception-form')).toBeVisible()
  await expect(page.getByTestId('reception-result')).toHaveCount(0)

  await noKeeper.check()
  await page.getByTestId('reception-submit').click()
  await expect(page.getByTestId('reception-result')).toContainText('Совпадение')
  await expect(page.getByTestId('reception-no-keeper')).toContainText('Приёмку выполнил караван-мастер в отсутствие кладовщика.')
  await ui.snap('Приёмка караван-мастером · «в отсутствие кладовщика»')

  const ops = await seed.getOperations(id)
  expect(ops.reception.noReceivingWarehouseKeeper).toBe(true)
  expect(ops.reception.matches).toBe(true)
})
