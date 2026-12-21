import { test, expect } from '../support/fixtures'
import { Api, PASSWORD, token } from '../support/api'
import { attemptLogin, loginAs, snapAt, userByLogin } from './_uc25-34-helpers'

/**
 * UC-30 «Сбросить учётные данные пользователя».
 * Диспетчер сбрасывает пароль (и логин) сотрудника в /users: появляется отметка «ждёт смены
 * пароля», старые данные не работают, временный пароль открывает вход и профиль просит смену.
 */
test('UC-30 · диспетчер сбрасывает учётные данные, пользователь входит с временным паролем', async ({
  org,
  seed,
  ui,
  admin,
}) => {
  const page = ui.page
  const suffix = token()
  const login = `uc30.${suffix}.guard`
  const newLogin = `uc30.${suffix}.new`
  const tempPassword = `Uc30-temp-${suffix}`
  const fullName = `Охранник Сброс ${suffix}`
  const created = await seed.createUser('GUARD', login, fullName)

  // Подготовка: пользователь уже сменил выданный пароль, отметки «ждёт смены пароля» нет.
  const own = await Api.open()
  await own.login(login, PASSWORD)
  await own.patch('/api/users/me', { currentPassword: PASSWORD, newPassword: PASSWORD })
  await own.dispose()

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-must-change-password`)).toHaveCount(0)
  await snapAt(ui, `users-row-${created.id}-access`, 'До сброса отметки «ждёт смены пароля» нет')

  // Раскрываем форму сброса пароля.
  await page.getByTestId(`users-row-${created.id}-reset`).click()
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-reset-password`)).toBeVisible()
  await snapAt(ui, `users-row-${created.id}-confirm`, 'Форма сброса пароля раскрыта')

  // Слишком короткий временный пароль — кнопка «Сбросить» недоступна.
  await page.getByTestId(`users-row-${created.id}-reset-login`).fill(newLogin)
  await page.getByTestId(`users-row-${created.id}-reset-password`).fill('short')
  await expect(page.getByTestId(`users-row-${created.id}-reset-confirm`)).toBeDisabled()
  await snapAt(ui, `users-row-${created.id}-reset-confirm`, 'Временный пароль короче 8 символов — кнопка недоступна')

  // Вводим допустимый временный пароль и новый логин, подтверждаем сброс.
  await page.getByTestId(`users-row-${created.id}-reset-password`).fill(tempPassword)
  await expect(page.getByTestId(`users-row-${created.id}-reset-confirm`)).toBeEnabled()
  await page.getByTestId(`users-row-${created.id}-reset-confirm`).click()

  await expect(page.getByTestId(`users-row-${created.id}-must-change-password`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${created.id}-login`)).toHaveText(newLogin)
  await expect(page.getByTestId(`users-row-${created.id}-confirm`)).toHaveCount(0)
  await snapAt(ui, `users-row-${created.id}-access`, 'Учётные данные сброшены — «ждёт смены пароля»')

  const stored = await userByLogin(admin, org.id, newLogin)
  expect(stored.id).toBe(created.id)
  expect(stored.mustChangePassword).toBe(true)

  // Старые логин/пароль и новый логин со старым паролем не подходят.
  await ui.logout()
  await expect(page.getByTestId('login-page')).toBeVisible()
  expect(await attemptLogin(ui, login, PASSWORD)).toBe(401)
  await snapAt(ui, 'login-error', 'Старый логин с прежним паролем не подходит')
  expect(await attemptLogin(ui, newLogin, PASSWORD)).toBe(401)
  await snapAt(ui, 'login-error', 'Новый логин со старым паролем не подходит')

  // Вход с временным паролем проходит; профиль требует сменить пароль.
  await loginAs(ui, newLogin, tempPassword, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-profile')).toContainText('смените пароль')
  await page.getByTestId('user-bar-profile').click()
  await expect(page.getByTestId('profile-page')).toBeVisible()
  await expect(page.getByTestId('profile-must-change')).toBeVisible()
  await snapAt(ui, 'profile-must-change', 'Вход с временным паролем — требуется смена пароля')
})
