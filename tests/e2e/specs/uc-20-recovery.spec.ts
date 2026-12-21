import { test, expect } from '../support/fixtures'

/**
 * UC-20 «Инициировать RecoveryRequest».
 * На рейсе с зарегистрированным инцидентом диспетчер в карточке открывает «Запросить помощь»,
 * выбирает вид помощи (эвакуация) и описывает, что требуется; запрос привязан к инциденту.
 */
test('UC-20 · запрос помощи (эвакуация) по инциденту', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)
  const incident = await seed.recordEvent(id, 'INCIDENT', {
    incident: { type: 'ATTACK', severity: 'HIGH', description: 'Нападение рейдеров: есть раненые' },
    note: 'Колонна остановлена',
  })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Задержка')
  await expect(page.getByTestId(`field-event-${incident.eventId}-incident`)).toBeVisible()
  await ui.snap('Карточка рейса с инцидентом · действие «Запросить помощь»')

  const open = page.getByTestId(`field-followup-${incident.eventId}-open`)
  await expect(open).toHaveText('Запросить помощь')
  await open.click()
  await expect(page.getByTestId(`field-followup-${incident.eventId}-form`)).toBeVisible()

  await page.getByTestId(`field-followup-${incident.eventId}-recovery-kind`).selectOption('EVACUATION')
  await page.getByTestId(`field-followup-${incident.eventId}-recovery-detail`).fill('Нужна эвакуация раненых из зоны боя')
  await ui.snap('Форма запроса помощи · эвакуация')
  await page.getByTestId(`field-followup-${incident.eventId}-submit`).click()

  const recovery = page.getByTestId(`field-event-${incident.eventId}-recovery`)
  await expect(recovery).toContainText('Запрошена помощь')
  await expect(recovery).toContainText('Эвакуация')
  await expect(recovery).toContainText('Нужна эвакуация раненых из зоны боя')
  await expect(recovery).toContainText('Диспетчер E2E')
  await expect(page.getByTestId(`field-followup-${incident.eventId}-open`)).toHaveCount(0)
  await ui.snap('Запрос помощи зарегистрирован · «Запрошена помощь · Эвакуация»')

  const ops = await seed.getOperations(id)
  expect(ops.recoveries).toHaveLength(1)
  expect(ops.recoveries[0].incidentId).toBe(incident.eventId)
  expect(ops.recoveries[0].kind).toBe('EVACUATION')
  expect(ops.recoveries[0].detail).toContain('эвакуация раненых')
  expect(ops.recoveries[0].actorName).toBe('Диспетчер E2E')
})
