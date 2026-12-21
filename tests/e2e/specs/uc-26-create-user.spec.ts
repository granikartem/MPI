import { test, expect } from '../support/fixtures'
import { token } from '../support/api'
import { loginAs, snapAt, userByLogin } from './_uc25-34-helpers'

/**
 * UC-26 «Создать учётную запись пользователя».
 * Диспетчер заводит сотрудника через /users; созданный пользователь появляется в таблице
 * с отметкой «ждёт смены пароля» и может войти выданными данными.
 */
test('UC-26 · диспетчер создаёт учётную запись и новый пользователь входит', async ({ org, ui, admin }) => {
  const page = ui.page
  const suffix = token()
  const login = `uc26.${suffix}.master`
  const fullName = `Маркус Вэнс ${suffix}`
  const password = `Uc26-pass-${suffix}`
  const contact = `uc26.${suffix}@karavany.test`

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId('users-form')).toBeVisible()
  await expect(page.getByTestId('users-table')).toBeVisible()
  await ui.snap('Экран пользователей: форма новой учётной записи')

  await page.getByTestId('users-form-full-name').fill(fullName)
  await page.getByTestId('users-form-role').selectOption('CARAVAN_MASTER')
  await page.getByTestId('users-form-login').fill(login)
  await page.getByTestId('users-form-password').fill(password)
  await page.getByTestId('users-form-contact').fill(contact)
  await ui.snap('Форма новой учётной записи заполнена')
  await page.getByTestId('users-form-submit').click()

  await expect(page.getByTestId('users-form-success')).toBeVisible()
  await expect(page.getByTestId('users-form-success')).toContainText(login)
  await expect(page.getByTestId('users-form-success')).toContainText('Караван-мастер')
  await ui.snap('Учётная запись создана — сообщение об успехе')

  // id созданного пользователя получаем из API, строку в UI ищем по data-testid.
  const created = await userByLogin(admin, org.id, login)
  expect(created.fullName).toBe(fullName)
  expect(created.role).toBe('CARAVAN_MASTER')
  expect(created.active).toBe(true)
  expect(created.mustChangePassword).toBe(true)

  await expect(page.getByTestId(`users-row-${created.id}`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-login`)).toHaveText(login)
  await expect(page.getByTestId(`users-row-${created.id}-name`)).toContainText(fullName)
  await expect(page.getByTestId(`users-row-${created.id}-role`)).toHaveValue('CARAVAN_MASTER')
  await expect(page.getByTestId(`users-row-${created.id}-must-change-password`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-access`)).toContainText('Активна')
  await snapAt(ui, `users-row-${created.id}-name`, 'Строка созданного пользователя в таблице')

  // Новый пользователь может войти выданными логином и паролем.
  await ui.logout()
  await loginAs(ui, login, password, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(fullName)
  await expect(page.getByTestId('user-bar-profile')).toContainText('смените пароль')
  await snapAt(ui, 'user-bar-name', 'Новый пользователь вошёл в систему')
})

test('UC-26 · занятый логин отклоняется с ошибкой формы', async ({ org, seed, ui, admin }) => {
  const page = ui.page
  const login = `uc26.busy.${token()}`
  const existing = await seed.createUser('GUARD', login)

  await ui.login(org, 'DISPATCHER', '/users')
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${existing.id}`)).toBeVisible()
  await snapAt(ui, `users-row-${existing.id}-login`, 'Экран пользователей перед проверкой занятого логина')

  await page.getByTestId('users-form-full-name').fill('Дубликат Логина')
  await page.getByTestId('users-form-role').selectOption('MEDIC')
  await page.getByTestId('users-form-login').fill(login)
  await page.getByTestId('users-form-password').fill('Uc26-dup-pass')
  await page.getByTestId('users-form-contact').fill('dup@karavany.test')
  await page.getByTestId('users-form-submit').click()

  await expect(page.getByTestId('users-form-error')).toBeVisible()
  await expect(page.getByTestId('users-form-error')).toContainText('уже существует')
  await expect(page.getByTestId('users-form-success')).toHaveCount(0)
  await snapAt(ui, 'users-form-error', 'Занятый логин — ошибка формы, запись не создана')

  // Дубликат не создан: в организации по-прежнему один пользователь с этим логином.
  const users = await admin.get(`/api/users?organizationId=${org.id}`)
  expect(users.filter((u: any) => u.login === login)).toHaveLength(1)
})
