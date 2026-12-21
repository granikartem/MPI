import { test, expect } from '../support/fixtures'
import { PASSWORD, token } from '../support/api'
import { loginAs, snapAt, userByLogin } from './_uc25-34-helpers'

/**
 * UC-27 «Изменить роль пользователя».
 * Диспетчер меняет роль сотрудника в строке /users с подтверждением; роль сохраняется после
 * перезагрузки и применяется при следующем входе пользователя.
 */
test('UC-27 · диспетчер меняет роль пользователя и она сохраняется', async ({ org, seed, ui, admin }) => {
  const page = ui.page
  const suffix = token()
  const login = `uc27.${suffix}.guard`
  const fullName = `Охранник На Повышение ${suffix}`
  const created = await seed.createUser('GUARD', login, fullName)

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  const row = page.getByTestId(`users-row-${created.id}`)
  await expect(row).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-role`)).toHaveValue('GUARD')
  await snapAt(ui, `users-row-${created.id}-role`, 'Строка сотрудника до смены роли')

  // Выбираем новую роль — появляется подтверждение.
  await page.getByTestId(`users-row-${created.id}-role`).selectOption('CARAVAN_MASTER')
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toContainText('Сменить роль')
  await snapAt(ui, `users-row-${created.id}-confirm`, 'Подтверждение смены роли')

  await page.getByTestId(`users-row-${created.id}-role-confirm`).click()
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toHaveCount(0)
  await expect(page.getByTestId(`users-row-${created.id}-role`)).toHaveValue('CARAVAN_MASTER')
  await snapAt(ui, `users-row-${created.id}-role`, 'Роль изменена на «Караван-мастер»')

  // Роль сохраняется после перезагрузки страницы.
  await page.reload()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-role`)).toHaveValue('CARAVAN_MASTER')
  await snapAt(ui, `users-row-${created.id}-role`, 'После перезагрузки роль та же')

  const stored = await userByLogin(admin, org.id, login)
  expect(stored.role).toBe('CARAVAN_MASTER')

  // Новая роль применяется при следующем входе пользователя.
  await ui.logout()
  await loginAs(ui, login, PASSWORD, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(fullName)
  await expect(page.getByTestId('user-bar-name')).toContainText('Караван-мастер')
  await snapAt(ui, 'user-bar-name', 'Пользователь вошёл уже с новой ролью')
})

test('UC-27 · последнего активного диспетчера нельзя лишить роли', async ({ org, ui, admin }) => {
  const page = ui.page
  const dispatcherId = org.userIds.DISPATCHER

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${dispatcherId}`)).toBeVisible()

  await page.getByTestId(`users-row-${dispatcherId}-role`).selectOption('GUARD')
  await expect(page.getByTestId(`users-row-${dispatcherId}-confirm`)).toBeVisible()
  await page.getByTestId(`users-row-${dispatcherId}-role-confirm`).click()

  await expect(page.getByTestId(`users-row-${dispatcherId}-error`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${dispatcherId}-error`)).toContainText(
    'Нельзя лишить организацию последнего активного диспетчера',
  )
  await snapAt(ui, `users-row-${dispatcherId}-error`, 'Отказ: последний диспетчер не может лишиться роли')

  // На сервере роль осталась прежней; после перезагрузки select снова показывает «Диспетчер».
  const stored = await userByLogin(admin, org.id, org.logins.DISPATCHER)
  expect(stored.role).toBe('DISPATCHER')
  await page.reload()
  await expect(page.getByTestId(`users-row-${dispatcherId}-role`)).toHaveValue('DISPATCHER')
  await snapAt(ui, `users-row-${dispatcherId}-role`, 'После перезагрузки роль диспетчера не изменилась')
})
