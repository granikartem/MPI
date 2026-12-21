import { test, expect } from '../support/fixtures'
import { TEMPLATE_GOODSPRINGS_NEW_VEGAS } from '../support/api'

/**
 * UC-24 «Получить данные о КПП и пошлинах» (NCR Checkpoint & Tax Terminal).
 * Караван-мастер в EN_ROUTE открывает форму КПП, выбирает КПП и нажимает «Получить пошлину
 * из NCR»: в форме появляются сумма, исходная валюта и источник. Для Primm → Novac это
 * Camp Searchlight (120 CAPS); на маршруте Goodsprings → New Vegas доступны все три КПП.
 */
test('UC-24 · данные NCR о пошлине КПП Camp Searchlight (120 CAPS)', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest()
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await page.getByTestId('field-action-gate').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'GATE')

  await page.getByTestId('field-form-gate').selectOption('CAMP_SEARCHLIGHT')
  await page.getByTestId('field-form-toll-load').click()

  await expect(page.getByTestId('field-form-toll-amount')).toHaveValue('120')
  await expect(page.getByTestId('field-form-toll-currency')).toHaveValue('CAPS')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('Camp Searchlight')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('NCR')
  await ui.snap('NCR: Camp Searchlight · пошлина 120 CAPS, источник NCR')
})

test('UC-24 · данные NCR по всем КПП маршрута Goodsprings → New Vegas', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest({
    origin: 'Goodsprings',
    destination: 'New Vegas',
    routeId: TEMPLATE_GOODSPRINGS_NEW_VEGAS,
  })
  await seed.depart(id)

  await ui.login(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('В пути')
  await page.getByTestId('field-action-gate').click()
  await expect(page.getByTestId('field-form')).toHaveAttribute('data-kind', 'GATE')

  // Mojave Outpost (PRIMM) — 80 CAPS.
  await page.getByTestId('field-form-gate').selectOption('MOJAVE_OUTPOST')
  await page.getByTestId('field-form-toll-load').click()
  await expect(page.getByTestId('field-form-toll-amount')).toHaveValue('80')
  await expect(page.getByTestId('field-form-toll-currency')).toHaveValue('CAPS')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('Mojave Outpost')
  await ui.snap('NCR: Mojave Outpost · 80 CAPS')

  // Camp Searchlight (NOVAC) — 120 CAPS.
  await page.getByTestId('field-form-gate').selectOption('CAMP_SEARCHLIGHT')
  await page.getByTestId('field-form-toll-load').click()
  await expect(page.getByTestId('field-form-toll-amount')).toHaveValue('120')
  await expect(page.getByTestId('field-form-toll-currency')).toHaveValue('CAPS')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('Camp Searchlight')
  await ui.snap('NCR: Camp Searchlight · 120 CAPS')

  // Hoover Dam (NEW_VEGAS) — 240 CAPS.
  await page.getByTestId('field-form-gate').selectOption('HOOVER_DAM')
  await page.getByTestId('field-form-toll-load').click()
  await expect(page.getByTestId('field-form-toll-amount')).toHaveValue('240')
  await expect(page.getByTestId('field-form-toll-currency')).toHaveValue('CAPS')
  await expect(page.getByTestId('field-form-toll-source')).toContainText('Hoover Dam')
  await ui.snap('NCR: Hoover Dam · 240 CAPS')
})
