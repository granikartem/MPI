import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-7: расчёт и разбор risk_score.
 * Из реестра открывается окно «Как получен risk_score»: оценка, сегменты и угрозы,
 * сумма угроз, база, коэффициент ценности. «Удалить оценку» → Н/Д и «требует пересчёта»;
 * «Пересчитать риск» в реестре → оценка снова рассчитана (52 при 1000 крышек).
 */
test('UC-7 · Разбор risk_score: удаление и пересчёт оценки', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.createRequest({ cargoDescription: 'UC-7 разбор риска', cargoValueCaps: 1000 })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk 52')
  await expect(page.getByTestId(`registry-risk-level-${id}`)).toContainText('Средний')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: risk_score 52, уровень «Средний»')

  // --- разбор оценки: сегменты, угрозы и формула ---------------------------
  await ui.openRiskModal(id)
  await expect(page.getByTestId('risk-modal-loading')).toHaveCount(0)
  await expect(page.getByTestId('risk-modal-segments')).toBeVisible()
  await expect(page.getByTestId('risk-modal-as-of')).toContainText('Wasteland Intel')
  await expect(page.getByTestId('risk-modal-as-of')).toContainText('2287-10-21')
  await expect(page.getByTestId('risk-modal-segment-0')).toContainText('PRIMM-NIPTON')
  await expect(page.getByTestId('risk-modal-segment-0-threats')).toContainText('POWDER_GANGERS, LEGION')
  await expect(page.getByTestId('risk-modal-segment-0-level')).toHaveText('4')
  await expect(page.getByTestId('risk-modal-segment-1')).toContainText('NIPTON-NOVAC')
  await expect(page.getByTestId('risk-modal-segment-1-threats')).toContainText('RADIATION, DEATHCLAW')
  await expect(page.getByTestId('risk-modal-segment-1-level')).toHaveText('3')
  await expect(page.getByTestId('risk-modal-threat-sum')).toHaveText('7')
  await expect(page.getByTestId('risk-modal-base')).toHaveText('42')
  await expect(page.getByTestId('risk-modal-cargo-factor')).toHaveText('+10')
  await expect(page.getByTestId('risk-modal-score')).toHaveText('52')
  await expect(page.getByTestId('risk-modal-recommendation')).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId('risk-modal-status-note')).toContainText('Данные актуальны.')
  await snapAt(ui, 'risk-modal-threat-sum', 'Окно risk_score: сегменты, угрозы, сумма 7, база 42, коэффициент +10, итог 52')

  // --- удаление оценки ------------------------------------------------------
  await page.getByTestId('risk-modal-delete').click()
  await expect(page.getByTestId('risk-modal')).toHaveCount(0)
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk Н/Д')
  await expect(page.getByTestId(`registry-risk-level-${id}`)).toContainText('Н/Д')
  await expect(page.getByTestId(`registry-attention-${id}-RISK_RECALCULATION_REQUIRED`)).toBeVisible()
  await expect(page.getByTestId(`registry-recommendation-${id}`)).toHaveCount(0)
  await snapAt(ui, `registry-row-${id}`, 'После удаления оценки: risk_score «Н/Д» и пометка «требует пересчёта»')

  await ui.openRiskModal(id)
  await expect(page.getByTestId('risk-modal-empty')).toContainText('Оценка ещё не рассчитана.')
  await expect(page.getByTestId('risk-modal-delete')).toHaveCount(0)
  await snapAt(ui, 'risk-modal-empty', 'Окно risk_score после удаления: оценки нет')
  await page.getByTestId('risk-modal-close').click()
  await expect(page.getByTestId('risk-modal')).toHaveCount(0)

  // --- пересчёт риска из реестра --------------------------------------------
  await page.getByTestId(`registry-recalc-${id}`).click()
  await expect(page.getByTestId(`registry-risk-badge-${id}`)).toContainText('risk 52')
  await expect(page.getByTestId(`registry-risk-level-${id}`)).toContainText('Средний')
  await expect(page.getByTestId(`registry-recommendation-${id}`)).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId(`registry-attention-${id}-RISK_RECALCULATION_REQUIRED`)).toHaveCount(0)
  await snapAt(ui, `registry-row-${id}`, 'После «Пересчитать риск»: оценка 52 снова рассчитана, пометка снята')

  await ui.openRiskModal(id)
  await expect(page.getByTestId('risk-modal-score')).toHaveText('52')
  await expect(page.getByTestId('risk-modal-segments')).toContainText('PRIMM-NIPTON')
  await snapAt(ui, 'risk-modal-score', 'Пересчитанная оценка снова доступна для разбора')
})
