import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'
import { TEMPLATE_GOODSPRINGS_NEW_VEGAS } from '../support/api'

/**
 * UC-4: поиск и фильтрация завершённых рейсов в архивном срезе реестра.
 * Активные рейсы в архив не попадают; поиск работает по грузу, маршруту и идентификатору;
 * пустой результат показывает пустое состояние, сводка по срезу сохраняется.
 */
test('UC-4 · Архив: поиск и фильтрация завершённых рейсов', async ({ seed, ui }) => {
  const page = ui.page

  const closedPrimary = await seed.closedRequest({
    cargoDescription: 'Радиодетали для архива',
    cargoValueCaps: 5000,
  })
  const closedSecond = await seed.closedRequest({
    origin: 'Goodsprings',
    destination: 'New Vegas',
    routeId: TEMPLATE_GOODSPRINGS_NEW_VEGAS,
    cargoDescription: 'Медикаменты Goodsprings',
    cargoValueCaps: 20000,
  })
  const activeId = await seed.createRequest({
    cargoDescription: 'Активный груз на складе',
    cargoValueCaps: 1000,
  })

  const rowIds = () =>
    page
      .getByTestId(/^registry-row-/)
      .evaluateAll((elements) =>
        elements.map((element) => (element.getAttribute('data-testid') ?? '').replace(/^registry-row-/, '')),
      )

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  // Активный срез: архивных рейсов нет, активный — на месте.
  await expect(page.getByTestId(`registry-row-${activeId}`)).toBeVisible()
  await expect(page.getByTestId(`registry-row-${closedPrimary}`)).toHaveCount(0)
  await expect(page.getByTestId(`registry-row-${closedSecond}`)).toHaveCount(0)
  await snapAt(ui, `registry-row-${activeId}`, 'Активный срез: завершённые рейсы в него не попадают')

  // Переключаемся на архив.
  await expect(page.getByTestId('registry-scope-completed')).toContainText('Архив (2)')
  await page.getByTestId('registry-scope-completed').click()
  await expect(page.getByTestId('registry-archive-query')).toBeVisible()
  await expect.poll(rowIds).toEqual([closedSecond, closedPrimary])
  await expect(page.getByTestId(`registry-row-${activeId}`)).toHaveCount(0)
  await expect(page.getByTestId(`registry-status-badge-${closedPrimary}`)).toContainText('Закрыт')
  await expect(page.getByTestId(`registry-status-badge-${closedSecond}`)).toContainText('Закрыт')
  await expect(page.getByTestId(`registry-risk-level-${closedSecond}`)).toContainText('Критический')
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('2')
  await expect(page.getByTestId('registry-summary-status-CLOSED')).toContainText('Закрыт · 2')
  await snapAt(ui, 'registry-table', 'Срез «Архив»: оба завершённых рейса, активного нет')

  const search = page.getByTestId('registry-archive-query')
  const submitSearch = page.getByTestId('registry-archive-submit')

  // Поиск по грузу.
  await search.fill('Радиодетали')
  await submitSearch.click()
  await expect.poll(rowIds).toEqual([closedPrimary])
  await expect(page.getByTestId(`registry-row-${closedPrimary}`)).toBeVisible()
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('2')
  await snapAt(ui, `registry-row-${closedPrimary}`, 'Поиск по грузу: «Радиодетали» → один рейс')

  // Поиск по маршруту (пункты отправления и назначения).
  await search.fill('Goodsprings New Vegas')
  await submitSearch.click()
  await expect.poll(rowIds).toEqual([closedSecond])
  await expect(page.getByTestId(`registry-row-${closedSecond}`)).toBeVisible()
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('2')
  await snapAt(ui, `registry-row-${closedSecond}`, 'Поиск по маршруту: Goodsprings → New Vegas')

  // Пустой результат: состояние пустого отбора, сводка по срезу не меняется.
  await search.fill('Несуществующий груз')
  await submitSearch.click()
  await expect(page.getByTestId('registry-empty-filtered')).toBeVisible()
  await expect(page.getByTestId(/^registry-row-/)).toHaveCount(0)
  await expect(page.getByTestId('registry-summary-scope-total')).toHaveText('2')
  await expect(page.getByTestId('registry-scope-completed')).toContainText('Архив (2)')
  await snapAt(ui, 'registry-empty-filtered', 'Пустой результат поиска по архиву: сводка по срезу сохранена')

  // Сброс отбора возвращает весь архив.
  await page.getByTestId('registry-empty-reset-filters').click()
  await expect.poll(rowIds).toEqual([closedSecond, closedPrimary])
  await expect(search).toHaveValue('')

  // Поиск по идентификатору рейса.
  await search.fill(closedPrimary)
  await submitSearch.click()
  await expect.poll(rowIds).toEqual([closedPrimary])
  await snapAt(ui, `registry-row-${closedPrimary}`, 'Поиск по идентификатору рейса')

  await page.getByTestId('registry-filter-reset').click()
  await expect.poll(rowIds).toEqual([closedSecond, closedPrimary])

  // Возврат в активный срез: архивные рейсы снова скрыты.
  await page.getByTestId('registry-scope-active').click()
  await expect(page.getByTestId('registry-archive-query')).toHaveCount(0)
  await expect(page.getByTestId(`registry-row-${activeId}`)).toBeVisible()
  await expect(page.getByTestId(`registry-row-${closedPrimary}`)).toHaveCount(0)
  await snapAt(ui, `registry-row-${activeId}`, 'Возврат в активный срез: архивные рейсы скрыты')
})
