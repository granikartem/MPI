import { test, expect } from '../support/fixtures'
import { PASSWORD, token } from '../support/api'
import { attemptLogin, loginAs, snapAt, userByLogin } from './_uc25-34-helpers'

/**
 * UC-28 «Деактивировать учётную запись».
 * Диспетчер деактивирует сотрудника через подтверждение в /users: доступ пропадает сразу
 * (вход отклоняется), а кнопка «Восстановить» возвращает доступ.
 */
test('UC-28 · деактивация закрывает доступ, восстановление возвращает', async ({ org, seed, ui, admin }) => {
  const page = ui.page
  const suffix = token()
  const login = `uc28.${suffix}.guard`
  const fullName = `Охранник Отключаемый ${suffix}`
  const created = await seed.createUser('GUARD', login, fullName)

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-access`)).toContainText('Активна')
  await snapAt(ui, `users-row-${created.id}-access`, 'Сотрудник активен до деактивации')

  // Деактивация: запрос подтверждения → подтверждаем.
  await page.getByTestId(`users-row-${created.id}-deactivate`).click()
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toContainText('Деактивировать')
  await snapAt(ui, `users-row-${created.id}-confirm`, 'Подтверждение деактивации')
  await page.getByTestId(`users-row-${created.id}-deactivate-confirm`).click()

  await expect(page.getByTestId(`users-row-${created.id}-access`)).toContainText('Деактивирована')
  await expect(page.getByTestId(`users-row-${created.id}-activate`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-deactivate`)).toHaveCount(0)
  expect((await userByLogin(admin, org.id, login)).active).toBe(false)
  await snapAt(ui, `users-row-${created.id}-access`, 'Учётная запись деактивирована')

  // Деактивированный пользователь не может войти.
  await ui.logout()
  await expect(page.getByTestId('login-page')).toBeVisible()
  const denied = await attemptLogin(ui, login, PASSWORD)
  expect(denied).toBe(403)
  await expect(page.getByTestId('login-error')).toContainText('деактивирована')
  await snapAt(ui, 'login-error', 'Деактивированный пользователь не может войти')

  // Диспетчер восстанавливает доступ.
  await ui.login(org, 'DISPATCHER', '/users')
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-activate`)).toBeVisible()
  await page.getByTestId(`users-row-${created.id}-activate`).click()
  await expect(page.getByTestId(`users-row-${created.id}-access`)).toContainText('Активна')
  await expect(page.getByTestId(`users-row-${created.id}-deactivate`)).toBeVisible()
  await snapAt(ui, `users-row-${created.id}-access`, 'Доступ восстановлен кнопкой «Восстановить»')

  // После восстановления вход снова проходит.
  await ui.logout()
  await loginAs(ui, login, PASSWORD, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(fullName)
  await snapAt(ui, 'user-bar-name', 'Восстановленный пользователь снова вошёл')
})

test('UC-28 · последнего активного диспетчера нельзя деактивировать', async ({ org, ui, admin }) => {
  const page = ui.page
  const dispatcherId = org.userIds.DISPATCHER

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${dispatcherId}`)).toBeVisible()

  await page.getByTestId(`users-row-${dispatcherId}-deactivate`).click()
  await expect(page.getByTestId(`users-row-${dispatcherId}-confirm`)).toBeVisible()
  await page.getByTestId(`users-row-${dispatcherId}-deactivate-confirm`).click()

  await expect(page.getByTestId(`users-row-${dispatcherId}-error`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${dispatcherId}-error`)).toContainText(
    'Нельзя деактивировать последнего активного диспетчера',
  )
  await expect(page.getByTestId(`users-row-${dispatcherId}-access`)).toContainText('Активна')
  await snapAt(ui, `users-row-${dispatcherId}-error`, 'Отказ: последнего диспетчера нельзя деактивировать')

  expect((await userByLogin(admin, org.id, org.logins.DISPATCHER)).active).toBe(true)
  await page.reload()
  await expect(page.getByTestId(`users-row-${dispatcherId}-access`)).toContainText('Активна')
  await snapAt(ui, `users-row-${dispatcherId}-access`, 'После перезагрузки диспетчер по-прежнему активен')
})
