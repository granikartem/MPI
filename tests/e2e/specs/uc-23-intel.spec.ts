import { test, expect } from '../support/fixtures'

/**
 * UC-23 «Получить данные об угрозах» (Wasteland Intel).
 * Диспетчер пересчитывает risk_score заявки Primm → Novac (1000 крышек) и открывает разбор
 * risk_score: сегменты PRIMM-NIPTON (уровень 4: POWDER_GANGERS, LEGION) и NIPTON-NOVAC
 * (уровень 3: RADIATION, DEATHCLAW), дата данных 2287 и пометка актуальности.
 */
test('UC-23 · Wasteland Intel: угрозы и актуальность в разборе risk_score', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.createRequest()

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  const badge = page.getByTestId(`registry-risk-badge-${id}`)
  await expect(badge).toBeVisible()
  await expect(badge).toContainText('52')
  await expect(badge).toHaveAttribute('data-risk-status', 'OK')
  await ui.snap('Реестр · risk_score 52 по данным Wasteland Intel')

  // Повторный расчёт risk_score заново запрашивает угрозы у Wasteland Intel (UC-23).
  const [recalc] = await Promise.all([
    page.waitForResponse((response) => response.url().includes(`/api/requests/${id}/risk-score`)
      && response.request().method() === 'POST'),
    page.getByTestId(`registry-recalc-${id}`).click(),
  ])
  expect(recalc.ok()).toBe(true)
  await expect(badge).toContainText('52')
  await expect(badge).toHaveAttribute('data-risk-status', 'OK')

  // Разбор risk_score: сегменты маршрута, угрозы, уровни и дата источника.
  await ui.openRiskModal(id)
  await expect(page.getByTestId('risk-modal-segments')).toBeVisible()
  await expect(page.getByTestId('risk-modal-as-of')).toContainText('Wasteland Intel')
  await expect(page.getByTestId('risk-modal-as-of')).toContainText('2287')

  await expect(page.getByTestId('risk-modal-segment-0')).toContainText('PRIMM-NIPTON')
  await expect(page.getByTestId('risk-modal-segment-0-threats')).toHaveText('POWDER_GANGERS, LEGION')
  await expect(page.getByTestId('risk-modal-segment-0-level')).toHaveText('4')
  await expect(page.getByTestId('risk-modal-segment-1')).toContainText('NIPTON-NOVAC')
  await expect(page.getByTestId('risk-modal-segment-1-threats')).toHaveText('RADIATION, DEATHCLAW')
  await expect(page.getByTestId('risk-modal-segment-1-level')).toHaveText('3')
  await expect(page.getByTestId('risk-modal-segment-2')).toHaveCount(0)

  await expect(page.getByTestId('risk-modal-threat-sum')).toHaveText('7')
  await expect(page.getByTestId('risk-modal-base')).toHaveText('42')
  await expect(page.getByTestId('risk-modal-cargo-factor')).toHaveText('+10')
  await expect(page.getByTestId('risk-modal-score')).toHaveText('52')
  // asOf (2287) в будущем относительно системного времени → бэкенд считает данные актуальными.
  await expect(page.getByTestId('risk-modal-status-note')).toHaveText('Данные актуальны.')
  await ui.snap('risk-modal · сегменты, угрозы, уровни и дата Wasteland Intel')
})
