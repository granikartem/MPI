import { test, expect } from '../support/fixtures'
import { NOVAC } from '../support/api'
import { fillFieldCoordinates, waitForEvent } from './_uc13-24-helpers'

/**
 * UC-18 «Отметить прохождение КПП (с пошлиной)».
 * Караван-мастер в EN_ROUTE выбирает КПП Camp Searchlight, получает котировку NCR
 * (120 CAPS), вводит квитанцию и фиксирует прохождение — в журнале GATE с суммой и квитанцией.
 * Альтернативный путь: КПП отмечается без запроса котировки → «пошлина ожидает подтверждения»,
 * затем мастер уточняет пошлину через «Уточнить пошлину».
 */
test('UC-18 · КПП Camp Searchlight: пошлина 120 CAPS из NCR и квитанция', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await ui.snap('Карточка рейса в пути · действие «Отметить КПП»')

  await page.getByTestId('field-action-gate').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'GATE')
  await page.getByTestId('field-form-gate').selectOption('CAMP_SEARCHLIGHT')
  await page.getByTestId('field-form-toll-load').click()

  await expect(page.getByTestId('field-form-toll-amount')).toHaveValue('120')
  await expect(page.getByTestId('field-form-toll-currency')).toHaveValue('CAPS')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('Camp Searchlight')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('NCR')
  await ui.snap('КПП Camp Searchlight · пошлина 120 CAPS получена из NCR')

  await page.getByTestId('field-form-receipt').fill('NCR-QUIT-000120')
  await fillFieldCoordinates(page, NOVAC.latitude, NOVAC.longitude)
  await page.getByTestId('field-form-note').fill('КПП пройден, пошлина уплачена')
  await ui.snap('Форма КПП · сумма, валюта и квитанция заполнены')
  await page.getByTestId('field-form-submit').click()

  const gate = await waitForEvent(seed, id, 'GATE')
  await expect(page.getByTestId(`field-event-${gate.eventId}`)).toHaveAttribute('data-kind', 'GATE')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('Camp Searchlight')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('120 CAPS')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('NCR-QUIT-000120')
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await expect(page.getByTestId('field-action-gate')).toHaveCount(0)
  await ui.snap('GATE в журнале · 120 CAPS, квитанция NCR-QUIT-000120')

  expect(gate.gate.code).toBe('CAMP_SEARCHLIGHT')
  expect(gate.gate.amount).toBe(120)
  expect(gate.gate.currency).toBe('CAPS')
  expect(gate.gate.receipt).toBe('NCR-QUIT-000120')
})

test('UC-18 · КПП без данных NCR: пошлина ждёт подтверждения и уточняется', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')

  // Отмечаем КПП, не запрашивая котировку: сумма не подтверждена.
  await page.getByTestId('field-action-gate').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'GATE')
  await page.getByTestId('field-form-gate').selectOption('CAMP_SEARCHLIGHT')
  await fillFieldCoordinates(page, NOVAC.latitude, NOVAC.longitude)
  await page.getByTestId('field-form-note').fill('КПП пройден, данные NCR уточним позже')
  await ui.snap('Форма КПП · без запроса пошлины из NCR')
  await page.getByTestId('field-form-submit').click()

  const gate = await waitForEvent(seed, id, 'GATE')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('пошлина ожидает подтверждения')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).not.toContainText('120 CAPS')
  await ui.snap('КПП отмечен · пошлина ожидает подтверждения')

  // «Уточнить пошлину» → котировка NCR → подтверждение суммы и квитанции.
  const open = page.getByTestId(`field-followup-${gate.eventId}-open`)
  await expect(open).toHaveText('Уточнить пошлину')
  await open.click()
  await expect(page.getByTestId(`field-followup-${gate.eventId}-form`)).toBeVisible()
  await page.getByTestId(`field-followup-${gate.eventId}-toll-load`).click()
  await expect(page.getByTestId(`field-followup-${gate.eventId}-toll-amount`)).toHaveValue('120')
  await expect(page.getByTestId(`field-followup-${gate.eventId}-toll-currency`)).toHaveValue('CAPS')
  await expect(page.getByTestId(`field-followup-${gate.eventId}-toll-source`)).toContainText('Camp Searchlight')
  await page.getByTestId(`field-followup-${gate.eventId}-receipt`).fill('NCR-QUIT-000121')
  await ui.snap('Уточнение пошлины · NCR вернул 120 CAPS')
  await page.getByTestId(`field-followup-${gate.eventId}-submit`).click()

  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('120 CAPS')
  await expect(page.getByTestId(`field-event-${gate.eventId}-gate`)).toContainText('NCR-QUIT-000121')
  await expect(page.getByTestId(`field-followup-${gate.eventId}-open`)).toHaveCount(0)
  await ui.snap('Пошлина подтверждена · 120 CAPS и квитанция')

  const ops = await seed.getOperations(id)
  const updated = ops.events.find((event: any) => event.eventId === gate.eventId)
  expect(updated.gate.amount).toBe(120)
  expect(updated.gate.currency).toBe('CAPS')
  expect(updated.gate.receipt).toBe('NCR-QUIT-000121')
})
