import { test, expect } from '../support/fixtures'
import { TEMPLATE_GOODSPRINGS_NEW_VEGAS } from '../support/api'
import { snapAt } from './_uc01-12-helpers'

/**
 * UC-9: назначение сотрудников на роли рейса.
 * 1) Критический рейс (требуется медик): диспетчер назначает в карточке караван-мастера,
 *    капитана охраны, полевого медика и доп. охранника; missingRoles исчезают,
 *    состав сохраняется в team-crew.
 * 2) Без обязательной роли переход READY → EN_ROUTE заблокирован (status-modal-blocked-EN_ROUTE);
 *    после назначения охраны выпуск доступен только караван-мастеру.
 */
test('UC-9 · Назначение команды рейса через карточку', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.createRequest({
    origin: 'Goodsprings',
    destination: 'New Vegas',
    routeId: TEMPLATE_GOODSPRINGS_NEW_VEGAS,
    cargoDescription: 'UC-9 назначение команды (критический риск)',
    cargoValueCaps: 20000,
  })

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openTrip(id)

  await expect(page.getByTestId('trip-recommendation')).toContainText('Критический риск')
  await expect(page.getByTestId('team-empty')).toContainText('Сотрудники пока не назначены.')
  await expect(page.getByTestId('team-missing-roles')).toContainText(
    'Обязательные роли: Караван-мастер, Капитан охраны, Полевой медик',
  )
  await snapAt(ui, 'team-missing-roles', 'Команда не назначена: показаны обязательные роли, включая медика')

  // Форма назначения: роли и дополнительные места охраны.
  await page.getByTestId('team-edit').click()
  const teamForm = page.getByTestId('team-form')
  await expect(teamForm).toBeVisible()
  await page.getByTestId('team-role-CARAVAN_MASTER').selectOption(seed.org.userIds.CARAVAN_MASTER)
  await page.getByTestId('team-role-GUARD').selectOption(seed.org.userIds.GUARD)
  await page.getByTestId('team-role-MEDIC').selectOption(seed.org.userIds.MEDIC)
  // После выбора капитана охраны его нет среди дополнительных мест; доступен второй охранник.
  await expect(page.getByTestId(`team-extra-guard-${seed.org.userIds.GUARD}`)).toHaveCount(0)
  await page.getByTestId(`team-extra-guard-${seed.org.userIds.GUARD_2}`).check()
  await snapAt(ui, 'team-form', 'Форма команды: караван-мастер, капитан охраны, медик и дополнительный охранник')

  await page.getByTestId('team-save').click()
  await expect(teamForm).toHaveCount(0)

  // Состав сохранён: четыре человека, обязательные роли (включая медика) закрыты.
  await expect(page.getByTestId('team-crew')).toBeVisible()
  await expect(page.getByTestId(`team-member-${seed.org.userIds.CARAVAN_MASTER}`)).toContainText(
    'Караван-мастер · Караван-мастер E2E',
  )
  await expect(page.getByTestId(`team-member-${seed.org.userIds.GUARD}`)).toContainText(
    'Капитан охраны · Охранник E2E',
  )
  await expect(page.getByTestId(`team-member-${seed.org.userIds.MEDIC}`)).toContainText(
    'Полевой медик · Полевой медик E2E',
  )
  await expect(page.getByTestId(`team-member-${seed.org.userIds.GUARD_2}`)).toContainText(
    'Охранник · Охранник E2E второй',
  )
  await expect(page.getByTestId('team-missing-roles')).toHaveCount(0)
  await expect(page.getByTestId('team-empty')).toHaveCount(0)
  await snapAt(ui, 'team-crew', 'Команда сохранена: обязательные роли закрыты, медик и доп. охранник в составе')

  // Состав сохранился на сервере: после повторного открытия карточки он тот же.
  await ui.closeTripCard()
  await ui.openTrip(id)
  await expect(page.getByTestId('team-crew')).toBeVisible()
  await expect(page.getByTestId(`team-member-${seed.org.userIds.MEDIC}`)).toBeVisible()
  await expect(page.getByTestId(`team-member-${seed.org.userIds.GUARD_2}`)).toBeVisible()
  await expect(page.getByTestId('team-missing-roles')).toHaveCount(0)
  await snapAt(ui, 'team-crew', 'После повторного открытия карточки команда на месте')

  // Состав рейса виден и в API подготовки.
  const prep = await seed.getPreparation(id)
  const crew = prep.team.crew.map((member: any) => `${member.role}:${member.userId}`).sort()
  expect(crew).toEqual(
    [
      `CARAVAN_MASTER:${seed.org.userIds.CARAVAN_MASTER}`,
      `GUARD:${seed.org.userIds.GUARD}`,
      `GUARD:${seed.org.userIds.GUARD_2}`,
      `MEDIC:${seed.org.userIds.MEDIC}`,
    ].sort(),
  )
  expect(prep.team.missingRoles).toEqual([])
})

test('UC-9 · Переход в «В пути» заблокирован без обязательных ролей', async ({ seed, ui }) => {
  const page = ui.page
  const id = await seed.readyRequest({ cargoDescription: 'UC-9 блокировка выпуска', cargoValueCaps: 1000 })
  // Рейс готов, но в команде оставлен только караван-мастер — не хватает охраны.
  const dispatcher = await seed.actor('DISPATCHER')
  await dispatcher.put(`/api/requests/${id}/team`, [
    { role: 'CARAVAN_MASTER', userId: seed.org.userIds.CARAVAN_MASTER },
  ])

  await ui.login(seed.org, 'DISPATCHER', '/requests')
  await ui.waitRegistryLoaded()

  // Из окна статуса переход EN_ROUTE заблокирован с указанием недостающей роли.
  await ui.openStatusModal(id)
  await expect(page.getByTestId('status-modal-current')).toContainText('Готов к отправке')
  await expect(page.getByTestId('status-modal-blocked-EN_ROUTE')).toBeVisible()
  await expect(page.getByTestId('status-modal-blocked-EN_ROUTE')).toContainText(
    'Назначьте обязательные роли: Охранник',
  )
  await expect(page.getByTestId('status-modal-apply-EN_ROUTE')).toBeDisabled()
  await snapAt(ui, 'status-modal-blocked-EN_ROUTE', 'Выпуск заблокирован: в команде не хватает охранника')
  await page.getByTestId('status-modal-close').click()
  await expect(page.getByTestId('status-modal')).toHaveCount(0)

  // Назначаем охрану в карточке рейса.
  await ui.openTrip(id)
  await expect(page.getByTestId('team-missing-roles')).toContainText(
    'Обязательные роли: Капитан охраны',
  )
  await page.getByTestId('team-edit').click()
  await expect(page.getByTestId('team-form')).toBeVisible()
  await page.getByTestId('team-role-GUARD').selectOption(seed.org.userIds.GUARD)
  await snapAt(ui, 'team-role-GUARD', 'Назначаем недостающего охранника в карточке')
  await page.getByTestId('team-save').click()
  await expect(page.getByTestId('team-form')).toHaveCount(0)
  await expect(page.getByTestId('team-missing-roles')).toHaveCount(0)
  await expect(page.getByTestId(`team-member-${seed.org.userIds.GUARD}`)).toBeVisible()
  await snapAt(ui, 'team-crew', 'Охрана назначена: обязательные роли закрыты')
  await ui.closeTripCard()

  // Диспетчеру выпуск всё ещё недоступен — переход принадлежит караван-мастеру.
  await ui.openStatusModal(id)
  await expect(page.getByTestId('status-modal-blocked-EN_ROUTE')).toContainText(
    'Действие доступно роли: Караван-мастер',
  )
  await expect(page.getByTestId('status-modal-apply-EN_ROUTE')).toBeDisabled()
  await snapAt(ui, 'status-modal-blocked-EN_ROUTE', 'Команда укомплектована, но выпуск доступен только караван-мастеру')
  await page.getByTestId('status-modal-close').click()

  // Караван-мастер выпускает рейс на маршрут.
  await ui.switchRole(seed.org, 'CARAVAN_MASTER', '/requests')
  await ui.waitRegistryLoaded()
  await ui.openStatusModal(id)
  await expect(page.getByTestId('status-modal-blocked-EN_ROUTE')).toHaveCount(0)
  await expect(page.getByTestId('status-modal-apply-EN_ROUTE')).toBeEnabled()
  await expect(page.getByTestId('status-modal-apply-EN_ROUTE')).toContainText('Караван вышел на маршрут')
  await snapAt(ui, 'status-modal-apply-EN_ROUTE', 'Караван-мастеру доступен переход «Караван вышел на маршрут»')

  await page.getByTestId('status-modal-apply-EN_ROUTE').click()
  await expect(page.getByTestId('status-modal-current')).toContainText('В пути')
  await expect(page.getByTestId('status-modal-history')).toContainText('Готов к отправке → В пути')
  await expect(page.getByTestId('status-modal-transition-DELIVERED')).toBeVisible()
  await snapAt(ui, 'status-modal-history', 'Рейс выпущен: статус «В пути», история пополнилась')

  await page.getByTestId('status-modal-close').click()
  await expect(page.getByTestId('status-modal')).toHaveCount(0)
  await expect(page.getByTestId(`registry-status-badge-${id}`)).toContainText('В пути')
  await expect(page.getByTestId(`registry-last-actor-${id}`)).toContainText('Караван-мастер')
  await snapAt(ui, `registry-row-${id}`, 'Реестр: рейс в статусе «В пути», актор — караван-мастер')

  await ui.openTrip(id)
  await expect(page.getByTestId('trip-status')).toContainText('В пути')
  await expect(page.getByTestId('trip-history')).toContainText('В пути')
  await snapAt(ui, 'trip-status', 'Карточка рейса в пути')
})
