import { test, expect } from '../support/fixtures'
import { token } from '../support/api'
import { createOrganization, loginAs, snapAt, uniqueOrgName } from './_uc25-34-helpers'

/**
 * UC-33 «Назначить первого диспетчера организации».
 * У организации без диспетчера суперпользователь раскрывает «Управление» и назначает первого
 * диспетчера: форма исчезает, userCount становится 1, диспетчер может войти.
 */
test('UC-33 · суперпользователь назначает первого диспетчера организации', async ({ admin, ui }) => {
  const page = ui.page
  const suffix = token()
  const name = uniqueOrgName('UC-33')
  const dispatcherLogin = `uc33.${suffix}.disp`
  const dispatcherPassword = `Uc33-pass-${suffix}`
  const dispatcherName = `Первый Диспетчер ${suffix}`

  // Подготовка: организация без firstDispatcher → hasDispatcher=false.
  const org = await createOrganization(admin, { name, tier: 'STANDARD' })

  await ui.loginSuperuser('/organizations')
  await expect(page.getByTestId('organizations-page')).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${org.id}`)).toBeVisible()
  await expect(page.getByTestId(`organizations-row-${org.id}-users`)).toHaveText('0')
  await snapAt(ui, `organizations-row-${org.id}-users`, 'Организация без диспетчера в реестре')

  // Раскрываем «Управление» — для организации без диспетчера есть форма первого диспетчера.
  await page.getByTestId(`organizations-row-${org.id}-manage`).click()
  await expect(page.getByTestId(`organizations-row-${org.id}-admin`)).toBeVisible()
  await expect(page.getByTestId('org-admin-dispatcher-form')).toBeVisible()
  await expect(page.getByTestId('org-admin-subscription-form')).toBeVisible()
  await snapAt(ui, 'org-admin-dispatcher-form', 'Управление организацией: форма первого диспетчера')

  await page.getByTestId('org-admin-dispatcher-name').fill(dispatcherName)
  await page.getByTestId('org-admin-dispatcher-login').fill(dispatcherLogin)
  await page.getByTestId('org-admin-dispatcher-password').fill(dispatcherPassword)
  await page.getByTestId('org-admin-dispatcher-contact').fill(`disp.${suffix}@karavany.test`)
  await snapAt(ui, 'org-admin-dispatcher-contact', 'Данные первого диспетчера заполнены')
  await page.getByTestId('org-admin-dispatcher-submit').click()

  // Форма исчезла, в реестре userCount=1.
  await expect(page.getByTestId('org-admin-dispatcher-form')).toHaveCount(0)
  await expect(page.getByTestId(`organizations-row-${org.id}-users`)).toHaveText('1')
  await snapAt(ui, `organizations-row-${org.id}-users`, 'Первый диспетчер назначен — форма исчезла, пользователей 1')

  const list = await admin.get('/api/organizations')
  const stored = list.find((o: any) => o.id === org.id)
  if (!stored) throw new Error(`Организация ${org.id} не найдена через API`)
  expect(stored.userCount).toBe(1)
  expect(stored.hasDispatcher).toBe(true)

  // Назначенный пользователь существует с ролью DISPATCHER и выданным логином.
  const users = await admin.get(`/api/users?organizationId=${org.id}`)
  expect(users).toHaveLength(1)
  expect(users[0].login).toBe(dispatcherLogin)
  expect(users[0].role).toBe('DISPATCHER')

  // После перезагрузки форма не предлагается повторно, счётчик сохранился.
  await page.reload()
  await expect(page.getByTestId(`organizations-row-${org.id}-users`)).toHaveText('1')
  await page.getByTestId(`organizations-row-${org.id}-manage`).click()
  await expect(page.getByTestId(`organizations-row-${org.id}-admin`)).toBeVisible()
  await expect(page.getByTestId('org-admin-dispatcher-form')).toHaveCount(0)
  await expect(page.getByTestId('org-admin-subscription-form')).toBeVisible()
  await snapAt(ui, 'org-admin-subscription-form', 'После перезагрузки форма диспетчера не предлагается')

  // Назначенный диспетчер может войти.
  await ui.logout()
  await loginAs(ui, dispatcherLogin, dispatcherPassword, '/requests')
  await expect(page.getByTestId('console-page')).toBeVisible()
  await expect(page.getByTestId('user-bar-name')).toContainText(dispatcherName)
  await expect(page.getByTestId('user-bar-name')).toContainText('Диспетчер')
  await snapAt(ui, 'user-bar-name', 'Первый диспетчер вошёл в систему')
})
