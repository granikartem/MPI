import { test, expect } from '../support/fixtures'
import { snapAt, userByLogin } from './_uc25-34-helpers'

/**
 * UC-31 «Назначить/изменить ставку сотрудника».
 * Диспетчер вводит ставку в строке пользователя /users, сохраняет её; значение переживает
 * перезагрузку, а выход за допустимую границу отклоняется без изменения прежней ставки.
 */
test('UC-31 · диспетчер назначает и меняет ставку сотрудника', async ({ org, ui, admin }) => {
  const page = ui.page
  const userId = org.userIds.GUARD

  await ui.login(org, 'DISPATCHER', '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await page.getByTestId('console-nav-users').click()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${userId}`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${userId}-rate`)).toHaveValue('')
  await snapAt(ui, `users-row-${userId}-rate`, 'Строка сотрудника до назначения ставки')

  // Вводим 250 кр./сут. и сохраняем.
  await page.getByTestId(`users-row-${userId}-rate`).fill('250')
  const saved = page.waitForResponse(
    (r) => r.url().includes(`/api/users/${userId}/rate`) && r.request().method() === 'PATCH',
  )
  await page.getByTestId(`users-row-${userId}-rate-save`).click()
  expect((await saved).status()).toBe(200)
  await expect(page.getByTestId(`users-row-${userId}-rate-save`)).toBeDisabled()
  await expect(page.getByTestId(`users-row-${userId}-error`)).toHaveCount(0)
  await snapAt(ui, `users-row-${userId}-rate`, 'Ставка 250 кр./сут. сохранена')

  // Значение сохраняется после перезагрузки страницы.
  await page.reload()
  await expect(page.getByTestId('users-page')).toBeVisible()
  await expect(page.getByTestId(`users-row-${userId}-rate`)).toHaveValue('250')
  await snapAt(ui, `users-row-${userId}-rate`, 'После перезагрузки в поле по-прежнему 250')

  let stored = await userByLogin(admin, org.id, org.logins.GUARD)
  expect(stored.id).toBe(userId)
  expect(stored.rateCaps).toBe(250)

  // Ставка сверх предела отклоняется, прежнее значение не меняется.
  await page.getByTestId(`users-row-${userId}-rate`).fill('1000001')
  await page.getByTestId(`users-row-${userId}-rate-save`).click()
  await expect(page.getByTestId(`users-row-${userId}-error`)).toBeVisible()
  await expect(page.getByTestId(`users-row-${userId}-error`)).toContainText('не может превышать 1000000')
  await snapAt(ui, `users-row-${userId}-error`, 'Ставка 1000001 отклонена')

  await page.reload()
  await expect(page.getByTestId(`users-row-${userId}-rate`)).toHaveValue('250')
  stored = await userByLogin(admin, org.id, org.logins.GUARD)
  expect(stored.rateCaps).toBe(250)
  await snapAt(ui, `users-row-${userId}-rate`, 'После отказа прежняя ставка 250 сохранилась')
})
