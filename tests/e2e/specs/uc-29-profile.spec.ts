import { test, expect } from '../support/fixtures'
import { PASSWORD, token } from '../support/api'
import { attemptLogin, loginAs, snapAt } from './_uc25-34-helpers'

/**
 * UC-29 «Редактировать свои учётные данные».
 * Пользователь открывает профиль из шапки, видит ошибки (неверный текущий пароль, несовпадение
 * повтора), меняет логин и пароль и входит уже новыми данными.
 */
test('UC-29 · пользователь меняет свои логин и пароль', async ({ org, ui }) => {
  const page = ui.page
  const oldLogin = org.logins.CARAVAN_MASTER
  const suffix = token()
  const newLogin = `uc29.${suffix}.master`
  const newPassword = `Uc29-new-${suffix}`

  await ui.login(org, 'CARAVAN_MASTER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('user-bar-profile').click()
  await expect(page.getByTestId('profile-page')).toBeVisible()
  await expect(page.getByTestId('profile-form')).toBeVisible()
  await expect(page.getByTestId('profile-identity')).toContainText(oldLogin)
  await expect(page.getByTestId('profile-must-change')).toBeVisible()
  await snapAt(ui, 'profile-identity', 'Профиль: мои учётные данные')

  // 1. Неверный текущий пароль — сервер отклоняет.
  await page.getByTestId('profile-current-password').fill('wrong-current-000')
  await page.getByTestId('profile-new-password').fill(newPassword)
  await page.getByTestId('profile-repeat-password').fill(newPassword)
  await page.getByTestId('profile-submit').click()
  await expect(page.getByTestId('profile-error')).toBeVisible()
  await expect(page.getByTestId('profile-error')).toContainText('Текущий пароль указан неверно')
  await snapAt(ui, 'profile-error', 'Неверный текущий пароль — ошибка')

  // 2. Повтор нового пароля не совпадает — ошибка проверки формы.
  await page.getByTestId('profile-current-password').fill(PASSWORD)
  await page.getByTestId('profile-new-login').fill(newLogin)
  await page.getByTestId('profile-new-password').fill(newPassword)
  await page.getByTestId('profile-repeat-password').fill(`${newPassword}-x`)
  await page.getByTestId('profile-submit').click()
  await expect(page.getByTestId('profile-error')).toBeVisible()
  await expect(page.getByTestId('profile-error')).toContainText('не совпадают')
  await snapAt(ui, 'profile-error', 'Повтор нового пароля не совпадает — ошибка')

  // 3. Корректные данные: новый логин + новый пароль.
  await page.getByTestId('profile-repeat-password').fill(newPassword)
  await page.getByTestId('profile-submit').click()
  await expect(page.getByTestId('profile-success')).toBeVisible()
  await expect(page.getByTestId('profile-success')).toContainText('Учётные данные изменены')
  await expect(page.getByTestId('profile-error')).toHaveCount(0)
  await expect(page.getByTestId('profile-must-change')).toHaveCount(0)
  await expect(page.getByTestId('profile-identity')).toContainText(newLogin)
  await expect(page.getByTestId('profile-new-login')).toHaveValue('')
  await expect(page.getByTestId('profile-current-password')).toHaveValue('')
  await snapAt(ui, 'profile-success', 'Учётные данные изменены')

  // 4. Выходим: старые учётные данные больше не подходят.
  await ui.logout()
  await expect(page.getByTestId('login-page')).toBeVisible()
  expect(await attemptLogin(ui, oldLogin, PASSWORD)).toBe(401)
  await snapAt(ui, 'login-error', 'Старый логин больше не подходит')
  expect(await attemptLogin(ui, newLogin, PASSWORD)).toBe(401)
  await snapAt(ui, 'login-error', 'Новый логин со старым паролем не подходит')

  // 5. Вход новыми данными проходит.
  await loginAs(ui, newLogin, newPassword, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText('Караван-мастер')
  await snapAt(ui, 'user-bar-name', 'Вход с новым логином и новым паролем')
})
