import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { isoDatePlus } from '../support/api'

/** Прибытие = дата/время отправки + часы пути (в UTC, чтобы не зависеть от часового пояса машины). */
function arrivalAt(date: string, time: string, hours: number): string {
  const start = new Date(`${date}T${time}:00Z`)
  const end = new Date(start.getTime() + Math.round(hours * 60) * 60_000)
  return `${end.toISOString().slice(0, 10)} ${end.toISOString().slice(11, 16)}`
}

/**
 * UC-6: расчёт ETA.
 * 95 км при 4 км/ч → 23,75 ч; в карточке видны trip-eta и trip-eta-note (без поправки на задержки).
 * После изменения маршрута в карточке ETA и время прибытия пересчитываются (115 км → 28,75 ч).
 */
test('UC-6 · Расчёт ETA и пересчёт после изменения маршрута', async ({ seed, ui }) => {
  const page = ui.page
  const departureDate = isoDatePlus(3)
  const departureTime = '08:00'
  const id = await seed.createRequest({
    cargoDescription: 'UC-6 расчёт ETA',
    cargoValueCaps: 1000,
    departureDate,
    departureTime,
  })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-eta-${id}`)).toContainText('23 ч 45 мин')

  await ui.openTrip(id)
  await expect(page.getByTestId('trip-eta')).toContainText(
    `Прибытие · ${arrivalAt(departureDate, departureTime, 23.75)} · 23,75 ч в пути`,
  )
  await expect(page.getByTestId('trip-eta-note')).toContainText(
    'Расчёт при 4 км/ч. Данных о длительности задержек нет.',
  )
  await expect(page.getByTestId('trip-segment-0')).toContainText('40 км')
  await expect(page.getByTestId('trip-segment-0')).toContainText('10 ч')
  await expect(page.getByTestId('trip-segment-1')).toContainText('55 км')
  await expect(page.getByTestId('trip-segment-1')).toContainText('13,75 ч')
  await snapAt(ui, 'trip-eta', 'Карточка: ETA 23,75 ч (95 км при 4 км/ч) и пояснение о расчёте')

  // Меняем длину первого участка: 60 + 55 = 115 км → 28,75 ч.
  await page.getByTestId('trip-route-edit').click()
  await expect(page.getByTestId('trip-route-form')).toBeVisible()
  await page.getByTestId('trip-route-mode-manual').click()
  await expect(page.getByTestId('trip-route-segments')).toBeVisible()
  await page.getByTestId('trip-route-segment-0-distance').fill('60')
  await snapAt(ui, 'trip-route-segment-0-distance', 'Редактор маршрута: первый участок 60 км, итого 115 км')
  await page.getByTestId('trip-route-save').click()

  await expect(page.getByTestId('trip-route-form')).toHaveCount(0)
  await expect(page.getByTestId('trip-segment-0')).toContainText('60 км')
  await expect(page.getByTestId('trip-segment-0')).toContainText('15 ч')
  await expect(page.getByTestId('trip-eta')).toContainText(
    `Прибытие · ${arrivalAt(departureDate, departureTime, 28.75)} · 28,75 ч в пути`,
  )
  await expect(page.getByTestId('trip-eta-note')).toContainText('Расчёт при 4 км/ч')
  await snapAt(ui, 'trip-eta', 'После изменения маршрута: ETA пересчитан на 28,75 ч')

  await ui.closeTripCard()
  await expect(page.getByTestId(`registry-eta-${id}`)).toContainText('1 д 4 ч 45 мин')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: ETA рейса обновлён до 1 д 4 ч 45 мин')
})
