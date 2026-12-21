import { test, expect } from '../support/fixtures'
import { fillFieldCoordinates, waitForEvent } from './_uc13-24-helpers'

/**
 * UC-16 «Зафиксировать прохождение этапа рейса».
 * Караван-мастер в READY отмечает загрузку (LOADED, статус остаётся READY), затем выход
 * на маршрут (DEPARTED → статус EN_ROUTE). События уходят через локальную очередь.
 */
test('UC-16 · караван-мастер фиксирует загрузку и выход на маршрут', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Готов к отправке')
  await ui.snap('Карточка READY-рейса · этапы рейса и полевой журнал')

  // 1. «Загрузка завершена» → LOADED, статус ещё READY.
  await page.getByTestId('field-action-loaded').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'LOADED')
  await fillFieldCoordinates(page)
  await page.getByTestId('field-form-note').fill('Погрузка завершена, пломба на месте')
  await ui.snap('Полевая форма «Загрузка завершена»')
  await page.getByTestId('field-form-submit').click()

  const loaded = await waitForEvent(seed, id, 'LOADED')
  await expect(page.getByTestId(`field-event-${loaded.eventId}`)).toHaveAttribute('data-kind', 'LOADED')
  await expect(page.getByTestId(`field-event-${loaded.eventId}-title`)).toContainText('Загрузка завершена')
  await expect(page.getByTestId(`field-event-${loaded.eventId}-note`)).toContainText('Погрузка завершена')
  await expect(page.getByTestId('trip-status')).toHaveText('Готов к отправке')
  await ui.snap('LOADED в журнале · статус всё ещё «Готов к отправке»')

  // 2. «Выход на маршрут» → DEPARTED и переход READY → EN_ROUTE.
  await expect(page.getByTestId('field-action-departed')).toBeVisible()
  await page.getByTestId('field-action-departed').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'DEPARTED')
  await fillFieldCoordinates(page)
  await page.getByTestId('field-form-note').fill('Колонна вышла на маршрут')
  await ui.snap('Полевая форма «Выход на маршрут»')
  await page.getByTestId('field-form-submit').click()

  const departed = await waitForEvent(seed, id, 'DEPARTED')
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await expect(page.getByTestId(`field-event-${departed.eventId}`)).toHaveAttribute('data-kind', 'DEPARTED')
  await expect(page.getByTestId(`field-event-${departed.eventId}-title`)).toContainText('Выход на маршрут')
  await expect(page.getByTestId(`field-event-${departed.eventId}-note`)).toContainText('Колонна вышла')
  await ui.snap('DEPARTED в журнале · статус «В пути»')

  const ops = await seed.getOperations(id)
  expect(ops.events.map((event: any) => event.kind)).toEqual(['LOADED', 'DEPARTED'])
})
