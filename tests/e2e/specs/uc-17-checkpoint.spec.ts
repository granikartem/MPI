import { test, expect } from '../support/fixtures'
import { fillFieldCoordinates, waitForEvent } from './_uc13-24-helpers'

/**
 * UC-17 «Отметить прохождение контрольной точки».
 * Караван-мастер в EN_ROUTE отмечает первую контрольную точку маршрута Primm → Novac
 * (Nipton): полевая форма с координатами и примечанием, в журнале — событие CHECKPOINT,
 * отметка в таблице этапов обновляется.
 */
test('UC-17 · отметка контрольной точки Nipton', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await expect(page.getByTestId('field-point-1-mark')).toHaveText('Следующая')
  await expect(page.getByTestId('field-point-2-mark')).toHaveText('—')
  await ui.snap('Карточка рейса в пути · таблица контрольных точек')

  await page.getByTestId('field-action-checkpoint').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'CHECKPOINT')
  await expect(page.getByTestId('field-form-title')).toContainText('Контрольная точка · Nipton')
  await fillFieldCoordinates(page, 35.72, -115.19)
  await page.getByTestId('field-form-note').fill('Контрольная точка Nipton пройдена')
  await ui.snap('Полевая форма контрольной точки Nipton')
  await page.getByTestId('field-form-submit').click()

  const checkpoint = await waitForEvent(seed, id, 'CHECKPOINT')
  const event = page.getByTestId(`field-event-${checkpoint.eventId}`)
  await expect(event).toHaveAttribute('data-kind', 'CHECKPOINT')
  await expect(page.getByTestId(`field-event-${checkpoint.eventId}-title`)).toContainText('Контрольная точка · Nipton')
  await expect(page.getByTestId(`field-event-${checkpoint.eventId}-note`)).toContainText('Nipton пройдена')
  await expect(page.getByTestId('field-point-1-mark')).not.toHaveText('Следующая')
  await expect(page.getByTestId('field-point-2-mark')).toHaveText('Следующая')
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await ui.snap('CHECKPOINT в журнале · отметка точки 1 в таблице этапов')

  expect(checkpoint.point.position).toBe(1)
  expect(checkpoint.point.name).toBe('Nipton')
})
