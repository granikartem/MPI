import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { TEMPLATE_GOODSPRINGS_NEW_VEGAS, token } from '../support/api'

/**
 * UC-3: реестр рейсов — строки разных статусов и уровней риска, сводка по срезу,
 * фильтры (статус, уровень риска, «только требующие внимания»), сортировка по risk_score
 * и переключение срезов «Активные» / «Архив».
 */
test('UC-3 · Реестр: сводка, строки, фильтры и сортировка по risk_score', async ({ seed, ui }) => {
  const page = ui.page
  const dispatcher = await seed.actor('DISPATCHER')
  const suffix = token()

  // В организации один караван-мастер и один охранник из фикстуры org; для нескольких
  // одновременно активных рейсов с экипажем заводим дополнительных сотрудников.
  async function extraUser(role: 'CARAVAN_MASTER' | 'GUARD', key: string, fullName: string) {
    const login = `uc3.${suffix}.${key.toLowerCase()}`
    const user = await seed.createUser(role, login, fullName)
    seed.org.logins[`UC3_${key}`] = login
    return user
  }

  const masterA = await extraUser('CARAVAN_MASTER', 'MASTER_A', 'Караван-мастер UC-3 A')
  const masterB = await extraUser('CARAVAN_MASTER', 'MASTER_B', 'Караван-мастер UC-3 B')
  const masterC = await extraUser('CARAVAN_MASTER', 'MASTER_C', 'Караван-мастер UC-3 C')
  const guardA = await extraUser('GUARD', 'GUARD_A', 'Охранник UC-3 A')
  const guardB = await extraUser('GUARD', 'GUARD_B', 'Охранник UC-3 B')

  async function readyWithTeam(requestId: string, team: Array<{ role: string; userId: string }>) {
    await dispatcher.put(`/api/requests/${requestId}/team`, team)
    await seed.saveManifest(requestId)
    await seed.reserveStandardSupplies(requestId)
    await seed.changeStatus(requestId, 'READY', 'Рейс укомплектован')
  }

  async function departAs(requestId: string, actorKey: string) {
    const now = Date.now()
    await seed.recordEvent(requestId, 'LOADED', {
      role: actorKey,
      occurredAt: new Date(now - 120_000).toISOString(),
    })
    await seed.recordEvent(requestId, 'DEPARTED', {
      role: actorKey,
      occurredAt: new Date(now - 60_000).toISOString(),
    })
  }

  // --- подготовка рейсов разных статусов и уровней риска -------------------
  // DRAFT 52 (MEDIUM); DRAFT без оценки (Н/Д); DRAFT 12 (LOW, ручной маршрут);
  // DELIVERED 62 (HIGH, ждёт закрытия); CANCELLED 52 и CLOSED 62 — архив;
  // READY 62 (HIGH); EN_ROUTE 52; DELAYED 52 (внимание); READY 90 (CRITICAL).
  const draftMedium = await seed.createRequest({ cargoDescription: 'UC-3 черновик средний', cargoValueCaps: 1000 })
  const noRisk = await seed.createRequest({ cargoDescription: 'UC-3 без оценки', cargoValueCaps: 1000 })
  await seed.clearRisk(noRisk)
  const low = await seed.createRequest({
    origin: 'Goodsprings',
    destination: 'Primm',
    segments: [{ fromCode: 'GOODSPRINGS', toCode: 'PRIMM', distanceKm: 35 }],
    routeName: 'UC-3 низкий риск',
    cargoDescription: 'UC-3 низкий риск',
    cargoValueCaps: 0,
  })
  const delivered = await seed.deliveredRequest({ cargoDescription: 'UC-3 доставлен', cargoValueCaps: 5000 })
  const cancelled = await seed.readyRequest({ cargoDescription: 'UC-3 отменён', cargoValueCaps: 1000 })
  await seed.changeStatus(cancelled, 'CANCELLED', 'Отменён диспетчером')
  const closed = await seed.closedRequest({ cargoDescription: 'UC-3 закрыт', cargoValueCaps: 5000 })
  const readyHigh = await seed.readyRequest({ cargoDescription: 'UC-3 готовый высокий', cargoValueCaps: 5000 })
  const enRoute = await seed.createRequest({ cargoDescription: 'UC-3 в пути', cargoValueCaps: 1000 })
  await readyWithTeam(enRoute, [
    { role: 'CARAVAN_MASTER', userId: masterA.id },
    { role: 'GUARD', userId: seed.org.userIds.GUARD_2 },
  ])
  await departAs(enRoute, 'UC3_MASTER_A')
  const delayed = await seed.createRequest({ cargoDescription: 'UC-3 задержанный', cargoValueCaps: 1000 })
  await readyWithTeam(delayed, [
    { role: 'CARAVAN_MASTER', userId: masterB.id },
    { role: 'GUARD', userId: guardA.id },
  ])
  await departAs(delayed, 'UC3_MASTER_B')
  await seed.changeStatus(delayed, 'DELAYED', 'Задержка из-за песчаной бури')
  const critical = await seed.createRequest({
    origin: 'Goodsprings',
    destination: 'New Vegas',
    routeId: TEMPLATE_GOODSPRINGS_NEW_VEGAS,
    cargoDescription: 'UC-3 критический',
    cargoValueCaps: 20000,
  })
  await readyWithTeam(critical, [
    { role: 'CARAVAN_MASTER', userId: masterC.id },
    { role: 'GUARD', userId: guardB.id },
    { role: 'MEDIC', userId: seed.org.userIds.MEDIC },
  ])

  const rowIds = () =>
    page
      .getByTestId(/^registry-row-/)
      .evaluateAll((elements) =>
        elements.map((element) => (element.getAttribute('data-testid') ?? '').replace(/^registry-row-/, '')),
      )

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  // --- сводка по активному срезу -------------------------------------------
  await expect(page.getByTestId('registry-scope-active')).toContainText('Активные (8)')
  await expect(page.getByTestId('registry-scope-completed')).toContainText('Архив (2)')
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('8')
  await expect(page.getByTestId('registry-summary-status-DRAFT')).toContainText('Черновик · 3')
  await expect(page.getByTestId('registry-summary-status-READY')).toContainText('Готов к отправке · 2')
  await expect(page.getByTestId('registry-summary-status-EN_ROUTE')).toContainText('В пути · 1')
  await expect(page.getByTestId('registry-summary-status-DELAYED')).toContainText('Задержка · 1')
  await expect(page.getByTestId('registry-summary-status-DELIVERED')).toContainText('Доставлен · 1')
  await expect(page.getByTestId('registry-summary-risk-UNKNOWN')).toContainText('Н/Д · 1')
  await expect(page.getByTestId('registry-summary-risk-LOW')).toContainText('Низкий · 1')
  await expect(page.getByTestId('registry-summary-risk-MEDIUM')).toContainText('Средний · 3')
  await expect(page.getByTestId('registry-summary-risk-HIGH')).toContainText('Высокий · 2')
  await expect(page.getByTestId('registry-summary-risk-CRITICAL')).toContainText('Критический · 1')
  await expect(page.getByTestId('registry-summary-attention-total')).toHaveText('3')
  await expect(page.getByTestId('registry-summary-attention-DELAYED')).toContainText('Задержка · 1')
  await expect(page.getByTestId('registry-summary-attention-AWAITING_CLOSURE')).toContainText('Ждёт закрытия · 1')
  await expect(page.getByTestId('registry-summary-attention-RISK_RECALCULATION_REQUIRED')).toContainText(
    'Требует пересчёта risk_score · 1',
  )
  await expect(page.getByTestId('registry-summary-attention-RISK_DATA_STALE')).toContainText(
    'risk_score по устаревшим данным · 0',
  )
  await expect(page.getByTestId(/^registry-row-/)).toHaveCount(8)
  await snapAt(ui, 'registry-summary', 'Реестр активных рейсов: сводка по статусам, рискам и вниманию')

  // --- строки: атрибуты, риск, рекомендация, внимание ----------------------
  for (const id of [draftMedium, readyHigh, enRoute, delayed, delivered, noRisk, low, critical]) {
    await expect(page.getByTestId(`registry-row-${id}`)).toBeVisible()
  }
  await expect(page.getByTestId(`registry-path-${draftMedium}`)).toContainText('Primm → Novac')
  await expect(page.getByTestId(`registry-cargo-${draftMedium}`)).toContainText('UC-3 черновик средний')
  await expect(page.getByTestId(`registry-cargo-value-${draftMedium}`)).toContainText('1000 крышек')
  await expect(page.getByTestId(`registry-eta-${draftMedium}`)).toContainText('23 ч 45 мин')
  await expect(page.getByTestId(`registry-risk-badge-${draftMedium}`)).toContainText('risk 52')
  await expect(page.getByTestId(`registry-risk-level-${draftMedium}`)).toContainText('Средний')
  await expect(page.getByTestId(`registry-recommendation-${draftMedium}`)).toContainText(
    'Средний риск: охрана ≥4, стандартные припасы',
  )
  await expect(page.getByTestId(`registry-status-${draftMedium}`)).toContainText('Черновик')
  await expect(page.getByTestId(`registry-risk-level-${low}`)).toContainText('Низкий')
  await expect(page.getByTestId(`registry-risk-badge-${low}`)).toContainText('risk 12')
  await expect(page.getByTestId(`registry-risk-level-${critical}`)).toContainText('Критический')
  await expect(page.getByTestId(`registry-risk-badge-${critical}`)).toContainText('risk 90')
  await expect(page.getByTestId(`registry-recommendation-${critical}`)).toContainText(
    'Критический риск: охрана ≥8, медик обязателен, удвоенные припасы',
  )
  await expect(page.getByTestId(`registry-risk-badge-${noRisk}`)).toContainText('risk Н/Д')
  await expect(page.getByTestId(`registry-risk-level-${noRisk}`)).toContainText('Н/Д')
  await expect(page.getByTestId(`registry-recommendation-${noRisk}`)).toHaveCount(0)
  await expect(page.getByTestId(`registry-attention-${noRisk}-RISK_RECALCULATION_REQUIRED`)).toBeVisible()
  await expect(page.getByTestId(`registry-attention-${delayed}-DELAYED`)).toContainText('Задержка')
  await expect(page.getByTestId(`registry-attention-${delivered}-AWAITING_CLOSURE`)).toContainText('Ждёт закрытия')
  await expect(page.getByTestId(`registry-last-reason-${delayed}`)).toContainText('Задержка из-за песчаной бури')
  await expect(page.getByTestId(`registry-last-actor-${delayed}`)).toContainText('Диспетчер караванов')
  await snapAt(ui, 'registry-table', 'Строки реестра: статусы, risk_score, рекомендации и отметки внимания')

  // --- порядок по умолчанию: сначала новые ----------------------------------
  const activeCreatedDesc = [critical, delayed, enRoute, readyHigh, delivered, low, noRisk, draftMedium]
  await expect.poll(rowIds).toEqual(activeCreatedDesc)

  // --- фильтр по статусу ----------------------------------------------------
  await page.getByTestId('registry-filter-status-DRAFT').click()
  await expect.poll(rowIds).toEqual([low, noRisk, draftMedium])
  await expect(page.getByTestId('registry-meta')).toContainText('показано 3')
  await expect(page.getByTestId('registry-meta')).toContainText('в срезе 8')
  // Сводка по срезу не зависит от фильтров.
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('8')
  await expect(page.getByTestId('registry-summary-status-DRAFT')).toContainText('Черновик · 3')
  await snapAt(ui, 'registry-filter-status-DRAFT', 'Фильтр по статусу «Черновик»: 3 строки, сводка по срезу прежняя')

  // Пересечение DRAFT + HIGH пусто → пустой результат с сохранённой сводкой.
  await page.getByTestId('registry-filter-risk-HIGH').click()
  await expect(page.getByTestId('registry-empty-filtered')).toBeVisible()
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('8')
  await snapAt(ui, 'registry-empty-filtered', 'Пустой результат фильтра: сводка по срезу сохраняется')
  await page.getByTestId('registry-empty-reset-filters').click()
  await expect.poll(rowIds).toEqual(activeCreatedDesc)

  // --- фильтр по уровню риска ----------------------------------------------
  await page.getByTestId('registry-filter-risk-HIGH').click()
  await expect.poll(rowIds).toEqual([readyHigh, delivered])
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('8')
  await snapAt(ui, 'registry-filter-risk-HIGH', 'Фильтр по уровню риска «Высокий»')
  await page.getByTestId('registry-filter-reset').click()
  await expect.poll(rowIds).toEqual(activeCreatedDesc)

  // --- «только требующие внимания» -----------------------------------------
  await page.getByTestId('registry-filter-attention').check()
  await expect.poll(rowIds).toEqual([delayed, delivered, noRisk])
  await expect(page.getByTestId('registry-summary-attention-total')).toHaveText('3')
  await snapAt(ui, 'registry-filter-attention', 'Фильтр «только требующие внимания»: задержка, ожидание закрытия, пересчёт риска')
  await page.getByTestId('registry-filter-attention').uncheck()
  await expect.poll(rowIds).toEqual(activeCreatedDesc)

  // --- сортировка по risk_score (UNKNOWN — в конце) -------------------------
  await page.getByTestId('registry-sort').selectOption('RISK_DESC')
  await expect.poll(rowIds).toEqual([
    critical, readyHigh, delivered, delayed, enRoute, draftMedium, low, noRisk,
  ])
  await snapAt(ui, 'registry-sort', 'Сортировка по risk_score: 90 → 62 → 52 → 12 → Н/Д')
  await page.getByTestId('registry-sort').selectOption('CREATED_DESC')
  await expect.poll(rowIds).toEqual(activeCreatedDesc)

  // --- переключение среза: архив --------------------------------------------
  await page.getByTestId('registry-scope-completed').click()
  await expect(page.getByTestId('registry-archive-query')).toBeVisible()
  await expect.poll(rowIds).toEqual([closed, cancelled])
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('2')
  await expect(page.getByTestId('registry-summary-status-CLOSED')).toContainText('Закрыт · 1')
  await expect(page.getByTestId('registry-summary-status-CANCELLED')).toContainText('Отменён · 1')
  await expect(page.getByTestId(`registry-row-${draftMedium}`)).toHaveCount(0)
  await snapAt(ui, 'registry-table', 'Срез «Архив»: закрытый и отменённый рейсы, активных нет')

  // Возврат к активному срезу.
  await page.getByTestId('registry-scope-active').click()
  await expect(page.getByTestId('registry-archive-query')).toHaveCount(0)
  await expect.poll(rowIds).toEqual(activeCreatedDesc)
  await snapAt(ui, 'registry-table', 'Возврат к срезу «Активные»')
})
