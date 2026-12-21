import fs from 'node:fs'
import path from 'node:path'
import { test, expect } from '../support/fixtures'

/**
 * UC-22 «Экспортировать отчёт на голотейп».
 * У доставленного рейса сформирован финансовый отчёт (итог 200 крышек). Диспетчер открывает
 * карточку, загружает отчёт и скачивает ссылкой «Скачать отчёт (.holo)»: файл trip-<id>.holo
 * содержит FinanceReport с тем же totalCaps и расшифровкой статей.
 */
test('UC-22 · экспорт сформированного отчёта на голотейп (.holo)', async ({ seed, ui }, testInfo) => {
  const page = ui.page
  const id = await seed.deliveredRequest()
  await seed.receiveTrip(id)
  await seed.setCrewRates(id, 100)
  const overview = await seed.generateFinance(id, {
    deliveryFee: { amount: 500, currency: 'CAPS' },
    supplyPrices: { WATER: 1, FOOD: 2, AMMUNITION: 3, MEDICAL: 4 },
    rates: {},
    replace: false,
  })
  const expectedTotal = overview.report.totalCaps
  expect(expectedTotal).toBe(200)

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toHaveText('Доставлен')
  await expect(page.getByTestId('finance')).toBeVisible()
  await page.getByTestId('finance-load').click()

  await expect(page.getByTestId('finance-report-table')).toBeVisible()
  await expect(page.getByTestId('finance-total')).toContainText(`${expectedTotal} крышек`)
  await expect(page.getByTestId('finance-download')).toBeVisible()
  await expect(page.getByTestId('finance-download')).toHaveAttribute('download', '')
  await ui.snap('Сформированный отчёт · ссылка «Скачать отчёт (.holo)»')

  const [download] = await Promise.all([
    page.waitForEvent('download'),
    page.getByTestId('finance-download').click(),
  ])
  const filename = download.suggestedFilename()
  expect(filename).toBe(`trip-${id}.holo`)
  expect(filename.endsWith('.holo')).toBe(true)

  const saved = testInfo.outputPath(filename)
  fs.mkdirSync(path.dirname(saved), { recursive: true })
  await download.saveAs(saved)
  const exported = JSON.parse(fs.readFileSync(saved, 'utf8'))

  // Содержимое .holo совпадает с показанным отчётом: итог и расшифровка статей.
  expect(exported.totalCaps).toBe(expectedTotal)
  expect(exported.entries).toHaveLength(overview.report.entries.length)
  expect(exported.entries[0].label).toBe('Доход: стоимость перевозки')
  expect(exported.entries[0].caps).toBe(500)
  expect(Number(exported.entries[1].caps)).toBe(-100)
  expect(exported.generatedAt).toBeTruthy()
  await ui.snap(`Отчёт .holo скачан и проверен · ${filename}, totalCaps ${expectedTotal}`)
})
