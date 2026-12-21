import { expect } from '../support/fixtures'
import { Seed } from '../support/seed'
import { Page } from '@playwright/test'
import { PRIMM } from '../support/api'

/**
 * Вспомогательные шаги для сценариев UC-13…UC-24.
 * Подготовка данных — через seed/API; действие пользователя — через data-testid.
 * API используется только для подготовки и для получения eventId, по которому строится data-testid.
 */

/** Дождаться, пока полевое событие вида kind появится в журнале рейса, и вернуть его (с eventId). */
export async function waitForEvent(seed: Seed, requestId: string, kind: string): Promise<any> {
  await expect
    .poll(async () => {
      const ops = await seed.getOperations(requestId)
      return (ops.events ?? []).filter((event: any) => event.kind === kind).length
    }, { timeout: 20_000, message: `Событие ${kind} не появилось в журнале рейса ${requestId}` })
    .toBeGreaterThan(0)
  const ops = await seed.getOperations(requestId)
  const events = (ops.events ?? []).filter((event: any) => event.kind === kind)
  return events[events.length - 1]
}

/** Заполнить координаты полевой формы (по умолчанию — координаты Primm). */
export async function fillFieldCoordinates(
  page: Page,
  latitude: number = PRIMM.latitude,
  longitude: number = PRIMM.longitude,
): Promise<void> {
  await page.getByTestId('field-form-latitude').fill(String(latitude))
  await page.getByTestId('field-form-longitude').fill(String(longitude))
}
