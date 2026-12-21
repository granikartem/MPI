import { test, expect } from '../support/fixtures'
import { fillFieldCoordinates, waitForEvent } from './_uc13-24-helpers'

/**
 * UC-19 «Сообщить об инциденте в рейсе».
 * Караван-мастер в EN_ROUTE отправляет инцидент ATTACK / HIGH: рейс переходит в DELAYED
 * («Задержка»), событие появляется в полевом журнале. Диспетчер видит сообщение в блоке
 * «Последние сообщения об инцидентах» и открывает из него карточку рейса.
 */
test('UC-19 · инцидент HIGH переводит рейс в «Задержка» и уведомляет диспетчера', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await ui.snap('Карточка рейса в пути · кнопка «Сообщить об инциденте»')

  await page.getByTestId('field-action-incident').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'INCIDENT')
  await page.getByTestId('field-form-incident-type').selectOption('ATTACK')
  await page.getByTestId('field-form-incident-severity').selectOption('HIGH')
  await page.getByTestId('field-form-incident-description').fill('Нападение рейдеров: колонна остановлена на трассе')
  await page.getByTestId(`field-form-participant-${seed.org.userIds.GUARD}`).check()
  await fillFieldCoordinates(page, 35.7, -115.2)
  await ui.snap('Форма инцидента · ATTACK, высокая тяжесть, участник — охранник')
  await page.getByTestId('field-form-submit').click()

  const incident = await waitForEvent(seed, id, 'INCIDENT')
  await expect(page.getByTestId('trip-status')).toHaveText('Задержка')
  await expect(page.getByTestId(`field-event-${incident.eventId}`)).toHaveAttribute('data-kind', 'INCIDENT')
  await expect(page.getByTestId(`field-event-${incident.eventId}-incident`)).toContainText('Нападение')
  await expect(page.getByTestId(`field-event-${incident.eventId}-incident`)).toContainText('Высокая')
  await expect(page.getByTestId(`field-event-${incident.eventId}-description`)).toContainText('Нападение рейдеров')
  await expect(page.getByTestId(`field-event-${incident.eventId}-participants`)).toContainText('Охранник E2E')
  await ui.snap('Инцидент зарегистрирован · статус рейса «Задержка»')

  // Диспетчер: блок уведомлений в консоли → открытие карточки рейса из уведомления.
  await ui.closeTripCard()
  await ui.switchRole(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId('incidents')).toBeVisible()
  await expect(page.getByTestId(`incidents-item-${incident.eventId}`)).toContainText('Высокая')
  await expect(page.getByTestId(`incidents-item-${incident.eventId}`)).toContainText('Нападение рейдеров')
  await ui.snap('Консоль диспетчера · последние сообщения об инцидентах')

  await page.getByTestId(`incidents-open-${incident.eventId}`).click()
  await expect(page.getByTestId('trip-detail')).toBeVisible()
  await expect(page.getByTestId('trip-detail')).toHaveAttribute('data-request-id', id)
  await expect(page.getByTestId('trip-status')).toHaveText('Задержка')
  await ui.snap('Карточка рейса открыта из уведомления об инциденте')

  const ops = await seed.getOperations(id)
  const saved = ops.events.find((event: any) => event.eventId === incident.eventId)
  expect(saved.incident.type).toBe('ATTACK')
  expect(saved.incident.severity).toBe('HIGH')
  expect(saved.incident.participants).toContain(seed.org.userIds.GUARD)
})
