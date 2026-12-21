import { test, expect } from '../support/fixtures'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-10: просмотр доступных сотрудников и их занятости.
 * Консоль диспетчера: консоль-справочник сотрудников (console-staff-toggle), занятые на рейсе
 * показаны со статусом рейса, свободные — «Свободен»; фильтры по роли и «Только свободные».
 * Карточка рейса: team-staff показывает «На этом рейсе» для экипажа и не предлагает занятых
 * сотрудников в селектах назначения.
 */
test('UC-10 · Справочник сотрудников: занятость и отбор свободных', async ({ seed, ui }) => {
  const page = ui.page
  const { CARAVAN_MASTER, GUARD, GUARD_2, MEDIC } = seed.org.userIds
  const readyId = await seed.readyRequest({ cargoDescription: 'UC-10 занятый экипаж', cargoValueCaps: 1000 })
  const draftId = await seed.createRequest({ cargoDescription: 'UC-10 свободная заявка', cargoValueCaps: 1000 })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  // --- справочник сотрудников на консоли ------------------------------------
  await expect(page.getByTestId('console-staff')).toBeVisible()
  await expect(page.getByTestId('console-staff-toggle')).toHaveAttribute('aria-expanded', 'false')
  await page.getByTestId('console-staff-toggle').click()
  await expect(page.getByTestId('console-staff-toggle')).toHaveAttribute('aria-expanded', 'true')
  await expect(page.getByTestId('console-staff-table')).toBeVisible()

  await expect(page.getByTestId(`console-staff-row-${CARAVAN_MASTER}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-row-${GUARD}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-row-${MEDIC}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-row-${GUARD_2}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-role-${CARAVAN_MASTER}`)).toHaveText('Караван-мастер')
  await expect(page.getByTestId(`console-staff-name-${MEDIC}`)).toHaveText('Полевой медик E2E')
  // Караван-мастер и охранник заняты на готовом рейсе, медик и второй охранник свободны.
  await expect(page.getByTestId(`console-staff-busy-${CARAVAN_MASTER}`)).toHaveText('Готов к отправке')
  await expect(page.getByTestId(`console-staff-busy-${GUARD}`)).toHaveText('Готов к отправке')
  await expect(page.getByTestId(`console-staff-busy-${MEDIC}`)).toHaveText('Свободен')
  await expect(page.getByTestId(`console-staff-busy-${GUARD_2}`)).toHaveText('Свободен')
  await snapAt(ui, 'console-staff-table', 'Справочник сотрудников: занятые на рейсе и свободные')

  // Фильтр по роли.
  await page.getByTestId('console-staff-filter-role').selectOption('CARAVAN_MASTER')
  await expect(page.getByTestId(`console-staff-row-${CARAVAN_MASTER}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-row-${GUARD}`)).toHaveCount(0)
  await expect(page.getByTestId(`console-staff-row-${MEDIC}`)).toHaveCount(0)
  await expect(page.getByTestId(/^console-staff-row-/)).toHaveCount(1)
  await snapAt(ui, 'console-staff-table', 'Фильтр по роли «Караван-мастер»: только одна строка')

  await page.getByTestId('console-staff-filter-role').selectOption('')
  await expect(page.getByTestId(/^console-staff-row-/)).toHaveCount(4)

  // «Только свободные»: занятые на рейсе сотрудники скрыты.
  await page.getByTestId('console-staff-filter-free').check()
  await expect(page.getByTestId(`console-staff-row-${CARAVAN_MASTER}`)).toHaveCount(0)
  await expect(page.getByTestId(`console-staff-row-${GUARD}`)).toHaveCount(0)
  await expect(page.getByTestId(`console-staff-row-${MEDIC}`)).toBeVisible()
  await expect(page.getByTestId(`console-staff-row-${GUARD_2}`)).toBeVisible()
  await expect(page.getByTestId(/^console-staff-row-/)).toHaveCount(2)
  await snapAt(ui, 'console-staff-table', 'Фильтр «Только свободные»: остались медик и второй охранник')
  await page.getByTestId('console-staff-filter-free').uncheck()
  await expect(page.getByTestId(/^console-staff-row-/)).toHaveCount(4)

  // --- карточка черновика: team-staff и occupанность -----------------------
  await ui.openTrip(draftId)
  await page.getByTestId('team-staff-toggle').click()
  await expect(page.getByTestId('team-staff-table')).toBeVisible()
  await expect(page.getByTestId(`team-staff-busy-${CARAVAN_MASTER}`)).toHaveText('Готов к отправке')
  await expect(page.getByTestId(`team-staff-busy-${GUARD}`)).toHaveText('Готов к отправке')
  await expect(page.getByTestId(`team-staff-busy-${MEDIC}`)).toHaveText('Свободен')
  await expect(page.getByTestId(`team-staff-busy-${GUARD_2}`)).toHaveText('Свободен')
  await snapAt(ui, 'team-staff-table', 'Карточка черновика: в team-staff видно, кто занят на другом рейсе')

  // В селектах назначения занятые сотрудники не предлагаются.
  await page.getByTestId('team-edit').click()
  await expect(page.getByTestId('team-form')).toBeVisible()
  const optionsOf = (testId: string) =>
    page
      .getByTestId(testId)
      .evaluate((el) => Array.from((el as HTMLSelectElement).options).map((option) => option.textContent?.trim()))
  expect(await optionsOf('team-role-CARAVAN_MASTER')).toEqual(['Не назначен'])
  expect(await optionsOf('team-role-GUARD')).toEqual(['Не назначен', 'Охранник E2E второй'])
  expect(await optionsOf('team-role-MEDIC')).toEqual(['Не назначен', 'Полевой медик E2E'])
  await snapAt(ui, 'team-form', 'Форма команды: занятые караван-мастер и охранник недоступны для выбора')
  await page.getByTestId('team-cancel').click()
  await expect(page.getByTestId('team-form')).toHaveCount(0)
  await ui.closeTripCard()

  // --- карточка готового рейса: экипаж помечен «На этом рейсе» --------------
  await ui.openTrip(readyId)
  await page.getByTestId('team-staff-toggle').click()
  await expect(page.getByTestId('team-staff-table')).toBeVisible()
  await expect(page.getByTestId(`team-staff-busy-${CARAVAN_MASTER}`)).toHaveText('На этом рейсе')
  await expect(page.getByTestId(`team-staff-busy-${GUARD}`)).toHaveText('На этом рейсе')
  await expect(page.getByTestId(`team-staff-busy-${MEDIC}`)).toHaveText('Свободен')
  await expect(page.getByTestId(`team-staff-busy-${GUARD_2}`)).toHaveText('Свободен')
  await snapAt(ui, 'team-staff-table', 'Карточка готового рейса: экипаж — «На этом рейсе», остальные свободны')

  // Консольный справочник показывает тех же занятых сотрудников.
  await ui.closeTripCard()
  await expect(page.getByTestId(`console-staff-busy-${CARAVAN_MASTER}`)).toHaveText('Готов к отправке')
  await expect(page.getByTestId(`console-staff-busy-${GUARD}`)).toHaveText('Готов к отправке')
  await snapAt(ui, 'console-staff-table', 'Консоль: занятость сотрудников на готовом рейсе')
})
